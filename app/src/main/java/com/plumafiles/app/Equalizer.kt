package com.plumafiles.app

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Ecualizador de música con motor propio en Rust (v0.3.26),
 * pedido por Kevin tomando Poweramp como referencia de
 * funciones: preamp, 10 bandas, graves/agudos, límite y
 * preajustes. El arte y el sonido son de Pluma: DSP propio
 * en `eq.rs` sobre el PCM que ExoPlayer ya decodificó, sin
 * efectos de Android (que cambian según el teléfono) y sin
 * librerías pesadas.
 *
 * Piezas:
 * - [EqNative]: puente JNI directo al motor Rust. El audio
 *   se procesa en el sitio sobre el ByteBuffer directo, sin
 *   copias por bloque.
 * - [PlumaEqProcessor]: el AudioProcessor que ExoPlayer
 *   inserta en su cadena; acepta todo PCM (8/16/24/32 bits
 *   y float) y deja pasar sin tocar lo que no sea PCM.
 * - [EqualizerActivity]: la pantalla, estilo promo.
 */
object EqNative {
    val available: Boolean = try {
        System.loadLibrary("pluma_core")
        true
    } catch (e: Throwable) {
        false
    }

    @JvmStatic
    external fun eqCreate(sampleRate: Int, channels: Int): Long

    @JvmStatic
    external fun eqDestroy(handle: Long)

    @JvmStatic
    external fun eqReset(handle: Long)

    @JvmStatic
    external fun eqLimiterGrDb(handle: Long): Float

    @JvmStatic
    external fun eqSetParams(
        handle: Long, enabled: Int, preampDb: Float,
        b0: Float, b1: Float, b2: Float, b3: Float, b4: Float,
        b5: Float, b6: Float, b7: Float, b8: Float, b9: Float,
        bassPct: Float, treblePct: Float, limiter: Int,
        balance: Float, widthPct: Float, dvcHeadroomDb: Float
    )

    @JvmStatic
    external fun eqProcess(
        handle: Long, address: Long, byteCount: Int, encoding: Int
    ): Int
}

/**
 * Procesador de audio de ExoPlayer que pasa cada bloque PCM
 * por el motor Rust. Siempre activo en la cadena: apagado,
 * el bypass en Rust no toca ni un byte. Si el formato no es
 * PCM (p. ej. paso directo de un códec comprimido), el
 * bloque pasa tal cual y la música jamás se cierra por el
 * ecualizador.
 */
class PlumaEqProcessor : BaseAudioProcessor() {

    private val lock = Any()
    private var handle: Long = 0
    private var sampleRate = 0
    private var channels = 0
    private var passthrough = true

    @Volatile
    var settings: EqSettings = EqSettings()
        private set

    /** Margen DVC vigente (v1.1.4): lo pone DvcGain. */
    @Volatile
    var dvcHeadroomDb: Float = 0f
        private set

    fun setDvcHeadroom(db: Float) {
        dvcHeadroomDb = db.coerceIn(0f, 30f)
        synchronized(lock) {
            if (handle != 0L && EqNative.available) {
                runCatching { pushParams(handle, settings) }
            }
        }
    }

    /**
     * Estado real del motor para que la pantalla lo enseñe y
     * un fallo no pase en silencio (v0.3.27: el EQ no
     * procesaba en FLAC 24 bits y nada lo avisaba).
     * [processedBlocks] > 0 confirma que el audio sí está
     * pasando por Rust; [activeFormat] dice con qué formato.
     */
    @Volatile
    var processedBlocks: Long = 0
        private set

    @Volatile
    var activeFormat: String? = null
        private set

    @Volatile
    var lastError: String? = null
        private set

    /**
     * Reducción de ganancia actual del limitador en dB
     * positivos (0 = no interviene), leída del motor Rust
     * tras cada bloque. Auditoría v1.1.4: GR visible.
     */
    @Volatile
    var limiterGrDb: Float = 0f
        private set

    /** Aplica ajustes nuevos al vuelo, sonando o en pausa. */
    fun update(newSettings: EqSettings) {
        settings = newSettings.sanitized()
        synchronized(lock) {
            if (handle != 0L && EqNative.available) {
                runCatching { pushParams(handle, settings) }
            }
        }
    }

    private fun pushParams(h: Long, s: EqSettings) {
        val b = s.bandsDb
        EqNative.eqSetParams(
            h, if (s.enabled) 1 else 0, s.preampDb,
            b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9],
            s.bassPct, s.treblePct, if (s.limiter) 1 else 0,
            s.balance, s.widthPct, dvcHeadroomDb
        )
    }

    /**
     * Motor float v1.1.4: prepara el EQ Rust para PCM float
     * de este formato. Lo llama FloatAudioSink al configurar.
     */
    fun configureFloat(rate: Int, channelCount: Int) {
        onConfigure(
            AudioProcessor.AudioFormat(
                rate, channelCount, C.ENCODING_PCM_FLOAT
            )
        )
        if (!passthrough) {
            activeFormat = "$rate Hz · float 32 · " +
                if (channelCount == 2) L.t("estéreo")
                else L.t("{0} canales", channelCount)
        }
    }

    /**
     * Procesa un bloque float en el sitio (motor v1.1.4).
     * Apagado, el bypass en Rust no toca ni un byte.
     */
    fun processFloatInPlace(buffer: java.nio.ByteBuffer) {
        val remaining = buffer.remaining()
        if (remaining == 0 || passthrough || handle == 0L) return
        synchronized(lock) {
            runCatching {
                val address = Pointer.nativeValue(
                    Native.getDirectBufferPointer(buffer)
                )
                if (address != 0L) {
                    val result = EqNative.eqProcess(
                        handle, address, remaining,
                        C.ENCODING_PCM_FLOAT
                    )
                    if (result == 1) {
                        processedBlocks++
                        lastError = null
                        limiterGrDb = runCatching {
                            EqNative.eqLimiterGrDb(handle)
                        }.getOrDefault(0f)
                    } else {
                        lastError = L.t("formato PCM no procesado")
                    }
                }
            }.onFailure { lastError = it.javaClass.simpleName }
        }
    }

    /**
     * Vacía memorias de filtros y anillo del limitador.
     * Lo llama FloatAudioSink al saltar/vaciar/reconfigurar:
     * sin esto, tras un seek salían ~2 ms de audio viejo
     * del lookahead (defecto real de la auditoría v1.1.4).
     */
    fun resetState() {
        synchronized(lock) {
            if (handle != 0L && EqNative.available) {
                runCatching { EqNative.eqReset(handle) }
            }
            limiterGrDb = 0f
        }
    }

    /**
     * Ruta no PCM (paso directo comprimido): el EQ no
     * procesa y la pantalla no debe seguir diciendo
     * «Activo float» de la canción anterior.
     */
    fun markPassthrough() {
        passthrough = true
        activeFormat = null
        limiterGrDb = 0f
    }

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat
    ): AudioProcessor.AudioFormat {
        val encoding = inputAudioFormat.encoding
        passthrough = encoding !in PCM_ENCODINGS || !EqNative.available
        activeFormat = if (passthrough) {
            null
        } else {
            "${inputAudioFormat.sampleRate} Hz · " +
                if (inputAudioFormat.channelCount == 2) L.t("estéreo")
                else L.t("{0} canales", inputAudioFormat.channelCount)
        }
        if (!EqNative.available) {
            lastError = L.t("Ecualizador no disponible")
        }
        if (!passthrough) {
            synchronized(lock) {
                if (handle == 0L ||
                    sampleRate != inputAudioFormat.sampleRate ||
                    channels != inputAudioFormat.channelCount
                ) {
                    if (handle != 0L) {
                        runCatching { EqNative.eqDestroy(handle) }
                    }
                    handle = runCatching {
                        EqNative.eqCreate(
                            inputAudioFormat.sampleRate,
                            inputAudioFormat.channelCount
                        )
                    }.getOrDefault(0L)
                    sampleRate = inputAudioFormat.sampleRate
                    channels = inputAudioFormat.channelCount
                    if (handle != 0L) {
                        runCatching { pushParams(handle, settings) }
                    } else {
                        passthrough = true
                    }
                }
            }
        }
        return inputAudioFormat
    }

    override fun isActive(): Boolean = EqNative.available

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val output = replaceOutputBuffer(remaining)
        output.put(inputBuffer)
        output.flip()
        if (passthrough || handle == 0L) return
        // Procesar en el sitio sobre el buffer directo de
        // salida: cero copias extra entre Java y Rust.
        synchronized(lock) {
            runCatching {
                val address = Pointer.nativeValue(
                    Native.getDirectBufferPointer(output)
                )
                if (address != 0L) {
                    val result = EqNative.eqProcess(
                        handle, address, remaining,
                        inputAudioFormat.encoding
                    )
                    if (result == 1) {
                        processedBlocks++
                        lastError = null
                        limiterGrDb = runCatching {
                            EqNative.eqLimiterGrDb(handle)
                        }.getOrDefault(0f)
                    } else {
                        lastError = L.t("formato PCM no procesado")
                    }
                } else {
                    lastError = L.t("buffer de audio sin dirección")
                }
            }.onFailure { lastError = it.javaClass.simpleName }
        }
    }

    override fun onFlush() {
        // Sin limpiar memorias al saltar de canción: la cola
        // del filtro es musical y limpiarla cortaría el
        // empalme sin pausa entre canciones de un álbum.
    }

    override fun onReset() {
        synchronized(lock) {
            if (handle != 0L) {
                runCatching { EqNative.eqDestroy(handle) }
                handle = 0
            }
            sampleRate = 0
            channels = 0
            passthrough = true
        }
    }

    companion object {
        /** Todo el PCM que ExoPlayer puede entregar. */
        private val PCM_ENCODINGS = setOf(
            C.ENCODING_PCM_8BIT,
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_16BIT_BIG_ENDIAN,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_24BIT_BIG_ENDIAN,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_32BIT_BIG_ENDIAN,
            C.ENCODING_PCM_FLOAT
        )
    }
}

/**
 * Procesadores del reproductor de música: uno por
 * reproductor del crossfade (v0.3.28), ambos con los
 * mismos ajustes para que la canción que entra suene
 * ecualizada igual que la que sale.
 */
object PlumaEq {
    val processor = PlumaEqProcessor()
    val crossfadeProcessor = PlumaEqProcessor()

    fun updateAll(settings: EqSettings) {
        processor.update(settings)
        crossfadeProcessor.update(settings)
    }

    fun setDvcHeadroom(db: Float) {
        processor.setDvcHeadroom(db)
        crossfadeProcessor.setDvcHeadroom(db)
    }

    /** Carga los ajustes guardados y los deja sonando. */
    fun loadAndApply(context: Context): EqSettings {
        val prefs = context.getSharedPreferences("pluma", Context.MODE_PRIVATE)
        val settings = EqSettingsStore.load(prefs)
        updateAll(settings)
        return settings
    }

    fun apply(context: Context, settings: EqSettings) {
        val prefs = context.getSharedPreferences("pluma", Context.MODE_PRIVATE)
        EqSettingsStore.save(prefs, settings)
        updateAll(settings)
        // Encender el EQ sonando arranca el DVC al vuelo;
        // apagarlo lo detiene y restaura el volumen de
        // Kevin (antes el sistema quedaba al máximo con
        // atenuación aunque el EQ ya no procesara).
        if (settings.enabled && MusicEngine.isPlaying) {
            DvcGain.start(context)
            MusicEngine.refreshVolumes()
        } else if (!settings.enabled) {
            DvcGain.stop(context)
            MusicEngine.refreshVolumes()
        }
    }
}

/** Pantalla del ecualizador, estilo promo azul marino/turquesa. */
class EqualizerActivity : Activity() {

    private lateinit var pal: PromoPalette
    private var settings: EqSettings = EqSettings()
    private var custom: EqSettings? = null

    private lateinit var curveView: EqCurveView
    private lateinit var presetRow: LinearLayout
    private val bandSliders = mutableListOf<VerticalEqSlider>()
    private val horizontalUpdaters =
        mutableMapOf<String, (Float) -> Unit>()
    private lateinit var preampSlider: VerticalEqSlider
    private var updatingUi = false
    private var powerToggleUpdater: ((Boolean) -> Unit)? = null
    private var limiterStatusView: TextView? = null
    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusTick = object : Runnable {
        override fun run() {
            refreshStatus()
            statusHandler.postDelayed(this, 500)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.init(this)
        PlumaDiagnostics.noteZone(L.t("Ecualizador"))
        pal = promoPalette(this)
        val prefs = getSharedPreferences("pluma", MODE_PRIVATE)
        settings = EqSettingsStore.load(prefs)
        custom = EqSettingsStore.loadCustom(prefs)
        PlumaEq.updateAll(settings)
        try {
            buildUi()
        } catch (e: Throwable) {
            recordPlumaDiagnostic(this, L.t("pantalla del ecualizador"), e)
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        statusHandler.removeCallbacks(statusTick)
        statusHandler.post(statusTick)
    }

    override fun onPause() {
        statusHandler.removeCallbacks(statusTick)
        super.onPause()
    }

    /** Estado real en vivo del limitador (GR) y del
     *  preamp efectivo. Beta8: sin subtítulo bajo
     *  «Ecualizador» (Kevin marcó la línea
     *  Activo/Hz/float/salida: «eso se va»). */
    private fun refreshStatus() {
        val proc = PlumaEq.processor
        val effectivePreamp = DvcRules.effectivePreampDb(
            settings.preampDb, proc.dvcHeadroomDb
        )
        limiterStatusView?.text = if (
            settings.enabled &&
            effectivePreamp < settings.preampDb - 0.05f
        ) {
            // Beta8: el extra de preamp espera margen DVC;
            // decirlo en vez de que el deslizador parezca
            // no hacer nada a volumen alto.
            L.t(
                "Preamp efectivo {0} dB por margen",
                String.format(Locale.US, "%+.0f", effectivePreamp)
            )
        } else if (!settings.limiter) {
            L.t("Protege contra saturación al subir bandas")
        } else if (proc.limiterGrDb > 0.05f) {
            L.t(
                "Reduciendo {0} dB ahora",
                String.format(Locale.US, "%.1f", proc.limiterGrDb)
            )
        } else {
            L.t("Sin reducción ahora")
        }
    }

    /** Guarda, suena al instante y repinta curva/preajustes. */
    private fun apply(newSettings: EqSettings, manual: Boolean) {
        settings = newSettings.sanitized()
        if (manual) {
            settings = settings.copy(preset = "Personalizado")
            custom = settings
            val prefs = getSharedPreferences("pluma", MODE_PRIVATE)
            EqSettingsStore.saveCustom(prefs, settings)
        }
        PlumaEq.apply(this, settings)
        if (::curveView.isInitialized) curveView.settings = settings
        if (!updatingUi) refreshPresetChips()
    }

    private fun buildUi() {
        window.statusBarColor = pal.bgTop
        window.navigationBarColor = pal.bgBottom
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = promoBackground(this@EqualizerActivity, pal)
            setOnApplyWindowInsetsListener { v, insets ->
                val bottom = insets.getInsets(
                    WindowInsets.Type.navigationBars()
                ).bottom
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bottom)
                insets
            }
        }

        // Encabezado: volver, título y encendido.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(20), dp(8))
        }
        val statusId = resources.getIdentifier(
            "status_bar_height", "dimen", "android"
        )
        val estimatedTop =
            if (statusId > 0) resources.getDimensionPixelSize(statusId)
            else dp(24)
        header.setPadding(
            header.paddingLeft, dp(10) + estimatedTop,
            header.paddingRight, header.paddingBottom
        )
        header.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(WindowInsets.Type.statusBars()).top
            v.setPadding(v.paddingLeft, dp(10) + top, v.paddingRight, v.paddingBottom)
            insets
        }
        header.addView(FrameLayout(this).apply {
            contentDescription = L.t("Volver")
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            addView(PromoIconView(this@EqualizerActivity, PromoIcon.BACK, pal.text).apply {
                layoutParams = FrameLayout.LayoutParams(dp(28), dp(28)).apply {
                    gravity = Gravity.CENTER
                }
            })
            setOnClickListener { finish() }
        })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(4) }
            addView(TextView(this@EqualizerActivity).apply {
                text = L.t("Ecualizador")
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(pal.text)
            })
        })
        header.addView(eqToggle(
            label = L.t("Ecualizador encendido"),
            initial = settings.enabled,
            registerUpdater = { powerToggleUpdater = it }
        ) { on -> apply(settings.copy(enabled = on), manual = false) })
        root.addView(header)

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(28))
        }
        scroll.addView(body)
        root.addView(scroll)

        // Preajustes en pastillas desplazables.
        presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(2), dp(4), dp(2), dp(4))
        }
        body.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(presetRow)
        })
        refreshPresetChips()

        // Curva de respuesta en vivo.
        curveView = EqCurveView(this, pal).apply {
            settings = this@EqualizerActivity.settings
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(118)
            ).apply { topMargin = dp(10) }
            background = promoPanel(this@EqualizerActivity, pal, 18)
            contentDescription = L.t("Curva de respuesta del ecualizador")
        }
        body.addView(curveView)

        // Preamp + 10 bandas, deslizadores verticales.
        val bandsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = promoPanel(this@EqualizerActivity, pal, 18)
            setPadding(dp(6), dp(12), dp(6), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        preampSlider = VerticalEqSlider(
            this, pal, L.t("Preamp"), L.t("Preamp"),
            minDb = 0f, maxDb = 18f
        ) { value ->
            if (!updatingUi) {
                apply(settings.copy(preampDb = value), manual = true)
            }
        }
        preampSlider.value = settings.preampDb
        bandsPanel.addView(preampSlider, LinearLayout.LayoutParams(
            0, dp(248), 1.15f
        ))
        for (i in 0 until 10) {
            val slider = VerticalEqSlider(
                this, pal, EQ_BAND_LABELS[i],
                L.t("Banda {0}", EQ_BAND_LABELS[i]),
                minDb = -15f, maxDb = 15f
            ) { value ->
                if (!updatingUi) {
                    val bands = settings.bandsDb.toMutableList()
                    bands[i] = value
                    apply(settings.copy(bandsDb = bands), manual = true)
                }
            }
            slider.value = settings.bandsDb[i]
            bandSliders.add(slider)
            bandsPanel.addView(slider, LinearLayout.LayoutParams(
                0, dp(248), 1f
            ))
        }
        body.addView(bandsPanel)

        // Tono y estéreo.
        body.addView(sectionLabel(L.t("Tono y estéreo")))
        body.addView(horizontalSlider(
            L.t("Graves"), settings.bassPct, 0f, 100f,
            format = { "${it.roundToInt()}%" }
        ) { v -> apply(settings.copy(bassPct = v), manual = true) })
        body.addView(horizontalSlider(
            L.t("Agudos"), settings.treblePct, 0f, 100f,
            format = { "${it.roundToInt()}%" }
        ) { v -> apply(settings.copy(treblePct = v), manual = true) })
        body.addView(horizontalSlider(
            L.t("Balance"), settings.balance, -100f, 100f,
            format = {
                when {
                    it < -1f -> L.t("Izquierda {0}", (-it).roundToInt())
                    it > 1f -> L.t("Derecha {0}", it.roundToInt())
                    else -> L.t("Centro")
                }
            }
        ) { v -> apply(settings.copy(balance = v), manual = true) })
        body.addView(horizontalSlider(
            L.t("Ancho estéreo"), settings.widthPct, 0f, 200f,
            format = { "${it.roundToInt()}%" }
        ) { v -> apply(settings.copy(widthPct = v), manual = true) })

        // Límite anti-saturación.
        val limiterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = promoPanel(this@EqualizerActivity, pal, 18)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        limiterRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            addView(TextView(this@EqualizerActivity).apply {
                text = L.t("Límite")
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(pal.text)
            })
            addView(TextView(this@EqualizerActivity).apply {
                limiterStatusView = this
                text = L.t("Protege contra saturación al subir bandas")
                textSize = 13f
                setTextColor(pal.muted)
            })
        })
        limiterRow.addView(eqToggle(
            label = L.t("Límite anti-saturación"),
            initial = settings.limiter
        ) { on -> apply(settings.copy(limiter = on), manual = true) })
        body.addView(limiterRow)

        // Crossfade entre canciones (v0.3.28).
        body.addView(sectionLabel(L.t("Transición entre canciones")))
        val crossfadePrefs = getSharedPreferences("pluma", MODE_PRIVATE)
        body.addView(horizontalSlider(
            L.t("Crossfade"),
            CrossfadeStore.load(crossfadePrefs).toFloat(), 0f, 10f,
            format = { CrossfadeRules.label(it.roundToInt()) }
        ) { v ->
            val seconds = CrossfadeRules.sanitize(v.roundToInt())
            CrossfadeStore.save(crossfadePrefs, seconds)
            MusicEngine.setCrossfadeSeconds(seconds)
        })

        // Restablecer.
        body.addView(TextView(this).apply {
            text = L.t("Restablecer a Plano")
            contentDescription = L.t("Restablecer a Plano")
            isClickable = true
            gravity = Gravity.CENTER
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.accent)
            background = promoPill(this@EqualizerActivity, pal, selected = false)
            setPadding(dp(20), dp(14), dp(20), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(18)
            }
            setOnClickListener { applyPreset(EqSettings(preset = "Plano")) }
        })

        body.addView(TextView(this).apply {
            text = L.t("Consejo: sube las bandas que te gustan y baja ") +
                L.t("un poco el preamp si el límite trabaja mucho; ") +
                L.t("así suena fuerte y limpio.")
            textSize = 13f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(16), dp(12), 0)
        })

        setContentView(root)
        applySafeSystemBars(lightBars = !pal.dark)
        root.requestApplyInsets()
    }

    private fun sectionLabel(text: String) = TextView(this).apply {
        this.text = text
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(pal.text)
        setPadding(dp(4), dp(18), dp(4), dp(6))
    }

    /** Pastillas de preajuste, con Personalizado si existe. */
    private fun refreshPresetChips() {
        if (!::presetRow.isInitialized) return
        presetRow.removeAllViews()
        val all = EQ_PRESETS + listOfNotNull(custom)
        for (preset in all) {
            val selected = settings.preset == preset.preset
            presetRow.addView(TextView(this).apply {
                text = L.t(preset.preset)
                contentDescription = L.t("Preajuste {0}", L.t(preset.preset))
                isClickable = true
                textSize = 14f
                typeface = if (selected) Typeface.DEFAULT_BOLD
                    else Typeface.DEFAULT
                setTextColor(if (selected) pal.onAccent else pal.text)
                background = promoPill(this@EqualizerActivity, pal, selected)
                setPadding(dp(16), dp(10), dp(16), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener { applyPreset(preset) }
            })
        }
    }

    /** Aplica un preajuste y enciende el EQ (v0.3.39:
     *  Kevin reportó que se activaba pero no se escuchaba
     *  el efecto; tocar un preajuste con el EQ apagado lo
     *  dejaba apagado y no sonaba nada distinto). */
    private fun applyPreset(preset: EqSettings) {
        val merged = preset.copy(
            enabled = true,
            limiter = settings.limiter
        )
        powerToggleUpdater?.invoke(true)
        updatingUi = true
        preampSlider.value = merged.preampDb
        bandSliders.forEachIndexed { i, slider ->
            slider.value = merged.bandsDb[i]
        }
        // Tono y estéreo también al instante, sin recrear
        // la pantalla (v0.3.27).
        horizontalUpdaters[L.t("Graves")]?.invoke(merged.bassPct)
        horizontalUpdaters[L.t("Agudos")]?.invoke(merged.treblePct)
        horizontalUpdaters[L.t("Balance")]?.invoke(merged.balance)
        horizontalUpdaters[L.t("Ancho estéreo")]?.invoke(merged.widthPct)
        updatingUi = false
        apply(merged, manual = false)
    }

    /** Interruptor pastilla estilo promo. */
    private fun eqToggle(
        label: String, initial: Boolean,
        registerUpdater: (((Boolean) -> Unit) -> Unit)? = null,
        onChange: (Boolean) -> Unit
    ): View {
        var on = initial
        val view = object : View(this) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                val r = h / 2f
                paint.style = Paint.Style.FILL
                if (on) {
                    paint.shader = LinearGradient(
                        0f, 0f, w, 0f, pal.accent, pal.accent2,
                        Shader.TileMode.CLAMP
                    )
                } else {
                    paint.shader = null
                    paint.color = pal.panelStroke
                }
                canvas.drawRoundRect(RectF(0f, 0f, w, h), r, r, paint)
                paint.shader = null
                paint.color = Color.WHITE
                val cx = if (on) w - r else r
                canvas.drawCircle(cx, r, r - dp(3), paint)
            }
        }
        view.layoutParams = LinearLayout.LayoutParams(dp(58), dp(34))
        view.isClickable = true
        fun describe() {
            view.contentDescription =
                label + if (on) L.t(", encendido") else L.t(", apagado")
        }
        describe()
        registerUpdater?.invoke { newOn ->
            on = newOn
            describe()
            view.invalidate()
        }
        view.setOnClickListener {
            on = !on
            describe()
            view.invalidate()
            onChange(on)
        }
        return view
    }

    /** Deslizador horizontal con etiqueta y valor. */
    private fun horizontalSlider(
        label: String, initial: Float, min: Float, max: Float,
        format: (Float) -> String, onChange: (Float) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(2))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        top.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(pal.text)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        val valueView = TextView(this).apply {
            text = format(initial)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.accent)
        }
        top.addView(valueView)
        row.addView(top)
        val seek = SeekBar(this).apply {
            this.max = 1000
            progress = ((initial - min) / (max - min) * 1000)
                .roundToInt().coerceIn(0, 1000)
            contentDescription = label
            promoSeekBar(this, pal)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    sb: SeekBar?, progress: Int, fromUser: Boolean
                ) {
                    if (!fromUser) return
                    val value = min + (max - min) * progress / 1000f
                    valueView.text = format(value)
                    onChange(value)
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        horizontalUpdaters[label] = { value ->
            seek.progress = ((value - min) / (max - min) * 1000)
                .roundToInt().coerceIn(0, 1000)
            valueView.text = format(value)
        }
        row.addView(seek)
        return row
    }
}

/**
 * Deslizador vertical de banda: pista con centro marcado,
 * relleno turquesa desde el centro y pulgar pastilla, como
 * el ecualizador de referencia pero en piel promo. Valor en
 * dB arriba y frecuencia abajo. Accesible: lector de
 * pantalla lo anuncia y puede subir/bajar.
 */
class VerticalEqSlider(
    context: Context,
    private val pal: PromoPalette,
    private val label: String,
    private val description: String,
    // Preamp 0..+18 dB solo hacia arriba (v1.1.4);
    // bandas ±15 dB.
    private val minDb: Float = -12f,
    private val maxDb: Float = 12f,
    private val onChange: (Float) -> Unit
) : View(context) {

    var value: Float = 0f
        set(v) {
            field = v.coerceIn(minDb, maxDb)
            contentDescription = "$description, ${formatDb(field)}"
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "$description, ${formatDb(value)}"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density)

    private fun formatDb(v: Float): String =
        String.format(Locale.US, "%+.1f dB", v)

    private fun trackTop() = dp(30)
    private fun trackBottom() = height - dp(26)

    private fun valueToY(v: Float): Float {
        val top = trackTop()
        val bottom = trackBottom()
        val fraction = (maxDb - v) / (maxDb - minDb)
        return top + fraction * (bottom - top)
    }

    private fun yToValue(y: Float): Float {
        val top = trackTop()
        val bottom = trackBottom()
        val fraction = ((y - top) / (bottom - top)).coerceIn(0f, 1f)
        return maxDb - fraction * (maxDb - minDb)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val top = trackTop()
        val bottom = trackBottom()
        val centerY = valueToY(0f)
        val valueY = valueToY(value)

        // Pista.
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dp(4)
        paint.color = pal.panelStroke
        canvas.drawLine(cx, top, cx, bottom, paint)

        // Relleno desde el centro hasta el valor.
        paint.shader = LinearGradient(
            0f, top, 0f, bottom, pal.accent, pal.accent2,
            Shader.TileMode.CLAMP
        )
        paint.strokeWidth = dp(5)
        canvas.drawLine(cx, centerY, cx, valueY, paint)
        paint.shader = null

        // Marca del centro (0 dB).
        paint.strokeWidth = dp(2)
        paint.color = pal.muted
        canvas.drawLine(cx - dp(7), centerY, cx + dp(7), centerY, paint)

        // Pulgar pastilla.
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        val thumbW = dp(11)
        val thumbH = dp(7)
        canvas.drawRoundRect(
            RectF(cx - thumbW, valueY - thumbH, cx + thumbW, valueY + thumbH),
            thumbH, thumbH, paint
        )
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2)
        paint.color = pal.accent
        canvas.drawRoundRect(
            RectF(cx - thumbW, valueY - thumbH, cx + thumbW, valueY + thumbH),
            thumbH, thumbH, paint
        )

        // Valor arriba y etiqueta abajo.
        textPaint.color = if (abs(value) < 0.05f) pal.muted else pal.accent
        textPaint.textSize = dp(10)
        canvas.drawText(
            String.format(Locale.US, "%+.0f", value),
            cx, dp(16), textPaint
        )
        textPaint.color = pal.muted
        textPaint.textSize = dp(10)
        canvas.drawText(label, cx, height - dp(8), textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                // Pasos de 0.5 dB: fino sin ser quisquilloso.
                val raw = yToValue(event.y)
                val stepped = (raw * 2).roundToInt() / 2f
                if (stepped != value) {
                    value = stepped
                    onChange(stepped)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(
        info: AccessibilityNodeInfo
    ) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, L.t("Subir")
            )
        )
        info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, L.t("Bajar")
            )
        )
    }

    override fun performAccessibilityAction(
        action: Int, arguments: Bundle?
    ): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
            value = (value + 1f).coerceAtMost(maxDb)
            onChange(value)
            true
        }
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
            value = (value - 1f).coerceAtLeast(minDb)
            onChange(value)
            true
        }
        else -> super.performAccessibilityAction(action, arguments)
    }
}

/** Curva de respuesta dibujada en vivo, escala logarítmica. */
class EqCurveView(
    context: Context,
    private val pal: PromoPalette
) : View(context) {

    var settings: EqSettings = EqSettings()
        set(v) {
            field = v
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = dp(14)
        val right = width - dp(14)
        val top = dp(14)
        val bottom = height - dp(24)
        if (right <= left || bottom <= top) return
        val rangeDb = 21f
        fun xFor(freq: Float): Float {
            val minLog = ln(20f)
            val maxLog = ln(20_000f)
            return left + (ln(freq) - minLog) / (maxLog - minLog) *
                (right - left)
        }
        fun yFor(db: Float): Float {
            val clamped = db.coerceIn(-rangeDb, rangeDb)
            return top + (rangeDb - clamped) / (2 * rangeDb) *
                (bottom - top)
        }

        // Rejilla: 0 dB y frecuencias de banda.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1)
        paint.color = pal.panelStroke
        canvas.drawLine(left, yFor(0f), right, yFor(0f), paint)
        textPaint.color = pal.muted
        textPaint.textSize = dp(9)
        for (i in EQ_BAND_FREQS.indices) {
            val x = xFor(EQ_BAND_FREQS[i])
            canvas.drawLine(x, top, x, bottom, paint)
            canvas.drawText(
                EQ_BAND_LABELS[i], x, height - dp(8), textPaint
            )
        }

        // Curva con relleno suave bajo ella.
        val path = Path()
        val steps = 96
        for (i in 0..steps) {
            val freq = kotlin.math.exp(
                ln(20f) + (ln(20_000f) - ln(20f)) * i / steps
            )
            val x = xFor(freq)
            val y = yFor(EqCurve.responseDb(settings, freq))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val fillPath = Path(path).apply {
            lineTo(right, yFor(0f))
            lineTo(left, yFor(0f))
            close()
        }
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(46, 45, 212, 191)
        canvas.drawPath(fillPath, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(3)
        paint.strokeCap = Paint.Cap.ROUND
        paint.shader = LinearGradient(
            left, 0f, right, 0f, pal.accent, pal.accent2,
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(path, paint)
        paint.shader = null
    }
}
