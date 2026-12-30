//go:build windows

package main

import (
	"errors"
	"path/filepath"
	"syscall"
	"time"
	"unsafe"
)

const (
	wmCopyData      = 0x004a
	wmActivateShare = 0x8002     // WM_APP + 2
	folderMagic     = 0x414D5301 // AMS, version 1
)

// COPYDATASTRUCT. The receiving window may only read data during WM_COPYDATA.
type copyData struct {
	magic uintptr
	size  uint32
	data  *byte
}

// Keep the named object alive without taking thread-affine mutex ownership.
// The CLI goroutine may close its handle on a different OS thread.
func acquireSingleInstance(filename string) (func(), error) {
	mutex, _ := instanceNames(filename)
	handle, _, err := kernel32.NewProc("CreateMutexW").Call(0, 0, uintptr(unsafe.Pointer(wide(mutex))))
	if handle == 0 {
		return nil, err
	}
	if err == syscall.ERROR_ALREADY_EXISTS {
		syscall.CloseHandle(syscall.Handle(handle))
		return nil, errInstanceRunning
	}
	return func() { syscall.CloseHandle(syscall.Handle(handle)) }, nil
}

func forwardLaunch(class string, dirs []string) error {
	find := user32.NewProc("FindWindowW")
	name := wide(class)
	deadline := time.Now().Add(time.Second)
	var hwnd uintptr
	for {
		hwnd, _, _ = find.Call(uintptr(unsafe.Pointer(name)), 0)
		if hwnd != 0 {
			break
		}
		if time.Now().After(deadline) {
			return errors.New("已有实例正在使用此配置，请检查命令行实例或等待共享窗口就绪后重试")
		}
		time.Sleep(50 * time.Millisecond)
	}

	// Pass the foreground permission of a launch from Explorer to the GUI.
	var pid uint32
	user32.NewProc("GetWindowThreadProcessId").Call(hwnd, uintptr(unsafe.Pointer(&pid)))
	if pid != 0 {
		user32.NewProc("AllowSetForegroundWindow").Call(uintptr(pid))
	}
	posted, _, err := user32.NewProc("PostMessageW").Call(hwnd, wmActivateShare, 0, 0)
	if len(dirs) == 0 {
		if posted == 0 {
			return err
		}
		return nil
	}
	// The running GUI may have a different working directory.
	paths := make([]string, 0, len(dirs))
	for _, dir := range dirs {
		if dir == "" {
			return errors.New("文件夹路径为空")
		}
		abs, err := filepath.Abs(dir)
		if err != nil {
			return err
		}
		paths = append(paths, abs)
	}
	data, err := encodeFolders(paths)
	if err != nil {
		return err
	}
	packet := copyData{magic: folderMagic, size: uint32(len(data)), data: &data[0]}
	if ok, _, _ := sendMessage.Call(hwnd, wmCopyData, 0, uintptr(unsafe.Pointer(&packet))); ok == 0 {
		return errors.New("无法将文件夹发送到已有的共享窗口")
	}
	return nil
}

func (w *window) receiveFolders(lp uintptr) uintptr {
	if lp == 0 {
		return 0
	}
	var packet copyData
	kernel32.NewProc("RtlMoveMemory").Call(uintptr(unsafe.Pointer(&packet)), lp, unsafe.Sizeof(packet))
	if packet.magic != folderMagic || packet.data == nil || packet.size == 0 || packet.size > maxFolderPayload {
		return 0
	}
	paths, err := decodeFolders(unsafe.Slice(packet.data, packet.size))
	if err != nil {
		return 0
	}
	// The decoded strings belong to Go. Let the sender exit even if a
	// directory is offline or the user needs to dismiss a warning.
	user32.NewProc("ReplyMessage").Call(1)
	w.restore()
	w.addAndRefresh(paths)
	return 1
}
