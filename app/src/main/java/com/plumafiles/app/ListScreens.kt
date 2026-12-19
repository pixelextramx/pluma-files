package com.plumafiles.app

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import uniffi.pluma_core.listArchive
import uniffi.pluma_core.listDir
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Zona Listas/álbumes/pestañas, extraída de MainActivity en
 * v0.3.22 (arquitectura por zonas, tercera entrega). Son
 * funciones de extensión sobre MainActivity: mismo estado,
 * misma lógica y mismo aspecto; solo cambia dónde vive el
 * código, para que un arreglo aquí no toque las acciones de
 * archivo ni los comprimidos ni al revés. Aquí viven las
 * pestañas por carpeta, los álbumes de Imágenes/Videos, las
 * filas y la cuadrícula con sus miniaturas, el encabezado
 * de lista con migas de pan, la carga de listas y la
 * posición recordada (ancla de scroll). Los adaptadores de
 * filas y álbumes son clases propias que reciben la
 * actividad, porque una clase interna no puede vivir en una
 * función de extensión.
 */

internal fun Item.isThumbnail(): Boolean = Catalog.isThumbnail(this)

/**
 * Relleno derecho que lista/cuadrícula/álbumes reservan
 * para la barra de desplazamiento rápido (v1.1.1): el
 * pulgar y su franja táctil viven solo en ese espacio, así
 * la barra nunca tapa el ⋮ de las filas ni la última
 * columna. La vista de la barra ocupa todo el ancho para
 * que su burbuja de fecha quepa dentro de la pantalla.
 */
private fun MainActivity.fastScrollReservePx(): Int =
    kotlin.math.ceil(
        FastScrollMath.RESERVED_DP * resources.displayMetrics.density
    ).toInt()

/**
 * Alto exacto en px para [lines] líneas de texto de [sp]:
 * las filas reservan siempre el mismo alto para nombre y
 * subtítulo (con la escala de fuente del teléfono), así un
 * nombre largo se recorta con ellipsis dentro de su caja y
 * nunca se encima con el tamaño/fecha de abajo, y todas las
 * celdas de la cuadrícula miden lo mismo.
 */
private fun MainActivity.textLinesHeightPx(sp: Float, lines: Int): Int =
    kotlin.math.ceil(
        sp * resources.configuration.fontScale *
            resources.displayMetrics.density * 1.35f
    ).toInt() * lines

/** Sin ocultos salvo ajuste (v0.3.18): Recientes, Grandes
 *  y búsqueda global salen del índice completo. */
internal fun MainActivity.visibleItems(list: List<Item>): List<Item> =
    Catalog.visible(list, showHidden, rootPath)

internal fun MainActivity.scanCount(cat: Category, cache: List<Item>): Int =
    Catalog.scanCount(cat, cache, rootPath, showHidden)

internal fun MainActivity.queryMediaCategory(cat: Category): List<Item>? =
    Catalog.queryMediaCategory(
        contentResolver, cat, rootPath, trashPath, sortMode,
        mediaUriByPath, mediaUriMiss, showHidden
    )

internal fun MainActivity.scanCategoryList(cat: Category, cache: List<Item>): List<Item> =
    Catalog.scanCategoryList(cat, cache, rootPath, showHidden)

internal fun MainActivity.isTabbedCategory(screen: Screen): Boolean =
    screen.kind == Kind.CATEGORY &&
        screen.title in setOf("Imágenes", "Videos", "Audio")

private fun MainActivity.folderTabs(all: List<Item>): List<FolderTab> =
    Catalog.folderTabs(all, rootPath)

private fun MainActivity.filteredCategoryItems(screen: Screen, all: List<Item>): List<Item> {
    if (!isTabbedCategory(screen)) return all
    // Álbum abierto (v0.3.1): manda el álbum. Si su carpeta
    // desapareció o ya no quedan favoritos, la lista queda
    // vacía con su aviso, nunca se rellena con todo bajo el
    // título del álbum.
    if (albumsMode(screen.title) && albumOpenCategory == screen.title) {
        return when (val open = albumOpen) {
            null, albumAllKey -> all
            albumFavKey -> synchronized(favoritesLock) {
                all.filter { it.path in favorites }
            }
            else -> all.filter { it.parentPath == open }
        }
    }
    if (activeFolderTabCategory != screen.title) return all
    val tab = activeFolderTab ?: return all
    val visible = all.filter { it.parentPath == tab }
    if (visible.isEmpty() && all.isNotEmpty()) {
        activeFolderTab = null
        return all
    }
    return visible
}

internal fun MainActivity.folderTabsBar(screen: Screen): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(4))
    }
    val scroll = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }
    currentTabsRow = row
    currentTabsScroll = scroll
    currentTabsScreen = screen
    buildFolderTabs(screen)
    return scroll
}

/** Pinta «Todo» + carpetas con su conteo. Se repinta al cargar,
 *  al reconciliar el escaneo y al auto-actualizarse, conservando
 *  la posición de desplazamiento de la fila. */
private fun MainActivity.buildFolderTabs(screen: Screen) {
    val row = currentTabsRow ?: return
    if (currentTabsScreen != screen || !isTabbedCategory(screen)) return
    val scrollX = currentTabsScroll?.scrollX ?: 0
    row.removeAllViews()
    val all = if (allItemsScreen == screen) allItems else emptyList()
    fun chip(label: String, parent: String?) {
        val active = activeFolderTabCategory == screen.title &&
            activeFolderTab == parent
        row.addView(TextView(this).apply {
            text = label
            textSize = 14f
            typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(
                if (active) Color.WHITE
                else if (pal.dark) Color.rgb(148, 184, 224) else pal.accent
            )
            background = promoPill(context, promoPalette(context), active)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            minHeight = dp(44)
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = a11yLabelFor(label) +
                if (active) L.t(", seleccionado") else ""
            isClickable = true
            setOnClickListener { selectFolderTab(screen, parent) }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        })
    }
    chip(L.t("Todo · {0}", if (all.isNotEmpty()) all.size else mediaCounts[screen.title] ?: 0), null)
    folderTabs(all).forEach { tab ->
        chip("${tab.label} · ${tab.count}", tab.parent)
    }
    currentTabsScroll?.post { currentTabsScroll?.scrollTo(scrollX, 0) }
}

/** Cambiar de pestaña filtra en el sitio, sin recargar: orden y
 *  vista lista/cuadrícula se conservan y la lista arranca arriba
 *  de la carpeta elegida. */
private fun MainActivity.selectFolderTab(screen: Screen, parent: String?) {
    if (activeFolderTabCategory == screen.title &&
        activeFolderTab == parent
    ) return
    activeFolderTab = parent
    activeFolderTabCategory = screen.title
    selection.clear()
    val oldItems = items
    val visible = filteredCategoryItems(screen, allItems)
    items = visible
    itemsScreen = screen
    itemsCount = visible.size
    val adapter = currentAdapter
    val list = currentListView
    if (adapter != null && list != null) {
        applyListDiff(adapter, list, itemRows(oldItems), itemRows(visible))
    } else adapter?.notifyDataSetChanged()
    subtitleView?.text = L.t("{0} elementos", visible.size)
    currentStatusView?.let {
        it.text = if (visible.isEmpty()) L.t("No hay archivos en esta carpeta") else ""
        it.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
    }
    currentListView?.setSelection(0)
    // La identidad del ancla sigue a la pestaña; cambiar de
    // pestaña arranca arriba a propósito (v0.2.7), así que
    // no se restaura una posición vieja de esa carpeta.
    currentListKey = screenListKey(screen)
    savedAnchors.remove(currentListKey)
    buildFolderTabs(screen)
}


// ---------- Álbumes en Imágenes y Videos (v0.3.1) ----------
// Como la galería que mostró Kevin: al entrar, cuadrícula de
// 3 columnas con un álbum por carpeta (portada = archivo más
// reciente de la carpeta, nombre y conteo debajo). Primero
// «Todas»/«Todos» con el total y, si hay favoritos de ese
// tipo, «Favoritos» justo después. Sin álbum Papelera (ya
// está en Inicio). Orden de carpetas: actividad reciente
// primero (portada más nueva arriba); empate por conteo y
// luego nombre. Nombres repetidos con sufijo corto de la
// carpeta padre, igual que las pestañas, sin rutas en
// pantalla. La elección Álbumes/Lista se recuerda por
// categoría (Imágenes y Videos por separado).


internal fun MainActivity.isAlbumCategory(screen: Screen): Boolean =
    screen.kind == Kind.CATEGORY &&
        screen.title in setOf("Imágenes", "Videos")

internal fun MainActivity.albumsMode(title: String): Boolean =
    prefs.getBoolean("albums_$title", true)

internal fun MainActivity.isAlbumsGrid(screen: Screen): Boolean =
    isAlbumCategory(screen) && albumsMode(screen.title) &&
        albumOpen == null

private fun MainActivity.albumAllLabel(title: String): String =
    if (title == "Videos") L.t("Todos") else L.t("Todas")

private fun MainActivity.computeAlbums(screen: Screen, all: List<Item>): List<Album> {
    val favs = synchronized(favoritesLock) { favorites.toSet() }
    return Catalog.computeAlbums(
        screen.title, all, favs, albumAllKey, albumFavKey, rootPath
    )
}

/** Fila «Álbumes | Todas/Todos en lista»
 *  con un álbum abierto): la elección se guarda por categoría
 *  y se recuerda entre aperturas. */
internal fun MainActivity.albumsToggleBar(screen: Screen): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(4))
    }
    fun chip(label: String, active: Boolean, action: () -> Unit) {
        row.addView(TextView(this).apply {
            text = label
            textSize = 14f
            typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(
                if (active) Color.WHITE
                else if (pal.dark) Color.rgb(148, 184, 224) else pal.accent
            )
            background = promoPill(context, promoPalette(context), active)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            minHeight = dp(44)
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = a11yLabelFor(label) +
                if (active) L.t(", seleccionado") else ""
            isClickable = true
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        })
    }
    val mode = albumsMode(screen.title)
    // Una sola pastilla «Álbumes» (v1.0.5): con un álbum
    // abierto, tocarla regresa a la cuadrícula.
    chip(L.t("Álbumes"), mode) {
        if (!mode) setAlbumsMode(screen, true)
        else if (albumOpen != null) closeAlbum()
    }
    chip(L.t("{0} en lista", albumAllLabel(screen.title)), !mode) {
        if (mode) setAlbumsMode(screen, false)
    }
    return HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }
}

private fun MainActivity.setAlbumsMode(screen: Screen, on: Boolean) {
    try {
        prefs.edit().putBoolean("albums_" + screen.title, on).apply()
        albumOpen = null
        albumOpenCategory = null
        albumOpenLabel = null
        activeFolderTab = null
        activeFolderTabCategory = screen.title
        selection.clear()
        render()
    } catch (e: Throwable) {
        toast(L.t("No se pudo cambiar la vista"))
    }
}

private fun MainActivity.openAlbum(screen: Screen, album: Album) {
    try {
        albumOpen = album.key
        albumOpenCategory = screen.title
        albumOpenLabel = album.label
        // Álbum de carpeta = pestaña activa: búsqueda local,
        // selección, visor y reproductor (con su cola) trabajan
        // sobre la lista del álbum sin código aparte.
        activeFolderTab =
            if (album.key == albumAllKey || album.key == albumFavKey) null
            else album.key
        activeFolderTabCategory = screen.title
        selection.clear()
        if (allItemsScreen == screen && allItems.isNotEmpty()) {
            items = filteredCategoryItems(screen, allItems)
            itemsScreen = screen
            itemsCount = items.size
        }
        render()
    } catch (e: Throwable) {
        toast(L.t("No se pudo abrir el álbum «{0}»", album.label))
    }
}

internal fun MainActivity.closeAlbum() {
    albumOpen = null
    albumOpenCategory = null
    albumOpenLabel = null
    activeFolderTab = null
    selection.clear()
    render()
}

/** Cuadrícula de álbumes (3 columnas). Carga igual que la
 *  lista: MediaStore al instante y reconciliación Rust en su
 *  sitio vía updateVisibleList. */
internal fun MainActivity.albumsBody(screen: Screen): View {
    val frame = FrameLayout(this)
    val adapter = AlbumAdapter(this, screen)
    val grid = GridView(this).apply {
        numColumns = 3
        // Derecha: espacio reservado para la barra rápida.
        setPadding(dp(12), dp(10), fastScrollReservePx(), dp(12))
        clipToPadding = false
        // La barra rápida sustituye a la del sistema.
        isVerticalScrollBarEnabled = false
        verticalSpacing = dp(8)
        horizontalSpacing = dp(8)
    }
    grid.adapter = adapter
    grid.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
        albums.getOrNull(pos)?.let { openAlbum(screen, it) }
    }
    frame.addView(grid, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    ))
    val status = TextView(this).apply {
        textSize = 15f
        setTextColor(pal.muted)
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(24), dp(24), dp(24))
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        )
    }
    frame.addView(status)
    // Barra rápida también en álbumes (v1.1.0). Ocupa todo
    // el ancho para que la burbuja quepa; solo captura la
    // franja derecha reservada en el relleno de la cuadrícula.
    val fastBar = FastScrollBar(this).apply {
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        contentDescription =
            L.t("Barra de desplazamiento rápido")
        onScrub = { fraction, dragging ->
            if (albums.isNotEmpty()) {
                val index = FastScrollMath.indexForFraction(
                    albums.size, fraction
                )
                grid.setSelection(index)
                bubbleText = if (dragging) {
                    val album = albums.getOrNull(index)
                    // Fecha día/mes del álbum, como en la
                    // lista; sin fecha, su inicial.
                    FastScrollMath.bubbleDateLabel(
                        album?.latestMs ?: 0L, L.isEnglish
                    ).ifEmpty {
                        album?.label?.firstOrNull()?.uppercase()
                    }
                } else null
            }
        }
    }
    frame.addView(fastBar)
    grid.setOnScrollListener(object :
        AbsListView.OnScrollListener {
        override fun onScrollStateChanged(
            view: AbsListView?, state: Int
        ) {
            // Al parar, rellenar las celdas visibles: las
            // portadas que quedaron fuera de la cola durante
            // el desplazamiento se piden de nuevo (v1.1.1).
            if (state == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                rebindVisible(adapter, grid)
            }
        }
        override fun onScroll(
            view: AbsListView?, first: Int, visible: Int,
            total: Int
        ) {
            if (total > 0) {
                fastBar.setFraction(
                    FastScrollMath.fractionForIndex(total, first)
                )
            }
        }
    })
    currentListView = grid
    currentAdapter = adapter
    currentStatusView = status
    val listKey = screenListKey(screen) + "|albums"
    currentListKey = listKey
    currentListIsAlbums = true
    var restoredIndex: Int? = null
    // Sin caché de ESTA categoría no se pintan álbumes de la
    // anterior mientras carga.
    if (allItemsScreen != screen) albums = emptyList()
    if (allItemsScreen == screen && allItems.isNotEmpty()) {
        items = allItems
        itemsScreen = screen
        itemsCount = allItems.size
        albums = computeAlbums(screen, allItems)
        adapter.notifyDataSetChanged()
        status.visibility = View.GONE
        restoredIndex = restoreAnchor(
            grid, listKey, albums.map { it.key }
        )
    }
    loadItems(screen) { loaded, error ->
        val oldAlbums = albums
        allItems = loaded
        allItemsScreen = screen
        items = loaded
        itemsScreen = screen
        itemsCount = loaded.size
        albums = try {
            computeAlbums(screen, loaded)
        } catch (e: Throwable) {
            toast(L.t("No se pudieron armar los álbumes"))
            emptyList()
        }
        applyListDiff(
            adapter, grid, albumRows(oldAlbums), albumRows(albums)
        )
        // v0.3.2: volver de un álbum deja la cuadrícula en
        // ese álbum, no arriba del todo (salvo que Kevin ya
        // se haya movido mientras cargaba).
        if (stack.last() == screen && albums.isNotEmpty()) {
            val anchor = savedAnchors[listKey]
            val target = anchor?.let {
                resolveAnchorIndex(it, albums.map { a -> a.key })
            }
            val userMoved = restoredIndex != null &&
                grid.firstVisiblePosition != restoredIndex
            if (target != null && !userMoved &&
                grid.firstVisiblePosition != target
            ) {
                restoredIndex = restoreAnchor(
                    grid, listKey, albums.map { it.key }
                )
            }
        }
        if (stack.last() == screen && picker == null &&
            selection.isEmpty()
        ) {
            subtitleView?.text = L.t("{0} elementos", loaded.size)
        }
        status.text = when {
            error != null -> L.t(error)
            loaded.isEmpty() -> emptyText(screen)
            else -> ""
        }
        status.visibility =
            if (status.text.isEmpty()) View.GONE else View.VISIBLE
    }
    if (loading && albums.isEmpty()) {
        status.text = L.t("Cargando…")
        status.visibility = View.VISIBLE
    }
    return frame
}

/** Filas para el diff por zonas (v0.3.40): identidad por
 *  ruta/clave y firma de todo lo que la fila muestra,
 *  incluida selección y favorito. */
internal fun MainActivity.itemRows(list: List<Item>): List<ListDiff.Row> {
    val favs = synchronized(favoritesLock) { favorites.toSet() }
    val tagMap = synchronized(tagsLock) { tags.toMap() }
    return list.map {
        ListDiff.Row(
            it.path,
            "${it.name}|${it.isDir}|${it.sizeBytes}|${it.modifiedMs}" +
                "|${it.path in selection}|${it.path in favs}" +
                "|${tagMap[it.path] ?: ""}"
        )
    }
}

internal fun albumRows(list: List<Album>): List<ListDiff.Row> =
    list.map {
        ListDiff.Row(
            it.key,
            "${it.label}|${it.count}|${it.latestMs}" +
                "|${it.cover.path}|${it.cover.modifiedMs}|${it.cover.sizeBytes}"
        )
    }

/** Aplica el diff a la lista visible (v0.3.40): sin
 *  cambios no toca nada; solo contenido rellena las filas
 *  visibles afectadas sin notify (scroll, selección, foco
 *  y teclado intactos); estructural avisa como siempre y
 *  el llamador restaura el ancla por ruta. */
internal fun MainActivity.applyListDiff(
    adapter: BaseAdapter, list: AbsListView,
    old: List<ListDiff.Row>, new: List<ListDiff.Row>
): ListDiff.Result {
    val result = ListDiff.diff(old, new)
    when (result.kind) {
        ListDiff.Kind.NONE -> Unit
        ListDiff.Kind.CONTENT_ONLY -> {
            val first = list.firstVisiblePosition
            for (pos in result.changedPositions) {
                val child = list.getChildAt(pos - first) ?: continue
                try {
                    adapter.getView(pos, child, list)
                } catch (e: Throwable) {
                    // Una fila que falla no tumba la lista.
                }
            }
        }
        ListDiff.Kind.STRUCTURAL -> adapter.notifyDataSetChanged()
    }
    return result
}

/**
 * Rellena de nuevo las filas/celdas visibles (v1.1.1): al
 * parar el desplazamiento, las miniaturas que la cola
 * descartó por viejas durante el arrastre se vuelven a
 * pedir para lo que sí se está viendo. Las que ya están en
 * caché se pintan al instante en el mismo relleno, sin
 * parpadeo. Una fila que falle no tumba la lista.
 */
private fun rebindVisible(adapter: BaseAdapter, list: AbsListView) {
    val first = list.firstVisiblePosition
    for (i in 0 until list.childCount) {
        val pos = first + i
        if (pos < 0 || pos >= adapter.count) continue
        try {
            adapter.getView(pos, list.getChildAt(i), list)
        } catch (e: Throwable) {
            // Una fila que falla no tumba la lista.
        }
    }
}

internal class AlbumAdapter(
    private val act: MainActivity,
    private val screen: Screen
) : BaseAdapter() {
    override fun getCount() = act.albums.size
    override fun getItem(position: Int) = act.albums.getOrNull(position)
    override fun hasStableIds() = true
    override fun getItemId(position: Int) =
        act.albums.getOrNull(position)
            ?.let { ListDiff.stableId(it.key) } ?: position.toLong()

    override fun getView(
        position: Int, convertView: View?, parent: ViewGroup
    ): View {
        val cell = convertView as? LinearLayout ?: buildCell()
        try {
            fillCell(cell, act.albums[position])
        } catch (e: Throwable) {
            // Una portada que falla no cierra Pluma.
        }
        return cell
    }

    private fun buildCell(): LinearLayout {
        val cell = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = promoPanel(
                act, promoPalette(act), 18,
                fill = act.pal.card
            )
            elevation = act.dp(3).toFloat()
            setPadding(act.dp(6), act.dp(6), act.dp(6), act.dp(8))
        }
        val coverBox = FrameLayout(act).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, act.dp(104)
            )
        }
        coverBox.addView(act.iconHolder(46).apply {
            background = act.rounded(act.pal.chip, act.dp(16))
        })
        coverBox.addView(ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = act.rounded(act.pal.chip, act.dp(16))
            promoRoundedClip(16)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        // ▶ dibujado sobre la portada en Videos (v0.3.7:
        // antes un símbolo de 13sp en pastilla diminuta).
        coverBox.addView(FrameLayout(act).apply {
            background = promoPlayCircle(promoDarkPalette())
            layoutParams = FrameLayout.LayoutParams(
                act.dp(34), act.dp(34), Gravity.BOTTOM or Gravity.END
            ).apply { marginEnd = act.dp(6); bottomMargin = act.dp(6) }
            addView(PromoIconView(
                act, PromoIcon.PLAY, Color.WHITE
            ).apply {
                layoutParams = FrameLayout.LayoutParams(act.dp(18), act.dp(18)).apply {
                    gravity = Gravity.CENTER
                }
            })
        })
        cell.addView(coverBox)
        // Altos fijos de una línea (v1.1.1): todas las
        // tarjetas miden lo mismo y el nombre recortado
        // nunca se encima con el conteo/fecha.
        cell.addView(TextView(act).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(act.pal.text)
            maxLines = 1
            minLines = 1
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(act.dp(2), act.dp(6), act.dp(2), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                act.textLinesHeightPx(14f, 1) + act.dp(6)
            )
        })
        cell.addView(TextView(act).apply {
            textSize = 12.5f
            setTextColor(act.pal.accent)
            maxLines = 1
            minLines = 1
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(act.dp(2), 0, act.dp(2), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                act.textLinesHeightPx(12.5f, 1)
            )
        })
        return cell
    }

    private fun fillCell(cell: LinearLayout, album: Album) {
        val coverBox = cell.getChildAt(0) as FrameLayout
        val coverIcon = coverBox.getChildAt(0) as FrameLayout
        val cover = coverBox.getChildAt(1) as ImageView
        // v0.3.9: el ▶ es un FrameLayout con el icono dibujado
        // (v0.3.7), no un TextView. El cast a TextView lanzaba
        // ClassCastException, getView lo tragaba y la tarjeta
        // quedaba vacía: sin portada, sin nombre, sin conteo y
        // con ▶ visible también en Imágenes.
        val play = coverBox.getChildAt(2)
        // Textos primero: aunque la portada falle, la tarjeta
        // siempre dice qué álbum es y cuántos trae.
        (cell.getChildAt(1) as TextView).text =
            if (album.key == act.albumFavKey) L.t("Favoritos") else album.label
        cell.contentDescription =
            L.t("Álbum {0}, ", if (album.key == act.albumFavKey) L.t("Favoritos") else album.label) +
            "${album.count} " +
            if (screen.title == "Videos") L.t("videos") else L.t("fotos")
        val noun = if (screen.title == "Videos") {
            if (album.count == 1) L.t("video") else L.t("videos")
        } else {
            if (album.count == 1) L.t("foto") else L.t("fotos")
        }
        val whenText = relativeTime(album.latestMs)
        (cell.getChildAt(2) as TextView).text =
            if (whenText != null) "${album.count} $noun · $whenText"
            else "${album.count} $noun"
        act.setFileIcon(
            coverIcon,
            when {
                album.key == act.albumFavKey -> PromoIcon.HEART_FILLED
                screen.title == "Videos" -> PromoIcon.FILM
                else -> PromoIcon.WALLPAPER
            },
            act.pal.chip, 16, act.pal.accent
        )
        play.visibility =
            if (Catalog.albumShowsPlay(screen.title)) View.VISIBLE
            else View.GONE
        cover.setImageBitmap(null)
        cover.visibility = View.GONE
        try {
            act.loadThumb(album.cover, cover, targetPx = 384)
        } catch (e: Throwable) {
            // Sin portada queda el icono de fondo; la tarjeta
            // sigue completa con nombre y conteo.
        }
    }
}

/** Identidad de una lista para su ancla de scroll: pantalla +
 *  álbum/pestaña activa. Orden y vista lista/cuadrícula no
 *  entran: cambiarlos debe conservar el archivo ancla. */
internal fun MainActivity.screenListKey(screen: Screen): String {
    val album = if (screen.kind == Kind.CATEGORY &&
        albumOpenCategory == screen.title
    ) albumOpen ?: "" else ""
    val tab = if (isTabbedCategory(screen) &&
        !(isAlbumCategory(screen) && albumsMode(screen.title)) &&
        activeFolderTabCategory == screen.title
    ) activeFolderTab ?: "" else ""
    return listOf(
        screen.kind.name, screen.title, screen.path ?: "",
        screen.query ?: "", album, tab
    ).joinToString("|")
}

internal fun MainActivity.pickerListKey(): String =
    "picker|${compressPicker != null}|${picker?.first}|$pickerPath"

/** Guarda dónde está la lista visible antes de que render()
 *  la reconstruya. Sin lista o aún cargando, no toca nada. */
internal fun MainActivity.captureAnchor() {
    val list = currentListView ?: return
    val key = currentListKey ?: return
    val paths = when {
        currentListIsAlbums -> albums.map { it.key }
        key.startsWith(Kind.DUPLICATES.name + "|") -> duplicateRows.map {
            when (it) {
                is MainActivity.DuplicateRow.Header ->
                    "grupo:${it.group.files.firstOrNull()?.path ?: it.index}"
                is MainActivity.DuplicateRow.FileRow -> it.item.path
            }
        }
        key.startsWith(Kind.SPACE_MAP.name + "|") ->
            spaceEntries.map { it.path }
        else -> items.map { it.path }
    }
    if (paths.isEmpty()) return
    val pos = list.firstVisiblePosition.coerceIn(0, paths.lastIndex)
    val top = list.getChildAt(0)?.top ?: 0
    savedAnchors.remove(key)
    savedAnchors[key] =
        makeScrollAnchor(paths, pos, top, list is GridView)
    while (savedAnchors.size > 16)
        savedAnchors.remove(savedAnchors.keys.first())
}

/** Restaura el ancla guardada de [key] sobre [paths] en
 *  [list]; devuelve el índice restaurado o null si no había
 *  ancla. El desplazamiento fino solo se reaplica en el
 *  mismo modo lista/cuadrícula en que se capturó. */
internal fun MainActivity.restoreAnchor(
    list: AbsListView, key: String, paths: List<String>
): Int? {
    val anchor = savedAnchors[key] ?: return null
    if (paths.isEmpty()) return null
    val pos = resolveAnchorIndex(anchor, paths)
    val top = if (anchor.grid == (list is GridView)) anchor.top else 0
    list.post {
        // v1.0.7: al correr el post la lista pudo vaciarse o
        // encogerse; sin guarda, setSelection pedía getItemId(0)
        // sobre lista vacía y cerraba la app (diagnóstico Kevin).
        val safe = safeRestoreIndex(pos, list.adapter?.count ?: 0)
            ?: return@post
        if (list is ListView) list.setSelectionFromTop(safe, top)
        else list.setSelection(safe)
    }
    return pos
}

/** Actualiza la lista visible en su sitio (v0.2.2): sin
 *  parpadeo, conservando scroll y selección. Si la selección
 *  se quedó vacía por borrados, reconstruye para que vuelva
 *  el encabezado normal con su buscador. */
internal fun MainActivity.updateVisibleList(screen: Screen, freshAll: List<Item>) {
    val adapter = currentAdapter ?: return
    val list = currentListView ?: return
    // Cuadrícula de álbumes (v0.3.1): portadas, conteos y
    // orden se ponen al día en su sitio al aparecer archivos
    // nuevos (MediaStore, reconciliación Rust o re-escaneo).
    if (isAlbumsGrid(screen)) {
        // v0.3.2: ancla por álbum, para que un archivo nuevo
        // que reordene los álbumes no mueva a Kevin de sitio.
        val albumAnchor = makeScrollAnchor(
            albums.map { it.key },
            list.firstVisiblePosition,
            list.getChildAt(0)?.top ?: 0, true
        )
        val oldAlbums = albums
        allItems = freshAll
        allItemsScreen = screen
        items = freshAll
        itemsScreen = screen
        itemsCount = freshAll.size
        albums = try {
            computeAlbums(screen, freshAll)
        } catch (e: Throwable) {
            albums
        }
        // v0.3.40: solo lo que cambió; sin cambios, ni
        // repintado ni recarga de portadas.
        applyListDiff(
            adapter, list, albumRows(oldAlbums), albumRows(albums)
        )
        if (selection.isEmpty())
            subtitleView?.text = L.t("{0} elementos", freshAll.size)
        currentStatusView?.let {
            it.text = if (freshAll.isEmpty()) emptyText(screen) else ""
            it.visibility = if (freshAll.isEmpty()) View.VISIBLE else View.GONE
        }
        if (albums.isNotEmpty() && albumAnchor.path != null) {
            val pos = resolveAnchorIndex(
                albumAnchor, albums.map { it.key }
            )
            if (list.firstVisiblePosition != pos)
                list.setSelection(pos)
        }
        return
    }
    // En categorías con pestañas, lo que llega es la categoría
    // completa (MediaStore/escaneo): se guarda y se muestra
    // solo la carpeta activa; las pestañas se ponen al día.
    val fresh = if (isTabbedCategory(screen)) {
        allItems = freshAll
        allItemsScreen = screen
        filteredCategoryItems(screen, freshAll)
    } else freshAll
    // v0.3.40: diff por identidad/contenido. Sin cambios
    // no se toca la vista; solo contenido se rellena en
    // las filas visibles; estructural avisa y el ancla
    // por ruta conserva el sitio.
    val oldItems = items
    val anchor = makeScrollAnchor(
        oldItems.map { it.path }, list.firstVisiblePosition,
        list.getChildAt(0)?.top ?: 0, list is GridView
    )
    val hadSelection = selection.isNotEmpty()
    items = fresh
    itemsScreen = screen
    itemsCount = fresh.size
    val freshPaths = fresh.mapTo(hashSetOf()) { it.path }
    selection.retainAll(freshPaths)
    if (hadSelection && selection.isEmpty()) {
        render()
        return
    }
    val diff = applyListDiff(
        adapter, list, itemRows(oldItems), itemRows(fresh)
    )
    if (selection.isEmpty())
        subtitleView?.text = L.t("{0} elementos", fresh.size)
    else
        selectionTitleView?.text = L.t("{0} seleccionado(s)", selection.size)
    currentStatusView?.let {
        it.text = when {
            fresh.isNotEmpty() -> ""
            albumOpen == albumFavKey && albumOpenCategory == screen.title ->
                if (screen.title == "Videos") L.t("Ya no hay videos favoritos")
                else L.t("Ya no hay fotos favoritas")
            albumOpen != null && albumOpenCategory == screen.title ->
                L.t("No hay archivos en este álbum")
            isTabbedCategory(screen) && allItems.isNotEmpty() ->
                L.t("No hay archivos en esta carpeta")
            else -> emptyText(screen)
        }
        it.visibility = if (fresh.isEmpty()) View.VISIBLE else View.GONE
    }
    buildFolderTabs(screen)
    // Solo lo estructural mueve filas: ahí el ancla por
    // ruta conserva el sitio. Sin cambios o solo
    // contenido, el scroll no se toca (v0.3.40).
    if (fresh.isNotEmpty() &&
        diff.kind == ListDiff.Kind.STRUCTURAL
    ) {
        val pos = resolveAnchorIndex(anchor, fresh.map { it.path })
        if (list is ListView) list.setSelectionFromTop(pos, anchor.top)
        else list.setSelection(pos)
    }
}

/** Cuando el escaneo termina y Kevin ya está viendo la
 *  categoría desde MediaStore (o Recientes/Grandes del escaneo
 *  anterior), la lista se reconcilia en su sitio. */
internal fun MainActivity.reconcileVisible(screen: Screen, cache: List<Item>) {
    val fresh = when (screen.kind) {
        Kind.CATEGORY -> {
            val cat = categories.firstOrNull { it.title == screen.title }
                ?: return
            sorted(scanCategoryList(cat, cache))
        }
        Kind.RECENT -> visibleItems(cache)
            .filterNot { it.isThumbnail() }
            .sortedByDescending { it.modifiedMs }.take(100)
        Kind.LARGE -> visibleItems(cache)
            .filterNot { it.isThumbnail() }
            .sortedByDescending { it.sizeBytes }.take(100)
        else -> return
    }
    updateVisibleList(screen, fresh)
}

internal fun MainActivity.headerFor(screen: Screen): View {
    if (selection.isNotEmpty()) return selectionHeader()
    val subtitle = when (screen.kind) {
        Kind.HOME -> L.t("Navega, ligero como una pluma")
        Kind.FOLDER -> (screen.path ?: rootPath)
            .removePrefix(rootPath).ifEmpty { L.t("Almacenamiento interno") }
        Kind.TRASH -> if (itemsScreen == screen)
            L.t("{0} elementos en la papelera", itemsCount)
        else L.t("Lo borrado vive aquí hasta que lo vacíes")
        Kind.SEARCH -> if (pendingLocalSearch?.first == screen.query)
            L.t("Resultados en esta ventana")
        else L.t("Resultados en todo el almacenamiento")
        Kind.FAVORITES -> if (itemsScreen == screen)
            L.t("{0} favorito(s)", itemsCount)
        else L.t("Tus archivos marcados como favoritos")
        Kind.TAGS -> if (itemsScreen == screen)
            L.t("{0} elemento(s) con esta etiqueta", itemsCount)
        else L.t("Archivos y carpetas con esta etiqueta")
        Kind.DUPLICATES -> when {
            duplicateLoading -> L.t("Buscando copias exactas…")
            duplicateGroups.isNotEmpty() ->
                L.t("{0} grupo(s) · ", duplicateGroups.size) +
                    L.t("{0} recuperables", humanSize(duplicateGroups.sumOf { it.recoverableBytes }))
            duplicateReport != null -> L.t("Sin duplicados exactos")
            else -> L.t("Copias exactas de tus archivos")
        }
        Kind.SPACE_MAP -> {
            val cached = spaceCache[screen.path ?: rootPath]?.map
            when {
                spaceLoadingPath == (screen.path ?: rootPath) ->
                    L.t("Calculando espacio…")
                cached != null ->
                    "${humanSize(RustSafe.count(cached.totalBytes))} · " +
                        L.t("{0} archivo(s)", RustSafe.formatCount(cached.fileCount))
                else -> L.t("Qué carpetas pesan más")
            }
        }
        Kind.ARCHIVE -> if (screen.query.isNullOrEmpty())
            L.t("Comprimido · {0}", File(screen.path ?: "").name)
        else L.t("Comprimido · /{0}", screen.query)
        // Categorías/Recientes/Grandes: solo el conteo real de
        // ESTA ventana; mientras carga, el conteo de Inicio en
        // categorías o «Cargando…», nunca el de otra pantalla.
        else -> when {
            itemsScreen == screen && itemsCount > 0 ->
                L.t("{0} elementos", itemsCount)
            screen.kind == Kind.CATEGORY ->
                mediaCounts[screen.title]?.let { L.t("{0} elementos", it) }
                    ?: L.t("Cargando…")
            itemsScreen == screen -> L.t("{0} elementos", itemsCount)
            else -> L.t("Cargando…")
        }
    }
    // Álbum abierto (v0.3.1): el encabezado lleva su nombre y
    // la flecha vuelve a la cuadrícula de álbumes, no a Inicio.
    val albumTitle = if (albumOpen != null &&
        albumOpenCategory == screen.title &&
        screen.kind == Kind.CATEGORY
    ) albumOpenLabel else null
    // El título guardado es identidad en español (categorías,
    // Favoritos, Papelera...); se traduce solo al mostrarlo.
    // Carpetas y comprimidos llevan nombre del usuario: intacto,
    // salvo la raíz interna.
    val displayTitle = when {
        albumTitle != null -> albumTitle
        screen.kind == Kind.TAGS -> L.t(
            "Etiqueta · {0}",
            L.t(TagRules.color(screen.path)?.label ?: screen.title)
        )
        screen.kind == Kind.FOLDER || screen.kind == Kind.ARCHIVE ->
            if (screen.title == "Almacenamiento interno" ||
                screen.title == "Interno"
            ) L.t(screen.title) else screen.title
        else -> L.t(screen.title)
    }
    return header(
        displayTitle, subtitle,
        showBack = stack.size > 1, screen = screen
    ) {
        when {
            albumTitle != null -> closeAlbum()
            stack.size > 1 -> {
                if (screen.kind == Kind.DUPLICATES) duplicateCancel.set(true)
                if (screen.kind == Kind.SPACE_MAP) spaceCancel.set(true)
                stack.removeAt(stack.lastIndex); selection.clear(); render()
            }
        }
    }
}

/** Caja de icono de archivo/álbum: fondo de color con el
 *  icono dibujado centrado (v0.3.16, sin emoticones). */
internal fun MainActivity.iconHolder(iconDp: Int) = FrameLayout(this).apply {
    layoutParams = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )
    addView(PromoIconView(
        context, PromoIcon.DOC, Color.rgb(11, 31, 74)
    ).apply {
        layoutParams = FrameLayout.LayoutParams(dp(iconDp), dp(iconDp))
            .apply { gravity = Gravity.CENTER }
    })
}

internal fun MainActivity.setFileIcon(
    holder: FrameLayout, icon: PromoIcon, bg: Int, radiusDp: Int,
    iconColor: Int = Color.rgb(11, 31, 74)
) {
    holder.background = rounded(bg, dp(radiusDp))
    (holder.getChildAt(0) as PromoIconView).apply {
        this.icon = icon
        this.iconColor = iconColor
    }
}

internal fun MainActivity.breadcrumbs(path: String): View {
    val scroll = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(pal.bg)
    }
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(10), dp(8), dp(10), dp(4))
        gravity = Gravity.CENTER_VERTICAL
    }
    val relative = path.removePrefix(rootPath).trim('/')
    val parts = if (relative.isEmpty()) emptyList() else relative.split('/')
    fun chip(label: String, target: String, current: Boolean) {
        row.addView(TextView(this).apply {
            text = label
            textSize = 13.5f
            setTextColor(if (current) Color.WHITE else pal.text)
            background = rounded(if (current) pal.accent else pal.chip, dp(14))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            minHeight = dp(44)
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = L.t("Carpeta {0}", label) +
                if (current) L.t(", carpeta actual") else ""
            isClickable = true
            setOnClickListener {
                if (!current) {
                    selection.clear()
                    val existing = stack.indexOfLast {
                        it.kind == Kind.FOLDER && it.path == target
                    }
                    if (existing >= 0) {
                        while (stack.size > existing + 1) {
                            stack.removeAt(stack.lastIndex)
                        }
                    } else {
                        stack.add(Screen(Kind.FOLDER,
                            File(target).name.ifEmpty { L.t("Interno") }, target))
                    }
                    render()
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        })
    }
    chip(L.t("Interno"), rootPath, parts.isEmpty())
    var acc = rootPath
    parts.forEachIndexed { i, part ->
        acc = "$acc/$part"
        chip(part, acc, i == parts.lastIndex)
    }
    scroll.addView(row)
    return scroll
}

// ---------- Listas (carpetas, categorías, papelera…) ----------

internal fun MainActivity.listBody(screen: Screen): View {
    // v0.3.2: si ya teníamos la lista de esta misma pantalla
    // (selección, volver de otra pantalla, favorito…), se
    // pinta al instante desde memoria y la carga de fondo
    // solo reconcilia; antes se vaciaba y la lista nueva
    // nacía arriba del todo.
    val previous = if (itemsScreen == screen) items else emptyList()
    items = previous
    val frame = FrameLayout(this)
    val adapter = ItemAdapter(this)
    val list: AbsListView = if (gridMode && screen.kind != Kind.TRASH) {
        GridView(this).apply {
            numColumns = 3
            // Derecha: espacio reservado para la barra
            // rápida, fuera de la última columna.
            setPadding(dp(10), dp(10), fastScrollReservePx(), dp(10))
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            verticalSpacing = dp(10)
            horizontalSpacing = dp(10)
        }
    } else {
        ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(pal.divider)
            dividerHeight = 1
            // Derecha: espacio reservado para la barra
            // rápida; el ⋮ de cada fila queda a su izquierda
            // y siempre se puede tocar.
            setPadding(0, 0, fastScrollReservePx(), 0)
            clipToPadding = false
            isVerticalScrollBarEnabled = false
        }
    }
    list.adapter = adapter
    list.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
        val item = items.getOrNull(position) ?: return@OnItemClickListener
        if (screen.kind == Kind.ARCHIVE) {
            if (item.isDir) {
                stack.add(Screen(Kind.ARCHIVE, item.name, screen.path, item.path))
                render()
            } else {
                showArchiveEntryDetails(item)
            }
        } else if (selection.isNotEmpty()) {
            toggleSelection(item)
        } else {
            openItem(item, screen)
        }
    }
    list.onItemLongClickListener = AdapterView.OnItemLongClickListener { _, _, position, _ ->
        val item = items.getOrNull(position) ?: return@OnItemLongClickListener true
        if (screen.kind == Kind.ARCHIVE) showArchiveEntryDetails(item)
        else toggleSelection(item)
        true
    }
    frame.addView(list, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    ))
    val status = TextView(this).apply {
        textSize = 15f
        setTextColor(pal.muted)
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(24), dp(24), dp(24))
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
    }
    frame.addView(status)
    // Barra lateral de desplazamiento rápido (v1.1.0):
    // arrastrar para subir/bajar sin swipe; en fotos y
    // videos la burbuja dice la fecha a la que vas, como
    // en el video que mandó Kevin. Ocupa todo el ancho para
    // que la burbuja quepa dentro de la pantalla; solo
    // captura la franja derecha reservada en el relleno de
    // la lista, así no tapa el ⋮ (v1.1.1).
    val fastBar = FastScrollBar(this).apply {
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        contentDescription =
            L.t("Barra de desplazamiento rápido")
        onScrub = { fraction, dragging ->
            if (items.isNotEmpty()) {
                val index = FastScrollMath.indexForFraction(
                    items.size, fraction
                )
                list.setSelection(index)
                bubbleText = if (dragging) {
                    val item = items.getOrNull(index)
                    when {
                        item == null -> null
                        screen.title == "Imágenes" ||
                            screen.title == "Videos" ->
                            // Fecha día/mes; sin fecha en el
                            // archivo, su inicial (nunca una
                            // burbuja vacía o cortada).
                            FastScrollMath.bubbleDateLabel(
                                item.modifiedMs, L.isEnglish
                            ).ifEmpty {
                                item.name.firstOrNull()?.uppercase()
                            }
                        else -> item.name.firstOrNull()
                            ?.uppercase()
                    }
                } else null
            }
        }
    }
    frame.addView(fastBar)
    list.setOnScrollListener(object :
        AbsListView.OnScrollListener {
        override fun onScrollStateChanged(
            view: AbsListView?, state: Int
        ) {
            // Al parar, rellenar lo visible: las miniaturas
            // descartadas de la cola durante el arrastre se
            // piden de nuevo para las filas que se ven.
            if (state == AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                rebindVisible(adapter, list)
            }
        }
        override fun onScroll(
            view: AbsListView?, first: Int, visible: Int,
            total: Int
        ) {
            if (total > 0) {
                fastBar.setFraction(
                    FastScrollMath.fractionForIndex(total, first)
                )
            }
        }
    })
    currentListView = list
    currentAdapter = adapter
    currentStatusView = status
    val listKey = screenListKey(screen)
    currentListKey = listKey
    currentListIsAlbums = false
    var restoredIndex: Int? = null
    if (previous.isNotEmpty()) {
        adapter.notifyDataSetChanged()
        status.visibility = View.GONE
        restoredIndex = restoreAnchor(
            list, listKey, previous.map { it.path }
        )
    }
    // Álbum o pestaña con la categoría ya cargada (v0.3.1):
    // se pinta al instante desde memoria y la carga de fondo
    // solo reconcilia, sin pantalla vacía intermedia.
    if (isTabbedCategory(screen) && allItemsScreen == screen &&
        allItems.isNotEmpty()
    ) {
        items = filteredCategoryItems(screen, allItems)
        itemsScreen = screen
        itemsCount = items.size
        adapter.notifyDataSetChanged()
        status.visibility = View.GONE
        if (restoredIndex == null) restoredIndex = restoreAnchor(
            list, listKey, items.map { it.path }
        )
    }
    loadItems(screen) { loaded, error ->
        // Categorías con pestañas: `loaded` es todo; se muestra
        // la carpeta activa y las pestañas se pintan con conteos.
        val visible = if (isTabbedCategory(screen)) {
            allItems = loaded
            allItemsScreen = screen
            filteredCategoryItems(screen, loaded)
        } else loaded
        val oldItems = items
        items = visible
        itemsScreen = screen
        itemsCount = visible.size
        if (stack.last() == screen) buildFolderTabs(screen)
        applyListDiff(
            adapter, list, itemRows(oldItems), itemRows(visible)
        )
        // v0.3.2: restaurar el ancla sobre la lista ya cargada,
        // salvo que Kevin ya se haya movido mientras cargaba
        // (su scroll manda) o que el ancla ya se haya aplicado
        // sobre la pintura instantánea y siga en su sitio.
        if (stack.last() == screen && visible.isNotEmpty()) {
            val anchor = savedAnchors[listKey]
            val target = anchor?.let {
                resolveAnchorIndex(it, visible.map { v -> v.path })
            }
            val userMoved = restoredIndex != null &&
                list.firstVisiblePosition != restoredIndex
            if (target != null && !userMoved &&
                list.firstVisiblePosition != target
            ) {
                restoredIndex = restoreAnchor(
                    list, listKey, visible.map { it.path }
                )
            }
        }
        // El encabezado se dibujó antes de cargar: ahora sí, el
        // subtítulo con el conteo real de esta ventana.
        if (stack.last() == screen && picker == null && selection.isEmpty()) {
            subtitleView?.text = when (screen.kind) {
                Kind.CATEGORY, Kind.RECENT, Kind.LARGE -> L.t("{0} elementos", visible.size)
                Kind.FAVORITES -> L.t("{0} favorito(s)", visible.size)
                Kind.TAGS -> L.t("{0} elemento(s) con esta etiqueta", visible.size)
                Kind.TRASH -> L.t("{0} elementos en la papelera", visible.size)
                else -> subtitleView?.text
            }
        }
        status.text = when {
            error != null -> L.t(error)
            visible.isEmpty() && albumOpen == albumFavKey &&
                albumOpenCategory == screen.title ->
                if (screen.title == "Videos") L.t("Ya no hay videos favoritos")
                else L.t("Ya no hay fotos favoritas")
            visible.isEmpty() && albumOpen != null &&
                albumOpenCategory == screen.title ->
                L.t("No hay archivos en este álbum")
            visible.isEmpty() && isTabbedCategory(screen) &&
                loaded.isNotEmpty() -> L.t("No hay archivos en esta carpeta")
            visible.isEmpty() -> emptyText(screen)
            else -> ""
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
    }
    if (loading && items.isEmpty()) {
        status.text = L.t("Cargando…")
        status.visibility = View.VISIBLE
    }
    return frame
}

private fun MainActivity.emptyText(screen: Screen): String = when (screen.kind) {
    Kind.TRASH -> L.t("La papelera está vacía")
    Kind.SEARCH -> L.t("Sin resultados para «{0}»", screen.query)
    Kind.FOLDER -> L.t("Esta carpeta está vacía")
    Kind.ARCHIVE -> L.t("Este comprimido está vacío")
    Kind.FAVORITES -> L.t("Aún no tienes favoritos.\n") +
        L.t("Marca uno desde su menú: «Marcar como favorito»")
    Kind.TAGS -> L.t("Nada con esta etiqueta todavía.\n") +
        L.t("Marca un archivo desde su menú: «Etiqueta»")
    Kind.DUPLICATES -> L.t("No se encontraron duplicados exactos")
    Kind.SPACE_MAP -> L.t("Esta carpeta está vacía")
    else -> L.t("No hay archivos aquí todavía")
}

internal fun MainActivity.sorted(list: List<Item>): List<Item> =
    Catalog.sorted(list, sortMode)


internal fun MainActivity.loadItems(screen: Screen, done: (List<Item>, String?) -> Unit) {
    val seq = ++loadSeq
    loading = true
    bg.execute {
        var error: String? = null
        val result: List<Item> = try {
            when (screen.kind) {
                Kind.FOLDER -> {
                    val path = screen.path ?: rootPath
                    listDir(path).entries
                        .filter { it.name != ".PlumaTrash" }
                        .filter {
                            showHidden || !Catalog.isHiddenName(it.name)
                        }
                        .map {
                            Item(
                                File(path, it.name).path, it.name, it.isDir,
                                it.sizeBytes.let { RustSafe.count(it) },
                                if (it.modifiedMs > 0) it.modifiedMs
                                else File(path, it.name).lastModified()
                            )
                        }
                        .let { sorted(it) }
                }
                Kind.TRASH -> {
                    val dir = File(trashPath)
                    if (!dir.exists()) emptyList()
                    else listDir(trashPath).entries.map {
                        Item(
                            File(trashPath, it.name).path, it.name, it.isDir,
                            it.sizeBytes.let { RustSafe.count(it) }, File(trashPath, it.name).lastModified()
                        )
                    }.sortedByDescending { it.modifiedMs }
                }
                Kind.CATEGORY -> {
                    val cat = categories.first { it.title == screen.title }
                    val cache = scanCache
                    if (!cache.isNullOrEmpty()) {
                        // Escaneo listo: su lista manda (incluye
                        // lo que Android no ha indexado).
                        sorted(scanCategoryList(cat, cache))
                    } else {
                        // v0.2.2: lista al instante desde el
                        // índice de Android, sin esperar el
                        // escaneo completo. Al terminar, el
                        // escaneo reconcilia en su sitio.
                        val media = queryMediaCategory(cat)
                        val cacheNow = scanCache
                        when {
                            // El escaneo terminó mientras tanto:
                            // su lista manda desde ya.
                            !cacheNow.isNullOrEmpty() ->
                                sorted(scanCategoryList(cat, cacheNow))
                            media == null -> {
                                error = L.t("No se pudo leer el índice ") +
                                    L.t("de Android.\nEscaneando tu ") +
                                    L.t("almacenamiento, un momento…")
                                emptyList()
                            }
                            media.isEmpty() &&
                                (mediaCounts[cat.title] ?: 0) > 0 -> {
                                error = L.t("Escaneando tu ") +
                                    L.t("almacenamiento por primera vez…")
                                emptyList()
                            }
                            else -> media
                        }
                    }
                }
                Kind.FAVORITES -> {
                    // Solo la marca se limpia si el archivo ya
                    // no existe; nunca se borra ningún archivo.
                    val marked = synchronized(favoritesLock) {
                        favorites.toList()
                    }
                    val existing = marked.filter { File(it).isFile }
                    if (existing.size != marked.size) {
                        synchronized(favoritesLock) {
                            favorites.retainAll(existing.toSet())
                            Favorites.save(
                                this, favorites.toSet()
                            )
                        }
                    }
                    sorted(existing.map {
                        val f = File(it)
                        Item(it, f.name, false, f.length(), f.lastModified())
                    })
                }
                Kind.TAGS -> {
                    // Solo se muestra lo que existe; la marca
                    // no se poda aquí (lo de la papelera debe
                    // conservarla al restaurar). La limpieza
                    // de marcas huérfanas va al arrancar.
                    val colorId = screen.path ?: ""
                    val marked = synchronized(tagsLock) {
                        TagRules.pathsFor(tags, colorId)
                    }
                    val existing = marked.filter { File(it).exists() }
                    sorted(existing.map {
                        val f = File(it)
                        Item(it, f.name, f.isDirectory, f.length(),
                            f.lastModified())
                    })
                }
                Kind.RECENT -> visibleItems(scanCache ?: emptyList())
                    .filterNot { it.isThumbnail() }
                    .sortedByDescending { it.modifiedMs }.take(100)
                Kind.LARGE -> visibleItems(scanCache ?: emptyList())
                    .filterNot { it.isThumbnail() }
                    .sortedByDescending { it.sizeBytes }.take(100)
                Kind.SEARCH -> {
                    val local = pendingLocalSearch
                    if (local != null && local.first == screen.query) {
                        sorted(local.second)
                    } else {
                        val q = (screen.query ?: "").lowercase(Locale.US)
                        visibleItems(scanCache ?: emptyList())
                            .filter { it.name.lowercase(Locale.US).contains(q) }
                            .let { sorted(it) }
                    }
                }
                Kind.ARCHIVE -> {
                    val prefix = screen.query ?: ""
                    val entries = listArchive(screen.path ?: "", archivePasswords[screen.path]).entries
                    val seen = linkedMapOf<String, Item>()
                    for (e in entries) {
                        val rel = if (prefix.isEmpty()) e.path
                            else e.path.removePrefix("$prefix/")
                        if (prefix.isNotEmpty() && rel == e.path) continue
                        if (rel.isEmpty()) continue
                        val first = rel.substringBefore('/')
                        val isDir = rel.contains('/') || e.isDir
                        val full = if (prefix.isEmpty()) first else "$prefix/$first"
                        val prev = seen[first]
                        seen[first] = Item(
                            full, first, isDir,
                            if (isDir) (prev?.sizeBytes ?: 0) + e.sizeBytes.let { RustSafe.count(it) }
                            else e.sizeBytes.let { RustSafe.count(it) },
                            0
                        )
                    }
                    seen.values.sortedWith(
                        compareByDescending<Item> { it.isDir }
                            .thenBy { it.name.lowercase(Locale.US) }
                    )
                }
                Kind.HOME, Kind.DUPLICATES, Kind.SPACE_MAP -> emptyList()
            }
        } catch (e: Throwable) {
            error = (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                ?: if (e is UnsatisfiedLinkError || e is NoClassDefFoundError)
                    L.t("El motor interno no pudo cargar en este teléfono.\n") +
                    L.t("Avísale a Kevin con una captura de esta pantalla.")
                else L.t("No se pudo abrir.\nAndroid protege algunas carpetas ") +
                L.t("(como Android/data de otras apps).")
            emptyList()
        }
        runOnUiThread {
            if (seq != loadSeq) return@runOnUiThread
            loading = false
            // Categorías/recientes/grandes/búsqueda dependen del índice:
            // si aún se está escaneando, avisar en vez de mostrar vacío.
            // Las categorías ya no esperan (v0.2.2, MediaStore);
            // Recientes/Grandes/búsqueda global sí usan el índice.
            val needsScan = screen.kind in setOf(
                Kind.RECENT, Kind.LARGE, Kind.SEARCH
            )
            if (needsScan && scanCache == null && scanning &&
                !(screen.kind == Kind.SEARCH && pendingLocalSearch?.first == screen.query)
            ) {
                done(emptyList(), L.t("Escaneando tu almacenamiento por primera vez…"))
            } else {
                done(result, error)
            }
        }
    }
}

internal class ItemAdapter(private val act: MainActivity) : BaseAdapter() {
    override fun getCount() = act.items.size
    override fun getItem(position: Int) = act.items.getOrNull(position)
    override fun hasStableIds() = true
    override fun getItemId(position: Int) =
        act.items.getOrNull(position)
            ?.let { ListDiff.stableId(it.path) } ?: position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val item = act.items[position]
        val grid = act.gridMode && act.stack.last().kind != Kind.TRASH
        val view = if (convertView != null && convertView.tag == grid) convertView
        else buildRow(grid)
        fillRow(view, item, grid)
        return view
    }

    private fun buildRow(grid: Boolean): View {
        val row = LinearLayout(act).apply {
            orientation = if (grid) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (grid) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
            setPadding(
                if (grid) act.dp(6) else act.dp(12), act.dp(10),
                if (grid) act.dp(6) else act.dp(8), act.dp(10)
            )
            if (grid) {
                background = promoPanel(
                    act, promoPalette(act), 18,
                    fill = act.pal.card
                )
                elevation = act.dp(3).toFloat()
            }
            tag = grid
        }
        val iconBox = FrameLayout(act).apply {
            layoutParams = if (grid) LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, act.dp(104)
            ) else LinearLayout.LayoutParams(act.dp(52), act.dp(52)).apply {
                marginEnd = act.dp(12)
            }
        }
        iconBox.addView(act.iconHolder(if (grid) 44 else 30))
        iconBox.addView(ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            if (grid) promoRoundedClip(16)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        // Punto de etiqueta (v1.0.6) en la esquina del icono,
        // visible en lista y cuadrícula sin mover el texto.
        iconBox.addView(View(act).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                act.dp(16), act.dp(16), Gravity.BOTTOM or Gravity.END
            ).apply {
                marginEnd = act.dp(3); bottomMargin = act.dp(3)
            }
        })
        row.addView(iconBox)
        val texts = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = if (grid) LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ) else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        // Altos reservados y fijos (v1.1.1): el nombre tiene
        // su caja de 1 línea en lista y 2 en cuadrícula, y el
        // tamaño/fecha la suya debajo. Un nombre largo se
        // recorta con ellipsis dentro de su caja —nunca se
        // encima con el subtítulo— y todas las celdas de la
        // cuadrícula miden lo mismo. En cuadrícula el recorte
        // es al final: el de en medio con varias líneas es el
        // que Android medía mal y dibujaba sobre el subtítulo.
        val nameSp = if (grid) 12.5f else 15.5f
        val nameLines = if (grid) 2 else 1
        texts.addView(TextView(act).apply {
            textSize = nameSp
            setTextColor(act.pal.text)
            maxLines = nameLines
            minLines = nameLines
            includeFontPadding = false
            ellipsize = if (grid) android.text.TextUtils.TruncateAt.END
            else android.text.TextUtils.TruncateAt.MIDDLE
            gravity = if (grid) Gravity.CENTER
            else Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                act.textLinesHeightPx(nameSp, nameLines)
            )
        })
        texts.addView(TextView(act).apply {
            textSize = 12.5f
            setTextColor(act.pal.muted)
            maxLines = 1
            minLines = 1
            includeFontPadding = false
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = if (grid) Gravity.CENTER
            else Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                act.textLinesHeightPx(12.5f, 1)
            ).apply { topMargin = act.dp(2) }
        })
        row.addView(texts)
        if (!grid) {
            // ⋮ dibujado de 24 act.dp en área de 48 (v0.3.7).
            row.addView(FrameLayout(act).apply {
                layoutParams = LinearLayout.LayoutParams(act.dp(48), act.dp(56))
                isClickable = true
                addView(PromoIconView(
                    act, PromoIcon.MORE, act.pal.muted
                ).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        act.dp(24), act.dp(24)
                    ).apply { gravity = Gravity.CENTER }
                })
            })
        }
        return row
    }

    private fun fillRow(view: View, item: Item, grid: Boolean) {
        val row = view as LinearLayout
        val selected = item.path in act.selection
        row.setBackgroundColor(
            when {
                selected -> if (act.pal.dark) Color.rgb(28, 52, 58) else Color.rgb(204, 242, 235)
                grid -> act.pal.card
                else -> Color.TRANSPARENT
            }
        )
        if (grid) row.background = GradientDrawable().apply {
            cornerRadius = act.dp(18).toFloat()
            setColor(
                if (selected) (if (act.pal.dark) Color.rgb(13, 42, 54) else Color.rgb(204, 242, 235))
                else act.pal.card
            )
            setStroke(
                act.dp(if (selected) 2 else 1).coerceAtLeast(1),
                if (selected) act.pal.accent
                else promoPalette(act).panelStroke
            )
        }
        val iconBox = row.getChildAt(0) as FrameLayout
        val iconHolderView = iconBox.getChildAt(0) as FrameLayout
        val thumb = iconBox.getChildAt(1) as ImageView
        val (fileIcon, color) = iconFor(item)
        if (selected) {
            act.setFileIcon(
                iconHolderView, PromoIcon.CHECK, act.pal.accent,
                if (grid) 16 else 12, Color.WHITE
            )
        } else {
            act.setFileIcon(iconHolderView, fileIcon, color, if (grid) 16 else 12)
        }
        thumb.setImageBitmap(null)
        thumb.visibility = View.GONE
        if (!selected && !item.isDir &&
            (item.extension in IMAGE_EXTS || item.extension in VIDEO_EXTS)
        ) {
            // La celda de cuadrícula es mucho más ancha que
            // el icono de lista: pedir la miniatura a su
            // tamaño real en vez de estirar la de 192 px.
            act.loadThumb(item, thumb, targetPx = if (grid) 320 else 192)
        }
        val texts = row.getChildAt(1) as LinearLayout
        val isFav = !item.isDir && synchronized(act.favoritesLock) {
            item.path in act.favorites
        }
        val tag = act.tagColorFor(item)
        val tagDot = iconBox.getChildAt(2)
        if (tag != null) {
            tagDot.visibility = View.VISIBLE
            tagDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(tag.argb)
                setStroke(act.dp(2).coerceAtLeast(1), Color.WHITE)
            }
        } else {
            tagDot.visibility = View.GONE
        }
        val inAudio = act.stack.last().kind == Kind.CATEGORY &&
            act.stack.last().title == "Audio" && !item.isDir
        val displayName = if (inAudio)
            AudioMetaModel.displayName(item.name) else item.name
        (texts.getChildAt(0) as TextView).text =
            if (isFav) L.t("{0} · favorito", displayName) else displayName
        val sub = texts.getChildAt(1) as TextView
        // v0.2.6: sin rutas en ninguna lista (pedido de Kevin):
        // el subtítulo es «tamaño · tiempo relativo» y en
        // carpetas «Carpeta · tiempo». La ruta completa sigue
        // en ⋮ → Detalles y, en la papelera, al restaurar.
        sub.ellipsize = android.text.TextUtils.TruncateAt.END
        val whenText = relativeTime(item.modifiedMs)
        val audioType = if (inAudio)
            AudioMetaModel.typeLabel(item.extension) else null
        sub.tag = null
        sub.text = when {
            // Beta7 (Kevin): en Audio, FLAC/MP3 describen
            // tipo · kHz · duración, no tamaño/fecha. Se
            // lee en segundo plano y se cachea por archivo.
            audioType != null -> {
                val key = "${item.path}|${item.modifiedMs}|${item.sizeBytes}"
                sub.tag = key
                AudioMetaCache.label(item, key) { label ->
                    act.runOnUiThread {
                        if (sub.tag == key) sub.text = label
                    }
                } ?: audioType
            }
            act.stack.last().kind == Kind.TRASH -> {
                val deleted = relativeTime(
                    act.trashDeletedAt(item.name) ?: item.modifiedMs
                )
                when {
                    deleted == null -> L.t("En la papelera")
                    deleted.first().isDigit() -> L.t("Borrado el {0}", deleted)
                    else -> L.t("Borrado {0}", deleted)
                }
            }
            act.stack.last().kind == Kind.ARCHIVE ->
                // Dentro de un ZIP/RAR/7z no hay fecha por entrada.
                if (item.isDir) L.t("Carpeta") else humanSize(item.sizeBytes)
            item.isDir ->
                if (whenText != null) L.t("Carpeta · {0}", whenText) else L.t("Carpeta")
            else -> listOfNotNull(humanSize(item.sizeBytes), whenText)
                .joinToString(" · ")
        }
        row.contentDescription = buildString {
            append(
                when {
                    item.isDir -> L.t("Carpeta {0}", item.name)
                    selected -> L.t("{0}, seleccionado", displayName)
                    isFav -> L.t("{0}, favorito", displayName)
                    else -> displayName
                }
            )
            if (tag != null)
                append(L.t(", etiqueta {0}", L.t(tag.label.lowercase())))
        }
        if (!grid) {
            val dots = row.getChildAt(2)
            dots.contentDescription = L.t("Opciones de {0}", displayName)
            dots.setOnClickListener {
                if (act.stack.last().kind == Kind.TRASH) act.showTrashItemMenu(item)
                else act.showItemMenu(item)
            }
        }
    }
}


/** Metadatos FLAC/MP3 para filas de Audio (v1.1.4). */
private object AudioMetaCache {
    private val lock = Any()
    private val labels = HashMap<String, String>()
    private val pending = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "pluma-audio-meta").apply { isDaemon = true }
    }

    fun label(item: Item, key: String, done: (String) -> Unit): String? {
        synchronized(lock) {
            labels[key]?.let { return it }
            if (!pending.add(key)) return null
        }
        pool.execute {
            val label = runCatching { load(item) }.getOrNull()
                ?: AudioMetaModel.typeLabel(item.extension).orEmpty()
            synchronized(lock) {
                if (labels.size > 2000) labels.clear()
                labels[key] = label
                pending.remove(key)
            }
            done(label)
        }
        return null
    }

    private fun load(item: Item): String? {
        var durationMs = 0L
        var sampleRate = 0
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(item.path)
            durationMs = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                sampleRate = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_SAMPLERATE
                )?.toIntOrNull() ?: 0
            }
        } finally {
            runCatching { retriever.release() }
        }
        if (sampleRate <= 0) {
            val head = ByteArray(262_144)
            val read = java.io.FileInputStream(item.path).use { input ->
                var total = 0
                while (total < head.size) {
                    val n = input.read(head, total, head.size - total)
                    if (n <= 0) break
                    total += n
                }
                total
            }
            val bytes = head.copyOf(read)
            sampleRate = when (item.extension) {
                "flac" -> AudioMetaModel.parseFlacSampleRate(bytes)
                "mp3" -> AudioMetaModel.parseMp3SampleRate(bytes)
                else -> 0
            }
        }
        return AudioMetaModel.subtitle(item.extension, sampleRate, durationMs)
    }
}

/** Miniatura con caché en memoria (nunca el original
 *  completo). v0.3.3 (puntos 14 y 17): primero la miniatura
 *  que Android ya tiene en MediaStore (loadThumbnail), con
 *  respaldo a la decodificación de siempre si falla o el
 *  archivo no está indexado; las portadas de álbum
 *  (targetPx mayor) además se guardan en disco acotadas.
 *  La clave lleva fecha y tamaño: si el archivo cambia, la
 *  miniatura vieja no se reutiliza. El tag se fija siempre
 *  para que una miniatura tardía no pinte sobre otra celda
 *  reciclada.
 *
 *  v1.1.1: la decodificación ya no va directa a un pool
 *  FIFO sin límite. Al desplazar rápido se acumulaban
 *  cientos de trabajos de celdas ya fuera de pantalla y las
 *  visibles al parar esperaban detrás de todos (miniatura
 *  genérica). Ahora manda [ThumbJobs]: lo último pedido va
 *  primero, la misma clave no se decodifica dos veces, la
 *  cola tiene tope (salen los pedidos viejos) y antes de
 *  decodificar se comprueba que alguna celda siga esperando
 *  esa clave; si ya nadie la espera, se salta sin gastar
 *  tiempo. Al parar el desplazamiento, la lista rellena lo
 *  visible y vuelve a pedir lo que hubiera quedado fuera. */
internal fun MainActivity.loadThumb(item: Item, target: ImageView, targetPx: Int = 192) {
    val cacheKey =
        "${item.path}|${item.modifiedMs}|${item.sizeBytes}@$targetPx"
    target.tag = cacheKey
    val cached = thumbCache.get(cacheKey)
    if (cached != null) {
        target.setImageBitmap(cached)
        target.visibility = View.VISIBLE
        return
    }
    ThumbJobs.request(this, item, targetPx, cacheKey, target)
}

/**
 * Cola de decodificación de miniaturas (v1.1.1). Solo se
 * entregan al pool de la actividad los trabajos que van a
 * correr ya (máximo [ThumbPolicy.MAX_RUNNING]); el resto
 * espera aquí en orden LIFO acotado, para poder descartar
 * lo viejo y saltar lo que ya nadie espera. Referencias
 * débiles a actividad y celdas: nada se retiene si la
 * pantalla se cierra o la celda se recicla.
 */
private object ThumbJobs {

    private class Job(
        val key: String,
        val item: Item,
        val targetPx: Int,
        val act: WeakReference<MainActivity>,
        val targets: MutableList<WeakReference<ImageView>> =
            mutableListOf()
    ) {
        /** ¿Alguna celda sigue mostrando este archivo? */
        fun stillWanted(): Boolean =
            targets.any { it.get()?.tag == key }
    }

    private val lock = Any()
    private val queue = ThumbRequestQueue(ThumbPolicy.MAX_PENDING)
    private val jobs = HashMap<String, Job>()
    private val failures = HashMap<String, Long>()
    private var running = 0

    fun request(
        act: MainActivity, item: Item, targetPx: Int,
        key: String, target: ImageView
    ) {
        synchronized(lock) {
            if (ThumbPolicy.failureStillFresh(
                    failures[key], System.currentTimeMillis()
                )
            ) return
            val existing = jobs[key]
            if (existing != null) {
                // Misma miniatura ya en espera o decodificando:
                // esta celda se apunta al mismo trabajo.
                if (existing.targets.none { it.get() === target }) {
                    existing.targets.add(WeakReference(target))
                }
                return
            }
            val job = Job(key, item, targetPx, WeakReference(act))
            job.targets.add(WeakReference(target))
            jobs[key] = job
            // Al pasar el tope salen los pedidos más viejos
            // (fuera de pantalla); se olvidan del todo.
            for (dropped in queue.offer(key)) jobs.remove(dropped)
            dispatchLocked()
        }
    }

    /** Entrega trabajos al pool mientras haya hueco. Con [lock]. */
    private fun dispatchLocked() {
        while (running < ThumbPolicy.MAX_RUNNING) {
            val key = queue.poll() ?: return
            val job = jobs[key]
            if (job == null) continue
            val act = job.act.get()
            if (act == null || !job.stillWanted()) {
                // Pantalla cerrada o celda reciclada a otro
                // archivo: no se gasta una decodificación.
                jobs.remove(key)
                continue
            }
            running++
            try {
                act.thumbPool.execute { run(job) }
            } catch (e: Throwable) {
                running--
                jobs.remove(key)
            }
        }
    }

    private fun run(job: Job) {
        val act = job.act.get()
        // Segunda comprobación ya en el hilo de trabajo: la
        // celda pudo reciclarse entre el despacho y ahora.
        val bmp = if (act == null || !job.stillWanted()) null
        else try {
            act.decodeThumb(job.item, job.targetPx)
        } catch (e: Throwable) {
            null
        }
        val wanted = job.stillWanted()
        synchronized(lock) {
            running--
            jobs.remove(job.key)
            if (bmp == null && wanted) {
                // Fallo de verdad (no un salto por reciclada):
                // no reintentar en cada celda durante un rato.
                if (failures.size > 1024) failures.clear()
                failures[job.key] = System.currentTimeMillis()
            }
            dispatchLocked()
        }
        if (bmp != null && act != null) {
            act.thumbCache.put(job.key, bmp)
            val targets = job.targets.mapNotNull { it.get() }
            act.runOnUiThread {
                for (target in targets) {
                    if (target.tag == job.key) {
                        target.setImageBitmap(bmp)
                        target.visibility = View.VISIBLE
                    }
                }
            }
        }
    }
}

private fun MainActivity.decodeThumb(item: Item, targetPx: Int): Bitmap? {
    // Portada de álbum: primero la copia en disco.
    val isCover = targetPx > 192
    if (isCover) readCoverCache(item, targetPx)?.let { return it }
    val bmp = mediaStoreThumb(item, targetPx) ?: run {
        when {
            item.extension in VIDEO_EXTS ->
                ThumbnailUtils.createVideoThumbnail(
                    item.file, Size(targetPx, targetPx), null
                )
            item.extension == "ico" ->
                decodeIcoBitmap(item.file)?.first
            item.extension == "svg" -> null
            else -> {
                val bounds = BitmapFactory.Options()
                    .apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(item.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    null
                } else {
                    // Muestreo con presupuesto de píxeles
                    // (v1.1.1): una panorámica extrema ya no
                    // decodifica un bitmap de decenas de MB
                    // que tapaba la cola y expulsaba la caché.
                    val sample = ThumbPolicy.sampleSize(
                        bounds.outWidth, bounds.outHeight, targetPx
                    )
                    BitmapFactory.decodeFile(
                        item.path,
                        BitmapFactory.Options()
                            .apply { inSampleSize = sample }
                    )
                }
            }
        }
    }
    if (bmp != null && isCover) writeCoverCache(item, targetPx, bmp)
    return bmp
}

/** Miniatura del índice de Android. Null si el archivo no
 *  está indexado, es ICO/SVG (MediaStore no los miniaturiza
 *  como foto) o Android falla: el respaldo decodifica. */
private fun MainActivity.mediaStoreThumb(item: Item, targetPx: Int): Bitmap? {
    val ext = item.extension
    val isImage = ext in IMAGE_EXTS && ext != "ico" && ext != "svg"
    val isVideo = ext in VIDEO_EXTS
    if (!isImage && !isVideo) return null
    val uri = mediaUriByPath[item.path]
        ?: resolveMediaUri(item, isVideo) ?: return null
    return try {
        contentResolver.loadThumbnail(uri, Size(targetPx, targetPx), null)
    } catch (e: Throwable) {
        // URI vieja (archivo movido/reindexado): se olvida
        // para resolverla de nuevo la próxima vez.
        mediaUriByPath.remove(item.path)
        null
    }
}

/** Busca la URI de MediaStore de una ruta suelta (carpeta,
 *  Recientes, Favoritos) una sola vez y la recuerda. */
private fun MainActivity.resolveMediaUri(item: Item, isVideo: Boolean): Uri? {
    if (item.path in mediaUriMiss) return null
    val collection = if (isVideo)
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val found = try {
        contentResolver.query(
            collection, arrayOf("_id"), "_data = ?",
            arrayOf(item.path), null
        )?.use { c ->
            if (c.moveToFirst())
                ContentUris.withAppendedId(collection, c.getLong(0))
            else null
        }
    } catch (e: Throwable) {
        null
    }
    if (found != null) {
        if (mediaUriByPath.size > 60_000) mediaUriByPath.clear()
        mediaUriByPath[item.path] = found
    } else {
        if (mediaUriMiss.size > 20_000) mediaUriMiss.clear()
        mediaUriMiss.add(item.path)
    }
    return found
}

// Caché de portadas de álbum en disco (v0.3.3, punto 17):
// acotada a ~8 MB / 300 archivos, la más vieja sale primero.
// La clave incluye fecha y tamaño del archivo, así que una
// portada cambiada se regenera sola (invalidación).
private fun MainActivity.coverCacheFile(item: Item, targetPx: Int): File {
    val raw = "${item.path}|${item.modifiedMs}|${item.sizeBytes}@$targetPx"
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return File(File(cacheDir, "album-covers"), "$hash.webp")
}

private fun MainActivity.readCoverCache(item: Item, targetPx: Int): Bitmap? = try {
    val f = coverCacheFile(item, targetPx)
    if (f.isFile && f.length() > 0) {
        f.setLastModified(System.currentTimeMillis())
        BitmapFactory.decodeFile(f.path)
    } else null
} catch (e: Throwable) {
    null
}

private fun MainActivity.writeCoverCache(item: Item, targetPx: Int, bmp: Bitmap) {
    try {
        val f = coverCacheFile(item, targetPx)
        f.parentFile?.mkdirs()
        FileOutputStream(f).use { out ->
            bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, out)
        }
        pruneCoverCache(f.parentFile)
    } catch (e: Throwable) {
        // Sin caché en disco la portada igual se muestra.
    }
}

private fun MainActivity.pruneCoverCache(dir: File?) {
    try {
        val files = dir?.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        var count = files.size
        if (count <= 300 && total <= 8L * 1024 * 1024) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (count <= 300 && total <= 6L * 1024 * 1024) break
            total -= f.length()
            count--
            f.delete()
        }
    } catch (e: Throwable) {
        // La poda nunca debe tumbar la lista.
    }
}
