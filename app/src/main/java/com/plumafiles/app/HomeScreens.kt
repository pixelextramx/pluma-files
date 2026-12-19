package com.plumafiles.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.StatFs
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Zona Inicio/Accesos/Ajustes, extraída de MainActivity en
 * v0.3.21 (arquitectura por zonas, segunda entrega). Son
 * funciones de extensión sobre MainActivity: mismo estado,
 * misma lógica y mismo aspecto; solo cambia dónde vive el
 * código, para que un arreglo aquí no toque las listas ni
 * las acciones de archivo ni al revés. El encabezado
 * compartido de todas las pantallas sigue en MainActivity;
 * aquí vive el cuerpo de Inicio (búsqueda, almacenamiento,
 * favoritos, categorías, accesos y pie de versión) y los
 * ajustes con respaldo y aviso de diagnóstico (v0.3.18).
 */

// Códigos del selector de documentos del respaldo: antes
// vivían en el companion de MainActivity.
internal const val REQ_EXPORT_BACKUP = 7101
internal const val REQ_IMPORT_BACKUP = 7102

// ---------- Inicio ----------

// Categorías definidas en Catalog.kt (v0.3.4).
internal val MainActivity.categories get() = CATEGORIES


private fun MainActivity.categoryCount(cat: Category): Int? {
    // mediaCounts lleva siempre el conteo más fresco: el de
    // MediaStore al detectar cambios y el del escaneo al
    // terminar (v0.2.2, para que un APK nuevo sume al instante).
    mediaCounts[cat.title]?.let { return it }
    val cache = scanCache
    if (!cache.isNullOrEmpty()) return scanCount(cat, cache)
    return null
}

internal fun MainActivity.homeBody(): View {
    val scroll = ScrollView(this)
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(24))
    }
    // El cuadro de búsqueda (v0.1.5) vive desde v0.3.26
    // fuera del cuerpo, bajo el encabezado como en el resto
    // de ventanas: así los resultados en vivo salen debajo
    // sin tapar la tarjeta de almacenamiento.

    // Tarjeta de almacenamiento
    val stat = try { StatFs(rootPath) } catch (e: Exception) { null }
    val total = stat?.totalBytes ?: 0
    val free = stat?.availableBytes ?: 0
    val used = (total - free).coerceAtLeast(0)
    val card = cardLayout()
    card.addView(TextView(this).apply {
        text = L.t("Almacenamiento interno")
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
    })
    card.addView(TextView(this).apply {
        text = if (total > 0) {
            L.t("{0} usados de {1} · {2} libres", humanSize(used), humanSize(total), humanSize(free))
        } else L.t("No se pudo leer el almacenamiento")
        textSize = 13.5f
        setTextColor(pal.muted)
        setPadding(0, dp(4), 0, dp(10))
    })
    card.addView(StorageBar(this, if (total > 0) used.toFloat() / total else 0f, pal.accent, pal.chip))
    card.contentDescription = L.t("Almacenamiento interno") +
        if (total > 0) L.t(", {0} usados de ", humanSize(used)) +
            L.t("{0}, {1} libres", humanSize(total), humanSize(free)) else ""
    card.setOnClickListener {
        stack.add(Screen(Kind.FOLDER, "Almacenamiento interno", rootPath)); render()
    }
    col.addView(card)

    // Idioma (v1.0.6): Español / English, guardado en
    // preferencias; al cambiar se repinta toda la app y la
    // próxima apertura ya sale en ese idioma.
    col.addView(sectionTitle(L.t("Idioma")))
    val langRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
    for ((code, label) in listOf("es" to "Español", "en" to "English")) {
        val selected = L.lang == code
        langRow.addView(TextView(this).apply {
            text = label
            textSize = 15f
            gravity = Gravity.CENTER
            minHeight = dp(48)
            if (selected) typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (selected) Color.WHITE else pal.text)
            background = rounded(
                if (selected) pal.accent else pal.chip, dp(999)
            )
            isClickable = true
            isFocusable = true
            contentDescription = label +
                if (selected) L.t(", seleccionado") else ""
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { if (code == "es") marginEnd = dp(10) }
            setOnClickListener {
                if (L.lang != code) {
                    L.set(this@homeBody, code)
                    render()
                }
            }
        })
    }
    col.addView(langRow)

    // Favoritos (v0.3.1) al inicio, antes de Categorías, solo
    // si hay alguno marcado.
    val favCount = synchronized(favoritesLock) { favorites.size }
    if (favCount > 0) {
        col.addView(sectionTitle(L.t("Favoritos")))
        col.addView(accessRow(
            PromoIcon.HEART_FILLED, L.t("Favoritos"),
            if (favCount == 1) L.t("1 archivo marcado")
            else L.t("{0} archivos marcados", favCount)
        ) {
            stack.add(Screen(Kind.FAVORITES, "Favoritos")); render()
        })
    }

    // Etiquetas de colores (v1.0.6): un punto por color con
    // su conteo; tocar un color abre su lista. Se muestra
    // siempre para que se descubra la función, aunque aún
    // no haya nada marcado.
    col.addView(sectionTitle(L.t("Etiquetas")))
    val tagCounts = synchronized(tagsLock) { TagRules.counts(tags) }
    val tagCard = cardLayout().apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = false
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
    TAG_COLORS.forEach { color ->
        val count = tagCounts[color.id] ?: 0
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            setPadding(dp(2), dp(6), dp(2), dp(6))
            isClickable = true
            isFocusable = true
            contentDescription = L.t("Etiqueta {0}, ", L.t(color.label.lowercase())) +
                L.t("{0} elemento(s)", count)
            setOnClickListener {
                if (count == 0) {
                    toast(
                        L.t("Nada con etiqueta {0} ", L.t(color.label.lowercase())) +
                            L.t("todavía. Marca un archivo desde su menú: ") +
                            L.t("«Etiqueta».")
                    )
                } else {
                    stack.add(
                        Screen(
                            Kind.TAGS,
                            "Etiqueta · ${color.label}",
                            color.id
                        )
                    )
                    render()
                }
            }
        }
        cell.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            background = android.graphics.drawable.GradientDrawable()
                .apply {
                    shape =
                        android.graphics.drawable.GradientDrawable.OVAL
                    setColor(color.argb)
                    setStroke(dp(2).coerceAtLeast(1), Color.WHITE)
                }
            alpha = if (count == 0) 0.45f else 1f
        })
        cell.addView(TextView(this).apply {
            text = count.toString()
            textSize = 12.5f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
        })
        tagCard.addView(cell)
    }
    col.addView(tagCard)

    col.addView(sectionTitle(L.t("Categorías")))
    if (scanning && scanCache == null && mediaCounts.isEmpty()) {
        col.addView(TextView(this).apply {
            text = L.t("Contando tus archivos…")
            textSize = 13f
            setTextColor(pal.muted)
            setPadding(0, 0, 0, dp(8))
        })
    }
    var i = 0
    while (i < categories.size) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (j in 0 until 3) {
            val cat = categories.getOrNull(i + j)
            if (cat == null) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            } else {
                val count = categoryCount(cat)
                val c = cardLayout().apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(14), dp(6), dp(14))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginEnd = if (j < 2) dp(10) else 0 }
                }
                c.addView(PromoIconView(this, cat.icon, pal.accent).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                        .apply { gravity = Gravity.CENTER_HORIZONTAL }
                })
                c.addView(TextView(this).apply {
                    text = L.t(cat.title); textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(pal.text); gravity = Gravity.CENTER
                })
                c.addView(TextView(this).apply {
                    text = count?.toString() ?: "…"
                    textSize = 12.5f; setTextColor(pal.muted); gravity = Gravity.CENTER
                })
                c.contentDescription = L.t(cat.title) +
                    (count?.let { L.t(", {0} archivos", it) } ?: "")
                c.setOnClickListener {
                    // Descargas también es categoría (v0.2.2):
                    // archivos directos en Download/, igual que
                    // su conteo. Las subcarpetas de Download se
                    // ven desde Almacenamiento interno.
                    // Entrar de nuevo a una categoría empieza
                    // en «Todo» (v0.2.7), sin pestañas viejas.
                    activeFolderTab = null
                    activeFolderTabCategory = cat.title
                    albumOpen = null
                    albumOpenCategory = null
                    albumOpenLabel = null
                    allItems = emptyList()
                    allItemsScreen = null
                    stack.add(Screen(Kind.CATEGORY, cat.title))
                    render()
                }
                row.addView(c)
            }
        }
        row.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
        col.addView(row)
        i += 3
    }

    col.addView(sectionTitle(L.t("Accesos")))
    // Biblioteca de música (v1.1.0): listas, artistas,
    // álbumes, favoritas, historial y estadísticas.
    col.addView(accessRow(
        PromoIcon.MUSIC, L.t("Música"),
        L.t("Listas, artistas, álbumes y más")
    ) {
        openScreenSafely(
            L.t("Biblioteca de música"),
            L.t("No se pudo abrir la biblioteca")
        ) { Intent(this, MusicLibraryActivity::class.java) }
    })
    col.addView(accessRow(PromoIcon.CLOCK, L.t("Recientes"), L.t("Lo último que se modificó")) {
        stack.add(Screen(Kind.RECENT, "Recientes")); render()
    })
    col.addView(accessRow(PromoIcon.EXPAND, L.t("Archivos grandes"), L.t("Los que más espacio ocupan")) {
        stack.add(Screen(Kind.LARGE, "Archivos grandes")); render()
    })
    col.addView(accessRow(
        PromoIcon.COPY, L.t("Duplicados"),
        L.t("Copias exactas y espacio recuperable")
    ) {
        stack.add(Screen(Kind.DUPLICATES, "Duplicados"))
        render()
        if (duplicateReport == null && !duplicateLoading)
            startDuplicateScan()
    })
    col.addView(accessRow(
        PromoIcon.MAP, L.t("Mapa de espacio"),
        L.t("Qué carpetas pesan más")
    ) {
        stack.add(Screen(Kind.SPACE_MAP, "Mapa de espacio", rootPath))
        render()
        startSpaceMap(rootPath)
    })
    col.addView(accessRow(PromoIcon.TRASH, L.t("Papelera"), L.t("Restaurar o vaciar lo borrado")) {
        stack.add(Screen(Kind.TRASH, "Papelera")); render()
    })
    col.addView(accessRow(PromoIcon.PHONE, L.t("Almacenamiento interno"), L.t("Todas tus carpetas")) {
        stack.add(Screen(Kind.FOLDER, "Almacenamiento interno", rootPath)); render()
    })
    col.addView(accessRow(
        PromoIcon.SETTINGS, L.t("Ajustes y respaldo"),
        L.t("Archivos ocultos, respaldo y diagnóstico")
    ) { showSettingsDialog() })
    col.addView(TextView(this).apply {
        text = L.t("Pluma Files {0}", appVersionName(this@homeBody)) +
            L.t(" · Sin anuncios, sin cuentas, sin internet")
        textSize = 12f
        setTextColor(pal.muted)
        gravity = Gravity.CENTER
        setPadding(0, dp(18), 0, 0)
    })
    scroll.addView(col)
    return scroll
}

private fun MainActivity.sectionTitle(text: String) = TextView(this).apply {
    this.text = L.t(text)
    textSize = 17f
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(pal.text)
    setPadding(0, dp(18), 0, dp(10))
}

private fun MainActivity.accessRow(icon: PromoIcon, title: String, subtitle: String, action: () -> Unit): View {
    val row = cardLayout().apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }
    row.addView(PromoIconView(this, icon, pal.accent).apply {
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            .apply { marginEnd = dp(14) }
    })
    val texts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    texts.addView(TextView(this).apply {
        text = L.t(title); textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD; setTextColor(pal.text)
    })
    texts.addView(TextView(this).apply {
        text = L.t(subtitle); textSize = 13f; setTextColor(pal.muted)
    })
    row.addView(texts)
    // Sin icono play/flecha al final (v1.1.4, Kevin:
    // sobra en los Accesos de Inicio).
    row.contentDescription = "${L.t(title)}, ${L.t(subtitle)}"
    row.minimumHeight = dp(56)
    row.setOnClickListener { action() }
    return row
}

internal fun MainActivity.cardLayout() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = rounded(pal.card, dp(16))
    setPadding(dp(16), dp(16), dp(16), dp(16))
    isClickable = true
}

internal class StorageBar(
    context: Context, private val fraction: Float,
    private val fill: Int, private val track: Int
) : View(context) {
    init {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
                (12 * context.resources.displayMetrics.density).toInt()
        )
    }
    override fun onDraw(canvas: android.graphics.Canvas) {
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val r = height / 2f
        paint.color = track
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        paint.color = fill
        val w = (width * fraction.coerceIn(0f, 1f)).coerceAtLeast(height.toFloat())
        canvas.drawRoundRect(0f, 0f, w, height.toFloat(), r, r, paint)
    }
}

// ---------- Ajustes, respaldo y diagnóstico (v0.3.18) ----------

/** Aviso único al reabrir tras un cierre no previsto
 *  (puntos 4+16): compartir el diagnóstico o borrarlo.
 *  «Ahora no» apaga el aviso y conserva el archivo. */
internal fun MainActivity.maybeShowDiagnosticNotice() {
    if (diagnosticNoticeOpen) return
    if (!PlumaDiagnostics.hasPending(this)) return
    diagnosticNoticeOpen = true
    AlertDialog.Builder(this)
        .setTitle(L.t("Pluma se cerró por un fallo"))
        .setMessage(
            L.t("Quedó guardado un diagnóstico con la zona y el ") +
                L.t("error, sin rutas ni datos personales. ") +
                L.t("Compártelo para corregirlo con datos.")
        )
        .setPositiveButton(L.t("Compartir diagnóstico")) { _, _ ->
            PlumaDiagnostics.clearPending(this)
            diagnosticNoticeOpen = false
            sharePlumaDiagnostic(this)
        }
        .setNeutralButton(L.t("Borrar diagnóstico")) { _, _ ->
            diagnosticNoticeOpen = false
            if (PlumaDiagnostics.delete(this))
                toast(L.t("Diagnóstico borrado"))
            else toast(L.t("No se pudo borrar el diagnóstico"))
        }
        .setNegativeButton(L.t("Ahora no")) { _, _ ->
            PlumaDiagnostics.clearPending(this)
            diagnosticNoticeOpen = false
        }
        .setOnCancelListener {
            PlumaDiagnostics.clearPending(this)
            diagnosticNoticeOpen = false
        }
        .show()
}

internal fun MainActivity.showSettingsDialog() {
    val hasDiag = plumaDiagnosticFile(this).isFile
    val options = mutableListOf<Pair<String, () -> Unit>>()
    options.add(
        (if (showHidden) L.t("Archivos ocultos: se muestran")
         else L.t("Archivos ocultos: no se muestran")) to {
            val now = !showHidden
            prefs.edit().putBoolean("show_hidden", now).apply()
            // Los conteos cambian con el ajuste: se cuentan
            // de nuevo en las dos fuentes.
            mediaCounts = emptyMap()
            refreshCounts(force = true)
            toast(
                if (now) L.t("Ahora se muestran los archivos ocultos")
                else L.t("Archivos ocultos fuera de las listas")
            )
            render()
        }
    )
    options.add(
        (L.t("Idioma") + ": " +
            if (L.isEnglish) "English" else "Español") to {
            showPlumaChoiceSheet(
                title = L.t("Idioma"),
                options = listOf(
                    "Español" to PromoIcon.LIST,
                    "English" to PromoIcon.LIST
                ),
                selectedIndex = if (L.isEnglish) 1 else 0
            ) { which ->
                L.set(this, if (which == 1) "en" else "es")
                render()
            }
        }
    )
    options.add(L.t("Exportar respaldo de favoritos y ajustes") to {
        exportBackup()
    })
    options.add(L.t("Importar respaldo") to { importBackup() })
    if (hasDiag) {
        options.add(L.t("Compartir diagnóstico") to {
            sharePlumaDiagnostic(this)
        })
        options.add(L.t("Borrar diagnóstico") to {
            if (PlumaDiagnostics.delete(this))
                toast(L.t("Diagnóstico borrado"))
            else toast(L.t("No se pudo borrar el diagnóstico"))
        })
    }
    showPlumaMenu(
        title = L.t("Ajustes y respaldo"),
        fallbackIcon = PromoIcon.SETTINGS,
        options = options
    )
}

private fun MainActivity.currentBackup(): PlumaBackup = PlumaBackup(
    favorites = synchronized(favoritesLock) { favorites.sorted() },
    theme = prefs.getInt("theme", 0),
    sort = sortMode,
    grid = gridMode,
    showHidden = showHidden,
    readerFont = prefs.getFloat("reader_font", 16f),
    albumsImages = prefs.getBoolean("albums_Imágenes", true),
    albumsVideos = prefs.getBoolean("albums_Videos", true),
    officePrintDocx = prefs.getBoolean("office_print_docx", true),
    officePrintXlsx = prefs.getBoolean("office_print_xlsx", true),
    officePrintPptx = prefs.getBoolean("office_print_pptx", true),
    eqSettings = EqSettingsStore.load(prefs),
    eqCustom = EqSettingsStore.loadCustom(prefs),
    crossfadeSeconds = CrossfadeStore.load(prefs),
    tags = synchronized(tagsLock) { tags.toMap() }
)

/** Exportar (punto 5): el selector del sistema deja elegir
 *  carpeta y nombre; Pluma solo escribe el JSON ahí. */
private fun MainActivity.exportBackup() {
    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/json"
        putExtra(Intent.EXTRA_TITLE, "pluma-respaldo.json")
    }
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_EXPORT_BACKUP)
    } catch (e: Throwable) {
        toast(L.t("No se pudo abrir el selector de carpeta"))
    }
}

private fun MainActivity.importBackup() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(
            Intent.EXTRA_MIME_TYPES,
            arrayOf(
                "application/json", "text/plain",
                "application/octet-stream"
            )
        )
    }
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_IMPORT_BACKUP)
    } catch (e: Throwable) {
        toast(L.t("No se pudo abrir el selector de archivos"))
    }
}

/** Respuesta del selector de documentos para exportar/
 *  importar el respaldo; la llama onActivityResult de
 *  MainActivity, que es quien recibe el aviso de Android. */
internal fun MainActivity.handleBackupActivityResult(
    requestCode: Int, resultCode: Int, data: Intent?
) {
    if (resultCode != Activity.RESULT_OK) return
    val uri = data?.data ?: return
    when (requestCode) {
        REQ_EXPORT_BACKUP -> bg.execute {
            val ok = try {
                val json = buildPlumaBackupJson(
                    currentBackup(), appVersionName(this)
                )
                contentResolver.openOutputStream(uri, "wt")
                    ?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    ?: throw IllegalStateException(L.t("sin salida"))
                true
            } catch (e: Throwable) {
                false
            }
            runOnUiThread {
                toast(
                    if (ok) L.t("Respaldo guardado")
                    else L.t("No se pudo guardar el respaldo")
                )
            }
        }
        REQ_IMPORT_BACKUP -> bg.execute {
            val backup = try {
                val text = contentResolver.openInputStream(uri)
                    ?.use { input ->
                        val bytes = input.readBytes()
                        if (bytes.size > 2_000_000) null
                        else String(bytes, Charsets.UTF_8)
                    }
                text?.let { parsePlumaBackupJson(it) }
            } catch (e: Throwable) {
                null
            }
            runOnUiThread {
                if (backup == null) {
                    toast(
                        L.t("Ese archivo no es un respaldo válido ") +
                            L.t("de Pluma Files; no se tocó nada")
                    )
                } else {
                    confirmApplyBackup(backup)
                }
            }
        }
    }
}

/** Restaurar solo tras confirmación: los favoritos
 *  actuales nunca se reemplazan sin que Kevin acepte. */
private fun MainActivity.confirmApplyBackup(backup: PlumaBackup) {
    val current = synchronized(favoritesLock) { favorites.size }
    val currentTags = synchronized(tagsLock) { tags.size }
    AlertDialog.Builder(this)
        .setTitle(L.t("Restaurar respaldo"))
        .setMessage(
            L.t("El respaldo trae {0} ", backup.favorites.size) +
                L.t("favorito(s), {0} etiqueta(s) ", backup.tags.size) +
                L.t("y tus ajustes (tema, orden, vista, archivos ") +
                L.t("ocultos).\n\n") +
                L.t("Tus {0} favorito(s) y {1} ", current, currentTags) +
                L.t("etiqueta(s) actuales se reemplazan por los ") +
                L.t("del respaldo.")
        )
        .setNegativeButton(L.t("Cancelar"), null)
        .setPositiveButton(L.t("Restaurar")) { _, _ ->
            val hiddenChanged = backup.showHidden != showHidden
            prefs.edit()
                .putInt("theme", backup.theme)
                .putInt("sort", backup.sort)
                .putBoolean("grid", backup.grid)
                .putBoolean("show_hidden", backup.showHidden)
                .putFloat("reader_font", backup.readerFont)
                .putBoolean("albums_Imágenes", backup.albumsImages)
                .putBoolean("albums_Videos", backup.albumsVideos)
                .putBoolean("office_print_docx", backup.officePrintDocx)
                .putBoolean("office_print_xlsx", backup.officePrintXlsx)
                .putBoolean("office_print_pptx", backup.officePrintPptx)
                .apply()
            // Ecualizador del respaldo (v0.3.26): se guarda y,
            // si la música ya sonó en este proceso, suena al
            // instante con el ajuste restaurado.
            CrossfadeStore.save(prefs, backup.crossfadeSeconds)
            MusicEngine.setCrossfadeSeconds(backup.crossfadeSeconds)
            EqSettingsStore.save(prefs, backup.eqSettings)
            backup.eqCustom?.let { EqSettingsStore.saveCustom(prefs, it) }
            if (MusicSession.started) {
                // apply(), no updateAll(): si el respaldo trae
                // el EQ apagado sonando, el DVC debe parar y
                // restaurar el volumen (v1.1.4); si lo trae
                // encendido, arrancar.
                runCatching { PlumaEq.apply(this, backup.eqSettings) }
            }
            synchronized(favoritesLock) {
                favorites.clear()
                favorites.addAll(backup.favorites)
                Favorites.save(this, favorites.toSet())
            }
            pruneFavoritesAsync()
            synchronized(tagsLock) {
                tags.clear()
                tags.putAll(TagRules.sanitize(backup.tags))
                Tags.save(this, tags.toMap())
            }
            pruneTagsAsync()
            if (hiddenChanged) {
                mediaCounts = emptyMap()
                refreshCounts(force = true)
            }
            toast(L.t("Respaldo restaurado"))
            render()
        }
        .show()
}

internal fun MainActivity.showSortDialog() {
    // Hoja promo v1.0.2: tarjetas con icono, elegida con
    // borde turquesa y check (maqueta aprobada por Kevin).
    showPlumaChoiceSheet(
        title = L.t("Ordenar por"),
        options = listOf(
            L.t("Nombre (A–Z)") to PromoIcon.SORT,
            L.t("Fecha (más reciente primero)") to PromoIcon.CLOCK,
            L.t("Tamaño (más grande primero)") to PromoIcon.LIST
        ),
        selectedIndex = sortMode
    ) { which ->
        prefs.edit().putInt("sort", which).apply()
        render()
    }
}

internal fun MainActivity.showThemeDialog() {
    showPlumaChoiceSheet(
        title = L.t("Tema"),
        options = listOf(
            L.t("Seguir al sistema") to PromoIcon.SUN,
            L.t("Claro") to PromoIcon.SUN,
            L.t("Oscuro") to PromoIcon.MOON
        ),
        selectedIndex = prefs.getInt("theme", 0)
    ) { which ->
        prefs.edit().putInt("theme", which).apply()
        render()
    }
}
