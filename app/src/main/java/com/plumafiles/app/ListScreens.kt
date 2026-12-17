package com.plumafiles.app

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import java.security.MessageDigest
import java.util.Locale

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
                if (active) ", seleccionado" else ""
            isClickable = true
            setOnClickListener { selectFolderTab(screen, parent) }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        })
    }
    chip("Todo · ${if (all.isNotEmpty()) all.size else mediaCounts[screen.title] ?: 0}", null)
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
    subtitleView?.text = "${visible.size} elementos"
    currentStatusView?.let {
        it.text = if (visible.isEmpty()) "No hay archivos en esta carpeta" else ""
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
// Como la galería que mostró el usuario: al entrar, cuadrícula de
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
    if (title == "Videos") "Todos" else "Todas"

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
                if (active) ", seleccionado" else ""
            isClickable = true
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        })
    }
    val mode = albumsMode(screen.title)
    if (albumOpen != null && albumOpenCategory == screen.title) {
        chip("Álbumes", true) { closeAlbum() }
    }
    chip("Álbumes", mode) {
        if (!mode) setAlbumsMode(screen, true)
        else if (albumOpen != null) closeAlbum()
    }
    chip("${albumAllLabel(screen.title)} en lista", !mode) {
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
        toast("No se pudo cambiar la vista")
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
        toast("No se pudo abrir el álbum «${album.label}»")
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
        setPadding(dp(12), dp(10), dp(12), dp(12))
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
            toast("No se pudieron armar los álbumes")
            emptyList()
        }
        applyListDiff(
            adapter, grid, albumRows(oldAlbums), albumRows(albums)
        )
        // v0.3.2: volver de un álbum deja la cuadrícula en
        // ese álbum, no arriba del todo (salvo que el usuario ya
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
            subtitleView?.text = "${loaded.size} elementos"
        }
        status.text = when {
            error != null -> error
            loaded.isEmpty() -> emptyText(screen)
            else -> ""
        }
        status.visibility =
            if (status.text.isEmpty()) View.GONE else View.VISIBLE
    }
    if (loading && albums.isEmpty()) {
        status.text = "Cargando…"
        status.visibility = View.VISIBLE
    }
    return frame
}

/** Filas para el diff por zonas (v0.3.40): identidad por
 *  ruta/clave y firma de todo lo que la fila muestra,
 *  incluida selección y favorito. */
internal fun MainActivity.itemRows(list: List<Item>): List<ListDiff.Row> {
    val favs = synchronized(favoritesLock) { favorites.toSet() }
    return list.map {
        ListDiff.Row(
            it.path,
            "${it.name}|${it.isDir}|${it.sizeBytes}|${it.modifiedMs}" +
                "|${it.path in selection}|${it.path in favs}"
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

internal class AlbumAdapter(
    private val act: MainActivity,
    private val screen: Screen
) : BaseAdapter() {
    override fun getCount() = act.albums.size
    override fun getItem(position: Int) = act.albums[position]
    override fun hasStableIds() = true
    override fun getItemId(position: Int) =
        ListDiff.stableId(act.albums[position].key)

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
        cell.addView(TextView(act).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(act.pal.text)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(act.dp(2), act.dp(6), act.dp(2), 0)
        })
        cell.addView(TextView(act).apply {
            textSize = 12.5f
            setTextColor(act.pal.accent)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(act.dp(2), 0, act.dp(2), 0)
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
            if (album.key == act.albumFavKey) "Favoritos" else album.label
        cell.contentDescription =
            "Álbum ${if (album.key == act.albumFavKey) "Favoritos" else album.label}, " +
            "${album.count} " +
            if (screen.title == "Videos") "videos" else "fotos"
        val noun = if (screen.title == "Videos") {
            if (album.count == 1) "video" else "videos"
        } else {
            if (album.count == 1) "foto" else "fotos"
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
        if (list is ListView) list.setSelectionFromTop(pos, top)
        else list.setSelection(pos)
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
        // que reordene los álbumes no mueva a el usuario de sitio.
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
            subtitleView?.text = "${freshAll.size} elementos"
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
        subtitleView?.text = "${fresh.size} elementos"
    else
        selectionTitleView?.text = "${selection.size} seleccionado(s)"
    currentStatusView?.let {
        it.text = when {
            fresh.isNotEmpty() -> ""
            albumOpen == albumFavKey && albumOpenCategory == screen.title ->
                if (screen.title == "Videos") "Ya no hay videos favoritos"
                else "Ya no hay fotos favoritas"
            albumOpen != null && albumOpenCategory == screen.title ->
                "No hay archivos en este álbum"
            isTabbedCategory(screen) && allItems.isNotEmpty() ->
                "No hay archivos en esta carpeta"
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

/** Cuando el escaneo termina y el usuario ya está viendo la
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
        Kind.HOME -> "Navega, ligero como una pluma"
        Kind.FOLDER -> (screen.path ?: rootPath)
            .removePrefix(rootPath).ifEmpty { "Almacenamiento interno" }
        Kind.TRASH -> if (itemsScreen == screen)
            "${itemsCount} elementos en la papelera"
        else "Lo borrado vive aquí hasta que lo vacíes"
        Kind.SEARCH -> if (pendingLocalSearch?.first == screen.query)
            "Resultados en esta ventana"
        else "Resultados en todo el almacenamiento"
        Kind.FAVORITES -> if (itemsScreen == screen)
            "${itemsCount} favorito(s)"
        else "Tus archivos marcados como favoritos"
        Kind.DUPLICATES -> when {
            duplicateLoading -> "Buscando copias exactas…"
            duplicateGroups.isNotEmpty() ->
                "${duplicateGroups.size} grupo(s) · " +
                    "${humanSize(duplicateGroups.sumOf { it.recoverableBytes })} recuperables"
            duplicateReport != null -> "Sin duplicados exactos"
            else -> "Copias exactas de tus archivos"
        }
        Kind.SPACE_MAP -> {
            val cached = spaceCache[screen.path ?: rootPath]?.map
            when {
                spaceLoadingPath == (screen.path ?: rootPath) ->
                    "Calculando espacio…"
                cached != null ->
                    "${humanSize(RustSafe.count(cached.totalBytes))} · " +
                        "${RustSafe.formatCount(cached.fileCount)} archivo(s)"
                else -> "Qué carpetas pesan más"
            }
        }
        Kind.ARCHIVE -> if (screen.query.isNullOrEmpty())
            "Comprimido · ${File(screen.path ?: "").name}"
        else "Comprimido · /${screen.query}"
        // Categorías/Recientes/Grandes: solo el conteo real de
        // ESTA ventana; mientras carga, el conteo de Inicio en
        // categorías o «Cargando…», nunca el de otra pantalla.
        else -> when {
            itemsScreen == screen && itemsCount > 0 ->
                "${itemsCount} elementos"
            screen.kind == Kind.CATEGORY ->
                mediaCounts[screen.title]?.let { "$it elementos" }
                    ?: "Cargando…"
            itemsScreen == screen -> "${itemsCount} elementos"
            else -> "Cargando…"
        }
    }
    // Álbum abierto (v0.3.1): el encabezado lleva su nombre y
    // la flecha vuelve a la cuadrícula de álbumes, no a Inicio.
    val albumTitle = if (albumOpen != null &&
        albumOpenCategory == screen.title &&
        screen.kind == Kind.CATEGORY
    ) albumOpenLabel else null
    return header(
        albumTitle ?: screen.title, subtitle,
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
            contentDescription = "Carpeta $label" +
                if (current) ", carpeta actual" else ""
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
                            File(target).name.ifEmpty { "Interno" }, target))
                    }
                    render()
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        })
    }
    chip("Interno", rootPath, parts.isEmpty())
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
            setPadding(dp(10), dp(10), dp(10), dp(10))
            verticalSpacing = dp(10)
            horizontalSpacing = dp(10)
        }
    } else {
        ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(pal.divider)
            dividerHeight = 1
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
        // salvo que el usuario ya se haya movido mientras cargaba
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
                Kind.CATEGORY, Kind.RECENT, Kind.LARGE -> "${visible.size} elementos"
                Kind.FAVORITES -> "${visible.size} favorito(s)"
                Kind.TRASH -> "${visible.size} elementos en la papelera"
                else -> subtitleView?.text
            }
        }
        status.text = when {
            error != null -> error
            visible.isEmpty() && albumOpen == albumFavKey &&
                albumOpenCategory == screen.title ->
                if (screen.title == "Videos") "Ya no hay videos favoritos"
                else "Ya no hay fotos favoritas"
            visible.isEmpty() && albumOpen != null &&
                albumOpenCategory == screen.title ->
                "No hay archivos en este álbum"
            visible.isEmpty() && isTabbedCategory(screen) &&
                loaded.isNotEmpty() -> "No hay archivos en esta carpeta"
            visible.isEmpty() -> emptyText(screen)
            else -> ""
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
    }
    if (loading && items.isEmpty()) {
        status.text = "Cargando…"
        status.visibility = View.VISIBLE
    }
    return frame
}

private fun MainActivity.emptyText(screen: Screen): String = when (screen.kind) {
    Kind.TRASH -> "La papelera está vacía"
    Kind.SEARCH -> "Sin resultados para «${screen.query}»"
    Kind.FOLDER -> "Esta carpeta está vacía"
    Kind.ARCHIVE -> "Este comprimido está vacío"
    Kind.FAVORITES -> "Aún no tienes favoritos.\n" +
        "Marca uno desde su menú: «Marcar como favorito»"
    Kind.DUPLICATES -> "No se encontraron duplicados exactos"
    Kind.SPACE_MAP -> "Esta carpeta está vacía"
    else -> "No hay archivos aquí todavía"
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
                                error = "No se pudo leer el índice " +
                                    "de Android.\nEscaneando tu " +
                                    "almacenamiento, un momento…"
                                emptyList()
                            }
                            media.isEmpty() &&
                                (mediaCounts[cat.title] ?: 0) > 0 -> {
                                error = "Escaneando tu " +
                                    "almacenamiento por primera vez…"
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
                    "El motor interno no pudo cargar en este teléfono.\n" +
                    "Avísale a el usuario con una captura de esta pantalla."
                else "No se pudo abrir.\nAndroid protege algunas carpetas " +
                "(como Android/data de otras apps)."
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
                done(emptyList(), "Escaneando tu almacenamiento por primera vez…")
            } else {
                done(result, error)
            }
        }
    }
}

internal class ItemAdapter(private val act: MainActivity) : BaseAdapter() {
    override fun getCount() = act.items.size
    override fun getItem(position: Int) = act.items[position]
    override fun hasStableIds() = true
    override fun getItemId(position: Int) =
        ListDiff.stableId(act.items[position].path)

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
        row.addView(iconBox)
        val texts = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = if (grid) LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ) else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(TextView(act).apply {
            textSize = if (grid) 12.5f else 15.5f
            setTextColor(act.pal.text)
            maxLines = if (grid) 2 else 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            if (grid) gravity = Gravity.CENTER
        })
        texts.addView(TextView(act).apply {
            textSize = 12.5f
            setTextColor(act.pal.muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            if (grid) gravity = Gravity.CENTER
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
            act.loadThumb(item, thumb)
        }
        val texts = row.getChildAt(1) as LinearLayout
        val isFav = !item.isDir && synchronized(act.favoritesLock) {
            item.path in act.favorites
        }
        (texts.getChildAt(0) as TextView).text =
            if (isFav) "${item.name} · favorito" else item.name
        val sub = texts.getChildAt(1) as TextView
        // v0.2.6: sin rutas en ninguna lista (pedido de el usuario):
        // el subtítulo es «tamaño · tiempo relativo» y en
        // carpetas «Carpeta · tiempo». La ruta completa sigue
        // en ⋮ → Detalles y, en la papelera, al restaurar.
        sub.ellipsize = android.text.TextUtils.TruncateAt.END
        val whenText = relativeTime(item.modifiedMs)
        sub.text = when {
            act.stack.last().kind == Kind.TRASH -> {
                val deleted = relativeTime(
                    act.trashDeletedAt(item.name) ?: item.modifiedMs
                )
                when {
                    deleted == null -> "En la papelera"
                    deleted.first().isDigit() -> "Borrado el $deleted"
                    else -> "Borrado $deleted"
                }
            }
            act.stack.last().kind == Kind.ARCHIVE ->
                // Dentro de un ZIP/RAR/7z no hay fecha por entrada.
                if (item.isDir) "Carpeta" else humanSize(item.sizeBytes)
            item.isDir ->
                if (whenText != null) "Carpeta · $whenText" else "Carpeta"
            else -> listOfNotNull(humanSize(item.sizeBytes), whenText)
                .joinToString(" · ")
        }
        row.contentDescription = when {
            item.isDir -> "Carpeta ${item.name}"
            selected -> "${item.name}, seleccionado"
            isFav -> "${item.name}, favorito"
            else -> item.name
        }
        if (!grid) {
            val dots = row.getChildAt(2)
            dots.contentDescription = "Opciones de ${item.name}"
            dots.setOnClickListener {
                if (act.stack.last().kind == Kind.TRASH) act.showTrashItemMenu(item)
                else act.showItemMenu(item)
            }
        }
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
 *  reciclada. */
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
    thumbPool.execute {
        val bmp = try {
            decodeThumb(item, targetPx)
        } catch (e: Throwable) {
            null
        }
        if (bmp != null) {
            thumbCache.put(cacheKey, bmp)
            runOnUiThread {
                if (target.tag == cacheKey) {
                    target.setImageBitmap(bmp)
                    target.visibility = View.VISIBLE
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
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= targetPx &&
                    bounds.outHeight / (sample * 2) >= targetPx
                ) sample *= 2
                BitmapFactory.decodeFile(
                    item.path,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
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
