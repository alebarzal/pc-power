package com.pcpower.app.update

import android.content.Context
import com.pcpower.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL

private val json = Json { ignoreUnknownKeys = true }

// ---------------------------------------------------------------------------
// Changelog incluido en la app (assets/changelog.json)
// ---------------------------------------------------------------------------

@Serializable
data class ChangelogEntry(
    val version: String,
    val code: Int,
    val date: String = "",
    val items: List<String> = emptyList(),
)

object Changelog {
    fun load(context: Context): List<ChangelogEntry> = runCatching {
        val text = context.assets.open("changelog.json").bufferedReader().use { it.readText() }
        json.decodeFromString<List<ChangelogEntry>>(text).sortedByDescending { it.code }
    }.getOrDefault(emptyList())
}

// ---------------------------------------------------------------------------
// Aviso de actualización (última release de GitHub)
// ---------------------------------------------------------------------------

data class UpdateInfo(
    val version: String,
    val notes: String,
    /** APK de la release, o la página de la release si no hay APK adjunto. */
    val downloadUrl: String,
    val isFake: Boolean = false,
    /** APK adjunta a la release (para actualizar desde la app); null si no hay. */
    val apkUrl: String? = null,
)

@Serializable
private data class GhAsset(val name: String, @SerialName("browser_download_url") val url: String)

@Serializable
private data class GhRelease(
    @SerialName("tag_name") val tag: String,
    val body: String? = null,
    @SerialName("html_url") val htmlUrl: String,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GhAsset> = emptyList(),
)

object UpdateChecker {

    /** Devuelve la versión nueva si la hay; null si no hay o si falla (sin internet, etc.). */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "PCPower-Android")
            try {
                if (conn.responseCode != 200) return@runCatching null
                val rel = json.decodeFromString<GhRelease>(conn.inputStream.bufferedReader().use { it.readText() })
                val version = rel.tag.removePrefix("v").removePrefix("V")
                if (rel.draft || compareVersions(version, BuildConfig.VERSION_NAME) <= 0) return@runCatching null
                val apk = rel.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
                UpdateInfo(version, rel.body.orEmpty().trim(), apk?.url ?: rel.htmlUrl, apkUrl = apk?.url)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    /** Actualización simulada para ver el aviso sin publicar nada. */
    fun fake() = UpdateInfo(
        version = "9.9.9",
        notes = "- Esto es una actualización de prueba.\n" +
            "- Nuevo modo turbo para encender el PC antes de pulsar.\n" +
            "- El botón ahora brilla un 12 % más.\n\n" +
            "Desactívala tocando 7 veces el número de versión en Ajustes.",
        downloadUrl = "https://github.com/${BuildConfig.GITHUB_REPO}/releases",
        isFake = true,
    )

    /** Compara "1.2.10" con "1.2.9" número a número. */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }
}
