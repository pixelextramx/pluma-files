package com.plumafiles.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.ContentObserver
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import uniffi.pluma_core.AnalysisCallback
import uniffi.pluma_core.DuplicateReport
import uniffi.pluma_core.SpaceEntry
import uniffi.pluma_core.SpaceMap
import uniffi.pluma_core.TrashRecord
import uniffi.pluma_core.copyItems
import uniffi.pluma_core.createFolder
import uniffi.pluma_core.deletePermanent
import uniffi.pluma_core.findDuplicates
import uniffi.pluma_core.folderSize
import uniffi.pluma_core.listDir
import uniffi.pluma_core.moveItems
import uniffi.pluma_core.renameItem
import uniffi.pluma_core.restoreItems
import uniffi.pluma_core.scanFiles
import uniffi.pluma_core.spaceMap
import uniffi.pluma_core.trashItems
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pluma Files — explorador de archivos real.
 * Pantalla en Kotlin con vistas (sin Compose: la ruta de compilación
 * manual de esta máquina no lo soporta; ver README). El trabajo pesado
 * (listar, escanear, copiar, mover, papelera) lo hace el motor Rust
 * vía UniFFI, siempre fuera del hilo de pantalla.
 *
 * Regla de arquitectura (auditoría v1.1.2, aplicada en
 * v1.1.3): MainActivity se frena. Cada función nueva va
 * a su zona (archivo propio, p. ej. SearchIndex.kt) y
 * aquí solo queda el cableado mínimo con el estado de
 * pantalla; nada de engordar el centro.
 */
class MainActivity : Activity() {

    internal val rootPath: String =
        Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"
    internal val trashPath: String get() = File(rootPath, ".PlumaTrash").path

    internal val bg = Executors.newCachedThreadPool()
    internal val thumbPool = Executors.newFixedThreadPool(3)
    internal val handler = Handler(Looper.getMainLooper())
    internal lateinit var prefs: SharedPreferences

    // ---------- Tema ----------
    internal data class Palette(
        val bg: Int, val card: Int, val text: Int, val muted: Int,
        val accent: Int, val chip: Int, val divider: Int, val dark: Boolean
    )

    internal val navy = Color.rgb(13, 27, 76)
    internal lateinit var pal: Palette

    private fun computePalette(): Palette {
        val mode = prefs.getInt("theme", 0) // 0 sistema, 1 claro, 2 oscuro
        val systemDark = (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = mode == 2 || (mode == 0 && systemDark)
        return if (dark) Palette(
            bg = Color.rgb(18, 20, 28), card = Color.rgb(30, 34, 48),
            text = Color.rgb(242, 244, 250), muted = Color.rgb(160, 168, 188),
            accent = Color.rgb(45, 212, 191), chip = Color.rgb(38, 44, 62),
            divider = Color.rgb(44, 50, 68), dark = true
        ) else Palette(
            bg = Color.rgb(246, 247, 251), card = Color.WHITE,
            text = Color.rgb(26, 29, 41), muted = Color.rgb(107, 114, 134),
            accent = Color.rgb(13, 148, 136), chip = Color.rgb(232, 236, 245),
            divider = Color.rgb(226, 230, 240), dark = false
        )
    }

    // ---------- Estado de navegación ----------
    internal enum class Kind { HOME, FOLDER, CATEGORY, RECENT, LARGE, TRASH, SEARCH, ARCHIVE, FAVORITES, DUPLICATES, SPACE_MAP, TAGS }

    // Ventanas con cuadro de búsqueda bajo el encabezado (v0.1.6).
    // Inicio lo lleva dentro de su cuerpo, sobre la tarjeta de
    // almacenamiento; el comprimido no tenía búsqueda.
    private val SEARCHABLE_KINDS = setOf(
        Kind.HOME, Kind.FOLDER, Kind.CATEGORY, Kind.RECENT, Kind.LARGE,
        Kind.TRASH, Kind.FAVORITES, Kind.TAGS
    )
    internal data class Screen(
        val kind: Kind, val title: String,
        val path: String? = null, val query: String? = null
    )

    internal val stack = mutableListOf(Screen(Kind.HOME, "Pluma Files"))
    internal var items: List<Item> = emptyList()
    // Pantalla a la que pertenece `items`. El encabezado se dibuja
    // antes de que la lista cargue (async), así que sin esto el
    // subtítulo mostraba el conteo de la pantalla anterior (v0.1.9:
    // Audio decía «2 elementos», los de la búsqueda previa).
    internal var itemsScreen: Screen? = null
    internal var itemsCount = 0
    // Pestañas por carpeta en Imágenes/Videos/Audio (v0.2.7, como
    // Files de Google): `allItems` es la categoría completa y
    // `items` lo visible tras filtrar por la pestaña activa
    // (null = «Todo»). Así selección, compartir, búsqueda local y
    // la cola de música/video trabajan sobre la lista filtrada.
    internal var allItems: List<Item> = emptyList()
    internal var allItemsScreen: Screen? = null
    internal var activeFolderTab: String? = null
    internal var activeFolderTabCategory: String? = null
    internal var currentTabsRow: LinearLayout? = null
    internal var currentTabsScroll: HorizontalScrollView? = null
    internal var currentTabsScreen: Screen? = null
    // Álbumes en Imágenes y Videos (v0.3.1): cuadrícula de
    // carpetas con portada al entrar, como la galería que mostró
    // Kevin. `albumOpen` es la carpeta abierta, o las claves
    // especiales de «Todas/Todos» y «Favoritos»; null = se ve la
    // cuadrícula de álbumes. Al abrir un álbum de carpeta se
    // sincroniza `activeFolderTab`, así búsqueda local, selección
    // y visor/reproductor trabajan sobre esa lista igual que con
    // las pestañas de v0.2.7 (que siguen en el modo lista).
    internal val albumAllKey = "__todas__"
    internal val albumFavKey = "__favoritos__"
    internal var albumOpen: String? = null
    internal var albumOpenCategory: String? = null
    internal var albumOpenLabel: String? = null
    internal var albums: List<Album> = emptyList()
    // Favoritos (v0.3.1): rutas marcadas con corazón, persistentes
    // en preferencias locales. Se recargan al volver a la app
    // porque el visor también puede marcar/desmarcar.
    internal val favorites = mutableSetOf<String>()
    internal val favoritesLock = Any()
    // Etiquetas de colores (v1.0.6): ruta -> color, en
    // preferencias «pluma» como los favoritos.
    internal val tags = mutableMapOf<String, String>()
    internal val tagsLock = Any()
    internal var subtitleView: TextView? = null
    internal var selectionTitleView: TextView? = null
    // Lista visible (v0.2.2): permite actualizar la categoría en su
    // sitio cuando termina el escaneo, sin reconstruir la pantalla
    // ni perder scroll o selección.
    internal var currentListView: AbsListView? = null
    // Mini-reproductor de música (v0.2.3): firma de lo último
    // pintado, para refrescar solo si cambió canción/estado.
    private var lastMiniSig: String? = null
    // Beta 90: progreso del mini-reproductor en vivo sin
    // repintar la pantalla entera.
    private var miniProgressFill: View? = null
    private var miniProgressRest: View? = null
    private var miniTimeView: TextView? = null
    private val miniTick = object : Runnable {
        override fun run() {
            updateMiniProgress()
            handler.postDelayed(this, 500)
        }
    }
    private fun updateMiniProgress() {
        val fill = miniProgressFill ?: return
        val rest = miniProgressRest ?: return
        if (!MusicSession.started || !MusicEngine.active) return
        val pos = MusicEngine.currentPositionMs()
        val dur = MusicEngine.currentDurationMs()
        val frac = miniProgressFraction(pos, dur)
        fill.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT,
            frac.coerceAtLeast(0.001f)
        )
        rest.layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT,
            (1f - frac).coerceAtLeast(0.001f)
        )
        fun fmt(ms: Long) = "%d:%02d".format(
            java.util.Locale.US, ms / 60000, (ms / 1000) % 60
        )
        miniTimeView?.text =
            if (dur > 0) "${fmt(pos)} / ${fmt(dur)}" else fmt(pos)
    }
    private val musicListener: () -> Unit = {
        val sig = miniSig()
        if (sig != lastMiniSig) render()
    }
    internal var currentAdapter: BaseAdapter? = null
    internal var currentStatusView: TextView? = null
    // Posición de la lista (v0.3.2): Kevin perdía su lugar al
    // seleccionar varios archivos o al volver de visualizar uno,
    // porque render() reconstruye la pantalla entera y la lista
    // nueva nacía en el primer archivo. Antes de reconstruir se
    // captura un ancla por ruta (ScrollAnchor) bajo la identidad
    // de la lista visible, y al pintar la lista nueva se restaura
    // buscando esa ruta; si el archivo ya no existe, el vecino
    // más cercano. Así selección, volver del visor/reproductor/
    // lector/editor/instalador, auto-actualización y regresar de
    // una carpeta conservan el archivo donde estaba.
    internal var currentListKey: String? = null
    // Identidad de la última lista renderizada (v1.1.4):
    // si la destino es otra, arranca arriba del todo.
    internal var lastListIdentity: String? = null
    internal var currentListIsAlbums = false
    internal val savedAnchors = linkedMapOf<String, ScrollAnchor>()
    internal var loading = false
    internal var loadSeq = 0
    internal val selection = linkedSetOf<String>()
    internal var picker: Pair<Boolean, List<Item>>? = null // true=copiar, false=mover
    // Doble panel en pantalla ancha (v1.1.0): carpeta del
    // panel derecho; null = aún sin abrir.
    internal var dualPanelPath: String? = null
    internal var dualPanelItems: List<Item> = emptyList()
    // Selector de destino para comprimir (v0.1.12): selección, nombre
    // del ZIP y destino anterior (para volver al diálogo si cancela).
    internal var compressPicker: Triple<List<Item>, String, String>? = null
    internal var pickerPath: String = rootPath
    internal var pendingLocalSearch: Pair<String, List<Item>>? = null

    // Búsqueda en línea (v0.3.26): se escribe directo en el
    // recuadro y los resultados salen debajo en la misma
    // pantalla, sin diálogo ni ventana aparte. La foto de la
    // lista de origen se guarda para buscar local y para
    // volver a ella sin perder posición al cancelar.
    internal var inlineSearchScreen: Screen? = null
    internal var inlineQuery: String = ""
    internal var inlineEverywhere: Boolean = false
    internal var inlineFocused: Boolean = false
    internal var inlineResults: List<Item> = emptyList()
    internal var inlineSnapshot: List<Item> = emptyList()
    internal var inlineShowingResults: Boolean = false
    // Hueco del cuerpo bajo el recuadro (v0.3.30): los
    // resultados se pintan intercambiando solo este hueco,
    // sin render() completo, para que el campo conserve
    // foco, cursor y teclado mientras Kevin escribe.
    internal var inlineBodySlot: FrameLayout? = null
    internal var inlineBodyScreen: Screen? = null
    internal var inlineChromeViews: List<View> = emptyList()
    internal var inlineSeq = 0
    internal val inlineDebounce = Runnable { runInlineSearch() }
    // APK esperando el permiso de instalar apps desconocidas (v0.2.1):
    // al volver de Ajustes se reintenta solo si Kevin lo permitió.
    internal var pendingInstall: Item? = null
    internal var awaitingInstallPermission = false
    // Contraseñas de comprimidos de esta sesión: SOLO en memoria,
    // nunca se guardan en disco ni en preferencias.
    internal val archivePasswords = mutableMapOf<String, String>()

    // Duplicados y mapa de espacio (v0.3.5): resultados en
    // memoria de la sesión, progreso y cancelación. Nunca se
    // borra nada automático: duplicados solo mueve a papelera
    // lo que Kevin marque y confirme.
    internal sealed interface DuplicateRow {
        data class Header(val group: DuplicateUiGroup, val index: Int) : DuplicateRow
        data class FileRow(val group: DuplicateUiGroup, val item: Item) : DuplicateRow
    }
    internal var duplicateReport: DuplicateReport? = null
    internal var duplicateGroups: List<DuplicateUiGroup> = emptyList()
    internal var duplicateRows: List<DuplicateRow> = emptyList()
    internal var duplicateLoading = false
    internal var duplicateProgress = ""
    internal var duplicateError: String? = null
    internal val duplicateCancel = AtomicBoolean(false)
    internal val duplicateSelection = linkedSetOf<String>()
    internal var duplicateAdapter: BaseAdapter? = null
    internal var duplicateProgressView: TextView? = null
    internal var duplicateFooterText: TextView? = null
    internal var duplicateTrashButton: Button? = null
    internal var lastDuplicateProgressUiMs = 0L

    internal data class SpaceCacheEntry(val map: SpaceMap, val atMs: Long)
    internal val spaceCache = mutableMapOf<String, SpaceCacheEntry>()
    internal var spaceEntries: List<SpaceEntry> = emptyList()
    internal var spaceLoadingPath: String? = null
    internal var spaceProgress = ""
    internal var spaceError: String? = null
    internal val spaceCancel = AtomicBoolean(false)
    internal var spaceProgressView: TextView? = null
    internal var lastSpaceProgressUiMs = 0L

    // Índice en memoria de todo el almacenamiento (para categorías,
    // recientes, grandes y búsqueda global). Se llena en segundo plano.
    @Volatile internal var scanCache: List<Item>? = null
    internal var scanning = false
    // Índice en disco (v1.1.3): se intenta cargar una vez
    // por proceso al pedir el índice; la lógica vive en
    // SearchIndex.kt (zona nueva: MainActivity no crece).
    internal var diskIndexTried = false
    // Invalidar a medio escaneo ya no se pierde: al
    // terminar, se re-escanea una vez más.
    private var pendingRescan = false
    // Escaneo perezoso (v0.3.32): el índice solo se pide
    // cuando búsqueda global/Recientes/Grandes o el gesto
    // de actualizar lo necesitan (ScanPolicy). Una vez
    // pedido, se mantiene al día como siempre.
    internal var scanWanted = false
    // Restauración de cola guardada ya intentada en
    // este proceso (v1.1.4: diferida tras el primer
    // pintado, una sola vez).
    private var savedQueueRestoreTried = false

    // Conteos rápidos de categorías (v0.1.9): salen del índice de
    // Android (MediaStore) y de la caché persistente, para que el
    // Inicio los muestre al instante sin esperar el escaneo Rust.
    // Cuando el escaneo termina, sus conteos mandan (coinciden con
    // la lista que se abre al tocar la categoría).
    @Volatile internal var mediaCounts: Map<String, Int> = emptyMap()
    private var countsRefreshing = false
    private var lastCountsRefreshMs = 0L
    private var lastObserverScanMs = 0L
    // Auto-actualización de la lista visible (v0.2.2): al aparecer
    // un archivo nuevo (p. ej. un APK recién compilado en Download)
    // la ventana se refresca sola, sin cerrar la app.
    private var refreshingList = false
    private var pendingListRefresh = false
    private val autoRescanRunnable = Runnable { maybeAutoRescan() }
    private var countsObserver: ContentObserver? = null
    private val countsDebounce = Runnable { onMediaStoreChanged() }

    internal lateinit var container: FrameLayout
    internal var undoBar: View? = null
    internal var trashIndexCache: org.json.JSONObject? = null
    internal val thumbCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    // v0.3.3 (punto 14): URI de MediaStore por ruta, para pedir
    // la miniatura ya hecha por Android (loadThumbnail) en vez
    // de decodificar el archivo. Se llena al listar categorías
    // y al resolver una ruta suelta; los fallos también se
    // recuerdan para no consultar en cada celda reciclada.
    internal val mediaUriByPath = ConcurrentHashMap<String, Uri>()
    internal val mediaUriMiss: MutableSet<String> =
        ConcurrentHashMap.newKeySet()

    internal val sortMode: Int get() = prefs.getInt("sort", 0) // 0 nombre, 1 fecha, 2 tamaño
    internal val gridMode: Boolean get() = prefs.getBoolean("grid", false)
    // Archivos ocultos (v0.3.18, punto 6): por defecto no se
    // muestran; el ajuste vive en Inicio > Ajustes y respaldo.
    internal val showHidden: Boolean
        get() = prefs.getBoolean("show_hidden", false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Medición de arranque honesta (v1.1.4): desde la
        // primera actividad, no desde un proceso que pudo
        // nacer antes en segundo plano.
        PlumaPerf.noteActivityStart()
        L.init(this)
        prefs = getSharedPreferences("pluma", Context.MODE_PRIVATE)
        // Los conteos guardados por versiones anteriores a la v0.1.11
        // incluían miniaturas (.thumbnails); no se reutilizan.
        mediaCounts = if (prefs.getInt("counts_filter_version", 0) >= 11 &&
            prefs.getBoolean("counts_show_hidden", false) == showHidden) {
            categories.mapNotNull { cat ->
                val v = prefs.getInt("count_" + cat.title, -1)
                if (v >= 0) cat.title to v else null
            }.toMap()
        } else emptyMap()
        registerCountsObserver()
        synchronized(favoritesLock) {
            favorites.clear()
            favorites.addAll(Favorites.load(this))
        }
        pruneFavoritesAsync()
        synchronized(tagsLock) {
            tags.clear()
            tags.putAll(Tags.load(this))
        }
        pruneTagsAsync()
        pal = computePalette()
        container = FrameLayout(this)
        setContentView(container)
        // Acceso rápido a carpeta (v1.1.0) desde la pantalla
        // de inicio del teléfono.
        handleOpenPathIntent(intent)
        // Cola de música guardada (v1.1.0): el
        // mini-reproductor la ofrece en pausa, donde
        // quedó. Beta3: se restaura DESPUÉS del primer
        // pintado, no en onCreate —comprobar que cada
        // canción de la cola existe (pueden ser cientos)
        // y crear ExoPlayer + cargar el motor Rust ahí
        // bloqueaba Inicio en el arranque en frío
        // (diagnóstico de Kevin en v1.1.4: 30,376 ms).
        // Inicio pinta primero; el mini-reproductor
        // aparece enseguida al terminar de restaurar.
        container.post {
            if (StartupRules.shouldRestoreSavedQueue(
                    alreadyTried = savedQueueRestoreTried,
                    queueEmpty = MusicEngine.queuePaths.isEmpty(),
                    activityAlive = !isFinishing && !isDestroyed
                )
            ) {
                savedQueueRestoreTried = true
                val restored = runCatching {
                    MusicEngine.restoreSavedQueue(this)
                }.getOrDefault(false)
                if (restored) {
                    MusicSession.started = true
                    render()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleOpenPathIntent(intent)) render()
    }

    /** Abre la carpeta del acceso directo, con huella si
     *  está bloqueada. True si navegó. */
    private fun handleOpenPathIntent(intent: Intent?): Boolean {
        val path = intent?.getStringExtra("open_path") ?: return false
        intent.removeExtra("open_path")
        val dir = File(path)
        if (!dir.isDirectory) return false
        openFolderGuarded(
            Item(path, dir.name, true, 0, dir.lastModified())
        )
        return true
    }

    /** Entra a una carpeta; si está bloqueada con huella
     *  (v1.1.0) y aún no se desbloqueó en esta sesión,
     *  pide huella o PIN antes de mostrarla. */
    internal fun openFolderGuarded(item: Item) {
        val locked = runCatching {
            FolderLock.isLocked(this, item.path)
        }.getOrDefault(false)
        if (!locked ||
            FolderLock.isUnlockedInSession(item.path)
        ) {
            stack.add(Screen(Kind.FOLDER, item.name, item.path))
            render()
            return
        }
        if (!FolderLock.canAuthenticate(this)) {
            toast(
                L.t("Esta carpeta está bloqueada, pero el ") +
                    L.t("teléfono no tiene huella ni PIN para abrirla.")
            )
            return
        }
        FolderLock.authenticate(
            this,
            L.t("Carpeta bloqueada"),
            item.name
        ) { ok ->
            if (ok) {
                FolderLock.markUnlocked(item.path)
                stack.add(
                    Screen(Kind.FOLDER, item.name, item.path)
                )
                render()
            } else {
                toast(L.t("No se pudo desbloquear"))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(miniTick)
        handler.post(miniTick)
        PlumaDiagnostics.noteZone(L.t("Explorador"))
        if (MusicSession.started) MusicEngine.addListener(musicListener)
        synchronized(favoritesLock) {
            favorites.clear()
            favorites.addAll(Favorites.load(this))
        }
        synchronized(tagsLock) {
            tags.clear()
            tags.putAll(Tags.load(this))
        }
        if (Environment.isExternalStorageManager()) {
            refreshCounts()
            if (!scanning && ScanPolicy.shouldScanOnResume(
                    scanCache != null, scanWanted,
                    ScanPolicy.needsIndex(stack.last().kind.name),
                    inlineEverywhere && inlineQuery.isNotEmpty()
                )
            ) ensureScan()
            render()
            // Si mientras Pluma estaba detrás apareció un archivo
            // nuevo, la lista visible se pone al día sola (v0.2.2).
            refreshVisibleList()
            maybeAutoRescan()
            maybeShowDiagnosticNotice()
            // Volvimos de Ajustes tras pedir permiso de instalación:
            // si Kevin lo permitió, el instalador se abre solo.
            if (awaitingInstallPermission) {
                awaitingInstallPermission = false
                val item = pendingInstall
                pendingInstall = null
                if (item != null) {
                    if (packageManager.canRequestPackageInstalls()) {
                        launchInstaller(item)
                    } else {
                        toast(L.t("No se permitió instalar desde Pluma Files. ") +
                            L.t("Toca el APK otra vez si quieres intentarlo de nuevo."))
                    }
                }
            }
        } else {
            showPermission()
        }
    }

    override fun onPause() {
        handler.removeCallbacks(miniTick)
        if (MusicSession.started) {
            // Cola en pausa confirmada en disco antes de
            // segundo plano (v1.1.4).
            runCatching { MusicEngine.persistForBackground(this) }
            MusicEngine.removeListener(musicListener)
        }
        super.onPause()
    }

    override fun onDestroy() {
        countsObserver?.let { contentResolver.unregisterContentObserver(it) }
        handler.removeCallbacks(countsDebounce)
        handler.removeCallbacks(autoRescanRunnable)
        super.onDestroy()
    }

    @Deprecated("Navegación propia con pila de pantallas")
    override fun onBackPressed() {
        when {
            compressPicker != null -> cancelCompressPicker()
            duplicateSelection.isNotEmpty() &&
                stack.last().kind == Kind.DUPLICATES -> {
                duplicateSelection.clear(); render()
            }
            selection.isNotEmpty() && picker == null -> { selection.clear(); render() }
            // Atrás con búsqueda en línea activa la cancela y
            // vuelve a la lista, sin salir de la pantalla.
            inlineQuery.isNotEmpty() || inlineFocused ->
                cancelInlineSearch(stack.last())
            picker != null -> { picker = null; render() }
            albumOpen != null && stack.last().kind == Kind.CATEGORY &&
                stack.last().title == albumOpenCategory -> closeAlbum()
            stack.size > 1 -> {
                if (stack.last().kind == Kind.DUPLICATES) duplicateCancel.set(true)
                if (stack.last().kind == Kind.SPACE_MAP) spaceCancel.set(true)
                stack.removeAt(stack.lastIndex); selection.clear(); render()
            }
            else -> super.onBackPressed()
        }
    }

    // ---------- Permiso ----------

    private fun showPermission() {
        val pad = dp(24)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(pal.bg)
        }
        applyStatusBarPadding(layout, 24)
        layout.addView(logoView(dp(84)).apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        })
        layout.addView(TextView(this).apply {
            text = "Pluma Files"
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.text)
            gravity = Gravity.CENTER
        })
        layout.addView(TextView(this).apply {
            text = L.t("Navega, ligero como una pluma")
            textSize = 15f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(18))
        })
        layout.addView(TextView(this).apply {
            text = L.t("Para mostrarte tus carpetas, Pluma Files necesita el permiso ") +
                L.t("«Acceso a todos los archivos».\n\n") +
                L.t("Es el permiso normal de cualquier explorador de archivos. ") +
                L.t("La app no tiene internet, no tiene cuentas y no manda nada a ningún lado: ") +
                L.t("solo trabaja con los archivos de tu teléfono.\n\n") +
                L.t("Al tocar el botón se abren los Ajustes de Android; ahí activa ") +
                L.t("«Permitir acceso para administrar todos los archivos» y regresa.")
            textSize = 16f
            setTextColor(pal.text)
        })
        layout.addView(Button(this).apply {
            text = L.t("Conceder acceso a todos los archivos")
            setOnClickListener { openAllFilesSettings() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
        })
        container.removeAllViews()
        container.addView(layout)
        container.requestApplyInsets()
    }

    private fun openAllFilesSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (e2: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    // ---------- Escaneo / índice ----------

    /** Pide el índice Rust (v0.3.32): lo construye si no
     *  existe; con force lo reconstruye (arrastrar para
     *  actualizar). Es la única puerta de entrada al
     *  escaneo completo. */
    internal fun ensureScan(force: Boolean = false) {
        scanWanted = true
        if (force) {
            scanCache = null
            diskIndexTried = true
        }
        if (scanCache == null && !scanning) {
            if (!diskIndexTried) {
                diskIndexTried = true
                loadDiskIndexThenScan()
            } else startScan()
        }
    }

    internal fun startScan() {
        scanning = true
        val startedMs = System.currentTimeMillis()
        bg.execute {
            val result = try {
                scanFiles(rootPath).items.map {
                    Item(it.path, it.name, it.isDir, it.sizeBytes.let { RustSafe.count(it) }, it.modifiedMs)
                }
            } catch (e: Throwable) {
                // Throwable y no Exception: si el motor nativo no carga
                // (UnsatisfiedLinkError) la app debe seguir abierta y
                // avisar, no cerrarse al arrancar (pasó en la v0.1.2).
                emptyList()
            }
            // v1.1.3: el índice bueno se guarda en disco
            // para el próximo arranque; uno vacío (fallo)
            // nunca pisa el guardado.
            if (result.isNotEmpty()) {
                SearchIndex.save(
                    indexFile(), rootPath, result,
                    System.currentTimeMillis()
                )
            }
            val scanMs = System.currentTimeMillis() - startedMs
            runOnUiThread {
                scanning = false
                // Un escaneo vacío con índice previo (p. ej.
                // cargado de disco) no lo borra: fue un fallo,
                // no un teléfono sin archivos.
                if (result.isNotEmpty() || scanCache.isNullOrEmpty()) {
                    scanCache = result
                }
                // Medición (v0.3.32, punto 12): tiempo de
                // escaneo y tamaño del índice al diagnóstico
                // compartible, sin rutas ni datos personales.
                PlumaPerf.noteScan(this, scanMs, result.size)
                onIndexReady(scanCache ?: result)
                if (pendingRescan) {
                    pendingRescan = false
                    startScan()
                }
            }
        }
    }

    internal fun invalidateScan() {
        // Perezoso (v0.3.32): si el índice nunca se pidió,
        // copiar/mover/borrar no dispara un escaneo completo;
        // la lista visible se pone al día por MediaStore.
        if (!ScanPolicy.invalidateStartsScan(
                scanWanted, scanCache != null
            )
        ) return
        if (scanning) {
            // v1.1.3: el escaneo en curso puede traer la
            // foto de antes del cambio; al terminar se
            // re-escanea una vez. El índice viejo se queda
            // visible mientras tanto.
            pendingRescan = true
            return
        }
        scanCache = null
        startScan()
    }

    // ---------- Catálogo (v0.3.4) ----------
    // Listas y conteos de categorías viven en Catalog.kt (punto 2
    // de la auditoría): MediaStore al instante, escaneo Rust que
    // reconcilia y el mismo filtro de miniaturas en ambas
    // fuentes. Aquí solo delegaciones con el estado de la
    // pantalla (raíz, papelera, orden, registro de miniaturas).

    internal fun persistCounts(counts: Map<String, Int>) =
        Catalog.persistCounts(prefs, counts, showHidden)




    internal fun refreshCounts(force: Boolean = false) {
        if (countsRefreshing) return
        val now = System.currentTimeMillis()
        if (!force && now - lastCountsRefreshMs < 3000) return
        countsRefreshing = true
        bg.execute {
            val counts = queryMediaCounts()
            runOnUiThread {
                countsRefreshing = false
                lastCountsRefreshMs = System.currentTimeMillis()
                if (counts.isNotEmpty()) {
                    mediaCounts = mediaCounts + counts
                    // Se persiste el conteo fresco: si la app se
                    // cierra antes del próximo escaneo, el arranque
                    // en frío ya trae el número nuevo (v0.2.2). El
                    // escaneo, al terminar, guarda el suyo encima.
                    persistCounts(mediaCounts)
                    val topNow = stack.last()
                    if (picker == null && (topNow.kind == Kind.HOME ||
                        (topNow.kind == Kind.CATEGORY &&
                            itemsScreen == topNow && items.isEmpty()))
                    ) render()
                }
            }
        }
    }
    private fun queryMediaCounts(): Map<String, Int> =
        Catalog.queryMediaCounts(contentResolver, showHidden)


    private fun registerCountsObserver() {
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                handler.removeCallbacks(countsDebounce)
                handler.postDelayed(countsDebounce, 1500)
            }
        }
        countsObserver = observer
        listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Files.getContentUri("external"),
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        ).forEach { uri ->
            try {
                contentResolver.registerContentObserver(uri, true, observer)
            } catch (e: Throwable) {
                // Sin observer se refresca al volver al Inicio igual.
            }
        }
    }

    private fun onMediaStoreChanged() {
        if (!Environment.isExternalStorageManager()) return
        refreshCounts(force = true)
        // Auto-actualización (v0.2.2): si la ventana visible es una
        // categoría, carpeta, Recientes o Archivos grandes, su
        // lista se refresca sola al aparecer un archivo nuevo
        // (p. ej. el APK de Asiste recién compilado en Download),
        // sin cerrar la app y conservando scroll y selección.
        // El observer ya viene con debounce de 1.5 s.
        refreshVisibleList()
        maybeAutoRescan()
    }

    /** Re-escaneo Rust en segundo plano con freno (v0.2.2): recoge
     *  lo que MediaStore no indexó. Mínimo 10 s entre re-escaneos
     *  automáticos (30 s en Inicio) para no gastar batería si
     *  Android está indexando mucho; si toca esperar, se programa
     *  para cuando el freno expire, así el archivo nuevo aparece
     *  en segundos sin bucles. El escaneo viejo se conserva
     *  mientras tanto y al terminar reconcilia en su sitio. */
    private fun maybeAutoRescan() {
        if (!Environment.isExternalStorageManager()) return
        if (picker != null || compressPicker != null) return
        val kind = stack.last().kind
        if (kind !in setOf(
                Kind.HOME, Kind.CATEGORY, Kind.FOLDER,
                Kind.RECENT, Kind.LARGE
            )
        ) return
        if (scanning) return
        if (!ScanPolicy.shouldAutoRescan(
                scanWanted, scanCache != null
            )
        ) return
        val minInterval = if (kind == Kind.HOME) 30_000L else 10_000L
        val now = System.currentTimeMillis()
        val wait = lastObserverScanMs + minInterval - now
        if (scanCache != null && wait > 0) {
            handler.removeCallbacks(autoRescanRunnable)
            handler.postDelayed(autoRescanRunnable, wait + 500)
            return
        }
        lastObserverScanMs = now
        if (scanCache == null) invalidateScan() else startScan()
    }

    /** Refresca la lista de la ventana visible sin reconstruir la
     *  pantalla (v0.2.2). Categoría: MediaStore unido a lo que el
     *  escaneo ya conocía (así no desaparece lo no indexado ni
     *  tarda en aparecer lo nuevo); carpeta: listado directo;
     *  Recientes/Grandes: salen del escaneo, que maybeAutoRescan
     *  relanza y reconcilia al terminar. */
    internal fun refreshVisibleList() {
        if (picker != null || compressPicker != null) return
        val screen = stack.last()
        if (screen.kind !in setOf(
                Kind.CATEGORY, Kind.FOLDER, Kind.RECENT, Kind.LARGE,
                Kind.FAVORITES, Kind.TRASH, Kind.TAGS
            )
        ) return
        if (itemsScreen != screen || currentAdapter == null) return
        if (refreshingList) {
            pendingListRefresh = true
            return
        }
        refreshingList = true
        val done: () -> Unit = {
            refreshingList = false
            if (pendingListRefresh) {
                pendingListRefresh = false
                refreshVisibleList()
            }
        }
        when (screen.kind) {
            Kind.CATEGORY -> {
                val cat = categories.firstOrNull { it.title == screen.title }
                if (cat == null) { done(); return }
                val cache = scanCache
                // Este refresco manda sobre una carga inicial que
                // aún viniera en camino con datos viejos.
                ++loadSeq
                bg.execute {
                    val media = queryMediaCategory(cat)
                    val fresh = if (media == null) null else {
                        val byPath = linkedMapOf<String, Item>()
                        if (!cache.isNullOrEmpty())
                            scanCategoryList(cat, cache)
                                .forEach { byPath[it.path] = it }
                        media.forEach { byPath[it.path] = it }
                        sorted(byPath.values.toList())
                    }
                    runOnUiThread {
                        if (fresh != null && stack.last() == screen &&
                            picker == null && compressPicker == null
                        ) updateVisibleList(screen, fresh)
                        done()
                    }
                }
            }
            Kind.FOLDER -> {
                // loadItems ya lista la carpeta de verdad; su
                // callback normal perdería el scroll, así que se
                // captura la posición y se restaura.
                val list = currentListView
                val anchorPos = list?.firstVisiblePosition ?: 0
                val anchorPath = items.getOrNull(anchorPos)?.path
                val anchorTop = list?.getChildAt(0)?.top ?: 0
                loadItems(screen) { loaded, error ->
                    if (stack.last() == screen && error == null) {
                        updateVisibleList(screen, loaded)
                        // updateVisibleList ancla por su cuenta si
                        // la lista cambió; si no cambió, no toca nada.
                        if (loaded.map { it.path } ==
                            items.map { it.path }
                        ) {
                            val pos = anchorPath?.let { p ->
                                loaded.indexOfFirst { it.path == p }
                            }?.takeIf { it >= 0 } ?: anchorPos
                            if (list is ListView)
                                list.setSelectionFromTop(pos, anchorTop)
                            else list?.setSelection(pos)
                        }
                    }
                    done()
                }
            }
            Kind.FAVORITES, Kind.TRASH, Kind.TAGS -> {
                loadItems(screen) { loaded, error ->
                    if (stack.last() == screen && error == null)
                        updateVisibleList(screen, loaded)
                    done()
                }
            }
            else -> {
                // Recientes/Grandes: el re-escaneo con freno los
                // pone al día y reconcileVisible actualiza en su
                // sitio al terminar.
                done()
            }
        }
    }

    // ---------- Render principal ----------

    internal fun render() {
        if (!Environment.isExternalStorageManager()) return
        // Recientes/Grandes salen del índice: pedirlo al
        // entrar, no al abrir la app (v0.3.32).
        if (picker == null && compressPicker == null &&
            ScanPolicy.needsIndex(stack.last().kind.name)
        ) ensureScan()
        // Antes de reconstruir, guardar dónde estaba la
        // lista: el re-render de la misma lista se restaura
        // sobre su archivo ancla (selección, orden, refresco).
        captureAnchor()
        val returnPath = ReturnAnchor.take()
        // Beta8 (Kevin: «lista siempre arriba al volver»):
        // navegar a otra carpeta/ventana o volver del
        // visor/reproductor/lector/editor deja la lista
        // destino desde el principio, sin restaurar ancla
        // vieja de esa lista.
        val destinationIdentity =
            if (picker != null || compressPicker != null) {
                pickerListKey()
            } else {
                screenListKey(stack.last())
            }
        if (listStartsAtTop(
                lastListIdentity, destinationIdentity,
                returnPath != null
            )
        ) {
            savedAnchors.keys.removeAll {
                it == destinationIdentity ||
                    it == "$destinationIdentity|albums" ||
                    it == "$destinationIdentity|inline-search"
            }
        }
        lastListIdentity = destinationIdentity
        currentListView = null
        currentAdapter = null
        currentStatusView = null
        currentListKey = null
        currentListIsAlbums = false
        pal = computePalette()
        window.statusBarColor = navy
        // render() corre tras setContentView en onCreate; aun
        // así va por la vía segura con decorView.post (v0.3.11).
        applySystemBarsAppearanceSafely(
            appearance = 0,
            mask = android.view.WindowInsetsController
                .APPEARANCE_LIGHT_STATUS_BARS
        )
        container.removeAllViews()
        inlineBodySlot = null
        inlineBodyScreen = null
        inlineChromeViews = emptyList()
        undoBar = null
        currentTabsRow = null
        currentTabsScroll = null
        currentTabsScreen = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
        }
        if (picker != null || compressPicker != null) {
            root.addView(header(
                title = when {
                    compressPicker != null -> L.t("Guardar ZIP en…")
                    picker!!.first -> L.t("Copiar a…")
                    else -> L.t("Mover a…")
                },
                subtitle = pickerPath.removePrefix(rootPath).ifEmpty { L.t("Almacenamiento interno") },
                showBack = true
            ) {
                if (compressPicker != null) cancelCompressPicker()
                else { picker = null; render() }
            })
            root.addView(pickerBody(), weight1())
            root.addView(pickerFooter())
        } else {
            val screen = stack.last()
            root.addView(headerFor(screen))
            // Cuadro de búsqueda bajo el encabezado en cada ventana que
            // tiene buscar (v0.1.6, pedido por Kevin), igual que en
            // Inicio y en vez de la lupa suelta. En el comprimido no
            // había búsqueda y no se inventa una; en selección tampoco.
            if (selection.isEmpty() && screen.kind in SEARCHABLE_KINDS) {
                root.addView(searchBox(screen).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(16); marginEnd = dp(16)
                        topMargin = dp(12); bottomMargin = dp(4)
                    }
                })
            }
            // Álbumes/Lista (v0.3.1) en Imágenes y Videos, bajo el
            // buscador. Pestañas por carpeta (v0.2.7) solo en modo
            // lista en esas dos (en álbumes manda la cuadrícula o
            // el álbum abierto) y siempre en Audio. En selección
            // se ocultan, igual que el cuadro de búsqueda.
            val chrome = mutableListOf<View>()
            if (selection.isEmpty() && inlineQuery.isEmpty() &&
                isAlbumCategory(screen)) {
                chrome += albumsToggleBar(screen)
            }
            if (selection.isEmpty() && inlineQuery.isEmpty() &&
                isTabbedCategory(screen) &&
                !(isAlbumCategory(screen) && albumsMode(screen.title))
            ) {
                chrome += folderTabsBar(screen)
            }
            if (screen.kind == Kind.FOLDER && inlineQuery.isEmpty())
                chrome += breadcrumbs(screen.path ?: rootPath)
            inlineChromeViews = chrome
            chrome.forEach { root.addView(it) }
            val bodySlot = FrameLayout(this)
            inlineBodySlot = bodySlot
            inlineBodyScreen = screen
            bodySlot.addView(
                bodyFor(screen),
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            root.addView(
                wrapPullRefresh(screen, wrapDualPanel(screen, bodySlot)),
                weight1()
            )
            // Mini-reproductor (v0.2.3): si hay música cargada, se
            // puede pausar, saltar o volver al reproductor sin
            // perder la cola mientras se navega por la app.
            if (MusicSession.started && MusicEngine.active)
                root.addView(miniPlayerBar())
            lastMiniSig = miniSig()
        }
        container.addView(root)
        // Las pantallas se intercambian como hijos del contenedor: sin
        // esto Android no vuelve a repartir los insets y el encabezado
        // nuevo nunca recibe el alto de la barra de estado (v0.1.0).
        container.requestApplyInsets()
        PlumaPerf.noteFirstRender(this)
    }

    internal fun weight1() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
    )


    internal fun header(
        title: String, subtitle: String, showBack: Boolean,
        screen: Screen? = null, onBack: () -> Unit
    ): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(navy)
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }
        applyStatusBarPadding(bar, 10)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (showBack) {
            row.addView(headerButton(PromoIcon.BACK, L.t("Volver")) { onBack() })
        } else {
            row.addView(logoView(dp(46)).apply {
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                    marginEnd = dp(8)
                }
            })
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titles.addView(TextView(this).apply {
            text = title
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        titles.addView(TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(Color.rgb(125, 211, 252))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            subtitleView = this
        })
        row.addView(titles)
        if (screen != null) {
            // La búsqueda vive en el cuadro bajo el encabezado (Inicio
            // v0.1.5, resto de ventanas v0.1.6); sin lupa suelta.
            if ((screen.kind == Kind.FOLDER || screen.kind == Kind.CATEGORY ||
                screen.kind == Kind.SEARCH || screen.kind == Kind.FAVORITES ||
                screen.kind == Kind.TAGS) &&
                !isAlbumsGrid(screen)
            ) {
                row.addView(headerButton(
                    if (gridMode) PromoIcon.LIST else PromoIcon.GRID,
                    if (gridMode) L.t("Ver en lista") else L.t("Ver en cuadrícula")
                ) {
                    prefs.edit().putBoolean("grid", !gridMode).apply(); render()
                })
                row.addView(headerButton(PromoIcon.SORT, L.t("Ordenar")) { showSortDialog() })
            }
            if (screen.kind == Kind.FOLDER) {
                row.addView(headerButton(PromoIcon.PLUS, L.t("Crear carpeta")) { showCreateFolderDialog(screen.path ?: rootPath) })
            }
            if (screen.kind == Kind.TRASH) {
                row.addView(headerButton(PromoIcon.TRASH, L.t("Vaciar papelera")) { confirmEmptyTrash() })
            }
            if (screen.kind == Kind.HOME) {
                // Sin botón de refrescar desde v0.3.26: se
                // actualiza arrastrando hacia abajo.
                row.addView(headerButton(
                    if (pal.dark) PromoIcon.SUN else PromoIcon.MOON,
                    if (pal.dark) L.t("Cambiar tema, ahora oscuro") else L.t("Cambiar tema, ahora claro")
                ) { showThemeDialog() })
            }
            // Duplicados y Mapa también se actualizan
            // arrastrando hacia abajo (v0.3.26), sin botón.
        }
        bar.addView(row)
        return bar
    }

    /** Icono del encabezado: dibujado (v0.3.16, sin emoticones),
     *  26dp en área táctil de 48dp, con descripción en español. */
    internal fun headerButton(
        icon: PromoIcon, description: String, action: () -> Unit
    ) = FrameLayout(this).apply {
        contentDescription = description
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        isClickable = true
        setOnClickListener { action() }
        addView(PromoIconView(this@MainActivity, icon, Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26)).apply {
                gravity = Gravity.CENTER
            }
        })
    }


    /**
     * Pull-to-refresh (v0.3.26): arrastrar hacia abajo desde
     * arriba actualiza, y el botón de refrescar del
     * encabezado desaparece. En Inicio, categorías, carpetas,
     * álbumes, Recientes, Grandes, Favoritos y Papelera, y
     * también en Duplicados/Mapa (donde vivía el otro botón).
     * No se activa con selección múltiple ni selector, ni si
     * la lista no está arriba del todo.
     */
    private fun wrapPullRefresh(screen: Screen, body: View): View {
        if (screen.kind !in setOf(
                Kind.HOME, Kind.CATEGORY, Kind.FOLDER, Kind.RECENT,
                Kind.LARGE, Kind.FAVORITES, Kind.TRASH, Kind.TAGS,
                Kind.DUPLICATES, Kind.SPACE_MAP
            )
        ) return body
        val promoPal = promoPalette(this)
        return PullRefreshLayout(
            this, promoPal,
            enabledProvider = {
                selection.isEmpty() && picker == null &&
                    compressPicker == null && stack.last() == screen &&
                    inlineQuery.isEmpty()
            },
            onRefresh = { pullRefreshAction(screen) }
        ).apply {
            addView(body, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
    }

    /** Qué refresca el gesto en cada pantalla (v0.3.26). */
    private fun pullRefreshAction(screen: Screen) {
        when (screen.kind) {
            Kind.HOME -> {
                refreshCounts(force = true)
                ensureScan(force = true)
            }
            Kind.CATEGORY -> {
                refreshCounts(force = true)
                refreshVisibleList()
                ensureScan(force = true)
            }
            Kind.FOLDER, Kind.FAVORITES, Kind.TRASH, Kind.TAGS -> {
                refreshVisibleList()
            }
            Kind.RECENT, Kind.LARGE -> {
                refreshCounts(force = true)
                ensureScan(force = true)
            }
            Kind.DUPLICATES -> {
                if (!duplicateLoading) startDuplicateScan(force = true)
            }
            Kind.SPACE_MAP -> {
                if (spaceLoadingPath != (screen.path ?: rootPath)) {
                    startSpaceMap(screen.path ?: rootPath, force = true)
                }
            }
            else -> Unit
        }
    }

    /**
     * Doble panel en tablet/pantalla ancha (v1.1.0): a la
     * izquierda la pantalla de siempre y a la derecha otra
     * carpeta, para copiar/mover la selección con un toque
     * sin salir y entrar. En teléfono no cambia nada.
     */
    internal fun wrapDualPanel(screen: Screen, body: View): View {
        val widthDp = resources.displayMetrics.widthPixels /
            resources.displayMetrics.density
        if (widthDp < 840 || picker != null ||
            compressPicker != null ||
            screen.kind !in setOf(
                Kind.FOLDER, Kind.CATEGORY, Kind.FAVORITES,
                Kind.TAGS, Kind.RECENT, Kind.LARGE
            )
        ) return body
        if (dualPanelPath == null) dualPanelPath = rootPath
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        row.addView(body, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.MATCH_PARENT, 1.15f))
        row.addView(View(this).apply {
            setBackgroundColor(pal.divider)
            layoutParams = LinearLayout.LayoutParams(
                dp(1).coerceAtLeast(1),
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        row.addView(dualPanelBody(), LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        return row
    }

    private fun dualPanelBody(): View {
        val path = dualPanelPath ?: rootPath
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        col.addView(TextView(this).apply {
            text = File(path).name.ifEmpty {
                L.t("Almacenamiento interno")
            }
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(pal.text)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        col.addView(TextView(this).apply {
            text = path.removePrefix(rootPath)
                .ifEmpty { L.t("Almacenamiento interno") }
            textSize = 12.5f
            setTextColor(pal.muted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
        }
        fun actionButton(label: String, action: () -> Unit) =
            TextView(this).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = dp(44)
                setTextColor(pal.text)
                background = rounded(pal.chip, dp(999))
                setPadding(dp(14), dp(10), dp(14), dp(10))
                isClickable = true
                isFocusable = true
                contentDescription = label
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginEnd = dp(8) }
                setOnClickListener { action() }
            }
        actions.addView(actionButton(L.t("Subir")) {
            val parent = File(path).parent
            if (parent != null &&
                parent.startsWith(rootPath)
            ) {
                dualPanelPath = parent
                render()
            }
        })
        actions.addView(actionButton(L.t("Copiar aquí")) {
            dualPanelTransfer(copy = true)
        })
        actions.addView(actionButton(L.t("Mover aquí")) {
            dualPanelTransfer(copy = false)
        })
        col.addView(actions)
        val listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(listBox)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        val loadingText = TextView(this).apply {
            text = L.t("Cargando…")
            setTextColor(pal.muted)
            setPadding(dp(8), dp(16), dp(8), dp(16))
        }
        listBox.addView(loadingText)
        bg.execute {
            val entries = runCatching {
                File(path).listFiles()?.map {
                    Item(
                        it.path, it.name, it.isDirectory,
                        if (it.isDirectory) 0 else it.length(),
                        it.lastModified()
                    )
                }?.sortedWith(
                    compareByDescending<Item> { it.isDir }
                        .thenBy { it.name.lowercase() }
                ) ?: emptyList()
            }.getOrDefault(emptyList())
            runOnUiThread {
                if (dualPanelPath != path) return@runOnUiThread
                dualPanelItems = entries
                listBox.removeAllViews()
                if (entries.isEmpty()) {
                    listBox.addView(TextView(this).apply {
                        text = L.t("Esta carpeta está vacía")
                        setTextColor(pal.muted)
                        setPadding(dp(8), dp(16), dp(8), dp(16))
                    })
                }
                entries.forEach { item ->
                    listBox.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8), dp(10), dp(8), dp(10))
                        isClickable = true
                        isFocusable = true
                        contentDescription = item.name
                        addView(PromoIconView(
                            this@MainActivity,
                            if (item.isDir) PromoIcon.FOLDER
                            else PromoIcon.DOC,
                            pal.accent
                        ).apply {
                            layoutParams =
                                LinearLayout.LayoutParams(
                                    dp(26), dp(26)
                                ).apply { marginEnd = dp(10) }
                        })
                        addView(TextView(this@MainActivity).apply {
                            text = item.name
                            textSize = 15f
                            setTextColor(pal.text)
                            maxLines = 1
                            ellipsize =
                                android.text.TextUtils
                                    .TruncateAt.END
                        })
                        setOnClickListener {
                            if (item.isDir) {
                                val locked = runCatching {
                                    FolderLock.isLocked(
                                        this@MainActivity, item.path
                                    )
                                }.getOrDefault(false)
                                if (locked && !FolderLock
                                        .isUnlockedInSession(item.path)
                                ) {
                                    openFolderGuarded(item)
                                } else {
                                    dualPanelPath = item.path
                                    render()
                                }
                            } else {
                                openItem(item, stack.last())
                            }
                        }
                    })
                }
            }
        }
        return col
    }

    /** Copia o mueve la selección al panel derecho. */
    private fun dualPanelTransfer(copy: Boolean) {
        val dest = dualPanelPath ?: return
        val chosen = items.filter { it.path in selection }
        if (chosen.isEmpty()) {
            toast(
                L.t("Selecciona archivos a la izquierda ") +
                    L.t("manteniendo presionado uno.")
            )
            return
        }
        picker = copy to chosen
        pickerPath = dest
        // El selector de siempre confirma destino y nunca
        // sobrescribe; aquí ya viene puesto el del panel.
        render()
    }

    internal fun bodyFor(screen: Screen): View {
        // Resultados en vivo bajo el recuadro (v0.3.26): la
        // misma pantalla, sin empujar otra a la pila.
        if (inlineSearchScreen == screen && inlineQuery.isNotEmpty()) {
            inlineShowingResults = true
            return inlineResultsBody(screen)
        }
        inlineShowingResults = false
        return when (screen.kind) {
        Kind.HOME -> homeBody()
        Kind.DUPLICATES -> duplicatesBody(screen)
        Kind.SPACE_MAP -> spaceMapBody(screen)
        Kind.ARCHIVE -> archiveBody(screen)
        else -> if (isAlbumsGrid(screen)) {
            try {
                albumsBody(screen)
            } catch (e: Throwable) {
                // La vista nueva nunca cierra Pluma: aviso y de
                // vuelta a la lista de siempre (v0.3.1).
                toast(L.t("No se pudo abrir Álbumes; se muestra la lista"))
                prefs.edit().putBoolean("albums_" + screen.title, false).apply()
                listBody(screen)
            }
        } else listBody(screen)
        }
    }


    // Comprimidos: zona extraída a ArchiveScreens.kt en
    // v0.3.25 (funciones de extensión).

    // ---------- Inicio ----------
    // El cuerpo de Inicio (búsqueda, almacenamiento,
    // favoritos, categorías, accesos, pie de versión) vive
    // en HomeScreens.kt desde v0.3.21.
    // Las listas (filas/cuadrícula, miniaturas, pestañas por
    // carpeta, álbumes, encabezado de lista, migas de pan,
    // carga y posición recordada) viven en ListScreens.kt
    // desde v0.3.22.


    internal fun openItem(item: Item, screen: Screen) {
        when {
            item.isDir -> openFolderGuarded(item)
            screen.kind == Kind.TRASH -> showTrashItemMenu(item)
            item.extension == "apk" -> installApk(item)
            item.extension in setOf("zip", "rar", "7z") -> openArchive(item)
            item.extension in VIDEO_EXTS -> playVideo(item)
            item.extension in AUDIO_EXTS -> playMusic(item)
            item.extension in IMAGE_EXTS -> openImageViewer(item)
            item.extension == "pdf" -> openReader(item, pdf = true)
            isEpubFile(item) -> openEpubReader(item)
            isOfficeFile(item) -> openOfficeReader(item)
            item.extension in OLD_OFFICE_EXTS -> showOldOfficeDialog(item)
            isTextFile(item) -> openReader(item, pdf = false)
            else -> openFile(this, item)
        }
    }

    /** Reproductor interno (v0.2.0): la lista actual de videos
     *  (carpeta o categoría) viaja como cola para siguiente/anterior. */
    private fun playVideo(item: Item) {
        val videos = items.filter { !it.isDir && it.extension in VIDEO_EXTS }
            .ifEmpty { listOf(item) }
        val index = videos.indexOfFirst { it.path == item.path }.coerceAtLeast(0)
        // En memoria, no por Intent (límite Binder ~1 MiB),
        // por la pieza «pantalla segura» (v0.3.20).
        openScreenSafely(
            zone = L.t("Video"),
            failureMessage = L.t("No se pudo abrir el reproductor de video"),
            handoffKey = "videos",
            handoffPaths = videos.map { it.path },
            handoffNames = videos.map { it.name }
        ) {
            Intent(this, PlayerActivity::class.java).apply {
                putExtra("index", index)
            }
        }
    }

    /** Reproductor de música interno (v0.2.3): la lista actual de
     *  audios (categoría Audio o carpeta) viaja como cola, en el
     *  orden visible, y sigue sonando en segundo plano. */
    private fun playMusic(item: Item) {
        val audios = items.filter { !it.isDir && it.extension in AUDIO_EXTS }
            .ifEmpty { listOf(item) }
        val index = audios.indexOfFirst { it.path == item.path }.coerceAtLeast(0)
        // Android 13+: permiso para la notificación con controles.
        // Sin él la música suena igual, solo no se ve el aviso.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        // v0.3.9: abrir una canción nunca cierra Pluma. Si el
        // motor o la pantalla fallan, aviso en español y la
        // música que sí arrancó sigue sonando (mini-reproductor).
        try {
            MusicEngine.playQueue(
                this, audios.map { it.path }, audios.map { it.name }, index
            )
        } catch (e: Throwable) {
            // v0.3.29: causa en español y diagnóstico
            // compartible, sin rutas personales.
            recordPlumaDiagnostic(this, L.t("abrir música"), e)
            toast(
                L.t("No se pudo reproducir «{0}»: ", item.name) +
                    (e.javaClass.simpleName) +
                    L.t(". Quedó en el diagnóstico.")
            )
            return
        }
        val opened = openScreenSafely(
            zone = L.t("Música"),
            failureMessage =
                L.t("La canción suena, pero no se pudo abrir el reproductor")
        ) { Intent(this, MusicActivity::class.java) }
        if (!opened) render()
    }

    /** Visor de imágenes completo (v0.2.8): la lista actual de
     *  imágenes (categoría, pestaña de carpeta, carpeta o
     *  búsqueda) viaja como galería para deslizar entre fotos.
     *  El SVG no lo decodifica Android: se abre con otra app. */
    private fun openImageViewer(item: Item) {
        if (item.extension == "svg") {
            openFile(this, item)
            return
        }
        val images = items.filter {
            !it.isDir && it.extension in IMAGE_EXTS && it.extension != "svg"
        }.ifEmpty { listOf(item) }
        val index = images.indexOfFirst { it.path == item.path }.coerceAtLeast(0)
        // En memoria, no por Intent: con 30,457 imágenes las
        // rutas+nombres pesan ~4.5-5.7 MiB en parcel y el
        // límite Binder (~1 MiB) cerraba Pluma al abrir el
        // visor (v0.2.8, TransactionTooLargeException).
        openScreenSafely(
            zone = L.t("Visor de imágenes"),
            failureMessage = L.t("No se pudo abrir el visor de imágenes"),
            handoffKey = "images",
            handoffPaths = images.map { it.path },
            handoffNames = images.map { it.name }
        ) {
            Intent(this, ImageViewerActivity::class.java).apply {
                putExtra("index", index)
            }
        }
    }

    /** Lector interno (v0.2.4): texto/código con motor Rust y
     *  PDF con el motor de Android, sin salir de Pluma. */
    private fun openReader(item: Item, pdf: Boolean) {
        // Antes sin captura de fallos; ahora por la pieza
        // «pantalla segura» como el resto (v0.3.20).
        openScreenSafely(
            zone = L.t("Lector"),
            failureMessage = L.t("No se pudo abrir el lector")
        ) {
            Intent(
                this,
                if (pdf) PdfReaderActivity::class.java
                else TextReaderActivity::class.java
            ).apply {
                putExtra("path", item.path)
                putExtra("name", item.name)
            }
        }
    }

    /** Lector EPUB interno (v1.0.6): capítulos en texto
     *  limpio con el motor Rust, sin salir de Pluma. */
    private fun openEpubReader(item: Item) {
        openScreenSafely(
            zone = L.t("Lector EPUB"),
            failureMessage = L.t("No se pudo abrir el lector de libros")
        ) {
            Intent(this, EpubReaderActivity::class.java).apply {
                putExtra("path", item.path)
                putExtra("name", item.name)
            }
        }
    }

    /** Lector Office interno (v0.3.15): Word, Excel y
     *  PowerPoint modernos con parser propio en Rust. */
    private fun openOfficeReader(item: Item) {
        openScreenSafely(
            zone = L.t("Lector Office"),
            failureMessage = L.t("No se pudo abrir el lector Office")
        ) {
            Intent(this, OfficeReaderActivity::class.java).apply {
                putExtra("path", item.path)
                putExtra("name", item.name)
            }
        }
    }

    /** Formatos Office viejos binarios (.doc/.xls/.ppt):
     *  todavía no se leen aquí; aviso claro con salida. */
    private fun showOldOfficeDialog(item: Item) {
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setMessage(
                L.t("Este archivo es de formato antiguo (.doc/.xls/.ppt) ") +
                    L.t("y todavía no se lee dentro de Pluma. ") +
                    L.t("Puedes abrirlo con otra app.")
            )
            .setPositiveButton(L.t("Abrir con otra app")) { _, _ -> openFile(this, item) }
            .setNegativeButton(L.t("Cerrar"), null)
            .show()
    }

    private fun miniSig(): String =
        if (!MusicSession.started || !MusicEngine.active) "off"
        else "${MusicEngine.currentPath()}|${MusicEngine.playIntent}|" +
            MusicEngine.currentTitle()

    /** Mini-reproductor a juego con la piel promo (v0.3.6):
     *  degradado azul marino, portada redondeada y play circular
     *  turquesa. Va oscuro en ambos temas, como el encabezado. */
    private fun miniPlayerBar(): View {
        val promo = promoDarkPalette()
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(promo.bgTop, promo.bgBottom)
            )
            setPadding(dp(12), dp(8), dp(6), dp(8))
            setOnClickListener {
                openScreenSafely(
                    zone = L.t("Música"),
                    failureMessage = L.t("No se pudo abrir el reproductor")
                ) { Intent(this@MainActivity, MusicActivity::class.java) }
            }
        }
        val art = MusicEngine.currentArtwork()
        if (art != null) {
            bar.addView(ImageView(this).apply {
                setImageBitmap(art)
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = null
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                promoRoundedClip(10)
            })
        } else {
            // Sin portada: nota dibujada sobre el círculo promo,
            // no emoji (v0.3.7, consistente con el reproductor).
            bar.addView(FrameLayout(this).apply {
                background = promoPlayCircle(promo)
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                addView(PromoIconView(
                    this@MainActivity, PromoIcon.MUSIC, promo.onAccent
                ).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(26), dp(26)).apply {
                        gravity = Gravity.CENTER
                    }
                })
            })
        }
        bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
            addView(TextView(this@MainActivity).apply {
                text = MusicEngine.currentTitle()
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val artist = MusicEngine.currentArtist()
            if (artist.isNotEmpty()) addView(TextView(this@MainActivity).apply {
                text = artist
                textSize = 12f
                setTextColor(promo.muted)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            miniTimeView = TextView(this@MainActivity).apply {
                textSize = 11f
                setTextColor(promo.accent)
                maxLines = 1
            }
            addView(miniTimeView)
        })
        fun miniButton(
            icon: PromoIcon, description: String, action: () -> Unit
        ) = FrameLayout(this).apply {
            contentDescription = description
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            addView(PromoIconView(
                this@MainActivity, icon, Color.WHITE
            ).apply {
                layoutParams = FrameLayout.LayoutParams(dp(24), dp(24)).apply {
                    gravity = Gravity.CENTER
                }
            })
            setOnClickListener { action() }
        }
        bar.addView(FrameLayout(this).apply {
            contentDescription =
                if (MusicEngine.playIntent) L.t("Pausar") else L.t("Reproducir")
            isClickable = true
            background = promoPlayCircle(promo)
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply {
                marginStart = dp(4); marginEnd = dp(4)
            }
            addView(PromoIconView(
                this@MainActivity,
                if (MusicEngine.playIntent) PromoIcon.PAUSE else PromoIcon.PLAY,
                promo.onAccent
            ).apply {
                layoutParams = FrameLayout.LayoutParams(dp(26), dp(26)).apply {
                    gravity = Gravity.CENTER
                }
            })
            setOnClickListener { MusicEngine.toggle() }
        })
        bar.addView(miniButton(PromoIcon.NEXT, L.t("Canción siguiente")) {
            MusicEngine.next()
        })
        bar.addView(miniButton(PromoIcon.CLOSE, L.t("Cerrar reproductor")) {
            MusicEngine.stop(this)
        })
        // Beta 90: barra de progreso fina bajo el mini,
        // actualizada en vivo por miniTick.
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.argb(70, 255, 255, 255))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)
            )
        }
        miniProgressFill = View(this).apply {
            setBackgroundColor(promo.accent)
        }
        miniProgressRest = View(this)
        track.addView(miniProgressFill)
        track.addView(miniProgressRest)
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        wrapper.addView(bar)
        wrapper.addView(track)
        updateMiniProgress()
        return wrapper
    }







    // Duplicados y mapa de espacio: zona extraída a
    // AnalysisScreens.kt en v0.3.20 (funciones de extensión).
    // Acciones de archivo: zona extraída a FileActions.kt
    // en v0.3.23 (funciones de extensión).
    // Comprimidos: zona extraída a ArchiveScreens.kt en
    // v0.3.25 (funciones de extensión).


    // ---------- Operaciones ----------

    internal var progressText: TextView? = null

    internal fun progressDialog(text: String): AlertDialog {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        layout.addView(ProgressBar(this))
        progressText = TextView(this).apply {
            this.text = text
            textSize = 15f
            setPadding(dp(16), 0, 0, 0)
        }
        layout.addView(progressText)
        return AlertDialog.Builder(this).setView(layout).setCancelable(false).show()
    }



    /** Lista sobre la que busca la búsqueda local de cada ventana:
     *  la misma que la ventana muestra (misma fuente que loadItems),
     *  para que lo visible sea encontrable. Corre en segundo plano. */
    internal fun localSearchSource(
        screen: Screen, snapshot: List<Item>, cache: List<Item>?
    ): List<Item> = when (screen.kind) {
        Kind.FOLDER -> {
            val path = screen.path ?: rootPath
            listDir(path).entries
                .filter { it.name != ".PlumaTrash" }
                .filter { showHidden || !Catalog.isHiddenName(it.name) }
                .map {
                    Item(File(path, it.name).path, it.name, it.isDir,
                        it.sizeBytes.let { RustSafe.count(it) }, it.modifiedMs)
                }
        }
        Kind.TRASH -> {
            val dir = File(trashPath)
            if (!dir.exists()) emptyList()
            else listDir(trashPath).entries.map {
                Item(File(trashPath, it.name).path, it.name, it.isDir,
                    it.sizeBytes.let { RustSafe.count(it) }, File(trashPath, it.name).lastModified())
            }
        }
        Kind.CATEGORY -> {
            val cat = categories.firstOrNull { it.title == screen.title }
            val source = when {
                cat == null -> snapshot
                // Lo visible ya es la pestaña activa filtrada
                // (v0.2.7): buscar ahí mismo, sin recargar.
                itemsScreen == screen && snapshot.isNotEmpty() -> snapshot
                !cache.isNullOrEmpty() -> scanCategoryList(cat, cache)
                else -> queryMediaCategory(cat) ?: snapshot
            }
            when {
                // Álbum Favoritos: buscar solo entre favoritos.
                albumOpen == albumFavKey &&
                    albumOpenCategory == screen.title ->
                    synchronized(favoritesLock) {
                        source.filter { it.path in favorites }
                    }
                isTabbedCategory(screen) &&
                    activeFolderTabCategory == screen.title &&
                    activeFolderTab != null ->
                    source.filter { it.parentPath == activeFolderTab }
                else -> source
            }
        }
        Kind.FAVORITES -> {
            if (itemsScreen == screen && snapshot.isNotEmpty()) snapshot
            else synchronized(favoritesLock) { favorites.toList() }
                .filter { File(it).isFile }
                .map {
                    val f = File(it)
                    Item(it, f.name, false, f.length(), f.lastModified())
                }
        }
        Kind.TAGS -> {
            if (itemsScreen == screen && snapshot.isNotEmpty()) snapshot
            else synchronized(tagsLock) {
                TagRules.pathsFor(tags, screen.path ?: "")
            }.filter { File(it).exists() }
                .map {
                    val f = File(it)
                    Item(it, f.name, f.isDirectory, f.length(),
                        f.lastModified())
                }
        }
        Kind.RECENT -> {
            val fromCache = visibleItems(cache ?: emptyList())
                .filterNot { it.isThumbnail() }
                .sortedByDescending { it.modifiedMs }.take(100)
            if (cache != null) fromCache else snapshot
        }
        Kind.LARGE -> {
            val fromCache = visibleItems(cache ?: emptyList())
                .filterNot { it.isThumbnail() }
                .sortedByDescending { it.sizeBytes }.take(100)
            if (cache != null) fromCache else snapshot
        }
        // Resultados: buscar dentro de los resultados visibles.
        // Inicio no tiene lista: su búsqueda local es la global.
        Kind.SEARCH -> snapshot
        else -> cache ?: snapshot
    }

    // La búsqueda ya no abre diálogo (v0.3.26): vive en el
    // recuadro de la pantalla, ver searchBox.

    // ---------- Ajustes, respaldo y diagnóstico (v0.3.18) ----------
    // La zona vive en HomeScreens.kt desde v0.3.21; aquí solo
    // queda el estado del aviso y el puente con Android.

    internal var diagnosticNoticeOpen = false

    @Deprecated("Selector de documentos del sistema")
    override fun onActivityResult(
        requestCode: Int, resultCode: Int, data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        handleBackupActivityResult(requestCode, resultCode, data)
    }


    // ---------- Utilidades ----------

    internal fun logoView(size: Int): ImageView {
        val id = resources.getIdentifier("pluma_logo", "drawable", packageName)
        return ImageView(this).apply {
            if (id != 0) setImageResource(id)
            // Decorativo: el nombre «Pluma Files» va al lado.
            contentDescription = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(size, size)
        }
    }

    internal fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius.toFloat()
        setColor(color)
    }

    /** Android 15 dibuja la app bajo la barra de estado; sin esto el
     *  encabezado se encima con la hora (v0.0.1 y otra vez en v0.1.0,
     *  donde las pantallas se intercambian dentro de un contenedor y
     *  los insets no se reparten solos: ver requestApplyInsets en
     *  render/showPermission). El padding inicial estimado evita que
     *  se vea encimado ni un instante antes de que llegue el inset. */
    internal fun applyStatusBarPadding(view: View, baseTopDp: Int) {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val estimated = if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
        view.setPadding(view.paddingLeft, dp(baseTopDp) + estimated,
            view.paddingRight, view.paddingBottom)
        view.setOnApplyWindowInsetsListener { v, insets ->
            val top = insets.getInsets(WindowInsets.Type.statusBars()).top
            v.setPadding(v.paddingLeft, dp(baseTopDp) + top, v.paddingRight, v.paddingBottom)
            insets
        }
    }

    internal fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    internal fun toast(text: String) =
        Toast.makeText(this, L.t(text), Toast.LENGTH_LONG).show()
}
