//go:build windows

package main

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unsafe"
)

const (
	wmCopyData       = 0x004a
	wmActivateShare  = 0x8002     // WM_APP + 2
	wmFoldersUpdated = 0x8003     // WM_APP + 3
	folderMagic      = 0x414D5301 // AMS, version 1
)

// COPYDATASTRUCT. The receiving window may only read data during WM_COPYDATA.
type copyData struct {
	magic uintptr
	size  uint32
	data  *byte
}

// Lock a stable sidecar file with zero sharing across sessions AND hold the legacy
// named mutex so old and new pc-share.exe builds remain mutually exclusive.
func acquireSingleInstance(filename string) (func(), error) {
	if err := os.MkdirAll(filepath.Dir(filename), 0700); err != nil {
		return nil, err
	}
	ptr, err := syscall.UTF16PtrFromString(filename + ".lock")
	if err != nil {
		return nil, err
	}
	handle, err := syscall.CreateFile(
		ptr,
		syscall.GENERIC_READ|syscall.GENERIC_WRITE,
		0, // exclusive across sessions
		nil,
		syscall.OPEN_ALWAYS,
		syscall.FILE_ATTRIBUTE_NORMAL,
		0,
	)
	if err != nil {
		if errors.Is(err, syscall.Errno(32)) || errors.Is(err, syscall.Errno(33)) {
			return nil, errInstanceRunning
		}
		return nil, err
	}
	mutexName, _ := instanceNames(filename)
	mutexHandle, _, mutexErr := kernel32.NewProc("CreateMutexW").Call(0, 0, uintptr(unsafe.Pointer(wide(mutexName))))
	if mutexHandle == 0 {
		syscall.CloseHandle(handle)
		return nil, mutexErr
	}
	if mutexErr == syscall.ERROR_ALREADY_EXISTS {
		syscall.CloseHandle(syscall.Handle(mutexHandle))
		syscall.CloseHandle(handle)
		return nil, errInstanceRunning
	}
	return func() {
		syscall.CloseHandle(syscall.Handle(mutexHandle))
		syscall.CloseHandle(handle)
	}, nil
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
	var result uintptr
	// Use a bounded timeout so an unresponsive UI never blocks the launcher indefinitely.
	if ok, _, _ := user32.NewProc("SendMessageTimeoutW").Call(
		hwnd, wmCopyData, 0, uintptr(unsafe.Pointer(&packet)),
		0x0002, 3000, uintptr(unsafe.Pointer(&result)),
	); ok == 0 || result == 0 {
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
	// The decoded strings belong to Go. Reply immediately so the sender exits cleanly.
	user32.NewProc("ReplyMessage").Call(1)
	w.restore()
	if !w.confirmHandoffFolders(paths) {
		return 1
	}
	w.addAndRefresh(paths)
	return 1
}

func (w *window) confirmHandoffFolders(paths []string) bool {
	var b strings.Builder
	b.WriteString("其他启动请求尝试添加以下共享文件夹，是否允许？\n")
	for _, p := range paths {
		b.WriteString("\n• ")
		b.WriteString(p)
		if strings.HasPrefix(p, `\\`) {
			b.WriteString("  [网络路径]")
		}
	}
	// MB_YESNO (0x4) | MB_ICONQUESTION (0x20) | MB_DEFBUTTON2 (0x100)
	return messageBox(w.hwnd, b.String(), 0x124) == 6
}
