package apexled.safety

import apexled.core.ColorStop
import apexled.core.PwmCalibration
import apexled.core.Rgb
import apexled.core.Telemetry
import apexled.core.WheelProfile
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Verificação adversarial independente do motor de segurança. Os oráculos abaixo NÃO reutilizam as funções do motor:
 * recalculam o que é "dado válido" a partir de regras escritas aqui.
 */
class SafetyEngineAdversarialTest {
    private val green = Rgb(0, 220, 60)
    private val amber = SafetyConfig().fault.color
    private val begode = WheelProfile.begodeA2()
    private val apex = WheelProfile.nosfetApex()

    private val specials = listOf(
        Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -0f, Float.MIN_VALUE, -Float.MIN_VALUE,
        1e-40f, -1e-40f, java.lang.Float.MIN_NORMAL, Float.MAX_VALUE, -Float.MAX_VALUE, 1f, -1f, 0.5f, 400f, 400.0001f, 399.99997f,
        1e9f, -1e9f, 3.4e38f,
    )

    private fun tel(
        now: Long, speed: Float = 20f, pwm: Float? = 0.3f, v: Float = 62f, cur: Float? = 5f, bat: Float? = 80f,
        ts: Long = now,
    ) = Telemetry(ts, speed, pwm, v, cur, bat, 30f)

    private val modes = SafetyMode.entries

    /** Regras de validade escritas à parte do motor (ver SafetyEngine.validate para a especificação). */
    private fun oracleValid(t: Telemetry, p: WheelProfile, c: SafetyConfig): Boolean {
        if (!t.speedKmh.isFinite() || t.speedKmh < 0f || t.speedKmh > 400f) return false
        if (!t.voltage.isFinite()) return false
        if (c.checkVoltage) {
            val lo = p.emptyVoltage.toDouble() * 0.75
            val hi = p.fullVoltage.toDouble() * 1.25
            val v = t.voltage.toDouble()
            if (!(v > 0.0 && v >= lo && v <= hi)) return false
        }
        if (c.mode != SafetyMode.SPEED) {
            val pwm = t.pwm ?: run {
                val cal = p.pwmCalibration
                val denom = cal.rotationSpeedKmh.toDouble() / cal.rotationVoltage * t.voltage * cal.powerFactor
                if (denom > 0.0) (t.speedKmh / denom).toFloat() else null
            }
            if (pwm == null || !pwm.isFinite()) return false
        }
        return true
    }

    private fun nearBoundary(t: Telemetry, p: WheelProfile): Boolean {
        val v = t.voltage.toDouble()
        val lo = p.emptyVoltage * 0.75; val hi = p.fullVoltage * 1.25
        return kotlin.math.abs(v - lo) / lo < 1e-4 || kotlin.math.abs(v - hi) / hi < 1e-4
    }

    // ---------------------------------------------------------------------------------------------

    @Test fun fuzzNeverNormalWithInvalidDataAndFaultIsAlwaysAmber() {
        val rnd = Random(12345)
        var normals = 0; var faults = 0
        val profiles = listOf(begode, apex)
        for (iter in 0 until 40_000) {
            val p = profiles[iter % 2]
            val cfg = SafetyConfig(mode = modes[rnd.nextInt(modes.size)], releaseSeconds = rnd.nextFloat() * 3f, stepped = rnd.nextBoolean())
            fun pickSpecial(): Float = if (rnd.nextInt(3) == 0) specials[rnd.nextInt(specials.size)] else Float.NaN
            val speed = if (rnd.nextInt(4) == 0) specials[rnd.nextInt(specials.size)] else rnd.nextFloat() * 60f
            val pwm: Float? = when (rnd.nextInt(5)) { 0 -> null; 1 -> specials[rnd.nextInt(specials.size)]; else -> rnd.nextFloat() * 1.2f }
            val volt = when (rnd.nextInt(6)) {
                0 -> specials[rnd.nextInt(specials.size)]
                1 -> p.nominalVoltage / 2f
                2 -> p.nominalVoltage * 2f
                else -> p.emptyVoltage + rnd.nextFloat() * (p.fullVoltage - p.emptyVoltage)
            }
            val t = tel(1000, speed, pwm, volt,
                cur = if (rnd.nextBoolean()) null else pickSpecial().takeIf { !it.isNaN() } ?: 5f,
                bat = if (rnd.nextBoolean()) null else (rnd.nextFloat() * 100f))
            if (nearBoundary(t, p)) continue
            val e = SafetyEngine()
            val out = e.update(t, 1000, p, cfg)
            if (out.status == SafetyStatus.NORMAL) {
                normals++
                assertTrue(oracleValid(t, p, cfg), "NORMAL com dado inválido: $t cfg=${cfg.mode} perfil=${p.id}")
                assertTrue(out.usage.isFinite() && out.usage in 0f..1f, "usage fora de 0..1: ${out.usage} para $t")
                assertTrue(out.frame.brightness in 0..255)
                assertEquals(null, out.faultReason)
            } else {
                faults++
                assertFalse(oracleValid(t, p, cfg), "falha com dado válido (falso alarme) $t cfg=${cfg.mode}")
                assertEquals(amber, out.frame.color, "falha precisa ser âmbar")
                assertEquals(1f, out.usage); assertEquals(0f, out.margin)
                assertEquals(SafetyLevel.CRITICAL, out.level)
                assertNotNull(out.faultReason)
                assertNotEquals(green, out.frame.color)
            }
        }
        assertTrue(normals > 1000 && faults > 1000, "cobertura do fuzz: normais=$normals falhas=$faults")
    }

    @Test fun firstValidSampleUsageMatchesIndependentOracleAndGreenOnlyWhenLowUsage() {
        val rnd = Random(777)
        repeat(20_000) {
            val p = if (it % 2 == 0) begode else apex
            val mode = modes[rnd.nextInt(modes.size)]
            val cfg = SafetyConfig(mode = mode, batteryFactor = false)
            val speed = rnd.nextFloat() * 120f
            val pwm = rnd.nextFloat() * 1.5f
            val v = p.emptyVoltage + rnd.nextFloat() * (p.fullVoltage - p.emptyVoltage)
            val out = SafetyEngine().update(tel(5000, speed, pwm, v), 5000, p, cfg)
            assertEquals(SafetyStatus.NORMAL, out.status)
            val limit = p.tiltbackSpeedKmh.takeIf { s -> s > 0f } ?: p.maxSpeedKmh
            val expPwm = pwm.coerceIn(0f, 1f)
            val expSpeed = (speed / limit).coerceIn(0f, 1f)
            val exp = when (mode) {
                SafetyMode.PWM, SafetyMode.BAR -> expPwm
                SafetyMode.SPEED -> expSpeed
                SafetyMode.COMBINED -> maxOf(expPwm, expSpeed)
            }
            assertEquals(exp, out.usage, 1e-5f, "modo=$mode speed=$speed pwm=$pwm")
            if (out.frame.color == green) assertTrue(out.usage <= 0.55f, "verde com uso ${out.usage}")
            if (out.usage >= 0.9f) assertTrue(out.flashing, "uso ${out.usage} sem piscar")
        }
    }

    @Test fun voltageBoundariesExactAndNeighbours() {
        for (p in listOf(begode, apex)) for (mode in modes) {
            val cfg = SafetyConfig(mode = mode)
            val lo = p.emptyVoltage * 0.75f
            val hi = p.fullVoltage * 1.25f
            fun st(v: Float) = SafetyEngine().update(tel(1000, 10f, 0.2f, v), 1000, p, cfg).status
            assertEquals(SafetyStatus.NORMAL, st(lo), "limite inferior exato ${p.id}/$mode")
            assertEquals(SafetyStatus.NORMAL, st(hi), "limite superior exato ${p.id}/$mode")
            assertEquals(SafetyStatus.INVALID_DATA, st(Math.nextDown(lo)))
            assertEquals(SafetyStatus.INVALID_DATA, st(Math.nextUp(hi)))
            for (bad in listOf(0f, -0f, -1f, Float.MIN_VALUE, p.nominalVoltage / 2, p.nominalVoltage * 2, p.fullVoltage * 2, p.fullVoltage / 2,
                Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE))
                assertEquals(SafetyStatus.INVALID_DATA, st(bad), "tensão $bad ${p.id}/$mode")
        }
    }

    @Test fun speedEdgeCasesInEveryMode() {
        for (mode in modes) {
            val cfg = SafetyConfig(mode = mode)
            fun st(s: Float) = SafetyEngine().update(tel(1000, s, 0.2f, 62f), 1000, begode, cfg)
            assertEquals(SafetyStatus.NORMAL, st(0f).status)
            assertEquals(SafetyStatus.NORMAL, st(-0f).status)   // -0f não é < 0f
            assertEquals(SafetyStatus.NORMAL, st(400f).status)
            for (bad in listOf(-0.0001f, -1f, 400.0001f, 1000f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, -Float.MIN_VALUE))
                assertEquals(SafetyStatus.INVALID_DATA, st(bad).status, "velocidade $bad modo $mode")
        }
    }

    @Test fun pwmNullNaNInfinityAreNeverNormalInPwmBasedModes() {
        for (mode in listOf(SafetyMode.PWM, SafetyMode.COMBINED, SafetyMode.BAR)) {
            val cfg = SafetyConfig(mode = mode)
            for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
                val o = SafetyEngine().update(tel(1000, 10f, bad, 62f), 1000, begode, cfg)
                assertEquals(SafetyStatus.INVALID_DATA, o.status, "pwm=$bad modo=$mode")
                assertEquals(amber, o.frame.color)
            }
            // PWM nulo + estimativa impossível (calibração degenerada vinda de perfil cru) também é falha
            val degenerate = begode.copy(pwmCalibration = PwmCalibration(0f, 84f, 0.9f))
            val o2 = SafetyEngine().update(tel(1000, 10f, null, 62f), 1000, degenerate, cfg)
            assertEquals(SafetyStatus.INVALID_DATA, o2.status)
            val nanCal = begode.copy(pwmCalibration = PwmCalibration(Float.NaN, 84f, 0.9f))
            assertEquals(SafetyStatus.INVALID_DATA, SafetyEngine().update(tel(1000, 10f, null, 62f), 1000, nanCal, cfg).status)
        }
    }

    @Test fun pwmAboveOneAndNegativeAreClampedNotGreen() {
        val e = SafetyEngine()
        val hi = e.update(tel(1000, 10f, 7f, 62f), 1000, begode, SafetyConfig(mode = SafetyMode.PWM))
        assertEquals(1f, hi.usage); assertTrue(hi.flashing)
        // PWM negativo (ex.: sentido contrário): vale a MAGNITUDE da carga, nunca "zero" (verde) — corrigido após a verificação.
        val neg = SafetyEngine().update(tel(1000, 10f, -0.95f, 62f), 1000, begode, SafetyConfig(mode = SafetyMode.PWM))
        assertEquals(SafetyStatus.NORMAL, neg.status)
        assertEquals(0.95f, neg.usage, 1e-4f)
        assertTrue(neg.flashing)
    }

    @Test fun staleAndMissingTelemetryAreFaultInEveryMode() {
        for (mode in modes) {
            val cfg = SafetyConfig(mode = mode, signalTimeoutMs = 1500)
            val e = SafetyEngine()
            assertEquals(SafetyStatus.NORMAL, e.update(tel(1000), 1000, begode, cfg).status)
            assertEquals(SafetyStatus.NORMAL, e.update(tel(1000), 2500, begode, cfg).status)       // exatamente no limite
            assertEquals(SafetyStatus.NO_SIGNAL, e.update(tel(1000), 2501, begode, cfg).status)
            assertEquals(SafetyStatus.NO_SIGNAL, e.update(null, 2600, begode, cfg).status)
            assertEquals(amber, e.update(null, 2700, begode, cfg).frame.color)
        }
    }

    @Test fun recoveryAfterFaultMatchesFreshEngineAndClearsLatches() {
        val cfg = SafetyConfig(mode = SafetyMode.PWM, releaseSeconds = 5f, stepped = true)
        val e = SafetyEngine()
        var now = 1000L
        // leva ao pisca (latched) e ao degrau vermelho
        repeat(5) { e.update(tel(now, pwm = 0.97f), now, begode, cfg); now += 100 }
        assertTrue(e.update(tel(now, pwm = 0.97f), now, begode, cfg).flashing)
        // falha por dado inválido
        now += 100; assertEquals(SafetyStatus.INVALID_DATA, e.update(tel(now, pwm = Float.NaN), now, begode, cfg).status)
        // volta com PWM baixo: tem que ser idêntico a um motor novo (nada de vermelho/pisca preso, nada de verde preso)
        now += 100
        val recovered = e.update(tel(now, pwm = 0.2f), now, begode, cfg)
        val fresh = SafetyEngine().update(tel(now, pwm = 0.2f), now, begode, cfg)
        assertEquals(fresh.frame, recovered.frame); assertEquals(fresh.usage, recovered.usage); assertFalse(recovered.flashing)
        // e o contrário: depois da falha, dado perigoso é imediatamente vermelho/piscando, sem herdar valor baixo
        val e2 = SafetyEngine()
        e2.update(tel(1000, pwm = 0.1f), 1000, begode, cfg)
        e2.update(null, 1100, begode, cfg)
        val danger = e2.update(tel(1200, pwm = 0.99f), 1200, begode, cfg)
        assertTrue(danger.flashing); assertEquals(0.99f, danger.usage, 1e-5f)
    }

    @Test fun releaseSlowDecayNeverLowersBelowRawAndAttackIsInstantByDefault() {
        val cfg = SafetyConfig(mode = SafetyMode.PWM, releaseSeconds = 30f)
        val e = SafetyEngine()
        e.update(tel(0, pwm = 0.2f), 0, begode, cfg)
        val up = e.update(tel(100, pwm = 0.95f), 100, begode, cfg)
        assertEquals(0.95f, up.usage, 1e-5f)       // sobe na hora
        var now = 100L
        var prev = up.usage
        repeat(50) { now += 100; val o = e.update(tel(now, pwm = 0.1f), now, begode, cfg); assertTrue(o.usage <= prev + 1e-6f && o.usage >= 0.1f - 1e-6f); prev = o.usage }
    }

    @Test fun hysteresisDoesNotFlickerAroundFlashThreshold() {
        val cfg = SafetyConfig(mode = SafetyMode.PWM, releaseSeconds = 0f, hysteresis = 0.03f)
        val p = begode.copy(flashAbovePwm = 0.9f)
        val e = SafetyEngine()
        var now = 1000L
        val seq = ArrayList<Boolean>()
        // oscila 0.905/0.885 (dentro da faixa de histerese 0.87..0.9)
        repeat(200) { i ->
            val pwm = if (i % 2 == 0) 0.905f else 0.885f
            seq += e.update(tel(now, pwm = pwm), now, p, cfg).flashing; now += 50
        }
        assertTrue(seq.all { it }, "pisca não pode soltar dentro da histerese")
        // abaixo de 0.87 solta; e volta a travar só em >=0.9
        assertFalse(e.update(tel(now, pwm = 0.86f), now, p, cfg).flashing); now += 50
        assertFalse(e.update(tel(now, pwm = 0.895f), now, p, cfg).flashing); now += 50
        assertTrue(e.update(tel(now, pwm = 0.9f), now, p, cfg).flashing)
    }

    @Test fun stepIndexNeverOutOfBoundsWithPathologicalStopsAndSequences() {
        val rnd = Random(99)
        repeat(300) {
            val n = 2 + rnd.nextInt(6)
            val stops = List(n) { ColorStop(rnd.nextFloat().let { f -> if (rnd.nextInt(4) == 0) 0.5f else f }, Rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))) }
            val p = begode.copy(pwmStops = stops, flashAbovePwm = 0.3f + rnd.nextFloat() * 0.7f)
            val cfg = SafetyConfig(mode = modes[rnd.nextInt(4)], stepped = rnd.nextBoolean(), releaseSeconds = rnd.nextFloat() * 2, hysteresis = rnd.nextFloat() * 0.2f - 0.05f)
            val e = SafetyEngine()
            var now = 0L
            repeat(100) {
                now += 1 + rnd.nextInt(300)
                val o = e.update(tel(now, pwm = rnd.nextFloat()), now, p, cfg)
                assertTrue(o.usage in 0f..1f)
            }
        }
    }

    @Test fun degenerateButFiniteConfigsDoNotThrowAndKeepInvariants() {
        val rnd = Random(4242)
        val weird = listOf(0L, -1L, 1L, 49L, 50L, 51L, Long.MAX_VALUE, Long.MIN_VALUE, 1_000_000_000L)
        val fl = listOf(0f, -0f, -1f, 1e-30f, Float.MIN_VALUE, 1f, 1e9f, -1e9f, 0.5f, Float.MAX_VALUE, -Float.MAX_VALUE)
        repeat(20_000) { iter ->
            val cfg = SafetyConfig(
                mode = modes[rnd.nextInt(4)], stepped = rnd.nextBoolean(),
                speedLimitKmh = if (rnd.nextBoolean()) null else fl[rnd.nextInt(fl.size)].takeIf { it > 0f },
                brightness = listOf(-1000, -1, 0, 1, 255, 256, 99999, Int.MAX_VALUE, Int.MIN_VALUE)[rnd.nextInt(9)],
                attackSeconds = fl[rnd.nextInt(fl.size)], releaseSeconds = fl[rnd.nextInt(fl.size)],
                hysteresis = fl[rnd.nextInt(fl.size)],
                signalTimeoutMs = weird[rnd.nextInt(weird.size)], flashPeriodMs = weird[rnd.nextInt(weird.size)],
                batteryFilterSeconds = fl[rnd.nextInt(fl.size)],
                fault = FaultConfig(FaultStyle.entries[rnd.nextInt(3)], Rgb(1, 2, 3), weird[rnd.nextInt(weird.size)]),
                restPulse = RestPulseConfig(true, fl[rnd.nextInt(fl.size)], weird[rnd.nextInt(weird.size)], rnd.nextFloat()),
                fixedColor = FixedColorConfig(enabled = rnd.nextBoolean(), belowKmh = fl[rnd.nextInt(fl.size)]),
                brake = BrakeConfig(true, fl[rnd.nextInt(fl.size)], fl[rnd.nextInt(fl.size)], weird[rnd.nextInt(weird.size)], weird[rnd.nextInt(weird.size)]),
            )
            val e = SafetyEngine()
            var now = listOf(0L, 1_000L, Long.MAX_VALUE / 2, 1L shl 40)[rnd.nextInt(4)]
            repeat(8) {
                val t = tel(now, rnd.nextFloat() * 60f, if (rnd.nextBoolean()) null else rnd.nextFloat(), begode.emptyVoltage + rnd.nextFloat() * 14f,
                    cur = rnd.nextFloat() * 40f - 20f)
                val o = try { e.update(t, now, begode, cfg) } catch (ex: Throwable) { fail("exceção $ex com cfg=$cfg t=$t") }
                if (o.status == SafetyStatus.NORMAL) {
                    assertTrue(o.usage.isFinite() && o.usage in 0f..1f, "usage ${o.usage} cfg=$cfg")
                    // brilho saindo do motor deve ser sempre um byte válido
                    assertTrue(o.frame.brightness in 0..255, "brilho ${o.frame.brightness}")
                } else {
                    assertTrue(o.frame.brightness in 0..255, "brilho de falha ${o.frame.brightness} cfg.fault=${cfg.fault}")
                }
                now += rnd.nextInt(400)
            }
        }
    }

    @Test fun clockGoingBackwardsAndHugeNowDoNotBreakAnything() {
        val cfg = SafetyConfig(mode = SafetyMode.COMBINED)
        val e = SafetyEngine()
        val nows = listOf(1_000L, 900L, 500L, 0L, 1_000L, Long.MAX_VALUE, Long.MAX_VALUE - 1, 10L, Long.MAX_VALUE / 3)
        for (now in nows) {
            val o = e.update(tel(now, pwm = 0.4f), now, begode, cfg)
            assertEquals(SafetyStatus.NORMAL, o.status); assertTrue(o.usage.isFinite())
            e.update(null, now, begode, cfg)
        }
        // Long.MAX_VALUE com telemetria muito antiga é falha (sem overflow)
        assertEquals(SafetyStatus.NO_SIGNAL, SafetyEngine().update(tel(0, pwm = 0.1f), Long.MAX_VALUE, begode, cfg).status)
    }

    @Test fun backwardClockStillRaisesDangerInstantly() {
        // dt = 0 (relógio retrocedeu) com ataque 0: o alerta tem que subir mesmo assim
        val cfg = SafetyConfig(mode = SafetyMode.PWM, releaseSeconds = 1.5f, attackSeconds = 0f)
        val e = SafetyEngine()
        e.update(tel(10_000, pwm = 0.1f), 10_000, begode, cfg)
        val o = e.update(tel(9_000, pwm = 0.99f), 9_000, begode, cfg)
        assertEquals(0.99f, o.usage, 1e-5f); assertTrue(o.flashing)
    }

    @Test fun fixedColorNeverHidesAttentionAndRestPulseNeverHidesFlash() {
        val cfg = SafetyConfig(mode = SafetyMode.PWM, fixedColor = FixedColorConfig(true, belowKmh = 50f, color = Rgb(0, 0, 255)), restPulse = RestPulseConfig(true, belowKmh = 50f))
        val ok = SafetyEngine().update(tel(1000, 3f, 0.2f), 1000, begode, cfg)
        assertEquals(Rgb(0, 0, 255), ok.frame.color)
        val att = SafetyEngine().update(tel(1000, 3f, 0.65f), 1000, begode, cfg)
        assertNotEquals(Rgb(0, 0, 255), att.frame.color, "cor fixa não pode mascarar 'atenção'")
        val crit = SafetyEngine().update(tel(1000, 3f, 0.97f), 1000, begode, cfg)
        assertTrue(crit.flashing)
    }

    @Test fun batteryFactorRaisesUsageOnLowBatteryAndIsNotMaskedBySmoothing() {
        val cfg = SafetyConfig(mode = SafetyMode.COMBINED, batteryFilterSeconds = 0f)
        val o = SafetyEngine().update(tel(1000, 5f, 0.1f, 62f, bat = 3f), 1000, begode, cfg)
        assertEquals(SafetyStatus.NORMAL, o.status)
        assertTrue(o.usage >= 0.99f, "bateria 3% deveria ser crítica, uso=${o.usage}")
    }

    @Test fun faultFrameStyles() {
        for (style in FaultStyle.entries) {
            val cfg = SafetyConfig(fault = FaultConfig(style, amber, 1200))
            for (now in 0L..3000L step 7L) {
                val o = SafetyEngine().update(null, now, begode, cfg)
                assertEquals(amber, o.frame.color); assertTrue(o.frame.brightness in 0..255)
                if (style == FaultStyle.SOLID) assertEquals(255, o.frame.brightness)
                if (style == FaultStyle.PULSE) assertTrue(o.frame.brightness >= 60, "pulso não pode apagar a fita: ${o.frame.brightness}")
            }
        }
    }
}
