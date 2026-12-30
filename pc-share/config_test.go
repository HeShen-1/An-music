package main

import (
	"bytes"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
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
