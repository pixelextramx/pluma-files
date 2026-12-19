package com.plumafiles.app

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodificador propio FLAC + MP3 en Rust (v1.1.4, pedido
 * por Kevin tipo Poweramp: «que la música se escuche
 * como es», sin depender del decodificador de Android).
 *
 * ExoPlayer sigue mandando extractor, cola, seek,
 * gapless (encoderDelay/padding los recorta el sink como
 * antes), crossfade, posición y segundo plano. Este
 * renderer va ANTES del de MediaCodec en la fábrica: si
 * la pista es FLAC (con STREAMINFO del extractor) o MP3,
 * decodifica Rust a PCM float 32 y entra al mismo sink
 * float + EQ de v1.1.4. AAC/OGG/WAV y video siguen con
 * Android como siempre. Sin normalizador.
 *
 * Si el decodificador Rust no puede con un formato
 * concreto (FLAC sin STREAMINFO, p. ej. dentro de MP4),
 * supportsFormat lo deja pasar y MediaCodec lo cubre:
 * la música jamás se queda sin sonar por esto.
 */
object DecoderNative {
    val available: Boolean = EqNative.available

    @JvmStatic
    external fun decCreate(
        kind: Int, sampleRate: Int, channels: Int,
        extraAddress: Long, extraLen: Int
    ): Long

    @JvmStatic
    external fun decDestroy(handle: Long)

    @JvmStatic
    external fun decReset(handle: Long)

    @JvmStatic
    external fun decSampleRate(handle: Long): Int

    @JvmStatic
    external fun decChannels(handle: Long): Int

    @JvmStatic
    external fun decDecode(
        handle: Long, address: Long, byteCount: Int
    ): Int

    @JvmStatic
    external fun decCopy(
        handle: Long, address: Long, floatCapacity: Int
    ): Int
}

class PlumaDecoderException(message: String) :
    DecoderException(message)

@UnstableApi
class RustAudioDecoder(format: Format) :
    SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer,
        PlumaDecoderException>(
        // SimpleDecoder rellena los arreglos llamando a
        // createInputBuffer/createOutputBuffer.
        @Suppress("UNCHECKED_CAST")
        (arrayOfNulls<DecoderInputBuffer>(INPUT_BUFFERS)
            as Array<DecoderInputBuffer>),
        @Suppress("UNCHECKED_CAST")
        (arrayOfNulls<SimpleDecoderOutputBuffer>(OUTPUT_BUFFERS)
            as Array<SimpleDecoderOutputBuffer>)
    ) {

    private val kind = RustDecoderRules.kindForMime(format.sampleMimeType)
    private var handle: Long = 0
    val sampleRate: Int
    val channels: Int
    private var lastFrames = 0
    private var consecutiveErrors = 0
    private var hadSuccessfulFrame = false

    init {
        setInitialInputBufferSize(64 * 1024)
        val extra = format.initializationData.firstOrNull()
        var extraBuffer: ByteBuffer? = null
        var extraAddress = 0L
        var extraLen = 0
        if (kind == RustDecoderRules.KIND_FLAC && extra != null) {
            extraBuffer = ByteBuffer.allocateDirect(extra.size)
            extraBuffer.put(extra)
            extraBuffer.flip()
            extraAddress = Pointer.nativeValue(
                Native.getDirectBufferPointer(extraBuffer)
            )
            extraLen = extra.size
        }
        handle = if (DecoderNative.available) {
            runCatching {
                DecoderNative.decCreate(
                    kind, format.sampleRate, format.channelCount,
                    extraAddress, extraLen
                )
            }.getOrDefault(0L)
        } else {
            0L
        }
        // Referencia viva hasta crear (el STREAMINFO ya se
        // copió en Rust).
        extraBuffer?.clear()
        if (handle == 0L) {
            throw PlumaDecoderException(
                "decodificador Rust no pudo con el formato"
            )
        }
        sampleRate = DecoderNative.decSampleRate(handle)
            .takeIf { it > 0 } ?: format.sampleRate
        channels = DecoderNative.decChannels(handle)
            .takeIf { it > 0 } ?: format.channelCount
    }

    override fun getName(): String = "PlumaRustDecoder"

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(
            DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT
        )

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer { releaseOutputBuffer(it) }

    override fun createUnexpectedDecodeException(
        error: Throwable
    ): PlumaDecoderException =
        PlumaDecoderException(error.message ?: "decode")

    override fun decode(
        input: DecoderInputBuffer,
        output: SimpleDecoderOutputBuffer,
        reset: Boolean
    ): PlumaDecoderException? {
        if (reset) {
            runCatching { DecoderNative.decReset(handle) }
            consecutiveErrors = 0
        }
        if (input.isEndOfStream) {
            output.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
            return null
        }
        val data = input.data
            ?: return PlumaDecoderException("sin datos")
        val byteCount = data.remaining()
        val address = if (byteCount > 0 && data.isDirect) {
            Pointer.nativeValue(Native.getDirectBufferPointer(data))
        } else {
            0L
        }
        val frames = if (address != 0L) {
            runCatching {
                DecoderNative.decDecode(handle, address, byteCount)
            }.getOrDefault(-1)
        } else {
            -1
        }
        if (frames < 0) {
            consecutiveErrors++
            if (RustDecoderRules.shouldGiveUp(
                    consecutiveErrors, hadSuccessfulFrame
                )
            ) {
                // Beta6: rendirse dispara el fallback al
                // decodificador de Android (el coordinador
                // reconstruye sin este renderer y sigue en
                // la misma canción y segundo).
                return PlumaDecoderException(
                    "tramas ilegibles seguidas"
                )
            }
            // Silencio de esta trama: la canción sigue.
            val silence = RustDecoderRules.silenceFrames(
                kind, lastFrames
            )
            val out = output.init(input.timeUs, silence * channels * 4)
            out.order(ByteOrder.LITTLE_ENDIAN)
            out.position(silence * channels * 4)
            out.flip()
            return null
        }
        consecutiveErrors = 0
        if (frames > 0) {
            lastFrames = frames
            hadSuccessfulFrame = true
        }
        val floatCount = frames * channels
        val out = output.init(input.timeUs, floatCount * 4)
        out.order(ByteOrder.LITTLE_ENDIAN)
        if (floatCount > 0) {
            val outAddress = Pointer.nativeValue(
                Native.getDirectBufferPointer(out)
            )
            val copied = runCatching {
                DecoderNative.decCopy(handle, outAddress, floatCount)
            }.getOrDefault(0)
            out.position(copied * 4)
        } else {
            out.position(0)
        }
        out.flip()
        return null
    }

    override fun release() {
        super.release()
        if (handle != 0L) {
            runCatching { DecoderNative.decDestroy(handle) }
            handle = 0
        }
    }

    private companion object {
        const val INPUT_BUFFERS = 4
        const val OUTPUT_BUFFERS = 4
    }
}

@UnstableApi
class RustAudioRenderer(
    handler: Handler?,
    listener: AudioRendererEventListener?,
    audioSink: AudioSink
) : DecoderAudioRenderer<RustAudioDecoder>(
    handler, listener, audioSink
) {
    override fun getName(): String = "PlumaRustAudioRenderer"

    override fun supportsFormatInternal(format: Format): Int {
        val initSize = format.initializationData
            .firstOrNull()?.size ?: 0
        return if (DecoderNative.available &&
            RustDecoderRules.canDecode(
                format.sampleMimeType, format.sampleRate,
                format.channelCount, initSize
            )
        ) {
            RendererCapabilities.create(
                C.FORMAT_HANDLED,
                RendererCapabilities.ADAPTIVE_SEAMLESS,
                RendererCapabilities.TUNNELING_NOT_SUPPORTED
            )
        } else {
            RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        }
    }

    override fun createDecoder(
        format: Format,
        cryptoConfig: CryptoConfig?
    ): RustAudioDecoder = RustAudioDecoder(format)

    override fun getOutputFormat(
        decoder: RustAudioDecoder
    ): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(decoder.sampleRate)
        .setChannelCount(decoder.channels)
        .setPcmEncoding(C.ENCODING_PCM_FLOAT)
        .build()
}
