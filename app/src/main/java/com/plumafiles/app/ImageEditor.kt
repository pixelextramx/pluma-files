package com.plumafiles.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Editor de imágenes (v0.2.9): recorte, pluma, difuminar y
 * pixelar con pincel, sin librerías pesadas (Canvas/Bitmap de
 * Android). Trabaja sobre una copia en memoria; la original
 * nunca se toca y al guardar siempre nace una copia nueva
 * («nombre-editada.jpg») junto a la original.
 *
 * El difuminado y el pixelado se aplican sobre los píxeles
 * reales de la copia que se guarda, no sobre la vista previa:
 * el dato tapado queda tapado en el archivo.
 */

private val NAVY_ED = Color.rgb(13, 27, 76)
private val ACCENT_ED = Color.rgb(45, 212, 191) // turquesa promo v0.3.6

private fun Activity.dpEd(v: Int) = (v * resources.displayMetrics.density).toInt()

private enum class Tool { CROP, PEN, BLUR, PIXEL }

/**
 * Lienzo del editor: dibuja la imagen ajustada a la pantalla y
 * traduce toques a coordenadas de la imagen. En modo recorte
 * muestra el marco con esquinas y lados arrastrables.
 */
private class EditorCanvasView(context: Context) : View(context) {

    var bitmap: Bitmap? = null
        set(value) { field = value; invalidate() }
    var tool: Tool = Tool.PEN
        set(value) { field = value; invalidate() }

    // Marco de recorte en coordenadas de imagen (0..1 relativo).
    var crop = RectF(0f, 0f, 1f, 1f)
    var cropRatio: Float? = null // ancho/alto; null = libre

    var onStrokeStart: () -> Unit = {}
    var onStrokePoint: (Float, Float, Float, Float) -> Unit = { _, _, _, _ -> }
    var onStrokeEnd: () -> Unit = {}

    private var lastImgX = 0f
    private var lastImgY = 0f
    private var drawing = false

    // Arrastre del marco: qué parte se agarró.
    private var dragPart = 0 // 0 nada, 1 mover, 2..5 esquinas, 6..9 lados
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    /** Rectángulo en pantalla donde se dibuja la imagen. */
    fun imageRect(): RectF {
        val bmp = bitmap ?: return RectF()
        if (width == 0 || height == 0) return RectF()
        val scale = min(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val w = bmp.width * scale
        val h = bmp.height * scale
        val left = (width - w) / 2f
        val top = (height - h) / 2f
        return RectF(left, top, left + w, top + h)
    }

    /** Escala pantalla→imagen (píxeles de imagen por píxel de pantalla). */
    fun imageScale(): Float {
        val bmp = bitmap ?: return 1f
        val rect = imageRect()
        if (rect.width() <= 0f) return 1f
        return bmp.width / rect.width()
    }

    private fun toImageX(x: Float): Float {
        val rect = imageRect()
        val bmp = bitmap ?: return 0f
        return ((x - rect.left) / rect.width() * bmp.width)
            .coerceIn(0f, bmp.width.toFloat())
    }

    private fun toImageY(y: Float): Float {
        val rect = imageRect()
        val bmp = bitmap ?: return 0f
        return ((y - rect.top) / rect.height() * bmp.height)
            .coerceIn(0f, bmp.height.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)
        val bmp = bitmap ?: return
        val rect = imageRect()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(bmp, null, rect, paint)
        if (tool == Tool.CROP) drawCropOverlay(canvas, rect)
    }

    private fun drawCropOverlay(canvas: Canvas, rect: RectF) {
        val c = RectF(
            rect.left + crop.left * rect.width(),
            rect.top + crop.top * rect.height(),
            rect.left + crop.right * rect.width(),
            rect.top + crop.bottom * rect.height()
        )
        val dim = Paint().apply { color = Color.argb(150, 0, 0, 0) }
        canvas.drawRect(rect.left, rect.top, rect.right, c.top, dim)
        canvas.drawRect(rect.left, c.bottom, rect.right, rect.bottom, dim)
        canvas.drawRect(rect.left, c.top, c.left, c.bottom, dim)
        canvas.drawRect(c.right, c.top, rect.right, c.bottom, dim)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * resources.displayMetrics.density
        }
        canvas.drawRect(c, border)
        // Tercios, como las cámaras.
        val thirds = Paint().apply {
            color = Color.argb(110, 255, 255, 255)
            strokeWidth = 1f * resources.displayMetrics.density
        }
        for (i in 1..2) {
            val x = c.left + c.width() * i / 3f
            val y = c.top + c.height() * i / 3f
            canvas.drawLine(x, c.top, x, c.bottom, thirds)
            canvas.drawLine(c.left, y, c.right, y, thirds)
        }
        // Agarraderas en esquinas y lados.
        val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT_ED }
        val r = 9f * resources.displayMetrics.density
        val points = listOf(
            c.left to c.top, c.right to c.top,
            c.left to c.bottom, c.right to c.bottom,
            c.centerX() to c.top, c.centerX() to c.bottom,
            c.left to c.centerY(), c.right to c.centerY()
        )
        for ((x, y) in points) canvas.drawCircle(x, y, r, handle)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null) return true
        return if (tool == Tool.CROP) cropTouch(event) else brushTouch(event)
    }

    private fun brushTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drawing = true
                lastImgX = toImageX(event.x)
                lastImgY = toImageY(event.y)
                onStrokeStart()
                onStrokePoint(lastImgX, lastImgY, lastImgX, lastImgY)
            }
            MotionEvent.ACTION_MOVE -> {
                if (drawing) {
                    val x = toImageX(event.x)
                    val y = toImageY(event.y)
                    onStrokePoint(lastImgX, lastImgY, x, y)
                    lastImgX = x; lastImgY = y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (drawing) onStrokeEnd()
                drawing = false
            }
        }
        return true
    }

    private fun cropTouch(event: MotionEvent): Boolean {
        val rect = imageRect()
        val c = RectF(
            rect.left + crop.left * rect.width(),
            rect.top + crop.top * rect.height(),
            rect.left + crop.right * rect.width(),
            rect.top + crop.bottom * rect.height()
        )
        val grab = 34f * resources.displayMetrics.density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x; val y = event.y
                dragPart = when {
                    abs(x - c.left) < grab && abs(y - c.top) < grab -> 2
                    abs(x - c.right) < grab && abs(y - c.top) < grab -> 3
                    abs(x - c.left) < grab && abs(y - c.bottom) < grab -> 4
                    abs(x - c.right) < grab && abs(y - c.bottom) < grab -> 5
                    abs(y - c.top) < grab && x in c.left..c.right -> 6
                    abs(y - c.bottom) < grab && x in c.left..c.right -> 7
                    abs(x - c.left) < grab && y in c.top..c.bottom -> 8
                    abs(x - c.right) < grab && y in c.top..c.bottom -> 9
                    x in c.left..c.right && y in c.top..c.bottom -> 1
                    else -> 0
                }
                lastTouchX = x; lastTouchY = y
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragPart == 0) return true
                val dx = (event.x - lastTouchX) / rect.width()
                val dy = (event.y - lastTouchY) / rect.height()
                lastTouchX = event.x; lastTouchY = event.y
                moveCrop(dx, dy)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragPart = 0
        }
        return true
    }

    private fun moveCrop(dx: Float, dy: Float) {
        val minSize = 0.05f
        when (dragPart) {
            1 -> {
                val w = crop.width(); val h = crop.height()
                crop.left = (crop.left + dx).coerceIn(0f, 1f - w)
                crop.top = (crop.top + dy).coerceIn(0f, 1f - h)
                crop.right = crop.left + w
                crop.bottom = crop.top + h
            }
            2, 4, 8 -> crop.left = (crop.left + dx).coerceIn(0f, crop.right - minSize)
            3, 5, 9 -> crop.right = (crop.right + dx).coerceIn(crop.left + minSize, 1f)
        }
        when (dragPart) {
            2, 3, 6 -> crop.top = (crop.top + dy).coerceIn(0f, crop.bottom - minSize)
            4, 5, 7 -> crop.bottom = (crop.bottom + dy).coerceIn(crop.top + minSize, 1f)
        }
        applyRatio()
    }

    /** Con proporción fija, el alto sigue al ancho (o al revés). */
    private fun applyRatio() {
        val ratio = cropRatio ?: return
        val bmp = bitmap ?: return
        // Proporción en píxeles reales, no en fracciones.
        val wPx = crop.width() * bmp.width
        var hPx = wPx / ratio
        if (crop.top * bmp.height + hPx > bmp.height) {
            hPx = bmp.height - crop.top * bmp.height
            val newW = hPx * ratio / bmp.width
            crop.right = (crop.left + newW).coerceAtMost(1f)
        }
        crop.bottom = ((crop.top * bmp.height + hPx) / bmp.height)
            .coerceAtMost(1f)
    }

    /** Centra un marco nuevo con la proporción elegida. */
    fun resetCrop(ratio: Float?) {
        cropRatio = ratio
        val bmp = bitmap
        if (ratio == null || bmp == null) {
            crop = RectF(0.05f, 0.05f, 0.95f, 0.95f)
        } else {
            val imgRatio = bmp.width.toFloat() / bmp.height
            val wFrac: Float
            val hFrac: Float
            if (ratio >= imgRatio) {
                wFrac = 0.95f
                hFrac = (0.95f * bmp.width / ratio) / bmp.height
            } else {
                hFrac = 0.95f
                wFrac = (0.95f * bmp.height * ratio) / bmp.width
            }
            val left = (1f - wFrac) / 2f
            val top = (1f - hFrac) / 2f
            crop = RectF(left, top, left + wFrac, top + hFrac)
        }
        invalidate()
    }
}

class ImageEditorActivity : Activity() {

    private val bg = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var path: String
    private lateinit var name: String
    private var original: Bitmap? = null
    private var working: Bitmap? = null
    private val undoStack = ArrayDeque<Bitmap>()
    private val redoStack = ArrayDeque<Bitmap>()
    private var dirty = false
    private var saving = false
    private var lastSavedPath: String? = null

    private var tool = Tool.PEN
    private var penColor = Color.RED
    private var brushDp = 36 // diámetro en pantalla

    private lateinit var canvasView: EditorCanvasView
    private lateinit var progress: ProgressBar
    private lateinit var optionsRow: LinearLayout
    private val toolButtons = mutableMapOf<Tool, LinearLayout>()
    private val toolIcons = mutableMapOf<Tool, PromoIconView>()
    private val toolLabels = mutableMapOf<Tool, TextView>()
    private lateinit var pal: PromoPalette

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.init(this)
        PlumaDiagnostics.noteZone(L.t("Editor de imágenes"))
        try {
            path = intent.getStringExtra("path") ?: run { finish(); return }
            name = intent.getStringExtra("name") ?: File(path).name
            buildUi()
            loadImage()
        } catch (e: Throwable) {
            toast(L.t("No se pudo abrir el editor de imágenes"))
            finish()
        }
    }

    override fun finish() {
        // Al volver, la lista queda en la copia guardada si la
        // hay, o en la foto original (v0.3.2).
        ReturnAnchor.set(
            lastSavedPath ?: if (::path.isInitialized) path else null
        )
        super.finish()
    }

    override fun onDestroy() {
        bg.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        confirmExit()
    }

    private fun toast(msg: String) =
        Toast.makeText(this, L.t(msg), Toast.LENGTH_LONG).show()

    // ---------- Pantalla ----------

    private fun buildUi() {
        // Piel promo v0.3.6: paneles azul marino/turquesa en
        // oscuro y versión clara en tema claro; el lienzo va
        // oscuro siempre para juzgar la foto.
        pal = promoPalette(this)
        window.statusBarColor = pal.bgTop
        window.navigationBarColor = pal.bgBottom
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        // Encabezado promo: ‹ nombre de la foto, deshacer/rehacer,
        // menú y Guardar destacado con degradado.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = promoBackground(this@ImageEditorActivity, pal)
            setPadding(dpEd(6), dpEd(10), dpEd(10), dpEd(10))
        }
        val statusId = resources.getIdentifier(
            "status_bar_height", "dimen", "android"
        )
        val estimatedTop = maxOf(
            if (statusId > 0) resources.getDimensionPixelSize(statusId)
            else dpEd(24),
            dpEd(28)
        )
        header.setPadding(
            header.paddingLeft, dpEd(10) + estimatedTop,
            header.paddingRight, header.paddingBottom
        )
        header.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(WindowInsets.Type.statusBars()).top
            v.setPadding(v.paddingLeft, dpEd(10) + top, v.paddingRight, v.paddingBottom)
            insets
        }
        header.addView(iconBarButton(PromoIcon.BACK, L.t("Volver"), 27) {
            confirmExit()
        })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            addView(TextView(this@ImageEditorActivity).apply {
                text = name
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(pal.text)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            })
            addView(TextView(this@ImageEditorActivity).apply {
                text = L.t("Se guarda una copia")
                textSize = 12f
                setTextColor(pal.accent)
                maxLines = 1
            })
        })
        header.addView(iconBarButton(PromoIcon.UNDO, L.t("Deshacer"), 26) { undo() })
        header.addView(iconBarButton(PromoIcon.REDO, L.t("Rehacer"), 26) { redo() })
        header.addView(iconBarButton(PromoIcon.MORE, L.t("Más opciones"), 26) {
            showMenu()
        })
        header.addView(TextView(this).apply {
            text = L.t("⬇ Guardar")
            contentDescription = L.t("Guardar copia editada")
            isClickable = true
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.onAccent)
            gravity = Gravity.CENTER
            minHeight = dpEd(48)
            setPadding(dpEd(16), 0, dpEd(16), 0)
            background = promoPill(this@ImageEditorActivity, pal, true)
            elevation = dpEd(6).toFloat()
            setOnClickListener { saveCopy() }
        })
        root.addView(header)

        // Lienzo.
        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        canvasView = EditorCanvasView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            onStrokeStart = { pushUndo() }
            onStrokePoint = { x0, y0, x1, y1 -> applyStroke(x0, y0, x1, y1) }
            onStrokeEnd = { dirty = true }
        }
        frame.addView(canvasView)
        progress = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            )
        }
        frame.addView(progress)
        root.addView(frame)

        // Panel inferior redondeado estilo promo: opciones de la
        // herramienta arriba y barra de herramientas abajo.
        val bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = promoTopPanel(this@ImageEditorActivity, pal, 26)
            setPadding(dpEd(10), dpEd(10), dpEd(10), dpEd(8))
        }
        bottomPanel.setOnApplyWindowInsetsListener { v, insets ->
            val bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, dpEd(8) + bottom)
            insets
        }
        optionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpEd(4), dpEd(2), dpEd(4), dpEd(8))
            minimumHeight = dpEd(56)
        }
        bottomPanel.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(optionsRow)
        })

        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val defs = listOf(
            Triple(Tool.CROP, PromoIcon.CROP, L.t("Recortar")),
            Triple(Tool.PEN, PromoIcon.PEN, L.t("Pluma")),
            Triple(Tool.BLUR, PromoIcon.BLUR, L.t("Difuminar")),
            Triple(Tool.PIXEL, PromoIcon.PIXEL, L.t("Pixelar"))
        )
        for ((t, icon, label) in defs) {
            // Icono dibujado de 27 dp + etiqueta legible, área
            // táctil de 68 dp (v0.3.7; antes símbolo diminuto).
            val iconView = PromoIconView(this, icon, pal.muted).apply {
                layoutParams = LinearLayout.LayoutParams(dpEd(27), dpEd(27)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
            }
            val labelView = TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(pal.muted)
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(0, dpEd(4), 0, 0)
            }
            val button = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                contentDescription = label
                isClickable = true
                minimumHeight = dpEd(68)
                setPadding(dpEd(4), dpEd(8), dpEd(4), dpEd(8))
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginStart = dpEd(3); marginEnd = dpEd(3) }
                addView(iconView)
                addView(labelView)
                setOnClickListener { selectTool(t) }
            }
            toolButtons[t] = button
            toolIcons[t] = iconView
            toolLabels[t] = labelView
            tools.addView(button)
        }
        bottomPanel.addView(tools)
        root.addView(bottomPanel)

        setContentView(root)
        applySafeSystemBars(lightBars = !pal.dark)
        root.requestApplyInsets()
        selectTool(Tool.PEN)
    }

    private fun barButton(label: String, size: Float, action: () -> Unit) =
        TextView(this).apply {
            text = label
            contentDescription = a11yLabelFor(label)
            isClickable = true
            textSize = size
            setTextColor(pal.text)
            gravity = Gravity.CENTER
            minWidth = dpEd(48); minHeight = dpEd(48)
            setOnClickListener { action() }
        }

    /** Botón de encabezado con icono dibujado (v0.3.7). */
    private fun iconBarButton(
        icon: PromoIcon, description: String, iconDp: Int,
        action: () -> Unit
    ) = FrameLayout(this).apply {
        contentDescription = description
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(dpEd(48), dpEd(52))
        addView(PromoIconView(this@ImageEditorActivity, icon, pal.text).apply {
            layoutParams = FrameLayout.LayoutParams(
                dpEd(iconDp), dpEd(iconDp)
            ).apply { gravity = Gravity.CENTER }
        })
        setOnClickListener { action() }
    }

    private fun chip(label: String, selected: Boolean, action: () -> Unit) =
        TextView(this).apply {
            text = label
            contentDescription = a11yLabelFor(label) +
                if (selected) L.t(", seleccionado") else ""
            isClickable = true
            textSize = 15f
            if (selected) typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (selected) pal.onAccent else pal.accent)
            gravity = Gravity.CENTER
            minHeight = dpEd(48)
            setPadding(dpEd(16), dpEd(6), dpEd(16), dpEd(6))
            background = promoPill(this@ImageEditorActivity, pal, selected)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dpEd(8) }
            setOnClickListener { action() }
        }

    private fun selectTool(t: Tool) {
        tool = t
        canvasView.tool = t
        for ((toolKey, button) in toolButtons) {
            val active = toolKey == t
            button.background = if (active) GradientDrawable().apply {
                cornerRadius = dpEd(16).toFloat()
                setColor(Color.argb(38, 45, 212, 191))
                setStroke(dpEd(1).coerceAtLeast(1), pal.accent)
            } else null
            toolIcons[toolKey]?.iconColor =
                if (active) pal.accent else pal.muted
            toolLabels[toolKey]?.apply {
                setTextColor(if (active) pal.accent else pal.muted)
                typeface =
                    if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            button.contentDescription =
                (toolLabels[toolKey]?.text?.toString() ?: "") +
                    if (active) L.t(", seleccionado") else ""
        }
        if (t == Tool.CROP) canvasView.resetCrop(canvasView.cropRatio)
        rebuildOptions()
    }

    private fun rebuildOptions() {
        optionsRow.removeAllViews()
        when (tool) {
            Tool.CROP -> {
                val ratios = listOf<Pair<String, Float?>>(
                    L.t("Libre") to null, "1:1" to 1f,
                    "4:3" to 4f / 3f, "16:9" to 16f / 9f
                )
                for ((label, ratio) in ratios) {
                    optionsRow.addView(
                        chip(label, canvasView.cropRatio == ratio) {
                            canvasView.resetCrop(ratio)
                            rebuildOptions()
                        }
                    )
                }
                optionsRow.addView(chip(L.t("Aplicar recorte"), true) { applyCrop() })
                optionsRow.addView(chip(L.t("Cancelar"), false) { selectTool(Tool.PEN) })
            }
            Tool.PEN -> {
                val colors = listOf(
                    Color.RED to L.t("rojo"),
                    Color.rgb(255, 140, 0) to L.t("naranja"),
                    Color.YELLOW to L.t("amarillo"),
                    Color.GREEN to L.t("verde"),
                    Color.CYAN to L.t("cian"),
                    Color.BLUE to L.t("azul"),
                    Color.MAGENTA to L.t("magenta"),
                    Color.WHITE to L.t("blanco"),
                    Color.BLACK to L.t("negro")
                )
                // Los 9 colores caben en el ancho de la pantalla
                // (v0.3.7; antes el negro quedaba cortado a medias).
                val widthDp = (resources.displayMetrics.widthPixels /
                    resources.displayMetrics.density).toInt()
                val cellDp = ((widthDp - 44) / colors.size).coerceIn(36, 48)
                for ((color, colorName) in colors) {
                    optionsRow.addView(FrameLayout(this).apply {
                        contentDescription = L.t("Color {0}", colorName) +
                            if (color == penColor) L.t(", seleccionado") else ""
                        isClickable = true
                        layoutParams = LinearLayout.LayoutParams(
                            dpEd(cellDp), dpEd(52)
                        )
                        addView(View(this@ImageEditorActivity).apply {
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(color)
                                // Borde para que blanco/negro se vean
                                // sobre cualquier panel; anillo
                                // turquesa grueso en el elegido.
                                if (color == penColor) {
                                    setStroke(dpEd(3), pal.accent)
                                } else {
                                    setStroke(
                                        dpEd(1).coerceAtLeast(1),
                                        pal.panelStroke
                                    )
                                }
                            }
                            layoutParams = FrameLayout.LayoutParams(
                                dpEd(34), dpEd(34)
                            ).apply { gravity = Gravity.CENTER }
                        })
                        setOnClickListener {
                            penColor = color
                            rebuildOptions()
                        }
                    })
                }
                addBrushChips()
            }
            Tool.BLUR, Tool.PIXEL -> {
                optionsRow.addView(TextView(this).apply {
                    text = if (tool == Tool.BLUR)
                        L.t("Pinta sobre lo que quieras tapar:")
                    else L.t("Pinta sobre lo que quieras pixelar:")
                    textSize = 14f
                    setTextColor(pal.muted)
                    setPadding(dpEd(6), 0, dpEd(6), 0)
                })
                addBrushChips()
            }
        }
    }

    private fun addBrushChips() {
        val sizes = listOf(
            L.t("Fino") to 16, L.t("Medio") to 36, L.t("Grueso") to 64, L.t("Muy grueso") to 96
        )
        for ((label, dp) in sizes) {
            optionsRow.addView(chip(label, brushDp == dp) {
                brushDp = dp
                rebuildOptions()
            })
        }
    }

    private fun showMenu() {
        val options = listOf<Pair<String, () -> Unit>>(
            L.t("Deshacer") to { undo() },
            L.t("Rehacer") to { redo() },
            L.t("Reiniciar a la original") to { confirmReset() },
            L.t("Guardar copia") to { saveCopy() },
            L.t("Salir sin guardar") to { confirmExit() }
        )
        showPlumaMenu(
            title = name,
            fallbackIcon = PromoIcon.EDIT,
            options = options
        )
    }

    // ---------- Carga ----------

    private fun loadImage() {
        progress.visibility = View.VISIBLE
        bg.execute {
            val loaded = try {
                decodeEditable(path)
            } catch (e: Throwable) {
                null
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                progress.visibility = View.GONE
                if (loaded == null) {
                    AlertDialog.Builder(this)
                        .setTitle(name)
                        .setMessage(
                            L.t("Pluma Files no pudo abrir esta imagen ") +
                                L.t("para editarla. Puede ser un formato ") +
                                L.t("que este teléfono no decodifica o un ") +
                                L.t("archivo dañado.")
                        )
                        .setPositiveButton(L.t("Cerrar")) { _, _ -> finish() }
                        .show()
                    return@post
                }
                original = loaded
                working = loaded.copy(Bitmap.Config.ARGB_8888, true)
                canvasView.bitmap = working
                val ext = File(path).extension.lowercase(Locale.US)
                if (ext in setOf("gif", "heic", "heif", "avif", "bmp")) {
                    toast(
                        L.t("Se edita el primer cuadro y la copia se ") +
                            L.t("guardará como JPG")
                    )
                }
            }
        }
    }

    /**
     * Decodifica con muestreo sensato (lado mayor ≤ 3072 y
     * ≤ 12 megapíxeles) y hornea la orientación EXIF, para que
     * la copia guardada se vea derecha en cualquier app.
     */
    private fun decodeEditable(path: String): Bitmap? {
        val file = File(path)
        if (!file.isFile || file.length() == 0L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 3072) {
                sample *= 2
            }
            while ((bounds.outWidth / sample).toLong() *
                (bounds.outHeight / sample) > 12_000_000L
            ) {
                sample *= 2
            }
        }
        var bmp = BitmapFactory.decodeFile(
            path, BitmapFactory.Options().apply { inSampleSize = sample }
        )
        if (bmp == null) {
            // HEIC/AVIF según el teléfono; GIF: primer cuadro.
            bmp = try {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    if (sample > 1) decoder.setTargetSampleSize(sample)
                }
            } catch (e: Throwable) {
                null
            }
        }
        val decoded = bmp ?: return null
        var rotation = 0
        try {
            val exif = ExifInterface(file)
            rotation = when (
                exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            ) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (e: Throwable) {
            // Sin EXIF no pasa nada.
        }
        val mutable = if (decoded.isMutable &&
            decoded.config == Bitmap.Config.ARGB_8888
        ) decoded else decoded.copy(Bitmap.Config.ARGB_8888, true)
        if (rotation == 0) return mutable
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(
            mutable, 0, 0, mutable.width, mutable.height, matrix, true
        )
    }

    // ---------- Herramientas ----------

    private fun brushRadiusImage(): Float =
        max(2f, brushDp * resources.displayMetrics.density / 2f *
            canvasView.imageScale())

    private fun applyStroke(x0: Float, y0: Float, x1: Float, y1: Float) {
        val bmp = working ?: return
        try {
            when (tool) {
                Tool.PEN -> {
                    val canvas = Canvas(bmp)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = penColor
                        style = Paint.Style.STROKE
                        strokeWidth = brushRadiusImage() * 2f
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                    }
                    val pathLine = Path().apply {
                        moveTo(x0, y0)
                        lineTo(x1, y1)
                    }
                    canvas.drawPath(pathLine, paint)
                    canvas.drawCircle(
                        x1, y1, brushRadiusImage(),
                        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = penColor }
                    )
                }
                Tool.BLUR, Tool.PIXEL -> {
                    // Sellos a lo largo del trazo, sobre los
                    // píxeles reales de la copia que se guarda.
                    val radius = brushRadiusImage()
                    val dist = sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0))
                    val steps = max(1, (dist / max(4f, radius / 2f)).toInt())
                    for (i in 0..steps) {
                        val t = if (steps == 0) 0f else i.toFloat() / steps
                        stamp(bmp, x0 + (x1 - x0) * t, y0 + (y1 - y0) * t, radius)
                    }
                }
                Tool.CROP -> { }
            }
            canvasView.invalidate()
        } catch (e: Throwable) {
            // Un trazo que falla no debe cerrar Pluma.
        }
    }

    /**
     * Un sello circular de difuminado o pixelado: recorta la zona,
     * la reduce mucho (eso destruye el detalle) y la vuelve a
     * pegar ampliada dentro del círculo. Difuminar amplía suave;
     * pixelar amplía en bloques grandes sin suavizar.
     */
    private fun stamp(bmp: Bitmap, cx: Float, cy: Float, radius: Float) {
        val left = max(0, (cx - radius).toInt())
        val top = max(0, (cy - radius).toInt())
        val right = min(bmp.width, (cx + radius).toInt())
        val bottom = min(bmp.height, (cy + radius).toInt())
        val w = right - left
        val h = bottom - top
        if (w < 4 || h < 4) return
        val region = Bitmap.createBitmap(bmp, left, top, w, h)
        val smallW: Int
        val smallH: Int
        val smooth: Boolean
        if (tool == Tool.BLUR) {
            // Reducción fuerte: el texto deja de leerse.
            smallW = max(2, w / 14)
            smallH = max(2, h / 14)
            smooth = true
        } else {
            // Bloques de al menos ~18 px de imagen.
            val block = max(18f, radius / 1.6f)
            smallW = max(1, (w / block).roundToInt())
            smallH = max(1, (h / block).roundToInt())
            smooth = false
        }
        val small = Bitmap.createScaledBitmap(region, smallW, smallH, true)
        val enlarged = Bitmap.createScaledBitmap(small, w, h, smooth)
        val canvas = Canvas(bmp)
        canvas.save()
        val clip = Path().apply {
            addCircle(cx, cy, radius, Path.Direction.CW)
        }
        canvas.clipPath(clip)
        canvas.drawBitmap(
            enlarged, left.toFloat(), top.toFloat(),
            Paint(Paint.FILTER_BITMAP_FLAG)
        )
        canvas.restore()
        region.recycle(); small.recycle(); enlarged.recycle()
    }

    private fun applyCrop() {
        val bmp = working ?: return
        try {
            val crop = canvasView.crop
            val left = (crop.left * bmp.width).toInt().coerceIn(0, bmp.width - 1)
            val top = (crop.top * bmp.height).toInt().coerceIn(0, bmp.height - 1)
            val right = (crop.right * bmp.width).toInt()
                .coerceIn(left + 1, bmp.width)
            val bottom = (crop.bottom * bmp.height).toInt()
                .coerceIn(top + 1, bmp.height)
            if (left == 0 && top == 0 && right == bmp.width &&
                bottom == bmp.height
            ) {
                toast(L.t("El marco ya cubre toda la imagen"))
                return
            }
            pushUndo()
            working = Bitmap.createBitmap(bmp, left, top, right - left, bottom - top)
                .copy(Bitmap.Config.ARGB_8888, true)
            canvasView.bitmap = working
            dirty = true
            toast(L.t("Recortada"))
            selectTool(Tool.PEN)
        } catch (e: Throwable) {
            toast(L.t("No se pudo recortar la imagen"))
        }
    }

    // ---------- Deshacer / rehacer / reiniciar ----------

    private fun pushUndo() {
        val bmp = working ?: return
        try {
            undoStack.addLast(bmp.copy(Bitmap.Config.ARGB_8888, true))
            while (undoStack.size > 12) undoStack.removeFirst().recycle()
            redoStack.forEach { it.recycle() }
            redoStack.clear()
        } catch (e: Throwable) {
            // Sin memoria para deshacer, se sigue editando igual.
        }
    }

    private fun undo() {
        val bmp = working ?: return
        if (undoStack.isEmpty()) {
            toast(L.t("Nada que deshacer"))
            return
        }
        try {
            redoStack.addLast(bmp.copy(Bitmap.Config.ARGB_8888, true))
            working = undoStack.removeLast()
            canvasView.bitmap = working
            dirty = true
            if (tool == Tool.CROP) canvasView.resetCrop(canvasView.cropRatio)
        } catch (e: Throwable) {
            toast(L.t("No se pudo deshacer"))
        }
    }

    private fun redo() {
        val bmp = working ?: return
        if (redoStack.isEmpty()) {
            toast(L.t("Nada que rehacer"))
            return
        }
        try {
            undoStack.addLast(bmp.copy(Bitmap.Config.ARGB_8888, true))
            working = redoStack.removeLast()
            canvasView.bitmap = working
            dirty = true
            if (tool == Tool.CROP) canvasView.resetCrop(canvasView.cropRatio)
        } catch (e: Throwable) {
            toast(L.t("No se pudo rehacer"))
        }
    }

    private fun confirmReset() {
        if (original == null) return
        AlertDialog.Builder(this)
            .setTitle(L.t("¿Reiniciar a la original?"))
            .setMessage(
                L.t("Se quitarán todos los cambios de esta sesión. ") +
                    L.t("Puedes deshacerlo con el botón Deshacer.")
            )
            .setNegativeButton(L.t("Cancelar"), null)
            .setPositiveButton(L.t("Reiniciar")) { _, _ ->
                pushUndo()
                working = original!!.copy(Bitmap.Config.ARGB_8888, true)
                canvasView.bitmap = working
                dirty = true
                if (tool == Tool.CROP) canvasView.resetCrop(canvasView.cropRatio)
            }
            .show()
    }

    // ---------- Guardar copia ----------

    private fun saveCopy() {
        val bmp = working
        if (bmp == null) {
            toast(L.t("La imagen todavía está cargando"))
            return
        }
        if (saving) return
        if (!dirty) {
            toast(L.t("Todavía no hay cambios que guardar"))
            return
        }
        saving = true
        progress.visibility = View.VISIBLE
        // Copia para el hilo de fondo: seguir editando no
        // debe mezclar trazos en el archivo que se guarda.
        val snapshot = bmp.copy(Bitmap.Config.ARGB_8888, true)
        bg.execute {
            val saved = try {
                writeCopy(snapshot)
            } catch (e: Throwable) {
                null
            }
            handler.post {
                saving = false
                if (isFinishing || isDestroyed) return@post
                progress.visibility = View.GONE
                if (saved == null) {
                    toast(L.t("No se pudo guardar la copia"))
                    return@post
                }
                dirty = false
                lastSavedPath = saved.path
                MediaScannerConnection.scanFile(
                    this, arrayOf(saved.path), null, null
                )
                val item = Item(
                    saved.path, saved.name, false,
                    saved.length(), saved.lastModified()
                )
                AlertDialog.Builder(this)
                    .setTitle(L.t("Copia guardada"))
                    .setMessage(
                        L.t("«{0}» quedó junto a la original, ", saved.name) +
                            L.t("que no se tocó.")
                    )
                    .setPositiveButton(L.t("Compartir")) { _, _ ->
                        shareFiles(this, listOf(item))
                    }
                    .setNeutralButton(L.t("Abrir")) { _, _ -> openFile(this, item) }
                    .setNegativeButton(L.t("Seguir editando"), null)
                    .show()
            }
        }
    }

    /**
     * Escribe la copia junto a la original, nunca encima:
     * «nombre-editada.ext», y si existe, «nombre-editada (1).ext».
     * PNG se queda PNG, WebP se queda WebP; lo demás sale JPG
     * de calidad alta (95).
     */
    private fun writeCopy(bmp: Bitmap): File? {
        val originalFile = File(path)
        val parent = originalFile.parentFile ?: return null
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        val outExt = when (ext) {
            "png" -> "png"
            "webp" -> "webp"
            else -> "jpg"
        }
        var candidate = File(parent, L.t("{0}-editada.{1}", base, outExt))
        var n = 1
        while (candidate.exists()) {
            candidate = File(parent, L.t("{0}-editada ({1}).{2}", base, n, outExt))
            n++
        }
        val format = when (outExt) {
            "png" -> Bitmap.CompressFormat.PNG
            "webp" -> if (Build.VERSION.SDK_INT >= 30) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            }
            else -> Bitmap.CompressFormat.JPEG
        }
        FileOutputStream(candidate).use { out ->
            if (!bmp.compress(format, 95, out)) {
                candidate.delete()
                return null
            }
        }
        return candidate
    }

    private fun confirmExit() {
        if (!dirty) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(L.t("¿Salir sin guardar?"))
            .setMessage(
                L.t("Tienes cambios sin guardar. La foto original no ") +
                    L.t("se ha tocado; si sales, los cambios se pierden.")
            )
            .setNegativeButton(L.t("Seguir editando"), null)
            .setPositiveButton(L.t("Salir")) { _, _ -> finish() }
            .setNeutralButton(L.t("Guardar copia")) { _, _ -> saveCopy() }
            .show()
    }
}
