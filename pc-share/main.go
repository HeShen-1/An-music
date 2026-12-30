package main

import (
	"bufio"
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"syscall"
	"time"
	"unicode"
)

const defaultPort = 9836

type options struct {
	dirs, explicitFlags                                      []string
	name, custom                                             string
	ollamaURL, ollamaModel, asrCmd, ffmpegPath               string
	port                                                     int
	forcedPort, ephemeral, reset, disableDiscovery, headless bool
}

func parseOptions(args []string) (options, error) {
	var opts options
	hostname, _ := os.Hostname()
	flags := flag.NewFlagSet("anmusic-share", flag.ContinueOnError)
	flags.Func("dir", "要共享的文件夹，可多次指定或直接传入多个路径", func(dir string) error {
		if dir == "" {
			return errors.New("目录不能为空")
		}
		opts.dirs = append(opts.dirs, dir)
		return nil
	})
	flags.IntVar(&opts.port, "port", defaultPort, "HTTP 端口")
	flags.StringVar(&opts.name, "name", hostname, "局域网显示名称")
	flags.BoolVar(&opts.ephemeral, "ephemeral", false, "使用一次性密钥")
	flags.BoolVar(&opts.ephemeral, "e", false, "同 --ephemeral")
	flags.StringVar(&opts.custom, "key", "", "自定义密钥，至少 4 个字符")
	flags.BoolVar(&opts.reset, "reset-key", false, "生成并保存新固定密钥")
	flags.BoolVar(&opts.disableDiscovery, "no-discovery", false, "关闭 mDNS 和 UDP 自动发现")
	flags.BoolVar(&opts.headless, "headless", false, "命令行模式")
	flags.StringVar(&opts.ollamaURL, "ollama-url", "", "局域网 Ollama 地址（默认 http://127.0.0.1:11434）")
	flags.StringVar(&opts.ollamaModel, "ollama-model", "", "Ollama 日译中模型名（留空则自动选择）")
	flags.StringVar(&opts.asrCmd, "asr-cmd", "", "ASR 命令模板（支持 {audio} {lang} {out}）")
	flags.StringVar(&opts.ffmpegPath, "ffmpeg", "", "ffmpeg 可执行文件路径")
	if err := flags.Parse(args); err != nil {
		return opts, err
	}
	flags.Visit(func(f *flag.Flag) {
		opts.explicitFlags = append(opts.explicitFlags, f.Name)
	})
	opts.forcedPort = slices.Contains(opts.explicitFlags, "port")
	if slices.Contains(opts.explicitFlags, "key") && opts.custom == "" {
		return opts, errors.New("密钥不能为空")
	}
	// Go stops parsing at the first positional path. Reject misplaced known
	// options before acquiring locks, saving config, or starting the server
	// unless "--" explicitly terminated option parsing.
	restStart := len(args) - flags.NArg()
	explicitEnd := restStart > 0 && args[restStart-1] == "--"
	if !explicitEnd {
		for _, arg := range flags.Args() {
			if strings.HasPrefix(arg, "-") {
				name, _, _ := strings.Cut(strings.TrimLeft(arg, "-"), "=")
				if flags.Lookup(name) != nil {
					return opts, fmt.Errorf("选项 %s 必须放在文件夹路径之前（如需共享以 - 开头的目录请在其前加 --）", arg)
				}
			}
		}
	}
	opts.name = deviceName(opts.name)
	opts.dirs = append(opts.dirs, flags.Args()...)
	return opts, nil
}

func main() {
	prepareConsole(os.Args[1:])
	opts, err := parseOptions(os.Args[1:])
	if errors.Is(err, flag.ErrHelp) {
		return
	}
	gui := windowsGUI && !opts.headless
	if err == nil {
		err = run(opts, gui)
	}
	if err != nil {
		if gui {
			showError(err)
		} else {
			fmt.Fprintln(os.Stderr, "启动或运行失败：", err)
		}
		os.Exit(1)
	}
}

func run(opts options, gui bool) error {
	configDir, err := os.UserConfigDir()
	if err != nil {
		return err
	}
	filename, err := filepath.Abs(filepath.Join(configDir, "AnMusicShare", "config.json"))
	if err != nil {
		return err
	}
	if gui {
		runtime.LockOSThread()
		defer runtime.UnlockOSThread()
	}
	release, err := acquireSingleInstance(filename)
	if errors.Is(err, errInstanceRunning) && gui {
		if hasSecondaryLaunchConflicts(opts) {
			return errors.New("已有 AnMusic 共享实例正在后台运行，无法同时使用 --ephemeral / --key / --reset-key / --port / --no-discovery 等参数；请先从系统托盘退出原实例后重试。")
		}
		_, class := instanceNames(filename)
		return forwardLaunch(class, opts.dirs)
	}
	if err != nil {
		return err
	}
	defer release()
	c, err := loadConfig(filename)
	if err != nil {
		return fmt.Errorf("读取配置失败 %s: %w", filename, err)
	}
	key, err := c.accessKey(opts.custom, opts.ephemeral, opts.reset)
	if err != nil {
		return err
	}
	dirs := opts.dirs
	if gui {
		dirs = nil
	} else if len(dirs) == 0 && len(c.Folders) == 0 {
		dir := promptDir(os.Stdin, os.Stdout, c.LastDir)
		if dir == "" {
			return errors.New("未指定文件夹")
		}
		dirs = []string{dir}
	}
	store, err := openStore(filename, c, dirs)
	if err != nil {
		return err
	}
	defer store.close()
	subCfg := subtitleConfig{
		OllamaURL:   firstNonEmpty(opts.ollamaURL, c.OllamaURL),
		OllamaModel: firstNonEmpty(opts.ollamaModel, c.OllamaModel),
		AsrCommand:  firstNonEmpty(opts.asrCmd, c.AsrCommand),
		FFmpegPath:  firstNonEmpty(opts.ffmpegPath, c.FFmpegPath),
	}
	a := &application{share: newShareWithSubtitles(store, key, subCfg), options: opts, key: key}
	defer a.stop()
	if gui {
		return runGUI(a)
	}
	return a.runCLI()
}

// The UI thread (or CLI main goroutine) owns the service lifecycle.
// HTTP handlers only see the synchronized share.
type application struct {
	*share
	options
	key           string
	actualPort    int
	hosts         []string
	networkSig    string
	server        *http.Server
	stopDiscovery func()
	done          chan error
}

func hostsForNetworks(networks []network, port int) ([]string, string) {
	var hosts []string
	for _, lan := range networks {
		hosts = append(hosts, net.JoinHostPort(lan.ip.String(), strconv.Itoa(port)))
	}
	sig := strings.Join(hosts, ",")
	if len(hosts) == 0 {
		hosts = []string{net.JoinHostPort("127.0.0.1", strconv.Itoa(port))}
	}
	return hosts, sig
}

func (a *application) start() error {
	ln, err := listenHTTP(a.port, a.forcedPort)
	if err != nil {
		return err
	}
	actual := ln.Addr().(*net.TCPAddr).Port
	a.actualPort = actual
	networks := lanNetworks()
	if !a.disableDiscovery {
		a.stopDiscovery = startDiscovery(a.name, actual, networks, a.deviceID)
	}
	a.hosts, a.networkSig = hostsForNetworks(networks, actual)
	server := &http.Server{Handler: a.share, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 30 * time.Second, IdleTimeout: 60 * time.Second, MaxHeaderBytes: 32 << 10}
	done := make(chan error, 1)
	a.server, a.done = server, done
	go func() { done <- server.Serve(ln) }()
	return nil
}

// Reconcile advertised hosts and mDNS/UDP discovery after Wi-Fi switch, DHCP renewal, or sleep/wake.
func (a *application) refreshNetworks() bool {
	if a.server == nil || a.actualPort == 0 {
		return false
	}
	networks := lanNetworks()
	hosts, sig := hostsForNetworks(networks, a.actualPort)
	if sig == a.networkSig {
		return false
	}
	if a.stopDiscovery != nil {
		a.stopDiscovery()
		a.stopDiscovery = nil
	}
	a.hosts, a.networkSig = hosts, sig
	if !a.disableDiscovery {
		a.stopDiscovery = startDiscovery(a.name, a.actualPort, networks, a.deviceID)
	}
	return true
}

func (a *application) stop() {
	if a.server == nil {
		return
	}
	if a.stopDiscovery != nil {
		a.stopDiscovery()
		a.stopDiscovery = nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	if err := a.server.Shutdown(ctx); err != nil {
		a.server.Close()
	}
	a.server, a.done, a.hosts, a.actualPort, a.networkSig = nil, nil, nil, 0, ""
}

func (a *application) runCLI() error {
	active := a.active()
	if len(active) == 0 {
		return errors.New("无可用的共享目录，请检查路径或使用 --dir")
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if err := a.start(); err != nil {
		return err
	}
	if a.startupWarning != nil {
		fmt.Fprintln(os.Stderr, a.startupWarning)
	}
	fmt.Printf("AnMusic 局域网只读共享 · %s\n", a.name)
	for _, f := range a.folders() {
		if slices.Contains(active, f.Name) {
			fmt.Printf("共享目录：%s → %s\n", f.Name, f.Path)
		} else {
			fmt.Fprintln(os.Stderr, "目录不可用：", f.Path)
		}
	}
	mode := "固定密钥"
	if a.ephemeral {
		mode = "一次性密钥"
	}
	fmt.Printf("%s：%s\n", mode, a.key)
	if strings.HasPrefix(a.hosts[0], "127.") {
		fmt.Println("未检测到局域网 IPv4 地址，仅显示本机地址。")
	}
	for _, host := range a.hosts {
		fmt.Printf("\n访问地址：http://%s\n无密钥地址：%s\n完整配对码：%s\n", host, pairing(host, a.name, "", a.deviceID), pairing(host, a.name, a.key, a.deviceID))
	}
	fmt.Println("仅在可信局域网使用。Windows 防火墙首次询问时请选择专用网络。\n请勿公开密钥或完整配对码。按 Ctrl+C 停止共享。")
	select {
	case err := <-a.done:
		return err
	case <-ctx.Done():
		return nil
	}
}

func promptDir(in io.Reader, out io.Writer, last string) string {
	if info, err := os.Stat(last); err == nil && info.IsDir() {
		fmt.Fprintf(out, "[回车使用上次目录: %s] 或输入/拖入新文件夹路径: ", last)
	} else {
		last = ""
		fmt.Fprint(out, "请输入或拖入文件夹路径: ")
	}
	line, err := bufio.NewReader(in).ReadString('\n')
	if err != nil && line == "" {
		return ""
	}
	p := strings.TrimSpace(line)
	if len(p) >= 2 && (p[0] == '"' || p[0] == '\'') && p[len(p)-1] == p[0] {
		p = strings.TrimSpace(p[1 : len(p)-1])
	}
	if p == "" {
		return last
	}
	return p
}

func listenHTTP(port int, forced bool) (net.Listener, error) {
	if port < 1 || port > 65535 {
		return nil, errors.New("端口应在 1 到 65535 之间")
	}
	end := port
	if !forced && port == defaultPort {
		end += 20
	}
	var err error
	for p := port; p <= end; p++ {
		var ln net.Listener
		ln, err = net.Listen("tcp4", ":"+strconv.Itoa(p))
		if err == nil {
			return ln, nil
		}
	}
	return nil, err
}

func deviceName(name string) string {
	var s strings.Builder
	for _, r := range strings.TrimSpace(name) {
		if unicode.IsControl(r) || strings.ContainsRune(".\\/", r) {
			r = '-'
		}
		if s.Len()+len(string(r)) > 63 {
			break
		}
		s.WriteRune(r)
	}
	if s.Len() == 0 {
		return "AnMusic"
	}
	return s.String()
}

func pairing(host, name, key, id string) string {
	escape := func(v string) string { return strings.ReplaceAll(url.QueryEscape(v), "+", "%20") }
	code := "anmusic-lan://" + host + "?name=" + escape(name)
	if key != "" {
		code += "&key=" + escape(key)
	}
	return code + "&root=/&id=" + id
}

func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}
