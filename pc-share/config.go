package main

import (
	"crypto/rand"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"unicode"
	"unicode/utf8"
)

type config struct {
	LastDir  string `json:"lastDir"`
	FixedKey string `json:"fixedKey,omitempty"`
}

func loadConfig(filename string) (config, error) {
	var c config
	data, err := os.ReadFile(filename)
	if errors.Is(err, os.ErrNotExist) {
		return c, nil
	}
	if err != nil {
		return c, err
	}
	err = json.Unmarshal(data, &c)
	return c, err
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
