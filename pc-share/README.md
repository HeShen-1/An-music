# AnMusic 局域网共享工具

在可信局域网内，把一个文件夹里的个人音频、视频和图片只读共享给手机。

## Windows 快速开始

1. 将文件夹拖到 `anmusic-share.exe` 图标上。也可以双击程序，输入或拖入文件夹路径，按回车确认。上次目录仍有效时，直接回车可继续使用。
2. Windows 防火墙首次询问时，只允许**专用网络**。电脑和手机连接同一局域网。
3. 在 AnMusic「远程 → 局域网电脑」选择电脑，输入窗口显示的访问密钥。找不到设备时，可粘贴完整配对码，或使用同一网段的地址并单独输入密钥。
4. 共享期间保持窗口打开。按 `Ctrl+C` 停止共享。

## 命令行

在程序所在目录打开 PowerShell，选项放在文件夹路径之前。

```powershell
.\anmusic-share.exe "D:\我的音乐"
.\anmusic-share.exe --dir "D:\媒体" --name "书房电脑" --port 9840
.\anmusic-share.exe --ephemeral "D:\照片"
.\anmusic-share.exe --reset-key "D:\媒体"
.\anmusic-share.exe --key "请替换为自己的长密钥" --no-discovery "D:\媒体"
```

- 默认生成固定密钥，连同上次目录保存在 `%APPDATA%\AnMusicShare\config.json`。使用 `--reset-key` 更换固定密钥，手机端需要重新输入。
- `--ephemeral` 或 `-e` 每次生成随机密钥，仅记住目录，保留原固定密钥。用 `--key` 自定义至少 4 个字符的密钥，默认保存，与 `-e` 同用则仅本次有效。`--reset-key` 需单独使用，不与以上密钥选项组合。
- HTTP 默认从 TCP 9836 到 9856 依次尝试。指定 `--port` 后只用该端口。`--no-discovery` 关闭 mDNS（UDP 5353）和 UDP 9837 探测响应，仍可手动连接。
- 通过 WebDAV 连接时，用户名可填 `anmusic`，密码填写访问密钥。同一 IP 连续验证失败 5 次会锁定 30 秒。目录只显示子文件夹及支持的媒体文件，点开头的隐藏项和指向目录外的链接不可访问。

**注意**　HTTP Basic 凭据和媒体流量未经加密。请勿在公共网络使用或将端口映射到公网。配置文件和完整配对码含密钥，命令行参数也可能保留在历史记录中，请妥善保管。

## 构建与测试

使用 Go 1.24 或更高版本，仅依赖标准库。在 `pc-share/` 目录运行以下命令。

```sh
go test -v -race ./...
./build.sh
```

Windows x64 程序生成在 `dist/anmusic-share.exe`。Linux 和 macOS 可运行 `go run . --dir "/path/to/media"`。配置位于系统用户配置目录下的 `AnMusicShare/config.json`。
