package com.plumafiles.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.ShuffleOrder
import java.io.File

/**
 * Coordinador de reproducción (v0.3.33): la pieza sin
 * pantalla que maneja cola, orden aleatorio, crossfade,
 * foco de audio y reintentos. Extraído de Music.kt tal
 * cual; la pantalla (MusicActivity) y el servicio
 * (MusicService) solo pintan y ejecutan lo que este
 * coordinador decide. Las decisiones puras viven en
 * PlaybackModel.kt y se prueban en JVM.
 */
/**
 * Reproductor de música interno (v0.2.3). Reutiliza el mismo
 * ExoPlayer (Media3) del reproductor de video: FLAC, MP3, AAC/M4A,
 * OGG/Opus y WAV del almacenamiento, sin salir de Pluma Files y sin
 * internet. La cola es la lista donde estaba Kevin (categoría
 * Audio completa o carpeta), en el orden visible.
 *
 * Piezas:
 * - [MusicEngine]: el reproductor y la cola, vivos en el proceso.
 * - [MusicService]: servicio en primer plano (mediaPlayback) con
 *   MediaSession y notificación, para que siga sonando con la
 *   pantalla apagada o usando otra app.
 * - [MusicActivity]: la pantalla del reproductor.
 */
object MusicEngine {

    var player: ExoPlayer? = null
        private set
    var queuePaths: List<String> = emptyList()
        private set
    var queueNames: List<String> = emptyList()
        private set

    // Crossfade (v0.3.28): dos reproductores que se turnan.
    // El de reserva entra subiendo mientras el actual baja;
    // al terminar el empalme se intercambian los papeles y
    // la pantalla, el servicio y la MediaSession siguen
    // leyendo `player`, que ya es el nuevo. Cada uno lleva
    // su procesador de ecualizador con los mismos ajustes.
    private var standbyPlayer: ExoPlayer? = null
    var crossfadeSeconds: Int = CrossfadeRules.DEFAULT_SECONDS
        private set
    private var fading = false
    // Red de seguridad (v0.3.29): si el segundo reproductor
    // o el empalme fallan, el crossfade se apaga en esta
    // sesión y la música sigue con un solo reproductor.
    private var crossfadeBroken = false
    private var retriedSingle = false
    private var queueShuffleSeed = 0L
    private var fadeDurationMs = 0L
    // v0.3.31: qué procesador EQ lleva el que suena y qué
    // siguiente ya está preparada en el de reserva.
    private var currentUsesCrossfadeProcessor = false
    private var preparedNextIndex = -1
    private var duckFactor = 1f
    // v1.1.0: fundido al pausar/reanudar, aleatorio
    // inteligente, cola guardada e historial/estadísticas.
    private var pauseFadeStep = 0
    private var pauseFadeRunnable: Runnable? = null
    var smartShuffle = false
        private set
    private var lastRecordedPath: String? = null
    private var lastQueueSaveMs = 0L
    private var listenedTickMs = 0L
    private var resumeOnFocusGain = false
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    // v0.3.30: el foco manual SOLO cubre al reproductor que
    // nació sin foco propio (el de reserva tras un empalme).
    // Pedirlo también para el principal hacía que Android
    // le quitara el foco al propio ExoPlayer y lo pausara.
    private var focuslessPlayer: ExoPlayer? = null
    private var manualFocusHeld = false
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            // El tick jamás puede tumbar la reproducción:
            // cualquier duda apaga el crossfade en la sesión.
            try {
                tickCrossfade()
            } catch (e: Throwable) {
                recordMusicDiagnostic(L.t("crossfade: tick"), e)
                crossfadeBroken = true
                if (fading) cancelFade()
            }
            if (active || fading) handler.postDelayed(this, 200)
        }
    }

    /** Último error de decodificación, para avisar en español. */
    var lastError: String? = null
    var errorPath: String? = null

    private val listeners = mutableSetOf<() -> Unit>()

    private var appContext: Context? = null
    private var artworkCachePath: String? = null
    private var artworkCache: Bitmap? = null

    /** Lo pone el servicio para refrescar notificación y sesión. */
    var onServiceUpdate: (() -> Unit)? = null

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun notifyListeners() {
        listeners.toList().forEach { runCatching { it() } }
        runCatching { onServiceUpdate?.invoke() }
        appContext?.let { ctx ->
            runCatching { MusicWidget.update(ctx) }
        }
    }

    /** Guarda la cola actual (v1.1.0) para continuar donde
     *  iba al reabrir la app. Con freno: el tick la pide
     *  seguido y guardar en prefs cada 200 ms sobra. */
    fun saveQueueNow(force: Boolean = false) {
        val ctx = appContext ?: return
        if (queuePaths.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastQueueSaveMs < 5000) return
        lastQueueSaveMs = now
        runCatching {
            MusicLibrary.saveQueue(
                ctx, queuePaths, queueNames,
                currentIndex.coerceAtLeast(0),
                (player?.currentPosition ?: 0L).coerceAtLeast(0L)
            )
        }
    }

    /** Anota la canción que empezó a sonar (historial,
     *  conteo y artista para estadísticas, v1.1.0). El
     *  artista se lee del archivo en segundo plano porque
     *  los metadatos de ExoPlayer pueden llegar después. */
    private fun recordCurrentPlay() {
        val ctx = appContext ?: return
        val path = currentPath() ?: return
        if (path == lastRecordedPath) return
        lastRecordedPath = path
        Thread {
            val artist = runCatching {
                val r = android.media.MediaMetadataRetriever()
                try {
                    r.setDataSource(path)
                    r.extractMetadata(
                        android.media.MediaMetadataRetriever
                            .METADATA_KEY_ARTIST
                    )?.trim().orEmpty()
                } finally {
                    runCatching { r.release() }
                }
            }.getOrDefault("")
            runCatching { MusicLibrary.recordPlay(ctx, path, artist) }
        }.start()
    }

    /** ¿Hay música cargada (sonando o en pausa)? Para el mini-reproductor. */
    val active: Boolean
        get() {
            val p = player ?: return false
            return queuePaths.isNotEmpty() &&
                p.playbackState != Player.STATE_IDLE &&
                p.playbackState != Player.STATE_ENDED
        }

    val isPlaying: Boolean get() = player?.isPlaying == true

    private fun buildPlayer(
        context: Context,
        processor: PlumaEqProcessor,
        handleAudioFocus: Boolean = true
    ): ExoPlayer {
        // Ecualizador propio en Rust (v0.3.26, corregido en
        // v0.3.27): el procesador va en la cadena de audio de
        // ExoPlayer y recibe el PCM ya decodificado.
        // OJO, causa raíz del fallo que reportó Kevin en su
        // Motorola (balance al centro, preamp apenas se nota):
        // con la salida float encendida, DefaultAudioSink de
        // Media3 EXCLUYE los procesadores del usuario de la
        // cadena cuando el PCM es de alta resolución (FLAC
        // de 24 bits): solo mete su conversor a float y el
        // ecualizador jamás recibía el audio. Por eso la
        // salida float va APAGADA a propósito: la cadena
        // queda conversor a 16 bits → ecualizador Rust, y
        // el EQ procesa siempre, también con FLAC 24 bits.
        val renderersFactory = object : DefaultRenderersFactory(
            context.applicationContext
        ) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(
                    enableAudioTrackPlaybackParams
                )
                .setAudioProcessors(arrayOf(processor))
                .build()
        }
        val p = ExoPlayer.Builder(context.applicationContext)
            .setRenderersFactory(renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                // v0.3.29: el reproductor principal vuelve a
                // la ruta probada de v0.3.27 y pide su foco
                // como siempre. Solo el de reserva (crossfade)
                // va sin foco propio, para no quitárselo al
                // principal durante el empalme.
                handleAudioFocus
            )
            // Pausa al desconectar audífonos (no sonar por altavoz).
            .setHandleAudioBecomingNoisy(true)
            .build()
        p.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (player === MusicEngine.player) notifyListeners()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (player !== MusicEngine.player) {
                    // La que entraba en el empalme falló: se
                    // cancela el crossfade y sigue la actual,
                    // que trae la cola completa y avanzará
                    // sola. El fallo queda en el diagnóstico.
                    recordMusicDiagnostic(
                        L.t("crossfade: reproductor de reserva"), error
                    )
                    crossfadeBroken = true
                    if (fading) cancelFade()
                    runCatching { standbyPlayer?.release() }
                    standbyPlayer = null
                    preparedNextIndex = -1
                    return
                }
                val idx = p.currentMediaItemIndex
                recordMusicDiagnostic(
                    L.t("reproducción de música"), error
                )
                // Red de seguridad (v0.3.29): si falló la
                // ruta con crossfade, reintento automático
                // con un solo reproductor antes de avisar.
                if (PlaybackCoordinatorRules.errorAction(
                        failedIsStandby = false,
                        alreadyRetried = retriedSingle,
                        standbyExists = standbyPlayer != null,
                        fading = fading
                    ) == PlaybackCoordinatorRules.ErrorAction
                        .RETRY_SINGLE && retryWithSinglePlayer(idx)
                ) {
                    return
                }
                errorPath = queuePaths.getOrNull(idx)
                lastError = L.t("No se pudo reproducir ") +
                    L.t("«{0}»: ", queueNames.getOrNull(idx) ?: L.t("esta canción")) +
                    PlaybackRecoveryRules.causeForCode(
                        error.errorCode
                    ) + L.t(". Quedó anotado en el diagnóstico ") +
                    L.t("de Ajustes y respaldo.")
                notifyListeners()
            }

            override fun onMediaItemTransition(
                mediaItem: MediaItem?, reason: Int
            ) {
                if (player !== MusicEngine.player) return
                recordCurrentPlay()
                saveQueueNow(force = true)
                notifyListeners()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (player !== MusicEngine.player) return
                if (state == Player.STATE_ENDED) {
                    if (fading) {
                        // La actual terminó antes de que el
                        // empalme acabara: se completa ya.
                        finishFade()
                    } else {
                        // Cola terminada: el servicio se apaga solo.
                        runCatching { onServiceUpdate?.invoke() }
                    }
                }
                notifyListeners()
            }
        })
        return p
    }

    private fun ensurePlayer(context: Context): ExoPlayer {
        appContext = context.applicationContext
        player?.let { return it }
        runCatching { PlumaEq.loadAndApply(context.applicationContext) }
        crossfadeSeconds = CrossfadeStore.load(
            context.applicationContext
                .getSharedPreferences("pluma", Context.MODE_PRIVATE)
        )
        // v0.3.29: al abrir solo se crea el reproductor
        // principal, como en v0.3.27. El de reserva nace
        // recién cuando toca empalmar y ya suena la actual:
        // si su creación falla, jamás bloquea la apertura.
        val p = buildPlayer(context, PlumaEq.processor)
        player = p
        return p
    }

    /** Anota un fallo de música en el diagnóstico
     *  compartible, con código si es de Media3 y sin rutas. */
    private fun recordMusicDiagnostic(
        section: String, error: Throwable
    ) {
        val ctx = appContext ?: return
        val detail = if (error is PlaybackException) {
            RuntimeException(
                L.t("código {0}: ", error.errorCode) +
                    PlaybackRecoveryRules.causeForCode(
                        error.errorCode
                    ),
                error
            )
        } else error
        runCatching { recordPlumaDiagnostic(ctx, section, detail) }
    }

    /** Crea el reproductor de reserva solo para empalmar.
     *  Si falla, apaga el crossfade en la sesión y devuelve
     *  null: la canción actual ni se entera. */
    private fun ensureStandbyPlayer(): ExoPlayer? {
        standbyPlayer?.let { return it }
        if (crossfadeBroken || crossfadeSeconds <= 0) return null
        val ctx = appContext ?: return null
        return try {
            buildPlayer(
                ctx,
                if (CrossfadeRules.standbyUsesCrossfadeProcessor(
                        currentUsesCrossfadeProcessor
                    )
                ) PlumaEq.crossfadeProcessor else PlumaEq.processor,
                handleAudioFocus = false
            ).also {
                it.volume = 0f
                standbyPlayer = it
                focuslessPlayer = it
            }
        } catch (e: Throwable) {
            recordMusicDiagnostic(
                L.t("crossfade: crear reproductor de reserva"), e
            )
            crossfadeBroken = true
            null
        }
    }

    /** Fija el orden aleatorio solo si cabe en los items
     *  YA cargados (v0.3.30, causa raíz del diagnóstico de
     *  Kevin). Nunca lanza: si no cabe o falla, devuelve
     *  false y la reproducción sigue con el orden propio
     *  de ExoPlayer. */
    private fun applyShuffleOrder(
        target: ExoPlayer, queueSize: Int
    ): Boolean {
        if (!PlaybackRecoveryRules.shuffleOrderFits(
                queueSize, target.mediaItemCount
            )
        ) return false
        return try {
            target.setShuffleOrder(
                ShuffleOrder.DefaultShuffleOrder(
                    queueSize, queueShuffleSeed
                )
            )
            true
        } catch (e: Throwable) {
            recordMusicDiagnostic(
                L.t("crossfade: orden aleatorio"), e
            )
            false
        }
    }

    /** Reintento con un solo reproductor (v0.3.29): suelta
     *  el de reserva, apaga el crossfade en la sesión y
     *  vuelve a cargar la cola en el principal. True si el
     *  reintento arrancó; el error solo se avisa si este
     *  también falla. */
    private fun retryWithSinglePlayer(index: Int): Boolean {
        val ctx = appContext ?: return false
        if (queuePaths.isEmpty()) return false
        retriedSingle = true
        crossfadeBroken = true
        fading = false
        runCatching { standbyPlayer?.release() }
        standbyPlayer = null
        preparedNextIndex = -1
        return try {
            val p = player ?: buildPlayer(ctx, PlumaEq.processor)
                .also {
                    player = it
                    currentUsesCrossfadeProcessor = false
                    focuslessPlayer = null
                }
            val items = queuePaths.map {
                MediaItem.fromUri(Uri.fromFile(File(it)))
            }
            // v0.3.30 CAUSA RAÍZ: setShuffleOrder exige que
            // su longitud iguale los items YA cargados
            // (Assertions.checkArgument en ExoPlayerImpl).
            // Llamarlo antes de setMediaItems lanzaba
            // IllegalArgumentException síncrona y ninguna
            // canción abría. Primero items, después orden.
            p.setMediaItems(items)
            applyShuffleOrder(p, queuePaths.size)
            p.seekTo(
                index.coerceIn(0, queuePaths.lastIndex), 0
            )
            p.volume = duckFactor
            p.prepare()
            p.playWhenReady = true
            startService(ctx)
            startScheduler()
            notifyListeners()
            true
        } catch (e: Throwable) {
            recordMusicDiagnostic(
                L.t("reintento con un solo reproductor"), e
            )
            false
        }
    }

    // ---------- Foco de audio (uno para los dos) ----------

    private fun requestAudioFocus(): Boolean {
        // v0.3.29: el foco manual ya no manda sobre la
        // apertura. El principal pide su foco vía ExoPlayer
        // como en v0.3.27; esto solo queda como red para
        // duck/pausa del empalme y jamás bloquea ni truena:
        // si algo falla, la música suena igual.
        return try {
            requestAudioFocusInner()
        } catch (e: Throwable) {
            recordMusicDiagnostic(L.t("foco de audio"), e)
            true
        }
    }

    private fun requestAudioFocusInner(): Boolean {
        val ctx = appContext ?: return true
        val am = audioManager ?: ctx.getSystemService(
            AudioManager::class.java
        )?.also { audioManager = it } ?: return true
        if (focusRequest == null) {
            focusRequest = AudioFocusRequest.Builder(
                AudioManager.AUDIOFOCUS_GAIN
            )
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(
                            android.media.AudioAttributes.USAGE_MEDIA
                        )
                        .setContentType(
                            android.media.AudioAttributes
                                .CONTENT_TYPE_MUSIC
                        )
                        .build()
                )
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { change ->
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS -> {
                            resumeOnFocusGain = false
                            // v0.3.35: sin foco no hay duck
                            // que restaurar después; volumen
                            // completo desde ya.
                            duckFactor = VolumeRules.duckFactorAfter(
                                VolumeRules.Event.FOCUS_LOST
                            )
                            pauseBoth()
                            abandonAudioFocus()
                            applyVolumes()
                        }
                        AudioManager
                            .AUDIOFOCUS_LOSS_TRANSIENT -> {
                            resumeOnFocusGain = isPlaying
                            pauseBoth()
                        }
                        AudioManager
                            .AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                            duckFactor = VolumeRules.duckFactorAfter(
                                VolumeRules.Event.DUCK_REQUESTED
                            )
                            applyVolumes()
                        }
                        AudioManager.AUDIOFOCUS_GAIN -> {
                            duckFactor = VolumeRules.duckFactorAfter(
                                VolumeRules.Event.FOCUS_GAINED
                            )
                            applyVolumes()
                            if (resumeOnFocusGain) {
                                resumeOnFocusGain = false
                                resume()
                            }
                        }
                    }
                    notifyListeners()
                }
                .build()
        }
        val result = runCatching {
            am.requestAudioFocus(focusRequest!!)
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val granted =
            result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
                result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        if (granted) manualFocusHeld = true
        return granted
    }

    private fun abandonAudioFocus() {
        if (!manualFocusHeld) return
        manualFocusHeld = false
        val am = audioManager ?: return
        val req = focusRequest ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
    }

    private fun pauseBoth() {
        player?.pause()
        standbyPlayer?.pause()
    }

    // ---------- Crossfade ----------

    fun setCrossfadeSeconds(seconds: Int) {
        crossfadeSeconds = CrossfadeRules.sanitize(seconds)
        // Mover el ajuste rearma el empalme si se había
        // apagado solo por un fallo en esta sesión.
        if (crossfadeSeconds > 0) crossfadeBroken = false
        if (crossfadeSeconds == 0 && fading) cancelFade()
    }

    private fun applyVolumes(fadeProgress: Float? = null) {
        val p = player ?: return
        if (fading && fadeProgress != null) {
            val (outVol, inVol) = CrossfadeRules.volumes(fadeProgress)
            p.volume = outVol * duckFactor
            standbyPlayer?.volume = inVol * duckFactor
        } else if (!fading) {
            p.volume = duckFactor
            standbyPlayer?.volume = 0f
        }
    }

    private fun startScheduler() {
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun tickCrossfade() {
        val p = player ?: return
        // v1.1.0: estadísticas de escucha y cola guardada.
        // El tick corre cada 200 ms mientras hay música.
        if (p.isPlaying) {
            listenedTickMs += 200
            if (listenedTickMs >= 5000) {
                val ctx = appContext
                if (ctx != null) runCatching {
                    MusicLibrary.addListenedMs(ctx, listenedTickMs)
                }
                listenedTickMs = 0
            }
            saveQueueNow()
        }
        if (fading && standbyPlayer == null) {
            fading = false
            return
        }
        // La decisión es pura (PlaybackModel.kt); aquí solo
        // se ejecuta lo que el coordinador manda.
        val duration = p.duration
        val remaining = duration - p.currentPosition
        val nextIndex = p.nextMediaItemIndex
        val progress = if (fading && fadeDurationMs > 0) {
            (standbyPlayer?.currentPosition ?: 0L).toFloat() /
                fadeDurationMs
        } else 1f
        when (PlaybackCoordinatorRules.tickAction(
            fading = fading,
            fadeProgress = progress,
            currentEnded =
                p.playbackState == Player.STATE_ENDED,
            playing = p.isPlaying,
            crossfadeBroken = crossfadeBroken,
            remainingMs = remaining,
            durationMs = duration,
            fadeSeconds = crossfadeSeconds,
            hasNext = nextIndex != C.INDEX_UNSET
        )) {
            PlaybackCoordinatorRules.TickAction.FINISH_FADE ->
                finishFade()
            PlaybackCoordinatorRules.TickAction.APPLY_VOLUMES ->
                applyVolumes(progress)
            PlaybackCoordinatorRules.TickAction.START_FADE ->
                startFade(nextIndex, remaining.coerceAtLeast(300L))
            PlaybackCoordinatorRules.TickAction.PREPARE_FADE ->
                prepareFade(nextIndex)
            PlaybackCoordinatorRules.TickAction.NONE -> Unit
        }
    }

    /** Carga la cola en el de reserva y lo deja en
     *  [nextIndex], en pausa o sonando según [play]. False
     *  si algo falla: el crossfade se apaga en la sesión y
     *  la actual sigue con su cola completa. */
    private fun loadStandby(
        incoming: ExoPlayer, nextIndex: Int, play: Boolean
    ): Boolean {
        val p = player ?: return false
        val items = queuePaths.map {
            MediaItem.fromUri(Uri.fromFile(File(it)))
        }
        // Primero items, después el orden aleatorio:
        // al revés ExoPlayer lanza IllegalArgumentException
        // porque la longitud no iguala los items cargados
        // (causa raíz v0.3.28/v0.3.29, ver playQueue).
        incoming.setMediaItems(items)
        if (!applyShuffleOrder(incoming, queuePaths.size)) {
            return false
        }
        // La que entra hereda aleatorio/bucle de la actual.
        incoming.shuffleModeEnabled = p.shuffleModeEnabled
        incoming.repeatMode = p.repeatMode
        incoming.volume = 0f
        incoming.seekTo(nextIndex, 0)
        incoming.prepare()
        incoming.playWhenReady = play
        return true
    }

    /** Prepara la siguiente en silencio unos segundos
     *  antes del empalme (v0.3.31): al llegar el momento
     *  ya está cargada y entra sonando, sin pausa de
     *  buffer. Si falla, la actual ni se entera. */
    private fun prepareFade(nextIndex: Int) {
        if (preparedNextIndex == nextIndex) return
        val incoming = ensureStandbyPlayer() ?: return
        try {
            if (!loadStandby(incoming, nextIndex, play = false)) {
                crossfadeBroken = true
                runCatching { incoming.release() }
                standbyPlayer = null
                preparedNextIndex = -1
                return
            }
            preparedNextIndex = nextIndex
        } catch (e: Throwable) {
            recordMusicDiagnostic(
                L.t("crossfade: preparar empalme"), e
            )
            crossfadeBroken = true
            runCatching { incoming.release() }
            standbyPlayer = null
            preparedNextIndex = -1
        }
    }

    private fun startFade(nextIndex: Int, durationMs: Long) {
        val p = player ?: return
        // El de reserva nace aquí, con la actual ya sonando
        // (o ya venía preparado en silencio). Todo el
        // empalme va protegido: si algo truena, se apaga el
        // crossfade en la sesión y la actual sigue con su
        // cola completa hasta la siguiente canción.
        val incoming = ensureStandbyPlayer() ?: return
        try {
            if (preparedNextIndex == nextIndex) {
                incoming.volume = 0f
                incoming.playWhenReady = true
            } else if (!loadStandby(
                    incoming, nextIndex, play = true
                )
            ) {
                crossfadeBroken = true
                runCatching { incoming.pause() }
                p.volume = duckFactor
                return
            }
            preparedNextIndex = -1
            fadeDurationMs = durationMs
            fading = true
            applyVolumes(0f)
        } catch (e: Throwable) {
            recordMusicDiagnostic(L.t("crossfade: iniciar empalme"), e)
            crossfadeBroken = true
            fading = false
            preparedNextIndex = -1
            runCatching { incoming.pause() }
            p.volume = duckFactor
        }
    }

    private fun finishFade() {
        if (!fading) return
        val old = player ?: return
        val incoming = standbyPlayer ?: return
        fading = false
        preparedNextIndex = -1
        player = incoming
        // v0.3.31 CAUSA RAÍZ del paro al empalmar: el que
        // salía quedaba de reserva, pero nació CON manejo
        // de foco propio; en el siguiente empalme pedía el
        // foco, se lo quitaba al foco manual que cubre al
        // que suena y el oyente de foco pausaba los dos.
        // Ahora el que sale se suelta y el próximo de
        // reserva nace fresco, sin foco propio, con el
        // procesador EQ contrario al del que suena.
        standbyPlayer = null
        val handover = PlaybackCoordinatorRules.fadeHandover(
            currentUsesCrossfadeProcessor
        )
        currentUsesCrossfadeProcessor =
            handover.incomingUsesCrossfadeProcessor
        if (handover.incomingIsFocusless) {
            focuslessPlayer = incoming
        }
        runCatching { old.pause() }
        runCatching { old.release() }
        // v0.3.35: al terminar el empalme el que entra
        // queda a volumen completo (1.0), nunca con el
        // volumen parcial del empalme.
        duckFactor = VolumeRules.duckFactorAfter(
            VolumeRules.Event.FADE_FINISHED
        )
        incoming.volume = VolumeRules.currentVolume(duckFactor)
        // Si venía sonando, sigue sonando; si el usuario
        // pausó durante el empalme, se respeta su pausa.
        if (incoming.playWhenReady) {
            runCatching { incoming.play() }
        }
        // El que quedó sonando nació sin foco propio: el
        // foco manual (protegido, nunca bloquea) lo cubre
        // para duck/pausa con llamadas y otras apps.
        requestAudioFocus()
        notifyListeners()
    }

    private fun cancelFade() {
        preparedNextIndex = -1
        // v0.3.35: cancelar (salto manual, buscar, pausa)
        // restaura el volumen completo del que suena
        // SIEMPRE, hubiera empalme o no: antes, sin
        // empalme en curso, un volumen de empalme o un
        // duck pegado se quedaba tal cual.
        val wasFading = fading
        fading = false
        if (wasFading) {
            duckFactor = VolumeRules.duckFactorAfter(
                VolumeRules.Event.FADE_CANCELLED
            )
        }
        standbyPlayer?.pause()
        applyVolumes()
    }

    /** Carga la cola y empieza a sonar en [index]. */
    fun playQueue(context: Context, paths: List<String>, names: List<String>, index: Int) {
        if (paths.isEmpty()) return
        MusicSession.started = true
        val p = ensurePlayer(context)
        // v0.3.35: cola nueva = volumen completo. Un duck
        // de una sesión anterior jamás se hereda; si otra
        // app está pidiendo duck ahora, ExoPlayer baja el
        // suyo por su propio foco y lo restaura solo.
        duckFactor = VolumeRules.duckFactorAfter(
            VolumeRules.Event.NEW_QUEUE
        )
        cancelFade()
        queuePaths = paths
        queueNames = names
        lastError = null
        errorPath = null
        val items = paths.map { MediaItem.fromUri(Uri.fromFile(File(it))) }
        // v0.3.30: apertura idéntica a v0.3.27 (la que sí
        // sonaba): un solo reproductor, su foco vía
        // ExoPlayer y nada del crossfade en el camino.
        // CAUSA RAÍZ v0.3.28/v0.3.29: setShuffleOrder se
        // llamaba ANTES de setMediaItems y ExoPlayer exige
        // que su longitud iguale los items ya cargados
        // (0 al abrir contra 247 de la cola): lanzaba
        // IllegalArgumentException síncrona, el reintento
        // por PlaybackException nunca se disparaba y el
        // aviso salía en la lista sin abrir el reproductor.
        retriedSingle = false
        queueShuffleSeed =
            (paths.hashCode().toLong() shl 32) xor
                System.nanoTime()
        preparedNextIndex = -1
        runCatching { standbyPlayer?.pause() }
        runCatching { standbyPlayer?.volume = 0f }
        p.setMediaItems(items)
        // Orden aleatorio con semilla conocida, ya con los
        // items cargados (longitud válida) y protegido: si
        // algo falla, se apaga el crossfade en la sesión y
        // la canción suena igual con el orden de ExoPlayer.
        if (!applyShuffleOrder(p, paths.size)) {
            crossfadeBroken = true
        }
        p.seekTo(index.coerceIn(0, paths.lastIndex), 0)
        p.prepare()
        p.volume = duckFactor
        // Sin foco manual al abrir: el principal pide el
        // suyo vía ExoPlayer como en v0.3.27. Pedir otro
        // foco de la misma app se lo quitaba a ExoPlayer
        // y lo pausaba.
        p.playWhenReady = true
        cancelPauseFade()
        lastRecordedPath = null
        startService(context)
        startScheduler()
        recordCurrentPlay()
        saveQueueNow(force = true)
        notifyListeners()
    }

    /** Restaura la cola guardada (v1.1.0) en pausa, en la
     *  canción y el segundo donde quedó. False si no hay
     *  cola guardada o ya no existen los archivos. */
    fun restoreSavedQueue(context: Context): Boolean {
        if (queuePaths.isNotEmpty()) return false
        val saved = runCatching {
            MusicLibrary.loadQueue(context)
        }.getOrNull() ?: return false
        val existing = saved.paths.indices.filter {
            File(saved.paths[it]).isFile
        }
        if (existing.isEmpty()) return false
        val paths = existing.map { saved.paths[it] }
        val names = existing.map {
            saved.names.getOrNull(it) ?: File(saved.paths[it]).name
        }
        val index = existing.indexOfFirst { it >= saved.index }
            .let { if (it < 0) paths.lastIndex else it }
        MusicSession.started = true
        val p = ensurePlayer(context)
        duckFactor = VolumeRules.duckFactorAfter(
            VolumeRules.Event.NEW_QUEUE
        )
        cancelFade()
        queuePaths = paths
        queueNames = names
        lastError = null
        errorPath = null
        retriedSingle = false
        queueShuffleSeed =
            (paths.hashCode().toLong() shl 32) xor
                System.nanoTime()
        preparedNextIndex = -1
        p.setMediaItems(paths.map {
            MediaItem.fromUri(Uri.fromFile(File(it)))
        })
        if (!applyShuffleOrder(p, paths.size)) {
            crossfadeBroken = true
        }
        p.seekTo(index, saved.positionMs.coerceAtLeast(0L))
        p.prepare()
        p.volume = duckFactor
        p.playWhenReady = false
        startScheduler()
        notifyListeners()
        return true
    }

    /** Reordena la cola arrastrando (v1.1.0): mueve la
     *  canción de [from] a [to] sin parar la que suena. */
    fun moveQueueItem(from: Int, to: Int) {
        val p = player ?: return
        if (from !in queuePaths.indices ||
            to !in queuePaths.indices || from == to
        ) return
        cancelFade()
        val paths = queuePaths.toMutableList()
        val names = queueNames.toMutableList()
        paths.add(to, paths.removeAt(from))
        if (from in names.indices) {
            names.add(to.coerceAtMost(names.lastIndex),
                names.removeAt(from))
        }
        queuePaths = paths
        queueNames = names
        runCatching { p.moveMediaItem(from, to) }
        preparedNextIndex = -1
        saveQueueNow(force = true)
        notifyListeners()
    }

    /** Aleatorio inteligente (v1.1.0): orden que evita el
     *  mismo artista seguido. Los artistas se leen en
     *  segundo plano; mientras tanto suena el orden normal
     *  de ExoPlayer y al llegar se aplica el inteligente. */
    fun setSmartShuffle(on: Boolean) {
        val p = player ?: return
        smartShuffle = on
        p.shuffleModeEnabled = on
        if (!on) {
            notifyListeners()
            return
        }
        val pathsSnapshot = queuePaths
        val current = currentIndex.coerceAtLeast(0)
        Thread {
            val artists = pathsSnapshot.map { path ->
                runCatching {
                    val r = android.media.MediaMetadataRetriever()
                    try {
                        r.setDataSource(path)
                        r.extractMetadata(
                            android.media.MediaMetadataRetriever
                                .METADATA_KEY_ARTIST
                        )?.trim().orEmpty()
                    } finally {
                        runCatching { r.release() }
                    }
                }.getOrDefault("")
            }
            handler.post {
                val playerNow = player ?: return@post
                if (!smartShuffle ||
                    queuePaths !== pathsSnapshot
                ) return@post
                val order = MusicLibrary.smartShuffleOrder(
                    artists, current, queueShuffleSeed
                )
                if (order.size == playerNow.mediaItemCount &&
                    order.isNotEmpty()
                ) {
                    runCatching {
                        playerNow.setShuffleOrder(
                            SmartShuffleOrder(order.toIntArray())
                        )
                    }
                }
                notifyListeners()
            }
        }.start()
        notifyListeners()
    }

    fun toggle() {
        val p = player ?: return
        if (p.isPlaying) {
            pause()
        } else {
            resume()
        }
    }

    private fun cancelPauseFade() {
        pauseFadeRunnable?.let { handler.removeCallbacks(it) }
        pauseFadeRunnable = null
        pauseFadeStep = 0
    }

    /** Fundido de volumen en pasos (v1.1.0): bajar al
     *  pausar y subir al reanudar, sin cortar de golpe.
     *  Al terminar, [done] deja el volumen completo. */
    private fun runPauseFade(fadeOut: Boolean, done: () -> Unit) {
        cancelPauseFade()
        pauseFadeStep = 0
        val runnable = object : Runnable {
            override fun run() {
                val p = player
                if (p == null) {
                    done()
                    return
                }
                pauseFadeStep++
                val factor = if (fadeOut) {
                    PauseFadeRules.fadeOutFactor(pauseFadeStep)
                } else {
                    PauseFadeRules.fadeInFactor(pauseFadeStep)
                }
                if (!fading) p.volume = duckFactor * factor
                if (pauseFadeStep >= PauseFadeRules.STEPS) {
                    pauseFadeRunnable = null
                    done()
                } else {
                    handler.postDelayed(
                        this, PauseFadeRules.STEP_MS
                    )
                }
            }
        }
        pauseFadeRunnable = runnable
        handler.post(runnable)
    }

    fun resume() {
        val p = player ?: return
        cancelPauseFade()
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0, 0)
        // Foco manual solo si el que suena nació sin foco
        // propio (tras un empalme); si no, ExoPlayer pide
        // el suyo como en v0.3.27 y pedir otro se lo quita.
        if (PlaybackCoordinatorRules.focusOwner(
                p === focuslessPlayer
            ) == PlaybackCoordinatorRules.FocusOwner.MANUAL
        ) {
            requestAudioFocus()
        } else if (!manualFocusHeld) {
            // v0.3.35 CAUSA RAÍZ: al pausar se abandona el
            // foco manual y el aviso de foco recuperado
            // que restauraba el duck ya nunca llega. Sin
            // foco manual retenido no hay duck válido:
            // volumen completo al reanudar.
            duckFactor = VolumeRules.duckFactorAfter(
                VolumeRules.Event.RESUMED_WITHOUT_MANUAL_FOCUS
            )
            applyVolumes()
        }
        // v1.1.0: entra con fundido suave desde silencio.
        if (!fading) p.volume = 0f
        p.play()
        if (fading) standbyPlayer?.play()
        if (!fading) {
            runPauseFade(fadeOut = false) { applyVolumes() }
        }
        appContext?.let { startService(it) }
        startScheduler()
        notifyListeners()
    }

    fun pause() {
        // v0.3.35: pausar a mitad de empalme dejaba los
        // dos a volumen parcial; se cancela el empalme,
        // la actual queda a volumen completo y al
        // reanudar el empalme se rehace solo si toca.
        // v1.1.0: si estaba sonando, primero baja el
        // volumen con fundido y luego pausa de verdad.
        val wasPlaying = player?.isPlaying == true
        cancelFade()
        saveQueueNow(force = true)
        if (wasPlaying && !fading) {
            runPauseFade(fadeOut = true) { finishPause() }
            notifyListeners()
            return
        }
        finishPause()
    }

    private fun finishPause() {
        pauseBoth()
        duckFactor = VolumeRules.duckFactorAfter(
            VolumeRules.Event.PAUSED
        )
        applyVolumes()
        abandonAudioFocus()
        notifyListeners()
    }

    fun next() {
        val p = player ?: return
        // Salto manual: sin crossfade largo, directo.
        cancelPauseFade()
        cancelFade()
        if (p.hasNextMediaItem()) p.seekToNextMediaItem()
        notifyListeners()
    }

    fun previous() {
        val p = player ?: return
        cancelPauseFade()
        cancelFade()
        // Como los reproductores de verdad: si ya avanzó, reinicia
        // la canción; si está al principio, va a la anterior.
        if (p.currentPosition > 3000 || !p.hasPreviousMediaItem()) {
            p.seekTo(0)
        } else {
            p.seekToPreviousMediaItem()
        }
        notifyListeners()
    }

    /** Salto a una canción de la cola (toque en la lista). */
    fun jumpTo(index: Int) {
        val p = player ?: return
        cancelFade()
        p.seekTo(index, 0)
        resume()
    }

    /** Salto dentro de la canción (letra, MediaSession). */
    fun seekTo(positionMs: Long) {
        cancelFade()
        player?.seekTo(positionMs)
        notifyListeners()
    }

    /** Detiene todo y apaga el servicio (botón ✕ / cerrar). */
    fun stop(context: Context) {
        MusicSession.started = false
        preparedNextIndex = -1
        duckFactor = VolumeRules.duckFactorAfter(
            VolumeRules.Event.STOPPED
        )
        cancelFade()
        handler.removeCallbacks(tick)
        player?.stop()
        player?.clearMediaItems()
        standbyPlayer?.stop()
        standbyPlayer?.clearMediaItems()
        abandonAudioFocus()
        queuePaths = emptyList()
        queueNames = emptyList()
        lastRecordedPath = null
        runCatching { MusicLibrary.clearQueue(context) }
        lastError = null
        errorPath = null
        runCatching {
            context.stopService(Intent(context, MusicService::class.java))
        }
        notifyListeners()
    }

    private fun startService(context: Context) {
        val intent = Intent(context, MusicService::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }
    }

    // ---------- Datos de la canción actual ----------

    val currentIndex: Int get() = player?.currentMediaItemIndex ?: -1

    fun currentTitle(): String {
        val meta = player?.mediaMetadata
        meta?.title?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
        val name = queueNames.getOrNull(currentIndex) ?: return L.t("Sin canción")
        return name.substringBeforeLast('.', name)
    }

    fun currentArtist(): String {
        val meta = player?.mediaMetadata
        return (meta?.artist ?: meta?.albumArtist)?.toString()
            ?.takeIf { it.isNotBlank() } ?: ""
    }

    fun currentAlbum(): String =
        player?.mediaMetadata?.albumTitle?.toString()
            ?.takeIf { it.isNotBlank() } ?: ""

    /** Portada incrustada (FLAC/MP3) si el archivo la trae.
     *  Se cachea por canción: la notificación se refresca seguido
     *  y decodificar cada vez gastaría batería. */
    fun currentArtwork(): Bitmap? {
        val path = currentPath()
        val data = player?.mediaMetadata?.artworkData
        val key = path + ":" + (data?.size ?: 0)
        if (key == artworkCachePath) return artworkCache
        artworkCachePath = key
        artworkCache = if (data == null) null else runCatching {
            // v0.3.9: portada reducida a ≤512 px. Decodificarla a
            // tamaño completo gastaba memoria y la notificación /
            // MediaSession la transportan en parcel: una portada
            // gigante podía tumbar el proceso al abrir la canción.
            val bounds = BitmapFactory.Options()
                .apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 512 &&
                bounds.outHeight / (sample * 2) >= 512
            ) sample *= 2
            BitmapFactory.decodeByteArray(
                data, 0, data.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }.getOrNull()
        return artworkCache
    }

    fun currentPath(): String? = queuePaths.getOrNull(currentIndex)
}

/**
 * ShuffleOrder de Media3 con el orden inteligente ya
 * calculado (v1.1.0): siguiente/anterior siguen ese orden
 * y el crossfade empalma con quien toca según él. Con el
 * crossfade en 0, la cola de ExoPlayer pasa de canción a
 * canción sin pausa (gapless), como en discos en vivo.
 */
class SmartShuffleOrder(
    private val order: IntArray
) : ShuffleOrder {
    override fun getNextIndex(index: Int): Int =
        SmartShuffleRules.nextInOrder(order.toList(), index)
            .let { if (it < 0) C.INDEX_UNSET else it }

    override fun getPreviousIndex(index: Int): Int =
        SmartShuffleRules.previousInOrder(order.toList(), index)
            .let { if (it < 0) C.INDEX_UNSET else it }

    override fun getLastIndex(): Int =
        order.lastOrNull() ?: C.INDEX_UNSET

    override fun getFirstIndex(): Int =
        order.firstOrNull() ?: C.INDEX_UNSET

    override fun cloneAndInsert(
        insertionIndex: Int, insertionCount: Int
    ): ShuffleOrder {
        // Pluma no inserta en la cola sonando; si Media3 lo
        // pide, los nuevos entran al final del orden.
        val shifted = order.map {
            if (it >= insertionIndex) it + insertionCount else it
        }
        val added = (insertionIndex until
            insertionIndex + insertionCount).toList()
        return SmartShuffleOrder((shifted + added).toIntArray())
    }

    override fun cloneAndRemove(
        indexFrom: Int, indexToExclusive: Int
    ): ShuffleOrder {
        val kept = order.filter {
            it < indexFrom || it >= indexToExclusive
        }.map {
            if (it >= indexToExclusive) {
                it - (indexToExclusive - indexFrom)
            } else it
        }
        return SmartShuffleOrder(kept.toIntArray())
    }

    override fun cloneAndMove(
        indexFrom: Int, indexToExclusive: Int, newIndexFrom: Int
    ): ShuffleOrder {
        // Reordenar la cola arrastrando (v1.1.0) mueve un
        // solo elemento: el orden inteligente sigue a cada
        // canción a su nueva posición.
        if (indexToExclusive - indexFrom != 1) return this
        val moved = indexFrom
        val target = newIndexFrom
        fun remap(i: Int): Int = when {
            i == moved -> target
            moved < target && i in (moved + 1)..target -> i - 1
            target < moved && i in target until moved -> i + 1
            else -> i
        }
        return SmartShuffleOrder(
            order.map { remap(it) }.toIntArray()
        )
    }

    override fun cloneAndClear(): ShuffleOrder =
        SmartShuffleOrder(IntArray(0))

    override fun getLength(): Int = order.size
}
