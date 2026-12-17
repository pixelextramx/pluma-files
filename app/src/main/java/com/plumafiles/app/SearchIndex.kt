package com.plumafiles.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Índice de búsqueda en disco (v1.1.3, paquete seguro de
 * la auditoría): el escaneo Rust de todo el almacenamiento
 * se guarda comprimido en la carpeta privada de la app,
 * para que al reabrirla la búsqueda global, Recientes y
 * Archivos grandes respondan al instante sin re-escanear
 * decenas de miles de archivos. Al cargar del disco se
 * lanza igual un escaneo en segundo plano que reconcilia,
 * así lo nuevo o borrado mientras la app estaba cerrada
 * se pone al día en segundos sin bloquear la pantalla.
 *
 * Invalidación por fecha: un índice de más de
 * [MAX_AGE_MS], con fecha futura (reloj cambiado), de
 * otra raíz o corrupto se descarta y se escanea como
 * siempre. Zona nueva fuera de MainActivity (regla de
 * la auditoría: lo nuevo va a su zona). Solo java.io,
 * para probarlo en JVM.
 */
object SearchIndex {
    /** Más viejo que esto, el índice ya no se fía. */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    private const val MAGIC = "PLIDX1"

    /** ¿El índice guardado en [savedAtMs] sigue vigente
     *  en [nowMs]? Fecha futura = reloj movido: fuera. */
    fun isFresh(savedAtMs: Long, nowMs: Long): Boolean {
        val age = nowMs - savedAtMs
        return age in 0..MAX_AGE_MS
    }

    /** Guarda [items] (rutas bajo [rootPath]) en [file]
     *  de forma atómica: temporal + renombrar, para que
     *  un cierre a media escritura no deje un índice a
     *  medias. Nunca lanza: si falla, simplemente no hay
     *  índice en disco la próxima vez. */
    fun save(file: File, rootPath: String, items: List<Item>, nowMs: Long) {
        if (items.isEmpty()) return
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            file.parentFile?.mkdirs()
            DataOutputStream(
                BufferedOutputStream(
                    GZIPOutputStream(FileOutputStream(tmp))
                )
            ).use { out ->
                out.writeUTF(MAGIC)
                out.writeUTF(rootPath)
                out.writeLong(nowMs)
                out.writeInt(items.size)
                val prefix = rootPath.trimEnd('/') + "/"
                for (item in items) {
                    val rel = when {
                        item.path == rootPath -> ""
                        item.path.startsWith(prefix) ->
                            item.path.removePrefix(prefix)
                        else -> item.path
                    }
                    out.writeUTF(rel)
                    out.writeBoolean(item.isDir)
                    out.writeLong(item.sizeBytes)
                    out.writeLong(item.modifiedMs)
                }
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (e: Throwable) {
            try { tmp.delete() } catch (_: Throwable) {}
        }
    }

    /** Carga el índice si existe, es de esta raíz y su
     *  fecha sigue vigente; si no, lo borra y devuelve
     *  null (se escanea como siempre). Nunca lanza. */
    fun load(file: File, rootPath: String, nowMs: Long): List<Item>? {
        if (!file.isFile) return null
        return try {
            DataInputStream(
                BufferedInputStream(
                    GZIPInputStream(FileInputStream(file))
                )
            ).use { input ->
                if (input.readUTF() != MAGIC) return discard(file)
                if (input.readUTF() != rootPath) return discard(file)
                if (!isFresh(input.readLong(), nowMs)) {
                    return discard(file)
                }
                val count = input.readInt()
                if (count < 0 || count > 5_000_000) {
                    return discard(file)
                }
                val prefix = rootPath.trimEnd('/') + "/"
                val items = ArrayList<Item>(count)
                repeat(count) {
                    val rel = input.readUTF()
                    val isDir = input.readBoolean()
                    val size = input.readLong()
                    val modified = input.readLong()
                    val path = when {
                        rel.isEmpty() -> rootPath
                        rel.startsWith("/") -> rel
                        else -> prefix + rel
                    }
                    items.add(
                        Item(
                            path, File(path).name,
                            isDir, size, modified
                        )
                    )
                }
                items.ifEmpty { null }
            }
        } catch (e: Throwable) {
            discard(file)
        }
    }

    private fun discard(file: File): List<Item>? {
        try { file.delete() } catch (_: Throwable) {}
        return null
    }
}
