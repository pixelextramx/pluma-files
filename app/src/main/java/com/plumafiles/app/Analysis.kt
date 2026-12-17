package com.plumafiles.app

import java.io.File
import java.util.Locale

/**
 * Lógica pura de Duplicados y Mapa de espacio (v0.3.5).
 * El motor Rust encuentra y mide; aquí solo se decide cómo se
 * presenta y cómo se protege la selección, para poder probarlo
 * en JVM sin teléfono.
 */

data class DuplicateUiGroup(
    val sizeBytes: Long,
    val files: List<Item>
) {
    val recoverableBytes: Long
        get() = if (files.size > 1) sizeBytes * (files.size - 1) else 0L
}

/** Carpeta de una copia, relativa al almacenamiento (sin la
 *  ruta completa del sistema): «DCIM/Camera», «Download» o
 *  «Interno» si vive en la raíz. */
fun duplicateFolderLabel(path: String, rootPath: String): String {
    val parent = File(path).parent ?: return "Interno"
    val relative = parent.removePrefix(rootPath).trim('/')
    return relative.ifEmpty { "Interno" }
}

/** Espacio que se recuperaría borrando solo lo marcado. */
fun duplicateSelectedBytes(
    groups: List<DuplicateUiGroup>, selected: Set<String>
): Long = groups.sumOf { group ->
    group.files.count { it.path in selected } * group.sizeBytes
}

/** Grupos donde el usuario marcó TODAS las copias. */
fun duplicateGroupsFullySelected(
    groups: List<DuplicateUiGroup>, selected: Set<String>
): List<DuplicateUiGroup> = groups.filter { group ->
    group.files.isNotEmpty() && group.files.all { it.path in selected }
}

/** ¿Marcar [path] dejaría su grupo sin ninguna copia? */
fun duplicateWouldSelectAll(
    group: DuplicateUiGroup, selected: Set<String>, path: String
): Boolean = path !in selected &&
    group.files.all { it.path == path || it.path in selected }

/** Quita rutas ya movidas a la papelera y descarta grupos que
 *  quedaron con una sola copia (ya no son duplicados). */
fun duplicateGroupsWithout(
    groups: List<DuplicateUiGroup>, removed: Set<String>
): List<DuplicateUiGroup> = groups.mapNotNull { group ->
    val files = group.files.filter { it.path !in removed }
    if (files.size > 1) group.copy(files = files) else null
}

/** Porcentaje de una entrada del mapa, en texto español. */
fun spacePercentText(sizeBytes: Long, totalBytes: Long): String {
    if (totalBytes <= 0 || sizeBytes <= 0) return "0 %"
    val percent = sizeBytes * 100.0 / totalBytes
    return when {
        percent < 0.1 -> "<0.1 %"
        percent < 10 -> String.format(Locale("es", "MX"), "%.1f %%", percent)
        else -> String.format(Locale("es", "MX"), "%.0f %%", percent)
    }
}

/** Fracción 0..1 para la barra proporcional del mapa. */
fun spaceFraction(sizeBytes: Long, totalBytes: Long): Float =
    if (totalBytes <= 0) 0f
    else (sizeBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
