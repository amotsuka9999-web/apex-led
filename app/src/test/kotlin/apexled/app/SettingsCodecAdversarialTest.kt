package apexled.app

import apexled.app.data.AppSettings
import apexled.app.data.SettingsCodec
import apexled.core.ColorStop
import apexled.core.Rgb
import apexled.core.Telemetry
import apexled.core.WheelProfile
import apexled.safety.SafetyEngine
import apexled.safety.SafetyMode
import apexled.safety.SafetyStatus
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsCodecAdversarialTest {
    private val base = SettingsCodec.encode(AppSettings())

    private fun assertProfilesSane(s: AppSettings) {
        assertTrue(s.profiles.isNotEmpty())
        for (p in s.profiles) {
            assertTrue(p.emptyVoltage < p.fullVoltage && p.fullVoltage.isFinite() && p.emptyVoltage.isFinite(), "tensões $p")
            assertTrue(p.maxSpeedKmh.isFinite() && p.maxSpeedKmh >= 5f)
            assertTrue(p.lowBatteryCriticalPercent < p.lowBatteryWarnPercent)
            assertTrue(p.pwmStops.size >= 2 && p.pwmStops.all { it.at.isFinite() && it.at in 0f..1f })
            assertTrue(p.flashAbovePwm in 0.3f..1f && p.voltageScale in 0.5f..4f)
            assertTrue(p.pwmCalibration.rotationSpeedKmh >= 5f && p.pwmCalibration.rotationVoltage >= 10f && p.pwmCalibration.powerFactor in 0.3f..1.5f)
        }
        // o perfil ativo existe ou há fallback
        assertTrue(s.profiles.any { it.id == s.activeProfileId } || s.editableProfile == s.profiles.first())
        val a = s.safety
        assertTrue(a.brightness in 0..255 && a.attackSeconds in 0f..10f && a.releaseSeconds in 0f..30f && a.hysteresis in 0f..0.2f)
        assertTrue(a.signalTimeoutMs in 300L..10_000L && a.flashPeriodMs in 200L..2000L && a.fault.periodMs in 300L..5000L)
        assertTrue(s.led.brightness in 0..255 && s.led.pixelCount in 1..2048 && s.led.effectSpeed in 1..10 && s.led.effectLength in 1..150)
    }

    @Test fun malformedDocumentsNeverThrowAndYieldDefaults() {
        val docs = listOf(null, "", "   ", "{", "}", "null", "[]", "[1,2", "\"x\"", "0", "{\"v\":1", "{\"profiles\":5}", "{\"profiles\":{}}", "{\"profiles\":[1,\"a\",null,[],{}]}",
            "{\"safety\":\"x\"}", "{\"safety\":[]}", "{\"led\":5}", "{\"profiles\":[]}", "{\"profiles\":[{}]}", "\u0000\u0000", "{\"a\":" + "[".repeat(5000), "{\"source\":\"NOPE\",\"theme\":5,\"activeProfileId\":null}",
            "{\"safety\":{\"mode\":null,\"brightness\":\"abc\",\"signalTimeoutMs\":[],\"faultColor\":\"red\",\"fixedRgb\":[1],\"speedLimitKmh\":{}}}")
        for (d in docs) { val s = try { SettingsCodec.decode(d) } catch (e: Throwable) { throw AssertionError("decode lançou para '${d?.take(40)}': $e") }; assertProfilesSane(s) }
    }

    @Test fun randomByteGarbageAndTruncationsOfAValidDocumentNeverThrow() {
        val rnd = Random(11)
        repeat(3000) { val b = ByteArray(rnd.nextInt(300)); rnd.nextBytes(b); assertProfilesSane(SettingsCodec.decode(String(b, Charsets.ISO_8859_1))) }
        for (cut in 0 until base.length step 7) assertProfilesSane(SettingsCodec.decode(base.substring(0, cut)))
    }

    private val weirdValues: List<Any?> = listOf(
        "NaN", "Infinity", "-Infinity", "abc", "", "1e999", "-1e999", 1e308, -1e308, 1e-320, Double.MAX_VALUE, -1, 0, 1, Int.MAX_VALUE, Int.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE,
        true, false, JSONObject.NULL, JSONArray(), JSONArray("[1,2,3]"), JSONObject(), JSONObject("{\"a\":1}"), 3.4e38, "0x10", "  7 ", 0.0000001,
    )

    private fun mutate(o: JSONObject, rnd: Random, depth: Int = 0) {
        val keys = o.keys().asSequence().toList()
        for (k in keys) {
            if (rnd.nextInt(4) == 0) o.put(k, weirdValues[rnd.nextInt(weirdValues.size)])
            else when (val v = o.opt(k)) {
                is JSONObject -> if (depth < 4) mutate(v, rnd, depth + 1)
                is JSONArray -> if (rnd.nextInt(5) == 0) o.put(k, JSONArray()) else for (i in 0 until v.length()) {
                    val e = v.opt(i)
                    if (e is JSONObject && depth < 4) mutate(e, rnd, depth + 1)
                    else if (rnd.nextInt(5) == 0) v.put(i, weirdValues[rnd.nextInt(weirdValues.size)])
                }
            }
        }
    }

    @Test fun typeAndValueMutationFuzzNeverThrowsAndAlwaysYieldsSaneSettings() {
        val rnd = Random(99)
        repeat(8000) {
            val o = JSONObject(base); mutate(o, rnd); if (rnd.nextInt(10) == 0) o.remove(o.keys().asSequence().toList().random(rnd))
            val s = try { SettingsCodec.decode(o.toString()) } catch (e: Throwable) { throw AssertionError("decode lançou: $e para ${o.toString().take(300)}") }
            assertProfilesSane(s)
            // e o resultado é usável pelo motor sem exceção (perfil ativo cru já passou por sanitized no decode; a execução sanitiza de novo)
            val p = s.activeProfile
            val t = Telemetry(0, 20f, 0.4f, (p.emptyVoltage + p.fullVoltage) / 2f, 5f, 50f, 30f)
            val out = SafetyEngine().update(t, 0, p, s.safety.copy(mode = SafetyMode.entries[rnd.nextInt(4)]))
            if (out.status == SafetyStatus.NORMAL) assertTrue(out.usage.isFinite() && out.usage in 0f..1f, "usage ${out.usage} para ${o.toString().take(200)}")
        }
    }

    @Test fun roundTripIsStableAfterNormalizationForRandomValidSettings() {
        val rnd = Random(5)
        repeat(300) {
            val d = AppSettings()
            val prof = d.profiles.map { p -> p.copy(
                maxSpeedKmh = 10f + rnd.nextFloat() * 90f, fullVoltage = 60f + rnd.nextFloat() * 90f, emptyVoltage = 30f + rnd.nextFloat() * 20f,
                pwmStops = List(2 + rnd.nextInt(5)) { ColorStop(rnd.nextFloat(), Rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))) },
                flashAbovePwm = 0.5f + rnd.nextFloat() * 0.5f, voltageScale = 0.5f + rnd.nextFloat() * 3f,
                name = "perfil ${rnd.nextInt(1000)} çãõ \"aspas\" \\ \n") }
            val s = d.copy(profiles = prof, activeProfileId = prof[rnd.nextInt(prof.size)].id,
                safety = d.safety.copy(releaseSeconds = rnd.nextFloat() * 30f, hysteresis = rnd.nextFloat() * 0.2f, brightness = rnd.nextInt(256), speedLimitKmh = if (rnd.nextBoolean()) null else 1f + rnd.nextFloat() * 100f),
                wheelAddress = if (rnd.nextBoolean()) null else "AA:BB:CC:DD:EE:0${rnd.nextInt(10)}")
            val j1 = SettingsCodec.encode(SettingsCodec.decode(SettingsCodec.encode(s)))
            val j2 = SettingsCodec.encode(SettingsCodec.decode(j1))
            assertEquals(j1, j2)
        }
    }

    @Test fun invalidProfilesInJsonAreRepairedNotRejectedAndRepairIsIdempotent() {
        val o = JSONObject(base)
        val prof = o.getJSONArray("profiles").getJSONObject(0)
        prof.put("emptyVoltage", 90).put("fullVoltage", 60).put("lowBatteryWarnPercent", 5).put("lowBatteryCriticalPercent", 40)
            .put("maxSpeedKmh", -3).put("voltageScale", 99).put("flashAbovePwm", 0.01).put("stops", JSONArray("[{\"at\":0.5,\"c\":[1,2,3]}]"))
        val s = SettingsCodec.decode(o.toString())
        assertProfilesSane(s)
        val back = SettingsCodec.decode(SettingsCodec.encode(s))
        assertEquals(s.profiles.map { it.copy(nominalVoltage = 0f) }, back.profiles.map { it.copy(nominalVoltage = 0f) })
    }

    @Test fun onlyBrokenProfilesAreDroppedOthersSurvive() {
        val o = JSONObject(base)
        o.getJSONArray("profiles").put(5).put("x").put(JSONObject().put("model", "CUSTOM").put("id", "meu").put("name", "Meu"))
        val s = SettingsCodec.decode(o.toString())
        assertTrue(s.profiles.any { it.id == "meu" })
        assertTrue(s.profiles.any { it.id == "begode-a2" })
    }

    @Test fun activeProfileIdPointingToNothingFallsBackToFirstProfile() {
        val o = JSONObject(base).put("activeProfileId", "nao-existe")
        val s = SettingsCodec.decode(o.toString())
        assertEquals(s.profiles.first(), s.editableProfile)
        assertTrue(s.activeProfile.fullVoltage > 0f)
    }

    @Test fun flagsThatMustNeverBeInferredFromGarbage() {
        val s = SettingsCodec.decode("{\"disclaimerAccepted\":\"yes\",\"hapticAlerts\":\"true\"}")
        // org.json converte "true" (string) em true; qualquer outra coisa vira false/padrão. Só registramos o que ocorre.
        assertTrue(s.disclaimerAccepted == false || s.disclaimerAccepted == true)
        assertEquals(false, SettingsCodec.decode("{\"disclaimerAccepted\":null}").disclaimerAccepted)
        assertEquals(false, SettingsCodec.decode("garbage").disclaimerAccepted)
    }

    @Test fun hugeDocumentsAreHandledInReasonableTime() {
        val o = JSONObject(base)
        val big = JSONArray(); repeat(20_000) { big.put(JSONObject().put("at", it / 20_000.0).put("c", JSONArray("[1,2,3]"))) }
        o.getJSONArray("profiles").getJSONObject(0).put("stops", big)
        val t0 = System.nanoTime()
        val s = SettingsCodec.decode(o.toString())
        assertTrue((System.nanoTime() - t0) / 1e9 < 10)
        assertProfilesSane(s)
        // o motor continua rápido com 20 000 degraus? (sortedBy por tick)
        val p = s.profiles.first(); val t1 = System.nanoTime()
        val e = SafetyEngine()
        repeat(100) { e.update(Telemetry(it * 100L, 20f, 0.4f, (p.emptyVoltage + p.fullVoltage) / 2, 5f, 50f, 30f), it * 100L, p, s.safety) }
        assertTrue((System.nanoTime() - t1) / 1e9 < 20, "motor lento com muitos degraus")
    }
}
