package apexled.data

import apexled.data.ble.GattErrors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Auditoria, achado 2: broadcasts forjados ou absurdos não podem virar telemetria. */
class BridgeFilterTest {
    private fun eval(
        f: BridgeFilter, from: String? = "com.cooper.wheellog", hasPwm: Boolean = true, hasVoltage: Boolean = true,
        speed: Int = 3000, pwm: Double = 0.5, voltage: Int = 12000, now: Long = 0,
    ) = f.evaluate(from, hasPwm, hasVoltage, speed, pwm, voltage, 100, 80, 3000, now)

    @Test fun acceptsGenuineWheelLogOnAndroid14() {
        val r = eval(BridgeFilter(34))
        assertIs<BridgeFilter.Result.Accepted>(r)
        assertEquals(true, r.senderVerified)
        assertEquals(30f, r.telemetry.speedKmh, 0.001f)
    }

    @Test fun rejectsOtherPackagesAndUnknownSenderOnAndroid14() {
        assertIs<BridgeFilter.Result.Rejected>(eval(BridgeFilter(34), from = "com.evil.app"))
        assertIs<BridgeFilter.Result.Rejected>(eval(BridgeFilter(34), from = null))
        assertIs<BridgeFilter.Result.Rejected>(eval(BridgeFilter(35), from = "com.cooper.wheellogger"))   // prefixo sem ponto
    }

    @Test fun acceptsWheelLogForksWithDottedSuffix() {
        assertIs<BridgeFilter.Result.Accepted>(eval(BridgeFilter(34), from = "com.cooper.wheellog.debug"))
    }

    @Test fun oldAndroidAcceptsButFlagsSenderAsUnverified() {
        val r = eval(BridgeFilter(33), from = null)
        assertIs<BridgeFilter.Result.Accepted>(r)
        assertEquals(false, r.senderVerified)
    }

    @Test fun rejectsMinimalForgedBroadcastWithoutRequiredExtras() {
        assertIs<BridgeFilter.Result.Rejected>(eval(BridgeFilter(33), hasPwm = false))
        assertIs<BridgeFilter.Result.Rejected>(eval(BridgeFilter(33), hasVoltage = false))
    }

    @Test fun rejectsImpossibleValues() {
        val f = BridgeFilter(33)
        assertIs<BridgeFilter.Result.Rejected>(eval(f, voltage = 0))
        assertIs<BridgeFilter.Result.Rejected>(eval(f, voltage = 999_999))
        assertIs<BridgeFilter.Result.Rejected>(eval(f, speed = 90_000))
        assertIs<BridgeFilter.Result.Rejected>(eval(f, pwm = Double.NaN))
        assertIs<BridgeFilter.Result.Rejected>(eval(f, pwm = Double.POSITIVE_INFINITY))
        assertIs<BridgeFilter.Result.Rejected>(eval(f, pwm = 9.0))
    }

    @Test fun rejectsImpossibleSpeedJumpButAllowsNormalAcceleration() {
        val f = BridgeFilter(33)
        assertIs<BridgeFilter.Result.Accepted>(eval(f, speed = 1000, now = 0))
        assertIs<BridgeFilter.Result.Accepted>(eval(f, speed = 1500, now = 100))        // +5 km/h em 100 ms: ok
        assertIs<BridgeFilter.Result.Rejected>(eval(f, speed = 12000, now = 200))       // +105 km/h em 100 ms: impossível
        assertIs<BridgeFilter.Result.Accepted>(eval(f, speed = 1600, now = 300))        // o salto rejeitado não contamina o estado
    }

    @Test fun gattErrorsAreHumanReadable() {
        assertTrue(GattErrors.describe(133).contains("Bluetooth"))
        assertTrue(GattErrors.describe(8).contains("fora de alcance"))
        assertTrue(GattErrors.describe(99999).contains("99999"))
    }
}
