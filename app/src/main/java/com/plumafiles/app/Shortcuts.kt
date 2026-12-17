package com.plumafiles.app

import android.app.Activity
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon

/**
 * Accesos directos a carpetas (v1.1.0): fijar una carpeta en
 * la pantalla de inicio y accesos dinámicos al mantener
 * pulsado el icono de Pluma. Sin librerías: ShortcutManager
 * del framework (API 26+; la app pide mínimo 30).
 *
 * El acceso abre [MainActivity] con el extra «open_path» con la
 * ruta de la carpeta; MainActivity lo lee y navega ahí.
 */
object PlumaShortcuts {

    /** Extra del intent con la ruta a abrir. */
    const val EXTRA_OPEN_PATH = "open_path"

    private fun shortcutId(path: String): String =
        "folder_" + Integer.toHexString(path.hashCode()) + "_" + path.length

    private fun folderLabel(path: String, label: String): String {
        val clean = label.trim()
        if (clean.isNotEmpty()) return clean
        val name = path.trim().trimEnd('/').substringAfterLast('/')
        return name.ifEmpty { L.t("Carpeta") }
    }

    private fun buildShortcut(
        activity: Activity,
        path: String,
        label: String
    ): ShortcutInfo {
        val shown = folderLabel(path, label)
        val intent = Intent(activity, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(EXTRA_OPEN_PATH, path)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val builder = ShortcutInfo.Builder(activity, shortcutId(path))
            .setShortLabel(shown)
            .setLongLabel(shown)
            .setIntent(intent)
        try {
            builder.setIcon(Icon.createWithResource(activity, R.mipmap.ic_launcher))
        } catch (e: Throwable) {
            // Sin icono el launcher pone uno genérico; el acceso
            // sigue sirviendo.
        }
        return builder.build()
    }

    /**
     * Pide al launcher fijar un acceso a [path] en la pantalla
     * de inicio, con nombre [label] (si va vacío, el nombre de
     * la carpeta). Devuelve true si la petición se envió (el
     * launcher puede pedir confirmación al usuario); false si
     * el launcher no soporta accesos fijados o algo falló, para
     * que la pantalla avise.
     */
    fun pinFolderShortcut(activity: Activity, path: String, label: String): Boolean {
        if (path.isBlank()) return false
        return try {
            val manager = activity.getSystemService(ShortcutManager::class.java)
                ?: return false
            if (!manager.isRequestPinShortcutSupported) return false
            manager.requestPinShortcut(buildShortcut(activity, path, label), null)
        } catch (e: Throwable) {
            false
        }
    }

    /**
     * Accesos dinámicos (mantener pulsado el icono de Pluma):
     * reemplaza la lista por [folders] (ruta a nombre visible),
     * recortada al máximo que acepta el launcher. Lista vacía
     * los quita todos. Devuelve false si algo falló.
     */
    fun setDynamicShortcuts(
        activity: Activity,
        folders: List<Pair<String, String>>
    ): Boolean {
        return try {
            val manager = activity.getSystemService(ShortcutManager::class.java)
                ?: return false
            if (folders.isEmpty()) {
                manager.removeAllDynamicShortcuts()
                return true
            }
            val max = manager.maxShortcutCountPerActivity.coerceAtLeast(1)
            val shortcuts = folders
                .filter { it.first.isNotBlank() }
                .distinctBy { it.first }
                .take(max)
                .map { buildShortcut(activity, it.first, it.second) }
            manager.dynamicShortcuts = shortcuts
            true
        } catch (e: Throwable) {
            false
        }
    }
}
