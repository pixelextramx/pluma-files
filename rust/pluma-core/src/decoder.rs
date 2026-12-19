//! Decodificador propio FLAC + MP3 en Rust (v1.1.4, pedido
//! por Kevin: «que la música se escuche como es», sin
//! depender del decodificador de Android, como Poweramp
//! trae el suyo).
//!
//! Cómo encaja: ExoPlayer sigue mandando extractor, cola,
//! seek, gapless, crossfade, posición y segundo plano. El
//! extractor entrega tramas FLAC/MP3 y este módulo las
//! decodifica a PCM float 32 interleaved, que entra al
//! mismo sink float + EQ Rust de v1.1.4. Solo cambia
//! quién decodifica: ya no MediaCodec de Android para
//! FLAC/MP3; AAC/OGG/WAV/video siguen como estaban.
//!
//! Motor: Symphonia (Rust puro, MPL-2.0), solo códecs
//! FLAC y MP3. Sin normalizador: la salida es la señal
//! decodificada tal cual (FLAC 24 bits cabe exacto en
//! float 32; MP3 sale en float como lo sintetiza el
//! códec).
//!
//! Seek: el extractor salta y el renderer hace flush ->
//! `reset()`. FLAC no guarda estado entre tramas; MP3
//! reinicia su reserva de bits (la primera trama tras el
//! salto puede sonar con un pelo menos de cuerpo, igual
//! que en cualquier decodificador MP3 al buscar).
//!
//! Errores: una trama corrupta devuelve error y Kotlin
//! pone silencio de esa trama contando fallos seguidos;
//! jamás se cae la música por una trama mala suelta.

use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{CodecParameters, Decoder, DecoderOptions};
use symphonia::core::formats::Packet;
use symphonia::core::units::TimeBase;
use symphonia::default::codecs::{FlacDecoder, MpaDecoder};

pub const KIND_FLAC: i32 = 1;
pub const KIND_MP3: i32 = 2;

/// Decodificador de tramas con salida float reutilizable:
/// el Vec de salida crece solo si una trama mayor lo pide
/// y se reusa entre tramas, sin asignar por trama en
/// reproducción continua (batería).
pub struct PlumaDecoder {
    inner: Box<dyn Decoder>,
    kind: i32,
    sample_rate: u32,
    channels: u32,
    decoded: Vec<f32>,
    sample_buf: Option<SampleBuffer<f32>>,
    sample_spec: Option<symphonia::core::audio::SignalSpec>,
    last_frames: usize,
}

impl PlumaDecoder {
    /// `extra` es el STREAMINFO de FLAC (34 bytes, lo da
    /// el extractor en Format.initializationData). Sin él
    /// no hay decodificador FLAC y Kotlin deja ese formato
    /// al decodificador de Android (p. ej. FLAC dentro de
    /// MP4/MKV con otra caja de inicio).
    pub fn new(
        kind: i32,
        sample_rate: u32,
        channels: u32,
        extra: Option<&[u8]>,
    ) -> Option<Self> {
        let mut params = CodecParameters::new();
        if sample_rate > 0 {
            params.with_sample_rate(sample_rate);
            params.with_time_base(TimeBase::new(1, sample_rate));
        }
        if channels > 0 {
            params.with_channels(channels_from_count(channels));
        }
        let inner: Box<dyn Decoder> = match kind {
            KIND_FLAC => {
                // Beta6, causa raíz del 4001 de Kevin
                // (FLAC 44.1 kHz repetido): Media3 NO entrega
                // el STREAMINFO pelado de 34 bytes. En FLAC
                // nativo entrega 42: marcador "fLaC" (4) +
                // cabecera del bloque (4) + STREAMINFO (34),
                // y en Ogg FLAC lo mismo tras su cabecera;
                // en MP4/MKV puede venir la cabecera sola
                // (38). Symphonia espera los 34 pelados:
                // pasarle los 42 corría todo y el
                // decodificador nacía con datos basura.
                let extra = normalize_streaminfo(
                    extra?, sample_rate, channels)?;
                params.for_codec(symphonia::core::codecs::CODEC_TYPE_FLAC);
                params.with_extra_data(extra.to_vec().into_boxed_slice());
                Box::new(FlacDecoder::try_new(&params, &DecoderOptions::default()).ok()?)
            }
            KIND_MP3 => {
                params.for_codec(symphonia::core::codecs::CODEC_TYPE_MP3);
                Box::new(MpaDecoder::try_new(&params, &DecoderOptions::default()).ok()?)
            }
            _ => return None,
        };
        // La tasa/canales que mandan son los del códec ya
        // creado (en FLAC salen del STREAMINFO).
        let p = inner.codec_params();
        let sr = p.sample_rate.unwrap_or(sample_rate);
        let ch = p
            .channels
            .map(|c| c.count() as u32)
            .unwrap_or(channels);
        if sr == 0 || ch == 0 {
            return None;
        }
        Some(Self {
            inner,
            kind,
            sample_rate: sr,
            channels: ch,
            decoded: Vec::new(),
            sample_buf: None,
            sample_spec: None,
            last_frames: 0,
        })
    }

    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }

    pub fn channels(&self) -> u32 {
        self.channels
    }

    /// Cuadros de la última trama buena (para silencio de
    /// relleno si una trama viene corrupta).
    pub fn last_frames(&self) -> usize {
        self.last_frames
    }

    pub fn reset(&mut self) {
        self.inner.reset();
    }

    /// Decodifica una muestra del extractor (una trama
    /// FLAC, o una o varias tramas MP3 pegadas) a float
    /// interleaved en el buffer interno. Devuelve cuadros
    /// por canal; el contenido queda en `decoded()`.
    pub fn decode(&mut self, frame: &[u8]) -> Result<usize, ()> {
        self.decoded.clear();
        if frame.is_empty() {
            return Ok(0);
        }
        match self.kind {
            KIND_MP3 => self.decode_mp3(frame)?,
            _ => self.decode_one(frame)?,
        }
        let frames = self.decoded.len() / self.channels.max(1) as usize;
        if frames > 0 {
            self.last_frames = frames;
        }
        Ok(frames)
    }

    pub fn decoded(&self) -> &[f32] {
        &self.decoded
    }

    fn decode_one(&mut self, frame: &[u8]) -> Result<(), ()> {
        let packet = Packet::new_from_slice(0, 0, 0, frame);
        let buf = self.inner.decode(&packet).map_err(|_| ())?;
        let spec = *buf.spec();
        let capacity = buf.capacity() as u64;
        let needs_new = match &self.sample_buf {
            Some(sb) => {
                sb.capacity() < capacity as usize || self.sample_spec != Some(spec)
            }
            None => true,
        };
        if needs_new {
            self.sample_buf = Some(SampleBuffer::<f32>::new(capacity, spec));
            self.sample_spec = Some(spec);
        }
        let sb = self.sample_buf.as_mut().expect("sample_buf");
        sb.copy_interleaved_ref(buf);
        self.decoded.extend_from_slice(sb.samples());
        Ok(())
    }

    /// MP3: el extractor entrega una trama por muestra,
    /// pero si vinieran varias pegadas se parten por la
    /// cabecera y se decodifican todas, sin perder audio.
    fn decode_mp3(&mut self, frame: &[u8]) -> Result<(), ()> {
        let mut offset = 0usize;
        let mut decoded_any = false;
        while offset + 4 <= frame.len() {
            match mp3_frame_len(&frame[offset..]) {
                Some(len) if len >= 4 && offset + len <= frame.len() => {
                    // Una trama mala suelta dentro del bloque
                    // no tumba las demás.
                    if self.decode_one(&frame[offset..offset + len]).is_ok() {
                        decoded_any = true;
                    }
                    offset += len;
                }
                _ => break,
            }
        }
        if decoded_any {
            Ok(())
        } else if offset == 0 {
            // Sin cabecera reconocible: intento directo,
            // por si el extractor entregó otra cosa.
            self.decode_one(frame)
        } else {
            Err(())
        }
    }
}


/// Extrae el STREAMINFO pelado (34 bytes) de los datos
/// de inicio que entrega cada extractor, validando que
/// tasa y canales coincidan con el Format de Media3.
/// Candidatos: 34 pelado, 38 con cabecera de bloque,
/// 42+ con marcador "fLaC" (nativo y Ogg), o marcador
/// buscado dentro de los primeros bytes (MKV/MP4).
/// Si ninguno valida, None: Kotlin no reclama el
/// formato y lo decodifica Android (fallback v1.1.4).
pub fn normalize_streaminfo(
    extra: &[u8],
    expected_rate: u32,
    expected_channels: u32,
) -> Option<[u8; 34]> {
    let mut offsets: Vec<usize> = Vec::new();
    if extra.starts_with(b"fLaC") {
        offsets.push(8);
    }
    offsets.extend([0usize, 4, 8]);
    if let Some(pos) = extra
        .windows(4)
        .take(64)
        .position(|w| w == b"fLaC")
    {
        offsets.push(pos + 8);
    }
    offsets.sort_unstable();
    offsets.dedup();
    // El marcador manda: si está al inicio, su candidato
    // va primero aunque el orden numérico diga otra cosa.
    if extra.starts_with(b"fLaC") {
        offsets.retain(|&o| o != 8);
        offsets.insert(0, 8);
    }
    for off in offsets {
        let Some(slice) = extra.get(off..off + 34) else {
            continue;
        };
        if streaminfo_valid(slice, expected_rate, expected_channels) {
            let mut out = [0u8; 34];
            out.copy_from_slice(slice);
            return Some(out);
        }
    }
    None
}

/// Valida un STREAMINFO de 34 bytes: bloques, tasa
/// (1..=655350), canales (1..=8), bits (4..=32) y, si
/// Media3 ya dijo tasa/canales, que coincidan.
fn streaminfo_valid(
    info: &[u8],
    expected_rate: u32,
    expected_channels: u32,
) -> bool {
    if info.len() != 34 {
        return false;
    }
    let min_block = u16::from_be_bytes([info[0], info[1]]) as u32;
    let max_block = u16::from_be_bytes([info[2], info[3]]) as u32;
    if min_block < 16 || max_block < min_block {
        return false;
    }
    // Bytes 10..18: tasa 20 bits, canales-1 3 bits,
    // bits-1 5 bits, total de muestras 36 bits.
    let rate = ((info[10] as u32) << 12)
        | ((info[11] as u32) << 4)
        | ((info[12] as u32) >> 4);
    let channels = (((info[12] >> 1) & 0b111) as u32) + 1;
    let bits = ((((info[12] & 1) as u32) << 4)
        | ((info[13] as u32) >> 4))
        + 1;
    if rate == 0 || rate > 655_350 || !(1..=8).contains(&channels) {
        return false;
    }
    if !(4..=32).contains(&bits) {
        return false;
    }
    if expected_rate > 0 && rate != expected_rate {
        return false;
    }
    if expected_channels > 0 && channels != expected_channels {
        return false;
    }
    true
}

fn channels_from_count(count: u32) -> symphonia::core::audio::Channels {
    use symphonia::core::audio::Channels;
    match count {
        1 => Channels::FRONT_CENTRE,
        2 => Channels::FRONT_LEFT | Channels::FRONT_RIGHT,
        3 => Channels::FRONT_LEFT | Channels::FRONT_RIGHT | Channels::FRONT_CENTRE,
        4 => {
            Channels::FRONT_LEFT
                | Channels::FRONT_RIGHT
                | Channels::REAR_LEFT
                | Channels::REAR_RIGHT
        }
        5 => {
            Channels::FRONT_LEFT
                | Channels::FRONT_RIGHT
                | Channels::FRONT_CENTRE
                | Channels::REAR_LEFT
                | Channels::REAR_RIGHT
        }
        6 => {
            Channels::FRONT_LEFT
                | Channels::FRONT_RIGHT
                | Channels::FRONT_CENTRE
                | Channels::LFE1
                | Channels::REAR_LEFT
                | Channels::REAR_RIGHT
        }
        7 => {
            Channels::FRONT_LEFT
                | Channels::FRONT_RIGHT
                | Channels::FRONT_CENTRE
                | Channels::LFE1
                | Channels::REAR_LEFT
                | Channels::REAR_RIGHT
                | Channels::REAR_CENTRE
        }
        _ => {
            Channels::FRONT_LEFT
                | Channels::FRONT_RIGHT
                | Channels::FRONT_CENTRE
                | Channels::LFE1
                | Channels::REAR_LEFT
                | Channels::REAR_RIGHT
                | Channels::SIDE_LEFT
                | Channels::SIDE_RIGHT
        }
    }
}

/// Largo en bytes de una trama MP3 (MPEG audio capa III)
/// desde su cabecera de 4 bytes. None si no es cabecera
/// válida. Solo para partir bloques con tramas pegadas;
/// decodificar sigue siendo trabajo de Symphonia.
pub fn mp3_frame_len(header: &[u8]) -> Option<usize> {
    if header.len() < 4 {
        return None;
    }
    let h = u32::from_be_bytes([header[0], header[1], header[2], header[3]]);
    if h >> 21 != 0x7FF {
        return None; // sin sincronía
    }
    let version = (h >> 19) & 0b11; // 0=MPEG2.5 2=MPEG2 3=MPEG1
    let layer = (h >> 17) & 0b11; // 1=capa III
    if version == 1 || layer != 1 {
        return None;
    }
    let bitrate_idx = ((h >> 12) & 0xF) as usize;
    let rate_idx = ((h >> 10) & 0b11) as usize;
    let padding = ((h >> 9) & 1) as usize;
    if bitrate_idx == 0 || bitrate_idx == 15 || rate_idx == 3 {
        return None;
    }
    // kbps capa III: MPEG1 / MPEG2+2.5
    const BR_V1: [usize; 15] = [
        0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320,
    ];
    const BR_V2: [usize; 15] = [
        0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160,
    ];
    const SR_V1: [usize; 3] = [44_100, 48_000, 32_000];
    const SR_V2: [usize; 3] = [22_050, 24_000, 16_000];
    const SR_V25: [usize; 3] = [11_025, 12_000, 8_000];
    let (bitrate, sample_rate, coef) = match version {
        3 => (BR_V1[bitrate_idx] * 1000, SR_V1[rate_idx], 144),
        2 => (BR_V2[bitrate_idx] * 1000, SR_V2[rate_idx], 72),
        _ => (BR_V2[bitrate_idx] * 1000, SR_V25[rate_idx], 72),
    };
    Some(coef * bitrate / sample_rate + padding)
}

// ---------- Puente JNI directo (como el del EQ) ----------
// Kotlin declara en DecoderNative; direcciones de
// ByteBuffer directo vía JNA, sin copias Java<->Rust más
// allá de la copia final al buffer de salida del renderer.

fn decoder_mut(handle: i64) -> Option<&'static mut PlumaDecoder> {
    if handle == 0 {
        None
    } else {
        Some(unsafe { &mut *(handle as *mut PlumaDecoder) })
    }
}

#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_DecoderNative_decCreate(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    kind: i32,
    sample_rate: i32,
    channels: i32,
    extra_address: i64,
    extra_len: i32,
) -> i64 {
    let extra = if extra_address != 0 && extra_len > 0 {
        Some(unsafe {
            std::slice::from_raw_parts(extra_address as *const u8, extra_len as usize)
        })
    } else {
        None
    };
    let result = std::panic::catch_unwind(|| {
        PlumaDecoder::new(
            kind,
            sample_rate.max(0) as u32,
            channels.max(0) as u32,
            extra,
        )
    });
    match result {
        Ok(Some(dec)) => Box::into_raw(Box::new(dec)) as i64,
        _ => 0,
    }
}

#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_DecoderNative_decDestroy(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut PlumaDecoder));
        }
    }
}

#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_DecoderNative_decReset(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
) {
    if let Some(dec) = decoder_mut(handle) {
        dec.reset();
    }
}

#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_DecoderNative_decSampleRate(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
) -> i32 {
    decoder_mut(handle).map(|d| d.sample_rate() as i32).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_DecoderNative_decChannels(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
) -> i32 {
    decoder_mut(handle).map(|d| d.channels() as i32).unwrap_or(0)
}

/// Decodifica la trama en `address`/`byte_count`.
/// Devuelve cuadros por canal, o -1 si la trama no se
/// pudo decodificar (Kotlin pone silencio y cuenta).
#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_DecoderNative_decDecode(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
    address: i64,
    byte_count: i32,
) -> i32 {
    if address == 0 || byte_count <= 0 {
        return -1;
    }
    let Some(dec) = decoder_mut(handle) else {
        return -1;
    };
    let frame = unsafe {
        std::slice::from_raw_parts(address as *const u8, byte_count as usize)
    };
    // Un pánico jamás cruza a Java ni tumba la música.
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        dec.decode(frame)
    }));
    match result {
        Ok(Ok(frames)) => frames as i32,
        _ => -1,
    }
}

/// Copia lo decodificado (float little-endian, como lo
/// espera el sink float) al buffer directo de salida.
/// Devuelve floats copiados.
#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_DecoderNative_decCopy(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
    address: i64,
    float_capacity: i32,
) -> i32 {
    if address == 0 || float_capacity <= 0 {
        return 0;
    }
    let Some(dec) = decoder_mut(handle) else {
        return 0;
    };
    let src = dec.decoded();
    let count = src.len().min(float_capacity as usize);
    let dst = unsafe {
        std::slice::from_raw_parts_mut(address as *mut f32, count)
    };
    // arm64 es little-endian: el float en memoria ya va
    // como lo lee FloatPcm/AudioTrack float.
    dst.copy_from_slice(&src[..count]);
    count as i32
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;
    use symphonia::core::formats::FormatOptions;
    use symphonia::core::io::MediaSourceStream;
    use symphonia::core::meta::MetadataOptions;
    use symphonia::core::probe::Hint;

    /// Paquetes como los entregaría el extractor de
    /// Media3: una trama por paquete, con el STREAMINFO
    /// de FLAC en extra_data. Solo en pruebas se usa el
    /// demuxer; en la app el extractor es el de Media3.
    fn packets(fixture: &[u8], ext: &str) -> (CodecParameters, Vec<Vec<u8>>) {
        let mss = MediaSourceStream::new(
            Box::new(Cursor::new(fixture.to_vec())),
            Default::default(),
        );
        let mut hint = Hint::new();
        hint.with_extension(ext);
        let probed = symphonia::default::get_probe()
            .format(
                &hint,
                mss,
                &FormatOptions::default(),
                &MetadataOptions::default(),
            )
            .expect("probe fixture");
        let mut reader = probed.format;
        let track = reader.default_track().expect("track").clone();
        let mut out = Vec::new();
        while let Ok(p) = reader.next_packet() {
            if p.track_id() == track.id {
                out.push(p.buf().to_vec());
            }
        }
        (track.codec_params, out)
    }

    fn rms_peak(samples: &[f32]) -> (f32, f32) {
        let rms = (samples.iter().map(|s| s * s).sum::<f32>()
            / samples.len().max(1) as f32)
            .sqrt();
        let peak = samples.iter().fold(0f32, |m, s| m.max(s.abs()));
        (rms, peak)
    }

    #[test]
    fn flac24_decodifica_exacto_y_tras_reset() {
        let fixture = include_bytes!("../tests/fixtures/tono24.flac");
        let (params, frames) = packets(fixture, "flac");
        assert_eq!(params.bits_per_sample, Some(24));
        let extra = params.extra_data.as_deref().expect("streaminfo");
        assert_eq!(extra.len(), 34);
        let mut dec = PlumaDecoder::new(KIND_FLAC, 48_000, 2, Some(extra))
            .expect("decoder flac");
        assert_eq!(dec.sample_rate(), 48_000);
        assert_eq!(dec.channels(), 2);
        let mut total = 0usize;
        let mut all: Vec<f32> = Vec::new();
        for (i, frame) in frames.iter().enumerate() {
            if i == frames.len() / 2 {
                dec.reset(); // seek a mitad
            }
            let n = dec.decode(frame).expect("decode flac");
            total += n;
            all.extend_from_slice(dec.decoded());
        }
        // 0.5 s a 48 kHz exactos: ni un cuadro de más.
        assert_eq!(total, 24_000);
        let (rms, peak) = rms_peak(&all);
        // Tono de prueba: pico 1/32 exacto, sin
        // normalizar ni recortar (sin normalizador).
        assert!((0.028..0.035).contains(&peak), "peak {peak}");
        assert!(rms > 0.015, "rms {rms}");
        // Sin STREAMINFO no hay decodificador propio:
        // ese formato queda para Android.
        assert!(PlumaDecoder::new(KIND_FLAC, 48_000, 2, None).is_none());
    }

    #[test]
    fn mp3_decodifica_reset_y_tramas_pegadas() {
        let fixture = include_bytes!("../tests/fixtures/tono.mp3");
        let (_params, frames) = packets(fixture, "mp3");
        assert!(frames.len() > 10);
        let mut dec =
            PlumaDecoder::new(KIND_MP3, 48_000, 2, None).expect("decoder mp3");
        let mut total = 0usize;
        let mut all: Vec<f32> = Vec::new();
        for (i, frame) in frames.iter().enumerate() {
            if i == frames.len() / 2 {
                dec.reset(); // seek a mitad
            }
            let n = dec.decode(frame).expect("decode mp3");
            assert_eq!(n, 1152, "cuadros por trama MP3");
            total += n;
            all.extend_from_slice(dec.decoded());
        }
        assert_eq!(total, frames.len() * 1152);
        let (rms, peak) = rms_peak(&all);
        assert!((0.025..0.045).contains(&peak), "peak {peak}");
        assert!(rms > 0.015, "rms {rms}");

        // Dos tramas pegadas en un bloque: se decodifican
        // las dos, sin perder audio.
        let mut glued = frames[5].clone();
        glued.extend_from_slice(&frames[6]);
        let n = dec.decode(&glued).expect("pegadas");
        assert_eq!(n, 2304);

        // Trama corrupta: error limpio, sin pánico, y la
        // siguiente trama buena sigue decodificando.
        assert!(dec.decode(&[0u8; 64]).is_err());
        assert_eq!(dec.decode(&frames[7]).expect("tras error"), 1152);
    }


    #[test]
    fn flac16_44100_extra_media3_42_bytes() {
        // Regresión v1.1.4 (diagnóstico de Kevin, código
        // 4001 repetido en FLAC 44100): Media3 entrega
        // initializationData de 42 bytes —"fLaC" +
        // cabecera de bloque + STREAMINFO— con el byte 4
        // forzado a 0x80, no los 34 pelados de Symphonia.
        let fixture = include_bytes!("../tests/fixtures/tono16.flac");
        let (params, frames) = packets(fixture, "flac");
        assert_eq!(params.sample_rate, Some(44_100));
        assert_eq!(params.bits_per_sample, Some(16));
        let mut media3_extra = fixture[..42].to_vec();
        media3_extra[4] = 0x80; // como hace Media3
        let mut dec = PlumaDecoder::new(
            KIND_FLAC, 44_100, 2, Some(&media3_extra),
        )
        .expect("decoder con extra de Media3");
        assert_eq!(dec.sample_rate(), 44_100);
        assert_eq!(dec.channels(), 2);
        let mut total = 0usize;
        for frame in &frames {
            total += dec.decode(frame).expect("decode flac16");
        }
        assert_eq!(total, 22_050);
        // Variantes de contenedor: 38 con cabecera de
        // bloque (MP4) y 34 pelado (Symphonia) también.
        assert!(normalize_streaminfo(
            &fixture[4..42], 44_100, 2).is_some());
        assert!(normalize_streaminfo(
            &fixture[8..42], 44_100, 2).is_some());
        // Tasa que no coincide: no se reclama, Android
        // decodifica (fallback, nunca sin sonar).
        assert!(normalize_streaminfo(
            &media3_extra, 48_000, 2).is_none());
        assert!(PlumaDecoder::new(
            KIND_FLAC, 48_000, 2, Some(&media3_extra))
            .is_none());
        assert!(normalize_streaminfo(&[0u8; 42], 44_100, 2)
            .is_none());
    }

    #[test]
    fn mp3_22050_mono_decodifica() {
        let fixture = include_bytes!("../tests/fixtures/tono22.mp3");
        let (_params, frames) = packets(fixture, "mp3");
        assert!(!frames.is_empty());
        let mut dec = PlumaDecoder::new(KIND_MP3, 22_050, 1, None)
            .expect("decoder mp3 22k mono");
        for frame in &frames {
            assert_eq!(dec.decode(frame).expect("mp3 22k"), 576);
        }
    }

    #[test]
    fn mp3_frame_len_cabeceras() {
        // MPEG1 capa III 192 kbps 48 kHz sin padding:
        // 144*192000/48000 = 576 bytes.
        let fixture = include_bytes!("../tests/fixtures/tono.mp3");
        let (_p, frames) = packets(fixture, "mp3");
        for frame in &frames {
            assert_eq!(mp3_frame_len(frame), Some(frame.len()));
        }
        assert_eq!(mp3_frame_len(&[0, 0, 0, 0]), None);
        assert_eq!(mp3_frame_len(&[0xFF, 0xFB]), None);
    }
}
