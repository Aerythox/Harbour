package com.vertex.harbour.feature.register

import com.vertex.harbour.core.data.ItemRegistry
import com.vertex.harbour.core.data.RegisterResult
import com.vertex.harbour.core.db.LabelCodes
import com.vertex.harbour.core.db.TagCodes
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Register items. An item gets the next INV label (user, 2026-12-07), or, through "Scan a QR code",
 * the content of a QR code it already carries as its code (user, 2026-12-11).
 */
enum class RegisterStep {
    /** Optionally scan the product's own barcode, for reference. Or choose "Scan a QR code". */
    ScanBarcode,
    /** Scan the item's own QR code: its content becomes the item's code. */
    ScanQr,
    EnterName,
    /** Saved. Show the new INV code so the label can be made and attached. */
    Registered,
}

data class RegisterState(
    val step: RegisterStep = RegisterStep.ScanBarcode,
    /** The store barcode scanned for reference, or null if skipped. */
    val barcode: String? = null,
    /** How many items are already registered with [barcode]. */
    val existingUnits: Int = 0,
    /** The accepted QR content that will be (or, once Registered, is) the item's code. Null: INV label. */
    val tagCode: String? = null,
    val name: String = "",
    val busy: Boolean = false,
    val error: String? = null,
    val registered: Item? = null,
    /** How many items were registered on this visit, for the "Register another" summary. */
    val registeredCount: Int = 0,
)

class RegisterController(
    private val admin: User,
    private val registry: ItemRegistry,
    scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(RegisterState())
    val state: StateFlow<RegisterState> = _state.asStateFlow()

    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val scope = CoroutineScope(scope.coroutineContext + job)

    fun onBarcodeScanned(raw: String) {
        val current = _state.value
        if (current.step != RegisterStep.ScanBarcode || current.busy) return

        val code = raw.trim()
        if (code.isEmpty()) return
        if (code.startsWith("INV-")) {
            _state.value = current.copy(
                error = "That's a Harbour label. Scan the product's own barcode, or tap No barcode.",
            )
            return
        }

        _state.value = current.copy(busy = true, error = null)
        scope.launch {
            val info = try {
                registry.productInfo(code)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.value = _state.value.copy(busy = false, error = "Couldn't check this barcode. Scan it again.")
                return@launch
            }
            _state.value = _state.value.copy(
                step = RegisterStep.EnterName,
                barcode = code,
                existingUnits = info.units.size,
                name = info.suggestedName ?: "",
                busy = false,
                error = null,
            )
        }
    }

    /** "Scan a QR code" on step 1. */
    fun scanQr() {
        val current = _state.value
        if (current.step != RegisterStep.ScanBarcode || current.busy) return
        _state.value = current.copy(step = RegisterStep.ScanQr, barcode = null, existingUnits = 0, tagCode = null, error = null)
    }

    /** Back from the QR step to step 1. */
    fun cancelQr() {
        val current = _state.value
        if (current.step != RegisterStep.ScanQr || current.busy) return
        _state.value = current.copy(step = RegisterStep.ScanBarcode, tagCode = null, error = null)
    }

    /** The camera read a QR code on the QR step. Accepted codes go on to the name. */
    fun onQrScanned(raw: String) {
        val current = _state.value
        if (current.step != RegisterStep.ScanQr || current.busy) return
        // Trimmed like session scans, so the code scans back the same way.
        val code = raw.trim()
        if (current.error != null && code == lastRejected) return // same bad code, still in view

        if (LabelCodes.isLabel(code.uppercase())) return reject(code, "That's a Harbour label. Scan the item's own QR code.")
        TagCodes.problem(code)?.let { return reject(code, "That's not a usable QR code: $it.") }

        _state.value = current.copy(busy = true, error = null)
        scope.launch {
            val taken = try {
                registry.itemWithCode(code)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.value = _state.value.copy(busy = false, error = "Couldn't check this QR code. Scan it again.")
                return@launch
            }
            if (taken != null) {
                lastRejected = code
                _state.value = _state.value.copy(busy = false, error = inUse(taken.name))
                return@launch
            }
            _state.value = _state.value.copy(
                step = RegisterStep.EnterName, tagCode = code, barcode = null, existingUnits = 0,
                name = "", busy = false, error = null,
            )
        }
    }

    /** The last QR rejected, so the camera seeing it again doesn't flicker the same error. */
    private var lastRejected: String? = null

    private fun reject(raw: String, message: String) {
        lastRejected = raw
        _state.value = _state.value.copy(error = message)
    }

    fun skipBarcode() {
        val current = _state.value
        if (current.step != RegisterStep.ScanBarcode || current.busy) return
        _state.value = current.copy(
            step = RegisterStep.EnterName,
            barcode = null,
            existingUnits = 0,
            name = "",
            error = null,
        )
    }

    /** Back from the name step to the scan step it came from (the QR step if a QR was used), dropping the scan. */
    fun rescanBarcode() {
        val current = _state.value
        if (current.step != RegisterStep.EnterName || current.busy) return
        lastRejected = null
        _state.value = current.copy(
            step = if (current.tagCode != null) RegisterStep.ScanQr else RegisterStep.ScanBarcode,
            barcode = null, existingUnits = 0, tagCode = null, error = null,
        )
    }

    fun onNameChange(name: String) {
        val current = _state.value
        if (current.step != RegisterStep.EnterName || current.busy) return
        _state.value = current.copy(name = name, error = null)
    }

    fun register() {
        val current = _state.value
        if (current.step != RegisterStep.EnterName || current.busy) return
        if (current.name.isBlank()) {
            _state.value = current.copy(error = "Type the item's name.")
            return
        }

        _state.value = current.copy(busy = true, error = null)
        scope.launch {
            val result = try {
                registry.register(current.name, current.barcode, admin, current.tagCode)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.value = _state.value.copy(
                    busy = false,
                    error = "Couldn't save. Nothing was registered. Try again.",
                )
                return@launch
            }
            _state.value = when (result) {
                is RegisterResult.Registered -> _state.value.copy(
                    step = RegisterStep.Registered,
                    registered = result.item,
                    registeredCount = _state.value.registeredCount + 1,
                    busy = false,
                )
                RegisterResult.InvalidName -> _state.value.copy(busy = false, error = "Type the item's name.")
                is RegisterResult.InvalidBarcode -> _state.value.copy(
                    busy = false,
                    error = "${result.reason}. Scan it again, or tap No barcode.",
                )
                RegisterResult.NoLabels -> _state.value.copy(
                    busy = false,
                    error = "This phone has no Harbour labels left. Connect to the network so it can get more, " +
                        "then try again, or register it with a QR code.",
                )
                is RegisterResult.InvalidTag -> _state.value.copy(busy = false, error = "That's not a usable QR code: ${result.reason}.")
                is RegisterResult.TagInUse -> _state.value.copy(busy = false, error = inUse(result.itemName))
            }
        }
    }

    private fun inUse(name: String) = "This QR code is already used by $name. Scan a different one."

    /** After a registration: start over for the next item. */
    fun registerAnother() {
        val current = _state.value
        if (current.step != RegisterStep.Registered) return
        _state.value = RegisterState(registeredCount = current.registeredCount)
    }

    fun close() {
        job.cancel()
        scope.cancel()
    }
}
