package com.vertex.harbour.core.sync.direct

import com.vertex.harbour.core.sync.SyncFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

// Phone-direct mode (SERVER.md "Phone-direct mode"): the phone talks to Directus itself.
// Same shape as backend/directus/Directus.kt, so the rules can later move to the Harbour server.

/** A unique key already exists (Directus RECORD_NOT_UNIQUE). Used as "already done" on retries. */
class DuplicateKey(val collection: String) : Exception("Duplicate key in $collection")

/** The few Directus REST calls Harbour needs. Filters use Directus' JSON filter syntax. */
interface DirectusApi {
    suspend fun list(
        collection: String,
        filter: JSONObject? = null,
        fields: List<String> = listOf("*"),
        sort: String? = null,
        limit: Int = -1,
    ): List<JSONObject>

    /** Throws [DuplicateKey] when a unique column already has the value. */
    suspend fun create(collection: String, body: JSONObject): JSONObject
    suspend fun update(collection: String, id: String, body: JSONObject): JSONObject
}

/**
 * Directus over HTTP. Errors become [SyncFailure] so [com.vertex.harbour.core.sync.SyncEngine]
 * decides retry or stop. Error bodies are cut to Directus' first message; the token is never logged.
 */
class HttpDirectus(
    baseUrl: String,
    private val token: String,
    private val client: OkHttpClient = defaultClient(),
) : DirectusApi {
    private val base: HttpUrl = baseUrl.trim().trimEnd('/').toHttpUrl()

    private fun url(collection: String, id: String? = null): HttpUrl.Builder =
        base.newBuilder().addPathSegment("items").addPathSegment(collection).apply { id?.let(::addPathSegment) }

    override suspend fun list(collection: String, filter: JSONObject?, fields: List<String>, sort: String?, limit: Int): List<JSONObject> {
        val url = url(collection).apply {
            filter?.let { addQueryParameter("filter", it.toString()) }
            addQueryParameter("fields", fields.joinToString(","))
            sort?.let { addQueryParameter("sort", it) }
            addQueryParameter("limit", limit.toString())
        }.build()
        val data = call(collection, Request.Builder().url(url).get()).optJSONArray("data") ?: JSONArray()
        return (0 until data.length()).map { data.getJSONObject(it) }
    }

    override suspend fun create(collection: String, body: JSONObject): JSONObject =
        call(collection, Request.Builder().url(url(collection).build()).post(body.toString().toRequestBody(JSON))).dataObject()

    override suspend fun update(collection: String, id: String, body: JSONObject): JSONObject =
        call(collection, Request.Builder().url(url(collection, id).build()).patch(body.toString().toRequestBody(JSON))).dataObject()

    private fun JSONObject.dataObject(): JSONObject = optJSONObject("data") ?: JSONObject()

    private suspend fun call(collection: String, request: Request.Builder): JSONObject = withContext(Dispatchers.IO) {
        val response = try {
            client.newCall(request.header("Authorization", "Bearer $token").build()).execute()
        } catch (e: IOException) {
            throw SyncFailure.Network(e)
        }
        response.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) {
                val error = runCatching { JSONObject(text).getJSONArray("errors").getJSONObject(0) }.getOrNull()
                val code = error?.optJSONObject("extensions")?.optString("code")
                when {
                    code == "RECORD_NOT_UNIQUE" -> throw DuplicateKey(collection)
                    it.code == 401 || it.code == 403 -> throw SyncFailure.Unauthorized(it.code)
                    it.code >= 500 -> throw SyncFailure.Server(it.code)
                    else -> throw SyncFailure.BadRequest(it.code)
                }
            }
            if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}

// --- Small helpers for filters and rows ---

internal fun obj(vararg pairs: Pair<String, Any?>): JSONObject =
    JSONObject().apply { pairs.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }

internal fun eq(value: Any?) = obj("_eq" to value)
internal fun isNull() = obj("_null" to true)
internal fun isIn(values: Collection<Any?>) = obj("_in" to JSONArray(values))
internal fun where(vararg conditions: Pair<String, JSONObject>): JSONObject = obj(*conditions)

/** A string field, or null when missing or JSON null. */
internal fun JSONObject.str(key: String): String? = if (isNull(key)) null else opt(key)?.toString()
internal fun JSONObject.long(key: String): Long? = str(key)?.toLongOrNull()
