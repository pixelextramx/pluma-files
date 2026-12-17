package com.plumafiles.app

/**
 * Actualización por zonas en listas (v0.3.40, punto 1 de
 * la auditoría con Antigravity): en vez de repintar la
 * lista entera con notifyDataSetChanged() ante cualquier
 * reconciliación, se compara la lista vieja con la nueva
 * por identidad (ruta del archivo o clave del álbum) y
 * por contenido visible (nombre, tamaño, fecha, conteo,
 * portada, selección, favorito):
 *
 * - NONE: nada cambió; no se toca la vista. Antes cada
 *   reconciliación repintaba y recargaba miniaturas
 *   aunque la lista fuera idéntica.
 * - CONTENT_ONLY: mismas filas en el mismo orden, solo
 *   cambió el contenido de algunas; se rellenan solo las
 *   filas visibles afectadas, sin notify, así scroll,
 *   selección, foco de búsqueda y teclado ni se enteran.
 * - STRUCTURAL: entraron, salieron o se movieron filas;
 *   ahí sí notifyDataSetChanged() (AbsListView no tiene
 *   avisos por fila como RecyclerView), conservando el
 *   ancla de scroll por ruta como desde v0.3.2.
 *
 * Pieza pura sin Android: se prueba en JVM con listas de
 * 30 mil filas sin teléfono. Sin librerías nuevas.
 */
object ListDiff {

    enum class Kind { NONE, CONTENT_ONLY, STRUCTURAL }

    /** Una fila: identidad estable + firma de lo visible. */
    data class Row(val key: String, val signature: String)

    data class Result(
        val kind: Kind,
        /** Posiciones (en la lista nueva) con contenido
         *  cambiado; solo en CONTENT_ONLY. */
        val changedPositions: List<Int>,
        val inserted: Int,
        val removed: Int,
        val moved: Int
    )

    fun diff(old: List<Row>, new: List<Row>): Result {
        if (old.size == new.size) {
            var sameOrder = true
            val changed = mutableListOf<Int>()
            for (i in old.indices) {
                if (old[i].key != new[i].key) {
                    sameOrder = false
                    break
                }
                if (old[i].signature != new[i].signature) changed += i
            }
            if (sameOrder) {
                return Result(
                    if (changed.isEmpty()) Kind.NONE
                    else Kind.CONTENT_ONLY,
                    changed, 0, 0, 0
                )
            }
        }
        // Estructural: conteos por identidad. Claves
        // repetidas (no debería pasar con rutas) se cuentan
        // por multiplicidad para no mentir.
        val oldCounts = HashMap<String, Int>()
        old.forEach { oldCounts[it.key] = (oldCounts[it.key] ?: 0) + 1 }
        var inserted = 0
        val newCounts = HashMap<String, Int>()
        new.forEach { newCounts[it.key] = (newCounts[it.key] ?: 0) + 1 }
        for ((key, count) in newCounts) {
            val before = oldCounts[key] ?: 0
            if (count > before) inserted += count - before
        }
        var removed = 0
        for ((key, count) in oldCounts) {
            val after = newCounts[key] ?: 0
            if (count > after) removed += count - after
        }
        // Movidas: filas que siguen pero en otro índice.
        val oldIndex = HashMap<String, Int>()
        old.forEachIndexed { i, row -> oldIndex.putIfAbsent(row.key, i) }
        var moved = 0
        new.forEachIndexed { i, row ->
            val before = oldIndex[row.key]
            if (before != null && before != i) moved++
        }
        return Result(Kind.STRUCTURAL, emptyList(), inserted, removed, moved)
    }

    /** Id estable para el adaptador (FNV-1a 64): la misma
     *  ruta da el mismo id entre repintados, en vez del
     *  índice, que cambia cuando entra un archivo arriba. */
    fun stableId(key: String): Long {
        var hash = -3750763034362895579L // offset basis FNV-1a 64
        for (byte in key.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toLong() and 0xFF)
            hash *= 1099511628211L // primo FNV
        }
        return hash
    }
}
