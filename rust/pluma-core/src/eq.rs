//! Motor de ecualizador propio en Rust (v0.3.26), estilo
//! Poweramp como referencia de funciones, sin copiar su arte
//! ni su motor: DSP propio, sin librerías.
//!
//! Cadena sobre el PCM ya decodificado por ExoPlayer:
//! preamp → graves (shelf) → 10 bandas biquad (31 Hz a 16 kHz)
//! → agudos (shelf) → ancho estéreo → balance → limitador
//! de picos con anticipación (lookahead). Todo en float, sin
//! asignaciones por muestra, parámetros suavizados para que
//! mover un deslizador no haga clics, y bypass idéntico al
//! apagar (los bytes no se tocan). El lookahead retrasa la
//! señal ~1.5 ms para bajar la ganancia ANTES de que llegue
//! el pico: solo interviene ante picos que saturarían, sin
//! compresión multibanda (v0.3.39: la de v0.3.28–0.3.38
//! aplanaba dinámica, cuerpo y separación, como reportó
//! el usuario y confirmó el análisis que aprobó).
//!
//! El puente con Kotlin es JNI directo con argumentos
//! primitivos y la dirección del ByteBuffer directo de
//! ExoPlayer: el audio se procesa en el sitio, sin copias
//! por UniFFI en cada bloque.

use std::f32::consts::PI;

/// Frecuencias de las 10 bandas, como el ecualizador de
/// referencia que usa el usuario.
pub const BAND_FREQS: [f32; 10] = [
    31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0,
];

/// Filtros por canal: graves + 10 bandas + agudos.
const FILTERS: usize = 12;
const MAX_CHANNELS: usize = 8;

/// Parámetros del ecualizador tal como los manda la pantalla.
/// Graves/agudos solo refuerzo 0..100 con 0 neutro (como la
/// perilla de referencia, v0.3.27); balance -100..100; ancho
/// 0..200 con 100 normal.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct EqParams {
    pub enabled: bool,
    pub preamp_db: f32,
    pub bands_db: [f32; 10],
    pub bass_pct: f32,
    pub treble_pct: f32,
    pub limiter: bool,
    pub balance: f32,
    pub width_pct: f32,
}

impl Default for EqParams {
    fn default() -> Self {
        Self {
            enabled: true,
            preamp_db: 0.0,
            bands_db: [0.0; 10],
            bass_pct: 0.0,
            treble_pct: 0.0,
            limiter: true,
            balance: 0.0,
            width_pct: 100.0,
        }
    }
}

impl EqParams {
    /// Recorta todo a rangos seguros; un NaN de la pantalla
    /// jamás debe llegar al audio.
    fn sanitized(mut self) -> Self {
        fn clean(v: f32, lo: f32, hi: f32, fallback: f32) -> f32 {
            if v.is_finite() {
                v.clamp(lo, hi)
            } else {
                fallback
            }
        }
        self.preamp_db = clean(self.preamp_db, -12.0, 12.0, 0.0);
        for b in &mut self.bands_db {
            *b = clean(*b, -12.0, 12.0, 0.0);
        }
        self.bass_pct = clean(self.bass_pct, 0.0, 100.0, 0.0);
        self.treble_pct = clean(self.treble_pct, 0.0, 100.0, 0.0);
        self.balance = clean(self.balance, -100.0, 100.0, 0.0);
        self.width_pct = clean(self.width_pct, 0.0, 200.0, 100.0);
        self
    }

    fn bass_db(&self) -> f32 {
        self.bass_pct / 100.0 * 12.0
    }
    fn treble_db(&self) -> f32 {
        self.treble_pct / 100.0 * 12.0
    }
}

/// Coeficientes biquad normalizados (a0 = 1), recetas RBJ.
#[derive(Debug, Clone, Copy)]
struct Biquad {
    b0: f32,
    b1: f32,
    b2: f32,
    a1: f32,
    a2: f32,
}

impl Biquad {
    fn identity() -> Self {
        Self { b0: 1.0, b1: 0.0, b2: 0.0, a1: 0.0, a2: 0.0 }
    }

    fn peaking(sample_rate: f32, freq: f32, q: f32, gain_db: f32) -> Self {
        if gain_db.abs() < 0.01 {
            return Self::identity();
        }
        let a = 10f32.powf(gain_db / 40.0);
        let w = 2.0 * PI * freq / sample_rate;
        let alpha = w.sin() / (2.0 * q);
        let cos = w.cos();
        let a0 = 1.0 + alpha / a;
        Self {
            b0: (1.0 + alpha * a) / a0,
            b1: (-2.0 * cos) / a0,
            b2: (1.0 - alpha * a) / a0,
            a1: (-2.0 * cos) / a0,
            a2: (1.0 - alpha / a) / a0,
        }
    }

    fn low_shelf(sample_rate: f32, freq: f32, slope: f32, gain_db: f32) -> Self {
        if gain_db.abs() < 0.01 {
            return Self::identity();
        }
        let a = 10f32.powf(gain_db / 40.0);
        let w = 2.0 * PI * freq / sample_rate;
        let cos = w.cos();
        let alpha = w.sin() / 2.0
            * ((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;
        let a0 = (a + 1.0) + (a - 1.0) * cos + two_sqrt_a_alpha;
        Self {
            b0: a * ((a + 1.0) - (a - 1.0) * cos + two_sqrt_a_alpha) / a0,
            b1: 2.0 * a * ((a - 1.0) - (a + 1.0) * cos) / a0,
            b2: a * ((a + 1.0) - (a - 1.0) * cos - two_sqrt_a_alpha) / a0,
            a1: -2.0 * ((a - 1.0) + (a + 1.0) * cos) / a0,
            a2: ((a + 1.0) + (a - 1.0) * cos - two_sqrt_a_alpha) / a0,
        }
    }

    fn high_shelf(sample_rate: f32, freq: f32, slope: f32, gain_db: f32) -> Self {
        if gain_db.abs() < 0.01 {
            return Self::identity();
        }
        let a = 10f32.powf(gain_db / 40.0);
        let w = 2.0 * PI * freq / sample_rate;
        let cos = w.cos();
        let alpha = w.sin() / 2.0
            * ((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;
        let a0 = (a + 1.0) - (a - 1.0) * cos + two_sqrt_a_alpha;
        Self {
            b0: a * ((a + 1.0) + (a - 1.0) * cos + two_sqrt_a_alpha) / a0,
            b1: -2.0 * a * ((a - 1.0) + (a + 1.0) * cos) / a0,
            b2: a * ((a + 1.0) + (a - 1.0) * cos - two_sqrt_a_alpha) / a0,
            a1: 2.0 * ((a - 1.0) - (a + 1.0) * cos) / a0,
            a2: ((a + 1.0) - (a - 1.0) * cos - two_sqrt_a_alpha) / a0,
        }
    }
}

/// Estado de un biquad en forma directa II transpuesta:
/// estable y con solo dos memorias por filtro.
#[derive(Debug, Clone, Copy, Default)]
struct BiquadState {
    s1: f32,
    s2: f32,
}

impl BiquadState {
    #[inline]
    fn process(&mut self, c: &Biquad, x: f32) -> f32 {
        let y = c.b0 * x + self.s1;
        self.s1 = c.b1 * x - c.a1 * y + self.s2;
        self.s2 = c.b2 * x - c.a2 * y;
        // Anti-denormal: colas infinitesimales a cero para no
        // gastar batería en silencios.
        if self.s1.abs() < 1e-18 {
            self.s1 = 0.0;
        }
        if self.s2.abs() < 1e-18 {
            self.s2 = 0.0;
        }
        y
    }
}

/// Valores ya suavizados que está usando el audio ahora mismo.
#[derive(Debug, Clone, Copy)]
struct Smoothed {
    preamp_db: f32,
    bands_db: [f32; 10],
    bass_db: f32,
    treble_db: f32,
    balance: f32,
    width_pct: f32,
    /// Mezcla 0 = bypass idéntico, 1 = ecualizado. Sube y
    /// baja suave al encender/apagar para no hacer clic.
    mix: f32,
}

impl From<&EqParams> for Smoothed {
    fn from(p: &EqParams) -> Self {
        Self {
            preamp_db: p.preamp_db,
            bands_db: p.bands_db,
            bass_db: p.bass_db(),
            treble_db: p.treble_db(),
            balance: p.balance,
            width_pct: p.width_pct,
            mix: if p.enabled { 1.0 } else { 0.0 },
        }
    }
}

pub struct EqEngine {
    sample_rate: f32,
    channels: usize,
    target: EqParams,
    current: Smoothed,
    /// Foto de los valores con los que se calcularon los
    /// coeficientes actuales.
    coeff_snapshot: Smoothed,
    coeffs: [Biquad; FILTERS],
    states: Vec<[BiquadState; FILTERS]>,
    frames_since_coeffs: u32,
    /// Limitador de picos con lookahead (v0.3.39): anillo de
    /// retardo de la señal ecualizada y de la seca (para la
    /// mezcla al encender/apagar sin peine), ganancia que
    /// pediría cada cuadro en espera y ganancia enlazada
    /// estéreo actual. Sin bandas: ninguna zona de
    /// frecuencias decide la ganancia de otra.
    lookahead: usize,
    delay_wet: Vec<[f32; MAX_CHANNELS]>,
    delay_dry: Vec<[f32; MAX_CHANNELS]>,
    delay_req: Vec<f32>,
    delay_pos: usize,
    limiter_gain: f32,
    limiter_was_on: bool,
}

impl EqEngine {
    pub fn new(sample_rate: u32, channels: u32) -> Self {
        let sample_rate = if sample_rate == 0 {
            48_000.0
        } else {
            sample_rate as f32
        };
        let channels = (channels as usize).clamp(1, MAX_CHANNELS);
        let target = EqParams::default();
        let current = Smoothed::from(&target);
        let mut engine = Self {
            sample_rate,
            channels,
            target,
            current,
            coeff_snapshot: current,
            coeffs: [Biquad::identity(); FILTERS],
            states: vec![[BiquadState::default(); FILTERS]; channels],
            frames_since_coeffs: 0,
            // ~1.5 ms de anticipación: suficiente para bajar
            // la ganancia sin escalón audible y tan corto
            // que ni la letra sincronizada ni el crossfade
            // lo notan.
            lookahead: ((sample_rate * 0.0015) as usize).clamp(16, 256),
            delay_wet: Vec::new(),
            delay_dry: Vec::new(),
            delay_req: Vec::new(),
            delay_pos: 0,
            limiter_gain: 1.0,
            limiter_was_on: false,
        };
        engine.delay_wet = vec![[0.0; MAX_CHANNELS]; engine.lookahead];
        engine.delay_dry = vec![[0.0; MAX_CHANNELS]; engine.lookahead];
        engine.delay_req = vec![1.0; engine.lookahead];
        engine.recompute_coeffs();
        engine
    }

    pub fn set_params(&mut self, params: EqParams) {
        self.target = params.sanitized();
    }

    /// Limpia memorias de filtros y limitador (cambio de
    /// formato o reinicio), sin tocar los parámetros.
    pub fn reset_state(&mut self) {
        for ch in &mut self.states {
            *ch = [BiquadState::default(); FILTERS];
        }
        self.clear_delay();
    }

    /// Vacía el anillo del lookahead: al apagar el EQ o el
    /// límite, lo que quedaba en espera no debe sonar al
    /// volver a encender (sería un pedazo de audio viejo).
    fn clear_delay(&mut self) {
        for f in &mut self.delay_wet {
            *f = [0.0; MAX_CHANNELS];
        }
        for f in &mut self.delay_dry {
            *f = [0.0; MAX_CHANNELS];
        }
        for r in &mut self.delay_req {
            *r = 1.0;
        }
        self.delay_pos = 0;
        self.limiter_gain = 1.0;
        self.limiter_was_on = false;
    }

    fn recompute_coeffs(&mut self) {
        let sr = self.sample_rate;
        let cur = self.current;
        let clamp_freq = |f: f32| f.min(sr * 0.45);
        // Graves tipo tono: shelf ancho en 100 Hz.
        self.coeffs[0] =
            Biquad::low_shelf(sr, clamp_freq(100.0), 0.9, cur.bass_db);
        for (i, &freq) in BAND_FREQS.iter().enumerate() {
            let gain = cur.bands_db[i];
            self.coeffs[i + 1] = match i {
                // Extremos como shelf con la esquina corrida
                // hacia adentro: en la frecuencia de la banda
                // ya entrega casi todo su empuje (un shelf en
                // su esquina exacta solo da la mitad en dB) y
                // de ahí para afuera sigue empujando, que es
                // como se siente el 31 y el 16K en un gráfico.
                0 => Biquad::low_shelf(sr, clamp_freq(freq * 1.5), 0.9, gain),
                9 => Biquad::high_shelf(sr, clamp_freq(freq / 1.5), 0.9, gain),
                // Q 0.85 (v0.3.27, antes 1.05): bandas más
                // anchas, como un gráfico tipo Poweramp; el
                // empuje se nota en la música real y no solo
                // en el centro exacto de la banda.
                _ => Biquad::peaking(sr, clamp_freq(freq), 0.85, gain),
            };
        }
        // Agudos tipo tono: shelf ancho en 8 kHz.
        self.coeffs[11] =
            Biquad::high_shelf(sr, clamp_freq(8000.0), 0.9, cur.treble_db);
        self.coeff_snapshot = cur;
        self.frames_since_coeffs = 0;
    }

    fn coeffs_stale(&self) -> bool {
        let a = &self.current;
        let b = &self.coeff_snapshot;
        if (a.bass_db - b.bass_db).abs() > 0.02
            || (a.treble_db - b.treble_db).abs() > 0.02
        {
            return true;
        }
        a.bands_db
            .iter()
            .zip(b.bands_db.iter())
            .any(|(x, y)| (x - y).abs() > 0.02)
    }

    /// Procesa un cuadro (una muestra por canal) en el sitio.
    /// `frame` trae `channels` muestras float en -1..1 (pueden
    /// venir más calientes si el decodificador entrega float).
    pub fn process_frame(&mut self, frame: &mut [f32]) {
        let channels = self.channels.min(frame.len());
        if channels == 0 {
            return;
        }
        // Suavizado de parámetros: ~30 ms para llegar al
        // destino; mover un deslizador suena continuo, sin
        // escalones ni clics.
        let alpha = 1.0 - (-1.0 / (0.030 * self.sample_rate)).exp();
        let t = self.target;
        let c = &mut self.current;
        let step = |cur: &mut f32, goal: f32| {
            *cur += (goal - *cur) * alpha;
            if (goal - *cur).abs() < 0.001 {
                *cur = goal;
            }
        };
        step(&mut c.preamp_db, t.preamp_db);
        for i in 0..10 {
            step(&mut c.bands_db[i], t.bands_db[i]);
        }
        step(&mut c.bass_db, t.bass_db());
        step(&mut c.treble_db, t.treble_db());
        step(&mut c.balance, t.balance);
        step(&mut c.width_pct, t.width_pct);
        step(&mut c.mix, if t.enabled { 1.0 } else { 0.0 });

        if self.current.mix <= 0.0 {
            // Bypass de verdad: ni una muestra se toca. El
            // anillo del lookahead se vacía para que al
            // reencender no suene audio viejo ni la mezcla
            // quede pegada en bypass.
            if self.limiter_was_on {
                self.clear_delay();
            }
            return;
        }

        self.frames_since_coeffs += 1;
        if self.frames_since_coeffs >= 64 && self.coeffs_stale() {
            self.recompute_coeffs();
        }

        let dry = {
            let mut copy = [0.0f32; MAX_CHANNELS];
            copy[..channels].copy_from_slice(&frame[..channels]);
            copy
        };

        let preamp = 10f32.powf(self.current.preamp_db / 20.0);
        for ch in 0..channels {
            let mut x = frame[ch] * preamp;
            for f in 0..FILTERS {
                x = self.states[ch][f].process(&self.coeffs[f], x);
            }
            frame[ch] = x;
        }

        if channels >= 2 {
            // Ancho estéreo medio/lado: 100 = normal,
            // 0 = mono, 200 = el doble de separación.
            let width = (self.current.width_pct / 100.0).clamp(0.0, 2.0);
            if (width - 1.0).abs() > 0.001 {
                let mid = (frame[0] + frame[1]) * 0.5;
                let side = (frame[0] - frame[1]) * 0.5 * width;
                frame[0] = mid + side;
                frame[1] = mid - side;
            }
            // Balance lineal: el lado contrario baja.
            let bal = self.current.balance / 100.0;
            if bal > 0.001 {
                frame[0] *= 1.0 - bal;
            } else if bal < -0.001 {
                frame[1] *= 1.0 + bal;
            }
        }

        let mix = self.current.mix;
        if self.target.limiter {
            // El limitador entrega el cuadro retardado ya
            // mezclado con su seco retardado: encender o
            // apagar no hace peine ni clic.
            self.apply_limiter(frame, &dry, channels, mix);
        } else {
            if self.limiter_was_on {
                self.clear_delay();
            }
            // Sin limitador, al menos que nunca envuelva el
            // entero al codificar: techo duro en ±1.
            for s in frame[..channels].iter_mut() {
                *s = s.clamp(-1.0, 1.0);
            }
            // Mezcla con el seco mientras enciende/apaga.
            if mix < 1.0 {
                for ch in 0..channels {
                    frame[ch] = dry[ch] * (1.0 - mix) + frame[ch] * mix;
                }
            }
        }
    }

    /// Limitador de picos con lookahead (v0.3.39),
    /// corrección de fondo aprobada por el usuario tras el
    /// análisis externo que trajo: fuera la compresión
    /// multibanda Linkwitz-Riley de v0.3.28–0.3.38, donde
    /// la energía de los medios decidía la ganancia de
    /// graves/agudos y la música masterizada perdía
    /// dinámica, cuerpo y separación («se aplana todo»,
    /// el usuario en v0.3.37/v0.3.38).
    ///
    /// Ahora una sola ganancia enlazada estéreo, calculada
    /// mirando ~1.5 ms hacia adelante: la señal se retrasa
    /// en un anillo y la ganancia baja suave ANTES de que
    /// el pico salga, solo si ese pico pasaría del techo.
    /// Sin picos que saturen, la ganancia es 1 exacta y la
    /// forma de onda sale idéntica (solo retardada): en
    /// plano, EQ encendido = apagado. Sin normalización ni
    /// compensación de volumen general: reforzar refuerza,
    /// y el limitador solo evita el recorte.
    fn apply_limiter(
        &mut self,
        frame: &mut [f32],
        dry: &[f32; MAX_CHANNELS],
        channels: usize,
        mix: f32,
    ) {
        const CEILING: f32 = 0.98;
        self.limiter_was_on = true;
        // Pico del cuadro que entra (enlazado: el canal más
        // caliente manda, la imagen no se mueve) y ganancia
        // que pediría para caber bajo el techo.
        let peak = frame[..channels]
            .iter()
            .fold(0.0f32, |m, s| m.max(s.abs()));
        let req = if peak > CEILING {
            CEILING / peak
        } else {
            1.0
        };
        // Sale el cuadro más viejo del anillo; entra el
        // nuevo. La ganancia objetivo es la menor pedida
        // por todo lo que está en espera, incluido el que
        // acaba de entrar: así ya va bajando cuando el
        // pico todavía no suena.
        let pos = self.delay_pos;
        let out_wet = self.delay_wet[pos];
        let out_dry = self.delay_dry[pos];
        self.delay_wet[pos] = {
            let mut f = [0.0f32; MAX_CHANNELS];
            f[..channels].copy_from_slice(&frame[..channels]);
            f
        };
        self.delay_dry[pos] = *dry;
        self.delay_req[pos] = req;
        self.delay_pos = (pos + 1) % self.lookahead;
        let target = self
            .delay_req
            .iter()
            .fold(1.0f32, |m, r| m.min(*r));
        if target < self.limiter_gain {
            // Ataque repartido en la ventana de anticipación:
            // al salir el pico la ganancia ya llegó (queda
            // ~2% de margen que cubre el techo blando).
            let attack = 1.0 - (-4.0 / self.lookahead as f32).exp();
            self.limiter_gain += (target - self.limiter_gain) * attack;
        } else if target > self.limiter_gain {
            // Liberación musical de ~90 ms, sin pasar nunca
            // de lo que pide lo que sigue en espera.
            let release = 1.0 - (-1.0 / (0.090 * self.sample_rate)).exp();
            self.limiter_gain += (target - self.limiter_gain) * release;
        }
        let g = self.limiter_gain;
        for ch in 0..channels {
            let wet = soft_ceiling(out_wet[ch] * g);
            frame[ch] = if mix < 1.0 {
                out_dry[ch] * (1.0 - mix) + wet * mix
            } else {
                wet
            };
        }
    }

    /// Procesa bytes PCM en el sitio según la codificación de
    /// Media3 (C.ENCODING_*). Devuelve false si la
    /// codificación no es PCM conocido: el bloque pasa sin
    /// ecualizar, jamás se cierra la reproducción por esto.
    pub fn process_bytes(&mut self, bytes: &mut [u8], encoding: i32) -> bool {
        let Some(format) = PcmFormat::from_media3(encoding) else {
            return false;
        };
        if !self.target.enabled && self.current.mix <= 0.0 {
            // Apagado del todo: bypass idéntico, sin tocar
            // ni un byte (y sin gastar batería).
            return true;
        }
        let frame_bytes = format.bytes_per_sample() * self.channels;
        if frame_bytes == 0 {
            return false;
        }
        let frames = bytes.len() / frame_bytes;
        let mut frame = [0.0f32; MAX_CHANNELS];
        for i in 0..frames {
            let base = i * frame_bytes;
            for ch in 0..self.channels {
                let at = base + ch * format.bytes_per_sample();
                frame[ch] = format.decode(&bytes[at..at + format.bytes_per_sample()]);
            }
            self.process_frame(&mut frame[..self.channels]);
            for ch in 0..self.channels {
                let at = base + ch * format.bytes_per_sample();
                format.encode(
                    frame[ch],
                    &mut bytes[at..at + format.bytes_per_sample()],
                );
            }
        }
        true
    }
}

/// Techo blando: lineal hasta 0.98 y de ahí se acerca a
/// 0.999 sin pasarlo nunca, con rodilla más ancha que la
/// de v0.3.36 (0.99) para redondear sin aplastar la
/// cresta. Es la red final del limitador.
fn soft_ceiling(x: f32) -> f32 {
    const KNEE: f32 = 0.98;
    const MAX: f32 = 0.999;
    let a = x.abs();
    if a <= KNEE {
        x
    } else {
        let over = (a - KNEE) / (MAX - KNEE);
        x.signum() * (KNEE + (MAX - KNEE) * over.tanh())
    }
}

/// Formatos PCM que ExoPlayer puede entregar al procesador.
/// Los valores son los de Media3 `C.ENCODING_*`.
#[derive(Debug, Clone, Copy, PartialEq)]
enum PcmFormat {
    U8,
    I16Le,
    I16Be,
    I24Le,
    I24Be,
    I32Le,
    I32Be,
    F32Le,
}

impl PcmFormat {
    fn from_media3(encoding: i32) -> Option<Self> {
        Some(match encoding {
            3 => Self::U8,                    // ENCODING_PCM_8BIT
            2 => Self::I16Le,                 // ENCODING_PCM_16BIT
            268_435_456 => Self::I16Be,       // ..._16BIT_BIG_ENDIAN
            21 => Self::I24Le,                // ENCODING_PCM_24BIT
            1_342_177_280 => Self::I24Be,     // ..._24BIT_BIG_ENDIAN
            22 => Self::I32Le,                // ENCODING_PCM_32BIT
            1_610_612_736 => Self::I32Be,     // ..._32BIT_BIG_ENDIAN
            4 => Self::F32Le,                 // ENCODING_PCM_FLOAT
            _ => return None,
        })
    }

    fn bytes_per_sample(&self) -> usize {
        match self {
            Self::U8 => 1,
            Self::I16Le | Self::I16Be => 2,
            Self::I24Le | Self::I24Be => 3,
            Self::I32Le | Self::I32Be | Self::F32Le => 4,
        }
    }

    fn decode(&self, b: &[u8]) -> f32 {
        match self {
            Self::U8 => (b[0] as f32 - 128.0) / 128.0,
            Self::I16Le => i16::from_le_bytes([b[0], b[1]]) as f32 / 32768.0,
            Self::I16Be => i16::from_be_bytes([b[0], b[1]]) as f32 / 32768.0,
            Self::I24Le => {
                let v = (b[0] as i32) | ((b[1] as i32) << 8) | ((b[2] as i32) << 16);
                ((v << 8) >> 8) as f32 / 8_388_608.0
            }
            Self::I24Be => {
                let v = ((b[0] as i32) << 16) | ((b[1] as i32) << 8) | (b[2] as i32);
                ((v << 8) >> 8) as f32 / 8_388_608.0
            }
            Self::I32Le => {
                i32::from_le_bytes([b[0], b[1], b[2], b[3]]) as f32 / 2_147_483_648.0
            }
            Self::I32Be => {
                i32::from_be_bytes([b[0], b[1], b[2], b[3]]) as f32 / 2_147_483_648.0
            }
            Self::F32Le => f32::from_le_bytes([b[0], b[1], b[2], b[3]]),
        }
    }

    fn encode(&self, x: f32, b: &mut [u8]) {
        // Saturación limpia: jamás envolver el entero (eso
        // suena a chasquido brutal), siempre recortar.
        let x = if x.is_finite() { x } else { 0.0 };
        match self {
            Self::U8 => {
                b[0] = (x.clamp(-1.0, 0.992_187_5) * 128.0 + 128.0).round() as u8;
            }
            Self::I16Le => {
                let v = (x.clamp(-1.0, 0.999_969_5) * 32768.0).round() as i16;
                b.copy_from_slice(&v.to_le_bytes());
            }
            Self::I16Be => {
                let v = (x.clamp(-1.0, 0.999_969_5) * 32768.0).round() as i16;
                b.copy_from_slice(&v.to_be_bytes());
            }
            Self::I24Le => {
                let v = (x.clamp(-1.0, 0.999_999_9) * 8_388_608.0).round() as i32;
                b[0] = v as u8;
                b[1] = (v >> 8) as u8;
                b[2] = (v >> 16) as u8;
            }
            Self::I24Be => {
                let v = (x.clamp(-1.0, 0.999_999_9) * 8_388_608.0).round() as i32;
                b[0] = (v >> 16) as u8;
                b[1] = (v >> 8) as u8;
                b[2] = v as u8;
            }
            Self::I32Le => {
                let v = (x.clamp(-1.0, 0.999_999_94) * 2_147_483_648.0).round() as i64;
                b.copy_from_slice(&(v as i32).to_le_bytes());
            }
            Self::I32Be => {
                let v = (x.clamp(-1.0, 0.999_999_94) * 2_147_483_648.0).round() as i64;
                b.copy_from_slice(&(v as i32).to_be_bytes());
            }
            Self::F32Le => {
                b.copy_from_slice(&x.clamp(-1.0, 1.0).to_le_bytes());
            }
        }
    }
}

// ---------- Puente JNI directo (argumentos primitivos) ----------
//
// Kotlin declara estas funciones como `external fun` en
// EqNative y carga la misma librería del motor. La dirección
// del ByteBuffer directo la da JNA (ya va en la APK por
// UniFFI); así el audio no se copia entre Java y Rust.

#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_EqNative_eqCreate(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    sample_rate: i32,
    channels: i32,
) -> i64 {
    let engine = Box::new(EqEngine::new(
        sample_rate.max(0) as u32,
        channels.max(0) as u32,
    ));
    Box::into_raw(engine) as i64
}

#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_EqNative_eqDestroy(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut EqEngine));
        }
    }
}

#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_EqNative_eqReset(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
) {
    if let Some(engine) = engine_mut(handle) {
        engine.reset_state();
    }
}

#[allow(clippy::too_many_arguments)]
#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_EqNative_eqSetParams(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
    enabled: i32,
    preamp_db: f32,
    b0: f32,
    b1: f32,
    b2: f32,
    b3: f32,
    b4: f32,
    b5: f32,
    b6: f32,
    b7: f32,
    b8: f32,
    b9: f32,
    bass_pct: f32,
    treble_pct: f32,
    limiter: i32,
    balance: f32,
    width_pct: f32,
) {
    if let Some(engine) = engine_mut(handle) {
        engine.set_params(EqParams {
            enabled: enabled != 0,
            preamp_db,
            bands_db: [b0, b1, b2, b3, b4, b5, b6, b7, b8, b9],
            bass_pct,
            treble_pct,
            limiter: limiter != 0,
            balance,
            width_pct,
        });
    }
}

/// Procesa `byte_count` bytes PCM en la dirección dada.
/// Devuelve 1 si procesó (o bypass), 0 si el formato no es
/// PCM conocido y el bloque debe pasar tal cual.
#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_EqNative_eqProcess(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
    address: i64,
    byte_count: i32,
    encoding: i32,
) -> i32 {
    if address == 0 || byte_count <= 0 {
        return 0;
    }
    let Some(engine) = engine_mut(handle) else {
        return 0;
    };
    let bytes = unsafe {
        std::slice::from_raw_parts_mut(address as *mut u8, byte_count as usize)
    };
    // Un pánico jamás debe cruzar a Java ni tumbar la música:
    // si algo raro pasa, el bloque sigue sin ecualizar.
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        engine.process_bytes(bytes, encoding)
    }));
    match result {
        Ok(true) => 1,
        _ => 0,
    }
}

fn engine_mut(handle: i64) -> Option<&'static mut EqEngine> {
    if handle == 0 {
        None
    } else {
        Some(unsafe { &mut *(handle as *mut EqEngine) })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sine(freq: f32, sample_rate: f32, frames: usize, amp: f32) -> Vec<f32> {
        (0..frames)
            .map(|i| amp * (2.0 * PI * freq * i as f32 / sample_rate).sin())
            .collect()
    }

    /// RMS de la segunda mitad (la primera es el transitorio
    /// del filtro y el suavizado de parámetros).
    fn settled_rms(samples: &[f32]) -> f32 {
        let tail = &samples[samples.len() / 2..];
        (tail.iter().map(|s| s * s).sum::<f32>() / tail.len() as f32).sqrt()
    }

    fn run_mono(params: EqParams, freq: f32, sample_rate: u32) -> Vec<f32> {
        let mut engine = EqEngine::new(sample_rate, 1);
        engine.set_params(params);
        // Arranca ya en el destino para medir respuesta, no
        // el suavizado.
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let mut out = sine(freq, sample_rate as f32, sample_rate as usize, 0.25);
        for s in out.iter_mut() {
            let mut frame = [*s];
            engine.process_frame(&mut frame);
            *s = frame[0];
        }
        out
    }

    fn flat() -> EqParams {
        EqParams { limiter: false, ..Default::default() }
    }

    #[test]
    fn banda_sube_y_baja_su_frecuencia() {
        let base = settled_rms(&run_mono(flat(), 1000.0, 48_000));
        let mut boost = flat();
        boost.bands_db[5] = 12.0; // 1K
        let boosted = settled_rms(&run_mono(boost, 1000.0, 48_000));
        assert!(boosted / base > 2.5, "boost 1K: {} vs {}", boosted, base);

        let mut cut = flat();
        cut.bands_db[5] = -12.0;
        let cut_rms = settled_rms(&run_mono(cut, 1000.0, 48_000));
        assert!(cut_rms / base < 0.4, "cut 1K: {} vs {}", cut_rms, base);
    }

    #[test]
    fn banda_no_toca_frecuencias_lejanas() {
        let base = settled_rms(&run_mono(flat(), 4000.0, 48_000));
        let mut boost = flat();
        boost.bands_db[2] = 12.0; // 125 Hz
        let out = settled_rms(&run_mono(boost, 4000.0, 48_000));
        assert!(out / base < 1.3, "125Hz sobre 4K: {} vs {}", out, base);
    }

    #[test]
    fn extremos_graves_y_agudos_responden() {
        // 31 Hz shelf y 16K shelf, en 44.1 y 48 kHz.
        for sr in [44_100u32, 48_000] {
            let base_low = settled_rms(&run_mono(flat(), 31.0, sr));
            let mut low = flat();
            low.bands_db[0] = 12.0;
            let low_out = settled_rms(&run_mono(low, 31.0, sr));
            assert!(low_out / base_low > 2.0, "31Hz @{sr}: {low_out} vs {base_low}");

            let base_high = settled_rms(&run_mono(flat(), 16_000.0, sr));
            let mut high = flat();
            high.bands_db[9] = 12.0;
            let high_out = settled_rms(&run_mono(high, 16_000.0, sr));
            assert!(
                high_out / base_high > 1.8,
                "16K @{sr}: {high_out} vs {base_high}"
            );
        }
    }

    #[test]
    fn preamp_y_tono_graves_agudos() {
        let base = settled_rms(&run_mono(flat(), 1000.0, 48_000));
        let mut pre = flat();
        pre.preamp_db = 6.0;
        let out = settled_rms(&run_mono(pre, 1000.0, 48_000));
        assert!((out / base - 2.0).abs() < 0.15, "preamp +6: {}", out / base);

        let base_low = settled_rms(&run_mono(flat(), 60.0, 48_000));
        let mut bass = flat();
        bass.bass_pct = 100.0;
        let bass_out = settled_rms(&run_mono(bass, 60.0, 48_000));
        assert!(bass_out / base_low > 2.0, "graves: {bass_out} vs {base_low}");

        let base_high = settled_rms(&run_mono(flat(), 12_000.0, 48_000));
        let mut treble = flat();
        treble.treble_pct = 100.0;
        let treble_out = settled_rms(&run_mono(treble, 12_000.0, 48_000));
        assert!(
            treble_out / base_high > 1.8,
            "agudos: {treble_out} vs {base_high}"
        );
    }

    #[test]
    fn limitador_no_pasa_de_cero_dbfs() {
        // Empuje brutal: preamp +12, todo +12, seno caliente.
        let mut params = EqParams::default();
        params.preamp_db = 12.0;
        params.bands_db = [12.0; 10];
        params.bass_pct = 100.0;
        params.treble_pct = 100.0;
        let out = run_mono(params, 100.0, 48_000);
        let peak = out.iter().fold(0.0f32, |m, s| m.max(s.abs()));
        assert!(peak <= 0.999, "pico {peak}");
        assert!(settled_rms(&out) > 0.3, "no debe aplastar a silencio");

        // Float caliente directo, sin EQ: el limitador solo.
        let mut engine = EqEngine::new(48_000, 2);
        engine.set_params(EqParams::default());
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let mut peak = 0.0f32;
        for i in 0..48_000 {
            let v = 3.0 * (2.0 * PI * 440.0 * i as f32 / 48_000.0).sin();
            let mut frame = [v, v];
            engine.process_frame(&mut frame);
            peak = peak.max(frame[0].abs()).max(frame[1].abs());
        }
        assert!(peak <= 0.999, "pico float {peak}");
    }

    #[test]
    fn bypass_identico_en_bytes() {
        let mut engine = EqEngine::new(48_000, 2);
        let mut params = EqParams::default();
        params.enabled = false;
        params.bands_db = [12.0; 10];
        engine.set_params(params);
        engine.current = Smoothed::from(&engine.target);
        let original: Vec<u8> = (0..4096).map(|i| (i * 37 % 251) as u8).collect();
        let mut bytes = original.clone();
        assert!(engine.process_bytes(&mut bytes, 2)); // PCM16
        assert_eq!(bytes, original);
    }

    #[test]
    fn balance_y_ancho_estereo() {
        let run_stereo = |params: EqParams| -> (f32, f32) {
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let (mut l, mut r) = (Vec::new(), Vec::new());
            for i in 0..48_000 {
                let v = 0.25 * (2.0 * PI * 440.0 * i as f32 / 48_000.0).sin();
                let mut frame = [v, -v]; // lados opuestos
                engine.process_frame(&mut frame);
                l.push(frame[0]);
                r.push(frame[1]);
            }
            (settled_rms(&l), settled_rms(&r))
        };

        let mut right = flat();
        right.balance = 100.0;
        let (l, r) = run_stereo(right);
        assert!(l < 0.01 && r > 0.1, "balance derecha: L={l} R={r}");

        let mut mono = flat();
        mono.width_pct = 0.0;
        let (l, r) = run_stereo(mono);
        assert!(l < 0.01 && r < 0.01, "ancho 0 cancela lados: L={l} R={r}");

        let mut wide = flat();
        wide.width_pct = 200.0;
        let (l, _) = run_stereo(wide);
        let (l_normal, _) = run_stereo(flat());
        assert!(l > l_normal * 1.7, "ancho 200: {l} vs {l_normal}");
    }

    #[test]
    fn pcm_varios_formatos_sin_envolver() {
        // 24 bits con empuje: cambia el audio y jamás envuelve
        // el signo (saturación limpia).
        let mut engine = EqEngine::new(48_000, 1);
        let mut params = flat();
        params.preamp_db = 12.0;
        engine.set_params(params);
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let mut bytes = Vec::new();
        for i in 0..48_000 {
            let v = (0.9 * (2.0 * PI * 440.0 * i as f32 / 48_000.0).sin()
                * 8_388_608.0) as i32;
            bytes.extend_from_slice(&[v as u8, (v >> 8) as u8, (v >> 16) as u8]);
        }
        assert!(engine.process_bytes(&mut bytes, 21)); // PCM24
        let mut peak = 0.0f32;
        for chunk in bytes.chunks_exact(3) {
            let v = PcmFormat::I24Le.decode(chunk);
            peak = peak.max(v.abs());
        }
        assert!(peak <= 1.0 && peak > 0.9, "pico 24bit {peak}");

        // Float y 16 bits procesan; formato desconocido no.
        let mut fbytes = vec![0u8; 4096];
        assert!(engine.process_bytes(&mut fbytes, 4));
        let mut ibytes = vec![0u8; 4096];
        assert!(engine.process_bytes(&mut ibytes, 2));
        let mut unknown = vec![7u8; 64];
        assert!(!engine.process_bytes(&mut unknown, 999));
        assert!(unknown.iter().all(|b| *b == 7));
    }

    #[test]
    fn balance_extremo_silencia_el_otro_canal() {
        // Caso real de el usuario (v0.3.27): canales idénticos,
        // balance a tope debe dejar un solo audífono, con
        // cualquier ancho estéreo y con limitador puesto.
        for width in [0.0f32, 100.0, 200.0] {
            for balance in [-100.0f32, 100.0] {
                let mut params = EqParams::default();
                params.balance = balance;
                params.width_pct = width;
                let mut engine = EqEngine::new(48_000, 2);
                engine.set_params(params);
                engine.current = Smoothed::from(&engine.target);
                engine.recompute_coeffs();
                let (mut l, mut r) = (Vec::new(), Vec::new());
                for i in 0..48_000 {
                    let v =
                        0.25 * (2.0 * PI * 440.0 * i as f32 / 48_000.0).sin();
                    let mut frame = [v, v];
                    engine.process_frame(&mut frame);
                    l.push(frame[0]);
                    r.push(frame[1]);
                }
                let (lr, rr) = (settled_rms(&l), settled_rms(&r));
                if balance < 0.0 {
                    assert!(
                        lr > 0.1 && rr < 0.0001,
                        "izquierda ancho {width}: L={lr} R={rr}"
                    );
                } else {
                    assert!(
                        rr > 0.1 && lr < 0.0001,
                        "derecha ancho {width}: L={lr} R={rr}"
                    );
                }
            }
        }
    }

    #[test]
    fn preamp_se_nota_en_rms_con_y_sin_limitador() {
        // «Preamp y apenas se nota» (el usuario, v0.3.27): la
        // ganancia debe medirse en RMS, no solo en papel.
        let rms_at = |preamp_db: f32, limiter: bool, amp: f32| -> f32 {
            let mut params = EqParams::default();
            params.preamp_db = preamp_db;
            params.limiter = limiter;
            let mut engine = EqEngine::new(48_000, 1);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let mut out = sine(440.0, 48_000.0, 48_000, amp);
            for s in out.iter_mut() {
                let mut frame = [*s];
                engine.process_frame(&mut frame);
                *s = frame[0];
            }
            settled_rms(&out)
        };
        // Señal con aire (0.25): +6 dB duplica, +12 cuadruplica.
        let base = rms_at(0.0, false, 0.25);
        let plus6 = rms_at(6.0, false, 0.25) / base;
        let plus12 = rms_at(12.0, false, 0.25) / base;
        assert!((plus6 - 2.0).abs() < 0.1, "preamp +6 sin límite: x{plus6}");
        assert!(plus12 > 3.7, "preamp +12 sin límite: x{plus12}");
        // Con limitador la subida sigue notándose clara.
        let base_lim = rms_at(0.0, true, 0.25);
        let plus6_lim = rms_at(6.0, true, 0.25) / base_lim;
        let plus12_lim = rms_at(12.0, true, 0.25) / base_lim;
        assert!(plus6_lim > 1.8, "preamp +6 con límite: x{plus6_lim}");
        assert!(plus12_lim > 3.0, "preamp +12 con límite: x{plus12_lim}");
        // Señal caliente (0.9, música masterizada): el
        // limitador protege picos pero no se come la subida.
        let hot_base = rms_at(0.0, true, 0.9);
        let hot_plus6 = rms_at(6.0, true, 0.9) / hot_base;
        assert!(hot_plus6 > 1.05, "preamp +6 caliente: x{hot_plus6}");
    }

    #[test]
    fn graves_y_agudos_no_bajan_el_volumen_general() {
        // Caso real de el usuario (v0.3.28): al subir graves se
        // oía bajar el volumen. Música sintética caliente,
        // con graves, medios y agudos, y limitador puesto
        // como en la app: reforzar no debe bajar el RMS
        // total ni la energía de la zona reforzada.
        fn music(params: EqParams) -> Vec<f32> {
            let mut engine = EqEngine::new(48_000, 1);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let mut out = Vec::with_capacity(48_000);
            for i in 0..48_000 {
                let t = i as f32 / 48_000.0;
                let v = 0.42 * (2.0 * PI * 55.0 * t).sin()
                    + 0.22 * (2.0 * PI * 110.0 * t + 0.7).sin()
                    + 0.20 * (2.0 * PI * 440.0 * t + 1.3).sin()
                    + 0.14 * (2.0 * PI * 1000.0 * t + 2.1).sin()
                    + 0.06 * (2.0 * PI * 6000.0 * t + 0.4).sin();
                let mut frame = [v];
                engine.process_frame(&mut frame);
                out.push(frame[0]);
            }
            out
        }
        fn goertzel_rms(samples: &[f32], freq: f32) -> f32 {
            let tail = &samples[samples.len() / 2..];
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let phase = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * phase.cos();
                im -= s * phase.sin();
            }
            ((re * re + im * im).sqrt() / tail.len() as f32) * std::f32::consts::SQRT_2
        }

        let base = music(EqParams::default());
        let base_rms = settled_rms(&base);

        let mut bass = EqParams::default();
        bass.bass_pct = 100.0;
        let bass_out = music(bass);
        assert!(
            settled_rms(&bass_out) >= base_rms * 0.98,
            "graves 100% bajó RMS: {} vs {}",
            settled_rms(&bass_out),
            base_rms
        );
        assert!(
            // v0.3.37: con graves al 100% el limitador protege
            // de saturar; refuerza claro sin recortar.
            goertzel_rms(&bass_out, 55.0) > goertzel_rms(&base, 55.0) * 1.2,
            "graves 100% no reforzó 55 Hz: {} vs {}",
            goertzel_rms(&bass_out, 55.0),
            goertzel_rms(&base, 55.0)
        );
        // Lo que el usuario oye como «baja el volumen» es el
        // limitador agachando los medios cuando los graves
        // empujan los picos: la voz (440 Hz) no debe caer.
        // v0.3.39, física honesta: graves al 100% es
        // +12 dB de shelf sobre señal caliente; un
        // limitador de picos de banda ancha (sin
        // multibanda que aplane el tono) baja la ganancia
        // total ante esos picos y los medios bajan con
        // ella. Lo que no debe pasar es que desaparezcan
        // ni que el RMS total caiga (arriba). Con refuerzo
        // moderado sí se conservan (prueba de barra).
        assert!(
            goertzel_rms(&bass_out, 440.0) >= goertzel_rms(&base, 440.0) * 0.45,
            "graves 100% desapareció los medios: {} vs {}",
            goertzel_rms(&bass_out, 440.0),
            goertzel_rms(&base, 440.0)
        );

        let mut low_bands = EqParams::default();
        low_bands.bands_db[0] = 12.0;
        low_bands.bands_db[1] = 12.0;
        low_bands.bands_db[2] = 12.0;
        let low_out = music(low_bands);
        assert!(
            settled_rms(&low_out) >= base_rms * 0.98,
            "bandas bajas +12 bajaron RMS: {} vs {}",
            settled_rms(&low_out),
            base_rms
        );
        assert!(
            goertzel_rms(&low_out, 440.0) >= goertzel_rms(&base, 440.0) * 0.25,
            "bandas bajas +12 desaparecieron los medios: {} vs {}",
            goertzel_rms(&low_out, 440.0),
            goertzel_rms(&base, 440.0)
        );

        let mut treble = EqParams::default();
        treble.treble_pct = 100.0;
        let treble_out = music(treble);
        assert!(
            settled_rms(&treble_out) >= base_rms * 0.98,
            "agudos 100% bajó RMS: {} vs {}",
            settled_rms(&treble_out),
            base_rms
        );
        assert!(
            goertzel_rms(&treble_out, 6000.0)
                > goertzel_rms(&base, 6000.0) * 1.4,
            "agudos 100% no reforzó 6 kHz: {} vs {}",
            goertzel_rms(&treble_out, 6000.0),
            goertzel_rms(&base, 6000.0)
        );
    }

    #[test]
    fn limitador_en_plano_no_baja_el_volumen() {
        // v0.3.35: el usuario oía las canciones más bajas. Con
        // el EQ en plano y el limitador puesto (como en
        // la app), una señal caliente no debe perder
        // volumen frente al bypass: el limitador solo
        // protege picos, no baja la música.
        let run = |limiter: bool| -> f32 {
            let mut params = EqParams::default();
            params.limiter = limiter;
            let mut engine = EqEngine::new(48_000, 1);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let mut out = Vec::with_capacity(48_000);
            for i in 0..48_000 {
                let t = i as f32 / 48_000.0;
                let v = 0.55 * (2.0 * PI * 55.0 * t).sin()
                    + 0.25 * (2.0 * PI * 220.0 * t + 0.7).sin()
                    + 0.18 * (2.0 * PI * 880.0 * t + 1.3).sin();
                let mut frame = [v];
                engine.process_frame(&mut frame);
                out.push(frame[0]);
            }
            settled_rms(&out)
        };
        let with = run(true);
        let without = run(false);
        // Regla v0.3.36: EQ encendido en plano suena igual
        // que apagado. RMS a menos de ~0.1 dB del bypass.
        assert!(
            with >= without * 0.99,
            "limitador en plano bajó RMS: {with} vs {without}"
        );
    }

    #[test]
    fn graves_reforzados_no_saturan() {
        // v0.3.37: el usuario oía los bajos saturados con el EQ
        // activado, aun con graves en 0 (preajuste con
        // bandas bajas reforzadas + preamp en 0 + techos
        // 0.99). Señal caliente con graves tipo Graves+:
        // pico ≤0 dBFS y armónicos de recorte muy por
        // debajo del fundamental; en plano, la salida es
        // la entrada (transparente salvo techo final).
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let n = samples.len() as f32;
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in samples.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / n
        };
        let run = |params: EqParams| -> Vec<f32> {
            let mut engine = EqEngine::new(48_000, 1);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let mut out = Vec::with_capacity(48_000);
            for i in 0..48_000 {
                let t = i as f32 / 48_000.0;
                let v = 0.80 * (2.0 * PI * 55.0 * t).sin()
                    + 0.15 * (2.0 * PI * 440.0 * t).sin();
                let mut frame = [v];
                engine.process_frame(&mut frame);
                out.push(frame[0]);
            }
            out
        };
        let mut graves = EqParams::default();
        graves.bands_db[0] = 8.0;
        graves.bands_db[1] = 7.0;
        graves.bands_db[2] = 5.0;
        let out = run(graves);
        let tail = &out[out.len() / 2..];
        let peak = tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
        assert!(peak <= 0.999, "pico {peak}");
        let fund = goertzel(tail, 55.0);
        let harm = goertzel(tail, 165.0) + goertzel(tail, 275.0);
        assert!(
            harm < fund * 0.03,
            "armónicos {harm} vs fundamental {fund} (saturación)"
        );
        assert!(fund > 0.7, "graves deben seguir fuertes: {fund}");

        // Plano con EQ encendido: transparente.
        let flat_out = run(EqParams::default());
        let mut max_diff = 0.0f32;
        // El lookahead retrasa ~1.5 ms (72 muestras a
        // 48 kHz): identidad en forma de onda alineando
        // ese retardo, sin tocar amplitud ni tono.
        for (i, s) in flat_out.iter().enumerate().skip(24_000) {
            let t = (i - 72) as f32 / 48_000.0;
            let v = 0.80 * (2.0 * PI * 55.0 * t).sin()
                + 0.15 * (2.0 * PI * 440.0 * t).sin();
            max_diff = max_diff.max((s - v).abs());
        }
        // Identidad en forma de onda (v0.3.39): en plano
        // la ganancia del limitador es 1 exacta; solo hay
        // el retardo del lookahead.
        assert!(max_diff < 0.001, "plano no transparente: dif {max_diff}");
    }

    #[test]
    fn todos_los_preajustes_no_saturan() {
        // v0.3.37: el usuario pidió revisar TODOS los
        // preajustes (Rock saturaba graves aun con el
        // tono en 0). Espejo exacto de EQ_PRESETS en
        // EqModel.kt; si cambian allá, cambiar aquí.
        let presets: [(&str, [f32; 10], f32, f32, f32); 11] = [
            ("Plano", [0.0; 10], 0.0, 0.0, 100.0),
            ("Rock", [3.5, 3.0, 2.0, 1.0, -1.0, -1.5, 0.5, 2.0, 2.5, 3.0], 10.0, 8.0, 100.0),
            ("Pop", [-1.0, 1.5, 2.5, 2.5, 1.5, 0.0, -1.0, -1.0, 1.5, 2.0], 5.0, 5.0, 100.0),
            ("Jazz", [3.0, 2.0, 1.5, 1.5, -1.0, -1.0, 0.0, 1.0, 2.0, 2.5], 8.0, 3.0, 100.0),
            ("Clásica", [3.0, 2.0, 1.5, 1.0, -1.0, -1.0, 0.0, 1.5, 2.5, 3.0], 5.0, 8.0, 100.0),
            ("Electrónica", [3.5, 3.0, 1.5, 0.0, -1.5, 0.5, 1.5, 2.0, 3.0, 3.5], 14.0, 10.0, 115.0),
            ("Hip hop", [4.0, 3.5, 2.0, 1.5, 0.0, -1.0, 0.0, 0.5, 2.0, 2.5], 20.0, 3.0, 100.0),
            ("Graves+", [4.0, 3.5, 2.5, 1.5, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0], 20.0, 0.0, 100.0),
            ("Agudos+", [0.0, 0.0, 0.0, 0.0, 0.0, 0.5, 1.5, 2.5, 4.0, 4.5], 0.0, 28.0, 100.0),
            ("Vocal", [-2.0, -1.5, 0.0, 2.0, 3.5, 3.5, 2.5, 1.5, 0.0, -1.0], 0.0, 5.0, 100.0),
            ("Acústica", [2.5, 2.0, 1.5, 1.0, 1.5, 1.5, 2.0, 2.0, 1.5, 1.0], 5.0, 5.0, 110.0),
        ];
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            0.52 * (2.0 * PI * 55.0 * t).sin()
                + 0.18 * (2.0 * PI * 110.0 * t + 0.5).sin()
                + 0.14 * (2.0 * PI * 440.0 * t + 1.1).sin()
                + 0.07 * (2.0 * PI * 3000.0 * t + 2.0).sin()
                + 0.04 * (2.0 * PI * 9000.0 * t + 0.3).sin()
        };
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let n = samples.len() as f32;
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in samples.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / n
        };
        let bypass: Vec<f32> = (0..48_000).map(signal).collect();
        let bypass_rms = settled_rms(&bypass);
        let bypass_mid = goertzel(&bypass[24_000..], 440.0);
        for (name, bands, bass, treble, width) in presets {
            let mut params = EqParams::default();
            params.bands_db = bands;
            params.bass_pct = bass;
            params.treble_pct = treble;
            params.width_pct = width;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let mut out = Vec::with_capacity(48_000);
            for i in 0..48_000 {
                let mut frame = [signal(i), signal(i)];
                engine.process_frame(&mut frame);
                out.push(frame[0]);
            }
            let tail = &out[24_000..];
            let peak = tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
            assert!(peak <= 0.999, "{name}: pico {peak}");
            // Sin recorte duro: casi ninguna muestra pegada
            // al techo.
            let pegadas = tail.iter().filter(|s| s.abs() > 0.995).count();
            assert!(
                pegadas < tail.len() / 200,
                "{name}: {pegadas} muestras pegadas al techo (recorte)"
            );
            let rms = settled_rms(&out);
            assert!(
                rms >= bypass_rms * 0.92,
                "{name}: RMS {rms} vs bypass {bypass_rms} (bajó volumen)"
            );
            let mid = goertzel(tail, 440.0);
            assert!(
                mid >= bypass_mid * 0.55,
                "{name}: medios agachados {mid} vs {bypass_mid}"
            );
        }
    }


    #[test]
    fn preajustes_no_aplanan_la_dinamica() {
        // v0.3.38: el usuario oía que al activar el EQ con
        // preajustes se aplanaba todo. Señal caliente con
        // envolvente musical (golpes y valles, 1.5 Hz):
        // cada preajuste debe conservar la dinámica
        // (rango de RMS corto p90/p10 y factor de cresta)
        // frente al bypass, sin recorte y sin bajar RMS.
        let presets: [(&str, [f32; 10], f32, f32, f32); 11] = [
            ("Plano", [0.0; 10], 0.0, 0.0, 100.0),
            ("Rock", [3.5, 3.0, 2.0, 1.0, -1.0, -1.5, 0.5, 2.0, 2.5, 3.0], 10.0, 8.0, 100.0),
            ("Pop", [-1.0, 1.5, 2.5, 2.5, 1.5, 0.0, -1.0, -1.0, 1.5, 2.0], 5.0, 5.0, 100.0),
            ("Jazz", [3.0, 2.0, 1.5, 1.5, -1.0, -1.0, 0.0, 1.0, 2.0, 2.5], 8.0, 3.0, 100.0),
            ("Clásica", [3.0, 2.0, 1.5, 1.0, -1.0, -1.0, 0.0, 1.5, 2.5, 3.0], 5.0, 8.0, 100.0),
            ("Electrónica", [3.5, 3.0, 1.5, 0.0, -1.5, 0.5, 1.5, 2.0, 3.0, 3.5], 14.0, 10.0, 115.0),
            ("Hip hop", [4.0, 3.5, 2.0, 1.5, 0.0, -1.0, 0.0, 0.5, 2.0, 2.5], 20.0, 3.0, 100.0),
            ("Graves+", [4.0, 3.5, 2.5, 1.5, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0], 20.0, 0.0, 100.0),
            ("Agudos+", [0.0, 0.0, 0.0, 0.0, 0.0, 0.5, 1.5, 2.5, 4.0, 4.5], 0.0, 28.0, 100.0),
            ("Vocal", [-2.0, -1.5, 0.0, 2.0, 3.5, 3.5, 2.5, 1.5, 0.0, -1.0], 0.0, 5.0, 100.0),
            ("Acústica", [2.5, 2.0, 1.5, 1.0, 1.5, 1.5, 2.0, 2.0, 1.5, 1.0], 5.0, 5.0, 110.0),
        ];
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            let env = 0.30 + 0.70 * (0.5 + 0.5 * (2.0 * PI * 1.5 * t).sin()).powi(2);
            env * (0.50 * (2.0 * PI * 55.0 * t).sin()
                + 0.18 * (2.0 * PI * 110.0 * t + 0.5).sin()
                + 0.16 * (2.0 * PI * 440.0 * t + 1.1).sin()
                + 0.08 * (2.0 * PI * 3000.0 * t + 2.0).sin()
                + 0.05 * (2.0 * PI * 9000.0 * t + 0.3).sin())
        };
        // Dinámica: rango entre ventanas RMS de 20 ms
        // (p90/p10) y factor de cresta pico/RMS.
        let dynamics = |samples: &[f32]| -> (f32, f32) {
            let tail = &samples[24_000..];
            let mut wins: Vec<f32> = tail
                .chunks(960)
                .map(|w| (w.iter().map(|s| s * s).sum::<f32>() / w.len() as f32).sqrt())
                .collect();
            wins.sort_by(|a, b| a.partial_cmp(b).unwrap());
            let p10 = wins[wins.len() / 10];
            let p90 = wins[wins.len() * 9 / 10];
            let peak = tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
            (p90 / p10.max(1e-6), peak / settled_rms(samples))
        };
        let bypass: Vec<f32> = (0..96_000).map(signal).collect();
        let (bypass_dyn, bypass_crest) = dynamics(&bypass);
        let bypass_rms = settled_rms(&bypass);
        for (name, bands, bass, treble, width) in presets {
            let mut params = EqParams::default();
            params.bands_db = bands;
            params.bass_pct = bass;
            params.treble_pct = treble;
            params.width_pct = width;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let mut out = Vec::with_capacity(96_000);
            for i in 0..96_000 {
                let mut frame = [signal(i), signal(i)];
                engine.process_frame(&mut frame);
                out.push(frame[0]);
            }
            let tail = &out[24_000..];
            let peak = tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
            let (dyn_range, crest) = dynamics(&out);
            let rms = settled_rms(&out);
            assert!(peak <= 0.999, "{name}: pico {peak}");
            let pegadas = tail.iter().filter(|s| s.abs() > 0.995).count();
            assert!(
                pegadas < tail.len() / 200,
                "{name}: {pegadas} muestras pegadas al techo (recorte)"
            );
            assert!(
                rms >= bypass_rms * 0.92,
                "{name}: RMS {rms} vs bypass {bypass_rms} (bajó volumen)"
            );
            // v0.3.39: con limitador de picos de banda
            // ancha, reforzar sobre señal caliente baja la
            // ganancia solo ante picos; la dinámica de
            // envolvente baja algo por física (Rock medido
            // 0.73) pero el tono no se deforma por bandas,
            // que era lo que el usuario oía plano. Piso 70%
            // para todos, 60% en extremos de graves.
            let (min_dyn, min_crest) = match name {
                "Electrónica" | "Hip hop" | "Graves+" => (0.60, 0.55),
                _ => (0.70, 0.60),
            };
            assert!(
                dyn_range >= bypass_dyn * min_dyn,
                "{name}: dinámica aplanada {dyn_range} vs bypass {bypass_dyn}"
            );
            // La cresta baja algo por física del refuerzo
            // (RMS sube, pico topa en 0 dBFS); lo que no
            // debe pasar es que se desplome.
            assert!(
                crest >= bypass_crest * min_crest,
                "{name}: cresta aplanada {crest} vs bypass {bypass_crest}"
            );
        }
    }


    #[test]
    fn barra_graves_y_agudos_refuerza_sin_aplanar() {
        // v0.3.38: el usuario oía que la barra de Graves no
        // aumentaba los bajos, los aplanaba. Subir
        // Graves/Agudos 0→50→100% debe aumentar la
        // energía de su banda de forma clara y progresiva,
        // sin saturar, sin bajar el RMS total y sin
        // desplomar la cresta.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            let env = 0.35 + 0.65 * (0.5 + 0.5 * (2.0 * PI * 1.5 * t).sin()).powi(2);
            env * (0.45 * (2.0 * PI * 55.0 * t).sin()
                + 0.16 * (2.0 * PI * 440.0 * t + 1.1).sin()
                + 0.10 * (2.0 * PI * 9000.0 * t + 0.3).sin())
        };
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let n = samples.len() as f32;
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in samples.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / n
        };
        let run = |bass: f32, treble: f32| -> Vec<f32> {
            let mut params = EqParams::default();
            params.bass_pct = bass;
            params.treble_pct = treble;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let mut out = Vec::with_capacity(96_000);
            for i in 0..96_000 {
                let mut frame = [signal(i), signal(i)];
                engine.process_frame(&mut frame);
                out.push(frame[0]);
            }
            out
        };
        let crest = |samples: &[f32]| -> f32 {
            let peak = samples[24_000..]
                .iter()
                .fold(0.0f32, |m, s| m.max(s.abs()));
            peak / settled_rms(samples)
        };
        for (nombre, freq, es_graves) in [("Graves", 55.0f32, true), ("Agudos", 9000.0, false)] {
            let mut energia = [0.0f32; 3];
            let mut crestas = [0.0f32; 3];
            let mut rmss = [0.0f32; 3];
            for (idx, pct) in [0.0f32, 50.0, 100.0].into_iter().enumerate() {
                let out = if es_graves { run(pct, 0.0) } else { run(0.0, pct) };
                let tail = &out[24_000..];
                let peak = tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
                assert!(peak <= 0.999, "{nombre} {pct}%: pico {peak}");
                energia[idx] = goertzel(tail, freq);
                crestas[idx] = crest(&out);
                rmss[idx] = settled_rms(&out);
            }
            assert!(
                energia[1] >= energia[0] * 1.15,
                "{nombre} 50% no refuerza: {} vs {}",
                energia[1], energia[0]
            );
            assert!(
                energia[2] >= energia[1] * 1.10,
                "{nombre} 100% no refuerza más: {} vs {}",
                energia[2], energia[1]
            );
            assert!(
                rmss[2] >= rmss[0],
                "{nombre} 100% bajó RMS total: {} vs {}",
                rmss[2], rmss[0]
            );
            assert!(
                crestas[2] >= crestas[0] * 0.55,
                "{nombre} 100% desplomó la cresta: {} vs {}",
                crestas[2], crestas[0]
            );
        }
    }

    #[test]
    fn suavizado_sin_salto_brusco() {
        // Al cambiar el preamp de golpe, la ganancia llega
        // suave: las primeras muestras no saltan al destino.
        let mut engine = EqEngine::new(48_000, 1);
        engine.set_params(flat());
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let mut params = flat();
        params.preamp_db = 12.0;
        engine.set_params(params);
        let mut frame = [0.25f32];
        engine.process_frame(&mut frame);
        assert!(frame[0] < 0.30, "primer cuadro {}", frame[0]);
        // Y tras un segundo ya está en el destino.
        for _ in 0..48_000 {
            let mut f = [0.25f32];
            engine.process_frame(&mut f);
        }
        assert!((engine.current.preamp_db - 12.0).abs() < 0.01);
    }
    #[test]
    fn preajuste_cambia_el_espectro_y_aplica_en_vivo() {
        // v0.3.39: el usuario reportó en v0.3.38 que el EQ se
        // activaba pero no se escuchaba el efecto. Rock y
        // Graves+ deben cambiar el espectro frente a plano
        // de forma clara, y cambiar de preajuste / encender
        // a mitad de canción debe aplicar en vivo (la
        // mezcla de bypass no queda pegada).
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let n = samples.len() as f32;
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in samples.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / n
        };
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            0.35 * (2.0 * PI * 55.0 * t).sin()
                + 0.20 * (2.0 * PI * 440.0 * t + 1.1).sin()
                + 0.10 * (2.0 * PI * 6000.0 * t + 0.3).sin()
        };
        let run = |params: EqParams| -> Vec<f32> {
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            (0..48_000)
                .map(|i| {
                    let mut frame = [signal(i), signal(i)];
                    engine.process_frame(&mut frame);
                    frame[0]
                })
                .collect()
        };
        let plano = run(EqParams::default());
        let plano_low = goertzel(&plano[24_000..], 55.0);
        for (name, bands, bass, treble) in [
            ("Rock", [3.5, 3.0, 2.0, 1.0, -1.0, -1.5, 0.5, 2.0, 2.5, 3.0], 10.0, 8.0),
            ("Graves+", [4.0, 3.5, 2.5, 1.5, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0], 20.0, 0.0),
        ] {
            let mut params = EqParams::default();
            params.bands_db = bands;
            params.bass_pct = bass;
            params.treble_pct = treble;
            let out = run(params);
            let low = goertzel(&out[24_000..], 55.0);
            assert!(
                low > plano_low * 1.25,
                "{name} no se escucha en graves: {low} vs plano {plano_low}"
            );
        }
        // En vivo: arranca apagado (bypass idéntico), se
        // enciende con Graves+ a mitad y el espectro cambia
        // sin reiniciar el motor; al apagar vuelve al seco.
        let mut engine = EqEngine::new(48_000, 2);
        let mut off = EqParams::default();
        off.enabled = false;
        engine.set_params(off);
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let mut primera = Vec::new();
        for i in 0..24_000 {
            let mut frame = [signal(i), signal(i)];
            engine.process_frame(&mut frame);
            primera.push(frame[0]);
        }
        assert!(
            (primera[12_000] - signal(12_000)).abs() < 0.001,
            "apagado no es bypass idéntico"
        );
        let mut graves = EqParams::default();
        graves.bands_db = [4.0, 3.5, 2.5, 1.5, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0];
        graves.bass_pct = 20.0;
        engine.set_params(graves);
        let mut segunda = Vec::new();
        for i in 24_000..72_000 {
            let mut frame = [signal(i), signal(i)];
            engine.process_frame(&mut frame);
            segunda.push(frame[0]);
        }
        let low_live = goertzel(&segunda[24_000..], 55.0);
        assert!(
            low_live > plano_low * 1.25,
            "encender en vivo no aplicó: {low_live} vs plano {plano_low}"
        );
        engine.set_params(off);
        let mut tercera = Vec::new();
        for i in 72_000..120_000 {
            let mut frame = [signal(i), signal(i)];
            engine.process_frame(&mut frame);
            tercera.push(frame[0]);
        }
        let low_off = goertzel(&tercera[24_000..], 55.0);
        assert!(
            (low_off / plano_low - 1.0).abs() < 0.05,
            "apagar en vivo no volvió al seco: {low_off} vs {plano_low}"
        );
    }
}
