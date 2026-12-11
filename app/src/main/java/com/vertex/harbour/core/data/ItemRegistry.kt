package com.vertex.harbour.core.data

import androidx.room.withTransaction
import com.vertex.harbour.core.db.AuditLogEntity
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.ItemEntity
import com.vertex.harbour.core.db.LabelCodes
import com.vertex.harbour.core.db.TagCodes
import com.vertex.harbour.core.sync.OpPayloads
import com.vertex.harbour.core.sync.appendOp
import com.vertex.harbour.core.sync.takeLeasedLabel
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

    /** No leased INV numbers left on this phone. Connect so it can lease more. Nothing was saved. */
    object NoLabels : RegisterResult

    /** The QR code can't be an item code ([reason], from [TagCodes.problem]). Nothing was saved. */
    data class InvalidTag(val reason: String) : RegisterResult

    /** Another item (named [itemName], maybe removed) already has this code, ignoring case. Nothing was saved. */
    data class TagInUse(val itemName: String) : RegisterResult
}

/**
 * Register items (admin only). An item's code is the next INV-NNNNNN label, or the content of a QR
 * code it already carries (user, 2026-12-11). The store barcode, when there is one, is reference only.
 */
interface ItemRegistry {
    /** For "you already have 3 of these" and name prefill. Read-only. */
    suspend fun productInfo(barcode: String): ProductInfo

    /** The item (removed ones too: codes are never reused) whose code is [code], ignoring case. */
    suspend fun itemWithCode(code: String): Item?

    /**
     * One transaction: the code is [tagCode] (a scanned QR) or else the next INV label; saves the
     * item and writes ITEM_REGISTERED.
     */
    suspend fun register(name: String, productBarcode: String?, admin: User, tagCode: String? = null): RegisterResult
}

class RoomItemRegistry(
    private val db: HarbourDatabase,
    private val clock: Clock,
    /**
     * True once the phone syncs with the Harbour server: labels then come only from server-leased
     * blocks, so they can't collide. False (no server yet): the local label_counter, as in v1.
     */
    private val useLeasedLabels: Boolean = false,
) : ItemRegistry {

    private val items = db.itemDao()
    private val labels = db.labelDao()
    private val audit = db.auditDao()

    override suspend fun productInfo(barcode: String): ProductInfo =
        ProductInfo(barcode, items.unitsOfProduct(barcode).map { it.toModel() })

    override suspend fun itemWithCode(code: String): Item? = items.findByCode(code)?.toModel()

    override suspend fun register(name: String, productBarcode: String?, admin: User, tagCode: String?): RegisterResult {
        require(admin.role == UserRole.Admin) { "Only an admin can register items" }
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return RegisterResult.InvalidName
        if (productBarcode != null) invalidBarcode(productBarcode)?.let { return it }
        if (tagCode != null) TagCodes.problem(tagCode)?.let { return RegisterResult.InvalidTag(it) }

        return db.withTransaction {
            val now = clock.millis()
            val code = when {
                tagCode != null -> {
                    items.entityByCode(tagCode)?.let { return@withTransaction RegisterResult.TagInUse(it.name) }
                    tagCode
                }
                useLeasedLabels -> db.takeLeasedLabel() ?: return@withTransaction RegisterResult.NoLabels
                else -> nextLabelCode()
            }
            val entity = ItemEntity(
                id = UUID.randomUUID().toString(),
                code = code,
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
            db.appendOp(
                OpPayloads.ITEM_REGISTERED,
                OpPayloads.itemRegistered(entity.id, entity.code, entity.name, productBarcode),
                admin.id, now,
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
