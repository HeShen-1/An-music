package main

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/http"
	"os"
	"path"
	"strings"
	"time"
)

const (
	maxConcurrentRequests = 64
	writeStallTimeout     = 30 * time.Second
)

var mediaTypes = map[string]string{
	".mp3": "audio/mpeg", ".m4a": "audio/mp4", ".aac": "audio/aac", ".ogg": "audio/ogg",
	".opus": "audio/ogg", ".wav": "audio/wav", ".flac": "audio/flac", ".wma": "audio/x-ms-wma",
	".amr": "audio/amr", ".mka": "audio/x-matroska", ".mp2": "audio/mpeg",
	".oga": "audio/ogg", ".3ga": "audio/3gpp", ".weba": "audio/webm",
	".mp4": "video/mp4", ".mov": "video/quicktime", ".mkv": "video/x-matroska", ".webm": "video/webm",
	".3gp": "video/3gpp", ".m4v": "video/x-m4v", ".ts": "video/mp2t", ".avi": "video/x-msvideo", ".flv": "video/x-flv",
	".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png", ".webp": "image/webp",
	".gif": "image/gif", ".bmp": "image/bmp", ".heic": "image/heic", ".heif": "image/heif",
}

func mediaType(name string) string { return mediaTypes[strings.ToLower(path.Ext(name))] }

type share struct {
	*shareStore
	auth      auth
	deviceID  string
	sem       chan struct{}
	subtitles *subtitleService
}

func newShare(store *shareStore, key string) *share {
	return newShareWithSubtitles(store, key, subtitleConfig{
		OllamaURL:   store.cfg.OllamaURL,
		OllamaModel: store.cfg.OllamaModel,
		AsrCommand:  store.cfg.AsrCommand,
		FFmpegPath:  store.cfg.FFmpegPath,
	})
}

func newShareWithSubtitles(store *shareStore, key string, subCfg subtitleConfig) *share {
	return &share{
		shareStore: store,
		auth:       auth{key: key, attempts: make(map[string]failures)},
		deviceID:   store.cfg.DeviceID,
		sem:        make(chan struct{}, maxConcurrentRequests),
		subtitles:  newSubtitleService(store, subCfg),
	}
}

type deadlineWriter struct {
	http.ResponseWriter
	rc *http.ResponseController
}

func (d *deadlineWriter) Write(p []byte) (int, error) {
	_ = d.rc.SetWriteDeadline(time.Now().Add(writeStallTimeout))
	return d.ResponseWriter.Write(p)
}

func (d *deadlineWriter) Unwrap() http.ResponseWriter { return d.ResponseWriter }

func (s *share) resetKey() (string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c := s.cfg
	c.FixedKey = generateKey()
	if err := s.save(c); err != nil {
		return "", err
	}
	s.auth.reset(c.FixedKey)
	return c.FixedKey, nil
}

func (s *share) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if s.sem != nil {
		select {
		case s.sem <- struct{}{}:
			defer func() { <-s.sem }()
		default:
			w.Header().Set("Retry-After", "5")
			http.Error(w, "Service Unavailable", http.StatusServiceUnavailable)
			return
		}
	}
	dw := &deadlineWriter{ResponseWriter: w, rc: http.NewResponseController(w)}
	w = dw
	isSubtitleAPI := r.URL.Path == subtitleAPIPrefix || strings.HasPrefix(r.URL.Path, subtitleAPIPrefix+"/")
	const methods = "OPTIONS, PROPFIND, GET, HEAD"
	w.Header().Set("X-Content-Type-Options", "nosniff")
	switch r.Method {
	case "OPTIONS", "PROPFIND", "GET", "HEAD":
	case "POST":
		if !isSubtitleAPI {
			w.Header().Set("Allow", methods)
			http.Error(w, "Method Not Allowed", 405)
			return
		}
	default:
		w.Header().Set("Allow", methods)
		http.Error(w, "Method Not Allowed", 405)
		return
	}
	if r.Method == "OPTIONS" && r.Header.Get("Authorization") == "" {
		w.Header().Set("X-AnMusic-Device-Id", s.deviceID)
	}
	if !s.auth.authorize(w, r) {
		return
	}
	if isSubtitleAPI {
		w.Header().Set("X-AnMusic-Device-Id", s.deviceID)
		if s.subtitles == nil {
			http.NotFound(w, r)
			return
		}
		s.subtitles.serveHTTP(w, r)
		return
	}
	if r.Method == "OPTIONS" || r.Method == "PROPFIND" {
		w.Header().Set("X-AnMusic-Device-Id", s.deviceID)
	}
	if !validPath(r.URL.Path) {
		http.Error(w, "Forbidden", 403)
		return
	}
	var box *sandbox
	var rel string
	var info os.FileInfo
	p := path.Clean(r.URL.Path)
	if p != "/" {
		name, sub, _ := strings.Cut(p[1:], "/")
		box = s.acquire(name)
		if box == nil {
			http.NotFound(w, r)
			return
		}
		defer box.release()
		var status int
		rel, info, status = box.lookup("/" + sub)
		if status != 200 {
			http.Error(w, http.StatusText(status), status)
			return
		}
	}
	switch r.Method {
	case "OPTIONS":
		w.Header().Set("Allow", methods)
		w.Header().Set("DAV", "1")
		w.WriteHeader(200)
	case "PROPFIND":
		s.propfind(w, r, box, rel, info)
	default:
		if info == nil || info.IsDir() {
			http.Error(w, "Forbidden", 403)
			return
		}
		file, err := box.root.Open(rel)
		if err != nil {
			http.Error(w, http.StatusText(pathStatus(err)), pathStatus(err))
			return
		}
		defer file.Close()
		current, err := file.Stat()
		if err != nil || !current.Mode().IsRegular() || !os.SameFile(info, current) {
			http.Error(w, "Forbidden", 403)
			return
		}
		w.Header().Set("Content-Type", mediaType(path.Clean(r.URL.Path)))
		w.Header().Set("ETag", fileETag(current))
		http.ServeContent(w, r, current.Name(), current.ModTime(), file)
	}
}

func fileETag(info os.FileInfo) string {
	sum := sha256.Sum256([]byte(fmt.Sprintf("%s|%d|%d", fileInfoIdentity(info), info.Size(), info.ModTime().UnixNano())))
	return `"` + hex.EncodeToString(sum[:12]) + `"`
}
