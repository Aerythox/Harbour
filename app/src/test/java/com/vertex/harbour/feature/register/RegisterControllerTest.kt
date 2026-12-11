package com.vertex.harbour.feature.register

import com.vertex.harbour.core.data.ItemRegistry
import com.vertex.harbour.core.data.ProductInfo
import com.vertex.harbour.core.data.RegisterResult
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RegisterControllerTest {

    private val admin = User("admin-1", "Test Admin", UserRole.Admin)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val registry = FakeRegistry()
    private val controller = RegisterController(admin, registry, scope)

    @After
    fun tearDown() {
        controller.close()
        scope.cancel()
    }

    @Test
    fun scanningAKnownBarcodePrefillsTheNameAndCountsUnits() {
        registry.units["4800016644801"] = listOf(item("INV-000003", "Bond paper"), item("INV-000009", "Bond paper A4"))

        controller.onBarcodeScanned(" 4800016644801 ")

        val state = controller.state.value
        assertEquals(RegisterStep.EnterName, state.step)
        assertEquals("4800016644801", state.barcode)
        assertEquals(2, state.existingUnits)
        assertEquals("Bond paper A4", state.name)
    }

    @Test
    fun aHarbourLabelIsRejectedOnTheScanStep() {
        controller.onBarcodeScanned("INV-000007")

        val state = controller.state.value
        assertEquals(RegisterStep.ScanBarcode, state.step)
        assertTrue(state.error!!.startsWith("That's a Harbour label"))
        assertEquals(0, registry.productInfoCalls)
    }

    @Test
    fun noBarcodeRegistersWithoutOne() {
        controller.skipBarcode()
        controller.onNameChange("Ladder")
        controller.register()

        val state = controller.state.value
        assertEquals(RegisterStep.Registered, state.step)
        assertEquals("INV-000001", state.registered!!.code)
        assertEquals(1, state.registeredCount)
        assertEquals(listOf(Triple("Ladder", null as String?, admin)), registry.registered)
    }

    @Test
    fun blankNameIsCaughtBeforeSaving() {
        controller.skipBarcode()
        controller.onNameChange("   ")
        controller.register()

        assertEquals("Type the item's name.", controller.state.value.error)
        assertTrue(registry.registered.isEmpty())
    }

    @Test
    fun aSaveFailureKeepsTheNameAndSaysNothingWasRegistered() {
        registry.failRegister = true
        controller.skipBarcode()
        controller.onNameChange("Ladder")
        controller.register()

        val state = controller.state.value
        assertEquals(RegisterStep.EnterName, state.step)
        assertEquals("Ladder", state.name)
        assertEquals("Couldn't save. Nothing was registered. Try again.", state.error)
        assertEquals(false, state.busy)
    }

    @Test
    fun anInvalidBarcodeFromTheRegistryIsExplained() {
        registry.invalidBarcodeReason = "That barcode has spaces around it"
        controller.onBarcodeScanned("123")
        controller.onNameChange("Ladder")
        controller.register()

        assertEquals(
            "That barcode has spaces around it. Scan it again, or tap No barcode.",
            controller.state.value.error,
        )
    }

    @Test
    fun registerAnotherStartsOverAndKeepsTheCount() {
        controller.skipBarcode()
        controller.onNameChange("Ladder")
        controller.register()
        controller.registerAnother()
        controller.skipBarcode()
        controller.onNameChange("Bucket")
        controller.register()

        val state = controller.state.value
        assertEquals("INV-000002", state.registered!!.code)
        assertEquals(2, state.registeredCount)
    }

    @Test
    fun rescanDropsTheScannedBarcode() {
        controller.onBarcodeScanned("123")
        controller.rescanBarcode()

        val state = controller.state.value
        assertEquals(RegisterStep.ScanBarcode, state.step)
        assertNull(state.barcode)
        assertEquals(0, state.existingUnits)
    }

    @Test
    fun aSecondTapOfRegisterWhileSavingIsIgnored() {
        val gate = CompletableDeferred<Unit>()
        registry.registerGate = gate
        controller.skipBarcode()
        controller.onNameChange("Ladder")
        controller.register()
        controller.register()
        gate.complete(Unit)

        assertEquals(1, registry.registered.size)
    }

    @Test
    fun registeredThisTimeWording() {
        assertEquals("1 item registered this time", registeredThisTimeText(1))
        assertEquals("3 items registered this time", registeredThisTimeText(3))
    }

    @Test
    fun aQrCodeBecomesTheItemsCode() {
        controller.scanQr()
        assertEquals(RegisterStep.ScanQr, controller.state.value.step)

        controller.onQrScanned(" ASSET-7781 ")
        assertEquals(RegisterStep.EnterName, controller.state.value.step)
        assertEquals("ASSET-7781", controller.state.value.tagCode)

        controller.onNameChange("Projector")
        controller.register()

        val state = controller.state.value
        assertEquals(RegisterStep.Registered, state.step)
        assertEquals("ASSET-7781", state.registered!!.code)
        assertEquals("ASSET-7781", registry.tags.single())
    }

    @Test
    fun aQrCodeAlreadyInUseOrReservedStaysOnTheQrStep() {
        registry.taken["ASSET-1"] = item("ASSET-1", "Old projector")
        controller.scanQr()

        controller.onQrScanned("ASSET-1")
        assertEquals(RegisterStep.ScanQr, controller.state.value.step)
        assertEquals("This QR code is already used by Old projector. Scan a different one.", controller.state.value.error)

        controller.onQrScanned("inv-000004")
        assertTrue(controller.state.value.error!!.startsWith("That's a Harbour label"))

        controller.onQrScanned("INV-ABC")
        assertTrue(controller.state.value.error!!.contains("kept for Harbour labels"))
        assertNull(controller.state.value.tagCode)
    }

    @Test
    fun scanAgainFromTheNameReturnsToTheQrStepAndBackReturnsToStepOne() {
        controller.scanQr()
        controller.onQrScanned("ASSET-2")
        controller.rescanBarcode()
        assertEquals(RegisterStep.ScanQr, controller.state.value.step)
        assertNull(controller.state.value.tagCode)

        controller.cancelQr()
        assertEquals(RegisterStep.ScanBarcode, controller.state.value.step)
    }

    private fun item(code: String, name: String) = Item(code.lowercase(), code, name, ItemStatus.Available)

    private class FakeRegistry : ItemRegistry {
        val units = mutableMapOf<String, List<Item>>()
        val registered = mutableListOf<Triple<String, String?, User>>()
        var productInfoCalls = 0
        var failRegister = false
        var invalidBarcodeReason: String? = null
        var registerGate: CompletableDeferred<Unit>? = null
        val taken = mutableMapOf<String, Item>()
        val tags = mutableListOf<String>()

        override suspend fun itemWithCode(code: String): Item? = taken[code]

        override suspend fun productInfo(barcode: String): ProductInfo {
            productInfoCalls++
            return ProductInfo(barcode, units[barcode].orEmpty())
        }

        override suspend fun register(name: String, productBarcode: String?, admin: User, tagCode: String?): RegisterResult {
            registerGate?.await()
            if (failRegister) throw IOException("disk full")
            invalidBarcodeReason?.let { return RegisterResult.InvalidBarcode(it) }
            if (name.isBlank()) return RegisterResult.InvalidName
            registered += Triple(name, productBarcode, admin)
            tagCode?.let { tags += it }
            val code = tagCode ?: "INV-%06d".format(registered.size)
            return RegisterResult.Registered(Item(code.lowercase(), code, name.trim(), ItemStatus.Available))
        }
    }
}
