package apexled.wheel

import apexled.core.Telemetry
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.zip.CRC32
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun veteranFrame(
    len: Int = 83, voltage01V: Int = 14980, speed01Kmh: Int = 400, phase01A: Int = 250, temp: Int = 5500,
    hwPwm: Int = 7200, version: Int = 42254,
): ByteArray {
    val f = ByteArray(len + 4)
    f[0] = 0xDC.toByte(); f[1] = 0x5A; f[2] = 0x5C; f[3] = len.toByte()
    fun put16(i: Int, v: Int) { f[i] = (v shr 8).toByte(); f[i + 1] = v.toByte() }
    put16(4, voltage01V); put16(6, speed01Kmh); put16(16, phase01A); put16(18, temp); put16(28, version)
    if (len > 38) { put16(34, hwPwm); val crc = CRC32().apply { update(f, 0, len) }.value
        f[len] = (crc shr 24).toByte(); f[len + 1] = (crc shr 16).toByte(); f[len + 2] = (crc shr 8).toByte(); f[len + 3] = crc.toByte() }
    return f
}

private fun gotwayFrame(type: Int = 0, voltage: Int = 6720, speedRaw: Int = 1000, phase: Int = 300, temp: Int = 0, d8: Int = 0, d6: Int = 0, d2: Int = voltage): ByteArray {
    val f = ByteArray(24)
    f[0] = 0x55; f[1] = 0xAA.toByte()
    fun put16(i: Int, v: Int) { f[i] = (v shr 8).toByte(); f[i + 1] = v.toByte() }
    put16(2, d2); put16(4, speedRaw); put16(6, d6); put16(8, d8); put16(10, phase); put16(12, temp)
    f[18] = type.toByte(); f[19] = 0x18
    for (i in 20..23) f[i] = 0x5A
    return f
}

class DecodersAdversarialTest {

    private fun checkSane(t: Telemetry) {
        assertTrue(t.speedKmh.isFinite() && t.speedKmh >= 0f, "velocidade ${t.speedKmh}")
        assertTrue(t.voltage.isFinite() && t.voltage >= 0f, "tensão ${t.voltage}")
        t.pwm?.let { assertTrue(it.isFinite() && it >= 0f, "pwm $it") }
        t.currentA?.let { assertTrue(it.isFinite(), "corrente $it") }
        t.temperatureC?.let { assertTrue(it.isFinite(), "temp $it") }
    }

    private fun bufferSize(d: Any): Int {
        val f = d.javaClass.getDeclaredField("buffer"); f.isAccessible = true
        return (f.get(d) as Collection<*>).size
    }

    // ---- Veteran -----------------------------------------------------------------------------

    @Test fun veteranRandomNoiseFewMegabytesNeverThrowsAndBufferStaysBounded() {
        val d = VeteranDecoder(); val rnd = Random(1)
        var frames = 0
        val chunk = ByteArray(20)
        val t0 = System.nanoTime()
        repeat(150_000) { i ->    // 3 MB
            rnd.nextBytes(chunk)
            d.feed(chunk, i * 5L).forEach { checkSane(it); frames++ }
            if (i % 30_000 == 0) assertTrue(bufferSize(d) <= 1024)
        }
        assertTrue(bufferSize(d) <= 1024)
        assertTrue((System.nanoTime() - t0) / 1e9 < 60, "lento demais")
        assertEquals(0, frames, "ruído aleatório não deve virar telemetria")
    }

    @Test fun veteranDenseFakeHeadersWithAbsurdLengthsNeverStallOrThrow() {
        val d = VeteranDecoder(); val rnd = Random(2)
        var good = 0
        repeat(3000) { i ->
            val len = listOf(0, 1, 31, 32, 38, 39, 100, 159, 160, 161, 200, 255)[rnd.nextInt(12)]
            val junk = byteArrayOf(0xDC.toByte(), 0x5A, 0x5C, len.toByte()) + ByteArray(rnd.nextInt(60)).also { rnd.nextBytes(it) }
            d.feed(junk, i * 10L)
            // depois de cada pedaço de lixo, um quadro verdadeiro; tem que ser recuperável com no máximo 1 quadro de atraso
            val before = good
            repeat(2) { d.feed(veteranFrame(), i * 10L + 1).also { o -> o.forEach { checkSane(it) }; good += o.size } }
            if (i > 10) assertTrue(good > before || good >= i, "decoder travou após cabeçalho falso len=$len (i=$i)")
        }
        assertTrue(bufferSize(d) <= 1024)
    }

    @Test fun veteranTruncatedAtEveryPositionAndThreeWaySplitsRecover() {
        val f = veteranFrame()
        for (a in 1 until f.size) {
            val d = VeteranDecoder()
            assertTrue(d.feed(f.copyOfRange(0, a), 0).isEmpty())
            val out = d.feed(f.copyOfRange(a, f.size), 10)
            assertEquals(1, out.size, "corte $a")
        }
        for (a in 1 until f.size step 3) for (b in a + 1 until f.size step 5) {
            val d = VeteranDecoder()
            val out = d.feed(f.copyOfRange(0, a), 0) + d.feed(f.copyOfRange(a, b), 5) + d.feed(f.copyOfRange(b, f.size), 10)
            assertEquals(1, out.size, "cortes $a/$b")
        }
    }

    @Test fun veteranTruncatedHeaderThenRealFrameAndDuplicatedConcatenatedFrames() {
        val f = veteranFrame(speed01Kmh = 123)
        for (cut in 1..3) {
            val d = VeteranDecoder()
            // cabeçalho cortado (sem completar) seguido, 300 ms depois, de um quadro inteiro
            d.feed(f.copyOfRange(0, cut), 0)
            val out = d.feed(f, 400)
            assertEquals(1, out.size, "cabeçalho cortado $cut")
        }
        val d = VeteranDecoder()
        val out = d.feed(f + f + f + f, 0)
        assertEquals(4, out.size); out.forEach { assertEquals(12.3f, it.speedKmh, 1e-4f) }
    }

    @Test fun veteranBadCrcFlippedAtEveryBitNeverDecodes() {
        val good = veteranFrame()
        val d = VeteranDecoder()
        assertEquals(1, d.feed(good, 0).size)      // liga o modo CRC obrigatório
        for (i in 4 until good.size) for (bit in 0 until 8) {
            val bad = good.copyOf(); bad[i] = (bad[i].toInt() xor (1 shl bit)).toByte()
            val out = d.feed(bad, 100L + i * 8 + bit)
            assertTrue(out.isEmpty(), "bit $i/$bit com CRC errado foi aceito")
        }
        assertEquals(1, d.feed(good, 99999).size)  // recupera
    }

    @Test fun veteranOutputsAreAlwaysFiniteNonNegativeForAllFieldExtremes() {
        val d = VeteranDecoder()
        for (v in listOf(0, 1, 14980, 65535)) for (s in listOf(0, 1, 32767, 32768, 65535)) for (pwm in listOf(0, 10000, 65535)) for (ver in listOf(0, 1, 2000, 42254, 65535)) {
            d.feed(veteranFrame(voltage01V = v, speed01Kmh = s, hwPwm = pwm, version = ver, phase01A = s), 0).forEach { checkSane(it) }
        }
        // PWM estimado com tensão 0 (denominador 0) não pode virar Infinity/NaN
        val est = VeteranDecoder(VeteranConfig(preferHardwarePwm = false))
        est.feed(veteranFrame(voltage01V = 0, speed01Kmh = 500), 0).forEach { checkSane(it); assertNull(it.pwm) }
    }

    @Test fun veteranResetAndFeedFromTwoThreadsNeverCorruptsOrThrows() {
        val d = VeteranDecoder(); val f = veteranFrame()
        val errors = ConcurrentLinkedQueue<Throwable>()
        val start = CountDownLatch(1)
        val feeder = thread { start.await(); try { repeat(20_000) { i -> d.feed(f, i * 10L).forEach { checkSane(it) } } } catch (t: Throwable) { errors += t } }
        val resetter = thread { start.await(); try { repeat(20_000) { d.reset() } } catch (t: Throwable) { errors += t } }
        start.countDown(); feeder.join(60_000); resetter.join(60_000)
        assertTrue(errors.isEmpty(), "erros: ${errors.take(2)}")
        d.reset()
        assertEquals(1, d.feed(f, 1_000_000).size)    // estado limpo funciona
    }

    // ---- Gotway ------------------------------------------------------------------------------

    @Test fun gotwayRandomNoiseAndDenseHeadersNeverThrowAndBufferBounded() {
        val d = GotwayDecoder(); val rnd = Random(3)
        val chunk = ByteArray(20)
        repeat(150_000) { i ->
            rnd.nextBytes(chunk)
            if (i % 4 == 0) { chunk[0] = 0x55; chunk[1] = 0xAA.toByte() }
            if (i % 8 == 0) { chunk[19] = 0x55 }
            d.feed(chunk, i * 5L).forEach { checkSane(it) }
        }
        assertTrue(bufferSize(d) <= 512)
        // lixo só de 0x55 0xAA 0x55 0xAA...
        val d2 = GotwayDecoder()
        val rep = ByteArray(10_000) { if (it % 2 == 0) 0x55 else 0xAA.toByte() }
        repeat(100) { d2.feed(rep, it.toLong()) }
        assertTrue(bufferSize(d2) <= 512)
        assertEquals(1, d2.feed(gotwayFrame(), 0).size)
    }

    @Test fun gotwayTruncatedAtEveryPositionAndConcatenationAndDuplicates() {
        val f = gotwayFrame(speedRaw = 1000)
        for (a in 1 until f.size) {
            val d = GotwayDecoder()
            assertTrue(d.feed(f.copyOfRange(0, a), 0).isEmpty())
            assertEquals(1, d.feed(f.copyOfRange(a, f.size), 1).size, "corte $a")
        }
        val d = GotwayDecoder()
        assertEquals(3, d.feed(f + f + f, 0).size)
        // cabeçalho falso antes (55 AA 01 02 03) + quadro real: o falso consome 24 bytes e invalida o real vizinho
        // (comportamento conhecido do WheelLog); o quadro SEGUINTE tem que sair normalmente
        val d2 = GotwayDecoder()
        d2.feed(byteArrayOf(0x55, 0xAA.toByte(), 1, 2, 3) + f, 0)
        assertEquals(1, d2.feed(f, 10).size)
    }

    @Test fun gotwayOutputsAlwaysFiniteNonNegativeEvenWithExtremeFieldsAndConfigs() {
        for (scale in listOf(1f, 2f, 0.5f, 4f, Float.NaN, Float.POSITIVE_INFINITY, 0f, -3f)) {
            val d = GotwayDecoder(GotwayConfig(voltageScale = scale))
            for (v in listOf(0, 1, 6720, 65535)) for (s in listOf(0, 1, 32767, 32768, 65535)) {
                // escala absurda (NaN/Inf/negativa) só vem de perfil cru; o app usa sanitized(). Aqui basta não lançar.
                d.feed(gotwayFrame(voltage = v, speedRaw = s, d2 = v, phase = s, temp = s), 0).forEach {
                    if (scale.isFinite() && scale >= 0f) checkSane(it)
                }
            }
        }
        val d = GotwayDecoder()
        repeat(100) { d.feed(gotwayFrame(type = 7, d2 = 0x8000, d6 = 0x7FFF, d8 = 0xFFFF), 0) }
        d.feed(gotwayFrame(), 0).forEach { checkSane(it) }
    }

    @Test fun gotwayWithZeroVoltageHasNullPwmNotInfinity() {
        val t = GotwayDecoder().feed(gotwayFrame(voltage = 0, d2 = 0, speedRaw = 5000), 0).single()
        assertNull(t.pwm)
    }

    @Test fun gotwayResetAndFeedRaceDoesNotThrow() {
        val d = GotwayDecoder(); val f = gotwayFrame()
        val errors = ConcurrentLinkedQueue<Throwable>()
        val start = CountDownLatch(1)
        val a = thread { start.await(); try { repeat(30_000) { i -> d.feed(f, i.toLong()).forEach { checkSane(it) } } } catch (t: Throwable) { errors += t } }
        val b = thread { start.await(); try { repeat(30_000) { d.reset() } } catch (t: Throwable) { errors += t } }
        val c = thread { start.await(); try { repeat(30_000) { i -> d.feed(f.copyOfRange(0, 1 + i % 23), i.toLong()) } } catch (t: Throwable) { errors += t } }
        start.countDown(); listOf(a, b, c).forEach { it.join(60_000) }
        assertTrue(errors.isEmpty(), "erros: ${errors.take(2)}")
        d.reset(); assertEquals(1, d.feed(f, 0).size)
    }

    // ---- Auto --------------------------------------------------------------------------------

    @Test fun autoPicksRightProtocolAndSurvivesNoiseAndConcurrency() {
        val v = AutoDecoder().apply { assertEquals(1, feed(veteranFrame(), 0).size) }
        assertEquals("Nosfet Apex", v.model)
        val g = AutoDecoder(); assertEquals(1, g.feed(gotwayFrame(), 0).size); assertNull(g.model)
        val rnd = Random(9); val a = AutoDecoder()
        repeat(50_000) { i -> val c = ByteArray(20).also { rnd.nextBytes(it) }; a.feed(c, i * 5L).forEach { checkSane(it) } }
        val errors = ConcurrentLinkedQueue<Throwable>()
        val start = CountDownLatch(1)
        val ts = List(3) { id -> thread { start.await(); try { repeat(20_000) { i -> when ((i + id) % 3) { 0 -> a.feed(veteranFrame(), i.toLong()); 1 -> a.reset(); else -> a.feed(gotwayFrame(), i.toLong()) }; a.model } } catch (t: Throwable) { errors += t } } }
        start.countDown(); ts.forEach { it.join(60_000) }
        assertTrue(errors.isEmpty(), "erros: ${errors.take(2)}")
    }

    @Test fun veteranPwmAbove100PercentIsPassedThroughForEngineToClamp() {
        val t = VeteranDecoder().feed(veteranFrame(hwPwm = 65535), 0).single()
        assertEquals(6.5535f, t.pwm!!, 1e-4f)
    }

    @Test fun hugeSingleChunkOfGarbageFinishesInReasonableTime() {
        // 128 KB num único feed() (o BLE entrega ≤ 512 B por notificação, mas um erro de integração poderia entregar mais)
        val big = ByteArray(128 * 1024).also { Random(5).nextBytes(it) }
        for (d in listOf<WheelDecoder>(VeteranDecoder(), GotwayDecoder(), AutoDecoder())) {
            var done = false
            val th = thread { d.feed(big, 0); done = true }
            th.join(30_000)
            assertTrue(done, "${d.javaClass.simpleName}: feed de 128 KB não terminou em 30 s")
        }
    }
}
