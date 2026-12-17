package com.plumafiles.app

/** Reglas puras del x2 manteniendo el borde (v0.3.41):
 *  tocar y mantener el borde izquierdo o derecho acelera
 *  a 2× mientras el dedo esté; al soltar, velocidad normal.
 *  Un toque corto muestra/oculta controles y el doble
 *  toque a izquierda/derecha retrocede/adelanta 10 s
 *  (restaurado en v1.0.1, sin botones ±10). */
object VideoHoldRules {
    const val HOLD_MS = 300L
    const val EDGE_FRACTION = 0.14f
    const val HOLD_SPEED = 2f
    const val NORMAL_SPEED = 1f

    fun isEdge(x: Float, width: Int): Boolean {
        if (width <= 0) return false
        val edge = width * EDGE_FRACTION
        return x <= edge || x >= width - edge
    }

    fun shouldActivate(
        downAtMs: Long, nowMs: Long, edge: Boolean, playing: Boolean
    ): Boolean = edge && playing && nowMs - downAtMs >= HOLD_MS

    const val SEEK_MS = 10_000L

    /** Doble toque: mitad izquierda retrocede, derecha adelanta. */
    fun seekDeltaMs(x: Float, width: Int): Long =
        if (width > 0 && x < width / 2f) -SEEK_MS else SEEK_MS

    /** Destino del salto, sin salirse del video. */
    fun seekTargetMs(positionMs: Long, deltaMs: Long, durationMs: Long): Long {
        val target = maxOf(0L, positionMs + deltaMs)
        return if (durationMs > 0) minOf(target, durationMs) else target
    }

    /**
     * Swipe horizontal en video (v1.0.3; dirección invertida
     * en v1.0.4 a pedido del autor): deslizar a la izquierda
     * = video siguiente (+1), a la derecha = anterior (-1).
     * Exige
     * recorrido y velocidad mínimos y que domine lo
     * horizontal, para no pelear con el doble toque ±10 s,
     * el borde 2× ni el toque de controles. 0 = no es swipe.
     */
    fun swipeDirection(
        dxPx: Float,
        dyPx: Float,
        velocityXPxPerSec: Float,
        minDistancePx: Float
    ): Int {
        if (kotlin.math.abs(dxPx) < minDistancePx) return 0
        if (kotlin.math.abs(dxPx) < kotlin.math.abs(dyPx) * 1.5f) return 0
        if (kotlin.math.abs(velocityXPxPerSec) < 350f) return 0
        return if (dxPx < 0f) 1 else -1
    }
}
