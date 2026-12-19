package com.plumafiles.app

import kotlin.math.pow

/**
 * Ganancia directa tipo DVC (v1.1.4,
 * pedido por Kevin comparando con Poweramp): mientras
 * suena música con el EQ encendido, el volumen del
 * sistema sube al máximo y la atenuación que Kevin
 * tenía puesta se aplica en el sink float, después del
 * EQ. Así el preamp/graves empujan usando el margen
 * que esa atenuación deja libre, sin que el limitador
 * aplaste la subida a 0 dBFS antes de atenuar.
 *
 * Reglas puras, probables en JVM; el control del
 * volumen del sistema vive en DvcGain.
 */
object DvcRules {
    /** Margen máximo que se le pasa al EQ, en dB. */
    // Parejo con la atenuación real hasta 30 dB
    // (v1.1.4): toparlo a 18 dejaba volumen
    // sobre la mesa escuchando a volumen bajo.
    const val MAX_HEADROOM_DB = 30f

    /** Atenuación lineal desde dB (negativos). */
    fun attenuationLinear(attenuationDb: Float): Float =
        if (attenuationDb.isFinite()) {
            10f.pow(attenuationDb.coerceIn(-60f, 0f) / 20f)
        } else {
            1f
        }

    /** Margen útil para el EQ: la atenuación disponible,
     *  recortada al máximo seguro. */
    fun headroomDb(attenuationDb: Float): Float =
        if (attenuationDb.isFinite()) {
            (-attenuationDb).coerceIn(0f, MAX_HEADROOM_DB)
        } else {
            0f
        }

    // ---- Preamp extendido (v1.1.4) ----
    // Kevin en v1.1.4: preamp +12 y el limitador «sin
    // reducción ahora» — hay rango. El deslizador llega
    // a +18 dB, pero el extra sobre +12 solo se aplica
    // en la medida del margen DVC: efectivo máximo =
    // 12 + margen (tope +18). Así la relación
    // preamp/techo nunca es peor que el +12 sin margen
    // de v1.1.4 (sin distorsión nueva a volumen alto) y
    // con 6 dB o más de margen se usa el +18 entero.
    // Rust aplica el mismo recorte en EqParams, que es
    // donde manda el audio; esto es para la pantalla.
    const val PREAMP_BASE_MAX_DB = 12f
    const val PREAMP_MAX_DB = 18f

    fun effectivePreampDb(
        requestedDb: Float,
        headroomDb: Float
    ): Float {
        if (!requestedDb.isFinite()) return 0f
        // Solo hacia arriba: 0..+18, sin negativos.
        val requested = requestedDb.coerceIn(0f, PREAMP_MAX_DB)
        if (requested <= PREAMP_BASE_MAX_DB) return requested
        val margin = if (headroomDb.isFinite()) {
            headroomDb.coerceIn(0f, MAX_HEADROOM_DB)
        } else {
            0f
        }
        val cap = minOf(
            PREAMP_MAX_DB, PREAMP_BASE_MAX_DB + margin
        )
        return minOf(requested, cap)
    }

    /** Si Kevin baja el volumen con DVC activo, el
     *  sistema baja desde el máximo: ese paso se aplica
     *  sobre el índice guardado. Subir desde el máximo
     *  no se detecta (limitación v1.1.4, dicha de frente). */
    fun adjustedSavedIndex(
        savedIndex: Int,
        currentIndex: Int,
        maxIndex: Int
    ): Int {
        if (maxIndex <= 0) return savedIndex
        val step = currentIndex - maxIndex
        return (savedIndex + step).coerceIn(0, maxIndex)
    }

    /** Tipo de salida que manda para la curva de volumen
     *  (v1.1.4): antes siempre se usaba la curva del
     *  altavoz, y con Bluetooth/cable el margen calculado
     *  no era el real. Prioridad como el indicador de
     *  salida: Bluetooth y cable ganan al altavoz. */
    fun chooseDeviceType(
        availableTypes: List<Int>,
        priorityTypes: List<Int>,
        fallbackType: Int
    ): Int = priorityTypes.firstOrNull { it in availableTypes }
        ?: fallbackType

    /**
     * Resto de una muerte anterior: solo se restaura si
     * el volumen sigue donde DVC lo aparcó (nadie más
     * lo movió; v1.1.4 aparca un paso bajo el máximo
     * para detectar también la tecla de subir); si
     * Kevin ya lo ajustó, se respeta su ajuste y el
     * resto se descarta.
     */
    fun shouldRestoreLeftover(
        currentIndex: Int,
        maxIndex: Int,
        leftoverIndex: Int,
        parkedIndex: Int = maxIndex
    ): Boolean = maxIndex > 0 && leftoverIndex in 0..maxIndex &&
        parkedIndex in 0..maxIndex &&
        currentIndex == parkedIndex

    /** Solo hay DVC si hay margen que ganar: volumen
     *  puesto por debajo del máximo y por encima de 0. */
    fun shouldEngage(index: Int, maxIndex: Int): Boolean =
        maxIndex > 0 && index in 1 until maxIndex

    // ---- Calibración por salida (v1.1.4) ----
    // Curva índice -> dB relativos al máximo, medida con
    // getStreamVolumeDb por tipo de salida y guardada por
    // identidad de dispositivo. La aproximación 40*log10
    // se queda solo como respaldo si el teléfono no da
    // una curva útil: subestimaba el margen real y el EQ
    // dejaba volumen sobre la mesa.

    /** Piso de la curva en dB: más abajo es silencio. */
    const val MIN_CURVE_DB = -60f

    // Espejo de AudioDeviceInfo (valores ABI estables de
    // Android); el modelo sigue puro, sin importar
    // android.* para poder probarse en JVM.
    const val TYPE_USB_DEVICE = 11
    const val TYPE_USB_ACCESSORY = 12
    const val TYPE_USB_HEADSET = 22

    /** Salida USB (DAC, audífonos USB, accesorio). */
    fun isUsbOutput(deviceType: Int): Boolean =
        deviceType == TYPE_USB_DEVICE ||
            deviceType == TYPE_USB_ACCESSORY ||
            deviceType == TYPE_USB_HEADSET

    /**
     * Clave de prefs de la calibración de una salida:
     * tipo + nombre de producto + dirección si Android
     * los da sin permisos nuevos (en USB la dirección
     * suele venir vacía y manda el nombre; en Bluetooth
     * puede venir redactada y manda el tipo). El nombre
     * no se guarda en claro: la clave es su hash FNV-1a.
     * Sin nombre ni dirección, la calibración es por
     * tipo de salida, que es lo que la curva de Android
     * realmente distingue.
     */
    fun calibrationKey(
        deviceType: Int,
        productName: String?,
        address: String?
    ): String {
        fun norm(s: String?): String = s.orEmpty()
            .lowercase()
            .filter { it.isLetterOrDigit() || it == ' ' }
            .trim()
            .replace(Regex(" +"), " ")
        val identity = "$deviceType|${norm(productName)}" +
            "|${norm(address)}"
        var hash = -375076303 // FNV-1a 32, offset basis
        for (c in identity) {
            hash = hash xor c.code
            hash *= 16777619 // FNV prime
        }
        return "dvc_cal_" +
            (hash.toLong() and 0xFFFFFFFFL)
                .toString(16).padStart(8, '0')
    }

    /**
     * Deja una curva medida lista para usar: dB
     * relativos al índice máximo (el máximo queda en
     * 0 dB), recortada a [MIN_CURVE_DB, 0] y monótona
     * no decreciente. Devuelve null si no sirve: tamaño
     * distinto de maxIndex+1, máximo no finito, NaN, o
     * curva plana (algunas salidas con volumen absoluto
     * reportan lo mismo en todo índice; eso no es una
     * curva y se cae a la aproximación). El -infinito
     * del índice 0 (mute) se tolera como piso.
     */
    fun sanitizeCurve(
        rawDb: List<Float>,
        maxIndex: Int
    ): List<Float>? {
        if (maxIndex < 1 || rawDb.size != maxIndex + 1) {
            return null
        }
        val ref = rawDb[maxIndex]
        if (!ref.isFinite()) return null
        val rel = FloatArray(maxIndex + 1)
        for (i in 0..maxIndex) {
            val v = rawDb[i]
            rel[i] = when {
                v.isNaN() -> return null
                v == Float.NEGATIVE_INFINITY -> MIN_CURVE_DB
                !v.isFinite() -> return null
                else -> (v - ref).coerceIn(MIN_CURVE_DB, 0f)
            }
        }
        rel[maxIndex] = 0f
        for (i in 1..maxIndex) {
            if (rel[i] < rel[i - 1]) rel[i] = rel[i - 1]
        }
        // Plana: menos de 1 dB de recorrido total no
        // distingue índices, no es calibración.
        if (-rel[0] < 1f) return null
        return rel.toList()
    }

    /** Curva a texto para prefs: "1|max|db,db,...". */
    fun encodeCurve(
        curve: List<Float>,
        maxIndex: Int
    ): String? {
        if (curve.size != maxIndex + 1) return null
        val body = curve.joinToString(",") {
            String.format(
                java.util.Locale.US, "%.2f", it
            )
        }
        return "1|$maxIndex|$body"
    }

    /**
     * Curva guardada, o null si no hay, está corrupta o
     * el máximo cambió desde que se guardó (otra salida
     * u otro teléfono: la calibración se invalida y se
     * vuelve a medir).
     */
    fun decodeCurve(
        encoded: String?,
        maxIndex: Int
    ): List<Float>? {
        val parts = encoded?.split("|") ?: return null
        if (parts.size != 3 || parts[0] != "1") return null
        if (parts[1].toIntOrNull() != maxIndex) return null
        val values = parts[2].split(",")
            .map { it.toFloatOrNull() ?: return null }
        return sanitizeCurve(values, maxIndex)
    }

    /** dB relativos de un índice según la curva, o null
     *  si la curva no aplica a este máximo. */
    fun curveDbAt(
        curve: List<Float>?,
        index: Int,
        maxIndex: Int
    ): Float? {
        if (curve == null || curve.size != maxIndex + 1) {
            return null
        }
        return curve[index.coerceIn(0, maxIndex)]
    }

    /** Aproximación vieja, solo respaldo sin curva.
     *  Índice 0 es mute: piso, no 0 dB (antes devolvía
     *  0 y bajar a mute sin curva sonaba a todo). */
    fun approxAttenuationDb(index: Int, maxIndex: Int): Float =
        when {
            maxIndex <= 0 || index >= maxIndex -> 0f
            index <= 0 -> MIN_CURVE_DB
            else -> (40f * kotlin.math.log10(
                index.toFloat() / maxIndex
            )).coerceIn(MIN_CURVE_DB, 0f)
        }

    /** dB relativos de un índice: curva calibrada si
     *  hay, aproximación si no. */
    fun indexDb(
        curve: List<Float>?,
        index: Int,
        maxIndex: Int
    ): Float = curveDbAt(curve, index, maxIndex)
        ?: approxAttenuationDb(index, maxIndex)

    /**
     * Dónde se aparca el volumen del sistema mientras
     * DVC manda (v1.1.4, causa raíz de «sin EQ suena muy
     * baja»): un paso bajo el máximo, no al máximo.
     * Aparcado al máximo, bajar se detectaba pero subir
     * no (el índice ya no se mueve): trinquete
     * asimétrico, el índice guardado quedaba viejo y
     * bajo, y al apagar el EQ se restauraba ese índice
     * sin los boosts del EQ. Un paso abajo ambas teclas
     * mueven el índice y se trasladan en dB reales; la
     * atenuación digital compensa ese paso exacto, así
     * que la sonoridad y el margen del EQ no cambian.
     * Solo cuando Kevin pide más que el paso aparcado
     * se aparca al máximo (ahí subir ya no hace falta
     * detectarlo: restaurar es el máximo mismo).
     */
    fun parkedIndexFor(
        intendedDb: Float,
        curve: List<Float>?,
        maxIndex: Int
    ): Int {
        if (maxIndex < 2) return maxIndex.coerceAtLeast(0)
        val parkedDb = indexDb(curve, maxIndex - 1, maxIndex)
        return if (intendedDb > parkedDb) {
            maxIndex
        } else {
            maxIndex - 1
        }
    }

    /**
     * Atenuación digital en dB para una sonoridad
     * pedida con el sistema aparcado donde esté:
     * pedida menos lo que ya atenúa el sistema. Nunca
     * positiva (nada de ganancia digital tras el EQ
     * que recorte en el DAC): el aparcado se elige
     * para que siempre salga <= 0.
     */
    fun attenuationDbFor(
        intendedDb: Float,
        parkedIndex: Int,
        curve: List<Float>?,
        maxIndex: Int
    ): Float = (intendedDb -
        indexDb(curve, parkedIndex, maxIndex))
        .coerceIn(MIN_CURVE_DB, 0f)

    /** Aplica un cambio de volumen en dB sobre la
     *  atenuación vigente, sin pasar de 0 ni del piso
     *  de la curva. Permite pasos fraccionarios: si
     *  arriba un índice vale 1.5 dB y abajo vale 3 dB,
     *  la atenuación se mueve 1.5 dB exactos aunque el
     *  índice guardado no cambie todavía. */
    fun applyVolumeDeltaDb(
        attenuationDb: Float,
        deltaDb: Float,
        floorDb: Float
    ): Float {
        if (!attenuationDb.isFinite() ||
            !deltaDb.isFinite()
        ) {
            return attenuationDb
        }
        return (attenuationDb + deltaDb)
            .coerceIn(floorDb.coerceAtMost(0f), 0f)
    }

    /** Índice cuya curva queda más cerca de un dB dado
     *  (para restaurar al pausar). Empate: el de abajo,
     *  nunca más fuerte de lo que Kevin pidió. */
    fun nearestIndexForDb(
        curve: List<Float>,
        targetDb: Float
    ): Int {
        var best = 0
        var bestDiff = Float.MAX_VALUE
        for (i in curve.indices) {
            val diff = kotlin.math.abs(curve[i] - targetDb)
            if (diff < bestDiff) {
                bestDiff = diff
                best = i
            }
        }
        return best
    }

    /**
     * Qué significa que el índice haya salido del
     * aparcado (v1.1.4, bug «al activar EQ por
     * milisegundos lo aplica y después baja normal»):
     * si aparcar no pegó en la salida (DAC USB con
     * volumen absoluto que revierte el índice, p. ej.),
     * el poll veía current == índice guardado, muy
     * lejos del aparcado, y trasladar esa «caída» como
     * si Kevin hubiera bajado el volumen corrompía el
     * guardado hacia abajo cada 200 ms: la atenuación
     * se comía el empuje del EQ y al apagarlo se
     * restauraba el índice corrupto («sin EQ suena muy
     * baja»). Hay que distinguir:
     * - paso chico (±1/±2 desde el aparcado): tecla de
     *   Kevin, se traslada en dB;
     * - caída grande a otro índice: salto de slider,
     *   perilla del DAC o reseteo del sistema; la
     *   sonoridad pedida pasa a ser ese índice
     *   (re-baseline), sin aplicar el delta sobre el
     *   guardado viejo;
     * - sigue en el índice guardado sin haber visto el
     *   aparcado pegar: aparcar no pegó. Se reintenta
     *   una vez y, si tampoco, DVC se desengancha con
     *   atenuación 1 (el EQ sigue aplicado, con su
     *   limitador normal) en vez de atenuar sobre un
     *   sistema que nunca subió.
     */
    fun classifyVolumeMove(
        currentIndex: Int,
        parkedIndex: Int,
        savedIndex: Int,
        parkVerified: Boolean,
        parkFailures: Int
    ): DvcMove = when {
        currentIndex == parkedIndex -> DvcMove.NONE
        !parkVerified && currentIndex == savedIndex ->
            if (parkFailures >= 1) {
                DvcMove.PARK_FAILED
            } else {
                DvcMove.PARK_RETRY
            }
        kotlin.math.abs(currentIndex - parkedIndex) <= 2 ->
            DvcMove.USER_STEP
        else -> DvcMove.REBASELINE
    }

    /**
     * Traslada un cambio de volumen sonando según su
     * clase (ver classifyVolumeMove). Paso chico: cada
     * pulsación vale el paso en dB reales de la curva
     * al nivel que Kevin está escuchando (el siguiente
     * valor de la curva hacia arriba o abajo), no el
     * paso de arriba del todo: arriba un índice puede
     * valer 1.5 dB y a su nivel 2.5 dB, y medir arriba
     * haría que subir y bajar no se cancelaran. Así
     * bajar y volver a subir regresa exacto, sin
     * trinquete, y la tecla se siente como sin DVC.
     * Caída grande: re-baseline al índice actual.
     * Aparcado que no pegó: estado intacto, jamás se
     * corrompe.
     */
    fun translateVolumeChange(
        savedIndex: Int,
        currentIndex: Int,
        parkedIndex: Int,
        maxIndex: Int,
        curve: List<Float>?,
        intendedDb: Float,
        parkVerified: Boolean = true,
        parkFailures: Int = 0
    ): DvcVolumeState {
        val move = classifyVolumeMove(
            currentIndex, parkedIndex, savedIndex,
            parkVerified, parkFailures
        )
        return when (move) {
            DvcMove.NONE, DvcMove.PARK_RETRY,
            DvcMove.PARK_FAILED -> DvcVolumeState(
                savedIndex = savedIndex,
                intendedDb = intendedDb,
                parkedIndex = parkedIndex,
                attenuationDb = attenuationDbFor(
                    intendedDb, parkedIndex, curve, maxIndex
                ),
                move = move
            )
            DvcMove.REBASELINE ->
                stateForSavedIndex(currentIndex, maxIndex, curve)
                    .copy(move = move)
            DvcMove.USER_STEP -> {
                val steps = currentIndex - parkedIndex
                val values = (0..maxIndex).map {
                    indexDb(curve, it, maxIndex)
                }
                var newIntended = intendedDb
                repeat(kotlin.math.abs(steps)) {
                    newIntended = if (steps > 0) {
                        values.firstOrNull {
                            it > newIntended + 0.001f
                        } ?: 0f
                    } else {
                        values.lastOrNull {
                            it < newIntended - 0.001f
                        } ?: values.first()
                    }
                }
                val newSaved = if (curve != null) {
                    nearestIndexForDb(curve, newIntended)
                } else {
                    (savedIndex + steps).coerceIn(0, maxIndex)
                }
                val newParked = parkedIndexFor(
                    newIntended, curve, maxIndex
                )
                DvcVolumeState(
                    savedIndex = newSaved,
                    intendedDb = newIntended,
                    parkedIndex = newParked,
                    attenuationDb = attenuationDbFor(
                        newIntended, newParked, curve, maxIndex
                    ),
                    move = move
                )
            }
        }
    }

    /** Estado completo al arrancar o cambiar de salida:
     *  sonoridad pedida = la del índice guardado en
     *  esta salida, aparcado y atenuación derivados. */
    fun stateForSavedIndex(
        savedIndex: Int,
        maxIndex: Int,
        curve: List<Float>?
    ): DvcVolumeState {
        val intended = indexDb(curve, savedIndex, maxIndex)
        val parked = parkedIndexFor(intended, curve, maxIndex)
        return DvcVolumeState(
            savedIndex = savedIndex,
            intendedDb = intended,
            parkedIndex = parked,
            attenuationDb = attenuationDbFor(
                intended, parked, curve, maxIndex
            )
        )
    }
}

/**
 * Estado de volumen DVC: índice que Kevin tenía (para
 * restaurar), sonoridad pedida en dB relativos al
 * máximo (puede ir entre índices), dónde está aparcado
 * el sistema y atenuación digital resultante (<= 0).
 * Garantía al apagar EQ: se restaura savedIndex con
 * atenuación 1, o sea exactamente el volumen del
 * sistema que Kevin pidió con las teclas, ni un paso
 * menos por el trinquete de antes.
 */
data class DvcVolumeState(
    val savedIndex: Int,
    val intendedDb: Float,
    val parkedIndex: Int,
    val attenuationDb: Float,
    val move: DvcMove = DvcMove.NONE
)

/** Clase de movimiento de volumen visto en el poll. */
enum class DvcMove {
    NONE, USER_STEP, REBASELINE, PARK_RETRY, PARK_FAILED
}
