package com.plumafiles.app

import java.util.Locale

/**
 * Reglas de la búsqueda en línea (v0.3.26): se escribe
 * directo en el recuadro de la pantalla, sin diálogo aparte,
 * con resultados en vivo debajo. Pieza pura para probarla
 * en JVM; la pantalla vive en MainActivity.
 */
object InlineSearchRules {
    /** Espera tras la última tecla antes de buscar. */
    const val DEBOUNCE_MS = 250L

    /** En Inicio la casilla va marcada (no hay lista propia);
     *  en carpeta/categoría y demás, desmarcada: primero lo
     *  que el usuario está viendo, como hasta v0.3.25. */
    fun defaultEverywhere(isHome: Boolean): Boolean = isHome

    /** La casilla «Buscar en todo el teléfono» se ve al
     *  enfocar el recuadro o mientras haya texto. */
    fun checkboxVisible(focused: Boolean, query: String): Boolean =
        focused || query.isNotEmpty()

    /** Al pintar resultados se intercambia SOLO el cuerpo
     *  bajo el recuadro, sin render() completo (v0.3.30):
     *  reconstruir la pantalla destruía el campo enfocado
     *  y el teclado se cerraba a la segunda letra. Solo en
     *  sitio si hay hueco de cuerpo y es la misma pantalla. */
    fun swapBodyInPlace(hasBodySlot: Boolean, sameScreen: Boolean): Boolean =
        hasBodySlot && sameScreen

    /** Coincidencia por nombre, sin distinguir mayúsculas,
     *  igual que la búsqueda de siempre. */
    fun matches(name: String, query: String): Boolean {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return false
        return name.lowercase(Locale.US).contains(q)
    }
}

/**
 * Escaneo perezoso (v0.3.32, punto 11 de la auditoría): el
 * índice Rust de todo el almacenamiento solo se construye
 * cuando algo lo necesita de verdad —búsqueda en todo el
 * teléfono, Recientes o Archivos grandes— o cuando el usuario
 * arrastra para actualizar. Entrar a Inicio, a una
 * categoría o a escuchar música ya no dispara el escaneo
 * completo: los conteos y las listas de categoría salen de
 * MediaStore y la auto-actualización sigue igual. Una vez
 * pedido el índice, se mantiene al día como siempre.
 * Reglas puras para probarlas en JVM.
 */
object ScanPolicy {
    /** Pantallas que salen del índice Rust sí o sí. */
    fun needsIndex(kindName: String): Boolean =
        kindName in setOf("RECENT", "LARGE", "SEARCH")

    /** Al volver a la app solo se escanea si el índice ya
     *  se había pedido, si la pantalla visible lo necesita
     *  o si hay una búsqueda global en curso. */
    fun shouldScanOnResume(
        hasCache: Boolean, wanted: Boolean,
        topNeedsIndex: Boolean, globalSearchActive: Boolean
    ): Boolean = !hasCache &&
        (wanted || topNeedsIndex || globalSearchActive)

    /** El re-escaneo automático por cambios en MediaStore
     *  solo corre si el índice ya existe o ya se pidió;
     *  si nunca se necesitó, no se crea por un cambio. */
    fun shouldAutoRescan(wanted: Boolean, hasCache: Boolean): Boolean =
        wanted || hasCache

    /** Invalidar tras copiar/mover/borrar solo re-escanea
     *  si el índice estaba en uso; si nunca se construyó,
     *  no hay nada que invalidar ni que escanear. */
    fun invalidateStartsScan(
        wanted: Boolean, hasCache: Boolean
    ): Boolean = wanted || hasCache
}
