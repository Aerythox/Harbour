package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.Item

/** Result of looking up a scanned code. */
sealed interface ItemLookup {
    data class Found(val item: Item) : ItemLookup

    /**
     * The code is a store barcode recorded on [units] registered items. The session resolves it to
     * one of those units (user decision 2026-12-07; units from ItemRegistry.productInfo) and adds
     * that unit through its INV code.
     */
    data class StoreBarcode(val units: Int) : ItemLookup

    /** An admin removed this item (soft delete). Not added: "This item was removed. Ask an admin." */
    data class Removed(val code: String) : ItemLookup

    object Unknown : ItemLookup
}

/** Item lookups. Custody changes happen in [SessionRepository.close]. */
interface ItemRepository {
    /** [code] is matched exactly as scanned (trimmed, case kept). Removed items are not found. */
    suspend fun findByCode(code: String): Item?

    /**
     * Like [findByCode], but also tells a known store barcode apart from an unknown code, to choose
     * the message. Implementations without store barcodes can keep this default.
     */
    suspend fun lookup(code: String): ItemLookup =
        findByCode(code)?.let { ItemLookup.Found(it) } ?: ItemLookup.Unknown
}
