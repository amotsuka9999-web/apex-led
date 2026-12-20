package apexled.safety

import apexled.core.ColorStop
import apexled.core.Rgb

/** Como a cor de segurança é calculada. */
enum class SafetyMode(val label: String) {
    /** Cor por faixa de PWM (modo principal). */
    PWM("PWM"),
    /** Cor por velocidade em relação ao limite do piloto. */
    SPEED("Velocidade"),
    /** Usa o PIOR entre PWM, velocidade e bateria baixa. Padrão recomendado. */
    COMBINED("Combinado"),
    /** A fita vira um barômetro: pixels acesos = % de PWM usado. */
    BAR("Barra de margem"),
}

/** Estado exibido quando a roda deixa de enviar dados. */
enum class FaultStyle(val label: String) {
    PULSE("Âmbar pulsando"),
    SOLID("Âmbar fixo"),
    FAST_FLASH("Âmbar piscando rápido"),
}

/**
 * Configuração do motor de segurança (independente da roda). Os limites de PWM por faixa ficam no
 * [apexled.core.WheelProfile].
 */
data class SafetyConfig(
    val enabled: Boolean = true,
    val mode: SafetyMode = SafetyMode.COMBINED,
    /** false = gradiente contínuo; true = cores em degraus (com histerese). */
    val stepped: Boolean = false,
    /** Limite de velocidade do piloto (km/h). null = usa tiltback do perfil, ou a velocidade máxima. */
    val speedLimitKmh: Float? = null,
    /** Brilho máximo da fita nos estados de segurança (0..255). */
    val brightness: Int = 255,
    /** Constante de tempo da SUBIDA do alerta (s). 0 = imediata (padrão). */
    val attackSeconds: Float = 0f,
    /** Constante de tempo da DESCIDA do alerta (s): quanto maior, mais lento o relaxamento. */
    val releaseSeconds: Float = 1.5f,
    /** Folga (fração de uso) exigida para descer de faixa/parar de piscar. */
    val hysteresis: Float = 0.03f,
    /** Sem amostra nova por este tempo → estado de falha. */
    val signalTimeoutMs: Long = 1500,
    val fault: FaultConfig = FaultConfig(),
    /** Período do pisca de alerta crítico (ms). 400 = 2,5 Hz; com a fita a 20 Hz dá 4 quadros por fase. */
    val flashPeriodMs: Long = 400,
    /** Inclui o fator de bateria baixa no modo Combinado. */
    val batteryFactor: Boolean = true,
    /** Filtro lento da bateria (s), para a queda de tensão sob carga não parecer bateria baixa. */
    val batteryFilterSeconds: Float = 5f,
    val restPulse: RestPulseConfig = RestPulseConfig(),
    val fixedColor: FixedColorConfig = FixedColorConfig(),
    val brake: BrakeConfig = BrakeConfig(),
    /** Trata tensão fora da faixa do perfil como dado inválido (estado de falha). */
    val checkVoltage: Boolean = true,
    /**
     * Escala própria do modo Velocidade, com [ColorStop.at] em km/h (ex.: 0 → verde, 30 → amarelo, 45 →
     * vermelho). null = usa a escala do PWM como % do limite de velocidade.
     */
    val speedStops: List<ColorStop>? = null,
    /** Modo Velocidade com escala própria: começa a piscar a partir desta velocidade (km/h). null = no limite. */
    val speedFlashKmh: Float? = null,
) {
    /**
     * Cópia com todos os números finitos e em faixas seguras. O motor usa isto em TODO ciclo: um valor `NaN`/`Infinity`
     * vindo de configuração adulterada (ou de um `optDouble` do Android) nunca pode virar "uso NaN" nem desligar o
     * modo Velocidade em silêncio (auditoria, B1/B2).
     */
    fun sanitized(): SafetyConfig {
        fun Float.ok(d: Float, lo: Float, hi: Float) = (if (isFinite()) this else d).coerceIn(lo, hi)
        return copy(
            speedLimitKmh = speedLimitKmh?.takeIf { it.isFinite() && it >= 1f }?.coerceAtMost(400f),
            speedFlashKmh = speedFlashKmh?.takeIf { it.isFinite() && it >= 1f }?.coerceAtMost(400f),
            speedStops = speedStops?.filter { it.at.isFinite() }?.takeIf { it.size >= 2 },
            brightness = brightness.coerceIn(0, 255),
            attackSeconds = attackSeconds.ok(0f, 0f, 10f),
            releaseSeconds = releaseSeconds.ok(1.5f, 0f, 30f),
            hysteresis = hysteresis.ok(0.03f, 0f, 0.2f),
            signalTimeoutMs = signalTimeoutMs.coerceIn(300L, 10_000L),
            flashPeriodMs = flashPeriodMs.coerceIn(200L, 2_000L),
            batteryFilterSeconds = batteryFilterSeconds.ok(5f, 0f, 30f),
            fault = fault.copy(periodMs = fault.periodMs.coerceIn(300L, 5_000L)),
            restPulse = restPulse.copy(
                belowKmh = restPulse.belowKmh.ok(1f, 0f, 100f),
                periodMs = restPulse.periodMs.coerceIn(500L, 20_000L),
                minBrightnessFraction = restPulse.minBrightnessFraction.ok(0.35f, 0f, 1f),
            ),
            fixedColor = fixedColor.copy(
                belowKmh = fixedColor.belowKmh.ok(5f, 0f, 400f),
                periodMs = fixedColor.periodMs.coerceIn(400L, 60_000L),
                effectId = fixedColor.effectId.coerceIn(0, 255),
                effectSpeed = fixedColor.effectSpeed.coerceIn(1, 10),
            ),
            brake = brake.copy(
                regenCurrentA = brake.regenCurrentA.ok(20f, 1f, 500f),
                decelKmhPerS = brake.decelKmhPerS.ok(12f, 1f, 200f),
                holdMs = brake.holdMs.coerceIn(50L, 5_000L),
                flashPeriodMs = brake.flashPeriodMs.coerceIn(50L, 2_000L),
            ),
        )
    }
}

object DefaultSpeedStops {
    val stops = listOf(
        ColorStop(0f, Rgb(0, 220, 60)),
        ColorStop(25f, Rgb(0, 220, 60)),
        ColorStop(32f, Rgb(255, 210, 0)),
        ColorStop(40f, Rgb(255, 110, 0)),
        ColorStop(47f, Rgb(255, 0, 0)),
    )
}

data class FaultConfig(
    val style: FaultStyle = FaultStyle.PULSE,
    val color: Rgb = Rgb(255, 150, 0),
    val periodMs: Long = 1200,
)

/** Pulso lento quando parado. */
data class RestPulseConfig(
    val enabled: Boolean = false,
    val belowKmh: Float = 1f,
    val periodMs: Long = 3000,
    val minBrightnessFraction: Float = 0.35f,
)

/**
 * Cor de repouso: parado ou devagar (e enquanto a roda não conecta). Com [color2], a fita faz uma
 * transição suave entre as duas cores (ex.: ciano ↔ roxo) a cada [periodMs].
 */
enum class RestKind(val label: String) { COLOR("Uma cor"), TWO_COLORS("Duas cores"), EFFECT("Efeito") }

data class FixedColorConfig(
    val enabled: Boolean = false,
    /** O que a fita faz em repouso (parado/devagar, ou sem roda conectada). */
    val kind: RestKind = RestKind.COLOR,
    /** Efeito da placa usado quando [kind] = EFFECT. */
    val effectId: Int = 1,
    val effectSpeed: Int = 5,
    val belowKmh: Float = 5f,
    val color: Rgb = Rgb(0, 210, 255),
    val color2: Rgb? = null,
    val periodMs: Long = 4000,
) {
    /** Cor neste instante (transição em seno entre as duas, ida e volta). */
    fun colorAt(nowMs: Long): Rgb {
        val b = color2?.takeIf { kind == RestKind.TWO_COLORS } ?: return color
        val p = periodMs.coerceAtLeast(400)
        val t = 0.5f - 0.5f * kotlin.math.cos((2.0 * kotlin.math.PI * (nowMs % p) / p).toFloat())
        return Rgb.lerp(color, b, t)
    }
}

/** Flash branco quando a regeneração é forte (frenagem). */
data class BrakeConfig(
    val enabled: Boolean = false,
    /** Corrente de regeneração (A, valor absoluto) que dispara o flash. */
    val regenCurrentA: Float = 20f,
    /** Ou desaceleração (km/h por segundo). */
    val decelKmhPerS: Float = 12f,
    val holdMs: Long = 300,
    val flashPeriodMs: Long = 160,
)
