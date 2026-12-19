package com.plumafiles.app

/**
 * Letra y datos de canción sin internet (v0.3.12).
 *
 * Fuentes de letra, en orden: archivo `.lrc` junto a la
 * canción con el mismo nombre, letra incrustada sincronizada
 * (SYLT en MP3) y letra incrustada plana (Vorbis `LYRICS` en
 * FLAC/OGG, USLT en MP3), que puede traer tiempos estilo LRC
 * dentro del texto. Todo se parsea aquí, ligero y con
 * pruebas en JVM; nada se inventa: si no hay letra, se avisa.
 *
 * v0.3.13: letra mejorada (enhanced LRC) con marcas por
 * palabra/sílaba `<mm:ss.mmm>` dentro de la línea y prefijos
 * de voz `v1:`/`v2:`, como la que traen los FLAC de Kevin.
 * Las marcas no se muestran: el texto queda limpio, la
 * línea toma el primer tiempo y cada palabra/sílaba guarda
 * su tiempo y su tramo para resaltarla al ritmo.
 *
 * v0.3.19: las etiquetas de metadatos LRC (`[ti:]`, `[ar:]`,
 * `[by:]`…) ya no se cuelan como letra en ninguna fuente
 * (antes salían en la letra plana incrustada), `[offset:]`
 * se aplica al tiempo, y las líneas de romanización
 * `[x-romanized-words:ms:texto]` no se muestran crudas ni
 * duplican la línea limpia equivalente; si solo viene la
 * romanizada, se muestra su texto limpio con su tiempo.
 *
 * v0.3.28: auditoría general de marcas («limpia todas las
 * marcas», Kevin). Ninguna marca técnica se muestra:
 * tiempos pegados, prefijos de voz/fondo (`[bg: Ooh]`,
 * `background:`, `coro:`), cualquier prefijo técnico entre
 * corchetes con dos puntos y etiquetas HTML/XML. Queda el
 * texto cantado y las secciones legibles sin dos puntos
 * (`[Coro]`, `[Intro]`); si hay duda, fuera la marca.
 *
 * v0.3.31: líneas codificadas en Base64 (traducción
 * alternada con la línea cantada, captura de Kevin en
 * «EoO») nunca se muestran como cadena codificada: si hay
 * letra limpia, la codificada se descarta; si toda la
 * letra viene codificada, se muestra ya decodificada.
 */

/** Una palabra/sílaba con tiempo; [start]/[end] en el texto. */
data class LyricWord(val timeMs: Long, val start: Int, val end: Int)

/** Una línea de letra; [timeMs] null si no trae tiempo. */
data class LyricLine(
    val timeMs: Long?,
    val text: String,
    val words: List<LyricWord> = emptyList()
)

/** Letra parseada: [synced] si las líneas traen tiempos. */
data class ParsedLyrics(
    val lines: List<LyricLine>,
    val synced: Boolean
) {
    val isEmpty: Boolean get() = lines.isEmpty()
}

/** Ruta del `.lrc` hermano: misma carpeta y nombre base. */
fun lrcPathFor(songPath: String): String {
    val dot = songPath.lastIndexOf('.')
    val slash = songPath.lastIndexOf('/')
    return if (dot > slash) songPath.substring(0, dot) + ".lrc"
    else "$songPath.lrc"
}

private val LRC_TIME = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
private val WORD_TIME = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
private val VOICE_PREFIX = Regex(
    """(?i)^(?:v\d+|bg|background|backing(?:\s+vocals?)?|""" +
        """coro|chorus|voz|vocals?)\s*:\s*"""
)
/** Prefijo técnico entre corchetes: `[bg: Ooh]` -> `Ooh`. */
private val BRACKET_TECH_PREFIX = Regex(
    """(?i)\[[a-z][a-z0-9_-]{0,30}\s*:\s*([^\]]*)]"""
)
/** Marca de fondo sola, sin texto: `[bg]`, `[background]`. */
private val BRACKET_BG_ONLY = Regex(
    """(?i)\[(?:bg|background|backing(?:\s+vocals?)?)]\s*"""
)
/** Etiqueta HTML/XML; las marcas de tiempo `<00:12.3>`
 *  empiezan con dígito y no caen aquí. */
private val HTML_TAG = Regex("""</?[a-zA-Z][^>]*>""")

/**
 * Limpieza general de marcas técnicas (v0.3.28): tiempos
 * entre corchetes pegados al texto, prefijos técnicos
 * `[clave: texto]` (queda el texto), fondos solos y
 * etiquetas HTML/XML con sus entidades comunes. Las
 * secciones legibles sin dos puntos (`[Coro]`) se quedan.
 */
private fun stripTechnicalMarks(line: String): String {
    var rest = line
    // Romanización con tiempo que haya llegado hasta aquí:
    // fuera la clave y el tiempo, queda el texto.
    rest = rest.replace(LRC_X_LINE) { it.groupValues[2] }
    rest = rest.replace(LRC_TIME, " ")
    rest = rest.replace(BRACKET_BG_ONLY, "")
    rest = rest.replace(BRACKET_TECH_PREFIX) { it.groupValues[1] }
    rest = rest.replace(HTML_TAG, " ")
    rest = rest
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
    return rest
}
private val LRC_OFFSET = Regex(
    """(?i)\[offset:\s*([+-]?\d+)\s*(?:ms)?\s*]"""
)
/**
 * Etiqueta de metadatos LRC al inicio de la línea:
 * `[ti:…]`, `[ar:…]`, `[by:…]` y demás claves conocidas
 * del formato. Solo claves conocidas: un corchete legítimo
 * de la letra (`[Coro]`, `[x2]`, `[Puente]`) no se toca.
 */
private val LRC_METADATA = Regex(
    """(?i)^\[(?:ti|ar|al|by|offset|length|re|ve|au|lr|id|""" +
        """hash|language|lang|genre|year|track|disc|composer|""" +
        """lyricist|arranger|publisher|copyright|source|tool|""" +
        """editor|encoding|version|title|artist|album|author|""" +
        """created|modified|comment):[^\]]*]\s*"""
)
/**
 * Línea de romanización/traducción con tiempo en ms:
 * `[x-romanized-words:26153:How to believe]`. La clave
 * empieza con `x-` y lleva tiempo numérico, así que un
 * corchete legítimo de la letra no cae aquí.
 */
private val LRC_X_LINE = Regex(
    """(?i)^\[x-[a-z0-9][a-z0-9_-]*:(\d{1,9}):(.*)]\s*$"""
)

/** Quita etiquetas de metadatos LRC del inicio de la línea. */
private fun stripLrcMetadata(line: String): String {
    var rest = line.trimStart('\uFEFF', ' ', '\t')
    while (true) {
        val match = LRC_METADATA.find(rest) ?: break
        rest = rest.substring(match.range.last + 1)
            .trimStart(' ', '\t')
    }
    return rest
}

/** Texto comparable para detectar líneas equivalentes. */
private fun normalizedLyric(text: String): String =
    text.lowercase()
        .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
        .trim()
        .replace(Regex("""\s+"""), " ")

/** Candidata a línea de letra durante el parseo. */
private class LyricCandidate(
    val line: LyricLine,
    val order: Int,
    val romanized: Boolean = false,
    val untimed: Boolean = false,
    val encoded: Boolean = false
)


/**
 * Decodifica una línea que es Base64 completo (v0.3.31):
 * un solo token largo sin espacios, alfabeto Base64 con
 * relleno solo al final, que decodifica a texto UTF-8
 * imprimible con palabras. Las palabras legítimas cortas
 * y los tokens que no decodifican a texto no caen aquí.
 */
private fun decodedBase64Lyric(text: String): String? {
    val token = text.trim()
    if (token.length < 20 || token.any { it.isWhitespace() }) {
        return null
    }
    if (!token.all {
            it.isLetterOrDigit() || it == '+' || it == '/' ||
                it == '-' || it == '_' || it == '='
        }
    ) {
        return null
    }
    val padding = token.takeLastWhile { it == '=' }.length
    if (padding > 2 || token.dropLast(padding).contains('=')) {
        return null
    }
    if (token.length % 4 == 1) return null
    // Sin dígito ni relleno ni +/_- es más probable una
    // palabra larga legítima que una línea codificada.
    if (padding == 0 && token.none {
            it.isDigit() || it == '+' || it == '/' ||
                it == '-' || it == '_'
        }
    ) {
        return null
    }
    val normalized = token.replace('-', '+').replace('_', '/')
        .let { it + "=".repeat((4 - it.length % 4) % 4) }
    val bytes = try {
        java.util.Base64.getDecoder().decode(normalized)
    } catch (e: IllegalArgumentException) {
        return null
    }
    val decoded = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(
                java.nio.charset.CodingErrorAction.REPORT
            )
            .onUnmappableCharacter(
                java.nio.charset.CodingErrorAction.REPORT
            )
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    } catch (e: java.nio.charset.CharacterCodingException) {
        return null
    }.trim()
    if (decoded.length < 3 || decoded == token) return null
    val printable = decoded.count {
        !it.isISOControl() && it != '\uFFFD'
    }
    if (printable < decoded.length) return null
    if (decoded.none { it.isLetter() }) return null
    return decoded
}

/**
 * Marca las candidatas Base64 y decide (v0.3.31): con
 * letra limpia presente, la codificada es traducción o
 * duplicado alternado y se descarta; si toda la letra
 * viene codificada, se conserva ya decodificada. Nunca
 * sale la cadena codificada a pantalla.
 */
private fun dropEncodedLyrics(
    candidates: List<LyricCandidate>
): List<LyricCandidate> {
    val marked = candidates.map { candidate ->
        val decoded = decodedBase64Lyric(candidate.line.text)
        if (decoded == null) {
            candidate
        } else {
            LyricCandidate(
                LyricLine(candidate.line.timeMs, decoded),
                candidate.order,
                romanized = candidate.romanized,
                untimed = candidate.untimed,
                encoded = true
            )
        }
    }
    val hasClean = marked.any { !it.encoded }
    return if (hasClean) marked.filter { !it.encoded } else marked
}

/**
 * Descarta líneas romanizadas que duplican una línea limpia
 * equivalente (mismo texto normalizado, pegada en el archivo
 * o con tiempo cercano) y duplicados romanizados exactos.
 * Las demás se quedan: si solo viene la romanizada, esa es
 * la letra que se muestra, ya limpia y con su tiempo.
 */
private fun dedupeRomanized(
    candidates: List<LyricCandidate>
): List<LyricCandidate> {
    val clean = candidates.filter { !it.romanized }
    val kept = mutableListOf<LyricCandidate>()
    for (candidate in candidates) {
        if (!candidate.romanized) {
            kept.add(candidate)
            continue
        }
        val text = normalizedLyric(candidate.line.text)
        val duplicatesClean = clean.any { other ->
            normalizedLyric(other.line.text) == text && text.isNotEmpty() &&
                (kotlin.math.abs(other.order - candidate.order) == 1 ||
                    (other.line.timeMs != null &&
                        candidate.line.timeMs != null &&
                        kotlin.math.abs(
                            other.line.timeMs - candidate.line.timeMs
                        ) <= 3000L))
        }
        val duplicatesKept = kept.any { other ->
            other.romanized &&
                normalizedLyric(other.line.text) == text &&
                other.line.timeMs == candidate.line.timeMs
        }
        if (!duplicatesClean && !duplicatesKept) kept.add(candidate)
    }
    return kept
}

/** Milisegundos de una marca `[mm:ss.xx]` o `<mm:ss.mmm>`. */
private fun markTimeMs(match: MatchResult): Long {
    val minutes = match.groupValues[1].toLong()
    val seconds = match.groupValues[2].toLong()
    val fraction = match.groupValues[3]
    val fractionMs = when (fraction.length) {
        0 -> 0L
        1 -> fraction.toLong() * 100
        2 -> fraction.toLong() * 10
        else -> fraction.take(3).toLong()
    }
    return (minutes * 60 + seconds) * 1000 + fractionMs
}

private class CleanedLyric(
    val text: String,
    val words: List<LyricWord>
) {
    val firstWordTimeMs: Long? get() = words.firstOrNull()?.timeMs
}

/**
 * Limpia una línea de letra mejorada: quita el prefijo de
 * voz (`v1:`, `v2:`…) y las marcas `<mm:ss.mmm>` por
 * palabra/sílaba, conservando los espacios tal cual para
 * que las sílabas partidas se junten (`nou<v>el` ->
 * «nouvel») y las palabras queden separadas. Cada tramo
 * con marca guarda su tiempo (+ [offsetMs] + [shiftMs]) y
 * su posición en el texto limpio para resaltarlo.
 */
private fun cleanEnhancedLyric(
    raw: String,
    offsetMs: Long = 0L,
    shiftMs: Long = 0L
): CleanedLyric {
    val line = stripTechnicalMarks(raw.trim())
        .trim().replace(VOICE_PREFIX, "")
    val marks = WORD_TIME.findAll(line).toList()
    if (marks.isEmpty()) {
        return CleanedLyric(
            line.replace(Regex("""\s+"""), " ").trim(),
            emptyList()
        )
    }
    val builder = StringBuilder()
    val words = mutableListOf<LyricWord>()
    fun appendSegment(segment: String, timeMs: Long?) {
        var seg = segment.replace(Regex("""[ \t]+"""), " ")
        if (builder.isEmpty()) {
            // Prefijo de voz tras la primera marca o espacios
            // al inicio: fuera, sin desplazar los tramos.
            seg = seg.trimStart().replace(VOICE_PREFIX, "")
        }
        if (seg.isEmpty()) return
        val core = seg.trim()
        if (core.isEmpty()) {
            if (builder.isNotEmpty() && !builder.endsWith(" ")) {
                builder.append(" ")
            }
            return
        }
        val leading = seg.indexOfFirst { !it.isWhitespace() }
        val start = builder.length + leading
        builder.append(seg)
        if (timeMs != null) {
            words.add(
                LyricWord(
                    (timeMs + offsetMs + shiftMs).coerceAtLeast(0),
                    start, start + core.length
                )
            )
        }
    }
    appendSegment(line.substring(0, marks[0].range.first), null)
    for ((i, mark) in marks.withIndex()) {
        val segEnd = if (i + 1 < marks.size) {
            marks[i + 1].range.first
        } else {
            line.length
        }
        appendSegment(
            line.substring(mark.range.last + 1, segEnd),
            markTimeMs(mark)
        )
    }
    return CleanedLyric(builder.toString().trimEnd(), words)
}

/**
 * Parsea texto LRC: `[mm:ss.xx] línea`, varias marcas por
 * línea (estribillo repetido), etiqueta `[offset:+/-ms]`
 * aplicada a todos los tiempos, etiquetas de metadatos
 * (`[ti:]`, `[ar:]`, `[by:]`…) que nunca se muestran y
 * letra mejorada con marcas `<mm:ss.mmm>` por palabra y
 * prefijos `v1:`/`v2:` (v0.3.13), con o sin marca de línea
 * entre corchetes: si solo hay marcas por palabra, la línea
 * toma el primer tiempo. Las líneas de romanización
 * `[x-…:ms:texto]` (v0.3.19) no se muestran crudas ni
 * duplican la línea limpia equivalente; si solo viene la
 * romanizada, se muestra limpia con su tiempo. Sin ninguna
 * línea con tiempo, devuelve la letra plana ya limpia de
 * metadatos. Las líneas sin texto se conservan como
 * respiro solo si traen tiempo de línea (pausa instrumental).
 */
fun parseLrc(text: String): ParsedLyrics {
    // El último [offset:] manda, como corrección del archivo.
    val offset = LRC_OFFSET.findAll(text).lastOrNull()
        ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val candidates = mutableListOf<LyricCandidate>()
    var order = 0
    for (raw in text.lineSequence()) {
        val line = stripLrcMetadata(raw.trim())
        if (line.isEmpty()) continue
        order++
        // Romanización sola o tras marca(s) de tiempo: su
        // tiempo en ms es el de la línea (+ offset).
        val xMatch = LRC_X_LINE.matchEntire(line)
            ?: LRC_X_LINE.matchEntire(
                stripLrcMetadata(line.replace(LRC_TIME, "").trim())
            )
        if (xMatch != null) {
            val cleaned = cleanEnhancedLyric(
                xMatch.groupValues[2], offset
            )
            if (cleaned.text.isEmpty()) continue
            val timeMs = (xMatch.groupValues[1].toLong() + offset)
                .coerceAtLeast(0)
            candidates.add(
                LyricCandidate(
                    LyricLine(timeMs, cleaned.text, cleaned.words),
                    order, romanized = true
                )
            )
            continue
        }
        val times = LRC_TIME.findAll(line).toList()
        if (times.isEmpty()) {
            if (WORD_TIME.containsMatchIn(line)) {
                // Solo marcas por palabra: letra mejorada sin
                // marca de línea, típica incrustada en FLAC.
                val cleaned = cleanEnhancedLyric(line, offset)
                val timeMs = cleaned.firstWordTimeMs
                if (timeMs != null && cleaned.text.isNotEmpty()) {
                    candidates.add(
                        LyricCandidate(
                            LyricLine(
                                timeMs, cleaned.text, cleaned.words
                            ),
                            order
                        )
                    )
                    continue
                }
            }
            // Línea sin tiempo: candidata a letra plana y
            // referencia para no duplicar su romanización.
            val cleaned = cleanEnhancedLyric(line)
            if (cleaned.text.isNotEmpty()) {
                candidates.add(
                    LyricCandidate(
                        LyricLine(null, cleaned.text),
                        order, untimed = true
                    )
                )
            }
            continue
        }
        val cleaned = cleanEnhancedLyric(
            stripLrcMetadata(line.replace(LRC_TIME, "")), offset
        )
        val firstLineTime = markTimeMs(times[0]) + offset
        for (match in times) {
            val timeMs = (markTimeMs(match) + offset)
                .coerceAtLeast(0)
            // Estribillo repetido: las palabras se desplazan
            // lo mismo que la línea para seguir al ritmo.
            val shift = timeMs - firstLineTime
            val words = if (shift == 0L) {
                cleaned.words
            } else {
                cleaned.words.map {
                    it.copy(
                        timeMs = (it.timeMs + shift)
                            .coerceAtLeast(0)
                    )
                }
            }
            candidates.add(
                LyricCandidate(
                    LyricLine(timeMs, cleaned.text, words), order
                )
            )
        }
    }
    val kept = dedupeRomanized(dropEncodedLyrics(candidates))
    val timed = kept.filter { !it.untimed }
    val hasCleanTimed = timed.any { !it.romanized }
    val hasUntimed = kept.any { it.untimed }
    return when {
        // Con líneas limpias con tiempo (o solo romanizadas
        // sin letra plana): sincronizada, ordenada por tiempo.
        hasCleanTimed || (timed.isNotEmpty() && !hasUntimed) ->
            ParsedLyrics(
                timed.map { it.line }.sortedBy { it.timeMs },
                synced = true
            )
        // Sin tiempos útiles: letra plana limpia, en orden,
        // con la romanización ya sin marca ni duplicada.
        else -> ParsedLyrics(
            kept.sortedBy { it.order }
                .map { LyricLine(null, it.line.text) },
            synced = false
        )
    }
}

/**
 * Letra incrustada plana (USLT/Vorbis): si el texto trae
 * marcas de tiempo estilo LRC se usa sincronizada; si no,
 * líneas tal cual para mostrarla completa desplazable. En
 * ambos casos sin etiquetas de metadatos LRC ni marcas de
 * romanización crudas (v0.3.19).
 */
fun parseEmbeddedLyrics(text: String): ParsedLyrics {
    val clean = text.replace("\r\n", "\n").replace('\r', '\n').trim()
    if (clean.isEmpty()) return ParsedLyrics(emptyList(), false)
    return parseLrc(clean)
}

/**
 * Parsea el marco SYLT de ID3 (letra sincronizada de MP3):
 * codificación, idioma, formato de tiempo (2 = milisegundos),
 * tipo de contenido, descripción y pares texto + tiempo de
 * 4 bytes. Si el formato de tiempo no es milisegundos, se
 * devuelve vacío y manda la letra plana si la hay.
 */
fun parseSylt(data: ByteArray): ParsedLyrics {
    if (data.size < 7) return ParsedLyrics(emptyList(), false)
    val encoding = data[0].toInt() and 0xFF
    val timeFormat = data[4].toInt() and 0xFF
    if (timeFormat != 2) return ParsedLyrics(emptyList(), false)
    var pos = 6 // codificación + idioma(3) + formato + tipo
    // Descripción terminada en nulo según codificación.
    pos = skipTerminated(data, pos, encoding)
    if (pos < 0) return ParsedLyrics(emptyList(), false)
    val candidates = mutableListOf<LyricCandidate>()
    var order = 0
    while (pos < data.size) {
        val end = terminatedEnd(data, pos, encoding)
        // El tiempo va DESPUÉS del terminador del texto.
        val timePos = end +
            if (encoding == 1 || encoding == 2) 2 else 1
        if (end < 0 || timePos + 4 > data.size) break
        val rawText = decodeId3Text(data, pos, end - pos, encoding)
            .trim()
        val timeMs = ((data[timePos].toLong() and 0xFF) shl 24) or
            ((data[timePos + 1].toLong() and 0xFF) shl 16) or
            ((data[timePos + 2].toLong() and 0xFF) shl 8) or
            (data[timePos + 3].toLong() and 0xFF)
        // Por si el SYLT trae prefijo de voz o marcas por
        // palabra dentro del texto (v0.3.13): fuera del
        // texto visible, tiempos de palabra conservados.
        // Metadatos LRC y romanización (v0.3.19): igual que
        // en las demás fuentes, sin marca cruda ni duplicado.
        val stripped = stripLrcMetadata(rawText)
        val xMatch = LRC_X_LINE.matchEntire(stripped)
        if (stripped.isNotEmpty()) {
            order++
            val cleaned = cleanEnhancedLyric(
                xMatch?.groupValues?.get(2) ?: stripped
            )
            if (cleaned.text.isNotEmpty()) {
                candidates.add(
                    LyricCandidate(
                        LyricLine(
                            timeMs, cleaned.text, cleaned.words
                        ),
                        order, romanized = xMatch != null
                    )
                )
            }
        }
        pos = timePos + 4
    }
    val lines = dedupeRomanized(dropEncodedLyrics(candidates))
        .map { it.line }
        .sortedBy { it.timeMs }
    return ParsedLyrics(lines, synced = lines.isNotEmpty())
}

/** Fin (exclusivo) del texto terminado en nulo desde [start]. */
private fun terminatedEnd(
    data: ByteArray, start: Int, encoding: Int
): Int {
    var i = start
    if (encoding == 1 || encoding == 2) {
        // UTF-16: terminador de dos bytes alineado al inicio.
        while (i + 1 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                return i
            }
            i += 2
        }
        return -1
    }
    while (i < data.size) {
        if (data[i].toInt() == 0) return i
        i++
    }
    return -1
}

/** Salta un texto terminado en nulo; -1 si no cabe. */
private fun skipTerminated(
    data: ByteArray, start: Int, encoding: Int
): Int {
    val end = terminatedEnd(data, start, encoding)
    if (end < 0) return -1
    return end + if (encoding == 1 || encoding == 2) 2 else 1
}

private fun decodeId3Text(
    data: ByteArray, start: Int, length: Int, encoding: Int
): String {
    if (length <= 0) return ""
    val charset = when (encoding) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }
    return String(data, start, length, charset)
        .trim('\u0000', '\uFEFF')
}

/**
 * Disponibilidad de la letra (v0.3.14). [PENDING] es el
 * rato en que ExoPlayer aún no lee las etiquetas: no es
 * lo mismo que [MISSING] y nunca debe avisar «no trae
 * letra». [FOUND] vale aunque la primera línea empiece
 * mucho después de la posición actual.
 */
enum class LyricsAvailability { FOUND, PENDING, MISSING }

fun lyricsAvailability(
    hasLyrics: Boolean,
    metadataReady: Boolean
): LyricsAvailability = when {
    hasLyrics -> LyricsAvailability.FOUND
    metadataReady -> LyricsAvailability.MISSING
    else -> LyricsAvailability.PENDING
}

/** Solo se avisa cuando de verdad no hay letra. */
fun shouldWarnNoLyrics(
    hasLyrics: Boolean,
    metadataReady: Boolean
): Boolean =
    lyricsAvailability(hasLyrics, metadataReady) ==
        LyricsAvailability.MISSING

/**
 * Índice de la línea que suena en [positionMs]: la última
 * con tiempo <= posición, o -1 si aún no empieza la primera.
 */
fun currentLyricIndex(lines: List<LyricLine>, positionMs: Long): Int {
    var index = -1
    for ((i, line) in lines.withIndex()) {
        val time = line.timeMs ?: continue
        if (time <= positionMs) index = i else break
    }
    return index
}

/**
 * Índice de la palabra/sílaba que suena en [positionMs]
 * dentro de [line]: la última con tiempo <= posición, o
 * -1 si la línea no trae marcas por palabra o aún no
 * empieza la primera (v0.3.13).
 */
fun currentLyricWordIndex(line: LyricLine, positionMs: Long): Int {
    var index = -1
    for ((i, word) in line.words.withIndex()) {
        if (word.timeMs <= positionMs) index = i else break
    }
    return index
}

/**
 * Avance 0..1 dentro de la palabra que suena (v1.1.4):
 * del tiempo de la palabra al de la siguiente (o al fin
 * estimado de la línea). Permite rellenar la palabra de
 * forma fluida en vez de encenderla de golpe.
 */
fun lyricWordProgress(
    line: LyricLine, wordIndex: Int, positionMs: Long,
    nextLineTimeMs: Long? = null
): Float {
    val word = line.words.getOrNull(wordIndex) ?: return 0f
    val end = line.words.getOrNull(wordIndex + 1)?.timeMs
        ?: nextLineTimeMs
        ?: (word.timeMs + 600L)
    if (end <= word.timeMs) return 1f
    return ((positionMs - word.timeMs).toFloat() /
        (end - word.timeMs).toFloat()).coerceIn(0f, 1f)
}

/** Bits por muestra desde la codificación PCM de Media3. */
fun pcmBitsLabel(pcmEncoding: Int): String? = when (pcmEncoding) {
    1 -> "8 bits"
    2 -> "16 bits"
    21 -> "24 bits"
    22 -> "32 bits"
    4 -> "32 bits float"
    else -> null
}

/** Frecuencia legible: 44100 -> «44.1 kHz», 48000 -> «48 kHz». */
fun sampleRateLabel(sampleRate: Int): String? {
    if (sampleRate <= 0) return null
    val khz = sampleRate / 1000.0
    val text = if (khz % 1.0 == 0.0) khz.toInt().toString()
    else String.format(java.util.Locale.US, "%.1f", khz)
    return "$text kHz"
}
