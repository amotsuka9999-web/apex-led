package apexled.data

import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertTrue

/** Bugs reais do filtro da ponte WheelLog. Remova o @Ignore para reproduzir. */
class BridgeFilterRegressionAdversarialTest {
    private fun eval(f: BridgeFilter, from: String?, speed: Int = 3000) =
        f.evaluate(from, true, true, speed, 0.5, 12000, 100, 80, 3000, 0)


    @Test fun lookalikeSubpackageMustBeRejectedOnAndroid14() {
        assertTrue(eval(BridgeFilter(34), "com.cooper.wheellog.evil") is BridgeFilter.Result.Rejected)
    }


    @Test fun intMinSpeedMustBeRejected() {
        assertTrue(eval(BridgeFilter(34), "com.cooper.wheellog", Int.MIN_VALUE) is BridgeFilter.Result.Rejected)
    }
}
