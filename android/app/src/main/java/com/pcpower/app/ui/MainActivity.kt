package com.pcpower.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.pcpower.app.data.PcConfig
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // Para avisar cuando el PC termina de encenderse o apagarse.
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        // Consultar el estado solo mientras la app está visible.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.startPolling()
                try { kotlinx.coroutines.awaitCancellation() } finally { vm.stopPolling() }
            }
        }

        setContent {
            PcPowerTheme {
                val config by vm.config.collectAsStateWithLifecycle()
                val state by vm.state.collectAsStateWithLifecycle()
                val update by vm.update.collectAsStateWithLifecycle()
                val changelog by vm.changelog.collectAsStateWithLifecycle()
                val fakeUpdate by vm.fakeUpdate.collectAsStateWithLifecycle()
                val snackbar = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                var screen by rememberSaveable { mutableStateOf("home") }

                LaunchedEffect(Unit) {
                    vm.messages.collect { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(it) }
                }

                val cfg = config ?: return@PcPowerTheme // primer instante, aún leyendo
                AnimatedContent(screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { s ->
                    if (s == "settings") {
                        SettingsScreen(
                            initial = cfg,
                            snackbar = snackbar,
                            fakeUpdateOn = fakeUpdate,
                            onSave = vm::save,
                            onBack = { screen = "home" },
                            onScanQr = ::scanQr,
                            onTest = vm::testConnection,
                            broadcastFor = vm::broadcastFor,
                            onShowChangelog = vm::showChangelog,
                            onCheckUpdate = { vm.checkForUpdate(manual = true) },
                            onToggleFakeUpdate = vm::toggleFakeUpdate,
                        )
                    } else {
                        HomeScreen(
                            config = cfg,
                            state = state,
                            agentOutdated = vm.agentOutdated(state),
                            snackbar = snackbar,
                            onTurnOn = vm::turnOn,
                            onTurnOff = vm::turnOff,
                            onRetry = vm::retry,
                            onDismissError = { vm.dismissError() },
                            onCancelShutdown = { vm.cancelShutdown() },
                            onHint = { msg ->
                                scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(msg) }
                            },
                            onOpenSettings = { screen = "settings" },
                        )
                    }
                }

                changelog?.let { ChangelogSheet(it, onDismiss = vm::dismissChangelog) }
                val updateProgress by vm.updateProgress.collectAsStateWithLifecycle()
                update?.let { info ->
                    UpdateDialog(
                        info = info,
                        progress = updateProgress,
                        onUpdate = {
                            if (info.apkUrl != null || info.isFake) {
                                vm.startUpdate()
                            } else {
                                // Release sin APK adjunta: abrir la página.
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl)))
                                vm.dismissUpdate()
                            }
                        },
                        onInstall = vm::installDownloaded,
                        onGrantPermission = vm::openInstallPermission,
                        onCancel = vm::cancelUpdate,
                        onDismiss = vm::dismissUpdate,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Al volver de "Instalar apps desconocidas", seguir con la actualización.
        vm.onResumeUpdate()
    }

    /** Contenido del QR que muestra el agente de Windows. */
    @Serializable
    private data class QrPayload(
        val app: String = "",
        val name: String = "",
        val ip: String = "",
        val port: Int = 8765,
        val mac: String = "",
        val broadcast: String = "",
        val token: String = "",
        /** Canal de la nube (agente 1.1.0+); vacío si no tiene. */
        val cloud: String = "",
        val broker: String = PcConfig.DEFAULT_BROKER,
        val bport: Int = PcConfig.DEFAULT_BROKER_PORT,
    )

    /** Escáner de Google Play Services: no necesita permiso de cámara. */
    private fun scanQr(onResult: (PcConfig?) -> Unit) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { barcode ->
                val p = runCatching {
                    Json { ignoreUnknownKeys = true }.decodeFromString(QrPayload.serializer(), barcode.rawValue.orEmpty())
                }.getOrNull()
                if (p == null || p.app != "pcpower") {
                    toast("Ese QR no es de PC Power")
                    onResult(null)
                } else {
                    toast("Configuración leída: revisa y pulsa Guardar")
                    onResult(
                        PcConfig(
                            name = p.name, ip = p.ip, port = p.port,
                            mac = if (PcConfig.isValidMac(p.mac)) PcConfig.normalizeMac(p.mac) else p.mac,
                            broadcast = p.broadcast, token = p.token,
                            cloudChannel = p.cloud, cloudBroker = p.broker, cloudPort = p.bport,
                        )
                    )
                }
            }
            .addOnCanceledListener { onResult(null) }
            .addOnFailureListener {
                toast("No se pudo abrir el escáner (¿Google Play Services actualizado?)")
                onResult(null)
            }
    }

    private fun toast(msg: String) = android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
}
