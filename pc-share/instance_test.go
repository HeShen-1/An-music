package main

import (
	"bytes"
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"slices"
	"strings"
	"testing"
)

func TestSingleInstance(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "AnMusicShare")
	filename := filepath.Join(dir, "config.json")
	acquire := func(path string) func() {
		t.Helper()
		release, err := acquireSingleInstance(path)
		if err != nil {
			t.Fatal(err)
		}
		return release
	}
	func() {
		defer acquire(filename)()
		defer acquire(filepath.Join(dir, "other.json"))()
		if release, err := acquireSingleInstance(filename); !errors.Is(err, errInstanceRunning) {
			if release != nil {
				release()
			}
			t.Fatalf("second acquisition returned %v", err)
		}
	}()
	acquire(filename)()
}

func TestSecondaryLaunchConflicts(t *testing.T) {
	host, _ := os.Hostname()
	for _, tc := range []struct {
		args []string
		want bool
	}{
		{nil, false},
		{[]string{"music", "videos"}, false},
		{[]string{"--dir", "music", "--dir=videos"}, false},
		{[]string{"--ephemeral", "music"}, true},
		{[]string{"music", "--ephemeral"}, true},
		{[]string{"music", "--key=test"}, true},
		{[]string{"music", "-e"}, true},
		{[]string{"music", "-album"}, false},
		{[]string{"-e", "music"}, true},
		{[]string{"--key", "test", "music"}, true},
		{[]string{"--reset-key"}, true},
		{[]string{"--port=9836", "music"}, true},
		{[]string{"--no-discovery", "music"}, true},
		{[]string{"--name", host, "music"}, true},
		{[]string{"--ephemeral=false", "--dir=music"}, true},
		{[]string{"--reset-key=false"}, true},
		{[]string{"--no-discovery=false"}, true},
	} {
		opts, err := parseOptions(tc.args)
		if err != nil {
			t.Fatal(tc.args, err)
		}
		if got := hasSecondaryLaunchConflicts(opts); got != tc.want {
			t.Errorf("args %q: conflict = %v, want %v", tc.args, got, tc.want)
		}
	}
}

func TestSecondaryRunBeforeConfigLoad(t *testing.T) {
	base := t.TempDir()
	switch runtime.GOOS {
	case "windows":
		t.Setenv("AppData", base)
	case "darwin":
		t.Setenv("HOME", base)
	default:
		t.Setenv("XDG_CONFIG_HOME", base)
	}
	dir, err := os.UserConfigDir()
	if err != nil || !strings.HasPrefix(dir, base) {
		t.Fatal(dir, err)
	}
	filename := filepath.Join(dir, "AnMusicShare", "config.json")
	if err := os.MkdirAll(filepath.Dir(filename), 0700); err != nil {
		t.Fatal(err)
	}
	// A config read would return a JSON error instead of the launch error.
	if err := os.WriteFile(filename, []byte("invalid"), 0600); err != nil {
		t.Fatal(err)
	}
	release, err := acquireSingleInstance(filename)
	if err != nil {
		t.Fatal(err)
	}
	defer release()
	opts, err := parseOptions([]string{"--reset-key", base})
	if err != nil {
		t.Fatal(err)
	}
	if err := run(opts, false); !errors.Is(err, errInstanceRunning) {
		t.Fatal("CLI did not reject the second instance", err)
	}
	if err := run(opts, true); err == nil || !strings.Contains(err.Error(), "--reset-key") {
		t.Fatal("GUI did not reject the override before forwarding", err)
	}
}

func TestInstanceNames(t *testing.T) {
	mutex, class := instanceNames(`C:\Users\River\AnMusicShare\config.json`)
	key := strings.TrimPrefix(mutex, `Local\AnMusicShare_`)
	if !regexp.MustCompile("^[0-9a-f]{16}$").MatchString(key) || class != "AnMusicShareWindow_"+key {
		t.Fatal(mutex, class)
	}
	for _, equivalent := range []string{
		"c:/USERS/river/AnMusicShare/./CONFIG.json",
		`C:\Users\River\temp\..\AnMusicShare\config.json`,
	} {
		if m, c := instanceNames(equivalent); m != mutex || c != class {
			t.Errorf("different names for %q: %s %s", equivalent, m, c)
		}
	}
	for _, other := range []string{
		`C:\Users\Other\AnMusicShare\config.json`,
		`C:\Users\River\AnMusicShare\other.json`,
	} {
		if m, c := instanceNames(other); m == mutex || c == class {
			t.Errorf("shared names for %q", other)
		}
	}
}

func TestFolderHandoff(t *testing.T) {
	base := t.TempDir()
	first := makeDir(t, base, "音乐 & 视频")
	second := makeDir(t, base, "第二个")
	paths := []string{first, filepath.Join(base, "missing"), second, first}
	data, err := encodeFolders(paths)
	if err != nil {
		t.Fatal(err)
	}
	got, err := decodeFolders(data)
	clear(data) // The Win32 buffer expires when we reply.
	if err != nil || !slices.Equal(got, paths) {
		t.Fatal(got, err)
	}

	s := folderShare(t)
	if err := s.addDirs(got); err == nil {
		t.Fatal("missing folder was not reported")
	}
	if !slices.Equal(s.active(), []string{"音乐 & 视频", "第二个"}) {
		t.Fatal(s.active())
	}
	cfg, err := loadConfig(s.filename)
	if err != nil || !slices.Equal(cfg.Folders, s.folders()) || cfg.FixedKey != "test" {
		t.Fatal(cfg, err)
	}
}

func TestFolderPayloadBounds(t *testing.T) {
	base := t.TempDir()
	prefix, err := encodeFolders([]string{base})
	if err != nil {
		t.Fatal(err)
	}
	dir := base + strings.Repeat("a", maxFolderPayload-len(prefix))
	data, err := encodeFolders([]string{dir})
	if err != nil || len(data) != maxFolderPayload {
		t.Fatal(len(data), err)
	}
	if got, err := decodeFolders(data); err != nil || len(got) != 1 || got[0] != dir {
		t.Fatal("rejected exactly 64 KiB", err)
	}
	if _, err := encodeFolders([]string{dir + "a"}); err == nil {
		t.Fatal("encoded oversized payload")
	}
	if _, err := decodeFolders(append(data, ' ')); err == nil {
		t.Fatal("decoded oversized payload")
	}
}

func TestInvalidFolderPayload(t *testing.T) {
	base := t.TempDir()
	for _, paths := range [][]string{nil, {}, {""}, {"relative"}, {base + "\x00"}, {base + "\xff"}} {
		if _, err := encodeFolders(paths); err == nil {
			t.Errorf("encoded %q", paths)
		}
	}
	valid, err := encodeFolders([]string{base})
	if err != nil {
		t.Fatal(err)
	}
	for _, data := range [][]byte{
		nil, []byte("null"), []byte("[]"), []byte("{}"), []byte(`[""]`), []byte(`["relative"]`),
		[]byte("[null]"), []byte("[1]"), valid[:len(valid)-1], append(bytes.Clone(valid), 'x'),
		bytes.Replace(valid, []byte(`"]`), []byte(`\u0000"]`), 1),
		bytes.Replace(valid, []byte(`"]`), []byte("\xff\"]"), 1),
	} {
		if got, err := decodeFolders(data); err == nil || got != nil {
			t.Errorf("decoded %q as %q", data, got)
		}
	}
}
