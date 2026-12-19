package com.plumafiles.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pulido del reproductor (v1.1.4): reglas puras
 * para tema por carátula, mini-reproductor y estadísticas.
 * Sin Android: se prueban en JVM.
 */
/**
 * Beta8 (captura de Kevin, carátula gris): contraste de
 * botones sobre el tema de carátula. Un acento neutro
 * (gris/blanco/negro, saturación baja) no sirve de fondo
 * de botón porque se funde con el fondo gris; ahí manda
 * el degradado promo. El icono sobre un acento vivo se
 * pinta blanco u oscuro según luminancia (amarillo vivo
 * con icono blanco no se veía).
 */
fun coverAccentIsNeutral(argb: Int): Boolean {
    val r = (argb shr 16) and 0xFF
    val g = (argb shr 8) and 0xFF
    val b = argb and 0xFF
    val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
    if (mx == 0) return true
    return (mx - mn).toFloat() / mx < 0.25f
}

/** Luminancia relativa 0..1 (aprox. gamma 2.2). */
fun relativeLuminance(argb: Int): Float {
    fun ch(v: Int): Float {
        val f = v / 255f
        return f * f
    }
    return 0.2126f * ch((argb shr 16) and 0xFF) +
        0.7152f * ch((argb shr 8) and 0xFF) +
        0.0722f * ch(argb and 0xFF)
}

/** Icono legible sobre [background]: blanco u oscuro. */
fun iconColorOn(background: Int): Int =
    if (relativeLuminance(background) > 0.35f) {
        (0xFF shl 24) or (13 shl 16) or (27 shl 8) or 76
    } else {
        (0xFF shl 24) or 0xFFFFFF
    }

data class CoverTheme(
    val top: Int,
    val mid: Int,
    val bottom: Int,
    val accent: Int,
    /** Paradas del degradado multicolor (3 a 5). */
    val stops: List<Int> = listOf(top, mid, bottom)
)

private data class Hsv(val h: Float, val s: Float, val v: Float)

private fun rgbToHsv(r: Int, g: Int, b: Int): Hsv {
    val rf = r / 255f; val gf = g / 255f; val bf = b / 255f
    val mx = max(rf, max(gf, bf)); val mn = min(rf, min(gf, bf))
    val d = mx - mn
    val h = when {
        d == 0f -> 0f
        mx == rf -> (60f * ((gf - bf) / d) + 360f) % 360f
        mx == gf -> 60f * ((bf - rf) / d) + 120f
        else -> 60f * ((rf - gf) / d) + 240f
    }
    return Hsv(h, if (mx == 0f) 0f else d / mx, mx)
}

private fun hsvToRgb(hIn: Float, sIn: Float, vIn: Float): Int {
    val h = ((hIn % 360f) + 360f) % 360f
    val s = sIn.coerceIn(0f, 1f); val v = vIn.coerceIn(0f, 1f)
    val c = v * s; val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = v - c
    val (r, g, b) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    fun ch(f: Float) = ((f + m) * 255f).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
}

/**
 * Tema con VARIOS colores dominantes (v1.1.4; Kevin:
 * «que tome todos los colores dominantes, no solo uno»).
 * Antes mandaba un solo tono vibrante y el degradado
 * corría el tono +18/+36: la piel de Rammstein salía
 * verde y un reflejo verde chiquito de Discovery
 * pintaba todo verde. Ahora:
 * - Se agrupan los píxeles por tono (24 casillas) y
 *   los neutros cuentan: negro, blanco y gris son
 *   grupos propios (una carátula blanco/negro da tema
 *   neutro, no un acento inventado).
 * - Cada grupo pesa por área, con empuje por
 *   saturación para que acentos vivos de poca área
 *   (verde/amarillo/naranja/rojo de Discovery sobre
 *   negro/cromo) entren como paradas sin tapar al
 *   dominante; un reflejo diminuto (<6% del peso)
 *   queda fuera.
 * - El color de cada parada es el promedio real del
 *   grupo: el tono NO se corre ni se fuerza la
 *   saturación, solo se acota el brillo para que el
 *   texto siga legible (oscuro: V 0.18–0.56, texto
 *   blanco; claro: V 0.80–0.98, texto oscuro).
 * - Hasta 5 paradas ponderadas en degradado.
 */
fun coverTheme(pixels: IntArray, dark: Boolean): CoverTheme? {
    if (pixels.isEmpty()) return null
    // 0..23 tonos cromáticos, 24 negro, 25 blanco, 26 gris.
    val weight = FloatArray(27)
    val sumR = LongArray(27); val sumG = LongArray(27)
    val sumB = LongArray(27); val count = IntArray(27)
    var totalWeight = 0f
    for (p in pixels) {
        if ((p ushr 24) < 128) continue
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        val hsv = rgbToHsv(r, g, b)
        val bin = if (hsv.s < 0.16f) when {
            hsv.v < 0.20f -> 24
            hsv.v > 0.85f -> 25
            else -> 26
        } else (hsv.h / 15f).toInt().coerceIn(0, 23)
        // Área manda; lo vivo empuja sin dominar solo.
        val w = 0.30f + 2.2f * hsv.s * hsv.s
        weight[bin] += w; totalWeight += w
        sumR[bin] += r; sumG[bin] += g; sumB[bin] += b
        count[bin]++
    }
    if (totalWeight == 0f) return null
    // Elegir grupos por peso; tonos vecinos cuentan
    // como el mismo color (no repetir paradas).
    val order = (0..26).filter { count[it] > 0 }
        .sortedByDescending { weight[it] }
    val picked = mutableListOf<Int>()
    for (bin in order) {
        if (picked.size >= 5) break
        if (weight[bin] < totalWeight * 0.06f &&
            picked.isNotEmpty()) continue
        if (bin < 24 && picked.any { other ->
                other < 24 && min(
                    abs(other - bin), 24 - abs(other - bin)
                ) <= 1
            }) continue
        picked.add(bin)
    }
    if (picked.isEmpty()) return null
    fun avgHsv(bin: Int): Hsv = rgbToHsv(
        (sumR[bin] / count[bin]).toInt(),
        (sumG[bin] / count[bin]).toInt(),
        (sumB[bin] / count[bin]).toInt()
    )
    fun stopColor(bin: Int): Int {
        val hsv = avgHsv(bin)
        return if (dark) hsvToRgb(
            hsv.h, min(hsv.s * 1.10f, 0.88f),
            0.18f + 0.38f * hsv.v
        ) else hsvToRgb(
            hsv.h, min(hsv.s * 0.75f, 0.55f),
            0.80f + 0.18f * hsv.v
        )
    }
    val stops = picked.map { stopColor(it) }.toMutableList()
    // Mínimo tres paradas: sombras del dominante,
    // mismo tono, solo cambia el brillo.
    if (stops.size < 3) {
        val hsv = avgHsv(picked[0])
        val baseV = if (dark) 0.18f + 0.38f * hsv.v
            else 0.80f + 0.18f * hsv.v
        val sat = if (dark) min(hsv.s * 1.10f, 0.88f)
            else min(hsv.s * 0.75f, 0.55f)
        while (stops.size < 3) {
            val f = if (dark) 0.65f else 1.0f
            val v = if (dark) baseV * f * f
                else min(0.98f, baseV + 0.06f * stops.size)
            stops.add(hsvToRgb(hsv.h, sat, v))
            if (dark) break
        }
        if (stops.size < 3) {
            stops.add(hsvToRgb(hsv.h, sat, baseV * 0.42f))
        }
    }
    // Acento: grupo cromático de más peso, tono exacto.
    val accentBin = picked.firstOrNull { it < 24 }
    val accent = if (accentBin != null) {
        val hsv = avgHsv(accentBin)
        if (dark) hsvToRgb(
            hsv.h, min(max(hsv.s, 0.55f), 0.90f), 0.92f
        ) else hsvToRgb(
            hsv.h, min(max(hsv.s, 0.60f), 0.85f), 0.55f
        )
    } else stops[0]
    return CoverTheme(
        top = stops.first(),
        mid = stops[stops.size / 2],
        bottom = stops.last(),
        accent = accent,
        stops = stops
    )
}

/** Fracción 0..1 para la barra del mini-reproductor. */
fun miniProgressFraction(positionMs: Long, durationMs: Long): Float =
    if (durationMs <= 0L) 0f
    else (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)

/** Porcentaje entero de una parte sobre el total. */
fun statsPercent(part: Int, total: Int): Int =
    if (total <= 0 || part <= 0) 0
    else ((part * 100f / total) + 0.5f).toInt().coerceIn(0, 100)

/** Ancho relativo de barra en estadísticas (mínimo visible). */
fun statsBarFraction(value: Int, maxValue: Int): Float =
    if (maxValue <= 0 || value <= 0) 0f
    else max(0.06f, value.toFloat() / maxValue.toFloat())
        .coerceIn(0f, 1f)

/** Dirección del fade al deslizar: -1 siguiente, 1 anterior, 0 no. */
fun swipeFadeDirection(dxPx: Float, thresholdPx: Float): Int =
    when {
        dxPx < -thresholdPx -> -1
        dxPx > thresholdPx -> 1
        else -> 0
    }
