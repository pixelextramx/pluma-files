package com.plumafiles.app

/**
 * Primeras pruebas Kotlin de Pluma Files (v0.3.3, punto 3 de la
 * auditoría). Corren en JVM, sin teléfono ni emulador:
 *
 *     ./run-kotlin-tests.sh
 *
 * Cubren la frontera Kotlin↔Rust (RustSafe), las etiquetas de
 * accesibilidad, el tiempo relativo, el ancla de scroll, la
 * entrega de listas en memoria y el catálogo de categorías
 * (v0.3.4: conteos, pestañas, álbumes y orden;
 * v0.3.5: duplicados y mapa de espacio). Sin framework de pruebas para
 * no agregar dependencias: un main() que falla con código != 0
 * si algo se rompe.
 */
private var passed = 0
private var failed = 0

private fun check(name: String, cond: Boolean, detail: String = "") {
    if (cond) {
        passed++
        println("  ✓ $name")
    } else {
        failed++
        println("  ✗ $name $detail")
    }
}

private fun <T> eq(name: String, got: T, want: T) =
    check(name, got == want, "(obtuvo=$got, esperaba=$want)")

fun main() {
    println("RustSafe — frontera Kotlin↔Rust")
    eq("UInt normal", RustSafe.count(42u), 42L)
    eq("UInt máximo", RustSafe.count(UInt.MAX_VALUE), 4294967295L)
    eq("ULong normal", RustSafe.count(123456789uL), 123456789L)
    eq("ULong gigante se topa, no se vuelve negativo",
        RustSafe.count(ULong.MAX_VALUE), Long.MAX_VALUE)
    eq("int UInt normal", RustSafe.int(7u), 7)
    eq("int UInt gigante se topa", RustSafe.int(UInt.MAX_VALUE), Int.MAX_VALUE)
    eq("int ULong gigante se topa", RustSafe.int(ULong.MAX_VALUE), Int.MAX_VALUE)
    // El bug de v0.2.4: formatear un UInt cerraba la app porque
    // UInt no es Number de Java. formatCount debe dar texto.
    check("formatCount UInt no truena y separa miles",
        RustSafe.formatCount(30457u).replace(Regex("[^0-9]"), "") == "30457",
        "(obtuvo=${RustSafe.formatCount(30457u)})")
    check("formatCount ULong gigante no truena",
        RustSafe.formatCount(ULong.MAX_VALUE).isNotEmpty())

    println("Accesibilidad — etiquetas en español")
    eq("volver", a11yLabelFor("←"), "Volver")
    eq("cerrar", a11yLabelFor("✕"), "Cerrar")
    eq("cuadrícula", a11yLabelFor("▦"), "Ver en cuadrícula")
    eq("ordenar", a11yLabelFor("⇅"), "Ordenar")
    eq("texto plano intacto", a11yLabelFor("Comprimir"), "Comprimir")
    // v0.3.16: sin emoticones como iconos de acción; cada
    // categoría y tipo de archivo usa un icono dibujado.
    check("categorías con icono dibujado",
        CATEGORIES.all { it.icon.name.isNotEmpty() })
    eq("carpeta icono dibujado",
        iconFor(Item("/x", "Carpeta", true, 0, 0)).first, PromoIcon.FOLDER)
    eq("excel icono tabla",
        iconFor(Item("/x/a.xlsx", "a.xlsx", false, 0, 0)).first, PromoIcon.TABLE)
    eq("powerpoint icono presentación",
        iconFor(Item("/x/a.pptx", "a.pptx", false, 0, 0)).first,
        PromoIcon.PRESENTATION)

    println("Tiempo relativo")
    val now = 1_767_000_000_000L // instante fijo de referencia
    eq("sin fecha", relativeTime(0, now), null)
    eq("recién", relativeTime(now - 30_000, now), "recién")
    eq("futuro cuenta como recién", relativeTime(now + 60_000, now), "recién")
    eq("minutos", relativeTime(now - 5 * 60_000, now), "hace 5 min")
    eq("una hora", relativeTime(now - 61 * 60_000, now), "hace 1 hora")
    eq("horas", relativeTime(now - 5 * 3_600_000, now), "hace 5 horas")
    check("viejo da fecha corta",
        relativeTime(now - 30L * 24 * 3_600_000, now)
            ?.matches(Regex("\\d+ \\w+ \\d{4}")) == true,
        "(obtuvo=${relativeTime(now - 30L * 24 * 3_600_000, now)})")

    println("Ancla de scroll")
    val paths = (0 until 200).map { "/f/$it.jpg" }
    val anchor = makeScrollAnchor(paths, 100, -12, grid = true)
    eq("ancla guarda ruta", anchor.path, "/f/100.jpg")
    eq("sin cambios restaura igual", resolveAnchorIndex(anchor, paths), 100)
    val withNew = listOf("/f/nuevo1.jpg", "/f/nuevo2.jpg") + paths
    eq("archivos nuevos arriba: sigue a su archivo",
        resolveAnchorIndex(anchor, withNew), 102)
    val deleted = paths.filter { it != "/f/100.jpg" }
    eq("ancla borrada cae al siguiente",
        deleted[resolveAnchorIndex(anchor, deleted)], "/f/101.jpg")
    val deletedMany = paths.filter {
        it !in setOf("/f/99.jpg", "/f/100.jpg", "/f/101.jpg")
    }
    eq("varios borrados cae al vecino más cercano",
        deletedMany[resolveAnchorIndex(anchor, deletedMany)], "/f/102.jpg")
    eq("lista vacía", resolveAnchorIndex(anchor, emptyList()), 0)
    // Beta8: lista siempre arriba al volver/navegar;
    // misma lista conserva el sitio.
    check("lista arriba al salir de carpeta",
        listStartsAtTop("FOLDER|a|/a", "FOLDER|raiz|/", false) &&
            listStartsAtTop("HOME|Inicio|", "FOLDER|a|/a", false) &&
            listStartsAtTop("FOLDER|a|/a", "FOLDER|a|/a", true) &&
            !listStartsAtTop("FOLDER|a|/a", "FOLDER|a|/a", false) &&
            !listStartsAtTop(null, "FOLDER|a|/a", false))
    eq("ancla de lista vacía",
        makeScrollAnchor(emptyList(), 0, 0, false).path, null)
    eq("índice fuera de rango se acota",
        makeScrollAnchor(paths, 9999, 0, false).path, "/f/199.jpg")
    check("ventana acotada a 121 rutas", anchor.window.size <= 121)
    eq("restaurar en lista vacía no selecciona",
        safeRestoreIndex(0, 0), null)
    eq("restaurar con ancla fuera de rango se acota",
        safeRestoreIndex(9999, 200), 199)
    eq("restaurar con índice negativo se acota",
        safeRestoreIndex(-5, 200), 0)
    eq("restaurar normal pasa igual", safeRestoreIndex(42, 200), 42)
    // Flujo de Kevin (v1.0.7): dentro del filtro de una
    // etiqueta con un solo archivo, quitarle el tag deja la
    // lista vacía y restaurar el ancla cerraba la app.
    val tagMap = mapOf("/f/uno.jpg" to "rojo")
    val tagPaths = TagRules.pathsFor(tagMap, "rojo")
    val tagAnchor = makeScrollAnchor(tagPaths, 0, 0, grid = false)
    val sinTag = TagRules.pathsFor(emptyMap(), "rojo")
    eq("quitar el tag vacía su filtro", sinTag.size, 0)
    eq("restaurar tras quitar el tag no selecciona",
        safeRestoreIndex(
            resolveAnchorIndex(tagAnchor, sinTag), sinTag.size), null)
    eq("id de adaptador en lista vacía no revienta",
        sinTag.getOrNull(0), null)
    eq("nombre diagnóstico con fecha y hora",
        diagnosticFileName("2026-12-17 10:11:12"),
        "pluma-diagnostico-20261217101112.txt")

    println("Entrega de listas en memoria")
    val bigPaths = (0 until 30457).map { "/storage/emulated/0/DCIM/$it.jpg" }
    val bigNames = (0 until 30457).map { "$it.jpg" }
    ListHandoff.put("images", bigPaths, bigNames)
    val taken = ListHandoff.take("images")
    check("lista de 30 mil viaja en memoria, no en Intent",
        taken != null && taken.first.size == 30457 &&
            taken.first.last() == bigPaths.last())
    eq("clave inexistente", ListHandoff.take("no-existe"), null)

    println("Tamaños legibles")
    eq("bytes", humanSize(512), "512 B")
    eq("KB", humanSize(2048), "2.0 KB")
    eq("MB", humanSize(4_628_512), "4.4 MB")

    println("Catálogo — listas y conteos (v0.3.4)")
    val root = "/storage/emulated/0"
    fun item(path: String, size: Long = 10, ms: Long = 0, dir: Boolean = false) =
        Item(path, path.substringAfterLast('/'), dir, size, ms)
    val cache = listOf(
        item("$root/DCIM/Camera/a.jpg", ms = 300),
        item("$root/DCIM/Camera/b.jpg", ms = 200),
        item("$root/Pictures/.thumbnails/c.jpg", ms = 400),
        item("$root/Download/d.apk", ms = 100),
        item("$root/Download/sub/e.apk", ms = 100),
        item("$root/Music/f.flac", ms = 100)
    )
    val imgCat = CATEGORIES.first { it.title == "Imágenes" }
    val dlCat = CATEGORIES.first { it.title == "Descargas" }
    eq("conteo imágenes excluye .thumbnails",
        Catalog.scanCount(imgCat, cache, root), 2)
    eq("lista imágenes excluye .thumbnails",
        Catalog.scanCategoryList(imgCat, cache, root).size, 2)
    eq("descargas solo archivos directos",
        Catalog.scanCount(dlCat, cache, root), 1)
    check("isThumbnail detecta segmento",
        Catalog.isThumbnail(cache[2]) && !Catalog.isThumbnail(cache[0]))
    eq("seis categorías en orden",
        CATEGORIES.map { it.title },
        listOf("Imágenes", "Videos", "Audio", "Documentos", "Descargas", "APK"))
    val tabs = Catalog.folderTabs(cache.filter { it.extension == "jpg" }, root)
    eq("pestañas agrupan por carpeta", tabs.map { it.label to it.count },
        listOf("Camera" to 2, ".thumbnails" to 1))
    val dupTabs = Catalog.folderTabs(listOf(
        item("$root/WhatsApp/Media/Download/x.jpg"),
        item("$root/Telegram/Download/y.jpg"),
        item("$root/Download/z.jpg")
    ), root)
    check("carpetas homónimas se distinguen sin ruta completa",
        dupTabs.map { it.label }.toSet().size == 3 &&
            dupTabs.none { it.label.contains(root) },
        "(obtuvo=${dupTabs.map { it.label }})")
    val albums = Catalog.computeAlbums(
        "Imágenes", cache.filter { it.extension == "jpg" },
        setOf("$root/DCIM/Camera/a.jpg"), "__todas__", "__favoritos__", root
    )
    eq("álbum Todas primero con total", albums.first().label to albums.first().count,
        "Todas" to 3)
    eq("álbum Favoritos segundo", albums[1].label to albums[1].count,
        "Favoritos" to 1)
    eq("portada Todas es la más reciente", albums.first().cover.name, "c.jpg")
    eq("álbumes vacío sin archivos",
        Catalog.computeAlbums("Videos", emptyList(), emptySet(), "a", "f", root).size, 0)
    check("tarjeta de álbum de imágenes sin botón play",
        !Catalog.albumShowsPlay("Imágenes"))
    check("tarjeta de álbum de videos con botón play",
        Catalog.albumShowsPlay("Videos"))
    check("datos de tarjeta de álbum completos",
        albums.all { it.label.isNotBlank() && it.count > 0 &&
            it.cover.path.isNotBlank() })
    val unsorted = listOf(
        item("$root/b.txt", size = 5, ms = 10),
        item("$root/A.txt", size = 50, ms = 1),
        item("$root/carpeta", dir = true)
    )
    eq("orden por nombre, carpeta primero",
        Catalog.sorted(unsorted, 0).map { it.name },
        listOf("carpeta", "A.txt", "b.txt"))
    eq("orden por fecha",
        Catalog.sorted(unsorted, 1).map { it.name },
        listOf("carpeta", "b.txt", "A.txt"))
    eq("orden por tamaño",
        Catalog.sorted(unsorted, 2).map { it.name },
        listOf("carpeta", "A.txt", "b.txt"))
    eq("latestOf elige el más reciente",
        Catalog.latestOf(cache).name, "c.jpg")


    println("Duplicados y mapa de espacio (v0.3.5)")
    val dupGroup = DuplicateUiGroup(100, listOf(
        item("$root/DCIM/Camera/foto.jpg"),
        item("$root/Download/copia.jpg"),
        item("$root/Pictures/otra.jpg")
    ))
    val dupGroup2 = DuplicateUiGroup(50, listOf(
        item("$root/a.bin"), item("$root/b.bin")
    ))
    eq("recuperable del grupo", dupGroup.recoverableBytes, 200L)
    eq("carpeta relativa sin ruta completa",
        duplicateFolderLabel("$root/DCIM/Camera/foto.jpg", root), "DCIM/Camera")
    eq("carpeta raíz es Interno",
        duplicateFolderLabel("$root/suelto.txt", root), "Interno")
    eq("bytes marcados",
        duplicateSelectedBytes(listOf(dupGroup, dupGroup2),
            setOf("$root/Download/copia.jpg", "$root/a.bin")), 150L)
    check("marcar la última copia avisa",
        duplicateWouldSelectAll(dupGroup,
            setOf("$root/DCIM/Camera/foto.jpg", "$root/Download/copia.jpg"),
            "$root/Pictures/otra.jpg"))
    check("marcar una de varias no avisa",
        !duplicateWouldSelectAll(dupGroup, emptySet(),
            "$root/Download/copia.jpg"))
    eq("grupo totalmente marcado detectado",
        duplicateGroupsFullySelected(listOf(dupGroup, dupGroup2),
            setOf("$root/a.bin", "$root/b.bin")).size, 1)
    eq("al quitar copias quedan grupos válidos",
        duplicateGroupsWithout(listOf(dupGroup, dupGroup2),
            setOf("$root/Download/copia.jpg", "$root/a.bin"))
            .map { it.files.size }, listOf(2))
    eq("porcentaje mitad", spacePercentText(50, 100), "50 %")
    eq("porcentaje chico", spacePercentText(1, 100), "1.0 %")
    eq("porcentaje mínimo", spacePercentText(1, 10000), "<0.1 %")
    eq("porcentaje sin total", spacePercentText(10, 0), "0 %")
    check("fracción de barra acotada",
        spaceFraction(200, 100) == 1f && spaceFraction(25, 100) == 0.25f)

    println("Diagnóstico compartible (v0.3.10)")
    val diag = formatPlumaDiagnostic(
        "progreso del reproductor",
        IllegalStateException("pista de prueba"),
        "0.3.10", "2026-12-15 18:05"
    )
    check("diagnóstico dice versión y sección",
        diag.contains("Pluma Files 0.3.10") &&
            diag.contains("Sección: progreso del reproductor"))
    check("diagnóstico dice tipo y mensaje del error",
        diag.contains("IllegalStateException: pista de prueba"))
    check("diagnóstico sin mensaje no truena",
        formatPlumaDiagnostic("iconos", RuntimeException(), "0.3.10", "x")
            .contains("sin mensaje"))

    println("Progreso — pulgar completo en los extremos (v0.3.12)")
    // Cuenta de píxeles: padding interno >= radio + anillo, y
    // el borde del pulgar en 0% (padding - radio) queda dentro
    // de la vista con respiro, en densidades reales de teléfono.
    for (density in listOf(1f, 2f, 2.625f, 3f, 3.5f)) {
        val padding = promoSeekBarPaddingPx(density)
        val radius = promoSeekBarThumbRadiusPx(density)
        val ring = kotlin.math.ceil(
            PROMO_THUMB_STROKE_DP * density
        ).toInt()
        check(
            "padding >= radio + anillo (densidad $density)",
            padding >= radius + ring,
            "(padding=$padding radio=$radius anillo=$ring)"
        )
        check(
            "borde del pulgar dentro de la vista (densidad $density)",
            padding - radius >= ring,
            "(borde=${padding - radius} anillo=$ring)"
        )
    }
    eq("padding a densidad 3 es 45 px", promoSeekBarPaddingPx(3f), 45)
    eq("radio a densidad 3 es 33 px", promoSeekBarThumbRadiusPx(3f), 33)

    println("Lírica y datos de canción (v0.3.12)")
    eq("ruta .lrc hermana", lrcPathFor("/Music/a/b.flac"),
        "/Music/a/b.lrc")
    val lrc = parseLrc(
        "[ti:Prueba]\n[ar:Alguien]\n[offset:+500]\n" +
            "[00:01.50]Primera línea\n[00:05.00][00:20.00]Estribillo\n" +
            "[00:10.25]Segunda línea\n"
    )
    check("LRC sincronizado con 4 líneas",
        lrc.synced && lrc.lines.size == 4)
    eq("LRC primera con offset", lrc.lines[0].timeMs, 2000L)
    eq("LRC ordenado por tiempo", lrc.lines[1].text, "Estribillo")
    eq("LRC marca repetida", lrc.lines[3].timeMs, 20500L)
    eq("línea actual antes de empezar",
        currentLyricIndex(lrc.lines, 1000), -1)
    eq("línea actual en curso",
        currentLyricIndex(lrc.lines, 6000), 1)
    eq("línea actual al final",
        currentLyricIndex(lrc.lines, 99999), 3)
    val plain = parseEmbeddedLyrics("Uno\n\nDos\nTres")
    check("letra plana sin tiempos",
        !plain.synced && plain.lines.size == 3)
    val embeddedLrc = parseEmbeddedLyrics("[00:02.00]Hola\n[00:04.00]Adiós")
    check("letra incrustada con tiempos se sincroniza",
        embeddedLrc.synced && embeddedLrc.lines[1].timeMs == 4000L)
    check("letra vacía no inventa",
        parseEmbeddedLyrics("  ").isEmpty)
    // SYLT: UTF-8, idioma spa, tiempo en ms, descripción vacía.
    val syltData = byteArrayOf(3) + "spa".toByteArray() +
        byteArrayOf(2, 1, 0) +
        "Hola".toByteArray() + byteArrayOf(0, 0, 0, 0x07, 0xD0.toByte()) +
        "Adiós".toByteArray(Charsets.UTF_8) +
        byteArrayOf(0, 0, 0, 0x0F, 0xA0.toByte())
    val sylt = parseSylt(syltData)
    check("SYLT sincronizado", sylt.synced && sylt.lines.size == 2)
    eq("SYLT primer tiempo", sylt.lines[0].timeMs, 2000L)
    eq("SYLT segundo texto", sylt.lines[1].text, "Adiós")

    println("Lírica mejorada por palabra (v0.3.13)")
    // Ejemplos reales de las capturas de Kevin: marcas por
    // palabra/sílaba y prefijo de voz en sus FLAC.
    val enhanced = parseEmbeddedLyrics(
        "v1: <01:41.452>It <01:41.816>might " +
            "<01:42.221>not <01:42.423>be " +
            "<01:43.369>the <01:43.637>right " +
            "<01:44.255>time<01:44.851>\n" +
            "v1: <01:45.317>But <01:45.723>there's " +
            "<01:46.040>something <01:46.662>about " +
            "<01:47.541>us <01:48.108>I've " +
            "<01:48.370>got <01:48.655>to " +
            "<01:48.977>do<01:49.733>"
    )
    check("letra mejorada incrustada se sincroniza",
        enhanced.synced && enhanced.lines.size == 2)
    eq("sin prefijo v1 ni marcas visibles",
        enhanced.lines[0].text, "It might not be the right time")
    eq("línea toma el primer tiempo de palabra",
        enhanced.lines[0].timeMs, 101452L)
    eq("palabras con tiempo por línea",
        enhanced.lines[0].words.size, 7)
    eq("primera palabra y su tramo",
        enhanced.lines[0].text.substring(
            enhanced.lines[0].words[0].start,
            enhanced.lines[0].words[0].end
        ), "It")
    eq("última palabra y su tiempo",
        enhanced.lines[0].words[6].timeMs, 104255L)
    eq("segunda línea limpia",
        enhanced.lines[1].text,
        "But there's something about us I've got to do")
    eq("palabra actual antes de la línea",
        currentLyricWordIndex(enhanced.lines[0], 101000), -1)
    eq("palabra actual al ritmo",
        currentLyricWordIndex(enhanced.lines[0], 102500), 3)
    eq("palabra actual al final de la línea",
        currentLyricWordIndex(enhanced.lines[0], 200000), 6)
    // Sílabas partidas sin espacios: se juntan al limpiar.
    val syllables = parseEmbeddedLyrics(
        "<00:18.215>Ça <00:18.421>y <00:18.436>est " +
            "<00:18.68>nou<00:18.715>v<00:18.799>el " +
            "<00:18.966>EP"
    )
    eq("sílabas partidas se juntan",
        syllables.lines[0].text, "Ça y est nouvel EP")
    eq("fracción de 2 dígitos en marca de palabra",
        syllables.lines[0].words[3].timeMs, 18680L)
    eq("tramo de sílaba partida",
        syllables.lines[0].text.substring(
            syllables.lines[0].words[4].start,
            syllables.lines[0].words[4].end
        ), "v")
    // .lrc mejorado: marca de línea + v2: + palabras.
    val enhancedLrc = parseLrc(
        "[00:26.49]v2: <00:26.491>I <00:26.707>didn't " +
            "<00:27.221>want <00:27.640>to " +
            "<00:27.892>be <00:28.137>the " +
            "<00:28.404>one <00:28.648>to " +
            "<00:28.898>for<00:29.200>get<00:30.411>"
    )
    eq("LRC mejorado sin v2 ni marcas",
        enhancedLrc.lines[0].text,
        "I didn't want to be the one to forget")
    eq("LRC mejorado tiempo de línea del corchete",
        enhancedLrc.lines[0].timeMs, 26490L)
    eq("LRC mejorado palabras",
        enhancedLrc.lines[0].words.size, 10)
    // Letra plana con prefijo de voz: fuera el prefijo.
    val plainVoice = parseEmbeddedLyrics("v1: Hola\nv2: Adiós")
    check("plana con v1/v2 sin prefijos",
        !plainVoice.synced &&
            plainVoice.lines[0].text == "Hola" &&
            plainVoice.lines[1].text == "Adiós")
    println("Aviso falso de letra (v0.3.14)")
    // Regresión de la captura de Kevin: Instant Crush sí
    // trae letra (primera línea a los 26 s) y a 0:01 aún
    // no hay línea actual, pero no debe avisar sin letra.
    val instantCrush = parseEmbeddedLyrics(
        "v1: <00:26.491>I <00:26.707>didn't " +
            "<00:27.221>want <00:27.640>to " +
            "<00:27.892>be <00:28.137>the " +
            "<00:28.404>one <00:28.648>to " +
            "<00:28.898>for<00:29.200>get<00:30.411>"
    )
    eq("primera línea aún no empieza a 0:01",
        currentLyricIndex(instantCrush.lines, 1000), -1)
    check("con letra aunque no empiece: FOUND",
        lyricsAvailability(
            !instantCrush.isEmpty, metadataReady = true
        ) == LyricsAvailability.FOUND)
    check("con letra aunque no empiece: sin aviso",
        !shouldWarnNoLyrics(
            !instantCrush.isEmpty, metadataReady = true
        ))
    check("etiquetas aún sin leer: PENDING, sin aviso",
        lyricsAvailability(
            hasLyrics = false, metadataReady = false
        ) == LyricsAvailability.PENDING &&
            !shouldWarnNoLyrics(
                hasLyrics = false, metadataReady = false
            ))
    check("etiquetas leídas y sin letra: sí avisa",
        lyricsAvailability(
            hasLyrics = false, metadataReady = true
        ) == LyricsAvailability.MISSING &&
            shouldWarnNoLyrics(
                hasLyrics = false, metadataReady = true
            ))
    check("letra de .lrc antes de metadatos: FOUND",
        lyricsAvailability(
            hasLyrics = true, metadataReady = false
        ) == LyricsAvailability.FOUND)
    println("Metadatos y romanización en letra (v0.3.19)")
    // Capturas de Kevin: encabezado LRC visible como letra
    // plana incrustada (Hammerhead / Telephone Line).
    val hammerhead = parseEmbeddedLyrics(
        "[ti:Hammerhead]\n" +
            "[ar:Flotsam And Jetsam, Flotsam & Jetsam]\n" +
            "[by:Mornye (source: LRCLIB)]\n" +
            "Hello, how are you? Ready tonight?\n" +
            "I'm here to show you."
    )
    check("encabezado LRC fuera de la letra plana",
        !hammerhead.synced && hammerhead.lines.size == 2 &&
            hammerhead.lines[0].text ==
            "Hello, how are you? Ready tonight?")
    val telephone = parseEmbeddedLyrics(
        "[ti:Telephone Line]\n[ar:Electric Light Orchestra]\n" +
            "[by:Mornye (source: lrc.red)]\n[al:A New World Record]\n" +
            "[length:04:38]\n[re:Pluma]\n[ve:1.0]\n" +
            "Hello, how are you?\nHave you been alright"
    )
    check("todas las etiquetas de metadatos fuera",
        telephone.lines.size == 2 &&
            telephone.lines[1].text == "Have you been alright")
    // Captura de Kevin: romanización alternada con la línea
    // limpia sincronizada (Golden). No duplica ni sale cruda.
    val golden = parseEmbeddedLyrics(
        "[x-romanized-words:26153:How to believe]\n" +
            "<00:26.153>How <00:26.500>to <00:26.800>believe\n" +
            "[x-romanized-words:28034:I was the queen that " +
            "I'm meant to be]\n" +
            "<00:28.034>I <00:28.300>was <00:28.600>the " +
            "<00:28.900>queen <00:29.200>that <00:29.500>I'm " +
            "<00:29.800>meant <00:30.100>to <00:30.400>be\n" +
            "[x-romanized-words:30793:I lived two lives]\n" +
            "<00:30.793>I <00:31.100>lived <00:31.400>two " +
            "<00:31.700>lives"
    )
    check("romanización no duplica la línea limpia",
        golden.synced && golden.lines.size == 3 &&
            golden.lines.none { it.text.contains("x-romanized") })
    eq("línea limpia conserva su tiempo",
        golden.lines[1].timeMs, 28034L)
    eq("línea limpia conserva palabras",
        golden.lines[1].text,
        "I was the queen that I'm meant to be")
    // Solo romanizada: texto limpio con su tiempo en ms.
    val onlyRomanized = parseEmbeddedLyrics(
        "[ti:Golden]\n" +
            "[x-romanized-words:26153:How to believe]\n" +
            "[x-translation:28034:I was the queen]"
    )
    check("solo romanizada se muestra limpia y sincronizada",
        onlyRomanized.synced && onlyRomanized.lines.size == 2 &&
            onlyRomanized.lines[0].text == "How to believe" &&
            onlyRomanized.lines[0].timeMs == 26153L &&
            onlyRomanized.lines[1].timeMs == 28034L)
    // Romanizada junto a letra plana equivalente: sin duplicar.
    val romanizedPlain = parseEmbeddedLyrics(
        "[x-romanized-words:26153:How to believe]\n" +
            "How to believe\nI lived two lives"
    )
    check("romanizada no duplica la plana equivalente",
        !romanizedPlain.synced &&
            romanizedPlain.lines.size == 2 &&
            romanizedPlain.lines[0].text == "How to believe")
    // Offset aplicado también a la romanizada y a la línea.
    val offsetRomanized = parseLrc(
        "[offset:-500]\n[x-romanized-words:26153:How to believe]"
    )
    eq("offset se aplica a la romanizada",
        offsetRomanized.lines[0].timeMs, 25653L)
    val offsetHeader = parseLrc(
        "[ti:Prueba][ar:Alguien][offset:+250]\n" +
            "[00:01.00]Hola"
    )
    check("metadatos pegados en una línea fuera",
        offsetHeader.lines.size == 1 &&
            offsetHeader.lines[0].timeMs == 1250L &&
            offsetHeader.lines[0].text == "Hola")
    // Corchete legítimo de la letra: se conserva tal cual.
    val legitBracket = parseEmbeddedLyrics(
        "[Puente]\nCantamos [x2] otra vez\n" +
            "[00:03.00][Coro] Todos juntos"
    )
    check("corchete legítimo no se come",
        legitBracket.synced &&
            legitBracket.lines[0].text == "[Coro] Todos juntos")
    val legitPlain = parseEmbeddedLyrics(
        "[Intro]\n[Coro] Cantamos [x2]"
    )
    check("corchete legítimo en plana se conserva",
        legitPlain.lines.size == 2 &&
            legitPlain.lines[0].text == "[Intro]" &&
            legitPlain.lines[1].text == "[Coro] Cantamos [x2]")
    println("Limpieza general de marcas en letra (v0.3.28)")
    // Captura de Kevin: coros de fondo visibles como [bg: ...].
    val bgChoir = parseEmbeddedLyrics(
        "[bg: Ooh]\n" +
            "[background: Ah ah] Cantamos\n" +
            "[coro: Todos juntos]\n" +
            "bg: Ooh ooh\n" +
            "[Coro] Todos juntos [x2]"
    )
    check("fondo [bg:] fuera, queda el texto cantado",
        bgChoir.lines.none { it.text.contains("bg:") } &&
            bgChoir.lines[0].text == "Ooh" &&
            bgChoir.lines[1].text == "Ah ah Cantamos" &&
            bgChoir.lines[2].text == "Todos juntos" &&
            bgChoir.lines[3].text == "Ooh ooh" &&
            bgChoir.lines[4].text == "[Coro] Todos juntos [x2]")
    // Auditoría: ninguna marca técnica de las capturas sale.
    val allMarks = parseEmbeddedLyrics(
        "[ti:Golden][ar:Alguien][by:Mornye]\n" +
            "[00:26.15]v1: <00:26.153>How <00:26.500>to believe\n" +
            "[x-romanized-words:28034:I was the queen]\n" +
            "<00:28.034>I <00:28.300>was the queen\n" +
            "[00:30.00][bg: Ooh] <i>sing</i> &amp; dance<br>\n" +
            "[00:32.00][speaker: Ella] Hola [nota: suave] mundo"
    )
    check("ninguna marca técnica visible",
        allMarks.lines.none { line ->
            listOf("[ti:", "[ar:", "[by:", "v1:", "x-romanized",
                "[bg:", "<00:", "[00:", "<i>", "</i>", "<br>",
                "&amp;", "[speaker:", "[nota:")
                .any { line.text.contains(it) }
        } && allMarks.lines.any { it.text == "Ooh sing & dance" } &&
            allMarks.lines.any { it.text == "Ella Hola suave mundo" })
    val bgTimed = parseLrc("[00:05.00][bg: Ooh]\n[00:07.00]Hola")
    check("fondo con tiempo conserva tiempo y texto limpio",
        bgTimed.synced && bgTimed.lines[0].timeMs == 5000L &&
            bgTimed.lines[0].text == "Ooh")
    println("Letra codificada en Base64 (v0.3.31)")
    // Captura de Kevin («EoO»): línea cantada en español
    // alternada con su traducción codificada en Base64.
    val encodedAlt = parseEmbeddedLyrics(
        "<02:20.000>Rompe la calle siempre que sale\n" +
            "SSBsaWtlIHlvdSAnY2F1c2Ugd2UncmUgdGhlIHNhbWU=\n" +
            "<02:23.000>Me gusta porque tú y yo somos iguales\n" +
            "V2UncmUgYWx3YXlzIGNyYXZpbmcgcGVycmVvLCBFb08=\n" +
            "<02:27.000>Siempre queremos perreo, EoO"
    )
    check("Base64 alternado fuera, queda lo cantado",
        encodedAlt.synced && encodedAlt.lines.size == 3 &&
            encodedAlt.lines[1].text ==
            "Me gusta porque tú y yo somos iguales" &&
            encodedAlt.lines.none {
                it.text.contains("SSBsaWtl") ||
                    it.text.contains("V2UncmUg")
            })
    val encodedTimed = parseLrc(
        "[00:05.00]Hola mundo otra vez\n" +
            "[00:07.00]SSBsaWtlIHlvdSAnY2F1c2Ugd2UncmUgdGhlIHNhbWU=\n" +
            "[00:09.00]Seguimos cantando"
    )
    check("Base64 con tiempo también fuera",
        encodedTimed.lines.size == 2 &&
            encodedTimed.lines[1].text == "Seguimos cantando")
    // Toda la letra codificada: se muestra decodificada,
    // nunca la cadena cruda.
    val onlyEncoded = parseEmbeddedLyrics(
        "SSBsaWtlIHlvdSAnY2F1c2Ugd2UncmUgdGhlIHNhbWU=\n" +
            "V2UncmUgYWx3YXlzIGNyYXZpbmcgcGVycmVvLCBFb08="
    )
    check("solo Base64 se muestra decodificado",
        onlyEncoded.lines.size == 2 &&
            onlyEncoded.lines[0].text ==
            "I like you 'cause we're the same" &&
            onlyEncoded.lines[1].text ==
            "We're always craving perreo, EoO")
    // Palabras legítimas: cortas o largas sin forma Base64
    // con texto decodificable se conservan tal cual.
    val legitWords = parseEmbeddedLyrics(
        "EoO\n" +
            "supercalifragilisticoespialidoso\n" +
            "Cantamos una palabra larguisima12345 sin parar"
    )
    check("palabra legítima no se come",
        legitWords.lines.size == 3 &&
            legitWords.lines[0].text == "EoO" &&
            legitWords.lines[1].text ==
            "supercalifragilisticoespialidoso")

    eq("bits 16", pcmBitsLabel(2), "16 bits")
    eq("bits 24", pcmBitsLabel(21), "24 bits")
    eq("44.1 kHz", sampleRateLabel(44100), "44.1 kHz")
    eq("48 kHz", sampleRateLabel(48000), "48 kHz")
    // Beta7 Audio: sin extensión y descripción FLAC/MP3.
    eq("audio sin extensión", AudioMetaModel.displayName("Golden.flac"), "Golden")
    eq("audio puntos en nombre", AudioMetaModel.displayName("a.b.MP3"), "a.b")
    eq("descripción FLAC", AudioMetaModel.subtitle("flac", 192000, 194000), "FLAC · 192 kHz · 3:14")
    eq("descripción MP3", AudioMetaModel.subtitle("mp3", 44100, 65000), "MP3 · 44.1 kHz · 1:05")
    eq("descripción no FLAC/MP3", AudioMetaModel.subtitle("aac", 48000, 65000), null)
    val flacHead = ByteArray(42)
    "fLaC".toByteArray().copyInto(flacHead)
    flacHead[18] = (48000 ushr 12).toByte()
    flacHead[19] = (48000 ushr 4).toByte()
    flacHead[20] = ((48000 and 0xf) shl 4).toByte()
    eq("FLAC tasa cabecera", AudioMetaModel.parseFlacSampleRate(flacHead), 48000)
    eq("MP3 tasa cabecera", AudioMetaModel.parseMp3SampleRate(
        byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0)), 44100)

    println("Lector Office (v0.3.15)")
    check("docx abre en Pluma",
        isOfficeFile(Item("/x/a.docx", "a.docx", false, 1, 0)))
    check("xlsx abre en Pluma",
        isOfficeFile(Item("/x/a.XLSX", "a.XLSX", false, 1, 0)))
    check("pptx abre en Pluma",
        isOfficeFile(Item("/x/a.pptx", "a.pptx", false, 1, 0)))
    check("doc viejo no abre en Pluma",
        !isOfficeFile(Item("/x/a.doc", "a.doc", false, 1, 0)) &&
            "doc" in OLD_OFFICE_EXTS)
    check("carpeta .docx no es documento",
        !isOfficeFile(Item("/x/a.docx", "a.docx", true, 0, 0)))
    eq("etiqueta Word", officeKindLabel("docx"), "Documento Word")
    eq("etiqueta Excel", officeKindLabel("xlsx"), "Libro de Excel")
    eq("etiqueta PowerPoint", officeKindLabel("pptx"),
        "Presentación PowerPoint")


    println("Impresión Office — zoom y paginación (v0.3.16)")
    eq("zoom se limita a 4x", OfficePrintMath.clampScale(9f), 4f)
    eq("zoom no baja de 1x", OfficePrintMath.clampScale(0.5f), 1f)
    eq("doble toque amplía", OfficePrintMath.doubleTapTarget(1f), 2.5f)
    eq("doble toque regresa", OfficePrintMath.doubleTapTarget(2.5f), 1f)
    val t0 = -100f; val foco = 300f
    val t1 = OfficePrintMath.zoomTranslation(1f, 2f, foco, t0)
    check("zoom anclado al foco",
        kotlin.math.abs((foco - t1) / 2f - (foco - t0)) < 0.01f,
        "(t1=$t1)")
    eq("contenido chico se centra",
        OfficePrintMath.clampTranslation(50f, 400f, 200f), 100f)
    eq("sin hueco a la izquierda",
        OfficePrintMath.clampTranslation(30f, 400f, 800f), 0f)
    eq("sin hueco a la derecha",
        OfficePrintMath.clampTranslation(-900f, 400f, 800f), -400f)
    eq("paginación por alturas",
        OfficePrintMath.paginate(listOf(60f, 60f, 60f), 130f),
        listOf(0..1, 2..2))
    eq("salto de página fuerza hoja",
        OfficePrintMath.paginate(listOf(10f, 10f, 10f), 100f, setOf(2)),
        listOf(0..1, 2..2))
    eq("bloque gigante va solo, sin ciclo",
        OfficePrintMath.paginate(listOf(500f, 10f), 100f),
        listOf(0..0, 1..1))
    check("ancho columna Excel a puntos",
        OfficePrintMath.excelColWidthPt(20.0) == 108.75)
    check("ajuste solo encoge",
        OfficePrintMath.fitWidthFactor(100.0, 200.0) == 1.0 &&
            OfficePrintMath.fitWidthFactor(400.0, 200.0) == 0.5)
    // v0.3.17: hoja completa visible, vertical u horizontal.
    val availW = 1000.0; val availH = 1600.0
    val sVert = OfficePrintMath.fitPageScale(availW, availH, 612.0, 792.0)
    check("hoja vertical completa sin corte",
        612.0 * sVert <= availW + 0.01 && 792.0 * sVert <= availH + 0.01 &&
            kotlin.math.abs(612.0 * sVert - availW) < 0.01)
    val sHoriz = OfficePrintMath.fitPageScale(availW, availH, 792.0, 612.0)
    check("hoja horizontal completa sin corte",
        792.0 * sHoriz <= availW + 0.01 && 612.0 * sHoriz <= availH + 0.01 &&
            kotlin.math.abs(792.0 * sHoriz - availW) < 0.01)
    val sAlta = OfficePrintMath.fitPageScale(availW, 1200.0, 612.0, 792.0)
    check("hoja vertical manda el alto, centrada sin corte",
        612.0 * sAlta < availW &&
            kotlin.math.abs(792.0 * sAlta - 1200.0) < 0.01)
    val sSlide = OfficePrintMath.fitPageScale(availW, availH, 960.0, 540.0)
    check("diapositiva 16:9 completa",
        960.0 * sSlide <= availW + 0.01 && 540.0 * sSlide <= availH + 0.01)


    println("Archivos ocultos (v0.3.18, punto 6)")
    val raiz = "/storage/emulated/0"
    fun itemAt(path: String) = Item(path, path.substringAfterLast('/'), false, 0, 0)
    check("nombre con punto es oculto", Catalog.isHiddenName(".secreto"))
    check("nombre normal no", !Catalog.isHiddenName("foto.jpg"))
    check("punto solo no", !Catalog.isHiddenName("."))
    check("oculto en raíz",
        Catalog.isHidden(itemAt("$raiz/.oculto.jpg"), raiz))
    check("dentro de carpeta oculta",
        Catalog.isHidden(itemAt("$raiz/.privado/foto.jpg"), raiz))
    check("visible normal no es oculto",
        !Catalog.isHidden(itemAt("$raiz/DCIM/foto.jpg"), raiz))
    val mezcla = listOf(
        itemAt("$raiz/DCIM/foto.jpg"),
        itemAt("$raiz/.oculto.jpg"),
        itemAt("$raiz/Pictures/.thumbnails/mini.jpg"),
        itemAt("$raiz/Download/app.apk")
    )
    eq("sin mostrar ocultos quedan los visibles",
        Catalog.visible(mezcla, false, raiz).size, 2)
    eq("mostrando ocultos salen todos",
        Catalog.visible(mezcla, true, raiz).size, 4)
    // .thumbnails fuera de categorías siempre, aun con ocultos.
    val catImg = CATEGORIES.first { it.title == "Imágenes" }
    eq("conteo sin ocultos ni miniaturas",
        Catalog.scanCount(catImg, mezcla, raiz, false), 1)
    eq("conteo con ocultos, miniaturas siguen fuera",
        Catalog.scanCount(catImg, mezcla, raiz, true), 2)
    eq("lista categoría con ocultos sin miniaturas",
        Catalog.scanCategoryList(catImg, mezcla, raiz, true).size, 2)

    println("Respaldo exportable (v0.3.18, punto 5)")
    val respaldo = PlumaBackup(
        favorites = listOf(
            "/storage/emulated/0/DCIM/foto \"especial\".jpg",
            "/storage/emulated/0/Música/canción.flac"
        ),
        theme = 2, sort = 1, grid = true, showHidden = true,
        readerFont = 18f, albumsImages = false, albumsVideos = true,
        officePrintDocx = true, officePrintXlsx = false,
        officePrintPptx = true
    )
    val json = buildPlumaBackupJson(respaldo, "0.3.18")
    eq("respaldo ida y vuelta", parsePlumaBackupJson(json), respaldo)
    eq("archivo ajeno rechazado",
        parsePlumaBackupJson("{\"app\": \"Otra\", \"kind\": \"respaldo\"}"),
        null)
    eq("texto cualquiera rechazado",
        parsePlumaBackupJson("hola Kevin"), null)
    eq("sin favoritos en el archivo, rechazado",
        parsePlumaBackupJson(
            "{\"app\": \"Pluma Files\", \"kind\": \"respaldo\"," +
                " \"theme\": 0, \"sort\": 0}"
        ), null)
    eq("tema fuera de rango rechazado",
        parsePlumaBackupJson(json.replace("\"theme\": 2", "\"theme\": 9")),
        null)

    println("Diagnóstico general (v0.3.18, puntos 4+16)")
    eq("ruta personal tapada",
        sanitizeDiagnosticText(
            "falló /storage/emulated/0/DCIM/secreto.jpg al abrir"
        ), "falló [ruta] al abrir")
    val diagTxt = formatPlumaDiagnostic(
        "Música",
        IllegalStateException("boom /data/user/0/x"),
        "0.3.18", "2026-12-15 20:43"
    )
    check("diagnóstico con versión y zona",
        diagTxt.contains("Pluma Files 0.3.18") && diagTxt.contains("Sección: Música"))
    check("diagnóstico sin rutas", !diagTxt.contains("/data/"))
    val enMusica = RuntimeException("x").apply {
        stackTrace = arrayOf(
            StackTraceElement(
                "com.plumafiles.app.MusicActivity", "buildUi",
                "Music.kt", 728
            )
        )
    }
    eq("zona desde la pila", PlumaDiagnostics.zoneFromStack(enMusica),
        "Música")


    println("Ecualizador en Rust (v0.3.26)")
    check("preajustes con 10 bandas en rango",
        EQ_PRESETS.all { it.bandsDb.size == 10 &&
            it.bandsDb.all { b -> b in -15f..15f } &&
            it.preampDb in 0f..18f })
    eq("preajustes pedidos por Kevin",
        EQ_PRESETS.map { it.preset },
        listOf("Plano", "Rock", "Pop", "Jazz", "Clásica",
            "Electrónica", "Hip hop", "Graves+", "Agudos+",
            "Vocal", "Acústica"))
    val eqAjuste = EqSettings(
        enabled = true, preset = "Personalizado", preampDb = 3f,
        bandsDb = listOf(8f, 7f, 5f, 3f, 1f, 0f, -1f, 2f, 4f, 6f),
        bassPct = 72f, treblePct = 58f, limiter = true,
        balance = -20f, widthPct = 130f
    )
    eq("ecualizador ida y vuelta",
        EqSettings.parse(eqAjuste.serialize()), eqAjuste)
    // v0.3.36: ningún preajuste baja el preamp como
    // compensación; EQ encendido no suena más bajo.
    check("preajustes sin compensación de preamp",
        EQ_PRESETS.all { it.preampDb == 0f })
    val rockViejo = EqSettings.parse(
        "2;1;Rock;-2.0;5,4,3,2,-1,-2,1,3,4,5;16.0;12.0;1;0.0;100.0")
    check("preajuste viejo migra preamp a 0",
        rockViejo?.preampDb == 0f, "(obtuvo=$rockViejo)")
    val personalizado = EqSettings.parse(
        "2;1;Personalizado;-3.0;0,0,0,0,0,0,0,0,0,0;0.0;0.0;1;0.0;100.0")
    // Beta8: preamp sin menos; un -3 guardado sube a 0.
    check("personalizado preamp negativo sube a 0",
        personalizado?.preampDb == 0f, "(obtuvo=$personalizado)")
    // v0.3.38: preajuste viejo guardado migra solo a la
    // versión suave; tocado a mano no se toca.
    val rockGuardado = EqSettings(
        preset = "Rock",
        bandsDb = listOf(5f, 4f, 3f, 2f, -1f, -2f, 1f, 3f, 4f, 5f),
        bassPct = 16f, treblePct = 12f, balance = 10f)
    val rockMigrado = EqSettingsStore.migrateOldPreset(rockGuardado)
    check("preajuste viejo migra a suave conservando balance",
        rockMigrado.bandsDb ==
            EQ_PRESETS.first { it.preset == "Rock" }.bandsDb &&
            rockMigrado.balance == 10f,
        "(obtuvo=$rockMigrado)")
    val rockTocado = rockGuardado.copy(bassPct = 40f)
    check("preajuste tocado a mano no migra",
        EqSettingsStore.migrateOldPreset(rockTocado) == rockTocado)
    val plano = EQ_PRESETS.first { it.preset == "Plano" }
    check("plano todo en neutro",
        plano.preampDb == 0f && plano.bandsDb.all { it == 0f } &&
            plano.bassPct == 0f && plano.treblePct == 0f &&
            plano.balance == 0f && plano.widthPct == 100f)
    val migrado = EqSettings.parse(
        "1;Personalizado;0.0;0,0,0,0,0,0,0,0,0,0;75.0;50.0;1;0.0;100.0")
    check("tono viejo 50 neutro migra a 0",
        migrado?.bassPct == 50f && migrado.treblePct == 0f,
        "(obtuvo=$migrado)")
    eq("ecualizador texto ajeno rechazado",
        EqSettings.parse("hola Kevin"), null)
    check("ecualizador fuera de rango se recorta",
        EqSettings(bandsDb = List(10) { 99f }, preampDb = 99f)
            .sanitized().bandsDb.all { it == 15f })
    // Beta8: preamp 0..+18 dB, solo hacia arriba; el
    // extra sobre +12 solo se aplica según el margen
    // DVC real.
    check("preamp recorta a +18 y conserva +18",
        EqSettings(preampDb = 99f).sanitized().preampDb == 18f &&
            EqSettings(preampDb = 18f).sanitized().preampDb == 18f &&
            EqSettings(preampDb = -99f).sanitized().preampDb == 0f &&
            EqSettings.parse(EqSettings(preampDb = 18f)
                .serialize())?.preampDb == 18f)
    check("preamp efectivo según margen DVC",
        DvcRules.effectivePreampDb(18f, 0f) == 12f &&
            DvcRules.effectivePreampDb(18f, 3f) == 15f &&
            DvcRules.effectivePreampDb(18f, 6f) == 18f &&
            DvcRules.effectivePreampDb(18f, 30f) == 18f &&
            DvcRules.effectivePreampDb(15f, 0f) == 12f &&
            DvcRules.effectivePreampDb(12f, 0f) == 12f &&
            DvcRules.effectivePreampDb(-6f, 0f) == 0f &&
            DvcRules.effectivePreampDb(18f, Float.NaN) == 12f)
    check("curva plana en cero",
        kotlin.math.abs(EqCurve.responseDb(EqSettings(), 1000f)) < 0.01f)
    val curvaBoost = EqCurve.responseDb(
        EqSettings(bandsDb = listOf(
            0f, 0f, 0f, 0f, 0f, 12f, 0f, 0f, 0f, 0f)), 1000f)
    check("curva 1K +12 se acerca a +12",
        curvaBoost > 9f, "(obtuvo=$curvaBoost)")
    val curvaGraves = EqCurve.responseDb(
        EqSettings(bassPct = 100f), 60f)
    check("curva graves sube en 60 Hz",
        curvaGraves > 4f, "(obtuvo=$curvaGraves)")
    val respaldoEq = PlumaBackup(
        favorites = listOf("/storage/emulated/0/Música/canción.flac"),
        theme = 2, sort = 1, grid = true, showHidden = false,
        readerFont = 16f, albumsImages = true, albumsVideos = true,
        officePrintDocx = true, officePrintXlsx = true,
        officePrintPptx = true,
        eqSettings = eqAjuste, eqCustom = eqAjuste
    )
    eq("respaldo con ecualizador ida y vuelta",
        parsePlumaBackupJson(buildPlumaBackupJson(respaldoEq, "0.3.26")),
        respaldoEq)

    println("DVC v1.1.4")
    check("dvc atenuación -6 dB es la mitad",
        kotlin.math.abs(DvcRules.attenuationLinear(-6f) - 0.501f) < 0.01f)
    check("dvc margen parejo hasta 30 dB",
        DvcRules.headroomDb(-24f) == 24f &&
            DvcRules.headroomDb(-40f) == 30f &&
            DvcRules.headroomDb(-15f) == 15f &&
            DvcRules.headroomDb(-9f) == 9f &&
            DvcRules.headroomDb(3f) == 0f)
    check("dvc solo con margen",
        DvcRules.shouldEngage(10, 15) &&
            !DvcRules.shouldEngage(15, 15) &&
            !DvcRules.shouldEngage(0, 15))
    check("dvc bajar volumen traslada el paso",
        DvcRules.adjustedSavedIndex(10, 14, 15) == 9 &&
            DvcRules.adjustedSavedIndex(1, 0, 15) == 0)
    check("dvc curva según salida real, no altavoz",
        DvcRules.chooseDeviceType(
            listOf(2, 8), listOf(8, 3, 2), 2) == 8 &&
            DvcRules.chooseDeviceType(
                listOf(2), listOf(8, 3, 2), 2) == 2 &&
            DvcRules.chooseDeviceType(
                emptyList(), listOf(8), 2) == 2)
    check("dvc resto solo si sigue al máximo",
        DvcRules.shouldRestoreLeftover(15, 15, 10) &&
            !DvcRules.shouldRestoreLeftover(12, 15, 10) &&
            !DvcRules.shouldRestoreLeftover(15, 15, -1) &&
            !DvcRules.shouldRestoreLeftover(15, 15, 16) &&
            !DvcRules.shouldRestoreLeftover(0, 0, 0))

    // Beta5: calibración por salida. Curva de ejemplo
    // tipo DAC USB: pasos de 1.5 dB arriba, más grandes
    // abajo, mute en -infinito como reporta Android.
    println("DVC calibración por salida (v1.1.4)")
    val curvaUsb = DvcRules.sanitizeCurve(
        listOf(
            Float.NEGATIVE_INFINITY, -42f, -36f, -31f,
            -27f, -24f, -21f, -18.5f, -16f, -13.5f,
            -11f, -8.5f, -6f, -4f, -1.5f, 0f
        ), 15)
    check("dvc curva se normaliza al máximo en 0 dB",
        curvaUsb != null && curvaUsb[15] == 0f &&
            curvaUsb[14] == -1.5f && curvaUsb[10] == -11f)
    check("dvc curva mute queda en el piso, no en 0",
        curvaUsb != null &&
            curvaUsb[0] == DvcRules.MIN_CURVE_DB)
    check("dvc curva monótona aunque mida raro",
        DvcRules.sanitizeCurve(
            listOf(-30f, -20f, -25f, 0f), 3
        ) == listOf(-30f, -20f, -20f, 0f))
    check("dvc curva plana no es calibración",
        DvcRules.sanitizeCurve(List(16) { 0f }, 15) == null &&
            DvcRules.sanitizeCurve(
                listOf(-0.5f, -0.2f, 0f), 2) == null)
    check("dvc curva inválida se rechaza",
        DvcRules.sanitizeCurve(listOf(-10f, 0f), 15) == null &&
            DvcRules.sanitizeCurve(
                listOf(-10f, Float.NaN, 0f), 2) == null &&
            DvcRules.sanitizeCurve(
                listOf(-10f, Float.POSITIVE_INFINITY), 1
            ) == null &&
            DvcRules.sanitizeCurve(emptyList(), 0) == null)
    check("dvc curva guardada ida y vuelta",
        curvaUsb != null &&
            DvcRules.decodeCurve(
                DvcRules.encodeCurve(curvaUsb, 15), 15
            ) == curvaUsb)
    check("dvc curva se invalida si cambia el máximo",
        curvaUsb != null &&
            DvcRules.decodeCurve(
                DvcRules.encodeCurve(curvaUsb, 15), 25
            ) == null &&
            DvcRules.decodeCurve("basura", 15) == null &&
            DvcRules.decodeCurve(null, 15) == null &&
            DvcRules.encodeCurve(curvaUsb, 25) == null)
    check("dvc atenuación calibrada manda sobre aproximación",
        curvaUsb != null &&
            DvcRules.curveDbAt(curvaUsb, 10, 15) == -11f &&
            DvcRules.approxAttenuationDb(10, 15) > -8f &&
            DvcRules.curveDbAt(curvaUsb, 10, 25) == null &&
            DvcRules.curveDbAt(null, 10, 15) == null)
    check("dvc margen calibrado parejo hasta 30 dB",
        curvaUsb != null &&
            DvcRules.headroomDb(
                DvcRules.curveDbAt(curvaUsb, 5, 15)!!
            ) == 24f &&
            DvcRules.headroomDb(
                DvcRules.curveDbAt(curvaUsb, 1, 15)!!
            ) == 30f)
    check("dvc aproximación mute es piso, no todo volumen",
        DvcRules.approxAttenuationDb(0, 15) ==
            DvcRules.MIN_CURVE_DB &&
            DvcRules.approxAttenuationDb(15, 15) == 0f)
    // Aparcado un paso bajo el máximo con la
    // atenuación compensando ese paso exacto: la
    // sonoridad pedida y el margen no cambian, pero
    // ambas teclas se detectan.
    val estadoBase = if (curvaUsb != null) {
        DvcRules.stateForSavedIndex(10, 15, curvaUsb)
    } else {
        null
    }
    check("dvc aparca un paso bajo el máximo compensado",
        estadoBase != null && estadoBase.parkedIndex == 14 &&
            estadoBase.intendedDb == -11f &&
            estadoBase.attenuationDb == -9.5f &&
            DvcRules.headroomDb(estadoBase.intendedDb) == 11f)
    // Paso chico: cada pulsación vale el paso de la
    // curva al nivel de Kevin (2.5 dB a su nivel), en
    // ambas direcciones, y bajar+subir regresa exacto.
    val pasoAbajo = if (curvaUsb != null) {
        DvcRules.translateVolumeChange(
            10, 13, 14, 15, curvaUsb, -11f)
    } else {
        null
    }
    check("dvc paso chico baja en dB de su nivel",
        pasoAbajo != null &&
            pasoAbajo.move == DvcMove.USER_STEP &&
            pasoAbajo.savedIndex == 9 &&
            pasoAbajo.intendedDb == -13.5f &&
            pasoAbajo.parkedIndex == 14 &&
            pasoAbajo.attenuationDb == -12f)
    val pasoArriba = if (curvaUsb != null && pasoAbajo != null) {
        DvcRules.translateVolumeChange(
            pasoAbajo.savedIndex, 15, pasoAbajo.parkedIndex,
            15, curvaUsb, pasoAbajo.intendedDb)
    } else {
        null
    }
    check("dvc subir regresa exacto, sin trinquete",
        pasoArriba != null &&
            pasoArriba.move == DvcMove.USER_STEP &&
            pasoArriba.savedIndex == 10 &&
            pasoArriba.intendedDb == -11f)
    check("dvc dos pasos de golpe bajan dos niveles",
        curvaUsb != null &&
            DvcRules.translateVolumeChange(
                10, 12, 14, 15, curvaUsb, -11f
            ).let {
                it.move == DvcMove.USER_STEP &&
                    it.savedIndex == 8 &&
                    it.intendedDb == -16f
            })
    check("dvc subir hasta el máximo aparca al máximo",
        curvaUsb != null &&
            DvcRules.translateVolumeChange(
                14, 15, 14, 15, curvaUsb, -1.5f
            ).let {
                it.savedIndex == 15 &&
                    it.intendedDb == 0f &&
                    it.parkedIndex == 15 &&
                    it.attenuationDb == 0f
            } &&
            DvcRules.translateVolumeChange(
                15, 14, 15, 15, curvaUsb, 0f
            ).let {
                it.savedIndex == 14 &&
                    it.intendedDb == -1.5f &&
                    it.parkedIndex == 14
            })
    // Bug v1.1.4 «al activar EQ baja a los milisegundos»:
    // si aparcar no pega en el DAC, current sigue en el
    // índice guardado. Eso no es una bajada de Kevin:
    // reintento y luego desenganche, sin corromper el
    // guardado ni la atenuación en ningún tick.
    check("dvc aparcado que no pega no corrompe",
        curvaUsb != null &&
            DvcRules.translateVolumeChange(
                10, 10, 14, 15, curvaUsb, -11f,
                parkVerified = false, parkFailures = 0
            ).let {
                it.move == DvcMove.PARK_RETRY &&
                    it.savedIndex == 10 &&
                    it.intendedDb == -11f &&
                    it.attenuationDb == -9.5f
            } &&
            DvcRules.translateVolumeChange(
                10, 10, 14, 15, curvaUsb, -11f,
                parkVerified = false, parkFailures = 1
            ).let {
                it.move == DvcMove.PARK_FAILED &&
                    it.savedIndex == 10 &&
                    it.intendedDb == -11f
            })
    // Caída grande a otro índice (slider, perilla del
    // DAC, reseteo): re-baseline a ese índice, sin
    // aplicar el delta sobre el guardado viejo.
    check("dvc caída grande re-baselinea sin corromper",
        curvaUsb != null &&
            DvcRules.translateVolumeChange(
                10, 5, 14, 15, curvaUsb, -11f,
                parkVerified = true
            ).let {
                it.move == DvcMove.REBASELINE &&
                    it.savedIndex == 5 &&
                    it.intendedDb == -24f &&
                    it.parkedIndex == 14 &&
                    it.attenuationDb == -22.5f
            } &&
            DvcRules.translateVolumeChange(
                10, 10, 14, 15, curvaUsb, -11f,
                parkVerified = true
            ).let {
                it.move == DvcMove.REBASELINE &&
                    it.savedIndex == 10 &&
                    it.intendedDb == -11f
            })
    check("dvc sin curva paso chico por índice",
        DvcRules.translateVolumeChange(
            10, 13, 14, 15, null,
            DvcRules.approxAttenuationDb(10, 15)
        ).let {
            it.move == DvcMove.USER_STEP &&
                it.savedIndex == 9 &&
                it.intendedDb ==
                    DvcRules.approxAttenuationDb(9, 15)
        })
    // Índices de arriba empatados en dB: la tecla no
    // queda muerta, salta al siguiente valor distinto.
    val curvaEmpate = DvcRules.sanitizeCurve(
        listOf(-40f, -20f, -10f, 0f, 0f), 4)
    check("dvc paso de 0 dB no deja la tecla muerta",
        curvaEmpate != null &&
            DvcRules.translateVolumeChange(
                2, 2, 3, 4, curvaEmpate, -10f
            ).let {
                it.savedIndex == 1 &&
                    it.intendedDb == -20f
            })
    check("dvc resto solo donde quedó aparcado",
        DvcRules.shouldRestoreLeftover(14, 15, 10, 14) &&
            !DvcRules.shouldRestoreLeftover(15, 15, 10, 14) &&
            !DvcRules.shouldRestoreLeftover(10, 15, 10, 14) &&
            DvcRules.shouldRestoreLeftover(15, 15, 10))
    check("dvc atenuación no pasa de 0 ni del piso",
        DvcRules.applyVolumeDeltaDb(-1f, 5f, -60f) == 0f &&
            DvcRules.applyVolumeDeltaDb(-59f, -5f, -60f) ==
                -60f &&
            DvcRules.applyVolumeDeltaDb(
                Float.NaN, -1f, -60f).isNaN())
    check("dvc índice cercano empate baja, no sube",
        curvaUsb != null &&
            DvcRules.nearestIndexForDb(curvaUsb, -12.25f) == 9 &&
            DvcRules.nearestIndexForDb(curvaUsb, 0f) == 15 &&
            DvcRules.nearestIndexForDb(curvaUsb, -99f) == 0)
    check("dvc clave por identidad de salida",
        DvcRules.calibrationKey(11, "UGREEN CM721", "") ==
            DvcRules.calibrationKey(
                11, "  ugreen   cm721 ", null) &&
            DvcRules.calibrationKey(11, "UGREEN CM721", "") !=
                DvcRules.calibrationKey(11, "Otro DAC", "") &&
            DvcRules.calibrationKey(11, "UGREEN CM721", "") !=
                DvcRules.calibrationKey(8, "UGREEN CM721", "") &&
            DvcRules.calibrationKey(11, null, null) ==
                DvcRules.calibrationKey(11, "", "") &&
            DvcRules.calibrationKey(8, "Audífonos", "AA:BB") !=
                DvcRules.calibrationKey(8, "Audífonos", "CC:DD"))
    check("dvc salida USB se reconoce, otra no",
        DvcRules.isUsbOutput(DvcRules.TYPE_USB_DEVICE) &&
            DvcRules.isUsbOutput(DvcRules.TYPE_USB_HEADSET) &&
            DvcRules.isUsbOutput(DvcRules.TYPE_USB_ACCESSORY) &&
            !DvcRules.isUsbOutput(8) &&
            !DvcRules.isUsbOutput(2) &&
            !DvcRules.isUsbOutput(3))
    val curvaGraves50 = EqCurve.responseDb(
        EqSettings(bassPct = 50f), 60f)
    check("curva graves 50 con cuerpo en 60 Hz",
        curvaGraves50 > 3.5f, "(obtuvo=$curvaGraves50)")

    // Beta DVC pulida: atenuación en muestras float con
    // rampa (Media3 ignora setVolume con el mismo valor).
    run {
        val buf = java.nio.ByteBuffer.allocateDirect(32)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 4) {
            buf.putFloat(i * 8, 1f)
            buf.putFloat(i * 8 + 4, -1f)
        }
        buf.position(0)
        buf.limit(32)
        FloatPcm.scaleFloatInPlace(buf, 2, 1f, 0.5f)
        check("dvc rampa en muestras llega a la atenuación",
            buf.getFloat(24) == 0.5f &&
                buf.getFloat(28) == -0.5f &&
                buf.position() == 0 && buf.limit() == 32)
        val plano = java.nio.ByteBuffer.allocateDirect(8)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        plano.putFloat(0, 0.25f)
        plano.putFloat(4, -0.25f)
        plano.position(0)
        plano.limit(8)
        FloatPcm.scaleFloatInPlace(plano, 2, 1f, 1f)
        check("dvc ganancia 1 no toca las muestras",
            plano.getFloat(0) == 0.25f && plano.getFloat(4) == -0.25f)
    }

    check("bandas ±15 conservan y recortan",
        EqSettings(bandsDb = List(10) { 15f }).sanitized().bandsDb.all { it == 15f } &&
            EqSettings(bandsDb = List(10) { -99f }).sanitized().bandsDb.all { it == -15f })
    check("hi-res solo float sobre 48 kHz sin offload",
        HiResRules.shouldRequest(96000, 4, false, false) &&
            !HiResRules.shouldRequest(48000, 4, false, false) &&
            !HiResRules.shouldRequest(96000, 2, false, false) &&
            !HiResRules.shouldRequest(96000, 4, false, true) &&
            HiResRules.label(96000, true, false) == "hi-res directo" &&
            HiResRules.label(96000, false, true) == "hi-res no concedido")

    println("Crossfade (v0.3.28)")
    eq("crossfade por defecto 3 s", CrossfadeRules.DEFAULT_SECONDS, 3)
    eq("crossfade se recorta a 10", CrossfadeRules.sanitize(99), 10)
    eq("crossfade apagado", CrossfadeRules.label(0), "Apagado")
    check("empalme arranca al quedar la duración",
        CrossfadeRules.shouldStart(3000, 180000, 3, true, true))
    check("sin empalme si aún falta mucho",
        !CrossfadeRules.shouldStart(60000, 180000, 3, true, true))
    check("sin empalme apagado",
        !CrossfadeRules.shouldStart(1000, 180000, 0, true, true))
    check("sin empalme sin siguiente en cola",
        !CrossfadeRules.shouldStart(1000, 180000, 3, false, true))
    check("sin empalme en pausa",
        !CrossfadeRules.shouldStart(1000, 180000, 3, true, false))
    check("sin empalme en canción muy corta",
        !CrossfadeRules.shouldStart(1000, 5000, 3, true, true))
    val (out0, in0) = CrossfadeRules.volumes(0f)
    val (outMid, inMid) = CrossfadeRules.volumes(0.5f)
    val (out1, in1) = CrossfadeRules.volumes(1f)
    check("volúmenes del empalme potencia constante",
        out0 == 1f && in0 == 0f && out1 < 0.001f && in1 > 0.999f &&
            kotlin.math.abs(outMid * outMid + inMid * inMid - 1f) < 0.001f)
    check("reserva se prepara antes del empalme",
        CrossfadeRules.shouldPrepare(9000, 180000, 3, true, true) &&
            !CrossfadeRules.shouldPrepare(60000, 180000, 3, true, true) &&
            !CrossfadeRules.shouldPrepare(9000, 180000, 0, true, true) &&
            !CrossfadeRules.shouldPrepare(9000, 180000, 3, false, true) &&
            !CrossfadeRules.shouldPrepare(9000, 5000, 3, true, true))
    check("reserva usa el procesador EQ contrario",
        CrossfadeRules.standbyUsesCrossfadeProcessor(false) &&
            !CrossfadeRules.standbyUsesCrossfadeProcessor(true))

    val respaldoCrossfade = respaldoEq.copy(crossfadeSeconds = 7)
    eq("respaldo con crossfade ida y vuelta",
        parsePlumaBackupJson(
            buildPlumaBackupJson(respaldoCrossfade, "0.3.28")
        )?.crossfadeSeconds, 7)

    println("Red de seguridad de reproducción (v0.3.29)")
    check("fallo de crossfade reintenta con un reproductor",
        PlaybackRecoveryRules.shouldRetrySingle(
            alreadyRetried = false, crossfadeRouteUsed = true))
    check("reintento solo una vez, sin bucle",
        !PlaybackRecoveryRules.shouldRetrySingle(
            alreadyRetried = true, crossfadeRouteUsed = true))
    check("sin crossfade no hay reintento que valga",
        !PlaybackRecoveryRules.shouldRetrySingle(
            alreadyRetried = false, crossfadeRouteUsed = false))
    check("causa de decodificación en español con código",
        PlaybackRecoveryRules.causeForCode(3003)
            .contains("decodificar") &&
            PlaybackRecoveryRules.causeForCode(3003)
                .contains("3003"))
    check("causa de lectura en español con código",
        PlaybackRecoveryRules.causeForCode(2005)
            .contains("leer el archivo"))
    check("causa desconocida conserva el código",
        PlaybackRecoveryRules.causeForCode(9999)
            .contains("9999"))
    // Regresión v0.3.30 (diagnóstico real de Kevin):
    // cola de 247 con 0 items cargados al abrir lanzaba
    // IllegalArgumentException en setShuffleOrder.
    check("orden 247 no cabe con 0 items cargados",
        !PlaybackRecoveryRules.shuffleOrderFits(247, 0))
    check("orden 247 cabe con 247 items cargados",
        PlaybackRecoveryRules.shuffleOrderFits(247, 247))
    check("orden viejo no cabe si la cola cambió de tamaño",
        !PlaybackRecoveryRules.shuffleOrderFits(247, 1119) &&
            !PlaybackRecoveryRules.shuffleOrderFits(1119, 247))
    check("orden vacío nunca se fija",
        !PlaybackRecoveryRules.shuffleOrderFits(0, 0))

    println("Pull-to-refresh (v0.3.26)")
    eq("sin arrastre no hay desplazamiento",
        PullRefreshMath.offsetForDrag(0f, 2f), 0f)
    check("resistencia de la mitad",
        PullRefreshMath.offsetForDrag(200f, 2f) == 100f)
    check("tope de desplazamiento",
        PullRefreshMath.offsetForDrag(100_000f, 2f) == 300f)
    check("umbral para soltar y actualizar",
        PullRefreshMath.shouldRefresh(72f * 2f, 2f) &&
            !PullRefreshMath.shouldRefresh(71f * 2f, 2f))
    check("progreso del indicador topado",
        PullRefreshMath.progress(10_000f, 2f) == 1f)

    println("Búsqueda en línea (v0.3.26)")
    check("casilla marcada en Inicio",
        InlineSearchRules.defaultEverywhere(isHome = true))
    check("casilla desmarcada en carpeta/categoría",
        !InlineSearchRules.defaultEverywhere(isHome = false))
    check("casilla visible al enfocar",
        InlineSearchRules.checkboxVisible(focused = true, query = ""))
    check("casilla visible con texto",
        InlineSearchRules.checkboxVisible(focused = false, query = "molotov"))
    check("casilla oculta sin foco ni texto",
        !InlineSearchRules.checkboxVisible(focused = false, query = ""))
    check("coincidencia sin mayúsculas",
        InlineSearchRules.matches("Molotov.flac", "molotov"))
    check("sin coincidencia",
        !InlineSearchRules.matches("canción.flac", "molotov"))
    check("resultados se pintan en sitio, sin cerrar teclado",
        InlineSearchRules.swapBodyInPlace(
            hasBodySlot = true, sameScreen = true))
    check("sin hueco de cuerpo se reconstruye la pantalla",
        !InlineSearchRules.swapBodyInPlace(
            hasBodySlot = false, sameScreen = true))
    check("otra pantalla no intercambia el cuerpo",
        !InlineSearchRules.swapBodyInPlace(
            hasBodySlot = true, sameScreen = false))
    check("consulta vacía no coincide",
        !InlineSearchRules.matches("canción.flac", "  "))



    println("Escaneo perezoso (v0.3.32)")
    check("Recientes necesita índice",
        ScanPolicy.needsIndex("RECENT"))
    check("Grandes necesita índice",
        ScanPolicy.needsIndex("LARGE"))
    check("Inicio no necesita índice",
        !ScanPolicy.needsIndex("HOME"))
    check("categoría no necesita índice",
        !ScanPolicy.needsIndex("CATEGORY"))
    check("abrir a Inicio no escanea",
        !ScanPolicy.shouldScanOnResume(
            hasCache = false, wanted = false,
            topNeedsIndex = false, globalSearchActive = false))
    check("abrir a música no escanea",
        !ScanPolicy.shouldScanOnResume(
            hasCache = false, wanted = false,
            topNeedsIndex = ScanPolicy.needsIndex("CATEGORY"),
            globalSearchActive = false))
    check("Recientes sí escanea al entrar",
        ScanPolicy.shouldScanOnResume(
            hasCache = false, wanted = false,
            topNeedsIndex = true, globalSearchActive = false))
    check("búsqueda global sí escanea",
        ScanPolicy.shouldScanOnResume(
            hasCache = false, wanted = false,
            topNeedsIndex = false, globalSearchActive = true))
    check("índice ya pedido se mantiene al volver",
        ScanPolicy.shouldScanOnResume(
            hasCache = false, wanted = true,
            topNeedsIndex = false, globalSearchActive = false))
    check("con índice listo no re-escanea al volver",
        !ScanPolicy.shouldScanOnResume(
            hasCache = true, wanted = true,
            topNeedsIndex = true, globalSearchActive = true))
    check("cambio MediaStore sin índice no crea escaneo",
        !ScanPolicy.shouldAutoRescan(wanted = false, hasCache = false))
    check("cambio MediaStore con índice sí re-escanea",
        ScanPolicy.shouldAutoRescan(wanted = true, hasCache = true))
    check("invalidar sin índice no escanea",
        !ScanPolicy.invalidateStartsScan(
            wanted = false, hasCache = false))
    check("invalidar con índice en uso sí re-escanea",
        ScanPolicy.invalidateStartsScan(wanted = true, hasCache = false))

    println("Medición de rendimiento (v0.3.32)")
    val perfTxt = formatPlumaPerf("0.3.32", 850, 4200, 45678, 96, 512)
    check("rendimiento dice arranque en frío",
        perfTxt.contains("850 ms"))
    check("rendimiento dice escaneo y elementos",
        perfTxt.contains("4,200 ms (4.2 s)") &&
            perfTxt.contains("45,678 elementos"))
    check("rendimiento dice memoria heap",
        perfTxt.contains("96 de 512 MB"))
    check("rendimiento sin rutas",
        !perfTxt.contains("/storage/"))
    // Arranque v1.1.4 (diagnóstico Kevin v1.1.4: 30,376 ms
    // contra 135 ms): proceso nacido antes en segundo
    // plano no infla la medición, y la cola guardada se
    // restaura tras el primer pintado, una sola vez.
    check("arranque v1.1.4: frío real se mide del proceso",
        StartupRules.coldStartMs(
            appStartMs = 1000, activityStartMs = 1100,
            firstRenderMs = 1235) == 235L)
    check("arranque v1.1.4: proceso previo no infla a 30 s",
        StartupRules.coldStartMs(
            appStartMs = 1000, activityStartMs = 31000,
            firstRenderMs = 31135) == 135L)
    check("arranque v1.1.4: sin actividad se mide del proceso",
        StartupRules.coldStartMs(
            appStartMs = 1000, activityStartMs = 0,
            firstRenderMs = 1135) == 135L)
    check("arranque v1.1.4: cola se restaura una vez tras pintar",
        StartupRules.shouldRestoreSavedQueue(
            alreadyTried = false, queueEmpty = true,
            activityAlive = true) &&
            !StartupRules.shouldRestoreSavedQueue(
                alreadyTried = true, queueEmpty = true,
                activityAlive = true) &&
            !StartupRules.shouldRestoreSavedQueue(
                alreadyTried = false, queueEmpty = false,
                activityAlive = true) &&
            !StartupRules.shouldRestoreSavedQueue(
                alreadyTried = false, queueEmpty = true,
                activityAlive = false))

    // Humo de reproducción (v0.3.32, punto 16): la regla
    // verificable de cada entrega que toque Music.kt.
    // Apertura de cola + orden aleatorio válido + empalme
    // en un solo bloque, con los tamaños reales de Kevin.
    println("Humo de reproducción (v0.3.32)")
    check("humo: cola 247 abre con orden válido tras cargar",
        PlaybackRecoveryRules.shuffleOrderFits(247, 247) &&
            !PlaybackRecoveryRules.shuffleOrderFits(247, 0))
    check("humo: cola 1119 abre con orden válido tras cargar",
        PlaybackRecoveryRules.shuffleOrderFits(1119, 1119) &&
            !PlaybackRecoveryRules.shuffleOrderFits(1119, 247))
    check("humo: empalme prepara y arranca a tiempo",
        CrossfadeRules.shouldPrepare(9000, 180000, 3, true, true) &&
            CrossfadeRules.shouldStart(3000, 180000, 3, true, true))
    check("humo: fallo del empalme reintenta una vez y suena",
        PlaybackRecoveryRules.shouldRetrySingle(
            alreadyRetried = false, crossfadeRouteUsed = true) &&
            !PlaybackRecoveryRules.shouldRetrySingle(
                alreadyRetried = true, crossfadeRouteUsed = true))
    // Volumen completo (v0.3.35): el duck no se pega.
    check("humo: duck solo mientras otra app lo pide",
        VolumeRules.duckFactorAfter(
            VolumeRules.Event.DUCK_REQUESTED) == 0.25f)
    check("humo: pausa restaura volumen completo",
        VolumeRules.duckFactorAfter(
            VolumeRules.Event.PAUSED) == 1f &&
            VolumeRules.currentVolume(1f) == 1f)
    check("humo: reanudar sin foco manual restaura 1.0",
        VolumeRules.duckFactorAfter(
            VolumeRules.Event.RESUMED_WITHOUT_MANUAL_FOCUS) == 1f)
    check("humo: empalme terminado o cancelado queda en 1.0",
        VolumeRules.duckFactorAfter(
            VolumeRules.Event.FADE_FINISHED) == 1f &&
            VolumeRules.duckFactorAfter(
                VolumeRules.Event.FADE_CANCELLED) == 1f)
    check("humo: cola nueva y paro restauran 1.0",
        VolumeRules.duckFactorAfter(
            VolumeRules.Event.NEW_QUEUE) == 1f &&
            VolumeRules.duckFactorAfter(
                VolumeRules.Event.STOPPED) == 1f &&
            VolumeRules.duckFactorAfter(
                VolumeRules.Event.FOCUS_LOST) == 1f)
    check("humo: reserva sin compartir procesador EQ",
        CrossfadeRules.standbyUsesCrossfadeProcessor(false) &&
            !CrossfadeRules.standbyUsesCrossfadeProcessor(true))

    // Coordinador de reproducción (v0.3.33): decisiones
    // puras de tick, foco, error y relevo del empalme.
    println("Coordinador de reproducción (v0.3.33)")
    check("coordinador: tick prepara antes del empalme",
        PlaybackCoordinatorRules.tickAction(
            fading = false, fadeProgress = 0f,
            currentEnded = false, playing = true,
            crossfadeBroken = false, remainingMs = 9000,
            durationMs = 180000, fadeSeconds = 3,
            hasNext = true) ==
            PlaybackCoordinatorRules.TickAction.PREPARE_FADE)
    check("coordinador: tick empieza el empalme a tiempo",
        PlaybackCoordinatorRules.tickAction(
            fading = false, fadeProgress = 0f,
            currentEnded = false, playing = true,
            crossfadeBroken = false, remainingMs = 3000,
            durationMs = 180000, fadeSeconds = 3,
            hasNext = true) ==
            PlaybackCoordinatorRules.TickAction.START_FADE)
    check("coordinador: crossfade roto no empalma",
        PlaybackCoordinatorRules.tickAction(
            fading = false, fadeProgress = 0f,
            currentEnded = false, playing = true,
            crossfadeBroken = true, remainingMs = 3000,
            durationMs = 180000, fadeSeconds = 3,
            hasNext = true) ==
            PlaybackCoordinatorRules.TickAction.NONE)
    check("coordinador: empalmando mueve volúmenes",
        PlaybackCoordinatorRules.tickAction(
            fading = true, fadeProgress = 0.5f,
            currentEnded = false, playing = true,
            crossfadeBroken = false, remainingMs = 1500,
            durationMs = 180000, fadeSeconds = 3,
            hasNext = true) ==
            PlaybackCoordinatorRules.TickAction.APPLY_VOLUMES)
    check("coordinador: empalme termina al llegar o acabarse",
        PlaybackCoordinatorRules.tickAction(
            fading = true, fadeProgress = 1f,
            currentEnded = false, playing = true,
            crossfadeBroken = false, remainingMs = 0,
            durationMs = 180000, fadeSeconds = 3,
            hasNext = true) ==
            PlaybackCoordinatorRules.TickAction.FINISH_FADE &&
        PlaybackCoordinatorRules.tickAction(
            fading = true, fadeProgress = 0.4f,
            currentEnded = true, playing = false,
            crossfadeBroken = false, remainingMs = 0,
            durationMs = 180000, fadeSeconds = 3,
            hasNext = true) ==
            PlaybackCoordinatorRules.TickAction.FINISH_FADE)
    // Cola v1.1.4: quitar fácil sin perder la actual.
    check("cola v1.1.4: quitar anterior corre índice, misma canción",
        QueueEditRules.removeDecision(10, 4, 2) ==
            QueueEditRules.RemoveDecision(
                QueueEditRules.RemoveAction.KEEP_CURRENT, 3))
    check("cola v1.1.4: quitar posterior no toca índice",
        QueueEditRules.removeDecision(10, 4, 7) ==
            QueueEditRules.RemoveDecision(
                QueueEditRules.RemoveAction.KEEP_CURRENT, 4))
    check("cola v1.1.4: quitar la que suena salta a siguiente",
        QueueEditRules.removeDecision(10, 4, 4) ==
            QueueEditRules.RemoveDecision(
                QueueEditRules.RemoveAction.SKIP_TO_NEXT, 4))
    check("cola v1.1.4: quitar última sonando salta a anterior",
        QueueEditRules.removeDecision(10, 9, 9) ==
            QueueEditRules.RemoveDecision(
                QueueEditRules.RemoveAction.SKIP_TO_PREVIOUS, 8))
    check("cola v1.1.4: quitar la única detiene",
        QueueEditRules.removeDecision(1, 0, 0) ==
            QueueEditRules.RemoveDecision(
                QueueEditRules.RemoveAction.STOP, -1))
    check("cola v1.1.4: índices inválidos no quitan nada",
        QueueEditRules.removeDecision(10, 4, 10) == null &&
            QueueEditRules.removeDecision(0, 0, 0) == null &&
            QueueEditRules.removeDecision(10, -1, 0) == null)

    // Foco único dueño (v1.1.4, error grave WhatsApp en
    // v1.1.4): secuencia notificación -> cerrar -> foco
    // de vuelta, sin bucle play/pausa.
    run {
        // Sonando con foco ganado; llega WhatsApp (duck):
        // baja volumen, sigue sonando, botón estable.
        var d = AudioFocusRules.onLossDuck(AudioFocusRules.State.GAINED, false)
        check("foco v1.1.4: notificación duck sin pausar",
            d.action == AudioFocusRules.Action.DUCK &&
                d.state == AudioFocusRules.State.DUCKED &&
                d.duckFactor == 0.25f && !d.resumeOnGain)
        check("foco v1.1.4: botón estable en duck",
            AudioFocusRules.playIntent(playWhenReady = true, resumeOnGain = false))
        // Duck repetido: nada.
        d = AudioFocusRules.onLossDuck(d.state, d.resumeOnGain)
        check("foco v1.1.4: duck repetido no hace nada",
            d.action == AudioFocusRules.Action.NONE && d.duckFactor == 0.25f)
        // Kevin cierra la notificación sonando: vuelve el
        // foco, solo restaura volumen, NO reanuda (ya
        // sonaba) y no se re-pide el foco.
        d = AudioFocusRules.onGain(AudioFocusRules.State.DUCKED, false)
        check("foco v1.1.4: cerrar notificación solo des-duck",
            d.action == AudioFocusRules.Action.UNDUCK &&
                d.state == AudioFocusRules.State.GAINED && d.duckFactor == 1f)
        // GAIN duplicado (el que trababa en v1.1.4): nada.
        d = AudioFocusRules.onGain(d.state, d.resumeOnGain)
        check("foco v1.1.4: gain duplicado sin bucle",
            d.action == AudioFocusRules.Action.NONE &&
                d.state == AudioFocusRules.State.GAINED)
        check("foco v1.1.4: play con foco no re-pide foco",
            AudioFocusRules.onUserPlay(AudioFocusRules.State.GAINED, false).action ==
                AudioFocusRules.Action.NONE &&
                AudioFocusRules.onUserPlay(AudioFocusRules.State.DUCKED, false).action ==
                    AudioFocusRules.Action.NONE)
        // Transitorio (llamada/nota de voz): pausa y
        // reanuda una sola vez al volver.
        d = AudioFocusRules.onLossTransient(AudioFocusRules.State.GAINED, false, wantsToPlay = true)
        check("foco v1.1.4: transitorio pausa con reanudar",
            d.action == AudioFocusRules.Action.PAUSE_FOR_FOCUS && d.resumeOnGain)
        check("foco v1.1.4: botón estable en transitorio",
            AudioFocusRules.playIntent(playWhenReady = false, resumeOnGain = true))
        // Transitorio repetido no pisa el reanudar.
        d = AudioFocusRules.onLossTransient(d.state, d.resumeOnGain, wantsToPlay = false)
        check("foco v1.1.4: transitorio repetido conserva reanudar",
            d.action == AudioFocusRules.Action.NONE && d.resumeOnGain)
        d = AudioFocusRules.onGain(d.state, d.resumeOnGain)
        check("foco v1.1.4: gain tras transitorio reanuda una vez",
            d.action == AudioFocusRules.Action.RESUME && !d.resumeOnGain &&
                d.state == AudioFocusRules.State.GAINED)
        check("foco v1.1.4: segundo gain ya no reanuda",
            AudioFocusRules.onGain(d.state, d.resumeOnGain).action == AudioFocusRules.Action.NONE)
        // Kevin pausa durante el transitorio: al volver
        // el foco no arranca sola.
        val paused = AudioFocusRules.onUserPause()
        check("foco v1.1.4: pausa de Kevin cancela reanudar",
            paused.action == AudioFocusRules.Action.ABANDON && !paused.resumeOnGain &&
                AudioFocusRules.onGain(paused.state, paused.resumeOnGain).action ==
                    AudioFocusRules.Action.NONE)
        // Pérdida permanente: pausa sin reanudar.
        d = AudioFocusRules.onLoss()
        check("foco v1.1.4: pérdida permanente sin reanudar",
            d.action == AudioFocusRules.Action.PAUSE_PERMANENT &&
                d.state == AudioFocusRules.State.NONE && !d.resumeOnGain &&
                d.duckFactor == 1f)
        // Play sin foco o en transitorio sí pide foco.
        check("foco v1.1.4: play sin foco pide foco",
            AudioFocusRules.onUserPlay(AudioFocusRules.State.NONE, false).action ==
                AudioFocusRules.Action.REQUEST_AND_PLAY &&
                AudioFocusRules.onUserPlay(AudioFocusRules.State.TRANSIENT_LOST, true).action ==
                    AudioFocusRules.Action.REQUEST_AND_PLAY)
        // Duck sin foco no inventa duck que restaurar.
        check("foco v1.1.4: duck sin foco se ignora",
            AudioFocusRules.onLossDuck(AudioFocusRules.State.NONE, false).let {
                it.action == AudioFocusRules.Action.NONE && it.duckFactor == 1f
            })
        // Humo secuencia completa WhatsApp x3: nunca
        // PAUSE ni RESUME, solo duck/des-duck.
        var state = AudioFocusRules.State.GAINED
        var resume = false
        var stable = true
        repeat(3) {
            val duck = AudioFocusRules.onLossDuck(state, resume)
            state = duck.state; resume = duck.resumeOnGain
            if (duck.action != AudioFocusRules.Action.DUCK) stable = false
            val gain = AudioFocusRules.onGain(state, resume)
            state = gain.state; resume = gain.resumeOnGain
            if (gain.action != AudioFocusRules.Action.UNDUCK) stable = false
        }
        check("humo foco v1.1.4: WhatsApp x3 sin play/pausa",
            stable && state == AudioFocusRules.State.GAINED)
    }
    check("coordinador: fallo de reserva cancela empalme",
        PlaybackCoordinatorRules.errorAction(
            failedIsStandby = true, alreadyRetried = false,
            standbyExists = true, fading = true) ==
            PlaybackCoordinatorRules.ErrorAction.CANCEL_FADE)
    check("coordinador: fallo principal reintenta una vez",
        PlaybackCoordinatorRules.errorAction(
            failedIsStandby = false, alreadyRetried = false,
            standbyExists = true, fading = false) ==
            PlaybackCoordinatorRules.ErrorAction.RETRY_SINGLE &&
        PlaybackCoordinatorRules.errorAction(
            failedIsStandby = false, alreadyRetried = true,
            standbyExists = true, fading = false) ==
            PlaybackCoordinatorRules.ErrorAction.REPORT)
    check("coordinador: relevo suelta al que sale, foco manual",
        PlaybackCoordinatorRules.fadeHandover(false).let {
            it.releaseOutgoing && it.incomingIsFocusless &&
                it.incomingUsesCrossfadeProcessor
        } &&
        !PlaybackCoordinatorRules.fadeHandover(true)
            .incomingUsesCrossfadeProcessor)

    // Paquete seguro Antigravity (v0.3.34): espacio libre
    // antes de extraer/copiar/mover/comprimir (punto 7) y
    // barrido de temporales huérfanos (punto 16).
    println("Espacio libre y temporales (v0.3.34)")
    check("espacio: cabe justo y sobrado",
        SpaceRules.fits(100, 100) && SpaceRules.fits(99, 100))
    check("espacio: no cabe por un byte",
        !SpaceRules.fits(101, 100) &&
            SpaceRules.missingBytes(101, 100) == 1L &&
            SpaceRules.missingBytes(50, 100) == 0L)
    check("espacio: mover en mismo volumen no pide espacio",
        !SpaceRules.moveNeedsSpace(true) &&
            SpaceRules.moveNeedsSpace(false))
    check("espacio: estimación ZIP por arriba sin desbordar",
        SpaceRules.compressEstimate(100_000, 3) == 104_072L &&
            SpaceRules.compressEstimate(Long.MAX_VALUE, 1) ==
                Long.MAX_VALUE)
    val tmpRoot = java.nio.file.Files.createTempDirectory(
        "pluma-space-test").toFile()
    try {
        val sub = java.io.File(tmpRoot, "carpeta").apply { mkdirs() }
        java.io.File(tmpRoot, "a.bin").writeBytes(ByteArray(1000))
        java.io.File(sub, "b.bin").writeBytes(ByteArray(500))
        val (total, capped) = totalBytesOf(listOf(tmpRoot.path))
        check("espacio: total recursivo de carpeta",
            total == 1500L && !capped)
        val (partial, hitCap) = totalBytesOf(
            listOf(tmpRoot.path), cap = 1)
        check("espacio: tope marca cota inferior",
            hitCap && partial <= 1500L)
        // Barrido: viejo fuera, reciente y portadas se quedan.
        val cache = java.io.File(tmpRoot, "cache").apply { mkdirs() }
        val now = System.currentTimeMillis()
        val old = java.io.File(cache, "temp-viejo.tmp").apply {
            writeText("x"); setLastModified(now - 48L * 3600 * 1000)
        }
        val fresh = java.io.File(cache, "temp-nuevo.tmp").apply {
            writeText("x"); setLastModified(now)
        }
        val covers = java.io.File(cache, "album-covers").apply {
            mkdirs(); setLastModified(now - 48L * 3600 * 1000)
        }
        val removed = sweepOrphanTemps(cache, now)
        check("temporales: solo borra el huérfano viejo",
            removed == 1 && !old.exists() && fresh.exists() &&
                covers.exists())
        check("temporales: regla protege portadas y recientes",
            !TempSweepRules.shouldDelete("album-covers", 1, now) &&
                !TempSweepRules.shouldDelete("x.tmp", now, now) &&
                TempSweepRules.shouldDelete(
                    "x.tmp", now - TempSweepRules.MAX_AGE_MS - 1, now))
    } finally {
        tmpRoot.deleteRecursively()
    }

    // Actualización por zonas en listas (v0.3.40).
    println("Diff de listas por zonas (v0.3.40)")
    fun row(key: String, sig: String = "1") = ListDiff.Row(key, sig)
    check("diff: idéntica no toca la vista",
        ListDiff.diff(listOf(row("a"), row("b")),
            listOf(row("a"), row("b"))).kind ==
            ListDiff.Kind.NONE)
    check("diff: solo contenido marca la fila cambiada",
        ListDiff.diff(listOf(row("a"), row("b")),
            listOf(row("a"), row("b", "2"))).let {
            it.kind == ListDiff.Kind.CONTENT_ONLY &&
                it.changedPositions == listOf(1)
        })
    check("diff: entra arriba es estructural con conteo",
        ListDiff.diff(listOf(row("a"), row("b")),
            listOf(row("nuevo"), row("a"), row("b"))).let {
            it.kind == ListDiff.Kind.STRUCTURAL &&
                it.inserted == 1 && it.removed == 0 && it.moved == 2
        })
    check("diff: sale y se mueve",
        ListDiff.diff(listOf(row("a"), row("b"), row("c")),
            listOf(row("c"), row("a"))).let {
            it.kind == ListDiff.Kind.STRUCTURAL &&
                it.removed == 1 && it.inserted == 0 && it.moved == 2
        })
    check("diff: vacía a llena y llena a vacía",
        ListDiff.diff(emptyList(), listOf(row("a"))).inserted == 1 &&
            ListDiff.diff(listOf(row("a")), emptyList()).removed == 1)
    check("diff: id estable por ruta, distinto entre rutas",
        ListDiff.stableId("/Download/a.flac") ==
            ListDiff.stableId("/Download/a.flac") &&
            ListDiff.stableId("/Download/a.flac") !=
            ListDiff.stableId("/Download/b.flac"))
    val big = (1..30_457).map { row("/f/$it.jpg", "10|20") }
    val bigSame = big.map { it.copy() }
    val bigChanged = big.toMutableList().also {
        it[20_000] = row("/f/20001.jpg", "11|21")
    }
    check("diff: 30 mil idénticas NONE, una cambiada CONTENT",
        ListDiff.diff(big, bigSame).kind == ListDiff.Kind.NONE &&
            ListDiff.diff(big, bigChanged).changedPositions ==
            listOf(20_000))

    println("Salida de audio (v0.3.40)")
    check("salida: Bluetooth con nombre gana al altavoz",
        AudioOutputRules.choose(listOf(
            AudioOutputRules.Device(
                AudioOutputRules.Kind.SPEAKER, "Motorola"),
            AudioOutputRules.Device(
                AudioOutputRules.Kind.BLUETOOTH, "Audífonos de Kevin")
        )).label == "Bluetooth · Audífonos de Kevin")
    check("salida: Bluetooth sin nombre, solo Bluetooth",
        AudioOutputRules.choose(listOf(
            AudioOutputRules.Device(
                AudioOutputRules.Kind.BLUETOOTH, null)
        )).label == "Bluetooth")
    check("salida: cable y altavoz",
        AudioOutputRules.choose(listOf(
            AudioOutputRules.Device(
                AudioOutputRules.Kind.SPEAKER, null),
            AudioOutputRules.Device(
                AudioOutputRules.Kind.WIRED, null)
        )).label == "Audífonos con cable" &&
            AudioOutputRules.choose(emptyList()).label ==
            "Altavoz del teléfono")

    println("Office vista fija y video x2 borde (v0.3.41)")
    check("office: Word y Excel impresión, PowerPoint lectura",
        OfficePrintMath.officePrintMode("docx") &&
            OfficePrintMath.officePrintMode("xlsx") &&
            !OfficePrintMath.officePrintMode("pptx"))
    check("video: bordes izquierdo y derecho, centro no",
        VideoHoldRules.isEdge(10f, 1000) &&
            VideoHoldRules.isEdge(990f, 1000) &&
            !VideoHoldRules.isEdge(500f, 1000))
    check("video: x2 solo tras mantener y reproduciendo",
        !VideoHoldRules.shouldActivate(0, 200, true, true) &&
            VideoHoldRules.shouldActivate(0, 300, true, true) &&
            !VideoHoldRules.shouldActivate(0, 500, false, true) &&
            !VideoHoldRules.shouldActivate(0, 500, true, false))
    check("video: doble toque izquierda -10 s, derecha +10 s",
        VideoHoldRules.seekDeltaMs(100f, 1000) == -10_000L &&
            VideoHoldRules.seekDeltaMs(900f, 1000) == 10_000L)
    check("video: salto ±10 s sin salirse del video",
        VideoHoldRules.seekTargetMs(5_000, -10_000, 60_000) == 0L &&
            VideoHoldRules.seekTargetMs(55_000, 10_000, 60_000) == 60_000L &&
            VideoHoldRules.seekTargetMs(30_000, 10_000, 60_000) == 40_000L)

    println("Menús promo (v1.0.2)")
    check("menú: Borrar es peligro, Compartir no",
        PlumaMenuRules.isDanger("Borrar (a la papelera)") &&
            PlumaMenuRules.isDanger("Borrar para siempre") &&
            !PlumaMenuRules.isDanger("Compartir"))
    check("menú: icono por acción",
        PlumaMenuRules.iconFor("Comprimir en ZIP") == PromoIcon.ARCHIVE &&
            PlumaMenuRules.iconFor("Borrar (a la papelera)") == PromoIcon.TRASH &&
            PlumaMenuRules.iconFor("Marcar como favorito") == PromoIcon.HEART &&
            PlumaMenuRules.iconFor("Reproducir aquí") == PromoIcon.PLAY)

    println("Hojas swipe-down (v1.0.3)")
    // Hoja de 800 px, tope 420 px, mínimo de fling 120 px.
    check("hoja: bajar poco y soltar regresa",
        !PlumaSheetSwipeRules.shouldDismiss(80f, 800, 0f, 420f, 120f))
    check("hoja: bajar un cuarto cierra",
        PlumaSheetSwipeRules.shouldDismiss(200f, 800, 0f, 420f, 120f))
    check("hoja: hoja alta cierra con el tope, no exige el cuarto",
        PlumaSheetSwipeRules.shouldDismiss(420f, 2400, 0f, 420f, 120f) &&
            !PlumaSheetSwipeRules.shouldDismiss(300f, 2400, 0f, 420f, 120f))
    check("hoja: fling rápido cierra aunque baje poco",
        PlumaSheetSwipeRules.shouldDismiss(130f, 800, 1500f, 420f, 120f) &&
            !PlumaSheetSwipeRules.shouldDismiss(50f, 800, 1500f, 420f, 120f))
    check("hoja: sin bajar nunca cierra y no sube de su sitio",
        !PlumaSheetSwipeRules.shouldDismiss(0f, 800, 3000f, 420f, 120f) &&
            PlumaSheetSwipeRules.dragOffset(0f, -50f) == 0f &&
            PlumaSheetSwipeRules.dragOffset(30f, 70f) == 100f)
    check("hoja: al interceptar no brinca el umbral (1:1)",
        PlumaSheetSwipeRules.dragOffset(0f, 24f, 24f) == 0f &&
            PlumaSheetSwipeRules.dragOffset(0f, 124f, 24f) == 100f &&
            PlumaSheetSwipeRules.dragOffset(30f, 94f, 24f) == 100f)
    check("video: swipe izquierda siguiente, derecha anterior",
        VideoHoldRules.swipeDirection(-200f, 10f, -900f, 160f) == 1 &&
            VideoHoldRules.swipeDirection(200f, -10f, 900f, 160f) == -1)
    check("video: swipe corto, lento o vertical no cambia",
        VideoHoldRules.swipeDirection(-80f, 0f, -900f, 160f) == 0 &&
            VideoHoldRules.swipeDirection(220f, 0f, 200f, 160f) == 0 &&
            VideoHoldRules.swipeDirection(200f, 180f, 900f, 160f) == 0)

    println("Renombrado en lote (v1.0.6)")
    fun src(path: String, dir: Boolean = false) =
        BatchRename.Source(path, path.substringAfterLast('/'), dir)
    eq("lote: base + número conserva extensión",
        BatchRename.plan(
            listOf(src("/DCIM/a.jpg"), src("/DCIM/b.jpg")), "Foto", 1
        ).map { it.newName },
        listOf("Foto 1.jpg", "Foto 2.jpg"))
    eq("lote: numeración desde N y {n} donde se pida",
        BatchRename.plan(
            listOf(src("/DCIM/a.jpg"), src("/DCIM/b.png")),
            "Foto {n} de viaje", 7
        ).map { it.newName },
        listOf("Foto 7 de viaje.jpg", "Foto 8 de viaje.png"))
    eq("lote: nunca sobrescribe, sufijo (1) y (2)",
        BatchRename.plan(
            listOf(src("/DCIM/a.jpg"), src("/DCIM/b.jpg")), "Foto", 1,
            mapOf("/DCIM" to setOf("Foto 1.jpg", "Foto 1 (1).jpg"))
        ).map { it.newName },
        listOf("Foto 1 (2).jpg", "Foto 2.jpg"))
    eq("lote: nombre de otro del lote cuenta como ocupado",
        BatchRename.plan(
            listOf(src("/DCIM/Foto 2.jpg"), src("/DCIM/b.jpg")),
            "Foto", 1,
            mapOf("/DCIM" to setOf("Foto 2.jpg", "b.jpg"))
        ).map { it.newName },
        listOf("Foto 1.jpg", "Foto 2 (1).jpg"))
    check("lote: ya se llama así, sin cambio",
        BatchRename.plan(
            listOf(src("/DCIM/Foto 1.jpg")), "Foto", 1,
            mapOf("/DCIM" to setOf("Foto 1.jpg"))
        ).single().unchanged)
    eq("lote: carpeta conserva su punto, oculto sin extensión",
        BatchRename.plan(
            listOf(
                src("/DCIM/Mis.fotos", dir = true),
                src("/DCIM/.gitignore"),
                src("/DCIM/a.tar.gz")
            ), "Copia", 3
        ).map { it.newName },
        listOf("Copia 3", "Copia 4", "Copia 5.gz"))
    eq("lote: carpetas distintas no chocan entre sí",
        BatchRename.plan(
            listOf(src("/A/a.jpg"), src("/B/b.jpg")), "Foto", 1,
            mapOf(
                "/A" to setOf("Foto 1.jpg"),
                "/B" to emptySet()
            )
        ).map { it.newName },
        listOf("Foto 1 (1).jpg", "Foto 2.jpg"))
    check("lote: base inválida no planea nada",
        BatchRename.plan(listOf(src("/DCIM/a.jpg")), "  ", 1).isEmpty() &&
            BatchRename.plan(
                listOf(src("/DCIM/a.jpg")), "{n}", 1).isEmpty() &&
            !BatchRename.isValidBase("///"))
    eq("lote: caracteres inválidos fuera del texto base",
        BatchRename.sanitizeBase("Fo/to: *2026?"), "Foto 2026")

    println("Etiquetas de colores (v1.0.6)")
    check("etiquetas: seis colores con nombre",
        TAG_COLORS.size == 6 &&
            TAG_COLORS.map { it.id }.distinct().size == 6 &&
            TagRules.isValid("rojo") && !TagRules.isValid("rosa") &&
            !TagRules.isValid(null))
    eq("etiquetas: sanitize descarta color raro y ruta vacía",
        TagRules.sanitize(
            mapOf("/a.jpg" to "azul", "/b.jpg" to "rosa", "" to "rojo")
        ),
        mapOf("/a.jpg" to "azul"))
    eq("etiquetas: conteos por color en orden",
        TagRules.counts(
            mapOf("/a" to "rojo", "/b" to "rojo", "/c" to "verde")
        ).filterValues { it > 0 },
        mapOf("rojo" to 2, "verde" to 1))
    eq("etiquetas: rutas de un color ordenadas",
        TagRules.pathsFor(
            mapOf("/b" to "azul", "/a" to "azul", "/c" to "rojo"), "azul"
        ),
        listOf("/a", "/b"))
    eq("etiquetas: renombrar carpeta remapea lo de dentro",
        TagRules.remap(
            mapOf(
                "/DCIM" to "rojo",
                "/DCIM/foto.jpg" to "azul",
                "/Otra/x.jpg" to "verde"
            ),
            "/DCIM", "/Fotos"
        ),
        mapOf(
            "/Fotos" to "rojo",
            "/Fotos/foto.jpg" to "azul",
            "/Otra/x.jpg" to "verde"
        ))
    eq("etiquetas: borrar para siempre limpia carpeta y contenido",
        TagRules.removePaths(
            mapOf(
                "/DCIM" to "rojo",
                "/DCIM/foto.jpg" to "azul",
                "/Otra/x.jpg" to "verde"
            ),
            listOf("/DCIM")
        ),
        mapOf("/Otra/x.jpg" to "verde"))
    val respaldoTags = PlumaBackup(
        favorites = listOf("/storage/emulated/0/DCIM/foto.jpg"),
        theme = 0, sort = 0, grid = false, showHidden = false,
        readerFont = 16f, albumsImages = true, albumsVideos = true,
        officePrintDocx = true, officePrintXlsx = true,
        officePrintPptx = true,
        tags = mapOf(
            "/storage/emulated/0/DCIM/foto \"especial\".jpg" to "rojo",
            "/storage/emulated/0/Música/canción.flac" to "morado"
        )
    )
    eq("respaldo con etiquetas ida y vuelta",
        parsePlumaBackupJson(
            buildPlumaBackupJson(respaldoTags, "1.0.6")
        ),
        respaldoTags)
    check("respaldo viejo sin etiquetas entra sin etiquetas",
        parsePlumaBackupJson(
            "{\"app\": \"Pluma Files\", \"kind\": \"respaldo\"," +
                " \"theme\": 0, \"sort\": 0," +
                " \"favorites\": []}"
        )?.tags == emptyMap<String, String>())
    check("respaldo con color desconocido lo descarta, no rechaza",
        parsePlumaBackupJson(
            buildPlumaBackupJson(respaldoTags, "1.0.6")
                .replace("\"rojo\"", "\"rosa\"")
        )?.tags?.values?.toList() == listOf("morado"))

    println("Idioma — español por defecto e inglés (v1.0.6)")
    eq("defecto español", L.lang, "es")
    eq("es devuelve igual", L.t("Favoritos"), "Favoritos")
    eq("es plantilla sustituye", L.t("{0} elementos", 5), "5 elementos")
    eq("es eslogan", L.t("Navega, ligero como una pluma"),
        "Navega, ligero como una pluma")
    L.lang = "en"
    eq("en traduce", L.t("Favoritos"), "Favorites")
    eq("en categoría al mostrar", L.t("Imágenes"), "Images")
    eq("en eslogan", L.t("Navega, ligero como una pluma"),
        "Browse, light as a feather")
    eq("en clave desconocida devuelve original",
        L.t("Texto nuevo sin traducir"), "Texto nuevo sin traducir")
    eq("en plantilla", L.t("{0} elementos", 5), "5 items")
    eq("en plantilla dos marcadores",
        L.t("Canción {0} de {1}", 3, 10), "Song 3 of 10")
    eq("en plantilla reordena marcadores",
        L.t("Etiqueta {0} puesta", L.t("rojo")), "red tag set")
    eq("en marcador literal {n} intacto",
        L.t("Con «{n}» eliges dónde va el número: «Foto {n}»."),
        "With “{n}” you choose where the number goes: “Photo {n}”.")
    eq("en tiempo relativo minutos",
        relativeTime(now - 5 * 60_000, now), "5 min ago")
    eq("en tiempo relativo hora",
        relativeTime(now - 61 * 60_000, now), "1 hour ago")
    eq("en tiempo relativo días",
        relativeTime(now - 72 * 3_600_000, now), "3 days ago")
    eq("en ayer literal", L.t("ayer"), "yesterday")
    eq("en accesibilidad símbolo", a11yLabelFor("←"), "Back")
    eq("en accesibilidad texto", a11yLabelFor("Comprimir"), "Compress")
    eq("en preajuste al mostrar", L.t("Clásica"), "Classical")
    eq("en etiqueta al mostrar", L.t("Rojo"), "Red")
    check("identidad de categorías sigue en español",
        CATEGORIES.map { it.title } ==
            listOf("Imágenes", "Videos", "Audio", "Documentos",
                "Descargas", "APK"))
    check("identidad de etiquetas sigue en español",
        TAG_COLORS.map { it.id } ==
            listOf("rojo", "naranja", "amarillo", "verde", "azul",
                "morado"))
    eq("en error Rust copiar",
        L.t("No se pudo copiar «foto.jpg»: permiso denegado"),
        "Could not copy “foto.jpg”: permission denied")
    eq("en error Rust ya existe",
        L.t("Ya existe «Foto» en esa carpeta"),
        "“Foto” already exists in that folder")
    eq("en error Rust binario",
        L.t("Este archivo parece binario, no texto"),
        "This file looks binary, not text")
    L.lang = "es"
    eq("volver a español", L.t("Favoritos"), "Favoritos")
    eq("es error Rust intacto",
        L.t("Ya existe «Foto» en esa carpeta"),
        "Ya existe «Foto» en esa carpeta")

    println("v1.1.0 — reproductor como app aparte y navegación")
    // Aleatorio inteligente: actual primero, sin repetir
    // artista seguido cuando se puede.
    val artists = listOf("A", "A", "B", "B", "C", "C", "D")
    val smart = MusicLibrary.smartShuffleOrder(artists, 0, 42L)
    eq("aleatorio inteligente empieza en la actual", smart.first(), 0)
    check("aleatorio inteligente es permutación",
        smart.sorted() == artists.indices.toList())
    check("aleatorio inteligente no repite artista seguido",
        smart.zipWithNext().none { (a, b) -> artists[a] == artists[b] })
    eq("aleatorio inteligente vacío",
        MusicLibrary.smartShuffleOrder(emptyList(), 0, 1L), emptyList())
    val sameArtist = MusicLibrary.smartShuffleOrder(
        listOf("A", "A", "A"), 1, 7L
    )
    check("aleatorio inteligente un solo artista no truena",
        sameArtist.sorted() == listOf(0, 1, 2) &&
            sameArtist.first() == 1)
    eq("siguiente en orden inteligente",
        SmartShuffleRules.nextInOrder(listOf(2, 0, 1), 2), 0)
    eq("anterior en orden inteligente",
        SmartShuffleRules.previousInOrder(listOf(2, 0, 1), 1), 0)
    eq("fin del orden inteligente",
        SmartShuffleRules.nextInOrder(listOf(2, 0, 1), 1), -1)
    // Beta8: Siguiente al final del orden envuelve.
    check("aleatorio siguiente envuelve al final",
        SmartShuffleRules.wrapNextIndex(listOf(1, 2, 0), 1) == 2 &&
            SmartShuffleRules.wrapNextIndex(listOf(1), 1) == -1 &&
            SmartShuffleRules.wrapNextIndex(emptyList(), 0) == -1)
    // La otra implementación (MusicLibrary) coincide en la
    // promesa: actual primero y sin repetir artista.
    val smartLib = MusicLibrary.smartShuffleOrder(artists, 0, 42L)
    check("biblioteca: aleatorio empieza en la actual",
        smartLib.first() == 0 &&
            smartLib.sorted() == artists.indices.toList())
    check("biblioteca: no repite artista seguido",
        smartLib.zipWithNext().none { (a, b) ->
            artists[a] == artists[b]
        })
    // Fundido pausa/reanudar: pasos monótonos 0..1.
    check("fundido pausa baja a cero",
        PauseFadeRules.fadeOutFactor(PauseFadeRules.STEPS) == 0f &&
            PauseFadeRules.fadeOutFactor(1) < 1f)
    check("fundido reanudar sube a completo",
        PauseFadeRules.fadeInFactor(PauseFadeRules.STEPS) == 1f &&
            PauseFadeRules.fadeInFactor(1) > 0f)
    // Beta4: fundido de pausa más suave (600 ms coseno):
    // primer paso casi completo (sin escalón), mitad en
    // ~0.71 y monótono en ambos sentidos.
    check("fundido pausa v1.1.4 suave y monótono",
        PauseFadeRules.STEPS * PauseFadeRules.STEP_MS >= 500 &&
            PauseFadeRules.fadeOutFactor(1) > 0.99f &&
            PauseFadeRules.fadeInFactor(1) < 0.07f &&
            kotlin.math.abs(
                PauseFadeRules.fadeOutFactor(PauseFadeRules.STEPS / 2)
                    - 0.7071f) < 0.01f &&
            (1 until PauseFadeRules.STEPS).all {
                PauseFadeRules.fadeOutFactor(it) >=
                    PauseFadeRules.fadeOutFactor(it + 1) &&
                PauseFadeRules.fadeInFactor(it) <=
                    PauseFadeRules.fadeInFactor(it + 1)
            },
        "(out1=${PauseFadeRules.fadeOutFactor(1)} " +
            "in1=${PauseFadeRules.fadeInFactor(1)} " +
            "mid=${PauseFadeRules.fadeOutFactor(PauseFadeRules.STEPS / 2)})")
    // Cola guardada y listas: ida y vuelta con rutas raras.
    val weird = listOf("/a/b c.mp3", "/x\ny.flac", "«ñ».mp3")
    eq("lista codificada ida y vuelta",
        MusicLibrary.decodeStringList(
            MusicLibrary.encodeStringList(weird)
        ), weird)
    val savedQueue = MusicLibrary.SavedQueue(
        weird, listOf("a", "b", "c"), 1, 12345L
    )
    eq("cola guardada ida y vuelta",
        MusicLibrary.decodeQueue(
            MusicLibrary.encodeQueue(savedQueue)
        ), savedQueue)
    check("cola corrupta devuelve null",
        MusicLibrary.decodeQueue("basura") == null)
    // Segundo plano sin reproducir (v1.1.4 89): la cola
    // guardada conserva artista/álbum/duración para no
    // pintar «Artista desconocido» al volver, y una
    // cola vieja sin esos campos sigue decodificando.
    val savedWithMeta = MusicLibrary.SavedQueue(
        weird, listOf("a", "b", "c"), 2, 54321L,
        "Artista", "Álbum", 180000L
    )
    eq("cola guardada con metadatos ida y vuelta",
        MusicLibrary.decodeQueue(
            MusicLibrary.encodeQueue(savedWithMeta)
        ), savedWithMeta)
    val legacyQueue = MusicLibrary.encodeStringList(
        listOf("1", "999", "2", "/a.mp3", "/b.flac", "a", "b")
    )
    eq("cola guardada vieja sin metadatos decodifica",
        MusicLibrary.decodeQueue(legacyQueue),
        MusicLibrary.SavedQueue(
            listOf("/a.mp3", "/b.flac"), listOf("a", "b"),
            1, 999L
        ))
    check("volver con reproductor sano se conserva",
        PlaybackRestoreRules.action(
            queueSize = 249, playerItemCount = 249,
            playerState = PlaybackRestoreRules.STATE_READY,
            playerIndex = 25, hasSavedQueue = true
        ) == PlaybackRestoreRules.Action.KEEP)
    check("volver con reproductor vacío recarga memoria",
        PlaybackRestoreRules.action(
            queueSize = 249, playerItemCount = 0,
            playerState = PlaybackRestoreRules.STATE_IDLE,
            playerIndex = -1, hasSavedQueue = true
        ) == PlaybackRestoreRules.Action.RELOAD_IN_MEMORY)
    check("volver con cola terminada recarga memoria",
        PlaybackRestoreRules.action(
            queueSize = 249, playerItemCount = 249,
            playerState = PlaybackRestoreRules.STATE_ENDED,
            playerIndex = 248, hasSavedQueue = true
        ) == PlaybackRestoreRules.Action.RELOAD_IN_MEMORY)
    check("proceso recreado restaura cola guardada",
        PlaybackRestoreRules.action(
            queueSize = 0, playerItemCount = 0,
            playerState = null, playerIndex = -1,
            hasSavedQueue = true
        ) == PlaybackRestoreRules.Action.RESTORE_SAVED)
    check("sin cola ni guardada no inventa canción",
        PlaybackRestoreRules.action(
            queueSize = 0, playerItemCount = 0,
            playerState = null, playerIndex = -1,
            hasSavedQueue = false
        ) == PlaybackRestoreRules.Action.NONE)
    eq("índice pintado usa el recordado si player da -1",
        PlaybackRestoreRules.displayIndex(-1, 249, 25), 25)
    eq("posición pintada no cae a cero al recargar",
        PlaybackRestoreRules.displayPositionMs(
            0L, 54321L, 180000L
        ), 54321L)
    eq("posición pintada no pasa la duración",
        PlaybackRestoreRules.displayPositionMs(
            0L, 999999L, 180000L
        ), 180000L)
    // Barra rápida: fracción <-> índice y burbuja de fecha.
    eq("barra rápida inicio", FastScrollMath.indexForFraction(100, 0f), 0)
    eq("barra rápida final", FastScrollMath.indexForFraction(100, 1f), 99)
    eq("barra rápida mitad", FastScrollMath.indexForFraction(100, 0.5f), 50)
    check("barra rápida fracción de índice",
        FastScrollMath.fractionForIndex(100, 99) == 1f &&
            FastScrollMath.fractionForIndex(100, 0) == 0f)
    val dec12 = java.util.Calendar.getInstance().apply {
        set(2026, java.util.Calendar.DECEMBER, 12, 12, 0, 0)
    }.timeInMillis
    eq("burbuja fecha español",
        FastScrollMath.bubbleDateLabel(dec12, false),
        "12 de diciembre")
    eq("burbuja fecha inglés",
        FastScrollMath.bubbleDateLabel(dec12, true),
        "December 12")
    eq("burbuja sin fecha queda vacía",
        FastScrollMath.bubbleDateLabel(0, false), "")
    // Geometría de la burbuja (v1.1.1): con la vista a todo
    // el ancho (p. ej. 1080 px, pulgar pegado a la derecha)
    // la fecha cabe entera dentro de la pantalla; con una
    // vista estrecha el texto se recorta, nunca se sale.
    run {
        val thumbLeft = 1080f - 12f - 30f
        val maxText = FastScrollMath.bubbleMaxTextWidth(
            thumbLeft, gap = 36f, minMargin = 24f, padH = 42f
        )
        check("burbuja fecha cabe a todo ancho", maxText > 400f,
            "(maxText=$maxText)")
        val left = FastScrollMath.bubbleLeft(
            thumbLeft, gap = 36f, minMargin = 24f, bubbleWidth = 420f
        )
        check("burbuja dentro de pantalla",
            left >= 24f && left + 420f <= thumbLeft - 36f,
            "(left=$left)")
        val narrowMax = FastScrollMath.bubbleMaxTextWidth(
            thumbLeft = 100f, gap = 36f, minMargin = 24f, padH = 42f
        )
        eq("burbuja estrecha recorta a cero, no negativo",
            narrowMax, 0f)
        eq("burbuja nunca antes del margen",
            FastScrollMath.bubbleLeft(100f, 36f, 24f, 420f), 24f)
        eq("burbuja arriba no se sale",
            FastScrollMath.bubbleTop(10f, 80f, 800f, 12f), 12f)
        eq("burbuja abajo no se sale",
            FastScrollMath.bubbleTop(790f, 80f, 800f, 12f), 708f)
        eq("burbuja centrada en el pulgar",
            FastScrollMath.bubbleTop(400f, 80f, 800f, 12f), 360f)
    }

    println("Cola de miniaturas (v1.1.1)")
    run {
        val q = ThumbRequestQueue(maxPending = 3)
        q.offer("a"); q.offer("b"); q.offer("c")
        eq("cola LIFO: lo último pedido va primero", q.poll(), "c")
        eq("cola LIFO: sigue el anterior", q.poll(), "b")
        q.offer("b")
        check("cola dedup: misma clave no se duplica",
            q.offer("b").isEmpty() && q.size == 2)
        eq("cola dedup conserva el trabajo", q.poll(), "b")
        // Tope: al pasar salen los pedidos más viejos.
        val q2 = ThumbRequestQueue(maxPending = 3)
        q2.offer("1"); q2.offer("2"); q2.offer("3")
        eq("cola con tope descarta el más viejo",
            q2.offer("4"), listOf("1"))
        check("descartado ya no está en cola",
            !q2.contains("1") && q2.contains("4") && q2.size == 3)
        eq("tras descartar manda lo más nuevo", q2.poll(), "4")
        q2.remove("2")
        check("remove saca de la cola",
            !q2.contains("2") && q2.size == 1)
        eq("cola vacía devuelve null",
            ThumbRequestQueue(2).poll(), null)
    }
    check("fallo de miniatura reciente no se reintenta",
        ThumbPolicy.failureStillFresh(1_000L, 2_000L))
    check("fallo viejo se puede reintentar",
        !ThumbPolicy.failureStillFresh(
            1_000L, 1_000L + ThumbPolicy.FAILURE_TTL_MS))
    check("sin fallo previo no bloquea",
        !ThumbPolicy.failureStillFresh(null, 5_000L))
    eq("muestreo foto normal", ThumbPolicy.sampleSize(4000, 3000, 192), 8)
    eq("muestreo imagen pequeña no muestrea",
        ThumbPolicy.sampleSize(300, 200, 192), 1)
    eq("muestreo captura alta", ThumbPolicy.sampleSize(1080, 2400, 192), 4)
    check("muestreo panorámica acota píxeles",
        ThumbPolicy.sampleSize(20000, 500, 192) >= 8,
        "(sample=${ThumbPolicy.sampleSize(20000, 500, 192)})")
    eq("muestreo sin dimensiones", ThumbPolicy.sampleSize(0, 0, 192), 1)

    // Menú «+» del reproductor (v1.1.1): textos nuevos
    // con traducción al inglés, sin caer al español.
    println("Reproductor v1.1.1 — menú de añadir")
    L.lang = "en"
    eq("añadir a favoritos en inglés",
        L.t("Añadir a favoritos"), "Add to favorites")
    eq("añadir a lista en inglés",
        L.t("Añadir a lista de reproducción"),
        "Add to a playlist")
    eq("quitar de favoritas en inglés",
        L.t("Quitar de favoritas"), "Remove from favorites")
    eq("nombre sugerido en inglés",
        L.t("Mi lista"), "My playlist")
    eq("crear y añadir en inglés",
        L.t("Se añadirá «{0}» a la lista nueva.", "Song"),
        "“Song” will be added to the new playlist.")
    eq("ahora en la cola en inglés", L.t("Ahora"), "Now")
    eq("crear lista en inglés",
        L.t("Crear lista"), "Create playlist")
    eq("lista vacía en inglés",
        L.t("Esta lista está vacía. Añade canciones con " +
            "el botón + del reproductor."),
        "This playlist is empty. Add songs with the " +
            "+ button in the player.")
    L.lang = "es"
    eq("añadir a favoritos en español",
        L.t("Añadir a favoritos"), "Añadir a favoritos")

    // Nombre sugerido de lista nueva (hoja promo v1.1.2):
    // libre tal cual, ocupado numera sin repetir.
    println("v1.1.2 — nombre sugerido de lista")
    eq("nombre sugerido libre",
        suggestedPlaylistName(emptyList(), "Mi lista"),
        "Mi lista")
    eq("nombre sugerido ocupado numera",
        suggestedPlaylistName(listOf("mi lista"), "Mi lista"),
        "Mi lista 2")
    eq("nombre sugerido salta ocupados",
        suggestedPlaylistName(
            listOf("Mi lista", "Mi lista 2"), "Mi lista"),
        "Mi lista 3")


    println("v1.1.1 — biblioteca música: pestañas, metadatos, historial")
    // Pestañas en orden fijo y apertura en Listas.
    eq("pestañas música en orden fijo",
        MusicLibrary.MUSIC_TABS,
        listOf("Listas", "Favoritas", "Más escuchadas",
            "Historial", "Artistas", "Álbumes",
            "Estadísticas"))
    eq("música abre en Listas",
        MusicLibrary.DEFAULT_MUSIC_TAB, "Listas")
    // Metadatos: desconocidos y códigos tipo hash -> "".
    eq("unknown queda desconocido",
        MusicLibrary.cleanMetadataValue("unknown"), "")
    eq("<unknown> queda desconocido",
        MusicLibrary.cleanMetadataValue(" <unknown> "), "")
    eq("vacío queda desconocido",
        MusicLibrary.cleanMetadataValue("  "), "")
    eq("hash hex queda desconocido",
        MusicLibrary.cleanMetadataValue(
            "3f9a1c8e7b2d4a6f9e0c1b3d5a7f9e2c"
        ), "")
    eq("uuid queda desconocido",
        MusicLibrary.cleanMetadataValue(
            "3f9a1c8e-7b2d-4a6f-9e0c-1b3d5a7f9e2c"
        ), "")
    eq("nombre real se conserva",
        MusicLibrary.cleanMetadataValue("  A Night  at the Opera "),
        "A Night at the Opera")
    eq("año como álbum se conserva",
        MusicLibrary.cleanMetadataValue("1989"), "1989")
    // Carpeta Artista/Álbum rescata metadatos ausentes o hash.
    eq("carpeta artista/álbum rescata metadatos",
        MusicLibrary.normalizeSongMetadata(
            "/storage/emulated/0/Music/Queen/" +
                "A Night at the Opera/01.flac",
            "<unknown>",
            "3f9a1c8e7b2d4a6f9e0c1b3d5a7f9e2c"
        ),
        MusicLibrary.NormalizedMetadata(
            "Queen", "A Night at the Opera"
        ))
    eq("carpeta genérica no inventa artista ni álbum",
        MusicLibrary.normalizeSongMetadata(
            "/storage/emulated/0/Download/cancion.mp3",
            "unknown", ""
        ),
        MusicLibrary.NormalizedMetadata("", ""))
    eq("álbum conocido y carpeta artista",
        MusicLibrary.normalizeSongMetadata(
            "/Music/Queen/01.flac", "", "News of the World"
        ),
        MusicLibrary.NormalizedMetadata(
            "Queen", "News of the World"
        ))
    eq("carpeta del artista no se vuelve álbum",
        MusicLibrary.normalizeSongMetadata(
            "/Music/Queen/01.flac", "Queen", "<unknown>"
        ),
        MusicLibrary.NormalizedMetadata("Queen", ""))
    // Agrupación: desconocido separado, no mega-grupo.
    val metaSongs = listOf(
        Triple("a", "Queen", "Opera"),
        Triple("b", "", "Opera"),
        Triple("c", "<unknown>", "Jazz"),
        Triple("d", "", ""),
        Triple("e", "ABBA", "Opera")
    )
    val byArtist = MusicLibrary.groupSongsByArtist(
        metaSongs, { it.second }, { it.third },
        "Artista desconocido"
    )
    eq("artistas: conocidos primero, desconocido al final",
        byArtist.map { it.title },
        listOf("ABBA", "Queen", "Artista desconocido",
            "Artista desconocido", "Artista desconocido"))
    eq("artista desconocido se separa por álbum",
        byArtist.filter { it.unknown }.map { it.subtitle },
        listOf("", "Jazz", "Opera"))
    val byAlbum = MusicLibrary.groupSongsByAlbum(
        listOf(
            Triple("a", "Queen", "Opera"),
            Triple("e", "ABBA", "Opera"),
            Triple("f", "Queen", ""),
            Triple("g", "ABBA", "unknown"),
            Triple("h", "", "")
        ),
        { it.second }, { it.third }, "Álbum desconocido"
    )
    eq("álbum homónimo no mezcla artistas",
        byAlbum.filter { it.title == "Opera" }
            .map { it.subtitle },
        listOf("ABBA", "Queen"))
    eq("álbum desconocido se separa por artista",
        byAlbum.filter { it.unknown }.map { it.subtitle },
        listOf("", "ABBA", "Queen"))
    // Historial sin repeticiones consecutivas; repetir
    // tras otra canción sí se conserva.
    eq("historial dedupe consecutivas",
        MusicLibrary.dedupeConsecutiveHistory(
            listOf("a", "a", "a", "b", "b", "a", "c", "c")
        ),
        listOf("a", "b", "a", "c"))
    eq("historial vacío dedupe",
        MusicLibrary.dedupeConsecutiveHistory(emptyList()),
        emptyList())
    // Artista top: ignora unknown/hash y suma mayúsculas.
    eq("artista top ignora unknown y hash",
        MusicLibrary.topArtistFromCounts(
            listOf(
                "<unknown>" to 99,
                "3f9a1c8e7b2d4a6f9e0c1b3d5a7f9e2c" to 50,
                "Queen" to 3, "queen" to 2, "ABBA" to 4
            )
        ),
        "Queen" to 5)
    eq("artista top sin conocidos es null",
        MusicLibrary.topArtistFromCounts(
            listOf("unknown" to 3, "" to 2)
        ),
        null)

    println("Índice de búsqueda en disco (v1.1.3)")
    run {
        val dir = java.nio.file.Files.createTempDirectory(
            "pluma-index-test"
        ).toFile()
        val file = java.io.File(dir, "search-index.bin.gz")
        val root = "/storage/emulated/0"
        val now = 1_800_000_000_000L
        val items = listOf(
            Item("$root/Download/foto.jpg", "foto.jpg",
                false, 12345L, now - 1000),
            Item("$root/Music", "Music", true, 0L, now - 2000),
            Item("$root/Music/canción.flac", "canción.flac",
                false, 999L, now - 3000)
        )
        SearchIndex.save(file, root, items, now)
        eq("índice ida y vuelta", SearchIndex.load(file, root, now), items)
        check("índice vigente a los 6 días",
            SearchIndex.load(
                file, root, now + 6L * 24 * 3600 * 1000
            ) != null)
        // Vencido: se descarta y el archivo se borra.
        SearchIndex.save(file, root, items, now)
        eq("índice vencido a los 8 días se descarta",
            SearchIndex.load(
                file, root, now + 8L * 24 * 3600 * 1000
            ), null)
        check("índice vencido borra el archivo", !file.exists())
        // Fecha futura (reloj movido): fuera.
        SearchIndex.save(file, root, items, now + 60_000)
        eq("índice con fecha futura se descarta",
            SearchIndex.load(file, root, now), null)
        // Otra raíz: fuera.
        SearchIndex.save(file, root, items, now)
        eq("índice de otra raíz se descarta",
            SearchIndex.load(file, "/storage/1234-5678", now), null)
        // Corrupto: fuera, sin tronar.
        file.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        eq("índice corrupto se descarta",
            SearchIndex.load(file, root, now), null)
        // Vacío nunca se guarda (no pisa el bueno).
        SearchIndex.save(file, root, items, now)
        SearchIndex.save(file, root, emptyList(), now)
        eq("guardar vacío no pisa el índice bueno",
            SearchIndex.load(file, root, now), items)
        dir.deleteRecursively()
    }

    // Motor float v1.1.4: conversión PCM a float 32.
    run {
        fun buf(bytes: ByteArray) =
            java.nio.ByteBuffer.wrap(bytes)
        // 16 bits: 16384 -> 0.5, -32768 -> -1.
        val in16 = buf(byteArrayOf(0, 0x40, 0, -128))
        val out16 = FloatPcm.toFloatBuffer(in16, 2, 1)
        check("float desde 16 bits 0.5",
            kotlin.math.abs(out16.getFloat(0) - 0.5f) < 0.001f)
        check("float desde 16 bits -1",
            kotlin.math.abs(out16.getFloat(4) + 1f) < 0.001f)
        // 24 bits: 0x400000 -> 0.5 sin bajar a 16 bits
        // (un valor con bits bajos sobrevive).
        val in24 = buf(byteArrayOf(1, 0, 0x40))
        val out24 = FloatPcm.toFloatBuffer(in24, 21, 1)
        check("float desde 24 bits conserva detalle",
            out24.getFloat(0) > 0.5f && out24.getFloat(0) < 0.500001f)
        // Float pasa idéntico.
        val f = java.nio.ByteBuffer.allocate(8)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.25f).putFloat(-0.75f)
        f.flip()
        val outF = FloatPcm.toFloatBuffer(f, 4, 2)
        check("float pasa idéntico",
            outF.getFloat(0) == 0.25f && outF.getFloat(4) == -0.75f)
        check("float codificación desconocida vacía",
            FloatPcm.toFloatBuffer(buf(byteArrayOf(1, 2)), 999, 2)
                .remaining() == 0)
        check("float resto parcial se ignora",
            FloatPcm.toFloatBuffer(buf(byteArrayOf(0, 0x40, 9)), 2, 1)
                .remaining() == 4)
        // Auditoría v1.1.4: vectores de cada codificación.
        fun one(bytes: ByteArray, encoding: Int): Float =
            FloatPcm.toFloatBuffer(buf(bytes), encoding, 1).getFloat(0)
        check("float desde 8 bits extremos",
            one(byteArrayOf(0), 3) == -1f &&
                kotlin.math.abs(one(byteArrayOf(-1), 3) - 127f / 128f) < 0.001f)
        check("float desde 16 bits BE",
            one(byteArrayOf(0x40, 0), 268435456) == 0.5f)
        check("float desde 24 bits BE",
            one(byteArrayOf(0x40, 0, 0), 1342177280) == 0.5f &&
                one(byteArrayOf(-128, 0, 0), 1342177280) == -1f)
        check("float desde 32 bits LE y BE",
            one(byteArrayOf(0, 0, 0, 0x40), 22) == 0.5f &&
                one(byteArrayOf(0x40, 0, 0, 0), 1610612736) == 0.5f &&
                one(byteArrayOf(0, 0, 0, -128), 22) == -1f)
        // Multicanal: cuadros completos, orden intacto.
        val multi = FloatPcm.toFloatBuffer(
            buf(byteArrayOf(0, 0x40, 0, -64, 0, 0x20, 0, 0)), 2, 2)
        check("float multicanal orden y cuadros",
            multi.remaining() == 16 &&
                multi.getFloat(0) == 0.5f &&
                multi.getFloat(4) == -0.5f &&
                multi.getFloat(8) == 0.25f &&
                multi.getFloat(12) == 0f)
        // Buffer reutilizable: misma instancia si cabe,
        // contenido pisado y límites correctos; crece solo
        // cuando el bloque no cabe.
        val reuse1 = FloatPcm.toFloatBufferInto(
            buf(byteArrayOf(0, 0x40, 0, -64)), 2, 1, null)
        val cap1 = reuse1.capacity()
        val reuse2 = FloatPcm.toFloatBufferInto(
            buf(byteArrayOf(0, 0x20)), 2, 1, reuse1)
        check("float buffer reutilizado sin asignar",
            reuse2 === reuse1 && reuse2.capacity() == cap1 &&
                reuse2.remaining() == 4 && reuse2.getFloat(0) == 0.25f)
        val reuse3 = FloatPcm.toFloatBufferInto(
            buf(ByteArray(64) { 0 }), 2, 1, reuse2)
        check("float buffer crece solo si no cabe",
            reuse3 !== reuse2 && reuse3.remaining() == 128)
    }


    // Beta 90: pulido del reproductor.
    run {
        val line = LyricLine(1000, "hola mundo", listOf(
            LyricWord(1000, 0, 4), LyricWord(2000, 5, 10)))
        check("letra avance palabra mitad",
            kotlin.math.abs(
                lyricWordProgress(line, 0, 1500) - 0.5f) < 0.001f)
        check("letra avance palabra acotado",
            lyricWordProgress(line, 0, 500) == 0f &&
                lyricWordProgress(line, 1, 9999, 3000) == 1f)
        // Portada blanca con motivo rojo: manda el rojo.
        val pixels = IntArray(100) { 0xFFFFFFFF.toInt() }
        for (i in 0 until 35) pixels[i] = 0xFFE02020.toInt()
        val theme = coverTheme(pixels, dark = true)!!
        fun red(c: Int) = (c shr 16) and 0xFF
        fun green(c: Int) = (c shr 8) and 0xFF
        check("tema carátula se nota rojo",
            red(theme.top) > green(theme.top) + 40 &&
                red(theme.accent) > 180)
        check("tema carátula legible oscuro",
            red(theme.bottom) < 90)
        val light = coverTheme(pixels, dark = false)!!
        check("tema carátula claro pastel vivo",
            red(light.top) > 200 && green(light.top) < red(light.top))
        // Beta1: varios colores dominantes ponderados.
        fun blue(c: Int) = c and 0xFF
        // Discovery: negro/cromo dominan, acentos vivos
        // verde/amarillo/naranja/rojo entran como paradas.
        val disco = IntArray(1000) { 0xFF0A0A0A.toInt() }
        for (i in 550 until 800) disco[i] = 0xFFC0C0C0.toInt()
        val accents = listOf(0xFF00C000.toInt(), 0xFFF0D000.toInt(),
            0xFFF07000.toInt(), 0xFFE02020.toInt())
        accents.forEachIndexed { k, c ->
            for (i in 800 + k * 50 until 850 + k * 50) disco[i] = c
        }
        val discoTheme = coverTheme(disco, dark = true)!!
        fun hueish(c: Int): String = when {
            red(c) > green(c) + 30 && green(c) > blue(c) + 30 -> "naranja"
            red(c) > 120 && green(c) > 120 && blue(c) < 80 -> "amarillo"
            green(c) > red(c) + 40 && green(c) > blue(c) + 40 -> "verde"
            red(c) > green(c) + 60 && red(c) > blue(c) + 60 -> "rojo"
            else -> "neutro"
        }
        val discoHues = discoTheme.stops.map { hueish(it) }.toSet()
        check("tema Discovery multicolor con neutro",
            discoTheme.stops.size >= 4 && "neutro" in discoHues &&
                discoHues.count { it != "neutro" } >= 3)
        check("tema Discovery legible oscuro",
            discoTheme.stops.all { red(it) < 170 && green(it) < 170 })
        // Rammstein: piel pálida sobre negro, tono sin
        // correr (nada de verde: rojo sigue mandando).
        val skin = IntArray(1000) { 0xFF050505.toInt() }
        for (i in 600 until 920) skin[i] = 0xFFE8BEAA.toInt()
        for (i in 920 until 1000) skin[i] = 0xFFB02030.toInt()
        val skinTheme = coverTheme(skin, dark = true)!!
        check("tema piel no se corre a verde",
            skinTheme.stops.none { green(it) > red(it) + 15 } &&
                skinTheme.stops.any { red(it) > green(it) + 15 })
        // Blanco y negro puro: tema neutro, sin acento
        // inventado.
        val bw = IntArray(1000) { 0xFF101010.toInt() }
        for (i in 500 until 850) bw[i] = 0xFFF5F5F5.toInt()
        for (i in 850 until 1000) bw[i] = 0xFF808080.toInt()
        val bwTheme = coverTheme(bw, dark = true)!!
        check("tema blanco y negro neutro",
            bwTheme.stops.all {
                kotlin.math.abs(red(it) - green(it)) <= 2 &&
                    kotlin.math.abs(green(it) - blue(it)) <= 2
            })
        // Beta8: carátula gris, botones con contraste.
        check("acento gris es neutro para botones",
            coverAccentIsNeutral(bwTheme.accent) &&
                coverAccentIsNeutral(0xFF808080.toInt()) &&
                !coverAccentIsNeutral(0xFF2DD4BF.toInt()))
        check("icono legible sobre acento vivo",
            iconColorOn(0xFFF0D000.toInt()) !=
                0xFFFFFFFF.toInt() &&
                iconColorOn(0xFF102040.toInt()) ==
                0xFFFFFFFF.toInt())
        check("salida estándar o hi-res sobre dispositivo",
            HiResRules.outputKindIsHiRes("hi-res directo") &&
                HiResRules.outputKindIsHiRes("hi-res pedido") &&
                !HiResRules.outputKindIsHiRes(
                    "hi-res no concedido") &&
                !HiResRules.outputKindIsHiRes(
                    "salida estándar") &&
                !HiResRules.outputKindIsHiRes(null))
        // Reflejo verde diminuto no pinta todo verde.
        val tiny = IntArray(1000) { 0xFF0A0A0A.toInt() }
        for (i in 700 until 995) tiny[i] = 0xFFD0D0D0.toInt()
        for (i in 995 until 1000) tiny[i] = 0xFF00FF00.toInt()
        val tinyTheme = coverTheme(tiny, dark = true)!!
        check("reflejo diminuto no domina",
            tinyTheme.stops.none { green(it) > red(it) + 40 })
        check("mini progreso fracción",
            miniProgressFraction(30_000, 120_000) == 0.25f &&
                miniProgressFraction(10, 0) == 0f &&
                miniProgressFraction(999, 100) == 1f)
        check("fade deslizar dirección",
            swipeFadeDirection(-100f, 56f) == -1 &&
                swipeFadeDirection(100f, 56f) == 1 &&
                swipeFadeDirection(10f, 56f) == 0)
        check("estadísticas porcentaje y barra",
            statsPercent(1, 4) == 25 && statsPercent(5, 0) == 0 &&
                statsBarFraction(5, 10) == 0.5f &&
                statsBarFraction(0, 10) == 0f)
    }

    // Decodificador propio FLAC+MP3 (v1.1.4): qué reclama
    // el renderer Rust y qué queda para Android.
    check("decoder reclama FLAC con STREAMINFO",
        RustDecoderRules.canDecode("audio/flac", 192_000, 2, 34))
    check("decoder no reclama FLAC sin STREAMINFO",
        !RustDecoderRules.canDecode("audio/flac", 48_000, 2, 0))
    check("decoder reclama MP3 sin datos de inicio",
        RustDecoderRules.canDecode("audio/mpeg", 44_100, 2, 0))
    check("decoder no reclama AAC/OGG/WAV",
        !RustDecoderRules.canDecode("audio/mp4a-latm", 48_000, 2, 2) &&
            !RustDecoderRules.canDecode("audio/ogg", 48_000, 2, 0) &&
            !RustDecoderRules.canDecode("audio/raw", 48_000, 2, 0))
    check("decoder no reclama sin tasa o canales",
        !RustDecoderRules.canDecode("audio/mpeg", 0, 2, 0) &&
            !RustDecoderRules.canDecode("audio/mpeg", 48_000, 0, 0))
    check("silencio trama corrupta MP3 1152 y FLAC última",
        RustDecoderRules.silenceFrames(
            RustDecoderRules.KIND_MP3, 0) == 1152 &&
            RustDecoderRules.silenceFrames(
                RustDecoderRules.KIND_MP3, 576) == 576 &&
            RustDecoderRules.silenceFrames(
                RustDecoderRules.KIND_FLAC, 4608) == 4608 &&
            RustDecoderRules.silenceFrames(
                RustDecoderRules.KIND_FLAC, 0) == 4096)

    // Beta6: revisión de todos los formatos y fallback.
    check("decoder FLAC tasas y canales reales",
        RustDecoderRules.canDecode("audio/flac", 44_100, 2, 42) &&
            RustDecoderRules.canDecode("audio/flac", 192_000, 2, 42) &&
            RustDecoderRules.canDecode("audio/flac", 8_000, 1, 38) &&
            !RustDecoderRules.canDecode("audio/flac", 44_100, 9, 42) &&
            !RustDecoderRules.canDecode("audio/flac", 999_999, 2, 42))
    check("decoder MP3 tasas MPEG reales",
        RustDecoderRules.canDecode("audio/mpeg", 8_000, 1, 0) &&
            RustDecoderRules.canDecode("audio/mpeg", 22_050, 1, 0) &&
            RustDecoderRules.canDecode("audio/mpeg", 48_000, 2, 0) &&
            !RustDecoderRules.canDecode("audio/mpeg", 96_000, 2, 0) &&
            !RustDecoderRules.canDecode("audio/mpeg", 44_100, 6, 0))
    check("decoder se rinde pronto al inicio, no a mitad",
        RustDecoderRules.shouldGiveUp(9, false) &&
            !RustDecoderRules.shouldGiveUp(9, true) &&
            RustDecoderRules.shouldGiveUp(101, true))
    check("error renderer Rust detectado para fallback",
        RustDecoderRules.isRustRendererError(
            "PlumaRustAudioRenderer error, index=1") &&
            !RustDecoderRules.isRustRendererError(
                "MediaCodecAudioRenderer error") &&
            !RustDecoderRules.isRustRendererError(null))
    check("mapa formatos: Rust FLAC MP3, Android resto",
        AudioFormatRules.routeForMime("audio/flac") ==
            AudioFormatRules.Route.RUST &&
            AudioFormatRules.routeForMime("audio/mpeg") ==
            AudioFormatRules.Route.RUST &&
            AudioFormatRules.routeForMime("audio/mp4a-latm") ==
            AudioFormatRules.Route.ANDROID &&
            AudioFormatRules.routeForMime("audio/vorbis") ==
            AudioFormatRules.Route.ANDROID &&
            AudioFormatRules.routeForMime("audio/opus") ==
            AudioFormatRules.Route.ANDROID &&
            AudioFormatRules.routeForMime("audio/raw") ==
            AudioFormatRules.Route.ANDROID &&
            AudioFormatRules.routeForMime("audio/amr-wb") ==
            AudioFormatRules.Route.ANDROID &&
            AudioFormatRules.routeForMime("audio/x-ms-wma") ==
            AudioFormatRules.Route.DEVICE_DEPENDENT &&
            AudioFormatRules.routeForMime("audio/alac") ==
            AudioFormatRules.Route.DEVICE_DEPENDENT)
    check("extensiones música v1.1.4 oga y amr",
        "oga" in AudioFormatRules.MUSIC_EXTS &&
            "amr" in AudioFormatRules.MUSIC_EXTS &&
            "opus" in AudioFormatRules.MUSIC_EXTS &&
            AUDIO_EXTS == AudioFormatRules.MUSIC_EXTS)

    println()
    println("Resultado: $passed pasaron, $failed fallaron")
    if (failed > 0) kotlin.system.exitProcess(1)
}
