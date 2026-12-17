package com.plumafiles.app

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import uniffi.pluma_core.EpubBook
import uniffi.pluma_core.epubOpen
import java.io.File
import java.util.concurrent.Executors

/**
 * Lector EPUB interno (v1.0.6): el motor Rust abre el libro
 * y devuelve título y capítulos ya en texto limpio; aquí
 * solo se pinta, capítulo a capítulo, con anterior/
 * siguiente, lista de capítulos para saltar y A−/A+ con el
 * tamaño guardado. Recuerda en qué capítulo iba cada libro
 * (como el PDF recuerda la página). Solo lectura: nunca
 * modifica el archivo. Si el libro trae DRM o está dañado,
 * el motor avisa claro en español y se ofrece otra app.
 */
class EpubReaderActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var pal: ReaderPalette
    private lateinit var path: String
    private lateinit var name: String
    private val item: Item
        get() = Item(path, name, false, File(path).length(), 0)
    private val chapterKey: String get() = "epub_chapter_${path.hashCode()}"

    private val bg = Executors.newSingleThreadExecutor()

    private lateinit var root: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var content: FrameLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var chapterLabel: TextView
    private lateinit var prevButton: TextView
    private lateinit var nextButton: TextView

    private var book: EpubBook? = null
    private var chapter = 0
    private var fontSp = 17f
    private var chapterTitleView: TextView? = null
    private var chapterTextView: TextView? = null

    override fun finish() {
        // Al volver, la lista queda en este archivo (v0.3.2).
        if (::path.isInitialized) ReturnAnchor.set(path)
        super.finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.init(this)
        PlumaDiagnostics.noteZone(L.t("Lector EPUB"))
        try {
            onCreateInner()
        } catch (e: Throwable) {
            val safeName = if (::name.isInitialized) name else L.t("Libro EPUB")
            val safePath = if (::path.isInitialized) path else ""
            readerError(
                safeName,
                L.t("No se pudo abrir el lector de libros. Prueba con otra app."),
                Item(safePath, safeName, false, 0, 0)
            )
        }
    }

    private fun onCreateInner() {
        prefs = getSharedPreferences("pluma", Context.MODE_PRIVATE)
        pal = readerPalette(this, prefs)
        path = intent.getStringExtra("path") ?: run { finish(); return }
        name = intent.getStringExtra("name") ?: File(path).name
        fontSp = prefs.getFloat("epub_font", 17f).coerceIn(13f, 26f)

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }
        buildChrome(name)
        setContentView(root)
        applySystemBarsAppearanceSafely(
            appearance = 0,
            mask = android.view.WindowInsetsController
                .APPEARANCE_LIGHT_STATUS_BARS
        )
        load()
    }

    /** Encabezado + hueco de contenido + barra de capítulo.
     *  Se reconstruye al cargar para que el título sea el del
     *  libro y no el nombre del archivo. */
    private fun buildChrome(title: String) {
        root.removeAllViews()
        subtitle = TextView(this).apply { text = L.t("Cargando…") }
        root.addView(readerHeader(title, subtitle, listOf(
            ReaderButton(PromoIcon.LIST, null, L.t("Capítulos del libro")) {
                showChapters()
            },
            ReaderButton(null, "A−", L.t("Letra más pequeña")) { changeFont(-1f) },
            ReaderButton(null, "A+", L.t("Letra más grande")) { changeFont(1f) },
            ReaderButton(PromoIcon.MORE, null, L.t("Más opciones")) { showMenu() }
        )))
        content = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(ProgressBar(this@EpubReaderActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
                )
            })
        }
        root.addView(content)
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(pal.card)
            setPadding(dp(8), dp(6), dp(8), dp(10))
            visibility = View.GONE
        }
        prevButton = navButton(L.t("‹ Anterior"), L.t("Capítulo anterior")) {
            goToChapter(chapter - 1)
        }
        nextButton = navButton(L.t("Siguiente ›"), L.t("Capítulo siguiente")) {
            goToChapter(chapter + 1)
        }
        chapterLabel = TextView(this).apply {
            textSize = 13.5f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        bottomBar.addView(prevButton)
        bottomBar.addView(chapterLabel)
        bottomBar.addView(nextButton)
        root.addView(bottomBar)
    }

    private fun navButton(
        label: String, description: String, action: () -> Unit
    ) = TextView(this).apply {
        text = label
        contentDescription = description
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.accent)
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun load() {
        bg.execute {
            try {
                val loaded = epubOpen(path)
                if (loaded.chapters.isEmpty())
                    throw IllegalStateException(L.t("sin capítulos"))
                runOnUiThread {
                    try {
                        book = loaded
                        chapter = prefs.getInt(chapterKey, 0)
                            .coerceIn(0, loaded.chapters.lastIndex)
                        buildChrome(
                            loaded.title.ifBlank { name }
                        )
                        if (chapter > 0) Toast.makeText(
                            this,
                            L.t("Continuando en el capítulo {0}", chapter + 1),
                            Toast.LENGTH_SHORT
                        ).show()
                        showChapter()
                    } catch (e: Throwable) {
                        readerError(
                            name,
                            L.t("No se pudo mostrar el libro. ") +
                                L.t("Prueba con otra app."),
                            item
                        )
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    val detail =
                        (e as? uniffi.pluma_core.PlumaException.Io)?.detail
                    readerError(
                        name,
                        detail ?: L.t("No se pudo abrir el libro dentro ") +
                            L.t("de Pluma. Puede estar dañado o protegido."),
                        item
                    )
                }
            }
        }
    }

    private fun showChapter() {
        val b = book ?: return
        val current = b.chapters[chapter]
        subtitle.text = L.t("Capítulo {0} de {1}", chapter + 1, b.chapters.size)
        chapterLabel.text = L.t("Capítulo {0} de {1}", chapter + 1, b.chapters.size)
        prevButton.apply {
            isEnabled = chapter > 0
            alpha = if (chapter > 0) 1f else 0.35f
        }
        nextButton.apply {
            isEnabled = chapter < b.chapters.lastIndex
            alpha = if (chapter < b.chapters.lastIndex) 1f else 0.35f
        }
        bottomBar.visibility = View.VISIBLE
        prefs.edit().putInt(chapterKey, chapter).apply()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(32))
        }
        chapterTitleView = TextView(this).apply {
            text = current.title.ifBlank { L.t("Capítulo {0}", chapter + 1) }
            textSize = fontSp + 4f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.accent)
            setPadding(0, 0, 0, dp(14))
        }
        col.addView(chapterTitleView)
        chapterTextView = TextView(this).apply {
            text = current.text
            textSize = fontSp
            setTextColor(pal.text)
            setLineSpacing(0f, 1.35f)
            setTextIsSelectable(true)
        }
        col.addView(chapterTextView)
        content.removeAllViews()
        content.addView(ScrollView(this).apply { addView(col) })
    }

    private fun goToChapter(index: Int) {
        val b = book ?: return
        val target = index.coerceIn(0, b.chapters.lastIndex)
        if (target == chapter) return
        chapter = target
        showChapter()
    }

    private fun changeFont(delta: Float) {
        fontSp = (fontSp + delta).coerceIn(13f, 26f)
        prefs.edit().putFloat("epub_font", fontSp).apply()
        chapterTextView?.textSize = fontSp
        chapterTitleView?.textSize = fontSp + 4f
    }

    /** Lista de capítulos en hoja inferior promo, con el
     *  actual marcado; tocar uno salta ahí. ListView porque
     *  un libro puede traer cientos de capítulos. */
    private fun showChapters() {
        val b = book ?: run {
            Toast.makeText(
                this, L.t("El libro todavía está cargando"),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val ppal = promoPalette(this)
        val (dialog, sheet) = plumaBottomSheet()
        sheet.addView(TextView(this).apply {
            text = L.t("Capítulos")
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ppal.text)
            setPadding(0, 0, 0, dp(6))
        })
        sheet.addView(TextView(this).apply {
            text = b.title.ifBlank { name }
            textSize = 13.5f
            setTextColor(ppal.muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(10))
        })
        val list = ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(
                ppal.panelStroke
            )
            dividerHeight = 1
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.55f).toInt()
            )
        }
        list.adapter = object : BaseAdapter() {
            override fun getCount() = b.chapters.size
            override fun getItem(position: Int) = b.chapters[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(
                position: Int, convertView: View?, parent: ViewGroup
            ): View {
                val row = (convertView as? LinearLayout)
                    ?: LinearLayout(this@EpubReaderActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(52)
                        setPadding(dp(6), dp(8), dp(6), dp(8))
                        addView(TextView(this@EpubReaderActivity).apply {
                            textSize = 13f
                            setTextColor(ppal.muted)
                            minWidth = dp(38)
                        })
                        addView(TextView(this@EpubReaderActivity).apply {
                            textSize = 15.5f
                            layoutParams = LinearLayout.LayoutParams(
                                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                            )
                        })
                        addView(PromoIconView(
                            this@EpubReaderActivity,
                            PromoIcon.CHECK, ppal.accent
                        ).apply {
                            layoutParams =
                                LinearLayout.LayoutParams(dp(24), dp(24))
                        })
                    }
                val title = b.chapters[position].title
                    .ifBlank { L.t("Capítulo {0}", position + 1) }
                (row.getChildAt(0) as TextView).text =
                    "${position + 1}"
                (row.getChildAt(1) as TextView).apply {
                    text = title
                    setTextColor(ppal.text)
                    typeface = if (position == chapter)
                        Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                row.getChildAt(2).visibility =
                    if (position == chapter) View.VISIBLE else View.INVISIBLE
                row.background = if (position == chapter)
                    GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(Color.argb(
                            if (ppal.dark) 40 else 26,
                            Color.red(ppal.accent),
                            Color.green(ppal.accent),
                            Color.blue(ppal.accent)
                        ))
                    } else null
                row.contentDescription =
                    L.t("Capítulo {0}: {1}", position + 1, title) +
                        if (position == chapter) L.t(", actual") else ""
                return row
            }
        }
        list.onItemClickListener =
            AdapterView.OnItemClickListener { _, _, position, _ ->
                dialog.dismiss()
                goToChapter(position)
            }
        sheet.addView(list)
        dialog.show()
        list.post { list.setSelection(chapter) }
    }

    private fun showMenu() {
        showPlumaMenu(
            title = book?.title?.ifBlank { name } ?: name,
            subtitle = book?.let {
                L.t("Capítulo {0} de {1}", chapter + 1, it.chapters.size)
            },
            fallbackIcon = PromoIcon.DOC,
            options = listOf(
                L.t("Capítulos") to { showChapters() },
                L.t("Compartir") to { shareFiles(this, listOf(item)) },
                L.t("Abrir con otra app") to { openFile(this, item) }
            )
        )
    }

    override fun onDestroy() {
        bg.shutdownNow()
        super.onDestroy()
    }
}
