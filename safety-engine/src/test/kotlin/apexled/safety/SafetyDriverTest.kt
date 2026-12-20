package apexled.safety

import apexled.core.LedCommand
import apexled.core.LedController
import apexled.core.LedFrame
import apexled.core.LedLinkState
import apexled.core.LedState
import apexled.core.Rgb
import apexled.core.Telemetry
import apexled.core.WheelProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class RecordingLed(initial: LedState = LedState()) : LedController {
    val st = MutableStateFlow(initial)
    override val state: StateFlow<LedState> = st
    override val link: StateFlow<LedLinkState> = MutableStateFlow(LedLinkState.CONNECTED)
    override val deviceName: StateFlow<String?> = MutableStateFlow("fake")
    val commands = ArrayList<LedCommand>()
    val frames = ArrayList<LedFrame>()
    var failFrames = false
    override fun send(command: LedCommand) {
        commands += command
        st.value = when (command) {
            is LedCommand.Solid -> st.value.copy(color = command.color, brightness = command.brightness, effectId = LedState.EFFECT_SOLID)
            is LedCommand.Power -> st.value.copy(power = command.on)
            else -> st.value
        }
    }
    override fun applyFrame(frame: LedFrame) {
        if (failFrames) error("falha ao escrever")
        frames += frame
        st.value = st.value.copy(color = frame.color, brightness = 255)
    }
}

class SafetyDriverTest {
    private val profile = WheelProfile.begodeA2()
    private val cfg = SafetyConfig(mode = SafetyMode.PWM, releaseSeconds = 0f)
    private fun tel(now: Long, pwm: Float = 0.3f) = Telemetry(now, 20f, pwm, 62f, 5f, 80f, 30f)

    @Test fun takesOverAppliesFramesAndRestoresManualStateOnRelease() {
        val manual = LedState(color = Rgb(10, 20, 30), brightness = 99)
        val led = RecordingLed(manual)
        val d = SafetyDriver()
        assertNull(d.tick(false, null, 0, profile, cfg, led))
        assertFalse(d.driving)
        val out = d.tick(true, tel(0), 0, profile, cfg, led)
        assertNotNull(out); assertTrue(d.driving)
        assertEquals(1, led.frames.size)
        // desativa: a fita volta à cor manual
        assertNull(d.tick(false, tel(100), 100, profile, cfg, led))
        assertFalse(d.driving)
        assertTrue(led.commands.contains(LedCommand.Solid(Rgb(10, 20, 30), 99)))
        assertEquals(Rgb(10, 20, 30), led.st.value.color)
    }

    @Test fun releaseIsIdempotentAndSnapshotIsTakenOnlyOncePerTakeover() {
        val led = RecordingLed(LedState(color = Rgb(1, 2, 3)))
        val d = SafetyDriver()
        d.tick(true, tel(0), 0, profile, cfg, led)
        d.tick(true, tel(100), 100, profile, cfg, led)       // 2º tick não regrava o snapshot (já seria cor da segurança)
        d.release(led); d.release(led)
        assertEquals(1, led.commands.count { it is LedCommand.Solid })
        assertEquals(Rgb(1, 2, 3), led.st.value.color)
    }

    @Test fun engineExceptionFallsBackToFaultFrameAndKeepsRunning() {
        val led = RecordingLed()
        val errors = ArrayList<Throwable>()
        var calls = 0
        val flaky = object : SafetyEngine() {
            override fun update(telemetry: Telemetry?, nowMs: Long, profile: WheelProfile, config: SafetyConfig): SafetyOutput {
                calls++
                if (calls == 2) error("bug inesperado no motor")
                return super.update(telemetry, nowMs, profile, config)
            }
        }
        val d = SafetyDriver(flaky, onError = { errors += it })
        d.tick(true, tel(0), 0, profile, cfg, led)
        val bad = d.tick(true, tel(100), 100, profile, cfg, led)       // 2ª chamada lança
        assertNotNull(bad)
        assertEquals(SafetyStatus.INVALID_DATA, bad.status)
        assertEquals(Rgb(255, 150, 0), led.frames.last().color)         // falha visível, não a última cor verde
        assertEquals(1, errors.size)
        val ok = d.tick(true, tel(200), 200, profile, cfg, led)         // e o loop continua funcionando depois
        assertEquals(SafetyStatus.NORMAL, ok!!.status)
        assertEquals(Rgb(0, 220, 60), led.frames.last().color)
    }

    @Test fun zeroOrTinyPeriodsInConfigNeverCrashTheEngine() {
        val led = RecordingLed()
        val errors = ArrayList<Throwable>()
        val d = SafetyDriver(onError = { errors += it })
        val bad = cfg.copy(flashPeriodMs = 0, fault = FaultConfig(periodMs = 0), restPulse = RestPulseConfig(true, periodMs = 0),
            brake = BrakeConfig(true, flashPeriodMs = 0))
        d.tick(true, tel(0, pwm = 0.95f), 0, profile, bad, led)
        d.tick(true, null, 100, profile, bad, led)
        assertTrue(errors.isEmpty(), errors.toString())
    }

    @Test fun controllerFailureDoesNotPropagate() {
        val led = RecordingLed().also { it.failFrames = true }
        val errors = ArrayList<Throwable>()
        val d = SafetyDriver(onError = { errors += it })
        val out = d.tick(true, tel(0), 0, profile, cfg, led)
        assertNotNull(out)
        assertEquals(1, errors.size)
    }

    @Test fun lostTelemetryWhileDrivingShowsFaultNotLastColor() {
        val led = RecordingLed()
        val d = SafetyDriver()
        d.tick(true, tel(0, pwm = 0.2f), 0, profile, cfg, led)
        assertEquals(Rgb(0, 220, 60), led.frames.last().color)
        d.tick(true, tel(0, pwm = 0.2f), 5000, profile, cfg, led)    // 5 s sem amostra nova
        assertEquals(Rgb(255, 150, 0), led.frames.last().color)
    }
}
