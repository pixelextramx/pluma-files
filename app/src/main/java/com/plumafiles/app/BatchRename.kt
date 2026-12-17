package com.plumafiles.app

import java.io.File
import java.util.Locale

/**
 * Renombrado en lote (v1.0.6): lógica pura del patrón, sin
 * Android ni Rust, para probarla en JVM. La hoja que la usa
 * vive en FileActions.kt y renombra con renameItem del motor.
 *
 * Patrón: texto base + numeración desde N. Si el texto trae
 * «{n}» ahí va el número («Foto {n}» → «Foto 1»); si no, el
 * número va al final con un espacio («Foto» → «Foto 1»). La
 * extensión se conserva tal cual (solo la última: «a.tar.gz»
 * queda «Foto 1.gz», como el renombrar de uno en uno) y las
 * carpetas no pierden su punto («Mis.fotos» es nombre entero).
 *
 * Nunca sobrescribe: si el nombre destino ya existe en esa
 * carpeta (o lo pide otro elemento del mismo lote) se le
 * pone « (1)», « (2)»… antes de la extensión. Los nombres
 * actuales de los demás elementos del lote cuentan como
 * ocupados aunque vayan a cambiar: así el resultado no
 * depende del orden en que se renombre. Si el destino es el
 * nombre que ya tiene, el elemento se salta (sin cambio).
 */
object BatchRename {

    data class Source(val path: String, val name: String, val isDir: Boolean)

    data class Planned(
        val source: Source,
        val newName: String,
        /** True si ya se llama así: no hay nada que renombrar. */
        val unchanged: Boolean
    )

    private val INVALID = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    /** Texto base limpio: fuera caracteres que un nombre de
     *  archivo no admite y espacios/puntos de los bordes.
     *  «{n}» se conserva para la numeración. */
    fun sanitizeBase(base: String): String =
        base.filter { it !in INVALID && it.code >= 0x20 }
            .trim().trim('.').trim()

    fun isValidBase(base: String): Boolean =
        sanitizeBase(base).replace("{n}", "").isNotBlank()

    /** Extensión con punto que se conserva («.jpg») o "". */
    fun extensionOf(name: String, isDir: Boolean): String {
        if (isDir) return ""
        val dot = name.lastIndexOf('.')
        // Sin punto, o punto inicial (oculto tipo .gitignore):
        // no hay extensión que conservar.
        return if (dot > 0) name.substring(dot) else ""
    }

    private fun stemFor(base: String, number: Int): String {
        val clean = sanitizeBase(base)
        return if (clean.contains("{n}"))
            clean.replace("{n}", number.toString()).trim()
        else "$clean $number"
    }

    /**
     * Plan completo en el orden dado (el visible en la lista).
     * [existingByParent] trae los nombres que ya hay en cada
     * carpeta destino; para la vista previa puede ser solo lo
     * visible y al ejecutar se pasa el listado real.
     */
    fun plan(
        sources: List<Source>,
        base: String,
        start: Int,
        existingByParent: Map<String, Set<String>> = emptyMap()
    ): List<Planned> {
        if (!isValidBase(base)) return emptyList()
        val first = start.coerceAtLeast(0)
        // Ocupados por carpeta, sin distinguir mayúsculas:
        // Android/Linux sí distingue, pero «Foto 1.jpg» y
        // «foto 1.jpg» conviviendo confunden; se evita.
        val taken = mutableMapOf<String, MutableSet<String>>()
        fun takenIn(parent: String): MutableSet<String> =
            taken.getOrPut(parent) {
                (existingByParent[parent] ?: emptySet())
                    .map { it.lowercase(Locale.US) }.toMutableSet()
            }
        return sources.mapIndexed { index, source ->
            val parent = File(source.path).parent ?: ""
            val ext = extensionOf(source.name, source.isDir)
            val stem = stemFor(base, first + index)
            val occupied = takenIn(parent)
            var candidate = stem + ext
            if (candidate != source.name) {
                var n = 1
                while (candidate.lowercase(Locale.US) in occupied) {
                    candidate = "$stem (${n++})$ext"
                }
            }
            occupied.add(candidate.lowercase(Locale.US))
            Planned(source, candidate, candidate == source.name)
        }
    }
}
