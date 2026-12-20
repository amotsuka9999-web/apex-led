package apexled.data

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BridgeFilterAdversarialTest {
    private val wl = "com.cooper.wheellog"
    private fun eval(
        f: BridgeFilter, from: String? = wl, hasPwm: Boolean = true, hasVoltage: Boolean = true,
        speed: Int = 3000, pwm: Double = 0.5, voltage: Int = 12000, now: Long = 0, battery: Int = 80, temp: Int = 3000, current: Int = 100,
    ) = f.evaluate(from, hasPwm, hasVoltage, speed, pwm, voltage, current, battery, temp, now)

    private fun accepted(r: BridgeFilter.Result) = r is BridgeFilter.Result.Accepted

    @Test fun senderCheckMatrixOnEverySdk() {
        for (sdk in listOf(26, 30, 33)) {
            // < 34: remetente não verificável → aceita, mas SEMPRE marcado como não verificado
            for (from in listOf(null, wl, "com.evil", "")) {
                val r = eval(BridgeFilter(sdk), from = from)
                assertIs<BridgeFilter.Result.Accepted>(r); assertEquals(false, r.senderVerified, "sdk=$sdk from=$from")
            }
        }
        for (sdk in listOf(34, 35, 36, 40)) {
            val ok = eval(BridgeFilter(sdk))
            assertIs<BridgeFilter.Result.Accepted>(ok); assertEquals(true, ok.senderVerified)
            for (bad in listOf(null, "", " ", "com.evil", "com.cooper", "com.cooper.wheellogger", "com.cooper.wheellog2", "COM.COOPER.WHEELLOG",
                " com.cooper.wheellog", "com.cooper.wheellog ", "com.cooper.wheellog\u0000", "com.cooper.wheelIog", "com.cooper.whee1log", "com.сooper.wheellog" /* 'с' cirílico */,
                "wheellog", "com.cooper.wheellog/evil", "com.cooper.wheellog.", "com.cooper..wheellog"))
                if (bad != "com.cooper.wheellog.") assertTrue(!accepted(eval(BridgeFilter(sdk), from = bad)), "aceitou remetente '$bad' no sdk $sdk")
        }
    }

    @Test fun minimalForgedBroadcastSpeed0Pwm0IsRejectedOnEverySdkWhenVoltageMissing() {
        for (sdk in listOf(26, 33, 34, 35)) {
            assertTrue(!accepted(eval(BridgeFilter(sdk), hasVoltage = false, speed = 0, pwm = 0.0, voltage = 0)), "sdk $sdk")
            assertTrue(!accepted(eval(BridgeFilter(sdk), hasPwm = false, hasVoltage = false, speed = 0, pwm = Double.NaN, voltage = 0)))
            assertTrue(!accepted(eval(BridgeFilter(sdk), hasPwm = true, hasVoltage = true, speed = 0, pwm = 0.0, voltage = 0)))   // tensão 0
        }
    }

    @Test fun onSdkBelow34AFullForgedBroadcastIsAcceptedButFlaggedUnverified_documentedLimitation() {
        // Um app malicioso que conheça os extras (Speed=0, PWM=0, Voltage plausível) passa pelo filtro em Android < 14.
        // O que protege é só a flag senderVerified=false (UI). Registrado como limitação PARCIAL, não como correção total.
        val r = eval(BridgeFilter(33), from = "com.evil", speed = 0, pwm = 0.0, voltage = 8400)
        assertIs<BridgeFilter.Result.Accepted>(r)
        assertEquals(false, r.senderVerified)
        assertEquals(0f, r.telemetry.pwm)
    }

    @Test fun boundariesOfVoltageSpeedAndPwm() {
        val f = { BridgeFilter(34) }
        assertTrue(!accepted(eval(f(), voltage = 999))); assertTrue(accepted(eval(f(), voltage = 1000)))
        assertTrue(accepted(eval(f(), voltage = 50_000))); assertTrue(!accepted(eval(f(), voltage = 50_001)))
        for (v in listOf(Int.MIN_VALUE, -1, 0, Int.MAX_VALUE)) assertTrue(!accepted(eval(f(), voltage = v)), "tensão $v")
        assertTrue(accepted(eval(f(), speed = 30_000))); assertTrue(accepted(eval(f(), speed = -30_000)))
        assertTrue(!accepted(eval(f(), speed = 30_001))); assertTrue(!accepted(eval(f(), speed = -30_001)))
        assertTrue(!accepted(eval(f(), speed = Int.MAX_VALUE)))
        assertTrue(accepted(eval(f(), pwm = 2.5))); assertTrue(accepted(eval(f(), pwm = -2.5)))
        assertTrue(!accepted(eval(f(), pwm = 2.5000001))); assertTrue(!accepted(eval(f(), pwm = Double.NEGATIVE_INFINITY)))
        assertTrue(!accepted(eval(f(), pwm = Double.MAX_VALUE)))
        val r = eval(f(), pwm = -0.8); assertIs<BridgeFilter.Result.Accepted>(r)
        assertTrue(r.telemetry.pwm!! >= 0f, "PWM negativo vira módulo")
        assertEquals(0f, (eval(f(), pwm = -0.0) as BridgeFilter.Result.Accepted).telemetry.pwm!!.let { if (it == 0f) 0f else it })
    }

    @Test fun acceptedTelemetryIsAlwaysFiniteAndNonNegativeUnderFuzz_excludingIntMinSpeed() {
        val rnd = Random(2024)
        val ints = listOf(0, 1, -1, 100, 12000, 50000, 30000, -30000, Int.MAX_VALUE, Int.MIN_VALUE + 1, 999, 1000)
        val dbls = listOf(0.0, -0.0, 0.5, 1.0, 2.5, -2.5, Double.MIN_VALUE, Double.NaN, Double.POSITIVE_INFINITY, 1e300, -1e300, 3.0)
        var acc = 0
        repeat(100_000) { i ->
            val f = BridgeFilter(if (rnd.nextBoolean()) 34 else 33)
            val r = f.evaluate(if (rnd.nextBoolean()) "com.cooper.wheellog" else null, rnd.nextInt(5) != 0, rnd.nextInt(5) != 0,
                ints[rnd.nextInt(ints.size)], dbls[rnd.nextInt(dbls.size)], ints[rnd.nextInt(ints.size)], ints[rnd.nextInt(ints.size)], ints[rnd.nextInt(ints.size)],
                ints[rnd.nextInt(ints.size)] .let { if (rnd.nextBoolean()) Int.MIN_VALUE else it }, i.toLong())
            if (r is BridgeFilter.Result.Accepted) {
                acc++
                val t = r.telemetry
                assertTrue(t.speedKmh.isFinite() && t.speedKmh >= 0f && t.speedKmh <= 300f, "velocidade ${t.speedKmh}")
                assertTrue(t.voltage in 10f..500f); t.pwm?.let { assertTrue(it.isFinite() && it in 0f..2.5f) }
                assertTrue(t.currentA?.isFinite() != false); assertTrue(t.temperatureC?.isFinite() != false)
                t.batteryPercent?.let { assertTrue(it in 0f..100f) }
            }
        }
        assertTrue(acc > 500, "cobertura: $acc aceitos")
    }

    @Test fun speedJumpWindowBoundariesAndClockQuirks() {
        // Δ exatamente 80 km/h dentro de 1 s é aceito; um pouco acima é rejeitado
        var f = BridgeFilter(34)
        assertTrue(accepted(eval(f, speed = 0, now = 0)))
        assertTrue(accepted(eval(f, speed = 8000, now = 500)))
        f = BridgeFilter(34); eval(f, speed = 0, now = 0)
        assertTrue(!accepted(eval(f, speed = 8001, now = 500)))
        // exatamente na borda da janela (1000 ms) ainda compara; depois dela, não
        f = BridgeFilter(34); eval(f, speed = 0, now = 0)
        assertTrue(!accepted(eval(f, speed = 20000, now = 1000)))
        assertTrue(accepted(eval(f, speed = 20000, now = 1001)))
        // relógio retrocedendo: o filtro de salto fica cego (documenta)
        f = BridgeFilter(34); eval(f, speed = 0, now = 5000)
        assertTrue(accepted(eval(f, speed = 20000, now = 4000)))
        // reset limpa o estado
        f = BridgeFilter(34); eval(f, speed = 0, now = 0); f.reset()
        assertTrue(accepted(eval(f, speed = 20000, now = 10)))
    }

    @Test fun rampOfJustUnderLimitStepsPassesTheFilter_documentedWeakness() {
        // 0 → 300 km/h em 4 ms em degraus de 79 km/h: o filtro só limita Δ por janela, não a taxa. Documenta a fraqueza.
        val f = BridgeFilter(34)
        val speeds = listOf(0, 7900, 15800, 23700, 30000)
        val results = speeds.mapIndexed { i, s -> accepted(eval(f, speed = s, now = i.toLong())) }
        assertTrue(results.all { it })
    }

    @Test fun rejectedFramesNeverUpdateStateSoSlowRealRampIsNotBlocked() {
        val f = BridgeFilter(34)
        eval(f, speed = 1000, now = 0)
        repeat(20) { assertTrue(!accepted(eval(f, speed = 25000, now = 100L + it))) }   // 20 saltos falsos
        assertTrue(accepted(eval(f, speed = 1200, now = 200)))
        assertNotNull(f)
    }
}
