package apexled.led

import apexled.core.ColorOrder
import apexled.core.LedCommand
import apexled.core.LedFrame
import apexled.core.LedLinkState
import apexled.core.LedState
import apexled.core.Rgb
import apexled.core.StripIc
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
private class AdvTransport(private val scope: TestScope) : LedTransport {
    val linkFlow = MutableStateFlow(LedLinkState.DISCONNECTED)
    override val link: StateFlow<LedLinkState> = linkFlow
    override val deviceName = MutableStateFlow<String?>("SP621E-ADV")
    private val notif = MutableSharedFlow<ByteArray>(extraBufferCapacity = 8)
    override val notifications: SharedFlow<ByteArray> = notif
    val writes = ArrayList<Pair<Long, String>>()
    var attempts = 0
    var failRemaining = 0
    var alwaysFail = false
    override suspend fun write(data: ByteArray): Boolean {
        attempts++
        if (alwaysFail || failRemaining > 0) { if (failRemaining > 0) failRemaining--; return false }
        // escrever enquanto desconectado é um bug: o controlador não pode tentar
        if (linkFlow.value != LedLinkState.CONNECTED) writesWhileNotConnected++
        writes += scope.currentTime to data.joinToString(" ") { "%02X".format(it) }
        return true
    }
    var writesWhileNotConnected = 0
    fun packets() = writes.map { it.second }
}

@OptIn(ExperimentalCoroutinesApi::class)
class Sp621eControllerAdversarialTest {
    private fun TestScope.setup(connected: Boolean = true): Pair<Sp621eController, AdvTransport> {
        val t = AdvTransport(this)
        val c = Sp621eController(backgroundScope, t, LedState(power = true))
        if (connected) { t.linkFlow.value = LedLinkState.CONNECTED; runCurrent() }
        return c to t
    }

    /** Agrupa escritas em "rodadas" de envio: pacotes da mesma rodada ficam a 15 ms um do outro. */
    private fun rounds(w: List<Pair<Long, String>>): List<Long> {
        val out = ArrayList<Long>()
        var last = -1_000_000L
        for ((t, _) in w) { if (t - last > 40) out += t; last = t }
        return out
    }

    @Test fun burstOf10000DifferentFramesIsAtMostTenRoundsPerSecond() = runTest {
        val (c, t) = setup()
        advanceTimeBy(1000)
        val base = t.writes.size
        val t0 = currentTime
        val rnd = Random(1)
        repeat(5000) { i ->
            c.applyFrame(LedFrame(Rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256)), rnd.nextInt(256)))
            if (i % 2 == 0) c.send(LedCommand.Brightness(rnd.nextInt(256)))
            advanceTimeBy(1)   // 5000 quadros em 5 s
        }
        advanceTimeBy(300)
        val r = rounds(t.writes.drop(base))
        val seconds = (currentTime - t0) / 1000.0
        assertTrue(r.size <= seconds * 10 + 2, "rodadas ${r.size} em ${seconds}s")
        r.zipWithNext().forEach { (a, b) -> assertTrue(b - a >= 99, "rodadas coladas: ${b - a} ms") }
    }

    @Test fun revertingStateWithinCoalesceWindowSendsNothing() = runTest {
        val (c, t) = setup(); advanceTimeBy(1000)
        c.applyFrame(LedFrame(Rgb(1, 2, 3), 255)); advanceTimeBy(300)
        val n = t.writes.size
        // A → B → A dentro de 100 ms
        c.applyFrame(LedFrame(Rgb(9, 9, 9), 255)); c.applyFrame(LedFrame(Rgb(1, 2, 3), 255))
        advanceTimeBy(1000)
        assertEquals(n, t.writes.size)
    }

    @Test fun onlyChangedPartIsSent() = runTest {
        val (c, t) = setup(); advanceTimeBy(1000)
        val n = t.writes.size
        c.applyFrame(LedFrame(Rgb(255, 0, 0), 255)); advanceTimeBy(300)
        assertEquals(n + 1, t.writes.size)   // só o pacote de cor (power/efeito já estão no espelho)
        assertEquals("A0 69 04 FF 00 00 FF", t.packets().last())
    }

    @Test fun nothingIsWrittenInAnyNonConnectedStateAndResyncOnEveryReconnect() = runTest {
        val (c, t) = setup(connected = false)
        for (s in listOf(LedLinkState.DISCONNECTED, LedLinkState.SCANNING, LedLinkState.CONNECTING, LedLinkState.RECONNECTING)) {
            t.linkFlow.value = s; runCurrent()
            c.applyFrame(LedFrame(Rgb(s.ordinal, 1, 1), 255)); c.send(LedCommand.Order(ColorOrder.BGR)); c.send(LedCommand.Power(false))
            advanceTimeBy(1000)
        }
        assertEquals(0, t.writes.size); assertEquals(0, t.attempts)
        // várias reconexões: cada CONNECTED reenvia o estado completo (o último pedido)
        repeat(3) { round ->
            t.linkFlow.value = LedLinkState.CONNECTED; runCurrent()
            c.send(LedCommand.Power(true)); c.applyFrame(LedFrame(Rgb(10 + round, 20, 30), 255))
            advanceTimeBy(1000)
            val mark = t.writes.size
            assertTrue(t.packets().any { it == "A0 69 04 ${"%02X".format(10 + round)} 14 1E FF" })
            t.linkFlow.value = LedLinkState.RECONNECTING; runCurrent(); advanceTimeBy(500)
            assertEquals(mark, t.writes.size)
            t.linkFlow.value = LedLinkState.CONNECTED; runCurrent(); advanceTimeBy(500)
            val resync = t.packets().drop(mark)
            assertTrue(resync.contains("A0 62 01 01") && resync.contains("A0 63 01 BE"), "resync incompleto: $resync")
            assertTrue(resync.contains("A0 69 04 ${"%02X".format(10 + round)} 14 1E FF"))
            t.linkFlow.value = LedLinkState.DISCONNECTED; runCurrent()
        }
        assertEquals(0, t.writesWhileNotConnected)
    }

    @Test fun writeFailuresResyncCompletelyAndNeverSpinFasterThanTenHz() = runTest {
        val (c, t) = setup(); advanceTimeBy(1000)
        t.alwaysFail = true
        c.applyFrame(LedFrame(Rgb(5, 5, 5), 255))
        val a0 = t.attempts
        advanceTimeBy(5000)
        val attempts = t.attempts - a0
        assertTrue(attempts <= 52, "laço de reescrita rápido demais: $attempts tentativas em 5 s")
        assertTrue(attempts >= 10, "deveria insistir: $attempts")
        t.alwaysFail = false; advanceTimeBy(500)
        val last = t.packets().takeLast(6)
        assertTrue(last.contains("A0 62 01 01") && last.contains("A0 63 01 BE") && last.contains("A0 69 04 05 05 05 FF"), "sem reenvio completo: $last")
    }

    @Test fun failureInTheMiddleOfAMultiPacketRoundResendsEverythingNotJustTheTail() = runTest {
        val (c, t) = setup(connected = false)
        t.failRemaining = 0
        t.linkFlow.value = LedLinkState.CONNECTED; runCurrent()
        // primeiro pacote da rodada (consulta) ok; o 2º falha
        advanceTimeBy(1)
        val before = t.attempts
        t.failRemaining = 1
        advanceTimeBy(2000)
        val seq = t.packets()
        assertTrue(seq.contains("A0 62 01 01") && seq.contains("A0 63 01 BE") && seq.any { it.startsWith("A0 69 04") }, "estado completo ausente após falha: $seq (tentativas desde $before)")
    }

    @Test fun powerOffThenNothingElseUntilPowerOn_andFrameAfterPowerOffTurnsItOnByDesign() = runTest {
        val (c, t) = setup(); advanceTimeBy(1000)
        val n = t.writes.size
        c.send(LedCommand.Power(false)); advanceTimeBy(300)
        assertEquals(listOf("A0 62 01 00"), t.packets().drop(n))
        c.send(LedCommand.Solid(Rgb(1, 2, 3), 9)); c.send(LedCommand.Effect(0x0B)); advanceTimeBy(500)
        assertEquals(listOf("A0 62 01 00"), t.packets().drop(n), "desligada não pode receber efeito/cor")
        c.applyFrame(LedFrame(Rgb(255, 0, 0), 255)); advanceTimeBy(300)   // quadro de segurança religa a fita (por projeto)
        assertTrue(t.packets().drop(n).contains("A0 62 01 01"))
    }

    @Test fun orderIsOneShotSentOnceBeforeColorAndSurvivesDisconnectedPeriod() = runTest {
        val (c, t) = setup(connected = false)
        c.send(LedCommand.Order(ColorOrder.GBR)); c.applyFrame(LedFrame(Rgb(1, 1, 1), 255))
        advanceTimeBy(500); assertEquals(0, t.writes.size)
        t.linkFlow.value = LedLinkState.CONNECTED; runCurrent(); advanceTimeBy(1000)
        val p = t.packets()
        assertEquals(1, p.count { it == "A0 64 01 03" })
        assertTrue(p.indexOf("A0 64 01 03") < p.indexOfFirst { it.startsWith("A0 69") })
        repeat(5) { t.linkFlow.value = LedLinkState.RECONNECTING; runCurrent(); t.linkFlow.value = LedLinkState.CONNECTED; runCurrent(); advanceTimeBy(500) }
        assertEquals(1, t.packets().count { it == "A0 64 01 03" })
    }

    @Test fun commandsWithExtremeValuesNeverProduceInvalidPackets() = runTest {
        val (c, t) = setup(); advanceTimeBy(1000)
        c.send(LedCommand.Effect(0x0B))
        for (v in listOf(Int.MIN_VALUE, -1, 0, 1, 255, 256, Int.MAX_VALUE)) {
            c.send(LedCommand.Brightness(v)); c.send(LedCommand.EffectSpeed(v)); c.send(LedCommand.EffectLength(v)); c.send(LedCommand.Solid(Rgb(1, 2, 3), v))
            c.send(LedCommand.PixelCount(v)); c.send(LedCommand.IcType(StripIc.entries[(v and 7)]))
            c.applyFrame(LedFrame(Rgb(255, 255, 255), v)); c.applyFrame(LedFrame(Rgb(255, 255, 255), v, LedFrame.Bar(Float.NaN, emptyList())))
            advanceTimeBy(150)
        }
        advanceTimeBy(1000)
        for (p in t.packets()) {
            val b = p.split(" ").map { it.toInt(16) }
            assertEquals(0xA0, b[0]); if (b.size > 2) assertEquals(b.size - 3, b[2], "tamanho do pacote inconsistente: $p")
        }
        assertTrue(c.state.value.brightness in 0..255 && c.state.value.pixelCount in 1..2048)
    }

    @Test fun concurrentWritersKeepStateAtomicAndFinalStateIsSentExactly() = runTest {
        val (c, _) = setup(); advanceTimeBy(500)
        val bad = ConcurrentLinkedQueue<String>()
        val start = CountDownLatch(1)
        val stopFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val writers = List(4) { id ->
            thread {
                start.await()
                for (i in 0 until 20_000) {
                    val v = (id * 50 + i) % 250 + 1
                    when (i % 3) {
                        0 -> c.send(LedCommand.Solid(Rgb(v, v, v), v))
                        1 -> c.send(LedCommand.Solid(Rgb(v, v, v), v)).also { c.send(LedCommand.Effect(LedState.EFFECT_SOLID)) }
                        else -> c.send(LedCommand.Power(true))
                    }
                }
            }
        }
        val reader = thread {
            start.await()
            while (!stopFlag.get()) {
                val s = c.state.value
                if (s.color != Rgb(0, 220, 60) && s.effectId == LedState.EFFECT_SOLID && s.color.r != s.brightness) bad += "torn: ${s.color} ${s.brightness}"
            }
        }
        start.countDown(); writers.forEach { it.join(60_000) }; stopFlag.set(true); reader.join(10_000)
        assertTrue(bad.isEmpty(), "estado dilacerado: ${bad.take(3)}")
    }

    @Test fun applyFrameFromManyThreadsEndsConsistentAndSendsFinalColor() = runTest {
        val (c, t) = setup(); advanceTimeBy(500)
        val start = CountDownLatch(1)
        val ts = List(4) { id -> thread { start.await(); for (i in 0 until 5000) c.applyFrame(LedFrame(Rgb(id * 60 + 10, i % 256, 7), 255)) } }
        start.countDown(); ts.forEach { it.join(60_000) }
        advanceTimeBy(1000)
        val f = c.state.value.color
        assertEquals("A0 69 04 %02X %02X %02X FF".format(f.r, f.g, f.b), t.packets().last { it.startsWith("A0 69") })
    }

    @Test fun planPacketsIsIdempotentAndWellFormedUnderRandomStates() {
        val rnd = Random(77)
        repeat(5000) {
            fun m() = DeviceMirror(
                if (rnd.nextBoolean()) null else rnd.nextBoolean(), if (rnd.nextBoolean()) null else rnd.nextInt(0x90),
                if (rnd.nextBoolean()) null else Rgb(rnd.nextInt(256), 0, 0), if (rnd.nextBoolean()) null else rnd.nextInt(256),
                if (rnd.nextBoolean()) null else rnd.nextInt(11), if (rnd.nextBoolean()) null else rnd.nextInt(151), if (rnd.nextBoolean()) null else rnd.nextInt(256),
            )
            val want = LedState(
                power = rnd.nextBoolean(), color = Rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256)), brightness = rnd.nextInt(256),
                effectId = if (rnd.nextBoolean()) LedState.EFFECT_SOLID else rnd.nextInt(1, 0x8F), effectSpeed = rnd.nextInt(1, 11), effectLength = rnd.nextInt(1, 151),
            )
            val (pk, m2) = planPackets(m(), want)
            val (again, _) = planPackets(m2, want)
            assertTrue(again.isEmpty(), "plano não idempotente para $want")
            if (!want.power) assertTrue(pk.size <= 1 && pk.all { it[1].toInt() == 0x62 })
            pk.forEach { assertEquals(0xA0, it[0].toInt() and 0xFF); assertEquals(it.size - 3, it[2].toInt()) }
        }
    }
}
