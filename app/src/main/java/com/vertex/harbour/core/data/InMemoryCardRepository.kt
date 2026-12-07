package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.model.UserRole
import com.vertex.harbour.core.nfc.CardUid

class InMemoryCardRepository : CardRepository {

    private val users = mapOf(
        "DEBUG0001" to User("debug-user", "Test User", UserRole.Regular),
        "DEBUG0002" to User("debug-admin", "Test Admin", UserRole.Admin),
        // Add your real card here (its UID is shown when a tap is rejected in a debug build):
        // "04A1B2C3" to User("me", "Tester", UserRole.Admin),
    )

    override suspend fun lookup(uid: CardUid): CardLookup =
        users[uid.value]?.let { CardLookup.Registered(it) } ?: CardLookup.Unknown
}