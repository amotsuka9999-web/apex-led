package apexled.app

import apexled.app.alerts.AlertTracker
import apexled.app.alerts.AppAlert
import apexled.core.WheelHealth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlertTrackerTest {
    @Test fun nothingWhenSafetyIsNotDriving() {
        val t = AlertTracker()
        assertTrue(t.update(0, false, ledProblem = true, WheelHealth.FAILED, flashing = true).isEmpty())
    }

    @Test fun ledLossAlertsOnlyAfterGracePeriod() {
        val t = AlertTracker(ledGraceMs = 2000)
        assertTrue(t.update(0, true, true, WheelHealth.OK, false).isEmpty())
        assertTrue(t.update(1999, true, true, WheelHealth.OK, false).isEmpty())
        assertEquals(setOf(AppAlert.LED_LINK_LOST), t.update(2000, true, true, WheelHealth.OK, false))
        assertTrue(t.update(2100, true, false, WheelHealth.OK, false).isEmpty())          // voltou: alerta some
        assertTrue(t.update(2200, true, true, WheelHealth.OK, false).isEmpty())           // nova queda: contagem recomeça
    }

    @Test fun wheelProblemsAndMarginAreReportedImmediately() {
        val t = AlertTracker()
        assertEquals(setOf(AppAlert.WHEEL_NO_DATA), t.update(0, true, false, WheelHealth.NO_DATA, false))
        assertEquals(setOf(AppAlert.WHEEL_FAILED), t.update(1, true, false, WheelHealth.FAILED, false))
        assertEquals(setOf(AppAlert.MARGIN_EXHAUSTED), t.update(2, true, false, WheelHealth.OK, true))
    }
}
