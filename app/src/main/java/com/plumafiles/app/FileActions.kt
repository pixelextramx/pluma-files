package com.plumafiles.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.json.JSONObject
import uniffi.pluma_core.TrashRecord
import uniffi.pluma_core.copyItems
import uniffi.pluma_core.createFolder
import uniffi.pluma_core.deletePermanent
import uniffi.pluma_core.folderSize
import uniffi.pluma_core.listDir
import uniffi.pluma_core.moveItems
import uniffi.pluma_core.renameItem
import uniffi.pluma_core.restoreItems
import uniffi.pluma_core.trashItems
import java.io.File

/**
 * Zona Acciones de archivo, extraída de MainActivity en
 * v0.3.23 (arquitectura por zonas, cuarta entrega). Son
 * funciones de extensión sobre MainActivity: mismo estado,
 * misma lógica y mismo aspecto; solo cambia dónde vive el
 * código, para que un arreglo aquí no toque las listas ni
 * los comprimidos ni al revés. Aquí viven copiar/mover con
 * su selector de destino, renombrar, crear carpeta, la
 * papelera con deshacer/restaurar/vaciar y su índice, los
 * menús por archivo, la selección múltiple con su barra,
 * compartir (vía shareFiles de FileUtils), detalles,
 * favoritos marcar/desmarcar, abrir con otra app (en el
 * menú) y el instalador de APK. El estado (selección,
 * selector, papelera, favoritos) sigue en MainActivity.
 */

// ---------- Favoritos (v0.3.1) ----------

internal fun MainActivity.isFavorite(item: Item): Boolean =
    synchronized(favoritesLock) { item.path in favorites }

private fun MainActivity.toggleFavorite(item: Item) {
    try {
        val nowFav = synchronized(favoritesLock) {
            val added = if (item.path in favorites) {
                favorites.remove(item.path); false
            } else {
                favorites.add(item.path); true
            }
            Favorites.save(this, favorites.toSet())
            added
        }
        toast(
            if (nowFav) L.t("Marcado como favorito")
            else L.t("Quitado de favoritos")
        )
        render()
    } catch (e: Throwable) {
        toast(L.t("No se pudo guardar el favorito"))
    }
}

/** Limpieza automática: marcas cuyo archivo ya no existe se
 *  quitan solas al cargar (solo la marca, ningún archivo). */
internal fun MainActivity.pruneFavoritesAsync() {
    val marked = synchronized(favoritesLock) { favorites.toList() }
    if (marked.isEmpty()) return
    bg.execute {
        val existing = marked.filter { File(it).isFile }
        if (existing.size != marked.size) {
            synchronized(favoritesLock) {
                favorites.retainAll(existing.toSet())
                Favorites.save(this, favorites.toSet())
            }
            runOnUiThread {
                val top = stack.last()
                if (picker == null && selection.isEmpty() &&
                    (top.kind == Kind.HOME ||
                        top.kind == Kind.FAVORITES || isAlbumsGrid(top))
                ) render()
            }
        }
    }
}

/** Renombrar/mover desde la app conserva el favorito: la
 *  marca sigue a la ruta nueva (también dentro de una carpeta
 *  renombrada o movida). */
private fun MainActivity.remapFavorites(oldPath: String, newPath: String) {
    if (oldPath == newPath) return
    synchronized(favoritesLock) {
        var changed = false
        val updated = favorites.map { path ->
            when {
                path == oldPath -> { changed = true; newPath }
                path.startsWith("$oldPath/") -> {
                    changed = true
                    newPath + path.removePrefix(oldPath)
                }
                else -> path
            }
        }
        if (changed) {
            favorites.clear()
            favorites.addAll(updated)
            Favorites.save(this, favorites.toSet())
        }
    }
}

// ---------- Etiquetas de colores (v1.0.6) ----------

internal fun MainActivity.tagColorFor(item: Item): TagColor? =
    synchronized(tagsLock) { TagRules.color(tags[item.path]) }

private fun MainActivity.setTag(item: Item, colorId: String?) {
    try {
        synchronized(tagsLock) {
            if (colorId == null) tags.remove(item.path)
            else tags[item.path] = colorId
            Tags.save(this, tags.toMap())
        }
        val color = TagRules.color(colorId)
        toast(
            if (color != null) L.t("Etiqueta {0} puesta", L.t(color.label.lowercase()))
            else L.t("Etiqueta quitada")
        )
        render()
    } catch (e: Throwable) {
        toast(L.t("No se pudo guardar la etiqueta"))
    }
}

/** Hoja promo para elegir color: punto grande de cada color,
 *  el actual con check, y «Quitar etiqueta» si ya tiene. */
private fun MainActivity.showTagSheet(item: Item) {
    val ppal = promoPalette(this)
    val current = tagColorFor(item)
    val (dialog, sheet) = plumaBottomSheet()
    sheet.addView(TextView(this).apply {
        text = L.t("Etiqueta")
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ppal.text)
    })
    sheet.addView(TextView(this).apply {
        text = item.name
        textSize = 13.5f
        setTextColor(ppal.muted)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        setPadding(0, dp(3), 0, dp(14))
    })
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    TAG_COLORS.forEach { color ->
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            setPadding(dp(2), dp(8), dp(2), dp(8))
            isClickable = true
            isFocusable = true
            contentDescription = L.t("Etiqueta {0}", L.t(color.label.lowercase())) +
                if (current?.id == color.id) L.t(", actual") else ""
            setOnClickListener {
                dialog.dismiss()
                setTag(item, color.id)
            }
        }
        val dot = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            background = android.graphics.drawable.GradientDrawable()
                .apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(color.argb)
                    if (current?.id == color.id) setStroke(
                        dp(3).coerceAtLeast(1), ppal.text
                    )
                }
        }
        if (current?.id == color.id) {
            dot.addView(PromoIconView(
                this, PromoIcon.CHECK, Color.WHITE
            ).apply {
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24))
                    .apply { gravity = Gravity.CENTER }
            })
        }
        cell.addView(dot)
        cell.addView(TextView(this).apply {
            text = L.t(color.label)
            textSize = 12f
            setTextColor(ppal.text)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })
        row.addView(cell)
    }
    sheet.addView(row)
    if (current != null) {
        sheet.addView(TextView(this).apply {
            text = L.t("Quitar etiqueta")
            textSize = 16f
            setTextColor(Color.rgb(248, 113, 113))
            gravity = Gravity.CENTER
            minHeight = dp(52)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            isFocusable = true
            contentDescription = L.t("Quitar etiqueta")
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnClickListener {
                dialog.dismiss()
                setTag(item, null)
            }
        })
    }
    dialog.show()
}

/** Limpieza automática: marcas cuyo archivo o carpeta ya no
 *  existe se quitan solas al cargar (solo la marca). Lo que
 *  está en la papelera conserva su ruta original, así que
 *  no se poda: al restaurar la etiqueta sigue. */
internal fun MainActivity.pruneTagsAsync() {
    val marked = synchronized(tagsLock) { tags.keys.toList() }
    if (marked.isEmpty()) return
    bg.execute {
        // Lo que está en la papelera no se poda: su ruta
        // original no existe ahora, pero al restaurar la
        // etiqueta debe seguir ahí.
        val inTrash = trashOriginalPaths()
        val existing = marked.filter { path ->
            File(path).exists() || inTrash.any {
                path == it || path.startsWith("$it/")
            }
        }
        if (existing.size != marked.size) {
            synchronized(tagsLock) {
                tags.keys.retainAll(existing.toSet())
                Tags.save(this, tags.toMap())
            }
            runOnUiThread {
                val top = stack.last()
                if (picker == null && selection.isEmpty() &&
                    (top.kind == Kind.HOME || top.kind == Kind.TAGS)
                ) render()
            }
        }
    }
}

/** Renombrar/mover conserva la etiqueta, como el favorito. */
internal fun MainActivity.remapTags(oldPath: String, newPath: String) {
    if (oldPath == newPath) return
    synchronized(tagsLock) {
        val updated = TagRules.remap(tags, oldPath, newPath)
        if (updated != tags) {
            tags.clear()
            tags.putAll(updated)
            Tags.save(this, tags.toMap())
        }
    }
}

/** Borrar para siempre limpia la marca de lo borrado. */
private fun MainActivity.clearTagsFor(paths: Collection<String>) {
    if (paths.isEmpty()) return
    synchronized(tagsLock) {
        val updated = TagRules.removePaths(tags, paths)
        if (updated.size != tags.size) {
            tags.clear()
            tags.putAll(updated)
            Tags.save(this, tags.toMap())
        }
    }
}

internal fun MainActivity.selectionHeader(): View {
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(navy)
        setPadding(dp(8), dp(10), dp(8), dp(6))
    }
    applyStatusBarPadding(bar, 10)
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    row.addView(headerButton(PromoIcon.CLOSE, L.t("Cerrar selección")) { selection.clear(); render() })
    row.addView(TextView(this).apply {
        text = L.t("{0} seleccionado(s)", selection.size)
        selectionTitleView = this
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    bar.addView(row)
    val actions = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    val selected = items.filter { it.path in selection }
    fun action(label: String, fn: () -> Unit) {
        // v1.0.2: icono dibujado turquesa junto a la etiqueta,
        // mismo estilo que el menú de archivo.
        val danger = label.startsWith("Borrar") ||
            label.startsWith("Delete")
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            isClickable = true
            isFocusable = true
            contentDescription = a11yLabelFor(label)
            setOnClickListener { fn() }
        }
        row.addView(PromoIconView(
            this, PlumaMenuRules.iconFor(label),
            if (danger) Color.rgb(248, 113, 113)
            else Color.rgb(45, 212, 191)
        ).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
        })
        row.addView(TextView(this).apply {
            text = label
            textSize = 14.5f
            setTextColor(
                if (danger) Color.rgb(248, 113, 113) else Color.WHITE)
            setPadding(dp(7), 0, 0, 0)
        })
        actions.addView(row)
    }
    action(L.t("Compartir")) { shareFiles(this, selected) }
    if (stack.last().kind != Kind.TRASH) {
        action(L.t("Comprimir")) { showCompressDialog(selected) }
    }
    action(L.t("Copiar")) { picker = true to selected; pickerPath = rootPath; render() }
    action(L.t("Mover")) { picker = false to selected; pickerPath = rootPath; render() }
    if (selected.size == 1) action(L.t("Renombrar")) { showRenameDialog(selected[0]) }
    if (selected.size >= 2 && stack.last().kind != Kind.TRASH) {
        action(L.t("Renombrar en lote")) { showBatchRenameSheet(selected) }
    }
    if (selected.size == 1) action(L.t("Detalles")) { showDetails(selected[0]) }
    if (stack.last().kind == Kind.TRASH) {
        action(L.t("Restaurar")) { restoreSelected(selected) }
        action(L.t("Borrar ya")) { confirmPermanentDelete(selected) }
    } else {
        action(L.t("Borrar")) { trashSelected(selected) }
    }
    bar.addView(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(actions)
    })
    return bar
}

/**
 * Instalar un APK tocado por Kevin (v0.2.1): abre el instalador
 * del sistema. Android exige además que Pluma Files tenga
 * permitido «instalar apps desconocidas»; si falta, se guía en
 * español a Ajustes y al volver se reintenta solo.
 */
internal fun MainActivity.installApk(item: Item) {
    if (!item.file.isFile || item.file.length() == 0L) {
        showErrors(
            L.t("No se puede instalar"),
            listOf(L.t("«{0}» ya no está o está vacío. ", item.name) +
                L.t("Actualiza la lista y vuelve a intentarlo."))
        )
        return
    }
    // Si Android no lo reconoce como paquete, está dañado o no
    // es un APK de verdad: mejor decirlo aquí que abrir el
    // instalador para que falle sin explicar.
    val info = try {
        @Suppress("DEPRECATION")
        packageManager.getPackageArchiveInfo(item.path, 0)
    } catch (e: Exception) {
        null
    }
    if (info == null) {
        showErrors(
            L.t("APK dañado o no válido"),
            listOf(L.t("Android no reconoce «{0}» como una ", item.name) +
                L.t("aplicación instalable. Puede estar incompleto o ") +
                L.t("dañado; vuelve a descargarlo o copiarlo."))
        )
        return
    }
    if (!packageManager.canRequestPackageInstalls()) {
        pendingInstall = item
        AlertDialog.Builder(this)
            .setTitle(L.t("Permitir instalar desde Pluma Files"))
            .setMessage(
                L.t("Para instalar «{0}», Android necesita que ", item.name) +
                    L.t("permitas a Pluma Files instalar aplicaciones.\n\n") +
                    L.t("Al tocar «Ir a Ajustes» se abre la pantalla de ") +
                    L.t("Android para esta app: activa «Permitir desde ") +
                    L.t("esta fuente» y regresa. El instalador se abrirá ") +
                    L.t("solo, sin que tengas que tocar el APK otra vez.\n\n") +
                    L.t("Pluma Files solo abre el instalador con el APK ") +
                    L.t("que tú toques; no instala nada por su cuenta.")
            )
            .setNegativeButton(L.t("Cancelar")) { _, _ -> pendingInstall = null }
            .setPositiveButton(L.t("Ir a Ajustes")) { _, _ ->
                awaitingInstallPermission = true
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Exception) {
                    awaitingInstallPermission = false
                    pendingInstall = null
                    toast(L.t("No se pudieron abrir los Ajustes. Busca ") +
                        L.t("«Instalar apps desconocidas» en Ajustes > ") +
                        L.t("Aplicaciones > Pluma Files."))
                }
            }
            .show()
        return
    }
    launchInstaller(item)
}

internal fun MainActivity.launchInstaller(item: Item) {
    val uri = PlumaProvider.uriFor(item.file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = android.content.ClipData.newUri(
            contentResolver, item.name, uri
        )
    }
    try {
        startActivity(intent)
    } catch (e: android.content.ActivityNotFoundException) {
        showErrors(
            L.t("Sin instalador"),
            listOf(L.t("Este teléfono no tiene un instalador de ") +
                L.t("aplicaciones disponible para abrir «{0}».", item.name))
        )
    } catch (e: SecurityException) {
        // El permiso se revocó entre la comprobación y el intento:
        // volver a guiar en vez de fallar en silencio.
        installApk(item)
    } catch (e: Exception) {
        showErrors(
            L.t("No se pudo abrir el instalador"),
            listOf(L.t("Android no pudo abrir el instalador para ") +
                L.t("«{0}». Si el archivo está en una carpeta ", item.name) +
                L.t("protegida, cópialo a Descargas e inténtalo ahí."))
        )
    }
}


internal fun MainActivity.toggleSelection(item: Item) {
    if (item.path in selection) selection.remove(item.path) else selection.add(item.path)
    render()
}

// ---------- Selector de destino (copiar/mover) ----------

internal fun MainActivity.pickerBody(): View {
    val frame = FrameLayout(this)
    val list = ListView(this).apply {
        divider = android.graphics.drawable.ColorDrawable(pal.divider)
        dividerHeight = 1
    }
    frame.addView(list, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    ))
    currentListView = list
    currentListKey = pickerListKey()
    currentListIsAlbums = false
    val seq = ++loadSeq
    bg.execute {
        val folders = try {
            listDir(pickerPath).entries
                .filter { it.isDir && it.name != ".PlumaTrash" }
                .filter { showHidden || !Catalog.isHiddenName(it.name) }
                .map {
                    Item(File(pickerPath, it.name).path, it.name, true,
                        0, it.modifiedMs)
                }
        } catch (e: Exception) {
            emptyList()
        }
        runOnUiThread {
            if (seq != loadSeq || (picker == null && compressPicker == null)) return@runOnUiThread
            // El adaptador lee `items`: se deja la lista de carpetas
            // mientras el selector está abierto. itemsScreen se
            // limpia para que al volver no se pinten las carpetas
            // del selector como si fueran la lista anterior.
            items = folders
            itemsScreen = null
            val adapter = ItemAdapter(this)
            list.adapter = adapter
            currentAdapter = adapter
            // Beta8: al navegar, el ancla destino ya se
            // borró en render() y la lista arranca arriba;
            // solo el re-render de esta misma carpeta del
            // selector conserva el sitio.
            restoreAnchor(
                list, pickerListKey(), folders.map { it.path }
            )
            list.onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
                val folder = folders.getOrNull(pos) ?: return@OnItemClickListener
                pickerPath = folder.path
                render()
            }
        }
    }
    return frame
}

internal fun MainActivity.pickerFooter(): View {
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(12), dp(10), dp(12), dp(14))
        setBackgroundColor(pal.card)
        gravity = Gravity.CENTER_VERTICAL
    }
    if (pickerPath != rootPath) {
        bar.addView(Button(this).apply {
            text = L.t("Subir")
            setOnClickListener {
                pickerPath = File(pickerPath).parent ?: rootPath
                render()
            }
        })
    }
    bar.addView(Button(this).apply {
        text = L.t("Nueva carpeta")
        setOnClickListener { showCreateFolderDialog(pickerPath) { render() } }
    })
    bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
    bar.addView(Button(this).apply {
        text = L.t("Cancelar")
        setOnClickListener {
            if (compressPicker != null) cancelCompressPicker()
            else { picker = null; render() }
        }
    })
    bar.addView(Button(this).apply {
        text = when {
            compressPicker != null -> L.t("Guardar aquí")
            picker!!.first -> L.t("Pegar aquí")
            else -> L.t("Mover aquí")
        }
        setOnClickListener {
            val pending = compressPicker
            if (pending != null) {
                compressPicker = null
                render()
                showCompressDialog(pending.first, pickerPath, pending.second)
            } else {
                val (isCopy, selected) = picker!!
                picker = null
                runCopyMove(isCopy, selected, pickerPath)
            }
        }
    })
    // Botones parejos también aquí (v0.1.5): misma altura mínima y una
    // sola línea, para que ninguno se vea caído junto a los demás.
    for (i in 0 until bar.childCount) {
        (bar.getChildAt(i) as? Button)?.apply {
            minHeight = dp(48)
            maxLines = 1
            gravity = Gravity.CENTER
        }
    }
    return bar
}

/**
 * Aviso de espacio libre (v0.3.34, punto 7): cifras en
 * español y no se empieza a medias. [onContinue] solo se
 * pasa cuando el tamaño es una estimación por arriba
 * (comprimir): ahí Kevin puede intentar de todos modos.
 */
internal fun MainActivity.showNotEnoughSpace(
    action: String, neededBytes: Long, freeBytes: Long,
    estimate: Boolean = false, onContinue: (() -> Unit)? = null
) {
    val falta = humanSize(SpaceRules.missingBytes(neededBytes, freeBytes))
    AlertDialog.Builder(this)
        .setTitle(L.t("No hay espacio suficiente"))
        .setMessage(
            (if (estimate)
                L.t("Para {0} puede hacer falta hasta ", action) +
                    L.t("{0} y solo quedan ", humanSize(neededBytes)) +
                    L.t("{0} libres. ", humanSize(freeBytes)) +
                    L.t("El ZIP suele ocupar menos que el original.")
            else
                L.t("Para {0} hacen falta {1} ", action, humanSize(neededBytes)) +
                    L.t("y solo quedan {0} libres. ", humanSize(freeBytes)) +
                    L.t("Libera al menos {0} y vuelve a intentarlo.", falta))
        )
        .setNegativeButton(L.t("Cancelar"), null)
        .apply {
            if (onContinue != null) {
                setPositiveButton(L.t("Intentar de todos modos")) { _, _ ->
                    onContinue()
                }
            } else {
                setPositiveButton(L.t("Entendido"), null)
            }
        }
        .show()
}

/** ¿Origen y destino están en el mismo volumen? Mover ahí
 *  es renombrar y no necesita espacio. Si no se puede
 *  saber, se asume que sí hace falta comprobar. */
private fun sameDevice(a: String, b: String): Boolean = try {
    var dest = File(b)
    while (!dest.exists()) dest = dest.parentFile ?: break
    android.system.Os.stat(a).st_dev ==
        android.system.Os.stat(dest.path).st_dev
} catch (e: Throwable) {
    false
}

private fun MainActivity.runCopyMove(isCopy: Boolean, selected: List<Item>, dest: String) {
    // Espacio libre antes de empezar (v0.3.34): copiar
    // siempre; mover solo si cruza de volumen.
    val checking = progressDialog(L.t("Calculando tamaño…"))
    bg.execute {
        val needsCheck = isCopy || SpaceRules.moveNeedsSpace(
            selected.firstOrNull()?.let { sameDevice(it.path, dest) } ?: false
        )
        val free = if (needsCheck) freeBytesAt(dest) else null
        val needed = if (needsCheck && free != null)
            totalBytesOf(selected.map { it.path }).first else null
        runOnUiThread {
            checking.dismiss()
            if (needed != null && free != null &&
                !SpaceRules.fits(needed, free)
            ) {
                showNotEnoughSpace(
                    if (isCopy) L.t("copiar") else L.t("mover"), needed, free
                )
            } else {
                runCopyMoveChecked(isCopy, selected, dest)
            }
        }
    }
}

private fun MainActivity.runCopyMoveChecked(isCopy: Boolean, selected: List<Item>, dest: String) {
    val dialog = progressDialog(
        if (isCopy) L.t("Copiando {0} elemento(s)…", selected.size) else L.t("Moviendo {0} elemento(s)…", selected.size)
    )
    // Al mover, el favorito sigue al archivo (v0.3.1): se
    // calcula el destino único igual que el motor Rust
    // («nombre», «nombre (1)»…) antes de mover, y tras mover
    // solo se remapea lo que de verdad llegó. Copiar no marca
    // la copia: el favorito sigue siendo el original.
    val moveTargets: List<Pair<String, String>> = if (isCopy) emptyList()
    else {
        val taken = mutableSetOf<String>()
        selected.map { item ->
            var candidate = File(dest, item.name)
            if (candidate.path != item.path) {
                var n = 1
                // Igual que unique_dest en Rust: carpetas y
                // nombres sin extensión (o que empiezan con
                // punto) llevan el «(1)» al final completo.
                val dot = item.name.lastIndexOf('.')
                val stem = if (!item.isDir && dot > 0)
                    item.name.substring(0, dot) else item.name
                val ext = if (!item.isDir && dot > 0)
                    item.name.substring(dot) else ""
                while (candidate.exists() || candidate.path in taken) {
                    candidate = File(dest, "$stem (${n++})$ext")
                }
            }
            taken.add(candidate.path)
            item.path to candidate.path
        }
    }
    bg.execute {
        val result = if (isCopy) copyItems(selected.map { it.path }, dest)
        else moveItems(selected.map { it.path }, dest)
        if (!isCopy) {
            moveTargets.forEach { (old, new) ->
                if (old != new && !File(old).exists() && File(new).exists()) {
                    remapFavorites(old, new)
                    remapTags(old, new)
                }
            }
        }
        runOnUiThread {
            dialog.dismiss()
            selection.clear()
            invalidateScan()
            render()
            val verb = if (isCopy) L.t("copiado(s)") else L.t("movido(s)")
            if (RustSafe.int(result.failed) == 0) {
                toast(L.t("{0} elemento(s) {1}", RustSafe.count(result.succeeded), verb))
            } else {
                showErrors(
                    L.t("{0} {1}, {2} con error", RustSafe.count(result.succeeded), verb, RustSafe.count(result.failed)),
                    result.errors
                )
            }
        }
    }
}

private fun MainActivity.trashSelected(selected: List<Item>) {
    val dialog = progressDialog(L.t("Moviendo a la papelera…"))
    bg.execute {
        val result = trashItems(selected.map { it.path }, trashPath)
        runOnUiThread {
            dialog.dismiss()
            selection.clear()
            result.records.forEach { record ->
                trashIndexPut(File(record.trashedPath).name, record.originalPath)
            }
            invalidateScan()
            render()
            if (result.records.isNotEmpty()) {
                showUndo(L.t("{0} elemento(s) en la papelera", result.records.size)) {
                    undoTrash(result.records)
                }
            }
            if (RustSafe.int(result.failed) > 0) {
                showErrors(L.t("Algunos no se pudieron borrar"), result.errors)
            }
        }
    }
}

internal fun MainActivity.undoTrash(
    records: List<TrashRecord>, after: (() -> Unit)? = null
) {
    bg.execute {
        val result = restoreItems(records)
        runOnUiThread {
            records.forEach { trashIndexRemove(File(it.trashedPath).name) }
            invalidateScan()
            after?.invoke()
            render()
            toast(
                if (RustSafe.int(result.failed) == 0) L.t("Restaurado")
                else L.t("No se pudo restaurar todo")
            )
        }
    }
}

private fun MainActivity.restoreSelected(selected: List<Item>) {
    val records = selected.map { item ->
        val original = trashOriginal(item.name)
            ?: File(File(rootPath, "Download"), item.name).path
        TrashRecord(original, item.path)
    }
    val dialog = progressDialog(L.t("Restaurando…"))
    bg.execute {
        val result = restoreItems(records)
        runOnUiThread {
            dialog.dismiss()
            selection.clear()
            selected.forEach { trashIndexRemove(it.name) }
            invalidateScan()
            render()
            if (RustSafe.int(result.failed) == 0) toast(L.t("{0} restaurado(s)", RustSafe.count(result.succeeded)))
            else showErrors(L.t("Algunos no se pudieron restaurar"), result.errors)
        }
    }
}

private fun MainActivity.confirmPermanentDelete(selected: List<Item>) {
    AlertDialog.Builder(this)
        .setTitle(L.t("¿Borrar para siempre?"))
        .setMessage(
            L.t("Se borrarán {0} elemento(s) de la papelera ", selected.size) +
                L.t("y ya no se podrán recuperar.")
        )
        .setNegativeButton(L.t("Cancelar"), null)
        .setPositiveButton(L.t("Borrar para siempre")) { _, _ ->
            // La etiqueta vive en la ruta original, no en la
            // de la papelera: se captura antes de borrar.
            val originals = selected.map {
                trashOriginal(it.name) ?: it.path
            }
            val dialog = progressDialog(L.t("Borrando…"))
            bg.execute {
                val result = deletePermanent(selected.map { it.path })
                clearTagsFor(originals)
                runOnUiThread {
                    dialog.dismiss()
                    selection.clear()
                    selected.forEach { trashIndexRemove(it.name) }
                    invalidateScan()
                    render()
                    toast(L.t("{0} borrado(s) para siempre", RustSafe.count(result.succeeded)))
                }
            }
        }
        .show()
}

internal fun MainActivity.confirmEmptyTrash() {
    val count = items.size
    if (count == 0) {
        toast(L.t("La papelera ya está vacía"))
        return
    }
    AlertDialog.Builder(this)
        .setTitle(L.t("¿Vaciar la papelera?"))
        .setMessage(L.t("Se borrarán para siempre los {0} elemento(s) de la papelera.", count))
        .setNegativeButton(L.t("Cancelar"), null)
        .setPositiveButton(L.t("Vaciar")) { _, _ ->
            confirmPermanentDelete(items)
        }
        .show()
}

internal fun MainActivity.showUndo(text: String, action: () -> Unit) {
    undoBar?.let { container.removeView(it) }
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(Color.rgb(33, 37, 48), dp(14))
        setPadding(dp(16), dp(10), dp(8), dp(10))
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            leftMargin = dp(14); rightMargin = dp(14); bottomMargin = dp(20)
        }
    }
    bar.addView(TextView(this).apply {
        this.text = text
        textSize = 14.5f
        setTextColor(Color.WHITE)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    })
    bar.addView(TextView(this).apply {
        this.text = L.t("DESHACER")
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(94, 234, 212))
        setPadding(dp(12), dp(8), dp(12), dp(8))
        isClickable = true
        setOnClickListener {
            container.removeView(bar)
            undoBar = null
            action()
        }
    })
    undoBar = bar
    container.addView(bar)
    handler.postDelayed({
        if (undoBar == bar) {
            container.removeView(bar)
            undoBar = null
        }
    }, 7000)
}

internal fun MainActivity.showErrors(title: String, errors: List<String>) {
    AlertDialog.Builder(this)
        .setTitle(L.t(title))
        .setMessage(errors.joinToString("\n") { L.t(it) })
        .setPositiveButton(L.t("Entendido"), null)
        .show()
}

// ---------- Índice de la papelera (ruta original de cada elemento) ----------

private fun MainActivity.trashIndexFile() = File(filesDir, "papelera-indice.json")

private fun MainActivity.trashIndex(): JSONObject {
    trashIndexCache?.let { return it }
    val loaded = try {
        if (trashIndexFile().exists()) JSONObject(trashIndexFile().readText())
        else JSONObject()
    } catch (e: Exception) {
        JSONObject()
    }
    trashIndexCache = loaded
    return loaded
}

internal fun MainActivity.trashIndexPut(trashedName: String, originalPath: String) {
    val index = trashIndex()
    index.put(trashedName, JSONObject().apply {
        put("original", originalPath)
        put("deletedAt", System.currentTimeMillis())
    })
    trashIndexFile().writeText(index.toString())
}

private fun MainActivity.trashIndexRemove(trashedName: String) {
    val index = trashIndex()
    index.remove(trashedName)
    trashIndexFile().writeText(index.toString())
}

internal fun MainActivity.trashOriginalPaths(): Set<String> {
    val index = trashIndex()
    val result = mutableSetOf<String>()
    val keys = index.keys()
    while (keys.hasNext()) {
        index.optJSONObject(keys.next())
            ?.optString("original")?.ifEmpty { null }
            ?.let { result.add(it) }
    }
    return result
}

private fun MainActivity.trashOriginal(trashedName: String): String? =
    trashIndex().optJSONObject(trashedName)?.optString("original")?.ifEmpty { null }

/** Cuándo se borró (v0.2.5, para el subtítulo de la papelera). */
internal fun MainActivity.trashDeletedAt(trashedName: String): Long? =
    trashIndex().optJSONObject(trashedName)
        ?.optLong("deletedAt", 0L)?.takeIf { it > 0 }

// ---------- Menús y diálogos ----------

/** Miniatura para el encabezado del menú (v1.0.2): foto o
 *  video muestreados en pequeño; cualquier fallo devuelve
 *  null y el menú pinta el icono del tipo. */
private fun MainActivity.menuThumbnail(item: Item): android.graphics.Bitmap? {
    if (item.isDir) return null
    return try {
        when (item.extension) {
            in IMAGE_EXTS -> {
                val bounds = android.graphics.BitmapFactory.Options()
                    .apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(item.path, bounds)
                var sample = 1
                while (bounds.outWidth / sample > 160 ||
                    bounds.outHeight / sample > 160) sample *= 2
                android.graphics.BitmapFactory.decodeFile(item.path,
                    android.graphics.BitmapFactory.Options()
                        .apply { inSampleSize = sample })
            }
            in VIDEO_EXTS -> @Suppress("DEPRECATION")
                android.media.ThumbnailUtils.createVideoThumbnail(
                    item.path,
                    android.provider.MediaStore.Video.Thumbnails.MINI_KIND)
            else -> null
        }
    } catch (e: Throwable) { null }
}

private fun menuFallbackIcon(item: Item): PromoIcon = when {
    item.isDir -> PromoIcon.FOLDER
    item.extension in VIDEO_EXTS -> PromoIcon.FILM
    item.extension in AUDIO_EXTS -> PromoIcon.MUSIC
    item.extension in IMAGE_EXTS -> PromoIcon.ALBUM
    item.extension in setOf("zip", "rar", "7z") -> PromoIcon.ARCHIVE
    item.extension == "apk" -> PromoIcon.PACKAGE
    item.extension == "pdf" -> PromoIcon.DOC
    item.extension in setOf("xlsx", "xls") -> PromoIcon.TABLE
    item.extension in setOf("pptx", "ppt") -> PromoIcon.PRESENTATION
    else -> PromoIcon.DOC
}

internal fun MainActivity.showItemMenu(item: Item) {
    val options = mutableListOf<Pair<String, () -> Unit>>()
    options.add(
        (when {
            !item.isDir && item.extension == "apk" -> L.t("Instalar")
            !item.isDir && item.extension in VIDEO_EXTS -> L.t("Reproducir aquí")
            !item.isDir && item.extension in AUDIO_EXTS -> L.t("Reproducir aquí")
            !item.isDir && item.extension in IMAGE_EXTS -> L.t("Ver aquí")
            !item.isDir && (item.extension == "pdf" || isOfficeFile(item) ||
                isEpubFile(item) || isTextFile(item)) -> L.t("Leer aquí")
            else -> L.t("Abrir")
        }) to { openItem(item, stack.last()) }
    )
    if (!item.isDir && item.extension in IMAGE_EXTS &&
        item.extension != "svg" && item.extension != "ico") {
        options.add(L.t("Editar aquí") to {
            val intent = Intent(this, ImageEditorActivity::class.java).apply {
                putExtra("path", item.path)
                putExtra("name", item.name)
            }
            try {
                startActivity(intent)
            } catch (e: Throwable) {
                toast(L.t("No se pudo abrir el editor de imágenes"))
            }
        })
    }
    if (!item.isDir && (item.extension in VIDEO_EXTS ||
            item.extension in AUDIO_EXTS ||
            item.extension in IMAGE_EXTS || item.extension == "pdf" ||
            isOfficeFile(item) || isEpubFile(item) ||
            isTextFile(item))) {
        options.add(L.t("Abrir con otra app") to { openFile(this, item) })
    }
    if (!item.isDir && item.extension in setOf("zip", "rar", "7z")) {
        options.add(L.t("Extraer aquí") to { extractArchiveUi(item, newFolder = false) })
        options.add(L.t("Extraer en carpeta nueva") to {
            extractArchiveUi(item, newFolder = true)
        })
    }
    if (!item.isDir) {
        options.add(
            (if (isFavorite(item)) L.t("Quitar de favoritos")
            else L.t("Marcar como favorito")) to { toggleFavorite(item) }
        )
    }
    val tag = tagColorFor(item)
    options.add(
        (if (tag != null) L.t("Etiqueta: {0}", L.t(tag.label)) else L.t("Etiqueta")) to {
            showTagSheet(item)
        }
    )
    // v1.1.0: canción a favoritas o a una lista propia.
    if (!item.isDir && item.extension in AUDIO_EXTS) {
        val songFav = MusicLibrary.isSongFavorite(this, item.path)
        options.add(
            (if (songFav) L.t("Quitar de favoritas")
            else L.t("Canción favorita")) to {
                MusicLibrary.toggleSongFavorite(this, item.path)
                toast(
                    if (songFav) L.t("Quitada de favoritas")
                    else L.t("Añadida a favoritas")
                )
            }
        )
        options.add(L.t("Añadir a una lista") to {
            showAddSongToPlaylist(item)
        })
    }
    // v1.1.0: bloquear carpeta con huella y acceso rápido
    // en la pantalla de inicio del teléfono.
    if (item.isDir) {
        val locked = FolderLock.isLocked(this, item.path)
        options.add(
            (if (locked) L.t("Quitar bloqueo con huella")
            else L.t("Bloquear con huella")) to {
                if (locked) {
                    FolderLock.setLocked(this, item.path, false)
                    toast(L.t("Carpeta desbloqueada"))
                } else if (!FolderLock.canAuthenticate(this)) {
                    toast(
                        L.t("Este teléfono no tiene huella ") +
                            L.t("ni PIN para bloquear carpetas.")
                    )
                } else {
                    FolderLock.authenticate(
                        this, L.t("Bloquear carpeta"), item.name
                    ) { ok ->
                        if (ok) {
                            FolderLock.setLocked(
                                this, item.path, true
                            )
                            FolderLock.markUnlocked(item.path)
                            toast(
                                L.t("Carpeta bloqueada con huella")
                            )
                        }
                    }
                }
            }
        )
        options.add(L.t("Acceso rápido en inicio") to {
            val ok = PlumaShortcuts.pinFolderShortcut(
                this, item.path, item.name
            )
            toast(
                if (ok) L.t("Sigue las instrucciones del teléfono para poner el acceso")
                else L.t("Este lanzador no permite accesos rápidos")
            )
        })
    }
    options.add(L.t("Compartir") to { shareFiles(this, listOf(item)) })
    options.add(L.t("Comprimir en ZIP") to { showCompressDialog(listOf(item)) })
    options.add(L.t("Copiar") to { picker = true to listOf(item); pickerPath = rootPath; render() })
    options.add(L.t("Mover") to { picker = false to listOf(item); pickerPath = rootPath; render() })
    options.add(L.t("Renombrar") to { showRenameDialog(item) })
    options.add(L.t("Detalles") to { showDetails(item) })
    options.add(L.t("Borrar (a la papelera)") to { trashSelected(listOf(item)) })
    showPlumaMenu(
        title = item.name,
        subtitle = if (item.isDir) L.t("Carpeta")
            else humanSize(item.sizeBytes),
        thumbnail = menuThumbnail(item),
        fallbackIcon = menuFallbackIcon(item),
        options = options
    )
}

internal fun MainActivity.showTrashItemMenu(item: Item) {
    val original = trashOriginal(item.name)
    showPlumaMenu(
        title = item.name,
        subtitle = if (original != null) L.t("Estaba en: {0}", original)
            else L.t("Se restaurará a Descargas"),
        thumbnail = menuThumbnail(item),
        fallbackIcon = menuFallbackIcon(item),
        options = listOf(
            L.t("Restaurar") to { restoreSelected(listOf(item)) },
            L.t("Detalles") to { showDetails(item) },
            L.t("Borrar para siempre") to { confirmPermanentDelete(listOf(item)) }
        )
    )
}

private fun MainActivity.showRenameDialog(item: Item) {
    val input = EditText(this).apply {
        setText(item.name)
        setSelection(0, item.name.substringBeforeLast('.').length.coerceAtLeast(0))
        setSingleLine(true)
    }
    AlertDialog.Builder(this)
        .setTitle(L.t("Renombrar"))
        .setView(input)
        .setNegativeButton(L.t("Cancelar"), null)
        .setPositiveButton(L.t("Renombrar")) { _, _ ->
            val newName = input.text.toString().trim()
            if (newName.isEmpty() || newName == item.name) return@setPositiveButton
            bg.execute {
                var renamedPath: String? = null
                val error = try {
                    val newPath = renameItem(item.path, newName)
                    renamedPath = newPath
                    remapFavorites(item.path, newPath)
                    remapTags(item.path, newPath)
                    null
                } catch (e: Exception) {
                    (e as? uniffi.pluma_core.PlumaException.Io)?.detail ?: e.message ?: L.t("No se pudo renombrar")
                }
                runOnUiThread {
                    selection.clear()
                    invalidateScan()
                    // La lista queda en el archivo renombrado,
                    // no en su vecino (v0.3.2).
                    if (error == null) ReturnAnchor.set(renamedPath)
                    render()
                    toast(error ?: L.t("Renombrado a «{0}»", newName))
                }
            }
        }
        .show()
}

internal fun MainActivity.showCreateFolderDialog(parent: String, after: (() -> Unit)? = null) {
    val input = EditText(this).apply {
        hint = L.t("Nombre de la carpeta")
        setSingleLine(true)
    }
    AlertDialog.Builder(this)
        .setTitle(L.t("Nueva carpeta"))
        .setView(input)
        .setNegativeButton(L.t("Cancelar"), null)
        .setPositiveButton(L.t("Crear")) { _, _ ->
            val name = input.text.toString().trim()
            if (name.isEmpty()) return@setPositiveButton
            bg.execute {
                val error = try {
                    createFolder(parent, name); null
                } catch (e: Exception) {
                    (e as? uniffi.pluma_core.PlumaException.Io)?.detail ?: e.message ?: L.t("No se pudo crear la carpeta")
                }
                runOnUiThread {
                    toast(error ?: L.t("Carpeta «{0}» creada", name))
                    if (after != null) after() else render()
                }
            }
        }
        .show()
}

private fun MainActivity.showDetails(item: Item) {
    val type = if (item.isDir) L.t("Carpeta") else mimeOf(item.name)
    val sizeText = if (item.isDir) L.t("Calculando…") else humanSize(item.sizeBytes)
    val message = StringBuilder()
        .append(L.t("Ruta: {0}\n\n", item.path))
        .append(L.t("Tipo: {0}\n", type))
        .append(L.t("Tamaño: {0}\n", sizeText))
        .append(L.t("Modificado: {0}", humanDate(item.modifiedMs)))
    val dialog = AlertDialog.Builder(this)
        .setTitle(item.name)
        .setMessage(message.toString())
        .setPositiveButton(L.t("Cerrar"), null)
        .apply {
            if (!item.isDir) {
                setNeutralButton(L.t("Compartir")) { _, _ -> shareFiles(this@showDetails, listOf(item)) }
            }
        }
        .show()
    if (item.isDir) {
        bg.execute {
            val size = try { RustSafe.count(folderSize(item.path)) } catch (e: Exception) { -1L }
            runOnUiThread {
                if (dialog.isShowing) {
                    dialog.setMessage(
                        L.t("Ruta: {0}\n\nTipo: Carpeta\n", item.path) +
                            L.t("Tamaño: {0}\n", if (size >= 0) humanSize(size) else "—") +
                            L.t("Modificado: {0}", humanDate(item.modifiedMs))
                    )
                }
            }
        }
    }
}

/**
 * Renombrado en lote (v1.0.6): hoja promo con texto base y
 * numeración desde N, vista previa en vivo de los primeros
 * nombres y la misma lógica pura de BatchRename. Se
 * conserva la extensión y nunca se sobrescribe: si el
 * nombre ya existe en la carpeta, va con « (1)». Renombra
 * el motor Rust (renameItem) en segundo plano, elemento a
 * elemento; un fallo no detiene a los demás y se reporta.
 * Favoritos y etiquetas siguen a la ruta nueva.
 */
private fun MainActivity.showBatchRenameSheet(selected: List<Item>) {
    val ppal = promoPalette(this)
    val (dialog, sheet) = plumaBottomSheet()
    sheet.addView(TextView(this).apply {
        text = L.t("Renombrar en lote")
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ppal.text)
    })
    sheet.addView(TextView(this).apply {
        text = L.t("{0} elemento(s), en el orden de la lista. ", selected.size) +
            L.t("Se conserva la extensión y nunca se sobrescribe: si un ") +
            L.t("nombre ya existe, se guarda con « (1)».")
        textSize = 13.5f
        setTextColor(ppal.muted)
        setPadding(0, dp(3), 0, dp(14))
    })

    fun promoField(hintText: String, description: String) =
        EditText(this).apply {
            hint = hintText
            contentDescription = description
            setSingleLine(true)
            textSize = 16f
            setTextColor(ppal.text)
            setHintTextColor(ppal.muted)
            background = android.graphics.drawable.GradientDrawable()
                .apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.argb(
                        if (ppal.dark) 30 else 18,
                        Color.red(ppal.accent), Color.green(ppal.accent),
                        Color.blue(ppal.accent)
                    ))
                    setStroke(dp(1).coerceAtLeast(1), ppal.panelStroke)
                }
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

    val baseInput = promoField(
        L.t("Texto base, ej. Foto"), L.t("Texto base del nuevo nombre")
    )
    sheet.addView(baseInput)

    val startRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
    }
    startRow.addView(TextView(this).apply {
        text = L.t("Numerar desde")
        textSize = 15f
        setTextColor(ppal.text)
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
    })
    val startInput = promoField("1", L.t("Número inicial")).apply {
        setText("1")
        setSelection(1)
        inputType = InputType.TYPE_CLASS_NUMBER
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            dp(96), ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
    startRow.addView(startInput)
    sheet.addView(startRow)

    val preview = TextView(this).apply {
        textSize = 14f
        setTextColor(ppal.muted)
        setPadding(dp(4), dp(14), dp(4), 0)
    }
    sheet.addView(preview)

    fun currentPlan(): List<BatchRename.Planned> {
        val start = startInput.text.toString().trim()
            .toIntOrNull()?.coerceIn(0, 999_999) ?: 1
        // Vista previa con lo visible: al ejecutar se vuelve
        // a planear con el listado real de cada carpeta.
        val existing = items.groupBy { it.parentPath }
            .mapValues { (_, list) -> list.map { it.name }.toSet() }
        return BatchRename.plan(
            selected.map {
                BatchRename.Source(it.path, it.name, it.isDir)
            },
            baseInput.text.toString(), start, existing
        )
    }
    fun refreshPreview() {
        val plan = currentPlan()
        preview.text = if (plan.isEmpty()) {
            L.t("Escribe un texto base para ver cómo quedarán. ") +
                L.t("Con «{n}» eliges dónde va el número: «Foto {n}».")
        } else {
            val shown = plan.take(5).joinToString("\n") {
                L.t("«{0}» → «{1}»", it.source.name, it.newName) +
                    if (it.unchanged) L.t(" (sin cambio)") else ""
            }
            if (plan.size > 5) L.t("{0}\n… y {1} más", shown, plan.size - 5)
            else shown
        }
    }
    val watcher = object : TextWatcher {
        override fun beforeTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int
        ) {}
        override fun onTextChanged(
            s: CharSequence?, a: Int, b: Int, c: Int
        ) {}
        override fun afterTextChanged(s: Editable?) = refreshPreview()
    }
    baseInput.addTextChangedListener(watcher)
    startInput.addTextChangedListener(watcher)
    refreshPreview()

    val buttons = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) }
    }
    buttons.addView(TextView(this).apply {
        text = L.t("Cancelar")
        textSize = 16f
        setTextColor(ppal.muted)
        gravity = Gravity.CENTER
        setPadding(dp(20), dp(14), dp(20), dp(14))
        isClickable = true
        isFocusable = true
        contentDescription = L.t("Cancelar")
        setOnClickListener { dialog.dismiss() }
    })
    buttons.addView(TextView(this).apply {
        text = L.t("Renombrar")
        textSize = 16.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ppal.onAccent)
        gravity = Gravity.CENTER
        background = promoGradientButton(this@showBatchRenameSheet, ppal)
        setPadding(dp(20), dp(15), dp(20), dp(15))
        isClickable = true
        isFocusable = true
        contentDescription = L.t("Renombrar en lote")
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ).apply { leftMargin = dp(12) }
        setOnClickListener {
            val base = baseInput.text.toString()
            if (!BatchRename.isValidBase(base)) {
                toast(L.t("Escribe un texto base para los nuevos nombres"))
                return@setOnClickListener
            }
            val start = startInput.text.toString().trim()
                .toIntOrNull()?.coerceIn(0, 999_999) ?: 1
            dialog.dismiss()
            runBatchRename(selected, base, start)
        }
    })
    sheet.addView(buttons)
    dialog.show()
}

private fun MainActivity.runBatchRename(
    selected: List<Item>, base: String, start: Int
) {
    val progress = progressDialog(L.t("Renombrando {0} elemento(s)…", selected.size))
    bg.execute {
        // Plan con el listado real de cada carpeta destino:
        // la vista previa solo veía la lista en pantalla.
        val existing = selected.map { it.parentPath }.distinct()
            .associateWith { parent ->
                File(parent).list()?.toSet() ?: emptySet()
            }
        val plan = BatchRename.plan(
            selected.map {
                BatchRename.Source(it.path, it.name, it.isDir)
            },
            base, start, existing
        )
        var renamed = 0
        var unchanged = 0
        val errors = mutableListOf<String>()
        // Lo más profundo primero: si van una carpeta y algo
        // de dentro, renombrar la carpeta antes invalidaría
        // la ruta de lo de dentro.
        val ordered = plan.sortedByDescending {
            it.source.path.count { c -> c == '/' }
        }
        for (step in ordered) {
            if (step.unchanged) {
                unchanged++
                continue
            }
            try {
                val newPath = renameItem(step.source.path, step.newName)
                remapFavorites(step.source.path, newPath)
                remapTags(step.source.path, newPath)
                renamed++
            } catch (e: Throwable) {
                val detail =
                    (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                errors.add(
                    L.t("«{0}»: ", step.source.name) +
                        (detail ?: L.t("no se pudo renombrar"))
                )
            }
        }
        runOnUiThread {
            progress.dismiss()
            selection.clear()
            invalidateScan()
            render()
            val summary = buildString {
                append(L.t("{0} renombrado(s)", renamed))
                if (unchanged > 0) append(L.t(", {0} sin cambio", unchanged))
            }
            if (errors.isEmpty()) toast(summary)
            else showErrors(
                L.t("{0}, {1} con error", summary, errors.size), errors
            )
        }
    }
}


/** Añade una canción a una lista propia (v1.1.0), o crea
 *  una nueva en el momento. */
internal fun MainActivity.showAddSongToPlaylist(item: Item) {
    val names = MusicLibrary.playlistNames(this)
    val options = mutableListOf<Pair<String, () -> Unit>>()
    names.forEach { name ->
        options.add(name to {
            val added = MusicLibrary.addToPlaylist(
                this, name, item.path
            )
            toast(
                if (added) L.t("Añadida a «{0}»", name)
                else L.t("Ya estaba en «{0}»", name)
            )
        })
    }
    options.add(L.t("Nueva lista…") to {
        val input = android.widget.EditText(this).apply {
            hint = L.t("Nombre de la lista")
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(L.t("Nueva lista"))
            .setView(input)
            .setPositiveButton(L.t("Crear y añadir")) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    MusicLibrary.addToPlaylist(
                        this, name, item.path
                    )
                    toast(L.t("Añadida a «{0}»", name))
                }
            }
            .setNegativeButton(L.t("Cancelar"), null)
            .show()
    })
    showPlumaMenu(
        title = L.t("Añadir a una lista"),
        subtitle = item.name,
        fallbackIcon = PromoIcon.LIST,
        options = options
    )
}
