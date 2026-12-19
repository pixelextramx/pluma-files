package com.plumafiles.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews

/**
 * Widget de música para la pantalla de inicio (v1.1.0;
 * v1.1.4, Kevin eligió 6: portada y progreso): carátula,
 * título, artista, barra con tiempos y anterior /
 * reproducir-pausar / siguiente.
 *
 * Los botones llegan como broadcast a este mismo receiver
 * (exportado=false; los PendingIntent explícitos sí se
 * entregan) y llaman directo a [MusicEngine], que ya vive
 * en el proceso si hay música. Si el proceso estaba muerto
 * no hay cola y el toque no hace nada: el widget muestra
 * «Sin canción» y tocar el cuerpo abre Pluma Files.
 *
 * El resto de la app solo debe llamar [update] cuando
 * cambie la canción o el estado (p. ej. desde el listener
 * de MusicEngine o al refrescar la notificación); si nadie
 * lo llama, el widget se refresca igual al tocar un botón
 * y cuando el sistema pide actualización.
 */
class MusicWidget : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val views = buildViews(context)
        appWidgetIds.forEach { id ->
            runCatching { appWidgetManager.updateAppWidget(id, views) }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_PREV -> runCatching { MusicEngine.previous() }
            ACTION_TOGGLE -> runCatching { MusicEngine.toggle() }
            ACTION_NEXT -> runCatching { MusicEngine.next() }
            else -> {
                super.onReceive(context, intent)
                return
            }
        }
        update(context)
        // Al reanudar, ExoPlayer tarda un instante en pasar
        // a isPlaying=true (buffer); un segundo refresco
        // corto deja el icono ▶/⏸ correcto sin esperar a
        // que la app avise. Si el proceso muere antes, el
        // handler muere con él y no pasa nada.
        Handler(Looper.getMainLooper()).postDelayed(
            { update(context.applicationContext) }, 700
        )
    }

    companion object {
        private const val ACTION_PREV =
            "com.plumafiles.app.WIDGET_PREV"
        private const val ACTION_TOGGLE =
            "com.plumafiles.app.WIDGET_TOGGLE"
        private const val ACTION_NEXT =
            "com.plumafiles.app.WIDGET_NEXT"

        private var lastProgressUpdateMs = 0L

        /** Progreso en vivo (v1.1.4): el tick del motor lo
         *  pide seguido; aquí se frena a 1 s y solo si hay
         *  widget colocado, para no gastar batería en
         *  RemoteViews que nadie ve. */
        fun updateProgress(context: Context) {
            val now = System.currentTimeMillis()
            if (now - lastProgressUpdateMs < 1000L) return
            lastProgressUpdateMs = now
            update(context)
        }

        /** Refresca todos los widgets de música colocados. */
        fun update(context: Context) {
            runCatching {
                val manager = AppWidgetManager.getInstance(context)
                val ids = manager.getAppWidgetIds(
                    ComponentName(context, MusicWidget::class.java)
                )
                if (ids.isEmpty()) return
                val views = buildViews(context)
                ids.forEach { manager.updateAppWidget(it, views) }
            }
        }

        private fun buildViews(context: Context): RemoteViews {
            L.init(context)
            val hasQueue = MusicEngine.queuePaths.isNotEmpty()
            val views = RemoteViews(
                context.packageName, R.layout.widget_music
            )
            views.setTextViewText(
                R.id.widget_title,
                if (hasQueue) MusicEngine.currentTitle()
                else L.t("Sin canción")
            )
            views.setTextViewText(
                R.id.widget_artist,
                MusicEngine.currentArtist().ifEmpty { "Pluma Files" }
            )
            // Portada v1.1.4: reducida a 160 px para el
            // parcel del widget; sin carátula, el logo.
            val cover = MusicEngine.currentArtwork()
            if (cover != null) {
                val small = runCatching {
                    Bitmap.createScaledBitmap(cover, 160, 160, true)
                }.getOrNull()
                if (small != null) {
                    views.setImageViewBitmap(R.id.widget_cover, small)
                } else {
                    views.setImageViewResource(
                        R.id.widget_cover, R.drawable.pluma_logo
                    )
                }
            } else {
                views.setImageViewResource(
                    R.id.widget_cover, R.drawable.pluma_logo
                )
            }
            val position = MusicEngine.currentPositionMs()
            val duration = MusicEngine.currentDurationMs()
            views.setProgressBar(
                R.id.widget_progress, 1000,
                (miniProgressFraction(position, duration) * 1000)
                    .toInt(),
                false
            )
            views.setTextViewText(
                R.id.widget_time,
                "${formatWidgetTime(position)} / " +
                    formatWidgetTime(duration)
            )
            views.setTextViewText(
                R.id.widget_play,
                if (MusicEngine.playIntent) "⏸" else "▶"
            )
            views.setOnClickPendingIntent(
                R.id.widget_prev,
                broadcastIntent(context, ACTION_PREV, 1)
            )
            views.setOnClickPendingIntent(
                R.id.widget_play,
                broadcastIntent(context, ACTION_TOGGLE, 2)
            )
            views.setOnClickPendingIntent(
                R.id.widget_next,
                broadcastIntent(context, ACTION_NEXT, 3)
            )
            // Tocar el cuerpo abre el reproductor si hay
            // música cargada; si no, la app en su inicio.
            val open = Intent(
                context,
                if (MusicEngine.active) MusicActivity::class.java
                else MainActivity::class.java
            ).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            views.setOnClickPendingIntent(
                R.id.widget_root,
                PendingIntent.getActivity(
                    context, 4, open,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE
                )
            )
            return views
        }

        private fun formatWidgetTime(ms: Long): String {
            val total = (ms / 1000).coerceAtLeast(0)
            return "%d:%02d".format(total / 60, total % 60)
        }

        private fun broadcastIntent(
            context: Context, action: String, code: Int
        ): PendingIntent = PendingIntent.getBroadcast(
            context, code,
            Intent(context, MusicWidget::class.java)
                .setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE
        )
    }
}
