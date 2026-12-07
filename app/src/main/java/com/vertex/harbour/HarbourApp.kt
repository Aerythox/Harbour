package com.vertex.harbour

import android.app.Application
import android.content.Context
import com.vertex.harbour.core.data.AdminSetup
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.data.RoomAdminSetup
import com.vertex.harbour.core.data.DataExporter
import com.vertex.harbour.core.data.ItemRegistry
import com.vertex.harbour.core.data.ItemRepository
import com.vertex.harbour.core.data.RoomCardRepository
import com.vertex.harbour.core.data.RoomDataExporter
import com.vertex.harbour.core.data.RoomItemRegistry
import com.vertex.harbour.core.data.RoomItemRepository
import com.vertex.harbour.core.data.RoomSessionRepository
import com.vertex.harbour.core.data.SessionRepository
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.nfc.AndroidCardReader
import com.vertex.harbour.core.nfc.CardReader
import java.io.File
import java.time.Clock

class HarbourApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** Builds the app's long-lived objects. Swap for Hilt when the app grows. */
class AppContainer(context: Context) {
    /** Wall clock for stored times only. Session countdowns use elapsedRealtime. */
    val clock: Clock = Clock.systemUTC()
    val cardReader: CardReader = AndroidCardReader(context)

    // On-device database (owner: Moe). Debug builds seed Test User's card DEBUG0001 and test items,
    // but no admin: a fresh install runs first-admin setup like release (DEBUG0002 is unregistered).
    val database: HarbourDatabase = HarbourDatabase.open(context, seedDebugData = BuildConfig.DEBUG)
    val cardRepository: CardRepository = RoomCardRepository(database)
    val itemRepository: ItemRepository = RoomItemRepository(database)
    val sessionRepository: SessionRepository = RoomSessionRepository(database, clock)
    val itemRegistry: ItemRegistry = RoomItemRegistry(database, clock)
    val adminSetup: AdminSetup = RoomAdminSetup(database, clock)
    val dataExporter: DataExporter = RoomDataExporter(
        db = database,
        databaseFile = context.getDatabasePath(HarbourDatabase.NAME),
        exportDir = File(context.cacheDir, "exports"),
        clock = clock,
    )
}