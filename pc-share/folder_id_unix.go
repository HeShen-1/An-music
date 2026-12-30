//go:build !windows

package main

import (
	"fmt"
	"os"
	"syscall"
)

func fileInfoIdentity(info os.FileInfo) string {
	st, ok := info.Sys().(*syscall.Stat_t)
	if !ok {
		return ""
	}
	return fmt.Sprintf("unix:%d:%d", st.Dev, st.Ino)
}

func pathIdentity(dir string) string {
	info, err := os.Stat(dir)
	if err != nil {
		return ""
	}
	return fileInfoIdentity(info)
}

func rootIdentity(root *os.Root, _ string) string {
	info, err := root.Stat(".")
	if err != nil {
		return ""
	}
	return fileInfoIdentity(info)
}
