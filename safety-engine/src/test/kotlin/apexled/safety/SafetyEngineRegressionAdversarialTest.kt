package apexled.safety

import apexled.core.Rgb
import apexled.core.Telemetry
import apexled.core.WheelProfile
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Bugs REAIS encontrados na verificação adversarial. Cada teste reproduz a falha e está @Ignore para não quebrar o build.
 * Para ver a falha, remova o @Ignore do teste.
 */
class SafetyEngineRegressionAdversarialTest {
    private val p = WheelProfile.begodeA2()
    private fun tel(now: Long, speed: Float = 20f, pwm: Float? = 0.3f, v: Float = 62f, bat: Float? = 80f, ts: Long = now) =
        Telemetry(ts, speed, pwm, v, 5f, bat, 30f)


    @Test fun nanReleaseSecondsMustNotProduceNormalGreenWithNanUsage() {
        val cfg = SafetyConfig(mode = SafetyMode.PWM, stepped = true, releaseSeconds = Float.NaN)
        val e = SafetyEngine()
        e.update(tel(0, pwm = 1.0f), 0, p, cfg)
        e.update(tel(100, pwm = 0.2f), 100, p, cfg)      // primeira DESCIDA usa releaseSeconds=NaN → smoothed vira NaN
        val o = e.update(tel(200, pwm = 1.0f), 200, p, cfg)    // e nunca mais se recupera (NaN > x é sempre falso)
        // esperado: ou falha explícita, ou uso finito e alto. Real: NORMAL, usage=NaN, cor = degrau 0 (verde)
        assertTrue(o.status != SafetyStatus.NORMAL || (o.usage.isFinite() && o.usage >= 0.99f), "status=${o.status} usage=${o.usage} cor=${o.frame.color}")
    }


    @Test fun speedModeWithZeroOrInfiniteLimitMustNotStayGreen() {
        for (lim in listOf(0f, Float.POSITIVE_INFINITY)) {
            val o = SafetyEngine().update(tel(0, speed = 300f, pwm = 0.1f), 0, p, SafetyConfig(mode = SafetyMode.SPEED, speedLimitKmh = lim))
            assertTrue(o.status != SafetyStatus.NORMAL || o.usage >= 0.9f, "limite=$lim → status=${o.status} usage=${o.usage}")
        }
    }


    @Test fun nonFiniteBatteryPercentMustNotThrowInEngine() {
        val e = SafetyEngine()
        val cfg = SafetyConfig(mode = SafetyMode.COMBINED, batteryFilterSeconds = 5f, releaseSeconds = 0f)
        e.update(tel(0, bat = Float.NEGATIVE_INFINITY), 0, p, cfg)
        val o = e.update(tel(100, bat = Float.NEGATIVE_INFINITY), 100, p, cfg)
        assertTrue(o.usage.isFinite())
    }


    @Test fun futureTimestampSampleMustEventuallyGoStale() {
        val e = SafetyEngine()
        val cfg = SafetyConfig(mode = SafetyMode.PWM)
        val frozen = tel(0, pwm = 0.1f, ts = 10_000_000L)    // 'agora' é 0, amostra diz 10 000 s à frente
        var lastStatus = SafetyStatus.NORMAL
        var now = 0L
        repeat(100) { lastStatus = e.update(frozen, now, p, cfg).status; now += 1000 }   // 100 s com a mesma amostra
        assertNotEquals(SafetyStatus.NORMAL, lastStatus)
        assertNotEquals(SafetyStatus.NORMAL, SafetyEngine().update(tel(0, pwm = 0.1f, ts = Long.MIN_VALUE), 0, p, cfg).status)
    }


    @Test fun negativePwmMustNotLookLikeZero() {
        val o = SafetyEngine().update(tel(0, pwm = -0.95f), 0, p, SafetyConfig(mode = SafetyMode.PWM))
        assertTrue(o.status != SafetyStatus.NORMAL || o.usage >= 0.9f)
    }


    @Test fun nanBatteryPercentMustNotSilenceLowBatteryWarning() {
        // tensão 53 V é ~vazia para a Begode A2 (52,9 V = 0%); sem percentual informado a curva do perfil dá bateria crítica
        val viaCurve = SafetyEngine().update(tel(0, v = 53f, pwm = 0.1f, bat = null), 0, p, SafetyConfig(mode = SafetyMode.COMBINED, batteryFilterSeconds = 0f))
        val viaNan = SafetyEngine().update(tel(0, v = 53f, pwm = 0.1f, bat = Float.NaN), 0, p, SafetyConfig(mode = SafetyMode.COMBINED, batteryFilterSeconds = 0f))
        assertTrue(viaCurve.usage >= 0.9f)
        assertEquals(viaCurve.usage, viaNan.usage, 1e-4f)
    }
}
