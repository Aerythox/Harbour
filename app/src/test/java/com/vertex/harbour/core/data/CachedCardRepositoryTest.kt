package com.vertex.harbour.core.data

import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.db.TestDatabase
import com.vertex.harbour.core.nfc.CardUid
import com.vertex.harbour.core.sync.CachedCard
import com.vertex.harbour.core.sync.RoomCardCache
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Made-up people and card numbers only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CachedCardRepositoryTest {
    private lateinit var db: HarbourDatabase
    private lateinit var cards: CachedCardRepository
    private val clock = Clock.fixed(Instant.ofEpochMilli(10_000), ZoneOffset.UTC)
    private val hash: (String) -> String = { "h($it)" }

    @Before fun setUp() = runBlocking {
        db = TestDatabase.inMemory()
        cards = CachedCardRepository(db, hash, clock, com.vertex.harbour.core.config.CardRule.entries)
        RoomCardCache(db).replaceAll(
            listOf(
                // Made-up UID 04A1B2C3 = site 178, card 41220 -> 17841220 (CardNumbers.fromUid).
                CachedCard(hash("17841220"), "h-alex", "Alex P.", "Alex", "ADMIN", "ACTIVE", Long.MAX_VALUE),
                CachedCard(hash("1001"), "h-sam", "Sam R.", "Sam", "USER", "INACTIVE", Long.MAX_VALUE),
                CachedCard(hash("1002"), "h-jo", "Jo L.", "Jo", "USER", "ACTIVE", 5_000), // ended
            ),
            at = 1,
        )
    }

    @After fun tearDown() = db.close()

    @Test fun aCachedCardSignsInByItsAccessNumber() = runBlocking {
        val result = cards.lookup(CardUid("04A1B2C3")) as CardLookup.Registered
        assertEquals("h-alex", result.user.id)
        assertEquals("Alex P.", result.user.displayName)
        assertTrue(result.user.role == com.vertex.harbour.core.model.UserRole.Admin)
    }

    @Test fun pausedExpiredAndUnknownCardsAreTold() = runBlocking {
        assertTrue(cards.lookup(CardUid("E90300")) is CardLookup.Paused)    // 1001
        assertTrue(cards.lookup(CardUid("EA0300")) is CardLookup.Inactive)  // 1002, past its end date
        assertEquals(CardLookup.Unknown, cards.lookup(CardUid("B80B00")))   // 3000, not in the list
    }

    @Test fun aCardStoredAsItsWholeUidSignsInEitherByteOrder() = runBlocking {
        RoomCardCache(db).replaceAll(
            listOf(
                CachedCard(hash("3283263748"), "h-kim", "Kim T.", "Kim", "USER", "ACTIVE", Long.MAX_VALUE), // C3B2A104 reversed
                CachedCard(hash("287454020"), "h-lou", "Lou V.", "Lou", "USER", "ACTIVE", Long.MAX_VALUE),  // 11223344 as shown
            ),
            at = 2,
        )
        assertEquals("h-kim", (cards.lookup(CardUid("04A1B2C3")) as CardLookup.Registered).user.id)
        assertEquals("h-lou", (cards.lookup(CardUid("11223344")) as CardLookup.Registered).user.id)
    }

    @Test fun aTapMatchingTwoPeopleIsRefused() = runBlocking {
        RoomCardCache(db).replaceAll(
            listOf(
                CachedCard(hash("17841220"), "h-alex", "Alex P.", "Alex", "ADMIN", "ACTIVE", Long.MAX_VALUE),
                CachedCard(hash("77705923"), "h-kim", "Kim T.", "Kim", "USER", "ACTIVE", Long.MAX_VALUE), // same UID, other reading
                // One number stored for two people is left out of the list entirely.
                CachedCard(hash("1001"), "h-sam", "Sam R.", "Sam", "USER", "ACTIVE", Long.MAX_VALUE),
                CachedCard(hash("1001"), "h-jo", "Jo L.", "Jo", "USER", "ACTIVE", Long.MAX_VALUE),
            ),
            at = 2,
        )
        assertEquals(CardLookup.Unknown, cards.lookup(CardUid("04A1B2C3")))
        assertEquals(CardLookup.Unknown, cards.lookup(CardUid("E90300")))
    }
}
