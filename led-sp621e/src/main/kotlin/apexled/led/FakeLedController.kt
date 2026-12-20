package apexled.led

import apexled.core.LedCommand
import apexled.core.LedController
import apexled.core.LedFrame
import apexled.core.LedLinkState
import apexled.core.LedState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Controlador simulado: não fala com hardware, só guarda o estado (a UI desenha a fita a partir dele) e
 * registra um log dos comandos — incluindo os bytes que o [Sp621eController] enviaria.
 */
class FakeLedController(initial: LedState = LedState(), private val maxLog: Int = 200) : LedController {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<LedState> = _state.asStateFlow()
    private val _link = MutableStateFlow(LedLinkState.CONNECTED)
    override val link: StateFlow<LedLinkState> = _link.asStateFlow()
    private val _name = MutableStateFlow<String?>("SP621E (simulado)")
    override val deviceName: StateFlow<String?> = _name.asStateFlow()
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    private var mirror = DeviceMirror()
    private val lock = Any()

    override fun send(command: LedCommand) {
        val s = _state.updateAndGet { cur ->
            when (command) {
                is LedCommand.Power -> cur.copy(power = command.on)
                is LedCommand.Solid -> cur.copy(color = command.color, brightness = command.brightness.coerceIn(0, 255), effectId = LedState.EFFECT_SOLID, bar = null)
                is LedCommand.Brightness -> cur.copy(brightness = command.level.coerceIn(0, 255))
                is LedCommand.Effect -> cur.copy(effectId = command.effectId, bar = null)
                is LedCommand.EffectSpeed -> cur.copy(effectSpeed = command.speed.coerceIn(1, 10))
                is LedCommand.EffectLength -> cur.copy(effectLength = command.length.coerceIn(1, 150))
                is LedCommand.Order -> cur.copy(order = command.order)
                is LedCommand.PixelCount -> cur.copy(pixelCount = command.count.coerceIn(1, 2048))
                is LedCommand.IcType -> cur.copy(ic = command.ic)
            }
        }
        record(command.toString())
        logPackets(s)
    }

    override fun applyFrame(frame: LedFrame) {
        val level = frame.brightness.coerceIn(0, 255) / 255f
        val s = _state.updateAndGet {
            it.copy(power = true, effectId = LedState.EFFECT_SOLID, color = frame.color.scaled(level), brightness = 255,
                bar = frame.bar, barBrightness = frame.brightness)
        }
        logPackets(s)
    }

    private fun logPackets(s: LedState) {
        val packets = synchronized(lock) { val (pk, m) = planPackets(mirror, s); mirror = m; pk }
        packets.forEach { record("→ " + it.joinToString(" ") { b -> "%02X".format(b) }) }
    }

    private fun record(line: String) {
        _log.update { (it + line).takeLast(maxLog) }
    }
}
