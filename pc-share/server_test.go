package main

import (
	"encoding/xml"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func writeFixture(t *testing.T, name string) {
	t.Helper()
	if err := os.WriteFile(name, []byte("0123456789"), 0600); err != nil {
		t.Fatal(err)
	}
}
func testShare(t *testing.T, dir string) *share {
	t.Helper()
	s := folderShare(t, dir)
	if err := s.rename(s.folders()[0].Name, "media"); err != nil {
		t.Fatal(err)
	}
	return s
}

func request(t *testing.T, server, method, p, depth, byteRange string, want int) (http.Header, string) {
	t.Helper()
	r, err := http.NewRequest(method, server+p, nil)
	if err != nil {
		t.Fatal(err)
	}
	r.SetBasicAuth("anmusic", "test")
	if depth != "" {
		r.Header.Set("Depth", depth)
	}
	if byteRange != "" {
		r.Header.Set("Range", byteRange)
	}
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	b, err := io.ReadAll(res.Body)
	if err != nil {
		t.Fatal(err)
	}
	if res.StatusCode != want {
		t.Errorf("%s %s got %d want %d: %s", method, p, res.StatusCode, want, b)
	}
	return res.Header, string(b)
}

func TestDAV(t *testing.T) {
	dir := t.TempDir()
	const name = "雪 +#%&.MP3"
	for _, n := range []string{name, "photo.heic", "film.mkv", ".hidden.jpg", "private.txt"} {
		writeFixture(t, filepath.Join(dir, n))
	}
	for _, n := range []string{"my albums", ".private"} {
		if err := os.Mkdir(filepath.Join(dir, n), 0700); err != nil {
			t.Fatal(err)
		}
	}
	server := httptest.NewServer(testShare(t, dir))
	defer server.Close()
	h, _ := request(t, server.URL+"/media", "OPTIONS", "/", "", "", 200)
	if h.Get("DAV") != "1" || h.Get("Allow") != "OPTIONS, PROPFIND, GET, HEAD" {
		t.Fatal(h)
	}
	h, body := request(t, server.URL+"/media", "PROPFIND", "/", "1", "", 207)
	if h.Get("Content-Type") != "application/xml; charset=utf-8" || !strings.Contains(body, `<D:multistatus xmlns:D="DAV:">`) {
		t.Fatal(h, body)
	}
	var result struct {
		XMLName xml.Name `xml:"DAV: multistatus"`
		Items   []struct {
			Href     string `xml:"DAV: href"`
			Propstat struct {
				Prop struct {
					Name     string `xml:"DAV: displayname"`
					Type     string `xml:"DAV: getcontenttype"`
					Size     int    `xml:"DAV: getcontentlength"`
					Resource *struct {
						Collection *struct{} `xml:"DAV: collection"`
					} `xml:"DAV: resourcetype"`
				} `xml:"DAV: prop"`
				Status string `xml:"DAV: status"`
			} `xml:"DAV: propstat"`
		} `xml:"DAV: response"`
	}
	if err := xml.Unmarshal([]byte(body), &result); err != nil {
		t.Fatal(err, body)
	}
	expected := map[string]string{
		"/media/":                           "httpd/unix-directory",
		"/media/my%20albums/":               "httpd/unix-directory",
		"/media/photo.heic":                 "image/heic",
		"/media/film.mkv":                   "video/x-matroska",
		"/media/%E9%9B%AA%20%2B%23%25&.MP3": "audio/mpeg",
	}
	for _, v := range result.Items {
		directory := strings.HasSuffix(v.Href, "/")
		p := v.Propstat.Prop
		if v.Propstat.Status != "HTTP/1.1 200 OK" || expected[v.Href] != p.Type || p.Resource == nil || (p.Resource.Collection != nil) != directory || (!directory && p.Size != 10) || (p.Type == "audio/mpeg" && p.Name != name) {
			t.Fatal(v, body)
		}
		delete(expected, v.Href)
	}
	if len(expected) != 0 {
		t.Fatal(expected, body)
	}
	_, body = request(t, server.URL+"/media", "PROPFIND", "/", "0", "", 207)
	if strings.Count(body, "<D:response>") != 1 {
		t.Fatal(body)
	}
	request(t, server.URL+"/media", "PROPFIND", "/", "infinity", "", 403)
	request(t, server.URL+"/media", "GET", "/"+url.PathEscape(name), "", "", 200)
}

func TestRangeAndReadOnly(t *testing.T) {
	dir := t.TempDir()
	writeFixture(t, filepath.Join(dir, "movie.ts"))
	server := httptest.NewServer(testShare(t, dir))
	defer server.Close()
	h, b := request(t, server.URL+"/media", "GET", "/movie.ts", "", "bytes=2-6", 206)
	if b != "23456" || h.Get("Content-Range") != "bytes 2-6/10" || h.Get("Accept-Ranges") != "bytes" || h.Get("X-Content-Type-Options") != "nosniff" || h.Get("Content-Type") != "video/mp2t" {
		t.Fatal(h, b)
	}
	h, b = request(t, server.URL+"/media", "HEAD", "/movie.ts", "", "", 200)
	if h.Get("Content-Length") != "10" || b != "" {
		t.Fatal(h, b)
	}
	request(t, server.URL+"/media", "GET", "/movie.ts", "", "bytes=50-", 416)
	request(t, server.URL+"/media", "GET", "/", "", "", 403)
	request(t, server.URL+"/media", "GET", "/missing.wav", "", "", 404)
	for _, m := range strings.Fields("PUT DELETE MKCOL MOVE COPY PROPPATCH POST PATCH") {
		request(t, server.URL+"/media", m, "/movie.ts", "", "", 405)
	}
}

func TestSandbox(t *testing.T) {
	dir := t.TempDir()
	for _, n := range []string{".private.jpg", "readme.txt"} {
		writeFixture(t, filepath.Join(dir, n))
	}
	server := httptest.NewServer(testShare(t, dir))
	defer server.Close()
	for _, p := range []string{"/../file.mp3", "/missing/%2e%2e/file.mp3", "/%2e%2e%2fsecret.jpg", "/a%5Cb.mp3", "/nul%00.wav", "/a%1F.mp3", "/file:stream.mp3", "/.private.jpg", "/readme.txt"} {
		request(t, server.URL+"/media", "GET", p, "", "", 403)
	}
}

func TestSymlinks(t *testing.T) {
	dir, out := t.TempDir(), t.TempDir()
	writeFixture(t, filepath.Join(out, "secret.mp3"))
	writeFixture(t, filepath.Join(dir, "a.txt"))
	for link, target := range map[string]string{"escape": out, "dangling.mp3": filepath.Join(out, "missing.mp3"), "leak.mp3": filepath.Join(out, "secret.mp3"), "alias.jpg": "a.txt"} {
		if err := os.Symlink(target, filepath.Join(dir, link)); err != nil {
			t.Skip(err)
		}
	}
	server := httptest.NewServer(testShare(t, dir))
	defer server.Close()
	for _, p := range []string{"/escape/secret.mp3", "/escape/missing.mp3", "/leak.mp3", "/alias.jpg", "/dangling.mp3"} {
		for _, m := range []string{"GET", "HEAD", "PROPFIND"} {
			request(t, server.URL+"/media", m, p, "0", "", 403)
		}
	}
	_, b := request(t, server.URL+"/media", "PROPFIND", "/", "1", "", 207)
	if strings.Count(b, "<D:response>") != 1 {
		t.Fatal(b)
	}
}

func TestSymlinkMediaType(t *testing.T) {
	dir := t.TempDir()
	writeFixture(t, filepath.Join(dir, "track.mp3"))
	for _, link := range []string{"cover.jpg", "song.mp3"} {
		if err := os.Symlink("track.mp3", filepath.Join(dir, link)); err != nil {
			t.Skip(err)
		}
	}
	server := httptest.NewServer(testShare(t, dir))
	defer server.Close()
	for _, method := range []string{"GET", "HEAD", "PROPFIND"} {
		request(t, server.URL+"/media", method, "/cover.jpg", "0", "", 403)
	}
	_, body := request(t, server.URL+"/media", "PROPFIND", "/", "1", "", 207)
	if strings.Contains(body, "cover.jpg") || !strings.Contains(body, "song.mp3") {
		t.Fatal(body)
	}
	request(t, server.URL+"/media", "GET", "/song.mp3", "", "", 200)
}

func TestAudioExtensions(t *testing.T) {
	dir := t.TempDir()
	files := map[string]string{"a.OGA": "audio/ogg", "b.3ga": "audio/3gpp", "c.weba": "audio/webm"}
	for name := range files {
		writeFixture(t, filepath.Join(dir, name))
	}
	server := httptest.NewServer(testShare(t, dir))
	defer server.Close()
	_, body := request(t, server.URL+"/media", "PROPFIND", "/", "1", "", 207)
	for name, mime := range files {
		h, _ := request(t, server.URL+"/media", "GET", "/"+name, "", "", 200)
		if h.Get("Content-Type") != mime || !strings.Contains(body, mime) || !strings.Contains(body, name) {
			t.Errorf("missing or incorrect type for %s", name)
		}
	}
}

func TestAuth(t *testing.T) {
	s := testShare(t, t.TempDir())
	call := func(ip, user, key string, want int) {
		t.Helper()
		r := httptest.NewRequest("OPTIONS", "/", nil)
		r.RemoteAddr = ip
		if key != "" {
			r.SetBasicAuth(user, key)
		}
		w := httptest.NewRecorder()
		s.ServeHTTP(w, r)
		if w.Code != want || want == 401 && w.Header().Get("WWW-Authenticate") != `Basic realm="AnMusicShare"` || want == 429 && w.Header().Get("Retry-After") != "30" {
			t.Fatal(w)
		}
	}
	call("[::1]:1", "", "", 401)
	call("[::1]:2", "", "test", 200)
	// Distinct guesses count separately even inside the thumbnail burst window.
	for _, bad := range []string{"bad1", "bad2", "bad3", "bad4"} {
		call("[::1]:3", "bob", bad, 401)
	}
	call("[::1]:4", "bob", "bad", 429)
	call("[::1]:5", "alice", "test", 429)
	call("127.0.0.1:6", "bob", "test", 200)
	if s.auth.check("::1", "test", time.Now().Add(lockTime)) != 200 {
		t.Fatal("lock did not expire")
	}
}

func TestAuthBound(t *testing.T) {
	a := auth{attempts: make(map[string]failures)}
	now := time.Now()
	for i := 0; i < maxIPs; i++ {
		a.check(string(rune(i)), "bad", now)
	}
	if a.check("overflow", "bad", now) != 429 || len(a.attempts) != maxIPs {
		t.Fatal(len(a.attempts))
	}
	if a.check("fresh", "bad", now.Add(time.Minute)) != 401 || len(a.attempts) != 1 {
		t.Fatal(len(a.attempts))
	}
}

func TestUnauthenticatedOptionsExposesDeviceIdWithoutLockout(t *testing.T) {
	s := testShare(t, t.TempDir())
	for i := 0; i < maxFailures+3; i++ {
		r := httptest.NewRequest("OPTIONS", "/", nil)
		r.RemoteAddr = "192.168.1.44:12345"
		w := httptest.NewRecorder()
		s.ServeHTTP(w, r)
		if w.Code != http.StatusUnauthorized ||
			w.Header().Get("X-AnMusic-Device-Id") != s.deviceID ||
			w.Header().Get("WWW-Authenticate") != `Basic realm="AnMusicShare"` {
			t.Fatalf("probe %d: code=%d headers=%v", i, w.Code, w.Header())
		}
	}
	// Still enforces lockout after real failed Basic auth attempts.
	for i := 0; i < maxFailures; i++ {
		r := httptest.NewRequest("OPTIONS", "/", nil)
		r.RemoteAddr = "192.168.1.44:12345"
		r.SetBasicAuth("anmusic", "wrong-"+string(rune('a'+i)))
		w := httptest.NewRecorder()
		s.ServeHTTP(w, r)
	}
	r := httptest.NewRequest("OPTIONS", "/", nil)
	r.RemoteAddr = "192.168.1.44:12345"
	w := httptest.NewRecorder()
	s.ServeHTTP(w, r)
	if w.Code != http.StatusTooManyRequests || w.Header().Get("X-AnMusic-Device-Id") != s.deviceID {
		t.Fatalf("locked probe: code=%d headers=%v", w.Code, w.Header())
	}
}

func TestStrongETagAndIfRange(t *testing.T) {
	dir := t.TempDir()
	file := filepath.Join(dir, "track.mp3")
	writeFixture(t, file)
	server := httptest.NewServer(testShare(t, dir))
	defer server.Close()

	h, _ := request(t, server.URL+"/media", "GET", "/track.mp3", "", "bytes=0-3", 206)
	etag := h.Get("ETag")
	if len(etag) < 4 || !strings.HasPrefix(etag, `"`) || !strings.HasSuffix(etag, `"`) {
		t.Fatalf("expected strong quoted ETag, got %q", etag)
	}
	// Matching If-Range returns 206 partial content.
	r, _ := http.NewRequest("GET", server.URL+"/media/track.mp3", nil)
	r.SetBasicAuth("anmusic", "test")
	r.Header.Set("Range", "bytes=4-9")
	r.Header.Set("If-Range", etag)
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if res.StatusCode != 206 || res.Header.Get("ETag") != etag {
		t.Fatalf("matching If-Range got %d etag=%q", res.StatusCode, res.Header.Get("ETag"))
	}
	// Modify file: If-Range with old ETag must fall back to 200 with a new ETag.
	if err := os.WriteFile(file, []byte("ABCDEFGHIJKL"), 0600); err != nil {
		t.Fatal(err)
	}
	r2, _ := http.NewRequest("GET", server.URL+"/media/track.mp3", nil)
	r2.SetBasicAuth("anmusic", "test")
	r2.Header.Set("Range", "bytes=4-9")
	r2.Header.Set("If-Range", etag)
	res2, err := http.DefaultClient.Do(r2)
	if err != nil {
		t.Fatal(err)
	}
	res2.Body.Close()
	if res2.StatusCode != 200 || res2.Header.Get("ETag") == etag {
		t.Fatalf("changed file If-Range got %d etag=%q (old %q)", res2.StatusCode, res2.Header.Get("ETag"), etag)
	}
}
