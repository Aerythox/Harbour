package com.vertex.harbour

import com.vertex.harbour.core.config.CompanyConfig
import android.app.Application
import android.os.Build
import android.content.Context
import com.vertex.harbour.core.data.CardRepository
import com.vertex.harbour.core.data.DataExporter
import com.vertex.harbour.core.data.ExpiredSessions
import com.vertex.harbour.core.data.ItemRemoval
import com.vertex.harbour.core.data.PeopleDirectory
import com.vertex.harbour.core.data.RoomItemRemoval
import com.vertex.harbour.core.data.RoomPeopleDirectory
import com.vertex.harbour.core.data.RoomExpiredSessions
import com.vertex.harbour.core.data.ItemRegistry
import com.vertex.harbour.core.data.ItemRepository
import com.vertex.harbour.core.data.CachedCardRepository
import com.vertex.harbour.core.data.RoomDataExporter
import com.vertex.harbour.core.data.RoomItemRegistry
import com.vertex.harbour.core.data.RoomItemRepository
import com.vertex.harbour.core.data.RoomSessionRepository
import com.vertex.harbour.core.data.SessionRepository
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.nfc.AndroidCardReader
import com.vertex.harbour.core.nfc.CardReader
import com.vertex.harbour.core.security.KeystoreCardHasher
import com.vertex.harbour.core.security.KeystoreConnectionStore
import com.vertex.harbour.core.security.DirectusConnection
import com.vertex.harbour.core.sync.NetworkMonitor
import com.vertex.harbour.core.sync.SyncService
import com.vertex.harbour.feature.idle.CardListState
import com.vertex.harbour.feature.idle.SyncFooter
import com.vertex.harbour.feature.idle.SyncFooters
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import com.vertex.harbour.core.sync.SyncStatus
import com.vertex.harbour.core.sync.direct.ConnectionCheck
import com.vertex.harbour.feature.connect.ConnectionPort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.io.File
import java.time.Clock

class HarbourApp : Application() {
    lateinit var container: AppContainer
        private set

    /** Lives as long as the process; only for app-wide background work. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var autoSync = false

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // JVM tests (Robolectric) start this class too: never connect or schedule from them.
        if (Build.FINGERPRINT == "robolectric") return
        // Auto-connect (user, 2026-12-10): a build made with harbour.connectionFile carries the address
        // and key; the first start saves them in the Keystore. Otherwise the Connection screen asks.
        if (BuildConfig.DIRECTUS_URL.isNotBlank() && BuildConfig.DIRECTUS_TOKEN.isNotBlank()) {
            // Normalised like the Connection screen does, so an unchanged build compares equal.
            val built = DirectusConnection(BuildConfig.DIRECTUS_URL.trim().trimEnd('/'), BuildConfig.DIRECTUS_TOKEN.trim())
            if (container.sync.shouldUseBuilt(built)) container.sync.connect(this, built, fromBuild = true)
        }
        if (container.sync.isConnected) startAutoSync()
    }

    /** Periodic sync, plus a run shortly after each new change. Call again after connecting; runs once. */
    @OptIn(FlowPreview::class)
    fun startAutoSync() {
        if (autoSync) return
        autoSync = true
        SyncService.schedule(this)
        SyncService.syncNow(this)
        appScope.launch {
            container.database.syncDao().pendingCount()
                .distinctUntilChanged()
                .debounce(5_000)
                .filter { it > 0 }
                .collect { SyncService.syncNow(this@HarbourApp) }
        }
    }
}

/** Builds the app's long-lived objects. Swap for Hilt when the app grows. */
class AppContainer(context: Context) {
    /** Wall clock for stored times only. Session countdowns use elapsedRealtime. */
    val clock: Clock = Clock.systemUTC()

    /** This company's settings, baked in from harbour-company.json at build time (user, 2026-12-11). */
    val company: CompanyConfig = CompanyConfig.parse(BuildConfig.COMPANY_JSON)
    val cardReader: CardReader = AndroidCardReader(context)

    // On-device database (owner: Moe). No test data in any build (user, 2026-12-10): items are
    // registered by hand. DebugSeed stays for tests only.
    val database: HarbourDatabase = HarbourDatabase.open(context, seedDebugData = false)
    private val cardHasher = KeystoreCardHasher()
    /** Card taps check the card list downloaded from Directus (user, 2026-12-10). */
    val cardRepository: CardRepository = CachedCardRepository(database, cardHasher, clock, company.cardRules)
    val itemRepository: ItemRepository = RoomItemRepository(database)
    val sessionRepository: SessionRepository = RoomSessionRepository(database, clock)
    /** INV labels only from database-leased blocks, so two phones never issue the same one (2026-12-11). */
    val itemRegistry: ItemRegistry = RoomItemRegistry(database, clock, useLeasedLabels = true)
    val expiredSessions: ExpiredSessions = RoomExpiredSessions(database, clock)
    val peopleDirectory: PeopleDirectory = RoomPeopleDirectory(database, clock)
    val itemRemoval: ItemRemoval = RoomItemRemoval(database, clock)

    /** Phone-direct sync to Directus (user decision 2026-12-10). Idle until the phone is connected. */
    val sync: SyncService = SyncService(database, KeystoreConnectionStore(context), cardHasher, clock, company)

    val network = NetworkMonitor(context)

    /** The sync line on Idle and Session. */
    val syncFooter: Flow<SyncFooter> = combine(sync.connected, network.online, sync.status, database.syncDao().pendingCount()) {
            connected, online, status, pending -> SyncFooters.of(connected, online, status, pending)
    }

    /** First run until the card list has loaded once. */
    val cardList: Flow<CardListState> = combine(
        database.syncDao().stateFlow().map { it.cardCacheAt }, sync.connected, network.online, sync.status,
    ) { at, connected, online, status -> SyncFooters.cards(at, connected, online, status.unreachable) }

    /** The admin Connection screen's view of [sync]. */
    val connectionPort: ConnectionPort = object : ConnectionPort {
        private val app = context.applicationContext
        override val status: StateFlow<SyncStatus> = sync.status
        override val connected: StateFlow<Boolean> = sync.connected
        override val pending: Flow<Int> = database.syncDao().pendingCount()
        override fun savedUrl() = sync.savedUrl()
        override suspend fun check(connection: DirectusConnection): ConnectionCheck = sync.check(connection)
        override fun connect(connection: DirectusConnection) = sync.connect(app, connection)
        override fun disconnect() = sync.disconnect(app)
        override fun syncNow() = SyncService.syncNow(app)
    }
    val dataExporter: DataExporter = RoomDataExporter(
        db = database,
        databaseFile = context.getDatabasePath(HarbourDatabase.NAME),
        exportDir = File(context.cacheDir, "exports"),
        clock = clock,
    )
}