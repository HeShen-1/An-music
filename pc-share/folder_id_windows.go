//go:build windows

package main

import (
	"fmt"
	"os"
	"syscall"
)

func pathIdentity(dir string) string {
	ptr, err := syscall.UTF16PtrFromString(dir)
	if err != nil {
		return ""
	}
	handle, err := syscall.CreateFile(
		ptr,
		0,
		syscall.FILE_SHARE_READ|syscall.FILE_SHARE_WRITE|syscall.FILE_SHARE_DELETE,
		nil,
		syscall.OPEN_EXISTING,
		syscall.FILE_FLAG_BACKUP_SEMANTICS,
		0,
	)
	if err != nil {
		return ""
	}
	defer syscall.CloseHandle(handle)
	var info syscall.ByHandleFileInformation
	if err := syscall.GetFileInformationByHandle(handle, &info); err != nil {
		return ""
	}
	return fmt.Sprintf("win:%08x:%08x%08x", info.VolumeSerialNumber, info.FileIndexHigh, info.FileIndexLow)
}

func fileInfoIdentity(_ os.FileInfo) string {
	return ""
}

func rootIdentity(_ *os.Root, dir string) string {
	return pathIdentity(dir)
}
