package com.vertex.harbour.core.sync.direct

import com.vertex.harbour.core.config.CardRule
import com.vertex.harbour.core.config.CompanyConfig

import com.vertex.harbour.core.sync.CachedCard
import com.vertex.harbour.core.sync.LabelBlock
import com.vertex.harbour.core.sync.OpResult
import com.vertex.harbour.core.sync.PushReply
import com.vertex.harbour.core.sync.RemoteItem
import com.vertex.harbour.core.sync.SyncApi
import com.vertex.harbour.core.sync.SyncFailure
import com.vertex.harbour.core.sync.SyncOp
import org.json.JSONObject
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/** Hashes a card number for the card cache. The key never leaves the phone (Android Keystore). */
fun interface CardHasher {
    fun hash(cardNumber: String): String
}

/**
 * [SyncApi] straight to Directus (SERVER.md "Phone-direct mode"). It writes the same rows and the same
 * sync_ops ledger the Harbour server will, so the server can replace this class later
 * without any data change.
 *
 * @param preServerLabels the highest INV number this phone used before leased labels (its local
 *   label counter). Blocks covering them are reserved for this phone before its first lease.
 */
class DirectSyncApi(
    private val db: DirectusApi,
    private val hasher: CardHasher,
    private val clock: Clock,
    private val zone: ZoneId,
    private val company: CompanyConfig,
    private val names: NameRules = NameRules(company.nameTags),
    private val preServerLabels: suspend () -> Long = { 0 },
) : SyncApi {
    private val tables = company.tables
    private val rules = DirectusRules(db, clock, tables)
    private val OPS = tables.ops
    private val DEVICES = tables.devices
    private val BLOCKS = tables.labelBlocks
    private val PEOPLE = tables.people
    private val holders = company.holders
    private val cardsSource = company.cards
    private var deviceId: String? = null
    private var reserved = false

    /** This phone's device row, found through its own Directus user. */
    private suspend fun device(): String = deviceId ?: run {
        val row = db.list(DEVICES, where("directus_user" to eq("\$CURRENT_USER")), fields = listOf("id"), limit = 1).firstOrNull()
        // No row: the Directus user exists but no device is linked to it. Only an admin can fix that.
        (row?.str("id") ?: throw SyncFailure.Unauthorized(403)).also { deviceId = it }
    }

    override suspend fun pushOps(ops: List<SyncOp>): PushReply {
        val device = device()
        reservePreServerLabels(device)
        var lastSeq = db.list(OPS, where("device_id" to eq(device)), fields = listOf("seq"), sort = "-seq", limit = 1)
            .firstOrNull()?.long("seq") ?: 0
        // A seq the server already has, on an op it has never seen: this phone's numbering restarted
        // (reinstall or cleared data). Checked before anything is applied, so nothing runs twice.
        val sorted = ops.sortedBy { it.seq }
        if (sorted.any { it.seq <= lastSeq && storedResult(it.opId) == null }) return PushReply.Rebase(lastSeq)
        val results = linkedMapOf<String, OpResult>()
        for (op in sorted) {
            if (op.seq <= lastSeq) {
                // Sent before (checked above): report what happened then and change nothing.
                results[op.opId] = storedResult(op.opId) ?: OpResult.REJECTED
                continue
            }
            if (op.seq != lastSeq + 1) return PushReply.ResendFrom(lastSeq + 1) // gap-free per device
            val applied = rules.apply(device, op)
            results[op.opId] = try {
                db.create(OPS, obj(
                    "op_id" to op.opId, "device_id" to device, "seq" to op.seq, "device_seq" to "$device:${op.seq}",
                    "op_type" to op.type, "payload" to JSONObject(op.payload), "actor_cardholder_id" to op.actorCardholderId,
                    "occurred_at" to DirectusRules.iso(op.occurredAt), "received_at" to clock.instant().toString(),
                    "result" to applied.result.name, "conflict" to applied.conflict,
                ))
                applied.result
            } catch (e: DuplicateKey) {
                // The ledger row is the commit marker: a duplicate means an earlier attempt finished.
                storedResult(op.opId) ?: OpResult.REJECTED
            }
            lastSeq = op.seq
        }
        val now = clock.instant().toString()
        db.update(DEVICES, device, obj("last_sync_at" to now, "last_seen_at" to now))
        val conflicts = db.list(
            OPS, where("device_id" to eq(device), "result" to eq(OpResult.CONFLICT.name), "resolved_at" to isNull()),
            fields = listOf("op_id"),
        ).size
        return PushReply.Results(results, conflicts)
    }

    /** Every item, removed ones too, for the phone's pull. */
    override suspend fun items(): List<RemoteItem> {
        device() // only a linked phone may read
        return db.list(tables.items).mapNotNull { row ->
            val id = row.str("id") ?: return@mapNotNull null
            val code = row.str("code") ?: return@mapNotNull null
            RemoteItem(
                id = id, code = code, productBarcode = row.str("product_barcode"),
                name = row.str("name") ?: return@mapNotNull null,
                status = row.str("status") ?: "AVAILABLE",
                holderId = row.str("holder_cardholder_id"),
                createdAt = millis(row.str("created_at")) ?: 0,
                updatedAt = millis(row.str("updated_at")) ?: 0,
                statusChangedAt = millis(row.str("status_changed_at")) ?: 0,
                isDeleted = row.optBoolean("is_deleted", false),
                deletedAt = millis(row.str("deleted_at")),
                deletedById = row.str("deleted_by_cardholder_id"),
                deletedReason = row.str("deleted_reason"),
                deletedNote = row.str("deleted_note"),
            )
        }
    }

    private suspend fun storedResult(opId: String): OpResult? =
        db.list(OPS, where("op_id" to eq(opId)), fields = listOf("result"), limit = 1).firstOrNull()
            ?.str("result")?.let { r -> OpResult.entries.firstOrNull { it.name == r } }

    /**
     * Every valid card, hashed, with short names only (SERVER.md "Who can borrow"). The people
     * tables and their columns come from harbour-company.json; only those columns are asked for.
     */
    override suspend fun cardCache(): List<CachedCard> {
        val h = holders
        val c = cardsSource
        val holderRows = db.list(
            h.collection, h.deletedAt?.let { where(it to isNull()) },
            fields = listOfNotNull(h.id, h.firstName, h.lastName, h.status, h.deletedAt),
        ).filter { it.isActive(h.status, h.activeValue, h.deletedAt) }.mapNotNull { row -> row.str(h.id)?.let { it to row } }.toMap()
        val credentials = db.list(
            c.collection, c.deletedAt?.let { where(it to isNull()) },
            fields = listOfNotNull(c.id, c.holderId, c.number, c.status, c.validFrom, c.validUntil, c.deletedAt).distinct(),
        )
        val people = db.list(PEOPLE, fields = listOf("cardholder_id", "display_name", "role", "status"))
            .associateBy { it.str("cardholder_id") }
        val today = LocalDate.now(clock.withZone(zone))

        val cards = credentials.filter { it.isActive(c.status, c.activeValue, c.deletedAt) && it.validOn(today) }.flatMap { cred ->
            val holderId = cred.str(c.holderId) ?: return@flatMap emptyList()
            val holder = holderRows[holderId] ?: return@flatMap emptyList()
            val person = people[holderId]
            val (display, greeting) = names.names(holder.str(h.firstName), holder.str(h.lastName), person?.str("display_name"))
            val validUntil = c.validUntil?.let { cred.str(it) }?.take(10)?.let(LocalDate::parse)
                ?.plusDays(1)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()?.minus(1) ?: Long.MAX_VALUE
            listOfNotNull(CardNumbers.normalise(cred.str(c.number))).map { number ->
                CachedCard(
                    cardHash = hasher.hash(number),
                    cardholderId = holderId,
                    displayName = display,
                    greetingName = greeting,
                    role = if (person?.str("role") == "ADMIN") "ADMIN" else "USER",
                    status = if (person?.str("status") == "INACTIVE") "INACTIVE" else "ACTIVE",
                    validUntil = validUntil,
                )
            }
        }
        db.update(DEVICES, device(), obj("card_cache_at" to clock.instant().toString()))
        return cards
    }

    /** The next free fixed block of 100 (SERVER.md "INV labels"); a duplicate key means another phone won, so retry. */
    override suspend fun leaseLabels(): LabelBlock {
        val device = device()
        reservePreServerLabels(device)
        repeat(LEASE_ATTEMPTS) {
            val top = db.list(BLOCKS, where("prefix" to eq(DirectusRules.PREFIX)), fields = listOf("first_value"), sort = "-first_value", limit = 1)
                .firstOrNull()?.long("first_value")
            val n = if (top == null) 0 else (top - 1) / BLOCK + 1
            val block = blockOf(n)
            if (block.lastValue > MAX_LABEL) throw SyncFailure.BadRequest(409)
            try {
                createBlock(device, n)
                return block
            } catch (e: DuplicateKey) {
                // Another phone took block n first: read again.
            }
        }
        throw SyncFailure.Server(409)
    }

    /** Codes this phone printed before sync get their blocks, so no phone ever reuses them. Once per run. */
    private suspend fun reservePreServerLabels(device: String) {
        if (reserved) return
        val high = preServerLabels()
        for (n in 0..((high - 1) / BLOCK)) {
            if (high <= 0) break
            try { createBlock(device, n) } catch (e: DuplicateKey) { /* reserved on an earlier run */ }
        }
        reserved = true
    }

    private suspend fun createBlock(device: String, n: Long) {
        val block = blockOf(n)
        db.create(BLOCKS, obj(
            "block_key" to "${DirectusRules.PREFIX}:$n", "device_id" to device, "prefix" to DirectusRules.PREFIX,
            "first_value" to block.firstValue, "last_value" to block.lastValue, "leased_at" to clock.instant().toString(),
        ))
    }

    private fun blockOf(n: Long) = LabelBlock(DirectusRules.PREFIX, n * BLOCK + 1, n * BLOCK + BLOCK)

    private fun JSONObject.isActive(status: String, activeValue: String, deletedAt: String?) =
        str(status).equals(activeValue, ignoreCase = true) && (deletedAt == null || str(deletedAt) == null)

    private fun JSONObject.validOn(today: LocalDate): Boolean {
        val from = cardsSource.validFrom?.let { str(it) }?.take(10)?.let(LocalDate::parse)
        val until = cardsSource.validUntil?.let { str(it) }?.take(10)?.let(LocalDate::parse)
        return (from == null || !today.isBefore(from)) && (until == null || !today.isAfter(until))
    }

    companion object {
        const val BLOCK = 100L
        const val MAX_LABEL = 999_999L
        private const val LEASE_ATTEMPTS = 5
    }
}

/** Result of testing an address and key before saving them. */
enum class ConnectionCheck { OK, BAD_ADDRESS, UNKNOWN_HOST, UNREACHABLE, HTTP_BLOCKED, REFUSED, NOT_SET_UP }

/**
 * One call that proves the address, the key and the device setup: Directus answers with this
 * phone's own device row (linked to its Directus user), or nothing.
 */
suspend fun checkConnection(
    baseUrl: String,
    token: String,
    devicesTable: String,
    make: (String, String) -> DirectusApi = { url, key -> HttpDirectus(url, key) },
): ConnectionCheck {
    val db = try { make(baseUrl, token) } catch (e: IllegalArgumentException) { return ConnectionCheck.BAD_ADDRESS }
    return try {
        val rows = db.list(devicesTable, where("directus_user" to eq("\$CURRENT_USER")), fields = listOf("id"), limit = 1)
        if (rows.isEmpty()) ConnectionCheck.NOT_SET_UP else ConnectionCheck.OK
    } catch (e: SyncFailure.Unauthorized) {
        ConnectionCheck.REFUSED
    } catch (e: SyncFailure.Network) {
        // Android refuses plain http unless the app allows it.
        when (e.cause) {
            is java.net.UnknownServiceException -> ConnectionCheck.HTTP_BLOCKED
            is java.net.UnknownHostException -> ConnectionCheck.UNKNOWN_HOST
            else -> ConnectionCheck.UNREACHABLE
        }
    } catch (e: SyncFailure) {
        ConnectionCheck.UNREACHABLE
    }
}

/** Public names (SERVER.md "Names on screen"). [tags] (harbour-company.json nameTags) are dropped from either end. */
class NameRules(tags: Collection<String>) {
    private val tags = tags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    fun names(first: String?, last: String?, override: String?): Pair<String, String> {
        val custom = override?.trim()?.takeIf { it.isNotEmpty() }
        if (custom != null) return custom to custom.split(Regex("\\s+")).first()
        val words = listOfNotNull(first, last).joinToString(" ").split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
        while (words.isNotEmpty() && words.first().lowercase() in tags) words.removeAt(0)
        while (words.isNotEmpty() && words.last().lowercase() in tags) words.removeAt(words.lastIndex)
        val titled = words.map { w -> w.lowercase().split('-').joinToString("-") { part -> part.replaceFirstChar { it.titlecaseChar() } } }
        val display = when (titled.size) {
            0 -> FALLBACK
            1 -> titled[0]
            else -> "${titled.first()} ${titled.last().first().uppercaseChar()}."
        }
        return display to (titled.firstOrNull() ?: FALLBACK)
    }

    companion object {
        const val FALLBACK = "Card holder"
    }
}

/**
 * The phone reads a card UID as hex; the access system stores decimal numbers. Which readings a
 * company uses, and in what order, is its cardRules setting ([CardRule]).
 */
object CardNumbers {
    /**
     * [CardRule.WIEGAND26_LE]: the stored number from the UID bytes as the phone reads them
     * (b0 b1 b2 …), Wiegand-26 from the low 24 bits of the little-endian UID. site = b2, card = b1 × 256 + b0, number = site × 100000 + card. Null if the UID is too short.
     */
    fun fromUid(uidHex: String): String? {
        val hex = clean(uidHex) ?: return null
        val bytes = hex.chunked(2).map { it.toInt(16) }
        val site = bytes[2]
        val card = bytes[1] * 256 + bytes[0]
        return (site * 100_000L + card).toString()
    }

    /** A stored number as the cache hashes it: digits only, no leading zeros. Null if it isn't a number. */
    fun normalise(stored: String?): String? {
        val digits = stored?.trim().orEmpty()
        if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
        return digits.trimStart('0').ifEmpty { "0" }
    }

    /**
     * Every number a tap may be stored as, one per [rules] entry in that order (harbour-company.json
     * cardRules), duplicates dropped. The 4-byte rules give nothing for other UID lengths. The caller
     * accepts a tap only when exactly one person matches.
     */
    fun candidates(uidHex: String, rules: List<CardRule> = CardRule.entries): List<String> {
        val hex = clean(uidHex) ?: return emptyList()
        return rules.mapNotNull { rule ->
            when (rule) {
                CardRule.WIEGAND26_LE -> fromUid(hex)
                CardRule.UID32_LE -> hex.takeIf { it.length == 8 }?.chunked(2)?.reversed()?.joinToString("")?.toLong(16)?.toString()
                CardRule.UID32_BE -> hex.takeIf { it.length == 8 }?.toLong(16)?.toString()
            }
        }.distinct()
    }

    private fun clean(uidHex: String): String? {
        val hex = uidHex.trim().removePrefix("0x").replace(":", "").replace(" ", "")
        return hex.takeIf { it.length >= 6 && it.length % 2 == 0 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }
    }
}

/** Directus DATETIME comes back without a zone (we always write UTC); TIMESTAMP comes with one. */
internal fun millis(text: String?): Long? {
    val t = text?.trim()?.replace(' ', 'T')?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { java.time.OffsetDateTime.parse(t).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { java.time.LocalDateTime.parse(t).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull()
}
