package com.plumafiles.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.Base64
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import uniffi.pluma_core.OfficeBlock
import uniffi.pluma_core.OfficeCell
import uniffi.pluma_core.OfficeDocument
import uniffi.pluma_core.OfficeImage
import uniffi.pluma_core.OfficeRun
import uniffi.pluma_core.OfficeSheet
import uniffi.pluma_core.readOfficeFile
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Lector Office interno (v0.3.15) con vista de impresión
 * (v0.3.16): Word, Excel y PowerPoint modernos
 * (.docx/.xlsx/.pptx) con parser propio en Rust (OOXML =
 * ZIP + XML), sin Apache POI ni librerías pesadas.
 *
 * Dos vistas, solo lectura siempre:
 * - Lectura: texto cómodo en tarjetas, letra ajustable.
 * - Impresión: página/hoja/diapositiva a su proporción real
 *   sobre fondo neutro, como hoja de papel, con zoom de
 *   pellizco (1×–4×), arrastre y doble toque. Es una
 *   aproximación fiel con el parser propio, no el motor de
 *   Microsoft Office: no promete pixel-perfect.
 *
 * Nunca modifica el archivo. Sin internet.
 */

class OfficeReaderActivity : Activity() {

    private lateinit var pal: PromoPalette
    private lateinit var path: String
    private lateinit var name: String
    private val ext: String
        get() = name.substringAfterLast('.', "").lowercase(Locale.US)
    private val item: Item
        get() = Item(path, name, false, File(path).length(), 0)

    private val bg = Executors.newSingleThreadExecutor()
    private lateinit var subtitle: TextView
    private lateinit var content: FrameLayout
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private lateinit var fontButtons: MutableList<View>

    private var doc: OfficeDocument? = null
    private var fontSp = 16f
    private var printMode = true
    private var sheetIndex = 0
    private var slideIndex = 0
    private var scrollView: ScrollView? = null
    private var zoomView: ZoomPanView? = null
    private val slideCards = mutableListOf<View>()

    // Búsqueda: textos visibles con su vista, para resaltar y saltar.
    private val searchable = mutableListOf<TextView>()
    private var matchViews: List<TextView> = emptyList()
    private var currentMatch = -1
    private var clearingSearch = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun finish() {
        if (::path.isInitialized) ReturnAnchor.set(path)
        super.finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.init(this)
        PlumaDiagnostics.noteZone(L.t("Lector Office"))
        try {
            onCreateInner()
        } catch (e: Throwable) {
            val safeName = if (::name.isInitialized) name else L.t("Documento Office")
            val safePath = if (::path.isInitialized) path else ""
            errorDialog(
                safeName,
                L.t("No se pudo abrir el lector Office. Prueba con otra app."),
                Item(safePath, safeName, false, 0, 0)
            )
        }
    }

    private fun onCreateInner() {
        pal = promoPalette(this)
        path = intent.getStringExtra("path") ?: run { finish(); return }
        name = intent.getStringExtra("name") ?: File(path).name
        val prefs = getSharedPreferences("pluma", MODE_PRIVATE)
        fontSp = prefs.getFloat("reader_font", 16f).coerceIn(12f, 24f)
        // Vista fija por tipo (v0.3.41, pedido de Kevin):
        // Word y Excel en impresión, PowerPoint en lectura,
        // sin botones de vista en ninguno.
        printMode = OfficePrintMath.officePrintMode(ext)
        fontButtons = mutableListOf()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = promoBackground(this@OfficeReaderActivity, pal)
        }
        subtitle = TextView(this).apply { text = L.t("Cargando…") }
        root.addView(header())
        root.addView(buildSearchBar())
        content = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(ProgressBar(this@OfficeReaderActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
                )
            })
        }
        root.addView(content)
        setContentView(root)
        // Tras montar la pantalla, nunca antes (v0.3.11).
        applySafeSystemBars(lightBars = false)
        load()
    }

    /** Encabezado azul marino igual al resto de la app, con
     *  iconos dibujados (v0.3.16, sin emoticones). */
    private fun header(): LinearLayout {
        val navy = Color.rgb(13, 27, 76)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(navy)
            setPadding(dp(6), dp(10), dp(6), dp(10))
        }
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val estimated = if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
        header.setPadding(
            header.paddingLeft, dp(10) + estimated,
            header.paddingRight, header.paddingBottom
        )
        header.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(WindowInsets.Type.statusBars()).top
            v.setPadding(v.paddingLeft, dp(10) + top, v.paddingRight, v.paddingBottom)
            insets
        }
        header.addView(iconHeaderButton(PromoIcon.BACK, L.t("Volver")) { finish() })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            addView(TextView(this@OfficeReaderActivity).apply {
                text = name
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            })
            addView(subtitle.apply {
                textSize = 13f
                setTextColor(Color.rgb(147, 197, 253))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        })
        header.addView(iconHeaderButton(PromoIcon.SEARCH, L.t("Buscar en el documento")) {
            toggleSearch()
        })
        // A−/A+ solo en Lectura: en Impresión manda el zoom.
        fontButtons.add(textHeaderButton("A−", L.t("Letra más pequeña")) { changeFont(-1f) })
        fontButtons.add(textHeaderButton("A+", L.t("Letra más grande")) { changeFont(1f) })
        fontButtons.forEach { header.addView(it) }
        header.addView(iconHeaderButton(PromoIcon.MORE, L.t("Más opciones")) { showMenu() })
        updateFontButtons()
        return header
    }

    private fun iconHeaderButton(
        icon: PromoIcon, description: String, action: () -> Unit
    ) = FrameLayout(this).apply {
        contentDescription = description
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        addView(PromoIconView(this@OfficeReaderActivity, icon, Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(dp(25), dp(25))
                .apply { gravity = Gravity.CENTER }
        })
        setOnClickListener { action() }
    }

    private fun textHeaderButton(
        label: String, description: String, action: () -> Unit
    ) = TextView(this).apply {
        text = label
        contentDescription = description
        isClickable = true
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        minWidth = dp(48); minHeight = dp(48)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        setOnClickListener { action() }
    }

    private fun updateFontButtons() {
        if (!::fontButtons.isInitialized) return
        fontButtons.forEach {
            it.visibility = if (printMode) View.GONE else View.VISIBLE
        }
    }

    private fun errorDialog(title: String, message: String, fileItem: Item) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(L.t(message))
            .setPositiveButton(L.t("Abrir con otra app")) { _, _ ->
                openFile(this, fileItem); finish()
            }
            .setNegativeButton(L.t("Cerrar")) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun load() {
        bg.execute {
            try {
                val loaded = readOfficeFile(path)
                runOnUiThread {
                    try {
                        doc = loaded
                        subtitle.text = when (loaded.kind) {
                            "xlsx" -> "${officeKindLabel(ext)} · " +
                                "${loaded.sheets.size} " +
                                if (loaded.sheets.size == 1) L.t("hoja") else L.t("hojas")
                            "pptx" -> "${officeKindLabel(ext)} · " +
                                "${loaded.slides.size} " +
                                if (loaded.slides.size == 1) L.t("diapositiva")
                                else L.t("diapositivas")
                            else -> officeKindLabel(ext)
                        }
                        render()
                    } catch (e: Throwable) {
                        errorDialog(
                            name,
                            L.t("No se pudo mostrar el documento. Prueba con otra app."),
                            item
                        )
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    val detail = (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                    errorDialog(
                        name,
                        detail ?: L.t("No se pudo leer el documento. Puede estar ") +
                            L.t("dañado o en una carpeta protegida."),
                        item
                    )
                }
            }
        }
    }

    // ---------- Contenido ----------

    private fun render() {
        val d = doc ?: return
        searchable.clear()
        matchViews = emptyList()
        currentMatch = -1
        slideCards.clear()
        scrollView = null
        zoomView = null
        content.removeAllViews()
        if (printMode) {
            renderPrint(d)
        } else {
            renderReading(d)
        }
        if (searchBar.visibility == View.VISIBLE && !clearingSearch) {
            runSearch(searchInput.text.toString())
        }
    }

    private fun renderReading(d: OfficeDocument) {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(28))
        }
        if (d.warning.isNotEmpty()) {
            column.addView(banner(d.warning))
        }
        when (d.kind) {
            "xlsx" -> renderWorkbook(column, d)
            "pptx" -> renderSlides(column, d)
            else -> renderBlocks(column, d.blocks, inCard = true)
        }
        if (column.childCount == 0 ||
            (d.blocks.isEmpty() && d.sheets.isEmpty() && d.slides.isEmpty())
        ) {
            column.addView(bodyText(L.t("Este documento no trae contenido legible.")))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(column)
        }
        scrollView = scroll
        content.addView(scroll)
    }

    private fun banner(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(pal.text)
        background = promoPanel(this@OfficeReaderActivity, pal, 14)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = promoPanel(this@OfficeReaderActivity, pal, 18)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }
    }

    private fun bodyText(text: String, size: Float = fontSp) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(pal.text)
        setLineSpacing(0f, 1.25f)
        setTextIsSelectable(true)
    }

    /** Bloques Word (o de diapositiva) dentro de una tarjeta. */
    private fun renderBlocks(
        column: LinearLayout,
        blocks: List<OfficeBlock>,
        inCard: Boolean
    ) {
        val host = if (inCard) card().also { column.addView(it) } else column
        for (block in blocks) {
            when (block.kind) {
                "heading" -> {
                    val level = RustSafe.int(block.level).coerceIn(1, 6)
                    val tv = bodyText("", fontSp + (7 - level) * 2.2f).apply {
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(if (level <= 2) pal.accent else pal.text)
                        setPadding(0, dp(if (level == 1) 6 else 14), 0, dp(6))
                    }
                    tv.text = runsSpannable(block.runs)
                    searchable.add(tv)
                    host.addView(tv)
                }
                "list" -> {
                    val level = RustSafe.int(block.level).coerceIn(0, 5)
                    val tv = bodyText("").apply {
                        setPadding(dp(10 + level * 18), dp(3), 0, dp(3))
                    }
                    val sb = SpannableStringBuilder("•  ")
                    sb.append(runsSpannable(block.runs))
                    tv.text = sb
                    searchable.add(tv)
                    host.addView(tv)
                }
                "table" -> host.addView(tableView(block))
                "image" -> block.image?.let { host.addView(imageView(it)) }
                "pagebreak" -> host.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
                    ).apply { topMargin = dp(10); bottomMargin = dp(10) }
                    setBackgroundColor(pal.panelStroke)
                })
                else -> {
                    val tv = bodyText("").apply {
                        setPadding(0, dp(4), 0, dp(4))
                    }
                    tv.text = runsSpannable(block.runs)
                    searchable.add(tv)
                    host.addView(tv)
                }
            }
        }
    }

    private fun runsSpannable(
        runs: List<OfficeRun>,
        sizePxFor: ((OfficeRun) -> Int)? = null,
        defaultColor: Int? = null
    ): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        for (run in runs) {
            val start = sb.length
            sb.append(run.text)
            val end = sb.length
            if (end <= start) continue
            if (run.bold) {
                sb.setSpan(
                    StyleSpan(Typeface.BOLD), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (run.italic) {
                sb.setSpan(
                    StyleSpan(Typeface.ITALIC), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (run.underline) {
                sb.setSpan(
                    UnderlineSpan(), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            val color = parseHexColor(run.color) ?: defaultColor
            if (color != null) {
                sb.setSpan(
                    ForegroundColorSpan(color), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (sizePxFor != null) {
                val px = sizePxFor(run)
                if (px > 0) {
                    sb.setSpan(
                        AbsoluteSizeSpan(px), start, end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
        }
        return sb
    }

    /** "#RRGGBB" del parser Rust a color Android. */
    private fun parseHexColor(hex: String): Int? {
        if (hex.length != 7 || !hex.startsWith("#")) return null
        return try {
            Color.parseColor(hex)
        } catch (e: Throwable) {
            null
        }
    }

    /** Tabla Word en lectura: filas con celdas, desplazamiento lateral. */
    private fun tableView(block: OfficeBlock): View {
        val rows = block.rows
        val colCount = rows.maxOfOrNull { it.cells.size } ?: 0
        val widths = IntArray(colCount) { col ->
            val longest = rows.maxOfOrNull {
                it.cells.getOrNull(col)?.text?.length ?: 0
            } ?: 0
            dp((longest * 8 + 28).coerceIn(84, 240))
        }
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        rows.forEachIndexed { rowIndex, row ->
            grid.addView(rowView(row.cells.map { it.text to it.bold }, widths, rowIndex == 0))
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            addView(grid)
        }
    }

    private fun rowView(
        cells: List<Pair<String, Boolean>>,
        widths: IntArray,
        header: Boolean,
        rowNumber: Int? = null
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        if (rowNumber != null) {
            row.addView(cellView(rowNumber.toString(), dp(44), header = true, center = true))
        }
        for (col in widths.indices) {
            val (text, bold) = cells.getOrNull(col) ?: ("" to false)
            row.addView(cellView(text, widths[col], header = header, bold = bold))
        }
        return row
    }

    private fun cellView(
        text: String,
        width: Int,
        header: Boolean = false,
        bold: Boolean = false,
        center: Boolean = false
    ): TextView {
        val tv = TextView(this).apply {
            this.text = text
            textSize = fontSp - 2f
            setTextColor(if (header) pal.onAccent else pal.text)
            if (bold || header) typeface = Typeface.DEFAULT_BOLD
            gravity = if (center) Gravity.CENTER else Gravity.START
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = promoPanel(
                this@OfficeReaderActivity, pal, 6,
                fill = if (header) pal.accent2 else pal.panel
            )
            layoutParams = LinearLayout.LayoutParams(
                width, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) }
            setTextIsSelectable(true)
        }
        if (text.isNotEmpty()) searchable.add(tv)
        return tv
    }

    private fun decodeImage(image: OfficeImage): Bitmap? = try {
        val bytes = Base64.decode(image.dataBase64, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    } catch (e: Throwable) {
        null
    }

    private fun imageView(image: OfficeImage): View {
        val bitmap = decodeImage(image)
        if (bitmap == null) {
            return bodyText(L.t("Imagen: {0}", image.name), fontSp - 2f).apply {
                setTextColor(pal.muted)
                setPadding(0, dp(6), 0, dp(6))
            }
        }
        val screenW = resources.displayMetrics.widthPixels - dp(64)
        val scale = min(1f, screenW.toFloat() / max(1, bitmap.width))
        return ImageView(this).apply {
            setImageBitmap(bitmap)
            contentDescription = L.t("Imagen del documento: {0}", image.name)
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(
                (bitmap.width * scale).toInt().coerceAtLeast(dp(80)),
                (bitmap.height * scale).toInt().coerceAtLeast(dp(60))
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8); bottomMargin = dp(8)
            }
        }
    }

    // ---------- Excel en lectura ----------

    private fun sheetTabs(d: OfficeDocument): View {
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        d.sheets.forEachIndexed { index, sheet ->
            tabs.addView(TextView(this).apply {
                text = sheet.name
                contentDescription = L.t("Hoja {0}", sheet.name) +
                    if (index == sheetIndex) L.t(", seleccionada") else ""
                isClickable = true
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (index == sheetIndex) pal.onAccent else pal.text)
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                background = promoPill(this@OfficeReaderActivity, pal, index == sheetIndex)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) }
                setOnClickListener {
                    if (sheetIndex != index) {
                        sheetIndex = index
                        render()
                    }
                }
            })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        }
    }

    private fun renderWorkbook(column: LinearLayout, d: OfficeDocument) {
        if (d.sheets.isEmpty()) return
        sheetIndex = sheetIndex.coerceIn(0, d.sheets.lastIndex)
        column.addView(sheetTabs(d))
        column.addView(sheetView(d.sheets[sheetIndex]))
    }

    private fun sheetView(sheet: OfficeSheet): View {
        val colCount = max(
            sheet.rows.maxOfOrNull { it.cells.size } ?: 0,
            sheet.colWidths.size
        ).coerceAtLeast(1)
        val widths = IntArray(colCount) { col ->
            val declared = sheet.colWidths.getOrNull(col) ?: 0.0
            if (declared > 0.5) {
                dp((declared * 8).toInt().coerceIn(56, 260))
            } else {
                val longest = sheet.rows.take(200).maxOfOrNull {
                    it.cells.getOrNull(col)?.text?.length ?: 0
                } ?: 0
                dp((longest * 8 + 28).coerceIn(72, 220))
            }
        }
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        // Encabezado de columnas A, B, C… (solo en Lectura).
        grid.addView(
            rowView(
                (0 until colCount).map { colLabel(it) to true },
                widths, header = true, rowNumber = 0
            ).apply {
                (getChildAt(0) as? TextView)?.text = ""
            }
        )
        val displayRows = min(sheet.rows.size, 1000)
        for (r in 0 until displayRows) {
            val row = sheet.rows[r]
            grid.addView(
                rowView(
                    row.cells.map { it.text to it.bold },
                    widths, header = r == 0, rowNumber = r + 1
                )
            )
        }
        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        host.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            addView(grid)
        })
        if (sheet.rows.size > displayRows || sheet.truncated) {
            host.addView(banner(
                L.t("Hoja muy grande: se muestran las primeras ") +
                    L.t("{0} filas. Ábrela con otra app para verla completa.", displayRows)
            ))
        }
        return host
    }

    private fun colLabel(col: Int): String {
        var n = col + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.insert(0, ('A' + rem))
            n = (n - 1) / 26
        }
        return sb.toString()
    }

    // ---------- PowerPoint en lectura ----------

    private fun slideNav(d: OfficeDocument): View {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        nav.addView(navButton(L.t("Anterior"), PromoIcon.BACK) { goSlide(slideIndex - 1) })
        nav.addView(TextView(this).apply {
            text = L.t("Diapositiva {0} de {1}", slideIndex + 1, d.slides.size)
            textSize = 14f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        nav.addView(navButton(L.t("Siguiente"), PromoIcon.NEXT) { goSlide(slideIndex + 1) })
        return nav
    }

    private fun renderSlides(column: LinearLayout, d: OfficeDocument) {
        slideIndex = slideIndex.coerceIn(0, max(0, d.slides.lastIndex))
        column.addView(slideNav(d))
        for (slide in d.slides) {
            val card = card()
            card.addView(TextView(this).apply {
                text = L.t("Diapositiva {0}", RustSafe.int(slide.number))
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(pal.accent)
                setPadding(0, 0, 0, dp(4))
            })
            if (slide.title.isNotEmpty()) {
                val title = bodyText(slide.title, fontSp + 7f).apply {
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, 0, 0, dp(8))
                }
                searchable.add(title)
                card.addView(title)
            }
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            renderBlocks(inner, slide.blocks, inCard = false)
            card.addView(inner)
            slideCards.add(card)
            column.addView(card)
        }
    }

    private fun navButton(label: String, icon: PromoIcon, action: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = label
            isClickable = true
            minimumHeight = dp(48)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = promoPill(this@OfficeReaderActivity, pal, false)
            if (icon == PromoIcon.BACK) {
                addView(PromoIconView(this@OfficeReaderActivity, icon, pal.text).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
                        .apply { marginEnd = dp(6) }
                })
            }
            addView(TextView(this@OfficeReaderActivity).apply {
                text = label
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(pal.text)
            })
            if (icon == PromoIcon.NEXT) {
                addView(PromoIconView(this@OfficeReaderActivity, icon, pal.text).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
                        .apply { marginStart = dp(6) }
                })
            }
            setOnClickListener { action() }
        }

    private fun goSlide(index: Int) {
        val d = doc ?: return
        slideIndex = index.coerceIn(0, max(0, d.slides.lastIndex))
        render()
        if (!printMode) {
            content.post {
                val card = slideCards.getOrNull(slideIndex) ?: return@post
                scrollView?.smoothScrollTo(0, max(0, card.top - dp(8)))
            }
        }
    }

    // ---------- Vista de impresión ----------

    private val paperColor = Color.WHITE
    private val inkColor = Color.rgb(26, 26, 26)

    private fun renderPrint(d: OfficeDocument) {
        val host = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (d.warning.isNotEmpty()) {
            host.addView(LinearLayout(this@OfficeReaderActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), 0)
                addView(banner(d.warning))
            })
        }
        // Pestañas/nav fuera del zoom: siempre tocables.
        when (d.kind) {
            "xlsx" -> if (d.sheets.isNotEmpty()) {
                sheetIndex = sheetIndex.coerceIn(0, d.sheets.lastIndex)
                host.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(10), dp(14), 0)
                    addView(sheetTabs(d))
                })
            }
            "pptx" -> if (d.slides.isNotEmpty()) {
                slideIndex = slideIndex.coerceIn(0, d.slides.lastIndex)
                host.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(10), dp(14), 0)
                    addView(slideNav(d))
                })
            }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(12), dp(12), dp(28))
        }
        when (d.kind) {
            "xlsx" -> d.sheets.getOrNull(sheetIndex)?.let {
                printSheet(column, it)
            }
            "pptx" -> d.slides.getOrNull(slideIndex)?.let {
                printSlide(column, d, it)
            }
            else -> printDocument(column, d)
        }
        if (column.childCount == 0) {
            column.addView(bodyText(L.t("Este documento no trae contenido legible.")))
        }
        val zoom = ZoomPanView(this).apply {
            contentDescription =
                L.t("Vista de impresión. Pellizca para acercar, ") +
                    L.t("arrastra para moverte y toca dos veces para ampliar")
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(column)
        }
        zoomView = zoom
        host.addView(zoom)
        content.addView(host)
    }

    /** Ancho útil de la hoja en pantalla (píxeles). */
    private fun pageWidthPx(): Int =
        resources.displayMetrics.widthPixels - dp(24)

    /** Alto disponible para la hoja completa (píxeles): el
     *  área de contenido ya medida, menos pestañas/nav y
     *  respiros. La hoja entera debe caber sin cortarse. */
    private fun pageHeightPx(extraTopDp: Int = 0): Int {
        val measured = if (::content.isInitialized) content.height else 0
        val base = if (measured > 0) {
            measured
        } else {
            resources.displayMetrics.heightPixels - dp(170)
        }
        return max(dp(200), base - dp(40 + extraTopDp))
    }

    private fun paperPage(
        widthPx: Int, heightPx: Int, fill: Int = paperColor
    ): FrameLayout = FrameLayout(this).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(3).toFloat()
            setColor(fill)
            setStroke(dp(1).coerceAtLeast(1), Color.rgb(190, 196, 208))
        }
        elevation = dp(4).toFloat()
        layoutParams = LinearLayout.LayoutParams(widthPx, heightPx)
            .apply {
                bottomMargin = dp(16)
                gravity = Gravity.CENTER_HORIZONTAL
            }
    }

    private fun pageNumberLabel(number: Int, scale: Float): TextView =
        TextView(this).apply {
            text = number.toString()
            setTextSize(TypedValue.COMPLEX_UNIT_PX, max(10f, 9f * scale))
            setTextColor(Color.rgb(120, 124, 134))
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply { bottomMargin = dp(8) }
        }

    private fun alignGravity(align: String): Int = when (align) {
        "center" -> Gravity.CENTER_HORIZONTAL
        "right" -> Gravity.END
        else -> Gravity.START
    }

    private fun applyTextAlign(tv: TextView, align: String) {
        tv.gravity = when (align) {
            "center" -> Gravity.CENTER_HORIZONTAL
            "right" -> Gravity.END
            else -> Gravity.START
        }
        tv.textAlignment = when (align) {
            "center" -> View.TEXT_ALIGNMENT_CENTER
            "right" -> View.TEXT_ALIGNMENT_TEXT_END
            else -> View.TEXT_ALIGNMENT_TEXT_START
        }
        if (align == "justify") {
            tv.justificationMode = Layout.JUSTIFICATION_MODE_INTER_WORD
        }
    }

    // ----- Word en impresión -----

    private fun printDocument(column: LinearLayout, d: OfficeDocument) {
        // Secciones con su geometría: un documento puede mezclar
        // hojas verticales y horizontales; cada hoja completa
        // cabe en el espacio disponible, centrada, sin corte.
        val sections = d.sections.ifEmpty {
            listOf(
                uniffi.pluma_core.OfficeSection(
                    0u, d.pageWidthPt, d.pageHeightPt,
                    d.marginTopPt, d.marginRightPt,
                    d.marginBottomPt, d.marginLeftPt
                )
            )
        }
        var pageNumber = 0
        sections.forEachIndexed { si, section ->
            val from = RustSafe.int(section.blockFrom)
                .coerceIn(0, d.blocks.size)
            val to = if (si + 1 < sections.size) {
                RustSafe.int(sections[si + 1].blockFrom)
                    .coerceIn(from, d.blocks.size)
            } else {
                d.blocks.size
            }
            val pageWPt = if (section.pageWidthPt > 0) {
                section.pageWidthPt
            } else {
                612.0
            }
            val pageHPt = if (section.pageHeightPt > 0) {
                section.pageHeightPt
            } else {
                792.0
            }
            val scale = OfficePrintMath.fitPageScale(
                pageWidthPx().toDouble(), pageHeightPx().toDouble(),
                pageWPt, pageHPt
            ).toFloat()
            val pageW = (pageWPt * scale).toInt()
            val pageH = (pageHPt * scale).toInt()
            val marginL = (section.marginLeftPt * scale).toInt()
            val marginR = (section.marginRightPt * scale).toInt()
            val marginT = (section.marginTopPt * scale).toInt()
            val marginB = (section.marginBottomPt * scale).toInt()
            val usableW = max(dp(80), pageW - marginL - marginR)
            val usableH = max(dp(80), pageH - marginT - marginB)

            val views = mutableListOf<View?>()
            val heights = mutableListOf<Float>()
            val breaks = mutableSetOf<Int>()
            for (i in from until to) {
                val block = d.blocks[i]
                if (block.kind == "pagebreak") {
                    breaks.add(views.size)
                    continue
                }
                val view = printBlock(block, usableW, scale)
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(
                        usableW, View.MeasureSpec.EXACTLY
                    ),
                    View.MeasureSpec.makeMeasureSpec(
                        0, View.MeasureSpec.UNSPECIFIED
                    )
                )
                views.add(view)
                heights.add(view.measuredHeight.toFloat())
            }
            if (views.isEmpty()) {
                if (si == 0 && sections.size == 1) {
                    column.addView(paperPage(pageW, pageH))
                }
                return@forEachIndexed
            }
            val pages = OfficePrintMath.paginate(
                heights, usableH.toFloat(), breaks
            )
            for (range in pages) {
                pageNumber++
                val contentH = range.sumOf { heights[it].toDouble() }.toInt()
                val thisPageH = max(pageH, contentH + marginT + marginB)
                val page = paperPage(pageW, thisPageH)
                val inner = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(marginL, marginT, marginR, marginB)
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                for (i in range) {
                    views[i]?.let { inner.addView(it) }
                }
                page.addView(inner)
                page.addView(pageNumberLabel(pageNumber, scale))
                column.addView(page)
            }
        }
    }

    private fun printBlock(block: OfficeBlock, usableW: Int, scale: Float): View {
        return when (block.kind) {
            "table" -> printTable(block, usableW, scale)
            "image" -> printImageBlock(block, usableW, scale)
            else -> printParagraph(block, usableW, scale)
        }
    }

    private fun printParagraph(
        block: OfficeBlock, usableW: Int, scale: Float
    ): TextView {
        val level = RustSafe.int(block.level).coerceIn(0, 6)
        val defaultPt = when (block.kind) {
            "heading" -> when (level) {
                1 -> 22.0; 2 -> 18.0; 3 -> 16.0; 4 -> 14.0; else -> 12.0
            }
            else -> 11.0
        }
        val tv = TextView(this).apply {
            setTextColor(inkColor)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, (defaultPt * scale).toFloat())
            if (block.kind == "heading") typeface = Typeface.DEFAULT_BOLD
            val spacing = if (block.lineSpacing > 0) {
                block.lineSpacing.toFloat()
            } else {
                1.15f
            }
            setLineSpacing(0f, spacing)
            layoutParams = LinearLayout.LayoutParams(
                usableW, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (block.spaceBeforePt * scale).toInt()
                bottomMargin = max(
                    (block.spaceAfterPt * scale).toInt(),
                    if (block.kind == "heading") dp(4) else dp(2)
                )
            }
        }
        val indentPx = (block.indentPt * scale).toInt()
        val levelIndent = if (block.kind == "list") {
            ((level + 1) * 18 * scale).toInt()
        } else {
            0
        }
        tv.setPadding(max(0, indentPx) + levelIndent, 0, 0, 0)
        applyTextAlign(tv, block.align)
        val sb = SpannableStringBuilder()
        if (block.kind == "list") sb.append("•  ")
        sb.append(runsSpannable(
            block.runs,
            sizePxFor = { run ->
                if (run.sizePt > 0) (run.sizePt * scale).toInt() else 0
            },
            defaultColor = inkColor
        ))
        val firstPx = (block.firstLineIndentPt * scale).toInt()
        if (firstPx > 0 && sb.isNotEmpty()) {
            sb.setSpan(
                LeadingMarginSpan.Standard(firstPx, 0),
                0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        tv.text = sb
        if (sb.isNotBlank()) searchable.add(tv)
        return tv
    }

    private fun printTable(
        block: OfficeBlock, usableW: Int, scale: Float
    ): View {
        val rows = block.rows
        val colCount = max(
            rows.maxOfOrNull { row ->
                row.cells.sumOf { max(1, RustSafe.int(it.colSpan)) }
            } ?: 0,
            block.colWidthsPt.size
        ).coerceAtLeast(1)
        val declared = (0 until colCount).map {
            block.colWidthsPt.getOrNull(it) ?: 0.0
        }
        val totalDeclared = declared.sum()
        val widths = IntArray(colCount) { col ->
            if (totalDeclared > 0 && declared[col] > 0) {
                max(dp(24), (usableW * declared[col] / totalDeclared).toInt())
            } else {
                usableW / colCount
            }
        }
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                usableW, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6); bottomMargin = dp(6) }
        }
        for (row in rows) {
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            var col = 0
            for (cell in row.cells) {
                if (col >= colCount) break
                val span = max(1, RustSafe.int(cell.colSpan))
                    .coerceAtMost(colCount - col)
                val width = (col until col + span).sumOf { widths[it] }
                rowView.addView(printCell(cell, width, scale, header = false))
                col += span
            }
            while (col < colCount) {
                rowView.addView(printCell(null, widths[col], scale, header = false))
                col++
            }
            grid.addView(rowView)
        }
        return grid
    }

    /** Celda impresa (tabla Word o hoja Excel): papel, relleno,
     *  bordes y alineación del archivo. */
    private fun printCell(
        cell: OfficeCell?, widthPx: Int, scale: Float,
        header: Boolean, heightPx: Int? = null,
        gridlines: Boolean = false
    ): TextView {
        val sizePt = if (cell != null && cell.sizePt > 0) cell.sizePt else 11.0
        val tv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, (sizePt * scale).toFloat())
            setTextColor(parseHexColor(cell?.color ?: "") ?: inkColor)
            if (cell?.bold == true || header) typeface = Typeface.DEFAULT_BOLD
            setPadding(
                max(2, (4 * scale).toInt()), max(1, (2 * scale).toInt()),
                max(2, (4 * scale).toInt()), max(1, (2 * scale).toInt())
            )
            layoutParams = if (heightPx != null) {
                FrameLayout.LayoutParams(widthPx, heightPx)
            } else {
                LinearLayout.LayoutParams(
                    widthPx, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        }
        val fill = parseHexColor(cell?.fill ?: "")
        val borders = cell?.borders ?: ""
        tv.background = GradientDrawable().apply {
            setColor(fill ?: paperColor)
            if (borders.isNotEmpty() || gridlines) {
                setStroke(
                    dp(1).coerceAtLeast(1),
                    if (borders.isNotEmpty()) Color.rgb(120, 124, 134)
                    else Color.rgb(210, 214, 224)
                )
            }
        }
        if (cell != null) {
            val align = cell.align.ifEmpty { autoAlign(cell.text) }
            applyTextAlign(tv, align)
            tv.gravity = tv.gravity or Gravity.CENTER_VERTICAL
            if (!cell.wrap && heightPx != null) {
                tv.maxLines = 1
                tv.ellipsize = android.text.TextUtils.TruncateAt.END
            }
            tv.text = if (cell.runs.isNotEmpty()) {
                runsSpannable(
                    cell.runs,
                    sizePxFor = { run ->
                        if (run.sizePt > 0) (run.sizePt * scale).toInt() else 0
                    },
                    defaultColor = parseHexColor(cell.color) ?: inkColor
                )
            } else {
                cell.text
            }
            if (cell.text.isNotBlank()) searchable.add(tv)
        }
        return tv
    }

    /** Alineación automática como Excel: números a la derecha. */
    private fun autoAlign(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return "left"
        if (t.equals("TRUE", true) || t.equals("FALSE", true) ||
            t.equals("VERDADERO", true) || t.equals("FALSO", true)
        ) {
            return "center"
        }
        val numeric = t.replace("$", "").replace("%", "")
            .replace(",", "").replace("(", "").replace(")", "")
            .trim().toDoubleOrNull() != null
        return if (numeric) "right" else "left"
    }

    private fun printImageBlock(
        block: OfficeBlock, usableW: Int, scale: Float
    ): View {
        val image = block.image
        val bitmap = image?.let { decodeImage(it) }
        if (image == null || bitmap == null) {
            return TextView(this).apply {
                text = L.t("Imagen: {0}", image?.name ?: "")
                setTextColor(Color.rgb(120, 124, 134))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 10f * scale)
                layoutParams = LinearLayout.LayoutParams(
                    usableW, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        }
        val declaredW = if (block.imageWidthPt > 0) {
            (block.imageWidthPt * scale).toInt()
        } else {
            bitmap.width
        }
        val width = min(usableW, max(dp(40), declaredW))
        val height = if (block.imageHeightPt > 0 && block.imageWidthPt > 0) {
            (width * block.imageHeightPt / block.imageWidthPt).toInt()
        } else {
            (width.toFloat() * bitmap.height / max(1, bitmap.width)).toInt()
        }
        return ImageView(this).apply {
            setImageBitmap(bitmap)
            contentDescription = L.t("Imagen del documento: {0}", image.name)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                width, max(dp(30), height)
            ).apply {
                gravity = alignGravity(block.align)
                topMargin = dp(6); bottomMargin = dp(6)
            }
        }
    }

    // ----- Excel en impresión -----

    private fun printSheet(column: LinearLayout, sheet: OfficeSheet) {
        val pageWPt = if (sheet.pageWidthPt > 0) sheet.pageWidthPt else 792.0
        val pageHPt = if (sheet.pageHeightPt > 0) sheet.pageHeightPt else 612.0
        val baseScale = OfficePrintMath.fitPageScale(
            pageWidthPx().toDouble(), pageHeightPx(70).toDouble(),
            pageWPt, pageHPt
        ).toFloat()
        val pageW = (pageWPt * baseScale).toInt()
        val pageH = (pageHPt * baseScale).toInt()
        val marginPx = (sheet.marginPt * baseScale).toInt()
        val usableW = max(dp(80), pageW - marginPx * 2)
        val usableH = max(dp(80), pageH - marginPx * 2)

        val rowFrom = if (sheet.printRowFrom >= 0) sheet.printRowFrom else 0
        val rowTo = if (sheet.printRowTo >= rowFrom) {
            min(sheet.printRowTo, sheet.rows.lastIndex)
        } else {
            sheet.rows.lastIndex
        }
        val totalCols = max(
            sheet.rows.maxOfOrNull { it.cells.size } ?: 0,
            sheet.colWidths.size
        ).coerceAtLeast(1)
        val colFrom = if (sheet.printColFrom >= 0) sheet.printColFrom else 0
        val colTo = if (sheet.printColTo >= colFrom) {
            min(sheet.printColTo, totalCols - 1)
        } else {
            totalCols - 1
        }
        if (rowTo < rowFrom || colTo < colFrom) {
            column.addView(paperPage(pageW, pageH))
            return
        }
        // Anchos del archivo; si la hoja es más ancha que la
        // página, se encoge uniforme (sin deformar).
        val colWidthsPt = (colFrom..colTo).map { col ->
            val declared = sheet.colWidths.getOrNull(col)
            if (declared != null && declared == 0.0) {
                0.0 // columna oculta
            } else {
                OfficePrintMath.excelColWidthPt(declared ?: 0.0)
            }
        }
        val fit = OfficePrintMath.fitWidthFactor(
            colWidthsPt.sum(), (pageWPt - sheet.marginPt * 2)
        ).toFloat()
        val scale = baseScale * fit
        val colWidthsPx = colWidthsPt.map { (it * scale).toInt() }
        val xOffsets = IntArray(colWidthsPx.size + 1)
        for (i in colWidthsPx.indices) {
            xOffsets[i + 1] = xOffsets[i] + colWidthsPx[i]
        }

        val displayRows = min(rowTo - rowFrom + 1, 1000)
        val rowHeightsPx = (0 until displayRows).map { i ->
            val declared = sheet.rowHeightsPt.getOrNull(rowFrom + i) ?: 0.0
            when {
                declared < 0 -> 0 // fila oculta
                declared > 0 -> max(dp(8), (declared * scale).toInt())
                else -> max(dp(8), (15.0 * scale).toInt())
            }
        }
        val pages = OfficePrintMath.paginate(
            rowHeightsPx.map { it.toFloat() }, usableH.toFloat()
        )
        val mergeByOrigin = sheet.merges.associateBy {
            RustSafe.int(it.row) to RustSafe.int(it.col)
        }
        val covered = mutableSetOf<Pair<Int, Int>>()
        for (merge in sheet.merges) {
            val r0 = RustSafe.int(merge.row)
            val c0 = RustSafe.int(merge.col)
            for (r in r0 until r0 + max(1, RustSafe.int(merge.rowSpan))) {
                for (c in c0 until c0 + max(1, RustSafe.int(merge.colSpan))) {
                    if (r != r0 || c != c0) covered.add(r to c)
                }
            }
        }
        pages.forEachIndexed { pageIndex, range ->
            val page = paperPage(pageW, pageH)
            val grid = FrameLayout(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            var y = marginPx
            for (i in range) {
                val r = rowFrom + i
                val rowH = rowHeightsPx[i]
                if (rowH > 0) {
                    for (c in colFrom..colTo) {
                        if ((r to c) in covered) continue
                        val cell = sheet.rows.getOrNull(r)?.cells?.getOrNull(c)
                        val merge = mergeByOrigin[r to c]
                        val colSpan = if (merge != null) {
                            max(1, RustSafe.int(merge.colSpan))
                        } else {
                            max(1, RustSafe.int(cell?.colSpan ?: 1u))
                        }.coerceAtMost(colTo - c + 1)
                        val rowSpan = if (merge != null) {
                            max(1, RustSafe.int(merge.rowSpan))
                        } else {
                            1
                        }
                        val width = (c - colFrom until c - colFrom + colSpan)
                            .sumOf { colWidthsPx.getOrElse(it) { 0 } }
                        if (width <= 0) continue
                        val height = (i until min(i + rowSpan, displayRows))
                            .sumOf { rowHeightsPx[it] }
                        val view = printCell(
                            cell, width, scale,
                            header = false, heightPx = max(rowH, height),
                            gridlines = sheet.showGridlines
                        )
                        (view.layoutParams as FrameLayout.LayoutParams).apply {
                            leftMargin = marginPx + xOffsets[c - colFrom]
                            topMargin = y
                        }
                        grid.addView(view)
                    }
                }
                y += rowH
            }
            page.addView(grid)
            page.addView(pageNumberLabel(pageIndex + 1, baseScale))
            column.addView(page)
        }
        if (rowTo - rowFrom + 1 > displayRows || sheet.truncated) {
            column.addView(banner(
                L.t("Hoja muy grande: se imprimen las primeras ") +
                    L.t("{0} filas. Ábrela con otra app para verla completa.", displayRows)
            ))
        }
    }

    // ----- PowerPoint en impresión -----

    private fun printSlide(
        column: LinearLayout,
        d: OfficeDocument,
        slide: uniffi.pluma_core.OfficeSlide
    ) {
        val slideWPt = if (d.slideWidthPt > 0) d.slideWidthPt else 960.0
        val slideHPt = if (d.slideHeightPt > 0) d.slideHeightPt else 540.0
        val scale = OfficePrintMath.fitPageScale(
            pageWidthPx().toDouble(), pageHeightPx(70).toDouble(),
            slideWPt, slideHPt
        ).toFloat()
        val pageW = (slideWPt * scale).toInt()
        val pageH = (slideHPt * scale).toInt()
        val bg = parseHexColor(slide.background) ?: paperColor
        val page = paperPage(pageW, pageH, fill = bg)
        if (slide.shapes.isEmpty()) {
            // Respaldo: título y bloques como texto sobre la hoja.
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(24), dp(24), dp(24))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            if (slide.title.isNotEmpty()) {
                val title = TextView(this).apply {
                    text = slide.title
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(inkColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, 32f * scale)
                }
                searchable.add(title)
                inner.addView(title)
            }
            for (block in slide.blocks) {
                inner.addView(printBlock(block, pageW - dp(48), scale))
            }
            page.addView(inner)
            column.addView(page)
            return
        }
        for (shape in slide.shapes) {
            val x = (shape.xPt * scale).toInt()
            val y = (shape.yPt * scale).toInt()
            val w = max(dp(8), (shape.widthPt * scale).toInt())
            val h = max(dp(8), (shape.heightPt * scale).toInt())
            if (shape.kind == "image") {
                val bitmap = shape.image?.let { decodeImage(it) }
                if (bitmap != null) {
                    page.addView(ImageView(this).apply {
                        setImageBitmap(bitmap)
                        contentDescription =
                            L.t("Imagen de la diapositiva: {0}", shape.image?.name ?: "")
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = FrameLayout.LayoutParams(w, h).apply {
                            leftMargin = x; topMargin = y
                        }
                    })
                }
                continue
            }
            val fill = parseHexColor(shape.fill)
            // Texto legible sobre fondo/relleno oscuro.
            val behind = fill ?: bg
            val lum = (0.299 * Color.red(behind) +
                0.587 * Color.green(behind) +
                0.114 * Color.blue(behind)) / 255.0
            val defaultInk = if (lum < 0.45) Color.WHITE else inkColor
            val tv = TextView(this).apply {
                setTextColor(defaultInk)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f * scale)
                if (shape.isTitle) typeface = Typeface.DEFAULT_BOLD
                if (fill != null) setBackgroundColor(fill)
                setPadding(
                    max(2, (6 * scale).toInt()), max(1, (3 * scale).toInt()),
                    max(2, (6 * scale).toInt()), max(1, (3 * scale).toInt())
                )
                layoutParams = FrameLayout.LayoutParams(w, h).apply {
                    leftMargin = x; topMargin = y
                }
            }
            applyTextAlign(tv, shape.align)
            tv.text = runsSpannable(
                shape.runs,
                sizePxFor = { run ->
                    if (run.sizePt > 0) (run.sizePt * scale).toInt() else 0
                },
                defaultColor = defaultInk
            )
            if (tv.text.isNotBlank()) searchable.add(tv)
            page.addView(tv)
        }
        column.addView(page)
    }

    // ---------- Búsqueda, letra y menú ----------

    private fun buildSearchBar(): LinearLayout {
        searchInput = EditText(this).apply {
            hint = L.t("Buscar en el documento…")
            textSize = 15f
            setTextColor(pal.text)
            setHintTextColor(pal.muted)
            background = promoPanel(this@OfficeReaderActivity, pal, 14)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    runSearch(s?.toString().orEmpty())
                }
            })
        }
        searchCount = TextView(this).apply {
            textSize = 13f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            minWidth = dp(56)
        }
        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(4))
            visibility = View.GONE
            addView(searchInput)
            addView(searchCount)
            addView(searchButton(PromoIcon.UP, L.t("Coincidencia anterior")) { stepMatch(-1) })
            addView(searchButton(PromoIcon.DOWN, L.t("Coincidencia siguiente")) { stepMatch(1) })
            addView(searchButton(PromoIcon.CLOSE, L.t("Cerrar búsqueda")) { toggleSearch() })
        }
        return searchBar
    }

    private fun searchButton(
        icon: PromoIcon, description: String, action: () -> Unit
    ) = FrameLayout(this).apply {
        contentDescription = description
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        addView(PromoIconView(this@OfficeReaderActivity, icon, pal.text).apply {
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24))
                .apply { gravity = Gravity.CENTER }
        })
        setOnClickListener { action() }
    }

    private fun toggleSearch() {
        val show = searchBar.visibility != View.VISIBLE
        searchBar.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            searchInput.requestFocus()
        } else {
            runSearch("")
        }
    }

    private fun runSearch(query: String) {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) {
            matchViews = emptyList()
            currentMatch = -1
            searchCount.text = ""
            if (doc != null) {
                // Quitar resaltados repintando la misma vista,
                // sin reentrar a la búsqueda.
                clearingSearch = true
                try {
                    render()
                } finally {
                    clearingSearch = false
                }
            }
            return
        }
        val found = mutableListOf<TextView>()
        for (tv in searchable) {
            val plain = tv.text?.toString().orEmpty()
            val lower = plain.lowercase(Locale.US)
            var from = 0
            var hit = false
            val sb = SpannableStringBuilder(tv.text)
            sb.getSpans(0, sb.length, BackgroundColorSpan::class.java)
                .forEach { sb.removeSpan(it) }
            while (true) {
                val at = lower.indexOf(q, from)
                if (at < 0) break
                hit = true
                sb.setSpan(
                    BackgroundColorSpan(Color.rgb(250, 204, 21)),
                    at, at + q.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                from = at + q.length
            }
            if (hit) {
                tv.text = sb
                found.add(tv)
            }
        }
        matchViews = found
        currentMatch = if (found.isEmpty()) -1 else 0
        searchCount.text = if (found.isEmpty()) "0" else "1/${found.size}"
        if (found.isNotEmpty()) scrollToMatch()
    }

    private fun stepMatch(delta: Int) {
        if (matchViews.isEmpty()) return
        currentMatch = (currentMatch + delta + matchViews.size) % matchViews.size
        searchCount.text = "${currentMatch + 1}/${matchViews.size}"
        scrollToMatch()
    }

    private fun scrollToMatch() {
        val target = matchViews.getOrNull(currentMatch) ?: return
        content.post {
            val zoom = zoomView
            if (zoom != null) {
                zoom.panToView(target)
                return@post
            }
            val scroll = scrollView ?: return@post
            var y = 0
            var view: View? = target
            while (view != null && view != scroll) {
                y += view.top
                view = view.parent as? View
            }
            scroll.smoothScrollTo(0, max(0, y - dp(90)))
        }
    }

    private fun changeFont(delta: Float) {
        if (printMode) return
        fontSp = (fontSp + delta).coerceIn(12f, 24f)
        getSharedPreferences("pluma", MODE_PRIVATE)
            .edit().putFloat("reader_font", fontSp).apply()
        render()
    }

    private fun showMenu() {
        val options = listOf(
            L.t("Compartir") to { shareFiles(this, listOf(item)) },
            L.t("Abrir con otra app") to { openFile(this, item) }
        )
        showPlumaMenu(
            title = name,
            fallbackIcon = PromoIcon.DOC,
            options = options
        )
    }

    override fun onDestroy() {
        bg.shutdownNow()
        super.onDestroy()
    }
}

/**
 * Contenedor de zoom para la vista de impresión: pellizco
 * 1×–4× anclado a los dedos, arrastre para recorrer páginas
 * y doble toque 1×↔2.5×. El hijo se transforma con pivote
 * en (0,0); la traslación se limita para no dejar huecos.
 * Solo lectura: los gestos son del contenedor.
 */
class ZoomPanView(context: Context) : FrameLayout(context) {

    private var scale = 1f
    private var transX = 0f
    private var transY = 0f
    private var scaling = false

    private val child: View?
        get() = if (childCount > 0) getChildAt(0) else null

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                scaling = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val old = scale
                val new = OfficePrintMath.clampScale(old * detector.scaleFactor)
                if (new != old) {
                    transX = OfficePrintMath.zoomTranslation(
                        old, new, detector.focusX, transX
                    )
                    transY = OfficePrintMath.zoomTranslation(
                        old, new, detector.focusY, transY
                    )
                    scale = new
                    applyTransform()
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                scaling = false
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent,
                distanceX: Float, distanceY: Float
            ): Boolean {
                if (scaling) return true
                transX -= distanceX
                transY -= distanceY
                applyTransform()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = OfficePrintMath.doubleTapTarget(scale)
                transX = OfficePrintMath.zoomTranslation(
                    scale, target, e.x, transX
                )
                transY = OfficePrintMath.zoomTranslation(
                    scale, target, e.y, transY
                )
                scale = target
                applyTransform()
                return true
            }
        }
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val c = child ?: return
        c.measure(
            MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
    }

    override fun onLayout(
        changed: Boolean, left: Int, top: Int, right: Int, bottom: Int
    ) {
        val c = child ?: return
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        c.pivotX = 0f
        c.pivotY = 0f
        applyTransform()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    private fun applyTransform() {
        val c = child ?: return
        transX = OfficePrintMath.clampTranslation(
            transX, width.toFloat(), c.measuredWidth * scale
        )
        transY = OfficePrintMath.clampTranslation(
            transY, height.toFloat(), c.measuredHeight * scale
        )
        c.scaleX = scale
        c.scaleY = scale
        c.translationX = transX
        c.translationY = transY
    }

    /** Lleva una vista del contenido al centro (búsqueda). */
    fun panToView(target: View) {
        val c = child ?: return
        var x = target.width / 2f
        var y = target.height / 2f
        var view: View? = target
        while (view != null && view != c) {
            x += view.left
            y += view.top
            view = view.parent as? View
        }
        if (scale < 1.5f) scale = 1.5f
        transX = width / 2f - x * scale
        transY = height / 2f - y * scale
        applyTransform()
    }
}
