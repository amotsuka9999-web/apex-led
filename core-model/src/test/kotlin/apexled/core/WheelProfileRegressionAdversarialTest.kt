package apexled.core

import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WheelProfileRegressionAdversarialTest {
    private val base = WheelProfile.begodeA2()


    @Test fun validationIssuesMustFlagNanAndInfinity() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY)) {
            assertTrue(base.copy(maxSpeedKmh = bad).validationIssues().isNotEmpty(), "maxSpeed=$bad")
            assertTrue(base.copy(fullVoltage = bad).validationIssues().isNotEmpty(), "fullVoltage=$bad")
            assertTrue(base.copy(pwmCalibration = PwmCalibration(bad, 84f, 0.9f)).validationIssues().isNotEmpty(), "rotationSpeed=$bad")
            assertTrue(base.copy(lowBatteryWarnPercent = bad).validationIssues().isNotEmpty(), "warn=$bad")
        }
    }


    @Test fun sanitizedMustClampBatteryCurve() {
        val p = base.copy(batteryCurve = listOf(BatteryPoint(60f, Float.MAX_VALUE), BatteryPoint(1e9f, -Float.MAX_VALUE))).sanitized()
        assertTrue(p.batteryPercentFor(100f).isFinite(), "percentual=${p.batteryPercentFor(100f)}")
    }


    @Test fun batteryPercentForNanVoltageMustNotThrow() {
        val p = base.copy(batteryCurve = listOf(BatteryPoint(50f, 0f), BatteryPoint(67f, 100f)))
        p.batteryPercentFor(Float.NaN)
    }


    @Test fun sanitizedMustBeIdempotentForNominalVoltage() {
        val s = base.copy(fullVoltage = 10f, nominalVoltage = Float.NaN, emptyVoltage = 5f).sanitized()
        assertEquals(s, s.sanitized())
    }
}
