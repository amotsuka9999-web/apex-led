package apexled.data.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import apexled.core.LedLinkState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Cliente GATT mínimo: conecta, descobre serviços, liga notificações em uma característica e escreve em outra
 * (UART FFE0/FFE1 das rodas Gotway/Veteran/Kingsong e do SP621E; Nordic UART e Inmotion via [GattLayout]).
 *
 * Robustez (auditoria, achado 7):
 *  - cada tentativa de conexão tem uma "geração"; callbacks de um GATT antigo (já fechado) são ignorados, então não
 *    derrubam a conexão nova nem agendam reconexões duplicadas;
 *  - tempo limite por tentativa ([CONNECT_TIMEOUT_MS]) — `connectGatt` pode nunca responder;
 *  - reconexão com recuo exponencial (1 s … 10 s) enquanto [connect] estiver ativo; [attempts] e [lastError] dizem
 *    à UI o que está acontecendo (mensagens em português via [GattErrors]);
 *  - uma única cadeia de leitura de RSSI, cancelada ao desconectar;
 *  - permissão revogada em uso (SecurityException) vira erro claro, não crash.
 */
@SuppressLint("MissingPermission") // permissões verificadas pela UI antes de conectar (BlePermissions)
class GattClient(
    private val context: Context,
    private val scope: CoroutineScope,
    @Suppress("unused") private val tag: String = "gatt",
    /**
     * Sempre escrever COM resposta. O SP621E/BanlanX descarta escritas sem resposta: o `uniled`
     * (banlanx device.py) usa `write_gatt_char(..., True)` e marca a versão sem resposta como "Do not use!".
     */
    private val alwaysWriteWithResponse: Boolean = false,
) {
    private val _state = MutableStateFlow(LedLinkState.DISCONNECTED)
    val state: StateFlow<LedLinkState> = _state.asStateFlow()

    private val _name = MutableStateFlow<String?>(null)
    val deviceName: StateFlow<String?> = _name.asStateFlow()

    private val _rssi = MutableStateFlow<Int?>(null)
    val rssi: StateFlow<Int?> = _rssi.asStateFlow()

    private val _notifications = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val notifications: SharedFlow<ByteArray> = _notifications.asSharedFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    /** Última causa de falha, em português; null quando conectado. */
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _attempts = MutableStateFlow(0)
    /** Falhas consecutivas desde a última conexão bem-sucedida. */
    val attempts: StateFlow<Int> = _attempts.asStateFlow()

    private val _services = MutableStateFlow<String?>(null)
    /** Serviços/características achados na última conexão, resumidos (ex.: "ffe0[ffe1] 180a[2a29]"), para diagnóstico. */
    val services: StateFlow<String?> = _services.asStateFlow()

    private val _layout = MutableStateFlow<GattLayout?>(null)
    /** Layout de serviços encontrado na última conexão (define o protocolo da roda). */
    val layout: StateFlow<GattLayout?> = _layout.asStateFlow()

    private val lock = Any()
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var characteristic: BluetoothGattCharacteristic? = null
    @Volatile private var writeCharacteristic: BluetoothGattCharacteristic? = null
    @Volatile private var wanted = false
    @Volatile private var generation = 0
    private var address: String? = null
    private var layouts: List<GattLayout> = listOf(GattLayout.UART)
    private var reconnectJob: Job? = null
    private var timeoutJob: Job? = null
    private var rssiJob: Job? = null
    private val writeMutex = Mutex()
    @Volatile private var pendingWrite: CompletableDeferred<Boolean>? = null

    /** Conecta e usa o primeiro layout de [layouts] que existir no aparelho. */
    fun connect(address: String, layouts: List<GattLayout> = listOf(GattLayout.UART)) {
        synchronized(lock) {
            this.address = address
            this.layouts = layouts
            wanted = true
            _attempts.value = 0
            reconnectJob?.cancel()
            openGatt()
        }
    }

    fun disconnect() {
        synchronized(lock) {
            wanted = false
            reconnectJob?.cancel(); timeoutJob?.cancel(); rssiJob?.cancel()
            teardown()
            _state.value = LedLinkState.DISCONNECTED
        }
    }

    private fun adapter(): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    /** Deve ser chamado com [lock]. */
    private fun openGatt() {
        val addr = address ?: return
        val adapter = adapter()
        if (adapter == null || !adapter.isEnabled) {
            _lastError.value = "Bluetooth desligado: ligue o Bluetooth do celular"
            failAndRetry(); return
        }
        teardown()
        val gen = ++generation
        _state.value = if (_attempts.value == 0) LedLinkState.CONNECTING else LedLinkState.RECONNECTING
        try {
            val device: BluetoothDevice = adapter.getRemoteDevice(addr)
            _name.value = runCatching { device.name }.getOrNull() ?: _name.value
            gatt = if (Build.VERSION.SDK_INT >= 23) device.connectGatt(context, false, callbackFor(gen), BluetoothDevice.TRANSPORT_LE)
            else device.connectGatt(context, false, callbackFor(gen))
        } catch (e: IllegalArgumentException) {
            _lastError.value = "Endereço Bluetooth inválido"; wanted = false; _state.value = LedLinkState.DISCONNECTED; return
        } catch (e: SecurityException) {
            _lastError.value = "Permissão de Bluetooth negada: conceda em Configurações do Android"
            wanted = false; _state.value = LedLinkState.DISCONNECTED; return
        }
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(CONNECT_TIMEOUT_MS)
            synchronized(lock) {
                if (gen == generation && wanted && _state.value != LedLinkState.CONNECTED) {
                    _lastError.value = "Sem resposta do dispositivo (tempo esgotado). Ele está ligado e por perto?"
                    failAndRetry()
                }
            }
        }
    }

    /** Fecha o GATT atual e invalida os callbacks dele. Deve ser chamado com [lock]. */
    private fun teardown() {
        generation++
        characteristic = null
        writeCharacteristic = null
        rssiJob?.cancel()
        gatt?.let { g -> runCatching { g.disconnect() }; runCatching { g.close() } }
        gatt = null
        pendingWrite?.complete(false)
    }

    /** Conta a falha, derruba o GATT e agenda a próxima tentativa. Deve ser chamado com [lock]. */
    private fun failAndRetry() {
        _attempts.value = _attempts.value + 1
        teardown()
        if (!wanted) { _state.value = LedLinkState.DISCONNECTED; return }
        _state.value = LedLinkState.RECONNECTING
        val wait = (1000L shl (_attempts.value - 1).coerceIn(0, 4)).coerceAtMost(MAX_BACKOFF_MS)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(wait)
            synchronized(lock) {
                if (wanted) try { openGatt() } catch (e: Exception) {
                    // Qualquer erro inesperado não pode parar a reconexão para sempre.
                    _lastError.value = "Erro ao reconectar (${e.javaClass.simpleName})"
                    failAndRetry()
                }
            }
        }
    }

    private fun callbackFor(gen: Int) = object : BluetoothGattCallback() {
        private fun stale() = gen != generation

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (stale()) { runCatching { g.close() }; return }
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                runCatching { g.discoverServices() }.onFailure { synchronized(lock) { if (!stale()) failAndRetry() } }
            } else {
                synchronized(lock) {
                    if (stale()) return
                    _lastError.value = GattErrors.describe(status)
                    failAndRetry()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (stale()) return
            fun short(u: UUID) = u.toString().let { if (it.endsWith("-0000-1000-8000-00805f9b34fb")) it.substring(4, 8) else it.substring(0, 8) }
            _services.value = runCatching {
                g.services.joinToString(" ") { sv -> short(sv.uuid) + "[" + sv.characteristics.joinToString(",") { short(it.uuid) } + "]" }
            }.getOrNull()
            var found: Triple<GattLayout, BluetoothGattCharacteristic, BluetoothGattCharacteristic>? = null
            if (status == BluetoothGatt.GATT_SUCCESS) for (l in layouts) {
                if (l.unless != null && g.getService(l.service)?.getCharacteristic(l.unless) != null) continue
                val n = g.getService(l.service)?.getCharacteristic(l.notify) ?: continue
                val w = g.getService(l.writeService)?.getCharacteristic(l.write) ?: continue
                found = Triple(l, n, w); break
            }
            if (found == null) {
                synchronized(lock) {
                    if (stale()) return
                    _lastError.value = "Este dispositivo não tem o serviço esperado (${layouts.joinToString { it.name }}): é a roda/fita certa?"
                    failAndRetry()
                }
                return
            }
            val (l, ch, w) = found
            _layout.value = l
            characteristic = ch
            writeCharacteristic = w
            runCatching { g.setCharacteristicNotification(ch, true) }
            val cccd = ch.getDescriptor(CCCD)
            if (cccd == null) { markReady(gen); return }
            val indicate = ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 &&
                ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
            val value = if (indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, value)
                else @Suppress("DEPRECATION") { cccd.value = value; g.writeDescriptor(cccd) }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (stale() || descriptor.uuid != CCCD) return
            if (status == BluetoothGatt.GATT_SUCCESS) markReady(gen)
            else synchronized(lock) {
                // Sem notificações a roda parece "conectada, mas muda": trata como falha e tenta de novo.
                if (stale()) return
                _lastError.value = "Não foi possível ativar as notificações do dispositivo (${GattErrors.describe(status)})"
                failAndRetry()
            }
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (stale()) return
            @Suppress("DEPRECATION") c.value?.let { _notifications.tryEmit(it.copyOf()) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (!stale()) _notifications.tryEmit(value.copyOf())
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (!stale()) pendingWrite?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (!stale() && status == BluetoothGatt.GATT_SUCCESS) _rssi.value = rssi
        }
    }

    private fun markReady(gen: Int) {
        synchronized(lock) {
            if (gen != generation) return
            timeoutJob?.cancel()
            _attempts.value = 0
            _lastError.value = null
            // Intervalo de conexão curto (~7,5–15 ms em vez de ~30–50 ms): cada escrita com resposta e cada
            // notificação chegam mais rápido. Gasta um pouco mais de bateria, só enquanto conectado.
            runCatching { gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
            _state.value = LedLinkState.CONNECTED
            rssiJob?.cancel()
            rssiJob = scope.launch {
                while (isActive && gen == generation && _state.value == LedLinkState.CONNECTED) {
                    runCatching { gatt?.readRemoteRssi() }
                    delay(RSSI_PERIOD_MS)
                }
            }
        }
    }

    /**
     * Escreve [data]. Usa escrita sem resposta quando a característica suporta (menor latência) — a menos que
     * [alwaysWriteWithResponse] — senão escrita com resposta, aguardando a confirmação. Serializada. Nunca lança.
     */
    suspend fun write(data: ByteArray): Boolean = writeMutex.withLock {
        val g = gatt ?: return false
        val ch = writeCharacteristic ?: return false
        if (_state.value != LedLinkState.CONNECTED) return false
        val canWrite = ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        val noResponse = (!alwaysWriteWithResponse || !canWrite) &&
            ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val waiter = CompletableDeferred<Boolean>()
        pendingWrite = if (noResponse) null else waiter
        val started = try {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(ch, data, type) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION") run { ch.writeType = type; ch.value = data; g.writeCharacteristic(ch) }
            }
        } catch (e: Exception) {   // SecurityException (permissão revogada), DeadObjectException…
            false
        }
        if (!started) return false
        if (noResponse) true else (withTimeoutOrNull(WRITE_TIMEOUT_MS) { waiter.await() } ?: false)
    }

    companion object {
        val FFE0: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        val FFE1: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val CONNECT_TIMEOUT_MS = 15_000L
        private const val MAX_BACKOFF_MS = 10_000L
        private const val RSSI_PERIOD_MS = 5_000L
        private const val WRITE_TIMEOUT_MS = 2_000L
    }
}

/**
 * Onde ficam as características de leitura (notificação) e escrita de um aparelho.
 * Fontes dos UUIDs: WheelLog, utils/Constants.kt.
 */
data class GattLayout(
    val name: String,
    val service: UUID,
    val notify: UUID,
    val writeService: UUID = service,
    val write: UUID = notify,
    /** Não usar este layout se o serviço tiver esta característica (desempate entre módulos parecidos). */
    val unless: UUID? = null,
) {
    companion object {
        private fun u(s: String) = UUID.fromString(s)
        /** UART FFE0/FFE1: Begode/Gotway, Leaperkim/Veteran, Nosfet, Kingsong e o SP621E. */
        val UART = GattLayout("FFE0/FFE1", u("0000ffe0-0000-1000-8000-00805f9b34fb"), u("0000ffe1-0000-1000-8000-00805f9b34fb"))
        /** Inmotion V5/V8/V10 (protocolo CAN): lê FFE0/FFE4 e escreve FFE5/FFE9. */
        val INMOTION_V1 = GattLayout(
            "Inmotion V1", u("0000ffe0-0000-1000-8000-00805f9b34fb"), u("0000ffe4-0000-1000-8000-00805f9b34fb"),
            u("0000ffe5-0000-1000-8000-00805f9b34fb"), u("0000ffe9-0000-1000-8000-00805f9b34fb"),
            // módulos com FFE1 (Begode, Leaperkim/Nosfet, Kingsong) ficam no UART mesmo que tenham FFE4/FFE5
            unless = u("0000ffe1-0000-1000-8000-00805f9b34fb"),
        )
        /** Inmotion V9/V11/V12/V13/V14/P6 (Nordic UART). */
        val INMOTION_V2 = GattLayout(
            "Inmotion V2", u("6e400001-b5a3-f393-e0a9-e50e24dcca9e"), u("6e400003-b5a3-f393-e0a9-e50e24dcca9e"),
            write = u("6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
        )
        /** Ordem de detecção para rodas: os mais específicos primeiro. */
        val WHEELS = listOf(INMOTION_V2, INMOTION_V1, UART)
    }
}
