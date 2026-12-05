package com.pcpower.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.pcpower.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Progreso de la actualización dentro de la app. */
sealed interface UpdateProgress {
    data object Idle : UpdateProgress
    /** [fraction] null = tamaño desconocido (barra indeterminada). */
    data class Downloading(val fraction: Float?, val downloaded: Long, val total: Long) : UpdateProgress
    /** Falta que el usuario permita a PC Power instalar apps. */
    data object NeedsPermission : UpdateProgress
    /** Descargada y verificada: se ha abierto el instalador de Android. */
    data object Installing : UpdateProgress
    data class Failed(val message: String) : UpdateProgress
}

/**
 * Descarga la APK de la release y la abre con el instalador de Android.
 * Android siempre pide confirmar la instalación (y, la primera vez, permitir
 * "instalar apps desconocidas" a PC Power).
 */
object ApkInstaller {

    private fun apkFile(context: Context) = File(context.cacheDir, "updates/pc-power-update.apk")

    /** Descarga [url] llamando a [onProgress] con lo descargado. Devuelve el fichero. */
    suspend fun download(
        context: Context,
        url: String,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        require(url.startsWith("https://")) { "Enlace de descarga no válido" }
        val file = apkFile(context)
        file.parentFile?.mkdirs()
        file.delete()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 20_000
        conn.instanceFollowRedirects = true // GitHub redirige a su CDN (https → https)
        conn.setRequestProperty("User-Agent", "PCPower-Android")
        try {
            if (conn.responseCode !in 200..299) error("El servidor respondió ${conn.responseCode}")
            val total = conn.contentLengthLong
            var done = 0L
            var lastReport = 0L
            conn.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive() // permite cancelar
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 100) { lastReport = now; onProgress(done, total) }
                    }
                }
            }
            onProgress(done, total)
            file
        } catch (e: Throwable) {
            file.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Comprueba que la APK es de PC Power y más nueva que la instalada.
     * (Android comprueba además que está firmada con la misma clave.)
     */
    fun verify(context: Context, file: File): String? {
        val info = context.packageManager.getPackageArchiveInfo(file.path, 0)
            ?: return "El archivo descargado no es una APK válida"
        if (info.packageName != context.packageName) return "La APK no es de PC Power"
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        if (code <= BuildConfig.VERSION_CODE) return "La APK descargada no es más nueva que la instalada"
        return null
    }

    /** ¿Puede PC Power pedir instalar APKs? (permiso "instalar apps desconocidas"). */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Abre los ajustes de Android para permitir a PC Power instalar apps. */
    fun openInstallPermissionSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** ¿Hay una APK ya descargada lista para instalar? */
    fun downloaded(context: Context): File? = apkFile(context).takeIf { it.exists() && it.length() > 0 }

    /** Abre el instalador de Android con la APK descargada. */
    fun install(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Borra APKs viejas (al arrancar ya actualizada). */
    fun cleanup(context: Context) {
        runCatching { apkFile(context).delete() }
    }
}
