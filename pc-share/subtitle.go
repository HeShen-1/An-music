package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path"
	"path/filepath"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"
)

const (
	subtitleAPIPrefix  = "/_anmusic/subtitles"
	maxAudioUploadSize = 512 << 20 // 512 MiB
	maxSrtBodySize     = 8 << 20   // 8 MiB
	ollamaBatchSize    = 20
	maxRetainedJobs    = 64
	maxQueuedJobs      = 8
)

type subtitleConfig struct {
	CacheDir    string
	OllamaURL   string
	OllamaModel string
	AsrCommand  string
	FFmpegPath  string
}

type subtitleCapabilities struct {
	Available   bool   `json:"available"`
	AsrReady    bool   `json:"asrReady"`
	AsrCommand  string `json:"asrCommand,omitempty"`
	FFmpegReady bool   `json:"ffmpegReady"`
	OllamaURL   string `json:"ollamaUrl"`
	OllamaModel string `json:"ollamaModel,omitempty"`
	OllamaReady bool   `json:"ollamaReady"`
}

type subtitleJob struct {
	JobID        string  `json:"jobId"`
	Status       string  `json:"status"` // queued, extracting, transcribing, translating, done, error
	Stage        string  `json:"stage"`
	Progress     float64 `json:"progress"`
	DetectedLang string  `json:"detectedLang,omitempty"`
	CueCount     int     `json:"cueCount,omitempty"`
	FromCache    bool    `json:"fromCache,omitempty"`
	Error        string  `json:"error,omitempty"`
	UpdatedAtMs  int64   `json:"updatedAtMs"`

	resultSrt string
	rawSrt    string
}

func (j *subtitleJob) isTerminal() bool {
	return j.Status == "done" || j.Status == "error"
}

type subtitleService struct {
	store  *shareStore
	cfg    subtitleConfig
	client *http.Client

	mu       sync.RWMutex
	jobs     map[string]*subtitleJob
	jobList  []string
	activeIn int
	workSem  chan struct{}
}

func newSubtitleService(store *shareStore, cfg subtitleConfig) *subtitleService {
	if cfg.CacheDir == "" && store != nil && store.filename != "" {
		cfg.CacheDir = filepath.Join(filepath.Dir(store.filename), "subtitles")
	}
	if cfg.OllamaURL == "" {
		cfg.OllamaURL = "http://127.0.0.1:11434"
	}
	cfg.OllamaURL = strings.TrimRight(cfg.OllamaURL, "/")
	return &subtitleService{
		store:   store,
		cfg:     cfg,
		client:  &http.Client{Timeout: 5 * time.Minute},
		jobs:    make(map[string]*subtitleJob),
		workSem: make(chan struct{}, 1), // Serialize heavy ASR/LLM jobs on the PC
	}
}

func (svc *subtitleService) serveHTTP(w http.ResponseWriter, r *http.Request) {
	sub := strings.TrimPrefix(path.Clean(r.URL.Path), subtitleAPIPrefix)
	switch {
	case sub == "/capabilities" && r.Method == http.MethodGet:
		svc.handleCapabilities(w, r)
	case sub == "/jobs" && r.Method == http.MethodPost:
		svc.handleCreateJob(w, r)
	case sub == "/translate" && r.Method == http.MethodPost:
		svc.handleTranslateSrt(w, r)
	case strings.HasPrefix(sub, "/jobs/") && r.Method == http.MethodGet:
		rest := strings.TrimPrefix(sub, "/jobs/")
		if jobID, suffix, hasSuffix := strings.Cut(rest, "/"); hasSuffix {
			if suffix == "result" {
				svc.handleGetJobResult(w, r, jobID)
				return
			}
			http.NotFound(w, r)
			return
		}
		svc.handleGetJob(w, r, rest)
	default:
		w.Header().Set("Allow", "GET, POST")
		http.Error(w, "Method Not Allowed", http.StatusMethodNotAllowed)
	}
}

func (svc *subtitleService) resolveFFmpeg() string {
	if svc.cfg.FFmpegPath != "" {
		if p, err := exec.LookPath(svc.cfg.FFmpegPath); err == nil {
			return p
		}
		if info, err := os.Stat(svc.cfg.FFmpegPath); err == nil && !info.IsDir() {
			return svc.cfg.FFmpegPath
		}
		return ""
	}
	if p, err := exec.LookPath("ffmpeg"); err == nil {
		return p
	}
	return ""
}

func (svc *subtitleService) resolveAsrCommand() string {
	if strings.TrimSpace(svc.cfg.AsrCommand) != "" {
		return strings.TrimSpace(svc.cfg.AsrCommand)
	}
	binNames := []string{"tinyasr-cli", "tinyasr"}
	if runtime.GOOS == "windows" {
		binNames = []string{"tinyasr-cli.exe", "tinyasr.exe"}
	}
	if svc.cfg.CacheDir != "" {
		binDir := filepath.Join(filepath.Dir(svc.cfg.CacheDir), "bin")
		for _, name := range binNames {
			cand := filepath.Join(binDir, name)
			if info, err := os.Stat(cand); err == nil && !info.IsDir() {
				return fmt.Sprintf(`"%s" --audio {audio} --lang {lang} --out {out}`, cand)
			}
		}
	}
	for _, name := range binNames {
		if p, err := exec.LookPath(name); err == nil {
			return fmt.Sprintf(`"%s" --audio {audio} --lang {lang} --out {out}`, p)
		}
	}
	return ""
}

func (svc *subtitleService) probeOllama(ctx context.Context) (bool, string) {
	if svc.cfg.OllamaURL == "" {
		return false, ""
	}
	probeCtx, cancel := context.WithTimeout(ctx, 2500*time.Millisecond)
	defer cancel()
	req, err := http.NewRequestWithContext(probeCtx, http.MethodGet, svc.cfg.OllamaURL+"/api/tags", nil)
	if err != nil {
		return false, ""
	}
	resp, err := svc.client.Do(req)
	if err != nil {
		return false, ""
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return false, ""
	}
	var payload struct {
		Models []struct {
			Name string `json:"name"`
		} `json:"models"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&payload); err != nil {
		return false, ""
	}
	var names []string
	for _, m := range payload.Models {
		if m.Name != "" {
			names = append(names, m.Name)
		}
	}
	if len(names) == 0 {
		return false, ""
	}
	if svc.cfg.OllamaModel != "" {
		for _, n := range names {
			if n == svc.cfg.OllamaModel {
				return true, n
			}
		}
		return true, svc.cfg.OllamaModel
	}
	return true, pickPreferredOllamaModel(names)
}

func pickPreferredOllamaModel(names []string) string {
	var chatModels []string
	for _, n := range names {
		lower := strings.ToLower(n)
		if strings.Contains(lower, "embed") {
			continue
		}
		chatModels = append(chatModels, n)
	}
	if len(chatModels) == 0 {
		return names[0]
	}
	preferences := []string{"qwen3:8b", "qwen2.5:14b", "qwen2.5:7b", "qwen3:14b", "qwen3:4b", "qwen3:1.7b", "gemma3", "llama3"}
	for _, pref := range preferences {
		for _, n := range chatModels {
			if strings.HasPrefix(strings.ToLower(n), pref) {
				return n
			}
		}
	}
	return chatModels[0]
}

func (svc *subtitleService) handleCapabilities(w http.ResponseWriter, r *http.Request) {
	ffmpegPath := svc.resolveFFmpeg()
	asrCmd := svc.resolveAsrCommand()
	ollamaOK, model := svc.probeOllama(r.Context())
	caps := subtitleCapabilities{
		Available:   true,
		AsrReady:    asrCmd != "" && ffmpegPath != "",
		AsrCommand:  asrCmd,
		FFmpegReady: ffmpegPath != "",
		OllamaURL:   svc.cfg.OllamaURL,
		OllamaModel: model,
		OllamaReady: ollamaOK,
	}
	writeJSON(w, http.StatusOK, caps)
}

type createJobJSON struct {
	DavPath       string `json:"davPath"`
	Lang          string `json:"lang"`
	TranslateToZh *bool  `json:"translateToZh"`
	CacheKey      string `json:"cacheKey"`
	Force         bool   `json:"force"`
}

func (svc *subtitleService) handleCreateJob(w http.ResponseWriter, r *http.Request) {
	rc := http.NewResponseController(w)
	_ = rc.SetReadDeadline(time.Now().Add(10 * time.Minute))

	ct := strings.ToLower(r.Header.Get("Content-Type"))
	var (
		lang          = strings.ToLower(strings.TrimSpace(r.URL.Query().Get("lang")))
		translateToZh = r.URL.Query().Get("translate") != "0" && strings.ToLower(r.URL.Query().Get("translate")) != "false"
		cacheKey      = strings.TrimSpace(r.URL.Query().Get("cacheKey"))
		force         = r.URL.Query().Get("force") == "1"
		davPath       string
		isJSONMode    = strings.HasPrefix(ct, "application/json")
	)

	if isJSONMode {
		var reqBody createJobJSON
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&reqBody); err != nil {
			http.Error(w, "invalid json", http.StatusBadRequest)
			return
		}
		if reqBody.Lang != "" {
			lang = strings.ToLower(strings.TrimSpace(reqBody.Lang))
		}
		if reqBody.TranslateToZh != nil {
			translateToZh = *reqBody.TranslateToZh
		}
		if reqBody.CacheKey != "" {
			cacheKey = strings.TrimSpace(reqBody.CacheKey)
		}
		force = reqBody.Force
		davPath = strings.TrimSpace(reqBody.DavPath)
		if davPath == "" {
			http.Error(w, "missing davPath", http.StatusBadRequest)
			return
		}
		// Validate davPath in sandbox before checking cache or copying
		decodedDav, err := decodeDavPath(davPath)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		if err := svc.verifySandboxFile(decodedDav); err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		davPath = decodedDav
		if cacheKey == "" {
			cacheKey = decodedDav
		}
	} else {
		if cacheKey == "" {
			cacheKey = strings.TrimSpace(r.URL.Query().Get("filename"))
		}
	}

	if lang == "" {
		lang = "auto"
	}
	if lang != "auto" && lang != "zh" && lang != "ja" {
		http.Error(w, "lang must be auto, zh, or ja", http.StatusBadRequest)
		return
	}

	// Fast-path cache check BEFORE copying sandbox files or writing uploaded audio to disk
	normKey := normalizeCacheKey(cacheKey)
	if !force && normKey != "" {
		if cachedResult, cachedRaw, cachedLang, ok := svc.readCache(normKey, lang, translateToZh); ok {
			cues := parseSrtCues(cachedResult)
			if len(cues) > 0 {
				if !isJSONMode {
					// Drain small remaining body politely so HTTP/1.1 connection can stay clean
					_, _ = io.Copy(io.Discard, io.LimitReader(r.Body, 4<<20))
				}
				job := &subtitleJob{
					JobID:        randomJobID(),
					Status:       "done",
					Stage:        "命中电脑端缓存字幕",
					Progress:     1.0,
					DetectedLang: cachedLang,
					CueCount:     len(cues),
					FromCache:    true,
					UpdatedAtMs:  time.Now().UnixMilli(),
					resultSrt:    formatSrtCues(cues),
					rawSrt:       cachedRaw,
				}
				snap := *job
				svc.putJob(job)
				writeJSON(w, http.StatusOK, snap)
				return
			}
		}
	}

	// Admission control BEFORE copying large files or allocating temp storage
	if !svc.tryAcquireQueueSlot() {
		w.Header().Set("Retry-After", "5")
		http.Error(w, "too many subtitle jobs queued, please retry later", http.StatusTooManyRequests)
		return
	}
	slotHeld := true
	defer func() {
		if slotHeld {
			svc.releaseQueueSlot()
		}
	}()

	var (
		inputPath    string
		cleanupInput bool
		err          error
	)
	if isJSONMode {
		inputPath, err = svc.copyFromSandbox(davPath)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		cleanupInput = true
	} else {
		ext := safeTempExt(r.URL.Query().Get("filename"), ".m4a")
		tmpFile, err := os.CreateTemp("", "anmusic-sub-upload-*"+ext)
		if err != nil {
			http.Error(w, "cannot allocate temp file", http.StatusInternalServerError)
			return
		}
		n, copyErr := io.Copy(tmpFile, io.LimitReader(r.Body, maxAudioUploadSize+1))
		closeErr := tmpFile.Close()
		if copyErr != nil || closeErr != nil || n == 0 || n > maxAudioUploadSize {
			_ = os.Remove(tmpFile.Name())
			if n > maxAudioUploadSize {
				http.Error(w, "upload too large", http.StatusRequestEntityTooLarge)
			} else {
				http.Error(w, "empty or unreadable audio stream", http.StatusBadRequest)
			}
			return
		}
		inputPath = tmpFile.Name()
		cleanupInput = true
	}

	job := &subtitleJob{
		JobID:       randomJobID(),
		Status:      "queued",
		Stage:       "已加入电脑端字幕队列…",
		Progress:    0.05,
		UpdatedAtMs: time.Now().UnixMilli(),
	}
	snap := *job
	svc.putJob(job)
	slotHeld = false // Transferred to background goroutine
	go svc.runJob(job, inputPath, cleanupInput, normKey, lang, translateToZh, force)
	writeJSON(w, http.StatusAccepted, snap)
}

func safeTempExt(filename, fallback string) string {
	ext := strings.ToLower(filepath.Ext(filename))
	if len(ext) < 2 || len(ext) > 8 || ext[0] != '.' {
		return fallback
	}
	for _, r := range ext[1:] {
		if !((r >= 'a' && r <= 'z') || (r >= '0' && r <= '9')) {
			return fallback
		}
	}
	return ext
}

// decodeDavPath decodes each URL-encoded path segment exactly once and rejects unsafe segments.
func decodeDavPath(raw string) (string, error) {
	trimmed := strings.TrimSpace(raw)
	if !strings.HasPrefix(trimmed, "/") || strings.ContainsRune(trimmed, '\\') {
		return "", errors.New("invalid davPath")
	}
	rawParts := strings.Split(trimmed[1:], "/")
	if len(rawParts) < 2 {
		return "", errors.New("invalid davPath")
	}
	decodedParts := make([]string, 0, len(rawParts))
	for _, seg := range rawParts {
		if seg == "" {
			continue
		}
		unescaped, err := url.PathUnescape(seg)
		if err != nil {
			return "", errors.New("invalid davPath encoding")
		}
		if unescaped == "" || unescaped == "." || unescaped == ".." ||
			strings.ContainsAny(unescaped, `/\`) || strings.IndexFunc(unescaped, unicode.IsControl) >= 0 {
			return "", errors.New("invalid davPath")
		}
		decodedParts = append(decodedParts, unescaped)
	}
	if len(decodedParts) < 2 {
		return "", errors.New("invalid davPath")
	}
	decoded := "/" + strings.Join(decodedParts, "/")
	if !validPath(decoded) {
		return "", errors.New("invalid davPath")
	}
	return decoded, nil
}

func (svc *subtitleService) verifySandboxFile(decodedDavPath string) error {
	if svc.store == nil {
		return errors.New("shared folders unavailable")
	}
	alias, sub, ok := strings.Cut(decodedDavPath[1:], "/")
	if !ok || alias == "" || sub == "" {
		return errors.New("invalid davPath")
	}
	box := svc.store.acquire(alias)
	if box == nil {
		return errors.New("shared folder not found")
	}
	defer box.release()
	_, info, status := box.lookup("/" + sub)
	if status != http.StatusOK || info == nil || info.IsDir() {
		return errors.New("media file not found in shared folder")
	}
	return nil
}

func (svc *subtitleService) copyFromSandbox(decodedDavPath string) (string, error) {
	if svc.store == nil {
		return "", errors.New("shared folders unavailable")
	}
	alias, sub, ok := strings.Cut(decodedDavPath[1:], "/")
	if !ok || alias == "" || sub == "" {
		return "", errors.New("invalid davPath")
	}
	box := svc.store.acquire(alias)
	if box == nil {
		return "", errors.New("shared folder not found")
	}
	defer box.release()
	rel, info, status := box.lookup("/" + sub)
	if status != http.StatusOK || info == nil || info.IsDir() {
		return "", errors.New("media file not found in shared folder")
	}
	src, err := box.root.Open(rel)
	if err != nil {
		return "", errors.New("cannot open media file")
	}
	defer src.Close()
	ext := safeTempExt(info.Name(), ".mp4")
	tmp, err := os.CreateTemp("", "anmusic-sub-dav-*"+ext)
	if err != nil {
		return "", err
	}
	if _, err := io.Copy(tmp, src); err != nil {
		_ = tmp.Close()
		_ = os.Remove(tmp.Name())
		return "", err
	}
	if err := tmp.Close(); err != nil {
		_ = os.Remove(tmp.Name())
		return "", err
	}
	return tmp.Name(), nil
}

func (svc *subtitleService) runJob(job *subtitleJob, inputPath string, cleanupInput bool, normKey, lang string, translateToZh, force bool) {
	defer svc.releaseQueueSlot()
	if cleanupInput {
		defer os.Remove(inputPath)
	}
	svc.workSem <- struct{}{}
	defer func() { <-svc.workSem }()

	update := func(status, stage string, progress float64) {
		svc.mu.Lock()
		job.Status = status
		job.Stage = stage
		job.Progress = progress
		job.UpdatedAtMs = time.Now().UnixMilli()
		svc.mu.Unlock()
	}
	fail := func(msg string) {
		svc.mu.Lock()
		job.Status = "error"
		job.Stage = "生成失败"
		job.Error = msg
		job.UpdatedAtMs = time.Now().UnixMilli()
		svc.mu.Unlock()
	}

	var rawSrt string
	detectedLang := lang
	if !force && normKey != "" {
		if existingRaw, existingLang, ok := svc.readRawCache(normKey, lang); ok {
			if len(parseSrtCues(existingRaw)) > 0 {
				rawSrt = existingRaw
				if existingLang != "" {
					detectedLang = existingLang
				}
			}
		}
	}

	if rawSrt == "" {
		ffmpegPath := svc.resolveFFmpeg()
		if ffmpegPath == "" {
			fail("电脑端未检测到 ffmpeg，请先安装 ffmpeg")
			return
		}
		asrTemplate := svc.resolveAsrCommand()
		if asrTemplate == "" {
			fail("电脑端未配置 TinyASR 执行程序（请将 tinyasr-cli 放入 AnMusicShare/bin/ 或使用 --asr-cmd 配置）")
			return
		}

		update("extracting", "正在电脑端提取 16kHz 音轨…", 0.15)
		wavFile, err := os.CreateTemp("", "anmusic-sub-16k-*.wav")
		if err != nil {
			fail("创建临时音频文件失败")
			return
		}
		wavPath := wavFile.Name()
		_ = wavFile.Close()
		defer os.Remove(wavPath)

		ctx, cancel := context.WithTimeout(context.Background(), 30*time.Minute)
		defer cancel()
		ffCmd := exec.CommandContext(ctx, ffmpegPath, "-y", "-i", inputPath, "-vn", "-ac", "1", "-ar", "16000", "-f", "wav", wavPath)
		if out, err := ffCmd.CombinedOutput(); err != nil {
			fail("ffmpeg 提取音轨失败：" + trimErrOutput(string(out), err))
			return
		}

		update("transcribing", "正在使用 TinyASR 语音识别…", 0.35)
		outFile, err := os.CreateTemp("", "anmusic-sub-asr-*.srt")
		if err != nil {
			fail("创建临时字幕文件失败")
			return
		}
		outPath := outFile.Name()
		_ = outFile.Close()
		defer os.Remove(outPath)

		stdout, err := runAsrCommand(ctx, asrTemplate, wavPath, lang, outPath)
		if err != nil {
			fail("TinyASR 识别失败：" + trimErrOutput(stdout, err))
			return
		}
		rawBytes, err := os.ReadFile(outPath)
		if err != nil || len(bytes.TrimSpace(rawBytes)) == 0 {
			fail("TinyASR 未产出有效字幕文件")
			return
		}
		rawSrt = string(rawBytes)
		if lang == "auto" {
			detectedLang = guessLangFromSrt(rawSrt)
		}
	}

	rawCues := parseSrtCues(rawSrt)
	if len(rawCues) == 0 {
		fail("语音识别未提取到有效字幕时间轴")
		return
	}
	normalizedRaw := formatSrtCues(rawCues)
	if normKey != "" {
		if force {
			svc.invalidateDerivedCache(normKey)
		}
		if err := svc.writeRawCache(normKey, detectedLang, normalizedRaw); err != nil {
			fail("保存原文字幕缓存失败：" + err.Error())
			return
		}
	}

	finalSrt := normalizedRaw
	didTranslate := false
	if translateToZh && detectedLang != "zh" {
		ollamaOK, model := svc.probeOllama(context.Background())
		if !ollamaOK || model == "" {
			fail("日语原文已识别并缓存，但无法连接局域网 Ollama (" + svc.cfg.OllamaURL + ")")
			return
		}
		update("translating", fmt.Sprintf("正在使用 Ollama (%s) 翻译为中文…", model), 0.60)
		translatedCues, err := svc.translateCuesWithOllama(context.Background(), model, rawCues, func(done, total int) {
			frac := 0.60 + 0.38*(float64(done)/float64(max(1, total)))
			update("translating", fmt.Sprintf("正在使用 Ollama (%s) 翻译字幕 (%d/%d)…", model, done, total), frac)
		})
		if err != nil {
			fail("Ollama 翻译失败（日语原文已保留缓存）：" + err.Error())
			return
		}
		finalSrt = formatSrtCues(translatedCues)
		didTranslate = true
	}

	if normKey != "" && didTranslate {
		if err := svc.writeTranslatedZhCache(normKey, detectedLang, finalSrt); err != nil {
			fail("保存译文字幕缓存失败：" + err.Error())
			return
		}
	}

	svc.mu.Lock()
	job.Status = "done"
	job.Stage = "字幕生成完成"
	job.Progress = 1.0
	job.DetectedLang = detectedLang
	job.CueCount = len(rawCues)
	job.resultSrt = finalSrt
	job.rawSrt = normalizedRaw
	job.UpdatedAtMs = time.Now().UnixMilli()
	svc.mu.Unlock()
}

func (svc *subtitleService) handleGetJob(w http.ResponseWriter, r *http.Request, jobID string) {
	svc.mu.RLock()
	job, ok := svc.jobs[jobID]
	var snap subtitleJob
	if ok {
		snap = *job
	}
	svc.mu.RUnlock()
	if !ok {
		http.NotFound(w, r)
		return
	}
	writeJSON(w, http.StatusOK, snap)
}

func (svc *subtitleService) handleGetJobResult(w http.ResponseWriter, r *http.Request, jobID string) {
	svc.mu.RLock()
	job, ok := svc.jobs[jobID]
	var status, srt, raw, lang string
	var cues int
	if ok {
		status = job.Status
		srt = job.resultSrt
		raw = job.rawSrt
		lang = job.DetectedLang
		cues = job.CueCount
	}
	svc.mu.RUnlock()
	if !ok {
		http.NotFound(w, r)
		return
	}
	if status != "done" {
		http.Error(w, "job not completed", http.StatusConflict)
		return
	}
	payload := srt
	if r.URL.Query().Get("kind") == "raw" && raw != "" {
		payload = raw
	}
	w.Header().Set("Content-Type", "application/x-subrip; charset=utf-8")
	w.Header().Set("X-AnMusic-Subtitle-Lang", lang)
	w.Header().Set("X-AnMusic-Subtitle-Cues", strconv.Itoa(cues))
	_, _ = io.WriteString(w, payload)
}

func (svc *subtitleService) handleTranslateSrt(w http.ResponseWriter, r *http.Request) {
	rc := http.NewResponseController(w)
	_ = rc.SetReadDeadline(time.Now().Add(5 * time.Minute))
	_ = rc.SetWriteDeadline(time.Now().Add(5 * time.Minute))

	rawBytes, err := io.ReadAll(io.LimitReader(r.Body, maxSrtBodySize+1))
	if err != nil || len(rawBytes) == 0 || len(rawBytes) > maxSrtBodySize {
		http.Error(w, "invalid srt payload", http.StatusBadRequest)
		return
	}
	cues := parseSrtCues(string(rawBytes))
	if len(cues) == 0 {
		http.Error(w, "no valid srt cues found", http.StatusBadRequest)
		return
	}
	ollamaOK, model := svc.probeOllama(r.Context())
	if !ollamaOK || model == "" {
		http.Error(w, "ollama unavailable", http.StatusServiceUnavailable)
		return
	}
	translated, err := svc.translateCuesWithOllama(r.Context(), model, cues, nil)
	if err != nil {
		http.Error(w, "translation failed: "+err.Error(), http.StatusBadGateway)
		return
	}
	w.Header().Set("Content-Type", "application/x-subrip; charset=utf-8")
	w.Header().Set("X-AnMusic-Subtitle-Model", model)
	_, _ = io.WriteString(w, formatSrtCues(translated))
}

func (svc *subtitleService) tryAcquireQueueSlot() bool {
	svc.mu.Lock()
	defer svc.mu.Unlock()
	if svc.activeIn >= maxQueuedJobs {
		return false
	}
	svc.activeIn++
	return true
}

func (svc *subtitleService) releaseQueueSlot() {
	svc.mu.Lock()
	defer svc.mu.Unlock()
	if svc.activeIn > 0 {
		svc.activeIn--
	}
}

func (svc *subtitleService) putJob(job *subtitleJob) {
	svc.mu.Lock()
	defer svc.mu.Unlock()
	svc.jobs[job.JobID] = job
	svc.jobList = append(svc.jobList, job.JobID)
	// Only evict terminal jobs so active/queued jobs are never evicted from status tracking.
	if len(svc.jobList) > maxRetainedJobs {
		kept := svc.jobList[:0]
		excess := len(svc.jobList) - maxRetainedJobs
		for _, id := range svc.jobList {
			if excess > 0 && id != job.JobID {
				if existing := svc.jobs[id]; existing != nil && existing.isTerminal() {
					delete(svc.jobs, id)
					excess--
					continue
				}
			}
			kept = append(kept, id)
		}
		svc.jobList = kept
	}
}

// ==================== Disk Cache ====================

func normalizeCacheKey(raw string) string {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return ""
	}
	sum := sha256.Sum256([]byte(strings.ToUpper(raw)))
	return hex.EncodeToString(sum[:12])
}

func (svc *subtitleService) cacheDirFor(normKey string) string {
	if svc.cfg.CacheDir == "" || normKey == "" {
		return ""
	}
	return filepath.Join(svc.cfg.CacheDir, normKey)
}

func (svc *subtitleService) readCache(normKey, requestedLang string, translateToZh bool) (string, string, string, bool) {
	dir := svc.cacheDirFor(normKey)
	if dir == "" {
		return "", "", "", false
	}
	raw, rawLang, hasRaw := svc.readRawCache(normKey, requestedLang)
	// Chinese requested directly
	if requestedLang == "zh" {
		if hasRaw && rawLang == "zh" && len(parseSrtCues(raw)) > 0 {
			return raw, raw, "zh", true
		}
		return "", "", "", false
	}
	// Non-Chinese or auto with translation requested
	if translateToZh {
		if b, err := os.ReadFile(filepath.Join(dir, "translated_zh.srt")); err == nil && len(parseSrtCues(string(b))) > 0 {
			lang := rawLang
			if lang == "" {
				lang = requestedLang
			}
			return string(b), raw, lang, true
		}
		if requestedLang == "auto" && hasRaw && rawLang == "zh" && len(parseSrtCues(raw)) > 0 {
			return raw, raw, "zh", true
		}
		return "", "", "", false
	}
	// Raw mode (translateToZh == false): return strictly the raw cache for requestedLang
	if hasRaw && len(parseSrtCues(raw)) > 0 {
		return raw, raw, rawLang, true
	}
	return "", "", "", false
}

func (svc *subtitleService) readRawCache(normKey, requestedLang string) (string, string, bool) {
	dir := svc.cacheDirFor(normKey)
	if dir == "" {
		return "", "", false
	}
	langs := []string{requestedLang}
	if requestedLang == "auto" {
		langs = []string{"ja", "zh"}
	}
	for _, l := range langs {
		if b, err := os.ReadFile(filepath.Join(dir, "raw_"+l+".srt")); err == nil && len(parseSrtCues(string(b))) > 0 {
			return string(b), l, true
		}
	}
	return "", "", false
}

func (svc *subtitleService) invalidateDerivedCache(normKey string) {
	dir := svc.cacheDirFor(normKey)
	if dir == "" {
		return
	}
	_ = os.Remove(filepath.Join(dir, "translated_zh.srt"))
}

func (svc *subtitleService) writeRawCache(normKey, lang, content string) error {
	dir := svc.cacheDirFor(normKey)
	if dir == "" {
		return nil
	}
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	return atomicWriteSubtitleFile(filepath.Join(dir, "raw_"+lang+".srt"), []byte(content))
}

func (svc *subtitleService) writeTranslatedZhCache(normKey, lang, content string) error {
	dir := svc.cacheDirFor(normKey)
	if dir == "" {
		return nil
	}
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	if err := atomicWriteSubtitleFile(filepath.Join(dir, "translated_zh.srt"), []byte(content)); err != nil {
		return err
	}
	meta, _ := json.Marshal(map[string]any{
		"lang":        lang,
		"updatedAtMs": time.Now().UnixMilli(),
	})
	_ = atomicWriteSubtitleFile(filepath.Join(dir, "meta.json"), meta)
	return nil
}

func atomicWriteSubtitleFile(target string, data []byte) error {
	dir := filepath.Dir(target)
	tmp, err := os.CreateTemp(dir, ".sub-*")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	defer os.Remove(tmpName)
	if _, err = tmp.Write(data); err == nil {
		err = tmp.Sync()
	}
	closeErr := tmp.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return renameWithRetry(func() error { return os.Rename(tmpName, target) })
}

// ==================== SRT Helpers ====================

type srtCue struct {
	Start string
	End   string
	Text  string
}

var (
	srtTsRegex      = regexp.MustCompile(`^\s*(\d{1,2})[:：](\d{2})[:：](\d{2})[,.，](\d{1,3})\s*[-–—]{1,2}>\s*(\d{1,2})[:：](\d{2})[:：](\d{2})[,.，](\d{1,3})`)
	kanaRegex       = regexp.MustCompile(`[\x{3040}-\x{30FF}]`)
	thinkBlockRegex = regexp.MustCompile(`(?s)<think>.*?</think>`)
	numberedRegex   = regexp.MustCompile(`^\s*\[(\d+)\]\s*(.+)$`)
)

func parseSrtCues(raw string) []srtCue {
	raw = strings.TrimPrefix(raw, "\uFEFF")
	raw = strings.ReplaceAll(raw, "\r\n", "\n")
	raw = strings.ReplaceAll(raw, "\r", "\n")
	lines := strings.Split(raw, "\n")
	var cues []srtCue
	for i := 0; i < len(lines); i++ {
		m := srtTsRegex.FindStringSubmatch(strings.TrimSpace(lines[i]))
		if m == nil {
			continue
		}
		start := normalizeTsParts(m[1], m[2], m[3], m[4])
		end := normalizeTsParts(m[5], m[6], m[7], m[8])
		i++
		var textLines []string
		for i < len(lines) {
			l := strings.TrimSpace(lines[i])
			if l == "" {
				break
			}
			if srtTsRegex.MatchString(l) {
				i--
				break
			}
			textLines = append(textLines, l)
			i++
		}
		if len(textLines) > 0 {
			cues = append(cues, srtCue{Start: start, End: end, Text: strings.Join(textLines, "\n")})
		}
	}
	return cues
}

func normalizeTsParts(h, m, s, ms string) string {
	hi, _ := strconv.Atoi(h)
	for len(ms) < 3 {
		ms += "0"
	}
	if len(ms) > 3 {
		ms = ms[:3]
	}
	return fmt.Sprintf("%02d:%s:%s,%s", hi, m, s, ms)
}

func formatSrtCues(cues []srtCue) string {
	var sb strings.Builder
	for i, c := range cues {
		sb.WriteString(strconv.Itoa(i + 1))
		sb.WriteByte('\n')
		sb.WriteString(c.Start)
		sb.WriteString(" --> ")
		sb.WriteString(c.End)
		sb.WriteByte('\n')
		sb.WriteString(c.Text)
		sb.WriteString("\n\n")
	}
	return sb.String()
}

func guessLangFromSrt(srt string) string {
	if len(kanaRegex.FindAllString(srt, 12)) >= 6 {
		return "ja"
	}
	return "zh"
}

// ==================== Ollama Batch Translation ====================

func (svc *subtitleService) translateCuesWithOllama(
	ctx context.Context,
	model string,
	cues []srtCue,
	onProgress func(done, total int),
) ([]srtCue, error) {
	out := make([]srtCue, len(cues))
	copy(out, cues)

	for start := 0; start < len(cues); start += ollamaBatchSize {
		end := min(start+ollamaBatchSize, len(cues))
		batch := cues[start:end]
		translated, err := svc.translateBatchStrict(ctx, model, batch)
		if err != nil {
			return nil, fmt.Errorf("第 %d-%d 条翻译不完整: %w", start+1, end, err)
		}
		for i, text := range translated {
			out[start+i].Text = strings.TrimSpace(text)
		}
		if onProgress != nil {
			onProgress(end, len(cues))
		}
	}
	return out, nil
}

func (svc *subtitleService) translateBatchStrict(ctx context.Context, model string, batch []srtCue) ([]string, error) {
	raw, err := svc.callOllamaBatch(ctx, model, batch)
	if err != nil {
		return nil, err
	}
	parsed, missing, hasDup := parseNumberedTranslationsStrict(raw, len(batch))
	if !hasDup && len(missing) == 0 {
		return parsed, nil
	}
	// Retry missing entries individually (or whole batch if duplicates corrupted mapping)
	retryIndices := missing
	if hasDup {
		retryIndices = make([]int, len(batch))
		for i := range batch {
			retryIndices[i] = i
		}
	}
	for _, idx := range retryIndices {
		singleRaw, err := svc.callOllamaBatch(ctx, model, []srtCue{batch[idx]})
		if err != nil {
			return nil, err
		}
		singleParsed, singleMissing, singleDup := parseNumberedTranslationsStrict(singleRaw, 1)
		if singleDup || len(singleMissing) > 0 {
			// Accept a clean single-line response if the model omitted [1] for a 1-item retry
			cleaned := strings.TrimSpace(thinkBlockRegex.ReplaceAllString(singleRaw, ""))
			if cleaned != "" && !strings.Contains(cleaned, "\n") && !strings.HasPrefix(cleaned, "[") {
				parsed[idx] = cleaned
				continue
			}
			return nil, fmt.Errorf("条目 %d 缺失或格式异常", idx+1)
		}
		parsed[idx] = singleParsed[0]
	}
	for i, val := range parsed {
		if strings.TrimSpace(val) == "" {
			return nil, fmt.Errorf("条目 %d 译文为空", i+1)
		}
	}
	return parsed, nil
}

func (svc *subtitleService) callOllamaBatch(ctx context.Context, model string, batch []srtCue) (string, error) {
	var prompt strings.Builder
	prompt.WriteString("将以下视频日语字幕逐条翻译为自然、口语化的简体中文。\n")
	prompt.WriteString("要求：\n1. 严格保留每条开头的编号格式 [1] [2] ...，不要合并、省略或重复任何条目，不要添加任何解释。\n2. 结合前后句语境自然翻译。\n\n")
	for i, c := range batch {
		flat := strings.ReplaceAll(c.Text, "\n", " ")
		fmt.Fprintf(&prompt, "[%d] %s\n", i+1, flat)
	}

	reqPayload := map[string]any{
		"model":  model,
		"stream": false,
		"think":  false,
		"options": map[string]any{
			"temperature": 0.2,
		},
		"messages": []map[string]string{
			{"role": "system", "content": "你是专业的影视字幕日译中译者，只输出编号对应的简体中文译文，不要输出多余说明。"},
			{"role": "user", "content": prompt.String()},
		},
	}
	bodyBytes, _ := json.Marshal(reqPayload)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, svc.cfg.OllamaURL+"/api/chat", bytes.NewReader(bodyBytes))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := svc.client.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		errBody, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
		return "", fmt.Errorf("HTTP %d: %s", resp.StatusCode, strings.TrimSpace(string(errBody)))
	}
	var parsed struct {
		Message struct {
			Content string `json:"content"`
		} `json:"message"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 2<<20)).Decode(&parsed); err != nil {
		return "", err
	}
	return parsed.Message.Content, nil
}

// parseNumberedTranslationsStrict parses [1]..[count] lines strictly, reporting missing indices and duplicate IDs.
func parseNumberedTranslationsStrict(raw string, count int) ([]string, []int, bool) {
	cleaned := thinkBlockRegex.ReplaceAllString(raw, "")
	results := make([]string, count)
	seen := make([]bool, count)
	hasDup := false

	for _, line := range strings.Split(strings.ReplaceAll(cleaned, "\r\n", "\n"), "\n") {
		m := numberedRegex.FindStringSubmatch(line)
		if m == nil {
			continue
		}
		idx, err := strconv.Atoi(m[1])
		if err != nil || idx < 1 || idx > count {
			continue
		}
		val := strings.TrimSpace(m[2])
		if val == "" {
			continue
		}
		if seen[idx-1] {
			hasDup = true
			continue
		}
		seen[idx-1] = true
		results[idx-1] = val
	}
	var missing []int
	for i := 0; i < count; i++ {
		if !seen[i] || strings.TrimSpace(results[i]) == "" {
			missing = append(missing, i)
		}
	}
	return results, missing, hasDup
}

// ==================== External ASR Command Runner ====================

func runAsrCommand(ctx context.Context, template, audioPath, lang, outPath string) (string, error) {
	args := splitCommandArgs(template)
	if len(args) == 0 {
		return "", errors.New("empty asr command")
	}
	for i, a := range args {
		a = strings.ReplaceAll(a, "{audio}", audioPath)
		a = strings.ReplaceAll(a, "{lang}", lang)
		a = strings.ReplaceAll(a, "{out}", outPath)
		args[i] = a
	}
	cmd := exec.CommandContext(ctx, args[0], args[1:]...)
	out, err := cmd.CombinedOutput()
	return string(out), err
}

func splitCommandArgs(cmd string) []string {
	var args []string
	var cur strings.Builder
	var quote rune
	inToken := false
	for _, r := range cmd {
		switch {
		case quote != 0:
			if r == quote {
				quote = 0
			} else {
				cur.WriteRune(r)
			}
		case r == '"' || r == '\'':
			quote = r
			inToken = true
		case r == ' ' || r == '\t':
			if inToken {
				args = append(args, cur.String())
				cur.Reset()
				inToken = false
			}
		default:
			cur.WriteRune(r)
			inToken = true
		}
	}
	if inToken {
		args = append(args, cur.String())
	}
	return args
}

func randomJobID() string {
	var b [8]byte
	_, _ = rand.Read(b[:])
	return hex.EncodeToString(b[:])
}

func trimErrOutput(out string, err error) string {
	s := strings.TrimSpace(out)
	if s == "" && err != nil {
		return err.Error()
	}
	if len(s) > 240 {
		s = s[len(s)-240:]
	}
	return s
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
