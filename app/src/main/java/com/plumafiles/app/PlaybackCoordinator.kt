package com.plumafiles.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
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
    // Beta6: si el decodificador Rust falla en una
    // canción (4001 de Kevin en FLAC 44.1 kHz), se apaga
    // en esta sesión y se reconstruye con el de Android
    // en la misma canción y segundo: jamás sin sonar.
    private var rustDecoderDisabled = false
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
    // Beta8: orden/artistas inteligentes cacheados. Antes
    // solo se aplicaban al reproductor principal al
    // activar el aleatorio; el de reserva del crossfade
    // nacía con el orden por defecto de ExoPlayer y al
    // terminar el empalme mandaba ese otro orden, que
    // podía llegar a su último elemento y dejar
    // Siguiente sin destino («ya no hacía nada», Kevin).
    private var smartOrder: List<Int>? = null
    private var smartArtists: List<String>? = null
    private var lastRecordedPath: String? = null
    private var lastQueueSaveMs = 0L
    // Beta 1.1.4 (versionCode 89): foto de la canción
    // actual fuera del reproductor. Si Android mata el
    // proceso en segundo plano, lo vacía o lo deja
    // IDLE/ENDED sin reproducir, la pantalla sigue
    // sabiendo qué canción, artista y segundo pintar
    // mientras se recarga la cola.
    private var rememberedIndex = -1
    private var rememberedPositionMs = 0L
    private var rememberedDurationMs = 0L
    private var rememberedArtist = ""
    private var rememberedAlbum = ""
    private var listenedTickMs = 0L
    private var resumeOnFocusGain = false
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    // Beta3 (error grave WhatsApp en v1.1.4): UN solo
    // dueño de foco, el manual. Todos los reproductores
    // nacen sin foco propio; antes el principal pedía
    // el suyo vía Media3 y el manual cubría al de
    // reserva, y al volver el foco tras una
    // notificación se lo robaban entre sí en bucle
    // play/pausa. El estado lo decide AudioFocusRules
    // (idempotente: eventos duplicados no hacen nada).
    private var focusState = AudioFocusRules.State.NONE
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
            // Widget v1.1.4: progreso en vivo (frenado a
            // 1 s dentro de MusicWidget).
            if (active) appContext?.let {
                runCatching { MusicWidget.updateProgress(it) }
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
    // Beta9: respaldo de carátula en segundo plano
    // (MediaStore/incrustada/carpeta vía SongArtwork)
    // cuando Media3 no entrega portada o no se abre.
    private var artworkFallbackPath: String? = null
    private var artworkFallback: Bitmap? = null
    private var artworkLoadingPath: String? = null
    private var artworkFallbackAtMs: Long = 0L
    /** Sube cuando llega una carátula nueva: la pantalla
     *  lo incluye en su clave para repintar aunque los
     *  metadatos de Media3 no cambien. */
    var artworkVersion: Int = 0
        private set

    /** Lo pone el servicio para refrescar notificación y sesión. */
    var onServiceUpdate: (() -> Unit)? = null

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun notifyListeners() {
        rememberCurrent()
        listeners.toList().forEach { runCatching { it() } }
        runCatching { onServiceUpdate?.invoke() }
        appContext?.let { ctx ->
            runCatching { MusicWidget.update(ctx) }
        }
    }

    /** Actualiza la foto de la canción actual desde el
     *  reproductor, solo con datos válidos: un índice -1
     *  o metadatos aún sin leer jamás pisan lo bueno. */
    private fun rememberCurrent() {
        val p = player ?: return
        val index = p.currentMediaItemIndex
        if (index !in queuePaths.indices) return
        if (index != rememberedIndex) {
            rememberedArtist = ""
            rememberedAlbum = ""
            rememberedDurationMs = 0L
        }
        rememberedIndex = index
        if (p.playbackState == Player.STATE_BUFFERING ||
            p.playbackState == Player.STATE_READY
        ) {
            rememberedPositionMs =
                p.currentPosition.coerceAtLeast(0L)
        }
        if (p.duration > 0L) rememberedDurationMs = p.duration
        val meta = p.mediaMetadata
        (meta.artist ?: meta.albumArtist)?.toString()
            ?.takeIf { it.isNotBlank() }
            ?.let { rememberedArtist = it }
        meta.albumTitle?.toString()
            ?.takeIf { it.isNotBlank() }
            ?.let { rememberedAlbum = it }
    }

    /** Guarda la cola actual (v1.1.0) para continuar donde
     *  iba al reabrir la app. Con freno: el tick la pide
     *  seguido y guardar en prefs cada 200 ms sobra.
     *  Con [commit] se confirma en disco (segundo plano). */
    fun saveQueueNow(
        force: Boolean = false,
        commit: Boolean = false
    ) {
        val ctx = appContext ?: return
        if (queuePaths.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastQueueSaveMs < 5000) return
        lastQueueSaveMs = now
        rememberCurrent()
        runCatching {
            MusicLibrary.saveQueue(
                ctx, queuePaths, queueNames,
                currentIndex.coerceAtLeast(0),
                currentPositionMs(),
                rememberedArtist, rememberedAlbum,
                rememberedDurationMs, commit
            )
        }
    }

    /** Al pasar a segundo plano: foto y cola confirmadas
     *  en disco, por si Android mata el proceso sin
     *  reproducir y al volver hay que restaurar. */
    fun persistForBackground(context: Context) {
        appContext = context.applicationContext
        rememberCurrent()
        // Sonando, el servicio mantiene vivo el proceso y
        // basta apply(); en pausa se confirma en disco.
        saveQueueNow(force = true, commit = !isPlaying)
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

    /** Intención de sonar para pintar play/pausa sin
     *  parpadeo (v1.1.4): durante un duck o una pérdida
     *  transitoria con reanudar pendiente, el botón se
     *  queda en pausa aunque isPlaying caiga un
     *  instante. */
    val playIntent: Boolean
        get() = AudioFocusRules.playIntent(
            player?.playWhenReady == true, resumeOnFocusGain
        )

    private fun buildPlayer(
        context: Context,
        processor: PlumaEqProcessor,
        useRustDecoder: Boolean = !rustDecoderDisabled
    ): ExoPlayer {
        // Motor de audio propio float 32 (v1.1.4,
        // pedido por Kevin tipo Poweramp): sink propio
        // FloatAudioSink entre el decodificador y
        // AudioTrack. Todo PCM se convierte a float, pasa
        // por el EQ Rust en float y sale a AudioTrack
        // float; ya no hay conversor a 16 bits antes del
        // EQ ni en FLAC de 24 bits. ExoPlayer sigue
        // mandando cola, gapless, crossfade, posición y
        // segundo plano.
        val renderersFactory = object : DefaultRenderersFactory(
            context.applicationContext
        ) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = FloatAudioSink(
                context,
                processor,
                enableAudioTrackPlaybackParams
            )

            // Beta5: decodificador propio FLAC+MP3 en
            // Rust, antes que MediaCodec y con el mismo
            // sink float. Si el formato no es FLAC/MP3
            // (o FLAC sin STREAMINFO), este renderer no
            // lo reclama y MediaCodec lo cubre igual que
            // antes: AAC/OGG/WAV no cambian.
            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>
            ) {
                if (useRustDecoder) {
                    out.add(
                        RustAudioRenderer(
                            eventHandler, eventListener, audioSink
                        )
                    )
                }
                super.buildAudioRenderers(
                    context, extensionRendererMode,
                    mediaCodecSelector, enableDecoderFallback,
                    audioSink, eventHandler, eventListener, out
                )
            }
        }
        val p = ExoPlayer.Builder(context.applicationContext)
            .setRenderersFactory(renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                // Beta3: ningún reproductor pide foco
                // propio. El foco manual del coordinador es
                // el único dueño (ver focusState): con dos
                // dueños de la misma app, al volver el foco
                // tras una notificación se lo robaban entre
                // sí y la música se trababa en bucle
                // play/pausa (error grave de Kevin, v1.1.4).
                false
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
                    if (RustDecoderRules.isRustRendererError(
                            error.message
                        )
                    ) {
                        // El de reserva nacerá ya sin Rust;
                        // el principal sigue sonando.
                        rustDecoderDisabled = true
                    }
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
                // Fallback v1.1.4: si falló el decodificador
                // Rust, reconstruir sin él (Android
                // decodifica) en la misma canción y segundo,
                // antes de avisar de nada.
                if (!rustDecoderDisabled &&
                    RustDecoderRules.isRustRendererError(
                        error.message
                    ) && fallbackToAndroidDecoder(idx)
                ) {
                    return
                }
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
                // Sin reproducción no hay DVC: restaurar el
                // volumen de Kevin también tras un error
                // final (antes quedaba al máximo atenuado).
                appContext?.let { DvcGain.stop(it) }
                abandonAudioFocus()
                applyVolumes()
                // La canción queda guardada para recargarla
                // al volver, no «Sin canción».
                saveQueueNow(force = true, commit = true)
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
                        // Cola terminada: restaurar el volumen
                        // de Kevin (DVC no debe quedar activo
                        // en silencio) y apagar el servicio.
                        appContext?.let { DvcGain.stop(it) }
                        abandonAudioFocus()
                        applyVolumes()
                        // Cola terminada: misma canción lista
                        // desde el inicio al volver.
                        rememberedPositionMs = 0L
                        saveQueueNow(force = true, commit = true)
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
                ) PlumaEq.crossfadeProcessor else PlumaEq.processor
            ).also {
                it.volume = 0f
                standbyPlayer = it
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
            val smart = smartOrder
            target.setShuffleOrder(
                if (smartShuffle && smart != null &&
                    smart.size == queueSize
                ) {
                    SmartShuffleOrder(smart.toIntArray())
                } else {
                    ShuffleOrder.DefaultShuffleOrder(
                        queueSize, queueShuffleSeed
                    )
                }
            )
            true
        } catch (e: Throwable) {
            recordMusicDiagnostic(
                L.t("crossfade: orden aleatorio"), e
            )
            false
        }
    }


    /** Fallback al decodificador de Android (v1.1.4):
     *  apaga el renderer Rust en esta sesión y reconstruye
     *  el reproductor conservando cola, canción, segundo,
     *  aleatorio, repetir y play/pausa. True si arrancó. */
    private fun fallbackToAndroidDecoder(index: Int): Boolean {
        val ctx = appContext ?: return false
        if (queuePaths.isEmpty()) return false
        val old = player ?: return false
        val position = runCatching {
            old.currentPosition.coerceAtLeast(0L)
        }.getOrDefault(0L)
        val wasPlaying = old.playWhenReady
        val shuffle = old.shuffleModeEnabled
        val repeat = old.repeatMode
        rustDecoderDisabled = true
        fading = false
        preparedNextIndex = -1
        runCatching { standbyPlayer?.release() }
        standbyPlayer = null
        return try {
            val p = buildPlayer(
                ctx, PlumaEq.processor, useRustDecoder = false
            )
            player = p
            currentUsesCrossfadeProcessor = false
            runCatching { old.release() }
            p.setMediaItems(queuePaths.map {
                MediaItem.fromUri(Uri.fromFile(File(it)))
            })
            applyShuffleOrder(p, queuePaths.size)
            p.shuffleModeEnabled = shuffle
            p.repeatMode = repeat
            p.seekTo(
                index.coerceIn(0, queuePaths.lastIndex), position
            )
            p.volume = duckFactor
            p.prepare()
            p.playWhenReady = wasPlaying &&
                requestAudioFocusForPlay()
            if (p.playWhenReady) DvcGain.start(ctx)
            lastError = null
            errorPath = null
            startService(ctx)
            startScheduler()
            notifyListeners()
            true
        } catch (e: Throwable) {
            recordMusicDiagnostic(
                L.t("fallback decodificador Android"), e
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
            // Foco manual único dueño (v1.1.4): si está
            // retenido no se re-pide; si viene de un
            // transitorio, queda reanudar pendiente.
            p.playWhenReady = requestAudioFocusForPlay()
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

    // ---------- Foco de audio (único dueño: manual) ----------

    /** Aplica una decisión de [AudioFocusRules]: estado,
     *  duck y reanudar pendiente quedan como manda el
     *  modelo puro, nunca a mano en cada rama. */
    private fun applyFocusDecision(
        d: AudioFocusRules.Decision
    ) {
        focusState = d.state
        duckFactor = d.duckFactor
        resumeOnFocusGain = d.resumeOnGain
    }

    /** Pide el foco para sonar (v1.1.4). True si se puede
     *  sonar ya: foco ganado o en duck (sin re-pedirlo:
     *  re-pedir el foco retenido era parte del bucle
     *  play/pausa tras la notificación de WhatsApp).
     *  False si el sistema lo deja en espera (queda
     *  reanudar pendiente y el botón en pausa, estable)
     *  o lo niega. Jamás truena la reproducción. */
    private fun requestAudioFocusForPlay(): Boolean {
        val decision = AudioFocusRules.onUserPlay(
            focusState, resumeOnFocusGain
        )
        applyFocusDecision(decision)
        if (decision.action !=
            AudioFocusRules.Action.REQUEST_AND_PLAY
        ) {
            return true
        }
        return try {
            requestAudioFocusInner()
        } catch (e: Throwable) {
            recordMusicDiagnostic(L.t("foco de audio"), e)
            // Sin foco confirmado no se suena encima de
            // otra app; queda como pausa normal.
            applyFocusDecision(AudioFocusRules.onStop())
            false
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
                    onAudioFocusChange(change)
                }
                .build()
        }
        val result = runCatching {
            am.requestAudioFocus(focusRequest!!)
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        return when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                focusState = AudioFocusRules.State.GAINED
                resumeOnFocusGain = false
                true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                // En espera (p. ej. llamada): reanudar
                // pendiente, botón estable en pausa y
                // nada suena hasta que llegue el GAIN.
                focusState =
                    AudioFocusRules.State.TRANSIENT_LOST
                resumeOnFocusGain = true
                false
            }
            else -> {
                applyFocusDecision(AudioFocusRules.onStop())
                false
            }
        }
    }

    /** Eventos de foco del sistema, decididos por
     *  [AudioFocusRules] (v1.1.4): idempotentes, sin
     *  re-pedir el foco al reanudar y sin reanudar lo
     *  que ya sonaba en duck. Así cerrar la
     *  notificación de WhatsApp mientras suena solo
     *  restaura el volumen o reanuda una vez, sin
     *  trabar la música ni parpadear play/pausa. */
    private fun onAudioFocusChange(change: Int) {
        val decision = when (change) {
            AudioManager.AUDIOFOCUS_LOSS ->
                AudioFocusRules.onLoss()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ->
                AudioFocusRules.onLossTransient(
                    focusState, resumeOnFocusGain, playIntent
                )
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                AudioFocusRules.onLossDuck(
                    focusState, resumeOnFocusGain
                )
            AudioManager.AUDIOFOCUS_GAIN ->
                AudioFocusRules.onGain(
                    focusState, resumeOnFocusGain
                )
            else -> return
        }
        // El reanudar pendiente se limpia ANTES de
        // reanudar (la decisión ya trae resume=false):
        // un GAIN repetido ya no encuentra nada que
        // reanudar y no hay bucle.
        applyFocusDecision(decision)
        when (decision.action) {
            AudioFocusRules.Action.PAUSE_PERMANENT -> {
                pauseBoth()
                appContext?.let { DvcGain.stop(it) }
                abandonAudioFocus()
                applyVolumes()
            }
            AudioFocusRules.Action.PAUSE_FOR_FOCUS -> {
                pauseBoth()
                appContext?.let { DvcGain.stop(it) }
                applyVolumes()
            }
            AudioFocusRules.Action.DUCK,
            AudioFocusRules.Action.UNDUCK -> applyVolumes()
            AudioFocusRules.Action.RESUME ->
                resumeFromFocusGain()
            else -> {
                // NONE: evento duplicado u huérfano. Ni
                // volumen, ni play/pausa, ni aviso a la
                // pantalla: estabilidad total.
                return
            }
        }
        notifyListeners()
    }

    /** Abandona el foco y deja el estado limpio
     *  (sin duck ni reanudar pendiente). Idempotente. */
    private fun abandonAudioFocus() {
        applyFocusDecision(AudioFocusRules.onStop())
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

    /** Reaplica volúmenes (p. ej. atenuación DVC nueva). */
    fun refreshVolumes() = applyVolumes()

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
        rememberCurrent()
        // v1.1.0: estadísticas de escucha y cola guardada.
        // El tick corre cada 200 ms mientras hay música.
        if (p.isPlaying) {
            appContext?.let {
                if (DvcGain.pollVolumeKeys(it)) applyVolumes()
            }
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
        // El que sale se suelta y el próximo de reserva
        // nace fresco, con el procesador EQ contrario al
        // del que suena. Beta3: ninguno pide foco propio;
        // el manual es el único dueño antes, durante y
        // después del empalme, así que terminar un
        // empalme ya no pide ni roba foco a nadie.
        standbyPlayer = null
        val handover = PlaybackCoordinatorRules.fadeHandover(
            currentUsesCrossfadeProcessor
        )
        currentUsesCrossfadeProcessor =
            handover.incomingUsesCrossfadeProcessor
        runCatching { old.pause() }
        runCatching { old.release() }
        // Al terminar el empalme el que entra queda al
        // volumen que manda el foco (completo, o en duck
        // si una notificación lo está bajando ahora:
        // v1.1.4, antes el empalme lo regresaba a completo
        // encima de la notificación), nunca con el
        // volumen parcial del empalme.
        incoming.volume = duckFactor
        // Si venía sonando, sigue sonando; si el usuario
        // pausó o el foco lo pausó durante el empalme, se
        // respeta y el reanudar pendiente sigue vivo.
        if (incoming.playWhenReady &&
            requestAudioFocusForPlay()
        ) {
            runCatching { incoming.play() }
        }
        notifyListeners()
    }

    private fun cancelFade() {
        preparedNextIndex = -1
        // Cancelar (salto manual, buscar, pausa) deja el
        // volumen que manda el foco: completo o en duck
        // si una notificación lo baja ahora (v1.1.4;
        // antes regresaba a completo encima de ella). El
        // duck ya no se pega: lo limpia el GAIN, la
        // pausa o el stop, no el empalme.
        fading = false
        standbyPlayer?.pause()
        applyVolumes()
    }

    /** Carga la cola y empieza a sonar en [index]. */
    fun playQueue(context: Context, paths: List<String>, names: List<String>, index: Int) {
        if (paths.isEmpty()) return
        MusicSession.started = true
        val p = ensurePlayer(context)
        // Cola nueva: el volumen lo manda el foco actual
        // (en duck si una notificación lo baja ahora; si
        // no, completo). Sin duck heredado de sesiones
        // anteriores: al pausar/parar se abandona el foco
        // y el estado queda limpio (v1.1.4).
        cancelFade()
        queuePaths = paths
        queueNames = names
        rememberedIndex = index.coerceIn(0, paths.lastIndex)
        rememberedPositionMs = 0L
        rememberedDurationMs = 0L
        rememberedArtist = ""
        rememberedAlbum = ""
        lastError = null
        errorPath = null
        val items = paths.map { MediaItem.fromUri(Uri.fromFile(File(it))) }
        // Apertura con un solo reproductor y nada del
        // crossfade en el camino; el foco lo pide el
        // coordinador (único dueño, v1.1.4).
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
        // Cola nueva: el orden inteligente anterior ya no
        // aplica; se recalcula abajo si el aleatorio
        // inteligente sigue encendido.
        smartOrder = null
        smartArtists = null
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
        // Foco manual único dueño (v1.1.4): si ya está
        // ganado o en duck no se re-pide; si el sistema
        // lo deja en espera (llamada), la cola queda en
        // pausa con reanudar pendiente y botón estable,
        // sin sonar encima de la llamada ni trabarse.
        val canPlay = requestAudioFocusForPlay()
        if (canPlay) DvcGain.start(context)
        p.playWhenReady = canPlay
        cancelPauseFade()
        lastRecordedPath = null
        startService(context)
        startScheduler()
        recordCurrentPlay()
        saveQueueNow(force = true)
        if (smartShuffle && p.shuffleModeEnabled) {
            setSmartShuffle(true)
        }
        notifyListeners()
    }

    /** Carga una cola en pausa, en la canción y el
     *  segundo dados, sin empezar a sonar. */
    private fun loadPausedQueue(
        context: Context,
        paths: List<String>,
        names: List<String>,
        index: Int,
        positionMs: Long,
        artist: String = "",
        album: String = "",
        durationMs: Long = 0L
    ): Boolean {
        if (paths.isEmpty()) return false
        val safeIndex = index.coerceIn(0, paths.lastIndex)
        val safePosition = positionMs.coerceAtLeast(0L)
        MusicSession.started = true
        val p = ensurePlayer(context)
        // Cola en pausa: sin foco retenido ni reanudar
        // pendiente que la arranque sola al volver un
        // GAIN viejo (v1.1.4).
        abandonAudioFocus()
        cancelFade()
        queuePaths = paths
        queueNames = names
        rememberedIndex = safeIndex
        rememberedPositionMs = safePosition
        rememberedDurationMs = durationMs.coerceAtLeast(0L)
        rememberedArtist = artist
        rememberedAlbum = album
        lastError = null
        errorPath = null
        retriedSingle = false
        queueShuffleSeed =
            (paths.hashCode().toLong() shl 32) xor
                System.nanoTime()
        // Cola nueva: el orden inteligente anterior ya no
        // aplica; se recalcula abajo si el aleatorio
        // inteligente sigue encendido.
        smartOrder = null
        smartArtists = null
        preparedNextIndex = -1
        runCatching { standbyPlayer?.pause() }
        runCatching { standbyPlayer?.volume = 0f }
        p.setMediaItems(paths.map {
            MediaItem.fromUri(Uri.fromFile(File(it)))
        })
        if (!applyShuffleOrder(p, paths.size)) {
            crossfadeBroken = true
        }
        p.seekTo(safeIndex, safePosition)
        p.prepare()
        p.volume = duckFactor
        p.playWhenReady = false
        startScheduler()
        if (smartShuffle && p.shuffleModeEnabled) {
            setSmartShuffle(true)
        }
        notifyListeners()
        return true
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
        val sameSong = existing.getOrNull(index) == saved.index
        return loadPausedQueue(
            context, paths, names, index,
            if (sameSong) saved.positionMs else 0L,
            if (sameSong) saved.artist else "",
            if (sameSong) saved.album else "",
            if (sameSong) saved.durationMs else 0L
        )
    }

    /** Al volver a la pantalla (v1.1.4): si el
     *  reproductor quedó vacío, IDLE o ENDED en segundo
     *  plano sin reproducir, recarga la cola en memoria
     *  o la guardada, en pausa y donde iba. Si sigue
     *  sano (sonando o en pausa), no se toca. */
    fun ensureRestored(context: Context): Boolean {
        appContext = context.applicationContext
        val p = player
        val saved = if (queuePaths.isEmpty()) {
            runCatching { MusicLibrary.loadQueue(context) }
                .getOrNull()
        } else null
        return when (PlaybackRestoreRules.action(
            queueSize = queuePaths.size,
            playerItemCount = p?.mediaItemCount ?: 0,
            playerState = p?.playbackState,
            playerIndex = p?.currentMediaItemIndex ?: -1,
            hasSavedQueue = saved != null
        )) {
            PlaybackRestoreRules.Action.KEEP -> {
                rememberCurrent()
                true
            }
            PlaybackRestoreRules.Action.RELOAD_IN_MEMORY -> {
                val paths = queuePaths
                val names = queueNames
                val index = currentIndex.coerceAtLeast(0)
                val position = currentPositionMs()
                // Si la cola ya había terminado, la misma
                // canción queda lista desde el inicio en
                // vez de pegada al final.
                val ended = p?.playbackState ==
                    Player.STATE_ENDED
                loadPausedQueue(
                    context, paths, names, index,
                    if (ended) 0L else position,
                    rememberedArtist, rememberedAlbum,
                    rememberedDurationMs
                )
            }
            PlaybackRestoreRules.Action.RESTORE_SAVED ->
                restoreSavedQueue(context)
            PlaybackRestoreRules.Action.NONE -> false
        }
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
        smartOrder = null
        smartArtists = null
        saveQueueNow(force = true)
        if (smartShuffle && p.shuffleModeEnabled) {
            setSmartShuffle(true)
        }
        notifyListeners()
    }

    /** Quita una canción de la cola (v1.1.4): botón ✕
     *  claro en cada fila. Quitar otra no toca la que
     *  suena ni su posición; quitar la que suena salta
     *  a la siguiente (o anterior si era la última)
     *  conservando play/pausa e intención de foco;
     *  quitar la única detiene y limpia la guardada.
     *  La cola guardada se actualiza al instante. */
    fun removeQueueItem(context: Context, index: Int): Boolean {
        val p = player ?: return false
        val decision = QueueEditRules.removeDecision(
            queuePaths.size, currentIndex, index
        ) ?: return false
        if (decision.action ==
            QueueEditRules.RemoveAction.STOP
        ) {
            stop(context)
            return true
        }
        cancelFade()
        // Saltar ANTES de quitar: el reproductor nunca
        // queda apuntando a la canción quitada y
        // playWhenReady (play/pausa) se conserva solo.
        when (decision.action) {
            QueueEditRules.RemoveAction.SKIP_TO_NEXT ->
                runCatching { p.seekTo(index + 1, 0) }
            QueueEditRules.RemoveAction.SKIP_TO_PREVIOUS ->
                runCatching { p.seekTo(index - 1, 0) }
            else -> Unit
        }
        val paths = queuePaths.toMutableList()
        val names = queueNames.toMutableList()
        paths.removeAt(index)
        if (index in names.indices) names.removeAt(index)
        queuePaths = paths
        queueNames = names
        runCatching { p.removeMediaItem(index) }
        preparedNextIndex = -1
        if (decision.action !=
            QueueEditRules.RemoveAction.KEEP_CURRENT
        ) {
            rememberedIndex = decision.newCurrentIndex
            rememberedPositionMs = 0L
            rememberedArtist = ""
            rememberedAlbum = ""
            rememberedDurationMs = 0L
            lastRecordedPath = null
        } else if (rememberedIndex > index) {
            rememberedIndex--
        }
        smartOrder = null
        smartArtists = null
        saveQueueNow(force = true, commit = true)
        if (smartShuffle && p.shuffleModeEnabled) {
            setSmartShuffle(true)
        }
        notifyListeners()
        return true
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
            smartOrder = null
            smartArtists = null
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
                    smartOrder = order
                    smartArtists = artists
                    runCatching {
                        playerNow.setShuffleOrder(
                            SmartShuffleOrder(order.toIntArray())
                        )
                    }
                    // El de reserva también: si no, al
                    // terminar el crossfade manda su orden
                    // por defecto y Siguiente se queda sin
                    // destino al llegar a su último (v1.1.4).
                    standbyPlayer?.let { standby ->
                        if (standby.mediaItemCount == order.size) {
                            runCatching {
                                standby.setShuffleOrder(
                                    SmartShuffleOrder(
                                        order.toIntArray()
                                    )
                                )
                            }
                        }
                    }
                }
                notifyListeners()
            }
        }.start()
        notifyListeners()
    }

    fun toggle() {
        // Por intención, no por isPlaying (v1.1.4): en un
        // transitorio con reanudar pendiente el botón
        // muestra pausa y tocarlo pausa de verdad (cancela
        // el reanudar), no «reanuda» lo ya pendiente.
        if (playIntent) {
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
        // Volver y dar play tras un vaciado en segundo
        // plano: primero se recarga la cola donde iba.
        appContext?.let { ensureRestored(it) }
        val p = player ?: return
        // Ya sonando con foco ganado o en duck: no-op
        // (v1.1.4). Antes, un reanudar duplicado —p. ej.
        // el GAIN tras cerrar la notificación de
        // WhatsApp— reiniciaba el fundido desde volumen
        // 0 y la música se trababa aunque ya sonaba.
        if (p.playWhenReady &&
            (focusState == AudioFocusRules.State.GAINED ||
                focusState == AudioFocusRules.State.DUCKED)
        ) {
            return
        }
        // Foco manual único dueño: ganado o en duck no
        // se re-pide; en transitorio o sin foco se pide
        // y si queda en espera, reanudar pendiente con
        // el botón estable en pausa.
        if (!requestAudioFocusForPlay()) {
            notifyListeners()
            return
        }
        playInternal()
    }

    /** Reanudar porque el foco volvió (v1.1.4): el foco
     *  ya es nuestro, NO se vuelve a pedir —pedirlo era
     *  parte del bucle play/pausa—. Una sola vez: el
     *  pendiente ya se limpió en la decisión. */
    private fun resumeFromFocusGain() {
        val p = player ?: return
        if (p.playWhenReady && p.isPlaying) return
        playInternal()
    }

    private fun playInternal() {
        val p = player ?: return
        cancelPauseFade()
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0, 0)
        appContext?.let { DvcGain.start(it) }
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
        // Pausa de Kevin: cancela cualquier reanudar
        // pendiente por foco desde ya (v1.1.4), para que
        // el GAIN de la notificación no la arranque sola
        // durante el fundido de pausa.
        applyFocusDecision(AudioFocusRules.onUserPause())
        cancelFade()
        saveQueueNow(force = true, commit = true)
        if (wasPlaying && !fading) {
            runPauseFade(fadeOut = true) { finishPause() }
            notifyListeners()
            return
        }
        finishPause()
    }

    private fun finishPause() {
        pauseBoth()
        // Posición final ya pausada, confirmada en disco
        // por si el proceso muere en segundo plano.
        saveQueueNow(force = true, commit = true)
        appContext?.let { DvcGain.stop(it) }
        // Abandonar deja volumen completo y sin reanudar
        // pendiente: el duck no se pega (v1.1.4).
        abandonAudioFocus()
        applyVolumes()
        notifyListeners()
    }

    fun next() {
        val p = player ?: return
        // Salto manual: sin crossfade largo, directo.
        cancelPauseFade()
        cancelFade()
        if (p.hasNextMediaItem()) {
            p.seekToNextMediaItem()
        } else if (p.shuffleModeEnabled &&
            queuePaths.size > 1
        ) {
            // Beta8 (Kevin: en aleatorio inteligente
            // Siguiente llegó a un punto donde ya no hacía
            // nada): al final del orden, Siguiente manual
            // envuelve a un ciclo inteligente nuevo desde
            // la actual, sin repetir artista si se puede.
            val current = currentIndex.coerceIn(
                0, queuePaths.lastIndex
            )
            val artists = smartArtists
            val target = if (smartShuffle && artists != null &&
                artists.size == queuePaths.size
            ) {
                queueShuffleSeed =
                    queueShuffleSeed * 31 + System.nanoTime()
                val order = MusicLibrary.smartShuffleOrder(
                    artists, current, queueShuffleSeed
                )
                smartOrder = order
                runCatching {
                    p.setShuffleOrder(
                        SmartShuffleOrder(order.toIntArray())
                    )
                }
                SmartShuffleRules.wrapNextIndex(order, current)
            } else {
                // Aleatorio sin orden inteligente cacheado
                // (aún calculando artistas): envolver a la
                // primera que no sea la actual.
                if (current == 0) 1 else 0
            }
            if (target in queuePaths.indices &&
                target != current
            ) {
                p.seekTo(target, 0)
            }
        }
        rememberCurrent()
        saveQueueNow(force = true)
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
        rememberCurrent()
        saveQueueNow(force = true)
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
        rememberedPositionMs = positionMs.coerceAtLeast(0L)
        saveQueueNow(force = true)
        notifyListeners()
    }

    /** Detiene todo y apaga el servicio (botón ✕ / cerrar). */
    fun stop(context: Context) {
        DvcGain.stop(context)
        MusicSession.started = false
        preparedNextIndex = -1
        cancelFade()
        handler.removeCallbacks(tick)
        player?.stop()
        player?.clearMediaItems()
        standbyPlayer?.stop()
        standbyPlayer?.clearMediaItems()
        abandonAudioFocus()
        queuePaths = emptyList()
        queueNames = emptyList()
        rememberedIndex = -1
        rememberedPositionMs = 0L
        rememberedDurationMs = 0L
        rememberedArtist = ""
        rememberedAlbum = ""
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

    /** Índice actual; si el reproductor quedó en -1 en
     *  segundo plano, el recordado de la misma cola. */
    val currentIndex: Int
        get() = PlaybackRestoreRules.displayIndex(
            player?.currentMediaItemIndex ?: -1,
            queuePaths.size, rememberedIndex
        )

    fun currentPositionMs(): Long =
        PlaybackRestoreRules.displayPositionMs(
            player?.currentPosition ?: 0L,
            rememberedPositionMs, currentDurationMs()
        )

    fun currentDurationMs(): Long {
        val duration = player?.duration ?: 0L
        return if (duration > 0L) duration
        else rememberedDurationMs
    }

    fun currentTitle(): String {
        val meta = player?.mediaMetadata
        // Solo se usa el título de metadatos si el índice
        // del reproductor coincide con el que se pinta;
        // si no, manda el nombre guardado de la cola.
        if (player?.currentMediaItemIndex == currentIndex) {
            meta?.title?.toString()?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        val name = queueNames.getOrNull(currentIndex)
            ?: queuePaths.getOrNull(currentIndex)
                ?.let { File(it).name }
            ?: return L.t("Sin canción")
        return name.substringBeforeLast('.', name)
    }

    fun currentArtist(): String {
        val meta = player?.mediaMetadata
        val live = if (player?.currentMediaItemIndex == currentIndex) {
            (meta?.artist ?: meta?.albumArtist)?.toString()
                ?.takeIf { it.isNotBlank() }
        } else null
        return live ?: rememberedArtist
    }

    fun currentAlbum(): String {
        val live = if (player?.currentMediaItemIndex == currentIndex) {
            player?.mediaMetadata?.albumTitle?.toString()
                ?.takeIf { it.isNotBlank() }
        } else null
        return live ?: rememberedAlbum
    }

    /** Portada incrustada (FLAC/MP3) si el archivo la trae.
     *  Se cachea por canción: la notificación se refresca seguido
     *  y decodificar cada vez gastaría batería.
     *
     *  Beta9 (captura de Kevin: Creep sin carátula,
     *  «algunas canciones no cargan carátula»): antes
     *  solo se leía la portada de los metadatos de
     *  Media3. Si Media3 no la entrega para esa canción
     *  (o BitmapFactory no abre su formato), el
     *  reproductor se quedaba sin carátula aunque la
     *  lista sí la mostrara por su respaldo. Ahora, sin
     *  portada de Media3, se busca en segundo plano la
     *  misma cadena de las miniaturas (MediaStore,
     *  incrustada con retriever, portada de carpeta) y
     *  al llegar se avisa a pantalla/notificación/widget. */
    fun currentArtwork(): Bitmap? {
        val path = currentPath()
        val data = player?.mediaMetadata?.artworkData
        val key = path + ":" + (data?.size ?: 0)
        if (key != artworkCachePath) {
            artworkCachePath = key
            // ≤512 px: decodificarla a tamaño completo
            // gastaba memoria y la notificación /
            // MediaSession la transportan en parcel; una
            // portada gigante podía tumbar el proceso.
            artworkCache = if (data == null) null
            else SongArtwork.decodeBytes(data, 512)
            if (artworkCache != null) artworkVersion++
        }
        artworkCache?.let { return it }
        if (path != null) {
            if (artworkFallbackPath == path &&
                (artworkFallback != null ||
                    System.currentTimeMillis() -
                        artworkFallbackAtMs < 30_000L)
            ) {
                return artworkFallback
            }
            startArtworkFallback(path)
        }
        return null
    }

    private fun startArtworkFallback(path: String) {
        if (artworkLoadingPath == path) return
        val ctx = appContext ?: return
        artworkLoadingPath = path
        Thread({
            val bmp = SongArtwork.decodeLarge(ctx, path)
            handler.post {
                if (artworkLoadingPath == path) {
                    artworkLoadingPath = null
                }
                artworkFallbackPath = path
                artworkFallback = bmp
                artworkFallbackAtMs =
                    System.currentTimeMillis()
                if (bmp != null) {
                    artworkVersion++
                    if (currentPath() == path) {
                        notifyListeners()
                    }
                }
            }
        }, "pluma-caratula").apply { isDaemon = true }.start()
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
