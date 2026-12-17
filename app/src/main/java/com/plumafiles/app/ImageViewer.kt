package com.plumafiles.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import uniffi.pluma_core.trashItems
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Visor de imágenes completo (v0.2.8; ICO desde v0.3.0): pantalla completa dentro de
 * Pluma, deslizar entre las fotos de la lista actual (categoría,
 * pestaña de carpeta, carpeta o búsqueda), zoom con pellizco y
 * doble toque, GIF/WebP animado, giro según EXIF, info con EXIF,
 * compartir, fondo de pantalla y borrar a la papelera.
 *
 * Sin librerías pesadas: decodifica Android (BitmapFactory /
 * ImageDecoder, con muestreo según la pantalla para no cargar
 * fotos de 50 MP completas en memoria) y Rust sigue haciendo el
 * listado. Sin internet ni permisos nuevos.
 */

private val NAVY_IMG = Color.rgb(13, 27, 76)

private fun Activity.dpImg(v: Int) = (v * resources.displayMetrics.density).toInt()

/** Una imagen ya decodificada y lista para mostrar. */
private data class LoadedImage(
    val drawable: Drawable,
    val width: Int,          // tamaño decodificado (con muestreo)
    val height: Int,
    val originalWidth: Int,  // tamaño real del archivo
    val originalHeight: Int,
    val exifRotation: Int,   // grados según EXIF (0/90/180/270)
    val camera: String?,
    val capturedAt: String?,
    val latitude: Double?,
    val longitude: Double?,
    val icoSizes: List<Pair<Int, Int>>? = null
)

/**
 * Vista de imagen con zoom y desplazamiento propios:
 * - Pellizco y doble toque para acercar/alejar.
 * - Ampliada, arrastrar mueve la foto.
 * - Sin ampliar, arrastrar de lado pasa a la foto siguiente o
 *   anterior (con aviso visual mientras se arrastra).
 * - Toque simple: mostrar/ocultar controles.
 */
private class ZoomImageView(context: Context) : View(context) {

    var onTap: () -> Unit = {}
    var onSwipe: (Int) -> Unit = {} // +1 siguiente, -1 anterior

    private var drawable: Drawable? = null
    private var imgW = 0
    private var imgH = 0
    var rotationDeg = 0
        set(value) { field = ((value % 360) + 360) % 360; clampPan(); invalidate() }

    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var dragX = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var scaling = false
    private var swiped = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                scaling = true
                dragX = 0f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val old = zoom
                zoom = (zoom * detector.scaleFactor).coerceIn(1f, 5f)
                if (zoom <= 1.01f) {
                    zoom = 1f; panX = 0f; panY = 0f
                } else if (old > 0f) {
                    // Acercar hacia el punto entre los dedos.
                    val fx = detector.focusX - width / 2f
                    val fy = detector.focusY - height / 2f
                    val ratio = zoom / old
                    panX = fx - (fx - panX) * ratio
                    panY = fy - (fy - panY) * ratio
                    clampPan()
                }
                invalidate()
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
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onTap()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (zoom > 1.01f) {
                    resetZoom()
                } else {
                    zoom = 2.5f
                    panX = -(e.x - width / 2f) * 1.5f
                    panY = -(e.y - height / 2f) * 1.5f
                    clampPan()
                    invalidate()
                }
                return true
            }

            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent,
                velocityX: Float, velocityY: Float
            ): Boolean {
                if (zoom <= 1.01f && !scaling && abs(velocityX) > 900 &&
                    abs(velocityX) > abs(velocityY) * 1.5f
                ) {
                    swiped = true
                    dragX = 0f
                    onSwipe(if (velocityX < 0) 1 else -1)
                    return true
                }
                return false
            }
        }
    )

    fun setImage(d: Drawable?, w: Int, h: Int, rotation: Int) {
        (drawable as? AnimatedImageDrawable)?.stop()
        drawable = d
        imgW = w; imgH = h
        rotationDeg = rotation
        d?.callback = this
        d?.setBounds(0, 0, w, h)
        resetZoom()
        (d as? AnimatedImageDrawable)?.let {
            it.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            it.start()
        }
        invalidate()
    }

    fun stopAnimation() {
        (drawable as? AnimatedImageDrawable)?.stop()
    }

    fun resetZoom() {
        zoom = 1f; panX = 0f; panY = 0f; dragX = 0f
        invalidate()
    }

    /** Tamaño en pantalla sin zoom (ajustado a la vista). */
    private fun fitSize(): Pair<Float, Float> {
        if (imgW <= 0 || imgH <= 0 || width == 0 || height == 0) return 0f to 0f
        val rotated = rotationDeg == 90 || rotationDeg == 270
        val dw = if (rotated) imgH.toFloat() else imgW.toFloat()
        val dh = if (rotated) imgW.toFloat() else imgH.toFloat()
        val scale = min(width / dw, height / dh)
        return dw * scale to dh * scale
    }

    private fun clampPan() {
        val (fw, fh) = fitSize()
        if (fw == 0f) { panX = 0f; panY = 0f; return }
        val maxX = max(0f, (fw * zoom - width) / 2f)
        val maxY = max(0f, (fh * zoom - height) / 2f)
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = drawable ?: return
        if (imgW <= 0 || imgH <= 0) return
        val rotated = rotationDeg == 90 || rotationDeg == 270
        val dw = if (rotated) imgH.toFloat() else imgW.toFloat()
        val dh = if (rotated) imgW.toFloat() else imgH.toFloat()
        val fit = min(width / dw, height / dh)
        val matrix = Matrix()
        matrix.postTranslate(-imgW / 2f, -imgH / 2f)
        matrix.postRotate(rotationDeg.toFloat())
        matrix.postScale(fit * zoom, fit * zoom)
        matrix.postTranslate(width / 2f + panX + dragX, height / 2f + panY)
        canvas.save()
        canvas.concat(matrix)
        try {
            d.draw(canvas)
        } catch (e: Throwable) {
            // Un dibujo que falla no debe cerrar Pluma.
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x; lastY = event.y
                downX = event.x; downY = event.y
                swiped = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 1 && !scaling) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (zoom > 1.01f) {
                        panX += dx; panY += dy
                        clampPan()
                        invalidate()
                    } else if (abs(event.x - downX) > abs(event.y - downY)) {
                        // Arrastrar de lado: la foto sigue al dedo y
                        // al soltar pasa a la siguiente/anterior.
                        dragX = event.x - downX
                        invalidate()
                    }
                }
                lastX = event.x; lastY = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (zoom <= 1.01f && !swiped && !scaling &&
                    abs(dragX) > width / 4f
                ) {
                    onSwipe(if (dragX < 0) 1 else -1)
                }
                dragX = 0f
                invalidate()
            }
        }
        return true
    }

    // Animación GIF/WebP: redibujar cuando el drawable lo pida.
    override fun invalidateDrawable(who: Drawable) {
        invalidate()
    }

    override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
        postDelayed(what, max(0L, `when` - android.os.SystemClock.uptimeMillis()))
    }

    override fun unscheduleDrawable(who: Drawable, what: Runnable) {
        removeCallbacks(what)
    }
}

class ImageViewerActivity : Activity() {

    private val bg = Executors.newFixedThreadPool(2)
    private val handler = Handler(Looper.getMainLooper())

    private var paths: MutableList<String> = mutableListOf()
    private var names: MutableList<String> = mutableListOf()
    private var index = 0
    private var generation = 0

    // Vecinas precargadas (actual ± 1): máximo 3 en memoria.
    private val cache = LinkedHashMap<String, LoadedImage>(4, 0.75f, true)
    private val failed = mutableSetOf<String>()
    private val userRotations = mutableMapOf<String, Int>()

    private lateinit var imageView: ZoomImageView
    private lateinit var titleView: TextView
    private lateinit var counterView: TextView
    private lateinit var progress: ProgressBar
    private lateinit var header: LinearLayout
    private lateinit var favButton: FrameLayout
    private lateinit var favIcon: PromoIconView
    private lateinit var bottomBar: LinearLayout
    private var controlsVisible = true
    private lateinit var pal: PromoPalette

    private val rootPath: String =
        Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"
    private val trashPath: String get() = File(rootPath, ".PlumaTrash").path

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.init(this)
        PlumaDiagnostics.noteZone(L.t("Visor de imágenes"))
        try {
            // La galería llega en memoria (ListHandoff): pasar
            // 30 mil rutas por el Intent reventaba el límite
            // Binder y cerraba Pluma al abrir (v0.2.8). Los
            // extras quedan solo como respaldo de listas chicas.
            val handoff = ListHandoff.take("images")
            paths = (handoff?.first
                ?: intent.getStringArrayListExtra("paths")
                ?: arrayListOf()).toMutableList()
            names = (handoff?.second
                ?: intent.getStringArrayListExtra("names")
                ?: arrayListOf()).toMutableList()
            index = intent.getIntExtra("index", 0)
                .coerceIn(0, max(0, paths.size - 1))
            if (paths.isEmpty()) { finish(); return }
            buildUi()
            show(index)
        } catch (e: Throwable) {
            Toast.makeText(
                this, L.t("No se pudo abrir el visor de imágenes"),
                Toast.LENGTH_LONG
            ).show()
            finish()
        }
    }

    override fun finish() {
        // Al volver, la lista queda en la foto actual, aunque
        // Kevin haya avanzado deslizando (v0.3.2).
        ReturnAnchor.set(paths.getOrNull(index))
        super.finish()
    }

    override fun onDestroy() {
        try { imageView.stopAnimation() } catch (e: Throwable) { }
        bg.shutdownNow()
        super.onDestroy()
    }

    // ---------- Pantalla ----------

    private fun buildUi() {
        // Piel promo v0.3.6 en la galería: controles azul
        // marino translúcidos con turquesa sobre la foto, que
        // va oscura siempre como en cualquier visor.
        pal = promoDarkPalette()
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        imageView = ZoomImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            onTap = { toggleControls() }
            onSwipe = { dir -> show(index + dir) }
        }
        root.addView(imageView)

        progress = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            )
            visibility = View.GONE
        }
        root.addView(progress)

        // Encabezado promo: ‹ nombre, contador turquesa, favorito y menú,
        // sobre degradado marino que se funde con la foto.
        titleView = TextView(this).apply {
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        counterView = TextView(this).apply {
            textSize = 13f
            setTextColor(pal.accent)
            maxLines = 1
        }
        header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // Sólido (v0.3.7): antes se transparentaba la foto y
            // lo de detrás y el texto quedaba sin contraste.
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(8, 20, 52), Color.rgb(6, 15, 42))
            )
            setPadding(dpImg(6), dpImg(10), dpImg(10), dpImg(12))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP
            )
        }
        val statusId = resources.getIdentifier(
            "status_bar_height", "dimen", "android"
        )
        val estimatedTop = max(
            if (statusId > 0) resources.getDimensionPixelSize(statusId)
            else dpImg(24),
            dpImg(28)
        )
        header.setPadding(
            header.paddingLeft, dpImg(10) + estimatedTop,
            header.paddingRight, header.paddingBottom
        )
        header.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(WindowInsets.Type.statusBars()).top
            v.setPadding(v.paddingLeft, dpImg(10) + top, v.paddingRight, v.paddingBottom)
            insets
        }
        header.addView(iconBarButton(PromoIcon.BACK, L.t("Volver"), 28) { finish() })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            addView(titleView)
            addView(counterView)
        })
        // Favorito (v0.3.1): corazón lleno si está marcado,
        // vacío si no; tocarlo marca/desmarca y se guarda local.
        favIcon = PromoIconView(this, PromoIcon.HEART, Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(dpImg(27), dpImg(27)).apply {
                gravity = Gravity.CENTER
            }
        }
        favButton = FrameLayout(this).apply {
            contentDescription = L.t("Marcar como favorito")
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(dpImg(52), dpImg(52))
            addView(favIcon)
            setOnClickListener { toggleFavorite() }
        }
        header.addView(favButton)
        header.addView(iconBarButton(PromoIcon.MORE, L.t("Más opciones"), 27) {
            showMenu()
        })
        root.addView(header)

        // Panel inferior redondeado estilo promo, con acciones
        // de icono y etiqueta como la barra del editor.
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = promoTopPanel(
                this@ImageViewerActivity, pal, 26, Color.rgb(8, 20, 52)
            )
            // Sólido sobre la foto, sin transparentar (v0.3.7).
            setPadding(dpImg(8), dpImg(10), dpImg(8), dpImg(8))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
            )
        }
        bottomBar.setOnApplyWindowInsetsListener { v, insets ->
            val bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, dpImg(8) + bottom)
            insets
        }
        bottomBar.addView(actionButton(PromoIcon.EDIT, L.t("Editar")) { editCurrent() })
        bottomBar.addView(actionButton(PromoIcon.SHARE, L.t("Compartir")) { shareCurrent() })
        bottomBar.addView(actionButton(PromoIcon.WALLPAPER, "Fondo") { setWallpaper() })
        bottomBar.addView(actionButton(PromoIcon.ROTATE, L.t("Girar")) { rotateCurrent() })
        bottomBar.addView(actionButton(PromoIcon.INFO, L.t("Info")) { showInfo() })
        bottomBar.addView(actionButton(PromoIcon.TRASH, L.t("Borrar")) { confirmDelete() })
        root.addView(bottomBar)

        setContentView(root)
        // Fondo negro: iconos de barras claros, ya con la
        // decoración creada y por la vía segura (v0.3.11).
        applySafeSystemBars(lightBars = false)
        root.requestApplyInsets()
    }

    private fun barButton(label: String, size: Float, action: () -> Unit) =
        TextView(this).apply {
            text = label
            contentDescription = a11yLabelFor(label)
            isClickable = true
            textSize = size
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minWidth = dpImg(48); minHeight = dpImg(48)
            setOnClickListener { action() }
        }

    /** Botón de encabezado con icono dibujado de 27-28 dp (v0.3.7). */
    private fun iconBarButton(
        icon: PromoIcon, description: String, iconDp: Int,
        action: () -> Unit
    ) = FrameLayout(this).apply {
        contentDescription = description
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(dpImg(52), dpImg(52))
        addView(PromoIconView(this@ImageViewerActivity, icon, Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(
                dpImg(iconDp), dpImg(iconDp)
            ).apply { gravity = Gravity.CENTER }
        })
        setOnClickListener { action() }
    }

    /**
     * Acción del panel inferior: icono dibujado de 27 dp sobre
     * etiqueta legible, área táctil de 68 dp (v0.3.7; antes un
     * símbolo diminuto en un TextView de 13sp).
     */
    private fun actionButton(
        icon: PromoIcon, label: String, action: () -> Unit
    ) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        contentDescription = a11yLabelFor(label)
        isClickable = true
        minimumHeight = dpImg(68)
        setPadding(dpImg(2), dpImg(8), dpImg(2), dpImg(8))
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        addView(PromoIconView(this@ImageViewerActivity, icon, pal.text).apply {
            layoutParams = LinearLayout.LayoutParams(dpImg(27), dpImg(27)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        })
        addView(TextView(this@ImageViewerActivity).apply {
            text = label
            textSize = 13f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, dpImg(4), 0, 0)
        })
        setOnClickListener { action() }
    }

    private fun toggleControls() {
        controlsVisible = !controlsVisible
        val vis = if (controlsVisible) View.VISIBLE else View.GONE
        header.visibility = vis
        bottomBar.visibility = vis
    }

    // ---------- Mostrar / precargar ----------

    private fun currentItem(): Item {
        val file = File(paths[index])
        return Item(
            paths[index], names.getOrElse(index) { file.name }, false,
            if (file.exists()) file.length() else 0L,
            if (file.exists()) file.lastModified() else 0L
        )
    }

    private fun show(newIndex: Int) {
        if (paths.isEmpty()) { finish(); return }
        index = newIndex.coerceIn(0, paths.size - 1)
        val path = paths[index]
        titleView.text = names.getOrElse(index) { File(path).name }
        counterView.text = L.t("{0} de {1}", index + 1, paths.size)
        updateFavButton()
        val gen = ++generation

        val cached = synchronized(cache) { cache[path] }
        if (cached != null) {
            progress.visibility = View.GONE
            display(cached, path)
            preloadNeighbors()
            return
        }
        if (path in failed) {
            progress.visibility = View.GONE
            imageView.setImage(null, 0, 0, 0)
            showError()
            return
        }
        progress.visibility = View.VISIBLE
        imageView.setImage(null, 0, 0, 0)
        bg.execute {
            val loaded = try {
                decode(path)
            } catch (e: Throwable) {
                null
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                if (loaded != null) putCache(path, loaded)
                else failed.add(path)
                if (gen != generation) return@post
                progress.visibility = View.GONE
                if (loaded != null) {
                    display(loaded, path)
                    preloadNeighbors()
                } else {
                    showError()
                }
            }
        }
    }

    private fun updateFavButton() {
        try {
            val favs = Favorites.load(this)
            val isFav = paths.getOrNull(index) in favs
            favIcon.icon =
                if (isFav) PromoIcon.HEART_FILLED else PromoIcon.HEART
            favIcon.iconColor = if (isFav) pal.onAccent else Color.WHITE
            favButton.background =
                if (isFav) promoPill(this, pal, true) else null
            favButton.contentDescription =
                if (isFav) L.t("Quitar de favoritos") else L.t("Marcar como favorito")
        } catch (e: Throwable) {
            favIcon.icon = PromoIcon.HEART
            favIcon.iconColor = Color.WHITE
            favButton.background = null
            favButton.contentDescription = L.t("Marcar como favorito")
        }
    }

    private fun toggleFavorite() {
        try {
            val path = paths.getOrNull(index) ?: return
            val favs = Favorites.load(this)
            val nowFav = if (path in favs) {
                favs.remove(path); false
            } else {
                favs.add(path); true
            }
            Favorites.save(this, favs)
            updateFavButton()
            Toast.makeText(
                this,
                if (nowFav) L.t("Marcado como favorito")
                else L.t("Quitado de favoritos"),
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Throwable) {
            Toast.makeText(
                this, L.t("No se pudo guardar el favorito"), Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun display(loaded: LoadedImage, path: String) {
        try {
            val rotation = loaded.exifRotation + (userRotations[path] ?: 0)
            imageView.setImage(loaded.drawable, loaded.width, loaded.height, rotation)
        } catch (e: Throwable) {
            failed.add(path)
            showError()
        }
    }

    private fun preloadNeighbors() {
        for (i in listOf(index - 1, index + 1)) {
            if (i !in paths.indices) continue
            val path = paths[i]
            synchronized(cache) { if (cache.containsKey(path)) continue }
            if (path in failed) continue
            bg.execute {
                val loaded = try {
                    decode(path)
                } catch (e: Throwable) {
                    null
                }
                handler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (loaded != null) putCache(path, loaded)
                    else failed.add(path)
                }
            }
        }
    }

    private fun putCache(path: String, loaded: LoadedImage) {
        synchronized(cache) {
            cache[path] = loaded
            // Máximo 3 decodificadas; nunca tirar la que se ve.
            while (cache.size > 3) {
                val eldest = cache.keys.firstOrNull { it != paths.getOrNull(index) }
                    ?: break
                cache.remove(eldest)
            }
        }
    }

    // ---------- Decodificación (Android, con muestreo) ----------

    private fun decode(path: String): LoadedImage? {
        val file = File(path)
        if (!file.isFile || file.length() == 0L) return null
        val ext = file.extension.lowercase(Locale.US)

        // ICO (v0.3.0): parseo propio, tamaño mayor del icono.
        if (ext == "ico") {
            val (bmp, sizes) = decodeIcoBitmap(file) ?: return null
            return LoadedImage(
                BitmapDrawable(resources, bmp),
                bmp.width, bmp.height, bmp.width, bmp.height,
                0, null, null, null, null, sizes
            )
        }

        // Tamaño real sin decodificar píxeles.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var origW = bounds.outWidth
        var origH = bounds.outHeight

        // Muestreo: la pantalla no necesita más que ~2048 px por
        // lado ni más de ~6 megapíxeles en memoria.
        val maxDim = 2048
        var sample = 1
        if (origW > 0 && origH > 0) {
            while (max(origW, origH) / (sample * 2) >= maxDim) sample *= 2
            while ((origW / sample).toLong() * (origH / sample) > 6_000_000L) {
                sample *= 2
            }
        }

        var drawable: Drawable? = null
        // GIF/WebP pueden venir animados: ImageDecoder los anima.
        if (ext == "gif" || ext == "webp") {
            drawable = try {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    if (origW <= 0) {
                        origW = info.size.width
                        origH = info.size.height
                    }
                    if (sample > 1) decoder.setTargetSampleSize(sample)
                }
            } catch (e: Throwable) {
                null
            }
        }
        if (drawable == null) {
            val bmp = BitmapFactory.decodeFile(
                path, BitmapFactory.Options().apply { inSampleSize = sample }
            )
            if (bmp != null) {
                drawable = BitmapDrawable(resources, bmp)
            } else {
                // Último intento con ImageDecoder (HEIC/AVIF según
                // el teléfono); si Android no puede, error claro.
                drawable = try {
                    val source = ImageDecoder.createSource(file)
                    ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                        if (origW <= 0) {
                            origW = info.size.width
                            origH = info.size.height
                        }
                        if (sample > 1) decoder.setTargetSampleSize(sample)
                    }
                } catch (e: Throwable) {
                    null
                }
            }
        }
        val d = drawable ?: return null
        val w = if (d.intrinsicWidth > 0) d.intrinsicWidth
            else (d as? BitmapDrawable)?.bitmap?.width ?: 0
        val h = if (d.intrinsicHeight > 0) d.intrinsicHeight
            else (d as? BitmapDrawable)?.bitmap?.height ?: 0
        if (w <= 0 || h <= 0) return null
        if (origW <= 0) origW = w
        if (origH <= 0) origH = h

        // EXIF: orientación, cámara, fecha y ubicación si la trae.
        var rotation = 0
        var camera: String? = null
        var captured: String? = null
        var lat: Double? = null
        var lon: Double? = null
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
            val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim()
            val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
            camera = listOfNotNull(make, model)
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .ifEmpty { null }
            captured = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            val latLong = FloatArray(2)
            if (exif.getLatLong(latLong)) {
                lat = latLong[0].toDouble()
                lon = latLong[1].toDouble()
            }
        } catch (e: Throwable) {
            // Sin EXIF no pasa nada: la foto se ve igual.
        }

        return LoadedImage(
            d, w, h, origW, origH, rotation, camera, captured, lat, lon
        )
    }

    // ---------- Acciones ----------

    private fun showMenu() {
        val options = listOf<Pair<String, () -> Unit>>(
            L.t("Editar aquí") to { editCurrent() },
            L.t("Compartir") to { shareCurrent() },
            L.t("Poner de fondo de pantalla") to { setWallpaper() },
            L.t("Girar") to { rotateCurrent() },
            L.t("Información") to { showInfo() },
            L.t("Abrir con otra app") to { openFile(this, currentItem()) },
            L.t("Borrar (a la papelera)") to { confirmDelete() }
        )
        showPlumaMenu(
            title = names.getOrElse(index) { L.t("Imagen") },
            fallbackIcon = PromoIcon.ALBUM,
            options = options
        )
    }

    /** Editor de imágenes (v0.2.9): recorte, pluma,
     *  difuminar/pixelar; guarda siempre una copia nueva. */
    private fun editCurrent() {
        val item = currentItem()
        if (item.extension == "ico") {
            Toast.makeText(
                this,
                L.t("Los iconos .ico no se editan en Pluma; ") +
                    L.t("ábrelo con otra app si necesitas cambiarlo"),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val intent = Intent(this, ImageEditorActivity::class.java).apply {
            putExtra("path", item.path)
            putExtra("name", item.name)
        }
        try {
            startActivity(intent)
        } catch (e: Throwable) {
            Toast.makeText(
                this, L.t("No se pudo abrir el editor de imágenes"),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun shareCurrent() {
        shareFiles(this, listOf(currentItem()))
    }

    private fun setWallpaper() {
        val item = currentItem()
        val uri = PlumaProvider.uriFor(item.file)
        val intent = Intent(Intent.ACTION_ATTACH_DATA).apply {
            setDataAndType(uri, mimeOf(item.name))
            putExtra("mimeType", mimeOf(item.name))
            addCategory(Intent.CATEGORY_DEFAULT)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(
                Intent.createChooser(intent, L.t("Poner de fondo con…"))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Throwable) {
            Toast.makeText(
                this, L.t("No se pudo abrir el selector de fondo de pantalla"),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun rotateCurrent() {
        val path = paths[index]
        val next = ((userRotations[path] ?: 0) + 90) % 360
        userRotations[path] = next
        val loaded = synchronized(cache) { cache[path] }
        if (loaded != null) display(loaded, path)
        else imageView.rotationDeg += 90
    }

    private fun showInfo() {
        val item = currentItem()
        val loaded = synchronized(cache) { cache[paths[index]] }
        val message = StringBuilder()
        if (loaded != null) {
            val rotated = loaded.exifRotation == 90 || loaded.exifRotation == 270
            val w = if (rotated) loaded.originalHeight else loaded.originalWidth
            val h = if (rotated) loaded.originalWidth else loaded.originalHeight
            message.append(L.t("Dimensiones: {0} × {1} px\n", w, h))
        }
        message.append(L.t("Tamaño: {0}\n", humanSize(item.sizeBytes)))
        message.append(L.t("Modificado: {0}", humanDate(item.modifiedMs)))
        loaded?.icoSizes?.let { sizes ->
            message.append(
                L.t("\nTamaños en el icono: ") +
                    sizes.joinToString(", ") { "${it.first}×${it.second}" }
            )
        }
        loaded?.capturedAt?.let { message.append(L.t("\nCapturada: {0}", it)) }
        loaded?.camera?.let { message.append(L.t("\nCámara: {0}", it)) }
        if (loaded?.latitude != null && loaded.longitude != null) {
            message.append(
                L.t("\nUbicación: ") +
                    String.format(Locale.US, "%.6f, %.6f",
                        loaded.latitude, loaded.longitude)
            )
        }
        message.append(L.t("\n\nRuta: {0}", item.path))
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setMessage(message.toString())
            .setPositiveButton(L.t("Cerrar"), null)
            .setNeutralButton(L.t("Compartir")) { _, _ -> shareCurrent() }
            .show()
    }

    private fun confirmDelete() {
        val item = currentItem()
        AlertDialog.Builder(this)
            .setTitle(L.t("¿Borrar esta imagen?"))
            .setMessage(
                L.t("«{0}» se moverá a la papelera de Pluma Files. ", item.name) +
                    L.t("Desde ahí puedes restaurarla.")
            )
            .setNegativeButton(L.t("Cancelar"), null)
            .setPositiveButton(L.t("Borrar")) { _, _ -> deleteCurrent() }
            .show()
    }

    private fun deleteCurrent() {
        val path = paths[index]
        val name = names.getOrElse(index) { File(path).name }
        progress.visibility = View.VISIBLE
        bg.execute {
            val result = try {
                trashItems(listOf(path), trashPath)
            } catch (e: Throwable) {
                null
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                progress.visibility = View.GONE
                if (result == null || result.records.isEmpty()) {
                    Toast.makeText(
                        this, L.t("No se pudo mover a la papelera"),
                        Toast.LENGTH_LONG
                    ).show()
                    return@post
                }
                // Índice de la papelera, igual que en MainActivity,
                // para poder restaurar a su carpeta original.
                try {
                    val indexFile = File(filesDir, "papelera-indice.json")
                    val indexJson = if (indexFile.exists()) {
                        JSONObject(indexFile.readText())
                    } else JSONObject()
                    result.records.forEach { record ->
                        indexJson.put(
                            File(record.trashedPath).name,
                            JSONObject().apply {
                                put("original", record.originalPath)
                                put("deletedAt", System.currentTimeMillis())
                            }
                        )
                    }
                    indexFile.writeText(indexJson.toString())
                } catch (e: Throwable) {
                    // Sin índice se restaura a Descargas; no bloquear.
                }
                synchronized(cache) { cache.remove(path) }
                failed.remove(path)
                paths.removeAt(index)
                if (index < names.size) names.removeAt(index)
                Toast.makeText(
                    this, L.t("«{0}» en la papelera", name), Toast.LENGTH_SHORT
                ).show()
                if (paths.isEmpty()) {
                    finish()
                } else {
                    // Pasar a la siguiente (o a la anterior si era
                    // la última de la lista).
                    show(min(index, paths.size - 1))
                }
            }
        }
    }

    private fun showError() {
        if (isFinishing || isDestroyed) return
        val item = currentItem()
        val builder = AlertDialog.Builder(this)
            .setTitle(item.name)
            .setMessage(
                L.t("Pluma Files no pudo mostrar esta imagen. Puede ser ") +
                    L.t("un formato que este teléfono no decodifica o un ") +
                    L.t("archivo dañado.")
            )
            .setPositiveButton(L.t("Abrir con otra app")) { _, _ ->
                openFile(this, item)
            }
            .setNegativeButton(L.t("Cerrar")) { _, _ -> finish() }
        if (paths.size > 1) {
            builder.setNeutralButton(L.t("Siguiente")) { _, _ ->
                show(if (index < paths.size - 1) index + 1 else index - 1)
            }
        }
        builder.show()
    }
}
