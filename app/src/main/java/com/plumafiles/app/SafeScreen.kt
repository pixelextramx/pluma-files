package com.plumafiles.app

import android.app.Activity
import android.content.Intent
import android.widget.Toast

/**
 * Pieza «pantalla segura» (v0.3.20, arquitectura por zonas):
 * la forma común de abrir otra pantalla de Pluma sin que un
 * fallo cierre la app.
 *
 * Antes cada abridor repetía sus defensas a mano (try/catch,
 * aviso en español, lista entregada en memoria) y los fallos
 * reales nacieron justo en esas repeticiones: listas enormes
 * por Intent (v0.2.8, límite Binder), insets pedidos antes
 * de tiempo (v0.3.10) y pantallas sin captura de fallos
 * (lector de texto/PDF). Ahora abrir una pantalla pasa por
 * aquí:
 *
 * - La lista que viaja (galería, cola de video) se entrega
 *   en memoria con [ListHandoff], nunca por Intent.
 * - Cualquier [Throwable] al preparar o arrancar se anota
 *   en el diagnóstico compartible (zona + error, sin rutas)
 *   y se avisa en español; la app sigue donde estaba.
 * - Las barras del sistema se piden con
 *   [applySafeSystemBars], que delega en la ayuda protegida
 *   de PromoStyle (nunca `window.insetsController` antes de
 *   que exista la decoración).
 *
 * Devuelve true si la pantalla arrancó, para que quien llama
 * pueda reaccionar (p. ej. música: si la pantalla falla, la
 * canción sigue sonando y se repinta el mini-reproductor).
 */
internal fun Activity.openScreenSafely(
    zone: String,
    failureMessage: String,
    handoffKey: String? = null,
    handoffPaths: List<String> = emptyList(),
    handoffNames: List<String> = emptyList(),
    intent: () -> Intent
): Boolean = try {
    if (handoffKey != null) {
        ListHandoff.put(handoffKey, handoffPaths, handoffNames)
    }
    startActivity(intent())
    true
} catch (e: Throwable) {
    recordPlumaDiagnostic(this, zone, e)
    Toast.makeText(this, L.t(failureMessage), Toast.LENGTH_LONG).show()
    false
}

/**
 * Barras del sistema seguras para la pantalla que se abre:
 * iconos claros u oscuros sin tocar `insetsController` antes
 * de que exista la decoración (causa raíz v0.3.10). Debe
 * llamarse tras `setContentView`.
 */
internal fun Activity.applySafeSystemBars(lightBars: Boolean) =
    applySystemBarsAppearanceSafely(lightBars)
