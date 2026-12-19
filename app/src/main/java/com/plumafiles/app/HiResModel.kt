package com.plumafiles.app

/** Reglas puras de salida hi-res (v1.1.4): pedir ruta
 * directa solo con PCM float sobre 48 kHz; Android y el
 * dispositivo deciden si la conceden. */
object HiResRules {
    fun shouldRequest(sampleRate: Int, encoding: Int, tunneling: Boolean, offload: Boolean): Boolean =
        sampleRate > 48_000 && encoding == 4 && !tunneling && !offload

    fun label(sampleRate: Int, directProfile: Boolean, fallback: Boolean): String = when {
        fallback -> "hi-res no concedido"
        directProfile -> "hi-res directo"
        sampleRate > 48_000 -> "hi-res pedido"
        else -> "salida estándar"
    }

    /**
     * Beta8 (Kevin): sobre el dispositivo en el
     * reproductor, «Salida: estándar» o «Salida: Hi-res»,
     * sin más detalle. Hi-res solo si la ruta directa se
     * pidió/concedió; no concedido cuenta estándar.
     */
    fun outputKindIsHiRes(label: String?): Boolean =
        label != null && label.startsWith("hi-res") &&
            !label.contains("no concedido")
}

object HiResState {
    @Volatile var label: String? = null
}
