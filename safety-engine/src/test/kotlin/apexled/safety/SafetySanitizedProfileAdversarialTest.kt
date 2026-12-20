package apexled.safety

import apexled.core.BatteryPoint
import apexled.core.ColorStop
import apexled.core.PwmCalibration
import apexled.core.Rgb
import apexled.core.Telemetry
import apexled.core.WheelModel
import apexled.core.WheelProfile
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Perfis CRUS patológicos → sanitized() → motor: nunca exceção e nunca NORMAL com dado inválido. */
class SafetySanitizedProfileAdversarialTest {
    private val sp = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -0f, Float.MIN_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, 1f, -1f, 1e9f, 5f, 0.5f)

    private fun rawProfile(rnd: Random): WheelProfile {
        fun f(): Float = if (rnd.nextInt(2) == 0) sp[rnd.nextInt(sp.size)] else rnd.nextFloat() * 160f
        return WheelProfile(
            id = "x", name = "n", model = WheelModel.CUSTOM,
            maxSpeedKmh = f(), tiltbackSpeedKmh = f(), nominalVoltage = f(), fullVoltage = f(), emptyVoltage = f(),
            batteryCurve = List(rnd.nextInt(4)) { BatteryPoint(f(), f()) }.filter { kotlin.math.abs(it.percent) < 1e6f && kotlin.math.abs(it.voltage) < 1e6f },
            pwmCalibration = PwmCalibration(f(), f(), f()),
            pwmStops = List(rnd.nextInt(6)) { ColorStop(if (rnd.nextInt(3) == 0) sp[rnd.nextInt(sp.size)] else rnd.nextFloat(), Rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))) },
            flashAbovePwm = f(), lowBatteryWarnPercent = f(), lowBatteryCriticalPercent = f(), voltageScale = f(),
        )
    }

    @Test fun sanitizedProfilesNeverCrashTheEngineAndNeverGoNormalOnImplausibleData() {
        val rnd = Random(2718)
        var normals = 0
        repeat(15_000) {
            val p = rawProfile(rnd).sanitized()
            val cfg = SafetyConfig(mode = SafetyMode.entries[rnd.nextInt(4)], stepped = rnd.nextBoolean())
            val e = SafetyEngine()
            var now = 0L
            repeat(6) {
                val v = when (rnd.nextInt(4)) { 0 -> p.fullVoltage * 2; 1 -> p.emptyVoltage / 3; else -> p.emptyVoltage + rnd.nextFloat() * (p.fullVoltage - p.emptyVoltage) }
                val t = Telemetry(now, rnd.nextFloat() * 100f, if (rnd.nextBoolean()) null else rnd.nextFloat() * 1.3f, v, 3f, if (rnd.nextBoolean()) null else rnd.nextFloat() * 100f, 25f)
                val o = try { e.update(t, now, p, cfg) } catch (ex: Throwable) { fail("exceção $ex perfil=$p cfg=$cfg t=$t") }
                val plausible = v >= p.emptyVoltage * 0.75f && v <= p.fullVoltage * 1.25f
                if (o.status == SafetyStatus.NORMAL) { normals++; assertTrue(plausible, "NORMAL com tensão implausível $v perfil ${p.emptyVoltage}..${p.fullVoltage}"); assertTrue(o.usage in 0f..1f) }
                else if (!plausible) assertEquals(SafetyStatus.INVALID_DATA, o.status)
                now += 100
            }
        }
        assertTrue(normals > 5000)
    }

    @Test fun rawDegenerateProfilesThroughUpdateOrFaultAlwaysEndInAFrameNeverAnException() {
        // sem sanitized(): o motor pode lançar; updateOrFault tem que converter em falha âmbar, nunca propagar
        val rnd = Random(1)
        repeat(3000) {
            val raw = rawProfile(rnd)
            val out = SafetyEngine().updateOrFault(
                Telemetry(0, 30f, 0.4f, 60f, 1f, 50f, 20f), 0, raw,
                SafetyConfig(mode = SafetyMode.entries[rnd.nextInt(4)], stepped = rnd.nextBoolean()),
            )
            assertTrue(out.frame.brightness in 0..255, "quadro inválido para $raw")
        }
    }
}
