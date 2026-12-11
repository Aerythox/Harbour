package com.vertex.harbour.core.sync.direct

import com.vertex.harbour.core.sync.SyncFailure
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Local mock server only: never a real Directus. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HttpDirectusTest {
    private lateinit var server: MockWebServer
    private lateinit var directus: HttpDirectus

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        directus = HttpDirectus(server.url("/").toString(), "test-token")
    }

    @After fun tearDown() = server.shutdown()

    @Test fun listSendsTheTokenFilterAndSort() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"i1","status":"AVAILABLE"}]}"""))
        val rows = directus.list("acme_harbour_items", where("code" to eq("INV-000001")), listOf("id", "status"), "-seq", 1)

        assertEquals("i1", rows.single().str("id"))
        val request = server.takeRequest()
        assertEquals("Bearer test-token", request.getHeader("Authorization"))
        assertEquals("/items/acme_harbour_items", request.requestUrl!!.encodedPath)
        assertEquals("""{"code":{"_eq":"INV-000001"}}""", request.requestUrl!!.queryParameter("filter"))
        assertEquals("-seq", request.requestUrl!!.queryParameter("sort"))
        assertEquals("id,status", request.requestUrl!!.queryParameter("fields"))
    }

    @Test fun createAndUpdateSendJsonBodies() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"data":{"id":"x"}}"""))
        server.enqueue(MockResponse().setBody("""{"data":{"id":"x","name":"B"}}"""))
        assertEquals("x", directus.create("acme_harbour_items", obj("id" to "x")).str("id"))
        assertEquals("B", directus.update("acme_harbour_items", "x", obj("name" to "B")).str("name"))

        assertEquals("POST", server.takeRequest().method)
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/items/acme_harbour_items/x", patch.requestUrl!!.encodedPath)
        assertEquals("""{"name":"B"}""", patch.body.readUtf8())
    }

    @Test fun errorsMapToSyncFailures() {
        server.enqueue(MockResponse().setResponseCode(400).setBody(
            """{"errors":[{"message":"Value has to be unique","extensions":{"code":"RECORD_NOT_UNIQUE"}}]}""",
        ))
        assertThrows(DuplicateKey::class.java) { runBlocking { directus.create("acme_harbour_sync_ops", obj("op_id" to "a")) } }

        server.enqueue(MockResponse().setResponseCode(401))
        assertThrows(SyncFailure.Unauthorized::class.java) { runBlocking { directus.list("acme_harbour_items") } }
        server.enqueue(MockResponse().setResponseCode(503))
        assertThrows(SyncFailure.Server::class.java) { runBlocking { directus.list("acme_harbour_items") } }
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"errors":[{"message":"Invalid payload"}]}"""))
        assertThrows(SyncFailure.BadRequest::class.java) { runBlocking { directus.list("acme_harbour_items") } }

        server.shutdown()
        assertThrows(SyncFailure.Network::class.java) { runBlocking { directus.list("acme_harbour_items") } }
    }
}
