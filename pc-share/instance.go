package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"path/filepath"
	"strings"
	"unicode/utf8"
)

const maxFolderPayload = 64 << 10

func instanceNames(filename string) (mutex, class string) {
	clean := filepath.Clean(strings.ReplaceAll(filename, `\`, "/"))
	sum := sha256.Sum256([]byte(strings.ToLower(filepath.ToSlash(clean))))
	key := hex.EncodeToString(sum[:8])
	return `Local\AnMusicShare_` + key, "AnMusicShareWindow_" + key
}

func validFolderPaths(paths []string) bool {
	for _, dir := range paths {
		if !filepath.IsAbs(dir) || !utf8.ValidString(dir) || strings.ContainsRune(dir, 0) {
			return false
		}
	}
	return len(paths) > 0
}

func encodeFolders(paths []string) ([]byte, error) {
	if !validFolderPaths(paths) {
		return nil, errors.New("无效的共享文件夹路径")
	}
	data, err := json.Marshal(paths)
	if len(data) > maxFolderPayload {
		return nil, errors.New("文件夹列表过长，请分批添加")
	}
	return data, err
}

func decodeFolders(data []byte) ([]string, error) {
	var paths []string
	if len(data) == 0 || len(data) > maxFolderPayload || !utf8.Valid(data) ||
		json.Unmarshal(data, &paths) != nil || !validFolderPaths(paths) {
		return nil, errors.New("无效的共享文件夹列表")
	}
	return paths, nil
}
