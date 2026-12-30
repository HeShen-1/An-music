//go:build windows

package main

import (
	"errors"
	"fmt"
	"os"
	"slices"
	"strings"
	"sync"
	"syscall"
	"unsafe"
)

const (
	windowsGUI    = true
	title         = "AnMusic 局域网共享"
	editorClass   = "AnMusicShareEditor"
	wmDestroy     = 0x0002
	wmClose       = 0x0010
	wmEndSession  = 0x0016
	wmSetFont     = 0x0030
	wmKeyDown     = 0x0100
	wmCommand     = 0x0111
	wmTimer       = 0x0113
	wmDropFiles   = 0x0233
	wmTray        = 0x8001
	wsCaption     = 0x00c00000
	wsSysMenu     = 0x00080000
	wsMinimizeBox = 0x00020000
	wsTabStop     = 0x00010000
	wsVScroll     = 0x00200000
	wsHScroll     = 0x00100000
	wsBorder      = 0x00800000
	wsChild       = 0x40000000
	wsVisible     = 0x10000000
	esReadOnly    = 0x0800
	esAutoHScroll = 0x0080
)

const (
	idToggle = iota + 100
	idFolders
	idAdd
	idRename
	idRemove
	idCopyKey
	idReset
	idHost
	idCopyPair
	idExit
	idRestore
	idSave
	idCancel
)

var (
	user32        = syscall.NewLazyDLL("user32.dll")
	kernel32      = syscall.NewLazyDLL("kernel32.dll")
	shell32       = syscall.NewLazyDLL("shell32.dll")
	ole32         = syscall.NewLazyDLL("ole32.dll")
	gdi32         = syscall.NewLazyDLL("gdi32.dll")
	createWindow  = user32.NewProc("CreateWindowExW")
	sendMessage   = user32.NewProc("SendMessageW")
	setWindowText = user32.NewProc("SetWindowTextW")
	enableWindow  = user32.NewProc("EnableWindow")
	showWindow    = user32.NewProc("ShowWindow")
	destroyWindow = user32.NewProc("DestroyWindow")
	foreground    = user32.NewProc("SetForegroundWindow")
	defaultProc   = user32.NewProc("DefWindowProcW")
)

type point struct{ x, y int32 }
type rect struct{ left, top, right, bottom int32 }
type message struct {
	hwnd    uintptr
	id      uint32
	w, l    uintptr
	time    uint32
	pt      point
	private uint32
}
type windowClass struct {
	style                              uint32
	proc                               uintptr
	classExtra, windowExtra            int32
	instance, icon, cursor, background uintptr
	menu, name                         *uint16
}

type window struct {
	*application
	className                                                string
	instance, hwnd, icon, font, dpi                          uintptr
	status, toggle, list, keyBox, hostBox, codeBox, copyPair uintptr
	editor, input                                            uintptr
	editing                                                  string
	tray                                                     bool
	taskbarCreated                                           uint32
	addMu                                                    sync.Mutex
	addErrs                                                  []error
	addQueue                                                 chan []string
	netTicks                                                 int
}

func wide(s string) *uint16 {
	p, _ := syscall.UTF16PtrFromString(s)
	return p
}

func text(hwnd uintptr, s string) {
	setWindowText.Call(hwnd, uintptr(unsafe.Pointer(wide(s))))
}

func messageBox(hwnd uintptr, body string, flags uintptr) uintptr {
	answer, _, _ := user32.NewProc("MessageBoxW").Call(hwnd, uintptr(unsafe.Pointer(wide(body))), uintptr(unsafe.Pointer(wide(title))), flags)
	return answer
}

func showError(err error) { messageBox(0, err.Error(), 0x10) }

// The GUI subsystem has no console by default. Reattach for terminal usage
// and refresh Go's startup handles, retaining redirected standard streams.
func prepareConsole(args []string) {
	if len(args) == 0 || !strings.HasPrefix(args[0], "-") {
		return
	}
	kernel32.NewProc("AttachConsole").Call(0xffffffff)
	attach := func(id int, stream **os.File, name string) {
		h, err := syscall.GetStdHandle(id)
		if err == nil && h != 0 && (*stream == nil || uintptr(h) != (*stream).Fd()) {
			*stream = os.NewFile(uintptr(h), name)
		}
	}
	attach(syscall.STD_INPUT_HANDLE, &os.Stdin, "stdin")
	attach(syscall.STD_OUTPUT_HANDLE, &os.Stdout, "stdout")
	attach(syscall.STD_ERROR_HANDLE, &os.Stderr, "stderr")
}

func runGUI(a *application) error {
	dpiAware := user32.NewProc("SetProcessDpiAwarenessContext")
	var ok uintptr
	if dpiAware.Find() == nil {
		ok, _, _ = dpiAware.Call(^uintptr(1)) // DPI_AWARENESS_CONTEXT_SYSTEM_AWARE
	}
	if ok == 0 {
		user32.NewProc("SetProcessDPIAware").Call()
	}
	if hr, _, _ := ole32.NewProc("OleInitialize").Call(0); int32(hr) < 0 {
		return fmt.Errorf("无法初始化文件夹选择器 (0x%x)", uint32(hr))
	}
	defer ole32.NewProc("OleUninitialize").Call()
	_, className := instanceNames(a.filename)
	w := &window{application: a, className: className, addQueue: make(chan []string, 16)}
	w.instance, _, _ = kernel32.NewProc("GetModuleHandleW").Call(0)
	w.icon, _, _ = user32.NewProc("LoadIconW").Call(0, 32512)
	cursor, _, _ := user32.NewProc("LoadCursorW").Call(0, 32512)
	wc := windowClass{proc: syscall.NewCallback(w.proc), instance: w.instance, icon: w.icon, cursor: cursor, background: 16}
	// Keep FindWindowW from matching the owned rename window.
	for _, name := range []string{className, editorClass} {
		wc.name = wide(name)
		if atom, _, err := user32.NewProc("RegisterClassW").Call(uintptr(unsafe.Pointer(&wc))); atom == 0 {
			return err
		}
	}
	dc, _, _ := user32.NewProc("GetDC").Call(0)
	w.dpi, _, _ = gdi32.NewProc("GetDeviceCaps").Call(dc, 90) // LOGPIXELSY
	user32.NewProc("ReleaseDC").Call(0, dc)
	if w.dpi == 0 {
		w.dpi = 96
	}
	w.font, _, _ = gdi32.NewProc("CreateFontW").Call(-w.px(16), 0, 0, 0, 400, 0, 0, 0, 1, 0, 0, 5, 0, uintptr(unsafe.Pointer(wide("Microsoft YaHei UI"))))
	defer gdi32.NewProc("DeleteObject").Call(w.font)
	h, err := w.frame(title+"  ·  "+a.name, 0, 700, 516)
	if err != nil {
		return err
	}
	w.hwnd = h
	go w.runFolderWorker()
	defer close(w.addQueue)
	if err := w.controls(); err != nil {
		destroyWindow.Call(h)
		return err
	}
	shell32.NewProc("DragAcceptFiles").Call(h, 1)
	created, _, _ := user32.NewProc("RegisterWindowMessageW").Call(uintptr(unsafe.Pointer(wide("TaskbarCreated"))))
	w.taskbarCreated = uint32(created)
	w.tray = w.notifyIcon(0)
	addErr := w.addDirs(a.dirs)
	startErr := a.start()
	w.refresh(0)
	showWindow.Call(h, 5)
	user32.NewProc("SetTimer").Call(h, 1, 1000, 0)
	w.report(errors.Join(a.startupWarning, addErr, startErr))
	return w.loop()
}

func (w *window) px(n int) uintptr { return (uintptr(n)*w.dpi + 48) / 96 }

func (w *window) frame(caption string, owner uintptr, width, height int) (uintptr, error) {
	className := w.className
	style := uintptr(wsCaption | wsSysMenu)
	x, y := uintptr(0x80000000), uintptr(0x80000000) // CW_USEDEFAULT
	if owner == 0 {
		style |= wsMinimizeBox
	} else {
		className = editorClass
		var parent rect
		user32.NewProc("GetWindowRect").Call(owner, uintptr(unsafe.Pointer(&parent)))
		x, y = uintptr(parent.left)+w.px(140), uintptr(parent.top)+w.px(145)
	}
	r := rect{right: int32(w.px(width)), bottom: int32(w.px(height))}
	user32.NewProc("AdjustWindowRect").Call(uintptr(unsafe.Pointer(&r)), style, 0)
	h, _, err := createWindow.Call(0, uintptr(unsafe.Pointer(wide(className))), uintptr(unsafe.Pointer(wide(caption))), style,
		x, y, uintptr(r.right-r.left), uintptr(r.bottom-r.top), owner, 0, w.instance, 0)
	if h == 0 {
		return 0, err
	}
	return h, nil
}

func (w *window) control(parent uintptr, class, label string, style, id uintptr, x, y, width, height int) uintptr {
	h, _, _ := createWindow.Call(0, uintptr(unsafe.Pointer(wide(class))), uintptr(unsafe.Pointer(wide(label))),
		wsChild|wsVisible|style, w.px(x), w.px(y), w.px(width), w.px(height), parent, id, w.instance, 0)
	sendMessage.Call(h, wmSetFont, w.font, 1)
	return h
}

func (w *window) controls() error {
	label := func(s string, x, y, width int) { w.control(w.hwnd, "STATIC", s, 0x80, 0, x, y, width, 24) }
	button := func(s string, id uintptr, x, y, width int) uintptr {
		return w.control(w.hwnd, "BUTTON", s, wsTabStop, id, x, y, width, 34)
	}
	w.status = w.control(w.hwnd, "STATIC", "", 0x4080, 0, 22, 22, 524, 26)
	w.toggle = button("启动共享", idToggle, 558, 15, 120)
	label("共享文件夹   ·   可将多个文件夹直接拖入窗口", 22, 66, 600)
	w.list = w.control(w.hwnd, "LISTBOX", "", wsBorder|wsTabStop|wsVScroll|wsHScroll|0x100|1, idFolders, 22, 96, 656, 144)
	button("添加文件夹", idAdd, 22, 250, 126)
	button("重命名", idRename, 158, 250, 100)
	button("移除", idRemove, 268, 250, 90)
	label("访问密钥", 22, 310, 90)
	w.keyBox = w.control(w.hwnd, "EDIT", "", wsBorder|wsTabStop|esReadOnly|esAutoHScroll, 0, 115, 306, 333, 29)
	button("复制密钥", idCopyKey, 458, 303, 105)
	button("重置密钥", idReset, 573, 303, 105)
	label("配对地址", 22, 358, 90)
	w.hostBox = w.control(w.hwnd, "COMBOBOX", "", wsTabStop|wsVScroll|3, idHost, 115, 354, 333, 200)
	w.copyPair = button("复制配对码", idCopyPair, 458, 350, 220)
	w.codeBox = w.control(w.hwnd, "EDIT", "", wsBorder|wsTabStop|esReadOnly|0x04|wsVScroll, 0, 22, 393, 656, 55)
	label("仅限可信局域网使用。关闭窗口后将继续在系统托盘运行。", 22, 472, 525)
	button("退出程序", idExit, 558, 465, 120)
	if w.list == 0 || w.hostBox == 0 || w.keyBox == 0 || w.codeBox == 0 || w.toggle == 0 {
		return errors.New("无法创建窗口控件")
	}
	return nil
}

func (w *window) loop() error {
	get := user32.NewProc("GetMessageW")
	dialog := user32.NewProc("IsDialogMessageW")
	translate := user32.NewProc("TranslateMessage")
	dispatch := user32.NewProc("DispatchMessageW")
	var msg message
	for {
		n, _, err := get.Call(uintptr(unsafe.Pointer(&msg)), 0, 0, 0)
		if int32(n) == -1 {
			return err
		}
		if n == 0 {
			return nil
		}
		target := w.hwnd
		if w.editor != 0 {
			target = w.editor
			if msg.id == wmKeyDown && (msg.w == 13 || msg.w == 27) {
				w.finishEdit(msg.w == 13)
				continue
			}
		}
		if handled, _, _ := dialog.Call(target, uintptr(unsafe.Pointer(&msg))); handled == 0 {
			translate.Call(uintptr(unsafe.Pointer(&msg)))
			dispatch.Call(uintptr(unsafe.Pointer(&msg)))
		}
	}
}

func (w *window) proc(h uintptr, msg uint32, wp, lp uintptr) uintptr {
	if h == w.editor {
		switch msg {
		case wmClose:
			w.finishEdit(false)
			return 0
		case wmCommand:
			id := wp & 0xffff
			if id == idSave || id == idCancel {
				w.finishEdit(id == idSave)
			}
			return 0
		}
	}
	if h == w.hwnd {
		if msg == w.taskbarCreated && msg != 0 {
			w.tray = w.notifyIcon(0)
			if !w.tray {
				w.restore()
			}
			return 0
		}
		switch msg {
		case wmCommand:
			id := wp & 0xffff
			if id == idHost && wp>>16 == 1 {
				text(w.codeBox, w.code())
			} else if wp>>16 == 0 {
				w.command(id)
			}
			return 0
		case wmActivateShare:
			w.restore()
			return 0
		case wmFoldersUpdated:
			w.addMu.Lock()
			errs := w.addErrs
			w.addErrs = nil
			w.addMu.Unlock()
			w.refresh(len(w.folders()) - 1)
			w.report(errors.Join(errs...))
			return 0
		case wmCopyData:
			return w.receiveFolders(lp)
		case wmDropFiles:
			paths := droppedPaths(wp)
			if w.editor == 0 {
				w.addAndRefresh(paths)
			}
			return 0
		case wmTimer:
			select {
			case err := <-w.done:
				w.stop()
				w.refresh(w.selected())
				w.restore()
				w.report(err)
			default:
				w.netTicks++
				if w.netTicks >= 5 {
					w.netTicks = 0
					if w.refreshNetworks() {
						w.refresh(w.selected())
					}
				}
			}
			return 0
		case wmTray:
			w.trayEvent(lp)
			return 0
		case wmClose:
			if w.tray || w.notifyIcon(0) {
				w.tray = true
				showWindow.Call(h, 0)
			} else {
				showWindow.Call(h, 6) // Keep a taskbar entry if Explorer is unavailable.
			}
			return 0
		case wmEndSession:
			if wp != 0 {
				destroyWindow.Call(h)
			}
			return 0
		case wmDestroy:
			if w.tray {
				w.notifyIcon(2)
			}
			w.stop()
			user32.NewProc("PostQuitMessage").Call(0)
			return 0
		}
	}
	result, _, _ := defaultProc.Call(h, uintptr(msg), wp, lp)
	return result
}

func (w *window) selected() int {
	index, _, _ := sendMessage.Call(w.list, 0x0188, 0, 0) // LB_GETCURSEL
	return int(int32(index))
}

func (w *window) code() string {
	index, _, _ := sendMessage.Call(w.hostBox, 0x0147, 0, 0) // CB_GETCURSEL
	if index >= uintptr(len(w.hosts)) || strings.HasPrefix(w.hosts[index], "127.") {
		return ""
	}
	return pairing(w.hosts[index], w.name, w.key, w.deviceID)
}

func (w *window) refresh(selection int) {
	active, folders := w.active(), w.folders()
	sendMessage.Call(w.list, 0x0184, 0, 0) // LB_RESETCONTENT
	longest := 0
	for _, f := range folders {
		line := f.Name + "   →   " + f.Path
		if !slices.Contains(active, f.Name) {
			line = "[不可用] " + line
		}
		sendMessage.Call(w.list, 0x0180, 0, uintptr(unsafe.Pointer(wide(line))))
		longest = max(longest, len([]rune(line)))
	}
	sendMessage.Call(w.list, 0x0194, w.px(longest*17), 0) // LB_SETHORIZONTALEXTENT
	if len(folders) > 0 {
		sendMessage.Call(w.list, 0x0186, uintptr(max(0, min(selection, len(folders)-1))), 0)
	}
	text(w.keyBox, w.key)
	previous, _, _ := sendMessage.Call(w.hostBox, 0x0147, 0, 0)
	sendMessage.Call(w.hostBox, 0x014b, 0, 0) // CB_RESETCONTENT
	for _, host := range w.hosts {
		sendMessage.Call(w.hostBox, 0x0143, 0, uintptr(unsafe.Pointer(wide(host))))
	}
	if previous >= uintptr(len(w.hosts)) {
		previous = 0
	}
	sendMessage.Call(w.hostBox, 0x014e, previous, 0)
	text(w.codeBox, w.code())
	if w.server != nil {
		text(w.toggle, "停止共享")
		status := "共享中"
		hasLan := len(w.hosts) > 0 && !strings.HasPrefix(w.hosts[0], "127.")
		if !hasLan {
			status = "仅检测到本机地址"
		}
		text(w.status, fmt.Sprintf("%s   ·   %d 个文件夹   ·   %s", status, len(active), strings.Join(w.hosts, "   ")))
		if hasLan {
			enableWindow.Call(w.copyPair, 1)
		} else {
			enableWindow.Call(w.copyPair, 0)
		}
	} else {
		text(w.toggle, "启动共享")
		text(w.status, fmt.Sprintf("已停止共享   ·   %d 个可用文件夹", len(active)))
		enableWindow.Call(w.copyPair, 0)
	}
}

func (w *window) report(err error) {
	if err != nil {
		messageBox(w.hwnd, err.Error(), 0x30)
	}
}

func (w *window) runFolderWorker() {
	for paths := range w.addQueue {
		err := w.addDirs(paths)
		if err != nil {
			w.addMu.Lock()
			w.addErrs = append(w.addErrs, err)
			w.addMu.Unlock()
		}
		user32.NewProc("PostMessageW").Call(w.hwnd, wmFoldersUpdated, 0, 0)
	}
}

func (w *window) addAndRefresh(paths []string) {
	select {
	case w.addQueue <- slices.Clone(paths):
	default:
		w.report(errors.New("当前正在处理其他文件夹添加任务，请稍候重试"))
	}
}

func (w *window) command(id uintptr) {
	if w.editor != 0 {
		foreground.Call(w.editor)
		return
	}
	index := w.selected()
	var err error
	switch id {
	case idToggle:
		if w.server == nil {
			err = w.start()
		} else {
			w.stop()
		}
	case idAdd:
		dir := w.pickDir()
		if dir == "" {
			return
		}
		err = w.add(dir)
		index = len(w.folders()) - 1
	case idRename, idRemove:
		folders := w.folders()
		if index < 0 || index >= len(folders) {
			w.report(errors.New("请先选择一个共享文件夹"))
			return
		}
		name := folders[index].Name
		if id == idRename {
			w.report(w.beginEdit(name))
			return
		}
		err = w.remove(name)
	case idCopyKey:
		w.report(w.copyText(w.key))
		return
	case idCopyPair:
		w.report(w.copyText(w.code()))
		return
	case idReset:
		if messageBox(w.hwnd, "确定重置固定访问密钥？所有设备都需要使用新密钥重新连接。", 0x124) != 6 {
			return
		}
		var key string
		key, err = w.resetKey()
		if err == nil {
			w.key = key
		}
	case idRestore:
		w.restore()
		return
	case idExit:
		destroyWindow.Call(w.hwnd)
		return
	default:
		return
	}
	w.refresh(index)
	w.report(err)
}

// An owned window with a disabled parent uses the same UI message pump.
func (w *window) beginEdit(name string) error {
	h, err := w.frame("重命名共享文件夹", w.hwnd, 420, 148)
	if err != nil {
		return err
	}
	w.editor, w.editing = h, name
	w.control(h, "STATIC", "共享别名（不会更改磁盘上的文件夹名称）", 0, 0, 18, 14, 382, 24)
	w.input = w.control(h, "EDIT", name, wsTabStop|wsBorder|esAutoHScroll, 0, 18, 46, 384, 30)
	w.control(h, "BUTTON", "确定", wsTabStop|1, idSave, 196, 94, 98, 34)
	w.control(h, "BUTTON", "取消", wsTabStop, idCancel, 304, 94, 98, 34)
	enableWindow.Call(w.hwnd, 0)
	showWindow.Call(h, 5)
	user32.NewProc("SetFocus").Call(w.input)
	sendMessage.Call(w.input, 0xb1, 0, ^uintptr(0)) // EM_SETSEL
	return nil
}

func (w *window) finishEdit(save bool) {
	if save {
		n, _, _ := user32.NewProc("GetWindowTextLengthW").Call(w.input)
		buf := make([]uint16, n+1)
		user32.NewProc("GetWindowTextW").Call(w.input, uintptr(unsafe.Pointer(&buf[0])), n+1)
		if err := w.rename(w.editing, syscall.UTF16ToString(buf)); err != nil {
			messageBox(w.editor, err.Error(), 0x30)
			return
		}
		w.refresh(w.selected())
	}
	h := w.editor
	w.editor = 0
	enableWindow.Call(w.hwnd, 1)
	destroyWindow.Call(h)
	foreground.Call(w.hwnd)
}

func (w *window) pickDir() string {
	var display, path [260]uint16
	browse := struct {
		owner, root     uintptr
		display, title  *uint16
		flags           uint32
		callback, param uintptr
		image           int32
	}{owner: w.hwnd, display: &display[0], title: wide("选择要共享的文件夹"), flags: 0x41} // BIF_NEWDIALOGSTYLE | BIF_RETURNONLYFSDIRS
	id, _, _ := shell32.NewProc("SHBrowseForFolderW").Call(uintptr(unsafe.Pointer(&browse)))
	if id == 0 {
		return ""
	}
	defer ole32.NewProc("CoTaskMemFree").Call(id)
	if ok, _, _ := shell32.NewProc("SHGetPathFromIDListW").Call(id, uintptr(unsafe.Pointer(&path[0]))); ok == 0 {
		w.report(errors.New("无法读取文件夹路径，请尝试直接拖入"))
		return ""
	}
	return syscall.UTF16ToString(path[:])
}

func droppedPaths(drop uintptr) []string {
	defer shell32.NewProc("DragFinish").Call(drop)
	query := shell32.NewProc("DragQueryFileW")
	n, _, _ := query.Call(drop, 0xffffffff, 0, 0)
	var paths []string
	for i := uintptr(0); i < n; i++ {
		size, _, _ := query.Call(drop, i, 0, 0)
		buf := make([]uint16, size+1)
		if read, _, _ := query.Call(drop, i, uintptr(unsafe.Pointer(&buf[0])), size+1); read > 0 {
			paths = append(paths, syscall.UTF16ToString(buf))
		}
	}
	return paths
}

func (w *window) copyText(s string) error {
	if s == "" {
		return errors.New("请先启动共享")
	}
	data, err := syscall.UTF16FromString(s)
	if err != nil {
		return err
	}
	if ok, _, _ := user32.NewProc("OpenClipboard").Call(w.hwnd); ok == 0 {
		return errors.New("剪贴板被占用，请重试")
	}
	defer user32.NewProc("CloseClipboard").Call()
	size := uintptr(len(data) * 2)
	mem, _, err := kernel32.NewProc("GlobalAlloc").Call(2, size) // GMEM_MOVEABLE
	if mem == 0 {
		return err
	}
	dst, _, err := kernel32.NewProc("GlobalLock").Call(mem)
	if dst == 0 {
		kernel32.NewProc("GlobalFree").Call(mem)
		return err
	}
	kernel32.NewProc("RtlMoveMemory").Call(dst, uintptr(unsafe.Pointer(&data[0])), size)
	kernel32.NewProc("GlobalUnlock").Call(mem)
	user32.NewProc("EmptyClipboard").Call()
	if ok, _, err := user32.NewProc("SetClipboardData").Call(13, mem); ok == 0 { // CF_UNICODETEXT
		kernel32.NewProc("GlobalFree").Call(mem)
		return err
	}
	return nil // Clipboard owns mem.
}
