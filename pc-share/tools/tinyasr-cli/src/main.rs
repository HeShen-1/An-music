use flate2::read::GzDecoder;
use std::env;
use std::fs::{self, File};
use std::io::Read;
use std::path::{Path, PathBuf};
use tinyasr::{Files, Models, Transcription, Word};

fn main() {
    if let Err(e) = run() {
        eprintln!("tinyasr-cli error: {e}");
        std::process::exit(1);
    }
}

fn run() -> Result<(), String> {
    let args: Vec<String> = env::args().collect();
    let mut audio_path = String::new();
    let mut lang = "auto".to_string();
    let mut out_path = String::new();
    let mut models_dir = env::var("TINYASR_MODELS_DIR").unwrap_or_else(|_| default_models_dir());
    let mut threads: usize = std::thread::available_parallelism()
        .map(|n| n.get().min(4))
        .unwrap_or(2);

    let mut i = 1;
    while i < args.len() {
        match args[i].as_str() {
            "--audio" => {
                i += 1;
                audio_path = args.get(i).cloned().unwrap_or_default();
            }
            "--lang" => {
                i += 1;
                lang = args.get(i).cloned().unwrap_or_else(|| "auto".into());
            }
            "--out" => {
                i += 1;
                out_path = args.get(i).cloned().unwrap_or_default();
            }
            "--models" => {
                i += 1;
                models_dir = args.get(i).cloned().unwrap_or(models_dir);
            }
            "--threads" => {
                i += 1;
                if let Some(v) = args.get(i).and_then(|s| s.parse().ok()) {
                    threads = v;
                }
            }
            _ => {}
        }
        i += 1;
    }
    if audio_path.is_empty() || out_path.is_empty() {
        return Err(
            "Usage: tinyasr-cli --audio <16k-mono.wav> --lang <auto|zh|ja> --out <out.srt> [--models <dir>]"
                .into(),
        );
    }

    let pcm = read_wav_16k_mono(&audio_path)?;
    let models_root = Path::new(&models_dir);
    let vad_bytes = read_maybe_gz(&models_root.join("silero_vad.onnx"))?;

    let target_lang = if lang.eq_ignore_ascii_case("auto") {
        let lid_bytes = read_maybe_gz(&models_root.join("tinylid.bin"))?;
        let mut lid = tinyasr::lid::Model::from_bytes(&lid_bytes)
            .map_err(|e| format!("tinylid load: {e}"))?;
        lid.set_vad(&vad_bytes)
            .map_err(|e| format!("tinylid vad: {e}"))?;
        lid.set_threads(threads);
        let probe_len = pcm.len().min(16_000 * 90);
        match lid.detect(&pcm[..probe_len], &["zh-Hans", "ja"]) {
            Some((detected, _prob)) if detected.starts_with("ja") => "ja".to_string(),
            Some(_) => "zh-Hans".to_string(),
            None => "ja".to_string(),
        }
    } else if lang.eq_ignore_ascii_case("zh") || lang.eq_ignore_ascii_case("zh-hans") {
        "zh-Hans".to_string()
    } else if lang.eq_ignore_ascii_case("ja") {
        "ja".to_string()
    } else {
        lang
    };

    let model_base = if target_lang.starts_with("ja") {
        "ja.tzf"
    } else {
        "zh.tzf"
    };
    let asr_bytes = read_maybe_gz(&models_root.join(model_base))?;
    let mut models = Models::load(Files {
        asr: &asr_bytes,
        vad: &vad_bytes,
    })
    .map_err(|e| format!("tinyasr load: {e}"))?;
    models.set_threads(threads);

    let mut tr = Transcription::new(&models, &target_lang, 4)
        .map_err(|e| format!("transcription new: {e}"))?;
    let chunk_size = 16_000 * 10; // 10s chunks
    let mut all_words: Vec<Word> = Vec::new();
    for chunk in pcm.chunks(chunk_size) {
        tr.push(chunk);
        while let Some(piece) = tr.next() {
            all_words.extend(piece);
        }
    }
    tr.finish();
    while let Some(piece) = tr.next() {
        all_words.extend(piece);
    }

    let srt = words_to_srt(&all_words);
    fs::write(&out_path, srt.as_bytes()).map_err(|e| format!("write srt: {e}"))?;
    Ok(())
}

fn default_models_dir() -> String {
    if let Ok(exe) = env::current_exe() {
        if let Some(parent) = exe.parent() {
            let sibling = parent.join("models");
            if sibling.is_dir() {
                return sibling.to_string_lossy().into_owned();
            }
        }
    }
    "models".to_string()
}

fn read_maybe_gz(base: &Path) -> Result<Vec<u8>, String> {
    if base.is_file() {
        return fs::read(base).map_err(|e| format!("read {}: {e}", base.display()));
    }
    let mut gz_os = base.as_os_str().to_os_string();
    gz_os.push(".gz");
    let gz_path = PathBuf::from(gz_os);
    let f = File::open(&gz_path)
        .map_err(|e| format!("open {} or {}: {e}", base.display(), gz_path.display()))?;
    let mut dec = GzDecoder::new(f);
    let mut out = Vec::new();
    dec.read_to_end(&mut out)
        .map_err(|e| format!("gunzip {}: {e}", gz_path.display()))?;
    Ok(out)
}

fn read_wav_16k_mono(path: &str) -> Result<Vec<f32>, String> {
    let data = fs::read(path).map_err(|e| format!("read wav {path}: {e}"))?;
    if data.len() < 44 || &data[0..4] != b"RIFF" || &data[8..12] != b"WAVE" {
        return Err("invalid WAV header".into());
    }
    let mut pos = 12usize;
    let mut pcm_bytes: Option<&[u8]> = None;
    let mut audio_format = 1u16;
    let mut bits_per_sample = 16u16;
    while pos + 8 <= data.len() {
        let id = &data[pos..pos + 4];
        let size = u32::from_le_bytes(data[pos + 4..pos + 8].try_into().unwrap()) as usize;
        let payload_start = pos + 8;
        let payload_end = (payload_start + size).min(data.len());
        if id == b"fmt " && payload_end - payload_start >= 16 {
            audio_format =
                u16::from_le_bytes(data[payload_start..payload_start + 2].try_into().unwrap());
            bits_per_sample =
                u16::from_le_bytes(data[payload_start + 14..payload_start + 16].try_into().unwrap());
        } else if id == b"data" {
            pcm_bytes = Some(&data[payload_start..payload_end]);
            break;
        }
        pos = payload_start + size + (size & 1);
    }
    let raw = pcm_bytes.ok_or_else(|| "missing WAV data chunk".to_string())?;
    if audio_format == 1 && bits_per_sample == 16 {
        let mut out = Vec::with_capacity(raw.len() / 2);
        for pair in raw.chunks_exact(2) {
            let s = i16::from_le_bytes([pair[0], pair[1]]);
            out.push(s as f32 / 32768.0);
        }
        Ok(out)
    } else if audio_format == 3 && bits_per_sample == 32 {
        let mut out = Vec::with_capacity(raw.len() / 4);
        for quad in raw.chunks_exact(4) {
            out.push(f32::from_le_bytes([quad[0], quad[1], quad[2], quad[3]]));
        }
        Ok(out)
    } else {
        Err(format!(
            "unsupported WAV format={audio_format} bits={bits_per_sample}"
        ))
    }
}

fn words_to_srt(words: &[Word]) -> String {
    let mut cues: Vec<(f64, f64, String)> = Vec::new();
    let mut cur_start: f64 = 0.0;
    let mut cur_end: f64 = 0.0;
    let mut buf = String::new();

    let flush = |cues: &mut Vec<(f64, f64, String)>, start: f64, end: f64, text: &mut String| {
        let trimmed = text.trim().to_string();
        text.clear();
        if !trimmed.is_empty() {
            cues.push((start, end.max(start + 0.35), trimmed));
        }
    };

    for w in words {
        let token = w.text.as_str();
        let w_start = w.start as f64;
        let w_end = w.end as f64;
        if token.trim().is_empty() {
            if token.contains('\n') && !buf.is_empty() {
                flush(&mut cues, cur_start, cur_end, &mut buf);
            }
            continue;
        }
        let gap = if buf.is_empty() { 0.0 } else { w_start - cur_end };
        if !buf.is_empty() && (gap >= 0.85 || buf.chars().count() >= 24) {
            flush(&mut cues, cur_start, cur_end, &mut buf);
        }
        if buf.is_empty() {
            cur_start = w_start;
        } else if !w.join && needs_space(&buf, token) {
            buf.push(' ');
        }
        buf.push_str(token);
        cur_end = w_end;

        if ends_sentence(token) && buf.chars().count() >= 4 {
            flush(&mut cues, cur_start, cur_end, &mut buf);
        }
    }
    flush(&mut cues, cur_start, cur_end, &mut buf);

    let mut out = String::new();
    for (idx, (s, e, text)) in cues.iter().enumerate() {
        out.push_str(&format!(
            "{}\n{} --> {}\n{}\n\n",
            idx + 1,
            fmt_ts(*s),
            fmt_ts(*e),
            text
        ));
    }
    out
}

fn needs_space(prev: &str, next: &str) -> bool {
    let a = prev.chars().last().unwrap_or(' ');
    let b = next.chars().next().unwrap_or(' ');
    a.is_ascii_alphanumeric() && b.is_ascii_alphanumeric()
}

fn ends_sentence(token: &str) -> bool {
    token.ends_with('。')
        || token.ends_with('？')
        || token.ends_with('！')
        || token.ends_with('.')
        || token.ends_with('?')
        || token.ends_with('!')
}

fn fmt_ts(sec: f64) -> String {
    let ms_total = (sec.max(0.0) * 1000.0).round() as u64;
    let h = ms_total / 3_600_000;
    let m = (ms_total % 3_600_000) / 60_000;
    let s = (ms_total % 60_000) / 1_000;
    let ms = ms_total % 1_000;
    format!("{h:02}:{m:02}:{s:02},{ms:03}")
}
