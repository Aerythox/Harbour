package com.vertex.harbour.core.data

import com.vertex.harbour.core.config.CardRule
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.toModel
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.sync.direct.CardHasher
import com.vertex.harbour.core.sync.direct.CardNumbers
import android.util.Log
import java.time.Clock

/**
 * Card sign-in from the card list downloaded from Directus (works offline once loaded). The tapped
 * UID is turned into each number the access system may store it as ([CardNumbers.candidates], in
 * the company's cardRules order),
 * hashed with this phone's key, and looked up; card numbers are never stored. If the candidates
 * match two different people the tap is refused, never guessed. Admins come only from
 * Directus (Harbour's people collection): there is no first-admin setup any more (user, 2026-12-10).
 */
class CachedCardRepository(
    db: HarbourDatabase,
    private val hasher: CardHasher,
    private val clock: Clock,
    private val cardRules: List<CardRule>,
) : CardRepository {
    private val sync = db.syncDao()

    override suspend fun lookup(uid: CardUid): CardLookup {
        val hashes = CardNumbers.candidates(uid.value, cardRules).map(hasher::hash)
        if (hashes.isEmpty()) return CardLookup.Unknown
        val matches = sync.cardMatches(hashes)
        val people = matches.map { it.userId }.distinct()
        if (people.size > 1) {
            // Two readings of one card belong to two people: refuse rather than sign in the wrong one.
            Log.w(TAG, "A tapped card matched ${people.size} people; refused")
            return CardLookup.Unknown
        }
        val person = sync.user(people.singleOrNull() ?: return CardLookup.Unknown) ?: return CardLookup.Unknown
        val user = person.toModel()
        return when {
            matches.none { it.validUntil >= clock.millis() } -> CardLookup.Inactive(user) // past its end date
            person.status == "ACTIVE" -> CardLookup.Registered(user)
            else -> CardLookup.Paused(user)
        }
    }

    private companion object {
        const val TAG = "HarbourCards"
    }
}
