package com.plumafiles.app

import android.content.ContentResolver
import android.content.ContentUris
import android.content.SharedPreferences
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Catálogo de Pluma Files (v0.3.4, primera rebanada de
 * arquitectura, punto 2 de la auditoría): la única pieza que
 * sabe de dónde salen las listas y los conteos de categorías.
 *
 * Antes esto vivía dentro de MainActivity (4,307 líneas) y los
 * bugs de «dice 2 elementos» o «0 elementos» nacían de que el
 * conteo rápido de MediaStore, la lista instantánea y el
 * escaneo Rust se desincronizaban en sitios distintos. Ahora
 * las tres fuentes viven aquí, con la misma definición de
 * categoría, el mismo filtro de miniaturas y el mismo orden;
 * MainActivity solo pinta y guarda el estado de navegación.
 *
 * Es código movido tal cual desde MainActivity (ponytail lite:
 * mover, no reescribir). Sin estado propio: cada función recibe
 * lo que necesita (raíz, papelera, orden, favoritos) y devuelve
 * lista o conteo, así se puede probar en JVM sin teléfono.
 */

data class Category(val title: String, val icon: PromoIcon, val exts: Set<String>?)

val CATEGORIES = listOf(
    Category("Imágenes", PromoIcon.WALLPAPER, IMAGE_EXTS),
    Category("Videos", PromoIcon.FILM, VIDEO_EXTS),
    Category("Audio", PromoIcon.MUSIC, AUDIO_EXTS),
    Category("Documentos", PromoIcon.DOC, DOC_EXTS),
    Category("Descargas", PromoIcon.DOWNLOAD, null),
    Category("APK", PromoIcon.PACKAGE, setOf("apk"))
)

data class FolderTab(
    val parent: String, val label: String,
    val count: Int, val latestMs: Long
)

data class Album(
    val key: String, val label: String, val count: Int,
    val cover: Item, val latestMs: Long
)


object Catalog {

    /** El botón ▶ de la tarjeta de álbum es solo de Videos.
     *  En Imágenes nunca va (regresión v0.3.6-v0.3.8: salía en
     *  todas las tarjetas porque el llenado tronaba antes de
     *  ocultarlo). */
    fun albumShowsPlay(title: String): Boolean = title == "Videos"

    fun persistCounts(
        prefs: SharedPreferences, counts: Map<String, Int>,
        showHidden: Boolean = false
    ) {
        val ed = prefs.edit()
        counts.forEach { (title, v) -> ed.putInt("count_$title", v) }
        ed.putInt("counts_filter_version", 11)
        // v0.3.18: los conteos guardados solo valen para el
        // mismo ajuste de archivos ocultos con que se contaron.
        ed.putBoolean("counts_show_hidden", showHidden)
        ed.apply()
    }

    /**
     * Archivos ocultos (v0.3.18, punto 6): nombre que empieza
     * con punto, o dentro de una carpeta que empieza con
     * punto. Por defecto no se muestran; el ajuste los enseña
     * en carpetas, categorías, búsqueda, Recientes/Grandes y
     * conteos por igual. .thumbnails es otra cosa: queda
     * fuera de categorías siempre, se muestren o no ocultos.
     */
    fun isHiddenName(name: String): Boolean =
        name.length > 1 && name.startsWith(".")

    fun isHidden(item: Item, rootPath: String): Boolean {
        val rel = item.path.removePrefix(rootPath).trim('/')
        if (rel.isEmpty()) return false
        return rel.split('/').any { isHiddenName(it) }
    }

    fun visible(
        list: List<Item>, showHidden: Boolean, rootPath: String
    ): List<Item> =
        if (showHidden) list
        else list.filterNot { isHidden(it, rootPath) }

    /** Miniaturas que genera Android (v0.1.11): fuera de
     *  categorías, Recientes y Archivos grandes, en conteos y
     *  listas. La navegación por carpetas no filtra: si Kevin
     *  entra a mano a una carpeta .thumbnails, la ve normal. */
    fun isThumbnail(item: Item): Boolean = item.path.contains("/.thumbnails/")

    /** Conteo desde el índice escaneado (el que coincide con la lista). */
    fun scanCount(
        cat: Category, cache: List<Item>, rootPath: String,
        showHidden: Boolean = false
    ): Int =
        visible(cache, showHidden, rootPath).count {
            !isThumbnail(it) && if (cat.title == "Descargas") {
                it.parentPath == File(rootPath, "Download").path
            } else {
                it.extension in (cat.exts ?: emptySet())
            }
        }

    /** Tipos MIME de Documentos, equivalentes a DOC_EXTS. */
    private val docMimes = arrayOf(
        "application/pdf", "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "text/plain", "text/markdown",
        "application/vnd.oasis.opendocument.text",
        "application/vnd.oasis.opendocument.spreadsheet",
        "application/vnd.oasis.opendocument.presentation",
        "application/rtf", "text/rtf", "text/csv", "application/json",
        "application/epub+zip"
    )

    // v0.1.11: fuera las miniaturas de Android (segmento
    // .thumbnails en la ruta), igual que en el escaneo Rust, para
    // que conteo rápido y lista coincidan.
    private val noThumbsSelection = "(relative_path IS NULL OR (" +
        "relative_path NOT LIKE '%/.thumbnails/%' AND " +
        "relative_path NOT LIKE '.thumbnails/%'))"

    /** Dónde vive cada categoría en MediaStore: la misma fuente
     *  para contar (v0.1.9) y para listar al instante (v0.2.2). */
    // Sin ocultos: ni nombre con punto ni carpeta con punto.
    // (En SQL, '.' es literal en LIKE; '%' es el comodín.)
    private val noHiddenSelection =
        "(_display_name NOT LIKE '.%' AND " +
            "(relative_path IS NULL OR (" +
            "relative_path NOT LIKE '.%' AND " +
            "relative_path NOT LIKE '%/.%')))"

    private fun mediaCategoryQuery(
        cat: Category, showHidden: Boolean = false
    ): Triple<Uri, String?, Array<String>?> {
        val files = MediaStore.Files.getContentUri("external")
        val base = if (showHidden) noThumbsSelection
            else noThumbsSelection + " AND " + noHiddenSelection
        return when (cat.title) {
            "Imágenes" -> Triple(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                base, null
            )
            "Videos" -> Triple(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                base, null
            )
            "Audio" -> Triple(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                base, null
            )
            "Documentos" -> Triple(
                files,
                "mime_type IN (" + docMimes.joinToString(",") { "?" } +
                    ") AND " + base,
                docMimes
            )
            // Descargas: archivos directos en Download/, como
            // contaba el escaneo (sin subcarpetas). mime_type no
            // nulo deja fuera las carpetas que Files también indexa.
            "Descargas" -> Triple(
                files,
                "relative_path IN (?, ?) AND mime_type IS NOT NULL AND " +
                    base,
                arrayOf("Download/", "Download")
            )
            else -> Triple( // APK
                files, "mime_type = ? AND " + base,
                arrayOf("application/vnd.android.package-archive")
            )
        }
    }

    /** Lista de una categoría desde el índice de Android (v0.2.2):
     *  al entrar ya no se espera el escaneo Rust completo, que
     *  sigue detrás para búsqueda/Recientes/Grandes y reconcilia
     *  al terminar. Null si MediaStore falla. Corre en segundo
     *  plano. Sin permisos nuevos. */
    fun queryMediaCategory(
            resolver: ContentResolver, cat: Category,
            rootPath: String, trashPath: String, sortMode: Int,
            mediaUriByPath: ConcurrentHashMap<String, Uri>,
            mediaUriMiss: MutableSet<String>,
            showHidden: Boolean = false
        ): List<Item>? {
        val (uri, selection, args) = mediaCategoryQuery(cat, showHidden)
        return try {
            val projection = arrayOf(
                "_id", "_data", "_display_name", "_size",
                "date_modified", "relative_path"
            )
            val byPath = linkedMapOf<String, Item>()
            resolver.query(uri, projection, selection, args, null)
                ?.use { c ->
                    val iId = c.getColumnIndex("_id")
                    val iData = c.getColumnIndex("_data")
                    val iName = c.getColumnIndex("_display_name")
                    val iSize = c.getColumnIndex("_size")
                    val iDate = c.getColumnIndex("date_modified")
                    val iRel = c.getColumnIndex("relative_path")
                    while (c.moveToNext()) {
                        val data = if (iData >= 0 && !c.isNull(iData))
                            c.getString(iData) else null
                        val name = (if (iName >= 0 && !c.isNull(iName))
                            c.getString(iName) else null)
                            ?: data?.let { File(it).name }
                            ?: continue
                        if (name.isEmpty()) continue
                        val rel = if (iRel >= 0 && !c.isNull(iRel))
                            c.getString(iRel) else null
                        val path = data ?: rel?.let {
                            File(File(rootPath, it), name).path
                        } ?: continue
                        val item0 = Item(path, name, false, 0, 0)
                        if (isThumbnail(item0)) continue
                        if (!showHidden && isHidden(item0, rootPath))
                            continue
                        if (path.startsWith("$trashPath/")) continue
                        // Misma extensión que mostraría el escaneo,
                        // para que al reconciliar no aparezca ni
                        // desaparezca nada por clasificación.
                        if (cat.exts != null && item0.extension !in cat.exts)
                            continue
                        var size = if (iSize >= 0 && !c.isNull(iSize))
                            c.getLong(iSize) else 0L
                        var modified = if (iDate >= 0 && !c.isNull(iDate))
                            c.getLong(iDate) * 1000 else 0L
                        if (size <= 0 || modified <= 0) {
                            val f = File(path)
                            if (size <= 0) size = f.length()
                            if (modified <= 0) modified = f.lastModified()
                        }
                        byPath[path] = Item(path, name, false, size, modified)
                        // URI para loadThumbnail (solo imágenes y
                        // videos: son las colecciones que traen
                        // miniatura del sistema).
                        if (iId >= 0 && !c.isNull(iId) &&
                            (cat.title == "Imágenes" || cat.title == "Videos")
                        ) {
                            if (mediaUriByPath.size > 60_000)
                                mediaUriByPath.clear()
                            mediaUriByPath[path] =
                                ContentUris.withAppendedId(uri, c.getLong(iId))
                            mediaUriMiss.remove(path)
                        }
                    }
                } ?: return null
            sorted(byPath.values.toList(), sortMode)
        } catch (e: Throwable) {
            null
        }
    }

    /** Lista de categoría desde el escaneo Rust (la que reconcilia
     *  archivos sin indexar o en carpetas .nomedia). */
    fun scanCategoryList(
        cat: Category, cache: List<Item>, rootPath: String,
        showHidden: Boolean = false
    ): List<Item> =
        visible(cache, showHidden, rootPath).filter {
            !isThumbnail(it) && if (cat.title == "Descargas") {
                it.parentPath == File(rootPath, "Download").path
            } else {
                it.extension in (cat.exts ?: emptySet())
            }
        }


    // ---------- Pestañas por carpeta (v0.2.7) ----------


    /** Una pestaña por carpeta con contenido de la categoría,
     *  ordenadas por cantidad y luego por recencia. Solo nombre de
     *  carpeta (Kevin pidió sin rutas en listas); si dos carpetas
     *  se llaman igual, un sufijo corto con la carpeta padre las
     *  distingue sin mostrar la ruta completa. */
    fun folderTabs(all: List<Item>, rootPath: String): List<FolderTab> {
        val grouped = all.filter { !it.isDir }.groupBy { it.parentPath }
        fun baseLabel(parent: String): String =
            if (parent == rootPath || parent.isEmpty()) L.t("Interno")
            else File(parent).name.ifEmpty { L.t("Interno") }
        val baseCounts = grouped.keys.groupingBy { baseLabel(it) }.eachCount()
        val used = mutableSetOf<String>()
        return grouped.map { (parent, files) ->
            val base = baseLabel(parent)
            var label = base
            if ((baseCounts[base] ?: 0) > 1) {
                val grand = File(parent).parentFile?.name
                    ?.takeIf { it.isNotEmpty() && it != "0" } ?: L.t("Interno")
                label = "$base · $grand"
            }
            if (!used.add(label)) {
                var n = 2
                while (!used.add("$label ($n)")) n++
                label = "$label ($n)"
            }
            FolderTab(
                parent, label, files.size,
                files.maxOfOrNull { it.modifiedMs } ?: 0L
            )
        }.sortedWith(
            compareByDescending<FolderTab> { it.count }
                .thenByDescending { it.latestMs }
                .thenBy { it.label.lowercase(Locale.US) }
        )
    }

    fun latestOf(list: List<Item>): Item =
        list.maxWithOrNull(
            compareBy<Item> { it.modifiedMs }
                .thenBy { it.name.lowercase(Locale.US) }
        ) ?: list.first()


    /** Álbumes desde la lista completa de la categoría (MediaStore
     *  al instante o escaneo Rust reconciliado; .thumbnails ya
     *  viene excluido de ambas fuentes). Agrupar 30 mil archivos
     *  es trabajo de milisegundos; las portadas se decodifican
     *  muestreadas y con caché en loadThumb. */
    fun computeAlbums(
        title: String, all: List<Item>, favorites: Set<String>,
        allKey: String, favKey: String, rootPath: String
    ): List<Album> {
        if (all.isEmpty()) return emptyList()
        val result = mutableListOf<Album>()
        val coverAll = latestOf(all)
        result.add(
            Album(
                allKey, if (title == "Videos") L.t("Todos") else L.t("Todas"), all.size,
                coverAll, coverAll.modifiedMs
            )
        )
        val favItems = all.filter { it.path in favorites }
        if (favItems.isNotEmpty()) {
            val cover = latestOf(favItems)
            result.add(
                Album(
                    favKey, L.t("Favoritos"), favItems.size,
                    cover, cover.modifiedMs
                )
            )
        }
        val grouped = all.filter { !it.isDir }.groupBy { it.parentPath }
        // Etiquetas (con sufijo si se repiten) reusando las de las
        // pestañas por carpeta, para que se llamen igual en ambas
        // vistas.
        val folderAlbums = folderTabs(all, rootPath).mapNotNull { tab ->
            val files = grouped[tab.parent] ?: return@mapNotNull null
            val cover = latestOf(files)
            Album(tab.parent, tab.label, files.size, cover, cover.modifiedMs)
        }.sortedWith(
            compareByDescending<Album> { it.latestMs }
                .thenByDescending { it.count }
                .thenBy { it.label.lowercase(Locale.US) }
        )
        result.addAll(folderAlbums)
        return result
    }

    /** Conteos desde el índice de Android. Sin permisos nuevos: con
     *  «Acceso a todos los archivos» MediaStore responde completo.
     *  Si algo falla, esa categoría simplemente no se actualiza y
     *  queda el conteo guardado o el del escaneo de respaldo. */
    fun queryMediaCounts(
        resolver: ContentResolver, showHidden: Boolean = false
    ): Map<String, Int> {
        fun count(uri: Uri, selection: String?, args: Array<String>?): Int? =
            try {
                resolver.query(uri, arrayOf("_id"), selection, args, null)
                    ?.use { it.count }
            } catch (e: Throwable) {
                null
            }
        val result = mutableMapOf<String, Int>()
        for (cat in CATEGORIES) {
            val (uri, selection, args) =
                mediaCategoryQuery(cat, showHidden)
            count(uri, selection, args)?.let { result[cat.title] = it }
        }
        return result
    }

    fun sorted(list: List<Item>, sortMode: Int): List<Item> {
        val byName = compareBy<Item> { it.name.lowercase(Locale.US) }
        return when (sortMode) {
            1 -> list.sortedWith(compareByDescending<Item> { it.isDir }
                .thenByDescending { it.modifiedMs }.then(byName))
            2 -> list.sortedWith(compareByDescending<Item> { it.isDir }
                .thenByDescending { it.sizeBytes }.then(byName))
            else -> list.sortedWith(compareByDescending<Item> { it.isDir }.then(byName))
        }
    }

}
