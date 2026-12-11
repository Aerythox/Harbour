package com.vertex.harbour.directus

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.IOException

/** Directus answered with an error (permission, validation...). */
class DirectusException(val status: Int, message: String) : RuntimeException("Directus $status: $message")

/** Directus could not be reached at all. The phone shows "can't reach the server". */
class DirectusUnreachable(cause: Throwable) : RuntimeException("Directus unreachable: ${cause.message}", cause)

/** The few Directus REST calls Harbour needs. Filters use Directus' JSON filter syntax. */
interface DirectusApi {
    suspend fun list(
        collection: String,
        filter: JsonObject? = null,
        fields: List<String> = listOf("*"),
        sort: String? = null,
        limit: Int = -1,
    ): List<JsonObject>

    suspend fun create(collection: String, body: JsonObject): JsonObject
    suspend fun update(collection: String, id: String, body: JsonObject): JsonObject
    suspend fun delete(collection: String, id: String)
}

class HttpDirectus(
    baseUrl: String,
    private val token: String,
    private val client: HttpClient = HttpClient(CIO) {
        expectSuccess = false
        install(HttpTimeout) { requestTimeoutMillis = 15_000; connectTimeoutMillis = 5_000 }
    },
) : DirectusApi {
    private val base = baseUrl.trimEnd('/')

    private fun url(collection: String, id: String? = null) =
        "$base/items/${collection.encodeURLPathPart()}" + (id?.let { "/" + it.encodeURLPathPart() } ?: "")

    override suspend fun list(collection: String, filter: JsonObject?, fields: List<String>, sort: String?, limit: Int) =
        call {
            client.get(url(collection)) {
                bearerAuth(token)
                filter?.let { parameter("filter", it.toString()) }
                parameter("fields", fields.joinToString(","))
                sort?.let { parameter("sort", it) }
                parameter("limit", limit)
            }
        }.let { (it["data"] ?: JsonArray(emptyList())).jsonArray.map { row -> row.jsonObject } }

    override suspend fun create(collection: String, body: JsonObject) = call {
        client.post(url(collection)) { bearerAuth(token); contentType(ContentType.Application.Json); setBody(body.toString()) }
    }.data()

    override suspend fun update(collection: String, id: String, body: JsonObject) = call {
        client.patch(url(collection, id)) { bearerAuth(token); contentType(ContentType.Application.Json); setBody(body.toString()) }
    }.data()

    override suspend fun delete(collection: String, id: String) {
        call { client.delete(url(collection, id)) { bearerAuth(token) } }
    }

    private fun JsonObject.data(): JsonObject = (this["data"] as? JsonObject) ?: JsonObject(emptyMap())

    private suspend fun call(request: suspend () -> HttpResponse): JsonObject {
        val response = try {
            request()
        } catch (error: IOException) {
            throw DirectusUnreachable(error)
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            // Directus error bodies never contain our token; keep only the first message.
            val message = runCatching {
                Json.parseToJsonElement(text).jsonObject["errors"]!!.jsonArray[0].jsonObject["message"].toString()
            }.getOrDefault(response.status.description)
            throw DirectusException(response.status.value, message)
        }
        if (text.isBlank()) return JsonObject(emptyMap())
        return Json.parseToJsonElement(text).jsonObject
    }
}

typealias JsonRow = JsonObject

// --- Small helpers for building filters and reading rows ---

fun json(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Collection<*> -> JsonArray(value.map { json(it) })
    is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to json(v) })
    else -> JsonPrimitive(value.toString())
}

fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to json(v) })

/** All conditions must hold (Directus ANDs top-level fields). */
fun where(vararg conditions: Pair<String, JsonObject>): JsonObject = JsonObject(conditions.toMap())
fun anyOf(vararg filters: JsonObject): JsonObject = obj("_or" to filters.toList())

fun eq(value: Any?) = obj("_eq" to value)
fun isNull() = obj("_null" to true)
fun isIn(values: Collection<Any?>) = obj("_in" to values)
fun lt(value: Any?) = obj("_lt" to value)
fun gte(value: Any?) = obj("_gte" to value)

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content
fun JsonObject.long(key: String): Long? = str(key)?.toLongOrNull()
