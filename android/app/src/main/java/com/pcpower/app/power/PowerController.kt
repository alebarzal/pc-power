package com.pcpower.app.power

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService
import androidx.glance.appwidget.updateAll
import com.pcpower.app.data.ConfigRepository
import com.pcpower.app.data.PcConfig
import com.pcpower.app.data.PowerState
import com.pcpower.app.data.StateStore
import com.pcpower.app.data.Transition
import com.pcpower.app.net.AgentClient
import com.pcpower.app.net.AlexaTrigger
import com.pcpower.app.net.CloudClient
import com.pcpower.app.net.AgentResult
import com.pcpower.app.net.AgentStatus
import com.pcpower.app.net.NetUtil
import com.pcpower.app.net.WakeOnLan
import com.pcpower.app.tile.PowerTileService
import com.pcpower.app.widget.PowerWidget
import com.pcpower.app.work.ConfirmWorker
import com.pcpower.app.work.ResetConfirmWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Toda la lógica de encender/apagar y de confirmar el estado real. La usan por
 * igual la pantalla principal, el widget, el tile y los workers.
 */
object PowerController {
    /** Tiempo máximo para confirmar que el PC se ha encendido o apagado. */
    const val TIMEOUT_MS = 90_000L
    /**
     * Encendiendo con Alexa: la rutina, el arranque de la BIOS y Windows y la
     * conexión del agente a la nube pasan con facilidad de 90 s.
     */
    const val TIMEOUT_ALEXA_MS = 180_000L
    /**
     * Hasta cuándo se sigue cronometrando una transición (también después de
     * darla por fallida: si el PC acaba respondiendo, el tiempo cuenta igual).
     */
    const val MAX_MEASURE_MS = 300_000L
    /** Tiempo que el widget/tile espera el segundo toque para apagar. */
    const val CONFIRM_WINDOW_MS = 5_000L
    /** Antigüedad a partir de la cual el estado guardado se comprueba antes de ofrecer apagar. */
    private const val STALE_MS = 60_000L
    /** Por debajo de esto no es un arranque real (el PC ya estaba encendido). */
    private const val MIN_BOOT_MS = 10_000L
    /** Por debajo de esto no es un apagado real. */
    private const val MIN_OFF_MS = 3_000L
    /** Tope del respaldo de Alexa cuando el PC suele tardar en arrancar. */
    const val MAX_ALEXA_FALLBACK_MS = 75_000L

    private const val FAIL_ON = "No se ha podido encender"
    private const val FAIL_OFF = "No se ha podido apagar"

    /** Plazo para dar por fallida la transición en curso. */
    fun timeoutFor(s: PowerState): Long {
        val base = if (s.transition == Transition.STARTING && (s.timerKey == PowerState.Timer.ON_ALEXA || s.alexaFired)) TIMEOUT_ALEXA_MS
        else TIMEOUT_MS
        // Un PC que suele tardar en arrancar no se da por fallido antes del doble de lo normal.
        val typical = if (s.timerKey.isEmpty()) null else s.typicalMs(s.timerKey)
        return maxOf(base, minOf(MAX_MEASURE_MS, (typical ?: 0) * 2))
    }

    /**
     * Hay que seguir comprobando: hay una transición en curso o, aunque se haya
     * dado por fallida, el cronómetro sigue esperando a que el PC llegue tarde.
     */
    fun keepWatching(s: PowerState): Boolean =
        s.transition != Transition.NONE || (s.timerStart > 0 && s.timerKey.isNotEmpty())

    /**
     * Espera antes de recurrir a Alexa tras un Wake-on-LAN: 30 s, o más si el PC
     * suele tardar más en arrancar (para no lanzar la rutina en cada arranque).
     */
    fun alexaFallbackDelay(s: PowerState): Long =
        maxOf(ALEXA_FALLBACK_MS, minOf(MAX_ALEXA_FALLBACK_MS, (s.measuredMs(PowerState.Timer.ON) ?: 0) * 13 / 10))

    /**
     * [via]: "local", "remoto" (Tailscale), "nube" (MQTT) o "" si nadie respondió.
     * [cloudOffline]: la nube ha confirmado que el PC está apagado.
     */
    data class Probe(val status: AgentStatus?, val host: String, val via: String, val cloudOffline: Boolean = false)

    /** Espera tras un Wake-on-LAN "en casa" antes de probar también con Alexa. */
    const val ALEXA_FALLBACK_MS = 30_000L

    /**
     * Pregunta a la vez al agente por la IP local, por Tailscale (si hay) y a la
     * nube. Gana la primera fuente por ese orden.
     *
     * La nube se consulta siempre, también "en casa": otro Wi-Fi con la misma
     * numeración (192.168.1.x es muy común) parece la red de casa y, sin la nube,
     * la app daría el PC por apagado.
     */
    suspend fun probe(context: Context, cfg: PcConfig): Probe = coroutineScope {
        val local = async { AgentClient.status(cfg.ip, cfg.port) }
        val remote = async {
            if (cfg.remoteHost.isBlank()) null
            else NetUtil.splitHostPort(cfg.remoteHost, cfg.port).let { (h, p) -> AgentClient.status(h, p) }
        }
        // Fuera del scope: la lectura MQTT es bloqueante y, si el agente responde
        // por la red local, no hay que esperarla para devolver el resultado.
        val cloud = CoroutineScope(Dispatchers.IO).async {
            if (!cfg.hasCloud) CloudClient.State.Unknown
            else CloudClient.state(cfg.cloudBroker, cfg.cloudPort, cfg.cloudChannel)
        }
        val l = local.await()
        if (l != null) return@coroutineScope Probe(l, cfg.ip, "local")
        val r = remote.await()
        if (r != null) return@coroutineScope Probe(r, cfg.remoteHost, "remoto")
        when (val c = cloud.await()) {
            is CloudClient.State.Online -> Probe(c.status, cfg.ip, "nube")
            CloudClient.State.Offline -> Probe(null, cfg.ip, "nube", cloudOffline = true)
            CloudClient.State.Unknown -> Probe(null, cfg.ip, "")
        }
    }

    /** En casa = Wi-Fi/cable Y en la misma subred que el PC (otro Wi-Fi no cuenta). */
    fun isAtHome(context: Context, cfg: PcConfig): Boolean =
        NetUtil.isOnLocalNetwork(context) && NetUtil.isOnPcSubnet(context, cfg.ip)

    /** Comprueba el estado real y cierra la transición en curso si procede. */
    suspend fun refresh(context: Context): PowerState {
        val cfg = ConfigRepository.get(context)
        if (!cfg.isConfigured) return StateStore.get(context)
        val p = probe(context, cfg)
        val now = System.currentTimeMillis()
        val online = p.status != null
        // Fuera de casa y sin ninguna fuente que sepa el estado: desconocido.
        val away = !online && !p.cloudOffline && !isAtHome(context, cfg)
        var event: PowerNotifier.Event? = null
        val state = StateStore.update(context) { s ->
            var n = s.copy(
                online = online,
                away = away,
                checking = false,
                lastChecked = now,
                hostname = p.status?.hostname ?: s.hostname,
                uptime = if (online) p.status?.uptime.orEmpty() else "",
                agentVersion = p.status?.version ?: s.agentVersion,
                via = p.via,
            )
            val expired = now - s.transitionStart > timeoutFor(s)
            when (s.transition) {
                Transition.STARTING -> when {
                    online -> n = n.copy(transition = Transition.NONE, error = null)
                    expired -> n = n.copy(transition = Transition.NONE, error = FAIL_ON)
                }
                Transition.STOPPING -> when {
                    !online -> n = n.copy(transition = Transition.NONE, error = null)
                    expired -> n = n.copy(transition = Transition.NONE, error = FAIL_OFF)
                }
                Transition.NONE -> Unit
            }
            if (n.transition != Transition.STARTING) n = n.copy(alexaFallback = false)
            n = stopwatch(s, n, online, now)
            // Dentro de la actualización atómica: si la app y el worker comprueban a
            // la vez, solo uno ve el cambio y avisa una sola vez.
            event = eventFor(s, n, online, now)
            n
        }
        notifyViews(context)
        event?.let {
            val watching = it is PowerNotifier.Event.Failed && state.timerStart > 0 && state.timerKey.isNotEmpty()
            PowerNotifier.notify(context, it, cfg.displayName, cfg.offAction, watching)
        }
        return state
    }

    /**
     * Qué avisar tras una comprobación: la transición ha terminado (bien o mal), o
     * el PC ha llegado tarde, después de haberla dado por fallida.
     */
    internal fun eventFor(old: PowerState, new: PowerState, online: Boolean, now: Long): PowerNotifier.Event? {
        val took = if (old.timerStart > 0 && old.timerKey.isNotEmpty()) now - old.timerStart else null
        return when {
            old.transition == Transition.STARTING && new.transition == Transition.NONE ->
                if (online) PowerNotifier.Event.Done(true, took) else PowerNotifier.Event.Failed(true)
            old.transition == Transition.STOPPING && new.transition == Transition.NONE ->
                if (!online) PowerNotifier.Event.Done(false, took) else PowerNotifier.Event.Failed(false)
            old.transition == Transition.NONE && took != null && new.timerStart == 0L &&
                (old.error == FAIL_ON || old.error == FAIL_OFF) &&
                PowerState.Timer.isOn(old.timerKey) == online ->
                PowerNotifier.Event.Done(online, took)
            else -> null
        }
    }

    /**
     * Cronómetro de la última transición: al llegar el PC al estado buscado se
     * guarda lo que ha tardado. Sigue en marcha aunque la transición se haya dado
     * por fallida; si el PC acaba llegando, se anota y se quita el error.
     */
    internal fun stopwatch(old: PowerState, new: PowerState, online: Boolean, now: Long): PowerState {
        if (old.timerStart == 0L || old.timerKey.isEmpty()) return new
        val on = PowerState.Timer.isOn(old.timerKey)
        val took = now - old.timerStart
        if (on == online) {
            var n = new.copy(timerStart = 0, timerKey = "")
            if (took in (if (on) MIN_BOOT_MS else MIN_OFF_MS)..MAX_MEASURE_MS) {
                n = n.withDuration(old.timerKey, took)
            }
            if (n.transition == Transition.NONE && n.error == (if (on) FAIL_ON else FAIL_OFF)) n = n.copy(error = null)
            return n
        }
        return if (took > MAX_MEASURE_MS) new.copy(timerStart = 0, timerKey = "") else new
    }

    /**
     * Respaldo del encendido por Wake-on-LAN: si pasados [alexaFallbackDelay] el PC
     * sigue sin arrancar, se lanza la rutina de Alexa (una sola vez) y se da otro
     * plazo completo para confirmarlo. Lo llama ConfirmWorker en cada vuelta.
     */
    suspend fun alexaFallbackIfDue(context: Context) {
        val s = StateStore.get(context)
        if (!s.alexaFallback || s.transition != Transition.STARTING) return
        if (System.currentTimeMillis() - s.transitionStart < alexaFallbackDelay(s)) return
        val cfg = ConfigRepository.get(context)
        StateStore.update(context) {
            // El cronómetro sigue: casi siempre el PC ya estaba arrancando y solo
            // tardaba; si de verdad lo ha encendido Alexa, la mediana descarta el dato raro.
            it.copy(alexaFallback = false, alexaFired = true, transitionStart = System.currentTimeMillis())
        }
        if (cfg.alexaUrl.isBlank()) return
        if (!AlexaTrigger.fire(cfg.alexaUrl)) {
            fail(context, "No ha arrancado con Wake-on-LAN y Alexa no ha respondido")
        }
    }

    /** Enciende el PC (Wake-on-LAN y/o relé). */
    suspend fun turnOn(context: Context): Result<Unit> {
        val cfg = ConfigRepository.get(context)
        if (!PcConfig.isValidMac(cfg.mac)) return fail(context, "Falta la MAC del PC en Ajustes")
        startTransition(context, Transition.STARTING)

        val onLan = isAtHome(context, cfg)
        // El paquete se manda siempre: en casa llega; fuera, simplemente se pierde.
        val targets = listOf(
            cfg.broadcast.ifBlank { NetUtil.broadcastFor(context, cfg.ip) },
            cfg.ip,
            "255.255.255.255",
        )
        val sent = runCatching { WakeOnLan.send(cfg.mac, targets) }.getOrDefault(0)

        var relayOk = false
        if (cfg.relayHost.isNotBlank()) {
            val (h, port) = NetUtil.splitHostPort(cfg.relayHost, 8765)
            val body = """{"mac":"${cfg.mac}","broadcast":"${cfg.broadcast}","ip":"${cfg.ip}"}"""
            relayOk = AgentClient.post(h, port, "/wake", cfg.relayToken, body) == AgentResult.Ok
        }

        if (relayOk || (onLan && sent > 0)) {
            if (!relayOk && cfg.alexaUrl.isNotBlank()) {
                // "En casa" solo por la numeración de la red: si el PC no arranca,
                // ConfirmWorker probará también con Alexa.
                StateStore.update(context) { it.copy(alexaFallback = true) }
            }
            setTimerKey(context, PowerState.Timer.ON)
            ConfirmWorker.enqueue(context)
            return Result.success(Unit)
        }

        // Fuera de casa sin relé (o si el relé no responde): rutina de Alexa.
        if (!onLan && cfg.alexaUrl.isNotBlank()) {
            if (!AlexaTrigger.fire(cfg.alexaUrl)) return fail(context, "Alexa no ha respondido")
            if (cfg.remoteHost.isNotBlank() || cfg.hasCloud) {
                // Con Tailscale o la nube se puede confirmar que el PC arranca.
                setTimerKey(context, PowerState.Timer.ON_ALEXA)
                ConfirmWorker.enqueue(context)
                return Result.success(Unit)
            }
            // Sin forma de comprobarlo: se da por enviado.
            StateStore.update(context) { it.copy(transition = Transition.NONE, error = null) }
            notifyViews(context)
            return Result.failure(IllegalStateException("Orden enviada a Alexa: el PC se está encendiendo"))
        }

        return when {
            !onLan && cfg.relayHost.isBlank() ->
                fail(context, "Fuera de casa no se puede encender sin relé ni Alexa (Ajustes → Fuera de casa)")
            cfg.relayHost.isNotBlank() && !onLan -> fail(context, "El relé no ha respondido")
            else -> fail(context, "No se ha podido enviar el paquete de encendido")
        }
    }

    /** Apaga, suspende o hiberna según los ajustes. */
    suspend fun turnOff(context: Context): Result<Unit> {
        val cfg = ConfigRepository.get(context)
        if (!cfg.isConfigured) return fail(context, "Configura el PC en Ajustes")
        startTransition(context, Transition.STOPPING)
        val p = probe(context, cfg)
        if (p.via == "nube" && p.status != null) {
            // Fuera de casa: orden firmada por la nube.
            val action = cfg.offAction.path.removePrefix("/")
            return if (CloudClient.sendOrder(cfg.cloudBroker, cfg.cloudPort, cfg.cloudChannel, cfg.token, action)) {
                setTimerKey(context, PowerState.Timer.OFF_CLOUD)
                ConfirmWorker.enqueue(context)
                Result.success(Unit)
            } else {
                fail(context, "No se ha podido mandar la orden por internet")
            }
        }
        if (p.status == null && !p.cloudOffline && cfg.alexaOffUrl.isNotBlank() &&
            (!isAtHome(context, cfg) || StateStore.get(context).online == true)
        ) {
            // Sin forma de saber el estado (fuera de casa, o en un Wi-Fi que solo lo
            // parece porque el PC figuraba encendido): se pide a Alexa que lo apague.
            if (!AlexaTrigger.fire(cfg.alexaOffUrl)) return fail(context, "Alexa no ha respondido")
            StateStore.update(context) { it.copy(transition = Transition.NONE, error = null) }
            notifyViews(context)
            return Result.failure(IllegalStateException("Orden de apagado enviada a Alexa"))
        }
        if (p.status == null) {
            StateStore.update(context) { it.copy(online = false, transition = Transition.NONE, error = null) }
            notifyViews(context)
            return Result.failure(IllegalStateException("El PC no responde: ya parece apagado"))
        }
        val (host, port) = NetUtil.splitHostPort(p.host, cfg.port)
        return when (val r = AgentClient.post(host, port, cfg.offAction.path, cfg.token)) {
            AgentResult.Ok -> {
                setTimerKey(context, PowerState.Timer.OFF)
                ConfirmWorker.enqueue(context)
                Result.success(Unit)
            }
            AgentResult.Unauthorized -> fail(context, "Token incorrecto: vuelve a escanear el QR del agente")
            AgentResult.Unreachable -> fail(context, "No se ha podido contactar con el agente")
            is AgentResult.Refused -> fail(context, "El agente ha rechazado la orden (${r.reason})")
        }
    }

    /** Cancela un apagado programado (shutdown /a). */
    suspend fun cancelShutdown(context: Context): Boolean {
        val cfg = ConfigRepository.get(context)
        val p = probe(context, cfg)
        if (p.status == null) return false
        val ok = if (p.via == "nube") {
            CloudClient.sendOrder(cfg.cloudBroker, cfg.cloudPort, cfg.cloudChannel, cfg.token, "cancel")
        } else {
            val (host, port) = NetUtil.splitHostPort(p.host, cfg.port)
            AgentClient.post(host, port, "/cancel", cfg.token) == AgentResult.Ok
        }
        if (ok) {
            StateStore.update(context) { it.copy(transition = Transition.NONE, online = true, error = null) }
            notifyViews(context)
        }
        return ok
    }

    /**
     * Toque en el widget o el tile: encender con un toque; apagar pide un segundo
     * toque en menos de 5 s.
     */
    suspend fun quickTap(context: Context) {
        var s = StateStore.get(context)
        if (s.transition != Transition.NONE || s.checking) { refresh(context); return }
        // Respuesta inmediata: encender no necesita comprobar nada (si ya estaba
        // encendido no pasa nada). Solo antes de ofrecer apagar, si el dato es
        // viejo, se comprueba mostrando "Comprobando…" mientras tanto.
        if (s.online == true && !s.confirmingOff && System.currentTimeMillis() - s.lastChecked > STALE_MS) {
            StateStore.update(context) { it.copy(checking = true) }
            notifyViews(context)
            s = runCatching { refresh(context) }
                .getOrElse { StateStore.update(context) { it.copy(checking = false) } }
        }
        when {
            s.online == true && s.confirmingOff -> {
                StateStore.update(context) { it.copy(confirmOffUntil = 0) }
                turnOff(context)
            }
            s.online == true -> {
                StateStore.update(context) {
                    it.copy(confirmOffUntil = System.currentTimeMillis() + CONFIRM_WINDOW_MS, error = null)
                }
                notifyViews(context)
                ResetConfirmWorker.enqueue(context, CONFIRM_WINDOW_MS)
            }
            else -> turnOn(context)
        }
    }

    private suspend fun startTransition(context: Context, t: Transition) {
        val now = System.currentTimeMillis()
        StateStore.update(context) {
            it.copy(
                transition = t,
                transitionStart = now,
                // Se cronometra desde el toque. El arranque, solo si no constaba
                // encendido; qué se mide lo fija setTimerKey según la vía.
                timerStart = if (t == Transition.STOPPING || it.online != true) now else 0,
                timerKey = "",
                lastAction = t,
                error = null,
                confirmOffUntil = 0,
                alexaFallback = false,
                alexaFired = false,
            )
        }
        notifyViews(context)
    }

    /** Fija qué se está cronometrando (la vía por la que se ha mandado la orden). */
    private suspend fun setTimerKey(context: Context, key: String) {
        StateStore.update(context) { if (it.timerStart > 0) it.copy(timerKey = key) else it }
    }

    private suspend fun fail(context: Context, message: String): Result<Unit> {
        StateStore.update(context) { it.copy(transition = Transition.NONE, error = message) }
        notifyViews(context)
        return Result.failure(IllegalStateException(message))
    }

    /** Refresca el widget y el tile. */
    suspend fun notifyViews(context: Context) {
        runCatching { PowerWidget().updateAll(context) }
        runCatching {
            TileService.requestListeningState(context, ComponentName(context, PowerTileService::class.java))
        }
    }
}
