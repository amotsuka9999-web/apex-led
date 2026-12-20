package apexled.app

import apexled.app.alerts.AlertTracker
import apexled.app.alerts.AppAlert
import apexled.core.WheelHealth
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlertTrackerAdversarialTest {
    @Test fun noAlertEverWhenSafetyIsNotDriving_forAnyInput() {
        val rnd = Random(3)
        val t = AlertTracker()
        repeat(20_000) {
            val set = t.update(rnd.nextLong(), false, rnd.nextBoolean(), WheelHealth.entries[rnd.nextInt(5)], rnd.nextBoolean())
            assertTrue(set.isEmpty())
        }
    }

    @Test fun graceIsExactlyTwoSecondsAndFlappingRestartsTheClock() {
        val t = AlertTracker()
        assertTrue(t.update(1000, true, true, WheelHealth.OK, false).isEmpty())
        assertTrue(t.update(2999, true, true, WheelHealth.OK, false).isEmpty())
        assertEquals(setOf(AppAlert.LED_LINK_LOST), t.update(3000, true, true, WheelHealth.OK, false))
        // recupera: alerta some; volta a falhar: relógio recomeça
        assertTrue(t.update(3100, true, false, WheelHealth.OK, false).isEmpty())
        assertTrue(t.update(3200, true, true, WheelHealth.OK, false).isEmpty())
        assertTrue(t.update(5199, true, true, WheelHealth.OK, false).isEmpty())
        assertEquals(setOf(AppAlert.LED_LINK_LOST), t.update(5200, true, true, WheelHealth.OK, false))
    }

    @Test fun leavingDrivingClearsTimerSoNoInstantAlertOnTakeover() {
        val t = AlertTracker()
        t.update(0, true, true, WheelHealth.OK, false)
        assertTrue(t.update(100_000, false, true, WheelHealth.OK, false).isEmpty())
        assertTrue(t.update(100_100, true, true, WheelHealth.OK, false).isEmpty(), "ao reassumir, a tolerância recomeça")
    }

    @Test fun wheelAndMarginAlertsMapExactly() {
        val t = AlertTracker()
        assertEquals(setOf(AppAlert.WHEEL_FAILED), t.update(0, true, false, WheelHealth.FAILED, false))
        assertEquals(setOf(AppAlert.WHEEL_NO_DATA), t.update(1, true, false, WheelHealth.NO_DATA, false))
        assertEquals(setOf(AppAlert.MARGIN_EXHAUSTED), t.update(2, true, false, WheelHealth.OK, true))
        assertTrue(t.update(3, true, false, WheelHealth.OFF, false).isEmpty())
        assertTrue(t.update(4, true, false, WheelHealth.CONNECTING, false).isEmpty())
        assertEquals(setOf(AppAlert.WHEEL_FAILED, AppAlert.MARGIN_EXHAUSTED), t.update(5, true, false, WheelHealth.FAILED, true))
    }

    @Test fun clockGoingBackwardsOrOverflowingNeverCrashesNorFalseAlarms() {
        val t = AlertTracker()
        t.update(10_000, true, true, WheelHealth.OK, false)
        assertTrue(t.update(5_000, true, true, WheelHealth.OK, false).isEmpty())        // relógio voltou
        t.update(Long.MAX_VALUE, true, true, WheelHealth.OK, false)                       // não lança
        t.update(Long.MIN_VALUE, true, true, WheelHealth.OK, false)
    }
}
