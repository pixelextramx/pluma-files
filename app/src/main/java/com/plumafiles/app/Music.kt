package com.plumafiles.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.WindowInsets
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.extractor.metadata.flac.VorbisComment
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.CommentFrame
import java.io.File
import java.util.Locale

/**
 * Servicio en primer plano de música: mantiene el proceso vivo con
 * la pantalla apagada y pone los controles en la notificación y en
 * la pantalla de bloqueo vía MediaSession de la plataforma (sin
 * módulos extra de Media3, para no inflar la APK).
 */
class MusicService : Service() {

    private var session: MediaSession? = null
    private var foregrounded = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        L.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, L.t("Música de Pluma Files"),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = L.t("Controles de la música que suena en Pluma Files")
                setShowBadge(false)
            }
        )
        session = MediaSession(this, "PlumaFilesMusica").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { MusicEngine.resume() }
                override fun onPause() { MusicEngine.pause() }
                override fun onSkipToNext() { MusicEngine.next() }
                override fun onSkipToPrevious() { MusicEngine.previous() }
                override fun onSeekTo(pos: Long) { MusicEngine.seekTo(pos) }
                override fun onStop() { stopMusic() }
            })
            isActive = true
        }
        MusicEngine.onServiceUpdate = {
            runCatching { refresh() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            when (intent?.action) {
                ACTION_TOGGLE -> MusicEngine.toggle()
                ACTION_NEXT -> MusicEngine.next()
                ACTION_PREV -> MusicEngine.previous()
                ACTION_STOP -> { stopMusic(); return START_NOT_STICKY }
            }
            refresh()
        } catch (e: Throwable) {
            // v0.3.9: un fallo del servicio no cierra Pluma. Si
            // Android esperaba startForeground (arranque con
            // startForegroundService), se cumple antes de parar:
            // no hacerlo tumba el proceso con
            // ForegroundServiceDidNotStartInTimeException.
            ensureForeground()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_STICKY
    }

    /** Entra a primer plano sí o sí, con la notificación actual. */
    private fun ensureForeground() {
        if (foregrounded) return
        runCatching {
            val notif = buildNotification()
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(
                    NOTIF_ID, notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
            foregrounded = true
        }
    }

    private fun stopMusic() {
        MusicEngine.stop(this)
        ensureForeground()
        stopForeground(STOP_FOREGROUND_REMOVE)
        foregrounded = false
        stopSelf()
    }

    /** Notificación + estado de la sesión, al día con el motor. */
    private fun refresh() {
        if (!MusicEngine.active) {
            // Cola terminada o detenida: fuera servicio y aviso.
            // v0.3.9: si el arranque fue con startForegroundService
            // y aún no entrábamos a primer plano, hay que entrar
            // antes de parar o Android tumba el proceso.
            ensureForeground()
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregrounded = false
            stopSelf()
            return
        }
        if (foregrounded) {
            runCatching {
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIF_ID, buildNotification())
            }
        } else {
            ensureForeground()
        }
        runCatching { updateSession() }
    }

    private fun actionIntent(action: String, code: Int): PendingIntent =
        PendingIntent.getService(
            this, code,
            Intent(this, MusicService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun buildNotification(): Notification {
        val playing = MusicEngine.playIntent
        val openIntent = PendingIntent.getActivity(
            this, 10,
            Intent(this, MusicActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_headset)
            .setContentTitle(MusicEngine.currentTitle())
            .setContentText(
                MusicEngine.currentArtist().ifEmpty { "Pluma Files" }
            )
            .setSubText("Pluma Files")
            .setContentIntent(openIntent)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_previous, L.t("Anterior"),
                    actionIntent(ACTION_PREV, 1)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    if (playing) android.R.drawable.ic_media_pause
                    else android.R.drawable.ic_media_play,
                    if (playing) L.t("Pausar") else L.t("Reproducir"),
                    actionIntent(ACTION_TOGGLE, 2)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_next, L.t("Siguiente"),
                    actionIntent(ACTION_NEXT, 3)
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel, L.t("Cerrar"),
                    actionIntent(ACTION_STOP, 4)
                ).build()
            )
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        MusicEngine.currentArtwork()?.let { builder.setLargeIcon(it) }
        return builder.build()
    }

    private fun updateSession() {
        val s = session ?: return
        val p = MusicEngine.player ?: return
        // Estado por intención (v1.1.4): en duck o
        // transitorio con reanudar pendiente no parpadea
        // entre PLAYING y PAUSED; la velocidad sí es la
        // real.
        val state = if (MusicEngine.playIntent) PlaybackState.STATE_PLAYING
            else PlaybackState.STATE_PAUSED
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_SEEK_TO or
                        PlaybackState.ACTION_STOP
                )
                .setState(state, p.currentPosition, if (p.isPlaying) 1f else 0f)
                .build()
        )
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, MusicEngine.currentTitle())
            .putString(MediaMetadata.METADATA_KEY_ARTIST, MusicEngine.currentArtist())
            .putString(MediaMetadata.METADATA_KEY_ALBUM, MusicEngine.currentAlbum())
            .putLong(
                MediaMetadata.METADATA_KEY_DURATION,
                if (p.duration > 0) p.duration else 0
            )
        MusicEngine.currentArtwork()?.let {
            meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
        }
        s.setMetadata(meta.build())
    }

    override fun onDestroy() {
        if (MusicEngine.onServiceUpdate != null) MusicEngine.onServiceUpdate = null
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "pluma_musica"
        private const val NOTIF_ID = 4201
        const val ACTION_TOGGLE = "com.plumafiles.app.MUSICA_TOGGLE"
        const val ACTION_NEXT = "com.plumafiles.app.MUSICA_NEXT"
        const val ACTION_PREV = "com.plumafiles.app.MUSICA_PREV"
        const val ACTION_STOP = "com.plumafiles.app.MUSICA_STOP"
    }
}

/** Pantalla del reproductor de música, en español y con el diseño de la app. */
class MusicActivity : Activity() {

    private val navy = Color.rgb(13, 27, 76)
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var artworkView: ImageView
    private lateinit var artworkFallback: View
    private lateinit var titleView: TextView
    private lateinit var artistView: TextView
    private lateinit var albumView: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var timeView: TextView
    private lateinit var remainingView: TextView
    private lateinit var pal: PromoPalette
    private lateinit var playButton: FrameLayout
    // Iconos dibujados; null si en este teléfono fallaron y
    // entró el símbolo de texto de respaldo (v0.3.10).
    private var playIcon: PromoIconView? = null
    private var playFallbackText: TextView? = null
    private lateinit var shuffleButton: FrameLayout
    private var shuffleIcon: PromoIconView? = null
    private lateinit var repeatButton: FrameLayout
    private var repeatIcon: PromoIconView? = null
    private lateinit var queueView: TextView
    // Botón del ecualizador bajo los controles (v0.3.26).
    private var eqButton: FrameLayout? = null
    private var eqIcon: PromoIconView? = null
    private var eqLabel: TextView? = null
    // Salida de audio bajo el Ecualizador (v0.3.40).
    private var outputIcon: PromoIconView? = null
    private var outputLabel: TextView? = null
    // Beta8: «Salida: estándar/Hi-res» sobre el dispositivo.
    private var outputKindLabel: TextView? = null
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(
            addedDevices: Array<out AudioDeviceInfo>?
        ) = updateAudioOutput()
        override fun onAudioDevicesRemoved(
            removedDevices: Array<out AudioDeviceInfo>?
        ) = updateAudioOutput()
    }

    // Volteo de datos y lírica sobre la carátula (v0.3.12).
    private lateinit var artFrame: FrameLayout
    private lateinit var infoPanel: ScrollView
    private lateinit var infoText: TextView
    private lateinit var lyricsDim: View
    private lateinit var lyricsScroll: ScrollView
    private lateinit var lyricsBox: LinearLayout
    private lateinit var lyricsButton: FrameLayout
    private var lyricsIcon: PromoIconView? = null
    private var lyricsFallbackText: TextView? = null
    private var showingInfo = false
    private var lyricsOn = false
    private var flipping = false
    private var flipGeneration = 0
    private var flipStartedAt = 0L
    private var currentLyrics: ParsedLyrics? = null
    // v0.3.14: las etiquetas pueden no estar leídas todavía
    // al abrir/cambiar de canción; eso es «pendiente», no
    // «sin letra», y no debe disparar el aviso.
    private var lyricsMetadataReady = false
    private var noLyricsToastPath: String? = null
    private var noLyricsToast: Toast? = null
    private var lyricsLineViews: List<TextView> = emptyList()
    private var activeLyricIndex = -2
    private var activeWordIndex = -2
    private var activeWordBucket = -1
    private var highlightedLineView: TextView? = null
    private var extrasKey: String? = null
    private var extrasPath: String? = null

    /** Secciones que cayeron a su respaldo al construir (v0.3.10). */
    private val fallbacksUsed = mutableListOf<String>()

    private var seeking = false
    // v1.1.0: favorita, biblioteca y tema según carátula.
    // v1.1.1: el corazón se sustituye por «+» (añadir a
    // favoritos o a una lista); el icono se tiñe si la
    // canción ya es favorita.
    private var addIcon: PromoIconView? = null
    private var addButton: FrameLayout? = null
    private var rootLayout: LinearLayout? = null
    private var themedArtKey: String? = null
    private var errorShownFor: String? = null
    private var lastArtworkPath: String? = null

    private val engineListener: () -> Unit = { refresh() }
    private val tick = object : Runnable {
        override fun run() {
            runCatching { updateProgress() }
            // Beta 90: con letra visible el tick va a 80 ms
            // para rellenar cada palabra de forma fluida;
            // sin letra, 250 ms basta y gasta menos.
            handler.postDelayed(this, if (lyricsOn) 80 else 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L.init(this)
        PlumaDiagnostics.noteZone(L.t("Música"))
        // Beta 1.1.4 (89): al volver del segundo plano
        // sin reproducir, el reproductor puede venir
        // vacío/IDLE/ENDED o el proceso recién recreado.
        // Se conserva si está sano y si no se recarga la
        // cola en memoria o la guardada, en pausa.
        runCatching { MusicEngine.ensureRestored(this) }
        if (MusicEngine.queuePaths.isEmpty()) {
            // Proceso reiniciado sin cola (p. ej. desde la
            // notificación tras matar la app): al explorador.
            runCatching {
                startActivity(Intent(this, MainActivity::class.java))
            }
            finish()
            return
        }
        runCatching { requestNotificationPermission() }
        try {
            buildUi()
            if (fallbacksUsed.isNotEmpty()) {
                // Alguna pieza cayó a su respaldo: el diseño
                // completo abrió igual, pero queda diagnóstico
                // compartible con la sección y el error (v0.3.10).
                AlertDialog.Builder(this)
                    .setTitle(L.t("Reproductor con un ajuste"))
                    .setMessage(
                        L.t("Una parte del diseño no se pudo dibujar ") +
                            L.t("en este teléfono ({0}) ", fallbacksUsed.joinToString()) +
                            L.t("y entró su respaldo. Quedó guardado un ") +
                            L.t("diagnóstico para corregirlo con datos.")
                    )
                    .setPositiveButton(L.t("Compartir diagnóstico")) { _, _ ->
                        sharePlumaDiagnostic(this)
                    }
                    .setNegativeButton(L.t("Cerrar"), null)
                    .show()
            }
        } catch (e: Throwable) {
            // Última red: si ni por secciones se pudo construir,
            // pantalla simple en vez de cerrar Pluma, con el
            // tipo de error a la vista y diagnóstico guardado.
            recordPlumaDiagnostic(this, L.t("pantalla del reproductor"), e)
            toast(
                L.t("El reproductor se abrió en modo simple ") +
                    "(${e.javaClass.simpleName})"
            )
            buildFallbackUi()
        }
        MusicEngine.addListener(engineListener)
        runCatching { refresh() }
    }

    /** Respaldo mínimo: título, reproducir/pausar y volver. */
    private fun buildFallbackUi() {
        pal = promoPalette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(28), dp(28), dp(28))
            background = promoBackground(this@MusicActivity, pal)
        }
        titleView = TextView(this).apply {
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.text)
            gravity = Gravity.CENTER
        }
        root.addView(titleView)
        root.addView(TextView(this).apply {
            text = L.t("Reproducir / Pausar")
            contentDescription = L.t("Reproducir o pausar")
            isClickable = true
            textSize = 17f
            setTextColor(pal.accent)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(28), dp(20), dp(12))
            setOnClickListener { runCatching { MusicEngine.toggle() } }
        })
        root.addView(TextView(this).apply {
            text = L.t("Volver")
            contentDescription = L.t("Volver")
            isClickable = true
            textSize = 17f
            setTextColor(pal.text)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setOnClickListener { finish() }
        })
        root.addView(TextView(this).apply {
            text = L.t("Compartir diagnóstico")
            contentDescription = L.t("Compartir diagnóstico")
            isClickable = true
            textSize = 15f
            setTextColor(pal.accent)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setOnClickListener { sharePlumaDiagnostic(this@MusicActivity) }
        })
        setContentView(root)
        applySafeSystemBars(lightBars = !pal.dark)
    }

    override fun onResume() {
        super.onResume()
        // La pantalla puede seguir en la tarea aunque el
        // reproductor se haya vaciado detrás: restaurar
        // antes de pintar, no «Sin canción» a 0:00.
        runCatching { MusicEngine.ensureRestored(this) }
        handler.removeCallbacks(tick)
        handler.post(tick)
        runCatching { refresh() }
        // Salida en vivo (v0.3.40): conectar/desconectar
        // Bluetooth o cable actualiza el indicador solo.
        runCatching {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            am.registerAudioDeviceCallback(audioDeviceCallback, handler)
        }
        updateAudioOutput()
    }

    override fun onPause() {
        // Foto de canción/cola/posición confirmada en
        // disco antes de quedar en segundo plano.
        runCatching { MusicEngine.persistForBackground(this) }
        handler.removeCallbacks(tick)
        runCatching {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            am.unregisterAudioDeviceCallback(audioDeviceCallback)
        }
        super.onPause()
    }

    /** Beta8: «Salida: estándar» o «Salida: Hi-res» sobre
     *  el dispositivo, según la ruta real del sink. */
    private fun updateOutputKind() {
        val view = outputKindLabel ?: return
        view.text = if (
            HiResRules.outputKindIsHiRes(HiResState.label)
        ) {
            L.t("Salida: Hi-res")
        } else {
            L.t("Salida: estándar")
        }
    }

    /** Qué dispositivo reproduce (v0.3.40), sin permisos
     *  nuevos: el nombre Bluetooth solo si Android lo da;
     *  si exige permiso, queda «Bluetooth» a secas. */
    private fun updateAudioOutput() {
        val label = outputLabel ?: return
        val output = try {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            val devices = am.getDevices(
                AudioManager.GET_DEVICES_OUTPUTS
            ).map { info ->
                val kind = when (info.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_SPEAKER ->
                        AudioOutputRules.Kind.BLUETOOTH
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES ->
                        AudioOutputRules.Kind.WIRED
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_USB_ACCESSORY ->
                        AudioOutputRules.Kind.USB
                    AudioDeviceInfo.TYPE_HDMI,
                    AudioDeviceInfo.TYPE_HDMI_ARC,
                    AudioDeviceInfo.TYPE_HDMI_EARC ->
                        AudioOutputRules.Kind.HDMI
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE ->
                        AudioOutputRules.Kind.SPEAKER
                    else -> AudioOutputRules.Kind.OTHER
                }
                val name = try {
                    info.productName?.toString()
                } catch (e: Throwable) {
                    null
                }
                AudioOutputRules.Device(kind, name)
            }
            AudioOutputRules.choose(devices)
        } catch (e: Throwable) {
            AudioOutputRules.Output(
                AudioOutputRules.Kind.SPEAKER,
                L.t("Altavoz del teléfono")
            )
        }
        label.text = output.label
        label.contentDescription = L.t("Reproduciendo en {0}", output.label)
        updateOutputKind()
        outputIcon?.icon = when (output.kind) {
            AudioOutputRules.Kind.BLUETOOTH -> PromoIcon.BLUETOOTH
            AudioOutputRules.Kind.WIRED,
            AudioOutputRules.Kind.USB -> PromoIcon.HEADPHONES
            else -> PromoIcon.SPEAKER
        }
    }

    override fun finish() {
        // Al volver, la lista queda en la canción actual (v0.3.2).
        ReturnAnchor.set(MusicEngine.currentPath())
        super.finish()
    }

    override fun onDestroy() {
        MusicEngine.removeListener(engineListener)
        super.onDestroy()
    }

    /** Android 13+ pide permiso para mostrar la notificación con controles. */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /**
     * Construye una sección del diseño; si falla en este
     * teléfono, anota diagnóstico con sección y error, marca
     * el respaldo usado y sigue con la alternativa simple en
     * vez de tumbar la pantalla entera (v0.3.10). En el
     * Motorola de Kevin el diseño completo caía a modo simple
     * sin decir qué pieza era; ahora cada pieza se defiende
     * sola y la que falle queda identificada.
     */
    private fun <T> section(name: String, block: () -> T, fallback: () -> T): T =
        try {
            block()
        } catch (e: Throwable) {
            recordPlumaDiagnostic(this, name, e)
            if (name !in fallbacksUsed) fallbacksUsed.add(name)
            fallback()
        }

    /**
     * Icono dibujado centrado; si PromoIconView falla en este
     * teléfono, símbolo de texto equivalente. Devuelve la
     * vista lista para agregar y el icono (null si fue texto).
     */
    private fun promoIconOrSymbol(
        icon: PromoIcon, color: Int, sizeDp: Int,
        symbol: String, symbolSp: Float
    ): Pair<View, PromoIconView?> = section(L.t("iconos del reproductor"), {
        val view = PromoIconView(this, icon, color).apply {
            layoutParams = FrameLayout.LayoutParams(
                dp(sizeDp), dp(sizeDp)
            ).apply { gravity = Gravity.CENTER }
        }
        view to view
    }, {
        val view = TextView(this).apply {
            text = symbol
            textSize = symbolSp
            setTextColor(color)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                dp(sizeDp), dp(sizeDp)
            ).apply { gravity = Gravity.CENTER }
        }
        view to null
    })

    private fun buildUi() {
        // Piel promo v0.3.6, ajustada en v0.3.7 tras la captura
        // de Kevin: encabezado bajo la barra de estado, iconos
        // dibujados (nada de emoji en cuadrito), progreso grueso
        // turquesa y composición equilibrada sin hueco muerto.
        pal = promoPalette(this)
        window.statusBarColor = pal.bgTop
        window.navigationBarColor = pal.bgBottom
        // Las barras se aplican al final, tras setContentView:
        // pedir insetsController antes de que exista la
        // decoración tronaba en el Motorola (v0.3.11).
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = promoBackground(this@MusicActivity, pal)
            rootLayout = this
            // La barra de navegación no tapa las pastillas.
            setOnApplyWindowInsetsListener { v, insets ->
                val bottom = insets.getInsets(
                    WindowInsets.Type.navigationBars()
                ).bottom
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bottom)
                insets
            }
        }

        // Encabezado: ← Reproduciendo / cola en turquesa, con el
        // mismo inset de barra de estado que las pantallas buenas
        // (editor/visor): padding estimado + inset real.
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
            addView(
                promoIconOrSymbol(
                    PromoIcon.BACK, pal.text, 28, L.t("Volver"), 16f
                ).first
            )
            setOnClickListener { finish() }
        })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(4) }
            addView(TextView(this@MusicActivity).apply {
                this.text = L.t("Reproduciendo")
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(pal.text)
            })
            queueView = TextView(this@MusicActivity).apply {
                textSize = 13f
                setTextColor(pal.accent)
            }
            addView(queueView)
        })
        // Biblioteca (v1.1.0): listas, artistas, álbumes,
        // favoritas, historial y estadísticas, como app aparte.
        header.addView(FrameLayout(this).apply {
            contentDescription = L.t("Biblioteca de música")
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            addView(
                promoIconOrSymbol(
                    PromoIcon.LIST, pal.text, 26,
                    L.t("Biblioteca"), 14f
                ).first
            )
            setOnClickListener {
                openScreenSafely(
                    L.t("Biblioteca de música"),
                    L.t("No se pudo abrir la biblioteca")
                ) {
                    Intent(
                        this@MusicActivity,
                        MusicLibraryActivity::class.java
                    )
                }
            }
        })
        root.addView(header)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(8), dp(28), dp(20))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        fun spacer(weight: Float) = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, weight
            )
        }
        // Respiro arriba y abajo a partes iguales: sin las
        // pastillas de velocidad/otra app (v0.3.11) el conjunto
        // queda centrado, sin hueco muerto.
        body.addView(spacer(1f))

        // Portada grande con esquinas suaves, tamaño según la
        // pantalla para que el conjunto respire en vertical.
        val metrics = resources.displayMetrics
        val widthDp = (metrics.widthPixels / metrics.density).toInt()
        val heightDp = (metrics.heightPixels / metrics.density).toInt()
        val artDp = minOf(widthDp - 56, (heightDp * 0.37f).toInt())
            .coerceIn(240, 340)
        artFrame = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(pal.accent, pal.accent2)
            ).apply { cornerRadius = dp(24).toFloat() }
            elevation = dp(10).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(artDp)
            )
            // Pulsar la carátula la voltea y muestra los datos
            // de la canción; pulsar de nuevo regresa (v0.3.12).
            isClickable = true
            contentDescription =
                L.t("Carátula. Tocar para ver los datos de la canción")
            cameraDistance = dp(1400).toFloat()
            setOnClickListener { flipArtwork() }
            // v1.1.0: deslizar la carátula cambia de canción
            // (izquierda siguiente, derecha anterior); el
            // toque corto sigue volteando a los datos.
            var downX = 0f
            var downY = 0f
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                    }
                    MotionEvent.ACTION_UP -> {
                        val dx = event.x - downX
                        val dy = event.y - downY
                        if (kotlin.math.abs(dx) > dp(56) &&
                            kotlin.math.abs(dx) >
                            kotlin.math.abs(dy) * 1.4f
                        ) {
                            swipeChangeSong(
                                swipeFadeDirection(
                                    dx, dp(56).toFloat()
                                ) < 0
                            )
                            return@setOnTouchListener true
                        }
                    }
                }
                false
            }
        }
        artworkFallback = promoIconOrSymbol(
            PromoIcon.MUSIC, Color.argb(225, 255, 255, 255),
            150, L.t("Música"), 28f
        ).first.apply {
            contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        artworkView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }
        artFrame.addView(artworkFallback)
        artFrame.addView(artworkView)

        // Cara trasera del volteo: datos de la canción sobre
        // panel marino, desplazable si no caben (v0.3.12).
        infoText = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            setLineSpacing(0f, 1.35f)
            setPadding(dp(22), dp(20), dp(22), dp(20))
        }
        infoPanel = ScrollView(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(pal.panel, pal.bgBottom)
            ).apply { cornerRadius = dp(24).toFloat() }
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(infoText)
        }
        // La cara de datos recibe el toque igual que la
        // carátula (v0.3.13): el ScrollView se traga los
        // toques para desplazar y el clic del marco nunca
        // llegaba, por eso pulsar de nuevo no regresaba.
        // Toque corto sin arrastrar voltea; arrastrar sigue
        // desplazando los datos. El clic queda para
        // accesibilidad (TalkBack) y el guardián de volteo
        // evita el doble disparo.
        infoPanel.isClickable = true
        infoPanel.contentDescription =
            L.t("Datos de la canción. Tocar para volver a la carátula")
        infoPanel.setOnClickListener { flipArtwork() }
        installTap(infoPanel) { flipArtwork() }
        artFrame.addView(infoPanel)

        // Lírica: carátula oscurecida traslúcida y la letra
        // encima, línea actual turquesa (v0.3.12).
        lyricsDim = View(this).apply {
            setBackgroundColor(Color.argb(190, 3, 8, 28))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        artFrame.addView(lyricsDim)
        lyricsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        lyricsScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(lyricsBox)
        }
        // Toque corto fuera de una línea apaga la letra y
        // vuelve a la carátula; tocar una línea con tiempo
        // sigue saltando a ese momento y arrastrar desplaza
        // (v0.3.13, mismo arreglo que la cara de datos).
        installTap(lyricsScroll) { flipArtwork() }
        artFrame.addView(lyricsScroll)

        // Botón de lírica en la esquina superior derecha de
        // la carátula (v0.3.27, flecha azul de Kevin), encima
        // de la letra para poder apagarla desde ahí mismo.
        val (lyricsView, lyricsDrawn) = promoIconOrSymbol(
            PromoIcon.LYRICS, pal.muted, 23, L.t("Letra"), 12f
        )
        lyricsIcon = lyricsDrawn
        lyricsFallbackText = lyricsView as? TextView
        lyricsButton = FrameLayout(this).apply {
            contentDescription = L.t("Letra de la canción, desactivada")
            isClickable = true
            elevation = dp(6).toFloat()
            // Un poco más pequeño que en v0.3.27 (Kevin),
            // con área táctil razonable de 46 dp.
            layoutParams = FrameLayout.LayoutParams(dp(46), dp(46))
                .apply {
                    gravity = Gravity.TOP or Gravity.END
                    topMargin = dp(10)
                    marginEnd = dp(10)
                }
            addView(lyricsView)
            setOnClickListener { toggleLyrics() }
        }
        artFrame.addView(lyricsButton)
        updateLyricsButton()

        section(L.t("esquinas de la portada"), {
            artFrame.promoRoundedClip(24)
        }, { })
        body.addView(artFrame)

        // Título/artista/álbum a la izquierda y botón circular
        // de cola a la derecha (v0.3.27; la lírica se mudó a
        // la esquina de la carátula).
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(24), 0, 0)
        }
        val titleColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        titleView = TextView(this).apply {
            textSize = 25f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.text)
            maxLines = 2
        }
        titleColumn.addView(titleView)
        artistView = TextView(this).apply {
            textSize = 16f
            setTextColor(pal.muted)
            maxLines = 1
            setPadding(0, dp(3), 0, 0)
        }
        titleColumn.addView(artistView)
        albumView = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.accent)
            maxLines = 1
            setPadding(0, dp(1), 0, 0)
        }
        titleColumn.addView(albumView)
        titleRow.addView(titleColumn)

        // Cola de reproducción a la derecha del título, donde
        // antes iba el micrófono (v0.3.27, flecha roja de
        // Kevin). v1.1.1: 46 dp con icono de 23 dp, parejo
        // con el botón de la letra y con el «+».
        val (queueViewIcon, _) = promoIconOrSymbol(
            PromoIcon.LIST, pal.muted, 23, L.t("Cola"), 12f
        )
        val queueButton = FrameLayout(this).apply {
            contentDescription = L.t("Cola de reproducción")
            isClickable = true
            elevation = dp(4).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.panel)
                setStroke(dp(1).coerceAtLeast(1), pal.panelStroke)
            }
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                .apply { marginStart = dp(10) }
            addView(queueViewIcon)
            setOnClickListener { showQueue() }
        }
        // Botón «+» (v1.1.1, sustituye al corazón de
        // v1.1.0) junto a la cola: abre el menú de añadir
        // a favoritos o a una lista de reproducción.
        // Mismo tamaño visual y táctil que el botón de la
        // letra: 46 dp con icono de 23 dp.
        val (addView, addDrawn) = promoIconOrSymbol(
            PromoIcon.PLUS, pal.muted, 23, "+", 16f
        )
        addIcon = addDrawn
        val addBtn = FrameLayout(this).apply {
            contentDescription =
                L.t("Añadir a favoritos o a una lista de reproducción")
            isClickable = true
            elevation = dp(4).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.panel)
                setStroke(dp(1).coerceAtLeast(1), pal.panelStroke)
            }
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                .apply { marginStart = dp(10) }
            addView(addView)
            setOnClickListener { showAddMenu() }
        }
        addButton = addBtn
        titleRow.addView(addBtn)
        titleRow.addView(queueButton)
        body.addView(titleRow)

        seekBar = SeekBar(this).apply {
            max = 1000
            contentDescription = L.t("Progreso de la canción")
            promoSeekBar(this, pal)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(16)
                // Sin márgenes negativos (v0.3.12): sacar la
                // barra hacia el padding del cuerpo hacía que
                // el padre la recortara en el inicio de la
                // pista y el pulgar salía cortado a la mitad.
                // El respiro va dentro de la barra
                // (promoSeekBar) y los tiempos se alinean con
                // los extremos de la pista abajo.
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(sb: SeekBar?) { seeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    seeking = false
                    val duration = MusicEngine.currentDurationMs()
                    if (duration > 0) {
                        MusicEngine.seekTo(
                            duration * (sb?.progress ?: 0) / 1000
                        )
                    }
                }
            })
        }
        body.addView(seekBar)
        val times = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // Alineados con los extremos de la pista, que
            // empieza tras el padding interno de la barra
            // (15 dp: radio + anillo + respiro, v0.3.12).
            setPadding(dp(15), 0, dp(15), 0)
        }
        timeView = TextView(this).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.text)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        times.addView(timeView)
        remainingView = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.muted)
            gravity = Gravity.END
        }
        times.addView(remainingView)
        body.addView(times)

        // Controles con iconos dibujados: aleatorio, anterior,
        // play circular grande con degradado, siguiente, repetir.
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, 0)
        }
        fun iconButton(
            icon: PromoIcon, description: String,
            iconDp: Int, color: Int, symbol: String,
            action: () -> Unit
        ): Pair<FrameLayout, PromoIconView?> {
            val (view, drawn) = promoIconOrSymbol(
                icon, color, iconDp, symbol, 22f
            )
            val button = FrameLayout(this).apply {
                contentDescription = description
                isClickable = true
                // Peso 1 y alto 56: cinco botones centrados
                // (v0.3.27) con área táctil ≥48 dp.
                layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
                addView(view)
                setOnClickListener { action() }
            }
            return button to drawn
        }
        val (shuffleBtn, shuffleIco) = iconButton(
            PromoIcon.SHUFFLE, L.t("Aleatorio"), 26, pal.muted, L.t("Aleatorio")
        ) {
            val p = MusicEngine.player ?: return@iconButton
            // v1.1.0: aleatorio inteligente, sin repetir
            // artista seguido cuando la cola lo permite.
            MusicEngine.setSmartShuffle(!p.shuffleModeEnabled)
            toast(if (p.shuffleModeEnabled) L.t("Aleatorio inteligente activado") else L.t("Aleatorio apagado"))
            refresh()
        }
        shuffleButton = shuffleBtn; shuffleIcon = shuffleIco
        controls.addView(shuffleButton)
        controls.addView(iconButton(
            PromoIcon.PREVIOUS, L.t("Canción anterior"), 34, pal.text, L.t("Anterior")
        ) { MusicEngine.previous() }.first)
        val (playView, playDrawn) = promoIconOrSymbol(
            PromoIcon.PAUSE, pal.onAccent, 38, L.t("Pausar"), 16f
        )
        playIcon = playDrawn
        playFallbackText = playView as? TextView
        playButton = FrameLayout(this).apply {
            contentDescription = L.t("Pausar")
            isClickable = true
            background = promoPlayCircle(pal)
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(82), dp(82)).apply {
                marginStart = dp(10); marginEnd = dp(10)
            }
            addView(playView)
            setOnClickListener { MusicEngine.toggle() }
        }
        controls.addView(playButton)
        controls.addView(iconButton(
            PromoIcon.NEXT, L.t("Canción siguiente"), 34, pal.text, L.t("Siguiente")
        ) { MusicEngine.next() }.first)
        val (repeatBtn, repeatIco) = iconButton(
            PromoIcon.REPEAT, L.t("Repetir"), 26, pal.muted, L.t("Repetir")
        ) {
            val p = MusicEngine.player ?: return@iconButton
            p.repeatMode = when (p.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            toast(
                when (p.repeatMode) {
                    Player.REPEAT_MODE_ALL -> L.t("Repetir toda la cola")
                    Player.REPEAT_MODE_ONE -> L.t("Repetir esta canción")
                    else -> L.t("Repetir apagado")
                }
            )
            refresh()
        }
        repeatButton = repeatBtn; repeatIcon = repeatIco
        controls.addView(repeatButton)
        // Cinco controles centrados (v0.3.27): la cola se
        // mudó junto al título y la lírica a la carátula.
        body.addView(controls)

        // Botón del ecualizador (v0.3.26), centrado bajo los
        // controles donde lo marcó Kevin con el círculo rojo:
        // pastilla con icono de deslizadores dibujado y texto.
        val eqRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, 0)
        }
        val (eqIconView, eqDrawn) = promoIconOrSymbol(
            PromoIcon.EQUALIZER, pal.accent, 24, L.t("Ecualizador"), 14f
        )
        eqIcon = eqDrawn
        eqLabel = TextView(this).apply {
            text = L.t("Ecualizador")
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.text)
            setPadding(dp(10), 0, 0, 0)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        }
        eqButton = FrameLayout(this).apply {
            contentDescription = L.t("Ecualizador")
            isClickable = true
            elevation = dp(4).toFloat()
            layoutParams = LinearLayout.LayoutParams(dp(190), dp(54))
            val inner = LinearLayout(this@MusicActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                addView(eqIconView)
                addView(eqLabel)
            }
            addView(inner)
            setOnClickListener {
                openScreenSafely(
                    L.t("Ecualizador"),
                    L.t("No se pudo abrir el ecualizador")
                ) {
                    Intent(this@MusicActivity, EqualizerActivity::class.java)
                }
            }
        }
        eqRow.addView(eqButton)
        body.addView(eqRow)
        updateEqButton()

        // Salida de audio (v0.3.40, zona marcada por
        // Kevin): icono dibujado + texto claro bajo el
        // Ecualizador, en vivo al conectar/desconectar.
        // Beta8: encima del dispositivo, «Salida:
        // estándar» o «Salida: Hi-res».
        outputKindLabel = TextView(this).apply {
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.accent)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        body.addView(outputKindLabel)
        val outputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        val (outputIconView, outputDrawn) = promoIconOrSymbol(
            PromoIcon.SPEAKER, pal.accent, 20, L.t("Salida"), 12f
        )
        outputIcon = outputDrawn
        outputLabel = TextView(this).apply {
            textSize = 13.5f
            setTextColor(pal.muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8), 0, 0, 0)
        }
        outputRow.addView(outputIconView)
        outputRow.addView(outputLabel)
        outputRow.contentDescription = L.t("Salida de audio")
        body.addView(outputRow)
        updateAudioOutput()

        // El resto del alto se reparte: sin hueco muerto abajo.
        body.addView(spacer(1f))

        section(L.t("contenedor con desplazamiento"), {
            root.addView(ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                // fillViewport: en pantallas altas el cuerpo llena el
                // alto y los espaciadores equilibran; en bajas, scroll.
                isFillViewport = true
                addView(body)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ))
        }, {
            // Sin scroll: el cuerpo directo en la raíz.
            if (body.parent == null) {
                root.addView(body, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
                ))
            }
        })
        setContentView(root)
        applySafeSystemBars(lightBars = !pal.dark)
        section(L.t("insets de la pantalla"), {
            root.requestApplyInsets()
        }, { })
    }

    /**
     * Toque corto sobre un ScrollView sin quitarle el
     * desplazamiento: si el dedo se mueve más que el margen
     * de toque o tarda, es arrastre y no cuenta (v0.3.13).
     * Devuelve false siempre para que el scroll siga vivo.
     */
    private fun installTap(view: View, action: () -> Unit) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var downTime = 0L
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = event.eventTime
                }
                MotionEvent.ACTION_UP -> {
                    val moved = kotlin.math.abs(event.x - downX) > slop ||
                        kotlin.math.abs(event.y - downY) > slop
                    if (!moved && event.eventTime - downTime < 500) {
                        action()
                    }
                }
            }
            false
        }
    }

    /** Deja el volteo en reposo: sin giro ni estado pegado. */
    private fun resetFlip() {
        flipGeneration++
        flipping = false
        if (!::artFrame.isInitialized) return
        artFrame.animate().cancel()
        artFrame.rotationY = 0f
        if (::infoPanel.isInitialized) {
            infoPanel.visibility =
                if (showingInfo && !lyricsOn) View.VISIBLE
                else View.GONE
        }
        artFrame.contentDescription = if (showingInfo)
            L.t("Datos de la canción. Tocar para volver a la carátula")
        else L.t("Carátula. Tocar para ver los datos de la canción")
    }

    /** Voltea la carátula: datos de la canción <-> carátula. */
    private fun flipArtwork() {
        if (!::artFrame.isInitialized) return
        if (lyricsOn) {
            // Con la letra encima, tocar apaga la letra.
            setLyricsOn(false)
            return
        }
        if (flipping) {
            // Volteo en curso: se ignora el toque, salvo que
            // la animación se haya quedado pegada (p. ej. la
            // pantalla se pausó a mitad), que se reinicia.
            if (System.currentTimeMillis() - flipStartedAt < 700) {
                return
            }
            resetFlip()
        }
        flipping = true
        flipStartedAt = System.currentTimeMillis()
        val generation = ++flipGeneration
        val toInfo = !showingInfo
        artFrame.animate()
            .rotationY(90f)
            .setDuration(180)
            .withEndAction {
                if (generation != flipGeneration) return@withEndAction
                showingInfo = toInfo
                infoPanel.visibility =
                    if (toInfo) View.VISIBLE else View.GONE
                artFrame.contentDescription = if (toInfo)
                    L.t("Datos de la canción. Tocar para volver a la carátula")
                else L.t("Carátula. Tocar para ver los datos de la canción")
                artFrame.rotationY = -90f
                artFrame.animate()
                    .rotationY(0f)
                    .setDuration(180)
                    .withEndAction {
                        if (generation == flipGeneration) {
                            flipping = false
                            artFrame.rotationY = 0f
                        }
                    }
                    .start()
            }
            .start()
    }

    private var swipeAnimating = false

    /**
     * Fade in/out al deslizar para cambiar de canción
     * (v1.1.4, Kevin): la carátula sale desvaneciéndose
     * hacia el lado del gesto, cambia la canción y la
     * nueva entra desde el lado contrario. Si ya hay una
     * transición en curso, el gesto se ignora para no
     * encimar animaciones ni saltar dos canciones.
     */
    private fun swipeChangeSong(next: Boolean) {
        if (swipeAnimating) return
        swipeAnimating = true
        val outX = if (next) -dp(56).toFloat() else dp(56).toFloat()
        artFrame.animate().cancel()
        artFrame.animate()
            .alpha(0f).translationX(outX)
            .setDuration(150)
            .withEndAction {
                if (next) MusicEngine.next()
                else MusicEngine.previous()
                refresh()
                artFrame.translationX = -outX
                artFrame.animate()
                    .alpha(1f).translationX(0f)
                    .setDuration(220)
                    .withEndAction { swipeAnimating = false }
                    .start()
            }
            .start()
    }

    private fun toggleLyrics() {
        if (!lyricsOn) {
            loadSongExtras(force = true)
            val hasLyrics = currentLyrics?.isEmpty == false
            if (shouldWarnNoLyrics(
                    hasLyrics, lyricsMetadataReady
                )
            ) {
                warnNoLyricsOnce()
                setLyricsOn(false)
                return
            }
            // Con letra, o aún pendiente de leer etiquetas:
            // se enciende sin aviso. Si al terminar de leer
            // resulta que no trae, loadSongExtras avisa una
            // sola vez y apaga.
        }
        setLyricsOn(!lyricsOn)
    }

    /** Aviso de sin letra: una vez por canción, cancelable. */
    private fun warnNoLyricsOnce() {
        val path = MusicEngine.currentPath() ?: return
        if (noLyricsToastPath == path) return
        noLyricsToastPath = path
        noLyricsToast?.cancel()
        noLyricsToast = Toast.makeText(
            this, L.t("Esta canción no trae letra"),
            Toast.LENGTH_SHORT
        ).also { it.show() }
    }

    /** Si la letra apareció, ningún aviso viejo queda vivo. */
    private fun cancelNoLyricsToast() {
        noLyricsToast?.cancel()
        noLyricsToast = null
        noLyricsToastPath = null
    }

    private fun setLyricsOn(on: Boolean) {
        lyricsOn = on
        if (on && showingInfo) {
            showingInfo = false
            infoPanel.visibility = View.GONE
        }
        if (flipping) resetFlip()
        lyricsDim.visibility = if (on) View.VISIBLE else View.GONE
        lyricsScroll.visibility = if (on) View.VISIBLE else View.GONE
        activeLyricIndex = -2
        activeWordIndex = -2
        updateLyricsButton()
        if (on) {
            renderLyrics()
            syncLyrics(forceScroll = true)
        }
    }

    /** Botón circular de lírica: turquesa activo, apagado si no. */
    private fun updateLyricsButton() {
        if (!::lyricsButton.isInitialized) return
        lyricsButton.background = if (lyricsOn) {
            promoPlayCircle(pal)
        } else {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pal.panel)
                setStroke(dp(1).coerceAtLeast(1), pal.panelStroke)
            }
        }
        val color = if (lyricsOn) pal.onAccent else pal.muted
        lyricsIcon?.iconColor = color
        lyricsFallbackText?.setTextColor(color)
        lyricsButton.contentDescription =
            if (lyricsOn) L.t("Letra de la canción, activada")
            else L.t("Letra de la canción, desactivada")
    }

    /**
     * Datos y letra de la canción actual. Se recarga al cambiar
     * de canción o cuando los metadatos terminan de leerse; el
     * modo elegido (datos/letra) se conserva si aplica.
     */
    private fun loadSongExtras(force: Boolean = false) {
        if (!::infoText.isInitialized) return
        val path = MusicEngine.currentPath() ?: return
        if (path != extrasPath) {
            // Canción nueva: si el volteo quedó a mitad, a
            // reposo; el modo (datos/letra) se conserva. El
            // aviso de la anterior no se arrastra.
            extrasPath = path
            cancelNoLyricsToast()
            if (flipping) resetFlip()
        }
        val format = audioFormat()
        // Formato conocido = etiquetas ya leídas (pueden no
        // traer letra). Sin formato aún = pendiente.
        val metadataReady = format != null
        val metaLength = format?.metadata?.length() ?: 0
        val key = "$path:$metaLength:$metadataReady"
        if (!force && key == extrasKey) return
        extrasKey = key
        lyricsMetadataReady = metadataReady
        infoText.text = buildInfoText(path)
        currentLyrics = runCatching {
            findLyrics(path, format)
        }.getOrNull()
        val hasLyrics = currentLyrics?.isEmpty == false
        if (hasLyrics) cancelNoLyricsToast()
        renderLyrics()
        if (lyricsOn) {
            when (lyricsAvailability(
                hasLyrics, lyricsMetadataReady
            )) {
                LyricsAvailability.MISSING -> {
                    // De verdad no trae: carátula normal y
                    // aviso una sola vez por canción.
                    setLyricsOn(false)
                    warnNoLyricsOnce()
                }
                LyricsAvailability.FOUND -> {
                    activeLyricIndex = -2
                    syncLyrics(forceScroll = true)
                }
                // PENDING: aún leyendo etiquetas; se queda
                // encendida con «…», sin aviso falso.
                LyricsAvailability.PENDING -> Unit
            }
        }
    }

    /** Formato de audio actual según ExoPlayer, si ya cargó. */
    private fun audioFormat(): androidx.media3.common.Format? {
        val p = MusicEngine.player ?: return null
        for (group in p.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) return group.getTrackFormat(i)
            }
            if (group.length > 0) return group.getTrackFormat(0)
        }
        return null
    }

    /** Letra: .lrc hermano, SYLT incrustado o plana incrustada. */
    private fun findLyrics(
        path: String,
        format: androidx.media3.common.Format?
    ): ParsedLyrics? {
        val lrc = File(lrcPathFor(path))
        if (lrc.isFile && lrc.length() in 1..512_000) {
            val parsed = parseLrc(
                lrc.readText(Charsets.UTF_8)
            )
            if (!parsed.isEmpty) return parsed
        }
        val metadata = format?.metadata ?: return null
        var plain: String? = null
        for (i in 0 until metadata.length()) {
            when (val entry = metadata.get(i)) {
                is VorbisComment -> {
                    if (entry.key.equals("LYRICS", true) ||
                        entry.key.equals("UNSYNCEDLYRICS", true)
                    ) {
                        plain = entry.value
                    }
                }
                is CommentFrame -> {
                    // USLT viaja como marco de comentario en Media3.
                    if (entry.id == "USLT") plain = entry.text
                }
                is BinaryFrame -> {
                    if (entry.id == "SYLT") {
                        val synced = parseSylt(entry.data)
                        if (!synced.isEmpty) return synced
                    }
                }
            }
        }
        return plain?.let { parseEmbeddedLyrics(it) }
            ?.takeIf { !it.isEmpty }
    }

    /** Pinta las líneas de la letra sobre la carátula. */
    private fun renderLyrics() {
        lyricsBox.removeAllViews()
        lyricsLineViews = emptyList()
        activeLyricIndex = -2
        activeWordIndex = -2
        activeWordBucket = -1
        highlightedLineView = null
        val lyrics = currentLyrics
        if (lyrics == null || lyrics.isEmpty) {
            // Pendiente de etiquetas (o aún sin primera
            // línea): estado discreto, sin aviso.
            if (lyricsOn) {
                lyricsBox.addView(TextView(this).apply {
                    text = "…"
                    gravity = Gravity.CENTER
                    textSize = 28f
                    setTextColor(Color.argb(170, 255, 255, 255))
                    setPadding(dp(8), dp(24), dp(8), dp(24))
                })
            }
            return
        }
        val views = mutableListOf<TextView>()
        for (line in lyrics.lines) {
            val view = TextView(this).apply {
                text = line.text.ifEmpty { "…" }
                gravity = Gravity.CENTER
                textSize = 16f
                setTextColor(Color.argb(150, 255, 255, 255))
                setPadding(dp(8), dp(7), dp(8), dp(7))
                if (line.timeMs != null) {
                    isClickable = true
                    contentDescription =
                        L.t("Ir a {0}: {1}", formatTime(line.timeMs), line.text)
                    setOnClickListener {
                        MusicEngine.seekTo(line.timeMs)
                        syncLyrics(forceScroll = true)
                    }
                }
            }
            lyricsBox.addView(view)
            views.add(view)
        }
        lyricsLineViews = views
    }

    /**
     * Resalta la línea actual y la centra sobre la carátula.
     * Si la línea trae marcas por palabra/sílaba (v0.3.13),
     * la palabra que suena va en blanco sobre fondo turquesa
     * traslúcido, avanzando al ritmo dentro de la línea.
     */
    private fun syncLyrics(forceScroll: Boolean = false) {
        if (!lyricsOn) return
        val lyrics = currentLyrics ?: return
        if (!lyrics.synced) return
        val position = MusicEngine.player?.currentPosition ?: 0
        val index = currentLyricIndex(lyrics.lines, position)
        val wordIndex = lyrics.lines.getOrNull(index)
            ?.let { currentLyricWordIndex(it, position) } ?: -1
        val progress = lyrics.lines.getOrNull(index)?.let {
            lyricWordProgress(
                it, wordIndex, position,
                lyrics.lines.getOrNull(index + 1)?.timeMs
            )
        } ?: 0f
        val bucket = (progress * 20).toInt()
        if (index == activeLyricIndex &&
            wordIndex == activeWordIndex &&
            bucket == activeWordBucket && !forceScroll
        ) {
            return
        }
        val lineChanged = index != activeLyricIndex
        activeLyricIndex = index
        activeWordIndex = wordIndex
        activeWordBucket = bucket
        if (lineChanged || forceScroll) {
            lyricsLineViews.forEachIndexed { i, view ->
                when {
                    i == index -> {
                        view.setTextColor(pal.accent)
                        view.textSize = 20f
                        view.typeface = Typeface.DEFAULT_BOLD
                    }
                    i == index - 1 || i == index + 1 -> {
                        view.setTextColor(
                            Color.argb(190, 255, 255, 255)
                        )
                        view.textSize = 16f
                        view.typeface = Typeface.DEFAULT
                    }
                    else -> {
                        view.setTextColor(
                            Color.argb(120, 255, 255, 255)
                        )
                        view.textSize = 16f
                        view.typeface = Typeface.DEFAULT
                    }
                }
            }
        }
        applyWordHighlight(lyrics, index, wordIndex, progress)
        if (lineChanged) {
            lyricsLineViews.getOrNull(index)?.let { view ->
                view.alpha = 0.35f
                view.scaleX = 0.97f; view.scaleY = 0.97f
                view.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(220).start()
            }
        }
        if (!lineChanged && !forceScroll) return
        val target = lyricsLineViews.getOrNull(index.coerceAtLeast(0))
            ?: return
        lyricsScroll.post {
            val y = target.top - lyricsScroll.height / 3
            lyricsScroll.smoothScrollTo(0, y.coerceAtLeast(0))
        }
    }

    /** Pinta la palabra/sílaba actual; limpia la anterior. */
    private fun applyWordHighlight(
        lyrics: ParsedLyrics, lineIndex: Int, wordIndex: Int,
        progress: Float = 1f
    ) {
        val view = lyricsLineViews.getOrNull(lineIndex)
        val previous = highlightedLineView
        if (previous != null && previous !== view) {
            // La línea anterior vuelve a texto plano.
            val prevIndex = lyricsLineViews.indexOf(previous)
            lyrics.lines.getOrNull(prevIndex)?.let {
                previous.text = it.text.ifEmpty { "…" }
            }
            highlightedLineView = null
        }
        val line = lyrics.lines.getOrNull(lineIndex) ?: return
        if (view == null) return
        val word = line.words.getOrNull(wordIndex)
        if (word == null) {
            if (highlightedLineView === view) {
                view.text = line.text.ifEmpty { "…" }
                highlightedLineView = null
            }
            return
        }
        val spanned = SpannableString(line.text)
        val start = word.start.coerceIn(0, line.text.length)
        val end = word.end.coerceIn(start, line.text.length)
        // Beta 90: lo ya cantado queda blanco, la palabra
        // actual se rellena carácter a carácter según el
        // avance y el fondo sube de intensidad con él.
        if (start > 0) {
            spanned.setSpan(
                ForegroundColorSpan(Color.argb(235, 255, 255, 255)),
                0, start, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        if (end > start) {
            val filled = start + ((end - start) * progress)
                .toInt().coerceIn(0, end - start)
            val alpha = (70 + 90 * progress).toInt()
            spanned.setSpan(
                BackgroundColorSpan(
                    Color.argb(alpha, 45, 212, 191)
                ),
                start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            if (filled > start) {
                spanned.setSpan(
                    ForegroundColorSpan(Color.WHITE),
                    start, filled,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
        view.text = spanned
        highlightedLineView = view
    }

    /** Datos de la canción para la cara trasera; omite faltantes. */
    private fun buildInfoText(path: String): String {
        val meta = MusicEngine.player?.mediaMetadata
        val format = audioFormat()
        val file = File(path)
        val rows = mutableListOf<Pair<String, String>>()
        fun add(label: String, value: String?) {
            if (!value.isNullOrBlank()) rows.add(label to value.trim())
        }
        add(L.t("Título"), MusicEngine.currentTitle())
        add(L.t("Artista"), MusicEngine.currentArtist())
        add(L.t("Álbum"), MusicEngine.currentAlbum())
        add(
            L.t("Año"),
            (meta?.releaseYear ?: meta?.recordingYear ?: meta?.year)
                ?.toString()
        )
        add(L.t("Género"), meta?.genre?.toString())
        add(
            L.t("Pista"),
            meta?.trackNumber?.let { track ->
                meta.totalTrackCount?.let { L.t("{0} de {1}", track, it) }
                    ?: track.toString()
            }
        )
        val extension = file.extension.uppercase(Locale.US)
        val formatName = when (extension) {
            "FLAC" -> "FLAC"
            "MP3" -> "MP3"
            "M4A", "AAC" -> "AAC"
            "OGG", "OPUS" -> "Ogg/Opus"
            "WAV" -> "WAV"
            else -> extension.ifEmpty { null }
        }
        add(L.t("Formato"), formatName)
        val quality = listOfNotNull(
            format?.let { pcmBitsLabel(it.pcmEncoding) },
            format?.let { sampleRateLabel(it.sampleRate) },
            format?.bitrate?.takeIf { it > 0 }
                ?.let { "${it / 1000} kbps" },
            when (format?.channelCount) {
                1 -> L.t("Mono")
                2 -> L.t("Estéreo")
                else -> format?.channelCount?.takeIf { it > 2 }
                    ?.let { L.t("{0} canales", it) }
            }
        ).joinToString(" · ")
        add(L.t("Calidad"), quality)
        if (file.isFile) add(L.t("Tamaño"), humanSize(file.length()))
        val duration = MusicEngine.player?.duration ?: 0
        if (duration > 0) add(L.t("Duración"), formatTime(duration))
        if (rows.isEmpty()) return L.t("Sin datos en el archivo.")
        return rows.joinToString("\n\n") { (label, value) ->
            "$label\n$value"
        }
    }

    /**
     * Menú del botón «+» (v1.1.1): hoja flotante estilo
     * promo con SOLO dos opciones, añadir a favoritos y
     * añadir a lista de reproducción. Si la canción ya
     * es favorita, la primera opción dice «Quitar de
     * favoritas» (el estado se refleja también en el
     * tinte del «+» y en el aviso al tocarla).
     *
     * La canción se captura al abrir el menú: si cambia
     * mientras está abierto, se añade la que sonaba.
     */
    private fun showAddMenu() {
        val path = MusicEngine.currentPath() ?: return
        val title = MusicEngine.currentTitle()
        val artist = MusicEngine.currentArtist()
        val artwork = runCatching {
            MusicEngine.currentArtwork()
        }.getOrNull()
        val isFav = runCatching {
            MusicLibrary.isSongFavorite(this, path)
        }.getOrDefault(false)
        showPlumaMenu(
            title = title,
            subtitle = artist,
            thumbnail = artwork,
            fallbackIcon = PromoIcon.MUSIC,
            options = listOf(
                (if (isFav) L.t("Quitar de favoritas")
                else L.t("Añadir a favoritos")) to {
                    val fav = MusicLibrary.toggleSongFavorite(
                        this, path
                    )
                    toast(
                        if (fav) L.t("Añadida a favoritas")
                        else L.t("Quitada de favoritas")
                    )
                    refresh()
                },
                L.t("Añadir a lista de reproducción") to {
                    showAddToPlaylistMenu(path, title, artwork)
                }
            )
        )
    }

    /**
     * Segundo menú del «+» (v1.1.1): las listas que ya
     * existen para elegir una, y «Nueva lista…» para
     * crearla ahí mismo. Sin listas todavía se salta
     * directo al diálogo de crear, sin menú vacío.
     */
    private fun showAddToPlaylistMenu(
        path: String, title: String, artwork: Bitmap?
    ) {
        val names = runCatching {
            MusicLibrary.playlistNames(this)
        }.getOrDefault(emptyList())
        if (names.isEmpty()) {
            showCreatePlaylistDialog(path, title)
            return
        }
        val options = mutableListOf<Pair<String, () -> Unit>>()
        names.forEach { name ->
            options.add(name to {
                val added = MusicLibrary.addToPlaylist(
                    this, name, path
                )
                toast(
                    if (added) L.t("Añadida a «{0}»", name)
                    else L.t("Ya estaba en «{0}»", name)
                )
            })
        }
        options.add(L.t("Nueva lista…") to {
            showCreatePlaylistDialog(path, title)
        })
        showPlumaMenu(
            title = L.t("Añadir a lista de reproducción"),
            subtitle = title,
            thumbnail = artwork,
            fallbackIcon = PromoIcon.LIST,
            options = options
        )
    }

    /**
     * Crear lista sin salir del flujo (v1.1.1; hoja promo
     * desde v1.1.2, sin diálogo gris): nombre sugerido ya
     * seleccionado (escribir lo sustituye) y la canción
     * añadida al confirmar. Nombre vacío o repetido no
     * cierra la hoja: se marca el error y se corrige ahí.
     */
    private fun showCreatePlaylistDialog(
        path: String, songTitle: String
    ) {
        val existing = runCatching {
            MusicLibrary.playlistNames(this)
        }.getOrDefault(emptyList())
        showPlumaNameSheet(
            title = L.t("Nueva lista"),
            subtitle = L.t(
                "Se añadirá «{0}» a la lista nueva.", songTitle
            ),
            initial = suggestedPlaylistName(
                existing, L.t("Mi lista")
            ),
            hint = L.t("Nombre de la lista"),
            positiveLabel = L.t("Crear y añadir"),
            errorFor = { name ->
                when {
                    name.isEmpty() -> L.t(
                        "Escribe un nombre para la lista"
                    )
                    existing.any {
                        it.equals(name, ignoreCase = true)
                    } -> L.t("Ya hay una lista con ese nombre")
                    else -> null
                }
            }
        ) { name ->
            // addToPlaylist crea la lista si no existe:
            // crear y añadir es una sola llamada.
            val added = MusicLibrary.addToPlaylist(this, name, path)
            toast(
                if (added) L.t("Añadida a «{0}»", name)
                else L.t("Ya estaba en «{0}»", name)
            )
        }
    }

    /**
     * Cola de reproducción (v0.3.12): panel inferior redondeado
     * estilo promo con las canciones en su orden, la que suena
     * resaltada en turquesa y tocar una salta a ella. Artista y
     * duración se leen en segundo plano sin congelar la pantalla.
     */
    private fun showQueue(initialScrollY: Int? = null) {
        val paths = MusicEngine.queuePaths
        if (paths.isEmpty()) {
            toast(L.t("La cola está vacía"))
            return
        }
        val current = MusicEngine.currentIndex
        val dialog = Dialog(this)
        val panel = PlumaSheetLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = promoTopPanel(this@MusicActivity, pal, 26)
            setPadding(dp(20), dp(16), dp(20), dp(12))
            onDismissRequest = { dialog.dismiss() }
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(TextView(this).apply {
            text = L.t("Cola de reproducción")
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.text)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        headerRow.addView(TextView(this).apply {
            text = L.t("Cerrar")
            contentDescription = L.t("Cerrar la cola")
            isClickable = true
            textSize = 15f
            setTextColor(pal.accent)
            setPadding(dp(12), dp(12), dp(4), dp(12))
            setOnClickListener { dialog.dismiss() }
        })
        panel.addView(headerRow)
        if (MusicEngine.player?.shuffleModeEnabled == true) {
            panel.addView(TextView(this).apply {
                text = L.t("Aleatorio activado: el orden de ") +
                    L.t("reproducción varía; la lista va en el orden ") +
                    L.t("de la cola.")
                textSize = 13f
                setTextColor(pal.accent)
                setPadding(0, dp(2), 0, dp(6))
            })
        }
        val rowsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        // Para conservar el scroll al quitar una fila y
        // repintar la hoja (v1.1.4).
        var scrollRef: ScrollView? = null
        val detailViews = mutableListOf<TextView>()
        paths.forEachIndexed { index, path ->
            val isCurrent = index == current
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                contentDescription =
                    L.t("Reproducir {0}", MusicEngine.queueNames.getOrNull(index) ?: File(path).name)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                if (isCurrent) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(14).toFloat()
                        setColor(Color.argb(46, 45, 212, 191))
                    }
                }
                setOnClickListener {
                    MusicEngine.jumpTo(index)
                    dialog.dismiss()
                    refresh()
                }
            }
            row.addView(TextView(this).apply {
                text = if (isCurrent) L.t("Ahora") else "${index + 1}"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (isCurrent) pal.accent else pal.muted)
                gravity = Gravity.CENTER
                // v1.1.1: la columna medía 36 dp y «Ahora»
                // no cabía, así que se encimaba con el
                // título. 56 dp le dan sitio, el margen
                // separa del título y el recorte con «…»
                // evita el encime con letra grande.
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    dp(56), dp(36)
                ).apply { marginEnd = dp(4) }
            })
            // Portada en miniatura (v1.1.2): la carátula
            // si la canción trae; si no, nota de Pluma.
            val thumbBox = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    dp(46), dp(46)
                ).apply { marginEnd = dp(12) }
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.argb(if (pal.dark) 46 else 30,
                        Color.red(pal.accent),
                        Color.green(pal.accent),
                        Color.blue(pal.accent)))
                }
                promoRoundedClip(10)
            }
            thumbBox.addView(
                PromoIconView(this, PromoIcon.MUSIC, pal.accent)
                    .apply {
                        layoutParams = FrameLayout.LayoutParams(
                            dp(24), dp(24)
                        ).apply { gravity = Gravity.CENTER }
                    }
            )
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                visibility = View.GONE
                contentDescription = null
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            thumbBox.addView(thumb)
            SongArtwork.load(this, path, null, thumb)
            row.addView(thumbBox)
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            val name = MusicEngine.queueNames.getOrNull(index)
                ?: File(path).name
            texts.addView(TextView(this).apply {
                text = name.substringBeforeLast('.', name)
                textSize = 15f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                if (isCurrent) typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (isCurrent) pal.accent else pal.text)
            })
            val detail = TextView(this).apply {
                textSize = 12.5f
                maxLines = 1
                setTextColor(pal.muted)
                text = if (isCurrent) {
                    MusicEngine.currentArtist()
                } else ""
            }
            texts.addView(detail)
            detailViews.add(detail)
            row.addView(texts)
            // Quitar de la cola (v1.1.4, Kevin eligió cola
            // fácil de arrastrar/quitar): botón ✕ claro en
            // cada fila, con descripción accesible. Quitar
            // otra no toca la que suena; quitar la que
            // suena salta a la siguiente conservando
            // play/pausa (QueueEditRules).
            val removeButton = TextView(this).apply {
                text = "✕"
                textSize = 17f
                setTextColor(pal.muted)
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = L.t(
                    "Quitar {0} de la cola",
                    name.substringBeforeLast('.', name)
                )
                layoutParams = LinearLayout.LayoutParams(
                    dp(44), dp(52)
                )
                setOnClickListener {
                    val at = rowsBox.indexOfChild(row)
                    if (at < 0) return@setOnClickListener
                    val keepScroll = scrollRef?.scrollY
                    if (MusicEngine.removeQueueItem(
                            this@MusicActivity, at
                        )
                    ) {
                        dialog.dismiss()
                        refresh()
                        if (MusicEngine.queuePaths.isNotEmpty()) {
                            showQueue(keepScroll)
                        }
                    }
                }
            }
            row.addView(removeButton)
            // Asa para reordenar arrastrando (v1.1.0).
            val handle = TextView(this).apply {
                text = "≡"
                textSize = 22f
                setTextColor(pal.muted)
                gravity = Gravity.CENTER
                contentDescription =
                    L.t("Arrastrar para reordenar")
                layoutParams = LinearLayout.LayoutParams(
                    dp(44), dp(52)
                )
            }
            var dragStartY = 0f
            var dragIndex = index
            handle.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragStartY = event.rawY
                        dragIndex = rowsBox.indexOfChild(row)
                        row.elevation = dp(8).toFloat()
                        // Beta3: el ScrollView no roba el
                        // arrastre a mitad de camino.
                        row.parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val rowHeight = row.height
                            .coerceAtLeast(dp(48))
                        val steps = ((event.rawY - dragStartY) /
                            rowHeight).toInt()
                        val target = (dragIndex + steps)
                            .coerceIn(0, rowsBox.childCount - 1)
                        if (target != dragIndex &&
                            target in 0 until rowsBox.childCount
                        ) {
                            val from = rowsBox.indexOfChild(row)
                            rowsBox.removeView(row)
                            rowsBox.addView(row, target)
                            MusicEngine.moveQueueItem(from, target)
                            dragIndex = target
                            dragStartY = event.rawY
                        }
                        true
                    }
                    MotionEvent.ACTION_UP,
                    MotionEvent.ACTION_CANCEL -> {
                        row.elevation = 0f
                        row.parent?.requestDisallowInterceptTouchEvent(false)
                        refresh()
                        true
                    }
                    else -> false
                }
            }
            row.addView(handle)
            rowsBox.addView(row)
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(rowsBox)
        }
        scrollRef = scroll
        val maxHeight = (resources.displayMetrics.heightPixels * 0.62).toInt()
        panel.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { height = maxHeight }
        )
        dialog.setContentView(panel)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setGravity(Gravity.BOTTOM)
        }
        dialog.show()
        // Dejar la que suena a la vista al abrir; al
        // repintar tras quitar una fila (v1.1.4), se
        // conserva donde estaba Kevin.
        scroll.post {
            if (initialScrollY != null) {
                scroll.scrollTo(0, initialScrollY)
            } else {
                val target =
                    rowsBox.getChildAt(current.coerceAtLeast(0))
                if (target != null) {
                    scroll.scrollTo(
                        0,
                        (target.top - scroll.height / 3)
                            .coerceAtLeast(0)
                    )
                }
            }
        }
        // Artista y duración en segundo plano, fila a fila.
        Thread {
            paths.forEachIndexed { index, path ->
                if (!dialog.isShowing) return@Thread
                val detail = runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(path)
                        val artist = retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_ARTIST
                        )?.trim().orEmpty()
                        val durationMs = retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_DURATION
                        )?.toLongOrNull() ?: 0
                        listOf(
                            artist,
                            if (durationMs > 0) formatTime(durationMs)
                            else ""
                        ).filter { it.isNotEmpty() }
                            .joinToString(" · ")
                    } finally {
                        runCatching { retriever.release() }
                    }
                }.getOrNull().orEmpty()
                if (detail.isNotEmpty()) {
                    runOnUiThread {
                        if (dialog.isShowing) {
                            detailViews.getOrNull(index)?.text = detail
                        }
                    }
                }
            }
        }.start()
    }

    private fun refresh() {
        if (!::titleView.isInitialized) return
        titleView.text = MusicEngine.currentTitle()
        // Pantalla de respaldo (v0.3.9): solo título y botones.
        if (!::artistView.isInitialized) return
        val p = MusicEngine.player
        artistView.text = MusicEngine.currentArtist()
            .ifEmpty { L.t("Artista desconocido") }
        albumView.text = MusicEngine.currentAlbum()
        albumView.visibility =
            if (albumView.text.isEmpty()) View.GONE else View.VISIBLE
        queueView.text = if (MusicEngine.queuePaths.isEmpty()) ""
            else L.t("Canción {0} de {1}", MusicEngine.currentIndex + 1, MusicEngine.queuePaths.size)
        playIcon?.icon =
            if (MusicEngine.playIntent) PromoIcon.PAUSE else PromoIcon.PLAY
        playFallbackText?.text =
            if (MusicEngine.playIntent) L.t("Pausar") else L.t("Reproducir")
        playButton.contentDescription =
            if (MusicEngine.playIntent) L.t("Pausar") else L.t("Reproducir")
        val shuffleOn = p?.shuffleModeEnabled == true
        shuffleIcon?.iconColor = if (shuffleOn) pal.onAccent else pal.muted
        shuffleButton.background =
            if (shuffleOn) promoPill(this, pal, true) else null
        shuffleButton.contentDescription =
            if (shuffleOn) L.t("Aleatorio activado") else L.t("Aleatorio apagado")
        val repeatOn = p != null && p.repeatMode != Player.REPEAT_MODE_OFF
        repeatIcon?.icon =
            if (p?.repeatMode == Player.REPEAT_MODE_ONE)
                PromoIcon.REPEAT_ONE else PromoIcon.REPEAT
        repeatIcon?.iconColor = if (repeatOn) pal.onAccent else pal.muted
        repeatButton.background =
            if (repeatOn) promoPill(this, pal, true) else null
        repeatButton.contentDescription = when (p?.repeatMode) {
            Player.REPEAT_MODE_ALL -> L.t("Repetir toda la cola")
            Player.REPEAT_MODE_ONE -> L.t("Repetir esta canción")
            else -> L.t("Repetir apagado")
        }
        // Portada: solo se decodifica al cambiar de canción o
        // cuando los metadatos (con la portada) terminan de leerse.
        val path = MusicEngine.currentPath()
        // Beta9: incluye la versión de carátula del motor
        // para repintar cuando el respaldo en segundo
        // plano trae la portada que Media3 no entregó.
        val artKey = path + ":" +
            (MusicEngine.player?.mediaMetadata?.artworkData?.size ?: 0) +
            ":" + MusicEngine.artworkVersion
        if (artKey != lastArtworkPath) {
            lastArtworkPath = artKey
            val art = MusicEngine.currentArtwork()
            if (art != null) {
                artworkView.setImageBitmap(art)
                artworkView.visibility = View.VISIBLE
                artworkFallback.visibility = View.GONE
            } else {
                artworkView.visibility = View.GONE
                artworkFallback.visibility = View.VISIBLE
            }
        }
        updateEqButton()
        // «+» según favorita (v1.1.1): teñido en turquesa
        // si la canción ya está en favoritas, y la
        // descripción dice el estado para accesibilidad;
        // el menú ofrece «Quitar de favoritas» en ese caso.
        val favPath = MusicEngine.currentPath()
        val isFav = favPath != null && runCatching {
            MusicLibrary.isSongFavorite(this, favPath)
        }.getOrDefault(false)
        addIcon?.iconColor = if (isFav) pal.accent else pal.muted
        addButton?.contentDescription = if (isFav) {
            L.t("En favoritas. Quitar de favoritas o añadir a una lista de reproducción")
        } else {
            L.t("Añadir a favoritos o a una lista de reproducción")
        }
        applyCoverTheme(path)
        updateOutputKind()
        // Datos y letra al día con la canción (v0.3.12).
        runCatching { loadSongExtras() }
        updateProgress()
        maybeShowError()
    }

    /**
     * Tema según la carátula (v1.1.0; v1.1.4 multicolor:
     * Kevin pidió todos los colores dominantes, no uno).
     * Degradado con hasta cinco paradas ponderadas de la
     * portada —neutros incluidos, tono sin correr— y el
     * play y la cola toman el acento. Sin portada, promo.
     * Brillo acotado en PlayerPolish para que el texto
     * siga legible en claro y oscuro.
     */
    private fun applyCoverTheme(path: String?) {
        val root = rootLayout ?: return
        val art = MusicEngine.currentArtwork()
        val key = (path ?: "") + ":" + (art?.width ?: 0)
        if (key == themedArtKey) return
        themedArtKey = key
        if (art == null) {
            root.background = promoBackground(this, pal)
            window.statusBarColor = pal.bgTop
            window.navigationBarColor = pal.bgBottom
            if (::queueView.isInitialized) {
                queueView.setTextColor(pal.accent)
            }
            if (::playButton.isInitialized) {
                playButton.background = promoPlayCircle(pal)
                playIcon?.iconColor = pal.onAccent
                playFallbackText?.setTextColor(pal.onAccent)
            }
            return
        }
        val theme = runCatching {
            val small = android.graphics.Bitmap.createScaledBitmap(
                art, 48, 48, true
            )
            val pixels = IntArray(48 * 48)
            small.getPixels(pixels, 0, 48, 0, 0, 48, 48)
            if (small !== art) small.recycle()
            coverTheme(pixels, pal.dark)
        }.getOrNull() ?: return
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            theme.stops.toIntArray()
        )
        window.statusBarColor = theme.top
        window.navigationBarColor = theme.bottom
        if (::queueView.isInitialized) {
            queueView.setTextColor(theme.accent)
        }
        if (::playButton.isInitialized) {
            // Beta8 (captura gris de Kevin): acento neutro
            // se funde con el fondo; ahí el play conserva
            // el degradado promo turquesa→azul. Con acento
            // vivo, degradado de carátula con anillo claro
            // e icono blanco u oscuro según luminancia.
            if (coverAccentIsNeutral(theme.accent)) {
                playButton.background = promoPlayCircle(pal)
                    .apply {
                        setStroke(dp(2), pal.onAccent)
                    }
                playIcon?.iconColor = pal.onAccent
                playFallbackText?.setTextColor(pal.onAccent)
            } else {
                playButton.background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(theme.accent, theme.mid)
                ).apply {
                    shape = GradientDrawable.OVAL
                    setStroke(dp(2), pal.onAccent)
                }
                val iconColor = iconColorOn(theme.accent)
                playIcon?.iconColor = iconColor
                playFallbackText?.setTextColor(iconColor)
            }
        }
        if (::artFrame.isInitialized) {
            artFrame.background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(theme.accent, theme.bottom)
            ).apply { cornerRadius = dp(24).toFloat() }
        }
    }

    /** Botón del ecualizador según esté encendido (v0.3.26).
     *  Beta8 (captura gris de Kevin): fondo sólido siempre
     *  —degradado promo encendido, panel opaco con borde
     *  turquesa apagado— para que no se funda con el tema
     *  gris de la carátula. */
    private fun updateEqButton() {
        val button = eqButton ?: return
        val on = PlumaEq.processor.settings.enabled
        button.background = if (on) {
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(pal.accent, pal.accent2)
            ).apply {
                cornerRadius = dp(999).toFloat()
                setStroke(dp(2), pal.onAccent)
            }
        } else {
            GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(pal.panel)
                setStroke(dp(2), pal.accent)
            }
        }
        eqIcon?.iconColor = if (on) pal.onAccent else pal.accent
        eqLabel?.setTextColor(if (on) pal.onAccent else pal.text)
        button.contentDescription =
            if (on) L.t("Ecualizador, encendido") else L.t("Ecualizador, apagado")
    }

    private fun updateProgress() {
        if (!::seekBar.isInitialized || seeking) return
        val duration = MusicEngine.currentDurationMs()
        val position = MusicEngine.currentPositionMs()
        seekBar.progress =
            if (duration > 0) (position * 1000 / duration).toInt() else 0
        timeView.text = formatTime(position)
        remainingView.text =
            if (duration > 0) "-${formatTime(maxOf(0, duration - position))}"
            else formatTime(0)
        val wantedIcon =
            if (MusicEngine.playIntent) PromoIcon.PAUSE else PromoIcon.PLAY
        if (playIcon != null && playIcon?.icon != wantedIcon) {
            playIcon?.icon = wantedIcon
            playButton.contentDescription =
                if (MusicEngine.playIntent) L.t("Pausar") else L.t("Reproducir")
        }
        // Lírica sincronizada con la posición (v0.3.12).
        runCatching { syncLyrics() }
        val wantedSymbol = if (MusicEngine.playIntent) L.t("Pausar") else L.t("Reproducir")
        if (playFallbackText != null &&
            playFallbackText?.text?.toString() != wantedSymbol
        ) {
            playFallbackText?.text = wantedSymbol
            playButton.contentDescription =
                if (MusicEngine.playIntent) L.t("Pausar") else L.t("Reproducir")
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSeconds = ms / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format(Locale.US, "%d:%02d", minutes, seconds)
    }

    /** Error de códec en español, con salida a otra app. Nunca silencio mudo. */
    private fun maybeShowError() {
        val error = MusicEngine.lastError ?: return
        val path = MusicEngine.errorPath
        if (errorShownFor == path) return
        errorShownFor = path
        AlertDialog.Builder(this)
            .setTitle(L.t("No se pudo reproducir"))
            .setMessage(L.t(error))
            .setPositiveButton(L.t("Siguiente canción")) { _, _ ->
                MusicEngine.lastError = null
                MusicEngine.next()
                MusicEngine.resume()
            }
            .setNeutralButton(L.t("Abrir con otra app")) { _, _ ->
                MusicEngine.lastError = null
                if (path != null) {
                    openFile(
                        this,
                        Item(path, File(path).name, false, File(path).length(), 0)
                    )
                }
            }
            .setNegativeButton(L.t("Cerrar")) { _, _ -> MusicEngine.lastError = null }
            .show()
    }

    private fun toast(message: String) =
        Toast.makeText(this, L.t(message), Toast.LENGTH_SHORT).show()
}
