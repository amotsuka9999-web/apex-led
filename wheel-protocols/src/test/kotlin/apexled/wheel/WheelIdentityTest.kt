package apexled.wheel

import apexled.wheel.WheelIdentity.Brand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WheelIdentityTest {
    private fun id(n: String?, svc: Boolean = false, led: Boolean = false) = WheelIdentity.identify(n, svc, led)

    @Test fun brandsByName() {
        assertEquals(Brand.BEGODE, id("GotWay_4211"))
        assertEquals(Brand.BEGODE, id("Begode A2"))
        assertEquals(Brand.LEAPERKIM, id("LK7821"))
        assertEquals(Brand.LEAPERKIM, id("Sherman S"))
        assertEquals(Brand.NOSFET, id("Nosfet Aero"))
        assertEquals(Brand.NOSFET, id("APEX-01"))
        assertEquals(Brand.KINGSONG, id("KS-S18-0205"))
        assertEquals(Brand.INMOTION, id("V11-123456"))
        assertEquals(Brand.INMOTION, id("V12HS 8899"))
        assertEquals(Brand.INMOTION, id("V5F"))
    }

    @Test fun notWheels() {
        assertNull(id("SP621E"))
        assertNull(id("Galaxy Buds2"))
        assertNull(id("Vivo X100"))      // "V" seguido de letra que não é modelo Inmotion
        assertNull(id(null))
        assertNull(id("Desconhecido", svc = true, led = true))
    }

    @Test fun unnamedWithWheelServiceIsPossible() {
        assertEquals(Brand.UNKNOWN, id(null, svc = true))
        assertEquals(Brand.UNKNOWN, id("HMSoft", svc = true))
    }
}
