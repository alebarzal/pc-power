package com.pcpower.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Transición en curso tras pulsar el botón. */
@Serializable
enum class Transition { NONE, STARTING, STOPPING }

/**
 * Estado compartido por la app, el widget y el tile. Se guarda en DataStore para
 * que el widget lo vea aunque la app esté cerrada.
 */
@Serializable
data class PowerState(
    /** null = todavía no se ha comprobado nunca. */
    val online: Boolean? = null,
    val transition: Transition = Transition.NONE,
    val transitionStart: Long = 0,
    val lastChecked: Long = 0,
    val hostname: String = "",
    val uptime: String = "",
    val agentVersion: String = "",
    /** Mensaje del último fallo (se borra al reintentar o al confirmarse un estado). */
    val error: String? = null,
    /** Última acción intentada, para el botón "Reintentar". */
    val lastAction: Transition = Transition.NONE,
    /** Widget/tile: "¿Apagar? Toca otra vez" visible hasta este instante. */
    val confirmOffUntil: Long = 0,
    /** Por dónde respondió el agente: "local" o "remoto". */
    val via: String = "",
    /**
     * El móvil no está en la Wi-Fi de casa y el PC no responde (ni por Tailscale):
     * no se sabe si está encendido o apagado.
     */
    val away: Boolean = false,
    /** Widget/tile: comprobando el estado antes de decidir (se ve el anillo girando). */
    val checking: Boolean = false,
    /**
     * Se encendió por Wake-on-LAN creyendo estar en casa: si el PC no arranca a
     * tiempo, se lanza también la rutina de Alexa (puede ser otro Wi-Fi con la
     * misma numeración que el de casa).
     */
    val alexaFallback: Boolean = false,
    /**
     * Inicio del arranque que se está midiendo (0 = no se mide: el PC no constaba
     * apagado, o se ha recurrido al respaldo de Alexa y el tiempo no sería real).
     */
    val bootStart: Long = 0,
    /** Últimos tiempos de arranque medidos, en ms (el más reciente al final). */
    val bootTimes: List<Long> = emptyList(),
) {
    val confirmingOff: Boolean get() = confirmOffUntil > System.currentTimeMillis()

    /** Lo que suele tardar en arrancar: media de las últimas mediciones (null si no hay). */
    val bootAvgMs: Long?
        get() = bootTimes.takeLast(BOOT_AVG_OF).takeIf { it.isNotEmpty() }?.average()?.toLong()

    /**
     * Encendiéndose y con media conocida: progreso 0..1 respecto a lo que suele
     * tardar (puede pasar de 1 si tarda más de lo normal). Si no, null.
     */
    fun bootProgress(now: Long = System.currentTimeMillis()): Float? {
        val avg = bootAvgMs ?: return null
        if (transition != Transition.STARTING || bootStart == 0L || avg <= 0) return null
        return ((now - bootStart).toFloat() / avg).coerceAtLeast(0f)
    }

    /** Segundos que faltan según la media (0 si ya se ha pasado), o null. */
    fun bootRemainingS(now: Long = System.currentTimeMillis()): Long? {
        val avg = bootAvgMs ?: return null
        if (transition != Transition.STARTING || bootStart == 0L) return null
        return ((bootStart + avg - now + 999) / 1000).coerceAtLeast(0)
    }

    companion object {
        /** Mediciones que entran en la media. */
        const val BOOT_AVG_OF = 5
        /** Mediciones que se guardan. */
        const val BOOT_KEEP = 10
    }
}

/** "25 s", "1 min 10 s". */
fun formatSeconds(s: Long): String = when {
    s < 60 -> "$s s"
    s % 60 == 0L -> "${s / 60} min"
    else -> "${s / 60} min ${s % 60} s"
}

private val Context.stateStore by preferencesDataStore("power_state")

object StateStore {
    private val KEY = stringPreferencesKey("state")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun flow(context: Context): Flow<PowerState> =
        context.applicationContext.stateStore.data.map { prefs ->
            prefs[KEY]?.let { runCatching { json.decodeFromString(PowerState.serializer(), it) }.getOrNull() }
                ?: PowerState()
        }

    suspend fun get(context: Context): PowerState = flow(context).first()

    /** Lee-modifica-escribe de forma atómica. */
    suspend fun update(context: Context, transform: (PowerState) -> PowerState): PowerState {
        var result = PowerState()
        context.applicationContext.stateStore.edit { prefs ->
            val current = prefs[KEY]?.let {
                runCatching { json.decodeFromString(PowerState.serializer(), it) }.getOrNull()
            } ?: PowerState()
            result = transform(current)
            prefs[KEY] = json.encodeToString(PowerState.serializer(), result)
        }
        return result
    }
}
