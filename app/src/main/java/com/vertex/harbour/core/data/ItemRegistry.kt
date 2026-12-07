package com.vertex.harbour.core.data

import androidx.room.withTransaction
import com.vertex.harbour.core.db.AuditLogEntity
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.ItemEntity
import com.vertex.harbour.core.db.LabelCodes
import com.vertex.harbour.core.db.jsonOf
import com.vertex.harbour.core.db.toModel
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import java.time.Clock
import java.util.UUID

/** What is already registered under a store barcode scanned from a box. */
data class ProductInfo(
    val barcode: String,
    /** Items registered with this barcode, oldest first. Empty if none. */
    val units: List<Item>,
) {
    /** Prefill for the name field: the newest unit's name, if any. */
    val suggestedName: String? get() = units.lastOrNull()?.name
}

sealed interface RegisterResult {
    /** Saved as AVAILABLE. Print [item].code as its label and attach it now. */
    data class Registered(val item: Item) : RegisterResult

    /** The name is blank. Nothing was saved. */
    object InvalidName : RegisterResult

    /** The optional store barcode is blank, has spaces around it, or is an INV label. Nothing was saved. */
    data class InvalidBarcode(val reason: String) : RegisterResult
}

/**
 * Register items (admin only). Every item gets the next INV-NNNNNN label as its code; the store
 * barcode, when there is one, is reference data only.
 */
interface ItemRegistry {
    /** For "you already have 3 of these" and name prefill. Read-only. */
    suspend fun productInfo(barcode: String): ProductInfo

    /** One transaction: assigns the next INV code, saves the item and writes ITEM_REGISTERED. */
    suspend fun register(name: String, productBarcode: String?, admin: User): RegisterResult
}

class RoomItemRegistry(
    private val db: HarbourDatabase,
    private val clock: Clock,
) : ItemRegistry {

    private val items = db.itemDao()
    private val labels = db.labelDao()
    private val audit = db.auditDao()

    override suspend fun productInfo(barcode: String): ProductInfo =
        ProductInfo(barcode, items.unitsOfProduct(barcode).map { it.toModel() })

    override suspend fun register(name: String, productBarcode: String?, admin: User): RegisterResult {
        require(admin.role == UserRole.Admin) { "Only an admin can register items" }
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return RegisterResult.InvalidName
        if (productBarcode != null) invalidBarcode(productBarcode)?.let { return it }

        return db.withTransaction {
            val now = clock.millis()
            val entity = ItemEntity(
                id = UUID.randomUUID().toString(),
                code = nextLabelCode(),
                productBarcode = productBarcode,
                name = cleanName,
                status = "AVAILABLE",
                holderUserId = null,
                createdAt = now,
                updatedAt = now,
                statusChangedAt = now,
            )
            items.insert(entity)
            audit.insert(
                AuditLogEntity(
                    sessionId = null,
                    actorUserId = admin.id,
                    eventType = "ITEM_REGISTERED",
                    details = jsonOf(mapOf("itemId" to entity.id, "code" to entity.code, "productBarcode" to productBarcode)),
                    createdAt = now,
                ),
            )
            RegisterResult.Registered(items.findById(entity.id)!!.toModel())
        }
    }

    private fun invalidBarcode(code: String): RegisterResult.InvalidBarcode? = when {
        code.isBlank() -> RegisterResult.InvalidBarcode("The barcode is empty")
        code != code.trim() -> RegisterResult.InvalidBarcode("The barcode has spaces around it")
        LabelCodes.isLabel(code) || code.startsWith("INV-") ->
            RegisterResult.InvalidBarcode("This is a Harbour label, not a store barcode")
        else -> null
    }

    /** Inside a transaction. Never reuses a number, and skips any already taken. */
    private suspend fun nextLabelCode(): String {
        while (true) {
            check(labels.increment() == 1) { "label_counter row is missing" }
            val code = LabelCodes.format(labels.lastValue()!!)
            if (items.entityByCode(code) == null) return code
        }
    }
}
