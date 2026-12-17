package com.plumafiles.app

/**
 * Decisiones puras del coordinador de reproducción
 * (v0.3.33): qué toca hacer en cada tick del crossfade,
 * quién pide el foco de audio y qué pasa cuando algo
 * falla. Sin Android ni pantalla, para probarlas en JVM;
 * PlaybackCoordinator.kt solo ejecuta la decisión.
 */
object PlaybackCoordinatorRules {

    enum class TickAction {
        NONE, PREPARE_FADE, START_FADE, APPLY_VOLUMES, FINISH_FADE
    }

    /** Qué toca en este tick. Empalmando: terminar si ya
     *  llegó al final o la actual se acabó; si no, mover
     *  volúmenes. Sin empalme: preparar en silencio o
     *  empezar, solo sonando y con crossfade sano. */
    fun tickAction(
        fading: Boolean,
        fadeProgress: Float,
        currentEnded: Boolean,
        playing: Boolean,
        crossfadeBroken: Boolean,
        remainingMs: Long,
        durationMs: Long,
        fadeSeconds: Int,
        hasNext: Boolean
    ): TickAction {
        if (fading) {
            return if (fadeProgress >= 1f || currentEnded) {
                TickAction.FINISH_FADE
            } else {
                TickAction.APPLY_VOLUMES
            }
        }
        if (!playing || crossfadeBroken) return TickAction.NONE
        if (CrossfadeRules.shouldStart(
                remainingMs, durationMs, fadeSeconds, hasNext, playing
            )
        ) return TickAction.START_FADE
        if (CrossfadeRules.shouldPrepare(
                remainingMs, durationMs, fadeSeconds, hasNext, playing
            )
        ) return TickAction.PREPARE_FADE
        return TickAction.NONE
    }

    enum class FocusOwner { PLAYER, MANUAL }

    /** Quién pide el foco al reanudar: el reproductor que
     *  nació con foco propio lo pide vía ExoPlayer (ruta
     *  probada v0.3.27); solo el que nació sin foco tras
     *  un empalme lo cubre el foco manual. Pedir los dos
     *  hacía que Android quitara el foco y pausara. */
    fun focusOwner(currentIsFocusless: Boolean): FocusOwner =
        if (currentIsFocusless) FocusOwner.MANUAL else FocusOwner.PLAYER

    enum class ErrorAction { RETRY_SINGLE, REPORT, CANCEL_FADE }

    /** Falló un reproductor: si es el de reserva, se
     *  cancela el empalme y la actual sigue; si es el
     *  principal por la ruta crossfade y aún no se
     *  reintentó, reintento con un solo reproductor; si
     *  no, se avisa en español. */
    fun errorAction(
        failedIsStandby: Boolean,
        alreadyRetried: Boolean,
        standbyExists: Boolean,
        fading: Boolean
    ): ErrorAction = when {
        failedIsStandby -> ErrorAction.CANCEL_FADE
        PlaybackRecoveryRules.shouldRetrySingle(
            alreadyRetried, standbyExists || fading
        ) -> ErrorAction.RETRY_SINGLE
        else -> ErrorAction.REPORT
    }

    /** Al terminar el empalme, el que suena pasa a ser el
     *  de reserva: nació sin foco propio y con el
     *  procesador EQ contrario. El que sale se suelta,
     *  nunca queda de reserva (causa raíz v0.3.31). */
    data class FadeHandover(
        val releaseOutgoing: Boolean,
        val incomingIsFocusless: Boolean,
        val incomingUsesCrossfadeProcessor: Boolean
    )

    fun fadeHandover(
        currentUsesCrossfadeProcessor: Boolean
    ): FadeHandover = FadeHandover(
        releaseOutgoing = true,
        incomingIsFocusless = true,
        incomingUsesCrossfadeProcessor =
            CrossfadeRules.standbyUsesCrossfadeProcessor(
                currentUsesCrossfadeProcessor
            )
    )
}

/**
 * Volumen completo (v0.3.35). el usuario notó las canciones
 * más bajas: el factor de duck (0.25, cuando otra app
 * pide bajar el volumen) podía quedarse pegado. Al
 * pausar se abandona el foco manual, así que el aviso
 * de «foco recuperado» que lo restauraba a 1.0 ya nunca
 * llegaba y todo sonaba a un cuarto de volumen hasta
 * cerrar la app. Regla: el duck solo vive mientras el
 * foco manual está retenido y sonando; pausar, parar,
 * perder el foco, abrir cola nueva o reanudar sin foco
 * manual restaura 1.0 siempre. Sin normalizador: a
 * el usuario no le gusta y no se añadió.
 */
object VolumeRules {
    const val FULL = 1f
    const val DUCKED = 0.25f

    enum class Event {
        DUCK_REQUESTED, FOCUS_GAINED, PAUSED, STOPPED,
        FOCUS_LOST, NEW_QUEUE, RESUMED_WITHOUT_MANUAL_FOCUS,
        FADE_FINISHED, FADE_CANCELLED
    }

    fun duckFactorAfter(event: Event): Float = when (event) {
        Event.DUCK_REQUESTED -> DUCKED
        else -> FULL
    }

    /** Volumen del que suena fuera de empalme: completo
     *  salvo duck vigente. Tras empalme o pausa, 1.0. */
    fun currentVolume(duckFactor: Float): Float =
        if (duckFactor == DUCKED) DUCKED else FULL
}
