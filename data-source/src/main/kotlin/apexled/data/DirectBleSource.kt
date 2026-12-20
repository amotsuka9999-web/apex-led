package apexled.data

import android.content.Context
import apexled.core.Clock
import apexled.core.LedLinkState
import apexled.core.SourceKind
import apexled.core.SourceStatus
import apexled.core.Telemetry
import apexled.core.WheelDataSource
import apexled.core.WheelProfile
import apexled.core.withBatteryFrom
import apexled.data.ble.GattClient
import apexled.wheel.WheelDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Fonte principal: o app conecta direto à roda por BLE (FFE0/FFE1) e decodifica o protocolo nativo
 * (Gotway/Begode ou Veteran/Nosfet) — menor latência e nenhuma dependência de outros apps.
 *
 * ⚠ A roda aceita UMA conexão central por vez. Se o WheelLog (ou outro app) estiver conectado, esta fonte não
 * conseguirá conectar: feche o WheelLog antes. Sem teste em hardware até este commit.
 */
class DirectBleSource(
    context: Context,
    private val scope: CoroutineScope,
    private val address: String,
    private val decoder: WheelDecoder,
    private val profile: () -> WheelProfile,
    private val clock: Clock = Clock.SYSTEM,
) : WheelDataSource {
    override val kind = SourceKind.DIRECT_BLE
    private val gatt = GattClient(context, scope, "wheel")

    private val _status = MutableStateFlow<SourceStatus>(SourceStatus.Idle)
    override val status: StateFlow<SourceStatus> = _status.asStateFlow()
    private val _telemetry = MutableStateFlow<Telemetry?>(null)
    override val telemetry: StateFlow<Telemetry?> = _telemetry.asStateFlow()
    private val _model = MutableStateFlow<String?>(null)
    override val detectedModel: StateFlow<String?> = _model.asStateFlow()

    val rssi: StateFlow<Int?> get() = gatt.rssi

    private companion object { const val FAILED_AFTER_ATTEMPTS = 6 }

    private var jobs = emptyList<Job>()

    /** Frames que o decoder recusou com exceção (diagnóstico). */
    @Volatile var decodeErrors: Int = 0
        private set

    override fun start() {
        if (jobs.isNotEmpty()) return
        decoder.reset()
        _status.value = SourceStatus.Connecting("Conectando à roda…")
        jobs = listOf(
            scope.launch {
                combine(gatt.state, gatt.attempts, gatt.lastError) { st, attempts, err -> Triple(st, attempts, err) }.collect { (st, attempts, err) ->
                    _status.value = when (st) {
                        LedLinkState.CONNECTED -> SourceStatus.Connected(gatt.deviceName.value)
                        LedLinkState.CONNECTING -> SourceStatus.Connecting("Conectando à roda…")
                        LedLinkState.RECONNECTING ->
                            if (attempts >= FAILED_AFTER_ATTEMPTS) SourceStatus.Failed(
                                (err ?: "Sem resposta da roda") + ". Ainda tentando… (feche o WheelLog: a roda só aceita uma conexão)"
                            ) else SourceStatus.Connecting("Reconectando… ${err ?: "(a roda pode estar conectada ao WheelLog)"}")
                        LedLinkState.DISCONNECTED, LedLinkState.SCANNING ->
                            err?.let { SourceStatus.Failed(it) } ?: SourceStatus.Idle
                    }
                    if (st == LedLinkState.RECONNECTING) decoder.reset()
                }
            },
            scope.launch {
                gatt.notifications.collect { bytes ->
                    // Um frame corrompido nunca deve derrubar a coleta (nem o app).
                    val list = try { decoder.feed(bytes, clock.nowMs()) } catch (e: Exception) { decodeErrors++; emptyList() }
                    if (list.isNotEmpty()) {
                        _model.value = decoder.model ?: _model.value
                        _telemetry.value = list.last().withBatteryFrom(profile())
                    }
                }
            },
        )
        gatt.connect(address)
    }

    override fun stop() {
        jobs.forEach { it.cancel() }; jobs = emptyList()
        gatt.disconnect()
        _status.value = SourceStatus.Idle
        _telemetry.value = null
    }
}
