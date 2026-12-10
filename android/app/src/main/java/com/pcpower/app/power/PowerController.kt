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
    /** Tiempo que el widget/tile espera el segundo toque para apagar. */
    const val CONFIRM_WINDOW_MS = 5_000L
    /** Antigüedad a partir de la cual el estado guardado se comprueba antes de ofrecer apagar. */
    private const val STALE_MS = 60_000L
    /** Por debajo de esto no es un arranque real (el PC ya estaba encendido). */
    private const val MIN_BOOT_MS = 5_000L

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
            val expired = now - s.transitionStart > TIMEOUT_MS
            when (s.transition) {
                Transition.STARTING -> when {
                    online -> {
                        n = n.copy(transition = Transition.NONE, error = null, bootStart = 0)
                        val took = now - s.bootStart
                        if (s.bootStart > 0 && took in MIN_BOOT_MS..TIMEOUT_MS) {
                            n = n.copy(bootTimes = (s.bootTimes + took).takeLast(PowerState.BOOT_KEEP))
                        }
                    }
                    expired -> n = n.copy(transition = Transition.NONE, error = "No se ha podido encender")
                }
                Transition.STOPPING -> when {
                    !online -> n = n.copy(transition = Transition.NONE, error = null)
                    expired -> n = n.copy(transition = Transition.NONE, error = "No se ha podido apagar")
                }
                Transition.NONE -> Unit
            }
            if (n.transition != Transition.STARTING) n = n.copy(alexaFallback = false, bootStart = 0)
            n
        }
        notifyViews(context)
        return state
    }

    /**
     * Respaldo del encendido por Wake-on-LAN: si pasados [ALEXA_FALLBACK_MS] el PC
     * sigue sin arrancar, se lanza la rutina de Alexa (una sola vez) y se da otro
     * plazo completo para confirmarlo. Lo llama ConfirmWorker en cada vuelta.
     */
    suspend fun alexaFallbackIfDue(context: Context) {
        val s = StateStore.get(context)
        if (!s.alexaFallback || s.transition != Transition.STARTING) return
        if (System.currentTimeMillis() - s.transitionStart < ALEXA_FALLBACK_MS) return
        val cfg = ConfigRepository.get(context)
        StateStore.update(context) {
            // El tiempo de este arranque ya no es el normal: no se mide.
            it.copy(alexaFallback = false, transitionStart = System.currentTimeMillis(), bootStart = 0)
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
            ConfirmWorker.enqueue(context)
            return Result.success(Unit)
        }

        // Fuera de casa sin relé (o si el relé no responde): rutina de Alexa.
        if (!onLan && cfg.alexaUrl.isNotBlank()) {
            if (!AlexaTrigger.fire(cfg.alexaUrl)) return fail(context, "Alexa no ha respondido")
            if (cfg.remoteHost.isNotBlank() || cfg.hasCloud) {
                // Con Tailscale o la nube se puede confirmar que el PC arranca.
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
            AgentResult.Ok -> { ConfirmWorker.enqueue(context); Result.success(Unit) }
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
                // Solo se mide el arranque si el PC constaba apagado.
                bootStart = if (t == Transition.STARTING && it.online == false) now else 0,
                lastAction = t,
                error = null,
                confirmOffUntil = 0,
                alexaFallback = false,
            )
        }
        notifyViews(context)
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
