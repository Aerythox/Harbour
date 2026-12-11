package com.vertex.harbour.core.sync

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.vertex.harbour.HarbourApp
import com.vertex.harbour.core.config.CompanyConfig
import com.vertex.harbour.core.db.HarbourDatabase
import com.vertex.harbour.core.security.ConnectionStore
import com.vertex.harbour.core.security.DirectusConnection
import com.vertex.harbour.core.sync.direct.CardHasher
import com.vertex.harbour.core.sync.direct.ConnectionCheck
import com.vertex.harbour.core.sync.direct.checkConnection
import com.vertex.harbour.core.sync.direct.DirectSyncApi
import com.vertex.harbour.core.sync.direct.HttpDirectus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Runs sync for this phone (phone-direct mode: straight to Directus). Nothing happens until the
 * phone has a saved connection. Swapping [DirectSyncApi] for a Harbour-server client later is the
 * only change needed here.
 */
class SyncService(
    private val database: HarbourDatabase,
    private val connections: ConnectionStore,
    private val hasher: CardHasher,
    private val clock: Clock,
    private val company: CompanyConfig,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val lock = Mutex()
    private var engine: Pair<DirectusConnection, SyncEngine>? = null
    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _connected = MutableStateFlow(connections.load() != null)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()
    val isConnected: Boolean get() = _connected.value

    /** The saved address, to show on the Connection screen. The key is never shown again. */
    fun savedUrl(): String? = connections.load()?.baseUrl

    /** Tests an address and key without saving anything. */
    suspend fun check(connection: DirectusConnection): ConnectionCheck =
        checkConnection(connection.baseUrl.trim(), connection.token.trim(), company.tables.devices)

    /** One run: backfill old items, then push, pull cards and top up labels. Null when not connected. */
    suspend fun runOnce(): SyncOutcome? = lock.withLock {
        val connection = connections.load() ?: return null
        val current = engine?.takeIf { it.first == connection }?.second ?: build(connection).also { engine = connection to it }
        try {
            database.backfillItems(clock.millis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Backfill failed", e)
            return@withLock SyncOutcome.NeedsAdmin("Sync stopped by an error in the app (${e.javaClass.simpleName}). Tell whoever manages Harbour.")
                .also { _status.value = _status.value.copy(offline = false, needsAdmin = it.reason) }
        }
        current.runOnce().also { _status.value = current.status.value }
    }

    /**
     * Auto-connect: true when not connected, or when the saved connection is the one an earlier
     * build carried and this build carries a different one (e.g. the address was fixed). One an
     * admin entered on the Connection screen is never replaced.
     */
    fun shouldUseBuilt(built: DirectusConnection): Boolean {
        val saved = connections.load() ?: return true
        return saved != built && connections.savedFromBuild()
    }

    private var lastCardRefresh = Long.MIN_VALUE / 2

    /**
     * A tapped card wasn't on the phone's list: fetch the list once more, so a card added today
     * works right away (Moe/user, 2026-12-11). At most every [CARD_REFRESH_GAP_MS], and given up
     * after [CARD_REFRESH_WAIT_MS] so the person isn't left waiting. True when the list was replaced.
     */
    suspend fun refreshCards(): Boolean {
        val connection = connections.load() ?: return false
        val now = clock.millis()
        if (now - lastCardRefresh < CARD_REFRESH_GAP_MS) return false
        lastCardRefresh = now
        return withTimeoutOrNull(CARD_REFRESH_WAIT_MS) {
            val current = lock.withLock {
                engine?.takeIf { it.first == connection }?.second ?: build(connection).also { engine = connection to it }
            }
            current.refreshCards()
        } ?: false
    }

    /** Saves a new address and token (built in, or from the Connection screen) and starts syncing. */
    fun connect(context: Context, connection: DirectusConnection, fromBuild: Boolean = false) {
        connections.save(connection, fromBuild)
        engine = null
        _connected.value = true
        _status.value = SyncStatus()
        (context.applicationContext as? HarbourApp)?.startAutoSync()
        syncNow(context)
    }

    /** Forgets the address and key. Waiting changes stay queued for the next connection. */
    fun disconnect(context: Context) {
        connections.clear()
        engine = null
        _connected.value = false
        _status.value = SyncStatus()
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        WorkManager.getInstance(context).cancelUniqueWork(NOW)
    }

    private fun build(connection: DirectusConnection): SyncEngine {
        val api = DirectSyncApi(
            db = HttpDirectus(connection.baseUrl, connection.token),
            hasher = hasher,
            clock = clock,
            zone = zone,
            company = company,
            preServerLabels = { database.syncDao().localLabelHigh() },
        )
        return SyncEngine(
            api, RoomOutbox(database), RoomCardCache(database), RoomLabelStore(database), clock::millis, _status.value,
            items = RoomItemStore(database),
        )
    }

    companion object {
        private const val TAG = "HarbourSync"
        const val CARD_REFRESH_GAP_MS = 30_000L
        const val CARD_REFRESH_WAIT_MS = 4_000L
        private const val PERIODIC = "harbour-sync"
        private const val NOW = "harbour-sync-now"

        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Every 15 minutes (WorkManager's minimum) while online. Safe to call on every start. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(online)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** As soon as the phone is online; a run already waiting is kept, not doubled. */
        fun syncNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(online)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
        }
    }
}

/** WorkManager entry point: temporary failures retry with backoff; NeedsAdmin stops until an admin acts. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val sync = (applicationContext as HarbourApp).container.sync
        return when (sync.runOnce()) {
            null, is SyncOutcome.Synced, is SyncOutcome.NeedsAdmin -> Result.success()
            is SyncOutcome.RetryLater -> Result.retry()
        }
    }
}
