package main

import (
	"bytes"
	"errors"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"testing"
	"unicode/utf8"
)

const testDeviceID = "0123456789ab4def8123456789abcdef"

func TestConfig(t *testing.T) {
	filename := filepath.Join(t.TempDir(), "AnMusicShare", "config.json")
	c, err := loadConfig(filename)
	if err != nil {
		t.Fatal(err)
	}
	c.LastDir = "音乐"
	saveReload := func() {
		t.Helper()
		if err := c.save(filename); err != nil {
			t.Fatal(err)
		}
		var err error
		c, err = loadConfig(filename)
		if err != nil || c.LastDir != "音乐" {
			t.Fatal(err, c)
		}
	}
	key := func(custom string, ephemeral, reset bool) string {
		t.Helper()
		k, err := c.accessKey(custom, ephemeral, reset)
		if err != nil {
			t.Fatal(err)
		}
		return k
	}
	temporary := key("", true, false)
	saveReload()
	if c.FixedKey != "" || temporary == key("", true, false) {
		t.Fatal("ephemeral key reused or saved")
	}
	fixed := key("", false, false)
	if len(fixed) != 14 || fixed[4] != '-' || fixed[9] != '-' || strings.Trim(fixed, alphabet+"-") != "" {
		t.Fatal("bad generated format")
	}
	saveReload()
	if key("", false, false) != fixed {
		t.Fatal("fixed key changed")
	}
	if key("fresh", true, false) != "fresh" {
		t.Fatal("custom ephemeral ignored")
	}
	saveReload()
	raw, err := os.ReadFile(filename)
	if err != nil || bytes.Contains(raw, []byte("fresh")) || bytes.Contains(raw, []byte(temporary)) || c.FixedKey != fixed {
		t.Fatal("ephemeral key on disk", err)
	}
	key("custom", false, false)
	saveReload()
	if c.FixedKey != "custom" || key("", false, true) == "custom" {
		t.Fatal("custom/reset failed")
	}
	reset := c.FixedKey
	saveReload()
	if reset == "" || c.FixedKey != reset {
		t.Fatal("reset not persisted")
	}
	if _, err = c.accessKey("三字", false, false); err == nil {
		t.Fatal("accepted short key")
	}
	if _, err = c.accessKey("", true, true); err == nil {
		t.Fatal("conflicting flags accepted")
	}
	info, err := os.Stat(filename)
	if err != nil || runtime.GOOS != "windows" && info.Mode().Perm() != 0600 {
		t.Fatal(info, err)
	}
}

func TestPromptAndPairing(t *testing.T) {
	last := t.TempDir()
	for input, want := range map[string]string{
		"\r\n": last, "\"\"\n": last, "'  '\r\n": last, "": "",
		"\"C:\\我的 音乐\"\r\n":      "C:\\我的 音乐",
		" ' C:\\My Music ' \r\n": "C:\\My Music",
		"'unmatched\"\n":         "'unmatched\"",
		"''folder''\n":           "'folder'",
	} {
		var out bytes.Buffer
		if got := promptDir(strings.NewReader(input), &out, last); got != want || !strings.Contains(out.String(), last) {
			t.Fatal(got, out.String())
		}
	}
	name := deviceName("书房.PC\n" + strings.Repeat("云", 30))
	if strings.ContainsAny(name, ".\n") || len(name) > 63 || !utf8.ValidString(name) {
		t.Fatal(name)
	}
	host := "192.168.0.2:9836"
	if got := pairing(host, "A +B", "", testDeviceID); got != "anmusic-lan://192.168.0.2:9836?name=A%20%2BB&root=/&id="+testDeviceID {
		t.Fatal(got)
	}
	u, err := url.Parse(pairing(host, name, "x &+#", testDeviceID))
	if err != nil || u.Query().Get("name") != name || u.Query().Get("key") != "x &+#" || u.Query().Get("root") != "/" || u.Query().Get("id") != testDeviceID {
		t.Fatal(u, err)
	}
}

func TestRenameWithRetry(t *testing.T) {
	locked := &os.LinkError{Op: "rename", Err: os.ErrPermission}
	for _, tc := range []struct {
		name               string
		failure            error
		failures, attempts int
		want               error
	}{
		{"released", locked, 2, 3, nil},
		{"persistent", locked, 5, 5, locked},
		{"missing", os.ErrNotExist, 5, 1, os.ErrNotExist},
	} {
		t.Run(tc.name, func(t *testing.T) {
			attempts := 0
			err := renameWithRetry(func() error {
				attempts++
				if attempts <= tc.failures {
					return tc.failure
				}
				return nil
			})
			if attempts != tc.attempts || err != tc.want {
				t.Fatalf("got %d attempts, %v; want %d, %v", attempts, err, tc.attempts, tc.want)
			}
		})
	}
}

func TestConfigAtomicReplacement(t *testing.T) {
	dir := t.TempDir()
	filename := filepath.Join(dir, "config.json")
	if err := os.WriteFile(filename, []byte("old"), 0644); err != nil {
		t.Fatal(err)
	}
	c := config{DeviceID: testDeviceID, FixedKey: "test", LastDir: dir, Folders: []sharedFolder{{Name: "音乐", Path: dir}}}
	if err := c.save(filename); err != nil {
		t.Fatal(err)
	}
	got, err := loadConfig(filename)
	if err != nil || got.DeviceID != c.DeviceID || got.FixedKey != c.FixedKey || got.LastDir != dir || !slices.Equal(got.Folders, c.Folders) {
		t.Fatal("replacement did not round-trip", err)
	}
	info, err := os.Stat(filename)
	if err != nil || runtime.GOOS != "windows" && info.Mode().Perm() != 0600 {
		t.Fatal(info, err)
	}
	if err := c.save(makeDir(t, dir, "blocked")); err == nil {
		t.Fatal("replaced a directory")
	}
	if files, err := filepath.Glob(filepath.Join(dir, ".config-*")); err != nil || len(files) != 0 {
		t.Fatal("temporary files left behind", files, err)
	}
}

func TestStartupSavePermissionFailure(t *testing.T) {
	media := t.TempDir()
	for _, tc := range []struct {
		name, id, fixedKey, custom string
		reset, replaceDirs, warn   bool
	}{
		{name: "metadata", id: testDeviceID, fixedKey: "test", warn: true},
		{name: "new device", fixedKey: "test"},
		{name: "new key", id: testDeviceID},
		{name: "reset key", id: testDeviceID, fixedKey: "test", reset: true},
		{name: "custom key", id: testDeviceID, fixedKey: "test", custom: "other"},
		{name: "replace folders", id: testDeviceID, fixedKey: "test", replaceDirs: true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			dir := t.TempDir()
			filename := filepath.Join(dir, "config.json")
			c := config{DeviceID: tc.id, FixedKey: tc.fixedKey, Folders: []sharedFolder{{Name: "music", Path: media}}}
			if err := c.save(filename); err != nil {
				t.Fatal(err)
			}
			c, err := loadConfig(filename)
			if err != nil {
				t.Fatal(err)
			}
			if _, err := c.accessKey(tc.custom, false, tc.reset); err != nil {
				t.Fatal(err)
			}
			var dirs []string
			if tc.replaceDirs {
				dirs = []string{t.TempDir()}
			}
			if runtime.GOOS == "windows" {
				if err := os.Chmod(filename, 0400); err != nil {
					t.Fatal(err)
				}
				defer os.Chmod(filename, 0600)
			} else {
				if os.Geteuid() == 0 {
					t.Skip("root can write to read-only directories")
				}
				if err := os.Chmod(dir, 0500); err != nil {
					t.Fatal(err)
				}
				defer os.Chmod(dir, 0700)
			}
			store, err := openStore(filename, c, dirs)
			if store != nil {
				defer store.close()
			}
			if tc.warn {
				if err != nil || !errors.Is(store.startupWarning, os.ErrPermission) || !slices.Equal(store.active(), []string{"music"}) {
					t.Fatal("expected warning and active share", err)
				}
			} else if store != nil || !errors.Is(err, os.ErrPermission) {
				t.Fatal("started with unsaved changes", err)
			}
		})
	}
}
