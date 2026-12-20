package apexled.wheel

import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertTrue

private fun gotwayFrameKb(type: Int, voltage: Int = 6720, speedRaw: Int = 0, d8: Int = 0): ByteArray {
    val f = ByteArray(24)
    f[0] = 0x55; f[1] = 0xAA.toByte()
    fun put16(i: Int, v: Int) { f[i] = (v shr 8).toByte(); f[i + 1] = v.toByte() }
    put16(2, voltage); put16(4, speedRaw); put16(8, d8)
    f[18] = type.toByte(); f[19] = 0x18
    for (i in 20..23) f[i] = 0x5A
    return f
}

/** Bugs reais do Gotway: o PWM de hardware fica "preso" no último valor. Remova o @Ignore para reproduzir. */
class DecodersRegressionAdversarialTest {


    @Test fun gotwayHardwarePwmMustExpireWhenFrame07StopsArriving() {
        val d = GotwayDecoder()
        d.feed(gotwayFrameKb(type = 7, d8 = 10), 0)            // 10 % de PWM
        // 60 s depois, só frames 0x00 a ~70 km/h (raw = 70*100/3.6 ≈ 1944) — o PWM real seria alto
        val t = d.feed(gotwayFrameKb(type = 0, speedRaw = 1944), 60_000).single()
        assertTrue(t.pwmEstimated || t.pwm!! > 0.5f, "PWM congelado em ${t.pwm} (estimated=${t.pwmEstimated}) a ${t.speedKmh} km/h")
    }


    @Test fun gotwayHardwarePwmMustFollowZero() {
        val d = GotwayDecoder()
        d.feed(gotwayFrameKb(type = 7, d8 = 90), 0)
        d.feed(gotwayFrameKb(type = 7, d8 = 0), 100)
        val t = d.feed(gotwayFrameKb(type = 0, speedRaw = 0), 200).single()
        assertTrue(t.pwm!! < 0.05f, "PWM preso em ${t.pwm}")
    }


    @Test fun singleHugeChunkMustNotBeQuadratic() {
        val big = ByteArray(512 * 1024).also { kotlin.random.Random(5).nextBytes(it) }
        val t0 = System.nanoTime()
        VeteranDecoder().feed(big, 0)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_000, "feed de 512 KB demorou ${(System.nanoTime() - t0) / 1_000_000} ms")
    }
}
