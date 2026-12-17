package com.plumafiles.app

/**
 * Indicador de salida de audio (v0.3.40, pedido de
 * el usuario): qué dispositivo está reproduciendo, bajo el
 * botón Ecualizador. Reglas puras sin Android: la
 * pantalla traduce AudioDeviceInfo a estos tipos y aquí
 * se elige el que manda y su texto. Sin permisos nuevos:
 * si Android no da el nombre Bluetooth (permiso), el
 * texto es solo «Bluetooth».
 */
object AudioOutputRules {

    enum class Kind { BLUETOOTH, WIRED, USB, HDMI, SPEAKER, OTHER }

    data class Device(val kind: Kind, val name: String?)

    data class Output(val kind: Kind, val label: String)

    /** Prioridad de salida de música: Bluetooth y cable
     *  ganan al altavoz, que siempre está en la lista. */
    fun choose(devices: List<Device>): Output {
        val order = listOf(
            Kind.BLUETOOTH, Kind.WIRED, Kind.USB,
            Kind.HDMI, Kind.OTHER, Kind.SPEAKER
        )
        val device = order.firstNotNullOfOrNull { kind ->
            devices.firstOrNull { it.kind == kind }
        } ?: return Output(Kind.SPEAKER, "Altavoz del teléfono")
        val name = device.name?.trim()?.takeIf { it.isNotEmpty() }
        val label = when (device.kind) {
            Kind.BLUETOOTH ->
                if (name != null) "Bluetooth · $name" else "Bluetooth"
            Kind.WIRED -> "Audífonos con cable"
            Kind.USB ->
                if (name != null) "USB · $name" else "Audífonos USB"
            Kind.HDMI -> "HDMI"
            Kind.SPEAKER -> "Altavoz del teléfono"
            Kind.OTHER -> name ?: "Salida de audio"
        }
        return Output(device.kind, label)
    }
}
