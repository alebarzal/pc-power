package com.pcpower.app.tile

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.pcpower.app.PcPowerApp
import com.pcpower.app.R
import com.pcpower.app.data.ConfigRepository
import com.pcpower.app.data.StateStore
import com.pcpower.app.data.Transition
import com.pcpower.app.data.formatSeconds
import com.pcpower.app.power.PowerController
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Icono de Ajustes rápidos: mismo comportamiento que el widget. */
class PowerTileService : TileService() {
    private var watcher: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        watcher?.cancel()
        watcher = PcPowerApp.scope.launch {
            // Al abrir el panel, comprobar si el dato es viejo.
            val s = StateStore.get(applicationContext)
            if (System.currentTimeMillis() - s.lastChecked > 30_000 && s.transition == Transition.NONE) {
                launch { PowerController.refresh(applicationContext) }
            }
            combine(StateStore.flow(applicationContext), ConfigRepository.flow(applicationContext)) { st, cfg ->
                st to cfg
            }.collectLatest { (st, cfg) ->
                val tile = qsTile ?: return@collectLatest
                tile.icon = Icon.createWithResource(this@PowerTileService, R.drawable.ic_power)
                tile.label = cfg.displayName
                tile.state = when {
                    !cfg.isConfigured -> Tile.STATE_UNAVAILABLE
                    st.online == true || st.transition == Transition.STARTING -> Tile.STATE_ACTIVE
                    else -> Tile.STATE_INACTIVE
                }
                val sub = when {
                    st.transition == Transition.STARTING -> countdownShort("Encendiendo…", st.timerRemainingS())
                    st.transition == Transition.STOPPING -> countdownShort(cfg.offAction.progress, st.timerRemainingS())
                    st.checking -> "Comprobando…"
                    st.online == true && st.confirmingOff -> "¿Apagar? Toca otra vez"
                    st.error != null -> st.error
                    st.online == true -> "Encendido"
                    st.online == false && st.away -> "Fuera de casa"
                    st.online == false -> "Apagado"
                    else -> ""
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = sub
                tile.contentDescription = "${cfg.displayName}: $sub"
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        watcher?.cancel()
        watcher = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        PcPowerApp.scope.launch { PowerController.quickTap(applicationContext) }
    }
}

/** Subtítulo corto del tile: "Encendiendo… ~25 s" (sin aviso de retraso, no cabe). */
private fun countdownShort(base: String, left: Long?): String =
    left?.takeIf { it > 0 }?.let { "$base ~${formatSeconds(it)}" } ?: base
