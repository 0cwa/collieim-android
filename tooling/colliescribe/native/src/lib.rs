//! Prototype engine. This library is not connected to the Android worker yet.
use std::{io::{Cursor, Read}, sync::atomic::{AtomicBool, Ordering}};
use flate2::read::GzDecoder;
use symphonia::core::{audio::SampleBuffer, codecs::DecoderOptions, errors::Error, formats::FormatOptions, io::MediaSourceStream, meta::MetadataOptions, probe::Hint};

const MAX_COMPRESSED_AUDIO: usize = 32 * 1024 * 1024;
const MAX_SECONDS: usize = 20 * 60;
const OUTPUT_RATE: usize = 16_000;

fn inflate(input: &[u8], limit: u64) -> Result<Vec<u8>, String> {
    let mut result = Vec::new();
    GzDecoder::new(input).take(limit + 1).read_to_end(&mut result).map_err(|e| e.to_string())?;
    if result.len() as u64 > limit { return Err("model exceeds limit".into()); }
    Ok(result)
}

/// Decodes AAC ADTS and runs recognition in English. Caller owns cancellation and memory cleanup.
pub fn transcribe(asr: &[u8], vad: &[u8], audio: &[u8], cancelled: &AtomicBool) -> Result<String, String> {
    if asr.len() > 40 * 1024 * 1024 || vad.len() > 4 * 1024 * 1024 || audio.len() > MAX_COMPRESSED_AUDIO { return Err("input exceeds limit".into()); }
    let asr = inflate(asr, 64 * 1024 * 1024)?;
    let vad = inflate(vad, 8 * 1024 * 1024)?;
    let models = tinyasr::Models::load(tinyasr::Files { asr: &asr, vad: &vad }).map_err(str::to_owned)?;
    let stream = MediaSourceStream::new(Box::new(Cursor::new(audio.to_vec())), Default::default());
    let mut format = symphonia::default::get_probe().format(&Hint::new(), stream, &FormatOptions::default(), &MetadataOptions::default()).map_err(|e| e.to_string())?.format;
    let track = format.default_track().ok_or("missing audio track")?;
    let id = track.id;
    let mut decoder = symphonia::default::get_codecs().make(&track.codec_params, &DecoderOptions::default()).map_err(|e| e.to_string())?;
    let mut source = Vec::new();
    let mut sample_rate = 0usize;
    loop {
        if cancelled.load(Ordering::Acquire) { return Err("cancelled".into()); }
        let packet = match format.next_packet() {
            Ok(packet) => packet,
            Err(Error::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(e) => return Err(e.to_string()),
        };
        if packet.track_id() != id { continue; }
        let decoded = decoder.decode(&packet).map_err(|e| e.to_string())?;
        let rate = decoded.spec().rate as usize;
        let channels = decoded.spec().channels.count();
        if !(8_000..=48_000).contains(&rate) || !(1..=2).contains(&channels) || (sample_rate != 0 && sample_rate != rate) { return Err("unsupported audio parameters".into()); }
        sample_rate = rate;
        if source.len() + decoded.frames() > MAX_SECONDS * rate { return Err("audio duration exceeds limit".into()); }
        let mut buf = SampleBuffer::<f32>::new(decoded.capacity() as u64, *decoded.spec());
        buf.copy_interleaved_ref(decoded);
        source.extend(buf.samples().chunks_exact(channels).map(|c| c.iter().sum::<f32>() / channels as f32));
    }
    if sample_rate == 0 { return Err("empty audio".into()); }
    let count = ((source.len() as u64 * OUTPUT_RATE as u64) / sample_rate as u64) as usize;
    let mut samples = Vec::with_capacity(count);
    for i in 0..count {
        let position = i as u64 * sample_rate as u64;
        let index = (position / OUTPUT_RATE as u64) as usize;
        let fraction = (position % OUTPUT_RATE as u64) as f32 / OUTPUT_RATE as f32;
        let a = source[index];
        let b = source.get(index + 1).copied().unwrap_or(a);
        samples.push(a + (b - a) * fraction);
    }
    let mut text = String::new();
    for words in tinyasr::Transcription::new(&models, &samples, &["en"], 4) {
        if cancelled.load(Ordering::Acquire) { return Err("cancelled".into()); }
        for word in words {
            if !text.is_empty() && !word.join { text.push(' '); }
            text.push_str(&word.text);
            if text.len() > 256 * 1024 { return Err("transcript exceeds limit".into()); }
        }
    }
    Ok(text)
}

static CANCELLED: AtomicBool = AtomicBool::new(false);

/// Direct buffers must stay alive and unmodified for the whole call; one request per worker.
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_colliescribe_offline_ipc_NativeEngine_transcribe<'a>(
    env: jni::JNIEnv<'a>, _class: jni::objects::JClass<'a>,
    asr: jni::objects::JByteBuffer<'a>, vad: jni::objects::JByteBuffer<'a>, audio: jni::objects::JByteBuffer<'a>,
) -> jni::sys::jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<String, String> {
        fn bytes<'a>(env: &jni::JNIEnv<'_>, buf: &'a jni::objects::JByteBuffer<'_>, limit: usize) -> Result<&'a [u8], String> {
            let size = env.get_direct_buffer_capacity(buf).map_err(|e| e.to_string())?;
            if size > limit { return Err("input exceeds limit".into()); }
            if size == 0 { return Ok(&[]); }
            let ptr = env.get_direct_buffer_address(buf).map_err(|e| e.to_string())?;
            // SAFETY: Java holds these direct buffers for the duration of this call.
            Ok(unsafe { std::slice::from_raw_parts(ptr, size) })
        }
        transcribe(bytes(&env, &asr, 40 * 1024 * 1024)?, bytes(&env, &vad, 4 * 1024 * 1024)?, bytes(&env, &audio, MAX_COMPRESSED_AUDIO)?, &CANCELLED)
    }));
    match result {
        Ok(Ok(text)) => env.new_string(text).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut()),
        _ => std::ptr::null_mut(),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_colliescribe_offline_ipc_NativeEngine_cancel(_env: jni::JNIEnv<'_>, _class: jni::objects::JClass<'_>) {
    CANCELLED.store(true, Ordering::Release);
}
