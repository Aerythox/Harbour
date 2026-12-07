package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.nfc.CardUid

sealed interface CardLookup {
    data class Registered(val user: User) : CardLookup
    data class Inactive(val user: User) : CardLookup
    object Unknown : CardLookup
}

/** Answers "whose card is this?". Today in-memory; later a Room cache filled from the Ktor API. */
interface CardRepository {
    suspend fun lookup(uid: CardUid): CardLookup
}