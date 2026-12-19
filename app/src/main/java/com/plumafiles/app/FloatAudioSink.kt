package com.plumafiles.app

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Motor de audio propio float 32 (v1.1.4, pedido por
 * Kevin tipo Poweramp): sink propio entre el decodificador
 * (MediaCodec vía ExoPlayer) y AudioTrack. Todo PCM se
 * convierte a float, pasa por el EQ Rust en float y se
 * entrega a DefaultAudioSink configurado en float, que
 * crea el AudioTrack float. Así el EQ jamás trabaja tras
 * un conversor a 16 bits, ni en FLAC de 24 bits.
 *
 * ExoPlayer sigue mandando cola, gapless, crossfade (dos
 * reproductores, cada uno con su sink), posición, pausa y
 * segundo plano: solo cambia dónde se procesa el audio.
 * Formatos no PCM (paso directo comprimido) van tal cual
 * al sink de siempre.
 */
@UnstableApi
class FloatAudioSink(
    context: Context,
    private val processor: PlumaEqProcessor,
    enableAudioTrackPlaybackParams: Boolean
) : AudioSink {

    private val delegate: AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(true)
        .setAudioTrackProvider(HiResAudioTrackProvider(context))
        .setEnableAudioTrackPlaybackParams(
            enableAudioTrackPlaybackParams
        )
        .build()

    private var passthrough = true
    private var inputEncoding = C.ENCODING_INVALID
    private var channels = 0

    // Ganancia DVC aplicada en las muestras float tras
    // el EQ (v1.1.4), con rampa entre bloques.
    // El volumen que manda ExoPlayer se guarda para la
    // ruta passthrough, donde no hay muestras que escalar.
    private var dvcGainApplied = 1f
    private var sinkVolume = 1f
    private var passthroughAttenuation = 1f

    // Bloque float ya convertido/EQ que el sink de salida
    // aún no consumió entero: se reintenta sin reconvertir.
    private var pending: ByteBuffer? = null
    private var pendingTimeUs = 0L
    private var pendingUnits = 0

    // Buffer float reutilizable (auditoría v1.1.4): crece
    // solo si llega un bloque mayor y se reusa entre
    // bloques ya consumidos, sin asignar por bloque.
    private var scratch: ByteBuffer? = null

    private fun floatFormat(format: Format): Format =
        format.buildUpon()
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .build()

    override fun setListener(listener: AudioSink.Listener) =
        delegate.setListener(listener)

    override fun setPlayerId(playerId: PlayerId?) =
        delegate.setPlayerId(playerId)

    override fun setClock(clock: Clock) = delegate.setClock(clock)

    override fun supportsFormat(format: Format): Boolean =
        if (FloatPcm.isPcm(format.pcmEncoding)) {
            delegate.supportsFormat(floatFormat(format))
        } else {
            delegate.supportsFormat(format)
        }

    override fun getFormatSupport(format: Format): Int =
        if (FloatPcm.isPcm(format.pcmEncoding)) {
            delegate.getFormatSupport(floatFormat(format))
        } else {
            delegate.getFormatSupport(format)
        }

    override fun getFormatOffloadSupport(
        format: Format
    ): AudioOffloadSupport =
        // Sin offload: el audio pasa siempre por el EQ.
        AudioOffloadSupport.DEFAULT_UNSUPPORTED

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
        delegate.getCurrentPositionUs(sourceEnded)

    override fun configure(
        inputFormat: Format,
        specifiedBufferSize: Int,
        outputChannels: IntArray?
    ) {
        pending = null
        processor.resetState()
        passthrough = !FloatPcm.isPcm(inputFormat.pcmEncoding) ||
            inputFormat.sampleRate <= 0 ||
            inputFormat.channelCount <= 0
        if (passthrough) {
            processor.markPassthrough()
            delegate.configure(
                inputFormat, specifiedBufferSize, outputChannels
            )
            passthroughAttenuation = DvcGain.attenuation
            delegate.setVolume(sinkVolume * passthroughAttenuation)
            return
        }
        inputEncoding = inputFormat.pcmEncoding
        channels = inputFormat.channelCount
        processor.configureFloat(
            inputFormat.sampleRate, inputFormat.channelCount
        )
        delegate.configure(
            floatFormat(inputFormat),
            specifiedBufferSize,
            outputChannels
        )
        // PCM float: la atenuación DVC va en las
        // muestras; el volumen del sink va limpio.
        delegate.setVolume(sinkVolume)
    }

    override fun play() = delegate.play()

    override fun handleDiscontinuity() {
        pending = null
        processor.resetState()
        delegate.handleDiscontinuity()
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (passthrough) {
            // Sin muestras que escalar: si la atenuación
            // DVC cambió sonando, se reaplica aquí, porque
            // ExoPlayer no reenvía un volumen igual.
            val att = DvcGain.attenuation
            if (att != passthroughAttenuation) {
                passthroughAttenuation = att
                delegate.setVolume(sinkVolume * att)
            }
            return delegate.handleBuffer(
                buffer, presentationTimeUs, encodedAccessUnitCount
            )
        }
        var block = pending
        if (block == null) {
            block = FloatPcm.toFloatBufferInto(
                buffer, inputEncoding, channels, scratch
            )
            scratch = block
            processor.processFloatInPlace(block)
            // Atenuación DVC tras el EQ, en las muestras:
            // siempre se aplica, con rampa sin clics.
            val targetGain = DvcGain.attenuation
            FloatPcm.scaleFloatInPlace(
                block, channels, dvcGainApplied, targetGain
            )
            dvcGainApplied = targetGain
            pending = block
            pendingTimeUs = presentationTimeUs
            pendingUnits = encodedAccessUnitCount
        }
        val consumed = delegate.handleBuffer(
            block, pendingTimeUs, pendingUnits
        )
        if (consumed || !block.hasRemaining()) {
            pending = null
            buffer.position(buffer.limit())
            return true
        }
        return false
    }

    override fun playToEndOfStream() = delegate.playToEndOfStream()

    override fun isEnded(): Boolean =
        pending == null && delegate.isEnded()

    override fun hasPendingData(): Boolean =
        pending != null || delegate.hasPendingData()

    override fun setPlaybackParameters(
        playbackParameters: PlaybackParameters
    ) = delegate.setPlaybackParameters(playbackParameters)

    override fun getPlaybackParameters(): PlaybackParameters =
        delegate.playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) =
        delegate.setSkipSilenceEnabled(skipSilenceEnabled)

    override fun getSkipSilenceEnabled(): Boolean =
        delegate.skipSilenceEnabled

    override fun setAudioAttributes(
        audioAttributes: AudioAttributes
    ) = delegate.setAudioAttributes(audioAttributes)

    override fun getAudioAttributes(): AudioAttributes =
        delegate.audioAttributes ?: AudioAttributes.DEFAULT

    override fun setAudioSessionId(audioSessionId: Int) =
        delegate.setAudioSessionId(audioSessionId)

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) =
        delegate.setAuxEffectInfo(auxEffectInfo)

    override fun setPreferredDevice(
        audioDeviceInfo: AudioDeviceInfo?
    ) = delegate.setPreferredDevice(audioDeviceInfo)

    override fun setOutputStreamOffsetUs(
        outputStreamOffsetUs: Long
    ) = delegate.setOutputStreamOffsetUs(outputStreamOffsetUs)

    override fun getAudioTrackBufferSizeUs(): Long =
        delegate.audioTrackBufferSizeUs

    override fun enableTunnelingV21() = delegate.enableTunnelingV21()

    override fun disableTunneling() = delegate.disableTunneling()

    override fun setOffloadMode(offloadMode: Int) =
        delegate.setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED)

    override fun setOffloadDelayPadding(
        delayInFrames: Int,
        paddingInFrames: Int
    ) = delegate.setOffloadDelayPadding(delayInFrames, paddingInFrames)

    override fun setVolume(volume: Float) {
        sinkVolume = volume
        // PCM float: DVC va en las muestras (ver arriba).
        // Passthrough: atenuación en el volumen del sink.
        if (passthrough) {
            passthroughAttenuation = DvcGain.attenuation
            delegate.setVolume(volume * passthroughAttenuation)
        } else {
            delegate.setVolume(volume)
        }
    }

    override fun pause() = delegate.pause()

    override fun flush() {
        pending = null
        processor.resetState()
        delegate.flush()
    }

    override fun reset() {
        pending = null
        processor.resetState()
        delegate.reset()
    }

    override fun release() {
        pending = null
        scratch = null
        processor.resetState()
        delegate.release()
    }
}

/** Pide AudioTrack float a la tasa exacta de la fuente
 * cuando es hi-res (>48 kHz), consultando perfiles
 * directos de Android. Si el dispositivo lo rechaza,
 * cae al proveedor normal de Media3 sin cortar audio.
 * No se promete bit-perfect: HAL/Bluetooth pueden
 * remuestrear o codificar después. */
@UnstableApi
private class HiResAudioTrackProvider(
    private val appContext: Context
) : DefaultAudioSink.AudioTrackProvider {
    override fun getAudioTrack(
        config: AudioSink.AudioTrackConfig,
        attributes: AudioAttributes,
        audioSessionId: Int,
        context: Context?
    ): AudioTrack {
        if (!HiResRules.shouldRequest(
                config.sampleRate, config.encoding,
                config.tunneling, config.offload
            )
        ) {
            HiResState.label = HiResRules.label(config.sampleRate, false, false)
            return DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, audioSessionId, context)
        }
        val androidAttributes = android.media.AudioAttributes.Builder()
            .setUsage(attributes.usage)
            .setContentType(attributes.contentType)
            .setFlags(attributes.flags)
            .build()
        val direct = runCatching {
            val manager = appContext.getSystemService(AudioManager::class.java)
            manager.getDirectProfilesForAttributes(androidAttributes).any { profile ->
                profile.format == AudioFormat.ENCODING_PCM_FLOAT &&
                    config.sampleRate in profile.sampleRates &&
                    profile.channelMasks.any { it == config.channelConfig }
            }
        }.getOrDefault(false)
        val track = runCatching {
            AudioTrack.Builder()
                .setContext(appContext)
                .setAudioAttributes(androidAttributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(config.sampleRate)
                        .setChannelMask(config.channelConfig)
                        .build()
                )
                .setBufferSizeInBytes(config.bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setSessionId(audioSessionId)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
                .build()
        }.getOrNull()
        if (track == null || track.state != AudioTrack.STATE_INITIALIZED ||
            track.sampleRate != config.sampleRate
        ) {
            track?.release()
            HiResState.label = HiResRules.label(config.sampleRate, direct, true)
            return DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, audioSessionId, context)
        }
        HiResState.label = HiResRules.label(config.sampleRate, direct, false)
        return track
    }
}
