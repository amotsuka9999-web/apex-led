package apexled.led

import apexled.core.ColorOrder
import apexled.core.LedCommand
import apexled.core.LedLinkState
import apexled.core.LedState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class Sp621eControllerRegressionAdversarialTest {

    @Test fun oneShotOrderCommandMustSurviveAFailedWrite() = runTest {
        val sent = ArrayList<String>()
        var failNext = false
        val transport = object : LedTransport {
            val l = MutableStateFlow(LedLinkState.CONNECTED)
            override val link: StateFlow<LedLinkState> = l
            override val deviceName = MutableStateFlow<String?>("x")
            override val notifications: SharedFlow<ByteArray> = MutableSharedFlow()
            override suspend fun write(data: ByteArray): Boolean {
                if (failNext) { failNext = false; return false }
                sent += data.joinToString(" ") { "%02X".format(it) }; return true
            }
        }
        val c = Sp621eController(backgroundScope, transport, LedState(power = true))
        runCurrent(); advanceTimeBy(1000)
        failNext = true
        c.send(LedCommand.Order(ColorOrder.GRB))
        advanceTimeBy(3000)
        assertTrue(sent.contains("A0 64 01 02"), "a ordem de cores GRB nunca chegou à fita: $sent")
    }
}
