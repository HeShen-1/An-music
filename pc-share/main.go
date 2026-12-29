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
	"strconv"
	"strings"
	"syscall"
	"time"
	"unicode"
)

const defaultPort = 9836

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "启动或运行失败：", err)
		pauseOnError()
		os.Exit(1)
	}
}

func run() error {
	hostname, _ := os.Hostname()
	flags := flag.NewFlagSet("anmusic-share", flag.ContinueOnError)
	dir := flags.String("dir", "", "要共享的文件夹，也可直接拖入")
	port := flags.Int("port", defaultPort, "HTTP 端口")
	name := flags.String("name", hostname, "局域网显示名称")
	var ephemeral bool
	flags.BoolVar(&ephemeral, "ephemeral", false, "使用一次性密钥")
	flags.BoolVar(&ephemeral, "e", false, "同 --ephemeral")
	custom := flags.String("key", "", "自定义密钥，至少 4 个字符")
	reset := flags.Bool("reset-key", false, "生成并保存新固定密钥")
	disableDiscovery := flags.Bool("no-discovery", false, "关闭 mDNS 和 UDP 自动发现")
	if err := flags.Parse(os.Args[1:]); err != nil {
		if errors.Is(err, flag.ErrHelp) {
			return nil
		}
		return err
	}
	var forcedPort, explicitKey bool
	flags.Visit(func(f *flag.Flag) {
		if f.Name == "port" {
			forcedPort = true
		}
		if f.Name == "key" {
			explicitKey = true
		}
	})
	if explicitKey && *custom == "" {
		return errors.New("密钥不能为空")
	}
	if flags.NArg() > 1 || flags.NArg() == 1 && *dir != "" {
		return errors.New("请指定一个文件夹")
	}
	if flags.NArg() == 1 {
		*dir = flags.Arg(0)
	}
	configDir, err := os.UserConfigDir()
	if err != nil {
		return err
	}
	filename := filepath.Join(configDir, "AnMusicShare", "config.json")
	c, err := loadConfig(filename)
	if err != nil {
		return fmt.Errorf("读取配置失败 %s: %w", filename, err)
	}
	key, err := c.accessKey(*custom, ephemeral, *reset)
	if err != nil {
		return err
	}
	if *dir == "" {
		*dir = promptDir(os.Stdin, os.Stdout, c.LastDir)
		if *dir == "" {
			return errors.New("未指定文件夹")
		}
	}
	box, err := openSandbox(*dir)
	if err != nil {
		return err
	}
	defer box.root.Close()
	ln, err := listenHTTP(*port, forcedPort)
	if err != nil {
		return err
	}
	defer ln.Close()
	c.LastDir = box.dir
	if err := c.save(filename); err != nil {
		return fmt.Errorf("保存配置失败: %w", err)
	}
	actual := ln.Addr().(*net.TCPAddr).Port
	label := deviceName(*name)
	networks := lanNetworks()
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if !*disableDiscovery {
		closeDiscovery := startDiscovery(label, actual, networks)
		defer closeDiscovery()
	}
	mode := "固定密钥"
	if ephemeral {
		mode = "一次性随机密钥"
		if *custom != "" {
			mode = "一次性自定义密钥"
		}
	}
	fmt.Printf("AnMusic 局域网只读共享 · %s\n共享目录：%s\n%s：%s\n", label, box.dir, mode, key)
	if len(networks) == 0 {
		fmt.Println("未检测到局域网 IPv4 地址，仅显示本机地址。")
		printCodes("127.0.0.1", actual, label, key)
	}
	for _, lan := range networks {
		printCodes(lan.ip.String(), actual, label, key)
	}
	fmt.Println("仅在可信局域网使用。Windows 防火墙首次询问时请选择专用网络。\n请勿公开密钥或完整配对码。按 Ctrl+C 停止共享。")
	server := &http.Server{Handler: newShare(box, key), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 30 * time.Second, IdleTimeout: 60 * time.Second, MaxHeaderBytes: 32 << 10}
	done := make(chan error, 1)
	go func() { done <- server.Serve(ln) }()
	select {
	case err := <-done:
		return err
	case <-ctx.Done():
		stop()
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := server.Shutdown(ctx); err != nil {
			return server.Close()
		}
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

func pairing(host, name, key string) string {
	escape := func(v string) string { return strings.ReplaceAll(url.QueryEscape(v), "+", "%20") }
	code := "anmusic-lan://" + host + "?name=" + escape(name)
	if key != "" {
		code += "&key=" + escape(key) + "&root=/"
	}
	return code
}

func printCodes(ip string, port int, name, key string) {
	host := net.JoinHostPort(ip, strconv.Itoa(port))
	fmt.Printf("\n访问地址：http://%s\n无密钥地址：%s\n完整配对码：%s\n", host, pairing(host, name, ""), pairing(host, name, key))
}
