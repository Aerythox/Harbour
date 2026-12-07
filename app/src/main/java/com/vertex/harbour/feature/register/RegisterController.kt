package com.vertex.harbour.feature.register

import com.vertex.harbour.core.data.ItemRegistry
import com.vertex.harbour.core.data.RegisterResult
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

/** Register items, "Always INV" (user decision, 2026-12-07): every item gets the next INV label. */
enum class RegisterStep {
    /** Optionally scan the product's own barcode, for reference. */
    ScanBarcode,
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

    /** Back from the name step to scanning, dropping the scanned barcode. */
    fun rescanBarcode() {
        val current = _state.value
        if (current.step != RegisterStep.EnterName || current.busy) return
        _state.value = current.copy(step = RegisterStep.ScanBarcode, barcode = null, existingUnits = 0, error = null)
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
                registry.register(current.name, current.barcode, admin)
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
            }
        }
    }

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
