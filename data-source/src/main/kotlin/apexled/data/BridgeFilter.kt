package apexled.data

import apexled.core.Telemetry
import kotlin.math.abs

/**
 * Valida os broadcasts do WheelLog antes de virarem telemetria. O broadcast é implícito e sem permissão: QUALQUER app
 * pode enviá-lo. Sem este filtro, um app qualquer (ou um bug) poderia mandar "velocidade 0, PWM 0" e deixar a fita verde
 * com a roda no limite (auditoria, achado 2).
 *
 *  - Android 14+ (API 34): exige que o remetente seja o pacote do WheelLog (`BroadcastReceiver.getSentFromPackage()`).
 *  - Antes disso a origem não é verificável: aceita, mas marca `senderVerified = false` para a UI avisar.
 *  - Exige os campos que o WheelLog sempre envia (PWM e tensão) e descarta valores impossíveis e saltos de velocidade
 *    fisicamente impossíveis entre frames consecutivos.
 */
class BridgeFilter(
    private val sdkInt: Int,
    private val allowedPackages: Set<String> = setOf("com.cooper.wheellog"),
) {
    sealed interface Result {
        data class Accepted(val telemetry: Telemetry, val senderVerified: Boolean) : Result
        data class Rejected(val reason: String) : Result
    }

    private var lastSpeedKmh = -1f
    private var lastMs = Long.MIN_VALUE

    fun reset() { lastSpeedKmh = -1f; lastMs = Long.MIN_VALUE }

    fun evaluate(
        sentFromPackage: String?,
        hasPwm: Boolean,
        hasVoltage: Boolean,
        speed: Int,
        pwm: Double,
        voltage: Int,
        current: Int,
        battery: Int,
        temp: Int,
        nowMs: Long,
    ): Result {
        val verified = sdkInt >= 34
        if (verified) {
            val pkg = sentFromPackage ?: return Result.Rejected("remetente desconhecido")
            if (allowedPackages.none { pkg == it || pkg.startsWith("$it.") }) return Result.Rejected("remetente não confiável ($pkg)")
        }
        if (!hasPwm || !hasVoltage) return Result.Rejected("campos obrigatórios ausentes")
        if (voltage !in MIN_VOLTAGE..MAX_VOLTAGE) return Result.Rejected("tensão impossível")
        if (abs(speed) > MAX_SPEED) return Result.Rejected("velocidade impossível")
        if (pwm.isNaN() || pwm.isInfinite() || abs(pwm) > MAX_PWM) return Result.Rejected("PWM impossível")
        val speedKmh = abs(speed) / 100f
        if (lastMs != Long.MIN_VALUE && nowMs - lastMs in 0..JUMP_WINDOW_MS && abs(speedKmh - lastSpeedKmh) > MAX_JUMP_KMH) {
            return Result.Rejected("salto de velocidade impossível")
        }
        lastSpeedKmh = speedKmh; lastMs = nowMs
        return Result.Accepted(
            WheelLogBridgeSource.parseIntent(speed, pwm, voltage, current, battery, temp, nowMs),
            senderVerified = verified,
        )
    }

    private companion object {
        const val MIN_VOLTAGE = 1_000      // 10 V (0,01 V)
        const val MAX_VOLTAGE = 50_000     // 500 V
        const val MAX_SPEED = 30_000       // 300 km/h (0,01 km/h)
        const val MAX_PWM = 2.5
        const val MAX_JUMP_KMH = 80f
        const val JUMP_WINDOW_MS = 1_000L
    }
}
