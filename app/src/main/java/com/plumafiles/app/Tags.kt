package com.plumafiles.app

import android.app.Activity
import android.content.Context

/**
 * Etiquetas de colores (v1.0.6): marcar archivos y carpetas
 * con un color para encontrarlos desde Inicio, como los
 * favoritos pero por color. Se guardan en las preferencias
 * «pluma» (ruta → color), sobreviven cierres y
 * actualizaciones encima, y viajan en el respaldo
 * exportable. Sin permisos nuevos ni archivos tocados: es
 * solo una marca, igual que el favorito.
 *
 * La lógica pura (colores válidos, remapear al renombrar o
 * mover, limpiar al borrar para siempre) vive aquí sin
 * Android para probarla en JVM; el estado en memoria y las
 * pantallas viven en MainActivity/FileActions/HomeScreens.
 */
data class TagColor(val id: String, val label: String, val argb: Int)

val TAG_COLORS = listOf(
    TagColor("rojo", "Rojo", 0xFFEF4444.toInt()),
    TagColor("naranja", "Naranja", 0xFFF97316.toInt()),
    TagColor("amarillo", "Amarillo", 0xFFEAB308.toInt()),
    TagColor("verde", "Verde", 0xFF22C55E.toInt()),
    TagColor("azul", "Azul", 0xFF3B82F6.toInt()),
    TagColor("morado", "Morado", 0xFFA855F7.toInt())
)

object TagRules {
    fun color(id: String?): TagColor? =
        TAG_COLORS.firstOrNull { it.id == id }

    fun isValid(id: String?): Boolean = color(id) != null

    /** Solo marcas sanas: ruta no vacía y color de los seis.
     *  Lo demás (respaldo tocado a mano, color de otra
     *  versión) se descarta sin tumbar la importación. */
    fun sanitize(tags: Map<String, String>): Map<String, String> =
        tags.filter { (path, id) ->
            path.isNotEmpty() && path.length < 4096 && isValid(id)
        }

    /** Cuántos hay de cada color, en el orden de TAG_COLORS. */
    fun counts(tags: Map<String, String>): Map<String, Int> {
        val result = TAG_COLORS.associate { it.id to 0 }.toMutableMap()
        tags.values.forEach { id ->
            result[id]?.let { result[id] = it + 1 }
        }
        return result
    }

    fun pathsFor(tags: Map<String, String>, colorId: String): List<String> =
        tags.filterValues { it == colorId }.keys.sorted()

    /** Renombrar/mover desde la app conserva la etiqueta: la
     *  marca sigue a la ruta nueva, también dentro de una
     *  carpeta renombrada o movida. */
    fun remap(
        tags: Map<String, String>, oldPath: String, newPath: String
    ): Map<String, String> {
        if (oldPath == newPath) return tags
        return tags.mapKeys { (path, _) ->
            when {
                path == oldPath -> newPath
                path.startsWith("$oldPath/") ->
                    newPath + path.removePrefix(oldPath)
                else -> path
            }
        }
    }

    /** Borrar para siempre limpia la marca (y las de dentro
     *  si era carpeta). A la papelera NO se limpia: si se
     *  restaura, la etiqueta sigue ahí. */
    fun removePaths(
        tags: Map<String, String>, paths: Collection<String>
    ): Map<String, String> {
        if (paths.isEmpty()) return tags
        return tags.filterKeys { path ->
            paths.none { path == it || path.startsWith("$it/") }
        }
    }
}

/**
 * Guardado en preferencias «pluma»: un conjunto de cadenas
 * «color|ruta» (la ruta puede traer «|», solo se corta en el
 * primero). Mismo patrón que Favorites.
 */
object Tags {
    private const val KEY = "tags"

    fun load(activity: Activity): MutableMap<String, String> = try {
        val entries = activity
            .getSharedPreferences("pluma", Context.MODE_PRIVATE)
            .getStringSet(KEY, emptySet()) ?: emptySet()
        val result = mutableMapOf<String, String>()
        entries.forEach { entry ->
            val sep = entry.indexOf('|')
            if (sep > 0) {
                val id = entry.substring(0, sep)
                val path = entry.substring(sep + 1)
                if (TagRules.isValid(id) && path.isNotEmpty())
                    result[path] = id
            }
        }
        result
    } catch (e: Throwable) {
        mutableMapOf()
    }

    fun save(activity: Activity, tags: Map<String, String>) {
        try {
            activity.getSharedPreferences("pluma", Context.MODE_PRIVATE)
                .edit()
                .putStringSet(
                    KEY,
                    TagRules.sanitize(tags)
                        .map { (path, id) -> "$id|$path" }.toSet()
                )
                .apply()
        } catch (e: Throwable) {
            // Si guardar falla, la marca vive en memoria esta sesión.
        }
    }
}
