package com.plumafiles.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * Matemática pura del desplazamiento rápido (v1.1.0): sin
 * Android, para poder probarla en JVM. Las fracciones van de
 * 0 (principio de la lista) a 1 (final).
 */
object FastScrollMath {

    /**
     * Fracción para una Y táctil dentro de una barra de alto
     * [height] con pulgar de alto [thumbHeight]: el centro del
     * pulgar sigue al dedo, así 0 y 1 se alcanzan sin que el
     * pulgar se salga de la barra.
     */
    fun fractionForY(y: Float, height: Float, thumbHeight: Float): Float {
        val usable = height - thumbHeight
        if (usable <= 0f || y.isNaN()) return 0f
        return ((y - thumbHeight / 2f) / usable).coerceIn(0f, 1f)
    }

    /** Índice de elemento para una fracción; -1 si no hay elementos. */
    fun indexForFraction(count: Int, fraction: Float): Int {
        if (count <= 0) return -1
        if (count == 1) return 0
        val f = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
        return (f * (count - 1)).roundToInt().coerceIn(0, count - 1)
    }

    /** Fracción para un índice; 0 si hay cero o un elemento. */
    fun fractionForIndex(count: Int, index: Int): Float {
        if (count <= 1) return 0f
        return index.coerceIn(0, count - 1).toFloat() / (count - 1).toFloat()
    }

    private val MONTHS_ES = arrayOf(
        "enero", "febrero", "marzo", "abril", "mayo", "junio",
        "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre"
    )
    private val MONTHS_EN = arrayOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )

    /**
     * Etiqueta de fecha para la burbuja: «12 de diciembre» en
     * español, «December 12» en inglés, en la zona horaria del
     * teléfono. Sin fecha ([epochMs] <= 0) devuelve cadena vacía.
     */
    fun bubbleDateLabel(epochMs: Long, english: Boolean): String {
        if (epochMs <= 0L) return ""
        val cal = Calendar.getInstance()
        cal.timeInMillis = epochMs
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val month = cal.get(Calendar.MONTH).coerceIn(0, 11)
        return if (english) "${MONTHS_EN[month]} $day"
        else "$day de ${MONTHS_ES[month]}"
    }

    /**
     * Ancho (dp) que la lista reserva a la derecha para la
     * barra: el pulgar y su franja táctil viven solo ahí, así
     * nunca tapan el ⋮ ni el contenido de las filas. La
     * franja táctil mide exactamente esto.
     */
    const val RESERVED_DP = 36f

    /**
     * Ancho máximo de texto de la burbuja: todo lo que queda
     * a la izquierda del pulgar menos el hueco, el margen de
     * pantalla y el relleno de la burbuja. Nunca negativo.
     * La vista de la barra ocupa todo el ancho de la lista
     * (solo dibuja a la derecha), así la burbuja siempre cabe
     * dentro de la pantalla; antes la vista medía 44 dp y la
     * burbuja nacía cortada.
     */
    fun bubbleMaxTextWidth(
        thumbLeft: Float, gap: Float, minMargin: Float, padH: Float
    ): Float =
        (thumbLeft - gap - minMargin - padH * 2f).coerceAtLeast(0f)

    /**
     * Borde izquierdo de la burbuja: pegada a la izquierda
     * del pulgar con su hueco, pero nunca antes del margen
     * de pantalla (si el texto no cabe, se recorta con
     * ellipsis usando [bubbleMaxTextWidth], no se sale).
     */
    fun bubbleLeft(
        thumbLeft: Float, gap: Float, minMargin: Float,
        bubbleWidth: Float
    ): Float = maxOf(minMargin, thumbLeft - gap - bubbleWidth)

    /** Borde superior de la burbuja, centrado en el pulgar y
     *  siempre dentro de la vista con su margen. */
    fun bubbleTop(
        thumbCenterY: Float, bubbleHeight: Float,
        viewHeight: Float, margin: Float
    ): Float {
        val maxTop = (viewHeight - bubbleHeight - margin)
            .coerceAtLeast(margin)
        return (thumbCenterY - bubbleHeight / 2f)
            .coerceIn(margin, maxTop)
    }
}

/**
 * Barra de desplazamiento rápido (v1.1.0): franja fina pegada
 * al borde derecho que se arrastra verticalmente para saltar
 * por listas largas (galería por fechas, carpetas grandes).
 *
 * Uso: colocarla encima de la lista ocupando TODO el ancho
 * y alto (MATCH_PARENT x MATCH_PARENT), y reservar en la
 * lista un relleno derecho de [FastScrollMath.RESERVED_DP]
 * dp para que el pulgar no tape el ⋮ de las filas. Solo la
 * franja derecha reservada captura toques: el resto deja
 * pasar el toque a la lista de abajo, así la burbuja (que se
 * dibuja a la izquierda del pulgar, dentro de la pantalla)
 * no bloquea nada en reposo. Con ancho fijo estrecho la
 * burbuja no cabe y sale cortada: no hacerlo.
 *
 * Quien la usa pone [onScrub] (fracción 0..1 y si el dedo
 * sigue puesto), actualiza [bubbleText] dentro del callback
 * (p. ej. con [FastScrollMath.bubbleDateLabel]) y refleja el
 * scroll normal de la lista con [setFraction].
 */
class FastScrollBar(context: Context) : View(context) {

    /** Se llama al arrastrar y una última vez al soltar. */
    var onScrub: ((Float, Boolean) -> Unit)? = null

    /**
     * Texto de la burbuja a la izquierda del pulgar mientras se
     * arrastra. Null o vacío: sin burbuja. Cambiarlo repinta.
     */
    var bubbleText: String? = null
        set(value) {
            field = value
            if (dragging) invalidate()
        }

    /** Fracción actual del pulgar, 0..1. */
    var fraction: Float = 0f
        private set

    private var dragging = false
    private var palette = promoPalette(context)
    private val density = resources.displayMetrics.density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val bubbleTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    init {
        contentDescription = L.t("Desplazamiento rápido")
        isClickable = true
        isFocusable = false
        // Ocupa todo el ancho solo para dibujar la burbuja;
        // si TalkBack la tomara como nodo a pantalla completa
        // taparía la exploración de la lista de abajo. La
        // lista sigue siendo accesible fila a fila.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        palette = promoPalette(context)
    }

    /**
     * Refleja el scroll externo (la lista se movió sola) sin
     * disparar [onScrub]. Mientras el dedo arrastra se ignora,
     * para que la lista no pelee con el pulgar.
     */
    fun setFraction(f: Float) {
        if (dragging || f.isNaN()) return
        val coerced = f.coerceIn(0f, 1f)
        if (coerced != fraction) {
            fraction = coerced
            invalidate()
        }
    }

    private fun dp(v: Float) = v * density

    private val thumbHeightPx get() = dp(56f)

    // La franja táctil es exactamente el espacio que la
    // lista reserva a la derecha: ni un dp sobre el ⋮.
    private val touchStripPx get() = dp(FastScrollMath.RESERVED_DP)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Todo el ancho ofrecido: la burbuja se dibuja a la
        // izquierda del pulgar y necesita la pantalla entera
        // para no salir cortada. Solo se toca la franja
        // derecha; el resto deja pasar el toque a la lista.
        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY, MeasureSpec.AT_MOST ->
                MeasureSpec.getSize(widthMeasureSpec)
            else -> dp(FastScrollMath.RESERVED_DP).roundToInt()
        }
        val height = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            MeasureSpec.AT_MOST -> MeasureSpec.getSize(heightMeasureSpec)
            else -> dp(400f).roundToInt()
        }
        setMeasuredDimension(width, height)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Solo la franja derecha es nuestra; el resto de
                // la vista (donde va la burbuja) deja pasar el
                // toque a la lista de abajo.
                if (event.x < width - touchStripPx) return false
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                updateFromY(event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                updateFromY(event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onScrub?.invoke(fraction, false)
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromY(y: Float) {
        fraction = FastScrollMath.fractionForY(y, height.toFloat(), thumbHeightPx)
        onScrub?.invoke(fraction, true)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val thumbH = minOf(thumbHeightPx, height.toFloat())
        val thumbW = dp(if (dragging) 10f else 6f)
        val rightMargin = dp(4f)
        val thumbRight = width - rightMargin
        val thumbLeft = thumbRight - thumbW
        val thumbTop = fraction * (height - thumbH)
        val thumbBottom = thumbTop + thumbH
        val thumbCenterY = thumbTop + thumbH / 2f

        // Riel tenue a todo lo alto, centrado con el pulgar.
        val trackW = dp(2f)
        val trackCenterX = thumbLeft + thumbW / 2f
        trackPaint.color = palette.muted
        trackPaint.alpha = if (dragging) 90 else 40
        rect.set(
            trackCenterX - trackW / 2f, dp(8f),
            trackCenterX + trackW / 2f, height - dp(8f)
        )
        canvas.drawRoundRect(rect, trackW / 2f, trackW / 2f, trackPaint)

        // Pulgar: tenue en reposo, pleno al arrastrar.
        thumbPaint.color = palette.accent
        thumbPaint.alpha = if (dragging) 255 else 110
        rect.set(thumbLeft, thumbTop, thumbRight, thumbBottom)
        canvas.drawRoundRect(rect, thumbW / 2f, thumbW / 2f, thumbPaint)

        // Burbuja a la izquierda del pulgar, solo arrastrando.
        val text = bubbleText
        if (dragging && !text.isNullOrEmpty()) {
            bubbleTextPaint.color = palette.text
            bubbleTextPaint.textSize = android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP, 15f,
                resources.displayMetrics
            )
            val padH = dp(14f)
            val padV = dp(8f)
            val gap = dp(12f)
            val margin = dp(8f)
            // El texto se recorta solo si de verdad no cabe a
            // la izquierda del pulgar; la fecha día/mes cabe
            // de sobra en una pantalla normal.
            val maxTextW = FastScrollMath.bubbleMaxTextWidth(
                thumbLeft, gap, margin, padH
            )
            val shown = TextUtils.ellipsize(
                text, bubbleTextPaint, maxTextW,
                TextUtils.TruncateAt.END
            ).toString()
            val textW = bubbleTextPaint.measureText(shown)
            val bubbleW = textW + padH * 2
            val bubbleH = bubbleTextPaint.textSize + padV * 2
            val bubbleLeft = FastScrollMath.bubbleLeft(
                thumbLeft, gap, margin, bubbleW
            )
            val bubbleRight = bubbleLeft + bubbleW
            val bubbleTop = FastScrollMath.bubbleTop(
                thumbCenterY, bubbleH, height.toFloat(), dp(4f)
            )
            val bubbleBottom = bubbleTop + bubbleH
            val radius = dp(14f)

            // Sombra suave para despegarla de la lista en
            // tema claro (panel blanco sobre fondo casi
            // blanco) y en oscuro. Fondo opaco del panel y
            // texto de la paleta: contraste en ambos temas.
            bubbleShadowPaint.color = android.graphics.Color.BLACK
            bubbleShadowPaint.alpha = if (palette.dark) 110 else 55
            rect.set(
                bubbleLeft, bubbleTop + dp(2f),
                bubbleRight, bubbleBottom + dp(2f)
            )
            canvas.drawRoundRect(rect, radius, radius, bubbleShadowPaint)
            bubblePaint.color = palette.panel
            bubblePaint.alpha = 255
            rect.set(bubbleLeft, bubbleTop, bubbleRight, bubbleBottom)
            canvas.drawRoundRect(rect, radius, radius, bubblePaint)
            bubbleStrokePaint.color = palette.accent
            bubbleStrokePaint.alpha = 255
            bubbleStrokePaint.strokeWidth = dp(1.5f)
            canvas.drawRoundRect(rect, radius, radius, bubbleStrokePaint)

            val fm = bubbleTextPaint.fontMetrics
            val baseline = bubbleTop + bubbleH / 2f - (fm.ascent + fm.descent) / 2f
            canvas.drawText(shown, bubbleLeft + bubbleW / 2f, baseline, bubbleTextPaint)
        }
    }
}
