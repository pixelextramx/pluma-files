package com.plumafiles.app

import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Environment
import android.service.media.MediaBrowserService
import java.io.File

/**
 * Android Auto (v1.1.0): MediaBrowserService del framework
 * (sin librerías nuevas) para que el coche vea y reproduzca
 * la música de Pluma Files.
 *
 * - La raíz lista la cola actual de [MusicEngine]; si no hay
 *   cola, escanea la carpeta Music del almacenamiento
 *   (subcarpetas incluidas, máx. 200 canciones).
 * - Tocar una canción la reproduce con
 *   [MusicEngine.playQueue], que ya arranca MusicService en
 *   primer plano como cuando se reproduce desde la app.
 * - La MediaSession propia reenvía play/pausa/siguiente/
 *   anterior al motor y se mantiene al día con un listener
 *   de MusicEngine (el hueco onServiceUpdate sigue siendo
 *   de MusicService, no se toca).
 *
 * Sin internet: todo sale del almacenamiento local. El
 * escaneo usa el permiso de acceso a archivos que la app ya
 * tiene; si no se concedió, la lista sale vacía.
 */
class PlumaAutoService : MediaBrowserService() {

    private var session: MediaSession? = null

    // Última lista escaneada de la carpeta Music, para
    // resolver onPlayFromMediaId con la misma lista que
    // vio el coche. El mediaId es la ruta completa.
    @Volatile
    private var scannedPaths: List<String> = emptyList()
    @Volatile
    private var scannedNames: List<String> = emptyList()

    private val engineListener: () -> Unit = { refreshSession() }

    override fun onCreate() {
        super.onCreate()
        L.init(this)
        session = MediaSession(this, "PlumaFilesAuto").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    if (MusicEngine.queuePaths.isEmpty()) {
                        playFromScan(0)
                    } else {
                        MusicEngine.resume()
                    }
                }

                override fun onPause() { MusicEngine.pause() }
                override fun onSkipToNext() { MusicEngine.next() }
                override fun onSkipToPrevious() {
                    MusicEngine.previous()
                }

                override fun onStop() { MusicEngine.stop(this@PlumaAutoService) }

                override fun onPlayFromMediaId(
                    mediaId: String?, extras: Bundle?
                ) {
                    mediaId?.let { playMediaId(it) }
                }
            })
            isActive = true
        }
        sessionToken = session?.sessionToken
        MusicEngine.addListener(engineListener)
        refreshSession()
    }

    override fun onDestroy() {
        MusicEngine.removeListener(engineListener)
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?
    ): BrowserRoot = BrowserRoot(ROOT_ID, null)

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowser.MediaItem>>
    ) {
        if (parentId != ROOT_ID) {
            result.sendResult(mutableListOf())
            return
        }
        // El escaneo de disco va en segundo plano para no
        // frenar el hilo principal del proceso.
        result.detach()
        Thread {
            val items = runCatching { buildItems() }
                .getOrElse { mutableListOf() }
            result.sendResult(items)
        }.start()
    }

    /** Canciones para el coche: cola actual o carpeta Music. */
    private fun buildItems(): MutableList<MediaBrowser.MediaItem> {
        val queue = MusicEngine.queuePaths
        val paths: List<String>
        val names: List<String>
        if (queue.isNotEmpty()) {
            paths = queue
            val queueNames = MusicEngine.queueNames
            names = paths.mapIndexed { i, path ->
                queueNames.getOrNull(i) ?: File(path).name
            }
        } else {
            val scanned = scanMusicFolder()
            scannedPaths = scanned.map { it.absolutePath }
            scannedNames = scanned.map { it.name }
            paths = scannedPaths
            names = scannedNames
        }
        return paths.mapIndexed { i, path ->
            val file = File(path)
            val subtitle = file.parentFile?.name
                ?.takeIf { it.isNotBlank() && it != "Music" }
            val description = MediaDescription.Builder()
                .setMediaId(path)
                .setTitle(names[i].substringBeforeLast('.', names[i]))
                .apply { subtitle?.let { setSubtitle(it) } }
                .build()
            MediaBrowser.MediaItem(
                description, MediaBrowser.MediaItem.FLAG_PLAYABLE
            )
        }.toMutableList()
    }

    /** Escaneo simple y acotado de la carpeta Music. */
    private fun scanMusicFolder(): List<File> {
        val root = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_MUSIC
        ) ?: return emptyList()
        val found = mutableListOf<File>()
        fun walk(dir: File, depth: Int) {
            if (depth > MAX_DEPTH || found.size >= MAX_SONGS) return
            val children = runCatching { dir.listFiles() }
                .getOrNull() ?: return
            // Primero archivos, luego subcarpetas, en orden
            // alfabético: lista estable entre visitas.
            children.filter { it.isFile }
                .sortedBy { it.name.lowercase() }
                .forEach { file ->
                    if (found.size < MAX_SONGS &&
                        file.extension.lowercase() in AUDIO_EXTENSIONS
                    ) {
                        found.add(file)
                    }
                }
            children.filter { it.isDirectory }
                .sortedBy { it.name.lowercase() }
                .forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        return found
    }

    private fun playMediaId(mediaId: String) {
        runCatching {
            val queue = MusicEngine.queuePaths
            val queueIndex = queue.indexOf(mediaId)
            when {
                queueIndex >= 0 -> {
                    if (MusicEngine.active &&
                        queueIndex == MusicEngine.currentIndex
                    ) {
                        MusicEngine.resume()
                    } else {
                        val queueNames = MusicEngine.queueNames
                        MusicEngine.playQueue(
                            this, queue,
                            queue.mapIndexed { i, path ->
                                queueNames.getOrNull(i)
                                    ?: File(path).name
                            },
                            queueIndex
                        )
                    }
                }
                mediaId in scannedPaths -> playFromScan(
                    scannedPaths.indexOf(mediaId)
                )
                else -> {
                    // El servicio se reinició y el coche trae
                    // una lista vieja: re-escanear y, si aun
                    // así no está, reproducir ese archivo solo
                    // si existe.
                    val scanned = scanMusicFolder()
                    scannedPaths = scanned.map { it.absolutePath }
                    scannedNames = scanned.map { it.name }
                    val index = scannedPaths.indexOf(mediaId)
                    if (index >= 0) {
                        playFromScan(index)
                    } else if (File(mediaId).isFile) {
                        MusicEngine.playQueue(
                            this,
                            listOf(mediaId),
                            listOf(File(mediaId).name),
                            0
                        )
                    }
                }
            }
        }
    }

    private fun playFromScan(index: Int) {
        if (scannedPaths.isEmpty()) {
            val scanned = scanMusicFolder()
            scannedPaths = scanned.map { it.absolutePath }
            scannedNames = scanned.map { it.name }
        }
        if (scannedPaths.isEmpty()) return
        MusicEngine.playQueue(
            this, scannedPaths, scannedNames,
            index.coerceIn(0, scannedPaths.lastIndex)
        )
    }

    /** Estado y metadatos de la sesión, al día con el motor. */
    private fun refreshSession() {
        val s = session ?: return
        runCatching {
            val playing = MusicEngine.playIntent
            val state = when {
                playing -> PlaybackState.STATE_PLAYING
                MusicEngine.active -> PlaybackState.STATE_PAUSED
                else -> PlaybackState.STATE_NONE
            }
            s.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or
                            PlaybackState.ACTION_STOP
                    )
                    .setState(
                        state,
                        MusicEngine.player?.currentPosition ?: 0L,
                        if (playing) 1f else 0f
                    )
                    .build()
            )
            val meta = MediaMetadata.Builder()
                .putString(
                    MediaMetadata.METADATA_KEY_TITLE,
                    MusicEngine.currentTitle()
                )
                .putString(
                    MediaMetadata.METADATA_KEY_ARTIST,
                    MusicEngine.currentArtist()
                )
                .putString(
                    MediaMetadata.METADATA_KEY_ALBUM,
                    MusicEngine.currentAlbum()
                )
                .putLong(
                    MediaMetadata.METADATA_KEY_DURATION,
                    MusicEngine.player?.duration
                        ?.takeIf { it > 0 } ?: 0L
                )
            MusicEngine.currentArtwork()?.let {
                meta.putBitmap(
                    MediaMetadata.METADATA_KEY_ALBUM_ART, it
                )
            }
            s.setMetadata(meta.build())
        }
    }

    companion object {
        private const val ROOT_ID = "pluma_raiz"
        private const val MAX_SONGS = 200
        private const val MAX_DEPTH = 3
        private val AUDIO_EXTENSIONS = setOf(
            "mp3", "flac", "m4a", "aac", "ogg", "oga",
            "opus", "wav", "amr"
        )
    }
}
