package main

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestSubtitleHelpers(t *testing.T) {
	if got := pickPreferredOllamaModel([]string{"qwen3-embedding:0.6b", "qwen3:1.7b", "qwen3:8b"}); got != "qwen3:8b" {
		t.Fatalf("preferred model = %q, want qwen3:8b", got)
	}
	raw := "1\n00：00：01.500-> 00：00：04.250\nおはようございます\n\n2\n00:00:05,000 --> 00:00:08,000\nありがとう\n"
	cues := parseSrtCues(raw)
	if len(cues) != 2 || cues[0].Start != "00:00:01,500" || cues[0].End != "00:00:04,250" {
		t.Fatalf("unexpected cues: %+v", cues)
	}
	if lang := guessLangFromSrt(raw); lang != "ja" {
		t.Fatalf("guessLang = %q, want ja", lang)
	}

	// H5: strict numbered parsing detects missing and duplicate items
	translated, missing, dup := parseNumberedTranslationsStrict("<think>internal</think>\n[1] 早上好\n[2] 谢谢你\n", 2)
	if dup || len(missing) != 0 || translated[0] != "早上好" || translated[1] != "谢谢你" {
		t.Fatalf("unexpected strict parse: %v %v %v", translated, missing, dup)
	}
	_, missing2, _ := parseNumberedTranslationsStrict("[1] 早上好\n", 2)
	if len(missing2) != 1 || missing2[0] != 1 {
		t.Fatalf("expected missing index 1, got %v", missing2)
	}
	_, _, dup2 := parseNumberedTranslationsStrict("[1] A\n[1] B\n[2] C\n", 2)
	if !dup2 {
		t.Fatalf("expected duplicate flag")
	}

	// H2: decodeDavPath decodes URL-encoded Chinese + spaces once and rejects traversal
	dec, err := decodeDavPath("/videos/%E8%A7%86%E9%A2%91%201.mp4")
	if err != nil || dec != "/videos/视频 1.mp4" {
		t.Fatalf("decodeDavPath = %q, %v", dec, err)
	}
	for _, bad := range []string{"/videos/%2e%2e/secret.mp4", "/videos/a%2fb.mp4", "/videos/..\\a.mp4", "/onlyone"} {
		if _, err := decodeDavPath(bad); err == nil {
			t.Fatalf("expected error for unsafe davPath %q", bad)
		}
	}
}

func TestSubtitleEndToEndAndRegressions(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("shell script stub test runs on unix")
	}

	var ollamaCalls atomic.Int32
	var failOllamaMode atomic.Int32 // 0=normal, 1=return empty on retry
	ollama := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/api/tags":
			_, _ = io.WriteString(w, `{"models":[{"name":"qwen3-embedding:0.6b"},{"name":"qwen3:8b"}]}`)
		case "/api/chat":
			ollamaCalls.Add(1)
			mode := failOllamaMode.Load()
			if mode == 1 {
				bodyBytes, _ := io.ReadAll(r.Body)
				bodyStr := string(bodyBytes)
				// Drop line 2 on 2-item batch, and return empty on single-line retry
				if strings.Contains(bodyStr, "おはようございます") && strings.Contains(bodyStr, "どうぞ入ってください") {
					_, _ = io.WriteString(w, `{"message":{"content":"[1] 仅第一句\n"}}`)
				} else {
					_, _ = io.WriteString(w, `{"message":{"content":""}}`)
				}
				return
			}
			_, _ = io.WriteString(w, `{"message":{"content":"<think>check</think>\n[1] 早上好。\n[2] 请进吧。\n"}}`)
		default:
			http.NotFound(w, r)
		}
	}))
	defer ollama.Close()

	binDir := t.TempDir()
	fakeFFmpeg := filepath.Join(binDir, "fake-ffmpeg.sh")
	if err := os.WriteFile(fakeFFmpeg, []byte("#!/bin/sh\nout=\"\"\nfor a in \"$@\"; do out=\"$a\"; done\nprintf 'RIFFfakewav' > \"$out\"\n"), 0700); err != nil {
		t.Fatal(err)
	}

	asrCounterFile := filepath.Join(binDir, "asr.count")
	fakeAsr := filepath.Join(binDir, "fake-asr.sh")
	asrScript := `#!/bin/sh
echo 1 >> "` + asrCounterFile + `"
out=""
while [ $# -gt 0 ]; do
  if [ "$1" = "--out" ]; then out="$2"; shift 2; continue; fi
  shift
done
cat > "$out" <<'EOF'
1
00:00:01,000 --> 00:00:03,500
おはようございます

2
00:00:04,000 --> 00:00:06,200
どうぞ入ってください
EOF
`
	if err := os.WriteFile(fakeAsr, []byte(asrScript), 0700); err != nil {
		t.Fatal(err)
	}

	mediaDir := t.TempDir()
	writeFixture(t, filepath.Join(mediaDir, "LULU-305.mp4"))
	writeFixture(t, filepath.Join(mediaDir, "视频 1.mp4"))

	store := folderShare(t, mediaDir).shareStore
	if err := store.rename(store.folders()[0].Name, "videos"); err != nil {
		t.Fatal(err)
	}
	cacheRoot := filepath.Join(t.TempDir(), "subtitles")
	sh := newShareWithSubtitles(store, "test", subtitleConfig{
		CacheDir:   cacheRoot,
		OllamaURL:  ollama.URL,
		AsrCommand: `"` + fakeAsr + `" --audio {audio} --lang {lang} --out {out}`,
		FFmpegPath: fakeFFmpeg,
	})
	srv := httptest.NewServer(sh)
	defer srv.Close()

	// 1. Auth required
	unauthRes, err := http.Get(srv.URL + "/_anmusic/subtitles/capabilities")
	if err != nil {
		t.Fatal(err)
	}
	unauthRes.Body.Close()
	if unauthRes.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 without auth, got %d", unauthRes.StatusCode)
	}

	// 2. H2 regression: URL-encoded Chinese + space davPath succeeds
	encJobReq, _ := http.NewRequest("POST", srv.URL+"/_anmusic/subtitles/jobs", bytes.NewBufferString(
		`{"davPath":"/videos/%E8%A7%86%E9%A2%91%201.mp4","lang":"ja","translateToZh":false,"cacheKey":"CN-SPACE-1"}`,
	))
	encJobReq.Header.Set("Content-Type", "application/json")
	encJobReq.SetBasicAuth("anmusic", "test")
	encResp, err := http.DefaultClient.Do(encJobReq)
	if err != nil {
		t.Fatal(err)
	}
	var rawJaJob subtitleJob
	_ = json.NewDecoder(encResp.Body).Decode(&rawJaJob)
	encResp.Body.Close()
	if encResp.StatusCode != http.StatusAccepted {
		t.Fatalf("expected 202 for URL-encoded Chinese davPath, got %d", encResp.StatusCode)
	}
	finalRaw := pollSubtitleJob(t, srv.URL, rawJaJob.JobID)
	if finalRaw.Status != "done" || finalRaw.CueCount != 2 {
		t.Fatalf("raw ja job failed: %+v", finalRaw)
	}

	// 3. H4 regression: translateToZh=false MUST NOT pollute translated_zh.srt cache
	if _, err := os.Stat(filepath.Join(cacheRoot, normalizeCacheKey("CN-SPACE-1"), "translated_zh.srt")); !os.IsNotExist(err) {
		t.Fatalf("translateToZh=false unexpectedly wrote translated_zh.srt")
	}
	// Now requesting translateToZh=true reuses raw_ja.srt and runs Ollama translation (not returning raw Japanese as Chinese)
	trJobReq, _ := http.NewRequest("POST", srv.URL+"/_anmusic/subtitles/jobs", bytes.NewBufferString(
		`{"davPath":"/videos/%E8%A7%86%E9%A2%91%201.mp4","lang":"ja","translateToZh":true,"cacheKey":"CN-SPACE-1"}`,
	))
	trJobReq.Header.Set("Content-Type", "application/json")
	trJobReq.SetBasicAuth("anmusic", "test")
	trResp, err := http.DefaultClient.Do(trJobReq)
	if err != nil {
		t.Fatal(err)
	}
	var zhJob subtitleJob
	_ = json.NewDecoder(trResp.Body).Decode(&zhJob)
	trResp.Body.Close()
	if trResp.StatusCode != http.StatusAccepted {
		t.Fatalf("expected 202 to translate cached raw_ja, got %d", trResp.StatusCode)
	}
	finalZh := pollSubtitleJob(t, srv.URL, zhJob.JobID)
	if finalZh.Status != "done" {
		t.Fatalf("translation job failed: %+v", finalZh)
	}
	_, zhSrt := request(t, srv.URL, "GET", "/_anmusic/subtitles/jobs/"+zhJob.JobID+"/result", "", "", 200)
	if !strings.Contains(zhSrt, "早上好。") || !strings.Contains(zhSrt, "请进吧。") {
		t.Fatalf("unexpected zh srt: %s", zhSrt)
	}
	// ASR should still have run only once because raw_ja.srt was reused
	countBytes, _ := os.ReadFile(asrCounterFile)
	if len(strings.Fields(string(countBytes))) != 1 {
		t.Fatalf("expected ASR called once, got %q", string(countBytes))
	}

	// 4. H4 regression: corrupted 0-cue cache must NOT return done with 0 cues
	corruptKey := normalizeCacheKey("CORRUPT-1")
	_ = os.MkdirAll(filepath.Join(cacheRoot, corruptKey), 0700)
	_ = os.WriteFile(filepath.Join(cacheRoot, corruptKey, "translated_zh.srt"), []byte("not a valid srt"), 0600)
	if _, _, _, ok := sh.subtitles.readCache(corruptKey, "ja", true); ok {
		t.Fatalf("corrupted cache should not be treated as valid hit")
	}

	// 5. H5 regression: incomplete Ollama response whose retry also fails must error and NOT write translated_zh.srt
	failOllamaMode.Store(1)
	badKey := "DROP-LINE-1"
	badReq, _ := http.NewRequest("POST", srv.URL+"/_anmusic/subtitles/jobs", bytes.NewBufferString(
		`{"davPath":"/videos/LULU-305.mp4","lang":"ja","translateToZh":true,"cacheKey":"`+badKey+`"}`,
	))
	badReq.Header.Set("Content-Type", "application/json")
	badReq.SetBasicAuth("anmusic", "test")
	badResp, err := http.DefaultClient.Do(badReq)
	if err != nil {
		t.Fatal(err)
	}
	var badJob subtitleJob
	_ = json.NewDecoder(badResp.Body).Decode(&badJob)
	badResp.Body.Close()
	badFinal := pollSubtitleJob(t, srv.URL, badJob.JobID)
	if badFinal.Status != "error" {
		t.Fatalf("expected error on incomplete Ollama batch, got %+v", badFinal)
	}
	if _, err := os.Stat(filepath.Join(cacheRoot, normalizeCacheKey(badKey), "translated_zh.srt")); !os.IsNotExist(err) {
		t.Fatalf("incomplete translation must not be cached as translated_zh.srt")
	}
	failOllamaMode.Store(0)

	// 6. H3 regression: active jobs are never evicted when >64 terminal jobs accumulate
	active := &subtitleJob{JobID: "active-job-keep", Status: "running", Stage: "busy"}
	sh.subtitles.putJob(active)
	for i := 0; i < maxRetainedJobs+10; i++ {
		sh.subtitles.putJob(&subtitleJob{JobID: "done-" + strconv.Itoa(i), Status: "done"})
	}
	sh.subtitles.mu.RLock()
	_, stillPresent := sh.subtitles.jobs["active-job-keep"]
	sh.subtitles.mu.RUnlock()
	if !stillPresent {
		t.Fatalf("active job was evicted by terminal jobs")
	}
}

func pollSubtitleJob(t *testing.T, baseURL, jobID string) subtitleJob {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	var snap subtitleJob
	for time.Now().Before(deadline) {
		_, body := request(t, baseURL, "GET", "/_anmusic/subtitles/jobs/"+jobID, "", "", 200)
		if err := json.Unmarshal([]byte(body), &snap); err != nil {
			t.Fatal(err)
		}
		if snap.Status == "done" || snap.Status == "error" {
			return snap
		}
		time.Sleep(30 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for job %s: %+v", jobID, snap)
	return snap
}
