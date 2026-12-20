package apexled.app.ui.screens

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import apexled.app.AppGraph
import apexled.app.ui.BadRed
import apexled.app.ui.OkGreen
import apexled.app.ui.WarnAmber
import apexled.app.ui.components.BigButton
import apexled.app.ui.components.ChipRow
import apexled.app.ui.components.DangerButton
import apexled.app.ui.components.SafetyMeter
import apexled.app.ui.components.ScanDialog
import apexled.app.ui.components.ScanTarget
import apexled.app.ui.components.SectionCard
import apexled.app.ui.components.SimulatorPanel
import apexled.app.ui.components.StatusPill
import apexled.app.ui.components.SwitchRow
import apexled.app.LedUi
import apexled.core.SourceKind
import apexled.core.SourceStatus
import apexled.core.Telemetry
import apexled.core.WheelHealth
import apexled.safety.SafetyStatus
import apexled.data.ble.BlePermissions
import java.util.Locale

private fun SourceKind.label() = when (this) {
    SourceKind.SIMULATOR -> "Simulador"
    SourceKind.DIRECT_BLE -> "BLE direto"
    SourceKind.WHEELLOG_BRIDGE -> "WheelLog"
}

@Composable
fun HomeScreen(graph: AppGraph) {
    val ctx = LocalContext.current
    val settings by graph.settings.collectAsState()
    val ledUi by graph.ledUi.collectAsState()
    val ledName by graph.ledName.collectAsState()
    val ledError by graph.ledError.collectAsState()
    val srcStatus by graph.sourceStatus.collectAsState()
    val health by graph.wheelHealth.collectAsState()
    val telemetry by graph.telemetry.collectAsState()
    val safety by graph.safety.collectAsState()
    val model by graph.detectedModel.collectAsState()
    val source by graph.source.collectAsState()
    val notice by graph.notice.collectAsState()
    val rssi by graph.gattRssi.collectAsState()
    val bridgeNote by graph.bridgeNote.collectAsState()
    val hasPerm by graph.permissionGranted.collectAsState()

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { graph.refreshPermission() }
    var scan by remember { mutableStateOf<ScanTarget?>(null) }

    fun requestPermissions() {
        val perms = BlePermissions.required().toMutableList()
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        permLauncher.launch(perms.toTypedArray())
    }

    // Perfil automático pelo modelo que a própria roda informa (só o protocolo Veteran informa).
    LaunchedEffect(model, settings.autoDetectProfile) {
        val m = model ?: return@LaunchedEffect
        if (!settings.autoDetectProfile) return@LaunchedEffect
        settings.profiles.firstOrNull { it.model.displayName.equals(m, true) || it.name.equals(m, true) }
            ?.let { p -> if (p.id != settings.activeProfileId) graph.update { it.copy(activeProfileId = p.id) } }
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        notice?.let {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                    BigButton("OK", { graph.clearNotice() }, primary = false)
                }
            }
        }

        // ---- Primeiros passos --------------------------------------------------------------
        val stepPerm = hasPerm
        val stepLed = ledUi == LedUi.CONNECTED || ledUi == LedUi.SIMULATED
        val stepWheel = settings.source == SourceKind.SIMULATOR || settings.source == SourceKind.WHEELLOG_BRIDGE || settings.wheelAddress != null
        val stepRunning = source != null
        if (!settings.onboardingDismissed && !(stepPerm && stepLed && stepWheel && stepRunning)) {
            SectionCard("Primeiros passos", "Siga na ordem; cada item vira ✔ sozinho.") {
                StepRow(stepPerm, "1. Permitir o Bluetooth") { if (!stepPerm) BigButton("Permitir", ::requestPermissions, Modifier.fillMaxWidth()) }
                StepRow(stepLed, "2. Conectar a fita (ou usar a simulada)") {
                    if (!stepLed) BigButton("Buscar fita", { scan = ScanTarget.LED }, Modifier.fillMaxWidth(), enabled = stepPerm)
                }
                StepRow(stepWheel, "3. Escolher a roda") {
                    if (!stepWheel) BigButton("Escolher roda", { scan = ScanTarget.WHEEL }, Modifier.fillMaxWidth(), enabled = stepPerm)
                }
                StepRow(stepRunning, "4. Iniciar e conferir as cores") {
                    if (!stepRunning) Text("Use o botão Conectar / iniciar abaixo. Para treinar sem hardware, escolha a fonte Simulador.",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BigButton("Dispensar", { graph.update { it.copy(onboardingDismissed = true) } }, Modifier.fillMaxWidth(), primary = false)
            }
        }

        if (!hasPerm && settings.onboardingDismissed) {
            SectionCard("Permissões", "O Bluetooth precisa de autorização para buscar e conectar.") {
                BigButton("Conceder permissões", ::requestPermissions, Modifier.fillMaxWidth())
            }
        }

        // ---- Fita --------------------------------------------------------------------------
        SectionCard("Fita LED (SP621E)") {
            SwitchRow("Fita simulada (sem Bluetooth)", settings.ledSimulated, { graph.setLedSimulated(it) },
                hint = "Mostra a fita na tela e registra os comandos. Útil para testar sem o hardware.")
            if (!settings.ledSimulated) {
                val (t, c) = when (ledUi) {
                    LedUi.CONNECTED -> "Conectada" to OkGreen
                    LedUi.CONNECTING -> "Conectando…" to WarnAmber
                    LedUi.RECONNECTING -> "Reconectando…" to WarnAmber
                    LedUi.DISCONNECTED -> "Desconectada" to BadRed
                    LedUi.NEEDS_PERMISSION -> "Sem permissão de Bluetooth" to BadRed
                    LedUi.NOT_CHOSEN -> "Nenhuma fita escolhida" to WarnAmber
                    LedUi.SIMULATED -> "Simulada" to WarnAmber
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatusPill(t, c)
                    if (ledUi == LedUi.CONNECTED) rssi?.let { Text("$it dBm", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium) }
                }
                Text(
                    (settings.ledName ?: ledName ?: "Nenhuma fita escolhida") + (settings.ledAddress?.let { "  ·  $it" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (ledUi != LedUi.CONNECTED) ledError?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                }
                if (ledUi == LedUi.DISCONNECTED || ledUi == LedUi.RECONNECTING) {
                    Text("Enquanto a fita estiver desconectada ela MANTÉM a última cor: não confie nas luzes.",
                        style = MaterialTheme.typography.labelMedium, color = WarnAmber)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton("Buscar fita", { scan = ScanTarget.LED }, Modifier.weight(1f), enabled = hasPerm)
                    if (ledUi == LedUi.CONNECTED || ledUi == LedUi.CONNECTING || ledUi == LedUi.RECONNECTING)
                        BigButton("Desconectar", { graph.disconnectLed() }, Modifier.weight(1f), primary = false)
                    else if (settings.ledAddress != null) BigButton("Reconectar", { graph.connectLed(settings.ledAddress!!, settings.ledName) },
                        Modifier.weight(1f), primary = false, enabled = hasPerm)
                }
            }
        }

        // ---- Roda --------------------------------------------------------------------------
        SectionCard("Roda", "Fonte da telemetria e perfil") {
            val running = source != null
            ChipRow(SourceKind.entries, settings.source, { it.label() }, { k -> if (!running) graph.update { s -> s.copy(source = k) } })
            if (running) Text("Pare a conexão para trocar a fonte.", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Perfil", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChipRow(settings.profiles, settings.editableProfile, { it.name }, { p -> graph.update { it.copy(activeProfileId = p.id) } })

            when (settings.source) {
                SourceKind.SIMULATOR -> Text("Telemetria falsa para testar a fita e a segurança sem a roda.", style = MaterialTheme.typography.bodyMedium)
                SourceKind.DIRECT_BLE -> {
                    Text("O app conecta direto à roda (recomendado: menor latência). A roda só aceita UMA conexão: feche o WheelLog antes.",
                        style = MaterialTheme.typography.bodyMedium)
                    Text((settings.wheelName ?: "Nenhuma roda escolhida") + (settings.wheelAddress?.let { "  ·  $it" } ?: ""),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    BigButton("Escolher roda", { scan = ScanTarget.WHEEL }, Modifier.fillMaxWidth(), primary = false, enabled = hasPerm && !running)
                }
                SourceKind.WHEELLOG_BRIDGE -> {
                    Text(
                        "Lê os broadcasts que o WheelLog já emite. Abra o WheelLog e conecte a roda por lá. Só aceita dados do próprio WheelLog " +
                            "(Android 14+). Não é uma API oficial e pode mudar. Ainda não testado em aparelho.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    bridgeNote?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = WarnAmber) }
                }
            }

            val (t, c) = when (health) {
                WheelHealth.OK -> ("Recebendo dados" + (model?.let { " · $it" } ?: "")) to OkGreen
                WheelHealth.NO_DATA -> "Conectada, mas SEM DADOS" to WarnAmber
                WheelHealth.CONNECTING -> "Conectando…" to WarnAmber
                WheelHealth.FAILED -> "Falha na conexão" to BadRed
                WheelHealth.OFF -> "Parada" to MaterialTheme.colorScheme.onSurfaceVariant
            }
            StatusPill(t, c)
            (srcStatus as? SourceStatus.Connecting)?.detail?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            (srcStatus as? SourceStatus.Failed)?.let { Text(it.reason, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error) }

            if (!running) BigButton("Conectar / iniciar", { graph.startSource() }, Modifier.fillMaxWidth(),
                enabled = settings.source != SourceKind.DIRECT_BLE || hasPerm)
            else DangerButton("Parar", { graph.stopSource() }, Modifier.fillMaxWidth())
        }

        // ---- Telemetria --------------------------------------------------------------------
        SectionCard("Telemetria") { TelemetryGrid(telemetry) }

        safety?.let { s ->
            SectionCard("Margem de segurança") {
                SafetyMeter(settings.activeProfile.pwmStops, if (s.status == SafetyStatus.NORMAL) s.usage else null)
                if (s.status != SafetyStatus.NORMAL) {
                    Text("FALHA: " + (s.faultReason?.message ?: "sem dados"), style = MaterialTheme.typography.titleMedium, color = WarnAmber)
                } else Text(
                    String.format(Locale.US, "%s · margem %.0f%%", s.level.label, s.margin * 100) + (s.limiting?.let { " · limita: ${it.label}" } ?: ""),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }

        graph.simulator?.let { sim -> if (source != null) SectionCard("Simulador") { SimulatorPanel(sim) } }

        scan?.let { target ->
            ScanDialog(target, onDismiss = { scan = null }, onPick = { d ->
                scan = null
                if (target == ScanTarget.LED) graph.connectLed(d.address, d.name)
                else graph.update { it.copy(wheelAddress = d.address, wheelName = d.name) }
            })
        }
    }
}

@Composable
private fun StepRow(done: Boolean, title: String, action: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text((if (done) "✔  " else "○  ") + title, style = MaterialTheme.typography.bodyLarge,
            color = if (done) OkGreen else MaterialTheme.colorScheme.onSurface)
        if (!done) action()
    }
}

@Composable
fun TelemetryGrid(t: Telemetry?) {
    val now by produceState(0L) { while (true) { value = System.nanoTime() / 1_000_000L; kotlinx.coroutines.delay(250) } }
    fun f(v: Float?, fmt: String) = if (v == null) "—" else String.format(Locale.US, fmt, v)
    val stale = t != null && now - t.timestampMs > 1500
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("Velocidade", f(t?.speedKmh, "%.0f"), "km/h", Modifier.weight(1f))
            Tile("PWM", f(t?.pwm?.times(100), "%.0f"), if (t?.pwmEstimated == true) "% (estimado)" else "%", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("Bateria", f(t?.batteryPercent, "%.0f"), "%", Modifier.weight(1f))
            Tile("Tensão", f(t?.voltage, "%.1f"), "V", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Tile("Corrente", f(t?.currentA, "%.1f"), "A", Modifier.weight(1f))
            Tile("Temperatura", f(t?.temperatureC, "%.0f"), "°C", Modifier.weight(1f))
        }
        Text(
            when {
                t == null -> "Sem dados da roda."
                stale -> String.format(Locale.US, "Dados parados há %.1f s", (now - t.timestampMs) / 1000f)
                else -> "Dados em tempo real"
            },
            style = MaterialTheme.typography.labelMedium, color = if (stale || t == null) WarnAmber else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Tile(label: String, value: String, unit: String, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh), shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(14.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = androidx.compose.ui.Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(value, style = MaterialTheme.typography.headlineMedium)
                Text(unit, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
