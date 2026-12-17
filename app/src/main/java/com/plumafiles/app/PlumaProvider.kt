package com.plumafiles.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Sirve archivos del almacenamiento interno a otras apps (compartir/abrir)
 * con URIs content:// seguras, sin exponer rutas file://.
 * Equivale a FileProvider de AndroidX, sin agregar esa dependencia:
 * la app se compila también con la ruta manual (aapt2+kotlinc+d8).
 *
 * Seguridad: solo sirve rutas dentro del almacenamiento interno,
 * solo lectura, y el provider no es exportado: otra app solo accede
 * si Pluma Files le concede permiso temporal en el intent.
 */
class PlumaProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode.contains("w") || mode.contains("+")) {
            throw SecurityException(L.t("Pluma Files solo comparte en lectura"))
        }
        val file = fileFor(uri)
        if (!file.isFile) throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = mimeOf(fileFor(uri).name)

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor {
        val file = fileFor(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns)
        val row = columns.map { column ->
            when (column) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> if (file.isFile) file.length() else null
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException(L.t("Solo lectura"))

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?
    ): Int = throw UnsupportedOperationException(L.t("Solo lectura"))

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException(L.t("Solo lectura"))

    private fun fileFor(uri: Uri): File {
        val segments = uri.pathSegments
        if (segments.isEmpty() || segments[0] != "files") {
            throw SecurityException(L.t("URI no válida"))
        }
        val root = Environment.getExternalStorageDirectory()
            ?: File("/storage/emulated/0")
        val relative = segments.drop(1).joinToString("/")
        val file = File(root, relative).canonicalFile
        val rootPath = root.canonicalFile.path
        if (file.path != rootPath && !file.path.startsWith(rootPath + "/")) {
            throw SecurityException(L.t("Ruta fuera del almacenamiento interno"))
        }
        return file
    }

    companion object {
        const val AUTHORITY = "com.plumafiles.app.provider"

        /** URI content:// para un archivo dentro del almacenamiento interno. */
        fun uriFor(file: File): Uri {
            val root = (Environment.getExternalStorageDirectory()
                ?: File("/storage/emulated/0")).canonicalFile
            val canonical = file.canonicalFile
            val relative = canonical.path.removePrefix(root.path).trimStart('/')
            val builder = Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("files")
            relative.split('/').filter { it.isNotEmpty() }
                .forEach { builder.appendPath(it) }
            return builder.build()
        }
    }
}
