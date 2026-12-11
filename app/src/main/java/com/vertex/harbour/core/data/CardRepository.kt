package com.vertex.harbour.core.data

import com.vertex.harbour.core.model.User
import com.vertex.harbour.core.nfc.CardUid

sealed interface CardLookup {
    data class Registered(val user: User) : CardLookup
    data class Inactive(val user: User) : CardLookup

    /** A valid card, but this person's Harbour access is switched off (People screen / Directus). */
    data class Paused(val user: User) : CardLookup
    object Unknown : CardLookup
}

/** Answers "whose card is this?". On the phone: the card list downloaded from Directus ([CachedCardRepository]). */
interface CardRepository {
    suspend fun lookup(uid: CardUid): CardLookup
}