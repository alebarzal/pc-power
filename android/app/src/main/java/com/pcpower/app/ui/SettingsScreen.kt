package com.pcpower.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.pcpower.app.BuildConfig
import com.pcpower.app.data.OffAction
import com.pcpower.app.data.PcConfig
import com.pcpower.app.net.AlexaTrigger
import com.pcpower.app.net.NetUtil
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    initial: PcConfig,
    snackbar: SnackbarHostState,
    fakeUpdateOn: Boolean,
    onSave: (PcConfig) -> Unit,
    onBack: () -> Unit,
    onScanQr: (onResult: (PcConfig?) -> Unit) -> Unit,
    onTest: suspend (PcConfig) -> String,
    broadcastFor: (String) -> String,
    onShowChangelog: () -> Unit,
    onCheckUpdate: () -> Unit,
    onToggleFakeUpdate: () -> Unit,
) {
    val scope = rememberCoroutineScope()

    var name by rememberSaveable { mutableStateOf(initial.name) }
    var mac by rememberSaveable { mutableStateOf(initial.mac) }
    var ip by rememberSaveable { mutableStateOf(initial.ip) }
    var broadcast by rememberSaveable { mutableStateOf(initial.broadcast) }
    // Mientras no se toque a mano, el broadcast se calcula a partir de la IP.
    var broadcastAuto by rememberSaveable { mutableStateOf(initial.broadcast.isBlank()) }
    var port by rememberSaveable { mutableStateOf(initial.port.toString()) }
    var token by rememberSaveable { mutableStateOf(initial.token) }
    var showToken by rememberSaveable { mutableStateOf(false) }
    var offAction by rememberSaveable { mutableStateOf(initial.offAction) }
    var remoteHost by rememberSaveable { mutableStateOf(initial.remoteHost) }
    var relayHost by rememberSaveable { mutableStateOf(initial.relayHost) }
    var relayToken by rememberSaveable { mutableStateOf(initial.relayToken) }
    var alexaUrl by rememberSaveable { mutableStateOf(initial.alexaUrl) }
    var alexaOffUrl by rememberSaveable { mutableStateOf(initial.alexaOffUrl) }
    // La nube llega con el QR del agente; no se edita a mano.
    var cloudChannel by rememberSaveable { mutableStateOf(initial.cloudChannel) }
    var cloudBroker by rememberSaveable { mutableStateOf(initial.cloudBroker) }
    var cloudPort by rememberSaveable { mutableIntStateOf(initial.cloudPort) }
    var showAlexaUrl by rememberSaveable { mutableStateOf(false) }
    var remoteOpen by rememberSaveable {
        mutableStateOf(
            initial.remoteHost.isNotBlank() || initial.relayHost.isNotBlank() ||
                initial.alexaUrl.isNotBlank() || initial.alexaOffUrl.isNotBlank()
        )
    }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var askSave by remember { mutableStateOf(false) }
    var taps by remember { mutableIntStateOf(0) }
    var lastTap by remember { mutableLongStateOf(0L) }

    val macError = mac.isNotBlank() && !PcConfig.isValidMac(mac)
    val ipError = ip.isNotBlank() && !NetUtil.isValidIpv4(ip)
    val bcError = broadcast.isNotBlank() && !NetUtil.isValidIpv4(broadcast)
    val portValue = port.toIntOrNull()
    val portError = portValue == null || portValue !in 1..65535
    val alexaError = alexaUrl.isNotBlank() && !AlexaTrigger.isValidUrl(alexaUrl)
    val alexaOffError = alexaOffUrl.isNotBlank() && !AlexaTrigger.isValidUrl(alexaOffUrl)

    fun current() = PcConfig(
        name = name.trim(),
        mac = if (PcConfig.isValidMac(mac)) PcConfig.normalizeMac(mac) else mac.trim(),
        ip = ip.trim(),
        broadcast = broadcast.trim(),
        port = portValue ?: 8765,
        token = token.trim(),
        offAction = offAction,
        remoteHost = remoteHost.trim(),
        relayHost = relayHost.trim(),
        relayToken = relayToken.trim(),
        alexaUrl = alexaUrl.trim(),
        alexaOffUrl = alexaOffUrl.trim(),
        cloudChannel = cloudChannel,
        cloudBroker = cloudBroker,
        cloudPort = cloudPort,
    )
    val valid = !macError && !ipError && !bcError && !portError && !alexaError && !alexaOffError
    val changed = current() != initial

    fun apply(cfg: PcConfig) {
        name = cfg.name; mac = cfg.mac; ip = cfg.ip; port = cfg.port.toString(); token = cfg.token
        broadcast = cfg.broadcast; broadcastAuto = cfg.broadcast.isBlank()
        cloudChannel = cfg.cloudChannel; cloudBroker = cfg.cloudBroker; cloudPort = cfg.cloudPort
    }

    fun save() {
        onSave(current())
        onBack()
    }

    BackHandler { if (changed) askSave = true else onBack() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Ajustes") },
                navigationIcon = {
                    IconButton(onClick = { if (changed) askSave = true else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                actions = {
                    TextButton(onClick = { save() }, enabled = valid && changed) { Text("Guardar") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Configuración automática", fontWeight = FontWeight.SemiBold)
                    Text(
                        "En el PC, haz clic en el icono de PC Power de la bandeja → «Mostrar QR para la app».",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = {
                        onScanQr { cfg ->
                            if (cfg != null) {
                                apply(cfg.copy(offAction = offAction))
                                testResult = null
                            }
                        }
                    }) { Text("Escanear QR") }
                }
            }

            Section("PC")
            Field("Nombre del PC", name, { name = it }, placeholder = "Mi PC")
            Field(
                "MAC", mac, { mac = it.uppercase() },
                placeholder = "AA:BB:CC:DD:EE:FF",
                error = if (macError) "Formato: AA:BB:CC:DD:EE:FF" else null,
                caps = KeyboardCapitalization.Characters, mono = true,
            )
            Field(
                "IP del PC", ip,
                {
                    ip = it
                    if (broadcastAuto) {
                        broadcast = if (NetUtil.isValidIpv4(it.trim())) broadcastFor(it.trim()) else ""
                    }
                },
                placeholder = "192.168.1.50",
                error = if (ipError) "IP no válida" else null,
                keyboard = KeyboardType.Decimal, mono = true,
            )
            Field(
                "Dirección de broadcast", broadcast, { broadcast = it; broadcastAuto = it.isBlank() },
                placeholder = "192.168.1.255",
                error = if (bcError) "IP no válida" else null,
                supporting = if (broadcastAuto) "Calculada a partir de la IP (puedes cambiarla)" else null,
                keyboard = KeyboardType.Decimal, mono = true,
            )

            Section("Agente de Windows")
            Field(
                "Puerto", port, { port = it.filter(Char::isDigit).take(5) },
                error = if (portError) "Puerto entre 1 y 65535" else null,
                keyboard = KeyboardType.Number, mono = true,
            )
            Field(
                "Token", token, { token = it },
                mono = true,
                visual = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailing = {
                    TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "Ocultar" else "Ver") }
                },
            )

            Text("Al apagar", style = MaterialTheme.typography.labelLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                OffAction.entries.forEachIndexed { i, a ->
                    SegmentedButton(
                        selected = offAction == a,
                        onClick = { offAction = a },
                        shape = SegmentedButtonDefaults.itemShape(i, OffAction.entries.size),
                    ) { Text(a.label) }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    enabled = !testing && ip.isNotBlank(),
                    onClick = {
                        testing = true
                        testResult = null
                        scope.launch {
                            testResult = onTest(current())
                            testing = false
                        }
                    },
                ) { Text("Probar conexión") }
                if (testing) {
                    Spacer(Modifier.width(12.dp))
                    CircularProgressIndicator(Modifier.height(20.dp).width(20.dp), strokeWidth = 2.dp)
                }
            }
            testResult?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (it.startsWith("✔")) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error,
                )
            }

            // --- Fuera de casa ---
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Row(
                Modifier.fillMaxWidth().clickable { remoteOpen = !remoteOpen }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Fuera de casa", fontWeight = FontWeight.SemiBold)
                    Text("Opcional", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (remoteOpen) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
            }
            AnimatedVisibility(remoteOpen) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (cloudChannel.isNotBlank())
                            "✔ Estado por internet activado: fuera de casa la app sabe si el PC está " +
                                "encendido y lo apaga sin VPN (vía $cloudBroker)."
                        else
                            "Estado por internet desactivado: instala el agente 1.1.0 o posterior y vuelve a " +
                                "escanear su QR para ver el estado y apagar el PC desde fuera de casa sin VPN.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (cloudChannel.isNotBlank()) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Para ENCENDERLO desde fuera hace falta algo siempre encendido en casa: un Echo con " +
                            "Alexa (ver abajo) u otro equipo con el agente (relé). Tailscale es otra forma " +
                            "opcional de llegar al PC.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Field("Dirección del PC en Tailscale", remoteHost, { remoteHost = it },
                        placeholder = "100.101.102.103 o mi-pc", mono = true)
                    Field("Relé para encender (host:puerto)", relayHost, { relayHost = it },
                        placeholder = "100.64.0.7:8765", mono = true)
                    Field("Token del relé", relayToken, { relayToken = it }, mono = true,
                        visual = PasswordVisualTransformation())
                    Text(
                        "Con Alexa: si Alexa ya enciende y apaga tu PC con una skill, crea dos disparadores en " +
                            "«URL Routine Trigger» (virtualsmarthome.xyz), haz en Alexa una rutina para cada " +
                            "uno (uno enciende el PC y otro lo apaga) y pega aquí sus enlaces «JSON response». " +
                            "Fuera de casa, la app los usará.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Field("Enlace de Alexa para encender", alexaUrl, { alexaUrl = it },
                        placeholder = "https://www.virtualsmarthome.xyz/…", mono = true,
                        keyboard = KeyboardType.Uri,
                        error = if (alexaError) "Debe ser un enlace https://" else null,
                        visual = if (showAlexaUrl) VisualTransformation.None else PasswordVisualTransformation(),
                        trailing = {
                            TextButton(onClick = { showAlexaUrl = !showAlexaUrl }) {
                                Text(if (showAlexaUrl) "Ocultar" else "Ver")
                            }
                        })
                    Field("Enlace de Alexa para apagar", alexaOffUrl, { alexaOffUrl = it },
                        placeholder = "https://www.virtualsmarthome.xyz/…", mono = true,
                        keyboard = KeyboardType.Uri,
                        error = if (alexaOffError) "Debe ser un enlace https://" else null,
                        visual = if (showAlexaUrl) VisualTransformation.None else PasswordVisualTransformation(),
                        trailing = {
                            TextButton(onClick = { showAlexaUrl = !showAlexaUrl }) {
                                Text(if (showAlexaUrl) "Ocultar" else "Ver")
                            }
                        })
                }
            }

            // --- Acerca de ---
            HorizontalDivider(Modifier.padding(top = 8.dp))
            Section("Acerca de")
            Text(
                "Versión ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" +
                    if (fakeUpdateOn) " · actualización de prueba activa" else "",
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        // 7 toques seguidos activan/desactivan la actualización simulada.
                        val t = System.currentTimeMillis()
                        taps = if (t - lastTap < 1500) taps + 1 else 1
                        lastTap = t
                        if (taps >= 7) { taps = 0; onToggleFakeUpdate() }
                    }
                    .padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onShowChangelog) { Text("Novedades") }
                OutlinedButton(onClick = onCheckUpdate) { Text("Buscar actualización") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (askSave) {
        AlertDialog(
            onDismissRequest = { askSave = false },
            title = { Text("¿Guardar los cambios?") },
            confirmButton = {
                TextButton(enabled = valid, onClick = { askSave = false; save() }) { Text("Guardar") }
            },
            dismissButton = {
                TextButton(onClick = { askSave = false; onBack() }) { Text("Descartar") }
            },
        )
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String? = null,
    error: String? = null,
    supporting: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    caps: KeyboardCapitalization = KeyboardCapitalization.None,
    mono: Boolean = false,
    visual: VisualTransformation = VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        isError = error != null,
        supportingText = (error ?: supporting)?.let { { Text(it) } },
        singleLine = true,
        visualTransformation = visual,
        trailingIcon = trailing,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, capitalization = caps, autoCorrectEnabled = false),
        textStyle = if (mono) MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace)
        else MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth(),
    )
}
