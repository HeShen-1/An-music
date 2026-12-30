package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"unicode"
	"unicode/utf8"
)

type sharedFolder struct {
	Name string `json:"name"`
	Path string `json:"path"`
}

type config struct {
	DeviceID string         `json:"deviceId,omitempty"`
	Folders  []sharedFolder `json:"folders,omitempty"`
	LastDir  string         `json:"lastDir,omitempty"`
	FixedKey string         `json:"fixedKey,omitempty"`
}

func loadConfig(filename string) (config, error) {
	var c config
	data, err := os.ReadFile(filename)
	if err == nil {
		if err = json.Unmarshal(data, &c); err != nil {
			return c, err
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return c, err
	}
	if c.DeviceID == "" {
		var id [16]byte
		rand.Read(id[:])
		id[6] = (id[6] & 0x0f) | 0x40
		id[8] = (id[8] & 0x3f) | 0x80
		c.DeviceID = hex.EncodeToString(id[:])
	} else if b, err := hex.DecodeString(c.DeviceID); err != nil || len(b) != 16 ||
		b[6]>>4 != 4 || b[8]>>6 != 2 || strings.ToLower(c.DeviceID) != c.DeviceID {
		return c, errors.New("配置中的 deviceId 格式无效")
	}
	if len(c.Folders) == 0 && c.LastDir != "" {
		dir, err := filepath.Abs(c.LastDir)
		if err != nil {
			return c, err
		}
		if real, err := filepath.EvalSymlinks(dir); err == nil {
			dir = real
		}
		c.Folders = []sharedFolder{{folderAlias(dir, nil), dir}}
	}
	for i, f := range c.Folders {
		if !filepath.IsAbs(f.Path) || !validAlias(f.Name, c.Folders[:i]) {
			return c, fmt.Errorf("共享目录配置无效：%s", f.Name)
		}
	}
	return c, nil
}

func (c config) save(filename string) error {
	dir := filepath.Dir(filename)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".config-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	err = json.NewEncoder(tmp).Encode(c)
	closeErr := tmp.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return os.Rename(tmp.Name(), filename)
}

const alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

func generateKey() string {
	var bytes [12]byte
	rand.Read(bytes[:])
	for i, b := range bytes {
		bytes[i] = alphabet[b&31]
	}
	return string(bytes[:4]) + "-" + string(bytes[4:8]) + "-" + string(bytes[8:])
}

func (c *config) accessKey(custom string, ephemeral, reset bool) (string, error) {
	if reset && (ephemeral || custom != "") {
		return "", errors.New("--reset-key 不能与 --key 或 --ephemeral 同用")
	}
	key := custom
	if key == "" && !ephemeral && !reset {
		key = c.FixedKey
	}
	if key == "" {
		key = generateKey()
	}
	if !utf8.ValidString(key) || utf8.RuneCountInString(key) < 4 || strings.IndexFunc(key, unicode.IsControl) >= 0 {
		return "", errors.New("密钥至少需要 4 个字符，不能含控制字符")
	}
	if !ephemeral {
		c.FixedKey = key
	}
	return key, nil
}

func validAlias(name string, folders []sharedFolder) bool {
	if !allowedName(name) || !filepath.IsLocal(name) || strings.TrimSpace(name) != name {
		return false
	}
	for _, f := range folders {
		if strings.EqualFold(name, f.Name) {
			return false
		}
	}
	return true
}

func folderAlias(dir string, folders []sharedFolder) string {
	base := strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || strings.ContainsRune("/\\:", r) {
			return '-'
		}
		return r
	}, filepath.Base(dir))
	base = strings.Trim(strings.TrimSpace(base), ". ")
	if !validAlias(base, nil) {
		base = "共享"
	}
	name := base
	for i := 2; !validAlias(name, folders); i++ {
		name = fmt.Sprintf("%s (%d)", base, i)
	}
	return name
}
