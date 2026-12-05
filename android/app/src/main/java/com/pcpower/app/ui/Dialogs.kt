package com.pcpower.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pcpower.app.BuildConfig
import com.pcpower.app.update.ChangelogEntry
import com.pcpower.app.update.UpdateInfo
import com.pcpower.app.update.UpdateProgress

/** Hoja de novedades: versión actual arriba y anteriores plegadas debajo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangelogSheet(entries: List<ChangelogEntry>, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val current = entries.firstOrNull { it.code == BuildConfig.VERSION_CODE } ?: entries.firstOrNull()
    val previous = entries.filter { it !== current }
    var showPrevious by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .navigationBarsPadding(),
        ) {
            Text("Novedades", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            if (current != null) {
                Text(
                    "Versión ${current.version}" + if (current.date.isNotBlank()) " · ${current.date}" else "",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.titleSmall,
                )
                Spacer(Modifier.height(12.dp))
                current.items.forEach { Bullet(it) }
            }

            if (previous.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().clickable { showPrevious = !showPrevious }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Versiones anteriores", Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Icon(if (showPrevious) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
                }
                AnimatedVisibility(showPrevious) {
                    Column {
                        previous.forEach { e ->
                            Text(
                                "${e.version}" + if (e.date.isNotBlank()) " · ${e.date}" else "",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            )
                            e.items.forEach { Bullet(it, small = true) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Entendido") }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun Bullet(text: String, small: Boolean = false) {
    Row(Modifier.padding(vertical = 3.dp)) {
        Text("•", color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            style = if (small) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            color = if (small) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Aviso de versión nueva disponible en GitHub, con descarga e instalación dentro de la app. */
@Composable
fun UpdateDialog(
    info: UpdateInfo,
    progress: UpdateProgress,
    onUpdate: () -> Unit,
    onInstall: () -> Unit,
    onGrantPermission: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val downloading = progress is UpdateProgress.Downloading
    AlertDialog(
        // Mientras descarga, tocar fuera no cierra el diálogo (hay botón Cancelar).
        onDismissRequest = { if (!downloading) onDismiss() },
        title = {
            Text("Nueva versión ${info.version}" + if (info.isFake) " (prueba)" else "")
        },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                when (progress) {
                    is UpdateProgress.Downloading -> {
                        Text("Descargando…", fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(12.dp))
                        if (progress.fraction != null) {
                            LinearProgressIndicator(
                                progress = { progress.fraction },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                progress.fraction?.let { "${(it * 100).toInt()} %" } ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                megas(progress.downloaded) +
                                    if (progress.total > 0) " de ${megas(progress.total)}" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    UpdateProgress.NeedsPermission -> Text(
                        "Descargada. Para instalarla, Android necesita que permitas a PC Power " +
                            "instalar aplicaciones. Activa el permiso y vuelve: la instalación seguirá sola."
                    )
                    UpdateProgress.Installing -> Text(
                        "Descargada. Confirma la instalación en la ventana de Android. " +
                            "Si la has cerrado sin querer, pulsa Instalar."
                    )
                    is UpdateProgress.Failed -> Text(progress.message, color = MaterialTheme.colorScheme.error)
                    UpdateProgress.Idle -> {
                        Text(
                            "Tienes la ${BuildConfig.VERSION_NAME}.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (info.notes.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(info.notes.replace("**", ""))
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (progress) {
                is UpdateProgress.Downloading -> Unit
                UpdateProgress.NeedsPermission -> Button(onClick = onGrantPermission) { Text("Dar permiso") }
                UpdateProgress.Installing -> Button(onClick = onInstall) { Text("Instalar") }
                is UpdateProgress.Failed -> Button(onClick = onUpdate) { Text("Reintentar") }
                UpdateProgress.Idle -> Button(onClick = onUpdate) {
                    Text(if (info.apkUrl != null || info.isFake) "Actualizar" else "Descargar")
                }
            }
        },
        dismissButton = {
            if (downloading) TextButton(onClick = onCancel) { Text("Cancelar") }
            else TextButton(onClick = onDismiss) { Text("Más tarde") }
        },
    )
}

private fun megas(bytes: Long) = String.format(java.util.Locale("es", "ES"), "%.1f MB", bytes / 1_048_576.0)
