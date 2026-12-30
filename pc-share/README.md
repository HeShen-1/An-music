# AnMusic 局域网共享工具

在可信局域网内，把多个磁盘或目录里的个人音频、视频和图片只读共享给手机。

## Windows 快速开始

1. 双击 `anmusic-share.exe`。程序加载保存的目录和固定密钥，自动启动共享。首次启动时，点击「添加文件夹」或直接拖入一个或多个文件夹。把文件夹拖到 EXE 图标上也会追加到保存的列表。
2. Windows 防火墙首次询问时，只允许**专用网络**。电脑和手机连接同一局域网。
3. 在 AnMusic「远程 → 局域网电脑」选择电脑，输入窗口显示的访问密钥。找不到设备时，选择与手机同网段的配对地址，点击「复制配对码」并粘贴到手机端。
4. 「重命名」只修改手机看到的别名，「移除」只取消共享。添加、改名、移除和重置密钥都即时生效。已开始的读取可以完成。启动时不可用的路径会保留在列表中，接好磁盘后可重新拖入。
5. 点窗口右上角 × 后程序在系统托盘继续运行。点击托盘图标恢复窗口，右键可复制密钥、配对码或退出。「停止共享」保留窗口，「退出程序」关闭共享和程序。

## 命令行

Windows 使用 `--headless`，Linux 和 macOS 默认使用命令行模式。选项放在位置参数之前。按 `Ctrl+C` 停止共享。

```powershell
.\anmusic-share.exe --headless "D:\我的音乐" "E:\视频"
.\anmusic-share.exe --headless --dir "D:\媒体" --dir "E:\备份\音频" --name "书房电脑" --port 9840
.\anmusic-share.exe --headless --ephemeral "D:\照片"
.\anmusic-share.exe --headless --reset-key
.\anmusic-share.exe --headless --key "请替换为自己的长密钥" --no-discovery "D:\媒体"
```

- 命令行模式显式传入目录时，**替换保存的目录列表**。省略目录会复用保存的列表，无记录时提示输入路径。
- 固定密钥、设备 ID 和目录列表保存在 `%APPDATA%\AnMusicShare\config.json`。旧版的 `lastDir` 会迁移到目录列表。更换 IP 或重置密钥不会更改设备 ID。
- `--ephemeral` 或 `-e` 每次生成随机密钥，保留原固定密钥。用 `--key` 自定义至少 4 个字符的密钥，默认保存，与 `-e` 同用则仅本次有效。`--reset-key` 更换固定密钥，不能与其他密钥选项组合。重置后手机端需要重新输入。
- HTTP 默认从 TCP 9836 到 9856 依次尝试。指定 `--port` 后只用该端口。`--no-discovery` 关闭 mDNS（UDP 5353）和 UDP 9837 探测响应，仍可手动连接。
- WebDAV 的 `/` 列出各目录别名，同名时自动添加 ` (2)` 等后缀。单目录也通过 `/别名/` 访问。旧的媒体链接可能需要重新浏览。目录只显示子文件夹及支持的媒体，点开头的隐藏项和指向共享目录外的链接不可访问。

WebDAV 用户名可填 `anmusic`，密码填写访问密钥。同一 IP 连续验证失败 5 次会锁定 30 秒，锁定期内正确密钥也会被拒绝。同一错误密钥在 2 秒内重复发送只计一次。

**注意**　HTTP Basic 凭据和媒体流量未经加密。请勿在公共网络使用或将端口映射到公网。配置文件和完整配对码含密钥，命令行参数也可能保留在历史记录中，请妥善保管。

## 构建与测试

使用 Go 1.24 或更高版本，仅依赖标准库。在 `pc-share/` 目录运行以下命令。

```sh
go test -v -race ./...
./build.sh
```

Windows x64 图形程序生成在 `dist/anmusic-share.exe`。Linux 和 macOS 可运行 `go run . --dir "/path/to/media" --dir "/path/to/videos"`。配置位于系统用户配置目录下的 `AnMusicShare/config.json`。

## 局域网字幕生成服务（TinyASR + Ollama）

`pc-share` 内置 `/_anmusic/subtitles/...` 局域网字幕接口（复用同一套访问密钥认证），手机端 AnMusic 可直接请求电脑为视频生成中文字幕并落盘缓存（中文直出、日语经 Ollama 上下文翻译为中文，避免重复识别）：

```sh
./anmusic-share --dir "/path/to/videos" \
  --ollama-url "http://127.0.0.1:11434" \
  --ollama-model "qwen3:8b"
```

- **Ollama 日译中**：默认自动连接本机 `http://127.0.0.1:11434` 并优先选用 `qwen3:8b` / `qwen2.5:7b` 等模型（自动关闭 thinking 加速翻译）。
- **TinyASR 语音识别**：参考 [tools/tinyasr-cli/README.md](tools/tinyasr-cli/README.md) 编译 `tinyasr-cli` 并放入 `AnMusicShare/bin/`，或通过 `--asr-cmd` 自定义命令模板（支持 `{audio}` `{lang}` `{out}` 占位符）。
- **缓存目录**：识别原文（`raw_ja.srt` / `raw_zh.srt`）与译文（`zh.srt`）自动保存在 `AnMusicShare/subtitles/`，同一视频或番号不会重复识别。
