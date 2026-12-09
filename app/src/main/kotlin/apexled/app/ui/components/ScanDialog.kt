package apexled.app.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import apexled.wheel.WheelIdentity
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import apexled.data.ble.BleScanner
import apexled.data.ble.ScannedDevice

enum class ScanTarget(val title: String) { LED("Escolher a fita (SP621E)"), WHEEL("Escolher a roda") }

/** Lista de dispositivos BLE encontrados; o provável alvo aparece primeiro. */
@Composable
fun ScanDialog(target: ScanTarget, onPick: (ScannedDevice) -> Unit, onDismiss: () -> Unit, known: Map<String, String?> = emptyMap()) {
    val context: Context = LocalContext.current
    val found = remember { mutableStateMapOf<String, ScannedDevice>() }
    var error by remember { mutableStateOf<String?>(null) }
    var showAll by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            BleScanner(context).scan().collect { found[it.address] = it }
        } catch (e: Exception) {
            error = e.message ?: "Falha na busca"
        }
    }

    fun brand(d: ScannedDevice) = WheelIdentity.identify(d.name, d.hasFfe0, d.looksLikeSpLed)
    val list = found.values
        .filter {
            when {
                showAll -> true
                // roda: só monociclos reconhecidos (pelo nome/serviço) e as rodas já salvas
                target == ScanTarget.WHEEL -> it.address in known || brand(it) != null
                // fita: com nome, ou sem nome mas com cara de SP6xx (o SP621E às vezes anuncia sem nome)
                else -> it.name != null || it.looksLikeSpLed
            }
        }
        .sortedWith(
            compareByDescending<ScannedDevice> { it.address in known }
                .thenByDescending { if (target == ScanTarget.LED) it.looksLikeSpLed else brand(it).let { b -> b != null && b != WheelIdentity.Brand.UNKNOWN } }
                .thenByDescending { it.rssi },
        )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(target.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (error == null) CircularProgressIndicator(Modifier.padding(end = 4.dp), strokeWidth = 2.dp)
                    Text(error ?: "Procurando… aproxime-se do dispositivo.", style = MaterialTheme.typography.bodyMedium,
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (target == ScanTarget.LED) Text(
                    "Feche o BanlanX por completo antes (o SP621E some da busca enquanto outro app está conectado). Não aparece? Toque em \"Mostrar todos\".",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                )
                if (target == ScanTarget.WHEEL) Text(
                    "A roda só aceita uma conexão por vez: feche o WheelLog e o app da marca (Begode, Leaperkim, Kingsong, Inmotion) antes, senão ela não aparecerá/conectará.",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    if (list.isEmpty() && found.isNotEmpty() && !showAll) item {
                        Text(if (target == ScanTarget.WHEEL) "Nenhum monociclo reconhecido ainda. Ligue a roda e feche outros apps dela. Se mesmo assim não aparecer, toque em \"Mostrar todos\"."
                            else "Nenhuma fita ainda. Toque em \"Mostrar todos\" se ela não tiver nome.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(list, key = { it.address }) { d ->
                        val b = if (target == ScanTarget.WHEEL) brand(d) else null
                        val saved = known[d.address]
                        val tag = when {
                            d.address in known -> "Sua roda"
                            target == ScanTarget.LED && d.looksLikeSpLed -> "Fita BanlanX"
                            b != null -> b.label
                            else -> null
                        }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onPick(d) }.padding(horizontal = 6.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(saved ?: d.name ?: "(sem nome)", style = MaterialTheme.typography.titleMedium)
                                Text(d.address, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            tag?.let {
                                Text(it, style = MaterialTheme.typography.labelMedium,
                                    color = if (b == WheelIdentity.Brand.UNKNOWN) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                        .padding(horizontal = 10.dp, vertical = 4.dp))
                            }
                            Text(signal(d.rssi), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ showAll = !showAll }) { Text(if (showAll) (if (target == ScanTarget.WHEEL) "Só monociclos" else "Só com nome") else "Mostrar todos") } },
        dismissButton = { TextButton(onDismiss) { Text("Fechar") } },
    )
}

/** Força do sinal em barrinhas (mais perto = mais barras). */
private fun signal(rssi: Int) = when {
    rssi >= -60 -> "▮▮▮▮"
    rssi >= -70 -> "▮▮▮▯"
    rssi >= -80 -> "▮▮▯▯"
    else -> "▮▯▯▯"
}
