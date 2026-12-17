package com.plumafiles.app

import android.app.AlertDialog
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import uniffi.pluma_core.ProgressCallback
import uniffi.pluma_core.createZip
import uniffi.pluma_core.extractArchive
import uniffi.pluma_core.listArchive
import java.io.File

/**
 * Zona Comprimidos, extraída de MainActivity en v0.3.25
 * (arquitectura por zonas, última entrega). Son funciones
 * de extensión sobre MainActivity: mismo estado, misma
 * lógica y mismo aspecto; solo cambia dónde vive el
 * código, para que un arreglo aquí no toque las listas ni
 * las acciones de archivo ni al revés. Aquí viven abrir
 * ZIP/RAR/7z como carpeta, el diálogo de contraseña,
 * extraer aquí o en carpeta nueva con progreso, comprimir
 * en ZIP eligiendo destino y nombre, y los detalles de un
 * elemento dentro del comprimido. El estado (contraseñas
 * de la sesión, selector de destino) sigue en
 * MainActivity; las contraseñas solo viven en memoria de
 * la sesión, nunca en disco ni en preferencias.
 */

/** Contenido de un ZIP/RAR/7z como si fuera carpeta, con acciones de
 *  extracción arriba. Dentro no hay selección: tocar una carpeta
 *  entra, tocar un archivo muestra sus datos. */
internal fun MainActivity.archiveBody(screen: Screen): View {
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(pal.bg)
    }
    val actions = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(2))
    }
    val archiveItem = Item(
        screen.path ?: "", File(screen.path ?: "").name, false, 0, 0
    )
    // Misma altura y ancho para los dos (v0.1.5): con WRAP_CONTENT el
    // de dos líneas quedaba más alto y el otro se veía caído.
    fun extractButton(label: String, newFolder: Boolean, marginEnd: Int) =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setOnClickListener { extractArchiveUi(archiveItem, newFolder) }
            layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f)
                .apply { this.marginEnd = marginEnd }
        }
    actions.addView(extractButton("Extraer aquí", newFolder = false, marginEnd = dp(8)))
    actions.addView(extractButton("En carpeta nueva", newFolder = true, marginEnd = 0))
    col.addView(actions)
    col.addView(listBody(screen), weight1())
    return col
}

/** Cancela el selector de destino del ZIP y vuelve al diálogo
 *  de comprimir con el destino y nombre que ya tenía. */
internal fun MainActivity.cancelCompressPicker() {
    val pending = compressPicker ?: return
    compressPicker = null
    render()
    showCompressDialog(pending.first, pending.third, pending.second)
}

/** Puente de progreso Rust → diálogo (extraer / comprimir). */
private fun MainActivity.progressCallback(verb: String) = object : ProgressCallback {
    override fun onProgress(done: UInt, total: UInt, name: String) {
        runOnUiThread {
            progressText?.text = if (RustSafe.int(total) > 0)
                "$verb ${RustSafe.int(done)} de ${RustSafe.int(total)}" +
                    if (name.isNotEmpty()) "\n$name" else ""
            else "$verb…"
        }
    }
}


/** Abre un ZIP/RAR/7z como carpeta. Si trae contraseña, la pide con
 *  diálogo (y reintenta si es incorrecta) antes de entrar. */
internal fun MainActivity.openArchive(item: Item) {
    val cached = archivePasswords[item.path]
    bg.execute {
        var needs = false
        var wrong = false
        var error: String? = null
        try {
            needs = listArchive(item.path, cached).needsPassword
        } catch (e: uniffi.pluma_core.PlumaException.PasswordRequired) {
            needs = true
        } catch (e: uniffi.pluma_core.PlumaException.WrongPassword) {
            wrong = true
        } catch (e: Throwable) {
            error = (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                ?: "No se pudo abrir «${item.name}»"
        }
        runOnUiThread {
            when {
                error != null -> toast(error)
                wrong -> {
                    archivePasswords.remove(item.path)
                    promptPassword(item, wrong = true) { pw ->
                        verifyAndOpenArchive(item, pw)
                    }
                }
                needs && cached == null -> promptPassword(item, wrong = false) { pw ->
                    verifyAndOpenArchive(item, pw)
                }
                else -> {
                    stack.add(Screen(Kind.ARCHIVE, item.name, item.path)); render()
                }
            }
        }
    }
}

private fun MainActivity.verifyAndOpenArchive(item: Item, password: String) {
    bg.execute {
        var wrong = false
        var error: String? = null
        try {
            listArchive(item.path, password)
        } catch (e: uniffi.pluma_core.PlumaException.WrongPassword) {
            wrong = true
        } catch (e: Throwable) {
            error = (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                ?: "No se pudo abrir «${item.name}»"
        }
        runOnUiThread {
            when {
                wrong -> promptPassword(item, wrong = true) { pw ->
                    verifyAndOpenArchive(item, pw)
                }
                error != null -> toast(error)
                else -> {
                    archivePasswords[item.path] = password
                    stack.add(Screen(Kind.ARCHIVE, item.name, item.path)); render()
                }
            }
        }
    }
}

/** Diálogo de contraseña de comprimido, con mostrar/ocultar. */
private fun MainActivity.promptPassword(item: Item, wrong: Boolean, onOk: (String) -> Unit) {
    val layout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(8), dp(24), dp(4))
    }
    if (wrong) {
        layout.addView(TextView(this).apply {
            text = "Contraseña incorrecta, inténtalo de nuevo"
            setTextColor(Color.rgb(220, 38, 38))
            textSize = 14.5f
            setPadding(0, 0, 0, dp(8))
        })
    }
    val input = EditText(this).apply {
        hint = "Contraseña"
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    layout.addView(input)
    layout.addView(CheckBox(this).apply {
        text = "Mostrar contraseña"
        setOnCheckedChangeListener { _, checked ->
            val pos = input.selectionEnd
            input.inputType = InputType.TYPE_CLASS_TEXT or
                if (checked) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                else InputType.TYPE_TEXT_VARIATION_PASSWORD
            input.setSelection(pos.coerceAtLeast(0))
        }
    })
    AlertDialog.Builder(this)
        .setTitle("«${item.name}» tiene contraseña")
        .setMessage("Escribe la contraseña para abrirlo. Solo se usa en esta sesión, no se guarda.")
        .setView(layout)
        .setNegativeButton("Cancelar", null)
        .setPositiveButton("Abrir") { _, _ ->
            val pw = input.text.toString()
            if (pw.isNotEmpty()) onOk(pw)
        }
        .show()
}

internal fun MainActivity.extractArchiveUi(item: Item, newFolder: Boolean) {
    val parent = item.parentPath.ifEmpty { rootPath }
    val dest = if (newFolder) {
        val stem = item.name.substringBeforeLast('.').ifEmpty { item.name }
        var candidate = File(parent, stem)
        var n = 1
        while (candidate.exists()) candidate = File(parent, "$stem (${n++})")
        candidate.path
    } else parent

    // attempt y extractChecked se llaman entre sí (reintento
    // con contraseña): attempt va como lambda tardía.
    lateinit var attempt: (String?) -> Unit
    fun extractChecked(password: String?) {
        val dialog = progressDialog("Extrayendo «${item.name}»…")
        bg.execute {
            var result: uniffi.pluma_core.OpResult? = null
            var askPassword: Boolean? = null // false=falta, true=incorrecta
            var error: String? = null
            try {
                result = extractArchive(
                    item.path, dest, password, progressCallback("Extrayendo")
                )
            } catch (e: uniffi.pluma_core.PlumaException.PasswordRequired) {
                askPassword = false
            } catch (e: uniffi.pluma_core.PlumaException.WrongPassword) {
                askPassword = true
            } catch (e: Throwable) {
                error = (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                    ?: "No se pudo extraer «${item.name}»"
            }
            runOnUiThread {
                dialog.dismiss()
                val ask = askPassword
                val res = result
                when {
                    ask != null -> {
                        if (ask) archivePasswords.remove(item.path)
                        promptPassword(item, wrong = ask) { pw ->
                            archivePasswords[item.path] = pw
                            attempt(pw)
                        }
                    }
                    error != null -> toast(error)
                    res != null -> {
                        selection.clear()
                        invalidateScan()
                        // Si estábamos dentro del comprimido, salir a su carpeta.
                        while (stack.size > 1 && stack.last().kind == Kind.ARCHIVE) {
                            stack.removeAt(stack.lastIndex)
                        }
                        render()
                        if (RustSafe.int(res.failed) == 0) {
                            toast("Extraído en ${File(dest).name} (${RustSafe.count(res.succeeded)} elemento(s))")
                        } else {
                            showErrors(
                                "Extraídos ${RustSafe.count(res.succeeded)}, con error ${RustSafe.count(res.failed)}",
                                res.errors
                            )
                        }
                    }
                }
            }
        }
    }
    attempt = { password ->
        // Espacio libre antes de extraer (v0.3.34, punto 7):
        // suma de tamaños sin comprimir contra el libre del
        // destino. Si el listado no se puede leer (falta la
        // contraseña, nombres cifrados), no se bloquea: el
        // flujo de contraseña de abajo manda y al reintentar
        // con contraseña ya se comprueba.
        val checking = progressDialog("Calculando tamaño…")
        bg.execute {
            val needed = try {
                listArchive(item.path, password).entries
                    .filter { !it.isDir }
                    .sumOf { RustSafe.count(it.sizeBytes) }
            } catch (e: Throwable) {
                null
            }
            val free = if (needed != null) freeBytesAt(dest) else null
            runOnUiThread {
                checking.dismiss()
                if (needed != null && free != null &&
                    !SpaceRules.fits(needed, free)
                ) {
                    showNotEnoughSpace("extraer", needed, free)
                } else {
                    extractChecked(password)
                }
            }
        }
    }

    attempt(archivePasswords[item.path])
}

/** Diálogo de comprimir (v0.1.12): nombre editable y carpeta
 *  destino visible y cambiable con el selector de copiar/mover.
 *  Destino inicial: la carpeta actual; desde categoría/búsqueda,
 *  la del primer archivo (antes se usaba sin avisar). */
internal fun MainActivity.showCompressDialog(
    selected: List<Item>,
    destDir: String = stack.last().let {
        if (it.kind == Kind.FOLDER) it.path ?: rootPath
        else selected.firstOrNull()?.parentPath?.ifEmpty { rootPath } ?: rootPath
    },
    zipName: String? = null
) {
    val suggested = if (selected.size == 1)
        selected[0].name.substringBeforeLast('.').ifEmpty { selected[0].name }
    else "Archivo"
    // Hoja promo v1.0.2 (maqueta aprobada por el autor): icono
    // ZIP, campo de nombre redondeado, destino como fila con
    // carpeta y Cambiar, Cancelar discreto y Comprimir
    // degradado. Misma lógica de siempre.
    val ppal = promoPalette(this)
    val (dialog, sheet) = plumaBottomSheet()
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val iconBox = android.widget.FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.argb(if (ppal.dark) 46 else 30,
                Color.red(ppal.accent), Color.green(ppal.accent),
                Color.blue(ppal.accent)))
        }
    }
    iconBox.addView(PromoIconView(this, PromoIcon.ARCHIVE, ppal.accent).apply {
        layoutParams = android.widget.FrameLayout.LayoutParams(dp(28), dp(28)).apply {
            gravity = Gravity.CENTER
        }
    })
    header.addView(iconBox)
    val headerTexts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(14)
        }
    }
    headerTexts.addView(TextView(this).apply {
        text = "Comprimir en ZIP"
        textSize = 19f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(ppal.text)
    })
    headerTexts.addView(TextView(this).apply {
        text = "Se creará con ${selected.size} elemento(s). " +
            "Si ya existe un ZIP con ese nombre, se guarda " +
            "como «nombre (1).zip»."
        textSize = 13.5f
        setTextColor(ppal.muted)
        setPadding(0, dp(3), 0, 0)
    })
    header.addView(headerTexts)
    sheet.addView(header)

    val input = EditText(this).apply {
        setText(zipName ?: "$suggested.zip")
        if (zipName == null) setSelection(0, suggested.length)
        setSingleLine(true)
        textSize = 16f
        setTextColor(ppal.text)
        setHintTextColor(ppal.muted)
        hint = "Nombre del ZIP"
        contentDescription = "Nombre del archivo ZIP"
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.argb(if (ppal.dark) 30 else 18,
                Color.red(ppal.accent), Color.green(ppal.accent),
                Color.blue(ppal.accent)))
            setStroke(dp(1).coerceAtLeast(1), ppal.panelStroke)
        }
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(18)
        }
    }
    sheet.addView(input)

    val destLabel = destDir.removePrefix(rootPath)
        .ifEmpty { "Almacenamiento interno" }
    val destRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = promoPanel(this@showCompressDialog, ppal, 14)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        }
    }
    destRow.addView(PromoIconView(this, PromoIcon.FOLDER, ppal.accent).apply {
        layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
    })
    val destTexts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(12)
        }
    }
    destTexts.addView(TextView(this).apply {
        text = "Guardar en"
        textSize = 12.5f
        setTextColor(ppal.muted)
    })
    destTexts.addView(TextView(this).apply {
        text = destLabel
        textSize = 15.5f
        setTextColor(ppal.text)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
    })
    destRow.addView(destTexts)
    destRow.addView(TextView(this).apply {
        text = "Cambiar"
        textSize = 15f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(ppal.accent)
        setPadding(dp(12), dp(12), dp(4), dp(12))
        isClickable = true
        isFocusable = true
        contentDescription = "Cambiar carpeta de destino"
        setOnClickListener {
            val name = input.text.toString().trim()
                .ifEmpty { "$suggested.zip" }
            dialog.dismiss()
            compressPicker = Triple(selected, name, destDir)
            pickerPath = destDir
            render()
        }
    })
    sheet.addView(destRow)

    val buttons = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(20)
        }
    }
    buttons.addView(TextView(this).apply {
        text = "Cancelar"
        textSize = 16f
        setTextColor(ppal.muted)
        gravity = Gravity.CENTER
        setPadding(dp(20), dp(14), dp(20), dp(14))
        isClickable = true
        isFocusable = true
        contentDescription = "Cancelar"
        setOnClickListener { dialog.dismiss() }
    })
    buttons.addView(TextView(this).apply {
        text = "Comprimir"
        textSize = 16.5f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(ppal.onAccent)
        gravity = Gravity.CENTER
        background = promoGradientButton(this@showCompressDialog, ppal)
        setPadding(dp(20), dp(15), dp(20), dp(15))
        isClickable = true
        isFocusable = true
        contentDescription = "Comprimir en ZIP"
        layoutParams = LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(12)
        }
        setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isEmpty()) return@setOnClickListener
            dialog.dismiss()
            // Espacio libre antes de comprimir (v0.3.34):
            // estimación por arriba; si no cabe ni así, aviso
            // con opción de intentar (el ZIP suele encoger).
            val checking = progressDialog("Calculando tamaño…")
            bg.execute {
                val free = freeBytesAt(destDir)
                val estimate = if (free != null) SpaceRules.compressEstimate(
                    totalBytesOf(selected.map { it.path }).first,
                    selected.size
                ) else null
                runOnUiThread {
                    checking.dismiss()
                    if (estimate != null && free != null &&
                        !SpaceRules.fits(estimate, free)
                    ) {
                        showNotEnoughSpace(
                            "comprimir", estimate, free,
                            estimate = true
                        ) { compressChecked(selected, destDir, name) }
                    } else {
                        compressChecked(selected, destDir, name)
                    }
                }
            }
        }
    })
    sheet.addView(buttons)
    dialog.show()
}

private fun MainActivity.compressChecked(
    selected: List<Item>, destDir: String, name: String
) {
    val progress = progressDialog("Comprimiendo…")
    bg.execute {
        var created: String? = null
        val error = try {
            created = createZip(
                selected.map { it.path }, destDir, name,
                progressCallback("Comprimiendo")
            ); null
        } catch (e: Throwable) {
            (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                ?: e.message ?: "No se pudo comprimir"
        }
        runOnUiThread {
            progress.dismiss()
            selection.clear()
            invalidateScan()
            render()
            val path = created
            toast(error ?: if (path != null)
                "ZIP creado: ${File(path).parentFile?.name ?: ""}/${File(path).name}"
            else "ZIP creado")
        }
    }
}

internal fun MainActivity.showArchiveEntryDetails(item: Item) {
    AlertDialog.Builder(this)
        .setTitle(item.name)
        .setMessage(
            "Dentro del comprimido: /${item.path}\n" +
                "Tamaño: ${humanSize(item.sizeBytes)}" +
                if (item.isDir) "\nEs una carpeta del comprimido." else
                    "\nPara usarlo, extráelo con los botones de arriba."
        )
        .setPositiveButton("Entendido", null)
        .show()
}
