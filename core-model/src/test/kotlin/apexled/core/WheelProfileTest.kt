package apexled.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WheelProfileTest {
    private val a2 = WheelProfile.begodeA2()

    @Test fun voltagePlausibilityCatchesWrongScaleAndGarbage() {
        assertTrue(a2.voltagePlausible(62f))
        assertTrue(a2.voltagePlausible(a2.fullVoltage))
        assertFalse(a2.voltagePlausible(33f))            // metade da tensão: escala errada
        assertFalse(a2.voltagePlausible(0f))
        assertFalse(a2.voltagePlausible(-5f))
        assertFalse(a2.voltagePlausible(Float.NaN))
        assertFalse(a2.voltagePlausible(Float.POSITIVE_INFINITY))
        assertFalse(a2.voltagePlausible(120f))
        assertTrue(WheelProfile.nosfetApex().voltagePlausible(125.8f))
    }

    @Test fun sanitizedRepairsNonFiniteAndInvertedValues() {
        val bad = a2.copy(
            maxSpeedKmh = Float.NaN, fullVoltage = Float.POSITIVE_INFINITY, emptyVoltage = 70f,
            lowBatteryWarnPercent = 3f, lowBatteryCriticalPercent = 50f, flashAbovePwm = -2f, voltageScale = 0f,
            pwmCalibration = PwmCalibration(Float.NaN, -1f, 99f), name = "  ",
            pwmStops = listOf(ColorStop(Float.NaN, Rgb.RED)),
        )
        val s = bad.sanitized()
        assertTrue(s.maxSpeedKmh.isFinite() && s.maxSpeedKmh >= 5f)
        assertTrue(s.fullVoltage.isFinite() && s.emptyVoltage < s.fullVoltage)
        assertTrue(s.lowBatteryCriticalPercent < s.lowBatteryWarnPercent)
        assertTrue(s.flashAbovePwm in 0.3f..1f)
        assertTrue(s.voltageScale in 0.5f..4f)
        assertTrue(s.pwmCalibration.rotationSpeedKmh.isFinite() && s.pwmCalibration.rotationVoltage > 0f)
        assertTrue(s.pwmStops.size >= 2)
        assertTrue(s.name.isNotBlank())
    }

    @Test fun sanitizedKeepsGoodProfilesUnchanged() {
        assertEquals(a2, a2.sanitized())
        assertEquals(WheelProfile.nosfetApex(), WheelProfile.nosfetApex().sanitized())
    }

    @Test fun batteryPercentIsMonotonicAndBounded() {
        var last = -1f
        var v = 40f
        while (v < 80f) {
            val p = a2.batteryPercentFor(v)
            assertTrue(p in 0f..100f); assertTrue(p >= last); last = p; v += 0.5f
        }
    }
}
