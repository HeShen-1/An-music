# tinyasr-cli（pc-share 字幕语音识别引擎）

轻量命令行封装，将 `dkaraush/tinyasr` 接到 `pc-share` 的字幕生成服务中（支持 `zh` / `ja` / `auto` 输出标准 `.srt`）。

## 1. 准备模型文件

从 <https://github.com/dkaraush/tinyasr/tree/main/models> 下载以下 4 个文件，放入 `AnMusicShare/bin/models/`（保留 `.gz` 即可，程序会自动解压读取）：

- `zh.tzf.gz`（中文）
- `ja.tzf.gz`（日语）
- `silero_vad.onnx.gz`（人声检测）
- `tinylid.bin.gz`（中/日语种自动识别）

## 2. 编译

安装 Rust 工具链后执行：

```bash
cd pc-share/tools/tinyasr-cli
cargo build --release
```

将产物 `target/release/tinyasr-cli`（Windows 为 `tinyasr-cli.exe`）复制到：
- Linux：`~/.config/AnMusicShare/bin/tinyasr-cli`
- Windows：`%APPDATA%\AnMusicShare\bin\tinyasr-cli.exe`

`pc-share` 启动后会自动检测到它，无需额外参数；也可通过 `--asr-cmd` 自定义命令（例如改用 `whisper-cli`）。
