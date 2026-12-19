package com.plumafiles.app

import java.util.Locale

/** Beta7: presentación de archivos en la categoría Audio. */
object AudioMetaModel {
    fun displayName(name: String): String =
        name.substringBeforeLast('.', name).ifBlank { name }

    fun typeLabel(extension: String): String? = when (extension.lowercase(Locale.US)) {
        "flac" -> "FLAC"
        "mp3" -> "MP3"
        else -> null
    }

    fun subtitle(extension: String, sampleRate: Int, durationMs: Long): String? {
        val type = typeLabel(extension) ?: return null
        return listOfNotNull(
            type,
            sampleRateLabel(sampleRate),
            durationLabel(durationMs)
        ).joinToString(" · ")
    }

    fun durationLabel(durationMs: Long): String? {
        if (durationMs <= 0) return null
        val total = (durationMs + 500) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    /** STREAMINFO: tasa de 20 bits tras fLaC + cabecera. */
    fun parseFlacSampleRate(bytes: ByteArray): Int {
        val marker = indexOf(bytes, byteArrayOf(0x66, 0x4c, 0x61, 0x43), 4096)
        if (marker < 0) return 0
        val at = marker + 4 + 4 + 10
        if (at + 3 > bytes.size) return 0
        val rate = ((bytes[at].toInt() and 0xff) shl 12) or
            ((bytes[at + 1].toInt() and 0xff) shl 4) or
            ((bytes[at + 2].toInt() and 0xf0) ushr 4)
        return if (rate in 1_000..768_000) rate else 0
    }

    /** Primera trama MP3 válida, saltando ID3v2 si lo hay. */
    fun parseMp3SampleRate(bytes: ByteArray): Int {
        var start = 0
        if (bytes.size >= 10 && bytes[0] == 'I'.code.toByte() &&
            bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()
        ) {
            val size = ((bytes[6].toInt() and 0x7f) shl 21) or
                ((bytes[7].toInt() and 0x7f) shl 14) or
                ((bytes[8].toInt() and 0x7f) shl 7) or
                (bytes[9].toInt() and 0x7f)
            start = 10 + size + if ((bytes[5].toInt() and 0x10) != 0) 10 else 0
        }
        val limit = minOf(bytes.size - 4, start + 262_144)
        var i = start.coerceAtLeast(0)
        while (i <= limit) {
            val b0 = bytes[i].toInt() and 0xff
            val b1 = bytes[i + 1].toInt() and 0xff
            val b2 = bytes[i + 2].toInt() and 0xff
            if (b0 == 0xff && (b1 and 0xe0) == 0xe0) {
                val version = (b1 ushr 3) and 0x03
                val layer = (b1 ushr 1) and 0x03
                val rateIndex = (b2 ushr 2) and 0x03
                if (version != 1 && layer != 0 && rateIndex != 3) {
                    val base = intArrayOf(44100, 48000, 32000)[rateIndex]
                    return when (version) {
                        3 -> base          // MPEG-1
                        2 -> base / 2      // MPEG-2
                        0 -> base / 4      // MPEG-2.5
                        else -> 0
                    }
                }
            }
            i++
        }
        return 0
    }

    private fun indexOf(bytes: ByteArray, needle: ByteArray, maxStart: Int): Int {
        val limit = minOf(bytes.size - needle.size, maxStart)
        for (i in 0..limit) {
            if (needle.indices.all { bytes[i + it] == needle[it] }) return i
        }
        return -1
    }
}
