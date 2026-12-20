package apexled.core

import kotlin.test.Test
import kotlin.test.assertEquals

class WheelHealthTest {
    private fun t(ts: Long) = Telemetry(ts, 10f, 0.2f, 60f, 1f, 50f, 30f)

    @Test fun connectedWithFreshDataIsOk() =
        assertEquals(WheelHealth.OK, wheelHealth(SourceStatus.Connected("x"), t(1000), 2000, 1500))

    @Test fun connectedButSilentIsNoDataNotOk() {
        assertEquals(WheelHealth.NO_DATA, wheelHealth(SourceStatus.Connected("x"), t(0), 5000, 1500))
        assertEquals(WheelHealth.NO_DATA, wheelHealth(SourceStatus.Connected("x"), null, 5000, 1500))
    }

    @Test fun otherStatesMapDirectly() {
        assertEquals(WheelHealth.OFF, wheelHealth(SourceStatus.Idle, null, 0, 1500))
        assertEquals(WheelHealth.CONNECTING, wheelHealth(SourceStatus.Connecting("x"), null, 0, 1500))
        assertEquals(WheelHealth.FAILED, wheelHealth(SourceStatus.Failed("x"), null, 0, 1500))
    }
}
