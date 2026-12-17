package com.plumafiles.app

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import uniffi.pluma_core.AnalysisCallback
import uniffi.pluma_core.DuplicateReport
import uniffi.pluma_core.SpaceMap
import uniffi.pluma_core.SpaceEntry
import uniffi.pluma_core.findDuplicates
import uniffi.pluma_core.spaceMap
import uniffi.pluma_core.trashItems
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zona Duplicados + Mapa de espacio (v0.3.5), extraída de
 * MainActivity en v0.3.20 (arquitectura por zonas, primera
 * entrega). Son funciones de extensión sobre MainActivity:
 * mismo estado, misma lógica y mismo aspecto; solo cambia
 * dónde vive el código, para que un arreglo aquí no toque
 * el explorador ni al revés. La lógica pura de presentación
 * sigue en Analysis.kt y el trabajo pesado en Rust.
 */

// Tipos anidados de MainActivity que usa esta zona, con el
// mismo nombre corto que tenían dentro de la clase.
internal typealias Kind = MainActivity.Kind
internal typealias Screen = MainActivity.Screen
internal typealias SpaceCacheEntry = MainActivity.SpaceCacheEntry

// ---------- Duplicados y mapa de espacio (v0.3.5) ----------

internal fun MainActivity.analysisCallback(
    cancel: AtomicBoolean,
    onUiProgress: (String) -> Unit
) = object : AnalysisCallback {
    override fun onProgress(done: ULong, total: ULong, stage: String): Boolean {
        val doneSafe = RustSafe.count(done)
        val totalSafe = RustSafe.count(total)
        val stageText = L.t(stage)
        val text = when {
            totalSafe > 0 && doneSafe >= totalSafe -> stageText
            totalSafe > 0 -> L.t("{0} · {1} de {2}", stageText, doneSafe, totalSafe)
            doneSafe > 0 -> L.t("{0} · {1} archivo(s)", stageText, RustSafe.formatCount(doneSafe))
            else -> stageText
        }
        onUiProgress(text)
        return !cancel.get()
    }
}

internal fun MainActivity.startDuplicateScan(force: Boolean = false) {
    if (duplicateLoading) return
    if (duplicateReport != null && !force) return
    duplicateLoading = true
    duplicateError = null
    duplicateProgress = L.t("Buscando archivos…")
    duplicateCancel.set(false)
    if (force) duplicateSelection.clear()
    if (stack.last().kind == Kind.DUPLICATES) render()
    val callback = analysisCallback(duplicateCancel) { text ->
        val now = System.currentTimeMillis()
        if (now - lastDuplicateProgressUiMs >= 150) {
            lastDuplicateProgressUiMs = now
            runOnUiThread {
                duplicateProgress = text
                duplicateProgressView?.text = text
            }
        }
    }
    bg.execute {
        var report: DuplicateReport? = null
        var error: String? = null
        try {
            report = findDuplicates(rootPath, callback)
        } catch (e: Throwable) {
            error = (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                ?: L.t("No se pudo buscar duplicados en este teléfono.")
        }
        runOnUiThread {
            duplicateLoading = false
            val result = report
            when {
                error != null -> duplicateError = error
                result == null -> duplicateError =
                    L.t("No se pudo buscar duplicados.")
                result.cancelled -> {
                    duplicateError =
                        L.t("Búsqueda cancelada. No se borró nada.")
                }
                else -> {
                    duplicateReport = result
                    duplicateGroups = result.groups.map { group ->
                        DuplicateUiGroup(
                            RustSafe.count(group.sizeBytes),
                            group.files.map { file ->
                                Item(
                                    file.path, file.name, false,
                                    RustSafe.count(file.sizeBytes),
                                    file.modifiedMs
                                )
                            }
                        )
                    }
                    duplicateSelection.retainAll(
                        duplicateGroups.flatMap { g ->
                            g.files.map { it.path }
                        }.toSet()
                    )
                    rebuildDuplicateRows()
                }
            }
            if (stack.last().kind == Kind.DUPLICATES) render()
        }
    }
}

internal fun MainActivity.rebuildDuplicateRows() {
    duplicateRows = duplicateGroups.flatMapIndexed { index, group ->
        listOf<MainActivity.DuplicateRow>(MainActivity.DuplicateRow.Header(group, index)) +
            group.files.map { MainActivity.DuplicateRow.FileRow(group, it) }
    }
    items = duplicateGroups.flatMap { it.files }
    itemsScreen = stack.lastOrNull {
        it.kind == Kind.DUPLICATES
    } ?: itemsScreen
    itemsCount = items.size
}

internal fun MainActivity.analysisMessageView(
    title: String, message: String, button: String,
    action: () -> Unit
): View {
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(28), dp(28), dp(28), dp(28))
        setBackgroundColor(pal.bg)
    }
    col.addView(TextView(this).apply {
        text = title
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
        gravity = Gravity.CENTER
    })
    col.addView(TextView(this).apply {
        text = message
        textSize = 15f
        setTextColor(pal.muted)
        gravity = Gravity.CENTER
        setPadding(0, dp(10), 0, dp(18))
    })
    col.addView(Button(this).apply {
        text = button
        minHeight = dp(48)
        contentDescription = button
        setOnClickListener { action() }
    })
    return col
}

internal fun MainActivity.analysisLoadingView(
    title: String, progress: String, cancel: AtomicBoolean,
    setProgressView: (TextView) -> Unit
): View {
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(28), dp(28), dp(28), dp(28))
        setBackgroundColor(pal.bg)
    }
    col.addView(ProgressBar(this).apply {
        contentDescription = title
    })
    col.addView(TextView(this).apply {
        text = title
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
        gravity = Gravity.CENTER
        setPadding(0, dp(16), 0, dp(8))
    })
    val progressView = TextView(this).apply {
        text = progress
        textSize = 14.5f
        setTextColor(pal.muted)
        gravity = Gravity.CENTER
        setPadding(0, 0, 0, dp(18))
    }
    setProgressView(progressView)
    col.addView(progressView)
    col.addView(Button(this).apply {
        text = L.t("Cancelar")
        minHeight = dp(48)
        contentDescription = L.t("Cancelar análisis")
        setOnClickListener {
            cancel.set(true)
            progressView.text = L.t("Cancelando…")
            isEnabled = false
        }
    })
    return col
}

internal fun MainActivity.duplicatesBody(screen: Screen): View {
    if (duplicateLoading && duplicateReport == null) {
        return analysisLoadingView(
            L.t("Buscando duplicados exactos"),
            duplicateProgress, duplicateCancel
        ) { duplicateProgressView = it }
    }
    val report = duplicateReport
    if (report == null) {
        return analysisMessageView(
            L.t("Duplicados"),
            duplicateError ?: L.t("Pluma compara tamaño y contenido ") +
                L.t("exacto. No borra nada sin que lo marques y confirmes."),
            L.t("Buscar duplicados")
        ) { startDuplicateScan(force = true) }
    }

    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(pal.bg)
        setPadding(dp(14), dp(12), dp(14), dp(10))
    }
    val totalRecoverable = duplicateGroups.sumOf { it.recoverableBytes }
    val summary = cardLayout().apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }
    summary.addView(TextView(this).apply {
        text = if (duplicateGroups.isEmpty())
            L.t("No hay duplicados exactos")
        else L.t("{0} recuperables", humanSize(totalRecoverable))
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
    })
    summary.addView(TextView(this).apply {
        text = L.t("{0} grupo(s) · ", duplicateGroups.size) +
            L.t("{0} archivos revisados", RustSafe.formatCount(report.scannedFiles)) +
            if (RustSafe.count(report.skippedFiles) > 0)
                L.t(" · {0} no revisados", RustSafe.formatCount(report.skippedFiles))
            else ""
        textSize = 13.5f
        setTextColor(pal.muted)
        setPadding(0, dp(4), 0, dp(6))
    })
    summary.addView(TextView(this).apply {
        text = L.t("Marca solo las copias que quieras mover a la ") +
            L.t("papelera. Tocar una copia la abre.")
        textSize = 13.5f
        setTextColor(pal.muted)
    })
    if (duplicateLoading) {
        val progressView = TextView(this).apply {
            text = duplicateProgress
            textSize = 13.5f
            setTextColor(pal.accent)
            setPadding(0, dp(8), 0, 0)
        }
        duplicateProgressView = progressView
        summary.addView(progressView)
        summary.addView(Button(this).apply {
            text = L.t("Cancelar búsqueda")
            minHeight = dp(48)
            setOnClickListener {
                duplicateCancel.set(true)
                progressView.text = L.t("Cancelando…")
                isEnabled = false
            }
        })
    } else if (duplicateError != null) {
        summary.addView(TextView(this).apply {
            text = L.t(duplicateError ?: "")
            textSize = 13.5f
            setTextColor(Color.rgb(220, 38, 38))
            setPadding(0, dp(8), 0, 0)
        })
    }
    col.addView(summary)

    if (duplicateGroups.isEmpty()) {
        col.addView(TextView(this).apply {
            text = L.t("Tus archivos no tienen copias exactas fuera ") +
                L.t("de la papelera y las carpetas protegidas.")
            textSize = 15f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(28), dp(18), dp(18))
        }, weight1())
        return col
    }

    rebuildDuplicateRows()
    val adapter = object : BaseAdapter() {
        override fun getCount() = duplicateRows.size
        override fun getItem(position: Int) = duplicateRows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) =
            if (duplicateRows[position] is MainActivity.DuplicateRow.Header) 0 else 1
        override fun isEnabled(position: Int) = true

        override fun getView(
            position: Int, convertView: View?, parent: ViewGroup
        ): View {
            return when (val row = duplicateRows[position]) {
                is MainActivity.DuplicateRow.Header -> {
                    val view = (convertView as? TextView)
                        ?: TextView(this@duplicatesBody).apply {
                            setPadding(dp(12), dp(12), dp(12), dp(8))
                            textSize = 14.5f
                            typeface = Typeface.DEFAULT_BOLD
                        }
                    view.text = L.t("Grupo {0} · ", row.index + 1) +
                        L.t("{0} copias de ", row.group.files.size) +
                        "${humanSize(row.group.sizeBytes)} · " +
                        L.t("recuperar {0}", humanSize(row.group.recoverableBytes))
                    view.setTextColor(pal.text)
                    view.setBackgroundColor(pal.chip)
                    view.contentDescription = view.text
                    view
                }
                is MainActivity.DuplicateRow.FileRow -> {
                    val view = (convertView as? LinearLayout)
                        ?: buildDuplicateFileRow()
                    fillDuplicateFileRow(view, row, screen)
                    view
                }
            }
        }
    }
    duplicateAdapter = adapter
    val list = ListView(this).apply {
        this.adapter = adapter
        divider = android.graphics.drawable.ColorDrawable(pal.divider)
        dividerHeight = 1
    }
    currentListView = list
    currentAdapter = adapter
    currentListKey = screenListKey(screen)
    currentListIsAlbums = false
    col.addView(list, weight1())
    restoreAnchor(list, currentListKey!!, duplicateRows.map {
        when (it) {
            is MainActivity.DuplicateRow.Header ->
                "grupo:${it.group.files.firstOrNull()?.path ?: it.index}"
            is MainActivity.DuplicateRow.FileRow -> it.item.path
        }
    })

    val footer = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(10), dp(4), dp(2))
    }
    val footerText = TextView(this).apply {
        textSize = 14f
        setTextColor(pal.text)
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
    }
    duplicateFooterText = footerText
    footer.addView(footerText)
    val trashButton = Button(this).apply {
        text = L.t("A la papelera")
        minHeight = dp(48)
        contentDescription =
            L.t("Mover duplicados marcados a la papelera")
        setOnClickListener { confirmTrashDuplicates() }
    }
    duplicateTrashButton = trashButton
    footer.addView(trashButton)
    col.addView(footer)
    updateDuplicateFooter()
    return col
}

internal fun MainActivity.buildDuplicateFileRow(): LinearLayout {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), dp(8), dp(8), dp(8))
        minimumHeight = dp(64)
    }
    row.addView(CheckBox(this).apply {
        minWidth = dp(48)
        minHeight = dp(48)
    })
    val iconBox = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply {
            marginEnd = dp(10)
        }
    }
    iconBox.addView(iconHolder(30))
    iconBox.addView(ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    })
    row.addView(iconBox)
    val texts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
    }
    repeat(3) {
        texts.addView(TextView(this).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
    }
    row.addView(texts)
    return row
}

internal fun MainActivity.fillDuplicateFileRow(
    row: LinearLayout, rowData: MainActivity.DuplicateRow.FileRow, screen: Screen
) {
    val item = rowData.item
    val selected = item.path in duplicateSelection
    row.setBackgroundColor(
        if (selected) {
            if (pal.dark) Color.rgb(28, 52, 58)
            else Color.rgb(204, 242, 235)
        } else Color.TRANSPARENT
    )
    val check = row.getChildAt(0) as CheckBox
    check.setOnCheckedChangeListener(null)
    check.isChecked = selected
    check.contentDescription =
        if (selected) L.t("Desmarcar copia {0}", item.name)
        else L.t("Marcar copia {0} para la papelera", item.name)
    check.setOnCheckedChangeListener { _, checked ->
        toggleDuplicateSelection(rowData.group, item, checked)
    }
    val iconBox = row.getChildAt(1) as FrameLayout
    val iconHolderView = iconBox.getChildAt(0) as FrameLayout
    val thumb = iconBox.getChildAt(1) as ImageView
    val (fileIcon, color) = iconFor(item)
    setFileIcon(iconHolderView, fileIcon, color, 12)
    thumb.setImageBitmap(null)
    thumb.visibility = View.GONE
    if (item.extension in IMAGE_EXTS || item.extension in VIDEO_EXTS) {
        loadThumb(item, thumb)
    }
    val texts = row.getChildAt(2) as LinearLayout
    val isFav = synchronized(favoritesLock) { item.path in favorites }
    (texts.getChildAt(0) as TextView).apply {
        text = if (isFav) L.t("{0} · favorito", item.name) else item.name
        textSize = 15.5f
        setTextColor(pal.text)
    }
    (texts.getChildAt(1) as TextView).apply {
        text = listOfNotNull(
            humanSize(item.sizeBytes), relativeTime(item.modifiedMs)
        ).joinToString(" · ")
        textSize = 12.5f
        setTextColor(pal.muted)
    }
    (texts.getChildAt(2) as TextView).apply {
        text = L.t("En {0}", duplicateFolderLabel(item.path, rootPath))
        textSize = 12.5f
        setTextColor(pal.muted)
    }
    row.contentDescription = L.t("{0}, copia en ", item.name) +
        duplicateFolderLabel(item.path, rootPath) +
        if (selected) L.t(", marcada para la papelera") else ""
    row.setOnClickListener {
        items = duplicateGroups.flatMap { it.files }
        itemsScreen = screen
        itemsCount = items.size
        openItem(item, screen)
    }
    row.setOnLongClickListener {
        showItemMenu(item)
        true
    }
}

internal fun MainActivity.toggleDuplicateSelection(
    group: DuplicateUiGroup, item: Item, checked: Boolean
) {
    if (!checked) {
        duplicateSelection.remove(item.path)
        duplicateAdapter?.notifyDataSetChanged()
        updateDuplicateFooter()
        return
    }
    if (duplicateWouldSelectAll(group, duplicateSelection, item.path)) {
        AlertDialog.Builder(this)
            .setTitle(L.t("Marcarías todas las copias"))
            .setMessage(
                L.t("Si mueves todas a la papelera, ya no quedará ") +
                    L.t("ninguna copia de «{0}» en tus carpetas. ", item.name) +
                    L.t("Podrás restaurarla desde la papelera, pero lo ") +
                    L.t("seguro es conservar al menos una.")
            )
            .setNegativeButton(L.t("Conservar una")) { _, _ ->
                duplicateAdapter?.notifyDataSetChanged()
            }
            .setPositiveButton(L.t("Marcar igualmente")) { _, _ ->
                duplicateSelection.add(item.path)
                duplicateAdapter?.notifyDataSetChanged()
                updateDuplicateFooter()
            }
            .setOnCancelListener {
                duplicateAdapter?.notifyDataSetChanged()
            }
            .show()
        return
    }
    duplicateSelection.add(item.path)
    duplicateAdapter?.notifyDataSetChanged()
    updateDuplicateFooter()
}

internal fun MainActivity.updateDuplicateFooter() {
    val count = duplicateSelection.size
    val bytes = duplicateSelectedBytes(duplicateGroups, duplicateSelection)
    duplicateFooterText?.text = if (count == 0)
        L.t("Ninguna copia marcada")
    else L.t("{0} marcada(s) · {1}", count, humanSize(bytes))
    duplicateTrashButton?.isEnabled = count > 0
}

internal fun MainActivity.confirmTrashDuplicates() {
    val selected = duplicateGroups.flatMap { it.files }
        .filter { it.path in duplicateSelection }
    if (selected.isEmpty()) return
    val bytes = duplicateSelectedBytes(duplicateGroups, duplicateSelection)
    val fullySelected = duplicateGroupsFullySelected(
        duplicateGroups, duplicateSelection
    ).size
    val warning = if (fullySelected > 0)
        L.t("\n\nAtención: en {0} grupo(s) marcaste todas las ", fullySelected) +
            L.t("copias: no quedará ninguna en tus carpetas.")
    else ""
    AlertDialog.Builder(this)
        .setTitle(L.t("¿Mover a la papelera?"))
        .setMessage(
            L.t("Se moverán {0} copia(s) ", selected.size) +
                L.t("({0}) a la papelera de Pluma. ", humanSize(bytes)) +
                L.t("No es borrado permanente: podrás restaurarlas.") +
                warning
        )
        .setNegativeButton(L.t("Cancelar"), null)
        .setPositiveButton(L.t("Mover a la papelera")) { _, _ ->
            trashDuplicates(selected)
        }
        .show()
}

internal fun MainActivity.trashDuplicates(selected: List<Item>) {
    val groupsBefore = duplicateGroups
    val reportBefore = duplicateReport
    val dialog = progressDialog(L.t("Moviendo duplicados a la papelera…"))
    bg.execute {
        val result = trashItems(selected.map { it.path }, trashPath)
        runOnUiThread {
            dialog.dismiss()
            result.records.forEach { record ->
                trashIndexPut(
                    File(record.trashedPath).name, record.originalPath
                )
            }
            val removed = result.records.map { it.originalPath }.toSet()
            duplicateGroups = duplicateGroupsWithout(
                duplicateGroups, removed
            )
            duplicateSelection.removeAll(removed)
            rebuildDuplicateRows()
            spaceCache.clear()
            invalidateScan()
            render()
            if (result.records.isNotEmpty()) {
                showUndo(
                    L.t("{0} duplicado(s) en la papelera", result.records.size)
                ) {
                    undoTrash(result.records) {
                        duplicateGroups = groupsBefore
                        duplicateReport = reportBefore
                        rebuildDuplicateRows()
                    }
                }
            }
            if (RustSafe.int(result.failed) > 0) {
                showErrors(
                    L.t("Algunos duplicados no se pudieron mover"),
                    result.errors
                )
            }
        }
    }
}

internal fun MainActivity.startSpaceMap(path: String, force: Boolean = false) {
    if (spaceLoadingPath == path) return
    val cached = spaceCache[path]
    if (!force && cached != null &&
        System.currentTimeMillis() - cached.atMs < 120_000
    ) return
    spaceLoadingPath = path
    spaceError = null
    spaceProgress = L.t("Calculando espacio…")
    spaceCancel.set(false)
    if (stack.last().kind == Kind.SPACE_MAP &&
        (stack.last().path ?: rootPath) == path
    ) render()
    val callback = analysisCallback(spaceCancel) { text ->
        val now = System.currentTimeMillis()
        if (now - lastSpaceProgressUiMs >= 150) {
            lastSpaceProgressUiMs = now
            runOnUiThread {
                spaceProgress = text
                spaceProgressView?.text = text
            }
        }
    }
    bg.execute {
        var map: SpaceMap? = null
        var error: String? = null
        try {
            map = spaceMap(path, rootPath, callback)
        } catch (e: Throwable) {
            error = (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                ?: L.t("No se pudo calcular el espacio de esta carpeta.")
        }
        runOnUiThread {
            if (spaceLoadingPath == path) spaceLoadingPath = null
            val result = map
            when {
                error != null -> spaceError = error
                result == null -> spaceError =
                    L.t("No se pudo calcular el espacio.")
                result.cancelled -> spaceError =
                    L.t("Cálculo cancelado. No se cambió nada.")
                else -> spaceCache[path] =
                    SpaceCacheEntry(result, System.currentTimeMillis())
            }
            val top = stack.last()
            if (top.kind == Kind.SPACE_MAP &&
                (top.path ?: rootPath) == path
            ) render()
        }
    }
}

internal fun MainActivity.spaceMapBody(screen: Screen): View {
    val path = screen.path ?: rootPath
    val cached = spaceCache[path]
    if (cached == null && spaceLoadingPath == path) {
        return analysisLoadingView(
            L.t("Calculando espacio"), spaceProgress, spaceCancel
        ) { spaceProgressView = it }
    }
    if (cached == null) {
        return analysisMessageView(
            L.t("Mapa de espacio"),
            spaceError ?: L.t("Calcula cuánto pesa cada carpeta ") +
                L.t("para ver dónde se va tu almacenamiento."),
            L.t("Calcular espacio")
        ) { startSpaceMap(path, force = true) }
    }

    val map = cached.map
    spaceEntries = map.entries
    items = map.entries.map { entry ->
        Item(
            entry.path, entry.name, entry.isDir,
            RustSafe.count(entry.sizeBytes), entry.modifiedMs
        )
    }
    itemsScreen = screen
    itemsCount = items.size

    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(pal.bg)
        setPadding(dp(14), dp(12), dp(14), dp(10))
    }
    val total = RustSafe.count(map.totalBytes)
    val summary = cardLayout().apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }
    summary.addView(TextView(this).apply {
        text = humanSize(total)
        textSize = 22f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
    })
    summary.addView(TextView(this).apply {
        text = L.t("{0} archivo(s)", RustSafe.formatCount(map.fileCount)) +
            L.t(" · actualizado {0}", relativeTime(cached.atMs) ?: L.t("ahora")) +
            if (RustSafe.count(map.skippedEntries) > 0)
                " · ${RustSafe.formatCount(map.skippedEntries)} " +
                    L.t("elemento(s) no medidos")
            else ""
        textSize = 13.5f
        setTextColor(pal.muted)
        setPadding(0, dp(4), 0, dp(4))
    })
    if (path != rootPath) {
        summary.addView(TextView(this).apply {
            text = path.removePrefix(rootPath).trim('/').ifEmpty { L.t("Interno") }
                .ifEmpty { L.t("Almacenamiento interno") }
            textSize = 13.5f
            setTextColor(pal.muted)
        })
    }
    if (spaceLoadingPath == path) {
        val progressView = TextView(this).apply {
            text = spaceProgress
            textSize = 13.5f
            setTextColor(pal.accent)
            setPadding(0, dp(8), 0, 0)
        }
        spaceProgressView = progressView
        summary.addView(progressView)
        summary.addView(Button(this).apply {
            text = L.t("Cancelar cálculo")
            minHeight = dp(48)
            setOnClickListener {
                spaceCancel.set(true)
                progressView.text = L.t("Cancelando…")
                isEnabled = false
            }
        })
    } else if (spaceError != null) {
        summary.addView(TextView(this).apply {
            text = L.t(spaceError ?: "")
            textSize = 13.5f
            setTextColor(Color.rgb(220, 38, 38))
            setPadding(0, dp(8), 0, 0)
        })
    }
    col.addView(summary)

    if (map.entries.isEmpty()) {
        col.addView(TextView(this).apply {
            text = L.t("Esta carpeta está vacía")
            textSize = 15f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(28), dp(18), dp(18))
        }, weight1())
        return col
    }

    val adapter = object : BaseAdapter() {
        override fun getCount() = spaceEntries.size
        override fun getItem(position: Int) = spaceEntries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(
            position: Int, convertView: View?, parent: ViewGroup
        ): View {
            val entry = spaceEntries[position]
            val view = (convertView as? LinearLayout)
                ?: buildSpaceRow()
            fillSpaceRow(view, entry, total, screen)
            return view
        }
    }
    val list = ListView(this).apply {
        this.adapter = adapter
        divider = android.graphics.drawable.ColorDrawable(pal.divider)
        dividerHeight = 1
    }
    currentListView = list
    currentAdapter = adapter
    currentListKey = screenListKey(screen)
    currentListIsAlbums = false
    col.addView(list, weight1())
    restoreAnchor(
        list, currentListKey!!, spaceEntries.map { it.path }
    )
    return col
}

internal fun MainActivity.buildSpaceRow(): LinearLayout {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(8), dp(9), dp(8), dp(10))
        minimumHeight = dp(72)
    }
    val top = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val iconBox = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply {
            marginEnd = dp(10)
        }
    }
    iconBox.addView(iconHolder(30))
    iconBox.addView(ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    })
    top.addView(iconBox)
    val texts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
    }
    repeat(2) {
        texts.addView(TextView(this).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
    }
    top.addView(texts)
    top.addView(PromoIconView(this, PromoIcon.NEXT, pal.muted).apply {
        layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            .apply { gravity = Gravity.CENTER_VERTICAL }
    })
    row.addView(top)
    row.addView(FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(12)
        ).apply { topMargin = dp(8) }
    })
    return row
}

internal fun MainActivity.fillSpaceRow(
    row: LinearLayout, entry: SpaceEntry, total: Long, screen: Screen
) {
    val size = RustSafe.count(entry.sizeBytes)
    val item = Item(
        entry.path, entry.name, entry.isDir, size, entry.modifiedMs
    )
    val top = row.getChildAt(0) as LinearLayout
    val iconBox = top.getChildAt(0) as FrameLayout
    val iconHolderView = iconBox.getChildAt(0) as FrameLayout
    val thumb = iconBox.getChildAt(1) as ImageView
    val isTrash = entry.path == trashPath
    val (fileIcon, color) = if (isTrash) PromoIcon.TRASH to 0xFFE8ECF5.toInt()
        else iconFor(item)
    setFileIcon(iconHolderView, fileIcon, color, 12)
    thumb.setImageBitmap(null)
    thumb.visibility = View.GONE
    if (!entry.isDir &&
        (item.extension in IMAGE_EXTS || item.extension in VIDEO_EXTS)
    ) loadThumb(item, thumb)
    val texts = top.getChildAt(1) as LinearLayout
    (texts.getChildAt(0) as TextView).apply {
        text = if (isTrash) L.t("Papelera de Pluma") else entry.name
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
    }
    (texts.getChildAt(1) as TextView).apply {
        text = when {
            !entry.accessible ->
                L.t("Protegida por Android · tamaño no disponible")
            entry.isDir ->
                "${humanSize(size)} · ${spacePercentText(size, total)}" +
                    L.t(" · {0} archivo(s)", RustSafe.formatCount(entry.fileCount))
            else -> listOfNotNull(
                humanSize(size), spacePercentText(size, total),
                relativeTime(entry.modifiedMs)
            ).joinToString(" · ")
        }
        textSize = 12.5f
        setTextColor(pal.muted)
    }
    (top.getChildAt(2) as PromoIconView).iconColor = pal.muted
    val barHolder = row.getChildAt(1) as FrameLayout
    barHolder.removeAllViews()
    barHolder.addView(
        StorageBar(
            this, spaceFraction(size, total), pal.accent, pal.chip
        ),
        FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    )
    row.contentDescription = when {
        !entry.accessible -> L.t("{0}, protegida por Android", entry.name)
        entry.isDir -> L.t("Carpeta {0}, {1}, ", entry.name, humanSize(size)) +
            spacePercentText(size, total)
        else -> "${entry.name}, ${humanSize(size)}, " +
            spacePercentText(size, total)
    }
    row.setOnClickListener {
        when {
            !entry.accessible -> toast(
                L.t("Android protege esta carpeta; Pluma no puede medirla")
            )
            isTrash -> {
                stack.add(Screen(Kind.TRASH, "Papelera")); render()
            }
            entry.isDir -> {
                stack.add(
                    Screen(Kind.SPACE_MAP, entry.name, entry.path)
                )
                render()
                startSpaceMap(entry.path)
            }
            else -> {
                items = spaceEntries.filter { !it.isDir }.map {
                    Item(
                        it.path, it.name, false,
                        RustSafe.count(it.sizeBytes), it.modifiedMs
                    )
                }
                itemsScreen = screen
                itemsCount = items.size
                openItem(item, screen)
            }
        }
    }
    row.setOnLongClickListener {
        if (entry.accessible && !isTrash) showItemMenu(item)
        true
    }
}
