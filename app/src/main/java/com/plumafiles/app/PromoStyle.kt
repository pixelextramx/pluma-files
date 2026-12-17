package com.plumafiles.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.view.animation.DecelerateInterpolator
import android.graphics.Typeface
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/**
 * Piel «promo» (v0.3.6): el estilo de las imágenes
 * promocionales que le gustaron a Kevin — azul marino oscuro,
 * acentos turquesa/cian, controles grandes y redondeados —
 * traído a los reproductores y al editor con dibujos de código
 * Android (degradados y esquinas), sin librerías ni imágenes.
 *
 * Tema: respeta claro/oscuro/sistema de la app. En oscuro es
 * el azul marino de la promo; en claro, la misma piel en
 * versión clara (fondo casi blanco azulado, paneles blancos,
 * acento turquesa más oscuro para que se lea). El reproductor
 * de video va siempre oscuro sobre el video, como cualquier
 * reproductor; el lienzo del editor también, para juzgar la
 * foto sin distracciones.
 */
data class PromoPalette(
    val dark: Boolean,
    val bgTop: Int,
    val bgBottom: Int,
    val panel: Int,
    val panelStroke: Int,
    val text: Int,
    val muted: Int,
    val accent: Int,
    val accent2: Int,
    val onAccent: Int
)

/** Paleta según el tema elegido en la app (0 sistema, 1 claro, 2 oscuro). */
fun promoPalette(context: Context): PromoPalette {
    val prefs = context.getSharedPreferences("pluma", Context.MODE_PRIVATE)
    val mode = prefs.getInt("theme", 0)
    val systemDark = (context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val dark = mode == 2 || (mode == 0 && systemDark)
    return if (dark) PromoPalette(
        dark = true,
        bgTop = Color.rgb(10, 22, 58),       // azul marino promo
        bgBottom = Color.rgb(4, 10, 32),
        panel = Color.rgb(13, 30, 68),
        panelStroke = Color.rgb(28, 68, 110),
        text = Color.WHITE,
        muted = Color.rgb(148, 184, 224),
        accent = Color.rgb(45, 212, 191),    // turquesa
        accent2 = Color.rgb(37, 99, 235),    // azul del degradado
        onAccent = Color.WHITE
    ) else PromoPalette(
        dark = false,
        bgTop = Color.rgb(238, 246, 255),
        bgBottom = Color.rgb(219, 234, 254),
        panel = Color.WHITE,
        panelStroke = Color.rgb(191, 219, 254),
        text = Color.rgb(15, 23, 52),
        muted = Color.rgb(71, 96, 140),
        accent = Color.rgb(13, 148, 136),
        accent2 = Color.rgb(37, 99, 235),
        onAccent = Color.WHITE
    )
}

/** Paleta oscura fija para controles sobre video/foto. */
fun promoDarkPalette(): PromoPalette = PromoPalette(
    dark = true,
    bgTop = Color.rgb(10, 22, 58),
    bgBottom = Color.rgb(4, 10, 32),
    panel = Color.argb(205, 8, 20, 52),
    panelStroke = Color.argb(120, 45, 212, 191),
    text = Color.WHITE,
    muted = Color.rgb(148, 184, 224),
    accent = Color.rgb(45, 212, 191),
    accent2 = Color.rgb(37, 99, 235),
    onAccent = Color.WHITE
)

/**
 * Controlador de barras solo si la ventana ya tiene decoración.
 *
 * En el Motorola de Kevin, pedir `window.insetsController`
 * antes de `setContentView` no devuelve null: PhoneWindow
 * intenta usar una DecorView todavía inexistente y lanza
 * NullPointerException (diagnóstico v0.3.10, MusicActivity).
 * `peekDecorView()` permite comprobarlo sin crear la
 * decoración antes de tiempo; cualquier fallo se convierte
 * en null para que la pantalla siga abriendo.
 */
fun Activity.safeInsetsController(): WindowInsetsController? =
    try {
        if (window.peekDecorView() == null) null
        else window.insetsController
    } catch (e: Throwable) {
        recordPlumaDiagnostic(this, L.t("barras del sistema"), e)
        null
    }

/**
 * Aplica iconos claros u oscuros en las barras del sistema
 * después de que la decoración exista. Debe llamarse tras
 * `setContentView`; aun así se programa con `decorView.post`
 * y no hace nada si todavía no hay decoración, en vez de
 * tocar `window.insetsController` demasiado pronto.
 */
fun Activity.applySystemBarsAppearanceSafely(lightBars: Boolean) {
    val mask =
        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    applySystemBarsAppearanceSafely(
        appearance = if (lightBars) mask else 0,
        mask = mask
    )
}

/** Igual que arriba, conservando la máscara exacta pedida. */
fun Activity.applySystemBarsAppearanceSafely(
    appearance: Int,
    mask: Int
) {
    val decor = try {
        window.peekDecorView()
    } catch (e: Throwable) {
        recordPlumaDiagnostic(this, L.t("barras del sistema"), e)
        null
    } ?: return
    decor.post {
        try {
            safeInsetsController()?.setSystemBarsAppearance(
                appearance,
                mask
            )
        } catch (e: Throwable) {
            recordPlumaDiagnostic(this, L.t("barras del sistema"), e)
        }
    }
}

private fun Context.promoDp(v: Int) =
    (v * resources.displayMetrics.density).toInt()

/** Fondo degradado vertical azul marino (o claro) de la promo. */
fun promoBackground(context: Context, pal: PromoPalette): GradientDrawable =
    GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(pal.bgTop, pal.bgBottom)
    )

/** Panel redondeado con borde fino turquesa apagado. */
fun promoPanel(
    context: Context, pal: PromoPalette,
    radiusDp: Int = 20, fill: Int = pal.panel
): GradientDrawable = GradientDrawable().apply {
    cornerRadius = context.promoDp(radiusDp).toFloat()
    setColor(fill)
    setStroke(context.promoDp(1).coerceAtLeast(1), pal.panelStroke)
}

/** Panel redondeado solo arriba (barra inferior del editor/video). */
fun promoTopPanel(
    context: Context, pal: PromoPalette, radiusDp: Int = 24,
    fill: Int = pal.panel
): GradientDrawable {
    val r = context.promoDp(radiusDp).toFloat()
    return GradientDrawable().apply {
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        setColor(fill)
        setStroke(context.promoDp(1).coerceAtLeast(1), pal.panelStroke)
    }
}

/** Círculo con degradado turquesa→azul: el play/pausa de la promo. */
fun promoPlayCircle(pal: PromoPalette): GradientDrawable =
    GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(pal.accent, pal.accent2)
    ).apply { shape = GradientDrawable.OVAL }

/** Pastilla (chip) seleccionada con degradado o apagada con borde. */
fun promoPill(
    context: Context, pal: PromoPalette, selected: Boolean
): GradientDrawable = if (selected) {
    GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(pal.accent, pal.accent2)
    ).apply { cornerRadius = context.promoDp(999).toFloat() }
} else {
    GradientDrawable().apply {
        cornerRadius = context.promoDp(999).toFloat()
        setColor(Color.TRANSPARENT)
        setStroke(context.promoDp(1).coerceAtLeast(1), pal.panelStroke)
    }
}

/**
 * Barra de progreso promo de verdad (v0.3.7): pista gruesa
 * redondeada, parte reproducida con degradado turquesa→azul y
 * pulgar blanco grande con anillo turquesa. Antes solo se
 * teñía la SeekBar por defecto y en el teléfono se veía una
 * línea fina gris casi invisible.
 */
/** Diámetro del pulgar del progreso, en dp. */
const val PROMO_THUMB_DIAMETER_DP = 22

/** Grosor del anillo turquesa del pulgar, en dp. */
const val PROMO_THUMB_STROKE_DP = 3

/** Radio del pulgar en píxeles para una densidad dada. */
fun promoSeekBarThumbRadiusPx(density: Float): Int =
    kotlin.math.ceil(PROMO_THUMB_DIAMETER_DP / 2f * density).toInt()

/**
 * Padding horizontal del progreso en píxeles: radio del
 * pulgar (11 dp) + anillo (3 dp) + 1 dp de respiro = 15 dp.
 * Con eso el centro del pulgar en 0% cae en el inicio de la
 * pista y su borde izquierdo queda 4 dp dentro de la vista,
 * sin tocar el borde del contenedor. Cuenta comprobada en
 * las pruebas Kotlin para varias densidades (v0.3.12).
 */
fun promoSeekBarPaddingPx(density: Float): Int =
    kotlin.math.ceil(
        (PROMO_THUMB_DIAMETER_DP / 2f + PROMO_THUMB_STROKE_DP + 1f) *
            density
    ).toInt()

fun promoSeekBar(bar: SeekBar, pal: PromoPalette) {
    // v0.3.12: padding horizontal real dentro del contenedor,
    // sin márgenes negativos. En v0.3.11 las pantallas
    // compensaban el respiro sacando la barra 12 dp hacia el
    // padding del contenedor y el padre la recortaba justo en
    // el inicio de la pista: en la captura de Kevin el pulgar
    // en 0:00 seguía cortado a la mitad. Ahora la barra vive
    // entera dentro de su contenedor, alineada con título y
    // tiempos, y el padding interno (radio + anillo + 1 dp)
    // deja el pulgar completo en 0% y 100%.
    val density = bar.context.resources.displayMetrics.density
    val padding = promoSeekBarPaddingPx(density)
    bar.setPadding(padding, 0, padding, 0)
    bar.thumbOffset = promoSeekBarThumbRadiusPx(density)
    bar.splitTrack = false
    // v0.3.10: si la pista dibujada falla en este teléfono,
    // se cae al tinte simple de v0.3.6 y queda diagnóstico,
    // en vez de tumbar la pantalla entera del reproductor.
    try {
        promoSeekBarLayers(bar, pal)
    } catch (e: Throwable) {
        recordPlumaDiagnostic(bar.context, L.t("progreso del reproductor"), e)
        try {
            bar.progressDrawable = null
            bar.thumb = null
            bar.progressTintList =
                android.content.res.ColorStateList.valueOf(pal.accent)
            bar.progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(
                    if (pal.dark) Color.argb(90, 148, 184, 224)
                    else Color.argb(70, 71, 96, 140)
                )
            bar.thumbTintList =
                android.content.res.ColorStateList.valueOf(Color.WHITE)
        } catch (ignored: Throwable) {
            // Ni el tinte: la barra por defecto sigue usable.
        }
    }
}

private fun promoSeekBarLayers(bar: SeekBar, pal: PromoPalette) {
    val ctx = bar.context
    bar.progressDrawable = PromoProgressDrawable(ctx, pal)
    bar.thumb = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.WHITE)
        setStroke(
            ctx.promoDp(PROMO_THUMB_STROKE_DP).coerceAtLeast(2),
            pal.accent
        )
        setSize(
            ctx.promoDp(PROMO_THUMB_DIAMETER_DP),
            ctx.promoDp(PROMO_THUMB_DIAMETER_DP)
        )
    }
    bar.thumbTintList = null
    bar.progressTintList = null
    bar.progressBackgroundTintList = null
    bar.minHeight = ctx.promoDp(37)
}

/**
 * Pista del progreso dibujada a mano (v0.3.11). Con capas y
 * ClipDrawable, al primer segundo la parte reproducida era
 * de un píxel y quedaba tapada bajo el pulgar: no se veía
 * turquesa hasta avanzar un buen tramo. Aquí, en cuanto hay
 * algo reproducido, el tramo turquesa mide al menos el alto
 * de la pista, visible desde el inicio y al arrastrar; en
 * 100% llega justo al final de la pista.
 */
private class PromoProgressDrawable(
    context: Context,
    private val pal: PromoPalette
) : android.graphics.drawable.Drawable() {

    private val trackHeight = context.promoDp(7).toFloat()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shaderWidth = -1
    private var playedShader: android.graphics.Shader? = null

    override fun onLevelChange(level: Int): Boolean {
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val top = b.exactCenterY() - trackHeight / 2f
        val bottom = b.exactCenterY() + trackHeight / 2f
        val radius = trackHeight / 2f

        paint.shader = null
        paint.color =
            if (pal.dark) Color.argb(115, 148, 184, 224)
            else Color.argb(90, 71, 96, 140)
        canvas.drawRoundRect(
            RectF(b.left.toFloat(), top, b.right.toFloat(), bottom),
            radius, radius, paint
        )

        val fraction = (level / 10000f).coerceIn(0f, 1f)
        if (fraction <= 0f) return
        if (shaderWidth != b.width()) {
            shaderWidth = b.width()
            playedShader = android.graphics.LinearGradient(
                b.left.toFloat(), 0f, b.right.toFloat(), 0f,
                pal.accent, pal.accent2,
                android.graphics.Shader.TileMode.CLAMP
            )
        }
        paint.shader = playedShader
        val playedWidth = maxOf(
            trackHeight,
            b.width() * fraction
        ).coerceAtMost(b.width().toFloat())
        canvas.drawRoundRect(
            RectF(
                b.left.toFloat(), top,
                b.left + playedWidth, bottom
            ),
            radius, radius, paint
        )
        paint.shader = null
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(
        colorFilter: android.graphics.ColorFilter?
    ) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int =
        android.graphics.PixelFormat.TRANSLUCENT
}

/** Iconos de transporte dibujados por código (v0.3.7). */
enum class PromoIcon {
    PLAY, PAUSE, NEXT, PREVIOUS, SHUFFLE, REPEAT, REPEAT_ONE,
    CLOSE, BACK, MUSIC,
    // Galería y editor (v0.3.7): antes símbolos diminutos o emoji.
    HEART, HEART_FILLED, MORE, EDIT, SHARE, WALLPAPER, ROTATE,
    INFO, TRASH, CROP, PEN, BLUR, PIXEL, UNDO, REDO,
    // Lírica y cola del reproductor de música (v0.3.12).
    LYRICS, LIST,
    // Sin emoticones en acciones (v0.3.16, pedido de Kevin):
    // todo icono de la app se dibuja aquí o es texto claro.
    SEARCH, FOLDER, FILM, DOC, DOWNLOAD, PACKAGE, CLOCK, EXPAND,
    COPY, MAP, PHONE, SUN, MOON, GRID, SORT, PLUS, REFRESH,
    CHECK, LOCK, HEADPHONES, SUBTITLES, FULLSCREEN, ARCHIVE,
    TABLE, PRESENTATION, ALBUM, WARNING, UP, DOWN,
    // Ajustes y respaldo (v0.3.18).
    SETTINGS, EYE,
    // Ecualizador (v0.3.26).
    EQUALIZER,
    // Salida de audio (v0.3.40).
    BLUETOOTH, SPEAKER,
    // Etiquetas de colores (v1.0.6).
    TAG
}

/**
 * Icono vectorial propio, sin emoticones: en el Motorola de
 * Kevin los símbolos de transporte se pintaban en cuadrito
 * gris. Se dibuja
 * en una rejilla de 24 unidades y escala al tamaño de la vista.
 */
class PromoIconView(
    context: Context,
    icon: PromoIcon,
    color: Int
) : View(context) {
    var icon: PromoIcon = icon
        set(value) { field = value; invalidate() }
    var iconColor: Int = color
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val unit = minOf(width, height) / 24f
        if (unit <= 0f) return
        // v0.3.9: un icono que falle al dibujarse no cierra Pluma.
        try {
            drawIcon(canvas, unit)
        } catch (e: Throwable) {
            // Queda el hueco; el botón sigue tocable y etiquetado.
        }
    }

    private fun drawIcon(canvas: Canvas, unit: Float) {
        canvas.save()
        canvas.translate(
            (width - unit * 24f) / 2f,
            (height - unit * 24f) / 2f
        )
        canvas.scale(unit, unit)
        fill.color = iconColor
        stroke.color = iconColor
        stroke.strokeWidth = 2.1f
        when (icon) {
            PromoIcon.PLAY -> canvas.drawPath(Path().apply {
                moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close()
            }, fill)
            PromoIcon.PAUSE -> {
                canvas.drawRoundRect(RectF(6.5f, 5f, 10.2f, 19f), 1.2f, 1.2f, fill)
                canvas.drawRoundRect(RectF(13.8f, 5f, 17.5f, 19f), 1.2f, 1.2f, fill)
            }
            PromoIcon.NEXT -> {
                canvas.drawPath(Path().apply {
                    moveTo(5f, 5.5f); lineTo(15f, 12f); lineTo(5f, 18.5f); close()
                }, fill)
                canvas.drawRoundRect(RectF(16.5f, 5f, 19.2f, 19f), 1f, 1f, fill)
            }
            PromoIcon.PREVIOUS -> {
                canvas.drawPath(Path().apply {
                    moveTo(19f, 5.5f); lineTo(9f, 12f); lineTo(19f, 18.5f); close()
                }, fill)
                canvas.drawRoundRect(RectF(4.8f, 5f, 7.5f, 19f), 1f, 1f, fill)
            }
            PromoIcon.SHUFFLE -> {
                // Dos flechas que se cruzan.
                canvas.drawPath(Path().apply {
                    moveTo(3.5f, 7f); cubicTo(9f, 7f, 13f, 17f, 18.5f, 17f)
                }, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(3.5f, 17f); cubicTo(9f, 17f, 13f, 7f, 18.5f, 7f)
                }, stroke)
                arrowHead(canvas, 18.5f, 7f)
                arrowHead(canvas, 18.5f, 17f)
            }
            PromoIcon.REPEAT, PromoIcon.REPEAT_ONE -> {
                canvas.drawPath(Path().apply {
                    moveTo(6f, 9f); lineTo(6f, 7.5f)
                    quadTo(6f, 5.5f, 8f, 5.5f)
                    lineTo(17f, 5.5f)
                }, stroke)
                arrowHead(canvas, 17.5f, 5.5f)
                canvas.drawPath(Path().apply {
                    moveTo(18f, 15f); lineTo(18f, 16.5f)
                    quadTo(18f, 18.5f, 16f, 18.5f)
                    lineTo(7f, 18.5f)
                }, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(9.5f, 15.8f); lineTo(6.5f, 18.5f); lineTo(9.5f, 21.2f)
                }, stroke)
                if (icon == PromoIcon.REPEAT_ONE) {
                    stroke.strokeWidth = 1.7f
                    canvas.drawPath(Path().apply {
                        moveTo(10.8f, 10f); lineTo(12.4f, 9f); lineTo(12.4f, 15f)
                    }, stroke)
                }
            }
            PromoIcon.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, stroke)
                canvas.drawLine(18f, 6f, 6f, 18f, stroke)
            }
            PromoIcon.BACK -> {
                stroke.strokeWidth = 2.6f
                canvas.drawPath(Path().apply {
                    moveTo(15.5f, 4.5f); lineTo(8f, 12f); lineTo(15.5f, 19.5f)
                }, stroke)
            }
            PromoIcon.MUSIC -> {
                stroke.strokeWidth = 2f
                canvas.drawPath(Path().apply {
                    moveTo(9f, 18f); lineTo(9f, 5.5f)
                    lineTo(19f, 3.8f); lineTo(19f, 16f)
                }, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(9f, 8.5f); lineTo(19f, 6.8f)
                }, stroke)
                canvas.drawOval(RectF(4.2f, 15.8f, 9.4f, 19.8f), fill)
                canvas.drawOval(RectF(14.2f, 13.8f, 19.4f, 17.8f), fill)
            }

            PromoIcon.HEART, PromoIcon.HEART_FILLED -> {
                val heart = Path().apply {
                    moveTo(12f, 20.5f)
                    cubicTo(5f, 15.5f, 3.5f, 11.5f, 3.5f, 8.2f)
                    cubicTo(3.5f, 5.4f, 5.6f, 3.5f, 8.2f, 3.5f)
                    cubicTo(10f, 3.5f, 11.4f, 4.4f, 12f, 5.6f)
                    cubicTo(12.6f, 4.4f, 14f, 3.5f, 15.8f, 3.5f)
                    cubicTo(18.4f, 3.5f, 20.5f, 5.4f, 20.5f, 8.2f)
                    cubicTo(20.5f, 11.5f, 19f, 15.5f, 12f, 20.5f)
                    close()
                }
                if (icon == PromoIcon.HEART_FILLED) canvas.drawPath(heart, fill)
                else canvas.drawPath(heart, stroke)
            }
            PromoIcon.MORE -> {
                canvas.drawCircle(12f, 5f, 1.9f, fill)
                canvas.drawCircle(12f, 12f, 1.9f, fill)
                canvas.drawCircle(12f, 19f, 1.9f, fill)
            }
            PromoIcon.EDIT, PromoIcon.PEN -> {
                canvas.drawPath(Path().apply {
                    moveTo(4.5f, 19.5f); lineTo(5.6f, 15.2f)
                    lineTo(16.8f, 4f); lineTo(20f, 7.2f)
                    lineTo(8.8f, 18.4f); close()
                }, stroke)
                canvas.drawLine(14.8f, 6f, 18f, 9.2f, stroke)
            }
            PromoIcon.SHARE -> {
                canvas.drawPath(Path().apply {
                    moveTo(12f, 15f); lineTo(12f, 3.5f)
                    moveTo(7.5f, 7.5f); lineTo(12f, 3f); lineTo(16.5f, 7.5f)
                }, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(5f, 12f); lineTo(5f, 19f)
                    quadTo(5f, 20.5f, 6.5f, 20.5f)
                    lineTo(17.5f, 20.5f)
                    quadTo(19f, 20.5f, 19f, 19f)
                    lineTo(19f, 12f)
                }, stroke)
            }
            PromoIcon.WALLPAPER -> {
                canvas.drawRoundRect(RectF(3.5f, 5f, 20.5f, 19f), 2f, 2f, stroke)
                canvas.drawCircle(8.5f, 9.5f, 1.7f, fill)
                canvas.drawPath(Path().apply {
                    moveTo(4.5f, 18f); lineTo(10f, 12.5f)
                    lineTo(13.5f, 15.5f); lineTo(16f, 13f); lineTo(19.5f, 18f)
                }, stroke)
            }
            PromoIcon.INFO -> {
                canvas.drawCircle(12f, 12f, 8.8f, stroke)
                canvas.drawCircle(12f, 8f, 1.5f, fill)
                stroke.strokeWidth = 2.4f
                canvas.drawLine(12f, 11.5f, 12f, 16.5f, stroke)
            }
            PromoIcon.TRASH -> {
                canvas.drawPath(Path().apply {
                    moveTo(4f, 6.5f); lineTo(20f, 6.5f)
                    moveTo(9.5f, 6.5f); lineTo(9.5f, 4.5f)
                    quadTo(9.5f, 3.5f, 10.5f, 3.5f)
                    lineTo(13.5f, 3.5f)
                    quadTo(14.5f, 3.5f, 14.5f, 4.5f)
                    lineTo(14.5f, 6.5f)
                }, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(6f, 6.5f); lineTo(7f, 19f)
                    quadTo(7.1f, 20.5f, 8.6f, 20.5f)
                    lineTo(15.4f, 20.5f)
                    quadTo(16.9f, 20.5f, 17f, 19f)
                    lineTo(18f, 6.5f)
                }, stroke)
                canvas.drawLine(10f, 10.5f, 10.3f, 17f, stroke)
                canvas.drawLine(14f, 10.5f, 13.7f, 17f, stroke)
            }
            PromoIcon.CROP -> {
                canvas.drawPath(Path().apply {
                    moveTo(7f, 3.5f); lineTo(7f, 17f); lineTo(20.5f, 17f)
                    moveTo(3.5f, 7f); lineTo(17f, 7f); lineTo(17f, 20.5f)
                }, stroke)
            }
            PromoIcon.BLUR -> {
                canvas.drawCircle(12f, 12f, 8.5f, stroke)
                canvas.save()
                canvas.clipRect(RectF(12f, 3.5f, 20.5f, 20.5f))
                canvas.drawCircle(12f, 12f, 8.5f, fill)
                canvas.restore()
            }
            PromoIcon.PIXEL -> {
                val cells = listOf(
                    4f to 4f, 12f to 4f, 8f to 8f, 16f to 8f,
                    4f to 12f, 12f to 12f, 8f to 16f, 16f to 16f
                )
                for ((x, y) in cells) {
                    canvas.drawRect(RectF(x, y, x + 4f, y + 4f), fill)
                }
                canvas.drawRect(RectF(8f, 4f, 12f, 8f), stroke)
                canvas.drawRect(RectF(16f, 12f, 20f, 16f), stroke)
            }
            PromoIcon.LYRICS -> {
                // Letra de la canción (v0.3.27): renglones de
                // texto con una nota musical, sin micrófono.
                canvas.drawLine(4f, 6f, 14.5f, 6f, stroke)
                canvas.drawLine(4f, 10.5f, 14.5f, 10.5f, stroke)
                canvas.drawLine(4f, 15f, 10.5f, 15f, stroke)
                // Nota: tallo, bandera y cabeza.
                canvas.drawLine(19f, 7f, 19f, 17.5f, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(19f, 7f)
                    cubicTo(20.5f, 7.8f, 20.8f, 9.6f, 20.2f, 11.4f)
                    cubicTo(19.8f, 10.2f, 19.4f, 9.6f, 19f, 9.4f)
                }, stroke)
                canvas.save()
                canvas.rotate(-18f, 16.4f, 18.4f)
                canvas.drawOval(RectF(13.6f, 16.6f, 19.2f, 20.2f), fill)
                canvas.restore()
            }
            PromoIcon.LIST -> {
                // Lista de reproducción: puntos y líneas.
                for (y in listOf(6f, 12f, 18f)) {
                    canvas.drawCircle(5f, y, 1.7f, fill)
                    canvas.drawLine(9.5f, y, 20f, y, stroke)
                }
            }

            PromoIcon.SEARCH -> {
                canvas.drawCircle(10.5f, 10.5f, 6.5f, stroke)
                canvas.drawLine(15.5f, 15.5f, 20.5f, 20.5f, stroke)
            }
            PromoIcon.FOLDER -> {
                canvas.drawPath(Path().apply {
                    moveTo(3.5f, 7f); lineTo(9.5f, 7f); lineTo(11.5f, 9.5f)
                    lineTo(20.5f, 9.5f); lineTo(20.5f, 18f)
                    quadTo(20.5f, 19.5f, 19f, 19.5f)
                    lineTo(5f, 19.5f)
                    quadTo(3.5f, 19.5f, 3.5f, 18f); close()
                }, stroke)
            }
            PromoIcon.FILM -> {
                canvas.drawRoundRect(RectF(3.5f, 5f, 20.5f, 19f), 2f, 2f, stroke)
                canvas.drawLine(8f, 5f, 8f, 19f, stroke)
                canvas.drawLine(16f, 5f, 16f, 19f, stroke)
                canvas.drawLine(3.5f, 9.5f, 8f, 9.5f, stroke)
                canvas.drawLine(3.5f, 14.5f, 8f, 14.5f, stroke)
                canvas.drawLine(16f, 9.5f, 20.5f, 9.5f, stroke)
                canvas.drawLine(16f, 14.5f, 20.5f, 14.5f, stroke)
            }
            PromoIcon.DOC -> {
                canvas.drawPath(Path().apply {
                    moveTo(6f, 3.5f); lineTo(14f, 3.5f); lineTo(18f, 7.5f)
                    lineTo(18f, 20.5f); lineTo(6f, 20.5f); close()
                    moveTo(14f, 3.5f); lineTo(14f, 7.5f); lineTo(18f, 7.5f)
                }, stroke)
                canvas.drawLine(9f, 12f, 15f, 12f, stroke)
                canvas.drawLine(9f, 15.5f, 15f, 15.5f, stroke)
            }
            PromoIcon.DOWNLOAD -> {
                canvas.drawPath(Path().apply {
                    moveTo(12f, 4f); lineTo(12f, 15f)
                    moveTo(7f, 10.5f); lineTo(12f, 15.5f); lineTo(17f, 10.5f)
                    moveTo(4.5f, 19.5f); lineTo(19.5f, 19.5f)
                }, stroke)
            }
            PromoIcon.PACKAGE -> {
                canvas.drawPath(Path().apply {
                    moveTo(12f, 3.5f); lineTo(20f, 7.5f); lineTo(20f, 16.5f)
                    lineTo(12f, 20.5f); lineTo(4f, 16.5f); lineTo(4f, 7.5f); close()
                    moveTo(4f, 7.5f); lineTo(12f, 11.5f); lineTo(20f, 7.5f)
                    moveTo(12f, 11.5f); lineTo(12f, 20.5f)
                }, stroke)
            }
            PromoIcon.CLOCK -> {
                canvas.drawCircle(12f, 12f, 8.5f, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(12f, 7.5f); lineTo(12f, 12f); lineTo(15.5f, 14f)
                }, stroke)
            }
            PromoIcon.EXPAND -> {
                canvas.drawPath(Path().apply {
                    moveTo(9f, 4f); lineTo(4f, 4f); lineTo(4f, 9f)
                    moveTo(15f, 4f); lineTo(20f, 4f); lineTo(20f, 9f)
                    moveTo(9f, 20f); lineTo(4f, 20f); lineTo(4f, 15f)
                    moveTo(15f, 20f); lineTo(20f, 20f); lineTo(20f, 15f)
                }, stroke)
            }
            PromoIcon.COPY -> {
                canvas.drawRoundRect(RectF(8.5f, 8.5f, 20f, 20f), 2f, 2f, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(15.5f, 8.5f); lineTo(15.5f, 6f)
                    quadTo(15.5f, 4.5f, 14f, 4.5f)
                    lineTo(6f, 4.5f)
                    quadTo(4.5f, 4.5f, 4.5f, 6f)
                    lineTo(4.5f, 14f)
                    quadTo(4.5f, 15.5f, 6f, 15.5f)
                    lineTo(8.5f, 15.5f)
                }, stroke)
            }
            PromoIcon.MAP -> {
                canvas.drawPath(Path().apply {
                    moveTo(8.5f, 4.5f); lineTo(15.5f, 6.5f); lineTo(20.5f, 4.5f)
                    lineTo(20.5f, 17.5f); lineTo(15.5f, 19.5f); lineTo(8.5f, 17.5f)
                    lineTo(3.5f, 19.5f); lineTo(3.5f, 6.5f); close()
                    moveTo(8.5f, 4.5f); lineTo(8.5f, 17.5f)
                    moveTo(15.5f, 6.5f); lineTo(15.5f, 19.5f)
                }, stroke)
            }
            PromoIcon.PHONE -> {
                canvas.drawRoundRect(RectF(7f, 3f, 17f, 21f), 2.5f, 2.5f, stroke)
                canvas.drawLine(10.5f, 18f, 13.5f, 18f, stroke)
            }
            PromoIcon.SUN -> {
                canvas.drawCircle(12f, 12f, 4.2f, stroke)
                for ((x1, y1, x2, y2) in listOf(
                    listOf(12f, 3f, 12f, 5.5f), listOf(12f, 18.5f, 12f, 21f),
                    listOf(3f, 12f, 5.5f, 12f), listOf(18.5f, 12f, 21f, 12f),
                    listOf(5.6f, 5.6f, 7.4f, 7.4f), listOf(16.6f, 16.6f, 18.4f, 18.4f),
                    listOf(18.4f, 5.6f, 16.6f, 7.4f), listOf(7.4f, 16.6f, 5.6f, 18.4f)
                )) canvas.drawLine(x1, y1, x2, y2, stroke)
            }
            PromoIcon.MOON -> {
                canvas.drawPath(Path().apply {
                    moveTo(19.5f, 15.5f)
                    cubicTo(15f, 17.5f, 9f, 15.5f, 6.8f, 11f)
                    cubicTo(5.2f, 7.8f, 6.5f, 4.8f, 9f, 3.2f)
                    cubicTo(5.8f, 4.2f, 3.8f, 7.2f, 3.8f, 11f)
                    cubicTo(3.8f, 16.5f, 8.2f, 20.5f, 13.5f, 20.5f)
                    cubicTo(16f, 20.5f, 18.4f, 18.6f, 19.5f, 15.5f)
                    close()
                }, stroke)
            }
            PromoIcon.GRID -> {
                for ((x, y) in listOf(4.5f to 4.5f, 13.5f to 4.5f, 4.5f to 13.5f, 13.5f to 13.5f)) {
                    canvas.drawRoundRect(RectF(x, y, x + 6f, y + 6f), 1.5f, 1.5f, stroke)
                }
            }
            PromoIcon.SORT -> {
                canvas.drawPath(Path().apply {
                    moveTo(8f, 4f); lineTo(8f, 19f)
                    moveTo(5f, 7f); lineTo(8f, 4f); lineTo(11f, 7f)
                    moveTo(16f, 20f); lineTo(16f, 5f)
                    moveTo(13f, 17f); lineTo(16f, 20f); lineTo(19f, 17f)
                }, stroke)
            }
            PromoIcon.PLUS -> {
                canvas.drawLine(12f, 5f, 12f, 19f, stroke)
                canvas.drawLine(5f, 12f, 19f, 12f, stroke)
            }
            PromoIcon.REFRESH, PromoIcon.ROTATE -> {
                canvas.drawArc(RectF(4.5f, 4.5f, 19.5f, 19.5f), -40f, 300f, false, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(19.8f, 3.8f); lineTo(19.6f, 8.6f); lineTo(15f, 7f)
                }, stroke)
            }
            PromoIcon.CHECK -> {
                stroke.strokeWidth = 2.6f
                canvas.drawPath(Path().apply {
                    moveTo(4.5f, 12.5f); lineTo(9.5f, 17.5f); lineTo(19.5f, 6.5f)
                }, stroke)
            }
            PromoIcon.LOCK -> {
                canvas.drawRoundRect(RectF(5f, 10.5f, 19f, 20.5f), 2f, 2f, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(8f, 10.5f); lineTo(8f, 8f)
                    cubicTo(8f, 5f, 16f, 5f, 16f, 8f)
                    lineTo(16f, 10.5f)
                }, stroke)
                canvas.drawCircle(12f, 15.5f, 1.8f, fill)
            }
            PromoIcon.HEADPHONES -> {
                canvas.drawPath(Path().apply {
                    moveTo(4.5f, 16f); lineTo(4.5f, 13f)
                    cubicTo(4.5f, 7f, 19.5f, 7f, 19.5f, 13f)
                    lineTo(19.5f, 16f)
                }, stroke)
                canvas.drawRoundRect(RectF(3.5f, 13.5f, 7.5f, 19.5f), 2f, 2f, fill)
                canvas.drawRoundRect(RectF(16.5f, 13.5f, 20.5f, 19.5f), 2f, 2f, fill)
            }
            PromoIcon.BLUETOOTH -> {
                canvas.drawPath(Path().apply {
                    moveTo(7f, 7f); lineTo(17f, 17f); lineTo(12f, 22f)
                    lineTo(12f, 2f); lineTo(17f, 7f); lineTo(7f, 17f)
                }, stroke)
            }
            PromoIcon.SPEAKER -> {
                canvas.drawPath(Path().apply {
                    moveTo(4f, 9.5f); lineTo(8f, 9.5f)
                    lineTo(14f, 5f); lineTo(14f, 19f)
                    lineTo(8f, 14.5f); lineTo(4f, 14.5f); close()
                }, fill)
                canvas.drawPath(Path().apply {
                    moveTo(16.5f, 9f)
                    cubicTo(18.5f, 10.5f, 18.5f, 13.5f, 16.5f, 15f)
                    moveTo(19f, 6.5f)
                    cubicTo(22f, 9.5f, 22f, 14.5f, 19f, 17.5f)
                }, stroke)
            }
            PromoIcon.SUBTITLES -> {
                canvas.drawRoundRect(RectF(3f, 5.5f, 21f, 18.5f), 2.5f, 2.5f, stroke)
                canvas.drawLine(6f, 11f, 13f, 11f, stroke)
                canvas.drawLine(15.5f, 11f, 18f, 11f, stroke)
                canvas.drawLine(6f, 15f, 18f, 15f, stroke)
            }
            PromoIcon.FULLSCREEN -> {
                canvas.drawPath(Path().apply {
                    moveTo(9f, 4f); lineTo(4f, 4f); lineTo(4f, 9f)
                    moveTo(15f, 4f); lineTo(20f, 4f); lineTo(20f, 9f)
                    moveTo(9f, 20f); lineTo(4f, 20f); lineTo(4f, 15f)
                    moveTo(15f, 20f); lineTo(20f, 20f); lineTo(20f, 15f)
                }, stroke)
            }
            PromoIcon.ARCHIVE -> {
                canvas.drawRoundRect(RectF(4f, 4f, 20f, 8.5f), 1.5f, 1.5f, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(5.5f, 8.5f); lineTo(5.5f, 19f)
                    quadTo(5.5f, 20.5f, 7f, 20.5f)
                    lineTo(17f, 20.5f)
                    quadTo(18.5f, 20.5f, 18.5f, 19f)
                    lineTo(18.5f, 8.5f)
                }, stroke)
                canvas.drawLine(9.5f, 12.5f, 14.5f, 12.5f, stroke)
            }
            PromoIcon.TABLE -> {
                canvas.drawRoundRect(RectF(3.5f, 5f, 20.5f, 19f), 1.5f, 1.5f, stroke)
                canvas.drawLine(3.5f, 9.7f, 20.5f, 9.7f, stroke)
                canvas.drawLine(3.5f, 14.3f, 20.5f, 14.3f, stroke)
                canvas.drawLine(9.2f, 5f, 9.2f, 19f, stroke)
                canvas.drawLine(14.8f, 5f, 14.8f, 19f, stroke)
            }
            PromoIcon.PRESENTATION -> {
                canvas.drawRoundRect(RectF(3.5f, 4f, 20.5f, 16f), 1.5f, 1.5f, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(12f, 16f); lineTo(12f, 19f)
                    moveTo(8f, 21f); lineTo(12f, 19f); lineTo(16f, 21f)
                }, stroke)
                canvas.drawLine(7f, 12.5f, 17f, 12.5f, stroke)
            }
            PromoIcon.ALBUM -> {
                canvas.drawRoundRect(RectF(6f, 6f, 20.5f, 20.5f), 2f, 2f, stroke)
                canvas.drawPath(Path().apply {
                    moveTo(6f, 17f); lineTo(11f, 12f); lineTo(14f, 15f)
                    lineTo(16.5f, 13f); lineTo(20f, 17f)
                }, stroke)
                canvas.drawCircle(10f, 10f, 1.5f, fill)
                canvas.drawPath(Path().apply {
                    moveTo(3.5f, 17f); lineTo(3.5f, 6f)
                    quadTo(3.5f, 4.5f, 5f, 4.5f); lineTo(17f, 4.5f)
                }, stroke)
            }
            PromoIcon.SETTINGS -> {
                // Engranaje: círculo con dientes cortos.
                canvas.drawCircle(12f, 12f, 3.4f, stroke)
                for (a in 0 until 8) {
                    val rad = Math.toRadians(a * 45.0)
                    val x1 = 12f + (6.2 * Math.cos(rad)).toFloat()
                    val y1 = 12f + (6.2 * Math.sin(rad)).toFloat()
                    val x2 = 12f + (9.2 * Math.cos(rad)).toFloat()
                    val y2 = 12f + (9.2 * Math.sin(rad)).toFloat()
                    canvas.drawLine(x1, y1, x2, y2, stroke)
                }
                canvas.drawCircle(12f, 12f, 6.2f, stroke)
            }
            PromoIcon.EYE -> {
                canvas.drawPath(Path().apply {
                    moveTo(2.5f, 12f)
                    quadTo(7f, 5.5f, 12f, 5.5f)
                    quadTo(17f, 5.5f, 21.5f, 12f)
                    quadTo(17f, 18.5f, 12f, 18.5f)
                    quadTo(7f, 18.5f, 2.5f, 12f)
                    close()
                }, stroke)
                canvas.drawCircle(12f, 12f, 3.2f, stroke)
                canvas.drawCircle(12f, 12f, 1.3f, fill)
            }
            PromoIcon.EQUALIZER -> {
                // Tres deslizadores verticales con su perilla,
                // como el botón que marcó Kevin (v0.3.26).
                val xs = floatArrayOf(6f, 12f, 18f)
                val knobY = floatArrayOf(9f, 15f, 7.5f)
                for (i in xs.indices) {
                    canvas.drawLine(xs[i], 4f, xs[i], 20f, stroke)
                    canvas.drawRoundRect(
                        RectF(xs[i] - 2.6f, knobY[i] - 1.8f,
                            xs[i] + 2.6f, knobY[i] + 1.8f),
                        1.8f, 1.8f, fill
                    )
                }
            }
            PromoIcon.WARNING -> {
                canvas.drawPath(Path().apply {
                    moveTo(12f, 4f); lineTo(21f, 19.5f); lineTo(3f, 19.5f); close()
                }, stroke)
                canvas.drawLine(12f, 10f, 12f, 14.5f, stroke)
                canvas.drawCircle(12f, 17.2f, 1.2f, fill)
            }
            PromoIcon.UP -> {
                stroke.strokeWidth = 2.6f
                canvas.drawPath(Path().apply {
                    moveTo(5f, 15f); lineTo(12f, 8f); lineTo(19f, 15f)
                }, stroke)
            }
            PromoIcon.DOWN -> {
                stroke.strokeWidth = 2.6f
                canvas.drawPath(Path().apply {
                    moveTo(5f, 9f); lineTo(12f, 16f); lineTo(19f, 9f)
                }, stroke)
            }
            PromoIcon.TAG -> {
                // Etiqueta de precio con su agujero.
                canvas.drawPath(Path().apply {
                    moveTo(3.5f, 3.5f); lineTo(12f, 3.5f)
                    lineTo(20.5f, 12f); lineTo(12f, 20.5f)
                    lineTo(3.5f, 12f); close()
                }, stroke)
                canvas.drawCircle(7.5f, 7.5f, 1.6f, fill)
            }
            PromoIcon.UNDO, PromoIcon.REDO -> {
                val dir = if (icon == PromoIcon.UNDO) 1f else -1f
                fun x(v: Float) = if (dir > 0) v else 24f - v
                canvas.drawPath(Path().apply {
                    moveTo(x(8.5f), 6f); lineTo(x(4.5f), 10f); lineTo(x(8.5f), 14f)
                    moveTo(x(4.5f), 10f); lineTo(x(14f), 10f)
                    cubicTo(x(18.5f), 10f, x(20f), 13f, x(20f), 16f)
                    cubicTo(x(20f), 19f, x(18f), 20.5f, x(14.5f), 20.5f)
                    lineTo(x(9f), 20.5f)
                }, stroke)
            }
        }
        canvas.restore()
    }

    private fun arrowHead(canvas: Canvas, x: Float, y: Float) {
        canvas.drawPath(Path().apply {
            moveTo(x - 3f, y - 2.7f); lineTo(x + 0.5f, y); lineTo(x - 3f, y + 2.7f)
        }, stroke)
    }
}

/** Esquinas suaves de verdad (recorta el contenido, p. ej. la portada). */
fun View.promoRoundedClip(radiusDp: Int) {
    val radius = (radiusDp * resources.displayMetrics.density)
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
    }
    clipToOutline = true
}

/**
 * Menú de archivo estilo promo (v1.0.2, maqueta aprobada por
 * Kevin): hoja inferior redondeada azul marino —o clara en
 * tema claro—, encabezado con miniatura, nombre y tamaño, y
 * opciones con icono dibujado turquesa en círculo suave.
 * Borrar va en rojo suave, separado al final. Sustituye al
 * AlertDialog gris de lista en los menús de archivo, carpeta,
 * papelera, visor, lector, Office, editor y ajustes.
 */
object PlumaMenuRules {
    fun isDanger(label: String): Boolean =
        label.startsWith("Borrar") || label.startsWith("Salir sin") ||
            label.startsWith("Delete") ||
            label.startsWith("Exit without")

    fun iconFor(label: String): PromoIcon = when {
        label.startsWith("Reproducir") || label.startsWith("Play") ->
            PromoIcon.PLAY
        label.startsWith("Ver aquí") || label.startsWith("Vista") ||
            label.startsWith("Ver texto") ||
            label.startsWith("View here") ||
            label.startsWith("View") -> PromoIcon.EYE
        label.startsWith("Leer") || label.startsWith("Ir a la página") ||
            label.startsWith("Read") ||
            label.startsWith("Go to page") -> PromoIcon.DOC
        label.startsWith("Instalar") || label.startsWith("Install") ->
            PromoIcon.PACKAGE
        label.startsWith("Abrir con otra") ||
            label.startsWith("Open with another") -> PromoIcon.EXPAND
        label.startsWith("Abrir") || label.startsWith("Open") ->
            PromoIcon.FOLDER
        label.startsWith("Editar") || label.startsWith("Edit") ->
            PromoIcon.EDIT
        label.startsWith("Extraer") || label.startsWith("Extract") ->
            PromoIcon.DOWNLOAD
        label.contains("lista de reproducción") ||
            label.contains("playlist", ignoreCase = true) ||
            label.startsWith("Nueva lista") -> PromoIcon.LIST
        label.contains("favorito") || label.contains("favorite") ->
            PromoIcon.HEART
        label.startsWith("Etiqueta") || label.startsWith("Tag") ||
            label.endsWith(" tag") -> PromoIcon.TAG
        label.startsWith("Capítulo") || label.startsWith("Chapter") ->
            PromoIcon.LIST
        label.startsWith("Compartir") || label.startsWith("Share") ->
            PromoIcon.SHARE
        label.startsWith("Comprimir") || label.startsWith("Compress") ->
            PromoIcon.ARCHIVE
        label.startsWith("Copiar") || label.startsWith("Copy") ->
            PromoIcon.COPY
        label.startsWith("Mover") || label.startsWith("Move") ->
            PromoIcon.FOLDER
        label.startsWith("Renombrar") || label.startsWith("Rename") ->
            PromoIcon.EDIT
        label.startsWith("Detalles") || label.startsWith("Información") ||
            label.startsWith("Details") ||
            label.startsWith("Information") -> PromoIcon.INFO
        label.startsWith("Restaurar") || label.startsWith("Reiniciar") ||
            label.startsWith("Restore") ||
            label.startsWith("Reset") -> PromoIcon.REFRESH
        label.startsWith("Borrar") || label.startsWith("Delete") ->
            PromoIcon.TRASH
        label.startsWith("Poner de fondo") ||
            label.startsWith("Set as wallpaper") -> PromoIcon.WALLPAPER
        label.startsWith("Girar") || label.startsWith("Rotate") ->
            PromoIcon.ROTATE
        label.startsWith("Deshacer") || label.startsWith("Undo") ->
            PromoIcon.UNDO
        label.startsWith("Rehacer") || label.startsWith("Redo") ->
            PromoIcon.REDO
        label.startsWith("Guardar") || label.startsWith("Save") ->
            PromoIcon.CHECK
        label.startsWith("Salir") || label.startsWith("Exit") ->
            PromoIcon.CLOSE
        label.startsWith("Ajuste de línea") ||
            label.startsWith("Word wrap") -> PromoIcon.LIST
        label.contains("(actual)") || label.contains("(current)") ||
            label.startsWith("Pista") ||
            label.startsWith("Track") -> PromoIcon.CHECK
        label.startsWith("Sin subtítulos") ||
            label.startsWith("No subtitles") -> PromoIcon.SUBTITLES
        label.contains("respaldo", ignoreCase = true) ||
            label.contains("backup", ignoreCase = true) ->
            PromoIcon.ARCHIVE
        label.contains("diagnóstico", ignoreCase = true) ||
            label.contains("diagnostic", ignoreCase = true) ->
            PromoIcon.INFO
        label.contains("ocultos", ignoreCase = true) ||
            label.contains("hidden", ignoreCase = true) -> PromoIcon.EYE
        label.contains("tema", ignoreCase = true) ||
            label.contains("theme", ignoreCase = true) -> PromoIcon.SUN
        else -> PromoIcon.MORE
    }
}

/**
 * Reglas del swipe-down para cerrar hojas (v1.0.3, pedido de
 * Kevin): la hoja sigue el dedo; al soltar cierra si bajó lo
 * suficiente (un cuarto de su alto, con tope para hojas altas)
 * o si va con velocidad de sobra; si no, regresa a su sitio.
 */
object PlumaSheetSwipeRules {
    fun shouldDismiss(
        offsetPx: Float,
        heightPx: Int,
        velocityPxPerSec: Float,
        capPx: Float,
        minFlingOffsetPx: Float
    ): Boolean {
        if (offsetPx <= 0f || heightPx <= 0) return false
        val threshold = minOf(heightPx * 0.25f, capPx)
        if (offsetPx >= threshold) return true
        return velocityPxPerSec > 900f && offsetPx >= minFlingOffsetPx
    }

    /**
     * La hoja solo baja; nunca sube de su sitio. Se descuenta
     * el umbral de arrastre (v1.0.4): al interceptar, el dedo
     * ya recorrió touchSlop y sin descontarlo la hoja brincaba
     * ese tanto de golpe; así sigue el dedo 1:1 desde ahí.
     */
    fun dragOffset(basePx: Float, dyPx: Float, slopPx: Float = 0f): Float =
        (basePx + dyPx - slopPx).coerceAtLeast(0f)
}

/**
 * Hoja inferior arrastrable (v1.0.3): swipe down la baja
 * siguiendo el dedo y la cierra; si no baja suficiente,
 * regresa animada. No roba el gesto cuando el dedo empieza
 * sobre una lista que aún puede desplazarse hacia arriba
 * (scroll interno), ni sobre un campo de texto o un deslizador;
 * los toques cortos en botones y opciones siguen igual, porque
 * solo intercepta tras superar el umbral de arrastre vertical.
 */
class PlumaSheetLayout(context: Context) : LinearLayout(context) {
    var onDismissRequest: (() -> Unit)? = null

    private val touchSlop =
        ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    // Coordenadas de pantalla (raw), no locales (v1.0.4):
    // con ev.y local, al moverse la hoja cambiaba el origen
    // y el arrastre se retroalimentaba brincando.
    private var downRawX = 0f
    private var downRawY = 0f
    private var baseOffset = 0f
    private var dragging = false
    private var blocked = false
    private var tracker: VelocityTracker? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animate().cancel()
                downRawX = ev.rawX
                downRawY = ev.rawY
                baseOffset = translationY
                dragging = false
                blocked = blockedAt(this, ev.x, ev.y)
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { addRaw(it, ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.let { addRaw(it, ev) }
                if (!dragging && !blocked) {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (dy > touchSlop && dy > kotlin.math.abs(dx) * 1.2f) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracker?.recycle()
                tracker = null
            }
        }
        return dragging
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                tracker?.let { addRaw(it, ev) }
                if (dragging) {
                    translationY = PlumaSheetSwipeRules.dragOffset(
                        baseOffset, ev.rawY - downRawY, touchSlop)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracker?.let { addRaw(it, ev) }
                tracker?.computeCurrentVelocity(1000)
                val velocity = tracker?.yVelocity ?: 0f
                tracker?.recycle()
                tracker = null
                val wasDragging = dragging
                dragging = false
                if (wasDragging) settle(velocity)
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    /** Alimenta el tracker en coordenadas de pantalla. */
    private fun addRaw(tracker: VelocityTracker, ev: MotionEvent) {
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        tracker.addMovement(copy)
        copy.recycle()
    }

    private fun settle(velocityPxPerSec: Float) {
        val density = resources.displayMetrics.density
        val dismiss = PlumaSheetSwipeRules.shouldDismiss(
            offsetPx = translationY,
            heightPx = height,
            velocityPxPerSec = velocityPxPerSec,
            capPx = 140f * density,
            minFlingOffsetPx = 40f * density
        )
        if (dismiss) {
            animate().translationY(height.toFloat().coerceAtLeast(1f))
                .setDuration(220)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction { onDismissRequest?.invoke() }
                .start()
        } else {
            animate().translationY(0f)
                .setDuration(180)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    /**
     * ¿El gesto empieza donde no debemos robarlo? Lista con
     * scroll interno que aún puede subir, campo de texto o
     * deslizador. Solo se mira la rama bajo el dedo.
     */
    private fun blockedAt(view: View, x: Float, y: Float): Boolean {
        if (view is EditText || view is SeekBar) return true
        if (view !is ViewGroup) return false
        if (view !== this && view is ScrollView &&
            view.canScrollVertically(-1)) return true
        for (i in view.childCount - 1 downTo 0) {
            val child = view.getChildAt(i)
            if (child.visibility != VISIBLE) continue
            val cx = x - (child.left - view.scrollX)
            val cy = y - (child.top - view.scrollY)
            if (cx >= 0f && cx < child.width && cy >= 0f && cy < child.height) {
                return blockedAt(child, cx, cy)
            }
        }
        return false
    }
}

/** Muestra el menú promo como hoja inferior. */
fun Activity.showPlumaMenu(
    title: String,
    subtitle: String? = null,
    thumbnail: android.graphics.Bitmap? = null,
    fallbackIcon: PromoIcon = PromoIcon.DOC,
    options: List<Pair<String, () -> Unit>>
) {
    val pal = promoPalette(this)
    val density = resources.displayMetrics.density
    fun dp(v: Int) = (v * density).toInt()
    val danger = Color.rgb(248, 113, 113)
    val dialog = android.app.Dialog(this)
    val sheet = PlumaSheetLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = promoTopPanel(this@showPlumaMenu, pal, 28)
        setPadding(dp(20), dp(10), dp(20), dp(18))
        onDismissRequest = { dialog.dismiss() }
    }
    // Asa de la hoja.
    sheet.addView(View(this).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(999).toFloat()
            setColor(pal.panelStroke)
        }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(5)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(14)
        }
    })
    // Encabezado: miniatura o icono + nombre + tamaño.
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, 0, dp(12))
    }
    val thumbBox = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.argb(if (pal.dark) 46 else 30,
                Color.red(pal.accent), Color.green(pal.accent),
                Color.blue(pal.accent)))
        }
        promoRoundedClip(14)
    }
    if (thumbnail != null) {
        thumbBox.addView(ImageView(this).apply {
            setImageBitmap(thumbnail)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT)
            contentDescription = null
        })
    } else {
        thumbBox.addView(PromoIconView(this, fallbackIcon, pal.accent).apply {
            layoutParams = FrameLayout.LayoutParams(dp(30), dp(30)).apply {
                gravity = Gravity.CENTER
            }
        })
    }
    header.addView(thumbBox)
    val texts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(14)
        }
    }
    texts.addView(TextView(this).apply {
        text = L.t(title)
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
    })
    if (!subtitle.isNullOrEmpty()) {
        texts.addView(TextView(this).apply {
            text = L.t(subtitle)
            textSize = 13.5f
            setTextColor(pal.muted)
            setPadding(0, dp(3), 0, 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
    }
    header.addView(texts)
    sheet.addView(header)
    sheet.addView(View(this).apply {
        setBackgroundColor(pal.panelStroke)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 1)
    })
    // Opciones desplazables, filas de 56 dp.
    val rows = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    val ripple = android.util.TypedValue().also {
        theme.resolveAttribute(
            android.R.attr.selectableItemBackground, it, true)
    }.resourceId
    options.forEachIndexed { index, (label, action) ->
        val isDanger = PlumaMenuRules.isDanger(label)
        if (isDanger && index > 0) {
            rows.addView(View(this).apply {
                setBackgroundColor(pal.panelStroke)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    topMargin = dp(6); bottomMargin = dp(6)
                }
            })
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            isClickable = true
            isFocusable = true
            contentDescription = a11yLabelFor(label)
            if (ripple != 0) setBackgroundResource(ripple)
            setOnClickListener {
                dialog.dismiss()
                action()
            }
        }
        val circle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                val base = if (isDanger) danger else pal.accent
                setColor(Color.argb(if (pal.dark) 42 else 30,
                    Color.red(base), Color.green(base), Color.blue(base)))
            }
        }
        circle.addView(PromoIconView(
            this, PlumaMenuRules.iconFor(label),
            if (isDanger) danger else pal.accent
        ).apply {
            layoutParams = FrameLayout.LayoutParams(dp(23), dp(23)).apply {
                gravity = Gravity.CENTER
            }
        })
        row.addView(circle)
        row.addView(TextView(this).apply {
            text = L.t(label)
            textSize = 16f
            setTextColor(if (isDanger) danger else pal.text)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(14)
            }
        })
        rows.addView(row)
    }
    val maxScroll = (resources.displayMetrics.heightPixels * 0.58f).toInt()
    sheet.addView(ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(rows)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        post {
            if (height > maxScroll) {
                layoutParams = layoutParams.apply { height = maxScroll }
                requestLayout()
            }
        }
    })
    dialog.setContentView(sheet)
    dialog.window?.apply {
        setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        setGravity(Gravity.BOTTOM)
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        setDimAmount(0.55f)
    }
    dialog.show()
}

/** Botón principal degradado turquesa→azul, redondeado (v1.0.2). */
fun promoGradientButton(context: Context, pal: PromoPalette): GradientDrawable =
    GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(pal.accent, pal.accent2)
    ).apply { cornerRadius = context.promoDp(16).toFloat() }

/**
 * Hoja inferior promo (v1.0.2): contenedor redondeado arriba
 * con asa, listo para meter el contenido y mostrarlo. Mismo
 * lenguaje que el menú de archivo para «Ordenar por» y
 * «Comprimir en ZIP».
 */
fun Activity.plumaBottomSheet(): Pair<android.app.Dialog, LinearLayout> {
    val pal = promoPalette(this)
    val sheet = PlumaSheetLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = promoTopPanel(this@plumaBottomSheet, pal, 28)
        setPadding(promoDp(20), promoDp(10), promoDp(20), promoDp(20))
    }
    sheet.addView(View(this).apply {
        background = GradientDrawable().apply {
            cornerRadius = promoDp(999).toFloat()
            setColor(pal.panelStroke)
        }
        layoutParams = LinearLayout.LayoutParams(promoDp(44), promoDp(5)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = promoDp(16)
        }
    })
    val dialog = android.app.Dialog(this)
    sheet.onDismissRequest = { dialog.dismiss() }
    dialog.setContentView(sheet)
    dialog.window?.apply {
        setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        setGravity(Gravity.BOTTOM)
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        setDimAmount(0.55f)
    }
    return dialog to sheet
}

/**
 * Elección única estilo promo (v1.0.2, maqueta «Ordenar por»
 * aprobada): opciones como tarjetas con icono turquesa en
 * círculo; la elegida lleva borde turquesa y check.
 */
fun Activity.showPlumaChoiceSheet(
    title: String,
    options: List<Pair<String, PromoIcon>>,
    selectedIndex: Int,
    onPick: (Int) -> Unit
) {
    val pal = promoPalette(this)
    val (dialog, sheet) = plumaBottomSheet()
    sheet.addView(TextView(this).apply {
        text = L.t(title)
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
        setPadding(0, 0, 0, promoDp(14))
    })
    options.forEachIndexed { index, (label, icon) ->
        val selected = index == selectedIndex
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = promoDp(60)
            setPadding(promoDp(14), promoDp(8), promoDp(14), promoDp(8))
            background = GradientDrawable().apply {
                cornerRadius = promoDp(16).toFloat()
                setColor(Color.argb(if (pal.dark) 36 else 22,
                    Color.red(pal.accent), Color.green(pal.accent),
                    Color.blue(pal.accent)))
                setStroke(promoDp(if (selected) 2 else 1).coerceAtLeast(1),
                    if (selected) pal.accent else pal.panelStroke)
            }
            isClickable = true
            isFocusable = true
            contentDescription = a11yLabelFor(label) +
                if (selected) L.t(", seleccionado") else ""
            setOnClickListener {
                dialog.dismiss()
                onPick(index)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (index > 0) topMargin = promoDp(10)
            }
        }
        val circle = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(promoDp(42), promoDp(42))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(if (pal.dark) 42 else 30,
                    Color.red(pal.accent), Color.green(pal.accent),
                    Color.blue(pal.accent)))
            }
        }
        circle.addView(PromoIconView(this, icon, pal.accent).apply {
            layoutParams = FrameLayout.LayoutParams(promoDp(23), promoDp(23)).apply {
                gravity = Gravity.CENTER
            }
        })
        card.addView(circle)
        card.addView(TextView(this).apply {
            text = L.t(label)
            textSize = 16f
            if (selected) typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.text)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = promoDp(14)
            }
        })
        if (selected) {
            card.addView(PromoIconView(this, PromoIcon.CHECK, pal.accent).apply {
                layoutParams = LinearLayout.LayoutParams(promoDp(26), promoDp(26))
            })
        }
        sheet.addView(card)
    }
    dialog.show()
}

/**
 * Hoja promo para escribir un nombre (v1.1.2): sustituye
 * al AlertDialog gris al crear/renombrar listas de
 * reproducción, con el mismo lenguaje de «Comprimir en
 * ZIP» — icono en caja turquesa, campo redondeado con el
 * nombre sugerido ya seleccionado, Cancelar discreto y
 * botón principal degradado. [errorFor] valida sin
 * cerrar: devuelve el aviso a mostrar bajo el campo o
 * null si el nombre vale; solo entonces corre
 * [onConfirm] y la hoja se cierra.
 */
fun Activity.showPlumaNameSheet(
    title: String,
    subtitle: String? = null,
    icon: PromoIcon = PromoIcon.LIST,
    initial: String = "",
    hint: String,
    positiveLabel: String,
    errorFor: (String) -> String? = { null },
    onConfirm: (String) -> Unit
) {
    val pal = promoPalette(this)
    val (dialog, sheet) = plumaBottomSheet()
    val header = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val iconBox = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(promoDp(52), promoDp(52))
        background = GradientDrawable().apply {
            cornerRadius = promoDp(14).toFloat()
            setColor(Color.argb(if (pal.dark) 46 else 30,
                Color.red(pal.accent), Color.green(pal.accent),
                Color.blue(pal.accent)))
        }
    }
    iconBox.addView(PromoIconView(this, icon, pal.accent).apply {
        layoutParams = FrameLayout.LayoutParams(
            promoDp(28), promoDp(28)
        ).apply { gravity = Gravity.CENTER }
    })
    header.addView(iconBox)
    val headerTexts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ).apply { leftMargin = promoDp(14) }
    }
    headerTexts.addView(TextView(this).apply {
        text = L.t(title)
        textSize = 19f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
    })
    if (!subtitle.isNullOrEmpty()) {
        headerTexts.addView(TextView(this).apply {
            text = L.t(subtitle)
            textSize = 13.5f
            setTextColor(pal.muted)
            setPadding(0, promoDp(3), 0, 0)
        })
    }
    header.addView(headerTexts)
    sheet.addView(header)

    val input = EditText(this).apply {
        setText(initial)
        setSingleLine(true)
        textSize = 16f
        setTextColor(pal.text)
        setHintTextColor(pal.muted)
        this.hint = L.t(hint)
        contentDescription = L.t(hint)
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        background = GradientDrawable().apply {
            cornerRadius = promoDp(14).toFloat()
            setColor(Color.argb(if (pal.dark) 30 else 18,
                Color.red(pal.accent), Color.green(pal.accent),
                Color.blue(pal.accent)))
            setStroke(promoDp(1).coerceAtLeast(1), pal.panelStroke)
        }
        setPadding(promoDp(16), promoDp(14), promoDp(16), promoDp(14))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = promoDp(18) }
    }
    sheet.addView(input)
    val errorText = TextView(this).apply {
        textSize = 13.5f
        setTextColor(Color.rgb(248, 113, 113))
        setPadding(promoDp(4), promoDp(8), promoDp(4), 0)
        visibility = View.GONE
    }
    sheet.addView(errorText)

    fun confirm() {
        val name = input.text.toString().trim()
        val error = errorFor(name)
        if (error != null) {
            errorText.text = error
            errorText.visibility = View.VISIBLE
            input.requestFocus()
            input.selectAll()
            return
        }
        dialog.dismiss()
        onConfirm(name)
    }
    input.setOnEditorActionListener { _, actionId, _ ->
        if (actionId ==
            android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        ) {
            confirm()
            true
        } else false
    }

    val buttons = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = promoDp(20) }
    }
    buttons.addView(TextView(this).apply {
        text = L.t("Cancelar")
        textSize = 16f
        setTextColor(pal.muted)
        gravity = Gravity.CENTER
        setPadding(promoDp(20), promoDp(14), promoDp(20), promoDp(14))
        isClickable = true
        isFocusable = true
        contentDescription = L.t("Cancelar")
        setOnClickListener { dialog.dismiss() }
    })
    buttons.addView(TextView(this).apply {
        text = L.t(positiveLabel)
        textSize = 16.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.onAccent)
        gravity = Gravity.CENTER
        background = promoGradientButton(this@showPlumaNameSheet, pal)
        setPadding(promoDp(20), promoDp(15), promoDp(20), promoDp(15))
        isClickable = true
        isFocusable = true
        contentDescription = L.t(positiveLabel)
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ).apply { leftMargin = promoDp(12) }
        setOnClickListener { confirm() }
    })
    sheet.addView(buttons)

    dialog.window?.setSoftInputMode(
        android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
    )
    dialog.show()
    input.requestFocus()
    input.post { input.selectAll() }
}
