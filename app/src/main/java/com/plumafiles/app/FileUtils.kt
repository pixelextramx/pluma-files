package com.plumafiles.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.webkit.MimeTypeMap
import android.widget.Toast
import java.io.File
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Versión visible de la app: sale del versionName del paquete
 * instalado (la única fuente, puesta al ensamblar/Gradle), nunca
 * de una cadena suelta en la UI. Así la etiqueta no puede quedar
 * atrasada como pasó en v0.3.6/v0.3.7, que decían 0.3.5.
 */
fun appVersionName(context: Context): String = try {
    context.packageManager
        .getPackageInfo(context.packageName, 0).versionName ?: ""
} catch (e: Exception) {
    ""
}

/**
 * Diagnóstico de fallos (v0.3.10 música; v0.3.18 general,
 * puntos 4+16 de la auditoría): cuando una pieza del diseño
 * falla y entra su respaldo, o cuando un fallo no previsto
 * cierra la app, queda anotado qué zona fue y qué error dio,
 * en un txt compartible desde la app. Así Kevin puede
 * mandarlo y la causa se corrige con datos, no a ciegas.
 * Solo guarda zona, tipo de error y primeras líneas de la
 * pila: las rutas que vengan en el mensaje se tapan.
 */

/** Tapa rutas personales que un mensaje de error pudiera traer. */
fun sanitizeDiagnosticText(text: String): String = text
    .replace(Regex("/storage/[^\\s\"']+"), "[ruta]")
    .replace(Regex("/data/[^\\s\"']+"), "[ruta]")
    .replace(Regex("/sdcard/[^\\s\"']+"), "[ruta]")
    .take(500)

fun formatPlumaDiagnostic(
    section: String, error: Throwable, version: String, whenText: String
): String {
    val frames = error.stackTrace.take(10).joinToString("\n") {
        L.t("  en {0}.{1}({2}:{3})", it.className, it.methodName, it.fileName, it.lineNumber)
    }
    val cause = error.cause?.takeIf { it !== error }?.let {
        "\nCausa: ${it.javaClass.simpleName}: " +
            sanitizeDiagnosticText(it.message ?: L.t("sin mensaje"))
    } ?: ""
    return buildString {
        appendLine(L.t("Pluma Files {0} — diagnóstico", version))
        appendLine(L.t("Cuándo: {0}", whenText))
        appendLine(L.t("Sección: {0}", section))
        appendLine(
            L.t("Error: {0}: ", error.javaClass.simpleName) +
                sanitizeDiagnosticText(error.message ?: L.t("sin mensaje")) + cause
        )
        if (frames.isNotEmpty()) appendLine(frames)
        appendLine("---")
    }
}

/** Archivo del diagnóstico, en la carpeta propia de la app. */
fun plumaDiagnosticFile(context: Context): File {
    val dir = context.getExternalFilesDir(null) ?: context.filesDir
    return File(dir, "pluma-diagnostico.txt")
}

/** Nombre del txt de diagnóstico con fecha/hora (v1.0.7). */
fun diagnosticFileName(whenText: String): String =
    "pluma-diagnostico-" +
        whenText.replace(Regex("[^0-9]"), "") + ".txt"

/** Copia en «Pluma Files Diagnostics», en la raíz del
 *  almacenamiento interno (v1.0.7, pedido de Kevin). La
 *  carpeta se crea solo aquí, la primera vez que se genera
 *  un diagnóstico; los siguientes se guardan ahí mismo, con
 *  fecha/hora y sin sobrescribir. Si no se puede (permiso),
 *  el diagnóstico interno y el compartir siguen igual. */
fun saveDiagnosticCopy(entry: String, whenText: String) {
    try {
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory()
            ?: return
        val dir = File(root, "Pluma Files Diagnostics")
        if (!dir.isDirectory) dir.mkdirs()
        if (!dir.isDirectory) return
        var out = File(dir, diagnosticFileName(whenText))
        var n = 1
        while (out.exists()) {
            out = File(
                dir,
                diagnosticFileName(whenText)
                    .removeSuffix(".txt") + " ($n).txt"
            )
            n++
        }
        out.writeText(entry)
    } catch (e: Throwable) {
        // La copia nunca estorba el diagnóstico principal.
    }
}

/** Anota un fallo en el txt (acotado) y devuelve el archivo. */
fun recordPlumaDiagnostic(
    context: Context, section: String, error: Throwable
): File? = try {
    val file = plumaDiagnosticFile(context)
    val whenText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        .format(Date())
    val entry = formatPlumaDiagnostic(
        section, error, appVersionName(context), whenText
    )
    val previous = if (file.isFile) file.readText() else ""
    // Acotado: se conservan solo las últimas entradas.
    val kept = (previous + entry).takeLast(12000)
    file.writeText(kept)
    saveDiagnosticCopy(entry, whenText)
    file
} catch (e: Throwable) {
    null
}

/** Comparte el txt de diagnóstico con la app que Kevin elija. */
fun sharePlumaDiagnostic(activity: Activity) {
    try {
        val file = plumaDiagnosticFile(activity)
        if (!file.isFile) {
            Toast.makeText(
                activity, L.t("Todavía no hay diagnóstico guardado"),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        // v0.3.30: como ARCHIVO adjunto, no como texto.
        // Kevin reportó que solo llegaba el texto: con
        // EXTRA_TEXT presente, WhatsApp y otros chats
        // prefieren el texto e ignoran el adjunto. Sin
        // EXTRA_TEXT, con ClipData y permiso de lectura
        // también en el selector, llega el .txt adjunto.
        val uri = PlumaProvider.uriFor(file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(
                Intent.EXTRA_SUBJECT,
                L.t("Diagnóstico de Pluma Files ") +
                    appVersionName(activity)
            )
            putExtra(Intent.EXTRA_TITLE, file.name)
            clipData = ClipData.newUri(
                activity.contentResolver, file.name, uri
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(
            intent, L.t("Compartir diagnóstico")
        ).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(chooser)
    } catch (e: Throwable) {
        Toast.makeText(
            activity, L.t("No se pudo compartir el diagnóstico"),
            Toast.LENGTH_SHORT
        ).show()
    }
}

/**
 * Red global de cierres (v0.3.18, puntos 4+16): un fallo no
 * previsto en cualquier pantalla se anota en el diagnóstico
 * y se deja que Android cierre como siempre (sin ocultar el
 * cierre ni reintentar en bucle). Al reabrir, MainActivity
 * avisa una vez y ofrece compartir o borrar el txt.
 * La zona sale de la pantalla que cada actividad anuncia al
 * abrirse; si no, se deduce de la pila del error.
 */
object PlumaDiagnostics {
    @Volatile var zone: String = L.t("Arranque")
        private set
    private var installed = false

    fun noteZone(z: String) { zone = z }

    /** Zona legible desde la clase donde tronó, o null. */
    fun zoneFromStack(error: Throwable): String? {
        for (f in error.stackTrace) {
            val c = f.className.substringAfterLast('.')
            val z = when {
                c.startsWith("MainActivity") -> L.t("Explorador")
                c.startsWith("Music") -> L.t("Música")
                c.startsWith("PlayerActivity") -> L.t("Video")
                c.startsWith("ImageViewer") -> L.t("Visor de imágenes")
                c.startsWith("ImageEditor") -> L.t("Editor de imágenes")
                c.startsWith("Office") -> L.t("Lector Office")
                c.startsWith("TextReader") || c.startsWith("PdfReader") ->
                    L.t("Lector")
                c.startsWith("EpubReader") -> L.t("Lector EPUB")
                else -> null
            }
            if (z != null) return z
        }
        return null
    }

    fun install(context: Context) {
        synchronized(this) {
            if (installed) return
            installed = true
        }
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                recordPlumaDiagnostic(
                    app, zoneFromStack(error) ?: zone, error
                )
                // commit() síncrono: el proceso va a morir y el
                // aviso debe sobrevivir para la reapertura.
                app.getSharedPreferences("pluma", Context.MODE_PRIVATE)
                    .edit().putBoolean("diag_pending", true).commit()
            } catch (e: Throwable) {
                // Ni el diagnóstico puede estorbar el cierre.
            }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    fun hasPending(context: Context): Boolean = try {
        context.getSharedPreferences("pluma", Context.MODE_PRIVATE)
            .getBoolean("diag_pending", false) &&
            plumaDiagnosticFile(context).isFile
    } catch (e: Throwable) {
        false
    }

    fun clearPending(context: Context) {
        try {
            context.getSharedPreferences("pluma", Context.MODE_PRIVATE)
                .edit().putBoolean("diag_pending", false).apply()
        } catch (e: Throwable) {
        }
    }

    /** Borra el txt y el aviso. True si ya no hay diagnóstico. */
    fun delete(context: Context): Boolean {
        clearPending(context)
        return try {
            val f = plumaDiagnosticFile(context)
            !f.isFile || f.delete()
        } catch (e: Throwable) {
            false
        }
    }
}


/**
 * Medición de arranque y escaneo (v0.3.32, punto 12 de la
 * auditoría): tiempos reales del teléfono de Kevin en el
 * mismo txt compartible del diagnóstico, sin rutas ni
 * datos personales. Una entrada por proceso: arranque en
 * frío hasta el primer pintado de Inicio y, cuando el
 * índice se construye por primera vez, cuánto tardó,
 * cuántos elementos trae y la memoria heap en ese
 * momento. No marca aviso pendiente: compartirlo es
 * decisión de Kevin desde Ajustes y respaldo.
 */
fun formatPlumaPerf(
    version: String, coldStartMs: Long?, scanMs: Long?,
    indexItems: Int?, heapUsedMb: Long, heapMaxMb: Long
): String = buildString {
    // Cifras legibles para compartir (v0.3.34, punto 12):
    // miles con separador y segundos junto a los ms cuando
    // pasan de un segundo. Sin rutas ni datos personales.
    val miles = NumberFormat.getIntegerInstance(L.locale())
    fun tiempo(ms: Long): String = if (ms >= 1000)
        "${miles.format(ms)} ms (${String.format(Locale.US, "%.1f", ms / 1000.0)} s)"
    else "$ms ms"
    appendLine(L.t("Pluma Files {0} — rendimiento", version))
    if (coldStartMs != null)
        appendLine(L.t("Arranque en frío hasta Inicio: {0}", tiempo(coldStartMs)))
    if (scanMs != null && indexItems != null)
        appendLine(
            L.t("Escaneo del índice: {0} · ", tiempo(scanMs)) +
                L.t("{0} elementos", miles.format(indexItems))
        )
    appendLine(L.t("Memoria heap: {0} de {1} MB", heapUsedMb, heapMaxMb))
    appendLine("---")
}

/**
 * Arranque en frío honesto (v1.1.4, diagnóstico de
 * Kevin en v1.1.4: 30,376 ms contra 135 ms antes). La
 * medición salía de Application.onCreate, pero el
 * proceso puede nacer mucho antes de que Kevin abra
 * la app (widget, servicio de música, Android Auto):
 * ese tiempo en segundo plano no es arranque y
 * inflaba la cifra a ~30 s. Si la primera actividad
 * llega tarde respecto al proceso, se mide desde la
 * actividad; si llega enseguida, desde el proceso
 * (arranque en frío de verdad). Regla pura probada.
 */
object StartupRules {
    /** Si la actividad tarda más que esto desde que
     *  nació el proceso, el proceso ya estaba vivo en
     *  segundo plano y no cuenta como arranque. */
    const val PROCESS_PRESTART_MS = 2_000L

    fun coldStartMs(
        appStartMs: Long,
        activityStartMs: Long,
        firstRenderMs: Long
    ): Long {
        val from = if (activityStartMs > 0L &&
            activityStartMs - appStartMs > PROCESS_PRESTART_MS
        ) {
            activityStartMs
        } else {
            appStartMs
        }
        return (firstRenderMs - from).coerceAtLeast(0L)
    }

    /** La cola guardada se restaura DESPUÉS del primer
     *  pintado (v1.1.4): comprobar que cada canción
     *  existe y crear ExoPlayer + motor Rust en
     *  onCreate bloqueaba Inicio. Solo una vez por
     *  proceso y solo si no hay ya una cola sonando. */
    fun shouldRestoreSavedQueue(
        alreadyTried: Boolean,
        queueEmpty: Boolean,
        activityAlive: Boolean
    ): Boolean = !alreadyTried && queueEmpty && activityAlive
}

object PlumaPerf {
    @Volatile private var appStartMs: Long = 0L
    @Volatile private var activityStartMs: Long = 0L
    @Volatile private var firstRenderDone = false
    @Volatile private var firstScanDone = false
    @Volatile private var coldStartMs: Long? = null

    fun noteAppStart() {
        if (appStartMs == 0L)
            appStartMs = System.currentTimeMillis()
    }

    /** Primera actividad visible (MainActivity): con
     *  esto la medición distingue arranque en frío de
     *  proceso ya vivo en segundo plano (v1.1.4). */
    fun noteActivityStart() {
        if (activityStartMs == 0L)
            activityStartMs = System.currentTimeMillis()
    }

    private fun heapMb(): Pair<Long, Long> {
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory()) / 1048576
        return used to rt.maxMemory() / 1048576
    }

    private fun append(context: Context, entry: String) {
        // Beta3: el txt se escribe en segundo plano.
        // noteFirstRender corre en el hilo principal
        // dentro de render(); leer/escribir el archivo
        // ahí podía frenar el primer pintado si el
        // almacenamiento venía lento.
        val app = context.applicationContext
        Thread {
            try {
                val file = plumaDiagnosticFile(app)
                val previous =
                    if (file.isFile) file.readText() else ""
                file.writeText(
                    (previous + entry).takeLast(12000)
                )
            } catch (e: Throwable) {
                // Medir nunca puede estorbar a la app.
            }
        }.start()
    }

    fun noteFirstRender(context: Context) {
        if (firstRenderDone) return
        firstRenderDone = true
        noteAppStart()
        coldStartMs = StartupRules.coldStartMs(
            appStartMs, activityStartMs,
            System.currentTimeMillis()
        )
        val (used, max) = heapMb()
        append(
            context, formatPlumaPerf(
                appVersionName(context), coldStartMs,
                null, null, used, max
            )
        )
    }

    fun noteScan(context: Context, scanMs: Long, items: Int) {
        if (firstScanDone) return
        firstScanDone = true
        val (used, max) = heapMb()
        append(
            context, formatPlumaPerf(
                appVersionName(context), coldStartMs,
                scanMs, items, used, max
            )
        )
    }
}

/**
 * Espacio libre antes de operaciones grandes (v0.3.34,
 * punto 7 de la auditoría Antigravity): extraer, copiar o
 * mover un lote que no cabe fallaba a mitad y dejaba todo
 * a medias. Reglas puras probadas en JVM; el StatFs y el
 * diálogo viven fuera. Mover dentro del mismo volumen es
 * renombrar: no necesita espacio. Comprimir se estima por
 * arriba (el ZIP deflate casi nunca pasa del original),
 * así que ahí el aviso deja intentar de todos modos.
 */
object SpaceRules {
    fun fits(neededBytes: Long, freeBytes: Long): Boolean =
        neededBytes <= freeBytes

    fun missingBytes(neededBytes: Long, freeBytes: Long): Long =
        (neededBytes - freeBytes).coerceAtLeast(0)

    fun moveNeedsSpace(sameDevice: Boolean): Boolean = !sameDevice

    /** Cota superior del ZIP: original + 1% + 1 KB por
     *  elemento de cabeceras, sin desbordar. */
    fun compressEstimate(totalBytes: Long, itemCount: Int): Long {
        val extra = totalBytes / 100 + itemCount.coerceAtLeast(0) * 1024L
        return if (Long.MAX_VALUE - totalBytes < extra)
            Long.MAX_VALUE else totalBytes + extra
    }
}

/** Bytes libres en el volumen de [path] (o de su ancestro
 *  existente más cercano, para destinos aún sin crear).
 *  Null si no se pudo medir: sin cifra no se bloquea. */
fun freeBytesAt(path: String): Long? = try {
    var f = File(path)
    while (!f.exists()) f = f.parentFile ?: break
    StatFs(f.path).availableBytes
} catch (e: Throwable) {
    null
}

/** Tamaño total de archivos y carpetas (recursivo, con
 *  tope de elementos visitados). Segundo valor: true si
 *  se llegó al tope y el total es solo una cota inferior
 *  —aun así sirve para bloquear si ya pasa del libre—. */
fun totalBytesOf(paths: List<String>, cap: Int = 200_000): Pair<Long, Boolean> {
    var total = 0L
    var seen = 0
    val stack = ArrayDeque<File>()
    paths.forEach { stack.addLast(File(it)) }
    while (stack.isNotEmpty()) {
        if (++seen > cap) return total to true
        val f = stack.removeLast()
        try {
            if (f.isDirectory) {
                f.listFiles()?.forEach { stack.addLast(it) }
            } else if (f.isFile) {
                total += f.length()
            }
        } catch (e: Throwable) {
            // Un elemento ilegible no tumba la medición.
        }
    }
    return total to false
}

/**
 * Barrido de temporales huérfanos (v0.3.34, punto 16):
 * solo el cacheDir propio de la app, solo entradas de
 * primer nivel con más de un día, y nunca la caché de
 * portadas vigente (`album-covers`, que se poda sola por
 * tamaño). Nada fuera de cacheDir: los archivos de Kevin
 * no se tocan. Regla pura probada en JVM.
 */
object TempSweepRules {
    const val KEEP_DIR = "album-covers"
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    fun shouldDelete(name: String, modifiedMs: Long, nowMs: Long): Boolean =
        name != KEEP_DIR && modifiedMs in 1 until (nowMs - MAX_AGE_MS)
}

/** Borra los temporales viejos de [cacheDir]. Devuelve
 *  cuántas entradas de primer nivel se quitaron. Barato:
 *  una pasada por el primer nivel, en segundo plano. */
fun sweepOrphanTemps(cacheDir: File, nowMs: Long): Int {
    var removed = 0
    try {
        cacheDir.listFiles()?.forEach { entry ->
            if (TempSweepRules.shouldDelete(
                    entry.name, entry.lastModified(), nowMs
                ) && entry.deleteRecursively()
            ) removed++
        }
    } catch (e: Throwable) {
        // Limpiar nunca puede estorbar el arranque.
    }
    return removed
}

/** Arranque de la app: solo instala la red de diagnóstico.
 *  Nada pesado aquí (punto 15: ExoPlayer y el motor Rust se
 *  cargan cuando se usan, no al abrir Inicio). El barrido
 *  de temporales va en su hilo y solo toca cacheDir. */
class PlumaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        L.init(this)
        PlumaPerf.noteAppStart()
        PlumaDiagnostics.install(this)
        Thread {
            sweepOrphanTemps(cacheDir, System.currentTimeMillis())
        }.start()
    }
}

/** Un elemento visible en pantalla (archivo o carpeta), venga de donde venga. */
data class Item(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val sizeBytes: Long,
    val modifiedMs: Long
) {
    val file: File get() = File(path)
    val parentPath: String get() = File(path).parent ?: ""
    val extension: String get() = name.substringAfterLast('.', "").lowercase(Locale.US)
}

fun mimeOf(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
    if (ext.isEmpty()) return "application/octet-stream"
    // EPUB (v1.0.6): fijo, sin depender de MimeTypeMap, para
    // que «Abrir con otra app» y compartir lo anuncien bien.
    if (ext == "epub") return "application/epub+zip"
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        ?: when (ext) {
            "flac" -> "audio/flac"
            "mkv" -> "video/x-matroska"
            "webp" -> "image/webp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            "ico" -> "image/x-icon"
            "apk" -> "application/vnd.android.package-archive"
            "md" -> "text/markdown"
            "json" -> "application/json"
            "zip" -> "application/zip"
            "rar" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            else -> "application/octet-stream"
        }
}

/**
 * Frontera Kotlin↔Rust blindada (v0.3.3, punto 3 de la
 * auditoría): TODO número que venga de UniFFI (UInt/ULong) pasa
 * por aquí antes de formatearse o entrar a una API de Java.
 * Kotlin UInt/ULong NO son Number de Java: pasarlos directo a
 * NumberFormat.format(Object) cerraba la app al abrir texto en
 * v0.2.4. Aquí se convierten a Long/Int seguros, con tope para
 * que un ULong gigante nunca se vuelva negativo.
 */
object RustSafe {
    fun count(v: UInt): Long = v.toLong()
    fun count(v: ULong): Long =
        if (v > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else v.toLong()
    fun int(v: UInt): Int =
        if (v > Int.MAX_VALUE.toUInt()) Int.MAX_VALUE else v.toInt()
    fun int(v: ULong): Int =
        if (v > Int.MAX_VALUE.toULong()) Int.MAX_VALUE else v.toInt()

    /** Conteo con separadores es-MX, sin tocar NumberFormat con
     *  tipos sin signo. */
    fun formatCount(v: UInt): String = formatCount(count(v))
    fun formatCount(v: ULong): String = formatCount(count(v))
    fun formatCount(v: Long): String =
        NumberFormat.getInstance(L.locale()).format(v)
}

/**
 * Etiquetas de accesibilidad en español (v0.3.3, punto 4):
 * los botones con símbolo en TextView necesitan
 * contentDescription para que TalkBack diga su acción. Este
 * mapa traduce el símbolo visible; si la etiqueta ya trae
 * texto («Comprimir»), se usa ese texto. Desde v0.3.16 los
 * iconos de acción se dibujan (PromoIconView), sin emoticones,
 * y llevan su descripción directa.
 */
fun a11yLabelFor(label: String): String {
    val clean = label.trim()
    return when (clean) {
        "←" -> L.t("Volver")
        "✕", "×" -> L.t("Cerrar")
        "▦" -> L.t("Ver en cuadrícula")
        "☰" -> L.t("Ver en lista")
        "⇅" -> L.t("Ordenar")
        "＋", "+" -> L.t("Crear carpeta")
        "↻" -> L.t("Actualizar")
        "⋮" -> L.t("Más opciones")
        "▶", "▶️" -> L.t("Reproducir")
        "↑" -> L.t("Coincidencia anterior")
        "↓" -> L.t("Coincidencia siguiente")
        "A−", "A-" -> L.t("Letra más pequeña")
        "A+" -> L.t("Letra más grande")
        "⬤" -> L.t("Color")
        "✓" -> L.t("Aplicar")
        else -> L.t(
            clean.lines().lastOrNull { it.any { c -> c.isLetter() } }
                ?.replace(Regex("^[\\p{So}\\p{Sk}️\\s,]+"), "")
                ?.trim()
                ?.ifEmpty { clean } ?: clean
        )
    }
}

fun humanSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var size = bytes.toDouble()
    var unit = -1
    while (size >= 1024 && unit < units.lastIndex) {
        size /= 1024
        unit++
    }
    return String.format(Locale.US, "%.1f %s", size, units[unit])
}

fun humanDate(ms: Long): String {
    if (ms <= 0) return "—"
    return SimpleDateFormat("d MMM yyyy · HH:mm", L.locale()).format(Date(ms))
}

/**
 * Tiempo de modificación relativo, como Files de Google (v0.2.5):
 * «recién», «hace X min», «hace 1 hora», «hace X horas», «ayer»,
 * «hace X días» y, de una semana en adelante, fecha corta
 * («12 dic 2026»). La fecha exacta sigue en Detalles.
 * Devuelve null si no se conoce la fecha (p. ej. dentro de un ZIP).
 */
fun relativeTime(ms: Long, nowMs: Long = System.currentTimeMillis()): String? {
    if (ms <= 0) return null
    val diff = nowMs - ms
    if (diff < 60_000) return L.t("recién")
    val minutes = diff / 60_000
    if (minutes < 60) return L.t("hace {0} min", minutes)
    val hours = minutes / 60
    if (hours < 24) return if (hours == 1L) L.t("hace 1 hora") else L.t("hace {0} horas", hours)
    val zone = java.time.ZoneId.systemDefault()
    val day = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val calendarDays = java.time.temporal.ChronoUnit.DAYS.between(day, today)
    if (calendarDays == 1L) return L.t("ayer")
    val days = maxOf(hours / 24, calendarDays)
    if (days in 2..6) return L.t("hace {0} días", days)
    // es-MX abrevia con punto («8 dic. 2026»): se quita, como Files.
    return SimpleDateFormat("d MMM yyyy", L.locale())
        .format(Date(ms)).replace(". ", " ")
}

/** Icono dibujado y color de fondo según el tipo, para lista
 *  y cuadrícula (v0.3.16: sin emoticones, pedido de Kevin). */
fun iconFor(item: Item): Pair<PromoIcon, Int> {
    if (item.isDir) return PromoIcon.FOLDER to 0xFFF6C453.toInt()
    // Por extensión primero: no depende de MimeTypeMap.
    when (item.extension) {
        "apk" -> return PromoIcon.PACKAGE to 0xFFC8F2C8.toInt()
        "pdf" -> return PromoIcon.DOC to 0xFFFFC9C9.toInt()
        "zip", "rar", "7z", "tar", "gz" ->
            return PromoIcon.ARCHIVE to 0xFFE6D7FF.toInt()
        "doc", "docx", "odt", "rtf" ->
            return PromoIcon.DOC to 0xFFCFE0FF.toInt()
        "xls", "xlsx", "ods" ->
            return PromoIcon.TABLE to 0xFFD2F0D2.toInt()
        "ppt", "pptx", "odp" ->
            return PromoIcon.PRESENTATION to 0xFFFFE3C2.toInt()
    }
    val mime = mimeOf(item.name)
    return when {
        mime.startsWith("image/") -> PromoIcon.WALLPAPER to 0xFFBFE3FF.toInt()
        mime.startsWith("video/") -> PromoIcon.FILM to 0xFFFFD1DC.toInt()
        mime.startsWith("audio/") -> PromoIcon.MUSIC to 0xFFD9F2D0.toInt()
        else -> PromoIcon.DOC to 0xFFE8ECF5.toInt()
    }
}

/**
 * Entrega de listas grandes entre pantallas SIN pasarlas por el
 * Intent: el límite Binder es ~1 MiB y la categoría Imágenes de
 * Kevin trae 30,457 fotos (rutas+nombres ≈ 4.5-5.7 MiB en
 * parcel), lo que cerraba Pluma con TransactionTooLargeException
 * al abrir el visor en v0.2.8. La lista viaja en memoria del
 * mismo proceso; el Intent solo lleva el índice.
 */
object ListHandoff {
    private val store = mutableMapOf<String, Pair<List<String>, List<String>>>()

    fun put(key: String, paths: List<String>, names: List<String>) {
        store[key] = paths to names
    }

    fun take(key: String): Pair<List<String>, List<String>>? = store[key]
}


/**
 * Ancla de scroll por ruta (v0.3.2): Kevin perdía su lugar en la
 * lista al seleccionar varios archivos o al volver de visualizar
 * uno, porque cada render() reconstruye la pantalla y la lista
 * nueva nacía en el primer archivo. El ancla guarda el archivo
 * visible de arriba, su índice, el desplazamiento fino y una
 * ventana de vecinos: al restaurar se busca la ruta en la lista
 * nueva (aunque entren archivos nuevos arriba) y, si el archivo
 * ya no existe (borrado), se cae al vecino más cercano de la
 * ventana, nunca al principio.
 */
data class ScrollAnchor(
    val path: String?,
    val index: Int,
    val top: Int,
    val window: List<String>,
    val windowStart: Int,
    val grid: Boolean
)

fun makeScrollAnchor(
    paths: List<String>, index: Int, top: Int, grid: Boolean
): ScrollAnchor {
    if (paths.isEmpty()) return ScrollAnchor(null, 0, 0, emptyList(), 0, grid)
    val pos = index.coerceIn(0, paths.lastIndex)
    val from = maxOf(0, pos - 60)
    val to = minOf(paths.size, pos + 61)
    return ScrollAnchor(
        paths[pos], pos, top, paths.subList(from, to).toList(), from, grid
    )
}

/** Índice seguro para restaurar selección (v1.0.7): null si la
 *  lista ya quedó vacía cuando el post de restoreAnchor corre
 *  (diagnóstico de Kevin: getItemId(0) sobre lista vacía), y
 *  acotado si el ancla quedó fuera de rango. */
fun safeRestoreIndex(index: Int, count: Int): Int? =
    if (count <= 0) null else index.coerceIn(0, count - 1)

/** Índice donde restaurar [anchor] dentro de [newPaths]. */
fun resolveAnchorIndex(anchor: ScrollAnchor, newPaths: List<String>): Int {
    if (newPaths.isEmpty()) return 0
    val byPath = HashMap<String, Int>(newPaths.size * 2)
    newPaths.forEachIndexed { i, p -> if (p !in byPath) byPath[p] = i }
    anchor.path?.let { byPath[it]?.let { i -> return i } }
    // El ancla ya no existe: vecino más cercano de la ventana
    // guardada, alternando siguiente/anterior desde el ancla.
    val anchorInWindow = anchor.index - anchor.windowStart
    var d = 1
    while (d <= anchor.window.size) {
        val next = anchorInWindow + d
        if (next in anchor.window.indices)
            byPath[anchor.window[next]]?.let { return it }
        val prev = anchorInWindow - d
        if (prev in anchor.window.indices)
            byPath[anchor.window[prev]]?.let { return it }
        d++
    }
    return anchor.index.coerceIn(0, newPaths.lastIndex)
}

/**
 * Beta8 (Kevin: «al salir de carpeta o ventana, archivos
 * se vean desde el principio; lista siempre arriba al
 * volver»): la lista destino arranca arriba cuando se
 * navega a otra lista (entrar/salir de carpeta, categoría,
 * álbum, selector) o se vuelve de otra pantalla
 * (visor/reproductor/lector/editor). Solo el re-render de
 * la MISMA lista (selección, orden, refresco, búsqueda en
 * línea) conserva el ancla y el sitio donde estaba.
 */
fun listStartsAtTop(
    previousIdentity: String?,
    destinationIdentity: String,
    returnedFromOtherScreen: Boolean
): Boolean = returnedFromOtherScreen ||
    (previousIdentity != null &&
        previousIdentity != destinationIdentity)

/**
 * Marca de regreso de otra pantalla (visor, reproductor,
 * lector, editor, música): desde v1.1.4 ya no ancla la
 * lista en ese archivo; avisa a MainActivity para que la
 * lista vuelva arriba del todo, como pidió Kevin.
 */
object ReturnAnchor {
    @Volatile private var path: String? = null
    fun set(p: String?) { if (!p.isNullOrEmpty()) path = p }
    fun take(): String? { val p = path; path = null; return p }
}


/** ¿Ya se reprodujo música en este proceso? (v0.3.18,
 *  punto 15): Inicio consulta esta bandera ligera antes de
 *  tocar MusicEngine, así abrir la app no carga las clases
 *  de ExoPlayer hasta que Kevin reproduce algo. */
object MusicSession {
    @Volatile var started: Boolean = false
}

/**
 * Respaldo exportable (v0.3.18, punto 5): favoritos y ajustes
 * en un JSON chico que Kevin guarda donde quiera y restaura
 * al cambiar de teléfono o reinstalar. Escritura y lectura
 * propias, sin librerías: el formato es fijo y se valida con
 * marca de app; un archivo que no sea respaldo de Pluma se
 * rechaza con aviso claro y no toca nada.
 */
data class PlumaBackup(
    val favorites: List<String>,
    val theme: Int,
    val sort: Int,
    val grid: Boolean,
    val showHidden: Boolean,
    val readerFont: Float,
    val albumsImages: Boolean,
    val albumsVideos: Boolean,
    val officePrintDocx: Boolean,
    val officePrintXlsx: Boolean,
    val officePrintPptx: Boolean,
    // Ecualizador (v0.3.26): ajustes y personalizado. Los
    // respaldos viejos no los traen y entran en Plano.
    val eqSettings: EqSettings = EqSettings(),
    val eqCustom: EqSettings? = null,
    // Crossfade (v0.3.28): segundos, 0 apagado.
    val crossfadeSeconds: Int = CrossfadeRules.DEFAULT_SECONDS,
    // Etiquetas de colores (v1.0.6): ruta -> color. Los
    // respaldos viejos no las traen y entran sin etiquetas.
    val tags: Map<String, String> = emptyMap()
)

private fun jsonEscape(text: String): String = buildString {
    for (c in text) when (c) {
        '"' -> append("\\\"")
        '\\' -> append("\\\\")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        else -> if (c.code < 0x20) append("\\u%04x".format(c.code))
            else append(c)
    }
}

fun buildPlumaBackupJson(b: PlumaBackup, version: String): String =
    buildString {
        appendLine("{")
        appendLine("  \"app\": \"Pluma Files\",")
        appendLine("  \"kind\": \"respaldo\",")
        appendLine("  \"version\": 1,")
        appendLine("  \"appVersion\": \"${jsonEscape(version)}\",")
        appendLine("  \"theme\": ${b.theme},")
        appendLine("  \"sort\": ${b.sort},")
        appendLine("  \"grid\": ${b.grid},")
        appendLine("  \"showHidden\": ${b.showHidden},")
        appendLine("  \"readerFont\": ${b.readerFont},")
        appendLine("  \"albumsImages\": ${b.albumsImages},")
        appendLine("  \"albumsVideos\": ${b.albumsVideos},")
        appendLine("  \"officePrintDocx\": ${b.officePrintDocx},")
        appendLine("  \"officePrintXlsx\": ${b.officePrintXlsx},")
        appendLine("  \"officePrintPptx\": ${b.officePrintPptx},")
        appendLine(
            "  \"eqSettings\": \"${jsonEscape(b.eqSettings.serialize())}\","
        )
        appendLine(
            "  \"crossfadeSeconds\": " +
                "${CrossfadeRules.sanitize(b.crossfadeSeconds)},"
        )
        if (b.eqCustom != null) {
            appendLine(
                "  \"eqCustom\": \"${jsonEscape(b.eqCustom.serialize())}\","
            )
        }
        append("  \"favorites\": [")
        append(b.favorites.joinToString(", ") { "\"${jsonEscape(it)}\"" })
        appendLine("],")
        append("  \"tags\": {")
        append(
            TagRules.sanitize(b.tags).entries
                .sortedBy { it.key }
                .joinToString(", ") {
                    "\"${jsonEscape(it.key)}\": \"${jsonEscape(it.value)}\""
                }
        )
        appendLine("}")
        appendLine("}")
    }

/** Lee un respaldo; null si no es un respaldo válido de Pluma. */
fun parsePlumaBackupJson(text: String): PlumaBackup? {
    if (text.length > 2_000_000) return null
    fun strField(name: String): String? =
        Regex("\"" + name + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
            .find(text)?.groupValues?.get(1)
    if (strField("app") != "Pluma Files") return null
    if (strField("kind") != "respaldo") return null
    fun intField(name: String, range: IntRange): Int? =
        Regex("\"" + name + "\"\\s*:\\s*(-?\\d+)")
            .find(text)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in range }
    fun boolField(name: String): Boolean? =
        Regex("\"" + name + "\"\\s*:\\s*(true|false)")
            .find(text)?.groupValues?.get(1)?.toBooleanStrictOrNull()
    val theme = intField("theme", 0..2) ?: return null
    val sort = intField("sort", 0..2) ?: return null
    val font = Regex("\"readerFont\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)")
        .find(text)?.groupValues?.get(1)?.toFloatOrNull()
        ?.takeIf { it in 10f..26f } ?: 16f
    // Favoritos: arreglo de cadenas con escapes JSON.
    val favStart = text.indexOf("\"favorites\"")
    if (favStart < 0) return null
    val open = text.indexOf('[', favStart)
    val close = text.indexOf(']', open)
    if (open < 0 || close < 0) return null
    val favorites = mutableListOf<String>()
    var i = open + 1
    while (i < close) {
        val c = text[i]
        if (c == '"') {
            val sb = StringBuilder()
            i++
            var closed = false
            while (i < close) {
                val ch = text[i]
                if (ch == '\\' && i + 1 < close) {
                    when (val esc = text[i + 1]) {
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val hex = text.substring(
                                i + 2, minOf(i + 6, close)
                            )
                            val code = hex.toIntOrNull(16)
                            if (code != null) sb.append(code.toChar())
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                    i += 2
                } else if (ch == '"') {
                    closed = true
                    i++
                    break
                } else {
                    sb.append(ch)
                    i++
                }
            }
            if (!closed) return null
            val path = sb.toString()
            if (path.isNotEmpty() && path.length < 4096)
                favorites.add(path)
            if (favorites.size > 100_000) return null
        } else {
            i++
        }
    }
    // Etiquetas (v1.0.6), opcionales: respaldo viejo entra
    // sin etiquetas; color desconocido o ruta rara se
    // descarta sin rechazar todo el respaldo.
    val tags = mutableMapOf<String, String>()
    val tagsStart = text.indexOf("\"tags\"")
    if (tagsStart >= 0) {
        val openBrace = text.indexOf('{', tagsStart)
        val closeBrace = if (openBrace >= 0)
            text.indexOf('}', openBrace) else -1
        if (openBrace >= 0 && closeBrace > openBrace) {
            var j = openBrace + 1
            fun jsonStringAt(from: Int): Pair<String, Int>? {
                if (from >= closeBrace || text[from] != '"') return null
                val sb = StringBuilder()
                var k = from + 1
                while (k < closeBrace) {
                    val ch = text[k]
                    if (ch == '\\' && k + 1 < closeBrace) {
                        when (val esc = text[k + 1]) {
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                val hex = text.substring(
                                    k + 2, minOf(k + 6, closeBrace)
                                )
                                hex.toIntOrNull(16)
                                    ?.let { sb.append(it.toChar()) }
                                k += 4
                            }
                            else -> sb.append(esc)
                        }
                        k += 2
                    } else if (ch == '"') {
                        return sb.toString() to (k + 1)
                    } else {
                        sb.append(ch)
                        k++
                    }
                }
                return null
            }
            while (j < closeBrace && tags.size <= 100_000) {
                if (text[j] == '"') {
                    val key = jsonStringAt(j) ?: break
                    var m = key.second
                    while (m < closeBrace &&
                        (text[m] == ' ' || text[m] == ':')) m++
                    val value = jsonStringAt(m) ?: break
                    if (key.first.isNotEmpty() &&
                        key.first.length < 4096 &&
                        TagRules.isValid(value.first)
                    ) tags[key.first] = value.first
                    j = value.second
                } else {
                    j++
                }
            }
        }
    }
    return PlumaBackup(
        favorites = favorites.distinct(),
        theme = theme,
        sort = sort,
        grid = boolField("grid") ?: false,
        showHidden = boolField("showHidden") ?: false,
        readerFont = font,
        albumsImages = boolField("albumsImages") ?: true,
        albumsVideos = boolField("albumsVideos") ?: true,
        officePrintDocx = boolField("officePrintDocx") ?: true,
        officePrintXlsx = boolField("officePrintXlsx") ?: true,
        officePrintPptx = boolField("officePrintPptx") ?: true,
        // Ecualizador opcional: respaldo viejo entra en Plano
        // y uno con datos raros se recorta a rangos seguros.
        eqSettings = EqSettings.parse(strField("eqSettings"))
            ?: EqSettings(),
        eqCustom = EqSettings.parse(strField("eqCustom")),
        crossfadeSeconds = CrossfadeRules.sanitize(
            intField("crossfadeSeconds", 0..10)
                ?: CrossfadeRules.DEFAULT_SECONDS
        ),
        tags = tags
    )
}

/**
 * Favoritos (v0.3.1): rutas marcadas con corazón, guardadas en
 * las preferencias locales de la app (sobreviven cierres y
 * actualizaciones encima, sin permisos nuevos). La limpieza de
 * rutas cuyo archivo ya no existe la hace MainActivity al
 * cargar; aquí solo se lee/escribe el conjunto. Lo comparten la
 * lista principal y el visor de imágenes.
 */
object Favorites {
    private const val KEY = "favorites"

    fun load(activity: Activity): MutableSet<String> = try {
        activity.getSharedPreferences("pluma", Context.MODE_PRIVATE)
            .getStringSet(KEY, emptySet())?.toMutableSet()
            ?: mutableSetOf()
    } catch (e: Throwable) {
        mutableSetOf()
    }

    fun save(activity: Activity, favorites: Set<String>) {
        try {
            activity.getSharedPreferences("pluma", Context.MODE_PRIVATE)
                .edit().putStringSet(KEY, favorites.toSet()).apply()
        } catch (e: Throwable) {
            // Si guardar falla, la marca vive en memoria esta sesión.
        }
    }
}

// ICO entra en Imágenes (v0.3.0): el escaneo Rust lo cuenta y
// lista; el conteo instantáneo de MediaStore puede no traerlo y
// se empareja al reconciliar. SVG se abre con otra app.
val IMAGE_EXTS = setOf(
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif",
    "avif", "svg", "ico"
)
val VIDEO_EXTS = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "ts")
val AUDIO_EXTS = AudioFormatRules.MUSIC_EXTS
val DOC_EXTS = setOf(
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md",
    "odt", "ods", "odp", "rtf", "csv", "json", "epub"
)

/** Texto/código que abre el lector interno (v0.2.4, motor Rust). */
val TEXT_EXTS = setOf(
    "txt", "md", "markdown", "json", "xml", "html", "htm", "css",
    "scss", "js", "ts", "jsx", "tsx", "kt", "kts", "java", "rs",
    "py", "c", "h", "cpp", "cxx", "hpp", "cs", "go", "rb", "php",
    "sh", "bash", "zsh", "log", "csv", "tsv", "ini", "cfg", "conf",
    "yaml", "yml", "toml", "properties", "sql", "lua", "swift",
    "scala", "pl", "r", "vue", "svelte", "gradle", "env",
    "gitignore", "gitattributes", "editorconfig", "dockerignore"
)

/** Archivos de texto sin extensión, por nombre conocido. */
val TEXT_NAMES = setOf(
    "readme", "license", "licence", "makefile", "dockerfile",
    "changelog", "authors", "copying", "notice", "todo"
)

/** Office moderno que abre el lector interno (v0.3.15). */
val OFFICE_EXTS = setOf("docx", "xlsx", "pptx")

/** Office viejo binario: aviso y salida a otra app. */
val OLD_OFFICE_EXTS = setOf("doc", "xls", "ppt")

fun isOfficeFile(item: Item): Boolean =
    !item.isDir && item.extension in OFFICE_EXTS

/** Libro EPUB que abre el lector interno (v1.0.6). Ya
 *  contaba en Documentos (DOC_EXTS y el MIME de Catalog). */
fun isEpubFile(item: Item): Boolean =
    !item.isDir && item.extension == "epub"

/** Nombre legible del tipo Office para subtítulos y avisos. */
fun officeKindLabel(ext: String): String = when (ext.lowercase(Locale.US)) {
    "docx" -> L.t("Documento Word")
    "xlsx" -> L.t("Libro de Excel")
    "pptx" -> L.t("Presentación PowerPoint")
    else -> L.t("Documento Office")
}

fun isTextFile(item: Item): Boolean =
    !item.isDir && (item.extension in TEXT_EXTS ||
        item.name.lowercase(Locale.US) in TEXT_NAMES ||
        mimeOf(item.name).startsWith("text/"))

/** Abrir con la app correspondiente (intent VIEW con URI segura). */
fun openFile(activity: Activity, item: Item) {
    val uri = PlumaProvider.uriFor(item.file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeOf(item.name))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        activity.startActivity(
            Intent.createChooser(intent, L.t("Abrir con…"))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (e: Exception) {
        Toast.makeText(
            activity,
            L.t("No hay una app para abrir este tipo de archivo"),
            Toast.LENGTH_LONG
        ).show()
    }
}

/**
 * Compartir uno o varios archivos con el menú de Android
 * (WhatsApp, correo, etc.). Las carpetas no se comparten:
 * se avisa si quedaron fuera.
 */
fun shareFiles(activity: Activity, items: List<Item>) {
    val files = items.filter { !it.isDir }
    if (files.isEmpty()) {
        Toast.makeText(
            activity,
            L.t("Las carpetas no se pueden compartir; selecciona archivos"),
            Toast.LENGTH_LONG
        ).show()
        return
    }
    if (files.size < items.size) {
        Toast.makeText(
            activity,
            L.t("Se comparten solo los archivos ({0}); las carpetas quedaron fuera", files.size),
            Toast.LENGTH_LONG
        ).show()
    }
    val uris = ArrayList<Uri>(files.map { PlumaProvider.uriFor(it.file) })
    val mimes = files.map { mimeOf(it.name) }.distinct()
    val commonType = when {
        mimes.size == 1 -> mimes[0]
        mimes.all { it.startsWith("image/") } -> "image/*"
        mimes.all { it.startsWith("video/") } -> "video/*"
        mimes.all { it.startsWith("audio/") } -> "audio/*"
        else -> "*/*"
    }
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = commonType
            putExtra(Intent.EXTRA_STREAM, uris[0])
            putExtra(Intent.EXTRA_SUBJECT, files[0].name)
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = commonType
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
    }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // ClipData con todas las URIs: así el permiso de lectura llega
    // a la app destino también en SEND_MULTIPLE.
    val clip = ClipData.newUri(activity.contentResolver, L.t("Archivos"), uris[0])
    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
    intent.clipData = clip
    try {
        activity.startActivity(
            Intent.createChooser(intent, L.t("Compartir con…"))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    } catch (e: Exception) {
        Toast.makeText(activity, L.t("No se pudo abrir el menú de compartir"), Toast.LENGTH_LONG).show()
    }
}
