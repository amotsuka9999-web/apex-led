package apexled.app

import android.content.Context
import android.util.Log
import apexled.app.alerts.AlertTracker
import apexled.app.alerts.Alerter
import apexled.app.alerts.AppAlert
import apexled.app.data.AppSettings
import apexled.app.data.SettingsRepository
import apexled.app.service.ConnectionService
import apexled.core.Clock
import apexled.core.LedController
import apexled.core.LedLinkState
import apexled.core.LedState
import apexled.core.SourceKind
import apexled.core.SourceStatus
import apexled.core.Telemetry
import apexled.core.WheelDataSource
import apexled.core.WheelHealth
import apexled.core.WheelModel
import apexled.core.WheelProfile
import apexled.core.restore
import apexled.core.wheelHealth
import apexled.core.withBatteryFrom
import apexled.data.BleLedTransport
import apexled.data.DirectBleSource
import apexled.data.SimulatorSource
import apexled.data.WheelLogBridgeSource
import apexled.data.ble.BlePermissions
import apexled.data.ble.GattClient
import apexled.led.FakeLedController
import apexled.led.Sp621eController
import apexled.safety.SafetyDriver
import apexled.safety.SafetyOutput
import apexled.wheel.AutoDecoder
import apexled.wheel.GotwayConfig
import apexled.wheel.GotwayDecoder
import apexled.wheel.VeteranConfig
import apexled.wheel.VeteranDecoder
import apexled.wheel.WheelDecoder
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Como a fita deve ser descrita ao usuário (nunca "ok" se não estiver mesmo falando com o SP621E). */
enum class LedUi { SIMULATED, NEEDS_PERMISSION, NOT_CHOSEN, DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING }

/**
 * Dono de todo o estado de execução. Vive no processo (não na Activity), então a roda e a fita continuam
 * conectadas e o motor de segurança continua rodando com a tela apagada, desde que o [ConnectionService]
 * (primeiro plano) mantenha o processo vivo.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppGraph(private val context: Context) {
    /** Exceções não tratadas viram aviso na tela (e log) em vez de derrubar o app com a fita no meio de um alerta. */
    private val handler = CoroutineExceptionHandler { _, t ->
        Log.e("ApexLed", "Erro não tratado em corrotina", t)
        _notices.value = "Erro interno (${t.javaClass.simpleName}). O app continua; se repetir, reconecte."
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
    private val clock = Clock.SYSTEM
    private val repo = SettingsRepository(context)
    private val alerter = Alerter(context)

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    /** Atualização atômica: chamadas simultâneas (UI, coletores de fundo) não perdem alterações. */
    fun update(transform: (AppSettings) -> AppSettings) { _settings.update(transform) }

    /** Edita o perfil ativo (valores crus; inválidos são sinalizados pela UI e saneados só na execução). */
    fun updateProfile(transform: (WheelProfile) -> WheelProfile) = update { s ->
        s.copy(profiles = s.profiles.map { if (it.id == s.activeProfileId) transform(it) else it })
    }

    // ---- permissões ---------------------------------------------------------------------------

    private val _permission = MutableStateFlow(BlePermissions.hasAll(context))
    val permissionGranted: StateFlow<Boolean> = _permission.asStateFlow()

    /** Chame ao voltar para o app (o usuário pode ter concedido/revogado nas Configurações do Android). */
    fun refreshPermission() { _permission.value = BlePermissions.hasAll(context) }

    // ---- LED ----------------------------------------------------------------------------------

    val fakeLed = FakeLedController()
    private val gattLed = GattClient(context, scope, "led")
    private val realLed: Sp621eController by lazy {
        Sp621eController(scope, BleLedTransport(gattLed), initial = _settings.value.led).also {
            scope.launch { it.notices.collect { msg -> _notices.value = msg } }
        }
    }
    private val _led = MutableStateFlow<LedController>(fakeLed)
    val led: StateFlow<LedController> = _led.asStateFlow()

    val ledState: StateFlow<LedState> = _led.flatMapLatest { it.state }.stateIn(scope, SharingStarted.Eagerly, LedState())
    val ledName: StateFlow<String?> = _led.flatMapLatest { it.deviceName }.stateIn(scope, SharingStarted.Eagerly, null)
    val gattRssi get() = gattLed.rssi
    val ledError: StateFlow<String?> get() = gattLed.lastError

    /** Estado honesto da fita, derivado da configuração + permissão + link REAL (não do controlador simulado). */
    val ledUi: StateFlow<LedUi> = combine(_settings, _permission, gattLed.state) { s, perm, link ->
        when {
            s.ledSimulated -> LedUi.SIMULATED
            !perm -> LedUi.NEEDS_PERMISSION
            s.ledAddress == null -> LedUi.NOT_CHOSEN
            else -> when (link) {
                LedLinkState.CONNECTED -> LedUi.CONNECTED
                LedLinkState.CONNECTING, LedLinkState.SCANNING -> LedUi.CONNECTING
                LedLinkState.RECONNECTING -> LedUi.RECONNECTING
                LedLinkState.DISCONNECTED -> LedUi.DISCONNECTED
            }
        }
    }.stateIn(scope, SharingStarted.Eagerly, LedUi.SIMULATED)

    private val _notices = MutableStateFlow<String?>(null)
    /** Último aviso para o usuário. */
    val notice: StateFlow<String?> = _notices.asStateFlow()
    fun clearNotice() { _notices.value = null }

    fun setLedSimulated(simulated: Boolean) {
        update { it.copy(ledSimulated = simulated) }
        if (simulated) {
            gattLed.disconnect()
            switchLed(fakeLed)
        } else {
            // Já passa a controlar o controlador REAL (mesmo desconectado): o estado é reenviado ao conectar.
            switchLed(realLed)
            val s = _settings.value
            if (s.ledAddress != null) connectLed(s.ledAddress, s.ledName)
        }
    }

    fun connectLed(address: String, name: String?) {
        refreshPermission()
        if (!_permission.value) { _notices.value = "Conceda a permissão de Bluetooth para conectar à fita."; return }
        update { it.copy(ledAddress = address, ledName = name, ledSimulated = false) }
        switchLed(realLed)
        gattLed.connect(address)
        ConnectionService.start(context, this)
    }

    fun disconnectLed() {
        // Se a segurança está controlando a fita, devolve o estado manual ANTES de cortar o link.
        driver.release(_led.value)
        gattLed.disconnect()
    }

    private fun switchLed(target: LedController) {
        val previous = _led.value
        if (previous === target) return
        val s = previous.state.value
        _led.value = target
        target.restore(s)
    }

    // ---- roda ---------------------------------------------------------------------------------

    private val _source = MutableStateFlow<WheelDataSource?>(null)
    val source: StateFlow<WheelDataSource?> = _source.asStateFlow()
    var simulator: SimulatorSource? = null
        private set

    val sourceStatus: StateFlow<SourceStatus> = _source.flatMapLatest { it?.status ?: flowOf(SourceStatus.Idle) }
        .stateIn(scope, SharingStarted.Eagerly, SourceStatus.Idle)

    val detectedModel: StateFlow<String?> = _source.flatMapLatest { it?.detectedModel ?: flowOf(null) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    val telemetry: StateFlow<Telemetry?> = combine(
        _source.flatMapLatest { it?.telemetry ?: flowOf(null) }, _settings.map { it.activeProfile },
    ) { t, p -> t?.withBatteryFrom(p) }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Nota sobre a ponte WheelLog (remetente verificado? quantos broadcasts foram descartados?). */
    val bridgeNote: StateFlow<String?> = _source.flatMapLatest { src ->
        val b = src as? WheelLogBridgeSource ?: return@flatMapLatest flowOf(null)
        combine(b.rejected, b.senderVerified) { rej, ver ->
            buildString {
                if (ver == false) append("Android abaixo do 14: não dá para confirmar que os dados vêm do WheelLog. ")
                if (rej > 0) append("$rej broadcast(s) ignorado(s) por não parecerem do WheelLog.")
            }.ifBlank { null }
        }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** "Conectado" só é "ok" se os dados estão chegando (recalculado a cada 250 ms). */
    private val _wheelHealth = MutableStateFlow(WheelHealth.OFF)
    val wheelHealth: StateFlow<WheelHealth> = _wheelHealth.asStateFlow()

    /** Inicia a fonte escolhida. [userInitiated] false = retomada automática (não regrava a preferência). */
    fun startSource(userInitiated: Boolean = true) {
        teardownSource()
        val s = _settings.value
        val profile = { _settings.value.activeProfile }
        val src: WheelDataSource? = when (s.source) {
            SourceKind.SIMULATOR -> SimulatorSource(scope, profile, clock).also { simulator = it }
            SourceKind.DIRECT_BLE -> {
                refreshPermission()
                val addr = s.wheelAddress
                when {
                    addr == null -> { _notices.value = "Escolha a roda na lista antes de conectar."; null }
                    !_permission.value -> { _notices.value = "Conceda a permissão de Bluetooth para conectar à roda."; null }
                    else -> DirectBleSource(context, scope, addr, decoderFor(s.activeProfile), profile, clock)
                }
            }
            SourceKind.WHEELLOG_BRIDGE -> WheelLogBridgeSource(context, clock)
        }
        if (src == null) return
        _source.value = src
        src.start()
        if (userInitiated) update { it.copy(sessionActive = s.source != SourceKind.SIMULATOR) }
        ConnectionService.start(context, this)
    }

    private fun teardownSource() {
        _source.value?.stop()
        _source.value = null
        simulator = null
    }

    /** Parada pedida pelo usuário: devolve a fita e não retoma sozinho ao reabrir. */
    fun stopSource() {
        teardownSource()
        update { it.copy(sessionActive = false) }
    }

    private fun decoderFor(p: WheelProfile): WheelDecoder = when (p.model) {
        WheelModel.NOSFET_APEX -> VeteranDecoder(VeteranConfig(calibration = p.pwmCalibration))
        WheelModel.BEGODE_A2 -> GotwayDecoder(GotwayConfig(voltageScale = p.voltageScale, calibration = p.pwmCalibration))
        WheelModel.CUSTOM -> AutoDecoder(
            GotwayDecoder(GotwayConfig(voltageScale = p.voltageScale, calibration = p.pwmCalibration)),
            VeteranDecoder(VeteranConfig(calibration = p.pwmCalibration)),
        )
    }

    /** Há algo conectado que exige manter o processo vivo? (usado pelo serviço em primeiro plano) */
    val needsForeground: StateFlow<Boolean> = combine(_source, sourceStatus, ledUi) { src, st, led ->
        val wheel = src != null && src.kind != SourceKind.SIMULATOR && st !is SourceStatus.Idle
        val ledReal = led == LedUi.CONNECTED || led == LedUi.CONNECTING || led == LedUi.RECONNECTING
        wheel || ledReal
    }.stateIn(scope, SharingStarted.Eagerly, false)

    // ---- segurança ----------------------------------------------------------------------------

    private val driver = SafetyDriver(onError = { t ->
        Log.e("ApexLed", "Erro no motor de segurança", t)
        _notices.value = "Erro no motor de segurança (${t.javaClass.simpleName}); fita em estado de falha."
    })
    private val _safety = MutableStateFlow<SafetyOutput?>(null)
    /** Saída do motor de segurança; null quando ele não está controlando a fita. */
    val safety: StateFlow<SafetyOutput?> = _safety.asStateFlow()

    /** true enquanto o motor de segurança está dono da fita (a UI manual fica bloqueada). */
    val safetyDriving: StateFlow<Boolean> = _safety.map { it != null }.stateIn(scope, SharingStarted.Eagerly, false)

    private val _alerts = MutableStateFlow<Set<AppAlert>>(emptySet())
    /** Alertas ativos para o piloto (fita/roda caíram, margem esgotada). */
    val alerts: StateFlow<Set<AppAlert>> = _alerts.asStateFlow()

    private suspend fun safetyLoop() {
        val tracker = AlertTracker()
        while (scope.isActive) {
            delay(TICK_MS)
            try {
                val now = clock.nowMs()
                val set = _settings.value
                val src = _source.value
                val status = sourceStatus.value
                val health = wheelHealth(status, telemetry.value, now, set.safety.signalTimeoutMs)
                _wheelHealth.value = health
                val active = set.safety.enabled && src != null && status !is SourceStatus.Idle
                val out = driver.tick(active, telemetry.value, now, set.activeProfile, set.safety, _led.value)
                _safety.value = out

                val ledProblem = !set.ledSimulated && ledUi.value != LedUi.CONNECTED
                val next = tracker.update(now, out != null, ledProblem, health, out?.flashing == true)
                val prev = _alerts.value
                if (next != prev) {
                    _alerts.value = next
                    alerter.onAlerts(prev, next, set.hapticAlerts, now)
                }
            } catch (t: Throwable) {
                // O loop NUNCA pode morrer em silêncio: registra e segue no próximo tick.
                Log.e("ApexLed", "Erro no ciclo de segurança", t)
                _notices.value = "Erro no ciclo de segurança (${t.javaClass.simpleName}); tentando de novo."
            }
        }
    }

    // ---- ciclo de vida ------------------------------------------------------------------------

    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch {
            val loadedSettings = try { repo.load() } catch (e: Exception) {
                Log.e("ApexLed", "Falha ao ler configurações; usando padrões", e)
                AppSettings()
            }
            _settings.value = loadedSettings
            fakeLed.restore(loadedSettings.led)
            refreshPermission()
            if (!loadedSettings.ledSimulated) {
                switchLed(realLed)
                val addr = loadedSettings.ledAddress
                if (addr != null && _permission.value) { gattLed.connect(addr); ConnectionService.start(context, this@AppGraph) }
            }
            _loaded.value = true
            // Retomada: se o app foi morto/fechado com a roda conectada, reconecta sozinho.
            if (loadedSettings.sessionActive && loadedSettings.source != SourceKind.SIMULATOR) startSource(userInitiated = false)
            _settings.drop(1).debounce(600).collect { runCatching { repo.save(it) } }
        }
        scope.launch { safetyLoop() }
        // guarda o estado manual da fita nas configurações (só quando a segurança não está controlando)
        scope.launch {
            ledState.debounce(800).collect { st ->
                if (_safety.value == null && _loaded.value) update { it.copy(led = st.copy(bar = null)) }
            }
        }
    }

    /**
     * Parada total, em ordem: para a roda, DEVOLVE a fita ao estado manual, espera o envio sair e só então
     * corta o Bluetooth da fita (senão a última cor de segurança ficaria presa na fita).
     */
    fun stopAll() {
        stopSource()
        scope.launch {
            driver.release(_led.value)
            _safety.value = null
            delay(RELEASE_FLUSH_MS)
            gattLed.disconnect()
        }
    }

    companion object {
        const val TICK_MS = 100L
        private const val RELEASE_FLUSH_MS = 400L
    }
}
