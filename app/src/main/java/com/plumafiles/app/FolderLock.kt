package com.plumafiles.app

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bloqueo de carpetas (v1.1.0): las rutas bloqueadas se guardan
 * en las preferencias «pluma» (clave «folder_locks») y se abren
 * con huella, cara o el PIN/patrón del teléfono, usando el
 * BiometricPrompt del framework, sin librerías.
 *
 * La comparación de rutas es exacta (sin la barra final): una
 * subcarpeta de una carpeta bloqueada no cuenta como bloqueada
 * por sí sola; la pantalla decide si revisa también los padres.
 *
 * Flujo típico al tocar una carpeta bloqueada:
 * si [isUnlockedInSession], abrir directo; si no, [authenticate]
 * y, si responde true, [markUnlocked] y abrir. El desbloqueo
 * vive solo en memoria: al morir el proceso se olvida y la
 * carpeta vuelve a pedir identidad.
 */
object FolderLock {

    private const val PREFS = "pluma"
    private const val KEY = "folder_locks"

    /** Rutas desbloqueadas en esta sesión (solo memoria). */
    private val sessionUnlocked: MutableSet<String> =
        ConcurrentHashMap.newKeySet()

    /** Ruta comparable: sin espacios ni barra final (salvo «/»). */
    private fun normalize(path: String): String {
        var p = path.trim()
        while (p.length > 1 && p.endsWith("/")) p = p.dropLast(1)
        return p
    }

    private fun lockedSet(context: Context): MutableSet<String> =
        try {
            val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getStringSet(KEY, emptySet()) ?: emptySet()
            stored.mapTo(HashSet()) { normalize(it) }
        } catch (e: Throwable) {
            HashSet()
        }

    /** ¿Esta ruta exacta está bloqueada? */
    fun isLocked(context: Context, path: String): Boolean =
        normalize(path) in lockedSet(context)

    /** Todas las rutas bloqueadas (para listarlas en Ajustes). */
    fun lockedPaths(context: Context): Set<String> = lockedSet(context)

    /**
     * Bloquea o desbloquea una carpeta de forma permanente.
     * En ambos casos se olvida el desbloqueo de sesión de esa
     * ruta: al volver a bloquearla pedirá identidad otra vez.
     */
    fun setLocked(context: Context, path: String, locked: Boolean) {
        val normalized = normalize(path)
        sessionUnlocked.remove(normalized)
        try {
            val set = lockedSet(context)
            if (locked) set.add(normalized) else set.remove(normalized)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putStringSet(KEY, set).apply()
        } catch (e: Throwable) {
            // Si guardar falla, el bloqueo no persiste; la
            // pantalla puede comprobarlo con isLocked.
        }
    }

    /** ¿Ya se desbloqueó en esta sesión del proceso? */
    fun isUnlockedInSession(path: String): Boolean =
        normalize(path) in sessionUnlocked

    /** Marca la ruta como desbloqueada hasta que muera el proceso. */
    fun markUnlocked(path: String) {
        sessionUnlocked.add(normalize(path))
    }

    /** Olvida todos los desbloqueos de sesión (p. ej. al salir). */
    fun clearSessionUnlocks() {
        sessionUnlocked.clear()
    }

    private fun authenticators(): Int =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    /**
     * ¿El teléfono puede confirmar identidad (huella/cara fuerte
     * o PIN/patrón/contraseña de bloqueo)? Si es false, la
     * pantalla debe avisar que primero ponga un bloqueo en los
     * ajustes del teléfono; [authenticate] respondería false.
     */
    fun canAuthenticate(context: Context): Boolean =
        try {
            val manager = context.getSystemService(BiometricManager::class.java)
            manager != null &&
                manager.canAuthenticate(authenticators()) ==
                BiometricManager.BIOMETRIC_SUCCESS
        } catch (e: Throwable) {
            false
        }

    /**
     * Pide huella/cara o PIN del teléfono. [onResult] se llama
     * una sola vez, en el hilo principal: true solo si la
     * identidad se confirmó; false si canceló, falló el sistema
     * o no hay biometría ni PIN (ver [canAuthenticate] para
     * avisar antes). Un intento fallido de huella no cierra el
     * diálogo: el sistema deja reintentar o usar el PIN.
     *
     * No marca nada como desbloqueado: quien llama conoce la
     * ruta y hace [markUnlocked] si el resultado es true.
     */
    fun authenticate(
        activity: Activity,
        title: String,
        subtitle: String,
        onResult: (Boolean) -> Unit
    ) {
        if (!canAuthenticate(activity)) {
            onResult(false)
            return
        }
        val delivered = AtomicBoolean(false)
        fun deliver(ok: Boolean) {
            if (delivered.compareAndSet(false, true)) onResult(ok)
        }
        try {
            val builder = BiometricPrompt.Builder(activity)
                .setTitle(title.ifBlank { L.t("Carpeta bloqueada") })
                .setSubtitle(
                    subtitle.ifBlank { L.t("Confirma tu identidad para abrirla") }
                )
            // Con DEVICE_CREDENTIAL no se pone botón negativo:
            // el sistema ya ofrece el PIN y ponerlo lanzaría error.
            if (Build.VERSION.SDK_INT >= 30) {
                builder.setAllowedAuthenticators(authenticators())
            }
            val prompt = builder.build()
            prompt.authenticate(
                CancellationSignal(),
                activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult?
                    ) {
                        deliver(true)
                    }

                    override fun onAuthenticationError(
                        errorCode: Int,
                        errString: CharSequence?
                    ) {
                        deliver(false)
                    }

                    override fun onAuthenticationFailed() {
                        // Huella no reconocida: el diálogo sigue
                        // abierto para reintentar o meter el PIN.
                    }
                }
            )
        } catch (e: Throwable) {
            deliver(false)
        }
    }
}
