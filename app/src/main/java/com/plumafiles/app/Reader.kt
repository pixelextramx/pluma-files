package com.plumafiles.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Scroller
import android.widget.TextView
import android.widget.Toast
import uniffi.pluma_core.TextDocument
import uniffi.pluma_core.TextMatch
import uniffi.pluma_core.readTextFile
import uniffi.pluma_core.searchText
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lector interno (v0.2.4): texto/código con motor Rust
 * (codificación, límites, conteos y búsqueda) y PDF con el motor
 * de Android (PdfRenderer). Solo lectura: nunca modifica el
 * archivo. Sin internet ni permisos nuevos.
 */

// ---------- Tema compartido con MainActivity ----------

internal data class ReaderPalette(
    val bg: Int, val card: Int, val text: Int, val muted: Int,
    val accent: Int, val chip: Int, val dark: Boolean
)

internal fun readerPalette(activity: Activity, prefs: SharedPreferences): ReaderPalette {
    val mode = prefs.getInt("theme", 0) // 0 sistema, 1 claro, 2 oscuro
    val systemDark = (activity.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val dark = mode == 2 || (mode == 0 && systemDark)
    return if (dark) ReaderPalette(
        bg = Color.rgb(18, 20, 28), card = Color.rgb(30, 34, 48),
        text = Color.rgb(242, 244, 250), muted = Color.rgb(160, 168, 188),
        accent = Color.rgb(45, 212, 191), chip = Color.rgb(38, 44, 62),
        dark = true
    ) else ReaderPalette(
        bg = Color.rgb(246, 247, 251), card = Color.WHITE,
        text = Color.rgb(26, 29, 41), muted = Color.rgb(107, 114, 134),
        accent = Color.rgb(13, 148, 136), chip = Color.rgb(232, 236, 245),
        dark = false
    )
}

private val NAVY = Color.rgb(13, 27, 76)

internal fun Activity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** Encabezado azul marino igual al resto de la app, sin encimarse
 *  con la barra de estado. */
/** Botón del encabezado del lector: icono dibujado o texto
 *  claro (A−/A+), sin emoticones (v0.3.16). */
class ReaderButton(
    val icon: PromoIcon?, val label: String?,
    val description: String, val action: () -> Unit
)

internal fun Activity.readerHeader(
    title: String,
    subtitle: TextView,
    buttons: List<ReaderButton>
): LinearLayout {
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(NAVY)
        setPadding(dp(6), dp(10), dp(6), dp(10))
    }
    val id = resources.getIdentifier("status_bar_height", "dimen", "android")
    val estimated = if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    header.setPadding(header.paddingLeft, dp(10) + estimated,
        header.paddingRight, header.paddingBottom)
    header.setOnApplyWindowInsetsListener { v, insets ->
        val top = insets.getInsets(WindowInsets.Type.statusBars()).top
        v.setPadding(v.paddingLeft, dp(10) + top, v.paddingRight, v.paddingBottom)
        insets
    }
    header.addView(FrameLayout(this).apply {
        contentDescription = L.t("Volver")
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        addView(PromoIconView(this@readerHeader, PromoIcon.BACK, Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26))
                .apply { gravity = Gravity.CENTER }
        })
        setOnClickListener { finish() }
    })
    header.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        addView(TextView(this@readerHeader).apply {
            text = title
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
    for (button in buttons) {
        if (button.icon != null) {
            header.addView(FrameLayout(this).apply {
                contentDescription = button.description
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                addView(PromoIconView(
                    this@readerHeader, button.icon, Color.WHITE
                ).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(25), dp(25))
                        .apply { gravity = Gravity.CENTER }
                })
                setOnClickListener { button.action() }
            })
        } else {
            header.addView(TextView(this).apply {
                text = button.label
                contentDescription = button.description
                isClickable = true
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                minWidth = dp(48); minHeight = dp(48)
                setPadding(dp(4), dp(4), dp(4), dp(4))
                setOnClickListener { button.action() }
            })
        }
    }
    return header
}

internal fun Activity.readerError(name: String, message: String, item: Item) {
    AlertDialog.Builder(this)
        .setTitle(name)
        .setMessage(L.t(message))
        .setPositiveButton(L.t("Abrir con otra app")) { _, _ -> openFile(this, item); finish() }
        .setNegativeButton(L.t("Cerrar")) { _, _ -> finish() }
        .setOnCancelListener { finish() }
        .show()
}

// ---------- Lector de texto/código ----------

class TextReaderActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var pal: ReaderPalette
    private lateinit var path: String
    private lateinit var name: String
    private val ext: String
        get() = name.substringAfterLast('.', "").lowercase(Locale.US)
    private val item: Item
        get() = Item(path, name, false, File(path).length(), 0)

    private val bg = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var subtitle: TextView
    private lateinit var content: FrameLayout
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private lateinit var banner: TextView

    private var doc: TextDocument? = null
    private var markdownView = false
    private var wrapLines = false
    private var fontSp = 14f

    private var codeText: TextView? = null
    private var numbersText: TextView? = null
    private var vScroll: ScrollView? = null

    private var matches: List<TextMatch> = emptyList()
    private var currentMatch = -1
    private var offsetMap: IntArray? = null
    private var searchSeq = 0

        override fun finish() {
        // Al volver, la lista queda en este archivo (v0.3.2).
        if (::path.isInitialized) ReturnAnchor.set(path)
        super.finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.init(this)
        PlumaDiagnostics.noteZone(L.t("Lector de texto"))
        try {
            onCreateInner()
        } catch (e: Throwable) {
            // v0.2.6: aviso en español en vez de cerrar la app.
            val safeName = if (::name.isInitialized) name else L.t("Archivo de texto")
            val safePath = if (::path.isInitialized) path else ""
            readerError(
                safeName,
                L.t("No se pudo abrir el lector de texto. Prueba con otra app."),
                Item(safePath, safeName, false, 0, 0)
            )
        }
    }

    private fun onCreateInner() {
        prefs = getSharedPreferences("pluma", Context.MODE_PRIVATE)
        pal = readerPalette(this, prefs)
        path = intent.getStringExtra("path") ?: run { finish(); return }
        name = intent.getStringExtra("name") ?: File(path).name
        fontSp = prefs.getFloat("reader_font", 14f).coerceIn(11f, 24f)
        markdownView = ext in setOf("md", "markdown")
        wrapLines = ext in setOf("txt", "log", "md", "markdown")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }
        subtitle = TextView(this).apply { text = L.t("Cargando…") }
        root.addView(readerHeader(name, subtitle, listOf(
            ReaderButton(PromoIcon.SEARCH, null, L.t("Buscar en el documento")) { toggleSearch() },
            ReaderButton(null, "A−", L.t("Letra más pequeña")) { changeFont(-1f) },
            ReaderButton(null, "A+", L.t("Letra más grande")) { changeFont(1f) },
            ReaderButton(PromoIcon.MORE, null, L.t("Más opciones")) { showMenu() }
        )))
        root.addView(buildSearchBar())
        banner = TextView(this).apply {
            textSize = 13f
            setTextColor(pal.text)
            setBackgroundColor(pal.chip)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            visibility = View.GONE
        }
        root.addView(banner)
        content = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(ProgressBar(this@TextReaderActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
                )
            })
        }
        root.addView(content)
        setContentView(root)
        // Encabezado azul marino: iconos de estado claros,
        // aplicados tras montar la pantalla (v0.3.11).
        applySystemBarsAppearanceSafely(
            appearance = 0,
            mask = android.view.WindowInsetsController
                .APPEARANCE_LIGHT_STATUS_BARS
        )
        load()
    }

    private fun load() {
        bg.execute {
            try {
                // Límite sensato: 2 MB de texto ya es un libro
                // grande; más que eso se avisa y se ofrece otra app.
                val loaded = readTextFile(path, 2_000_000uL)
                runOnUiThread {
                  try {
                    doc = loaded
                    subtitle.text = L.t("{0} líneas · ", RustSafe.formatCount(loaded.lineCount)) +
                        L.t("{0} palabras · ", RustSafe.formatCount(loaded.wordCount)) +
                        "${loaded.encoding} · ${humanSize(RustSafe.count(loaded.totalBytes))}"
                    if (loaded.truncated) {
                        banner.text = L.t("Archivo muy grande: se muestran los ") +
                            L.t("primeros {0} de ", humanSize(RustSafe.count(loaded.loadedBytes))) +
                            "${humanSize(RustSafe.count(loaded.totalBytes))}. " +
                            L.t("Ábrelo con otra app para verlo completo.")
                        banner.visibility = View.VISIBLE
                    }
                    renderContent()
                  } catch (e: Throwable) {
                    readerError(
                        name,
                        L.t("No se pudo mostrar el archivo. Prueba con otra app."),
                        item
                    )
                  }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    val detail = (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                    readerError(
                        name,
                        when {
                            detail != null && detail.contains("binario") ->
                                L.t("Este archivo parece binario, no texto, así que ") +
                                    L.t("no se puede leer aquí.")
                            else -> L.t("No se pudo leer el archivo. Puede estar ") +
                                L.t("dañado o en una carpeta protegida.")
                        },
                        item
                    )
                }
            }
        }
    }

    // ---------- Contenido ----------

    private var renderErrorShown = false

    private fun renderContent(keepScroll: Boolean = false) {
        try {
            renderContentInner(keepScroll)
        } catch (e: Throwable) {
            if (!renderErrorShown) {
                renderErrorShown = true
                readerError(
                    name,
                    L.t("No se pudo mostrar el archivo. Prueba con otra app."),
                    item
                )
            }
        }
    }

    private fun renderContentInner(keepScroll: Boolean = false) {
        val d = doc ?: return
        val oldScroll = if (keepScroll) vScroll?.scrollY ?: 0 else 0
        content.removeAllViews()
        codeText = null; numbersText = null

        if (markdownView) {
            val text = TextView(this).apply {
                textSize = fontSp + 1f
                setTextColor(pal.text)
                setLineSpacing(0f, 1.25f)
                setPadding(dp(18), dp(14), dp(18), dp(28))
                setTextIsSelectable(true)
                setText(renderMarkdown(d.text), TextView.BufferType.SPANNABLE)
            }
            val scroll = ScrollView(this).apply { addView(text) }
            vScroll = scroll
            content.addView(scroll)
        } else {
            val code = TextView(this).apply {
                textSize = fontSp
                typeface = Typeface.MONOSPACE
                setTextColor(pal.text)
                setLineSpacing(0f, 1.15f)
                setPadding(dp(12), dp(12), dp(16), dp(28))
                setTextIsSelectable(true)
                setText(buildCodeSpannable(), TextView.BufferType.SPANNABLE)
            }
            codeText = code
            if (wrapLines) {
                val scroll = ScrollView(this).apply { addView(code) }
                vScroll = scroll
                content.addView(scroll)
            } else {
                val numbers = TextView(this).apply {
                    textSize = fontSp
                    typeface = Typeface.MONOSPACE
                    setTextColor(pal.muted)
                    gravity = Gravity.END
                    setLineSpacing(0f, 1.15f)
                    setPadding(dp(10), dp(12), dp(8), dp(28))
                    text = (1..max(1, RustSafe.int(d.lineCount)))
                        .joinToString("\n")
                }
                numbersText = numbers
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(numbers)
                    addView(code)
                }
                val hScroll = HorizontalScrollView(this).apply { addView(row) }
                val scroll = ScrollView(this).apply { addView(hScroll) }
                vScroll = scroll
                content.addView(scroll)
            }
        }
        if (oldScroll > 0) vScroll?.post { vScroll?.scrollTo(0, oldScroll) }
    }

    /** Texto con resaltado de sintaxis ligero + coincidencias de
     *  búsqueda encima. Sin librería: un solo paso de regex. */
    private fun buildCodeSpannable(): SpannableStringBuilder {
        val d = doc ?: return SpannableStringBuilder()
        val sb = SpannableStringBuilder(d.text)
        if (d.text.length <= 250_000 && ext in CODE_EXTS) {
            highlightSyntax(sb, d.text)
        }
        if (matches.isNotEmpty()) {
            val map = utf16Offsets(d.text)
            val normal = if (pal.dark) Color.argb(110, 250, 204, 21)
                else Color.argb(120, 253, 224, 71)
            val current = Color.argb(200, 249, 115, 22)
            matches.forEachIndexed { i, m ->
                val start = map[m.start.toInt()]
                val end = map[(m.start + m.length).toInt()]
                if (start < end) {
                    sb.setSpan(
                        BackgroundColorSpan(if (i == currentMatch) current else normal),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            }
        }
        return sb
    }

    /** Rust cuenta en caracteres Unicode; Kotlin pinta en UTF-16.
     *  Este mapa traduce índices cuando hay emojis y similares. */
    private fun utf16Offsets(text: String): IntArray {
        offsetMap?.let { if (it.size == text.codePointCount(0, text.length) + 1) return it }
        val count = text.codePointCount(0, text.length)
        val map = IntArray(count + 1)
        var utf16 = 0
        var i = 0
        while (utf16 < text.length) {
            map[i] = utf16
            utf16 += Character.charCount(text.codePointAt(utf16))
            i++
        }
        map[count] = text.length
        offsetMap = map
        return map
    }

    private fun highlightSyntax(sb: SpannableStringBuilder, text: String) {
        val comment = when (ext) {
            "py", "sh", "bash", "zsh", "yaml", "yml", "toml", "ini",
            "cfg", "conf", "properties", "rb", "pl", "r" -> "#[^\\n]*"
            "html", "htm", "xml", "vue", "svelte" -> "<!--[\\s\\S]*?-->"
            "css", "scss" -> "/\\*[\\s\\S]*?\\*/"
            "sql", "lua" -> "--[^\\n]*"
            else -> "//[^\\n]*|/\\*[\\s\\S]*?\\*/"
        }
        val keywords = "fun|val|var|class|object|interface|enum|data|sealed|" +
            "if|else|when|for|while|do|return|break|continue|import|package|" +
            "public|private|protected|static|final|void|int|long|double|float|" +
            "boolean|bool|char|new|this|super|null|true|false|try|catch|finally|" +
            "throw|throws|extends|implements|abstract|override|suspend|async|" +
            "await|def|lambda|pass|None|True|False|from|as|in|is|not|and|or|" +
            "fn|let|mut|impl|struct|trait|pub|use|mod|match|const|type|go|defer|" +
            "func|vararg|lateinit|companion|init|get|set|typeof|instanceof|" +
            "function|export|default|switch|case|delete|yield|namespace|using|" +
            "void|unsigned|signed|sizeof|typedef|template|virtual|friend|" +
            "select|insert|update|delete|from|where|join|table|create"
        val pattern = Pattern.compile(
            "($comment)" +
                "|(\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|`(?:\\\\.|[^`\\\\])*`)" +
                "|(\\b(?:$keywords)\\b)" +
                "|(\\b\\d[\\d_]*(?:\\.\\d+)?\\b)",
            Pattern.MULTILINE
        )
        val commentColor = if (pal.dark) Color.rgb(125, 135, 160)
            else Color.rgb(120, 128, 145)
        val stringColor = if (pal.dark) Color.rgb(134, 239, 172)
            else Color.rgb(21, 128, 61)
        val keywordColor = if (pal.dark) Color.rgb(147, 197, 253)
            else Color.rgb(29, 78, 216)
        val numberColor = if (pal.dark) Color.rgb(252, 211, 77)
            else Color.rgb(180, 83, 9)
        val matcher = pattern.matcher(text)
        var guard = 0
        while (matcher.find() && guard < 60_000) {
            guard++
            val color = when {
                matcher.group(1) != null -> commentColor
                matcher.group(2) != null -> stringColor
                matcher.group(3) != null -> keywordColor
                else -> numberColor
            }
            sb.setSpan(
                ForegroundColorSpan(color), matcher.start(), matcher.end(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    // ---------- Markdown legible ----------

    private fun renderMarkdown(source: String): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        var inFence = false
        for (rawLine in source.split("\n")) {
            val line = rawLine.trimEnd()
            when {
                line.trimStart().startsWith("```") -> {
                    inFence = !inFence
                    continue
                }
                inFence -> {
                    val start = sb.length
                    sb.append(line).append("\n")
                    sb.setSpan(TypefaceSpan("monospace"), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(RelativeSizeSpan(0.85f), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(BackgroundColorSpan(pal.chip), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.isBlank() -> sb.append("\n")
                line.matches(Regex("#{1,6}\\s+.*")) -> {
                    val level = line.takeWhile { it == '#' }.length
                    val start = sb.length
                    appendInline(sb, line.drop(level).trim())
                    sb.append("\n")
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(
                        RelativeSizeSpan(when (level) {
                            1 -> 1.6f; 2 -> 1.4f; 3 -> 1.2f; else -> 1.05f
                        }), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    sb.setSpan(ForegroundColorSpan(pal.accent), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.matches(Regex("\\s*(-{3,}|\\*{3,}|_{3,})\\s*")) ->
                    sb.append("─".repeat(24)).append("\n")
                line.trimStart().startsWith(">") -> {
                    val start = sb.length
                    sb.append("│ ")
                    appendInline(sb, line.trimStart().drop(1).trim())
                    sb.append("\n")
                    sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(pal.muted), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.matches(Regex("\\s*[-*+]\\s+.*")) -> {
                    val indent = line.takeWhile { it == ' ' }.length / 2
                    sb.append("  ".repeat(indent)).append("•  ")
                    appendInline(sb, line.trimStart().drop(2).trim())
                    sb.append("\n")
                }
                line.matches(Regex("\\s*\\d+[.)]\\s+.*")) -> {
                    val m = Regex("(\\s*)(\\d+[.)])\\s+(.*)").find(line)!!
                    sb.append("  ".repeat(m.groupValues[1].length / 2))
                        .append(m.groupValues[2]).append("  ")
                    appendInline(sb, m.groupValues[3])
                    sb.append("\n")
                }
                else -> {
                    appendInline(sb, line)
                    sb.append("\n")
                }
            }
        }
        return sb
    }

    private val inlinePattern = Pattern.compile(
        "(\\*\\*[^*]+\\*\\*|__[^_]+__)" +          // negrita
            "|(\\*[^*\\n]+\\*|_[^_\\n]+_)" +        // cursiva
            "|(`[^`\\n]+`)" +                      // código
            "|(~~[^~]+~~)" +                      // tachado
            "|(\\[[^\\]]+\\]\\([^)]+\\))"          // enlace
    )

    private fun appendInline(sb: SpannableStringBuilder, line: String) {
        val matcher = inlinePattern.matcher(line)
        var last = 0
        while (matcher.find()) {
            sb.append(line.substring(last, matcher.start()))
            val token = matcher.group()
            val start = sb.length
            when {
                matcher.group(1) != null -> {
                    sb.append(token.drop(2).dropLast(2))
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                matcher.group(2) != null -> {
                    sb.append(token.drop(1).dropLast(1))
                    sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                matcher.group(3) != null -> {
                    sb.append(token.drop(1).dropLast(1))
                    sb.setSpan(TypefaceSpan("monospace"), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(BackgroundColorSpan(pal.chip), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                matcher.group(4) != null -> {
                    sb.append(token.drop(2).dropLast(2))
                    sb.setSpan(StrikethroughSpan(), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                else -> {
                    val label = token.substringAfter('[').substringBefore(']')
                    sb.append(label)
                    sb.setSpan(ForegroundColorSpan(pal.accent), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(UnderlineSpan(), start, sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            last = matcher.end()
        }
        sb.append(line.substring(last))
    }

    // ---------- Búsqueda en el documento ----------

    private fun buildSearchBar(): LinearLayout {
        searchCount = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            minWidth = dp(56)
        }
        searchInput = EditText(this).apply {
            hint = L.t("Buscar en el documento…")
            textSize = 16f
            setTextColor(pal.text)
            setHintTextColor(pal.muted)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val query = s?.toString() ?: ""
                    handler.removeCallbacksAndMessages("search")
                    handler.postDelayed({ runSearch(query) }, "search", 250)
                }
            })
            setOnEditorActionListener { _, _, _ ->
                stepMatch(1); true
            }
        }
        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(pal.card)
            setPadding(dp(14), dp(4), dp(6), dp(4))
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
        addView(PromoIconView(this@TextReaderActivity, icon, pal.text).apply {
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24))
                .apply { gravity = Gravity.CENTER }
        })
        setOnClickListener { action() }
    }

    private fun toggleSearch() {
        if (searchBar.visibility == View.VISIBLE) {
            searchBar.visibility = View.GONE
            matches = emptyList(); currentMatch = -1
            searchInput.setText("")
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager
            imm.hideSoftInputFromWindow(searchInput.windowToken, 0)
            if (!markdownView) refreshCode()
        } else {
            // La búsqueda trabaja sobre el texto crudo (líneas y
            // columnas reales de Rust).
            if (markdownView) {
                markdownView = false
                renderContent()
                Toast.makeText(
                    this, L.t("Vista de texto crudo para buscar"),
                    Toast.LENGTH_SHORT
                ).show()
            }
            searchBar.visibility = View.VISIBLE
            searchInput.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE)
                as InputMethodManager
            imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun runSearch(query: String) {
        val d = doc ?: return
        val seq = ++searchSeq
        if (query.isBlank()) {
            matches = emptyList(); currentMatch = -1
            searchCount.text = ""
            refreshCode()
            return
        }
        bg.execute {
            val found = try {
                searchText(d.text, query, false, 1000u)
            } catch (e: Throwable) {
                emptyList()
            }
            runOnUiThread {
                if (seq != searchSeq) return@runOnUiThread
                matches = found
                currentMatch = if (found.isEmpty()) -1 else 0
                updateSearchCount()
                refreshCode()
                if (found.isNotEmpty()) jumpToMatch()
            }
        }
    }

    private fun stepMatch(delta: Int) {
        if (matches.isEmpty()) return
        currentMatch = (currentMatch + delta + matches.size) % matches.size
        updateSearchCount()
        refreshCode()
        jumpToMatch()
    }

    private fun updateSearchCount() {
        searchCount.text = when {
            matches.isEmpty() -> "0"
            else -> "${currentMatch + 1}/${matches.size}" +
                if (matches.size >= 1000) "+" else ""
        }
    }

    private fun refreshCode() {
        try {
            codeText?.setText(buildCodeSpannable(), TextView.BufferType.SPANNABLE)
        } catch (e: Throwable) {
            // Resaltado fallido: el texto plano sigue visible.
        }
    }

    private fun jumpToMatch() {
        val m = matches.getOrNull(currentMatch) ?: return
        val code = codeText ?: return
        val scroll = vScroll ?: return
        code.post {
            val layout = code.layout ?: return@post
            val lineIndex = if (wrapLines) {
                val map = doc?.let { utf16Offsets(it.text) }
                val offset = map?.getOrNull(m.start.toInt()) ?: 0
                layout.getLineForOffset(offset.coerceIn(0, code.text.length))
            } else {
                (RustSafe.int(m.line) - 1).coerceIn(0, layout.lineCount - 1)
            }
            val y = layout.getLineTop(lineIndex) + code.top - dp(90)
            scroll.smoothScrollTo(0, max(0, y))
        }
    }

    // ---------- Menú y letra ----------

    private fun changeFont(delta: Float) {
        fontSp = (fontSp + delta).coerceIn(11f, 24f)
        prefs.edit().putFloat("reader_font", fontSp).apply()
        renderContent(keepScroll = true)
    }

    private fun showMenu() {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (ext in setOf("md", "markdown")) {
            options.add(
                (if (markdownView) L.t("Ver texto crudo") else L.t("Vista legible (Markdown)")) to {
                    markdownView = !markdownView
                    renderContent()
                }
            )
        }
        if (!markdownView) {
            options.add(
                (if (wrapLines) L.t("Ajuste de línea: sí") else L.t("Ajuste de línea: no")) to {
                    wrapLines = !wrapLines
                    renderContent(keepScroll = true)
                }
            )
        }
        options.add(L.t("Compartir") to { shareFiles(this, listOf(item)) })
        options.add(L.t("Abrir con otra app") to { openFile(this, item) })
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

    companion object {
        private val CODE_EXTS = setOf(
            "json", "xml", "html", "htm", "css", "scss", "js", "ts",
            "jsx", "tsx", "kt", "kts", "java", "rs", "py", "c", "h",
            "cpp", "cxx", "hpp", "cs", "go", "rb", "php", "sh", "bash",
            "zsh", "ini", "cfg", "conf", "yaml", "yml", "toml",
            "properties", "sql", "lua", "swift", "scala", "pl", "r",
            "vue", "svelte", "gradle", "csv", "tsv"
        )
    }
}

// ---------- Lector de PDF (motor de Android) ----------

class PdfReaderActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var path: String
    private lateinit var name: String
    private val item: Item
        get() = Item(path, name, false, File(path).length(), 0)

    private lateinit var subtitle: TextView
    private var pagesView: PdfPagesView? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val pageKey: String get() = "pdf_page_${path.hashCode()}"

        override fun finish() {
        // Al volver, la lista queda en este archivo (v0.3.2).
        if (::path.isInitialized) ReturnAnchor.set(path)
        super.finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.init(this)
        PlumaDiagnostics.noteZone(L.t("Lector PDF"))
        try {
            onCreateInner()
        } catch (e: Throwable) {
            // v0.2.6: aviso en español en vez de cerrar la app.
            val safeName = if (::name.isInitialized) name else L.t("Archivo PDF")
            val safePath = if (::path.isInitialized) path else ""
            readerError(
                safeName,
                L.t("No se pudo abrir el lector de PDF. Prueba con otra app."),
                Item(safePath, safeName, false, 0, 0)
            )
        }
    }

    private fun onCreateInner() {
        prefs = getSharedPreferences("pluma", Context.MODE_PRIVATE)
        val pal = readerPalette(this, prefs)
        path = intent.getStringExtra("path") ?: run { finish(); return }
        name = intent.getStringExtra("name") ?: File(path).name

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (pal.dark) Color.rgb(32, 34, 42)
                else Color.rgb(210, 214, 224))
        }
        subtitle = TextView(this).apply { text = L.t("Cargando…") }
        root.addView(readerHeader(name, subtitle, listOf(
            ReaderButton(PromoIcon.DOC, null, L.t("Ir a página")) { goToPageDialog() },
            ReaderButton(PromoIcon.MORE, null, L.t("Más opciones")) { showMenu() }
        )))
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(ProgressBar(this@PdfReaderActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
                )
            })
        }
        root.addView(frame)
        setContentView(root)
        applySystemBarsAppearanceSafely(
            appearance = 0,
            mask = android.view.WindowInsetsController
                .APPEARANCE_LIGHT_STATUS_BARS
        )

        Thread {
            try {
                val fd = ParcelFileDescriptor.open(
                    File(path), ParcelFileDescriptor.MODE_READ_ONLY
                )
                val pdf = PdfRenderer(fd)
                if (pdf.pageCount == 0) throw IllegalStateException(L.t("sin páginas"))
                runOnUiThread {
                    descriptor = fd
                    renderer = pdf
                    val view = PdfPagesView(this, pdf) { page ->
                        subtitle.text = L.t("Página {0} de {1}", page + 1, pdf.pageCount)
                        prefs.edit().putInt(pageKey, page).apply()
                    }
                    pagesView = view
                    frame.removeAllViews()
                    frame.addView(view)
                    val saved = prefs.getInt(pageKey, 0)
                        .coerceIn(0, pdf.pageCount - 1)
                    subtitle.text = L.t("Página {0} de {1}", saved + 1, pdf.pageCount)
                    if (saved > 0) {
                        view.post { view.scrollToPage(saved) }
                        Toast.makeText(
                            this, L.t("Continuando en la página {0}", saved + 1),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    readerError(
                        name,
                        L.t("No se pudo abrir el PDF dentro de Pluma. Puede ") +
                            L.t("tener contraseña o estar dañado."),
                        item
                    )
                }
            }
        }.start()
    }

    private fun goToPageDialog() {
        val pdf = renderer ?: return
        val input = EditText(this).apply {
            hint = L.t("Número de página (1 a {0})", pdf.pageCount)
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle(L.t("Ir a la página"))
            .setView(input)
            .setPositiveButton(L.t("Ir")) { _, _ ->
                val page = input.text.toString().toIntOrNull()
                if (page != null && page in 1..pdf.pageCount) {
                    pagesView?.scrollToPage(page - 1)
                } else {
                    Toast.makeText(
                        this, L.t("Escribe un número entre 1 y {0}", pdf.pageCount),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton(L.t("Cancelar"), null)
            .show()
    }

    private fun showMenu() {
        val options = listOf<Pair<String, () -> Unit>>(
            L.t("Ir a la página…") to { goToPageDialog() },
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
        pagesView?.release()
        try { renderer?.close() } catch (e: Exception) { }
        try { descriptor?.close() } catch (e: Exception) { }
        super.onDestroy()
    }
}

/**
 * Páginas del PDF en desplazamiento vertical con zoom de pellizco
 * y doble toque. Renderiza solo las páginas visibles (en un hilo,
 * con caché) a la resolución del zoom actual, con tope para no
 * gastar memoria en páginas enormes.
 */
private class PdfPagesView(
    context: Context,
    private val pdf: PdfRenderer,
    private val onPageChanged: (Int) -> Unit
) : View(context) {

    private val pageCount = pdf.pageCount
    private val pageWidths = IntArray(pageCount)
    private val pageHeights = IntArray(pageCount)
    private val renderPool = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val cache = LruCache<String, Bitmap>(8)
    private val pending = mutableSetOf<String>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint().apply { color = Color.argb(70, 0, 0, 0) }
    private val placeholderPaint = Paint().apply { color = Color.WHITE }
    private val scroller = Scroller(context)

    private var zoom = 1f               // 1 = ancho completo
    private var scrollYPos = 0f         // desplazamiento vertical (px pantalla)
    private var offsetX = 0f            // desplazamiento horizontal al hacer zoom
    private var lastReportedPage = -1
    private var released = false

    init {
        // Tamaños de página en puntos PDF (se leen una vez).
        for (i in 0 until pageCount) {
            pdf.openPage(i).use { page ->
                pageWidths[i] = max(1, page.width)
                pageHeights[i] = max(1, page.height)
            }
        }
    }

    fun release() {
        released = true
        renderPool.shutdownNow()
    }

    private fun gap() = 14f * resources.displayMetrics.density
    private fun pageDisplayWidth() = width * zoom
    private fun pageDisplayHeight(i: Int) =
        pageDisplayWidth() * pageHeights[i] / pageWidths[i]
    private fun totalHeight(): Float {
        var total = gap()
        for (i in 0 until pageCount) total += pageDisplayHeight(i) + gap()
        return total
    }
    private fun pageTop(i: Int): Float {
        var top = gap()
        for (p in 0 until i) top += pageDisplayHeight(p) + gap()
        return top
    }

    fun scrollToPage(page: Int) {
        if (width == 0) { post { scrollToPage(page) }; return }
        scrollYPos = pageTop(page.coerceIn(0, pageCount - 1)) - gap() / 2
        clampScroll()
        reportPage()
        invalidate()
    }

    private fun clampScroll() {
        val maxY = max(0f, totalHeight() - height)
        scrollYPos = scrollYPos.coerceIn(0f, maxY)
        val maxX = max(0f, pageDisplayWidth() - width)
        offsetX = offsetX.coerceIn(-maxX, 0f)
        if (zoom <= 1f) offsetX = 0f
    }

    private fun currentPage(): Int {
        val center = scrollYPos + height / 2f
        var top = gap()
        for (i in 0 until pageCount) {
            val bottom = top + pageDisplayHeight(i)
            if (center < bottom + gap() / 2) return i
            top = bottom + gap()
        }
        return pageCount - 1
    }

    private fun reportPage() {
        val page = currentPage()
        if (page != lastReportedPage) {
            lastReportedPage = page
            onPageChanged(page)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0) return
        clampScroll()
        val pageW = pageDisplayWidth()
        var top = gap() - scrollYPos
        for (i in 0 until pageCount) {
            val pageH = pageDisplayHeight(i)
            if (top + pageH >= 0 && top <= height) {
                val rect = RectF(offsetX, top, offsetX + pageW, top + pageH)
                canvas.drawRect(
                    rect.left + 3f, rect.top + 5f,
                    rect.right + 3f, rect.bottom + 5f, shadowPaint
                )
                canvas.drawRect(rect, placeholderPaint)
                val bmp = bitmapFor(i)
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, rect, paint)
                }
            }
            top += pageH + gap()
            if (top > height) break
        }
    }

    /** Bitmap de la página al zoom actual (bucket de 0.5 en 0.5
     *  para no re-renderizar en cada pellizco mínimo). */
    private fun bitmapFor(page: Int): Bitmap? {
        val bucket = (zoom * 2).roundToInt().coerceIn(2, 8)
        val key = "$page@$bucket"
        cache.get(key)?.let { return it }
        // Mientras renderiza, sirve el bucket anterior si existe.
        var fallback: Bitmap? = null
        for (b in 8 downTo 2) {
            cache.get("$page@$b")?.let { fallback = it; return@let }
            if (fallback != null) break
        }
        if (key !in pending && !released) {
            pending.add(key)
            val targetW = min(
                2200, max(320, (width * bucket / 2f).roundToInt())
            )
            renderPool.execute {
                try {
                    val targetH = max(
                        1, targetW * pageHeights[page] / pageWidths[page]
                    )
                    val bmp = Bitmap.createBitmap(
                        targetW, targetH, Bitmap.Config.ARGB_8888
                    )
                    bmp.eraseColor(Color.WHITE)
                    synchronized(pdf) {
                        pdf.openPage(page).use { p ->
                            p.render(
                                bmp, null, null,
                                PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                            )
                        }
                    }
                    handler.post {
                        pending.remove(key)
                        if (!released) {
                            cache.put(key, bmp)
                            invalidate()
                        }
                    }
                } catch (e: Throwable) {
                    handler.post { pending.remove(key) }
                }
            }
        }
        return fallback
    }

    // ---------- Gestos: arrastrar, pellizco, doble toque ----------

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val oldZoom = zoom
                zoom = (zoom * detector.scaleFactor).coerceIn(1f, 4f)
                if (zoom != oldZoom) {
                    // Mantener el punto bajo los dedos en su sitio.
                    val focusDocY = scrollYPos + detector.focusY
                    val ratio = zoom / oldZoom
                    scrollYPos = focusDocY * ratio - detector.focusY
                    offsetX = detector.focusX -
                        (detector.focusX - offsetX) * ratio
                    clampScroll()
                    reportPage()
                    invalidate()
                }
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent,
                distanceX: Float, distanceY: Float
            ): Boolean {
                if (scaleDetector.isInProgress) return true
                scrollYPos += distanceY
                if (zoom > 1f) offsetX -= distanceX
                clampScroll()
                reportPage()
                invalidate()
                return true
            }

            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent,
                velocityX: Float, velocityY: Float
            ): Boolean {
                if (scaleDetector.isInProgress) return true
                scroller.fling(
                    0, scrollYPos.roundToInt(),
                    0, (-velocityY).roundToInt(),
                    0, 0, 0, max(0f, totalHeight() - height).roundToInt()
                )
                postInvalidateOnAnimation()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = if (zoom > 1.4f) 1f else 2.5f
                val ratio = target / zoom
                val focusDocY = scrollYPos + e.y
                scrollYPos = focusDocY * ratio - e.y
                offsetX = e.x - (e.x - offsetX) * ratio
                zoom = target
                clampScroll()
                reportPage()
                invalidate()
                return true
            }
        }
    )

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            scroller.forceFinished(true)
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollYPos = scroller.currY.toFloat()
            clampScroll()
            reportPage()
            invalidate()
            postInvalidateOnAnimation()
        }
    }
}
