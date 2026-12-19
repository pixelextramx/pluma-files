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
 * Volver del segundo plano sin reproducir (v1.1.4
 * 1.1.4, versionCode 89): Android puede matar el
 * proceso, vaciar el reproductor o dejarlo IDLE/ENDED
 * mientras la pantalla sigue en la tarea. Al volver no
 * debe pintar «Sin canción / Artista desconocido» si
 * había una cola: se conserva el reproductor sano, se
 * recarga la cola en memoria o se restaura la guardada.
 */
object PlaybackRestoreRules {
    enum class Action {
        KEEP, RELOAD_IN_MEMORY, RESTORE_SAVED, NONE
    }

    // Valores de Player.STATE_* sin depender de Media3
    // en las pruebas JVM.
    const val STATE_IDLE = 1
    const val STATE_BUFFERING = 2
    const val STATE_READY = 3
    const val STATE_ENDED = 4

    fun action(
        queueSize: Int,
        playerItemCount: Int,
        playerState: Int?,
        playerIndex: Int,
        hasSavedQueue: Boolean
    ): Action = when {
        queueSize > 0 && playerItemCount > 0 &&
            playerIndex in 0 until queueSize &&
            (playerState == STATE_BUFFERING ||
                playerState == STATE_READY) -> Action.KEEP
        queueSize > 0 -> Action.RELOAD_IN_MEMORY
        hasSavedQueue -> Action.RESTORE_SAVED
        else -> Action.NONE
    }

    /** Índice para pintar: el del reproductor si es
     *  válido; si Android lo dejó en -1, el recordado. */
    fun displayIndex(
        playerIndex: Int,
        queueSize: Int,
        rememberedIndex: Int
    ): Int = when {
        queueSize <= 0 -> -1
        playerIndex in 0 until queueSize -> playerIndex
        rememberedIndex in 0 until queueSize -> rememberedIndex
        else -> 0
    }

    /** Posición para pintar sin saltar a 0:00 mientras el
     *  reproductor se recarga; nunca pasa la duración. */
    fun displayPositionMs(
        playerPositionMs: Long,
        rememberedPositionMs: Long,
        durationMs: Long
    ): Long {
        val position = if (playerPositionMs > 0L) {
            playerPositionMs
        } else rememberedPositionMs
        val safe = position.coerceAtLeast(0L)
        return if (durationMs > 0L) {
            safe.coerceAtMost(durationMs)
        } else safe
    }
}

/**
 * Volumen completo (v0.3.35). Kevin notó las canciones
 * más bajas: el factor de duck (0.25, cuando otra app
 * pide bajar el volumen) podía quedarse pegado. Al
 * pausar se abandona el foco manual, así que el aviso
 * de «foco recuperado» que lo restauraba a 1.0 ya nunca
 * llegaba y todo sonaba a un cuarto de volumen hasta
 * cerrar la app. Regla: el duck solo vive mientras el
 * foco manual está retenido y sonando; pausar, parar,
 * perder el foco, abrir cola nueva o reanudar sin foco
 * manual restaura 1.0 siempre. Sin normalizador: a
 * Kevin no le gusta y no se añadió.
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

/**
 * Foco de audio con UN solo dueño (v1.1.4, error grave
 * reportado por Kevin en v1.1.4: notificación de
 * WhatsApp, la cierra sonando y la música se trababa
 * con el botón play/pausa cambiando sin parar).
 *
 * Causa: había dos dueños de foco de la misma app —el
 * ExoPlayer principal pedía el suyo vía Media3 y, tras
 * un crossfade, el foco manual cubría al reproductor
 * sin foco propio—. Al volver el foco tras la
 * notificación, reanudar hacía que un dueño pidiera el
 * foco, se lo quitara al otro, el oyente pausara, el
 * foco volviera y se reanudara otra vez: bucle
 * play/pausa. Además, reanudar ya sonando reiniciaba
 * el fundido desde volumen 0 (tirón audible) y un
 * segundo LOSS_TRANSIENT pisaba el «reanudar al
 * volver» con isPlaying=false.
 *
 * Beta3: todos los reproductores nacen sin foco
 * propio y el foco manual es el único dueño. Esta
 * máquina pura decide cada evento y es idempotente:
 * un GAIN duplicado, un DUCK repetido o un
 * LOSS_TRANSIENT repetido no hacen nada (sin
 * re-pedir el foco ya retenido, sin reanudar dos
 * veces, sin perder el reanudar pendiente). El botón
 * play/pausa pinta la intención (playWhenReady o
 * reanudar pendiente), no el isPlaying instantáneo,
 * así no parpadea durante un duck/transitorio.
 */
object AudioFocusRules {
    enum class State { NONE, GAINED, DUCKED, TRANSIENT_LOST }

    enum class Action {
        NONE, REQUEST_AND_PLAY, PAUSE_FOR_FOCUS, RESUME,
        DUCK, UNDUCK, PAUSE_PERMANENT, ABANDON
    }

    data class Decision(
        val state: State,
        val duckFactor: Float,
        val resumeOnGain: Boolean,
        val action: Action
    )

    /** Kevin da play. Con foco ya ganado o en duck se
     *  suena sin re-pedirlo (re-pedirlo era parte del
     *  bucle); sin foco o en transitorio se pide. */
    fun onUserPlay(
        state: State,
        resumeOnGain: Boolean
    ): Decision = when (state) {
        State.GAINED -> Decision(
            state, VolumeRules.FULL, false, Action.NONE
        )
        State.DUCKED -> Decision(
            state, VolumeRules.DUCKED, false, Action.NONE
        )
        State.TRANSIENT_LOST, State.NONE -> Decision(
            state, VolumeRules.FULL, true,
            Action.REQUEST_AND_PLAY
        )
    }

    /** Kevin pausa: su intención manda sobre cualquier
     *  reanudar pendiente y se abandona el foco. */
    fun onUserPause(): Decision = Decision(
        State.NONE, VolumeRules.FULL, false, Action.ABANDON
    )

    /** Pérdida permanente: pausa, sin reanudar, fuera
     *  duck y se abandona. */
    fun onLoss(): Decision = Decision(
        State.NONE, VolumeRules.FULL, false,
        Action.PAUSE_PERMANENT
    )

    /** Pérdida transitoria (llamada, nota de voz):
     *  pausa y reanuda al volver solo si sonaba o
     *  quería sonar. Repetida, no pisa lo pendiente. */
    fun onLossTransient(
        state: State,
        resumeOnGain: Boolean,
        wantsToPlay: Boolean
    ): Decision = if (state == State.TRANSIENT_LOST) {
        Decision(
            state, VolumeRules.FULL, resumeOnGain,
            Action.NONE
        )
    } else {
        Decision(
            State.TRANSIENT_LOST, VolumeRules.FULL,
            wantsToPlay, Action.PAUSE_FOR_FOCUS
        )
    }

    /** Duck (notificación): baja el volumen, la música
     *  sigue y el botón no cambia. Repetido, nada. En
     *  transitorio se anota el duck para al reanudar. */
    fun onLossDuck(
        state: State,
        resumeOnGain: Boolean
    ): Decision = when (state) {
        State.DUCKED -> Decision(
            state, VolumeRules.DUCKED, resumeOnGain,
            Action.NONE
        )
        State.TRANSIENT_LOST -> Decision(
            state, VolumeRules.DUCKED, resumeOnGain,
            Action.DUCK
        )
        State.GAINED -> Decision(
            State.DUCKED, VolumeRules.DUCKED, false,
            Action.DUCK
        )
        // Sin foco no hay duck válido que restaurar.
        State.NONE -> Decision(
            state, VolumeRules.FULL, false, Action.NONE
        )
    }

    /** El foco vuelve: del duck solo se restaura el
     *  volumen (jamás se «reanuda» lo que ya sonaba);
     *  del transitorio se reanuda una sola vez si
     *  estaba pendiente. GAIN duplicado o huérfano
     *  (tras abandonar) no hace nada: sin bucles. */
    fun onGain(
        state: State,
        resumeOnGain: Boolean
    ): Decision = when (state) {
        State.DUCKED -> Decision(
            State.GAINED, VolumeRules.FULL, false,
            Action.UNDUCK
        )
        State.TRANSIENT_LOST -> Decision(
            State.GAINED, VolumeRules.FULL, false,
            if (resumeOnGain) Action.RESUME
            else Action.UNDUCK
        )
        State.GAINED, State.NONE -> Decision(
            state, VolumeRules.FULL, false, Action.NONE
        )
    }

    /** Cola terminada, stop o error final: fuera foco
     *  y duck, sin reanudar pendiente. */
    fun onStop(): Decision = Decision(
        State.NONE, VolumeRules.FULL, false, Action.ABANDON
    )

    /** Intención para pintar play/pausa sin parpadeo:
     *  quiere sonar o reanudará al volver el foco. */
    fun playIntent(
        playWhenReady: Boolean,
        resumeOnGain: Boolean
    ): Boolean = playWhenReady || resumeOnGain
}

/**
 * Fundido suave al pausar/reanudar (v1.1.0): el volumen
 * baja o sube en pasos cortos en vez de cortar de golpe.
 * Reglas puras: el motor solo aplica el factor de cada
 * paso y al final restaura el volumen completo (jamás se
 * queda pegado un factor parcial, lección de v0.3.35).
 */
object PauseFadeRules {
    // Beta4 (Kevin eligió fundido al pausar más suave):
    // 600 ms en 24 pasos con curva coseno —arranca y
    // termina sin escalón, a diferencia del lineal de
    // 280 ms de v1.1.4, que se notaba como corte—.
    const val STEPS = 24
    const val STEP_MS = 25L

    /** Factor del paso [step] (1..STEPS) bajando a pausa. */
    fun fadeOutFactor(step: Int): Float {
        val t = (step.toFloat() / STEPS).coerceIn(0f, 1f)
        if (t >= 1f) return 0f
        return kotlin.math.cos(t * Math.PI / 2).toFloat()
            .coerceIn(0f, 1f)
    }

    /** Factor del paso [step] (1..STEPS) subiendo al reanudar. */
    fun fadeInFactor(step: Int): Float {
        val t = (step.toFloat() / STEPS).coerceIn(0f, 1f)
        if (t >= 1f) return 1f
        return kotlin.math.sin(t * Math.PI / 2).toFloat()
            .coerceIn(0f, 1f)
    }
}

/**
 * Orden aleatorio inteligente (v1.1.0): la canción actual
 * primero y luego el resto evitando que el mismo artista
 * suene dos veces seguidas cuando la cola lo permite.
 * Puro y con semilla, para probarlo en JVM; el motor lo
 * envuelve en el ShuffleOrder de Media3.
 */
object SmartShuffleRules {
    /** Siguiente índice tras [index] en el orden dado. */
    fun nextInOrder(order: List<Int>, index: Int): Int {
        val pos = order.indexOf(index)
        return if (pos < 0 || pos == order.lastIndex) -1
        else order[pos + 1]
    }

    /** Anterior índice antes de [index] en el orden dado. */
    fun previousInOrder(order: List<Int>, index: Int): Int {
        val pos = order.indexOf(index)
        return if (pos <= 0) -1 else order[pos - 1]
    }

    /**
     * Beta8 (Kevin: en aleatorio inteligente, al avanzar
     * llegó un punto donde Siguiente ya no hacía nada):
     * el orden inteligente es una permutación y al llegar
     * a su último elemento ExoPlayer ya no tiene
     * siguiente. Siguiente manual envuelve a un ciclo
     * nuevo: destino tras [index] en un orden recién
     * calculado que empieza en la actual, o -1 si la cola
     * tiene menos de 2 canciones.
     */
    fun wrapNextIndex(newOrder: List<Int>, index: Int): Int {
        if (newOrder.size < 2) return -1
        val pos = newOrder.indexOf(index)
        if (pos < 0) return newOrder.firstOrNull { it != index } ?: -1
        return newOrder[(pos + 1) % newOrder.size]
    }
}

/**
 * Quitar de la cola (v1.1.4, Kevin eligió cola fácil de
 * arrastrar/quitar): qué pasa con la canción actual y
 * el índice al quitar una. Puro y probado en JVM; el
 * coordinador solo ejecuta. Quitar otra canción no
 * toca la que suena ni su posición; quitar la que
 * suena salta a la siguiente (o a la anterior si era
 * la última) conservando play/pausa; quitar la única
 * detiene y limpia la cola guardada.
 */
object QueueEditRules {
    enum class RemoveAction {
        KEEP_CURRENT, SKIP_TO_NEXT, SKIP_TO_PREVIOUS, STOP
    }

    data class RemoveDecision(
        val action: RemoveAction,
        /** Índice actual ya sin la quitada; -1 si para. */
        val newCurrentIndex: Int
    )

    fun removeDecision(
        queueSize: Int,
        currentIndex: Int,
        removedIndex: Int
    ): RemoveDecision? {
        if (queueSize <= 0 ||
            removedIndex !in 0 until queueSize ||
            currentIndex !in 0 until queueSize
        ) return null
        return when {
            queueSize == 1 -> RemoveDecision(
                RemoveAction.STOP, -1
            )
            removedIndex < currentIndex -> RemoveDecision(
                RemoveAction.KEEP_CURRENT, currentIndex - 1
            )
            removedIndex > currentIndex -> RemoveDecision(
                RemoveAction.KEEP_CURRENT, currentIndex
            )
            removedIndex < queueSize - 1 -> RemoveDecision(
                RemoveAction.SKIP_TO_NEXT, removedIndex
            )
            else -> RemoveDecision(
                RemoveAction.SKIP_TO_PREVIOUS, removedIndex - 1
            )
        }
    }
}
