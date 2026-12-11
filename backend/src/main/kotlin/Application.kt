package com.vertex.harbour

import com.vertex.harbour.domain.Company
import com.vertex.harbour.directus.DirectusApi
import com.vertex.harbour.directus.DirectusException
import com.vertex.harbour.directus.DirectusUnreachable
import com.vertex.harbour.directus.HttpDirectus
import com.vertex.harbour.directus.eq
import com.vertex.harbour.directus.obj
import com.vertex.harbour.directus.where
import com.vertex.harbour.domain.CardCheck
import com.vertex.harbour.domain.ConfirmResult
import com.vertex.harbour.domain.Directory
import com.vertex.harbour.domain.Harbour
import com.vertex.harbour.domain.Item
import com.vertex.harbour.domain.Line
import com.vertex.harbour.domain.NameRules
import com.vertex.harbour.domain.Person
import com.vertex.harbour.domain.RegisterResult
import com.vertex.harbour.domain.Role
import com.vertex.harbour.domain.ScanResult
import com.vertex.harbour.domain.Session
import com.vertex.harbour.domain.SessionNotOpen
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import org.slf4j.LoggerFactory
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.ZoneId

/**
 * Settings from environment variables, or from the untracked file named by HARBOUR_ENV_FILE
 * (KEY=value lines). Values never live in the repo.
 */
class Config(private val values: Map<String, String>) {
    operator fun get(key: String): String? = values[key]?.takeIf { it.isNotBlank() }
    fun require(key: String): String = get(key) ?: error("Missing setting $key")

    /** HARBOUR_DEVICE_KEYS = "deviceId=key,deviceId=key". The key identifies the phone. */
    val deviceKeys: Map<String, String> by lazy {
        require("HARBOUR_DEVICE_KEYS").split(',').map { it.trim() }.filter { it.isNotEmpty() }.associate {
            val (device, key) = it.split('=', limit = 2)
            key.trim() to device.trim()
        }
    }

    /** HARBOUR_COMPANY_FILE = path to harbour-company.json (never in the repo). */
    val company: Company by lazy { Company.load(File(require("HARBOUR_COMPANY_FILE"))) }

    companion object {
        fun load(env: Map<String, String> = System.getenv()): Config {
            val file = env["HARBOUR_ENV_FILE"]?.let(::File)
            val fromFile = file?.takeIf { it.isFile }?.readLines()
                ?.map { it.trim() }?.filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
                ?.associate { line -> line.substringBefore('=').trim() to line.substringAfter('=').trim().trim('"') }
                .orEmpty()
            return Config(fromFile + env) // real environment wins
        }
    }
}

fun Application.module() {
    val config = Config.load()
    val clock = Clock.systemUTC()
    val directus = HttpDirectus(config.require("DIRECTUS_URL"), config.require("DIRECTUS_TOKEN"))
    harbourModule(directus, config, clock)
}

/** Everything but the real Directus, so tests can pass a fake. */
fun Application.harbourModule(directus: DirectusApi, config: Config, clock: Clock, background: Boolean = true) {
    val log = LoggerFactory.getLogger("Harbour")
    val zone = config["HARBOUR_ZONE"]?.let(ZoneId::of) ?: ZoneId.systemDefault()
    // Company settings: the same harbour-company.json the app is built with (user, 2026-12-11).
    val company = config.company
    val names = NameRules(company.nameTags)
    val directory = Directory(directus, names, clock, zone, company)
    val harbour = Harbour(directus, clock, company.tables, Duration.ofSeconds(config["HARBOUR_SESSION_SECONDS"]?.toLong() ?: 180))
    val api = PhoneApi(harbour, directory, clock)

    install(ContentNegotiation) { json(ApiJson) }
    install(StatusPages) {
        exception<SessionNotOpen> { call, e -> call.respond(HttpStatusCode.Conflict, ErrorBody("SESSION_NOT_OPEN", e.status?.name)) }
        exception<DirectusUnreachable> { call, e ->
            log.warn("Directus unreachable", e)
            call.respond(HttpStatusCode.ServiceUnavailable, ErrorBody("SERVER_UNREACHABLE"))
        }
        exception<DirectusException> { call, e ->
            log.error("Directus error", e)
            call.respond(HttpStatusCode.BadGateway, ErrorBody("DATA_ERROR"))
        }
        exception<UnknownDevice> { call, _ -> call.respond(HttpStatusCode.Unauthorized, ErrorBody("UNKNOWN_DEVICE")) }
        exception<BadRequest> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorBody("BAD_REQUEST", e.message)) }
        exception<Throwable> { call, e ->
            log.error("Unexpected error", e)
            call.respond(HttpStatusCode.InternalServerError, ErrorBody("INTERNAL_ERROR"))
        }
    }

    if (background) {
        launch {
            ensureDevices(directus, company.tables.devices, config.deviceKeys.values, clock)
            log.info("Repaired {} unfinished session closes", harbour.repair())
            while (true) {
                try {
                    harbour.expireOverdue()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("Expiry job failed; will retry", e)
                }
                delay(15_000)
            }
        }
    }

    routing {
        get("/health") { call.respond(mapOf("status" to "ok")) }
        route("/api/v1") { api.routes(this, config.deviceKeys) }
    }
}

/** Phones must exist in the devices collection (sessions link to them). Only adds, never changes. */
private suspend fun ensureDevices(directus: DirectusApi, devices: String, deviceIds: Collection<String>, clock: Clock) {
    for (id in deviceIds.distinct()) {
        if (directus.list(devices, where("id" to eq(id)), limit = 1).isEmpty()) {
            directus.create(devices, obj("id" to id, "name" to "Phone ${id.take(8)}", "last_seen_at" to clock.instant().toString()))
        }
    }
}

class BadRequest(message: String) : RuntimeException(message)

@OptIn(ExperimentalSerializationApi::class)
val ApiJson = Json { namingStrategy = JsonNamingStrategy.SnakeCase; ignoreUnknownKeys = true; explicitNulls = false }

// ---------------- Phone API ----------------

@Serializable data class ErrorBody(val error: String, val detail: String? = null)
@Serializable data class TapRequest(val uid: String)
@Serializable data class ScanRequest(val code: String)
@Serializable data class RemoveRequest(val itemId: String)
@Serializable data class RegisterRequest(val uid: String, val name: String, val productBarcode: String? = null)
@Serializable data class ProductRequest(val uid: String, val barcode: String)

@Serializable data class PersonDto(val id: String, val displayName: String, val greetingName: String, val role: String)
/** result: SIGNED_IN, NOT_ACTIVE or HARBOUR_PAUSED. */
@Serializable data class TapResponse(val result: String, val person: PersonDto? = null)

@Serializable data class ItemDto(
    val id: String, val code: String, val name: String, val status: String,
    val holderId: String? = null, val holderName: String? = null,
)
@Serializable data class LineDto(
    val itemId: String, val code: String, val name: String, val action: String, val statusAtScan: String,
    val prevHolderId: String? = null, val prevHolderName: String? = null,
)
@Serializable data class SessionDto(
    val id: String, val status: String, val opener: PersonDto, val secondsLeft: Long, val lines: List<LineDto>,
)
@Serializable data class OpenResponse(val result: String, val session: SessionDto? = null)
/** result: ADDED, ALREADY, PICK, ALL_LISTED or UNKNOWN. */
@Serializable data class ScanResponse(
    val result: String, val line: LineDto? = null, val units: List<ItemDto> = emptyList(), val count: Int? = null,
)
/** result: CONFIRMED, CONFLICT, WRONG_CARD, NOT_ACTIVE or HARBOUR_PAUSED. */
@Serializable data class ConfirmResponse(val result: String, val conflictItemIds: List<String> = emptyList())
@Serializable data class ProductResponse(val units: List<ItemDto>, val suggestedName: String? = null)
/** result: REGISTERED, INVALID_NAME, INVALID_BARCODE or NOT_ADMIN. */
@Serializable data class RegisterResponse(val result: String, val item: ItemDto? = null, val reason: String? = null)

class PhoneApi(private val harbour: Harbour, private val directory: Directory, private val clock: Clock) {

    fun routes(route: Route, deviceKeys: Map<String, String>) = with(route) {
        post("/cards/tap") {
            call.device(deviceKeys)
            call.respond(tap(call.receive<TapRequest>().uid))
        }
        post("/sessions") {
            val device = call.device(deviceKeys)
            when (val card = directory.checkCard(call.receive<TapRequest>().uid)) {
                is CardCheck.Valid -> call.respond(OpenResponse("OPENED", sessionDto(harbour.open(card.person, device))))
                else -> call.respond(OpenResponse(cardResult(card)))
            }
        }
        get("/sessions/{id}") {
            val device = call.device(deviceKeys)
            val (session, lines) = harbour.session(call.param("id"), device)
            call.respond(sessionDto(session, lines))
        }
        post("/sessions/{id}/scan") {
            val device = call.device(deviceKeys)
            call.respond(scanDto(harbour.scan(call.param("id"), device, call.receive<ScanRequest>().code), device, call.param("id")))
        }
        post("/sessions/{id}/remove") {
            val device = call.device(deviceKeys)
            harbour.removeLine(call.param("id"), device, call.receive<RemoveRequest>().itemId)
            val (session, lines) = harbour.session(call.param("id"), device)
            call.respond(sessionDto(session, lines))
        }
        post("/sessions/{id}/confirm") {
            val device = call.device(deviceKeys)
            val response = when (val card = directory.checkCard(call.receive<TapRequest>().uid)) {
                is CardCheck.Valid -> when (val result = harbour.confirm(call.param("id"), device, card.person)) {
                    is ConfirmResult.Confirmed -> ConfirmResponse("CONFIRMED")
                    is ConfirmResult.Conflict -> ConfirmResponse("CONFLICT", result.itemIds)
                    ConfirmResult.WrongCard -> ConfirmResponse("WRONG_CARD")
                }
                else -> ConfirmResponse(cardResult(card))
            }
            call.respond(response)
        }
        post("/sessions/{id}/cancel") {
            harbour.cancel(call.param("id"), call.device(deviceKeys))
            call.respond(mapOf("result" to "CANCELLED"))
        }
        post("/sessions/{id}/expire") {
            harbour.expire(call.param("id"), call.device(deviceKeys))
            call.respond(mapOf("result" to "EXPIRED"))
        }
        post("/products/lookup") {
            call.device(deviceKeys)
            val request = call.receive<ProductRequest>()
            admin(request.uid) ?: return@post call.respond(HttpStatusCode.Forbidden, ErrorBody("NOT_ADMIN"))
            val units = harbour.productUnits(request.barcode)
            call.respond(ProductResponse(itemDtos(units), units.lastOrNull()?.name))
        }
        post("/items") {
            call.device(deviceKeys)
            val request = call.receive<RegisterRequest>()
            val admin = admin(request.uid) ?: return@post call.respond(RegisterResponse("NOT_ADMIN"))
            call.respond(when (val result = harbour.register(request.name, request.productBarcode, admin)) {
                is RegisterResult.Registered -> RegisterResponse("REGISTERED", itemDtos(listOf(result.item)).single())
                RegisterResult.InvalidName -> RegisterResponse("INVALID_NAME")
                is RegisterResult.InvalidBarcode -> RegisterResponse("INVALID_BARCODE", reason = result.reason)
            })
        }
    }

    suspend fun tap(uid: String): TapResponse = when (val card = directory.checkCard(uid)) {
        is CardCheck.Valid -> TapResponse("SIGNED_IN", card.person.dto())
        else -> TapResponse(cardResult(card))
    }

    private suspend fun admin(uid: String): Person? =
        (directory.checkCard(uid) as? CardCheck.Valid)?.person?.takeIf { it.role == Role.ADMIN }

    private fun cardResult(card: CardCheck) = when (card) {
        is CardCheck.Valid -> "SIGNED_IN"
        CardCheck.NotActive -> "NOT_ACTIVE"
        CardCheck.HarbourPaused -> "HARBOUR_PAUSED"
    }

    private suspend fun sessionDto(session: Session, lines: List<Line> = emptyList()): SessionDto {
        val items = harbour.itemsById(lines.map { it.itemId })
        val names = directory.displayNames(lines.mapNotNull { it.prevHolderId } + session.openerId)
        val opener = directory.people(listOf(session.openerId))[session.openerId]?.first
            ?: Person(session.openerId, names[session.openerId] ?: "Card holder", "Card holder", Role.USER)
        val left = Duration.between(clock.instant(), session.expiresAt).seconds.coerceAtLeast(0)
        return SessionDto(session.id, session.status.name, opener.dto(), left, lines.mapNotNull { line ->
            items[line.itemId]?.let { lineDto(line, it, names) }
        })
    }

    private suspend fun scanDto(result: ScanResult, device: String, sessionId: String): ScanResponse = when (result) {
        is ScanResult.Added -> ScanResponse("ADDED", lineDto(result.line, result.item, directory.displayNames(listOfNotNull(result.line.prevHolderId))))
        is ScanResult.Already -> ScanResponse("ALREADY", lineDto(result.line, result.item, directory.displayNames(listOfNotNull(result.line.prevHolderId))))
        is ScanResult.Pick -> ScanResponse("PICK", units = itemDtos(result.units))
        is ScanResult.AllListed -> ScanResponse("ALL_LISTED", count = result.count)
        ScanResult.Unknown -> ScanResponse("UNKNOWN")
    }

    private suspend fun itemDtos(items: List<Item>): List<ItemDto> {
        val names = directory.displayNames(items.mapNotNull { it.holderId })
        return items.map { ItemDto(it.id, it.code, it.name, it.status.name, it.holderId, it.holderId?.let(names::get)) }
    }

    private fun lineDto(line: Line, item: Item, names: Map<String, String>) = LineDto(
        item.id, item.code, item.name, line.action.name, line.statusAtScan.name, line.prevHolderId, line.prevHolderId?.let(names::get),
    )

    private fun Person.dto() = PersonDto(id, displayName, greetingName, role.name)
}

/** The bearer key names the phone; an unknown key gets 401 before anything else happens. */
private fun ApplicationCall.device(deviceKeys: Map<String, String>): String =
    request.headers["Authorization"]?.removePrefix("Bearer ")?.trim()?.let(deviceKeys::get) ?: throw UnknownDevice()

class UnknownDevice : RuntimeException("Unknown device key")

private fun ApplicationCall.param(name: String) = parameters[name] ?: throw BadRequest("Missing $name")
