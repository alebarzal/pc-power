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
    /** Ya se ha lanzado ese respaldo de Alexa: el arranque tiene el plazo de Alexa. */
    val alexaFired: Boolean = false,
    /**
     * Inicio de la transición que se está cronometrando (0 = no se cronometra).
     * Puede seguir en marcha tras agotarse el plazo de la transición: si el PC
     * acaba respondiendo, el tiempo cuenta igual.
     */
    val timerStart: Long = 0,
    /** Qué se cronometra: clave de [durations] (ver [Timer]). "" = nada. */
    val timerKey: String = "",
    /** Últimas duraciones medidas por tipo, en ms (la más reciente al final). */
    val durations: Map<String, List<Long>> = emptyMap(),
) {
    val confirmingOff: Boolean get() = confirmOffUntil > System.currentTimeMillis()

    /**
     * Mediana de las últimas mediciones de [key] (null si aún no hay ninguna).
     * La mediana no se deja arrastrar por un arranque raro.
     */
    fun measuredMs(key: String = timerKey): Long? {
        val xs = durations[key].orEmpty().takeLast(AVG_OF).sorted()
        if (xs.isEmpty()) return null
        return (xs[(xs.size - 1) / 2] + xs[xs.size / 2]) / 2
    }

    /**
     * Lo que suele tardar [key]: lo medido o, mientras no haya mediciones, la
     * estimación inicial de [Timer.ESTIMATES].
     */
    fun typicalMs(key: String = timerKey): Long? = measuredMs(key) ?: Timer.ESTIMATES[key]

    /** La transición en curso se está cronometrando y se sabe lo que suele tardar. */
    private fun timedTypical(): Long? {
        if (transition == Transition.NONE || timerStart == 0L || timerKey.isEmpty()) return null
        return typicalMs()?.takeIf { it > 0 }
    }

    /**
     * Encendiéndose o apagándose con duración conocida: progreso 0..1 respecto a
     * lo que suele tardar (puede pasar de 1 si tarda más de lo normal). Si no, null.
     */
    fun timerProgress(now: Long = System.currentTimeMillis()): Float? {
        val typ = timedTypical() ?: return null
        return ((now - timerStart).toFloat() / typ).coerceAtLeast(0f)
    }

    /** Segundos que faltan según lo que suele tardar (0 si ya se ha pasado), o null. */
    fun timerRemainingS(now: Long = System.currentTimeMillis()): Long? {
        val typ = timedTypical() ?: return null
        return ((timerStart + typ - now + 999) / 1000).coerceAtLeast(0)
    }

    /** Añade una medición a [key]. */
    fun withDuration(key: String, ms: Long): PowerState =
        copy(durations = durations + (key to (durations[key].orEmpty() + ms).takeLast(KEEP)))

    /** Tipos de cronometraje: cada vía tarda distinto. */
    object Timer {
        /** Encender por Wake-on-LAN o relé. */
        const val ON = "on"
        /** Encender con la rutina de Alexa (fuera de casa). */
        const val ON_ALEXA = "on_alexa"
        /** Apagar por la red local o Tailscale. */
        const val OFF = "off"
        /** Apagar por la nube (incluye lo que tarda el broker en dar el PC por desconectado). */
        const val OFF_CLOUD = "off_cloud"

        fun isOn(key: String) = key.startsWith("on")

        /**
         * Estimación para el primer uso, sacada de los registros del PC (10/12/2026):
         * de que arranca Windows a que responde el agente, ~38 s (37–45), más la
         * BIOS y, con Alexa, lo que tarda la rutina; de la orden de apagar a que el
         * agente deja de responder, ~15–20 s. La primera medición real la sustituye.
         */
        val ESTIMATES = mapOf(
            ON to 50_000L,
            ON_ALEXA to 60_000L,
            OFF to 17_000L,
            OFF_CLOUD to 20_000L,
        )
    }

    companion object {
        /** Mediciones que entran en la mediana. */
        const val AVG_OF = 5
        /** Mediciones que se guardan por tipo. */
        const val KEEP = 10
    }
}

/**
 * "Encendiendo… quedan ~25 s", "Encendiendo… tarda más de lo normal" o solo
 * [base] si no hay cuenta atrás ([left] null).
 */
fun withCountdown(base: String, left: Long?): String = when (left) {
    null -> base
    0L -> "$base tarda más de lo normal"
    else -> "$base quedan ~${formatSeconds(left)}"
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
