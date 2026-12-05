package com.pcpower.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pcpower.app.BuildConfig
import com.pcpower.app.data.AppPrefs
import com.pcpower.app.data.ConfigRepository
import com.pcpower.app.data.PcConfig
import com.pcpower.app.data.PowerState
import com.pcpower.app.data.StateStore
import com.pcpower.app.data.Transition
import com.pcpower.app.net.AgentClient
import com.pcpower.app.net.AgentResult
import com.pcpower.app.net.NetUtil
import com.pcpower.app.power.PowerController
import com.pcpower.app.update.Changelog
import com.pcpower.app.update.ChangelogEntry
import com.pcpower.app.update.UpdateChecker
import com.pcpower.app.update.UpdateInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetAddress

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()

    val config: StateFlow<PcConfig?> = ConfigRepository.flow(app)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val state: StateFlow<PowerState> = StateStore.flow(app)
        .stateIn(viewModelScope, SharingStarted.Eagerly, PowerState())
    val fakeUpdate: StateFlow<Boolean> = AppPrefs.fakeUpdate(app)
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _update = MutableStateFlow<UpdateInfo?>(null)
    val update = _update.asStateFlow()

    /** Novedades a mostrar en la hoja de changelog (null = no se muestra). */
    private val _changelog = MutableStateFlow<List<ChangelogEntry>?>(null)
    val changelog = _changelog.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    private var polling: Job? = null

    init {
        viewModelScope.launch { checkChangelog() }
        viewModelScope.launch { checkForUpdate(manual = false) }
    }

    // --- Estado ------------------------------------------------------------

    /** Consulta el estado cada 3 s mientras la app está en primer plano. */
    fun startPolling() {
        if (polling?.isActive == true) return
        polling = viewModelScope.launch {
            while (isActive) {
                runCatching { PowerController.refresh(ctx) }
                delay(if (state.value.transition != Transition.NONE) 2_000 else 3_000)
            }
        }
    }

    fun stopPolling() {
        polling?.cancel()
        polling = null
    }

    fun turnOn() = act { PowerController.turnOn(ctx) }
    fun turnOff() = act { PowerController.turnOff(ctx) }

    fun retry() {
        when (state.value.lastAction) {
            Transition.STOPPING -> turnOff()
            else -> turnOn()
        }
    }

    fun dismissError() = viewModelScope.launch { StateStore.update(ctx) { it.copy(error = null) } }

    fun cancelShutdown() = viewModelScope.launch {
        val ok = PowerController.cancelShutdown(ctx)
        _messages.tryEmit(if (ok) "Apagado cancelado" else "No se ha podido cancelar")
    }

    private fun act(block: suspend () -> Result<Unit>) = viewModelScope.launch {
        block().onFailure { e ->
            // Los fallos ya quedan en state.error; este aviso es para los casos informativos.
            if (state.value.error == null) _messages.tryEmit(e.message ?: "Error")
        }
    }

    // --- Ajustes -----------------------------------------------------------

    fun save(cfg: PcConfig) = viewModelScope.launch {
        ConfigRepository.save(ctx, cfg)
        StateStore.update(ctx) { it.copy(error = null, online = null, lastChecked = 0) }
        _messages.tryEmit("Ajustes guardados")
        runCatching { PowerController.refresh(ctx) }
    }

    fun broadcastFor(ip: String) = NetUtil.broadcastFor(ctx, ip)

    /** Prueba la configuración (sin guardarla): alcance, versión y token. */
    suspend fun testConnection(cfg: PcConfig): String {
        if (!NetUtil.isValidIpv4(cfg.ip)) return "✖ La IP no es válida"
        val addrOk = runCatching { NetUtil.isPrivateAddress(InetAddress.getByName(cfg.ip)) }.getOrDefault(false)
        if (!addrOk) return "✖ La IP debe ser de tu red local (192.168.x.x, 10.x.x.x…)"
        val st = AgentClient.status(cfg.ip, cfg.port, timeoutMs = 3000)
            ?: return "✖ El agente no responde en ${cfg.ip}:${cfg.port}.\n" +
                "¿Está el PC encendido, el agente instalado y la red de Windows como privada?"
        val auth = AgentClient.post(cfg.ip, cfg.port, "/ping", cfg.token, timeoutMs = 3000)
        val tokenTxt = when (auth) {
            AgentResult.Ok -> "token correcto ✔"
            AgentResult.Unauthorized -> "✖ token incorrecto"
            else -> "no se pudo comprobar el token"
        }
        val macTxt = if (PcConfig.isValidMac(cfg.mac)) "" else "\n⚠ Falta una MAC válida para poder encender."
        return "✔ Conectado con ${st.hostname} (agente ${st.version}), $tokenTxt$macTxt"
    }

    // --- Changelog y actualizaciones --------------------------------------

    private suspend fun checkChangelog() {
        val last = AppPrefs.lastSeenVersionCode(ctx)
        val current = BuildConfig.VERSION_CODE
        if (last in 1 until current) _changelog.value = Changelog.load(ctx)
        if (last != current) AppPrefs.setLastSeenVersionCode(ctx, current)
    }

    fun showChangelog() {
        _changelog.value = Changelog.load(ctx)
    }

    fun dismissChangelog() {
        _changelog.value = null
    }

    fun checkForUpdate(manual: Boolean) = viewModelScope.launch {
        if (AppPrefs.fakeUpdate(ctx).first()) {
            _update.value = UpdateChecker.fake()
            return@launch
        }
        val info = UpdateChecker.check()
        _update.value = info
        if (manual && info == null) _messages.tryEmit("Tienes la última versión (${BuildConfig.VERSION_NAME})")
    }

    fun dismissUpdate() {
        _update.value = null
    }

    fun toggleFakeUpdate() = viewModelScope.launch {
        val on = !AppPrefs.fakeUpdate(ctx).first()
        AppPrefs.setFakeUpdate(ctx, on)
        _messages.tryEmit(if (on) "Actualización de prueba activada" else "Actualización de prueba desactivada")
        if (on) _update.value = UpdateChecker.fake() else _update.value = null
    }

    /** ¿El agente del PC es más viejo que el que conoce esta app? */
    fun agentOutdated(s: PowerState): Boolean =
        s.agentVersion.isNotBlank() &&
            UpdateChecker.compareVersions(s.agentVersion, BuildConfig.AGENT_LATEST) < 0
}
