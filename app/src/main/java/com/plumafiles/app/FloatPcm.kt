package com.plumafiles.app

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Codificaciones PCM de Media3 (C.ENCODING_*): 8 bits=3,
// 16=2, 16BE=268435456, 24=21, 24BE=1342177280, 32=22,
// 32BE=1610612736, float=4.

/**
 * Conversión PCM → float 32 (pura, probada en JVM).
 * El motor v1.1.4 procesa siempre en float: la entrada
 * decodificada (8/16/24/32 bits o float) se convierte
 * sin bajar a 16 bits, pasa por el EQ Rust en float y
 * sale a AudioTrack en float.
 */
object FloatPcm {
    fun bytesPerSample(encoding: Int): Int = when (encoding) {
        3 -> 1
        2, 268435456 -> 2
        21, 1342177280 -> 3
        22, 1610612736,
        4 -> 4
        else -> 0
    }

    fun isPcm(encoding: Int): Boolean = bytesPerSample(encoding) > 0

    /** Lee una muestra en [at] y la devuelve en -1..1. */
    fun decode(input: ByteBuffer, at: Int, encoding: Int): Float =
        when (encoding) {
            3 ->
                ((input.get(at).toInt() and 0xFF) - 128) / 128f
            2 -> {
                val v = (input.get(at).toInt() and 0xFF) or
                    (input.get(at + 1).toInt() shl 8)
                v.toShort().toInt() / 32768f
            }
            268435456 -> {
                val v = (input.get(at).toInt() shl 8) or
                    (input.get(at + 1).toInt() and 0xFF)
                v.toShort().toInt() / 32768f
            }
            21 -> {
                var v = (input.get(at).toInt() and 0xFF) or
                    ((input.get(at + 1).toInt() and 0xFF) shl 8) or
                    (input.get(at + 2).toInt() shl 16)
                if (v and 0x800000 != 0) v = v or -0x1000000
                v / 8388608f
            }
            1342177280 -> {
                var v = (input.get(at).toInt() shl 16) or
                    ((input.get(at + 1).toInt() and 0xFF) shl 8) or
                    (input.get(at + 2).toInt() and 0xFF)
                if (v and 0x800000 != 0) v = v or -0x1000000
                v / 8388608f
            }
            22 -> {
                val v = (input.get(at).toInt() and 0xFF) or
                    ((input.get(at + 1).toInt() and 0xFF) shl 8) or
                    ((input.get(at + 2).toInt() and 0xFF) shl 16) or
                    (input.get(at + 3).toInt() shl 24)
                (v / 2147483648.0).toFloat()
            }
            1610612736 -> {
                val v = (input.get(at).toInt() shl 24) or
                    ((input.get(at + 1).toInt() and 0xFF) shl 16) or
                    ((input.get(at + 2).toInt() and 0xFF) shl 8) or
                    (input.get(at + 3).toInt() and 0xFF)
                (v / 2147483648.0).toFloat()
            }
            4 -> {
                val bits = (input.get(at).toInt() and 0xFF) or
                    ((input.get(at + 1).toInt() and 0xFF) shl 8) or
                    ((input.get(at + 2).toInt() and 0xFF) shl 16) or
                    (input.get(at + 3).toInt() shl 24)
                Float.fromBits(bits)
            }
            else -> 0f
        }

    /**
     * Convierte el bloque [input] (posición..límite) a float
     * little-endian en un buffer directo nuevo, listo para
     * el EQ Rust y para AudioTrack float. Solo cuadros
     * completos; un resto parcial se ignora.
     */
    fun toFloatBuffer(
        input: ByteBuffer,
        encoding: Int,
        channels: Int
    ): ByteBuffer = toFloatBufferInto(input, encoding, channels, null)

    /**
     * Igual que [toFloatBuffer], pero reutiliza [reusable]
     * si cabe (auditoría v1.1.4: antes se asignaba un buffer
     * directo nuevo por bloque, presión innecesaria en
     * reproducción continua). Solo crece cuando un bloque
     * mayor lo exige; el contenido anterior se pisa entero
     * y posición/límite quedan listos para consumir. El
     * llamador no debe reutilizarlo mientras el sink aún
     * no consuma el bloque anterior.
     */
    fun toFloatBufferInto(
        input: ByteBuffer,
        encoding: Int,
        channels: Int,
        reusable: ByteBuffer?
    ): ByteBuffer {
        val bps = bytesPerSample(encoding)
        val frameBytes = bps * channels
        if (bps == 0 || channels <= 0 || frameBytes == 0) {
            return ByteBuffer.allocateDirect(0)
                .order(ByteOrder.LITTLE_ENDIAN)
        }
        val frames = input.remaining() / frameBytes
        val needed = frames * channels * 4
        val out = if (reusable != null &&
            reusable.isDirect && reusable.capacity() >= needed
        ) {
            reusable
        } else {
            ByteBuffer.allocateDirect(needed)
        }
        out.clear()
        out.order(ByteOrder.LITTLE_ENDIAN)
        out.limit(needed)
        val start = input.position()
        for (i in 0 until frames * channels) {
            out.putFloat(i * 4, decode(input, start + i * bps, encoding))
        }
        out.position(0)
        return out
    }

    /**
     * Atenuación DVC en las muestras float, tras el EQ
     * (v1.1.4): antes iba en el volumen del
     * sink, pero Media3 ignora setVolume si el valor no
     * cambia, así que la atenuación podía no llegar al
     * AudioTrack. En las muestras siempre se aplica.
     * Rampa lineal de [fromGain] a [toGain] a lo largo
     * del bloque: cambiar de volumen no hace clic.
     * Posición y límite del buffer no se tocan.
     */
    fun scaleFloatInPlace(
        buffer: ByteBuffer,
        channels: Int,
        fromGain: Float,
        toGain: Float
    ) {
        if (channels <= 0) return
        val from = if (fromGain.isFinite()) fromGain else 1f
        val to = if (toGain.isFinite()) toGain else 1f
        if (from == 1f && to == 1f) return
        val start = buffer.position()
        val frames = buffer.remaining() / (4 * channels)
        if (frames == 0) return
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until frames) {
            val gain = from + (to - from) *
                (frame + 1).toFloat() / frames
            for (ch in 0 until channels) {
                val at = start + (frame * channels + ch) * 4
                buffer.putFloat(at, buffer.getFloat(at) * gain)
            }
        }
    }
}

