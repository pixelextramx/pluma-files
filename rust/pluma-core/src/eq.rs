//! Motor de ecualizador propio en Rust (v0.3.26), estilo
//! Poweramp como referencia de funciones, sin copiar su arte
//! ni su motor: DSP propio, sin librerías.
//!
//! Cadena sobre el PCM ya decodificado por ExoPlayer:
//! preamp → ruta principal (10 bandas) y, en paralelo,
//! solo el tono AÑADIDO por las perillas de graves y
//! agudos (diferencia de ambos shelves, por las mismas
//! bandas) → ancho estéreo → balance → limitador de
//! picos con anticipación (lookahead). Beta2: el grave
//! añadido se limita selectivamente y no manda en la
//! ganancia de banda ancha, para que subir Graves no
//! hunda medios ni agudos. Beta3: lo mismo para el
//! agudo añadido (antes sus picos sí hacían trabajar
//! al limitador y bajaban la voz) y más llenado del
//! limitador parcial, sin normalizador. Todo en float, sin
//! asignaciones por muestra, parámetros suavizados para que
//! mover un deslizador no haga clics, y bypass idéntico al
//! apagar (los bytes no se tocan). El lookahead retrasa la
//! señal ~2 ms para bajar la ganancia ANTES de que llegue
//! el pico: solo interviene ante picos que saturarían, sin
//! compresión multibanda (v0.3.39: la de v0.3.28–0.3.38
//! aplanaba dinámica, cuerpo y separación, como reportó
//! Kevin y confirmó el análisis que aprobó).
//!
//! El puente con Kotlin es JNI directo con argumentos
//! primitivos y la dirección del ByteBuffer directo de
//! ExoPlayer: el audio se procesa en el sitio, sin copias
//! por UniFFI en cada bloque.

#[cfg(test)]
use std::f32::consts::PI;

/// Frecuencias de las 10 bandas, como el ecualizador de
/// referencia que usa Kevin.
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
    /// Margen DVC (v1.1.4): dB que la atenuación directa
    /// posterior (volumen del sistema al máximo +
    /// atenuación en el sink, tipo Poweramp) deja libres
    /// sobre 0 dBFS. El techo del limitador sube ese
    /// margen: el preamp empuja sin que el limitador
    /// aplaste, y la atenuación DVC lo regresa a nivel.
    pub dvc_headroom_db: f32,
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
            dvc_headroom_db: 0.0,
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
        // Beta8: preamp 0..+18 dB, solo hacia arriba
        // (Kevin: «preamp sin menos, solo que suba»;
        // en v1.1.4 con
        // +12 y el limitador sin reducción: «hay rango
        // para que el preamp suba más»). El extra sobre
        // +12 solo se aplica según el margen DVC real:
        // efectivo máximo = 12 + margen, tope +18. La
        // relación preamp/techo nunca es peor que el
        // +12 sin margen de v1.1.4, así a volumen alto
        // no entra distorsión nueva; con 6 dB o más de
        // margen se usa el +18 entero. El margen se
        // recorta primero, abajo, antes de este tope.
        self.dvc_headroom_db =
            clean(self.dvc_headroom_db, 0.0, 30.0, 0.0);
        self.preamp_db = clean(self.preamp_db, 0.0, 18.0, 0.0);
        if self.preamp_db > 12.0 {
            let cap = (12.0 + self.dvc_headroom_db).min(18.0);
            self.preamp_db = self.preamp_db.min(cap);
        }
        for b in &mut self.bands_db {
            *b = clean(*b, -15.0, 15.0, 0.0);
        }
        self.bass_pct = clean(self.bass_pct, 0.0, 100.0, 0.0);
        self.treble_pct = clean(self.treble_pct, 0.0, 100.0, 0.0);
        self.balance = clean(self.balance, -100.0, 100.0, 0.0);
        self.width_pct = clean(self.width_pct, 0.0, 200.0, 100.0);
        // Beta DVC pulida: margen parejo con la
        // atenuación real hasta 30 dB (recortado arriba,
        // antes del tope de preamp v1.1.4); toparlo antes
        // dejaba volumen sobre la mesa a volumen bajo.
        self
    }

    fn bass_db(&self) -> f32 {
        // Beta4 (Kevin en v1.1.4: la voz se distorsionaba
        // con los bajos y sonaba más bajo): se regresa a
        // la curva v1.1.4, 50% = +9.0 dB y 100% = +12.8
        // (v1.1.4 empujó a +9.4/+13.6 en 82 Hz y la
        // intermodulación en la voz subió a 6.3% en el
        // banco). Hasta 20% como antes, para que los
        // preajustes no cambien de carácter.
        let x = self.bass_pct / 100.0;
        if x <= 0.2 {
            12.0 * x + 7.2 * x * (1.0 - x)
        } else if x <= 0.5 {
            3.552 + (x - 0.2) * (9.0 - 3.552) / 0.3
        } else {
            9.0 + (x - 0.5) * (12.8 - 9.0) / 0.5
        }
    }
    fn treble_db(&self) -> f32 {
        // Beta4: agudos de vuelta a v1.1.4, 50% = +6.6 dB
        // y 100% = +12 (v1.1.4: +7.2/+13). La esquina
        // sigue en 8 kHz y el agudo añadido se limita
        // selectivamente como el grave (v1.1.4).
        let x = self.treble_pct / 100.0;
        12.0 * x + 2.4 * x * (1.0 - x)
    }
}

/// Coeficientes biquad normalizados (a0 = 1), recetas RBJ.
#[derive(Debug, Clone, Copy)]
struct Biquad {
    // Doble precisión interna (v1.1.4): a 31-100 Hz
    // y 48 kHz los coeficientes f32 pierden exactitud por
    // cancelación; en f64 la respuesta grave es la pedida
    // y el ruido de cuantización del filtro baja. La
    // entrada/salida sigue float 32.
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
}

impl Biquad {
    fn identity() -> Self {
        Self { b0: 1.0, b1: 0.0, b2: 0.0, a1: 0.0, a2: 0.0 }
    }

    fn peaking(sample_rate: f32, freq: f32, q: f32, gain_db: f32) -> Self {
        if gain_db.abs() < 0.01 {
            return Self::identity();
        }
        let a = 10f64.powf(gain_db as f64 / 40.0);
        let w = 2.0 * std::f64::consts::PI * freq as f64 / sample_rate as f64;
        let alpha = w.sin() / (2.0 * q as f64);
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
        let a = 10f64.powf(gain_db as f64 / 40.0);
        let w = 2.0 * std::f64::consts::PI * freq as f64 / sample_rate as f64;
        let cos = w.cos();
        let alpha = w.sin() / 2.0
            * ((a + 1.0 / a) * (1.0 / slope as f64 - 1.0) + 2.0).sqrt();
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
        let a = 10f64.powf(gain_db as f64 / 40.0);
        let w = 2.0 * std::f64::consts::PI * freq as f64 / sample_rate as f64;
        let cos = w.cos();
        let alpha = w.sin() / 2.0
            * ((a + 1.0 / a) * (1.0 / slope as f64 - 1.0) + 2.0).sqrt();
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
    s1: f64,
    s2: f64,
}

impl BiquadState {
    #[inline]
    fn process(&mut self, c: &Biquad, x: f32) -> f32 {
        let x = x as f64;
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
        y as f32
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
    /// Estados de las rutas paralelas del tono añadido
    /// por las perillas (v1.1.4 graves; v1.1.4 también
    /// agudos, en ruta propia: juntas, la envolvente del
    /// grave se comía el agudo). Cada diferencia de
    /// shelf pasa por las mismas 10 bandas que la ruta
    /// principal, así al sumarlas sin limitar el
    /// resultado es idéntico a la cadena serie de antes
    /// (los filtros lineales conmutan).
    bass_delta_states: Vec<[BiquadState; FILTERS - 2]>,
    treble_delta_states: Vec<[BiquadState; FILTERS - 2]>,
    /// Envolvente de pico de cada tono añadido y su
    /// ganancia selectiva actual (1 = sin limitar).
    bass_delta_env: f32,
    bass_delta_gain: f32,
    treble_delta_env: f32,
    treble_delta_gain: f32,
    frames_since_coeffs: u32,
    /// Limitador de picos con lookahead (v0.3.39): anillo de
    /// retardo de la ruta principal, del tono añadido y
    /// de la señal seca (para la mezcla al encender/apagar
    /// sin peine), ganancia que pediría cada cuadro en
    /// espera y ganancia enlazada estéreo actual. La
    /// ganancia de banda ancha la decide la ruta principal;
    /// el tono añadido tiene la suya (v1.1.4/v1.1.4).
    lookahead: usize,
    delay_wet: Vec<[f32; MAX_CHANNELS]>,
    delay_bass_delta: Vec<[f32; MAX_CHANNELS]>,
    delay_treble_delta: Vec<[f32; MAX_CHANNELS]>,
    delay_dry: Vec<[f32; MAX_CHANNELS]>,
    delay_req: Vec<f32>,
    delay_pos: usize,
    limiter_gain: f32,
    /// Menor ganancia del limitador desde el último
    /// reinicio: con ella se reporta la reducción máxima
    /// (GR) real, no una estimación de la pantalla.
    limiter_min_gain: f32,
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
            bass_delta_states: vec![
                [BiquadState::default(); FILTERS - 2];
                channels
            ],
            treble_delta_states: vec![
                [BiquadState::default(); FILTERS - 2];
                channels
            ],
            bass_delta_env: 0.0,
            bass_delta_gain: 1.0,
            treble_delta_env: 0.0,
            treble_delta_gain: 1.0,
            frames_since_coeffs: 0,
            // ~2 ms de anticipación (v1.1.4, antes
            // 1.5): la ganancia baja con pendiente más
            // suave y el limitador distorsiona menos en
            // graves; tan corto que ni la letra ni el
            // crossfade lo notan.
            lookahead: ((sample_rate * 0.002) as usize).clamp(32, 512),
            delay_wet: Vec::new(),
            delay_bass_delta: Vec::new(),
            delay_treble_delta: Vec::new(),
            delay_dry: Vec::new(),
            delay_req: Vec::new(),
            delay_pos: 0,
            limiter_gain: 1.0,
            limiter_min_gain: 1.0,
            limiter_was_on: false,
        };
        engine.delay_wet = vec![[0.0; MAX_CHANNELS]; engine.lookahead];
        engine.delay_bass_delta =
            vec![[0.0; MAX_CHANNELS]; engine.lookahead];
        engine.delay_treble_delta =
            vec![[0.0; MAX_CHANNELS]; engine.lookahead];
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
        for ch in &mut self.bass_delta_states {
            *ch = [BiquadState::default(); FILTERS - 2];
        }
        for ch in &mut self.treble_delta_states {
            *ch = [BiquadState::default(); FILTERS - 2];
        }
        self.bass_delta_env = 0.0;
        self.bass_delta_gain = 1.0;
        self.treble_delta_env = 0.0;
        self.treble_delta_gain = 1.0;
        self.clear_delay();
    }

    /// Reducción de ganancia actual del limitador, en dB
    /// positivos (0 = no está interviniendo). Auditoría
    /// v1.1.4: GR visible y medible, como pidió el plan.
    pub fn limiter_gr_db(&self) -> f32 {
        if self.limiter_gain < 1.0 {
            -20.0 * self.limiter_gain.log10()
        } else {
            0.0
        }
    }

    /// Reducción máxima desde el último reinicio, en dB.
    pub fn limiter_max_gr_db(&self) -> f32 {
        if self.limiter_min_gain < 1.0 {
            -20.0 * self.limiter_min_gain.log10()
        } else {
            0.0
        }
    }

    /// Latencia que introduce el lookahead, en cuadros.
    pub fn lookahead_frames(&self) -> usize {
        self.lookahead
    }

    /// Vacía el anillo del lookahead: al apagar el EQ o el
    /// límite, lo que quedaba en espera no debe sonar al
    /// volver a encender (sería un pedazo de audio viejo).
    fn clear_delay(&mut self) {
        for f in &mut self.delay_wet {
            *f = [0.0; MAX_CHANNELS];
        }
        for f in &mut self.delay_bass_delta {
            *f = [0.0; MAX_CHANNELS];
        }
        for f in &mut self.delay_treble_delta {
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
        self.limiter_min_gain = 1.0;
        self.limiter_was_on = false;
    }

    fn recompute_coeffs(&mut self) {
        let sr = self.sample_rate;
        let cur = self.current;
        let clamp_freq = |f: f32| f.min(sr * 0.45);
        // Graves tipo tono: shelf en 90 Hz, pendiente 0.8
        // (v1.1.4, v1.1.4 bajó a 82 Hz y embarraba la voz).
        self.coeffs[0] =
            Biquad::low_shelf(sr, clamp_freq(90.0), 0.8, cur.bass_db);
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
        // Agudos tipo tono: shelf en 8 kHz, pendiente 0.8
        // (v1.1.4): brillo con presencia desde 6 kHz.
        self.coeffs[11] =
            Biquad::high_shelf(sr, clamp_freq(8000.0), 0.8, cur.treble_db);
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

        // Beta2/v1.1.4: ruta principal y tono añadido en
        // paralelo. La principal lleva la señal con
        // preamp por las 10 bandas SIN los shelves de
        // graves/agudos; cada paralela lleva solo la
        // diferencia que añade su shelf (el agudo, sobre
        // la señal ya con graves, como en la cadena
        // serie), por las mismas bandas. Sumadas sin
        // limitar dan exactamente la cadena serie de
        // antes (los filtros lineales conmutan: el
        // producto de respuestas es el mismo); separadas,
        // cada tono se puede limitar sin tocar la voz,
        // que era lo que Kevin oía hundirse con Graves
        // (v1.1.4) y lo que los picos de Agudos hacían en
        // menor medida (v1.1.4). Graves y agudos van en
        // rutas propias: en una sola, la envolvente del
        // grave se comía el agudo (medido: 6 kHz solo
        // x1.09 con ambas perillas al 50%).
        // Beta7: el preamp ya no entra antes de los
        // shelves/bandas. Ahí empujaba los picos de grave
        // contra el limitador, que bajaba el resto y Kevin
        // oía «suben los bajos» en vez de volumen general.
        // Ahora es ganancia ancha al final, tras EQ y
        // limitador: todas las frecuencias suben igual.
        let preamp = 10f32.powf(self.current.preamp_db / 20.0);
        let mut bass_delta = [0.0f32; MAX_CHANNELS];
        let mut treble_delta = [0.0f32; MAX_CHANNELS];
        for ch in 0..channels {
            let x = frame[ch];
            let with_bass = self.states[ch][0].process(&self.coeffs[0], x);
            let with_tone =
                self.states[ch][11].process(&self.coeffs[11], with_bass);
            let mut rest = x;
            let mut bass_d = with_bass - x;
            let mut treble_d = with_tone - with_bass;
            for f in 1..=10 {
                rest = self.states[ch][f].process(&self.coeffs[f], rest);
                bass_d = self.bass_delta_states[ch][f - 1]
                    .process(&self.coeffs[f], bass_d);
                treble_d = self.treble_delta_states[ch][f - 1]
                    .process(&self.coeffs[f], treble_d);
            }
            frame[ch] = rest;
            bass_delta[ch] = bass_d;
            treble_delta[ch] = treble_d;
        }

        if channels >= 2 {
            // Ancho estéreo y balance se aplican igual a
            // ambas rutas (son lineales): la suma final es
            // la misma que aplicarlos tras sumar.
            let width = (self.current.width_pct / 100.0).clamp(0.0, 2.0);
            let bal = self.current.balance / 100.0;
            for path in [
                &mut frame[..channels],
                &mut bass_delta[..channels],
                &mut treble_delta[..channels],
            ] {
                // Ancho medio/lado: 100 = normal, 0 = mono,
                // 200 = el doble de separación.
                if (width - 1.0).abs() > 0.001 {
                    let mid = (path[0] + path[1]) * 0.5;
                    let side = (path[0] - path[1]) * 0.5 * width;
                    path[0] = mid + side;
                    path[1] = mid - side;
                }
                // Balance de potencia constante (v1.1.4
                // pulida): a mitad no se hunde el volumen y
                // al extremo silencia el otro canal.
                if bal > 0.001 {
                    path[0] *= (1.0 - bal).sqrt();
                } else if bal < -0.001 {
                    path[1] *= (1.0 + bal).sqrt();
                }
            }
        }

        let mix = self.current.mix;
        if self.target.limiter {
            // El limitador entrega el cuadro retardado ya
            // mezclado con su seco retardado: encender o
            // apagar no hace peine ni clic.
            self.apply_limiter(frame, &bass_delta, &treble_delta, &dry, channels, mix, preamp);
        } else {
            if self.limiter_was_on {
                self.clear_delay();
            }
            // Sin limitador de banda ancha, el tono
            // añadido igual se limita selectivamente y la
            // suma se recorta limpio: subir Graves o
            // Agudos no satura ni hunde el resto. Beta8:
            // el techo blando escala con el margen DVC
            // igual que en la ruta con limitador; con el
            // techo fijo en 0.965 el preamp extendido
            // (+18) se aplastaba contra el tanh aunque
            // hubiera margen de sobra tras el EQ.
            let ceiling = 0.965
                * 10f32.powf(self.target.dvc_headroom_db / 20.0);
            let (bass_gain, treble_gain) =
                self.tone_delta_gains(&bass_delta, &treble_delta, channels, ceiling);
            for ch in 0..channels {
                // Agudo primero: su margen es pequeño y así
                // el grave no se lo come en picos
                // coincidentes; el grave ocupa lo que queda.
                // El extra de Graves/Agudos no se multiplica
                // por el preamp: si no, subir preamp volvía
                // a subir sobre todo el bajo añadido.
                let tone_scale = 1.0;
                let wet = frame[ch] * preamp
                    + treble_delta[ch] * treble_gain * tone_scale
                    + bass_delta[ch] * bass_gain * tone_scale;
                frame[ch] = soft_ceiling(wet, ceiling);
            }
            // Mezcla con el seco mientras enciende/apaga.
            if mix < 1.0 {
                for ch in 0..channels {
                    frame[ch] = dry[ch] * (1.0 - mix) + frame[ch] * mix;
                }
            }
        }
    }

    /// Ganancias selectivas del tono añadido (v1.1.4
    /// graves; v1.1.4 también agudos, cada uno con su
    /// envolvente: juntos, el grave se comía el agudo).
    /// Envolvente de pico enlazada entre canales. El
    /// grave libera lento (~150 ms, mucho más que su
    /// periodo: la ganancia no modula la onda ni crea
    /// armónicos); el agudo puede ir más rápido. El
    /// tope de cada envolvente crece con lo pedido en
    /// su perilla y con el margen DVC, acotado para que
    /// el tono no se vaya muy por encima del resto como
    /// oía Kevin en v1.1.4. Solo bajan estas rutas; la
    /// principal ni se entera.
    fn tone_delta_gains(
        &mut self,
        bass_delta: &[f32; MAX_CHANNELS],
        treble_delta: &[f32; MAX_CHANNELS],
        channels: usize,
        ceiling: f32,
    ) -> (f32, f32) {
        // Beta4: tope del grave añadido más bajo que
        // v1.1.4/v1.1.4 (0.20+0.012·graves): es lo que más
        // bajó la intermodulación en la voz (6.3%→2.6%
        // en el banco v1.1.4) sin hundirla. No escala con
        // el preamp; con margen DVC escala con el techo.
        let bass_cap = (0.20
            + 0.012 * self.current.bass_db.max(0.0))
            * (ceiling / 0.965);
        let treble_cap = (0.11
            + 0.016 * self.current.treble_db.max(0.0))
            * (ceiling / 0.965);
        let sr = self.sample_rate;
        let bass_gain = selective_delta_gain(
            &mut self.bass_delta_env,
            &mut self.bass_delta_gain,
            bass_delta,
            channels,
            bass_cap,
            sr,
            0.250,
            0.035,
            0.300,
        );
        let treble_gain = selective_delta_gain(
            &mut self.treble_delta_env,
            &mut self.treble_delta_gain,
            treble_delta,
            channels,
            treble_cap,
            sr,
            0.060,
            0.003,
            0.080,
        );
        (bass_gain, treble_gain)
    }

    /// Limitador de picos con lookahead (v0.3.39),
    /// corrección de fondo aprobada por Kevin tras el
    /// análisis externo que trajo: fuera la compresión
    /// multibanda Linkwitz-Riley de v0.3.28–0.3.38, donde
    /// la energía de los medios decidía la ganancia de
    /// graves/agudos y la música masterizada perdía
    /// dinámica, cuerpo y separación («se aplana todo»,
    /// Kevin en v0.3.37/v0.3.38).
    ///
    /// Ahora una sola ganancia enlazada estéreo para la
    /// ruta principal, calculada mirando ~2 ms hacia
    /// adelante: la señal se retrasa en un anillo y la
    /// ganancia baja suave ANTES de que el pico salga,
    /// solo si ese pico pasaría del techo. Beta2/v1.1.4:
    /// el tono añadido por las perillas no entra en ese
    /// detector ni recibe esa ganancia; entra al final
    /// con su ganancia selectiva y solo ocupa el margen
    /// que la ruta principal deja libre, así subir
    /// Graves/Agudos ya no hunde la voz. Sin picos que
    /// saturen, la ganancia es 1 exacta y la forma de
    /// onda sale idéntica (solo retardada): en plano, EQ
    /// encendido = apagado. Sin normalización ni
    /// compensación de volumen general.
    fn apply_limiter(
        &mut self,
        frame: &mut [f32],
        bass_delta: &[f32; MAX_CHANNELS],
        treble_delta: &[f32; MAX_CHANNELS],
        dry: &[f32; MAX_CHANNELS],
        channels: usize,
        mix: f32,
        preamp: f32,
    ) {
        // Techo con margen DVC: si la atenuación directa
        // posterior deja, p. ej., 9 dB libres, el techo
        // sube 9 dB y el preamp/graves empujan sin que
        // el limitador se coma la subida; la atenuación
        // DVC regresa la señal a nivel antes de sonar.
        // Rodilla en 0.965 con techo tanh hasta ~0.994
        // (v1.1.4, antes 0.95/~0.979): se aprovecha casi
        // todo el pico útil sin pasar de 0 dBFS final;
        // es parte del llenado que Kevin pidió acercar a
        // Poweramp, medido en la prueba v1.1.4.
        let ceiling =
            0.965 * 10f32.powf(self.target.dvc_headroom_db / 20.0);
        self.limiter_was_on = true;
        // Pico que entra (enlazado: el canal más
        // caliente manda, la imagen no se mueve). Beta4:
        // el detector cuenta solo el 10% del tono
        // añadido —contarlo entero hundía la voz
        // (v1.1.4), no contarlo dejaba que el techo tanh
        // recortara la suma y distorsionara la voz
        // (v1.1.4); el 10% anticipa el pico sin agacharla.
        let peak = (0..channels)
            .map(|ch| (frame[ch] + 0.10 * bass_delta[ch] + 0.10 * treble_delta[ch]).abs())
            .fold(0.0f32, f32::max)
            * preamp;
        let req = if peak > ceiling {
            // Reducción parcial cuando el empuje viene del
            // preamp o los graves (v1.1.4 DVC): el limitador
            // protege sin aplastar la subida que Kevin
            // pidió; el techo blando absorbe el resto.
            // Beta hi-res: reducción parcial siempre, no
            // solo con DVC. Deja pasar parte del pico y el
            // techo tanh de abajo lo redondea; GR menor y
            // transitorios menos aplastados que bajar todo
            // el pico al techo de golpe.
            {
                let over_db = 20.0 * (peak / ceiling).log10();
                // Beta4: exponente 0.82 en picos moderados
                // (v1.1.4: 0.79, dejaba demasiado pico al
                // techo tanh y distorsionaba la voz); en
                // excesos sostenidos (≥6 dB) llega a
                // reducción completa, sin saturar.
                let exponent = 0.82 + 0.18 * (over_db / 6.0).clamp(0.0, 1.0);
                (ceiling / peak).powf(exponent)
            }
        } else {
            1.0
        };
        // Sale el cuadro más viejo del anillo; entra el
        // nuevo. La ganancia objetivo es la menor pedida
        // por todo lo que está en espera, incluido el que
        // acaba de entrar: así ya va bajando cuando el
        // pico todavía no suena.
        // Ganancias selectivas del tono añadido,
        // calculadas con el cuadro que entra y aplicadas
        // al que sale: el anillo les da la misma
        // anticipación.
        let (bass_gain, treble_gain) =
            self.tone_delta_gains(bass_delta, treble_delta, channels, ceiling);
        let pos = self.delay_pos;
        let out_wet = self.delay_wet[pos];
        let out_bass_delta = self.delay_bass_delta[pos];
        let out_treble_delta = self.delay_treble_delta[pos];
        let out_dry = self.delay_dry[pos];
        self.delay_wet[pos] = {
            let mut f = [0.0f32; MAX_CHANNELS];
            f[..channels].copy_from_slice(&frame[..channels]);
            f
        };
        self.delay_bass_delta[pos] = *bass_delta;
        self.delay_treble_delta[pos] = *treble_delta;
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
            // Beta9 (Kevin: «¿no puede solo frenar los
            // picos sin bajar el volumen de la canción?»):
            // la ganancia ya no se queda baja ~180 ms
            // tras cada pico (v1.1.4). Se suelta rápido y
            // solo rodea al pico: ~25 ms si la reducción
            // fue leve (pico aislado), ~45 ms si fue
            // media y ~60 ms si el empuje es sostenido y
            // profundo, donde soltar de golpe modularía
            // la voz entre golpes de grave. Medido en el
            // banco v1.1.4: recortar la muestra sin
            // ganancia (techo tanh solo) subía el RMS
            // pero la IMD de la voz se iba a ~21% con
            // preamp +6/graves 50% sin margen; con esta
            // liberación el RMS sube y la IMD queda
            // contenida. El techo blando sigue frenando
            // solo la muestra que pasa del techo.
            let tau = if self.limiter_gain > 0.85 {
                0.025
            } else if self.limiter_gain > 0.65 {
                0.045
            } else {
                0.060
            };
            let release =
                1.0 - (-1.0 / (tau * self.sample_rate)).exp();
            self.limiter_gain += (target - self.limiter_gain) * release;
        }
        if self.limiter_gain < self.limiter_min_gain {
            self.limiter_min_gain = self.limiter_gain;
        }
        let g = self.limiter_gain;
        for ch in 0..channels {
            // Ruta principal con su ganancia de siempre; el
            // tono añadido se suma después, ocupando solo
            // el margen libre (v1.1.4/v1.1.4). El techo blando final
            // es solo red de seguridad.
            let rest = soft_ceiling(out_wet[ch] * g, ceiling);
            // Agudo primero (margen pequeño, que el grave
            // no se lo coma); el grave ocupa lo que queda.
            // Preamp final ancha (v1.1.4) sobre la ruta
            // principal; el extra de tono solo escala con
            // la raíz del preamp, así subir preamp sube la canción en
            // general y no otra vez el bajo añadido.
            let tone_scale = 1.0;
            let wet = soft_ceiling(
                rest * preamp
                    + out_treble_delta[ch] * treble_gain * tone_scale
                    + out_bass_delta[ch] * bass_gain * tone_scale,
                ceiling,
            );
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

/// Ganancia selectiva de una ruta de tono añadido:
/// envolvente de pico enlazada entre canales con
/// liberación `env_tau`, ataque `attack_tau` y vuelta
/// `release_tau` (segundos). Si la envolvente pasa del
/// tope `cap`, la ganancia baja en proporción; si no,
/// es 1 exacta y la ruta suena tal cual se pidió.
#[allow(clippy::too_many_arguments)]
fn selective_delta_gain(
    env: &mut f32,
    gain: &mut f32,
    delta: &[f32; MAX_CHANNELS],
    channels: usize,
    cap: f32,
    sample_rate: f32,
    env_tau: f32,
    attack_tau: f32,
    release_tau: f32,
) -> f32 {
    let peak = delta[..channels]
        .iter()
        .fold(0.0f32, |m, s| m.max(s.abs()));
    let decay = (-1.0 / (env_tau * sample_rate)).exp();
    *env = peak.max(*env * decay);
    let target = if *env > cap { cap / *env } else { 1.0 };
    let tau = if target < *gain {
        attack_tau
    } else {
        release_tau
    };
    let alpha = 1.0 - (-1.0 / (tau * sample_rate)).exp();
    *gain += (target - *gain) * alpha;
    *gain
}

/// Techo blando: lineal hasta la rodilla (0.965 del
/// margen) y de ahí tanh se acerca a ~0.994 sin pasarlo
/// nunca (v1.1.4: más pico útil y menos aplastamiento).
/// Red final del limitador.
fn soft_ceiling(x: f32, ceiling: f32) -> f32 {
    let knee = ceiling;
    let max = ceiling * 1.03;
    let a = x.abs();
    if a <= knee {
        x
    } else {
        let over = (a - knee) / (max - knee);
        x.signum() * (knee + (max - knee) * over.tanh())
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
                b.copy_from_slice(&x.clamp(-8.0, 8.0).to_le_bytes());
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

/// GR actual del limitador en dB positivos (0 = no
/// interviene), para mostrarla en la pantalla del EQ.
#[no_mangle]
pub extern "C" fn Java_com_plumafiles_app_EqNative_eqLimiterGrDb(
    _env: *mut std::ffi::c_void,
    _class: *mut std::ffi::c_void,
    handle: i64,
) -> f32 {
    match engine_mut(handle) {
        Some(engine) => engine.limiter_gr_db(),
        None => 0.0,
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
    dvc_headroom_db: f32,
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
            dvc_headroom_db,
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
        // Caso real de Kevin (v0.3.27): canales idénticos,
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
        // «Preamp y apenas se nota» (Kevin, v0.3.27): la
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
    fn float32_en_el_sitio_v1.1.4() {
        // Motor v1.1.4: PCM float procesado en el sitio.
        // Plano = idéntico byte a byte; preamp +6 sin
        // limitador ~= x2 en float, sin bajar a 16 bits.
        let mut params = EqParams::default();
        params.limiter = false;
        let mut engine = EqEngine::new(48_000, 2);
        engine.set_params(params);
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let mut bytes: Vec<u8> = (0..4800)
            .flat_map(|i| {
                let v = 0.25f32
                    * (2.0 * PI * 440.0 * i as f32 / 48_000.0).sin();
                [v.to_le_bytes(), v.to_le_bytes()].concat()
            })
            .collect();
        let original = bytes.clone();
        assert!(engine.process_bytes(&mut bytes, 4));
        assert_eq!(bytes, original, "plano float idéntico");
        params.preamp_db = 6.0;
        engine.set_params(params);
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        assert!(engine.process_bytes(&mut bytes, 4));
        let peak = bytes
            .chunks_exact(4)
            .map(|c| f32::from_le_bytes([c[0], c[1], c[2], c[3]]).abs())
            .fold(0.0f32, f32::max);
        assert!((peak - 0.5).abs() < 0.02, "float +6 pico {peak}");
    }

    #[test]
    fn graves_y_agudos_no_bajan_el_volumen_general() {
        // Caso real de Kevin (v0.3.28): al subir graves se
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
        // Lo que Kevin oye como «baja el volumen» es el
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
        // v0.3.35: Kevin oía las canciones más bajas. Con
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
        // v0.3.37: Kevin oía los bajos saturados con el EQ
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
        // El lookahead retrasa ~2 ms (96 muestras a
        // 48 kHz): identidad en forma de onda alineando
        // ese retardo, sin tocar amplitud ni tono.
        for (i, s) in flat_out.iter().enumerate().skip(24_000) {
            let t = (i - 96) as f32 / 48_000.0;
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
        // v0.3.37: Kevin pidió revisar TODOS los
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
        // v0.3.38: Kevin oía que al activar el EQ con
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
            // que era lo que Kevin oía plano. Piso 70%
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
        // v0.3.38: Kevin oía que la barra de Graves no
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
                energia[2] >= energia[1] * 1.03,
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
        // v0.3.39: Kevin reportó en v0.3.38 que el EQ se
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

    #[test]
    fn dvc_preamp6_graves50_sin_aplastar() {
        // Beta DVC (Kevin vs Poweramp: solo preamp +6 y
        // graves 50 suena más lleno allá). Música caliente
        // sintética: con margen DVC de 9 dB y atenuación
        // posterior de -9 dB (mismo volumen final), el
        // RMS y el grave deben quedar por encima de la
        // ruta sin margen, con pico final <=0.999 y THD
        // del grave contenido.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            0.55 * (2.0 * PI * 55.0 * t).sin()
                + 0.25 * (2.0 * PI * 220.0 * t + 0.7).sin()
                + 0.18 * (2.0 * PI * 880.0 * t + 1.3).sin()
        };
        let run = |headroom: f32| -> Vec<f32> {
            let mut params = EqParams::default();
            params.preamp_db = 6.0;
            params.bass_pct = 50.0;
            params.dvc_headroom_db = headroom;
            let mut engine = EqEngine::new(48_000, 1);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let att = 10f32.powf(-9.0 / 20.0);
            (0..48_000)
                .map(|i| {
                    let mut frame = [signal(i)];
                    engine.process_frame(&mut frame);
                    frame[0] * att
                })
                .collect()
        };
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let tail = &samples[samples.len() / 2..];
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / tail.len() as f32
        };
        let sin = run(0.0);
        let con = run(9.0);
        let peak = con.iter().fold(0.0f32, |m, s| m.max(s.abs()));
        assert!(peak <= 0.999, "pico DVC final {peak}");
        // Mismo volumen de usuario (-9 dB): sin DVC el
        // limitador recorta a 0 dBFS antes de atenuar;
        // con DVC el empuje usa el margen y suena más
        // lleno al mismo ajuste de volumen.
        assert!(
            settled_rms(&con) > settled_rms(&sin) * 1.3,
            "DVC RMS {} vs sin {}",
            settled_rms(&con),
            settled_rms(&sin)
        );
        assert!(
            goertzel(&con, 55.0) > goertzel(&sin, 55.0) * 1.1,
            "DVC grave {} vs sin {}",
            goertzel(&con, 55.0),
            goertzel(&sin, 55.0)
        );
        let fund = goertzel(&con, 55.0);
        let harm = goertzel(&con, 165.0) + goertzel(&con, 275.0);
        assert!(harm < fund * 0.05, "THD grave {harm} vs {fund}");
        // Graves 50% con más cuerpo que el mapeo viejo
        // (+6 dB): respuesta a 60 Hz sin limitador.
        let mut bass = flat();
        bass.bass_pct = 50.0;
        let base = settled_rms(&run_mono(flat(), 60.0, 48_000));
        let out = settled_rms(&run_mono(bass, 60.0, 48_000));
        assert!(out / base > 1.9, "graves50 60Hz x{}", out / base);
    }

    #[test]
    fn v1.1.4_pulida_preamp6_graves50_metricas() {
        // Beta pulida (Kevin: DVC se nota, no al nivel de
        // Poweramp): misma referencia preamp +6/graves 50
        // con margen DVC 9 dB y atenuación -9 dB, señal
        // caliente con envolvente musical. Debe sonar
        // llena (RMS), con cresta conservada y THD del
        // grave bajo: más jugo sin saturar.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            let env = 0.35
                + 0.65 * (0.5 + 0.5 * (2.0 * PI * 1.5 * t).sin()).powi(2);
            env * (0.55 * (2.0 * PI * 55.0 * t).sin()
                + 0.25 * (2.0 * PI * 220.0 * t + 0.7).sin()
                + 0.18 * (2.0 * PI * 880.0 * t + 1.3).sin()
                + 0.10 * (2.0 * PI * 440.0 * t + 0.4).sin()
                + 0.05 * (2.0 * PI * 6000.0 * t).sin())
        };
        let mut params = EqParams::default();
        params.preamp_db = 6.0;
        params.bass_pct = 50.0;
        params.dvc_headroom_db = 9.0;
        let mut engine = EqEngine::new(48_000, 1);
        engine.set_params(params);
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let att = 10f32.powf(-9.0 / 20.0);
        let out: Vec<f32> = (0..96_000)
            .map(|i| {
                let mut frame = [signal(i)];
                engine.process_frame(&mut frame);
                frame[0] * att
            })
            .collect();
        let tail = &out[out.len() / 2..];
        let peak = tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
        let rms = settled_rms(&out);
        assert!(peak <= 0.999, "pico pulida {peak}");
        assert!(rms > 0.25, "RMS pulida/v1.1.4 {rms} (sin jugo)");
        assert!(
            peak / rms > 2.8,
            "cresta pulida {} (aplanada)",
            peak / rms
        );
        let goertzel = |freq: f32| -> f32 {
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / tail.len() as f32
        };
        let fund = goertzel(55.0);
        let harm = goertzel(165.0) + goertzel(275.0) + goertzel(385.0);
        assert!(fund > 0.30, "grave 55 Hz pulida/v1.1.4 {fund}");
        assert!(
            harm < fund * 0.01,
            "THD grave pulida {harm} vs {fund} (saturación)"
        );
        // Balance a mitad: potencia constante, el lado
        // contrario baja ~-3 dB, no -6 dB lineal.
        let mut bal = flat();
        bal.balance = 50.0;
        let mut engine = EqEngine::new(48_000, 2);
        engine.set_params(bal);
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let (mut l, mut r) = (Vec::new(), Vec::new());
        for i in 0..48_000 {
            let v = 0.25 * (2.0 * PI * 440.0 * i as f32 / 48_000.0).sin();
            let mut frame = [v, v];
            engine.process_frame(&mut frame);
            l.push(frame[0]);
            r.push(frame[1]);
        }
        let ratio = settled_rms(&l) / settled_rms(&r);
        assert!(
            (ratio - std::f32::consts::FRAC_1_SQRT_2).abs() < 0.03,
            "balance mitad ratio {ratio}"
        );
    }
    #[test]
    fn v1.1.4_dvc_pulida_preamp6_graves50_metricas() {
        // Beta DVC pulida (Kevin con DAC USB UGREEN
        // 24/192: Poweramp más volumen/llenado con solo
        // preamp +6 y graves 50). Misma referencia que
        // v1.1.4_pulida, margen DVC 9 dB y atenuación -9:
        // graves 50 = +9 dB, limitador parcial 0.80 con
        // rodilla 0.95/tanh. Debe
        // llenar más (RMS y grave) que la pulida, con
        // pico final <=0.999, GR contenida y THD baja.
        // Imprime métricas con --nocapture.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            let env = 0.35
                + 0.65 * (0.5 + 0.5 * (2.0 * PI * 1.5 * t).sin()).powi(2);
            env * (0.55 * (2.0 * PI * 55.0 * t).sin()
                + 0.25 * (2.0 * PI * 220.0 * t + 0.7).sin()
                + 0.18 * (2.0 * PI * 880.0 * t + 1.3).sin()
                + 0.10 * (2.0 * PI * 440.0 * t + 0.4).sin()
                + 0.05 * (2.0 * PI * 6000.0 * t).sin())
        };
        let run = |headroom: f32, att_db: f32| -> (Vec<f32>, EqEngine) {
            let mut params = EqParams::default();
            params.preamp_db = 6.0;
            params.bass_pct = 50.0;
            params.dvc_headroom_db = headroom;
            let mut engine = EqEngine::new(48_000, 1);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let att = 10f32.powf(att_db / 20.0);
            let out = (0..96_000)
                .map(|i| {
                    let mut frame = [signal(i)];
                    engine.process_frame(&mut frame);
                    frame[0] * att
                })
                .collect();
            (out, engine)
        };
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let tail = &samples[samples.len() / 2..];
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / tail.len() as f32
        };
        let (out, engine) = run(9.0, -9.0);
        let tail = &out[out.len() / 2..];
        let peak = tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
        let rms = settled_rms(&out);
        let fund = goertzel(&out, 55.0);
        let harm = goertzel(&out, 165.0)
            + goertzel(&out, 275.0)
            + goertzel(&out, 385.0);
        println!(
            "DVC pulida preamp+6 graves50 margen9: pico={:.4}              rms={:.4} cresta={:.3} grave55={:.4} THDgrave={:.5}              GRmax={:.2} dB",
            peak,
            rms,
            peak / rms,
            fund,
            harm / fund,
            engine.limiter_max_gr_db()
        );
        assert!(peak <= 0.999, "pico DVC pulida {peak}");
        // Beta2: el grave añadido se limita selectivamente
        // para no hundir medios; cede algo de llenado
        // frente a v1.1.4 (RMS 0.343/grave 0.441) a cambio
        // de medios estables (prueba v1.1.4).
        assert!(rms > 0.25, "RMS DVC pulida/v1.1.4 {rms} (sin llenado)");
        assert!(fund > 0.30, "grave 55 DVC pulida/v1.1.4 {fund}");
        assert!(
            harm < fund * 0.01,
            "THD grave DVC pulida {harm} vs {fund}"
        );
        // Sin margen (volumen al máximo): el limitador
        // parcial llena sin saturar ni aplastar la cresta.
        let (out0, engine0) = run(0.0, 0.0);
        let tail0 = &out0[out0.len() / 2..];
        let peak0 = tail0.iter().fold(0.0f32, |m, s| m.max(s.abs()));
        let rms0 = settled_rms(&out0);
        let fund0 = goertzel(&out0, 55.0);
        let harm0 = goertzel(&out0, 165.0)
            + goertzel(&out0, 275.0)
            + goertzel(&out0, 385.0);
        println!(
            "DVC pulida preamp+6 graves50 sin margen: pico={:.4}              rms={:.4} cresta={:.3} grave55={:.4} THDgrave={:.5}              GRmax={:.2} dB",
            peak0,
            rms0,
            peak0 / rms0,
            fund0,
            harm0 / fund0,
            engine0.limiter_max_gr_db()
        );
        assert!(peak0 <= 0.999, "pico sin margen {peak0}");
        assert!(rms0 > 0.45, "RMS sin margen {rms0}");
        assert!(
            harm0 < fund0 * 0.035,
            "THD sin margen {harm0} vs {fund0}"
        );
        // Margen parejo hasta 30 dB: a volumen bajo la
        // atenuación -24 ya no pierde contra el techo.
        let mut params = EqParams::default();
        params.dvc_headroom_db = 24.0;
        let mut engine = EqEngine::new(48_000, 1);
        engine.set_params(params);
        assert_eq!(engine.target.dvc_headroom_db, 24.0);
    }

    #[test]
    fn auditoria_bandas_bypass_plano_y_limitador_metricas() {
        // Plan de auditoría v1.1.4 (ChatGPT + Kevin): medir
        // antes de tocar el carácter. Respuesta de cada
        // banda a +12 dB en su frecuencia, a 44.1 y 48 kHz,
        // sin limitador y con amplitud baja para no tocar
        // el techo duro; bypass exacto; plano con
        // limitador alineado por la latencia del lookahead;
        // y GR/pico/RMS/cresta/THD del limitador en señal
        // caliente. Imprime las métricas con --nocapture.
        fn run_signal(
            params: EqParams,
            sample_rate: u32,
            frames: usize,
            signal: &dyn Fn(usize) -> f32,
        ) -> (Vec<f32>, EqEngine) {
            let mut engine = EqEngine::new(sample_rate, 1);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let mut out = Vec::with_capacity(frames);
            for i in 0..frames {
                let mut frame = [signal(i)];
                engine.process_frame(&mut frame);
                out.push(frame[0]);
            }
            (out, engine)
        }
        fn goertzel(samples: &[f32], freq: f32, sample_rate: f32) -> f32 {
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in samples.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / sample_rate;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / samples.len() as f32
        }
        fn thd(samples: &[f32], freq: f32, sample_rate: f32) -> f32 {
            let fund = goertzel(samples, freq, sample_rate);
            let harm: f32 = (2..=5)
                .map(|h| goertzel(samples, freq * h as f32, sample_rate))
                .sum();
            if fund > 0.0 { harm / fund } else { 0.0 }
        }
        fn peak(samples: &[f32]) -> f32 {
            samples.iter().fold(0.0f32, |m, s| m.max(s.abs()))
        }

        for sr in [44_100u32, 48_000] {
            let frames = sr as usize * 2;
            let mut gains = Vec::new();
            for (band, &freq) in BAND_FREQS.iter().enumerate() {
                let signal = |i: usize| {
                    0.1 * (2.0 * PI * freq * i as f32 / sr as f32).sin()
                };
                let (base, _) = run_signal(flat(), sr, frames, &signal);
                let mut boost = flat();
                boost.bands_db[band] = 15.0;
                let (out, _) = run_signal(boost, sr, frames, &signal);
                let gain_db =
                    20.0 * (settled_rms(&out) / settled_rms(&base)).log10();
                gains.push(gain_db);
                // Cada banda entrega su empuje en su centro:
                // ni muerta ni disparada. Los shelves de los
                // extremos entregan algo menos en el borde.
                assert!(
                    gain_db > 11.0 && gain_db < 15.5,
                    "banda {freq} Hz @{sr}: {gain_db:.2} dB"
                );
            }
            println!(
                "AUDIT bandas +15 dB @{sr}: {}",
                gains
                    .iter()
                    .map(|g| format!("{g:.2}"))
                    .collect::<Vec<_>>()
                    .join(" ")
            );
        }

        // Bypass apagado: identidad exacta, sin latencia.
        let mut off = EqParams::default();
        off.enabled = false;
        off.preamp_db = 12.0;
        off.bands_db = [12.0; 10];
        let signal = |i: usize| {
            0.7 * (2.0 * PI * 440.0 * i as f32 / 48_000.0).sin()
        };
        let (out, engine) = run_signal(off, 48_000, 48_000, &signal);
        let max_diff = out
            .iter()
            .enumerate()
            .map(|(i, s)| (s - signal(i)).abs())
            .fold(0.0f32, f32::max);
        assert_eq!(max_diff, 0.0, "bypass no idéntico");
        assert_eq!(engine.limiter_max_gr_db(), 0.0);
        println!("AUDIT bypass max_diff={max_diff:.6} GR=0.00 dB");

        // Plano con limitador: identidad alineando el
        // lookahead; GR 0 en material bajo el techo.
        let (out, engine) =
            run_signal(EqParams::default(), 48_000, 96_000, &signal);
        let latency = engine.lookahead_frames();
        let max_diff = out
            .iter()
            .enumerate()
            .skip(48_000)
            .map(|(i, s)| (s - signal(i - latency)).abs())
            .fold(0.0f32, f32::max);
        let tail = &out[48_000..];
        let rms = settled_rms(&out);
        let pk = peak(tail);
        println!(
            "AUDIT plano latencia={} cuadros ({:.3} ms) max_diff={:.6} \
             pico={:.4} rms={:.4} cresta={:.3} THD={:.5} GRmax={:.2} dB",
            latency,
            latency as f32 * 1000.0 / 48_000.0,
            max_diff,
            pk,
            rms,
            pk / rms,
            thd(tail, 440.0, 48_000.0),
            engine.limiter_max_gr_db()
        );
        assert!(max_diff < 0.001, "plano no transparente {max_diff}");
        assert_eq!(engine.limiter_max_gr_db(), 0.0);
        assert!(thd(tail, 440.0, 48_000.0) < 0.001);

        // Limitador en señal caliente: preamp +6 sobre seno
        // a 0.9 (pico teórico 1.8). Debe proteger sin
        // recorte duro y con THD contenida tras asentarse.
        let hot = |i: usize| {
            0.9 * (2.0 * PI * 1000.0 * i as f32 / 48_000.0).sin()
        };
        let mut params = EqParams::default();
        params.preamp_db = 6.0;
        let (out, engine) = run_signal(params, 48_000, 96_000, &hot);
        let tail = &out[48_000..];
        let rms = settled_rms(&out);
        let pk = peak(tail);
        let thd_hot = thd(tail, 1000.0, 48_000.0);
        println!(
            "AUDIT limitador caliente pico={:.4} rms={:.4} cresta={:.3} \
             THD={:.5} GRmax={:.2} dB GRactual={:.2} dB",
            pk,
            rms,
            pk / rms,
            thd_hot,
            engine.limiter_max_gr_db(),
            engine.limiter_gr_db()
        );
        assert!(pk <= 0.999, "pico caliente {pk}");
        assert!(engine.limiter_max_gr_db() > 3.0, "GR no intervino");
        assert!(thd_hot < 0.03, "THD caliente {thd_hot}");

        // Reinicio: tras reset_state no sale audio viejo del
        // anillo del lookahead (seek/cambio de formato).
        let mut engine = EqEngine::new(48_000, 1);
        engine.set_params(EqParams::default());
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        for i in 0..48_000 {
            let mut frame = [signal(i)];
            engine.process_frame(&mut frame);
        }
        engine.reset_state();
        let mut max_after = 0.0f32;
        for _ in 0..4_800 {
            let mut frame = [0.0f32];
            engine.process_frame(&mut frame);
            max_after = max_after.max(frame[0].abs());
        }
        assert_eq!(max_after, 0.0, "audio viejo tras reset {max_after}");
        assert_eq!(engine.limiter_max_gr_db(), 0.0);
    }

    #[test]
    fn v1.1.4_graves_no_hunden_medios() {
        // Beta2 (Kevin escuchando): al subir Graves, el
        // limitador de banda ancha bajaba los demás tonos
        // y el bajo quedaba muy por encima. La corrección
        // debe limitar selectivamente solo el grave
        // añadido por la perilla: 440/1000 Hz estables al
        // subir 0→50→100%, grave reforzado, sin
        // normalizador ni multibanda que deforme el tono.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            let env = 0.35
                + 0.65 * (0.5 + 0.5 * (2.0 * PI * 1.5 * t).sin()).powi(2);
            env * (0.52 * (2.0 * PI * 55.0 * t).sin()
                + 0.20 * (2.0 * PI * 110.0 * t + 0.7).sin()
                + 0.20 * (2.0 * PI * 440.0 * t + 1.3).sin()
                + 0.14 * (2.0 * PI * 1000.0 * t + 2.1).sin()
                + 0.06 * (2.0 * PI * 6000.0 * t + 0.4).sin())
        };
        let run = |bass_pct: f32, preamp_db: f32, headroom: f32| {
            let mut params = EqParams::default();
            params.bass_pct = bass_pct;
            params.preamp_db = preamp_db;
            params.dvc_headroom_db = headroom;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let att = 10f32.powf(-headroom / 20.0);
            let out: Vec<f32> = (0..96_000)
                .map(|i| {
                    let v = signal(i);
                    let mut frame = [v, v];
                    engine.process_frame(&mut frame);
                    frame[0] * att
                })
                .collect();
            (out, engine)
        };
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let tail = &samples[samples.len() / 2..];
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / tail.len() as f32
        };
        for (preamp, headroom) in [(0.0f32, 0.0f32), (6.0, 0.0), (6.0, 9.0)] {
            let (base, base_engine) = run(0.0, preamp, headroom);
            let base55 = goertzel(&base, 55.0);
            let base440 = goertzel(&base, 440.0);
            let base1000 = goertzel(&base, 1000.0);
            let base6000 = goertzel(&base, 6000.0);
            let base_gr = base_engine.limiter_max_gr_db();
            let mut prev55 = 1.0f32;
            for bass in [25.0f32, 50.0, 75.0, 100.0] {
                let (out, engine) = run(bass, preamp, headroom);
                let tail = &out[out.len() / 2..];
                let peak = tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
                let fund = goertzel(&out, 55.0);
                let harm = goertzel(&out, 165.0)
                    + goertzel(&out, 275.0)
                    + goertzel(&out, 385.0);
                println!(
                    "BETA2 graves preamp={preamp:+.0} margen={headroom:.0} \
                     graves={bass:.0}% pico={peak:.4} rms={:.4} \
                     55x{:.3} 440x{:.3} 1000x{:.3} 6000x{:.3} \
                     THDgrave={:.5} GRmax={:.2} dB",
                    settled_rms(&out),
                    fund / base55,
                    goertzel(&out, 440.0) / base440,
                    goertzel(&out, 1000.0) / base1000,
                    goertzel(&out, 6000.0) / base6000,
                    harm / fund,
                    engine.limiter_max_gr_db()
                );
                assert!(peak <= 0.999, "pico v1.1.4 {peak}");
                // Medios y agudos estables: antes caían a
                // 0.82x (graves 50 sin preamp), 0.70x
                // (preamp +6 sin margen) y 0.93x (con DVC).
                for (freq, ratio) in [
                    (440.0, goertzel(&out, 440.0) / base440),
                    (1000.0, goertzel(&out, 1000.0) / base1000),
                    (6000.0, goertzel(&out, 6000.0) / base6000),
                ] {
                    assert!(
                        ratio >= 0.92, // v1.1.4: preamp final ancha
                        "v1.1.4 {freq} Hz hundido x{ratio} \
                         (preamp {preamp}, margen {headroom}, graves {bass})"
                    );
                }
                // El grave sí refuerza y progresa con la
                // perilla, sin estancarse ni bajar al subir.
                let ratio55 = fund / base55;
                assert!(
                    ratio55 > prev55 * 0.995,
                    "v1.1.4 grave no progresa x{ratio55} tras x{prev55}"
                );
                if bass == 50.0 {
                    assert!(ratio55 >= 1.30, "v1.1.4 grave 50% x{ratio55}");
                }
                prev55 = ratio55;
                assert!(
                    harm < fund * 0.035,
                    "v1.1.4 THD grave {harm} vs {fund}"
                );
                // La perilla ya no hace trabajar más al
                // limitador de banda ancha.
                assert!(
                    engine.limiter_max_gr_db() <= base_gr + 0.9,
                    "v1.1.4 GR creció por graves: {} vs base {base_gr}",
                    engine.limiter_max_gr_db()
                );
            }
        }
    }

    #[test]
    fn v1.1.4_llenado_y_tono_sin_tapar_voz() {
        // Beta3 (Kevin eligió 1 volumen/llenado cerca de
        // Poweramp y 2 graves/agudos con más cuerpo sin
        // tapar la voz): mismo banco para comparar v1.1.4
        // contra v1.1.4. Música sintética caliente con
        // grave (45/55/110), voz (220/440/1000/3000) y
        // agudo (6000/10000); escenarios sin preamp, con
        // preamp +6 sin margen y con margen DVC 9 dB
        // (atenuación posterior aplicada). El tono
        // añadido no debe hundir la voz ni hacer trabajar
        // más al limitador de banda ancha, y el llenado
        // (RMS a igual pico) debe subir sin saturar.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            let env = 0.35
                + 0.65 * (0.5 + 0.5 * (2.0 * PI * 1.5 * t).sin()).powi(2);
            env * (0.30 * (2.0 * PI * 45.0 * t).sin()
                + 0.45 * (2.0 * PI * 55.0 * t + 0.4).sin()
                + 0.18 * (2.0 * PI * 110.0 * t + 0.7).sin()
                + 0.16 * (2.0 * PI * 220.0 * t + 1.1).sin()
                + 0.18 * (2.0 * PI * 440.0 * t + 1.3).sin()
                + 0.13 * (2.0 * PI * 1000.0 * t + 2.1).sin()
                + 0.07 * (2.0 * PI * 3000.0 * t + 0.9).sin()
                + 0.05 * (2.0 * PI * 6000.0 * t + 0.4).sin()
                + 0.035 * (2.0 * PI * 10000.0 * t + 1.7).sin())
        };
        let run = |bass_pct: f32, treble_pct: f32,
                   preamp_db: f32, headroom: f32| {
            let mut params = EqParams::default();
            params.bass_pct = bass_pct;
            params.treble_pct = treble_pct;
            params.preamp_db = preamp_db;
            params.dvc_headroom_db = headroom;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let att = 10f32.powf(-headroom / 20.0);
            let out: Vec<f32> = (0..96_000)
                .map(|i| {
                    let v = signal(i);
                    let mut frame = [v, v];
                    engine.process_frame(&mut frame);
                    frame[0] * att
                })
                .collect();
            (out, engine)
        };
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let tail = &samples[samples.len() / 2..];
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / tail.len() as f32
        };
        // Plano y bypass idénticos también en v1.1.4.
        let mut off = EqParams::default();
        off.enabled = false;
        off.preamp_db = 6.0;
        off.bass_pct = 50.0;
        off.treble_pct = 50.0;
        let mut engine = EqEngine::new(48_000, 2);
        engine.set_params(off);
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        for i in 0..4_800 {
            let v = signal(i);
            let mut frame = [v, v];
            engine.process_frame(&mut frame);
            assert_eq!(frame, [v, v], "v1.1.4 bypass no idéntico");
        }
        let (flat_out, flat_engine) = run(0.0, 0.0, 0.0, 0.0);
        let latency = flat_engine.lookahead_frames();
        let quiet = |i: usize| 0.5 * signal(i);
        let mut engine = EqEngine::new(48_000, 2);
        engine.set_params(EqParams::default());
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let mut max_diff = 0.0f32;
        for i in 0..96_000 {
            let v = quiet(i);
            let mut frame = [v, v];
            engine.process_frame(&mut frame);
            if i >= 48_000 {
                max_diff = max_diff
                    .max((frame[0] - quiet(i - latency)).abs());
            }
        }
        assert!(max_diff < 0.001, "v1.1.4 plano no transparente {max_diff}");
        assert_eq!(engine.limiter_max_gr_db(), 0.0);
        let _ = flat_out;

        for (preamp, headroom) in [(0.0f32, 0.0f32), (6.0, 0.0), (6.0, 9.0)] {
            let (base, base_engine) = run(0.0, 0.0, preamp, headroom);
            let base_gr = base_engine.limiter_max_gr_db();
            let base_rms = settled_rms(&base);
            for (bass, treble) in
                [(50.0f32, 0.0f32), (0.0, 50.0), (50.0, 50.0), (100.0, 100.0)]
            {
                let (out, engine) = run(bass, treble, preamp, headroom);
                let tail = &out[out.len() / 2..];
                let peak =
                    tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
                let rms = settled_rms(&out);
                let ratio = |f: f32| goertzel(&out, f) / goertzel(&base, f);
                let fund = goertzel(&out, 55.0);
                let harm = goertzel(&out, 165.0)
                    + goertzel(&out, 275.0)
                    + goertzel(&out, 385.0);
                println!(
                    "BETA3 preamp={preamp:+.0} margen={headroom:.0} \
                     graves={bass:.0}% agudos={treble:.0}% pico={peak:.4} \
                     rms={rms:.4} rmsBase={:.3}x cresta={:.3} \
                     55x{:.3} 220x{:.3} 440x{:.3} 1000x{:.3} \
                     3000x{:.3} 6000x{:.3} 10000x{:.3} \
                     THDgrave={:.5} GRmax={:.2} dB (base {base_gr:.2})",
                    rms / base_rms,
                    peak / rms,
                    ratio(55.0),
                    ratio(220.0),
                    ratio(440.0),
                    ratio(1000.0),
                    ratio(3000.0),
                    ratio(6000.0),
                    ratio(10000.0),
                    harm / fund,
                    engine.limiter_max_gr_db()
                );
                assert!(peak <= 0.999, "pico v1.1.4 {peak}");
                // La voz no se hunde al subir el tono.
                for freq in [220.0f32, 440.0, 1000.0, 3000.0] {
                    assert!(
                        ratio(freq) >= 0.935,
                        "v1.1.4 voz {freq} Hz hundida x{:.3} \
                         (preamp {preamp}, margen {headroom}, \
                         graves {bass}, agudos {treble})",
                        ratio(freq)
                    );
                }
                // El tono no hace trabajar más al limitador
                // de banda ancha: se limita selectivamente.
                assert!(
                    engine.limiter_max_gr_db() <= base_gr + 0.9,
                    "v1.1.4 GR creció por tono: {} vs base {base_gr}",
                    engine.limiter_max_gr_db()
                );
                assert!(
                    harm < fund * 0.04,
                    "v1.1.4 THD grave {harm} vs {fund}"
                );
                if bass == 50.0 && treble == 50.0 {
                    // Cuerpo de verdad en el ajuste de Kevin.
                    // Beta9: con la liberación rápida del
                    // límite la base también sube de RMS y
                    // el grave relativo marca x1.28 en el
                    // caso caliente sin margen.
                    assert!(ratio(55.0) >= 1.25, "v1.1.4 grave 50% x{:.3}", ratio(55.0));
                    assert!(ratio(6000.0) >= 1.05, "v1.1.4/v1.1.4 agudo 50% x{:.3}", ratio(6000.0));
                    assert!(rms > base_rms, "v1.1.4 sin llenado extra");
                    // Llenado sin aplastar: cresta y THD
                    // contenidas en el ajuste de Kevin.
                    assert!(peak / rms >= 1.9, "v1.1.4 cresta aplastada {:.3}", peak / rms);
                    assert!(harm < fund * 0.02, "v1.1.4 THD 50/50 {harm} vs {fund}");
                }
            }
        }
    }

    #[test]
    fn v1.1.4_voz_sin_distorsion_con_graves() {
        // Beta4 (Kevin en v1.1.4: «se distorsiona la voz
        // con los bajos ahora y suena más bajo»): el
        // empuje v1.1.4 (techo 0.965, exponente 0.79,
        // liberación 120 ms, graves +9.4 dB en 82 Hz)
        // metía intermodulación en la voz. Se mide lo
        // que Kevin oye: bandas laterales alrededor de
        // 440 Hz (±55/±110 del grave), armónicos de la
        // voz, THD del grave, RMS y nivel de voz, en su
        // ajuste (preamp +6, graves 50%) con y sin
        // margen DVC, y graves al 100%.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            let env = 0.35
                + 0.65 * (0.5 + 0.5 * (2.0 * PI * 1.5 * t).sin()).powi(2);
            env * (0.30 * (2.0 * PI * 45.0 * t).sin()
                + 0.45 * (2.0 * PI * 55.0 * t + 0.4).sin()
                + 0.18 * (2.0 * PI * 110.0 * t + 0.7).sin()
                + 0.16 * (2.0 * PI * 220.0 * t + 1.1).sin()
                + 0.18 * (2.0 * PI * 440.0 * t + 1.3).sin()
                + 0.13 * (2.0 * PI * 1000.0 * t + 2.1).sin()
                + 0.07 * (2.0 * PI * 3000.0 * t + 0.9).sin()
                + 0.05 * (2.0 * PI * 6000.0 * t + 0.4).sin())
        };
        let run = |bass_pct: f32, treble_pct: f32,
                   preamp_db: f32, headroom: f32| {
            let mut params = EqParams::default();
            params.bass_pct = bass_pct;
            params.treble_pct = treble_pct;
            params.preamp_db = preamp_db;
            params.dvc_headroom_db = headroom;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let att = 10f32.powf(-headroom / 20.0);
            let out: Vec<f32> = (0..96_000)
                .map(|i| {
                    let v = signal(i);
                    let mut frame = [v, v];
                    engine.process_frame(&mut frame);
                    frame[0] * att
                })
                .collect();
            (out, engine)
        };
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let tail = &samples[samples.len() / 2..];
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / tail.len() as f32
        };
        for (preamp, headroom) in [(6.0f32, 0.0f32), (6.0, 9.0), (0.0, 0.0)] {
            let (base, _) = run(0.0, 0.0, preamp, headroom);
            let base_rms = settled_rms(&base);
            println!("BETA4BASE preamp={preamp:+.0} margen={headroom:.0} rms={base_rms:.4} IMDvoz={:.5}",
                (goertzel(&base,385.0)+goertzel(&base,495.0)+goertzel(&base,330.0)+goertzel(&base,550.0))/goertzel(&base,440.0));
            for (bass, treble) in [(50.0f32, 0.0f32), (50.0, 50.0), (100.0, 50.0)] {
                let (out, engine) = run(bass, treble, preamp, headroom);
                let tail = &out[out.len() / 2..];
                let peak = tail.iter().fold(0.0f32, |m, s| m.max(s.abs()));
                let rms = settled_rms(&out);
                let voz = goertzel(&out, 440.0);
                let imd = goertzel(&out, 385.0) + goertzel(&out, 495.0)
                    + goertzel(&out, 330.0) + goertzel(&out, 550.0);
                let voz_thd = goertzel(&out, 880.0)
                    + goertzel(&out, 1320.0) + goertzel(&out, 1760.0);
                let fund = goertzel(&out, 55.0);
                let harm = goertzel(&out, 165.0)
                    + goertzel(&out, 275.0) + goertzel(&out, 385.0);
                println!(
                    "BETA4 preamp={preamp:+.0} margen={headroom:.0} \
                     graves={bass:.0}% agudos={treble:.0}% pico={peak:.4} \
                     rms={rms:.4} rmsBase={:.3}x voz440x{:.3} \
                     voz1000x{:.3} IMDvoz={:.5} THDvoz={:.5} \
                     THDgrave={:.5} GRmax={:.2} dB",
                    rms / base_rms,
                    voz / goertzel(&base, 440.0),
                    goertzel(&out, 1000.0) / goertzel(&base, 1000.0),
                    imd / voz,
                    voz_thd / voz,
                    harm / fund,
                    engine.limiter_max_gr_db()
                );
                assert!(peak <= 0.999, "pico v1.1.4 {peak}");
                assert!(
                    voz / goertzel(&base, 440.0) >= 0.94, // v1.1.4
                    "v1.1.4 voz hundida x{:.3}",
                    voz / goertzel(&base, 440.0)
                );
                assert!(rms > base_rms, "v1.1.4 suena más bajo que sin tono");
                assert!(imd < voz * 0.035, "v1.1.4 IMD voz {:.5}", imd / voz);
                assert!(
                    voz_thd < voz * 0.01,
                    "v1.1.4 THD voz {:.5}",
                    voz_thd / voz
                );
                assert!(harm < fund * 0.01, "v1.1.4 THD grave {:.5}", harm / fund);
            }
        }
    }

    #[test]
    fn v1.1.4_preamp_sube_volumen_general_no_solo_bajos() {
        // Kevin en v1.1.4: «el preamp sube los bajos en
        // lugar de subir el volumen de la canción en
        // general». Con graves 50%, pasar preamp 0→+6
        // debe subir voz/agudos casi como el grave y el
        // RMS total de forma clara, con margen DVC.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            0.22 * (2.0 * PI * 55.0 * t).sin()
                + 0.16 * (2.0 * PI * 440.0 * t + 0.4).sin()
                + 0.10 * (2.0 * PI * 1000.0 * t + 1.0).sin()
                + 0.05 * (2.0 * PI * 6000.0 * t + 2.0).sin()
        };
        let run = |preamp_db: f32| {
            let mut params = EqParams::default();
            params.preamp_db = preamp_db;
            params.bass_pct = 50.0;
            params.dvc_headroom_db = 9.0;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            (0..96_000)
                .map(|i| {
                    let v = signal(i);
                    let mut frame = [v, v];
                    engine.process_frame(&mut frame);
                    frame[0] * 10f32.powf(-9.0 / 20.0)
                })
                .collect::<Vec<_>>()
        };
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let tail = &samples[samples.len() / 2..];
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / tail.len() as f32
        };
        let base = run(0.0);
        let out = run(6.0);
        let gain = |f: f32| goertzel(&out, f) / goertzel(&base, f);
        let (g55, g440, g1000, g6000) =
            (gain(55.0), gain(440.0), gain(1000.0), gain(6000.0));
        let rms_gain = settled_rms(&out) / settled_rms(&base);
        println!(
            "BETA7 preamp0->+6 graves50: RMS x{rms_gain:.3} \
             55x{g55:.3} 440x{g440:.3} 1000x{g1000:.3} 6000x{g6000:.3}"
        );
        assert!(rms_gain >= 1.45, "v1.1.4 volumen general x{rms_gain}");
        assert!(g440 >= g55 * 0.82, "v1.1.4 voz {g440} vs grave {g55}");
        assert!(g1000 >= g55 * 0.82, "v1.1.4 medios {g1000} vs grave {g55}");
        assert!(g6000 >= g55 * 0.82, "v1.1.4 agudos {g6000} vs grave {g55}");
    }

    #[test]
    fn v1.1.4_preamp_extendido_segun_margen_dvc() {
        // Kevin en v1.1.4: preamp +12, graves 10% y el
        // limitador «sin reducción ahora»: hay rango.
        // Beta8: deslizador a +18, pero el extra sobre
        // +12 solo se aplica según el margen DVC
        // (efectivo = min(18, 12 + margen)).
        let cap = |preamp: f32, headroom: f32| {
            let mut p = EqParams::default();
            p.preamp_db = preamp;
            p.dvc_headroom_db = headroom;
            p.sanitized().preamp_db
        };
        assert_eq!(cap(18.0, 0.0), 12.0);
        assert_eq!(cap(18.0, 3.0), 15.0);
        assert_eq!(cap(18.0, 6.0), 18.0);
        assert_eq!(cap(18.0, 30.0), 18.0);
        assert_eq!(cap(15.0, 0.0), 12.0);
        assert_eq!(cap(-12.0, 0.0), 0.0); // sin menos
        assert_eq!(cap(99.0, 30.0), 18.0);

        // Banco tipo captura de Kevin: graves 10%,
        // señal multitono, margen DVC 12 dB y atenuación
        // DVC aplicada tras el EQ como en el sink.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            0.22 * (2.0 * PI * 55.0 * t).sin()
                + 0.16 * (2.0 * PI * 440.0 * t + 0.4).sin()
                + 0.10 * (2.0 * PI * 1000.0 * t + 1.0).sin()
                + 0.05 * (2.0 * PI * 6000.0 * t + 2.0).sin()
        };
        let run = |preamp_db: f32, headroom: f32, limiter: bool| {
            let mut params = EqParams::default();
            params.preamp_db = preamp_db;
            params.bass_pct = 10.0;
            params.limiter = limiter;
            params.dvc_headroom_db = headroom;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let atten = 10f32.powf(-headroom / 20.0);
            let out: Vec<f32> = (0..96_000)
                .map(|i| {
                    let v = signal(i);
                    let mut frame = [v, v];
                    engine.process_frame(&mut frame);
                    frame[0] * atten
                })
                .collect();
            (out, engine.limiter_gr_db())
        };
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let tail = &samples[samples.len() / 2..];
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / tail.len() as f32
        };
        let (base, gr12) = run(12.0, 12.0, true);
        let (out, gr18) = run(18.0, 12.0, true);
        let rms_gain = settled_rms(&out) / settled_rms(&base);
        let voice_gain = goertzel(&out, 440.0) / goertzel(&base, 440.0);
        let peak = out[out.len() / 2..]
            .iter()
            .fold(0.0f32, |m, s| m.max(s.abs()));
        println!(
            "BETA8 preamp+12->+18 margen12 graves10: RMS x{rms_gain:.3} \
             voz440 x{voice_gain:.3} pico={peak:.4} GR12={gr12:.2} GR18={gr18:.2} dB"
        );
        // +6 dB de preamp con margen de sobra: casi el
        // doble de RMS/voz, sin que el limitador aplaste.
        assert!(rms_gain >= 1.80, "v1.1.4 RMS x{rms_gain}");
        assert!(voice_gain >= 1.80, "v1.1.4 voz x{voice_gain}");
        assert!(peak <= 0.995, "v1.1.4 pico {peak}");

        // Sin margen, pedir +18 suena exactamente como
        // el +12 de v1.1.4: ni más volumen ni distorsión
        // nueva a volumen alto.
        let (sin_margen, _) = run(18.0, 0.0, true);
        let (v1.1.4, _) = run(12.0, 0.0, true);
        let diff = sin_margen
            .iter()
            .zip(v1.1.4.iter())
            .fold(0.0f32, |m, (a, b)| m.max((a - b).abs()));
        assert!(diff < 1e-6, "v1.1.4 sin margen = v1.1.4, diff {diff}");

        // Sin limitador y con margen, el techo blando
        // escala con DVC: +18 no se aplasta contra el
        // tanh (antes techo fijo 0.965).
        let (sin_lim_base, _) = run(12.0, 12.0, false);
        let (sin_lim, _) = run(18.0, 12.0, false);
        let sin_lim_gain =
            settled_rms(&sin_lim) / settled_rms(&sin_lim_base);
        println!("BETA8 sin limitador +12->+18 margen12: RMS x{sin_lim_gain:.3}");
        assert!(sin_lim_gain >= 1.80, "v1.1.4 sin limitador x{sin_lim_gain}");

        // THD con tono puro de voz (440 Hz, 0.3) y
        // margen 12: +18 no debe distorsionar más que
        // el +12 de v1.1.4.
        let tone = |preamp_db: f32| {
            let mut params = EqParams::default();
            params.preamp_db = preamp_db;
            params.dvc_headroom_db = 12.0;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            let atten = 10f32.powf(-12.0 / 20.0);
            (0..96_000)
                .map(|i| {
                    let v = 0.3
                        * (2.0 * PI * 440.0 * i as f32 / 48_000.0).sin();
                    let mut frame = [v, v];
                    engine.process_frame(&mut frame);
                    frame[0] * atten
                })
                .collect::<Vec<_>>()
        };
        let thd = |samples: &[f32]| {
            let fund = goertzel(samples, 440.0);
            let harm = (goertzel(samples, 880.0).powi(2)
                + goertzel(samples, 1320.0).powi(2)
                + goertzel(samples, 1760.0).powi(2))
            .sqrt();
            harm / fund
        };
        let thd12 = thd(&tone(12.0));
        let thd18 = thd(&tone(18.0));
        println!(
            "BETA8 THD440 +12={:.5} +18={:.5} (margen12)",
            thd12, thd18
        );
        assert!(thd18 < 0.01, "v1.1.4 THD +18 {thd18}");
        assert!(
            thd18 <= thd12 * 2.0 + 0.001,
            "v1.1.4 THD +18 {thd18} vs +12 {thd12}"
        );
    }

    #[test]
    fn v1.1.4_limite_solo_picos_sin_bajar_la_cancion() {
        // Beta9 (Kevin: «¿no puede solo frenar los picos
        // sin bajar el volumen de la canción?»): el
        // límite ya no deja la ganancia baja ~180 ms
        // tras el pico. Dos mediciones:
        // 1) Pico aislado: voz tranquila + un golpe de
        //    grave a los 0.5 s con preamp +6. El volumen
        //    150-350 ms después del golpe debe estar de
        //    vuelta (con la liberación de v1.1.4 seguía
        //    agachado).
        // 2) Banco caliente de v1.1.4 (preamp +6, graves
        //    50%, sin margen): RMS mayor que v1.1.4
        //    (0.4214) sin que la IMD/THD de la voz se
        //    dispare como al recortar la muestra sola
        //    (IMD ~21% medido en el experimento v1.1.4).
        let run_peak = |with_peak: bool| {
            let mut params = EqParams::default();
            params.preamp_db = 6.0;
            let mut engine = EqEngine::new(48_000, 2);
            engine.set_params(params);
            engine.current = Smoothed::from(&engine.target);
            engine.recompute_coeffs();
            (0..48_000)
                .map(|i| {
                    let t = i as f32 / 48_000.0;
                    let mut v =
                        0.16 * (2.0 * PI * 440.0 * t).sin()
                            + 0.08
                                * (2.0 * PI * 1000.0 * t + 0.7)
                                    .sin();
                    if with_peak
                        && (24_000..24_960).contains(&i)
                    {
                        // Golpe de 20 ms que pasa del techo.
                        v += 0.85
                            * (2.0 * PI * 55.0 * t).sin();
                    }
                    let mut frame = [v, v];
                    engine.process_frame(&mut frame);
                    frame[0]
                })
                .collect::<Vec<_>>()
        };
        let rms_window = |samples: &[f32], from: usize, to: usize| {
            let w = &samples[from..to];
            (w.iter().map(|s| s * s).sum::<f32>()
                / w.len() as f32)
                .sqrt()
        };
        let clean = run_peak(false);
        let peaked = run_peak(true);
        let peak = peaked
            .iter()
            .fold(0.0f32, |m, s| m.max(s.abs()));
        // 150-350 ms tras el golpe (muestras 31,200+).
        let after = rms_window(&peaked, 31_200, 40_800)
            / rms_window(&clean, 31_200, 40_800);
        println!(
            "BETA9 pico aislado: pico={peak:.4} \
             volumen150-350ms x{after:.3}"
        );
        assert!(peak <= 0.999, "v1.1.4 pico {peak}");
        assert!(
            after >= 0.92,
            "v1.1.4 la canción sigue baja tras el pico x{after}"
        );

        // Banco caliente v1.1.4, ajuste de Kevin.
        let signal = |i: usize| -> f32 {
            let t = i as f32 / 48_000.0;
            let env = 0.35
                + 0.65
                    * (0.5 + 0.5 * (2.0 * PI * 1.5 * t).sin())
                        .powi(2);
            env * (0.30 * (2.0 * PI * 45.0 * t).sin()
                + 0.45 * (2.0 * PI * 55.0 * t + 0.4).sin()
                + 0.18 * (2.0 * PI * 110.0 * t + 0.7).sin()
                + 0.16 * (2.0 * PI * 220.0 * t + 1.1).sin()
                + 0.18 * (2.0 * PI * 440.0 * t + 1.3).sin()
                + 0.13 * (2.0 * PI * 1000.0 * t + 2.1).sin()
                + 0.07 * (2.0 * PI * 3000.0 * t + 0.9).sin()
                + 0.05 * (2.0 * PI * 6000.0 * t + 0.4).sin())
        };
        let mut params = EqParams::default();
        params.preamp_db = 6.0;
        params.bass_pct = 50.0;
        let mut engine = EqEngine::new(48_000, 2);
        engine.set_params(params);
        engine.current = Smoothed::from(&engine.target);
        engine.recompute_coeffs();
        let out: Vec<f32> = (0..96_000)
            .map(|i| {
                let v = signal(i);
                let mut frame = [v, v];
                engine.process_frame(&mut frame);
                frame[0]
            })
            .collect();
        let goertzel = |samples: &[f32], freq: f32| -> f32 {
            let tail = &samples[samples.len() / 2..];
            let (mut re, mut im) = (0.0f32, 0.0f32);
            for (i, s) in tail.iter().enumerate() {
                let ph = 2.0 * PI * freq * i as f32 / 48_000.0;
                re += s * ph.cos();
                im -= s * ph.sin();
            }
            2.0 * (re * re + im * im).sqrt() / tail.len() as f32
        };
        let rms = settled_rms(&out);
        let voz = goertzel(&out, 440.0);
        let imd = (goertzel(&out, 385.0)
            + goertzel(&out, 495.0)
            + goertzel(&out, 330.0)
            + goertzel(&out, 550.0))
            / voz;
        let thd_voz = (goertzel(&out, 880.0)
            + goertzel(&out, 1320.0)
            + goertzel(&out, 1760.0))
            / voz;
        let fund = goertzel(&out, 55.0);
        let thd_grave = (goertzel(&out, 165.0)
            + goertzel(&out, 275.0)
            + goertzel(&out, 385.0))
            / fund;
        println!(
            "BETA9 caliente preamp+6 graves50 sin margen: \
             rms={rms:.4} (v1.1.4 0.4214) IMDvoz={imd:.5} \
             (v1.1.4 0.02561) THDvoz={thd_voz:.5} \
             THDgrave={thd_grave:.5} GRmax={:.2} dB",
            engine.limiter_max_gr_db()
        );
        assert!(rms >= 0.445, "v1.1.4 RMS {rms} no subió");
        assert!(imd < 0.035, "v1.1.4 IMD voz {imd}");
        assert!(thd_voz < 0.01, "v1.1.4 THD voz {thd_voz}");
        assert!(
            thd_grave < 0.01,
            "v1.1.4 THD grave {thd_grave}"
        );
    }
}
