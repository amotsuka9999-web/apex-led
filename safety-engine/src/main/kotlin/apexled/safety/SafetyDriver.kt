package apexled.safety

import apexled.core.LedController
import apexled.core.LedState
import apexled.core.Telemetry
import apexled.core.WheelProfile
import apexled.core.restore

/**
 * Orquestra um tick do motor de segurança sobre um [LedController]:
 *  - ao ficar ativo, guarda o estado manual da fita e assume o controle;
 *  - a cada tick calcula o quadro e o aplica;
 *  - se qualquer coisa inesperada lançar exceção, aplica o quadro de FALHA (âmbar) em vez de congelar na última cor;
 *  - ao desativar (ou em [release]), devolve a fita ao estado manual guardado.
 *
 * Lógica pura (sem Android, sem corrotinas). Os métodos são sincronizados: o ciclo de segurança e a UI (parar tudo) podem chamar de threads diferentes.
 */
class SafetyDriver(
    private val engine: SafetyEngine = SafetyEngine(),
    private val onError: (Throwable) -> Unit = {},
) {
    var driving: Boolean = false
        private set
    private var snapshot: LedState? = null

    /** Última saída aplicada; null enquanto não está controlando a fita. */
    var lastOutput: SafetyOutput? = null
        private set

    @Synchronized
    fun tick(
        active: Boolean,
        telemetry: Telemetry?,
        nowMs: Long,
        profile: WheelProfile,
        config: SafetyConfig,
        led: LedController,
    ): SafetyOutput? {
        if (!active) {
            if (driving) release(led)
            return null
        }
        if (!driving) {
            snapshot = led.state.value
            driving = true
            engine.reset()
        }
        val out = try {
            engine.update(telemetry, nowMs, profile, config)
        } catch (t: Throwable) {
            runCatching { onError(t) }
            runCatching { engine.reset() }
            engine.fault(nowMs, config, SafetyStatus.INVALID_DATA, FaultReason.BAD_VALUES)
        }
        lastOutput = out
        try {
            led.applyFrame(out.frame)
        } catch (t: Throwable) {
            runCatching { onError(t) }
        }
        return out
    }

    /** Devolve a fita ao estado manual guardado. Idempotente. */
    @Synchronized
    fun release(led: LedController) {
        if (!driving) return
        driving = false
        lastOutput = null
        engine.reset()
        snapshot?.let { s -> runCatching { led.restore(s) }.onFailure { runCatching { onError(it) } } }
        snapshot = null
    }
}
