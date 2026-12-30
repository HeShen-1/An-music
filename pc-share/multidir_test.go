package main

import (
	"encoding/json"
	"encoding/xml"
	"fmt"
	"net"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

func makeDir(t *testing.T, base, name string) string {
	t.Helper()
	dir := filepath.Join(base, name)
	if err := os.MkdirAll(dir, 0700); err != nil {
		t.Fatal(err)
	}
	return dir
}

func folderShare(t *testing.T, dirs ...string) *share {
	t.Helper()
	filename := filepath.Join(t.TempDir(), "config.json")
	cfg, err := loadConfig(filename)
	if err != nil {
		t.Fatal(err)
	}
	cfg.FixedKey = "test"
	store, err := openStore(filename, cfg, dirs)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(store.close)
	return newShare(store, cfg.FixedKey)
}

func TestVirtualRootAndHotEdits(t *testing.T) {
	first, second := makeDir(t, t.TempDir(), "音频"), makeDir(t, t.TempDir(), "音频")
	writeFixture(t, filepath.Join(makeDir(t, first, "曲集"), "a.mp3"))
	writeFixture(t, filepath.Join(second, "b.mp4"))
	s := folderShare(t)
	server := httptest.NewServer(s)
	defer server.Close()
	root := func(depth string, want ...string) {
		t.Helper()
		_, body := request(t, server.URL, "PROPFIND", "/", depth, "", 207)
		var got struct {
			Items []struct {
				Href       string    `xml:"href"`
				Name       string    `xml:"propstat>prop>displayname"`
				Collection *struct{} `xml:"propstat>prop>resourcetype>collection"`
			} `xml:"response"`
		}
		if err := xml.Unmarshal([]byte(body), &got); err != nil || len(got.Items) != len(want) {
			t.Fatal(err, body)
		}
		for i, item := range got.Items {
			p, err := url.PathUnescape(item.Href)
			if err != nil || item.Collection == nil || p != want[i] || item.Name != filepath.Base(filepath.FromSlash(p)) && p != "/" {
				t.Fatal(err, item, body)
			}
		}
	}
	root("1", "/")
	for _, dir := range []string{first, second, first} {
		if err := s.add(dir); err != nil {
			t.Fatal(err)
		}
	}
	root("0", "/")
	root("1", "/", "/音频/", "/音频 (2)/")
	request(t, server.URL, "GET", "/", "", "", 403)
	request(t, server.URL, "HEAD", "/音频", "", "", 403)
	request(t, server.URL, "PROPFIND", "/", "infinity", "", 403)
	_, body := request(t, server.URL, "PROPFIND", "/音频", "1", "", 207)
	if !strings.Contains(body, url.PathEscape("音频")+"/"+url.PathEscape("曲集")+"/") {
		t.Fatal(body)
	}
	request(t, server.URL, "GET", "/音频/曲集/a.mp3", "", "", 200)
	request(t, server.URL, "HEAD", "/音频%20(2)/b.mp4", "", "", 200)
	request(t, server.URL, "GET", "/音频/b.mp4", "", "", 404)
	request(t, server.URL, "GET", "/音频/../音频%20(2)/b.mp4", "", "", 403)
	for _, bad := range []string{"", ".private", "..", "foo/dir", "foo\\dir", "foo:bar", "bar.", "foo ", "a\nb", "音频"} {
		if err := s.rename("音频 (2)", bad); err == nil {
			t.Errorf("accepted %q", bad)
		}
	}
	const alias = "视频 +&%"
	if err := s.rename("音频 (2)", alias); err != nil {
		t.Fatal(err)
	}
	root("1", "/", "/音频/", "/"+alias+"/")
	request(t, server.URL, "GET", "/音频%20(2)/b.mp4", "", "", 404)
	request(t, server.URL, "GET", "/"+url.PathEscape(alias)+"/b.mp4", "", "bytes=0-2", 206)
	if err := s.remove("音频"); err != nil {
		t.Fatal(err)
	}
	request(t, server.URL, "PROPFIND", "/音频/", "1", "", 404)
	root("1", "/", "/"+alias+"/")
	cfg, err := loadConfig(s.filename)
	if err != nil || !slices.Equal(cfg.Folders, s.folders()) || cfg.LastDir != cfg.Folders[0].Path || cfg.DeviceID != s.deviceID {
		t.Fatal(err, cfg)
	}
	if err := s.remove(alias); err != nil {
		t.Fatal(err)
	}
	cfg, err = loadConfig(s.filename)
	if err != nil || cfg.LastDir != "" || len(cfg.Folders) != 0 {
		t.Fatal("lastDir resurrected", err, cfg)
	}
	root("1", "/")
}

func TestLegacyMigrationAndPersistentID(t *testing.T) {
	filename := filepath.Join(t.TempDir(), "config.json")
	dir := makeDir(t, t.TempDir(), "音乐")
	data, _ := json.Marshal(map[string]string{"lastDir": dir, "fixedKey": "keep"})
	if err := os.WriteFile(filename, data, 0600); err != nil {
		t.Fatal(err)
	}
	c, err := loadConfig(filename)
	if err != nil || len(c.Folders) != 1 || c.Folders[0].Name != "音乐" || !filepath.IsAbs(c.Folders[0].Path) || c.FixedKey != "keep" {
		t.Fatal(c, err)
	}
	if !regexp.MustCompile("^[0-9a-f]{12}4[0-9a-f]{3}[89ab][0-9a-f]{15}$").MatchString(c.DeviceID) {
		t.Fatal(c.DeviceID)
	}
	store, err := openStore(filename, c, nil)
	if err != nil {
		t.Fatal(err)
	}
	store.close()
	reloaded, err := loadConfig(filename)
	if err != nil || reloaded.DeviceID != c.DeviceID || reloaded.FixedKey != c.FixedKey || !slices.Equal(reloaded.Folders, c.Folders) {
		t.Fatal(err, reloaded)
	}
	if err := os.Remove(dir); err != nil {
		t.Fatal(err)
	}
	offline, err := openStore(filename, reloaded, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer offline.close()
	if len(offline.active()) != 0 || len(offline.folders()) != 1 {
		t.Fatal("lost offline drive")
	}
	makeDir(t, filepath.Dir(dir), "音乐")
	if err := offline.add(dir); err != nil || len(offline.active()) != 1 || len(offline.folders()) != 1 {
		t.Fatal("reattach", err)
	}
}

func TestAliasSanitization(t *testing.T) {
	if got := folderAlias(".音:乐.", nil); got != "音-乐" {
		t.Fatal(got)
	}
	if got := folderAlias("music", []sharedFolder{{Name: "Music"}}); got != "music (2)" {
		t.Fatal(got)
	}
	if got := folderAlias(string(os.PathSeparator), nil); !validAlias(got, nil) {
		t.Fatal(got)
	}
}

func TestCrossFolderSymlinksAndDeepListing(t *testing.T) {
	a, b := makeDir(t, t.TempDir(), "A"), makeDir(t, t.TempDir(), "B")
	nested := makeDir(t, a, filepath.Join("one", "two", "three"))
	writeFixture(t, filepath.Join(b, "secret.mp3"))
	for _, file := range []string{"track.mp3", "private.txt", ".hidden.mp3"} {
		writeFixture(t, filepath.Join(nested, file))
	}
	for name, target := range map[string]string{"outside": b, "leak.mp3": filepath.Join(b, "secret.mp3"), "alias.mp3": "private.txt", "cover.jpg": "track.mp3", "hidden.mp3": ".hidden.mp3", "ok.mp3": "track.mp3"} {
		if err := os.Symlink(target, filepath.Join(nested, name)); err != nil {
			t.Skip(err)
		}
	}
	s := folderShare(t, a, b)
	server := httptest.NewServer(s)
	defer server.Close()
	const base = "/A/one/two/three/"
	_, body := request(t, server.URL, "PROPFIND", base, "1", "", 207)
	if strings.Count(body, "<D:response>") != 3 || !strings.Contains(body, base+"ok.mp3") || !strings.Contains(body, base+"track.mp3") {
		t.Fatal(body)
	}
	for _, file := range []string{"outside/secret.mp3", "leak.mp3", "alias.mp3", "cover.jpg", "hidden.mp3", "private.txt", ".hidden.mp3"} {
		for _, method := range []string{"GET", "HEAD", "PROPFIND"} {
			request(t, server.URL, method, base+file, "0", "", 403)
		}
	}
	request(t, server.URL, "GET", "/B/secret.mp3", "", "", 200)
}

func TestChildUsesResolvedParent(t *testing.T) {
	dir := t.TempDir()
	writeFixture(t, filepath.Join(makeDir(t, dir, filepath.Join("nested", "deep")), "song.mp3"))
	box, err := openSandbox(dir)
	if err != nil {
		t.Fatal(err)
	}
	defer box.release()
	rel, _, status := box.lookup("/nested/deep")
	if status != 200 {
		t.Fatal(status)
	}
	parent, err := box.root.OpenRoot(rel)
	if err != nil {
		t.Fatal(err)
	}
	defer parent.Close()
	// A second pathname walk from the root would now fail. The ordinary
	// child must be read directly through the validated parent handle.
	box.dir = filepath.Join(dir, "missing")
	info, status := box.evalChild(parent, rel, "song.mp3")
	if status != 200 || info.Size() != 10 {
		t.Fatal(status, info)
	}
	for _, bad := range []string{"../song.mp3", ".hidden.mp3", "sub/song.mp3", "file:alt"} {
		if _, status := box.evalChild(parent, rel, bad); status != 403 {
			t.Fatal(bad, status)
		}
	}
}

func TestConcurrentHotEditsAndRetiredRoot(t *testing.T) {
	dir := makeDir(t, t.TempDir(), "songs")
	writeFixture(t, filepath.Join(dir, "a.mp3"))
	s := folderShare(t, dir)
	lease := s.acquire("songs")
	if err := s.remove("songs"); err != nil {
		t.Fatal(err)
	}
	if s.acquire("songs") != nil {
		t.Fatal("removed alias acquired")
	}
	if _, err := lease.root.Stat("a.mp3"); err != nil {
		t.Fatal("in-flight handle closed", err)
	}
	lease.release()
	if _, err := lease.root.Stat("a.mp3"); err == nil {
		t.Fatal("retired root left open")
	}
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 100; j++ {
				method, p := "GET", "/songs/a.mp3"
				if j%2 == 0 {
					method, p = "PROPFIND", "/"
				}
				r := httptest.NewRequest(method, p, nil)
				r.SetBasicAuth("u", "test")
				r.Header.Set("Depth", "1")
				rec := httptest.NewRecorder()
				s.ServeHTTP(rec, r)
				if method == "GET" && rec.Code != 200 && rec.Code != 404 || method == "PROPFIND" && rec.Code != 207 {
					t.Errorf("%s %d", p, rec.Code)
				}
			}
		}()
	}
	for i := 0; i < 12; i++ {
		if err := s.add(dir); err != nil {
			t.Fatal(err)
		}
		if err := s.rename("songs", "other"); err != nil {
			t.Fatal(err)
		}
		if err := s.remove("other"); err != nil {
			t.Fatal(err)
		}
	}
	wg.Wait()
}

func TestDeviceHeaderAndLiveReset(t *testing.T) {
	s := folderShare(t, t.TempDir())
	before := s.folders()
	check := func(method, key string, want int) {
		t.Helper()
		r := httptest.NewRequest(method, "/", nil)
		r.Header.Set("Depth", "1")
		if key != "" {
			r.SetBasicAuth("u", key)
		}
		rec := httptest.NewRecorder()
		s.ServeHTTP(rec, r)
		id := rec.Header().Get("X-AnMusic-Device-Id")
		wantID := ""
		if want < 400 || (method == "OPTIONS" && key == "") {
			wantID = s.deviceID
		}
		if rec.Code != want || id != wantID {
			t.Fatal(method, key, rec.Code, id, "want", want, wantID)
		}
	}
	for _, method := range []string{"OPTIONS", "PROPFIND"} {
		check(method, "", 401)
	}
	check("OPTIONS", "test", 200)
	check("PROPFIND", "test", 207)
	key, err := s.resetKey()
	if err != nil || key == "test" || !slices.Equal(before, s.folders()) {
		t.Fatal(err)
	}
	check("OPTIONS", "test", 401)
	check("OPTIONS", key, 200)
	check("PROPFIND", key, 207)
	c, err := loadConfig(s.filename)
	if err != nil || c.DeviceID != s.deviceID || c.FixedKey != key {
		t.Fatal("device/key persistence", err)
	}
}

func TestWriteFailureKeepsLiveState(t *testing.T) {
	s := folderShare(t, makeDir(t, t.TempDir(), "old"))
	s.filename = t.TempDir() // cannot atomically replace a directory
	if s.add(t.TempDir()) == nil || s.rename("old", "new") == nil || s.remove("old") == nil {
		t.Fatal("expected save failure")
	}
	if _, err := s.resetKey(); err == nil {
		t.Fatal("expected reset failure")
	}
	if !slices.Equal(s.active(), []string{"old"}) || len(s.folders()) != 1 || s.auth.check("ip", "test", time.Now()) != 200 {
		t.Fatal("published unsaved state")
	}
}

func TestConcurrentStaleKeyBurst(t *testing.T) {
	s := folderShare(t, t.TempDir())
	var wg sync.WaitGroup
	for i := 0; i < 40; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			r := httptest.NewRequest("GET", "/photos/thumb.jpg", nil)
			r.SetBasicAuth("anmusic", "stale")
			rec := httptest.NewRecorder()
			s.ServeHTTP(rec, r)
			if rec.Code != 401 {
				t.Errorf("thumbnail response %d", rec.Code)
			}
		}()
	}
	wg.Wait()
	ip := "192.0.2.1"
	if got := s.auth.attempts[ip].count; got != 1 {
		t.Fatal(got)
	}
	now := time.Now()
	if s.auth.check(ip, "test", now) != 200 || len(s.auth.attempts) != 0 {
		t.Fatal("valid credential did not clear failures")
	}
	for i := 0; i < 5; i++ {
		want := 401
		if i == 4 {
			want = 429
		}
		if got := s.auth.check(ip, fmt.Sprintf("guess-%d", i), now); got != want {
			t.Fatal(i, got)
		}
		if got := s.auth.check("other", "stale", now.Add(time.Duration(i)*burstTime)); got != want {
			t.Fatal("spaced", i, got)
		}
	}
	if s.auth.check(ip, "test", now.Add(lockTime-time.Millisecond)) != 429 || s.auth.check(ip, "test", now.Add(lockTime)) != 200 {
		t.Fatal("lockout lifetime")
	}
}

func TestCLIOptions(t *testing.T) {
	opts, err := parseOptions([]string{"--headless", "--no-discovery", "--dir", "a", "--dir=b", "--port", "9840", "--key", "custom", "-e", "--name", "PC", "c", "d"})
	if err != nil || !slices.Equal(opts.dirs, []string{"a", "b", "c", "d"}) || !opts.headless || !opts.ephemeral || !opts.disableDiscovery || !opts.forcedPort || opts.port != 9840 || opts.name != "PC" || opts.custom != "custom" {
		t.Fatal(opts, err)
	}
	if _, err := parseOptions([]string{"--dir="}); err == nil {
		t.Fatal("empty dir")
	}
	if _, err := parseOptions([]string{"--key="}); err == nil {
		t.Fatal("empty key")
	}
	for _, misplaced := range [][]string{
		{"music", "--ephemeral"},
		{"music", "--no-discovery"},
		{"music", "--key=test"},
		{"music", "-e"},
		{"music", "--port=9999"},
	} {
		if _, err := parseOptions(misplaced); err == nil {
			t.Errorf("misplaced option accepted: %q", misplaced)
		}
	}
	literal, err := parseOptions([]string{"--", "--ephemeral", "-e"})
	if err != nil || !slices.Equal(literal.dirs, []string{"--ephemeral", "-e"}) || literal.ephemeral {
		t.Fatalf("explicit -- failed: %+v %v", literal, err)
	}
}

func TestSavedFolderTargetDriftBlocksAutoShareUntilReauthorized(t *testing.T) {
	base := t.TempDir()
	orig := makeDir(t, base, "media")
	other := makeDir(t, base, "secret")
	writeFixture(t, filepath.Join(orig, "a.mp3"))
	writeFixture(t, filepath.Join(other, "b.mp3"))

	filename := filepath.Join(t.TempDir(), "config.json")
	cfg, err := loadConfig(filename)
	if err != nil {
		t.Fatal(err)
	}
	cfg.FixedKey = "test"
	store, err := openStore(filename, cfg, []string{orig})
	if err != nil {
		t.Fatal(err)
	}
	if len(store.active()) != 1 || store.folders()[0].Identity == "" {
		t.Fatalf("expected recorded identity: %+v", store.folders())
	}
	store.close()

	// Case 1: Original directory is replaced by a symlink pointing to another directory.
	if err := os.RemoveAll(orig); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(other, orig); err != nil {
		t.Skip(err)
	}
	reloaded, err := loadConfig(filename)
	if err != nil {
		t.Fatal(err)
	}
	driftedLink, err := openStore(filename, reloaded, nil)
	if err != nil {
		t.Fatal(err)
	}
	if len(driftedLink.active()) != 0 {
		driftedLink.close()
		t.Fatalf("symlink-swapped folder should not auto-share: %v", driftedLink.active())
	}
	driftedLink.close()

	// Case 2: Original path is replaced by a brand-new directory with a different identity (e.g. swapped drive).
	if err := os.Remove(orig); err != nil {
		t.Fatal(err)
	}
	recreated := makeDir(t, base, "media")
	writeFixture(t, filepath.Join(recreated, "c.mp3"))
	if pathIdentity(recreated) != reloaded.Folders[0].Identity {
		reloaded2, err := loadConfig(filename)
		if err != nil {
			t.Fatal(err)
		}
		driftedDir, err := openStore(filename, reloaded2, nil)
		if err != nil {
			t.Fatal(err)
		}
		if len(driftedDir.active()) != 0 {
			driftedDir.close()
			t.Fatalf("recreated folder with new identity should not auto-share: %v", driftedDir.active())
		}
		// Explicit user re-authorization re-attaches and saves the new identity.
		if err := driftedDir.add(recreated); err != nil {
			driftedDir.close()
			t.Fatal(err)
		}
		if len(driftedDir.active()) != 1 || driftedDir.folders()[0].Identity != pathIdentity(recreated) {
			driftedDir.close()
			t.Fatalf("re-authorization did not update identity: %+v", driftedDir.folders())
		}
		driftedDir.close()
		// Subsequent restart with the re-authorized directory works cleanly.
		reloaded3, err := loadConfig(filename)
		if err != nil {
			t.Fatal(err)
		}
		okStore, err := openStore(filename, reloaded3, nil)
		if err != nil {
			t.Fatal(err)
		}
		defer okStore.close()
		if len(okStore.active()) != 1 {
			t.Fatalf("re-authorized folder failed to reopen: %v", okStore.active())
		}
	}
}

func TestServiceRestart(t *testing.T) {
	s := folderShare(t, makeDir(t, t.TempDir(), "music"))
	a := &application{share: s, options: options{port: defaultPort, disableDiscovery: true, name: "PC"}}
	defer a.stop()
	for i := 0; i < 2; i++ {
		if err := a.start(); err != nil {
			t.Fatal(err)
		}
		_, port, err := net.SplitHostPort(a.hosts[0])
		if err != nil {
			t.Fatal(err)
		}
		h, _ := request(t, "http://127.0.0.1:"+port, "PROPFIND", "/music/", "1", "", 207)
		if h.Get("X-AnMusic-Device-Id") != s.deviceID {
			t.Fatal(h)
		}
		a.stop()
		if a.server != nil || len(a.hosts) != 0 {
			t.Fatal("stale server")
		}
	}
}
