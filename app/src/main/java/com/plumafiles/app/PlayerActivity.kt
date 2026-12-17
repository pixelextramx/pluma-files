package com.plumafiles.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Reproductor de video interno (v0.2.0) con ExoPlayer (Media3).
 * Reproduce archivos locales (MP4, MKV, WebM, MOV, 3GP, TS…) sin
 * salir de Pluma Files, con controles en español, pistas de audio
 * y subtítulos, x2 manteniendo el borde (v0.3.41), doble
 * toque izquierda/derecha para ∓10 s (v1.0.1, sin botones
 * ±10) y memoria de posición: anterior, play/pausa
 * circular degradado grande
 * y siguiente con la estética del reproductor de música.
 * Controles transparentes flotando sobre el video, sin
 * panel: solo degradado sutil abajo y sombras de texto
 * para legibilidad sobre video claro (v0.3.42).
 * Sin internet: solo lee el archivo del almacenamiento.
 */
class PlayerActivity : Activity() {

    private lateinit var player: ExoPlayer
    private lateinit var prefs: SharedPreferences
    private lateinit var paths: List<String>
    private lateinit var names: List<String>

    private lateinit var root: FrameLayout
    private lateinit var surface: SurfaceView
    private lateinit var titleView: TextView
    private lateinit var subtitleView: TextView
    private lateinit var controls: LinearLayout
    private lateinit var bottomGradient: View
    private lateinit var topBar: LinearLayout
    private lateinit var seekBar: SeekBar
    private lateinit var timeView: TextView
    private lateinit var remainingView: TextView
    private lateinit var pal: PromoPalette
    private lateinit var playButton: FrameLayout
    private lateinit var playIcon: PromoIconView
    private lateinit var hintView: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var wasPlaying = false
    private var seeking = false
    private var fullscreen = false
    private var videoWidth = 0
    private var videoHeight = 0
    private var errorShownFor = -1
    private var holdDownAt = 0L
    private var holdEdge = false
    private var holdActive = false
    private var touchDownX = 0f
    private var touchDownY = 0f
    private val holdActivate = Runnable {
        if (VideoHoldRules.shouldActivate(
                holdDownAt, android.os.SystemClock.uptimeMillis(),
                holdEdge, ::player.isInitialized && player.isPlaying
            )
        ) {
            holdActive = true
            player.setPlaybackSpeed(VideoHoldRules.HOLD_SPEED)
            hintView.text = "2×"
            hintView.contentDescription = L.t("Reproduciendo al doble de velocidad")
            hintView.visibility = View.VISIBLE
            handler.removeCallbacks(hideControls)
        }
    }

    private val progressTick = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500)
        }
    }
    private val hideControls = Runnable { setControlsVisible(false) }
    private val hideSeekHint = Runnable {
        if (!holdActive) hintView.visibility = View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.init(this)
        PlumaDiagnostics.noteZone(L.t("Video"))
        prefs = getSharedPreferences("pluma", Context.MODE_PRIVATE)
        val handoff = ListHandoff.take("videos")
        paths = handoff?.first
            ?: intent.getStringArrayListExtra("paths") ?: arrayListOf()
        names = handoff?.second
            ?: intent.getStringArrayListExtra("names")
            ?: paths.map { File(it).name }
        val startIndex = intent.getIntExtra("index", 0).coerceIn(0, maxOf(0, paths.lastIndex))
        if (paths.isEmpty()) { finish(); return }

        // Solo una reproducción a la vez (v0.2.3): si hay música
        // sonando, se pausa al abrir un video.
        MusicEngine.pause()

        buildUi()

        player = ExoPlayer.Builder(this).build()
        player.setVideoSurfaceView(surface)
        player.addListener(playerListener)
        player.setMediaItems(paths.map { MediaItem.fromUri(Uri.fromFile(File(it))) })
        val saved = savedPosition(paths[startIndex])
        player.seekTo(startIndex, saved)
        player.prepare()
        player.playWhenReady = true
        if (saved > 0) toast(L.t("Continuando donde ibas"))
        updateTitle()
        scheduleHide()
    }

    // ---------- Interfaz ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        // Piel promo v0.3.6 sobre el video: siempre oscura,
        // azul marino translúcido con acentos turquesa.
        pal = promoDarkPalette()
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        surface = SurfaceView(this)
        root.addView(
            surface,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        subtitleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            setShadowLayer(4f, 0f, 2f, Color.BLACK)
            setPadding(dp(24), dp(4), dp(24), dp(4))
            visibility = View.GONE
        }
        root.addView(
            subtitleView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply { bottomMargin = dp(190) }
        )

        hintView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = promoPill(this@PlayerActivity, pal, true)
            setPadding(dp(22), dp(10), dp(22), dp(10))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            maxWidth = dp(340)
            visibility = View.GONE
        }
        root.addView(
            hintView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        // Barra superior promo: ‹ título, sobre degradado marino.
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(210, 8, 20, 52), Color.TRANSPARENT)
            )
            setPadding(dp(8), dp(10), dp(16), dp(18))
        }
        topBar.addView(iconControlButton(PromoIcon.BACK, L.t("Volver"), 30) { finish() })
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            setShadowLayer(6f, 0f, 2f, Color.argb(180, 0, 0, 0))
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(titleView)
        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        // Degradado sutil abajo, sin panel ni cuadro
        // (v0.3.42): los controles flotan sobre el video y
        // el degradado solo da legibilidad sobre video claro.
        bottomGradient = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.TRANSPARENT, Color.argb(165, 4, 10, 28))
            )
            isClickable = false
            isFocusable = false
        }
        root.addView(
            bottomGradient,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(230),
                Gravity.BOTTOM
            )
        )
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = null
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        seekBar = SeekBar(this).apply {
            max = 1000
            contentDescription = L.t("Progreso del video")
            promoSeekBar(this, pal)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            // Sin márgenes negativos, igual que en música
            // (v0.3.12): el respiro va dentro de la barra y
            // los tiempos se alinean con la pista abajo.
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && player.duration > 0) {
                        val pos = player.duration * progress / 1000
                        timeView.text = formatTime(pos)
                        remainingView.text =
                            "-${formatTime(maxOf(0, player.duration - pos))}"
                    }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {
                    seeking = true
                    handler.removeCallbacks(hideControls)
                }
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    seeking = false
                    if (player.duration > 0) {
                        player.seekTo(player.duration * (bar?.progress ?: 0) / 1000)
                    }
                    scheduleHide()
                }
            })
        }
        controls.addView(seekBar)
        val times = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // Alineados con los extremos de la pista (15 dp
            // de padding interno de la barra, v0.3.12).
            setPadding(dp(15), 0, dp(15), 0)
        }
        timeView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setShadowLayer(5f, 0f, 1f, Color.argb(190, 0, 0, 0))
            textSize = 13f
            text = "0:00"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        times.addView(timeView)
        remainingView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setShadowLayer(5f, 0f, 1f, Color.argb(190, 0, 0, 0))
            textSize = 13f
            text = "-0:00"
            gravity = Gravity.END
        }
        times.addView(remainingView)
        controls.addView(times)

        // Fila principal con la estética del reproductor de
        // música (v0.3.42): anterior dibujado, play/pausa
        // circular degradado grande (82 dp, icono 38) al
        // centro y siguiente dibujado. Sin −10s/+10s.
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(2))
        }
        row.addView(iconControlButton(PromoIcon.PREVIOUS, L.t("Video anterior"), 34) { previous() })
        playIcon = PromoIconView(this, PromoIcon.PAUSE, pal.onAccent).apply {
            layoutParams = FrameLayout.LayoutParams(dp(38), dp(38))
                .apply { gravity = Gravity.CENTER }
        }
        playButton = FrameLayout(this).apply {
            contentDescription = L.t("Pausar")
            isClickable = true
            background = promoPlayCircle(pal)
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(82), dp(82)).apply {
                marginStart = dp(10); marginEnd = dp(10)
            }
            addView(playIcon)
            setOnClickListener { togglePlay(); scheduleHide() }
        }
        row.addView(playButton)
        row.addView(iconControlButton(PromoIcon.NEXT, L.t("Video siguiente"), 34) { next() })
        controls.addView(row)

        // Segunda fila flotante sin pastillas: audio,
        // subtítulos, pantalla completa.
        // Sin botón de velocidad (v0.3.41): x2 manteniendo el borde.
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        row2.addView(iconPillButton(PromoIcon.HEADPHONES, L.t("Audio")) { showTracksDialog(C.TRACK_TYPE_AUDIO) })
        row2.addView(iconPillButton(PromoIcon.SUBTITLES, L.t("Subtítulos")) { showTracksDialog(C.TRACK_TYPE_TEXT) })
        row2.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        row2.addView(iconControlButton(PromoIcon.FULLSCREEN, L.t("Pantalla completa"), 26) { toggleFullscreen() })
        controls.addView(row2)

        root.addView(
            controls,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setControlsVisible(controls.visibility != View.VISIBLE)
                if (controls.visibility == View.VISIBLE) scheduleHide()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                // Doble toque ∓10 s (v1.0.1): cancela el x2
                // por borde de este toque y no toca controles.
                handler.removeCallbacks(holdActivate)
                seekByDoubleTap(e.x)
                return true
            }

            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent,
                velocityX: Float, velocityY: Float
            ): Boolean {
                // Swipe (v1.0.4): izquierda = siguiente,
                // derecha = anterior. Si el 2× por borde ya
                // está activo, el gesto no cambia de video.
                if (e1 == null || holdActive) return false
                val direction = VideoHoldRules.swipeDirection(
                    dxPx = e2.x - e1.x,
                    dyPx = e2.y - e1.y,
                    velocityXPxPerSec = velocityX,
                    minDistancePx = dp(64).toFloat()
                )
                if (direction == 0) return false
                handler.removeCallbacks(holdActivate)
                swipeVideo(direction)
                return true
            }
        })
        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    holdDownAt = event.eventTime
                    touchDownX = event.x
                    touchDownY = event.y
                    holdEdge = VideoHoldRules.isEdge(event.x, root.width)
                    holdActive = false
                    if (holdEdge) {
                        handler.postDelayed(holdActivate, VideoHoldRules.HOLD_MS)
                    }
                    gestures.onTouchEvent(event)
                }
                MotionEvent.ACTION_MOVE -> {
                    // Si el dedo se va en horizontal es swipe,
                    // no mantener el borde: cancela el 2× antes
                    // de que se active (v1.0.3).
                    val dx = event.x - touchDownX
                    val dy = event.y - touchDownY
                    if (!holdActive &&
                        kotlin.math.abs(dx) > dp(24) &&
                        kotlin.math.abs(dx) > kotlin.math.abs(dy)
                    ) {
                        handler.removeCallbacks(holdActivate)
                    }
                    if (!holdActive) gestures.onTouchEvent(event)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(holdActivate)
                    if (holdActive) {
                        // Soltar el borde: velocidad normal y el
                        // toque no cuenta como tap (v0.3.41).
                        holdActive = false
                        if (::player.isInitialized) {
                            player.setPlaybackSpeed(VideoHoldRules.NORMAL_SPEED)
                        }
                        hintView.visibility = View.GONE
                        scheduleHide()
                    } else {
                        gestures.onTouchEvent(event)
                    }
                    holdEdge = false
                }
                else -> if (!holdActive) gestures.onTouchEvent(event)
            }
            true
        }

        setContentView(root)
        applySafeSystemBars(lightBars = false)
        applyBarPadding()
    }

    /** Botón de icono dibujado (v0.3.16, sin emoticones). */
    private fun iconControlButton(
        icon: PromoIcon, description: String, iconDp: Int,
        action: () -> Unit
    ) = FrameLayout(this).apply {
        contentDescription = description
        layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        isClickable = true
        addView(PromoIconView(this@PlayerActivity, icon, Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(dp(iconDp), dp(iconDp))
                .apply { gravity = Gravity.CENTER }
        })
        setOnClickListener { action(); scheduleHide() }
    }

    /** Pastilla con icono dibujado + texto claro. */
    private fun iconPillButton(
        icon: PromoIcon, label: String, action: () -> Unit
    ) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        contentDescription = label
        isClickable = true
        minimumHeight = dp(48)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        background = null
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) }
        addView(PromoIconView(this@PlayerActivity, icon, Color.WHITE).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
                .apply { marginEnd = dp(7) }
        })
        addView(TextView(this@PlayerActivity).apply {
            text = label
            textSize = 14f
            setTextColor(Color.WHITE)
            setShadowLayer(5f, 0f, 1f, Color.argb(190, 0, 0, 0))
        })
        setOnClickListener { action(); scheduleHide() }
    }

    /** Que los controles no se encimen con las barras del sistema. */
    private fun applyBarPadding() {
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(
                WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
            )
            topBar.setPadding(dp(8), bars.top + dp(10), dp(16), dp(18))
            controls.setPadding(dp(18), dp(12), dp(18), bars.bottom + dp(12))
            insets
        }
        root.requestApplyInsets()
    }

    private fun setControlsVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        controls.visibility = v
        topBar.visibility = v
        if (::bottomGradient.isInitialized) bottomGradient.visibility = v
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideControls)
        if (::player.isInitialized && player.isPlaying) {
            handler.postDelayed(hideControls, 3000)
        }
    }

    // ---------- Reproducción ----------

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playIcon.icon = if (isPlaying) PromoIcon.PAUSE else PromoIcon.PLAY
            playButton.contentDescription =
                if (isPlaying) L.t("Pausar") else L.t("Reproducir")
            if (isPlaying) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                scheduleHide()
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                handler.removeCallbacks(hideControls)
                setControlsVisible(true)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateTitle()
            subtitleView.visibility = View.GONE
        }

        override fun onVideoSizeChanged(size: VideoSize) {
            videoWidth = size.width
            videoHeight = size.height
            fitSurface()
        }

        override fun onCues(cueGroup: CueGroup) {
            val text = cueGroup.cues.mapNotNull { it.text?.toString() }
                .joinToString("\n").trim()
            subtitleView.text = text
            subtitleView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                clearPosition(currentPath())
                setControlsVisible(true)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val index = player.currentMediaItemIndex
            if (errorShownFor == index) return
            errorShownFor = index
            val item = Item(
                currentPath(), names.getOrElse(index) { File(currentPath()).name },
                false, 0, 0
            )
            AlertDialog.Builder(this@PlayerActivity)
                .setTitle(L.t("No se pudo reproducir"))
                .setMessage(
                    L.t("Pluma Files no pudo reproducir «{0}» ", item.name) +
                        L.t("({0}). Puede ser un códec ", errorDescription(error)) +
                        L.t("que tu teléfono no decodifica por hardware. ") +
                        L.t("Prueba abrirlo con otra app.")
                )
                .setPositiveButton(L.t("Abrir con otra app")) { _, _ ->
                    openFile(this@PlayerActivity, item)
                    finish()
                }
                .setNegativeButton(L.t("Cerrar")) { _, _ -> finish() }
                .setCancelable(false)
                .show()
        }
    }

    private fun errorDescription(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED -> L.t("códec no soportado")
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> L.t("formato no reconocido")
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> L.t("archivo no encontrado")
        else -> L.t("error {0}", error.errorCodeName)
    }

    private fun fitSurface() {
        if (videoWidth <= 0 || videoHeight <= 0 || root.width == 0) return
        val ratio = videoWidth.toFloat() / videoHeight
        val rootRatio = root.width.toFloat() / root.height
        val params = surface.layoutParams as FrameLayout.LayoutParams
        if (ratio > rootRatio) {
            params.width = root.width
            params.height = (root.width / ratio).toInt()
        } else {
            params.height = root.height
            params.width = (root.height * ratio).toInt()
        }
        params.gravity = Gravity.CENTER
        surface.layoutParams = params
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) fitSurface()
    }

    private fun currentPath(): String =
        paths.getOrElse(player.currentMediaItemIndex) { paths.first() }

    private fun updateTitle() {
        val i = player.currentMediaItemIndex
        titleView.text = names.getOrElse(i) { File(paths[i]).name }
    }

    /** Doble toque izquierda/derecha: ∓10 s con indicador. */
    private fun seekByDoubleTap(x: Float) {
        if (!::player.isInitialized) return
        val delta = VideoHoldRules.seekDeltaMs(x, root.width)
        player.seekTo(
            VideoHoldRules.seekTargetMs(
                player.currentPosition, delta, player.duration
            )
        )
        hintView.text = if (delta < 0) "-10 s" else "+10 s"
        hintView.contentDescription =
            if (delta < 0) L.t("Retroceder 10 segundos")
            else L.t("Adelantar 10 segundos")
        hintView.visibility = View.VISIBLE
        handler.removeCallbacks(hideSeekHint)
        handler.postDelayed(hideSeekHint, 700)
        updateProgress()
    }

    private fun togglePlay() {
        if (player.isPlaying) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    private fun previous() {
        savePosition()
        if (player.currentPosition > 3000 || !player.hasPreviousMediaItem()) {
            player.seekTo(0)
        } else {
            player.seekToPreviousMediaItem()
            player.seekTo(savedPosition(currentPath()))
        }
        player.play()
    }

    private fun next() {
        savePosition()
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            player.seekTo(savedPosition(currentPath()))
            player.play()
        } else {
            toast(L.t("Es el último video de la lista"))
        }
    }

    /**
     * Swipe en video (v1.0.4): izquierda = siguiente,
     * derecha = anterior, con indicador breve del nombre
     * del video al que se pasa. Reusa previous()/next(),
     * así que respeta posición guardada y avisos de extremo.
     */
    private fun swipeVideo(direction: Int) {
        if (!::player.isInitialized) return
        val current = player.currentMediaItemIndex
        if (direction > 0) {
            if (!player.hasNextMediaItem()) {
                next()
                return
            }
            val name = names.getOrElse(current + 1) {
                File(paths[current + 1]).name
            }
            next()
            showNameHint(name, L.t("Video siguiente: {0}", name))
        } else {
            val target = if (player.currentPosition > 3000 ||
                !player.hasPreviousMediaItem()
            ) current else current - 1
            val name = names.getOrElse(target) { File(paths[target]).name }
            previous()
            showNameHint(name, L.t("Video anterior: {0}", name))
        }
    }

    private fun showNameHint(name: String, description: String) {
        hintView.text = name
        hintView.contentDescription = description
        hintView.visibility = View.VISIBLE
        handler.removeCallbacks(hideSeekHint)
        handler.postDelayed(hideSeekHint, 1200)
    }

    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        requestedOrientation = if (fullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        // Pantalla completa solo se pide con la pantalla ya
        // montada, pero el acceso va seguro igual (v0.3.11).
        val controller = safeInsetsController()
        if (fullscreen) {
            controller?.hide(WindowInsets.Type.systemBars())
            controller?.systemBarsBehavior =
                WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller?.show(WindowInsets.Type.systemBars())
        }
        handler.postDelayed({ fitSurface() }, 300)
    }

    private fun showTracksDialog(type: Int) {
        val groups = player.currentTracks.groups.filter { it.type == type }
        val isAudio = type == C.TRACK_TYPE_AUDIO
        if (groups.isEmpty()) {
            toast(
                if (isAudio) L.t("Este video no trae pistas de audio extra")
                else L.t("Este video no trae subtítulos")
            )
            return
        }
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        if (!isAudio) {
            labels.add(L.t("Sin subtítulos"))
            actions.add {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            }
        }
        for (group in groups) {
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val lang = format.language?.let {
                    Locale(it).getDisplayLanguage(L.locale())
                }?.takeIf { it.isNotBlank() }
                val label = listOfNotNull(format.label, lang)
                    .joinToString(" · ").ifEmpty { L.t("Pista {0}", labels.size + 1) }
                labels.add(if (group.isTrackSelected(i)) L.t("{0} (actual)", label) else label)
                actions.add {
                    player.trackSelectionParameters = player.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                        .build()
                }
            }
        }
        showPlumaMenu(
            title = if (isAudio) L.t("Pista de audio") else L.t("Subtítulos"),
            fallbackIcon = if (isAudio) PromoIcon.MUSIC
                else PromoIcon.SUBTITLES,
            options = labels.mapIndexed { i, label ->
                label to actions[i]
            }
        )
    }

    private fun updateProgress() {
        if (!::player.isInitialized || seeking) return
        val duration = player.duration
        val position = player.currentPosition
        if (duration > 0) {
            seekBar.progress = (1000 * position / duration).toInt()
            timeView.text = formatTime(position)
            remainingView.text = "-${formatTime(maxOf(0, duration - position))}"
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = maxOf(0, ms) / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    // ---------- Memoria de posición ----------

    private fun savedPosition(path: String): Long =
        prefs.getLong("video_pos_$path", 0L)

    private fun savePosition() {
        if (!::player.isInitialized) return
        val duration = player.duration
        val position = player.currentPosition
        if (duration > 0 && position > 5000 && duration - position > 10_000) {
            prefs.edit().putLong("video_pos_${currentPath()}", position).apply()
        } else if (duration > 0 && abs(duration - position) <= 10_000) {
            clearPosition(currentPath())
        }
    }

    private fun clearPosition(path: String) {
        prefs.edit().remove("video_pos_$path").apply()
    }

    private fun toast(text: String) =
        Toast.makeText(this, L.t(text), Toast.LENGTH_SHORT).show()

    // ---------- Ciclo de vida ----------

    override fun onStart() {
        super.onStart()
        handler.post(progressTick)
    }

    override fun onResume() {
        super.onResume()
        if (wasPlaying && ::player.isInitialized) player.play()
    }

    override fun onPause() {
        super.onPause()
        if (::player.isInitialized) {
            wasPlaying = player.isPlaying
            handler.removeCallbacks(holdActivate)
            if (holdActive) {
                holdActive = false
                player.setPlaybackSpeed(VideoHoldRules.NORMAL_SPEED)
                hintView.visibility = View.GONE
            }
            savePosition()
            player.pause()
        }
    }

    override fun onStop() {
        handler.removeCallbacks(progressTick)
        super.onStop()
    }

    override fun finish() {
        // Al volver, la lista queda en el video actual (v0.3.2).
        try {
            if (::player.isInitialized) ReturnAnchor.set(currentPath())
        } catch (e: Throwable) { }
        super.finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::player.isInitialized) {
            savePosition()
            player.release()
        }
        super.onDestroy()
    }
}
