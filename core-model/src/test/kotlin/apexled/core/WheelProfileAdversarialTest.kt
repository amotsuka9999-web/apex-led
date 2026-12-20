package apexled.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WheelProfileAdversarialTest {
    private val specials = listOf(
        Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -0f, Float.MIN_VALUE, -Float.MIN_VALUE, 1e-40f,
        Float.MAX_VALUE, -Float.MAX_VALUE, 1f, -1f, 0.5f, 1e9f, -1e9f, 4.9999f, 5f, 10f, 500f, 500.001f, 100f, 60f, 59.99f,
    )

    private fun rndProfile(rnd: Random): WheelProfile {
        fun f(): Float = if (rnd.nextInt(3) == 0) specials[rnd.nextInt(specials.size)] else rnd.nextFloat() * 200f - 20f
        val stops = List(rnd.nextInt(0, 7)) { ColorStop(if (rnd.nextInt(4) == 0) specials[rnd.nextInt(specials.size)] else rnd.nextFloat(), Rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))) }
        val curve = List(rnd.nextInt(0, 5)) { BatteryPoint(f(), f()) }
        return WheelProfile(
            id = "x", name = if (rnd.nextBoolean()) "" else "n".repeat(rnd.nextInt(200)), model = WheelModel.CUSTOM,
            maxSpeedKmh = f(), tiltbackSpeedKmh = f(), nominalVoltage = f(), fullVoltage = f(), emptyVoltage = f(), batteryCurve = curve,
            pwmCalibration = PwmCalibration(f(), f(), f()), pwmStops = stops, flashAbovePwm = f(),
            lowBatteryWarnPercent = f(), lowBatteryCriticalPercent = f(), voltageScale = f(),
        )
    }

    private fun assertSane(p: WheelProfile) {
        for ((n, v) in listOf("max" to p.maxSpeedKmh, "tilt" to p.tiltbackSpeedKmh, "nom" to p.nominalVoltage, "full" to p.fullVoltage, "empty" to p.emptyVoltage,
            "rs" to p.pwmCalibration.rotationSpeedKmh, "rv" to p.pwmCalibration.rotationVoltage, "pf" to p.pwmCalibration.powerFactor,
            "flash" to p.flashAbovePwm, "warn" to p.lowBatteryWarnPercent, "crit" to p.lowBatteryCriticalPercent, "scale" to p.voltageScale))
            assertTrue(v.isFinite(), "$n não finito: $v")
        assertTrue(p.emptyVoltage < p.fullVoltage); assertTrue(p.lowBatteryCriticalPercent < p.lowBatteryWarnPercent)
        assertTrue(p.maxSpeedKmh >= 5f && p.pwmCalibration.rotationSpeedKmh >= 5f && p.pwmCalibration.rotationVoltage >= 10f && p.pwmCalibration.powerFactor > 0f)
        assertTrue(p.flashAbovePwm in 0.3f..1f); assertTrue(p.voltageScale in 0.5f..4f)
        assertTrue(p.pwmStops.size >= 2 && p.pwmStops.all { it.at.isFinite() && it.at in 0f..1f })
        assertTrue(p.batteryCurve.all { it.voltage.isFinite() && it.percent.isFinite() })
        assertTrue(p.name.isNotBlank() && p.name.length <= 40)
        assertTrue(p.fullVoltage in 10f..500f && p.emptyVoltage in 5f..500f)
    }

    @Test fun sanitizedAlwaysFiniteInRangeAndIdempotentUnderFuzz() {
        val rnd = Random(31337)
        repeat(50_000) {
            val raw = rndProfile(rnd)
            val s = raw.sanitized()
            assertSane(s)
            // (nominalVoltage tem uma falha de idempotência conhecida: ver WheelProfileKnownBugAdversarialTest)
            assertEquals(s.copy(nominalVoltage = 0f), s.sanitized().copy(nominalVoltage = 0f), "sanitized não é idempotente para $raw")
            raw.validationIssues()    // não pode lançar
            // a estimativa de PWM de um perfil saneado nunca é Infinity/NaN para tensões plausíveis
            val v = s.emptyVoltage + (s.fullVoltage - s.emptyVoltage) * rnd.nextFloat()
            val pwm = s.pwmCalibration.estimate(rnd.nextFloat() * 100f, v)
            assertTrue(pwm == null || pwm.isFinite())
            assertTrue(s.voltagePlausible(v))
        }
    }

    @Test fun voltagePlausibleAtBoundariesAndGarbage() {
        val p = WheelProfile.begodeA2()
        val lo = p.emptyVoltage * 0.75f; val hi = p.fullVoltage * 1.25f
        assertTrue(p.voltagePlausible(lo)); assertTrue(p.voltagePlausible(hi))
        assertFalse(p.voltagePlausible(Math.nextDown(lo))); assertFalse(p.voltagePlausible(Math.nextUp(hi)))
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -0f, -1f, Float.MIN_VALUE, Float.MAX_VALUE, p.nominalVoltage / 2, p.nominalVoltage * 2))
            assertFalse(p.voltagePlausible(bad), "$bad")
        // perfil CRU com NaN nunca aprova tensão alguma (falha segura)
        assertFalse(p.copy(fullVoltage = Float.NaN).voltagePlausible(60f))
        assertFalse(p.copy(emptyVoltage = Float.NaN).voltagePlausible(60f))
    }

    @Test fun sanitizedRepairsEveryFieldIndividually() {
        val base = WheelProfile.nosfetApex()
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -5f, 1e9f)) {
            assertSane(base.copy(maxSpeedKmh = bad).sanitized()); assertSane(base.copy(tiltbackSpeedKmh = bad).sanitized())
            assertSane(base.copy(fullVoltage = bad).sanitized()); assertSane(base.copy(emptyVoltage = bad).sanitized())
            assertSane(base.copy(nominalVoltage = bad).sanitized()); assertSane(base.copy(flashAbovePwm = bad).sanitized())
            assertSane(base.copy(lowBatteryWarnPercent = bad).sanitized()); assertSane(base.copy(lowBatteryCriticalPercent = bad).sanitized())
            assertSane(base.copy(voltageScale = bad).sanitized())
            assertSane(base.copy(pwmCalibration = PwmCalibration(bad, bad, bad)).sanitized())
        }
        assertSane(base.copy(emptyVoltage = 200f, fullVoltage = 100f).sanitized())            // invertidas
        assertSane(base.copy(lowBatteryCriticalPercent = 80f, lowBatteryWarnPercent = 20f).sanitized())
        assertSane(base.copy(pwmStops = listOf(ColorStop(Float.NaN, Rgb.RED), ColorStop(Float.NaN, Rgb.RED))).sanitized())
        assertSane(base.copy(pwmStops = emptyList()).sanitized())
        assertSane(base.copy(pwmStops = listOf(ColorStop(0.5f, Rgb.RED), ColorStop(0.5f, Rgb.GREEN))).sanitized())   // duplicados
    }

    @Test fun validationIssuesFlagsTheDocumentedProblems() {
        val ok = WheelProfile.begodeA2()
        assertTrue(ok.validationIssues().isEmpty())
        assertTrue(ok.copy(emptyVoltage = 80f, fullVoltage = 70f).validationIssues().isNotEmpty())
        assertTrue(ok.copy(lowBatteryCriticalPercent = 30f).validationIssues().isNotEmpty())
        assertTrue(ok.copy(maxSpeedKmh = 1f).validationIssues().isNotEmpty())
        assertTrue(ok.copy(pwmStops = listOf(ColorStop(0f, Rgb.GREEN))).validationIssues().isNotEmpty())
        assertTrue(ok.copy(voltageScale = Float.NaN).validationIssues().isNotEmpty())
        assertTrue(ok.copy(voltageScale = 10f).validationIssues().isNotEmpty())
        assertTrue(ok.copy(pwmCalibration = PwmCalibration(1f, 84f, 0.9f)).validationIssues().isNotEmpty())
    }

    @Test fun batteryPercentIsBoundedForSanitizedProfilesAndFiniteVoltages() {
        val rnd = Random(5)
        repeat(20_000) {
            val s = rndProfile(rnd).sanitized().let { p -> p.copy(batteryCurve = p.batteryCurve.filter { c -> kotlin.math.abs(c.percent) < 1e6f && kotlin.math.abs(c.voltage) < 1e6f }) }
            val v = if (rnd.nextBoolean()) rnd.nextFloat() * 600f else specials[rnd.nextInt(specials.size)].takeIf { it.isFinite() } ?: 0f
            val pct = s.batteryPercentFor(v)
            assertTrue(pct.isFinite(), "pct=$pct curve=${s.batteryCurve} v=$v")
        }
    }
}
