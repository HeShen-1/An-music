package main

import (
	"net/http"
	"path"
	"strings"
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
	*sandbox
	auth auth
}

func newShare(s *sandbox, key string) *share {
	return &share{s, auth{key: key, attempts: make(map[string]failures)}}
}

func (s *share) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	const methods = "OPTIONS, PROPFIND, GET, HEAD"
	w.Header().Set("X-Content-Type-Options", "nosniff")
	switch r.Method {
	case "OPTIONS", "PROPFIND", "GET", "HEAD":
	default:
		w.Header().Set("Allow", methods)
		http.Error(w, "Method Not Allowed", 405)
		return
	}
	if !s.auth.authorize(w, r) {
		return
	}
	rel, info, status := s.lookup(r.URL.Path)
	if status != 200 {
		http.Error(w, http.StatusText(status), status)
		return
	}
	switch r.Method {
	case "OPTIONS":
		w.Header().Set("Allow", methods)
		w.Header().Set("DAV", "1")
		w.WriteHeader(200)
	case "PROPFIND":
		s.propfind(w, r, rel, info)
	default:
		if info.IsDir() {
			http.Error(w, "Forbidden", 403)
			return
		}
		file, err := s.root.Open(rel)
		if err != nil {
			http.Error(w, http.StatusText(pathStatus(err)), pathStatus(err))
			return
		}
		defer file.Close()
		current, err := file.Stat()
		if err != nil || !current.Mode().IsRegular() {
			http.Error(w, "Forbidden", 403)
			return
		}
		w.Header().Set("Content-Type", mediaType(path.Clean(r.URL.Path)))
		http.ServeContent(w, r, current.Name(), current.ModTime(), file)
	}
}
