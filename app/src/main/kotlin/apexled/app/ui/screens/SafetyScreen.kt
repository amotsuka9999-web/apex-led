package apexled.app.ui.screens

import apexled.app.ui.components.EffectPickDialog
import apexled.safety.RestKind
import androidx.compose.material3.TextButton
import apexled.app.ui.components.PresetRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import apexled.app.AppGraph
import apexled.app.ui.BadRed
import apexled.app.ui.OkGreen
import apexled.app.ui.WarnAmber
import apexled.app.ui.components.BigButton
import apexled.app.ui.components.ChipRow
import apexled.app.ui.components.ColorPickDialog
import apexled.app.ui.components.LabeledSlider
import apexled.app.ui.components.NumberField
import apexled.app.ui.components.SafetyMeter
import apexled.app.ui.components.SectionCard
import apexled.app.ui.components.SimulatorPanel
import apexled.app.ui.components.SwitchRow
import apexled.app.ui.components.toColor
import apexled.core.ColorStop
import apexled.core.DefaultStops
import apexled.core.PwmCalibration
import apexled.core.Rgb
import apexled.core.WheelModel
import apexled.core.WheelProtocol
import apexled.core.WheelProfile
import apexled.safety.FaultStyle
import apexled.safety.SafetyConfig
import apexled.safety.SafetyMode
import apexled.safety.SafetyStatus
import java.util.Locale

/** Aba Segurança: modos automáticos ligados à telemetria da roda. */
@Composable
fun SafetyScreen(graph: AppGraph) {
    val settings by graph.settings.collectAsState()
    val out by graph.safety.collectAsState()
    val src by graph.source.collectAsState()
    val telemetry by graph.telemetry.collectAsState()
    val cfg = settings.safety
    val profile = settings.editableProfile
    var editProfile by remember { mutableStateOf(false) }

    fun upd(f: (SafetyConfig) -> SafetyConfig) = graph.update { it.copy(safety = f(it.safety)) }
    fun updProfile(f: (WheelProfile) -> WheelProfile) = graph.updateProfile(f)

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {

        // ---- estado -----------------------------------------------------------------------
        SectionCard("Segurança automática", "A fita muda de cor conforme a margem que a roda ainda tem.") {
            SwitchRow("Ativar", cfg.enabled, { v -> upd { it.copy(enabled = v) } },
                hint = "Só assume a fita enquanto a roda estiver conectada (ou o simulador rodando).")
            SwitchRow("Vibrar o celular nos alertas", settings.hapticAlerts, { v -> graph.update { it.copy(hapticAlerts = v) } },
                hint = "Margem esgotada, fita desconectada ou roda sem dados.")
            Text("⚠ Se o app fechar ou o Bluetooth da fita cair, a fita mantém a última cor. O app avisa por vibração e notificação, " +
                "mas a fita sozinha não consegue sinalizar a própria queda.",
                style = MaterialTheme.typography.labelMedium, color = WarnAmber)
            SafetyMeter(profile.pwmStops, out?.takeIf { it.status == SafetyStatus.NORMAL }?.usage)
            val o = out
            when {
                o == null && src == null -> Text("Conecte a roda (aba Início) para a segurança assumir a fita.", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                o == null -> Text("Segurança pausada.", style = MaterialTheme.typography.bodyMedium)
                o.status != SafetyStatus.NORMAL -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("FALHA — fita em âmbar", style = MaterialTheme.typography.titleMedium, color = WarnAmber)
                    Text(o.faultReason?.message ?: "Sem dados da roda", style = MaterialTheme.typography.bodyMedium)
                }
                else -> {
                    val c = when (o.level) {
                        apexled.safety.SafetyLevel.OK -> OkGreen
                        apexled.safety.SafetyLevel.ATTENTION, apexled.safety.SafetyLevel.WARNING -> WarnAmber
                        else -> BadRed
                    }
                    Text(String.format(Locale.US, "%s · margem %.0f%%", o.level.label, o.margin * 100), style = MaterialTheme.typography.titleLarge, color = c)
                    Text(
                        (o.limiting?.let { "Fator limitante: ${it.label}" } ?: "") + (if (o.flashing) " · PISCANDO: margem esgotada" else "") +
                            (if (o.braking) " · frenagem" else ""),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    telemetry?.let {
                        Text(String.format(Locale.US, "%.0f km/h · PWM %s · %.0f%% bateria", it.speedKmh,
                            it.pwm?.let { p -> String.format(Locale.US, "%.0f%%", p * 100) + if (it.pwmEstimated) " (est.)" else "" } ?: "—",
                            it.batteryPercent ?: 0f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        // ---- modo -------------------------------------------------------------------------
        SectionCard("Modo") {
            val modes = SafetyMode.entries.filter { it != SafetyMode.BAR || settings.technicalMode || cfg.mode == SafetyMode.BAR }
            ChipRow(modes, cfg.mode, { it.label }, { m -> upd { it.copy(mode = m) } })
            Text(
                when (cfg.mode) {
                    SafetyMode.PWM -> "Cor por faixa de PWM: verde até 60%, depois amarelo, laranja, vermelho e vermelho piscando acima de ${(profile.flashAbovePwm * 100).toInt()}%."
                    SafetyMode.SPEED -> "Cor pela velocidade em relação ao seu limite."
                    SafetyMode.COMBINED -> "Usa o PIOR entre PWM, velocidade e bateria baixa. Recomendado."
                    SafetyMode.BAR -> "A fita vira um barômetro: pixels acesos = % de PWM usado. ⚠ O SP621E não tem comando conhecido para pixels individuais: na fita real aparece como cor sólida; a barra completa só aparece na prévia."
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SwitchRow("Cores em degraus (em vez de gradiente)", cfg.stepped, { v -> upd { it.copy(stepped = v) } })
            if (cfg.mode == SafetyMode.SPEED || cfg.mode == SafetyMode.COMBINED) {
                val limit = cfg.speedLimitKmh ?: (profile.tiltbackSpeedKmh.takeIf { it > 0f } ?: profile.maxSpeedKmh)
                LabeledSlider("Limite de velocidade", limit, 10f..(profile.maxSpeedKmh * 1.2f).coerceAtLeast(30f),
                    { v -> upd { it.copy(speedLimitKmh = v) } }, String.format(Locale.US, "%.0f km/h", limit),
                    hint = "A cor chega ao vermelho piscando perto deste valor.")
            }
            if (cfg.mode == SafetyMode.SPEED) {
                SwitchRow("Escala própria em km/h", cfg.speedStops != null,
                    { v -> upd { it.copy(speedStops = if (v) apexled.safety.DefaultSpeedStops.stops else null, speedFlashKmh = if (v) it.speedFlashKmh else null) } },
                    hint = "Desligado: usa as faixas do PWM como % do limite. Ligado: você escolhe a cor em cada velocidade.")
                cfg.speedStops?.let { stops ->
                    val maxKmh = (profile.maxSpeedKmh * 1.2f).coerceAtLeast(30f)
                    val kmh: (Float) -> String = { String.format(Locale.US, "%.0f km/h", it) }
                    SafetyMeter(stops.map { ColorStop(it.at / maxKmh, it.color) }, null)
                    stops.sortedBy { it.at }.forEachIndexed { i, stop ->
                        StopRow(stop,
                            onChange = { n -> upd { c -> c.copy(speedStops = c.speedStops!!.sortedBy { it.at }.toMutableList().also { it[i] = n }) } },
                            onDelete = if (stops.size > 2) ({ upd { c -> c.copy(speedStops = c.speedStops!!.sortedBy { it.at }.filterIndexed { j, _ -> j != i }) } }) else null,
                            range = 0f..maxKmh, format = kmh)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BigButton("Adicionar faixa", { upd { c -> c.copy(speedStops = c.speedStops!! + ColorStop(maxKmh * 0.8f, Rgb(255, 0, 0))) } }, Modifier.weight(1f), primary = false)
                        BigButton("Restaurar padrão", { upd { c -> c.copy(speedStops = apexled.safety.DefaultSpeedStops.stops) } }, Modifier.weight(1f), primary = false)
                    }
                    val flash = cfg.speedFlashKmh ?: (cfg.speedLimitKmh ?: (profile.tiltbackSpeedKmh.takeIf { it > 0f } ?: profile.maxSpeedKmh))
                    LabeledSlider("Pisca rápido a partir de", flash, 10f..maxKmh, { v -> upd { it.copy(speedFlashKmh = v) } }, kmh(flash))
                }
            }
            if (cfg.mode == SafetyMode.COMBINED) SwitchRow("Considerar bateria baixa", cfg.batteryFactor, { v -> upd { it.copy(batteryFactor = v) } })
        }

        // ---- stand-by --------------------------------------------------------------------
        SectionCard("Stand-by (roda parada)", "Parado, devagar ou sem roda conectada, a fita fica no modo que você escolher. Ao rodar, entra a segurança.") {
            val fc = cfg.fixedColor
            fun updR(f: (apexled.safety.FixedColorConfig) -> apexled.safety.FixedColorConfig) = upd { it.copy(fixedColor = f(it.fixedColor)) }
            SwitchRow("Usar stand-by", fc.enabled, { v -> updR { it.copy(enabled = v) } })
            if (fc.enabled) {
                ChipRow(RestKind.entries, fc.kind, { it.label }, { k ->
                    updR { it.copy(kind = k, color2 = if (k == RestKind.TWO_COLORS) (it.color2 ?: Rgb(170, 0, 255)) else it.color2) }
                })
                var pick by remember { mutableStateOf(0) }
                var pickFx by remember { mutableStateOf(false) }
                when (fc.kind) {
                    RestKind.COLOR -> {
                        PresetRow(fc.color) { c -> updR { it.copy(color = c) } }
                        TextButton({ pick = 1 }) { Text("Outra cor…") }
                    }
                    RestKind.TWO_COLORS -> {
                        Text("Cor 1", style = MaterialTheme.typography.labelLarge)
                        PresetRow(fc.color) { c -> updR { it.copy(color = c) } }
                        TextButton({ pick = 1 }) { Text("Outra cor…") }
                        Text("Cor 2", style = MaterialTheme.typography.labelLarge)
                        PresetRow(fc.color2) { c -> updR { it.copy(color2 = c) } }
                        TextButton({ pick = 2 }) { Text("Outra cor…") }
                        LabeledSlider("Tempo da transição", fc.periodMs / 1000f, 1f..15f, { v -> updR { it.copy(periodMs = (v * 1000).toLong()) } },
                            String.format(Locale.US, "%.0f s", fc.periodMs / 1000f))
                    }
                    RestKind.EFFECT -> {
                        val fx = apexled.led.Sp621eEffects.all.firstOrNull { it.id == fc.effectId }
                        BigButton(fx?.name ?: "Escolher efeito", { pickFx = true }, Modifier.fillMaxWidth(), primary = false)
                        LabeledSlider("Velocidade do efeito", fc.effectSpeed.toFloat(), 1f..10f, { v -> updR { it.copy(effectSpeed = v.toInt()) } }, "${fc.effectSpeed}")
                    }
                }
                LabeledSlider("Stand-by abaixo de", fc.belowKmh, 1f..20f, { v -> updR { it.copy(belowKmh = v) } },
                    String.format(Locale.US, "%.0f km/h", fc.belowKmh), hint = "Volta ao stand-by ao reduzir; sai 2 km/h acima disso. Se o PWM chegar na atenção, a segurança manda.")
                if (pick != 0) ColorPickDialog(if (pick == 1) fc.color else fc.color2 ?: fc.color, { c ->
                    updR { if (pick == 1) it.copy(color = c) else it.copy(color2 = c) }; pick = 0
                }, { pick = 0 })
                if (pickFx) EffectPickDialog(fc.effectId, { id -> updR { it.copy(effectId = id) }; pickFx = false }, { pickFx = false })
            }
        }

        // ---- brilho dia/noite e voz ---------------------------------------------------------
        SectionCard("Brilho dia/noite", "Vale para a segurança e as setas (as cores manuais ficam como você escolheu).") {
            val dn = settings.dayNight
            fun updDn(f: (apexled.app.data.DayNightConfig) -> apexled.app.data.DayNightConfig) = graph.update { it.copy(dayNight = f(it.dayNight)) }
            SwitchRow("Brilho automático pelo horário", dn.enabled, { v -> updDn { it.copy(enabled = v) } })
            if (dn.enabled) {
                LabeledSlider("Dia começa às", dn.dayStartsHour.toFloat(), 0f..23f, { v -> updDn { it.copy(dayStartsHour = v.toInt()) } }, "${dn.dayStartsHour}h")
                LabeledSlider("Noite começa às", dn.nightStartsHour.toFloat(), 0f..23f, { v -> updDn { it.copy(nightStartsHour = v.toInt()) } }, "${dn.nightStartsHour}h")
                LabeledSlider("Brilho de dia", dn.dayLevel, 0.05f..1f, { v -> updDn { it.copy(dayLevel = v) } }, String.format(Locale.US, "%.0f%%", dn.dayLevel * 100))
                LabeledSlider("Brilho de noite", dn.nightLevel, 0.05f..1f, { v -> updDn { it.copy(nightLevel = v) } }, String.format(Locale.US, "%.0f%%", dn.nightLevel * 100),
                    hint = "À noite a fita forte ofusca você e quem vem atrás.")
            }
        }

        SectionCard("Alertas de voz", "Saem no fone Bluetooth, se estiver conectado ao celular.") {
            val vc = settings.voice
            fun updV(f: (apexled.app.data.VoiceConfig) -> apexled.app.data.VoiceConfig) = graph.update { it.copy(voice = f(it.voice)) }
            SwitchRow("Falar os avisos", vc.enabled, { v -> updV { it.copy(enabled = v) } },
                hint = "PWM em ${vc.pwmSteps.joinToString(", ") { "${(it * 100).toInt()}%" }}; bateria da roda em ${vc.batterySteps.joinToString(", ") { "$it%" }}.")
            if (vc.enabled) {
                SwitchRow("Avisar sinal da roda perdido", vc.signalLost, { v -> updV { it.copy(signalLost = v) } })
                LabeledSlider("Avisar bateria do celular abaixo de", vc.phoneBatteryBelow.toFloat(), 0f..50f, { v -> updV { it.copy(phoneBatteryBelow = v.toInt()) } },
                    if (vc.phoneBatteryBelow == 0) "desligado" else "${vc.phoneBatteryBelow}%", hint = "Se o celular desligar, as luzes de segurança param.")
                LabeledSlider("Seta desliga sozinha em", settings.turnSignalSeconds.toFloat(), 2f..60f,
                    { v -> graph.update { it.copy(turnSignalSeconds = v.toInt()) } }, "${settings.turnSignalSeconds} s")
            }
        }

        // ---- perfil -----------------------------------------------------------------------
        SectionCard("Perfil da roda", "Valores iniciais são palpites — ajuste para a sua roda.") {
            ChipRow(settings.profiles, profile, { it.name }, { p -> graph.update { it.copy(activeProfileId = p.id) } })
            SwitchRow("Detectar pelo modelo informado pela roda", settings.autoDetectProfile, { v -> graph.update { it.copy(autoDetectProfile = v) } },
                hint = "Leaperkim/Nosfet, Kingsong e Inmotion informam o modelo.")
            BigButton(if (editProfile) "Fechar edição" else "Editar perfil", { editProfile = !editProfile }, Modifier.fillMaxWidth(), primary = false)
            if (editProfile) ProfileEditor(profile, ::updProfile, graph)
        }

        // ---- faixas -----------------------------------------------------------------------
        SectionCard("Faixas de cor (PWM)", "Fração de PWM em que cada cor é atingida.") {
            SafetyMeter(profile.pwmStops, null)
            // Editadas na ordem em que estão guardadas: ordenar durante o arrasto trocaria o item editado (o motor ordena sozinho).
            profile.pwmStops.forEachIndexed { i, stop ->
                StopRow(stop, onChange = { n -> updProfile { p -> p.copy(pwmStops = p.pwmStops.toMutableList().also { if (i in it.indices) it[i] = n }) } },
                    onDelete = if (profile.pwmStops.size > 2) ({ updProfile { p -> p.copy(pwmStops = p.pwmStops.filterIndexed { j, _ -> j != i }) } }) else null)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton("Adicionar faixa", { updProfile { p -> p.copy(pwmStops = p.pwmStops + ColorStop(0.95f, Rgb(255, 0, 0))) } }, Modifier.weight(1f), primary = false)
                BigButton("Restaurar padrão", { updProfile { p -> p.copy(pwmStops = DefaultStops.pwm, flashAbovePwm = 0.90f) } }, Modifier.weight(1f), primary = false)
            }
            LabeledSlider("Pisca rápido acima de", profile.flashAbovePwm, 0.5f..1f, { v -> updProfile { p -> p.copy(flashAbovePwm = v) } },
                String.format(Locale.US, "%.0f%%", profile.flashAbovePwm * 100), hint = "Margem esgotada: tiltback/cutout próximo.")
        }

        // ---- dinâmica ---------------------------------------------------------------------
        SectionCard("Suavização e robustez") {
            LabeledSlider("Descida do alerta (lenta)", cfg.releaseSeconds, 0f..8f, { v -> upd { it.copy(releaseSeconds = v) } },
                String.format(Locale.US, "%.1f s", cfg.releaseSeconds), hint = "O alerta SOBE na hora e relaxa devagar, para não cintilar.")
            LabeledSlider("Histerese", cfg.hysteresis, 0f..0.10f, { v -> upd { it.copy(hysteresis = v) } },
                String.format(Locale.US, "%.0f%%", cfg.hysteresis * 100), hint = "Folga para mudar de faixa e parar de piscar.")
            LabeledSlider("Brilho da segurança", cfg.brightness.toFloat(), 20f..255f, { v -> upd { it.copy(brightness = v.toInt()) } },
                "${cfg.brightness * 100 / 255} %")
            LabeledSlider("Pisca: período", cfg.flashPeriodMs.toFloat(), 200f..1000f, { v -> upd { it.copy(flashPeriodMs = v.toLong()) } },
                "${cfg.flashPeriodMs} ms", hint = "A fita é atualizada até 20 vezes por segundo (a cada 50 ms).")
            LabeledSlider("Tempo sem dados → falha", cfg.signalTimeoutMs.toFloat(), 500f..5000f, { v -> upd { it.copy(signalTimeoutMs = v.toLong()) } },
                String.format(Locale.US, "%.1f s", cfg.signalTimeoutMs / 1000f))
        }

        SectionCard("Falha de sinal", "O que a fita mostra se a roda parar de enviar dados.") {
            ChipRow(FaultStyle.entries, cfg.fault.style, { it.label }, { s -> upd { it.copy(fault = it.fault.copy(style = s)) } })
            var pick by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable { pick = true }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(36.dp).clip(CircleShape).background(cfg.fault.color.toColor()))
                Text("Cor da falha", style = MaterialTheme.typography.bodyLarge)
            }
            if (pick) ColorPickDialog(cfg.fault.color, { c -> upd { it.copy(fault = it.fault.copy(color = c)) }; pick = false }, { pick = false })
        }

        SectionCard("Extras") {
            SwitchRow("Pulso lento quando parado", cfg.restPulse.enabled, { v -> upd { it.copy(restPulse = it.restPulse.copy(enabled = v)) } })
            SwitchRow("Flash de freio (regeneração forte)", cfg.brake.enabled, { v -> upd { it.copy(brake = it.brake.copy(enabled = v)) } },
                hint = "Detecta por desaceleração ou corrente negativa. Em Gotway/Veteran a corrente de bateria é estimada: prefira testar.")
        }

        graph.simulator?.let { sim -> if (src != null) SectionCard("Simulador", "Use para ver as cores sem a roda") { SimulatorPanel(sim) } }

        Text(
            "Este indicador NÃO substitui os alarmes nativos da roda nem a sua atenção.",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StopRow(
    stop: ColorStop, onChange: (ColorStop) -> Unit, onDelete: (() -> Unit)?,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    format: (Float) -> String = { String.format(Locale.US, "%.0f%%", it * 100) },
) {
    var pick by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(stop.color.toColor()).clickable { pick = true })
        Column(Modifier.weight(1f)) {
            LabeledSlider("Em", stop.at, range, { onChange(stop.copy(at = it)) }, format(stop.at))
        }
        if (onDelete != null) BigButton("✕", onDelete, Modifier.size(56.dp), primary = false)
    }
    if (pick) ColorPickDialog(stop.color, { c -> onChange(stop.copy(color = c)); pick = false }, { pick = false })
}

@Composable
private fun ProfileEditor(profile: WheelProfile, update: ((WheelProfile) -> WheelProfile) -> Unit, graph: AppGraph) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val issues = profile.validationIssues()
        if (issues.isNotEmpty()) {
            Text("Corrija antes de rodar (o app usa valores seguros no lugar):", style = MaterialTheme.typography.titleMedium, color = BadRed)
            issues.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, color = BadRed) }
        }
        Text("Protocolo da roda", style = MaterialTheme.typography.titleMedium)
        ChipRow(WheelProtocol.entries, profile.protocol, { it.label }, { pr -> update { it.copy(protocol = pr) } })
        Text("Reconecte a roda depois de trocar. \"Automático\" reconhece Begode, Leaperkim/Nosfet, Kingsong e Inmotion.",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Velocidade", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField("Máxima", profile.maxSpeedKmh, { v -> update { it.copy(maxSpeedKmh = v) } }, Modifier.weight(1f), 0, "km/h", 5f..300f)
            NumberField("Tiltback (0 = ?)", profile.tiltbackSpeedKmh, { v -> update { it.copy(tiltbackSpeedKmh = v) } }, Modifier.weight(1f), 0, "km/h", 0f..300f)
        }
        Text("Bateria (tensão do pack)", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField("Cheia", profile.fullVoltage, { v -> update { it.copy(fullVoltage = v) } }, Modifier.weight(1f), 1, "V", 10f..500f)
            NumberField("Vazia", profile.emptyVoltage, { v -> update { it.copy(emptyVoltage = v) } }, Modifier.weight(1f), 1, "V", 5f..500f)
        }
        NumberField("Nominal", profile.nominalVoltage, { v -> update { it.copy(nominalVoltage = v) } }, Modifier.fillMaxWidth(), 1, "V", 10f..500f)
        NumberField("Escala da tensão lida", profile.voltageScale, { v -> update { it.copy(voltageScale = v) } }, Modifier.fillMaxWidth(), 2, null, 0.5f..4f)
        Text("1,00 = automático: o app escala a tensão pelo tamanho do pack do perfil (como o WheelLog). Só mude se a tensão mostrada no app " +
            "for diferente da da roda (ex.: 2,00 dobra o valor). Reconecte a roda depois. Tensão fora da faixa do perfil põe a fita em falha em vez de mostrar verde.",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField("Aviso abaixo de", profile.lowBatteryWarnPercent, { v -> update { it.copy(lowBatteryWarnPercent = v) } }, Modifier.weight(1f), 0, "%", 5f..60f)
            NumberField("Crítico em", profile.lowBatteryCriticalPercent, { v -> update { it.copy(lowBatteryCriticalPercent = v) } }, Modifier.weight(1f), 0, "%", 1f..59f)
        }
        Text("PWM estimado (só se a roda não informar)", style = MaterialTheme.typography.titleMedium)
        Text("Mesma ideia das opções do WheelLog: PWM = velocidade ÷ (velocidade de rotação ÷ tensão de rotação × tensão atual × fator). " +
            "Mude e reconecte a roda para valer. Dica: com a roda no limite do tiltback, ajuste até o PWM mostrado chegar perto de 100%.",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val cal = profile.pwmCalibration
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField("Rotação", cal.rotationSpeedKmh, { v -> update { it.copy(pwmCalibration = it.pwmCalibration.copy(rotationSpeedKmh = v)) } }, Modifier.weight(1f), 0, "km/h", 5f..300f)
            NumberField("a", cal.rotationVoltage, { v -> update { it.copy(pwmCalibration = it.pwmCalibration.copy(rotationVoltage = v)) } }, Modifier.weight(1f), 0, "V", 10f..500f)
        }
        NumberField("Fator de calibração", cal.powerFactor, { v -> update { it.copy(pwmCalibration = it.pwmCalibration.copy(powerFactor = v)) } }, Modifier.fillMaxWidth(), 2, null, 0.3f..1.5f)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (profile.model == WheelModel.CUSTOM) BigButton("Excluir perfil", {
                graph.update { s -> val rest = s.profiles.filter { it.id != profile.id }; s.copy(profiles = rest, activeProfileId = rest.first().id) }
            }, Modifier.weight(1f), primary = false)
            BigButton("Novo perfil", {
                graph.update { s ->
                    val n = s.profiles.count { it.model == WheelModel.CUSTOM } + 1
                    val copy = profile.sanitized().copy(id = "custom-${System.currentTimeMillis()}", name = "Roda $n", model = WheelModel.CUSTOM)
                    s.copy(profiles = s.profiles + copy, activeProfileId = copy.id)
                }
            }, Modifier.weight(1f), primary = false)
        }
        if (profile.model != WheelModel.CUSTOM) BigButton("Restaurar valores iniciais", {
            update { WheelProfile.forModel(profile.model) }
        }, Modifier.fillMaxWidth(), primary = false)
    }
}
