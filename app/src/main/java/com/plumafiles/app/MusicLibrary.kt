package com.plumafiles.app

import android.content.Context
import android.content.SharedPreferences
import java.util.Base64
import kotlin.random.Random

/**
 * Biblioteca musical de Pluma Files (v1.1.0): listas de
 * reproducción propias, favoritos, historial, conteo de
 * reproducciones, estadísticas y cola guardada para
 * reanudar donde iba el usuario.
 *
 * Todo se persiste en SharedPreferences «pluma» con
 * claves de prefijo `music_`. No hay textos visibles
 * aquí, así que no depende de Strings.kt / L.
 *
 * La serialización y el shuffle inteligente son
 * funciones puras (sin Android) para poder probarlos
 * en JVM; la parte Android solo lee/escribe prefs
 * envolviendo esas funciones.
 *
 * Convenciones:
 * - Los nombres de lista se recortan (trim) y son
 *   únicos sin distinguir mayúsculas: «Rock» y «rock»
 *   son la misma lista y se conserva el nombre con el
 *   que se creó (salvo renombrado explícito).
 * - Las rutas se guardan tal cual llegan (sin trim
 *   interno); una ruta en blanco nunca se guarda.
 * - Todas las operaciones de lectura/escritura van
 *   bajo un mismo cerrojo, así dos hilos no se pisan
 *   al leer-modificar-escribir una misma clave.
 */
object MusicLibrary {

    /**
     * Pestañas de la biblioteca, en orden fijo. La
     * pantalla las pinta tal cual, sin ordenarlas ni
     * mover la seleccionada al frente: tocar una nunca
     * cambia el orden de las demás (v1.1.1).
     */
    val MUSIC_TABS = listOf(
        "Listas", "Favoritas", "Más escuchadas", "Historial",
        "Artistas", "Álbumes", "Estadísticas"
    )

    /** Pestaña con la que abre Música: siempre Listas. */
    val DEFAULT_MUSIC_TAB: String = MUSIC_TABS.first()

    // --------------------------------------------------
    // Claves de SharedPreferences (prefijo music_)
    // --------------------------------------------------
    private const val PREFS_NAME = "pluma"
    private const val KEY_PLAYLIST_NAMES = "music_playlist_names"
    private const val KEY_PLAYLIST_SONGS_PREFIX = "music_playlist_songs_"
    private const val KEY_FAVORITES = "music_favorite_songs"
    private const val KEY_HISTORY = "music_history"
    private const val KEY_PLAY_COUNTS = "music_play_counts"
    private const val KEY_LISTENED_MS = "music_listened_ms"
    private const val KEY_SAVED_QUEUE = "music_saved_queue"

    /** Máximo de entradas de historial que se conservan. */
    private const val MAX_HISTORY_ENTRIES = 500

    /** Cerrojo único para leer-modificar-escribir prefs. */
    private val lock = Any()

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // ==================================================
    // Serialización pura (sin Android, testeable en JVM)
    // ==================================================

    /**
     * Codifica una lista de textos como un solo String
     * seguro para SharedPreferences.
     *
     * Formato con longitud prefijada: cada elemento se
     * escribe como `<longitud>:<texto>` y se concatenan
     * sin separador. Como la longitud manda, el texto
     * puede contener saltos de línea, dos puntos,
     * dígitos o cualquier carácter sin romperse.
     * Ejemplo: ["a:b", "c\nd"] -> "3:a:b3:c\nd".
     */
    fun encodeStringList(items: List<String>): String {
        val sb = StringBuilder()
        for (item in items) {
            sb.append(item.length).append(':').append(item)
        }
        return sb.toString()
    }

    /**
     * Inversa de [encodeStringList]. Null, vacío o un
     * texto corrupto (longitud no numérica, negativa o
     * que se pasa del final) devuelven lista vacía en
     * vez de lanzar: un dato dañado no debe tumbar la
     * biblioteca entera.
     */
    fun decodeStringList(encoded: String?): List<String> {
        if (encoded.isNullOrEmpty()) return emptyList()
        val result = ArrayList<String>()
        var pos = 0
        while (pos < encoded.length) {
            val colon = encoded.indexOf(':', pos)
            if (colon < 0) return emptyList()
            val len = encoded.substring(pos, colon).toIntOrNull()
                ?: return emptyList()
            if (len < 0) return emptyList()
            val start = colon + 1
            val end = start + len
            if (end > encoded.length) return emptyList()
            result.add(encoded.substring(start, end))
            pos = end
        }
        return result
    }

    /**
     * Cola de reproducción guardada: rutas y nombres
     * visibles en el mismo orden (names[i] es el nombre
     * de paths[i], puede ir vacío), índice de la
     * canción actual y posición dentro de ella en ms.
     */
    data class SavedQueue(
        val paths: List<String>,
        val names: List<String>,
        val index: Int,
        val positionMs: Long,
        // Beta 1.1.4 (versionCode 89): artista/álbum y
        // duración de la actual, para pintar bien al
        // volver del segundo plano antes de que
        // ExoPlayer relea los metadatos. Las colas
        // guardadas por versiones anteriores no los
        // traen y decodifican con estos valores vacíos.
        val artist: String = "",
        val album: String = "",
        val durationMs: Long = 0L
    )

    /**
     * Codifica una [SavedQueue] como un solo String
     * usando [encodeStringList]:
     * [índice, posiciónMs, nº rutas, rutas..., nombres...,
     * artista, álbum, duraciónMs].
     * Los nombres se recortan/rellenan con "" hasta
     * igualar el número de rutas, el índice se ajusta
     * al rango válido y la posición no baja de 0.
     * Una cola sin rutas se codifica como "".
     */
    fun encodeQueue(queue: SavedQueue): String {
        if (queue.paths.isEmpty()) return ""
        val names = List(queue.paths.size) { i ->
            queue.names.getOrElse(i) { "" }
        }
        val index = queue.index.coerceIn(0, queue.paths.lastIndex)
        val positionMs = queue.positionMs.coerceAtLeast(0L)
        val fields = ArrayList<String>(6 + queue.paths.size * 2)
        fields.add(index.toString())
        fields.add(positionMs.toString())
        fields.add(queue.paths.size.toString())
        fields.addAll(queue.paths)
        fields.addAll(names)
        fields.add(queue.artist)
        fields.add(queue.album)
        fields.add(queue.durationMs.coerceAtLeast(0L).toString())
        return encodeStringList(fields)
    }

    /**
     * Inversa de [encodeQueue]. Null, vacío o corrupto
     * devuelven null (no hay cola que reanudar).
     */
    fun decodeQueue(encoded: String?): SavedQueue? {
        val fields = decodeStringList(encoded)
        if (fields.size < 3) return null
        val index = fields[0].toIntOrNull() ?: return null
        val positionMs = fields[1].toLongOrNull() ?: return null
        val count = fields[2].toIntOrNull() ?: return null
        if (count <= 0) return null
        if (fields.size < 3 + count * 2) return null
        val paths = fields.subList(3, 3 + count).toList()
        if (paths.any { it.isBlank() }) return null
        val names = fields.subList(3 + count, 3 + count * 2).toList()
        val extra = 3 + count * 2
        return SavedQueue(
            paths = paths,
            names = names,
            index = index.coerceIn(0, paths.lastIndex),
            positionMs = positionMs.coerceAtLeast(0L),
            artist = fields.getOrElse(extra) { "" },
            album = fields.getOrElse(extra + 1) { "" },
            durationMs = fields.getOrNull(extra + 2)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        )
    }

    // ==================================================
    // Metadatos artista/álbum (puros, testeables en JVM)
    // ==================================================

    /**
     * Artista y álbum ya normalizados. Cadena vacía =
     * desconocido; la pantalla pone la etiqueta localizada
     * («Artista desconocido» / «Álbum desconocido»).
     */
    data class NormalizedMetadata(
        val artist: String,
        val album: String
    )

    private val WHITESPACE_RUN = Regex("\\s+")

    /** Valores que MediaStore y las etiquetas usan para
     *  «sin dato», en español e inglés. */
    private val UNKNOWN_METADATA = setOf(
        "", "unknown", "<unknown>", "unknown artist",
        "unknown album", "artista desconocido",
        "álbum desconocido", "album desconocido",
        "desconocido", "desconocida", "sin artista",
        "sin álbum", "sin album", "n/a", "na", "null",
        "none", "ninguno", "-", "--", "?"
    )

    /** Carpetas genéricas del teléfono: nunca son un
     *  artista ni un álbum, aunque contengan canciones. */
    private val GENERIC_FOLDERS = setOf(
        "music", "musica", "música", "audio", "audios",
        "download", "downloads", "descarga", "descargas",
        "media", "documents", "documentos", "document",
        "files", "archivos", "storage", "emulated",
        "sdcard", "android", "data", "0", "primary",
        "internal", "whatsapp", "telegram", "recording",
        "recordings", "grabaciones", "voice", "notes",
        "ringtones", "notifications", "alarms",
        "podcasts", "audiobooks", "new folder",
        "nueva carpeta", "carpeta nueva", "untitled",
        "sin título", "sin titulo"
    )

    /**
     * Limpia un artista o álbum crudo: recorta espacios,
     * colapsa espacios internos y convierte en "" (=
     * desconocido) lo vacío, los marcadores tipo
     * «unknown»/«<unknown>» y los códigos tipo hash
     * (hex largo, UUID, número largo o token aleatorio
     * largo con letras y dígitos) que algunos archivos
     * traen como álbum. Un nombre real corto o con
     * espacios nunca se descarta por parecer código.
     */
    fun cleanMetadataValue(raw: String?): String {
        val value = raw?.trim()
            ?.replace(WHITESPACE_RUN, " ")
            .orEmpty()
        if (value.lowercase() in UNKNOWN_METADATA) return ""
        if (isHashLikeMetadata(value)) return ""
        return value
    }

    private fun isHashLikeMetadata(value: String): Boolean {
        if (value.any { it.isWhitespace() }) return false
        // UUID: 8-4-4-4-12 en hex.
        if (value.matches(
                Regex(
                    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-" +
                        "[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-" +
                        "[0-9a-fA-F]{12}"
                )
            )
        ) {
            return true
        }
        fun isHex(token: String): Boolean =
            token.isNotEmpty() && token.all {
                it in '0'..'9' || it in 'a'..'f' ||
                    it in 'A'..'F'
            }
        // Hash hex, entero (12+ caracteres) o como
        // segmento tras - o _ (p. ej. «album_3f9a…», 16+),
        // siempre con al menos un dígito y una letra a-f:
        // una palabra real en hex sin dígitos se conserva.
        fun isHexCode(token: String, minLength: Int): Boolean =
            token.length >= minLength && isHex(token) &&
                token.any { it.isDigit() } &&
                token.any { it.lowercaseChar() in 'a'..'f' }
        if (isHexCode(
                value.replace("-", "").replace("_", ""), 12
            ) ||
            value.split('-', '_').any { isHexCode(it, 16) }
        ) {
            return true
        }
        // Código numérico largo (id), no un año ni «2112».
        if (value.length >= 7 && value.all { it.isDigit() }) {
            return true
        }
        // Token aleatorio largo tipo base64/hash sin
        // espacios, con bastantes dígitos: un título real
        // de una sola palabra casi nunca trae 5+ dígitos.
        if (value.length >= 24 &&
            value.all {
                it.isLetterOrDigit() || it == '-' ||
                    it == '_' || it == '='
            } &&
            value.count { it.isDigit() } >= 5 &&
            value.count { it.isLetter() } >= 5
        ) {
            return true
        }
        return false
    }

    /** Nombre de carpeta usable como artista/álbum, o
     *  null si es genérica, desconocida o tipo hash. */
    private fun usableFolderName(raw: String?): String? {
        val clean = cleanMetadataValue(raw)
        if (clean.isEmpty()) return null
        if (clean.lowercase() in GENERIC_FOLDERS) return null
        return clean
    }

    /**
     * Normaliza artista y álbum de una canción usando,
     * cuando la etiqueta falta o es un código, la
     * carpeta que la contiene: en «Artista/Álbum/canción»
     * la carpeta padre es el álbum y la abuela el
     * artista; si solo falta el artista y la padre no es
     * el álbum, la padre es el artista. Las carpetas
     * genéricas (Music, Descargas…) no se usan, así lo
     * desconocido queda desconocido en vez de agruparse
     * bajo «Music». Si la padre es el propio artista no
     * se inventa un álbum con su nombre.
     */
    fun normalizeSongMetadata(
        path: String,
        rawArtist: String?,
        rawAlbum: String?
    ): NormalizedMetadata {
        var artist = cleanMetadataValue(rawArtist)
        var album = cleanMetadataValue(rawAlbum)
        val segments = path.replace('\\', '/')
            .split('/')
            .filter { it.isNotBlank() }
        val parent = usableFolderName(
            segments.getOrNull(segments.size - 2)
        )
        val grandparent = usableFolderName(
            segments.getOrNull(segments.size - 3)
        )
        if (album.isEmpty() && parent != null &&
            !parent.equals(artist, ignoreCase = true)
        ) {
            album = parent
        }
        if (artist.isEmpty()) {
            artist = listOfNotNull(parent, grandparent)
                .firstOrNull {
                    !it.equals(album, ignoreCase = true)
                }
                .orEmpty()
        }
        return NormalizedMetadata(artist, album)
    }

    /**
     * Grupo de canciones para Artistas/Álbumes: [title]
     * es lo que se lee, [subtitle] el matiz que separa
     * grupos con el mismo título (el artista de un
     * álbum, el álbum de un artista desconocido…) y
     * [unknown] marca los grupos «desconocido», que van
     * al final. [key] es la identidad del grupo.
     */
    data class SongGroup<T>(
        val key: String,
        val title: String,
        val subtitle: String,
        val songs: List<T>,
        val unknown: Boolean
    )

    /**
     * Agrupa por artista sin crear un mega-grupo de
     * «Artista desconocido»: lo desconocido se separa
     * por álbum cuando el álbum se conoce. Los artistas
     * conocidos van en orden alfabético y lo desconocido
     * al final. Las etiquetas llegan ya localizadas.
     */
    fun <T> groupSongsByArtist(
        songs: List<T>,
        artist: (T) -> String,
        album: (T) -> String,
        unknownArtistLabel: String
    ): List<SongGroup<T>> {
        val grouped = LinkedHashMap<String, MutableList<T>>()
        val meta = HashMap<String, Triple<String, String, Boolean>>()
        for (song in songs) {
            val cleanArtist = cleanMetadataValue(artist(song))
            val cleanAlbum = cleanMetadataValue(album(song))
            val key: String
            val title: String
            val subtitle: String
            val unknown: Boolean
            if (cleanArtist.isNotEmpty()) {
                key = "artist:" + cleanArtist.lowercase()
                title = cleanArtist
                subtitle = ""
                unknown = false
            } else if (cleanAlbum.isNotEmpty()) {
                key = "unknown-artist:album:" +
                    cleanAlbum.lowercase()
                title = unknownArtistLabel
                subtitle = cleanAlbum
                unknown = true
            } else {
                key = "unknown-artist"
                title = unknownArtistLabel
                subtitle = ""
                unknown = true
            }
            grouped.getOrPut(key) { mutableListOf() }.add(song)
            meta.putIfAbsent(key, Triple(title, subtitle, unknown))
        }
        return grouped.entries.map { (key, list) ->
            val (title, subtitle, unknown) = meta.getValue(key)
            SongGroup(key, title, subtitle, list.toList(), unknown)
        }.sortedWith(
            compareBy<SongGroup<T>> { it.unknown }
                .thenBy { it.title.lowercase() }
                .thenBy { it.subtitle.lowercase() }
        )
    }

    /**
     * Agrupa por álbum sin mezclar álbumes homónimos de
     * artistas distintos ni meter todo lo sin álbum en un
     * solo «Álbum desconocido»: lo desconocido se separa
     * por artista cuando se conoce. Álbumes conocidos en
     * orden alfabético, desconocido al final.
     */
    fun <T> groupSongsByAlbum(
        songs: List<T>,
        artist: (T) -> String,
        album: (T) -> String,
        unknownAlbumLabel: String
    ): List<SongGroup<T>> {
        val grouped = LinkedHashMap<String, MutableList<T>>()
        val meta = HashMap<String, Triple<String, String, Boolean>>()
        for (song in songs) {
            val cleanArtist = cleanMetadataValue(artist(song))
            val cleanAlbum = cleanMetadataValue(album(song))
            val key: String
            val title: String
            val subtitle: String
            val unknown: Boolean
            if (cleanAlbum.isNotEmpty()) {
                key = "album:" + cleanAlbum.lowercase() +
                    ":artist:" + cleanArtist.lowercase()
                title = cleanAlbum
                subtitle = cleanArtist
                unknown = false
            } else if (cleanArtist.isNotEmpty()) {
                key = "unknown-album:artist:" +
                    cleanArtist.lowercase()
                title = unknownAlbumLabel
                subtitle = cleanArtist
                unknown = true
            } else {
                key = "unknown-album"
                title = unknownAlbumLabel
                subtitle = ""
                unknown = true
            }
            grouped.getOrPut(key) { mutableListOf() }.add(song)
            meta.putIfAbsent(key, Triple(title, subtitle, unknown))
        }
        return grouped.entries.map { (key, list) ->
            val (title, subtitle, unknown) = meta.getValue(key)
            SongGroup(key, title, subtitle, list.toList(), unknown)
        }.sortedWith(
            compareBy<SongGroup<T>> { it.unknown }
                .thenBy { it.title.lowercase() }
                .thenBy { it.subtitle.lowercase() }
        )
    }

    /**
     * Quita repeticiones consecutivas del historial
     * (misma ruta seguida), conservando la primera de
     * cada racha —la más reciente, porque el historial
     * va de reciente a antiguo— y el orden del resto.
     * Repetir una canción tras otra distinta sí se
     * conserva. Solo afecta a la lista: los conteos de
     * reproducciones viven aparte y no se tocan.
     */
    fun dedupeConsecutiveHistory(
        paths: List<String>
    ): List<String> =
        dedupeConsecutiveBy(paths.filter { it.isNotBlank() }) { it }

    private fun <T> dedupeConsecutiveBy(
        items: List<T>,
        key: (T) -> String
    ): List<T> {
        val out = ArrayList<T>(items.size)
        for (item in items) {
            if (out.isEmpty() || key(out.last()) != key(item)) {
                out.add(item)
            }
        }
        return out
    }

    /**
     * Artista más escuchado desde pares (artista,
     * reproducciones): ignora desconocidos y códigos
     * tipo hash, suma el mismo artista aunque cambie de
     * mayúsculas y en empate gana el primero alfabético.
     * Null si no hay artista conocido.
     */
    fun topArtistFromCounts(
        counts: List<Pair<String, Int>>
    ): Pair<String, Int>? {
        val byArtist = LinkedHashMap<String, Pair<String, Int>>()
        for ((rawArtist, count) in counts) {
            if (count <= 0) continue
            val artist = cleanMetadataValue(rawArtist)
            if (artist.isEmpty()) continue
            val key = artist.lowercase()
            val previous = byArtist[key]
            byArtist[key] = if (previous == null) {
                artist to count
            } else {
                previous.first to previous.second + count
            }
        }
        return byArtist.values.sortedWith(
            compareByDescending<Pair<String, Int>> { it.second }
                .thenBy { it.first.lowercase() }
        ).firstOrNull()
    }

    // ==================================================
    // Shuffle inteligente (puro, testeable en JVM)
    // ==================================================

    /**
     * Orden de reproducción aleatorio inteligente.
     *
     * Devuelve una permutación de los índices de
     * [artists] que empieza por [currentIndex] (la
     * canción que ya suena no se mueve) y evita que
     * dos canciones seguidas sean del mismo artista
     * siempre que sea posible con la distribución
     * dada. Si un artista domina tanto que repetir es
     * inevitable, las repeticiones se reducen al
     * mínimo que permite el resto de canciones.
     *
     * [seed] hace el orden reproducible: misma entrada
     * y misma semilla, mismo orden. Los artistas en
     * blanco se tratan como desconocidos distintos
     * entre sí (no bloquean el orden) y la comparación
     * de artista ignora mayúsculas y espacios extremos.
     *
     * Lista vacía -> lista vacía. Un [currentIndex]
     * fuera de rango se ajusta al rango válido.
     */
    fun smartShuffleOrder(
        artists: List<String>,
        currentIndex: Int,
        seed: Long
    ): List<Int> {
        if (artists.isEmpty()) return emptyList()
        val current = currentIndex.coerceIn(0, artists.lastIndex)
        val random = Random(seed)

        // Clave de artista normalizada; el blanco es
        // único por canción para que no fuerce nada.
        fun artistKey(index: Int): String {
            val name = artists[index].trim().lowercase()
            return if (name.isEmpty()) "\u0000blank$index" else name
        }

        // Índices restantes agrupados por artista, cada
        // grupo barajado para que la semilla también
        // decida qué canción del artista sale primero.
        val remainingByArtist = HashMap<String, ArrayDeque<Int>>()
        for (i in artists.indices) {
            if (i == current) continue
            remainingByArtist.getOrPut(artistKey(i)) { ArrayDeque() }
                .addLast(i)
        }
        for (queue in remainingByArtist.values) {
            val shuffled = queue.shuffled(random)
            queue.clear()
            queue.addAll(shuffled)
        }
        var remaining = artists.size - 1

        val order = ArrayList<Int>(artists.size)
        order.add(current)
        var previousArtist = artistKey(current)

        while (remaining > 0) {
            // Candidatos: artistas con canciones y que no
            // repiten el anterior.
            val candidates = remainingByArtist.entries
                .filter { it.value.isNotEmpty() && it.key != previousArtist }

            val chosenArtist: String = if (candidates.isEmpty()) {
                // Solo queda el artista anterior: repetir
                // es inevitable.
                previousArtist
            } else {
                // De los candidatos, solo los que dejan el
                // resto arreglable sin repeticiones. Así,
                // si evitar repeticiones era posible, se
                // garantiza; dentro de esos, se elige al
                // azar ponderado por canciones restantes
                // para que siga sonando a aleatorio.
                val feasible = candidates.filter { (artist, _) ->
                    canArrangeWithoutRepeat(
                        remainingByArtist, artist, remaining - 1
                    )
                }
                if (feasible.isNotEmpty()) {
                    pickWeighted(feasible, random)
                } else {
                    // Ya no se puede evitar alguna repetición
                    // más adelante: se gasta antes el artista
                    // más abundante distinto del anterior,
                    // que es lo que menos repeticiones deja.
                    val maxCount = candidates.maxOf { it.value.size }
                    candidates.filter { it.value.size == maxCount }
                        .random(random).key
                }
            }

            val queue = remainingByArtist.getValue(chosenArtist)
            order.add(queue.removeFirst())
            previousArtist = chosenArtist
            remaining--
        }
        return order
    }

    /**
     * ¿Se pueden ordenar las canciones que quedarían
     * tras elegir [justChosen] sin repetir artista
     * seguido y sin empezar por [justChosen]?
     * Condición clásica de reordenar un multiconjunto:
     * el artista más abundante no puede pasar de la
     * mitad redondeada hacia arriba; y si justo llega
     * a ese tope siendo [justChosen], la única
     * ordenación posible empezaría por él, así que no
     * vale. [remainingAfter] es el total tras elegir.
     */
    private fun canArrangeWithoutRepeat(
        remainingByArtist: Map<String, ArrayDeque<Int>>,
        justChosen: String,
        remainingAfter: Int
    ): Boolean {
        if (remainingAfter <= 0) return true
        var maxCount = 0
        var maxArtist: String? = null
        for ((artist, queue) in remainingByArtist) {
            val count = if (artist == justChosen) {
                queue.size - 1
            } else {
                queue.size
            }
            if (count > maxCount) {
                maxCount = count
                maxArtist = artist
            }
        }
        val limit = (remainingAfter + 1) / 2
        if (maxCount > limit) return false
        if (maxCount == limit && remainingAfter % 2 == 1 &&
            maxArtist == justChosen
        ) {
            return false
        }
        return true
    }

    /** Elige un artista al azar, ponderado por cuántas
     *  canciones le quedan. */
    private fun pickWeighted(
        candidates: List<Map.Entry<String, ArrayDeque<Int>>>,
        random: Random
    ): String {
        val totalWeight = candidates.sumOf { it.value.size }
        var roll = random.nextInt(totalWeight)
        for ((artist, queue) in candidates) {
            roll -= queue.size
            if (roll < 0) return artist
        }
        return candidates.last().key
    }

    // ==================================================
    // Listas de reproducción propias
    // ==================================================

    /** Nombres de las listas, en orden de creación. */
    fun playlistNames(context: Context): List<String> =
        synchronized(lock) { readPlaylistNames(prefs(context)) }

    /**
     * Crea una lista vacía. Devuelve false si el nombre
     * va en blanco o ya existe una lista con ese nombre
     * (sin distinguir mayúsculas); true si se creó.
     */
    fun createPlaylist(context: Context, name: String): Boolean =
        synchronized(lock) {
            val clean = name.trim()
            if (clean.isEmpty()) return@synchronized false
            val prefs = prefs(context)
            val names = readPlaylistNames(prefs)
            if (findPlaylistName(names, clean) != null) {
                return@synchronized false
            }
            writePlaylistNames(prefs, names + clean)
            true
        }

    /**
     * Renombra una lista conservando sus canciones y
     * su posición en el orden de creación. Devuelve
     * false si la lista no existe, el nombre nuevo va
     * en blanco o ya lo usa otra lista. Renombrar solo
     * cambiando mayúsculas sí se permite.
     */
    fun renamePlaylist(
        context: Context,
        old: String,
        new: String
    ): Boolean = synchronized(lock) {
        val cleanNew = new.trim()
        if (cleanNew.isEmpty()) return@synchronized false
        val prefs = prefs(context)
        val names = readPlaylistNames(prefs)
        val canonicalOld = findPlaylistName(names, old.trim())
            ?: return@synchronized false
        val clash = findPlaylistName(names, cleanNew)
        if (clash != null && clash != canonicalOld) {
            return@synchronized false
        }
        if (clash == canonicalOld && cleanNew == canonicalOld) {
            return@synchronized true
        }
        val songs = readPlaylistSongs(prefs, canonicalOld)
        val editor = prefs.edit()
        editor.remove(playlistSongsKey(canonicalOld))
        editor.putString(
            playlistSongsKey(cleanNew), encodeStringList(songs)
        )
        editor.putString(
            KEY_PLAYLIST_NAMES,
            encodeStringList(
                names.map { if (it == canonicalOld) cleanNew else it }
            )
        )
        editor.apply()
        true
    }

    /** Borra una lista y sus canciones. Si no existe,
     *  no hace nada. */
    fun deletePlaylist(context: Context, name: String) {
        synchronized(lock) {
            val prefs = prefs(context)
            val names = readPlaylistNames(prefs)
            val canonical = findPlaylistName(names, name.trim())
                ?: return
            prefs.edit()
                .remove(playlistSongsKey(canonical))
                .putString(
                    KEY_PLAYLIST_NAMES,
                    encodeStringList(names - canonical)
                )
                .apply()
        }
    }

    /**
     * Rutas de las canciones de una lista, en el orden
     * en que se añadieron. Lista inexistente -> vacía.
     */
    fun playlistSongs(context: Context, name: String): List<String> =
        synchronized(lock) {
            val prefs = prefs(context)
            val canonical = findPlaylistName(
                readPlaylistNames(prefs), name.trim()
            ) ?: return@synchronized emptyList()
            readPlaylistSongs(prefs, canonical)
        }

    /**
     * Añade una canción a una lista, creándola si no
     * existe. Sin duplicar: si la ruta ya está en la
     * lista devuelve false y no la repite. También
     * false con nombre o ruta en blanco. True solo si
     * la canción quedó añadida en esta llamada.
     */
    fun addToPlaylist(
        context: Context,
        name: String,
        path: String
    ): Boolean = synchronized(lock) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || path.isBlank()) {
            return@synchronized false
        }
        val prefs = prefs(context)
        val names = readPlaylistNames(prefs)
        val canonical = findPlaylistName(names, cleanName)
        val editor = prefs.edit()
        val effectiveName: String
        if (canonical == null) {
            effectiveName = cleanName
            editor.putString(
                KEY_PLAYLIST_NAMES,
                encodeStringList(names + cleanName)
            )
        } else {
            effectiveName = canonical
        }
        val songs = readPlaylistSongs(prefs, effectiveName)
        if (path in songs) {
            // La lista pudo crearse en esta llamada; se
            // guarda igualmente para que exista.
            editor.apply()
            return@synchronized false
        }
        editor.putString(
            playlistSongsKey(effectiveName),
            encodeStringList(songs + path)
        )
        editor.apply()
        true
    }

    /** Quita una canción de una lista. Si la lista o la
     *  canción no están, no hace nada. */
    fun removeFromPlaylist(context: Context, name: String, path: String) {
        synchronized(lock) {
            val prefs = prefs(context)
            val canonical = findPlaylistName(
                readPlaylistNames(prefs), name.trim()
            ) ?: return
            val songs = readPlaylistSongs(prefs, canonical)
            if (path !in songs) return
            prefs.edit()
                .putString(
                    playlistSongsKey(canonical),
                    encodeStringList(songs - path)
                )
                .apply()
        }
    }

    private fun readPlaylistNames(prefs: SharedPreferences): List<String> =
        decodeStringList(prefs.getString(KEY_PLAYLIST_NAMES, null))

    private fun writePlaylistNames(
        prefs: SharedPreferences,
        names: List<String>
    ) {
        prefs.edit()
            .putString(KEY_PLAYLIST_NAMES, encodeStringList(names))
            .apply()
    }

    private fun readPlaylistSongs(
        prefs: SharedPreferences,
        canonicalName: String
    ): List<String> = decodeStringList(
        prefs.getString(playlistSongsKey(canonicalName), null)
    )

    /** Nombre tal como se creó, buscando sin distinguir
     *  mayúsculas; null si no existe. */
    private fun findPlaylistName(
        names: List<String>,
        name: String
    ): String? = names.firstOrNull { it.equals(name, ignoreCase = true) }

    /**
     * Clave de prefs para las canciones de una lista.
     * El nombre va en Base64 URL-safe sin relleno para
     * que cualquier carácter (/, saltos de línea,
     * acentos) quepa en una clave sin colisiones.
     */
    private fun playlistSongsKey(canonicalName: String): String {
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(canonicalName.toByteArray(Charsets.UTF_8))
        return KEY_PLAYLIST_SONGS_PREFIX + encoded
    }

    // ==================================================
    // Canciones favoritas
    // ==================================================

    /** True si la ruta está marcada como favorita. */
    fun isSongFavorite(context: Context, path: String): Boolean =
        synchronized(lock) {
            path.isNotBlank() && path in readFavorites(prefs(context))
        }

    /**
     * Marca/desmarca una canción como favorita y
     * devuelve el estado nuevo (true = quedó favorita).
     * Una ruta en blanco devuelve false sin guardar.
     */
    fun toggleSongFavorite(context: Context, path: String): Boolean =
        synchronized(lock) {
            if (path.isBlank()) return@synchronized false
            val prefs = prefs(context)
            val favorites = readFavorites(prefs)
            val nowFavorite = path !in favorites
            val updated = if (nowFavorite) {
                favorites + path
            } else {
                favorites - path
            }
            prefs.edit()
                .putString(KEY_FAVORITES, encodeStringList(updated))
                .apply()
            nowFavorite
        }

    /** Rutas favoritas, en orden en que se marcaron. */
    fun favoriteSongs(context: Context): List<String> =
        synchronized(lock) { readFavorites(prefs(context)) }

    private fun readFavorites(prefs: SharedPreferences): List<String> =
        decodeStringList(prefs.getString(KEY_FAVORITES, null))

    // ==================================================
    // Historial, conteo y estadísticas
    // ==================================================

    /**
     * Estadísticas de escucha: total de reproducciones
     * registradas, tiempo escuchado acumulado en ms,
     * artista más escuchado (null si aún no hay datos
     * con artista) y cuántas reproducciones suma ese
     * artista.
     */
    data class Stats(
        val totalPlays: Int,
        val listenedMs: Long,
        val topArtist: String?,
        val topArtistPlays: Int
    )

    /**
     * Registra una reproducción: la pone al frente del
     * historial con su marca de tiempo, suma 1 al
     * conteo de la ruta y guarda su artista (para el
     * artista top). Si la canción ya era la más
     * reciente del historial no se duplica la entrada
     * (solo se refresca su hora), pero el conteo sí
     * suma: se reprodujo otra vez. Un artista en
     * blanco no borra el artista ya conocido de la
     * ruta. Una ruta en blanco se ignora.
     */
    fun recordPlay(context: Context, path: String, artist: String) {
        if (path.isBlank()) return
        synchronized(lock) {
            val prefs = prefs(context)
            val now = System.currentTimeMillis()

            // Historial: entradas [ruta, timestamp],
            // reciente primero, sin duplicar consecutivo.
            // Al guardar se colapsa cualquier racha de la
            // misma canción seguida que ya viniera de
            // antes; el conteo de abajo suma igual, así
            // deduplicar la lista no pierde reproducciones.
            val history = readHistory(prefs).toMutableList()
            if (history.firstOrNull()?.first == path) {
                history[0] = path to now
            } else {
                history.add(0, path to now)
            }
            val trimmedHistory = dedupeConsecutiveBy(history) {
                it.first
            }.take(MAX_HISTORY_ENTRIES)

            // Conteo por ruta con su artista conocido. Un
            // artista «unknown» o tipo hash cuenta como
            // desconocido y no pisa el ya conocido.
            val counts = readPlayCounts(prefs).toMutableList()
            val index = counts.indexOfFirst { it.path == path }
            val cleanArtist = cleanMetadataValue(artist)
            if (index >= 0) {
                val previous = counts[index]
                counts[index] = previous.copy(
                    count = previous.count + 1,
                    artist = cleanArtist.ifEmpty {
                        cleanMetadataValue(previous.artist)
                    }
                )
            } else {
                counts.add(PlayCount(path, 1, cleanArtist))
            }

            prefs.edit()
                .putString(KEY_HISTORY, encodeHistory(trimmedHistory))
                .putString(KEY_PLAY_COUNTS, encodePlayCounts(counts))
                .apply()
        }
    }

    /**
     * Suma tiempo escuchado al acumulado. Valores
     * cero o negativos se ignoran.
     */
    fun addListenedMs(context: Context, ms: Long) {
        if (ms <= 0L) return
        synchronized(lock) {
            val prefs = prefs(context)
            val total = prefs.getLong(KEY_LISTENED_MS, 0L) + ms
            prefs.edit().putLong(KEY_LISTENED_MS, total).apply()
        }
    }

    /**
     * Rutas del historial, la más reciente primero,
     * hasta [limit], sin la misma canción repetida
     * seguida (también limpia rachas guardadas por
     * versiones anteriores). Limit <= 0 devuelve vacía.
     */
    fun history(context: Context, limit: Int = 100): List<String> {
        if (limit <= 0) return emptyList()
        return synchronized(lock) {
            dedupeConsecutiveHistory(
                readHistory(prefs(context)).map { it.first }
            ).take(limit)
        }
    }

    /**
     * Canciones más escuchadas como pares
     * (ruta, reproducciones), de mayor a menor conteo;
     * en empate, por ruta alfabética para que el orden
     * sea estable. Hasta [limit]; limit <= 0 -> vacía.
     */
    fun mostPlayed(
        context: Context,
        limit: Int = 50
    ): List<Pair<String, Int>> {
        if (limit <= 0) return emptyList()
        return synchronized(lock) {
            readPlayCounts(prefs(context))
                .sortedWith(
                    compareByDescending<PlayCount> { it.count }
                        .thenBy { it.path }
                )
                .take(limit)
                .map { it.path to it.count }
        }
    }

    /**
     * Estadísticas actuales. El total sale de sumar
     * los conteos por ruta y el artista top de sumar
     * los conteos por artista conocido (en empate,
     * el primero alfabético), así nunca se descuadran
     * entre sí.
     */
    fun stats(context: Context): Stats = synchronized(lock) {
        val prefs = prefs(context)
        val counts = readPlayCounts(prefs)
        // Artista top sin «unknown» ni códigos tipo hash
        // que pudieran venir guardados de antes.
        val top = topArtistFromCounts(
            counts.map { it.artist to it.count }
        )
        Stats(
            totalPlays = counts.sumOf { it.count },
            listenedMs = prefs.getLong(KEY_LISTENED_MS, 0L),
            topArtist = top?.first,
            topArtistPlays = top?.second ?: 0
        )
    }

    /** Entrada interna de conteo: ruta, veces, artista. */
    private data class PlayCount(
        val path: String,
        val count: Int,
        val artist: String
    )

    /** Historial guardado: lista de [ruta, timestamp]
     *  codificada con [encodeStringList] por entrada y
     *  otra vez por fuera, reciente primero. */
    private fun encodeHistory(entries: List<Pair<String, Long>>): String =
        encodeStringList(entries.map { (path, timestamp) ->
            encodeStringList(listOf(path, timestamp.toString()))
        })

    private fun readHistory(
        prefs: SharedPreferences
    ): List<Pair<String, Long>> =
        decodeStringList(prefs.getString(KEY_HISTORY, null))
            .mapNotNull { entry ->
                val fields = decodeStringList(entry)
                if (fields.size != 2 || fields[0].isBlank()) {
                    null
                } else {
                    val timestamp = fields[1].toLongOrNull()
                    if (timestamp == null) null
                    else fields[0] to timestamp
                }
            }

    /** Conteos guardados: lista de [ruta, conteo,
     *  artista] codificada igual que el historial. */
    private fun encodePlayCounts(entries: List<PlayCount>): String =
        encodeStringList(entries.map { entry ->
            encodeStringList(
                listOf(entry.path, entry.count.toString(), entry.artist)
            )
        })

    private fun readPlayCounts(
        prefs: SharedPreferences
    ): List<PlayCount> =
        decodeStringList(prefs.getString(KEY_PLAY_COUNTS, null))
            .mapNotNull { entry ->
                val fields = decodeStringList(entry)
                if (fields.size != 3 || fields[0].isBlank()) {
                    null
                } else {
                    val count = fields[1].toIntOrNull()
                    if (count == null || count <= 0) null
                    else PlayCount(fields[0], count, fields[2])
                }
            }

    // ==================================================
    // Cola guardada (reanudar reproducción)
    // ==================================================

    /**
     * Guarda la cola actual para reanudarla después:
     * rutas, nombres visibles en el mismo orden,
     * índice de la canción actual y posición en ms.
     * Sin rutas equivale a [clearQueue]. El índice se
     * ajusta al rango válido, la posición no baja de
     * 0 y los nombres se rellenan con "" o se recortan
     * hasta igualar el número de rutas.
     */
    fun saveQueue(
        context: Context,
        paths: List<String>,
        names: List<String>,
        index: Int,
        positionMs: Long,
        artist: String = "",
        album: String = "",
        durationMs: Long = 0L,
        commit: Boolean = false
    ) {
        synchronized(lock) {
            val prefs = prefs(context)
            if (paths.isEmpty()) {
                val edit = prefs.edit().remove(KEY_SAVED_QUEUE)
                if (commit) edit.commit() else edit.apply()
                return
            }
            val encoded = encodeQueue(
                SavedQueue(
                    paths, names, index, positionMs,
                    artist, album, durationMs
                )
            )
            val edit = prefs.edit()
                .putString(KEY_SAVED_QUEUE, encoded)
            // Al pasar a segundo plano se confirma en
            // disco: con apply(), si Android mata el
            // proceso enseguida, la cola podía no llegar
            // a guardarse y al volver no había qué pintar.
            if (commit) edit.commit() else edit.apply()
        }
    }

    /** Cola guardada, o null si no hay ninguna. */
    fun loadQueue(context: Context): SavedQueue? =
        synchronized(lock) {
            decodeQueue(prefs(context).getString(KEY_SAVED_QUEUE, null))
        }

    /** Olvida la cola guardada. */
    fun clearQueue(context: Context) {
        synchronized(lock) {
            prefs(context).edit().remove(KEY_SAVED_QUEUE).commit()
        }
    }
}

/**
 * Nombre sugerido para una lista nueva (v1.1.1): la base
 * si está libre y, si no, «base 2», «base 3»... La
 * comparación ignora mayúsculas, igual que MusicLibrary
 * al crear listas. Función pura, sin Android.
 */
internal fun suggestedPlaylistName(
    existing: List<String>, base: String
): String {
    val cleanBase = base.trim().ifEmpty { "Mi lista" }
    fun taken(name: String): Boolean = existing.any {
        it.trim().equals(name, ignoreCase = true)
    }
    if (!taken(cleanBase)) return cleanBase
    var number = 2
    while (taken("$cleanBase $number")) number++
    return "$cleanBase $number"
}
