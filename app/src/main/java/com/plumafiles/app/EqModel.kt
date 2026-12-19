package com.plumafiles.app

import android.content.SharedPreferences
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Modelo del ecualizador (v0.3.26): ajustes, preajustes,
 * guardado y curva de respuesta. Sin Android de pantalla ni
 * Media3, para poder probarlo en JVM como el resto de piezas
 * puras. El motor que procesa el audio vive en Rust
 * (`eq.rs`); aquí solo van los números que Kevin mueve.
 *
 * Graves/agudos solo refuerzo 0..100 con 0 neutro (como
 * Poweramp, v0.3.27), balance -100..100 y ancho estéreo
 * 0..200 con 100 normal, igual que espera el motor Rust.
 */
data class EqSettings(
    val enabled: Boolean = true,
    val preset: String = "Plano",
    val preampDb: Float = 0f,
    val bandsDb: List<Float> = List(10) { 0f },
    val bassPct: Float = 0f,
    val treblePct: Float = 0f,
    val limiter: Boolean = true,
    val balance: Float = 0f,
    val widthPct: Float = 100f
) {
    /** Recorta a rangos seguros; lo que salga de un respaldo
     *  viejo o editado a mano jamás llega crudo al motor. */
    fun sanitized(): EqSettings {
        fun clean(v: Float, lo: Float, hi: Float, fallback: Float) =
            if (v.isFinite()) v.coerceIn(lo, hi) else fallback
        val bands = (0 until 10).map {
            clean(bandsDb.getOrNull(it) ?: 0f, -15f, 15f, 0f)
        }
        return copy(
            preset = preset.take(40).ifBlank { "Personalizado" },
            // Beta8: preamp 0..+18 dB, solo hacia arriba
            // (Kevin: «preamp sin menos, solo que suba»;
            // un preamp negativo guardado de antes sube
            // a 0). El extra sobre +12 solo se aplica
            // según el margen DVC real
            // (DvcRules.effectivePreampDb en Kotlin y el
            // mismo recorte en Rust): a volumen alto sin
            // margen queda en +12 como v1.1.4, sin
            // distorsión nueva; con margen, sube más.
            preampDb = clean(preampDb, 0f, 18f, 0f),
            bandsDb = bands,
            bassPct = clean(bassPct, 0f, 100f, 0f),
            treblePct = clean(treblePct, 0f, 100f, 0f),
            balance = clean(balance, -100f, 100f, 0f),
            widthPct = clean(widthPct, 0f, 200f, 100f)
        )
    }

    /** Una sola cadena para preferencias y respaldo. */
    fun serialize(): String {
        val s = sanitized()
        return listOf(
            "2",
            if (s.enabled) "1" else "0",
            s.preset.replace(';', ','),
            s.preampDb.toString(),
            s.bandsDb.joinToString(","),
            s.bassPct.toString(),
            s.treblePct.toString(),
            if (s.limiter) "1" else "0",
            s.balance.toString(),
            s.widthPct.toString()
        ).joinToString(";")
    }

    companion object {
        fun parse(text: String?): EqSettings? {
            if (text.isNullOrBlank() || text.length > 500) return null
            val raw = text.split(';')
            // Formato 2 (v0.3.27): graves/agudos 0 neutro.
            // Formato viejo (v0.3.26): 50 neutro, se migra
            // 50→0, 75→50, 100→100 y el recorte bajo 50 se
            // queda en 0, como la perilla de solo refuerzo.
            val isV2 = raw.firstOrNull() == "2"
            val parts = if (isV2) raw.drop(1) else raw
            if (parts.size != 9) return null
            val bands = parts[3].split(',').map { it.toFloatOrNull() }
            if (bands.size != 10 || bands.any { it == null }) return null
            fun num(i: Int): Float? = parts[i].toFloatOrNull()
            fun tone(v: Float): Float =
                if (isV2) v else ((v - 50f) * 2f).coerceAtLeast(0f)
            // Migración v0.3.36: los preajustes viejos
            // guardaban preamp -2/-3 dB de compensación y
            // la música sonaba más baja con EQ encendido.
            // Si el ajuste guardado es un preajuste conocido
            // con su preamp viejo exacto, sube a 0 solo.
            // Personalizado no se toca: ese preamp lo puso
            // Kevin a mano.
            val oldPresetPreamp = mapOf(
                "Rock" to -2f, "Pop" to -2f, "Jazz" to -2f,
                "Clásica" to -2f, "Electrónica" to -3f,
                "Hip hop" to -3f, "Graves+" to -3f,
                "Agudos+" to -2f, "Vocal" to -2f,
                "Acústica" to -2f
            )
            val savedPreamp = num(2) ?: return null
            val migratedPreamp =
                if (oldPresetPreamp[parts[1]] == savedPreamp) 0f
                else savedPreamp
            return EqSettings(
                enabled = parts[0] == "1",
                preset = parts[1],
                preampDb = migratedPreamp,
                bandsDb = bands.filterNotNull(),
                bassPct = tone(num(4) ?: return null),
                treblePct = tone(num(5) ?: return null),
                limiter = parts[6] == "1",
                balance = num(7) ?: return null,
                widthPct = num(8) ?: return null
            ).sanitized()
        }
    }
}

/** Frecuencias de las 10 bandas, espejo del motor Rust. */
val EQ_BAND_FREQS = listOf(
    31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f
)

val EQ_BAND_LABELS = listOf(
    "31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K"
)

/**
 * Preajustes pensados para sacarle jugo sin saturar: el
 * limitador protege picos, pero ningún preajuste baja el
 * preamp como compensación automática (v0.3.36: Kevin oía
 * todo más bajo con el EQ encendido que apagado; los
 * preajustes traían preamp -2/-3 dB y esa era la pérdida).
 * Preamp en 0 en todos: reforzar refuerza, sin bajar el
 * volumen general. Sin normalizador. v0.3.38: refuerzos
 * más suaves que antes (las bandas anchas se apilan y
 * Graves+ subía el RMS +11 dB; el limitador tenía que
 * aplastar la dinámica, Kevin lo oía todo plano).
 */
val EQ_PRESETS: List<EqSettings> = listOf(
    EqSettings(preset = "Plano"),
    EqSettings(
        preset = "Rock",
        bandsDb = listOf(3.5f, 3f, 2f, 1f, -1f, -1.5f, 0.5f, 2f, 2.5f, 3f),
        bassPct = 10f, treblePct = 8f
    ),
    EqSettings(
        preset = "Pop",
        bandsDb = listOf(-1f, 1.5f, 2.5f, 2.5f, 1.5f, 0f, -1f, -1f, 1.5f, 2f),
        bassPct = 5f, treblePct = 5f
    ),
    EqSettings(
        preset = "Jazz",
        bandsDb = listOf(3f, 2f, 1.5f, 1.5f, -1f, -1f, 0f, 1f, 2f, 2.5f),
        bassPct = 8f, treblePct = 3f
    ),
    EqSettings(
        preset = "Clásica",
        bandsDb = listOf(3f, 2f, 1.5f, 1f, -1f, -1f, 0f, 1.5f, 2.5f, 3f),
        bassPct = 5f, treblePct = 8f
    ),
    EqSettings(
        preset = "Electrónica",
        bandsDb = listOf(3.5f, 3f, 1.5f, 0f, -1.5f, 0.5f, 1.5f, 2f, 3f, 3.5f),
        bassPct = 14f, treblePct = 10f, widthPct = 115f
    ),
    EqSettings(
        preset = "Hip hop",
        bandsDb = listOf(4f, 3.5f, 2f, 1.5f, 0f, -1f, 0f, 0.5f, 2f, 2.5f),
        bassPct = 20f, treblePct = 3f
    ),
    EqSettings(
        preset = "Graves+",
        bandsDb = listOf(4f, 3.5f, 2.5f, 1.5f, 0.5f, 0f, 0f, 0f, 0f, 0f),
        bassPct = 20f, treblePct = 0f
    ),
    EqSettings(
        preset = "Agudos+",
        bandsDb = listOf(0f, 0f, 0f, 0f, 0f, 0.5f, 1.5f, 2.5f, 4f, 4.5f),
        bassPct = 0f, treblePct = 28f
    ),
    EqSettings(
        preset = "Vocal",
        bandsDb = listOf(-2f, -1.5f, 0f, 2f, 3.5f, 3.5f, 2.5f, 1.5f, 0f, -1f),
        bassPct = 0f, treblePct = 5f
    ),
    EqSettings(
        preset = "Acústica",
        bandsDb = listOf(2.5f, 2f, 1.5f, 1f, 1.5f, 1.5f, 2f, 2f, 1.5f, 1f),
        bassPct = 5f, treblePct = 5f, widthPct = 110f
    )
)

/** Guardado del ecualizador en las preferencias de la app. */
object EqSettingsStore {
    private const val KEY = "eq_settings"
    private const val KEY_CUSTOM = "eq_custom"

    fun load(prefs: SharedPreferences): EqSettings =
        migrateOldPreset(
            EqSettings.parse(prefs.getString(KEY, null)) ?: EqSettings()
        )

    /**
     * v0.3.38: los preajustes viejos apilaban refuerzos y
     * el limitador aplanaba la dinámica. Si el ajuste
     * guardado es exactamente un preajuste viejo, se
     * cambia solo por su versión nueva conservando
     * encendido, limitador y balance. Personalizado y
     * cualquier ajuste tocado a mano no se tocan.
     */
    fun migrateOldPreset(settings: EqSettings): EqSettings {
        val old = OLD_PRESET_VALUES[settings.preset] ?: return settings
        if (settings.bandsDb != old.first ||
            settings.bassPct != old.second ||
            settings.treblePct != old.third
        ) return settings
        val fresh = EQ_PRESETS.firstOrNull { it.preset == settings.preset }
            ?: return settings
        return fresh.copy(
            enabled = settings.enabled,
            limiter = settings.limiter,
            balance = settings.balance
        )
    }

    private val OLD_PRESET_VALUES: Map<String, Triple<List<Float>, Float, Float>> =
        mapOf(
            "Rock" to Triple(listOf(5f, 4f, 3f, 2f, -1f, -2f, 1f, 3f, 4f, 5f), 16f, 12f),
            "Pop" to Triple(listOf(-1f, 2f, 4f, 4f, 2f, 0f, -1f, -1f, 2f, 3f), 8f, 8f),
            "Jazz" to Triple(listOf(4f, 3f, 2f, 2f, -1f, -1f, 0f, 1f, 3f, 4f), 12f, 4f),
            "Clásica" to Triple(listOf(4f, 3f, 2f, 1f, -1f, -1f, 0f, 2f, 4f, 5f), 8f, 12f),
            "Electrónica" to Triple(listOf(6f, 5f, 2f, 0f, -2f, 1f, 2f, 3f, 5f, 6f), 28f, 16f),
            "Hip hop" to Triple(listOf(7f, 6f, 4f, 2f, 0f, -1f, 0f, 1f, 3f, 4f), 36f, 4f),
            "Graves+" to Triple(listOf(8f, 7f, 5f, 3f, 1f, 0f, 0f, 0f, 0f, 0f), 50f, 0f),
            "Agudos+" to Triple(listOf(0f, 0f, 0f, 0f, 0f, 1f, 2f, 4f, 6f, 7f), 0f, 44f),
            "Vocal" to Triple(listOf(-3f, -2f, 0f, 3f, 5f, 5f, 4f, 2f, 0f, -1f), 0f, 8f),
            "Acústica" to Triple(listOf(4f, 3f, 2f, 1f, 2f, 2f, 3f, 3f, 2f, 1f), 8f, 8f)
        )

    fun loadCustom(prefs: SharedPreferences): EqSettings? =
        EqSettings.parse(prefs.getString(KEY_CUSTOM, null))

    fun save(prefs: SharedPreferences, settings: EqSettings) {
        prefs.edit().putString(KEY, settings.serialize()).apply()
    }

    fun saveCustom(prefs: SharedPreferences, settings: EqSettings) {
        prefs.edit().putString(
            KEY_CUSTOM,
            settings.copy(preset = "Personalizado").serialize()
        ).apply()
    }
}

/**
 * Curva de respuesta en dB para dibujarla en vivo: misma
 * matemática RBJ que el motor Rust (bandas peaking, extremos
 * y tono como shelf), evaluada a 48 kHz. Así la curva que ve
 * Kevin es la que suena, no un dibujo aproximado.
 */
object EqCurve {
    private const val SAMPLE_RATE = 48_000f

    fun responseDb(settings: EqSettings, freq: Float): Float {
        val s = settings.sanitized()
        var total = s.preampDb
        val bx = s.bassPct / 100f
        val bassDb = when {
            bx <= 0.2f -> 12f * bx + 7.2f * bx * (1f - bx)
            bx <= 0.5f -> 3.552f + (bx - 0.2f) * (9f - 3.552f) / 0.3f
            else -> 9f + (bx - 0.5f) * (12.8f - 9f) / 0.5f
        }
        total += shelfDb(
            freq, 90f, bassDb,
            low = true, slope = 0.8f
        )
        for (i in 0 until 10) {
            val gain = s.bandsDb[i]
            total += when (i) {
                0 -> shelfDb(freq, EQ_BAND_FREQS[i] * 1.5f, gain, low = true)
                9 -> shelfDb(freq, EQ_BAND_FREQS[i] / 1.5f, gain, low = false)
                else -> peakingDb(freq, EQ_BAND_FREQS[i], 0.85f, gain)
            }
        }
        val tx = s.treblePct / 100f
        total += shelfDb(
            freq, 8000f, 12f * tx + 2.4f * tx * (1f - tx),
            low = false, slope = 0.8f
        )
        return total
    }

    private fun magnitudeDb(
        freq: Float, b0: Float, b1: Float, b2: Float,
        a1: Float, a2: Float
    ): Float {
        val w = 2.0 * PI * freq / SAMPLE_RATE
        val cosW = cos(w)
        val cos2W = cos(2.0 * w)
        // Double de verdad: en Float la cancelación a
        // frecuencias bajas daba 0 dB con graves medios.
        val (db0, db1, db2, da1, da2) = listOf(
            b0.toDouble(), b1.toDouble(), b2.toDouble(),
            a1.toDouble(), a2.toDouble()
        )
        val num = db0 * db0 + db1 * db1 + db2 * db2 +
            2.0 * (db0 * db1 + db1 * db2) * cosW +
            2.0 * db0 * db2 * cos2W
        val den = 1.0 + da1 * da1 + da2 * da2 +
            2.0 * (da1 + da1 * da2) * cosW + 2.0 * da2 * cos2W
        if (num <= 0.0 || den <= 0.0) return 0f
        return (10.0 * log10(num / den)).toFloat()
    }

    private fun peakingDb(
        freq: Float, center: Float, q: Float, gainDb: Float
    ): Float {
        if (kotlin.math.abs(gainDb) < 0.01f) return 0f
        val a = 10f.pow(gainDb / 40f)
        val w = 2f * PI.toFloat() * center / SAMPLE_RATE
        val alpha = sin(w) / (2f * q)
        val cosW = cos(w)
        val a0 = 1f + alpha / a
        return magnitudeDb(
            freq,
            (1f + alpha * a) / a0, (-2f * cosW) / a0,
            (1f - alpha * a) / a0, (-2f * cosW) / a0,
            (1f - alpha / a) / a0
        )
    }

    private fun shelfDb(
        freq: Float, corner: Float, gainDb: Float, low: Boolean,
        slope: Float = 0.9f
    ): Float {
        if (kotlin.math.abs(gainDb) < 0.01f) return 0f
        val a = 10f.pow(gainDb / 40f)
        val w = 2f * PI.toFloat() * corner / SAMPLE_RATE
        val cosW = cos(w)
        val alpha = sin(w) / 2f *
            sqrt((a + 1f / a) * (1f / slope - 1f) + 2f)
        val twoSqrtAAlpha = 2f * sqrt(a) * alpha
        return if (low) {
            val a0 = (a + 1f) + (a - 1f) * cosW + twoSqrtAAlpha
            magnitudeDb(
                freq,
                a * ((a + 1f) - (a - 1f) * cosW + twoSqrtAAlpha) / a0,
                2f * a * ((a - 1f) - (a + 1f) * cosW) / a0,
                a * ((a + 1f) - (a - 1f) * cosW - twoSqrtAAlpha) / a0,
                -2f * ((a - 1f) + (a + 1f) * cosW) / a0,
                ((a + 1f) + (a - 1f) * cosW - twoSqrtAAlpha) / a0
            )
        } else {
            val a0 = (a + 1f) - (a - 1f) * cosW + twoSqrtAAlpha
            magnitudeDb(
                freq,
                a * ((a + 1f) + (a - 1f) * cosW + twoSqrtAAlpha) / a0,
                -2f * a * ((a - 1f) + (a + 1f) * cosW) / a0,
                a * ((a + 1f) + (a - 1f) * cosW - twoSqrtAAlpha) / a0,
                2f * ((a - 1f) - (a + 1f) * cosW) / a0,
                ((a + 1f) - (a - 1f) * cosW - twoSqrtAAlpha) / a0
            )
        }
    }
}

/**
 * Crossfade entre canciones (v0.3.28), tipo Poweramp:
 * duración en segundos, 0 = apagado, 1..10 encendido,
 * 3 por defecto. Lógica pura para probarla en JVM; el
 * empalme con dos reproductores vive en MusicEngine.
 */
object CrossfadeRules {
    const val DEFAULT_SECONDS = 3
    fun sanitize(seconds: Int): Int = seconds.coerceIn(0, 10)

    /** ¿Toca empezar el empalme? Solo sonando, con siguiente
     *  en la cola y quedando la duración del crossfade. */
    fun shouldStart(
        remainingMs: Long,
        durationMs: Long,
        fadeSeconds: Int,
        hasNext: Boolean,
        playing: Boolean
    ): Boolean {
        if (!playing || !hasNext || fadeSeconds <= 0) return false
        if (durationMs <= 0 || remainingMs < 0) return false
        // Canciones muy cortas: sin empalme, que no se coma
        // media canción.
        if (durationMs < fadeSeconds * 2000L) return false
        return remainingMs <= fadeSeconds * 1000L + 250L
    }

    /** ¿Toca preparar el de reserva en silencio? Unos
     *  segundos antes del empalme (v0.3.31), para que la
     *  siguiente ya esté cargada cuando entre y no se
     *  pare la música esperando el buffer. */
    fun shouldPrepare(
        remainingMs: Long,
        durationMs: Long,
        fadeSeconds: Int,
        hasNext: Boolean,
        playing: Boolean
    ): Boolean {
        if (!playing || !hasNext || fadeSeconds <= 0) return false
        if (durationMs <= 0 || remainingMs < 0) return false
        if (durationMs < fadeSeconds * 2000L) return false
        return remainingMs <= fadeSeconds * 1000L + 8000L
    }

    /** El de reserva usa el procesador EQ contrario al
     *  del que suena (v0.3.31): nunca el mismo procesador
     *  en dos reproductores a la vez. */
    fun standbyUsesCrossfadeProcessor(
        currentUsesCrossfadeProcessor: Boolean
    ): Boolean = !currentUsesCrossfadeProcessor

    /** Volúmenes de potencia constante: la que sale baja
     *  con coseno y la que entra sube con seno, para que
     *  en el centro no se oiga ni hueco ni bulto. */
    fun volumes(progress: Float): Pair<Float, Float> {
        val p = progress.coerceIn(0f, 1f)
        val angle = p * (PI / 2.0)
        return cos(angle).toFloat() to sin(angle).toFloat()
    }

    fun label(seconds: Int): String =
        if (sanitize(seconds) == 0) L.t("Apagado") else "${sanitize(seconds)} s"
}

object CrossfadeStore {
    private const val KEY = "crossfade_seconds"
    fun load(prefs: SharedPreferences): Int =
        CrossfadeRules.sanitize(
            prefs.getInt(KEY, CrossfadeRules.DEFAULT_SECONDS)
        )
    fun save(prefs: SharedPreferences, seconds: Int) {
        prefs.edit()
            .putInt(KEY, CrossfadeRules.sanitize(seconds)).apply()
    }
}


/**
 * Red de seguridad de reproducción (v0.3.29): el crossfade
 * jamás puede impedir que suene la canción pedida. Si la
 * ruta de dos reproductores falla al abrir o al empalmar,
 * se reintenta una sola vez con un reproductor y sin
 * empalme; solo si ese reintento también falla se avisa.
 * Lógica pura para probarla en JVM.
 */
object PlaybackRecoveryRules {
    /** ¿Toca reintentar con un solo reproductor? Solo una
     *  vez y solo si la ruta que falló era la de crossfade
     *  (segundo reproductor creado o empalme en curso). */
    fun shouldRetrySingle(
        alreadyRetried: Boolean,
        crossfadeRouteUsed: Boolean
    ): Boolean = !alreadyRetried && crossfadeRouteUsed

    /** ¿El orden aleatorio cabe en lo ya cargado?
     *  ExoPlayer exige longitud == items cargados y lanza
     *  IllegalArgumentException si no (causa raíz
     *  v0.3.28/v0.3.29, diagnóstico real de Kevin: cola de
     *  247 con 0 items cargados al abrir). Solo se fija el
     *  orden cuando cabe; si la cola cambió de tamaño, el
     *  orden viejo no se reutiliza. */
    fun shuffleOrderFits(
        orderLength: Int,
        loadedItems: Int
    ): Boolean = orderLength > 0 && orderLength == loadedItems

    /** Causa en español sencillo según el código de
     *  PlaybackException de Media3. El código va en el
     *  diagnóstico y en el aviso, sin rutas personales. */
    fun causeForCode(errorCode: Int): String = when (errorCode) {
        2000, 2001, 2002, 2003, 2004, 2005, 2006, 2007 ->
            L.t("no se pudo leer el archivo (código {0})", errorCode)
        3001, 3002, 3003, 3004 ->
            L.t("el teléfono no pudo decodificar este audio ") +
                L.t("(código {0})", errorCode)
        4001, 4002, 4003, 4004, 4005 ->
            L.t("el formato del archivo no se pudo interpretar ") +
                L.t("(código {0})", errorCode)
        5001, 5002, 5003, 5004 ->
            L.t("falló la salida de audio del teléfono ") +
                L.t("(código {0})", errorCode)
        else -> L.t("error de reproducción (código {0})", errorCode)
    }
}
