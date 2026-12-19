package com.plumafiles.app

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Control DVC (v1.1.4): toma el volumen del sistema solo
 * mientras suena música y lo restaura al pausar o
 * detener. El índice guardado se persiste por si la app
 * muere sonando: al siguiente arranque se restaura y
 * jamás queda el teléfono al máximo por Pluma.
 *
 * Beta5, plan de volumen: calibración por salida y
 * volumen absoluto USB.
 *
 * Calibración: al arrancar (y al cambiar de salida
 * sonando) se mide la curva índice -> dB de esa salida
 * con getStreamVolumeDb en todos los índices, se
 * guarda en prefs por identidad de dispositivo (tipo +
 * nombre de producto + dirección si Android los da sin
 * permisos nuevos) y se usa para la atenuación, el
 * margen del EQ y el traslado de teclas de volumen en
 * dB reales. La medición en vivo manda; lo guardado es
 * respaldo si medir falla y sobrevive reinicios. Si el
 * índice máximo cambió, lo guardado se invalida.
 * Honestidad: la curva de Android es por tipo de
 * salida según la política de audio del teléfono, no
 * una medición del DAC concreto; la identidad sirve
 * para no mezclar salidas y para cuando el fabricante
 * sí distinga.
 *
 * Volumen absoluto USB: Android no expone a una app
 * normal control directo del volumen hardware de un
 * DAC USB (sin setDeviceVolume público ni API de
 * volumen absoluto en AudioManager/AudioDeviceInfo;
 * verificado en el SDK). Lo que sí hace el sistema:
 * AudioFlinger traduce el índice de STREAM_MUSIC al
 * volumen hardware UAC del DAC si el DAC lo expone.
 * La alternativa (control transfers UAC por
 * UsbManager) pediría permiso USB, pelearía con el
 * HAL de audio y podría cortar la reproducción: no
 * se hace, sin fingir un control que no existe.
 *
 * Aparcado un paso bajo el máximo (v1.1.4): al máximo
 * exacto, bajar volumen se detectaba pero subir no,
 * el índice guardado quedaba viejo y al apagar el EQ
 * la canción caía a ese índice sin boosts («sin EQ
 * suena muy baja», Kevin en v1.1.4). Un paso abajo
 * ambas teclas se detectan y se trasladan en dB
 * reales; la atenuación digital compensa ese paso
 * exacto (en USB: hardware un paso bajo su máximo,
 * digital un paso menos atenuado, sonoridad y margen
 * idénticos en float). Solo si Kevin pide más que el
 * paso aparcado se aparca al máximo. Garantía: al
 * apagar EQ/pausar se restaura el índice que Kevin
 * pidió con las teclas, con atenuación 1 y sin resto:
 * exactamente el volumen del sistema, ni más bajo.
 */
object DvcGain {
    @Volatile
    var attenuation: Float = 1f
        private set

    @Volatile
    var headroomDb: Float = 0f
        private set

    @Volatile
    var active: Boolean = false
        private set

    /** DVC activo sobre salida USB: el DAC amplifica
     *  por hardware según el índice aparcado (un paso
     *  bajo el máximo, compensado exacto en digital
     *  para detectar la tecla de subir). */
    @Volatile
    var usbAbsolute: Boolean = false
        private set

    /** Hay curva calibrada de la salida vigente (no la
     *  aproximación 40*log10). */
    @Volatile
    var calibrated: Boolean = false
        private set

    private var savedIndex = -1
    private var maxIndex = 0
    private var deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    private var deviceKey = ""
    private var curve: List<Float>? = null
    private var curveMaxIndex = -1

    // Sonoridad pedida en dB relativos al máximo y
    // atenuación digital resultante (<= 0). La pedida
    // puede quedar entre índices: el paso de arriba en
    // dB reales no siempre es un índice entero abajo.
    private var intendedDbState = 0f
    private var attenuationDbState = 0f
    private var parkedIndex = 0

    // Aparcado verificado pegando en esta salida y
    // reintentos fallidos: si aparcar no pega (DAC que
    // revierte el índice), DVC se desengancha en vez
    // de atenuar sobre un sistema que nunca subió y
    // comerse el EQ a los 200 ms. La salida que falló
    // no se reintenta en este proceso salvo que cambie
    // el dispositivo (id de conexión distinto).
    private var parkVerified = false
    private var parkFailures = 0
    private var parkFailedKey = ""
    private var parkFailedDeviceId = -1

    private fun prefs(context: Context) =
        context.getSharedPreferences("pluma", Context.MODE_PRIVATE)

    // commit(), no apply(): si la app muere sonando justo
    // después, el índice guardado ya está en disco y el
    // siguiente arranque restaura el volumen de Kevin.
    // Índice guardado y aparcado, juntos: si la app
    // muere sonando, el siguiente arranque sabe dónde
    // dejó el sistema y a dónde restaurar.
    private fun saveState(context: Context) {
        prefs(context).edit()
            .putInt("dvc_saved_index", savedIndex)
            .putInt("dvc_parked_index", parkedIndex)
            .commit()
    }

    private fun clearIndex(context: Context) {
        prefs(context).edit()
            .remove("dvc_saved_index")
            .remove("dvc_parked_index")
            .commit()
    }

    // Prioridad de salida que manda (v1.1.4 + USB
    // primero): con el DAC USB de Kevin conectado el
    // audio sale por USB aunque haya Bluetooth enlazado;
    // usar la curva Bluetooth calculaba mal atenuación
    // y margen. USB/cable antes que Bluetooth, siempre.
    private val devicePriority = listOf(
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_HDMI,
        AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
    )

    /** Salida real que manda, con identidad si Android
     *  la da (nombre de producto y dirección, sin
     *  permisos nuevos; en USB la dirección suele venir
     *  vacía). Null si no hay lista: se cae a altavoz. */
    private fun currentDevice(am: AudioManager): AudioDeviceInfo? {
        val devices = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .toList()
        }.getOrDefault(emptyList())
        val type = DvcRules.chooseDeviceType(
            devices.map { it.type },
            devicePriority,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        )
        return devices.firstOrNull { it.type == type }
    }

    private fun keyOf(device: AudioDeviceInfo?): String =
        DvcRules.calibrationKey(
            device?.type
                ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            device?.productName?.toString(),
            runCatching { device?.address }.getOrNull()
        )

    /**
     * Curva de esta salida: mide en vivo todos los
     * índices (getStreamVolumeDb no mueve el volumen),
     * la persiste si cambió y, si medir no da curva
     * útil, usa la guardada de esta identidad (que se
     * invalida sola si el máximo cambió). En memoria se
     * reusa mientras no cambien identidad ni máximo.
     */
    private fun loadCurve(
        context: Context,
        am: AudioManager,
        device: AudioDeviceInfo?
    ) {
        val key = keyOf(device)
        deviceType = device?.type
            ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        if (key == deviceKey && curveMaxIndex == maxIndex &&
            curve != null
        ) {
            calibrated = true
            return
        }
        deviceKey = key
        curveMaxIndex = maxIndex
        val measured = runCatching {
            DvcRules.sanitizeCurve(
                (0..maxIndex).map { i ->
                    am.getStreamVolumeDb(
                        AudioManager.STREAM_MUSIC, i, deviceType
                    )
                },
                maxIndex
            )
        }.getOrNull()
        if (measured != null) {
            curve = measured
            val encoded = DvcRules.encodeCurve(
                measured, maxIndex
            )
            if (encoded != null &&
                prefs(context).getString(key, null) != encoded
            ) {
                // commit: que sobreviva aunque la app
                // muera justo después de calibrar.
                prefs(context).edit()
                    .putString(key, encoded).commit()
            }
        } else {
            curve = DvcRules.decodeCurve(
                prefs(context).getString(key, null), maxIndex
            )
        }
        calibrated = curve != null
    }

    /** Sonoridad en dB del índice guardado: curva
     *  calibrada si hay; si no, dB en vivo del sistema;
     *  si tampoco, la aproximación de siempre. */
    private fun intendedDbForSaved(am: AudioManager): Float {
        DvcRules.curveDbAt(curve, savedIndex, maxIndex)
            ?.let { return it }
        val db = runCatching {
            am.getStreamVolumeDb(
                AudioManager.STREAM_MUSIC, savedIndex, deviceType
            ) - am.getStreamVolumeDb(
                AudioManager.STREAM_MUSIC, maxIndex, deviceType
            )
        }.getOrNull()
        if (db != null && db.isFinite() && db < 0f) return db
        return DvcRules.approxAttenuationDb(savedIndex, maxIndex)
    }

    /** Publica atenuación y margen. El margen sale de
     *  la sonoridad pedida, no de la atenuación digital:
     *  atenuación + aparcado = pedida, así el EQ puede
     *  empujar hasta la pedida sin recortar en el DAC
     *  aunque el sistema esté un paso bajo el máximo. */
    private fun publishAttenuation() {
        attenuation = DvcRules.attenuationLinear(
            attenuationDbState
        )
        headroomDb = DvcRules.headroomDb(intendedDbState)
        PlumaEq.setDvcHeadroom(headroomDb)
    }

    private fun applyState(state: DvcVolumeState) {
        savedIndex = state.savedIndex
        intendedDbState = state.intendedDb
        parkedIndex = state.parkedIndex
        attenuationDbState = state.attenuationDb
    }

    /** Recalibra desde el índice guardado: arranque y
     *  cambio de salida (el mismo índice significa otro
     *  volumen en otra salida, como sin DVC). */
    private fun recalibrate(
        context: Context,
        am: AudioManager,
        device: AudioDeviceInfo?
    ) {
        loadCurve(context, am, device)
        val intended = intendedDbForSaved(am)
        val parked = DvcRules.parkedIndexFor(
            intended, curve, maxIndex
        )
        applyState(
            DvcVolumeState(
                savedIndex = savedIndex,
                intendedDb = intended,
                parkedIndex = parked,
                attenuationDb = DvcRules.attenuationDbFor(
                    intended, parked, curve, maxIndex
                )
            )
        )
        usbAbsolute = active && DvcRules.isUsbOutput(deviceType)
        publishAttenuation()
    }

    /** Arranca DVC si el EQ está encendido y hay margen.
     *  Idempotente: llamarlo sonando no hace nada. */
    fun start(context: Context) {
        if (active) return
        // Restaura un resto de una muerte anterior.
        restoreLeftover(context)
        if (!PlumaEq.processor.settings.enabled) return
        val am = context.getSystemService(AudioManager::class.java)
            ?: return
        // Volumen fijo (algunas salidas USB/HDMI): el
        // sistema no deja mover el índice, DVC no puede
        // tomar ni restaurar nada y el poll trasladaría
        // pasos fantasma. Sin DVC en ese caso.
        if (runCatching { am.isVolumeFixed }
                .getOrDefault(false)
        ) {
            return
        }
        maxIndex = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val index = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (!DvcRules.shouldEngage(index, maxIndex)) return
        savedIndex = index
        // Calibrar antes de aparcar: medir no mueve el
        // volumen y así la atenuación ya es la exacta
        // desde la primera muestra.
        val device = currentDevice(am)
        if (keyOf(device) == parkFailedKey &&
            (device?.id ?: -1) == parkFailedDeviceId
        ) {
            // Esta salida ya demostró que no acepta el
            // aparcado: sin DVC, EQ normal con su
            // limitador. Reconectar el DAC (id nuevo) o
            // cambiar de salida lo reintenta.
            return
        }
        loadCurve(context, am, device)
        val intended = intendedDbForSaved(am)
        val parked = DvcRules.parkedIndexFor(
            intended, curve, maxIndex
        )
        applyState(
            DvcVolumeState(
                savedIndex = savedIndex,
                intendedDb = intended,
                parkedIndex = parked,
                attenuationDb = DvcRules.attenuationDbFor(
                    intended, parked, curve, maxIndex
                )
            )
        )
        saveState(context)
        runCatching {
            // Sistema aparcado un paso bajo el máximo
            // (o al máximo si Kevin ya pedía casi todo):
            // ambas teclas se detectan y la atenuación
            // digital compensa el paso exacto. En USB el
            // DAC amplifica por hardware según este
            // índice; es el volumen absoluto alcanzable
            // sin pelear con el HAL.
            am.setStreamVolume(
                AudioManager.STREAM_MUSIC, parkedIndex, 0
            )
        }.onFailure {
            // DVC nunca arrancó: fuera el resto guardado,
            // o el siguiente arranque bajaría un volumen
            // que Kevin puso al máximo por su cuenta.
            savedIndex = -1
            calibrated = false
            clearIndex(context)
            return
        }
        active = true
        parkVerified = false
        parkFailures = 0
        usbAbsolute = DvcRules.isUsbOutput(deviceType)
        publishAttenuation()
    }

    /**
     * Aparcar no pegó en esta salida: DVC se
     * desengancha sin tocar el EQ (sigue aplicado, con
     * margen 0 y atenuación 1) y sin resto, porque el
     * sistema ya está en el índice de Kevin. Jamás se
     * atenúa sobre un volumen que nunca subió.
     */
    private fun disengageParkFailed(
        context: Context,
        device: AudioDeviceInfo?
    ) {
        parkFailedKey = deviceKey
        parkFailedDeviceId = device?.id ?: -1
        active = false
        usbAbsolute = false
        calibrated = false
        attenuation = 1f
        headroomDb = 0f
        intendedDbState = 0f
        attenuationDbState = 0f
        PlumaEq.setDvcHeadroom(0f)
        savedIndex = -1
        clearIndex(context)
    }

    /** Restaura el volumen de Kevin. Idempotente. */
    fun stop(context: Context) {
        if (!active) {
            restoreLeftover(context)
            return
        }
        active = false
        usbAbsolute = false
        calibrated = false
        parkVerified = false
        parkFailures = 0
        // Primero restaurar el índice y luego soltar la
        // atenuación a 1: el transitorio es una caída
        // breve, jamás un golpe a casi máximo sin
        // atenuar. Al terminar: atenuación 1, margen 0
        // y sistema en el índice que Kevin pidió, o sea
        // con EQ apagado el volumen es exactamente el
        // del sistema, sin doble atenuación ni resto.
        val am = context.getSystemService(AudioManager::class.java)
        var restored = savedIndex < 0
        if (am != null && savedIndex >= 0) {
            restored = runCatching {
                am.setStreamVolume(
                    AudioManager.STREAM_MUSIC, savedIndex, 0
                )
            }.isSuccess
        }
        attenuation = 1f
        headroomDb = 0f
        intendedDbState = 0f
        attenuationDbState = 0f
        PlumaEq.setDvcHeadroom(0f)
        savedIndex = -1
        // Si restaurar falló, el índice queda guardado y
        // el siguiente arranque lo reintenta: jamás se
        // pierde dejando el teléfono al máximo. La curva
        // calibrada sí se queda en prefs: es de la
        // salida, no de esta sesión.
        if (restored) clearIndex(context)
    }

    private fun restoreLeftover(context: Context) {
        if (active) return
        val p = prefs(context)
        val leftover = p.getInt("dvc_saved_index", -1)
        if (leftover < 0) return
        val am = context.getSystemService(AudioManager::class.java)
            ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        // Dónde quedó aparcado al morir (restos de v1.1.4
        // no lo guardaban: aparcaban al máximo).
        val parked = p.getInt("dvc_parked_index", max)
        // Solo restaura si sigue aparcado (nadie más lo
        // movió); si Kevin ya lo ajustó, se respeta y el
        // resto se descarta. El resto solo se borra tras
        // restaurar o descartar: si restaurar falla, se
        // reintenta en el siguiente arranque. Con EQ
        // apagado también: start() y stop() pasan por
        // aquí antes de mirar el EQ.
        if (!DvcRules.shouldRestoreLeftover(
                am.getStreamVolume(AudioManager.STREAM_MUSIC),
                max, leftover, parked
            )
        ) {
            clearIndex(context)
            return
        }
        val restored = runCatching {
            am.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                leftover.coerceIn(0, max), 0
            )
        }.isSuccess
        if (restored) clearIndex(context)
    }

    /** Tick del coordinador: si Kevin mueve el volumen
     *  sonando, el índice sale del aparcado en la
     *  dirección que pulsó; ese paso se traslada en dB
     *  reales de la salida calibrada y se vuelve a
     *  aparcar. Subir y bajar cuentan igual: al apagar
     *  el EQ se restaura lo último que Kevin pidió. */
    fun pollVolumeKeys(context: Context): Boolean {
        if (!active) return false
        val am = context.getSystemService(AudioManager::class.java)
            ?: return false
        val device = currentDevice(am)
        val outputChanged = keyOf(device) != deviceKey
        val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (current == parkedIndex) {
            // El aparcado pegó en esta salida.
            parkVerified = true
            parkFailures = 0
            // Cambio de salida sonando: otra curva y otro
            // significado del índice guardado; se
            // recalibra y se reaplica el aparcado que
            // toque en la salida nueva.
            if (outputChanged) {
                recalibrate(context, am, device)
                // Salida nueva: el aparcado tiene que
                // demostrar que pega también ahí.
                parkVerified = false
                parkFailures = 0
                saveState(context)
                if (am.getStreamVolume(
                        AudioManager.STREAM_MUSIC
                    ) != parkedIndex
                ) {
                    runCatching {
                        am.setStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            parkedIndex, 0
                        )
                    }
                }
                return true
            }
            return false
        }
        // El paso se mide desde donde estaba aparcado
        // cuando Kevin pulsó, aunque la salida nueva
        // aparque en otro índice.
        val pressedFrom = parkedIndex
        if (outputChanged) {
            // Movió el volumen justo al cambiar de
            // salida: primero la curva nueva manda sobre
            // el índice guardado, luego se traslada el
            // paso en dB de la salida nueva. El aparcado
            // aún no ha demostrado pegar en esta salida.
            recalibrate(context, am, device)
            parkVerified = false
            parkFailures = 0
        }
        val state = DvcRules.translateVolumeChange(
            savedIndex, current, pressedFrom, maxIndex,
            curve, intendedDbState, parkVerified, parkFailures
        )
        when (state.move) {
            DvcMove.PARK_FAILED -> {
                // Aparcar no pega aquí: fuera DVC, EQ
                // intacto y volumen exactamente el del
                // sistema. Sin corrupción del guardado.
                disengageParkFailed(context, device)
                return true
            }
            DvcMove.PARK_RETRY -> {
                // Sigue en el índice de Kevin: el
                // aparcado no pegó (o aún no). Un
                // reintento sin tocar guardado ni
                // atenuación; si tampoco pega, el
                // siguiente tick desengancha.
                parkFailures++
                runCatching {
                    am.setStreamVolume(
                        AudioManager.STREAM_MUSIC, parkedIndex, 0
                    )
                }
                publishAttenuation()
                return true
            }
            DvcMove.REBASELINE -> {
                // Caída grande a otro índice (slider,
                // perilla del DAC, reseteo): la pedida
                // pasa a ser ese índice y se reaplica el
                // aparcado, que debe demostrar que pega.
                applyState(state)
                parkVerified = false
                parkFailures = 0
            }
            else -> applyState(state)
        }
        saveState(context)
        runCatching {
            am.setStreamVolume(
                AudioManager.STREAM_MUSIC, parkedIndex, 0
            )
        }
        usbAbsolute = DvcRules.isUsbOutput(deviceType)
        publishAttenuation()
        return true
    }
}
