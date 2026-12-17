package com.plumafiles.app

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

/**
 * Zona Búsqueda en sitio, extraída de MainActivity en
 * v0.3.32 (paquete seguro de la auditoría, punto 2):
 * recuadro en línea, casilla «Buscar en todo el teléfono»,
 * resultados en vivo intercambiando solo el cuerpo bajo el
 * recuadro (sin cerrar el teclado, v0.3.30) y cancelación
 * que vuelve a la lista en su posición. Funciones de
 * extensión sobre MainActivity: mismo estado, misma lógica
 * y mismo aspecto; solo cambia dónde vive el código, para
 * que MainActivity no vuelva a crecer con cada ajuste de
 * búsqueda. Las reglas puras viven en SearchModel.kt.
 */

/**
 * Recuadro de búsqueda en línea (v0.3.26): se escribe
 * directo aquí, sin diálogo aparte, y los resultados
 * salen debajo en la misma pantalla mientras el usuario
 * escribe. Debajo va la casilla «Buscar en todo el
 * teléfono» (visible al enfocar o con texto; marcada en
 * Inicio, desmarcada en el resto, como hoy) y la X
 * limpia, cierra el teclado y vuelve a la lista sin
 * perder su posición.
 */
internal fun MainActivity.searchBox(screen: Screen): View {
    if (inlineSearchScreen != screen) {
        // Pantalla nueva: búsqueda limpia y casilla según
        // la regla de siempre.
        inlineSearchScreen = screen
        inlineQuery = ""
        inlineResults = emptyList()
        inlineFocused = false
        inlineEverywhere =
            InlineSearchRules.defaultEverywhere(screen.kind == Kind.HOME)
        inlineSnapshot = if (itemsScreen == screen) items else emptyList()
    }
    val container = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(pal.card, dp(16))
        setPadding(dp(16), dp(4), dp(6), dp(4))
        minimumHeight = dp(52)
    }
    box.addView(PromoIconView(this, PromoIcon.SEARCH, pal.muted).apply {
        layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            .apply { marginEnd = dp(10) }
        contentDescription = null
        importantForAccessibility =
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
    })
    val input = EditText(this).apply {
        hint = "Buscar archivos…"
        setSingleLine(true)
        textSize = 15.5f
        setTextColor(pal.text)
        setHintTextColor(pal.muted)
        background = null
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        contentDescription = "Buscar archivos"
        layoutParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        setText(inlineQuery)
        setSelection(inlineQuery.length)
    }
    box.addView(input)
    val clearButton = FrameLayout(this).apply {
        contentDescription = "Limpiar búsqueda"
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        visibility = if (inlineQuery.isNotEmpty() || inlineFocused)
            View.VISIBLE else View.GONE
        addView(PromoIconView(
            this@searchBox, PromoIcon.CLOSE, pal.muted
        ).apply {
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20))
                .apply { gravity = Gravity.CENTER }
        })
        setOnClickListener { cancelInlineSearch(screen) }
    }
    box.addView(clearButton)
    container.addView(box)

    val everywhere = CheckBox(this).apply {
        text = "Buscar en todo el teléfono"
        textSize = 14f
        setTextColor(pal.text)
        buttonTintList = android.content.res.ColorStateList
            .valueOf(pal.accent)
        isChecked = inlineEverywhere
        visibility = if (InlineSearchRules.checkboxVisible(
                inlineFocused, inlineQuery
            )
        ) View.VISIBLE else View.GONE
        setPadding(dp(8), dp(2), dp(8), dp(2))
        setOnCheckedChangeListener { _, checked ->
            inlineEverywhere = checked
            if (inlineQuery.isNotEmpty()) scheduleInlineSearch()
        }
    }
    container.addView(everywhere)

    input.setOnFocusChangeListener { _, hasFocus ->
        inlineFocused = hasFocus
        if (hasFocus) {
            // Foto de la lista de origen al empezar, para
            // buscar local sobre lo visible.
            if (inlineQuery.isEmpty() && itemsScreen == screen) {
                inlineSnapshot = items
            }
            everywhere.visibility = View.VISIBLE
            clearButton.visibility = View.VISIBLE
        }
    }
    input.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(
            s: CharSequence?, start: Int, count: Int, after: Int
        ) {}
        override fun onTextChanged(
            s: CharSequence?, start: Int, before: Int, count: Int
        ) {}
        override fun afterTextChanged(editable: Editable?) {
            val text = editable?.toString() ?: ""
            if (text == inlineQuery) return
            val hadQuery = inlineQuery.isNotEmpty()
            inlineQuery = text
            clearButton.visibility = View.VISIBLE
            everywhere.visibility = View.VISIBLE
            if (text.isEmpty()) {
                // Borrado a mano: vuelve la lista de origen
                // conservando foco y casilla.
                inlineResults = emptyList()
                handler.removeCallbacks(inlineDebounce)
                if (hadQuery) {
                    items = inlineSnapshot
                    itemsScreen = screen
                    swapInlineBody(screen)
                }
            } else {
                scheduleInlineSearch()
            }
        }
    })
    input.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_SEARCH) {
            hideKeyboard(input)
            true
        } else false
    }
    if (inlineFocused) {
        // render() reconstruye la pantalla al salir los
        // resultados: el foco y el teclado se quedan donde
        // el usuario está escribiendo.
        input.post {
            input.requestFocus()
            input.setSelection(input.text.length)
            val imm = getSystemService(
                Context.INPUT_METHOD_SERVICE
            ) as? InputMethodManager
            imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }
    return container
}

internal fun MainActivity.hideKeyboard(view: View) {
    val imm = getSystemService(
        Context.INPUT_METHOD_SERVICE
    ) as? InputMethodManager
    imm?.hideSoftInputFromWindow(view.windowToken, 0)
}

/** X del recuadro: limpia, cierra teclado y vuelve a la
 *  lista en su posición guardada (v0.3.26). */
internal fun MainActivity.cancelInlineSearch(screen: Screen) {
    handler.removeCallbacks(inlineDebounce)
    inlineSeq++
    inlineQuery = ""
    inlineResults = emptyList()
    inlineFocused = false
    inlineEverywhere =
        InlineSearchRules.defaultEverywhere(screen.kind == Kind.HOME)
    // La lista de origen vuelve tal cual estaba; el ancla
    // de scroll guardada restaura el archivo visible.
    items = inlineSnapshot
    itemsScreen = screen
    itemsCount = inlineSnapshot.size
    currentFocus?.let { hideKeyboard(it) }
    render()
}

internal fun MainActivity.scheduleInlineSearch() {
    handler.removeCallbacks(inlineDebounce)
    handler.postDelayed(
        inlineDebounce, InlineSearchRules.DEBOUNCE_MS
    )
}

/** Busca en segundo plano y pinta en vivo (v0.3.26). */
internal fun MainActivity.runInlineSearch() {
    val screen = inlineSearchScreen ?: return
    val query = inlineQuery.trim()
    if (query.isEmpty() || stack.last() != screen) return
    val everywhere = inlineEverywhere
    // Buscar en todo el teléfono sí necesita el índice:
    // se pide aquí, no al abrir la app (v0.3.32). Al
    // terminar el escaneo, la búsqueda se relanza sola.
    if (everywhere) ensureScan()
    val snapshot = inlineSnapshot
    val cache = scanCache
    val seq = ++inlineSeq
    bg.execute {
        val found = try {
            if (everywhere) {
                sorted(visibleItems(cache ?: emptyList())
                    .filter {
                        InlineSearchRules.matches(it.name, query)
                    })
            } else {
                sorted(localSearchSource(screen, snapshot, cache)
                    .filter {
                        InlineSearchRules.matches(it.name, query)
                    })
            }
        } catch (e: Throwable) {
            emptyList()
        }
        runOnUiThread {
            if (seq != inlineSeq || inlineSearchScreen != screen ||
                inlineQuery.trim() != query || stack.last() != screen
            ) return@runOnUiThread
            inlineResults = found
            if (inlineShowingResults) {
                // v0.3.40: diff por zonas también en
                // resultados; sin cambios no se repinta y
                // el teclado/foco ni se enteran.
                val oldItems = items
                items = found
                itemsScreen = screen
                itemsCount = found.size
                val adapter = currentAdapter
                val list = currentListView
                if (adapter != null && list != null) {
                    applyListDiff(
                        adapter, list,
                        itemRows(oldItems), itemRows(found)
                    )
                } else adapter?.notifyDataSetChanged()
                currentStatusView?.let {
                    it.text = inlineEmptyText(query)
                    it.visibility =
                        if (found.isEmpty()) View.VISIBLE
                        else View.GONE
                }
                subtitleView?.text =
                    "${found.size} resultado(s)"
            } else {
                swapInlineBody(screen)
            }
        }
    }
}

/** Pinta el cuerpo (resultados o lista de origen)
 *  intercambiando solo el hueco bajo el recuadro
 *  (v0.3.30): el campo de búsqueda no se reconstruye,
 *  así foco, cursor y teclado se quedan abiertos
 *  mientras el usuario escribe. Sin hueco o en otra
 *  pantalla, render() completo como siempre. */
internal fun MainActivity.swapInlineBody(screen: Screen) {
    val slot = inlineBodySlot
    if (!InlineSearchRules.swapBodyInPlace(
            slot != null, inlineBodyScreen == screen
        ) || slot == null
    ) {
        render()
        return
    }
    inlineChromeViews.forEach {
        it.visibility =
            if (inlineQuery.isEmpty()) View.VISIBLE
            else View.GONE
    }
    slot.removeAllViews()
    slot.addView(
        bodyFor(screen),
        FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    )
}

internal fun MainActivity.inlineEmptyText(query: String): String =
    if (inlineEverywhere && scanCache == null && scanning) {
        "Escaneando tu almacenamiento por primera vez…"
    } else {
        "Sin resultados para «$query»"
    }

/** Resultados en vivo bajo el recuadro (v0.3.26): misma
 *  lista de siempre, tocar abre y toque largo selecciona. */
internal fun MainActivity.inlineResultsBody(screen: Screen): View {
    items = inlineResults
    itemsScreen = screen
    itemsCount = inlineResults.size
    val frame = FrameLayout(this)
    val adapter = ItemAdapter(this)
    val list: AbsListView =
        if (gridMode && screen.kind != Kind.TRASH) {
            GridView(this).apply {
                numColumns = 3
                setPadding(dp(10), dp(10), dp(10), dp(10))
                verticalSpacing = dp(10)
                horizontalSpacing = dp(10)
            }
        } else {
            ListView(this).apply {
                divider = android.graphics.drawable.ColorDrawable(
                    pal.divider
                )
                dividerHeight = 1
            }
        }
    list.adapter = adapter
    list.onItemClickListener =
        AdapterView.OnItemClickListener { _, _, position, _ ->
            val item = items.getOrNull(position)
                ?: return@OnItemClickListener
            if (selection.isNotEmpty()) toggleSelection(item)
            else openItem(item, screen)
        }
    list.onItemLongClickListener =
        AdapterView.OnItemLongClickListener { _, _, position, _ ->
            val item = items.getOrNull(position)
                ?: return@OnItemLongClickListener true
            toggleSelection(item)
            true
        }
    frame.addView(list, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    ))
    val status = TextView(this).apply {
        text = inlineEmptyText(inlineQuery.trim())
        textSize = 15f
        setTextColor(pal.muted)
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(24), dp(24), dp(24))
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        )
        visibility = if (inlineResults.isEmpty())
            View.VISIBLE else View.GONE
    }
    frame.addView(status)
    currentListView = list
    currentAdapter = adapter
    currentStatusView = status
    currentListKey = screenListKey(screen) + "|inline-search"
    currentListIsAlbums = false
    subtitleView?.text = "${inlineResults.size} resultado(s)"
    return frame
}


