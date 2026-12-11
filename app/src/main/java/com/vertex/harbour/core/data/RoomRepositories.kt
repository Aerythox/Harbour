package com.vertex.harbour.core.data

import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.toModel
import com.vertex.harbour.core.db.userOf
import com.vertex.harbour.core.db.userRoleOf
import com.vertex.harbour.core.model.Item
import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.nfc.CardUid

/** Item lookups against the on-device database. */
class RoomItemRepository(db: HarbourDatabase) : ItemRepository {
    private val items = db.itemDao()

    override suspend fun findByCode(code: String): Item? =
        items.findByCode(code)?.takeUnless { it.item.isDeleted }?.toModel()

    override suspend fun lookup(code: String): ItemLookup {
        items.findByCode(code)?.let {
            return if (it.item.isDeleted) ItemLookup.Removed(code) else ItemLookup.Found(it.toModel())
        }
        val units = items.countUnitsOfProduct(code)
        return if (units > 0) ItemLookup.StoreBarcode(units) else ItemLookup.Unknown
    }
}

/** Card lookups against the on-device database. Works offline: the database is on the phone. */
class RoomCardRepository(db: HarbourDatabase) : CardRepository {
    private val users = db.userDao()

    override suspend fun lookup(uid: CardUid): CardLookup {
        val row = users.cardWithUser(uid.value) ?: return CardLookup.Unknown
        val user = userOf(row.userId, row.userName, userRoleOf(row.userRole), row.userDisplayName, row.userGreetingName)
        return if (row.cardStatus == "ACTIVE" && row.userStatus == "ACTIVE") {
            CardLookup.Registered(user)
        } else {
            // A LOST or REVOKED card, or an INACTIVE user.
            CardLookup.Inactive(user)
        }
    }
}
