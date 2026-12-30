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

var errInstanceRunning = errors.New("已有另一个 AnMusic 共享实例正在使用此配置运行，请先退出原实例后再执行此操作")

// Folder handoff can only carry paths. Even explicit default values are overrides.
func hasSecondaryLaunchConflicts(opts options) bool {
	for _, name := range opts.explicitFlags {
		if name != "dir" {
			return true
		}
	}
	return false
}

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
