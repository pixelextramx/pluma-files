package com.plumafiles.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Pull-to-refresh propio (v0.3.26), pedido por Kevin para
 * eliminar el botón de refrescar: arrastrar hacia abajo
 * estando arriba del todo actualiza conteos/lista/escaneo
 * según la pantalla. Sin librerías, con las vistas de
 * siempre.
 *
 * Reglas para no estorbar:
 * - Solo se activa si la lista de adentro está arriba del
 *   todo y el arrastre es hacia abajo de verdad.
 * - Con selección múltiple o selector de destino no se
 *   activa (quien lo monta pasa [enabledProvider]).
 * - El contenido solo se desplaza visualmente; la lista no
 *   se reconstruye por el gesto, así la posición recordada
 *   y la selección quedan intactas.
 * - Sin botón visible, la acción «Actualizar» sigue
 *   disponible para lector de pantalla.
 */
object PullRefreshMath {
    /** Distancia (dp) que hay que jalar para soltar y actualizar. */
    const val THRESHOLD_DP = 72f

    /** Resistencia: el contenido se mueve la mitad que el dedo. */
    fun offsetForDrag(dragPx: Float, density: Float): Float {
        if (dragPx <= 0f) return 0f
        val max = 150f * density
        return (dragPx * 0.5f).coerceAtMost(max)
    }

    fun shouldRefresh(offsetPx: Float, density: Float): Boolean =
        offsetPx >= THRESHOLD_DP * density

    /** 0..1 para pintar el indicador mientras se jala. */
    fun progress(offsetPx: Float, density: Float): Float =
        (offsetPx / (THRESHOLD_DP * density)).coerceIn(0f, 1f)
}

class PullRefreshLayout(
    context: Context,
    private val pal: PromoPalette,
    private val enabledProvider: () -> Boolean,
    private val onRefresh: () -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val touchSlop =
        ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var refreshing = false
    private var offset = 0f
    private var animator: ValueAnimator? = null

    private val spinner = PullSpinnerView(context, pal)
    private val label = TextView(context).apply {
        text = L.t("Arrastra para actualizar")
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.accent)
        setPadding(dp(10), 0, 0, 0)
    }
    private val indicator = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = promoPill(context, pal, selected = false)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        alpha = 0f
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = dp(10) }
        addView(spinner, LinearLayout.LayoutParams(dp(22), dp(22)))
        addView(label)
    }

    init {
        // El indicador va detrás del contenido: al jalar, el
        // contenido baja y lo descubre.
        addView(indicator)
        contentDescription = L.t("Actualizar")
    }

    private fun dp(v: Int) = (v * density).toInt()

    private fun content(): View? =
        (0 until childCount).map { getChildAt(it) }
            .firstOrNull { it !== indicator }

    /** ¿La lista de adentro está arriba del todo? */
    private fun childAtTop(): Boolean {
        val scrollable = findScrollable(content()) ?: return true
        return !scrollable.canScrollVertically(-1)
    }

    private fun findScrollable(view: View?): View? {
        if (view == null) return null
        if (view is AbsListView || view is ScrollView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findScrollable(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun canPull(): Boolean =
        !refreshing && enabledProvider() && childAtTop()

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                val dx = kotlin.math.abs(event.x - downX)
                if (!dragging && dy > touchSlop && dy > dx && canPull()) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                val dy = event.y - downY
                setOffset(PullRefreshMath.offsetForDrag(dy, density))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP &&
                    PullRefreshMath.shouldRefresh(offset, density)
                ) {
                    startRefreshing()
                } else {
                    animateOffsetTo(0f)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun setOffset(value: Float) {
        offset = value
        content()?.translationY = value
        val progress = PullRefreshMath.progress(value, density)
        indicator.alpha = progress
        indicator.translationY = (value - dp(56)).coerceAtLeast(0f) * 0.35f
        spinner.progress = progress
        label.text = when {
            refreshing -> L.t("Actualizando…")
            progress >= 1f -> L.t("Suelta para actualizar")
            else -> L.t("Arrastra para actualizar")
        }
    }

    private fun animateOffsetTo(target: Float, done: (() -> Unit)? = null) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(offset, target).apply {
            duration = 220
            addUpdateListener { setOffset(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(
                    animation: android.animation.Animator
                ) {
                    done?.invoke()
                }
            })
            start()
        }
    }

    /** Actualiza ya (gesto o lector de pantalla). */
    fun startRefreshing() {
        if (refreshing) return
        refreshing = true
        spinner.spinning = true
        label.text = L.t("Actualizando…")
        announceForAccessibility(L.t("Actualizando"))
        animateOffsetTo(dp(64).toFloat())
        runCatching { onRefresh() }
        // El refresco real sigue en segundo plano (conteos,
        // escaneo); el indicador se queda un momento honesto
        // y luego regresa solo.
        postDelayed({
            refreshing = false
            spinner.spinning = false
            animateOffsetTo(0f)
        }, 900)
    }

    override fun onInitializeAccessibilityNodeInfo(
        info: AccessibilityNodeInfo
    ) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(
                ACTION_REFRESH_ID, L.t("Actualizar")
            )
        )
    }

    override fun performAccessibilityAction(
        action: Int,
        arguments: android.os.Bundle?
    ): Boolean {
        if (action == ACTION_REFRESH_ID) {
            if (enabledProvider()) startRefreshing()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    companion object {
        private val ACTION_REFRESH_ID = View.generateViewId()
    }
}

/** Círculo turquesa que se llena al jalar y gira al actualizar. */
class PullSpinnerView(
    context: Context,
    private val pal: PromoPalette
) : View(context) {

    var progress: Float = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            if (!spinning) invalidate()
        }

    var spinning: Boolean = false
        set(v) {
            field = v
            if (v) postInvalidateOnAnimation() else invalidate()
        }

    private var angle = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val stroke = 3f * resources.displayMetrics.density
        paint.strokeWidth = stroke
        val inset = stroke
        val rect = RectF(inset, inset, width - inset, height - inset)
        // Pista tenue completa.
        paint.color = pal.panelStroke
        canvas.drawArc(rect, 0f, 360f, false, paint)
        // Arco turquesa según avance, o girando al actualizar.
        paint.color = pal.accent
        if (spinning) {
            angle = (angle + 14f) % 360f
            canvas.drawArc(rect, angle, 270f, false, paint)
            postInvalidateOnAnimation()
        } else if (progress > 0f) {
            canvas.drawArc(rect, -90f, 360f * progress, false, paint)
        }
    }
}
