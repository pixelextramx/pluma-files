package com.plumafiles.app

import kotlin.math.max
import kotlin.math.min

/**
 * Matemáticas puras de la vista de impresión Office (v0.3.16):
 * zoom anclado a los dedos, límites de desplazamiento,
 * paginación por alturas y anchos de columna Excel. Sin
 * Android, para probarlas en JVM.
 */
object OfficePrintMath {

    /** Vista fija por tipo (v0.3.41, pedido de el usuario):
     *  Word y Excel en impresión, PowerPoint en lectura.
     *  Sin botones de vista en ninguno. */
    fun officePrintMode(ext: String): Boolean = ext != "pptx"

    const val MIN_SCALE = 1f
    const val MAX_SCALE = 4f
    const val DOUBLE_TAP_SCALE = 2.5f

    fun clampScale(scale: Float): Float =
        scale.coerceIn(MIN_SCALE, MAX_SCALE)

    /**
     * Traslación permitida en un eje: si el contenido ampliado
     * es menor que la ventana, va centrado; si es mayor, no
     * deja huecos en los bordes.
     */
    fun clampTranslation(
        translation: Float, viewport: Float, contentScaled: Float
    ): Float {
        if (viewport <= 0f || contentScaled <= 0f) return 0f
        return if (contentScaled <= viewport) {
            (viewport - contentScaled) / 2f
        } else {
            translation.coerceIn(viewport - contentScaled, 0f)
        }
    }

    /**
     * Nueva traslación al cambiar la escala manteniendo fijo el
     * punto de la pantalla bajo los dedos (foco del pellizco o
     * del doble toque).
     */
    fun zoomTranslation(
        oldScale: Float, newScale: Float,
        focus: Float, translation: Float
    ): Float {
        if (oldScale <= 0f) return translation
        return focus - (focus - translation) * (newScale / oldScale)
    }

    /** Doble toque: 1× ↔ 2.5×. */
    fun doubleTapTarget(currentScale: Float): Float =
        if (currentScale > 1.05f) MIN_SCALE else DOUBLE_TAP_SCALE

    /**
     * Reparte bloques en páginas por su altura medida.
     * [breakBefore] trae los índices que fuerzan hoja nueva
     * (saltos de página del documento). Un bloque más alto que
     * la página va solo en su hoja, nunca se pierde ni cicla.
     * Devuelve rangos de índices por página.
     */
    fun paginate(
        heights: List<Float>,
        pageHeight: Float,
        breakBefore: Set<Int> = emptySet()
    ): List<IntRange> {
        if (heights.isEmpty()) return emptyList()
        if (pageHeight <= 0f) return listOf(0..heights.lastIndex)
        val pages = mutableListOf<IntRange>()
        var start = 0
        var used = 0f
        for (i in heights.indices) {
            val h = max(0f, heights[i])
            val forced = i in breakBefore && i > start
            val overflow = used > 0f && used + h > pageHeight
            if (forced || overflow) {
                pages.add(start until i)
                start = i
                used = 0f
            }
            used += h
        }
        pages.add(start..heights.lastIndex)
        return pages
    }

    /**
     * Ancho de columna Excel (en caracteres de la fuente por
     * defecto) a puntos: píxeles ≈ caracteres×7+5 a 96 dpi,
     * puntos = píxeles×0.75.
     */
    fun excelColWidthPt(widthChars: Double): Double {
        val chars = if (widthChars > 0.0) widthChars else 8.43
        return (chars * 7.0 + 5.0) * 0.75
    }

    /** Factor para que el contenido quepa en el ancho útil sin
     *  deformarse (solo encoge, nunca estira). */
    fun fitWidthFactor(contentWidth: Double, usableWidth: Double): Double {
        if (contentWidth <= 0.0 || usableWidth <= 0.0) return 1.0
        return min(1.0, usableWidth / contentWidth)
    }

    /**
     * Escala (píxeles por punto) para que la hoja completa
     * quepa en el espacio disponible sin cortarse, vertical u
     * horizontal, respetando su proporción.
     */
    fun fitPageScale(
        availableWidthPx: Double, availableHeightPx: Double,
        pageWidthPt: Double, pageHeightPt: Double
    ): Double {
        if (availableWidthPx <= 0.0 || pageWidthPt <= 0.0) return 1.0
        val byWidth = availableWidthPx / pageWidthPt
        if (availableHeightPx <= 0.0 || pageHeightPt <= 0.0) return byWidth
        return min(byWidth, availableHeightPx / pageHeightPt)
    }
}
