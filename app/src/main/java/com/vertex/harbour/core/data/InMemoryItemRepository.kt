package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.ItemStatus
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import java.util.concurrent.ConcurrentHashMap

/** Debug and test item store. [InMemorySessionRepository] applies custody changes to it. */
class InMemoryItemRepository(seed: List<Item> = DEBUG_ITEMS) : ItemRepository {

    private val byCode = ConcurrentHashMap(seed.associateBy { it.code })

    override suspend fun findByCode(code: String): Item? = byCode[code]

    /** The item as it is now, for the session store's checks. */
    internal fun current(code: String): Item? = byCode[code]

    internal fun put(item: Item) {
        byCode[item.code] = item
    }

    companion object {
        private val tester = User("debug-user", "Test User", UserRole.Regular)
        private val admin = User("debug-admin", "Test Admin", UserRole.Admin)

        val DEBUG_ITEMS = listOf(
            Item("i1", "INV-000001", "Cordless drill", ItemStatus.Available),
            Item("i2", "INV-000002", "Tape measure", ItemStatus.Available),
            Item("i3", "INV-000003", "Multimeter", ItemStatus.Held, holder = admin),
            Item("i4", "INV-000004", "Label printer", ItemStatus.Held, holder = tester),
            Item("i5", "INV-000005", "Stapler", ItemStatus.Unverified, holder = admin),
            Item("i6", "INV-000006", "Projector", ItemStatus.Missing),
            // Every item carries an INV label. Its store barcode 4800016644801 is seeded as
            // product_barcode in the Room debug data, to test "Scan the Harbour label instead".
            Item("i7", "INV-000007", "Scissors", ItemStatus.Available),
        )
    }
}
