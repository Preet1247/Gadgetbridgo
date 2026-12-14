package dev.wearbridge.app.ui.devices

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.wearbridge.app.AppContainer
import dev.wearbridge.app.devices.AuthKeySpec
import dev.wearbridge.app.devices.AuthKeys
import dev.wearbridge.app.devices.CredentialValue
import dev.wearbridge.app.devices.DemoWatch
import dev.wearbridge.app.devices.deleteCredentials
import dev.wearbridge.app.devices.replaceCredentials
import dev.wearbridge.core.bluetooth.ScanUnavailableException
import dev.wearbridge.core.model.ConnectionError
import dev.wearbridge.core.model.ConnectionState
import dev.wearbridge.core.model.DeviceException
import dev.wearbridge.core.model.DeviceFamily
import dev.wearbridge.core.model.DeviceModel
import dev.wearbridge.core.model.ScanCandidate
import dev.wearbridge.core.model.SupportLevel
import dev.wearbridge.core.protocol.engine.OperationTimeoutException
import dev.wearbridge.device.xiaomi.XiaomiDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

data class CandidateUi(val candidate: ScanCandidate, val model: DeviceModel?, val alreadyAdded: Boolean) {
    val canPair: Boolean get() = model != null && model.supportLevel != SupportLevel.DETECTION_ONLY && !alreadyAdded
}

enum class PairStep(val label: String) {
    KEY("Authentication key"),
    BONDING("Bluetooth pairing"),
    CONNECTING("Connecting"),
    AUTHENTICATING("Authenticating"),
    INITIALIZING("Reading device information"),
    DONE("Done"),
}

data class PairingUi(
    val candidate: ScanCandidate,
    val model: DeviceModel,
    val step: PairStep = PairStep.KEY,
    val running: Boolean = false,
    val keyError: String? = null,
    val error: ConnectionError? = null,
) {
    val keySpec: AuthKeySpec? get() = AuthKeys.specFor(model)
    val needsKey: Boolean get() = keySpec != null && model.family != DeviceFamily.SIMULATED
    val steps: List<PairStep>
        get() = buildList {
            if (needsKey) add(PairStep.KEY)
            if (model.bondBeforeConnect && model.family != DeviceFamily.SIMULATED) add(PairStep.BONDING)
            add(PairStep.CONNECTING); add(PairStep.AUTHENTICATING); add(PairStep.INITIALIZING); add(PairStep.DONE)
        }
}

data class ScanUi(
    val scanning: Boolean = false,
    val candidates: List<CandidateUi> = emptyList(),
    val scanError: ScanUnavailableException.Reason? = null,
    val pairing: PairingUi? = null,
)

class AddDeviceViewModel(private val c: AppContainer) : ViewModel() {
    private val _ui = MutableStateFlow(ScanUi())
    val ui: StateFlow<ScanUi> = _ui.asStateFlow()
    private val _paired = MutableSharedFlow<String>(extraBufferCapacity = 1)
    /** Emits the address of a successfully paired device. */
    val paired: SharedFlow<String> = _paired.asSharedFlow()

    private var scanJob: Job? = null
    private var pairJob: Job? = null

    fun startScan(durationMs: Long = 30_000) {
        if (scanJob?.isActive == true) return
        _ui.update { it.copy(scanning = true, scanError = null) }
        scanJob = viewModelScope.launch {
            try {
                val known = c.deviceManager.devices.value.map { it.address }.toSet()
                withTimeoutOrNull(durationMs) {
                    c.scanner.scan().collect { list ->
                        val mapped = list.map { cand ->
                            CandidateUi(cand, c.registry.match(cand)?.second, cand.address in known)
                        }.sortedWith(
                            compareByDescending<CandidateUi> { it.canPair }
                                .thenByDescending { it.model != null }
                                .thenByDescending { it.candidate.rssi ?: Int.MIN_VALUE },
                        )
                        _ui.update { it.copy(candidates = mapped) }
                    }
                }
            } catch (e: ScanUnavailableException) {
                _ui.update { it.copy(scanError = e.reason) }
            } finally {
                _ui.update { it.copy(scanning = false) }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
    }

    fun select(candidate: CandidateUi) {
        val model = candidate.model ?: return
        stopScan()
        _ui.update { it.copy(pairing = PairingUi(candidate.candidate, model)) }
    }

    fun addDemo() {
        val candidate = ScanCandidate(DemoWatch.ADDRESS, DemoWatch.NAME, rssi = null)
        _ui.update { it.copy(pairing = PairingUi(candidate, DemoWatch.model)) }
        pair("")
    }

    fun cancelPairing() {
        pairJob?.cancel()
        _ui.update { it.copy(pairing = null) }
    }

    fun pair(keyText: String) {
        val p = _ui.value.pairing ?: return
        if (pairJob?.isActive == true) return
        pairJob = viewModelScope.launch {
            val address = p.candidate.address
            val isDemo = address.equals(DemoWatch.ADDRESS, ignoreCase = true)
            try {
                updatePairing { it.copy(running = true, error = null, keyError = null) }
                AuthKeys.specFor(p.model)?.let { spec ->
                    val values = if (isDemo) {
                        listOf(CredentialValue(XiaomiDevice.AUTH_KEY_SECRET, DemoWatch.AUTH_KEY.copyOf()))
                    } else {
                        spec.parse(keyText)
                    }
                    if (values == null) {
                        updatePairing { it.copy(running = false, keyError = "Enter ${spec.hint}.") }
                        return@launch
                    }
                    c.secrets.replaceCredentials(address, spec, values)
                }
                if (!isDemo && p.model.bondBeforeConnect && !c.bonds.isBonded(address)) {
                    updatePairing { it.copy(step = PairStep.BONDING) }
                    c.bonds.bond(address)
                }
                updatePairing { it.copy(step = PairStep.CONNECTING) }
                val alias = p.candidate.name ?: p.model.displayName
                c.deviceManager.pair(address, p.model, alias) { state ->
                    val step = when (state) {
                        ConnectionState.Authenticating -> PairStep.AUTHENTICATING
                        ConnectionState.Initializing -> PairStep.INITIALIZING
                        ConnectionState.Ready -> PairStep.DONE
                        else -> null
                    }
                    if (step != null) updatePairing { it.copy(step = step) }
                }
                updatePairing { it.copy(step = PairStep.DONE, running = false) }
                _paired.tryEmit(address)
            } catch (e: CancellationException) {
                withContext(NonCancellable) { discardKeyIfNew(address, p.model) }
                throw e
            } catch (e: DeviceException) {
                discardKeyIfNew(address, p.model)
                updatePairing { it.copy(running = false, error = e.error) }
            } catch (e: OperationTimeoutException) {
                discardKeyIfNew(address, p.model)
                updatePairing { it.copy(running = false, error = ConnectionError.Timeout(e.operation)) }
            } catch (e: Exception) {
                discardKeyIfNew(address, p.model)
                updatePairing { it.copy(running = false, error = ConnectionError.ProtocolError(e.javaClass.simpleName)) }
            }
        }
    }

    /**
     * A failed first-time pairing must not leave its key behind: the device is not stored, so
     * nothing would ever delete it. Keys of devices that are already paired are kept.
     */
    private suspend fun discardKeyIfNew(address: String, model: DeviceModel) {
        if (c.deviceManager.devices.value.any { it.address.equals(address, ignoreCase = true) }) return
        AuthKeys.specFor(model)?.let { runCatching { c.secrets.deleteCredentials(address, it) } }
    }

    private fun updatePairing(f: (PairingUi) -> PairingUi) {
        _ui.update { s -> s.copy(pairing = s.pairing?.let(f)) }
    }

    override fun onCleared() {
        scanJob?.cancel()
    }
}
