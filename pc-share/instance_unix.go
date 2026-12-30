//go:build unix

package main

import (
	"os"
	"path/filepath"
	"syscall"
)

func acquireSingleInstance(filename string) (func(), error) {
	if err := os.MkdirAll(filepath.Dir(filename), 0700); err != nil {
		return nil, err
	}
	// Config saves replace the inode. Keep a stable lock file even after close.
	f, err := os.OpenFile(filename+".lock", os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, err
	}
	if err := syscall.Flock(int(f.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		f.Close()
		if err == syscall.EWOULDBLOCK {
			return nil, errInstanceRunning
		}
		return nil, err
	}
	return func() { f.Close() }, nil
}
