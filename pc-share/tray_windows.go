//go:build windows

package main

import (
	"syscall"
	"unsafe"
)

// NOTIFYICONDATAW with the default (legacy) mouse message callback format.
type notifyIconData struct {
	size                uint32
	hwnd                uintptr
	id, flags, callback uint32
	icon                uintptr
	tip                 [128]uint16
	state, stateMask    uint32
	info                [256]uint16
	version             uint32
	infoTitle           [64]uint16
	infoFlags           uint32
	guid                [16]byte
	balloonIcon         uintptr
}

func (w *window) notifyIcon(action uintptr) bool {
	data := notifyIconData{hwnd: w.hwnd, id: 1, flags: 7, callback: wmTray, icon: w.icon}
	data.size = uint32(unsafe.Sizeof(data))
	tip, _ := syscall.UTF16FromString(title)
	copy(data.tip[:], tip)
	ok, _, _ := shell32.NewProc("Shell_NotifyIconW").Call(action, uintptr(unsafe.Pointer(&data)))
	return ok != 0
}

func (w *window) restore() {
	showWindow.Call(w.hwnd, 9) // SW_RESTORE
	if w.editor != 0 {
		foreground.Call(w.editor)
	} else {
		foreground.Call(w.hwnd)
	}
}

func (w *window) trayEvent(event uintptr) {
	switch event {
	case 0x0202, 0x0203: // WM_LBUTTONUP, WM_LBUTTONDBLCLK
		w.restore()
	case 0x0205: // WM_RBUTTONUP
		if w.editor != 0 {
			w.restore()
			return
		}
		menu, _, _ := user32.NewProc("CreatePopupMenu").Call()
		if menu == 0 {
			return
		}
		defer user32.NewProc("DestroyMenu").Call(menu)
		appendItem := user32.NewProc("AppendMenuW")
		item := func(id uintptr, label string) {
			var flags uintptr
			if id == idCopyPair && w.server == nil {
				flags = 1
			}
			appendItem.Call(menu, flags, id, uintptr(unsafe.Pointer(wide(label))))
		}
		item(idRestore, "显示主窗口")
		item(idCopyKey, "复制访问密钥")
		item(idCopyPair, "复制配对码")
		appendItem.Call(menu, 0x800, 0, 0)
		item(idExit, "退出（停止共享）")
		var pos point
		user32.NewProc("GetCursorPos").Call(uintptr(unsafe.Pointer(&pos)))
		foreground.Call(w.hwnd)
		id, _, _ := user32.NewProc("TrackPopupMenu").Call(menu, 0x182, uintptr(pos.x), uintptr(pos.y), 0, w.hwnd, 0)
		user32.NewProc("PostMessageW").Call(w.hwnd, 0, 0, 0)
		if id != 0 {
			w.command(id)
		}
	}
}
