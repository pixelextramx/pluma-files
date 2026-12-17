package com.plumafiles.app

/**
 * Política pura de la cola de miniaturas (v1.1.1): sin
 * Android, para poder probarla en JVM.
 *
 * El problema que corrige: antes cada celda visible al
 * desplazar encolaba su decodificación en un pool FIFO sin
 * límite ni cancelación. Al desplazar rápido se acumulaban
 * cientos de trabajos de celdas ya fuera de pantalla y las
 * celdas visibles al parar quedaban al final de la cola:
 * miniatura genérica durante segundos.
 *
 * Ahora la cola es LIFO (lo último pedido, que es lo que se
 * está viendo, va primero), deduplica por clave (la misma
 * miniatura no se decodifica dos veces a la vez) y tiene un
 * tope de pendientes: al pasarlo salen los pedidos más
 * viejos, que son los que ya quedaron fuera de pantalla.
 * Quien ejecuta además comprueba antes de decodificar que
 * alguna celda siga esperando esa clave; si no, lo salta.
 */
class ThumbRequestQueue(private val maxPending: Int) {

    // Frente = siguiente en ejecutarse (el pedido más nuevo).
    private val order = ArrayDeque<String>()
    private val present = HashSet<String>()

    val size: Int get() = order.size

    fun contains(key: String): Boolean = key in present

    /**
     * Apunta [key] al frente. Devuelve las claves viejas que
     * salieron por el tope (para que el llamador las olvide),
     * o lista vacía si [key] ya estaba apuntada (dedup: no
     * se mueve de sitio, su trabajo ya está en marcha o en
     * espera) o si no salió ninguna.
     */
    fun offer(key: String): List<String> {
        if (key in present) return emptyList()
        order.addFirst(key)
        present.add(key)
        val dropped = mutableListOf<String>()
        while (order.size > maxPending) {
            val old = order.removeLast()
            present.remove(old)
            dropped.add(old)
        }
        return dropped
    }

    /** Saca la siguiente clave (la más nueva) o null si no hay. */
    fun poll(): String? {
        val key = order.removeFirstOrNull() ?: return null
        present.remove(key)
        return key
    }

    fun remove(key: String) {
        if (present.remove(key)) order.remove(key)
    }
}

object ThumbPolicy {

    /** Trabajos esperando como máximo; el resto se descarta. */
    const val MAX_PENDING = 48

    /** Decodificaciones a la vez (el pool de la actividad). */
    const val MAX_RUNNING = 3

    /**
     * Tras un fallo (archivo corrupto o formato sin
     * miniatura) no se reintenta hasta pasado este tiempo:
     * sin esto, cada celda reciclada reencolaba el mismo
     * fallo y tapaba la cola de las miniaturas buenas. La
     * clave lleva fecha y tamaño, así que un archivo que
     * cambia genera clave nueva y no espera.
     */
    const val FAILURE_TTL_MS = 30_000L

    fun failureStillFresh(failedAtMs: Long?, nowMs: Long): Boolean =
        failedAtMs != null && nowMs - failedAtMs in 0 until FAILURE_TTL_MS

    /**
     * Factor de muestreo (potencia de 2) para decodificar una
     * imagen de [width]x[height] como miniatura de unos
     * [targetPx] px: baja mientras ambos lados sigan por
     * encima del objetivo y, en panorámicas extremas, sigue
     * bajando mientras los píxeles decodificados pasen de un
     * presupuesto de (3*objetivo)^2, para no decodificar un
     * bitmap de decenas de MB que además expulsaría toda la
     * caché. Devuelve 1 si no hay nada que muestrear.
     */
    fun sampleSize(width: Int, height: Int, targetPx: Int): Int {
        if (width <= 0 || height <= 0 || targetPx <= 0) return 1
        val budget = targetPx.toLong() * targetPx * 9L
        var sample = 1
        while (sample < 64) {
            val nextW = width / (sample * 2)
            val nextH = height / (sample * 2)
            val curPixels =
                (width / sample).toLong() * (height / sample)
            when {
                nextW >= targetPx && nextH >= targetPx ->
                    sample *= 2
                curPixels > budget &&
                    maxOf(nextW, nextH) >= targetPx / 2 ->
                    sample *= 2
                else -> return sample
            }
        }
        return sample
    }
}
