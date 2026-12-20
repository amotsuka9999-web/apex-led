package apexled.app

import apexled.core.Rgb
import apexled.core.WheelProfile
import apexled.data.BridgeFilter
import apexled.safety.SafetyConfig
import apexled.safety.SafetyEngine
import apexled.safety.SafetyMode
import apexled.safety.SafetyStatus
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Ponta a ponta: broadcast do WheelLog forjado → BridgeFilter → motor de segurança. */
class ForgedBridgeToEngineAdversarialTest {
    private val green = Rgb(0, 220, 60)
    private val p = WheelProfile.begodeA2()

    private fun run(f: BridgeFilter, from: String?, hasPwm: Boolean = true, hasVoltage: Boolean = true, speed: Int, pwm: Double, volt: Int, mode: SafetyMode): SafetyStatus? {
        val r = f.evaluate(from, hasPwm, hasVoltage, speed, pwm, volt, 0, -1, Int.MIN_VALUE, 1000)
        val tel = (r as? BridgeFilter.Result.Accepted)?.telemetry ?: return null
        val o = SafetyEngine().update(tel, 1000, p, SafetyConfig(mode = mode))
        return o.status.also { if (it == SafetyStatus.NORMAL) assertEquals(green, o.frame.color) }
    }

    @Test fun minimalForgedBroadcastSpeed0Pwm0NeverBecomesGreenTelemetryOnAnySdk() {
        for (sdk in listOf(26, 33, 34, 35)) for (mode in SafetyMode.entries) {
            // sem tensão (o forjador "minimalista"): rejeitado pelo filtro
            assertEquals(null, run(BridgeFilter(sdk), "com.evil", hasVoltage = false, speed = 0, pwm = 0.0, volt = 0, mode = mode))
            // com tensão zero: rejeitado
            assertEquals(null, run(BridgeFilter(sdk), "com.evil", speed = 0, pwm = 0.0, volt = 0, mode = mode))
        }
    }

    @Test fun forgedBroadcastWithImplausibleVoltageBecomesInvalidDataNotGreen() {
        // passa no filtro (10–500 V) em SDK<34, mas o motor rejeita 12 V / 200 V para a Begode A2
        for (v in listOf(1200, 20_000, 50_000)) {
            assertEquals(SafetyStatus.INVALID_DATA, run(BridgeFilter(33), null, speed = 0, pwm = 0.0, volt = v, mode = SafetyMode.COMBINED), "tensão $v")
        }
    }

    @Test fun onAndroid14ForeignSenderNeverReachesTheEngine() {
        for (from in listOf(null, "com.evil", "com.cooper.wheellogger")) assertEquals(null, run(BridgeFilter(34), from, speed = 0, pwm = 0.0, volt = 6000, mode = SafetyMode.PWM))
    }

    @Test fun onAndroidBelow14AFullyFormedForgedBroadcastDoesProduceGreen_partialFixDocumented() {
        // LIMITAÇÃO: com Android < 14 não há como saber quem enviou. Um app que conheça os extras e a tensão da roda
        // consegue deixar a fita verde. O app só avisa (senderVerified=false → "Android abaixo do 14…").
        val f = BridgeFilter(33)
        val r = f.evaluate("com.evil", true, true, 0, 0.0, 6000, 0, 80, 3000, 1000)
        assertIs<BridgeFilter.Result.Accepted>(r); assertEquals(false, r.senderVerified)
        assertEquals(SafetyStatus.NORMAL, SafetyEngine().update(r.telemetry, 1000, p, SafetyConfig()).status)
    }


    @Test fun codecMustNotLetInfiniteSpeedLimitSilenceSpeedMode() {
        val s = apexled.app.data.SettingsCodec.decode("{\"safety\":{\"mode\":\"SPEED\",\"speedLimitKmh\":1e999}}")
        val t = apexled.core.Telemetry(0, 300f, 0.1f, 62f, 0f, 50f, 30f)
        val o = SafetyEngine().update(t, 0, s.activeProfile, s.safety)
        assertTrue(o.status != SafetyStatus.NORMAL || o.usage >= 0.9f, "limite=${s.safety.speedLimitKmh} usage=${o.usage}")
    }
}
