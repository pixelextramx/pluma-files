package com.plumafiles.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * Visor de iconos .ico (v0.3.0): parseo propio y ligero, sin
 * librerías. Un ICO guarda el mismo icono en varios tamaños;
 * cada entrada puede ser un PNG completo (típico en 256×256) o
 * un BMP/DIB clásico (con su máscara AND de transparencia).
 * Pluma muestra el tamaño más grande que traiga el archivo.
 * El SVG no se toca: el usuario pidió solo ICO.
 */

sealed class IcoImage {
    abstract val sizes: List<Pair<Int, Int>>

    /** La entrada mayor es un PNG: lo decodifica Android. */
    data class Png(
        val bytes: ByteArray,
        override val sizes: List<Pair<Int, Int>>
    ) : IcoImage()

    /** La entrada mayor es BMP/DIB: píxeles ARGB ya decodificados. */
    data class Pixels(
        val width: Int,
        val height: Int,
        val argb: IntArray,
        override val sizes: List<Pair<Int, Int>>
    ) : IcoImage()
}

object IcoParser {

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)

    private fun i32(b: ByteArray, off: Int): Int = u32(b, off).toInt()

    /** Decodifica la entrada mayor del ICO, o null si está dañado. */
    fun decode(bytes: ByteArray): IcoImage? {
        // Cabecera ICONDIR: reservado(0), tipo(1=icono, 2=cursor),
        // cantidad de entradas.
        if (bytes.size < 6) return null
        if (u16(bytes, 0) != 0) return null
        val type = u16(bytes, 2)
        if (type != 1 && type != 2) return null
        val count = u16(bytes, 4)
        if (count <= 0 || bytes.size < 6 + count * 16) return null

        data class Entry(
            val width: Int, val height: Int,
            val bytesInRes: Int, val offset: Int
        )

        val entries = ArrayList<Entry>(count)
        for (i in 0 until count) {
            val off = 6 + i * 16
            // Ancho/alto 0 significa 256.
            val w = bytes[off].toInt() and 0xFF
            val h = bytes[off + 1].toInt() and 0xFF
            val size = u32(bytes, off + 8)
            val imageOffset = u32(bytes, off + 12)
            if (size <= 0 || imageOffset < 0 ||
                imageOffset + size > bytes.size
            ) continue
            entries.add(
                Entry(
                    if (w == 0) 256 else w,
                    if (h == 0) 256 else h,
                    size.toInt(), imageOffset.toInt()
                )
            )
        }
        if (entries.isEmpty()) return null
        val sizes = entries.map { it.width to it.height }
            .distinct()
            .sortedBy { it.first * it.second }
        val best = entries.maxByOrNull { it.width * it.height }
            ?: return null
        val data = bytes.copyOfRange(
            best.offset, best.offset + best.bytesInRes
        )

        // Entrada PNG (firma \x89PNG): Android la decodifica.
        if (data.size >= 8 &&
            data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() &&
            data[2] == 'N'.code.toByte() && data[3] == 'G'.code.toByte()
        ) {
            return IcoImage.Png(data, sizes)
        }
        return decodeDib(data, sizes)
    }

    /** BMP/DIB clásico dentro del ICO (BITMAPINFOHEADER). */
    private fun decodeDib(
        data: ByteArray,
        sizes: List<Pair<Int, Int>>
    ): IcoImage.Pixels? {
        if (data.size < 40) return null
        val headerSize = u32(data, 0).toInt()
        if (headerSize < 40 || headerSize > data.size) return null
        val width = i32(data, 4)
        // En ICO el alto viene duplicado: imagen + máscara AND.
        val height = i32(data, 8) / 2
        val bitCount = u16(data, 14)
        val compression = u32(data, 16)
        if (width <= 0 || height <= 0 || width > 1024 || height > 1024) {
            return null
        }
        if (compression != 0L && compression != 3L) return null
        if (bitCount !in setOf(1, 4, 8, 16, 24, 32)) return null
        val colorsUsed = u32(data, 32).toInt()

        var pos = headerSize
        // Máscaras de bits BI_BITFIELDS (16/32 bpp): se asume el
        // orden BGRA/555 habitual y se saltan si vienen en el DIB.
        if (compression == 3L) pos += 12

        val palette = ArrayList<Int>()
        if (bitCount <= 8) {
            val colors = if (colorsUsed > 0) colorsUsed else 1 shl bitCount
            for (i in 0 until colors) {
                if (pos + 4 > data.size) return null
                val b = data[pos].toInt() and 0xFF
                val g = data[pos + 1].toInt() and 0xFF
                val r = data[pos + 2].toInt() and 0xFF
                palette.add((0xFF shl 24) or (r shl 16) or (g shl 8) or b)
                pos += 4
            }
        }

        val xorStride = ((width * bitCount + 31) / 32) * 4
        val andStride = ((width + 31) / 32) * 4
        if (pos + xorStride * height > data.size) return null
        val andStart = pos + xorStride * height
        val hasAndMask = andStart + andStride * height <= data.size

        val pixels = IntArray(width * height)
        var anyAlpha = false
        for (row in 0 until height) {
            // DIB clásico: filas de abajo hacia arriba.
            val srcRow = height - 1 - row
            val rowOff = pos + srcRow * xorStride
            for (x in 0 until width) {
                val argb = when (bitCount) {
                    32 -> {
                        val o = rowOff + x * 4
                        val b = data[o].toInt() and 0xFF
                        val g = data[o + 1].toInt() and 0xFF
                        val r = data[o + 2].toInt() and 0xFF
                        val a = data[o + 3].toInt() and 0xFF
                        if (a != 0) anyAlpha = true
                        (a shl 24) or (r shl 16) or (g shl 8) or b
                    }
                    24 -> {
                        val o = rowOff + x * 3
                        val b = data[o].toInt() and 0xFF
                        val g = data[o + 1].toInt() and 0xFF
                        val r = data[o + 2].toInt() and 0xFF
                        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                    16 -> {
                        val v = u16(data, rowOff + x * 2)
                        val r = ((v shr 10) and 0x1F) * 255 / 31
                        val g = ((v shr 5) and 0x1F) * 255 / 31
                        val b = (v and 0x1F) * 255 / 31
                        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                    8 -> palette.getOrElse(
                        data[rowOff + x].toInt() and 0xFF
                    ) { 0xFF000000.toInt() }
                    4 -> {
                        val byte = data[rowOff + x / 2].toInt() and 0xFF
                        val idx = if (x % 2 == 0) byte shr 4 else byte and 0x0F
                        palette.getOrElse(idx) { 0xFF000000.toInt() }
                    }
                    else -> { // 1 bpp
                        val byte = data[rowOff + x / 8].toInt() and 0xFF
                        val idx = (byte shr (7 - x % 8)) and 1
                        palette.getOrElse(idx) { 0xFF000000.toInt() }
                    }
                }
                pixels[row * width + x] = argb
            }
        }
        // Sin alfa útil (iconos viejos): manda la máscara AND,
        // donde el bit 1 significa transparente.
        if (!anyAlpha && hasAndMask) {
            for (row in 0 until height) {
                val srcRow = height - 1 - row
                val rowOff = andStart + srcRow * andStride
                for (x in 0 until width) {
                    val byte = data[rowOff + x / 8].toInt() and 0xFF
                    val transparent = (byte shr (7 - x % 8)) and 1 == 1
                    val idx = row * width + x
                    pixels[idx] = if (transparent) {
                        pixels[idx] and 0x00FFFFFF
                    } else {
                        pixels[idx] or (0xFF shl 24)
                    }
                }
            }
        } else if (!anyAlpha) {
            for (i in pixels.indices) {
                pixels[i] = pixels[i] or (0xFF shl 24)
            }
        }
        return IcoImage.Pixels(width, height, pixels, sizes)
    }
}

/** Bitmap del tamaño mayor del ICO + tamaños que trae, o null. */
fun decodeIcoBitmap(file: File): Pair<Bitmap, List<Pair<Int, Int>>>? {
    return try {
        if (!file.isFile || file.length() == 0L ||
            file.length() > 64L * 1024 * 1024
        ) return null
        when (val image = IcoParser.decode(file.readBytes())) {
            is IcoImage.Png -> {
                val bmp = BitmapFactory.decodeByteArray(
                    image.bytes, 0, image.bytes.size
                ) ?: return null
                bmp to image.sizes
            }
            is IcoImage.Pixels -> {
                val bmp = Bitmap.createBitmap(
                    image.argb, image.width, image.height,
                    Bitmap.Config.ARGB_8888
                )
                bmp to image.sizes
            }
            null -> null
        }
    } catch (e: Throwable) {
        null
    }
}
