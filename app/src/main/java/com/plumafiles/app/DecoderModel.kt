package com.plumafiles.app

/**
 * Reglas puras del decodificador propio FLAC+MP3 en
 * Rust (v1.1.4, revisadas en v1.1.4 para todos los
 * formatos), probables en JVM sin Media3: qué formatos
 * reclama el renderer propio, qué queda para Android,
 * cuánto silencio pone si una trama viene corrupta y
 * cuándo se rinde para caer al decodificador de
 * Android sin quedarse sin sonar.
 */
object RustDecoderRules {
    const val KIND_FLAC = 1
    const val KIND_MP3 = 2

    /** Tramas malas seguidas antes de dar error de verdad
     *  a mitad de canción: una corrupta suelta pone
     *  silencio, no tumba la canción. */
    const val MAX_CONSECUTIVE_ERRORS = 100

    /** Si ninguna trama ha decodificado aún, rendirse
     *  pronto (v1.1.4): el error dispara el fallback al
     *  decodificador de Android en vez de sonar a
     *  silencios o repetir el 4001 de v1.1.4. */
    const val MAX_INITIAL_ERRORS = 8

    fun kindForMime(mime: String?): Int = when (mime) {
        "audio/flac" -> KIND_FLAC
        "audio/mpeg" -> KIND_MP3
        else -> 0
    }

    /** Tasas MP3 reales (MPEG1/2/2.5 capa III). Fuera de
     *  ahí no se reclama: Android decide. */
    private val MP3_RATES = setOf(
        8_000, 11_025, 12_000, 16_000, 22_050, 24_000,
        32_000, 44_100, 48_000
    )

    /** FLAC propio solo con datos de inicio del extractor
     *  (34 pelado, 38 con cabecera o 42+ con marcador
     *  "fLaC": Rust normaliza y valida en v1.1.4; sin
     *  datos o con tasa/canales imposibles, ese formato
     *  queda para el decodificador de Android). MP3 no
     *  necesita datos de inicio, pero sí tasa MP3 real
     *  y 1-2 canales. */
    fun canDecode(
        mime: String?,
        sampleRate: Int,
        channels: Int,
        initializationDataSize: Int
    ): Boolean {
        if (sampleRate <= 0 || channels <= 0) return false
        return when (kindForMime(mime)) {
            KIND_FLAC -> initializationDataSize >= 34 &&
                sampleRate <= 655_350 && channels <= 8
            KIND_MP3 -> sampleRate in MP3_RATES && channels <= 2
            else -> false
        }
    }

    /** Silencio de relleno para una trama corrupta:
     *  MP3 siempre 1152 cuadros (576 en MPEG2/2.5, lo
     *  decide la última trama buena si la hubo); FLAC,
     *  los de la última trama buena (o 4096). */
    fun silenceFrames(kind: Int, lastFrames: Int): Int = when {
        lastFrames > 0 -> lastFrames
        kind == KIND_MP3 -> 1152
        else -> 4096
    }

    /** ¿Toca rendirse y caer a Android? Al inicio, a las
     *  pocas tramas malas; a mitad, solo si el archivo
     *  se volvió ilegible de verdad. */
    fun shouldGiveUp(
        consecutiveErrors: Int,
        hadSuccessfulFrame: Boolean
    ): Boolean = if (hadSuccessfulFrame) {
        consecutiveErrors > MAX_CONSECUTIVE_ERRORS
    } else {
        consecutiveErrors > MAX_INITIAL_ERRORS
    }

    /** ¿El error vino del renderer Rust? Media3 lo pone
     *  en el mensaje ("PlumaRustAudioRenderer error…",
     *  diagnóstico v1.1.4 de Kevin). Solo entonces el
     *  fallback sin Rust tiene sentido. */
    fun isRustRendererError(message: String?): Boolean =
        message != null && (
            message.contains("PlumaRustAudioRenderer") ||
                message.contains("PlumaRustDecoder")
            )
}

/**
 * Mapa de formatos de música (v1.1.4, revisión pedida
 * por Kevin): quién decodifica cada códec y con qué
 * tasas. Todo entra al mismo sink float + EQ salvo el
 * paso directo comprimido (AC3/DTS por HDMI), que va
 * tal cual como en cualquier reproductor.
 */
object AudioFormatRules {
    enum class Route { RUST, ANDROID, DEVICE_DEPENDENT }

    fun routeForMime(mime: String?): Route = when (mime) {
        // Propios en Rust (v1.1.4/6), float 32.
        "audio/flac", "audio/mpeg" -> Route.RUST
        // Android MediaCodec + sink float + EQ: AAC
        // (ADTS/M4A/MP4, LC y HE-AAC), Vorbis, Opus
        // (salida 48 kHz), WAV/PCM crudo, AMR-NB/WB,
        // ALAC según el teléfono no: va en la siguiente.
        "audio/mp4a-latm", "audio/aac", "audio/vorbis",
        "audio/opus", "audio/raw", "audio/amr",
        "audio/amr-wb", "audio/3gpp" -> Route.ANDROID
        // Depende del teléfono (no todo Android trae
        // decodificador): ALAC, WMA, AC3/EAC3/DTS.
        "audio/alac", "audio/x-ms-wma", "audio/ac3",
        "audio/eac3", "audio/vnd.dts", "audio/vnd.dts.hd" ->
            Route.DEVICE_DEPENDENT
        else -> Route.DEVICE_DEPENDENT
    }

    /** Extensiones que la biblioteca trata como música.
     *  Beta6 suma oga (Ogg audio) y amr, que Media3 y
     *  Android sí reproducen; wma queda, pero suena
     *  solo si el teléfono trae decodificador. */
    val MUSIC_EXTS = setOf(
        "mp3", "flac", "wav", "ogg", "oga", "m4a", "aac",
        "opus", "amr", "wma"
    )
}
