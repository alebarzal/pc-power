package com.pcpower.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pcpower.app.BuildConfig
import com.pcpower.app.data.PcConfig
import com.pcpower.app.data.PowerState
import com.pcpower.app.data.Transition
import com.pcpower.app.data.formatSeconds
import com.pcpower.app.data.withCountdown
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    config: PcConfig,
    state: PowerState,
    agentOutdated: Boolean,
    snackbar: SnackbarHostState,
    onTurnOn: () -> Unit,
    onTurnOff: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onCancelShutdown: () -> Unit,
    onHint: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val pal = LocalNeuPalette.current
    val visual = when {
        state.transition == Transition.STARTING -> ButtonVisual.STARTING
        state.transition == Transition.STOPPING -> ButtonVisual.STOPPING
        state.online == true -> ButtonVisual.ON
        state.online == false -> ButtonVisual.OFF
        !config.isConfigured -> ButtonVisual.OFF
        else -> ButtonVisual.UNKNOWN
    }

    // Reloj para "comprobado hace X s".
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("PC Power", fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Ajustes")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!config.isConfigured) {
                InfoCard(
                    title = "Configura tu PC",
                    text = "Instala el agente en Windows y escanea su QR desde Ajustes.",
                    action = "Ir a Ajustes",
                    onAction = onOpenSettings,
                )
            } else if (agentOutdated) {
                InfoCard(
                    title = "Agente desactualizado",
                    text = "El PC tiene el agente ${state.agentVersion}; la versión actual es " +
                        "${BuildConfig.AGENT_LATEST}. Descárgala de la release y ejecuta install.bat.",
                )
            }

            Spacer(Modifier.height(32.dp))

            PowerButton(
                visual = visual,
                onTurnOn = { if (config.isConfigured) onTurnOn() else onOpenSettings() },
                onTurnOff = onTurnOff,
                onHint = onHint,
                timerStart = state.timerStart,
                typicalMs = if (state.timerKey.isEmpty()) null else state.typicalMs(),
            )

            Spacer(Modifier.height(20.dp))

            Text(
                config.displayName,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))

            val statusText = when (visual) {
                ButtonVisual.ON -> "Encendido"
                ButtonVisual.OFF -> when {
                    !config.isConfigured -> "Sin configurar"
                    state.away -> "Fuera de casa"
                    else -> "Apagado"
                }
                ButtonVisual.STARTING -> withCountdown("Encendiendo…", state.timerRemainingS(now))
                ButtonVisual.STOPPING -> withCountdown(config.offAction.progress, state.timerRemainingS(now))
                ButtonVisual.UNKNOWN -> "Comprobando…"
            }
            val statusColor by animateColorAsState(
                when (visual) {
                    ButtonVisual.ON -> Color(pal.green)
                    ButtonVisual.STARTING -> Color(pal.green).copy(alpha = 0.8f)
                    ButtonVisual.STOPPING -> Color(pal.amber)
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                label = "statusColor",
            )
            Text(statusText, style = MaterialTheme.typography.titleMedium, color = statusColor)
            Spacer(Modifier.height(4.dp))

            val details = buildList {
                if (visual == ButtonVisual.STARTING || visual == ButtonVisual.STOPPING) {
                    if (state.timerKey.isNotEmpty()) state.typicalMs()?.let {
                        add("suele tardar ${formatSeconds((it + 500) / 1000)}")
                    }
                }
                if (state.lastChecked > 0) add("Comprobado ${ago(now - state.lastChecked)}")
                if (state.online == true && state.uptime.isNotBlank()) add("encendido hace ${state.uptime}")
                if (state.via == "remoto") add("vía Tailscale")
                if (state.via == "nube") add("vía internet")
            }.joinToString(" · ")
            if (details.isNotEmpty()) {
                Text(
                    details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            if (visual == ButtonVisual.ON) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Mantén pulsado para ${config.offAction.label.lowercase()}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }

            // Fuera de casa sin Tailscale no se sabe el estado: el botón grande enciende
            // (con Alexa) y este, si hay rutina de apagado, apaga.
            var askAlexaOff by remember { mutableStateOf(false) }
            if (visual == ButtonVisual.OFF && state.away) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "No se puede saber si el PC está encendido fuera de la Wi-Fi de casa",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                )
                if (config.alexaOffUrl.isNotBlank()) {
                    TextButton(onClick = { askAlexaOff = true }, modifier = Modifier.padding(top = 4.dp)) {
                        Text("Apagar con Alexa")
                    }
                }
            }
            if (askAlexaOff) {
                AlertDialog(
                    onDismissRequest = { askAlexaOff = false },
                    title = { Text("¿Apagar el PC?") },
                    text = { Text("Se pedirá a Alexa que apague ${config.displayName}.") },
                    confirmButton = {
                        TextButton(onClick = { askAlexaOff = false; onTurnOff() }) { Text("Apagar") }
                    },
                    dismissButton = {
                        TextButton(onClick = { askAlexaOff = false }) { Text("Cancelar") }
                    },
                )
            }

            AnimatedVisibility(visible = visual == ButtonVisual.STOPPING, enter = fadeIn(), exit = fadeOut()) {
                TextButton(onClick = onCancelShutdown, modifier = Modifier.padding(top = 8.dp)) {
                    Text("Cancelar")
                }
            }

            AnimatedVisibility(visible = state.error != null, enter = fadeIn(), exit = fadeOut()) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                    ),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            state.error.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = onDismissError) { Text("Cerrar") }
                            Spacer(Modifier.width(8.dp))
                            Button(onClick = onRetry) { Text("Reintentar") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun InfoCard(title: String, text: String, action: String? = null, onAction: () -> Unit = {}) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.height(4.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
            if (action != null) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onAction) { Text(action) }
            }
        }
    }
}

/** "hace 5 s", "hace 3 min"… */
fun ago(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 5 -> "ahora mismo"
        s < 60 -> "hace $s s"
        s < 3600 -> "hace ${s / 60} min"
        s < 86400 -> "hace ${s / 3600} h"
        else -> "hace ${s / 86400} d"
    }
}
