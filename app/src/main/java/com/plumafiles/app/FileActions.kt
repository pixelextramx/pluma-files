package com.plumafiles.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.provider.Settings
import android.text.InputType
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
            if (nowFav) "Marcado como favorito"
            else "Quitado de favoritos"
        )
        render()
    } catch (e: Throwable) {
        toast("No se pudo guardar el favorito")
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
    row.addView(headerButton(PromoIcon.CLOSE, "Cerrar selección") { selection.clear(); render() })
    row.addView(TextView(this).apply {
        text = "${selection.size} seleccionado(s)"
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
        val danger = label.startsWith("Borrar")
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
    action("Compartir") { shareFiles(this, selected) }
    if (stack.last().kind != Kind.TRASH) {
        action("Comprimir") { showCompressDialog(selected) }
    }
    action("Copiar") { picker = true to selected; pickerPath = rootPath; render() }
    action("Mover") { picker = false to selected; pickerPath = rootPath; render() }
    if (selected.size == 1) action("Renombrar") { showRenameDialog(selected[0]) }
    if (selected.size == 1) action("Detalles") { showDetails(selected[0]) }
    if (stack.last().kind == Kind.TRASH) {
        action("Restaurar") { restoreSelected(selected) }
        action("Borrar ya") { confirmPermanentDelete(selected) }
    } else {
        action("Borrar") { trashSelected(selected) }
    }
    bar.addView(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(actions)
    })
    return bar
}

/**
 * Instalar un APK tocado por el autor (v0.2.1): abre el instalador
 * del sistema. Android exige además que Pluma Files tenga
 * permitido «instalar apps desconocidas»; si falta, se guía en
 * español a Ajustes y al volver se reintenta solo.
 */
internal fun MainActivity.installApk(item: Item) {
    if (!item.file.isFile || item.file.length() == 0L) {
        showErrors(
            "No se puede instalar",
            listOf("«${item.name}» ya no está o está vacío. " +
                "Actualiza la lista y vuelve a intentarlo.")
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
            "APK dañado o no válido",
            listOf("Android no reconoce «${item.name}» como una " +
                "aplicación instalable. Puede estar incompleto o " +
                "dañado; vuelve a descargarlo o copiarlo.")
        )
        return
    }
    if (!packageManager.canRequestPackageInstalls()) {
        pendingInstall = item
        AlertDialog.Builder(this)
            .setTitle("Permitir instalar desde Pluma Files")
            .setMessage(
                "Para instalar «${item.name}», Android necesita que " +
                    "permitas a Pluma Files instalar aplicaciones.\n\n" +
                    "Al tocar «Ir a Ajustes» se abre la pantalla de " +
                    "Android para esta app: activa «Permitir desde " +
                    "esta fuente» y regresa. El instalador se abrirá " +
                    "solo, sin que tengas que tocar el APK otra vez.\n\n" +
                    "Pluma Files solo abre el instalador con el APK " +
                    "que tú toques; no instala nada por su cuenta."
            )
            .setNegativeButton("Cancelar") { _, _ -> pendingInstall = null }
            .setPositiveButton("Ir a Ajustes") { _, _ ->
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
                    toast("No se pudieron abrir los Ajustes. Busca " +
                        "«Instalar apps desconocidas» en Ajustes > " +
                        "Aplicaciones > Pluma Files.")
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
            "Sin instalador",
            listOf("Este teléfono no tiene un instalador de " +
                "aplicaciones disponible para abrir «${item.name}».")
        )
    } catch (e: SecurityException) {
        // El permiso se revocó entre la comprobación y el intento:
        // volver a guiar en vez de fallar en silencio.
        installApk(item)
    } catch (e: Exception) {
        showErrors(
            "No se pudo abrir el instalador",
            listOf("Android no pudo abrir el instalador para " +
                "«${item.name}». Si el archivo está en una carpeta " +
                "protegida, cópialo a Descargas e inténtalo ahí.")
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
            // v0.3.2: volver a esta carpeta del selector deja
            // la lista donde estaba.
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
            text = "Subir"
            setOnClickListener {
                pickerPath = File(pickerPath).parent ?: rootPath
                render()
            }
        })
    }
    bar.addView(Button(this).apply {
        text = "Nueva carpeta"
        setOnClickListener { showCreateFolderDialog(pickerPath) { render() } }
    })
    bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
    bar.addView(Button(this).apply {
        text = "Cancelar"
        setOnClickListener {
            if (compressPicker != null) cancelCompressPicker()
            else { picker = null; render() }
        }
    })
    bar.addView(Button(this).apply {
        text = when {
            compressPicker != null -> "Guardar aquí"
            picker!!.first -> "Pegar aquí"
            else -> "Mover aquí"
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
 * (comprimir): ahí el autor puede intentar de todos modos.
 */
internal fun MainActivity.showNotEnoughSpace(
    action: String, neededBytes: Long, freeBytes: Long,
    estimate: Boolean = false, onContinue: (() -> Unit)? = null
) {
    val falta = humanSize(SpaceRules.missingBytes(neededBytes, freeBytes))
    AlertDialog.Builder(this)
        .setTitle("No hay espacio suficiente")
        .setMessage(
            (if (estimate)
                "Para $action puede hacer falta hasta " +
                    "${humanSize(neededBytes)} y solo quedan " +
                    "${humanSize(freeBytes)} libres. " +
                    "El ZIP suele ocupar menos que el original."
            else
                "Para $action hacen falta ${humanSize(neededBytes)} " +
                    "y solo quedan ${humanSize(freeBytes)} libres. " +
                    "Libera al menos $falta y vuelve a intentarlo.")
        )
        .setNegativeButton("Cancelar", null)
        .apply {
            if (onContinue != null) {
                setPositiveButton("Intentar de todos modos") { _, _ ->
                    onContinue()
                }
            } else {
                setPositiveButton("Entendido", null)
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
    val checking = progressDialog("Calculando tamaño…")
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
                    if (isCopy) "copiar" else "mover", needed, free
                )
            } else {
                runCopyMoveChecked(isCopy, selected, dest)
            }
        }
    }
}

private fun MainActivity.runCopyMoveChecked(isCopy: Boolean, selected: List<Item>, dest: String) {
    val dialog = progressDialog(
        if (isCopy) "Copiando ${selected.size} elemento(s)…" else "Moviendo ${selected.size} elemento(s)…"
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
                if (old != new && !File(old).exists() && File(new).exists())
                    remapFavorites(old, new)
            }
        }
        runOnUiThread {
            dialog.dismiss()
            selection.clear()
            invalidateScan()
            render()
            val verb = if (isCopy) "copiado(s)" else "movido(s)"
            if (RustSafe.int(result.failed) == 0) {
                toast("${RustSafe.count(result.succeeded)} elemento(s) $verb")
            } else {
                showErrors(
                    "${RustSafe.count(result.succeeded)} $verb, ${RustSafe.count(result.failed)} con error",
                    result.errors
                )
            }
        }
    }
}

private fun MainActivity.trashSelected(selected: List<Item>) {
    val dialog = progressDialog("Moviendo a la papelera…")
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
                showUndo("${result.records.size} elemento(s) en la papelera") {
                    undoTrash(result.records)
                }
            }
            if (RustSafe.int(result.failed) > 0) {
                showErrors("Algunos no se pudieron borrar", result.errors)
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
                if (RustSafe.int(result.failed) == 0) "Restaurado"
                else "No se pudo restaurar todo"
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
    val dialog = progressDialog("Restaurando…")
    bg.execute {
        val result = restoreItems(records)
        runOnUiThread {
            dialog.dismiss()
            selection.clear()
            selected.forEach { trashIndexRemove(it.name) }
            invalidateScan()
            render()
            if (RustSafe.int(result.failed) == 0) toast("${RustSafe.count(result.succeeded)} restaurado(s)")
            else showErrors("Algunos no se pudieron restaurar", result.errors)
        }
    }
}

private fun MainActivity.confirmPermanentDelete(selected: List<Item>) {
    AlertDialog.Builder(this)
        .setTitle("¿Borrar para siempre?")
        .setMessage(
            "Se borrarán ${selected.size} elemento(s) de la papelera " +
                "y ya no se podrán recuperar."
        )
        .setNegativeButton("Cancelar", null)
        .setPositiveButton("Borrar para siempre") { _, _ ->
            val dialog = progressDialog("Borrando…")
            bg.execute {
                val result = deletePermanent(selected.map { it.path })
                runOnUiThread {
                    dialog.dismiss()
                    selection.clear()
                    selected.forEach { trashIndexRemove(it.name) }
                    invalidateScan()
                    render()
                    toast("${RustSafe.count(result.succeeded)} borrado(s) para siempre")
                }
            }
        }
        .show()
}

internal fun MainActivity.confirmEmptyTrash() {
    val count = items.size
    if (count == 0) {
        toast("La papelera ya está vacía")
        return
    }
    AlertDialog.Builder(this)
        .setTitle("¿Vaciar la papelera?")
        .setMessage("Se borrarán para siempre los $count elemento(s) de la papelera.")
        .setNegativeButton("Cancelar", null)
        .setPositiveButton("Vaciar") { _, _ ->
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
        this.text = "DESHACER"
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
        .setTitle(title)
        .setMessage(errors.joinToString("\n"))
        .setPositiveButton("Entendido", null)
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
            !item.isDir && item.extension == "apk" -> "Instalar"
            !item.isDir && item.extension in VIDEO_EXTS -> "Reproducir aquí"
            !item.isDir && item.extension in AUDIO_EXTS -> "Reproducir aquí"
            !item.isDir && item.extension in IMAGE_EXTS -> "Ver aquí"
            !item.isDir && (item.extension == "pdf" || isOfficeFile(item) ||
                isTextFile(item)) -> "Leer aquí"
            else -> "Abrir"
        }) to { openItem(item, stack.last()) }
    )
    if (!item.isDir && item.extension in IMAGE_EXTS &&
        item.extension != "svg" && item.extension != "ico") {
        options.add("Editar aquí" to {
            val intent = Intent(this, ImageEditorActivity::class.java).apply {
                putExtra("path", item.path)
                putExtra("name", item.name)
            }
            try {
                startActivity(intent)
            } catch (e: Throwable) {
                toast("No se pudo abrir el editor de imágenes")
            }
        })
    }
    if (!item.isDir && (item.extension in VIDEO_EXTS ||
            item.extension in AUDIO_EXTS ||
            item.extension in IMAGE_EXTS || item.extension == "pdf" ||
            isOfficeFile(item) || isTextFile(item))) {
        options.add("Abrir con otra app" to { openFile(this, item) })
    }
    if (!item.isDir && item.extension in setOf("zip", "rar", "7z")) {
        options.add("Extraer aquí" to { extractArchiveUi(item, newFolder = false) })
        options.add("Extraer en carpeta nueva" to {
            extractArchiveUi(item, newFolder = true)
        })
    }
    if (!item.isDir) {
        options.add(
            (if (isFavorite(item)) "Quitar de favoritos"
            else "Marcar como favorito") to { toggleFavorite(item) }
        )
    }
    options.add("Compartir" to { shareFiles(this, listOf(item)) })
    options.add("Comprimir en ZIP" to { showCompressDialog(listOf(item)) })
    options.add("Copiar" to { picker = true to listOf(item); pickerPath = rootPath; render() })
    options.add("Mover" to { picker = false to listOf(item); pickerPath = rootPath; render() })
    options.add("Renombrar" to { showRenameDialog(item) })
    options.add("Detalles" to { showDetails(item) })
    options.add("Borrar (a la papelera)" to { trashSelected(listOf(item)) })
    showPlumaMenu(
        title = item.name,
        subtitle = if (item.isDir) "Carpeta"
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
        subtitle = if (original != null) "Estaba en: $original"
            else "Se restaurará a Descargas",
        thumbnail = menuThumbnail(item),
        fallbackIcon = menuFallbackIcon(item),
        options = listOf(
            "Restaurar" to { restoreSelected(listOf(item)) },
            "Detalles" to { showDetails(item) },
            "Borrar para siempre" to { confirmPermanentDelete(listOf(item)) }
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
        .setTitle("Renombrar")
        .setView(input)
        .setNegativeButton("Cancelar", null)
        .setPositiveButton("Renombrar") { _, _ ->
            val newName = input.text.toString().trim()
            if (newName.isEmpty() || newName == item.name) return@setPositiveButton
            bg.execute {
                var renamedPath: String? = null
                val error = try {
                    val newPath = renameItem(item.path, newName)
                    renamedPath = newPath
                    remapFavorites(item.path, newPath)
                    null
                } catch (e: Exception) {
                    (e as? uniffi.pluma_core.PlumaException.Io)?.detail ?: e.message ?: "No se pudo renombrar"
                }
                runOnUiThread {
                    selection.clear()
                    invalidateScan()
                    // La lista queda en el archivo renombrado,
                    // no en su vecino (v0.3.2).
                    if (error == null) ReturnAnchor.set(renamedPath)
                    render()
                    toast(error ?: "Renombrado a «$newName»")
                }
            }
        }
        .show()
}

internal fun MainActivity.showCreateFolderDialog(parent: String, after: (() -> Unit)? = null) {
    val input = EditText(this).apply {
        hint = "Nombre de la carpeta"
        setSingleLine(true)
    }
    AlertDialog.Builder(this)
        .setTitle("Nueva carpeta")
        .setView(input)
        .setNegativeButton("Cancelar", null)
        .setPositiveButton("Crear") { _, _ ->
            val name = input.text.toString().trim()
            if (name.isEmpty()) return@setPositiveButton
            bg.execute {
                val error = try {
                    createFolder(parent, name); null
                } catch (e: Exception) {
                    (e as? uniffi.pluma_core.PlumaException.Io)?.detail ?: e.message ?: "No se pudo crear la carpeta"
                }
                runOnUiThread {
                    toast(error ?: "Carpeta «$name» creada")
                    if (after != null) after() else render()
                }
            }
        }
        .show()
}

private fun MainActivity.showDetails(item: Item) {
    val type = if (item.isDir) "Carpeta" else mimeOf(item.name)
    val sizeText = if (item.isDir) "Calculando…" else humanSize(item.sizeBytes)
    val message = StringBuilder()
        .append("Ruta: ${item.path}\n\n")
        .append("Tipo: $type\n")
        .append("Tamaño: $sizeText\n")
        .append("Modificado: ${humanDate(item.modifiedMs)}")
    val dialog = AlertDialog.Builder(this)
        .setTitle(item.name)
        .setMessage(message.toString())
        .setPositiveButton("Cerrar", null)
        .apply {
            if (!item.isDir) {
                setNeutralButton("Compartir") { _, _ -> shareFiles(this@showDetails, listOf(item)) }
            }
        }
        .show()
    if (item.isDir) {
        bg.execute {
            val size = try { RustSafe.count(folderSize(item.path)) } catch (e: Exception) { -1L }
            runOnUiThread {
                if (dialog.isShowing) {
                    dialog.setMessage(
                        "Ruta: ${item.path}\n\nTipo: Carpeta\n" +
                            "Tamaño: ${if (size >= 0) humanSize(size) else "—"}\n" +
                            "Modificado: ${humanDate(item.modifiedMs)}"
                    )
                }
            }
        }
    }
}
