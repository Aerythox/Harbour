package com.vertex.harbour.core.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncEngineTest {
    private class FakeOutbox : Outbox {
        val ops = mutableListOf<SyncOp>()
        val results = mutableMapOf<String, OpResult>()
        fun add(n: Int) = repeat(n) {
            val seq = ops.size + 1L
            ops += SyncOp("op$seq", seq, "SESSION_RECORDED", "{}", "c1", seq)
        }
        override suspend fun unsent(limit: Int) = ops.filter { it.opId !in results }.take(limit)
        override suspend fun from(seq: Long, limit: Int) = ops.filter { it.seq >= seq }.take(limit)
        override suspend fun recordResults(results: Map<String, OpResult>, at: Long) { this.results += results }
        override suspend fun rebase(afterSeq: Long) {
            val unsent = ops.filter { it.opId !in results }.sortedBy { it.seq }
            ops.removeAll(unsent)
            unsent.forEachIndexed { i, op -> ops += op.copy(seq = afterSeq + 1 + i) }
        }
    }

    /** Applies ops idempotently by op_id and insists on gap-free seq, like the real server. */
    private class FakeServer : SyncApi {
        val applied = linkedMapOf<String, Long>()
        var lastSeq = 0L
        var failNext: Exception? = null
        var conflictIds = setOf<String>()
        var lostAfter: Long? = null
        var pushes = 0
        var leases = 0
        var cards = listOf(CachedCard("h1", "c1", "Ana R.", "Ana", "USER", "ACTIVE", validUntil = Long.MAX_VALUE))

        override suspend fun pushOps(ops: List<SyncOp>): PushReply {
            failNext?.let { failNext = null; throw it }
            pushes++
            lostAfter?.let { lastSeq = it; lostAfter = null }
            val out = mutableMapOf<String, OpResult>()
            for (op in ops) {
                if (op.opId in applied) { out[op.opId] = OpResult.APPLIED; continue }
                if (op.seq != lastSeq + 1) return PushReply.ResendFrom(lastSeq + 1)
                applied[op.opId] = op.seq
                lastSeq = op.seq
                out[op.opId] = if (op.opId in conflictIds) OpResult.CONFLICT else OpResult.APPLIED
            }
            return PushReply.Results(out, conflictIds.size)
        }
        override suspend fun cardCache() = cards
        override suspend fun leaseLabels(): LabelBlock { leases++; return LabelBlock("INV", leases * 100L - 99, leases * 100L) }
    }

    private class FakeCards : CardCacheStore {
        var cards = listOf<CachedCard>(); var at = 0L
        override suspend fun replaceAll(cards: List<CachedCard>, at: Long) { this.cards = cards; this.at = at }
    }

    private class FakeLabels(var left: Long = 0) : LabelStore {
        override suspend fun remaining() = left
        override suspend fun add(block: LabelBlock) { left += block.lastValue - block.firstValue + 1 }
    }

    private val outbox = FakeOutbox()
    private val server = FakeServer()
    private val cards = FakeCards()
    private val labels = FakeLabels()
    private var now = 1_000L
    private val engine = SyncEngine(server, outbox, cards, labels, { now })

    @Test fun offlineWritesGoOutInOrderOnReconnect() = runBlocking {
        outbox.add(120)
        server.failNext = SyncFailure.Network()
        assertEquals(SyncOutcome.RetryLater("offline"), engine.runOnce())
        assertTrue(engine.status.value.offline)
        assertTrue(outbox.results.isEmpty())

        val out = engine.runOnce() as SyncOutcome.Synced
        assertEquals(120, out.sent)
        assertEquals((1L..120L).toList(), server.applied.values.toList())
        assertEquals(3, server.pushes) // batches of 50
        assertEquals(false, engine.status.value.offline)
        assertEquals(1_000L, engine.status.value.lastSyncAt)
    }

    @Test fun replayAfterCrashMidPushChangesNothing() = runBlocking {
        outbox.add(3)
        engine.runOnce()
        // Crash before results were saved: the same ops go again with the same ids.
        outbox.results.clear()
        assertEquals(3, (engine.runOnce() as SyncOutcome.Synced).sent)
        assertEquals(3, server.applied.size)
        assertEquals(3, outbox.results.size)
    }

    @Test fun serverThatLostOpsGetsThemResent() = runBlocking {
        outbox.add(5)
        engine.runOnce()
        server.applied.keys.removeAll(listOf("op4", "op5"))
        server.lostAfter = 3
        outbox.add(1) // op6
        assertTrue(engine.runOnce() is SyncOutcome.Synced)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), server.applied.values.toList())
    }

    @Test fun resendOfSomethingThePhoneNoLongerHasStopsForAdmin() = runBlocking {
        outbox.add(2)
        server.lastSeq = 5
        val out = engine.runOnce()
        assertTrue(out is SyncOutcome.NeedsAdmin)
        assertTrue(outbox.results.isEmpty())
    }

    @Test fun unauthorizedStopsWithoutRetryAndKeepsOutbox() = runBlocking {
        outbox.add(2)
        server.failNext = SyncFailure.Unauthorized(401)
        val out = engine.runOnce()
        assertTrue(out is SyncOutcome.NeedsAdmin)
        assertTrue(engine.status.value.needsAdmin != null)
        assertEquals(2, outbox.unsent(10).size)
        // Fixed later: the next run clears the admin message.
        engine.runOnce()
        assertNull(engine.status.value.needsAdmin)
    }

    @Test fun anUnexpectedErrorIsShownInsteadOfAStuckWaitingCount() = runBlocking {
        outbox.add(1)
        server.failNext = IllegalStateException("bug")
        val outcome = engine.runOnce() as SyncOutcome.NeedsAdmin
        assertTrue(outcome.reason.contains("IllegalStateException"))
        assertEquals(outcome.reason, engine.status.value.needsAdmin)
    }

    @Test fun anAddressThatCantBeFoundIsNamedAndClearsOnSuccess() = runBlocking {
        outbox.add(1)
        server.failNext = SyncFailure.Network(java.net.UnknownHostException("made-up-host"))
        assertEquals(SyncOutcome.RetryLater(SyncFailure.Network.CANT_FIND), engine.runOnce())
        assertEquals(SyncFailure.Network.CANT_FIND, engine.status.value.unreachable)

        engine.runOnce()
        assertEquals(null, engine.status.value.unreachable)
    }

    @Test fun serverErrorRetriesLater() = runBlocking {
        outbox.add(1)
        server.failNext = SyncFailure.Server(503)
        assertEquals(SyncOutcome.RetryLater("server 503"), engine.runOnce())
    }

    @Test fun conflictsAreFinalAndCountedForAdmins() = runBlocking {
        outbox.add(2)
        server.conflictIds = setOf("op2")
        val out = engine.runOnce() as SyncOutcome.Synced
        assertEquals(OpResult.CONFLICT, outbox.results["op2"])
        assertEquals(1, out.conflicts)
        assertEquals(1, engine.status.value.conflicts)
        assertEquals(0, outbox.unsent(10).size)
    }

    @Test fun cardsArePulledAndLabelsToppedUpBelowTwenty() = runBlocking {
        labels.left = 19
        engine.runOnce()
        assertEquals("Ana R.", cards.cards.single().displayName)
        assertEquals(119, labels.left)
        labels.left = 20
        engine.runOnce()
        assertEquals(1, server.leases)
    }

    @Test fun replyThatSkipsAnOpStopsInsteadOfLooping() = runBlocking {
        val partial = object : SyncApi by server {
            override suspend fun pushOps(ops: List<SyncOp>) = PushReply.Results(mapOf(ops.first().opId to OpResult.APPLIED), 0)
        }
        outbox.add(2)
        val out = SyncEngine(partial, outbox, cards, labels, { now }).runOnce()
        assertTrue(out is SyncOutcome.NeedsAdmin)
        assertTrue(outbox.results.isEmpty())
    }
}
