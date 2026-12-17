package com.plumafiles.app

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.util.LruCache
import android.util.Size
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/**
 * Biblioteca de música (v1.1.0): el reproductor como app
 * aparte dentro de Pluma. Listas propias, favoritas, más
 * escuchadas, historial, navegar por artista y álbum y
 * estadísticas. Todo local, sin internet: las canciones
 * salen del índice de Android (MediaStore) y las listas
 * de MusicLibrary en preferencias.
 */
class MusicLibraryActivity : Activity() {

    private data class Song(
        val path: String, val title: String,
        val artist: String, val album: String,
        // Id de MediaStore para pedir la portada en
        // miniatura; null si la canción viene de una
        // lista y aún no se resolvió en el índice.
        val mediaId: Long? = null
    )

    /**
     * Detalle abierto (v1.1.2): tocar una lista —o un
     * artista/álbum— la abre como página con todas sus
     * canciones, en vez de desplegar un menú. Las listas
     * se releen en cada pintado (quitar una canción se
     * refleja al instante); artista/álbum llevan su
     * grupo ya calculado.
     */
    private data class Detail(
        val title: String,
        val subtitle: String,
        val playlistName: String?,
        val fixedSongs: List<Song>?
    )

    private var detail: Detail? = null
    private lateinit var headerTitle: TextView
    private lateinit var headerSubtitle: TextView

    private lateinit var pal: PromoPalette
    private lateinit var contentBox: LinearLayout
    private lateinit var tabsScroll: HorizontalScrollView
    private var songs: List<Song> = emptyList()
    private var loaded = false

    // Orden fijo y pestaña inicial (Listas) desde
    // MusicLibrary: nunca se ordenan ni se mueven.
    private val tabs = MusicLibrary.MUSIC_TABS
    private var tab = MusicLibrary.DEFAULT_MUSIC_TAB
    private val tabViews = mutableListOf<TextView>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Abrir Música siempre entra en Listas, aunque la
        // actividad se restaure o se reutilice la instancia.
        tab = MusicLibrary.DEFAULT_MUSIC_TAB
        L.init(this)
        pal = promoPalette(this)
        window.statusBarColor = pal.bgTop
        window.navigationBarColor = pal.bgBottom
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = promoBackground(this@MusicLibraryActivity, pal)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(20), dp(8))
        }
        val statusId = resources.getIdentifier(
            "status_bar_height", "dimen", "android"
        )
        val estimatedTop =
            if (statusId > 0) resources.getDimensionPixelSize(statusId)
            else dp(24)
        header.setPadding(
            header.paddingLeft, dp(10) + estimatedTop,
            header.paddingRight, header.paddingBottom
        )
        header.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(
                android.view.WindowInsets.Type.statusBars()
            ).top
            v.setPadding(v.paddingLeft, dp(10) + top, v.paddingRight, v.paddingBottom)
            insets
        }
        header.addView(FrameLayout(this).apply {
            contentDescription = L.t("Volver")
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            addView(PromoIconView(
                this@MusicLibraryActivity, PromoIcon.BACK, pal.text
            ).apply {
                layoutParams = FrameLayout.LayoutParams(dp(28), dp(28))
                    .apply { gravity = Gravity.CENTER }
            })
            setOnClickListener {
                // Con un detalle abierto, volver regresa a
                // la pestaña; sin detalle, sale de Música.
                if (detail != null) {
                    detail = null
                    renderContent()
                } else finish()
            }
        })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            headerTitle = TextView(this@MusicLibraryActivity).apply {
                text = L.t("Música")
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(pal.text)
            }
            addView(headerTitle)
            headerSubtitle = TextView(this@MusicLibraryActivity).apply {
                text = L.t("Listas, artistas, álbumes y más")
                textSize = 13f
                setTextColor(pal.accent)
            }
            addView(headerSubtitle)
        })
        root.addView(header)
        root.addView(tabsRow())
        contentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        root.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(contentBox)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        setContentView(root)
        applySafeSystemBars(lightBars = !pal.dark)
        root.requestApplyInsets()
        renderContent()
        Thread {
            val loadedSongs = loadSongs()
            runOnUiThread {
                songs = loadedSongs
                loaded = true
                renderContent()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        if (loaded) renderContent()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // Reabrir Música sobre la misma instancia también
        // entra en Listas, con el menú desde el inicio.
        tab = MusicLibrary.DEFAULT_MUSIC_TAB
        detail = null
        if (::tabsScroll.isInitialized) tabsScroll.scrollTo(0, 0)
        updateTabStyles()
        renderContent()
    }

    /**
     * Fila de pestañas creada UNA sola vez. Al tocar una
     * solo cambia su estilo en el sitio: no se recrea la
     * fila ni el HorizontalScrollView, así el orden no
     * cambia y el menú no se regresa solo al inicio
     * (v1.1.1; antes cada toque recreaba el scroll en 0
     * y la negrita de la seleccionada movía las demás).
     */
    private fun tabsRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        tabViews.clear()
        tabs.forEach { name ->
            val chip = TextView(this).apply {
                text = L.t(name)
                textSize = 14.5f
                gravity = Gravity.CENTER
                minHeight = dp(44)
                // Negrita siempre: si solo la seleccionada
                // la llevara, su ancho cambiaría al tocarla
                // y las demás pestañas se desplazarían.
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(10), dp(16), dp(10))
                isClickable = true
                // Sin foco: al ganar foco, el scroll
                // horizontal saltaría para mostrar la
                // pestaña tocada y el menú se movería solo.
                isFocusable = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener { selectTab(name) }
            }
            tabViews.add(chip)
            row.addView(chip)
        }
        updateTabStyles()
        tabsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        return tabsScroll
    }

    /** Pinta la pestaña seleccionada sin tocar el orden
     *  de la fila ni la posición del scroll horizontal. */
    private fun updateTabStyles() {
        tabs.forEachIndexed { index, name ->
            val chip = tabViews.getOrNull(index) ?: return@forEachIndexed
            val selected = tab == name
            chip.setTextColor(if (selected) pal.onAccent else pal.text)
            chip.background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(if (selected) pal.accent else pal.panel)
                setStroke(dp(1).coerceAtLeast(1), pal.panelStroke)
            }
            chip.contentDescription = L.t(name) +
                if (selected) L.t(", seleccionado") else ""
        }
    }

    private fun selectTab(name: String) {
        if (name !in tabs) return
        tab = name
        detail = null
        updateTabStyles()
        renderContent()
    }

    private fun loadSongs(): List<Song> {
        val out = mutableListOf<Song>()
        runCatching {
            val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM
            )
            contentResolver.query(
                uri, projection, null, null,
                MediaStore.Audio.Media.TITLE + " COLLATE NOCASE"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val path = cursor.getString(1) ?: continue
                    if (!File(path).isFile) continue
                    // Normaliza artista/álbum: vacío,
                    // «unknown»/«<unknown>» y códigos tipo
                    // hash quedan desconocidos, usando la
                    // carpeta (Artista/Álbum) si se puede.
                    val meta = MusicLibrary.normalizeSongMetadata(
                        path,
                        cursor.getString(3),
                        cursor.getString(4)
                    )
                    out.add(
                        Song(
                            path = path,
                            title = cursor.getString(2)
                                ?.takeIf { it.isNotBlank() }
                                ?: File(path).name
                                    .substringBeforeLast('.'),
                            artist = meta.artist,
                            album = meta.album,
                            mediaId = cursor.getLong(0)
                        )
                    )
                }
            }
        }
        return out
    }

    private fun songByPath(path: String): Song =
        songs.firstOrNull { it.path == path } ?: run {
            // Sin índice todavía: artista/álbum desde la
            // carpeta, o desconocidos si no se puede.
            val meta = MusicLibrary.normalizeSongMetadata(
                path, null, null
            )
            Song(
                path,
                File(path).name.substringBeforeLast('.'),
                meta.artist,
                meta.album
            )
        }

    private fun playList(list: List<Song>, index: Int) {
        val existing = list.filter { File(it.path).isFile }
        if (existing.isEmpty()) {
            toast(L.t("Esas canciones ya no están en el teléfono"))
            return
        }
        val start = existing.indexOfFirst {
            it.path == list.getOrNull(index)?.path
        }.coerceAtLeast(0)
        runCatching {
            MusicEngine.playQueue(
                this, existing.map { it.path },
                existing.map { File(it.path).name }, start
            )
        }.onFailure {
            toast(L.t("No se pudo reproducir"))
            return
        }
        openScreenSafely(
            L.t("Música"),
            L.t("La canción suena, pero no se pudo abrir el reproductor")
        ) { Intent(this, MusicActivity::class.java) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (detail != null) {
            detail = null
            renderContent()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun renderContent() {
        if (!::contentBox.isInitialized) return
        contentBox.removeAllViews()
        // Encabezado y pestañas según haya detalle abierto:
        // la lista abierta se lee como página propia.
        val open = detail
        if (::tabsScroll.isInitialized) {
            tabsScroll.visibility =
                if (open == null) View.VISIBLE else View.GONE
        }
        if (::headerTitle.isInitialized) {
            headerTitle.text =
                open?.title ?: L.t("Música")
            headerSubtitle.text = open?.subtitle
                ?: L.t("Listas, artistas, álbumes y más")
        }
        if (open != null) {
            renderDetail(open)
            return
        }
        if (!loaded && tab in setOf("Artistas", "Álbumes")) {
            contentBox.addView(emptyText(L.t("Cargando tu música…")))
            return
        }
        when (tab) {
            "Listas" -> renderPlaylists()
            "Favoritas" -> renderSongList(
                MusicLibrary.favoriteSongs(this).map { songByPath(it) },
                L.t("Aún no tienes canciones favoritas. Marca el corazón en el reproductor.")
            )
            "Más escuchadas" -> renderMostPlayed()
            "Historial" -> renderSongList(
                MusicLibrary.history(this).map { songByPath(it) },
                L.t("Todavía no has escuchado nada aquí.")
            )
            "Artistas" -> renderGroups(artists = true)
            "Álbumes" -> renderGroups(artists = false)
            "Estadísticas" -> renderStats()
        }
    }

    private fun emptyText(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(pal.muted)
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(40), dp(24), dp(40))
    }

    /**
     * Caja de portada en miniatura (v1.1.2): la carátula
     * de la canción a la izquierda si trae; si no, el
     * icono de nota de Pluma sobre fondo turquesa suave.
     * La imagen se pide en segundo plano con caché
     * ([SongArtwork]) y aparece al llegar.
     */
    private fun artworkBox(
        song: Song?, fallback: PromoIcon = PromoIcon.MUSIC
    ): View {
        val box = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
                .apply { marginEnd = dp(14) }
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(if (pal.dark) 46 else 30,
                    Color.red(pal.accent), Color.green(pal.accent),
                    Color.blue(pal.accent)))
            }
            promoRoundedClip(12)
        }
        box.addView(PromoIconView(this, fallback, pal.accent).apply {
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26))
                .apply { gravity = Gravity.CENTER }
        })
        if (song != null) {
            val image = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                visibility = View.GONE
                contentDescription = null
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            box.addView(image)
            SongArtwork.load(this, song.path, song.mediaId, image)
        }
        return box
    }

    /** Caja con icono promo, sin portada (Nueva lista). */
    private fun iconBox(icon: PromoIcon): View = artworkBox(null, icon)

    /**
     * Fila de sección. Sin icono de avance a la derecha:
     * el triángulo de «siguiente» parecía un play que
     * sobraba (Artistas, Álbumes y Listas, v1.1.2; en
     * Estadísticas ya se quitó en v1.1.1). Con
     * [interactive] en false es solo informativa, sin clic.
     * [leading] es la portada o icono de la izquierda.
     */
    private fun sectionRow(
        title: String,
        subtitle: String,
        interactive: Boolean = true,
        leading: View? = null,
        action: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(pal.panel)
                setStroke(dp(1).coerceAtLeast(1), pal.panelStroke)
            }
            setPadding(dp(14), dp(12), dp(16), dp(12))
            isClickable = interactive
            isFocusable = interactive
            contentDescription = "$title, $subtitle"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            // Ojo: setOnClickListener reactivaría el clic,
            // así que en filas informativas ni se pone.
            if (interactive) setOnClickListener { action() }
        }
        if (leading != null) row.addView(leading)
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            addView(TextView(this@MusicLibraryActivity).apply {
                text = title
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(pal.text)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (subtitle.isNotEmpty()) {
                addView(TextView(this@MusicLibraryActivity).apply {
                    text = subtitle
                    textSize = 13f
                    setTextColor(pal.muted)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
        })
        return row
    }

    private fun renderPlaylists() {
        contentBox.addView(sectionRow(
            L.t("Nueva lista"), L.t("Crea una lista de reproducción"),
            leading = iconBox(PromoIcon.PLUS)
        ) { showPlaylistNameDialog(null) })
        val names = MusicLibrary.playlistNames(this)
        if (names.isEmpty()) {
            contentBox.addView(emptyText(
                L.t("Aún no tienes listas. Crea una y añade canciones desde su menú.")
            ))
            return
        }
        names.forEach { name ->
            val paths = MusicLibrary.playlistSongs(this, name)
            val count = paths.size
            // Tocar abre la lista con sus canciones
            // (v1.1.2); el menú va con toque largo.
            val row = sectionRow(
                name,
                if (count == 1) L.t("1 canción")
                else L.t("{0} canciones", count),
                leading = artworkBox(
                    paths.firstOrNull()?.let { songByPath(it) },
                    PromoIcon.LIST
                )
            ) { openPlaylist(name) }
            row.setOnLongClickListener {
                val options =
                    mutableListOf<Pair<String, () -> Unit>>()
                if (count > 0) {
                    options.add(L.t("Reproducir todo") to {
                        playList(
                            paths.map { songByPath(it) }, 0
                        )
                    })
                }
                options.add(L.t("Abrir") to { openPlaylist(name) })
                options.add(L.t("Renombrar") to {
                    showPlaylistNameDialog(name)
                })
                options.add(L.t("Borrar lista") to {
                    MusicLibrary.deletePlaylist(this, name)
                    renderContent()
                })
                showPlumaMenu(
                    title = name,
                    subtitle = if (count == 1) L.t("1 canción")
                    else L.t("{0} canciones", count),
                    fallbackIcon = PromoIcon.LIST,
                    options = options
                )
                true
            }
            contentBox.addView(row)
        }
    }

    /** Abre la lista como página con todas sus canciones
     *  (v1.1.2), también si está vacía. */
    private fun openPlaylist(name: String) {
        val count = MusicLibrary.playlistSongs(this, name).size
        detail = Detail(
            title = name,
            subtitle = if (count == 1) L.t("1 canción")
            else L.t("{0} canciones", count),
            playlistName = name,
            fixedSongs = null
        )
        renderContent()
    }

    /**
     * Página de una lista/artista/álbum abierto: botón
     * «Reproducir todo» degradado y cada canción con su
     * portada en miniatura; tocar una la reproduce con la
     * cola de la página y el toque largo abre su menú
     * (en una lista, también quitarla de ella).
     */
    private fun renderDetail(open: Detail) {
        val list = open.playlistName?.let { name ->
            MusicLibrary.playlistSongs(this, name)
                .map { songByPath(it) }
        } ?: open.fixedSongs.orEmpty()
        // El subtítulo del encabezado sigue al conteo real
        // si se quitó alguna canción estando dentro.
        if (::headerSubtitle.isInitialized) {
            headerSubtitle.text =
                if (list.size == 1) L.t("1 canción")
                else L.t("{0} canciones", list.size)
        }
        if (list.isEmpty()) {
            contentBox.addView(emptyText(
                L.t("Esta lista está vacía. Añade canciones con el botón + del reproductor.")
            ))
            return
        }
        val playAll = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = promoGradientButton(
                this@MusicLibraryActivity, pal
            )
            setPadding(dp(20), dp(14), dp(20), dp(14))
            isClickable = true
            isFocusable = true
            contentDescription = L.t("Reproducir todo")
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
            setOnClickListener { playList(list, 0) }
        }
        playAll.addView(
            PromoIconView(this, PromoIcon.PLAY, pal.onAccent).apply {
                layoutParams =
                    LinearLayout.LayoutParams(dp(22), dp(22))
                        .apply { marginEnd = dp(10) }
            }
        )
        playAll.addView(TextView(this).apply {
            text = L.t("Reproducir todo")
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.onAccent)
        })
        contentBox.addView(playAll)
        list.forEachIndexed { index, song ->
            contentBox.addView(songRow(
                song, null, playlistName = open.playlistName
            ) { playList(list, index) })
        }
    }

    /**
     * Crear/renombrar lista en hoja promo (v1.1.2), sin
     * diálogo gris: nombre sugerido seleccionado al crear
     * y validación sin cerrar la hoja.
     */
    private fun showPlaylistNameDialog(existing: String?) {
        val names = MusicLibrary.playlistNames(this)
        showPlumaNameSheet(
            title = if (existing == null) L.t("Nueva lista")
            else L.t("Renombrar lista"),
            initial = existing ?: suggestedPlaylistName(
                names, L.t("Mi lista")
            ),
            hint = L.t("Nombre de la lista"),
            positiveLabel = if (existing == null) {
                L.t("Crear lista")
            } else L.t("Guardar"),
            errorFor = { name ->
                when {
                    name.isEmpty() -> L.t(
                        "Escribe un nombre para la lista"
                    )
                    names.any {
                        !it.equals(existing, ignoreCase = true) &&
                            it.equals(name, ignoreCase = true)
                    } -> L.t("Ya hay una lista con ese nombre")
                    else -> null
                }
            }
        ) { name ->
            val ok = if (existing == null) {
                MusicLibrary.createPlaylist(this, name)
            } else {
                MusicLibrary.renamePlaylist(this, existing, name)
            }
            if (!ok) toast(L.t("Ya hay una lista con ese nombre"))
            renderContent()
        }
    }

    private fun renderSongList(list: List<Song>, empty: String) {
        if (list.isEmpty()) {
            contentBox.addView(emptyText(empty))
            return
        }
        list.forEachIndexed { index, song ->
            contentBox.addView(songRow(song, null) {
                playList(list, index)
            })
        }
    }

    private fun renderMostPlayed() {
        val top = MusicLibrary.mostPlayed(this)
        if (top.isEmpty()) {
            contentBox.addView(emptyText(
                L.t("Escucha música y aquí saldrán tus favoritas de verdad.")
            ))
            return
        }
        val list = top.map { songByPath(it.first) }
        top.forEachIndexed { index, (path, count) ->
            val song = songByPath(path)
            contentBox.addView(songRow(
                song,
                if (count == 1) L.t("1 vez")
                else L.t("{0} veces", count)
            ) { playList(list, index) })
        }
    }

    private fun renderGroups(artists: Boolean) {
        // Agrupación normalizada: lo desconocido no forma
        // un mega-grupo (se separa por álbum/artista) y
        // los álbumes homónimos de artistas distintos no
        // se mezclan. El subtítulo dice con qué se separa.
        val groups = if (artists) {
            MusicLibrary.groupSongsByArtist(
                songs, { it.artist }, { it.album },
                L.t("Artista desconocido")
            )
        } else {
            MusicLibrary.groupSongsByAlbum(
                songs, { it.artist }, { it.album },
                L.t("Álbum desconocido")
            )
        }
        if (groups.isEmpty()) {
            contentBox.addView(emptyText(
                L.t("No se encontró música en el teléfono.")
            ))
            return
        }
        groups.forEach { group ->
            val count = if (group.songs.size == 1) {
                L.t("1 canción")
            } else {
                L.t("{0} canciones", group.songs.size)
            }
            val subtitle = listOf(group.subtitle, count)
                .filter { it.isNotEmpty() }
                .joinToString(" · ")
            // Tocar abre el artista/álbum con sus
            // canciones, igual que una lista (v1.1.2),
            // con la portada de la primera canción.
            contentBox.addView(sectionRow(
                group.title, subtitle,
                leading = artworkBox(group.songs.firstOrNull())
            ) {
                detail = Detail(
                    title = group.title,
                    subtitle = subtitle,
                    playlistName = null,
                    fixedSongs = group.songs
                )
                renderContent()
            })
        }
    }

    private fun renderStats() {
        val stats = MusicLibrary.stats(this)
        val hours = stats.listenedMs / 3_600_000
        val minutes = (stats.listenedMs % 3_600_000) / 60_000
        val listened = when {
            hours > 0 -> L.t("{0} h {1} min", hours, minutes)
            minutes > 0 -> L.t("{0} min", minutes)
            else -> L.t("Menos de un minuto")
        }
        contentBox.addView(sectionRow(
            L.t("Canciones reproducidas"),
            stats.totalPlays.toString(),
            interactive = false
        ) {})
        contentBox.addView(sectionRow(
            L.t("Tiempo escuchado"), listened,
            interactive = false
        ) {})
        contentBox.addView(sectionRow(
            L.t("Artista más escuchado"),
            stats.topArtist?.let {
                "$it · " + if (stats.topArtistPlays == 1) {
                    L.t("1 vez")
                } else L.t("{0} veces", stats.topArtistPlays)
            } ?: L.t("Todavía ninguno"),
            interactive = false
        ) {})
        contentBox.addView(sectionRow(
            L.t("Canciones en el teléfono"), songs.size.toString(),
            interactive = false
        ) {})
        contentBox.addView(sectionRow(
            L.t("Listas propias"),
            MusicLibrary.playlistNames(this).size.toString(),
            interactive = false
        ) {})
    }

    private fun songRow(
        song: Song, extra: String?,
        playlistName: String? = null,
        action: () -> Unit
    ): View {
        val subtitle = listOf(
            song.artist.ifEmpty { L.t("Artista desconocido") },
            song.album.ifEmpty { L.t("Álbum desconocido") },
            extra ?: ""
        ).filter { it.isNotEmpty() }.joinToString(" · ")
        val row = sectionRow(
            song.title, subtitle,
            leading = artworkBox(song),
            action = action
        )
        row.setOnLongClickListener {
            showSongMenu(song, playlistName = playlistName) {
                renderContent()
            }
            true
        }
        return row
    }

    private fun showSongMenu(
        song: Song, playlistName: String?, onChanged: () -> Unit
    ) {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        options.add(L.t("Reproducir") to { playList(listOf(song), 0) })
        val fav = MusicLibrary.isSongFavorite(this, song.path)
        options.add(
            (if (fav) L.t("Quitar de favoritas")
            else L.t("Marcar como favorita")) to {
                MusicLibrary.toggleSongFavorite(this, song.path)
                onChanged()
            }
        )
        options.add(L.t("Añadir a una lista") to {
            showAddToPlaylist(song)
        })
        if (playlistName != null) {
            options.add(L.t("Quitar de esta lista") to {
                MusicLibrary.removeFromPlaylist(
                    this, playlistName, song.path
                )
                onChanged()
            })
        }
        showPlumaMenu(
            title = song.title,
            subtitle = song.artist.ifEmpty {
                L.t("Artista desconocido")
            },
            fallbackIcon = PromoIcon.MUSIC,
            options = options
        )
    }

    private fun showAddToPlaylist(song: Song) {
        val names = MusicLibrary.playlistNames(this)
        val options = mutableListOf<Pair<String, () -> Unit>>()
        names.forEach { name ->
            options.add(name to {
                val added = MusicLibrary.addToPlaylist(
                    this, name, song.path
                )
                toast(
                    if (added) L.t("Añadida a «{0}»", name)
                    else L.t("Ya estaba en «{0}»", name)
                )
            })
        }
        options.add(L.t("Nueva lista…") to {
            showPlumaNameSheet(
                title = L.t("Nueva lista"),
                subtitle = L.t(
                    "Se añadirá «{0}» a la lista nueva.",
                    song.title
                ),
                initial = suggestedPlaylistName(
                    names, L.t("Mi lista")
                ),
                hint = L.t("Nombre de la lista"),
                positiveLabel = L.t("Crear y añadir"),
                errorFor = { name ->
                    when {
                        name.isEmpty() -> L.t(
                            "Escribe un nombre para la lista"
                        )
                        names.any {
                            it.equals(name, ignoreCase = true)
                        } -> L.t(
                            "Ya hay una lista con ese nombre"
                        )
                        else -> null
                    }
                }
            ) { name ->
                MusicLibrary.addToPlaylist(this, name, song.path)
                toast(L.t("Añadida a «{0}»", name))
                renderContent()
            }
        })
        showPlumaMenu(
            title = L.t("Añadir a una lista"),
            subtitle = song.title,
            fallbackIcon = PromoIcon.LIST,
            options = options
        )
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

/**
 * Portadas en miniatura para las filas de Música
 * (v1.1.2). Primero la miniatura que Android ya tiene
 * en MediaStore (loadThumbnail sobre la canción, que
 * devuelve su carátula); si la canción no está indexada
 * o no trae, la incrustada del archivo con
 * MediaMetadataRetriever, y en último caso un
 * cover.jpg/folder.jpg de su carpeta. Todo en segundo
 * plano con caché en memoria acotada y fallos
 * recordados: una canción sin portada no se reintenta
 * en cada pintado y queda el icono de nota.
 */
internal object SongArtwork {

    private const val TARGET_PX = 192

    private val cache = object : LruCache<String, Bitmap>(4096) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val failures = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(3) { runnable ->
        Thread(runnable, "pluma-portadas").apply { isDaemon = true }
    }

    fun load(
        context: Context, path: String,
        mediaId: Long?, target: ImageView
    ) {
        target.tag = path
        cache.get(path)?.let { cached ->
            target.setImageBitmap(cached)
            target.visibility = View.VISIBLE
            return
        }
        synchronized(failures) {
            if (path in failures) return
        }
        val appContext = context.applicationContext
        pool.execute {
            val bmp = runCatching {
                decode(appContext, path, mediaId)
            }.getOrNull()
            if (bmp != null) {
                cache.put(path, bmp)
            } else {
                synchronized(failures) {
                    if (failures.size > 4096) failures.clear()
                    failures.add(path)
                }
            }
            if (bmp != null) {
                target.post {
                    // La fila pudo reciclarse a otra canción
                    // mientras se decodificaba.
                    if (target.tag == path) {
                        target.setImageBitmap(bmp)
                        target.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun decode(
        context: Context, path: String, mediaId: Long?
    ): Bitmap? {
        val resolver = context.contentResolver
        val id = mediaId ?: runCatching {
            resolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID),
                MediaStore.Audio.Media.DATA + " = ?",
                arrayOf(path), null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0)
                else null
            }
        }.getOrNull()
        if (id != null) {
            val uri = ContentUris.withAppendedId(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id
            )
            runCatching {
                resolver.loadThumbnail(
                    uri, Size(TARGET_PX, TARGET_PX), null
                )
            }.getOrNull()?.let { return it }
        }
        // Sin índice o sin carátula en MediaStore: la
        // incrustada en el archivo (FLAC/MP3), muestreada.
        val embedded = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(path)
                retriever.embeddedPicture
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
        if (embedded != null && embedded.isNotEmpty()) {
            val bounds = BitmapFactory.Options()
                .apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(
                embedded, 0, embedded.size, bounds
            )
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= TARGET_PX &&
                bounds.outHeight / (sample * 2) >= TARGET_PX
            ) sample *= 2
            BitmapFactory.decodeByteArray(
                embedded, 0, embedded.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )?.let { return it }
        }
        // Último recurso: portada suelta en la carpeta.
        val parent = File(path).parentFile ?: return null
        for (name in listOf(
            "cover.jpg", "folder.jpg", "front.jpg",
            "cover.png", "folder.png"
        )) {
            val file = File(parent, name)
            if (!file.isFile) continue
            val bounds = BitmapFactory.Options()
                .apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0) continue
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= TARGET_PX &&
                bounds.outHeight / (sample * 2) >= TARGET_PX
            ) sample *= 2
            BitmapFactory.decodeFile(
                file.path,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )?.let { return it }
        }
        return null
    }
}
