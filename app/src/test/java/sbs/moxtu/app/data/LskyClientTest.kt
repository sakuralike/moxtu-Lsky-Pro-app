package sbs.moxtu.app.data

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LskyClientTest {
    private lateinit var server: MockWebServer

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.shutdown() }

    private fun site(version: ApiVersion = ApiVersion.V2, path: String = "") =
        SiteConfig.normalize(server.url(path.ifBlank { "/" }).toString(), allowHttp = true).copy(version = version)

    @Test fun authenticatedRequestStaysInsideApiDeploymentPath() = runBlocking {
        server.enqueue(json("""{"status":"success","data":{"id":7}}"""))
        val client = LskyClient(site(path = "/lsky/"), "site-token")
        assertEquals(7, client.request("GET", "/user/profile").asObject().int("id"))
        val recorded = server.takeRequest()
        assertEquals("/lsky/api/v2/user/profile", recorded.path)
        assertEquals("Bearer site-token", recorded.getHeader("Authorization"))
        listOf("../outside", "../../outside", "%2e%2e/outside", "https://cdn.example.com/a.png", "//other.example.com/api/v2/").forEach { path ->
            try {
                client.request("GET", path)
                throw AssertionError("Expected invalid API path to be rejected")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun crossOriginRedirectNeverReceivesCredentials() = runBlocking {
        val other = MockWebServer().apply { start() }
        try {
            other.enqueue(json("""{"status":"success","data":{"id":99}}"""))
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", other.url("/api/v2/user/profile")))
            val error = failure { LskyClient(site(), "private-token").profile() }
            assertEquals(302, error.statusCode)
            assertEquals("Bearer private-token", server.takeRequest().getHeader("Authorization"))
            assertEquals(0, other.requestCount)
        } finally {
            other.shutdown()
        }
    }

    @Test fun discoveryUsesNoCredentialsAndRejectsWrongVersionEnvelope() = runBlocking {
        server.enqueue(json("""{"status":true,"data":{"app":{}}}"""))
        server.enqueue(json("""{"status":true,"data":{"strategies":[]}}"""))
        val discovered = discover(server.url("/").toString(), allowHttp = true)
        assertEquals(ApiVersion.V1, discovered.version)
        val v2 = server.takeRequest()
        val v1 = server.takeRequest()
        assertEquals("/api/v2/configs", v2.path)
        assertEquals("/api/v1/strategies", v1.path)
        assertNull(v2.getHeader("Authorization"))
        assertNull(v1.getHeader("Authorization"))
    }

    @Test fun loginUsesVersionSpecificFieldsAndKeepsSessionOnlyInItsInstance() = runBlocking {
        server.enqueue(json("""{"status":"success","data":{"token":"new-token"}}""").addHeader("Set-Cookie", "session=private-cookie; Path=/; HttpOnly"))
        server.enqueue(json("""{"status":"success","data":{"id":1}}"""))
        server.enqueue(json("""{"status":"success","data":{"id":2}}"""))
        val config = site()
        val client = LskyClient(config)
        assertEquals("new-token", client.login("demo@example.com", "password"))
        client.profile()
        LskyClient(config, "other-token").profile()
        val login = server.takeRequest()
        val loginBody = apiJson.parseToJsonElement(login.body.readUtf8()).asObject()
        assertEquals("demo@example.com", loginBody.str("username"))
        assertEquals("email", loginBody.str("login_type"))
        assertNull(login.getHeader("Authorization"))
        val same = server.takeRequest()
        assertEquals("session=private-cookie", same.getHeader("Cookie"))
        assertEquals("Bearer new-token", same.getHeader("Authorization"))
        val other = server.takeRequest()
        assertNull(other.getHeader("Cookie"))
        assertEquals("Bearer other-token", other.getHeader("Authorization"))
    }

    @Test fun v1LoginAndSearchUseLegacyContract() = runBlocking {
        server.enqueue(json("""{"status":true,"data":{"token":"legacy-token"}}"""))
        server.enqueue(json("""{"status":true,"data":{"current_page":1,"last_page":1,"data":[]}}"""))
        val client = LskyClient(site(ApiVersion.V1))
        client.login("legacy@example.com", "password")
        client.photos(q = "kitten sort:oldest", albumId = "3")
        val login = server.takeRequest()
        assertEquals("/api/v1/tokens", login.path)
        val body = apiJson.parseToJsonElement(login.body.readUtf8()).asObject()
        assertEquals("legacy@example.com", body.str("email"))
        assertFalse(body.containsKey("username"))
        val photos = server.takeRequest()
        assertEquals("kitten", photos.requestUrl?.queryParameter("keyword"))
        assertEquals("earliest", photos.requestUrl?.queryParameter("order"))
        assertNull(photos.requestUrl?.queryParameter("q"))
        assertEquals("3", photos.requestUrl?.queryParameter("album_id"))
    }

    @Test fun deleteAcceptsNoContentAndUsesRootArray() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        LskyClient(site(), "token").deletePhotos(listOf("1", "2"))
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v2/user/photos", request.path)
        assertEquals("[1,2]", request.body.readUtf8())
    }

    @Test fun businessErrorsAreNotReportedAsHttpSuccess() = runBlocking {
        server.enqueue(json("""{"status":"error","message":"没有上传权限"}"""))
        val error = failure { LskyClient(site(), "token").request("POST", "upload") }
        assertEquals("没有上传权限", error.message)
        assertEquals(200, error.statusCode)
        server.enqueue(MockResponse().setResponseCode(204))
        assertEquals(JsonNull, LskyClient(site()).request("DELETE", "user/albums/1"))
    }

    @Test fun uploadOnlyTokenDoesNotRequireProfilePermission() = runBlocking {
        server.enqueue(json("""{"status":"success","data":{"app":{}}}"""))
        server.enqueue(json("""{"status":"success","data":{"group":{},"storages":[{"id":1,"name":"local"}]}}"""))
        server.enqueue(json("""{"status":"error","message":"profile access denied"}""").setResponseCode(403))
        server.enqueue(json("""{"status":"success","data":{"abilities":["upload:write"]}}"""))
        val info = LskyClient(site(), "upload-only-token").initialize()
        assertNull(info.profile)
        assertEquals(setOf("upload:write"), info.permissions)
        assertEquals("1", info.storages.single().id)
    }

    @Test fun albumTokenHeaderIsAllowedButCredentialOverridesAreRejected() = runBlocking {
        val client = LskyClient(site(), "private-token")
        server.enqueue(json("""{"status":"success","data":[]}"""))
        client.request("GET", "explore/albums/1/photos", headers = mapOf("X-Album-Token" to "album-access-token"))
        val request = server.takeRequest()
        assertEquals("album-access-token", request.getHeader("X-Album-Token"))
        assertEquals("Bearer private-token", request.getHeader("Authorization"))
        listOf(
            "Authorization" to "other-token", "Host" to "other.example.com", "Cookie" to "session=other",
            "X-Album-Token" to "first\r\nAuthorization: injected", "X-Album-Token\n" to "value",
        ).forEach { (name, value) ->
            try {
                client.request("GET", "explore/albums/1/photos", headers = mapOf(name to value))
                throw AssertionError("Expected unsafe header to be rejected")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun cancellationInterruptsResponseBodyRead() = runBlocking {
        server.enqueue(json("""{"status":"success","data":{"id":1}}""").setBodyDelay(3, TimeUnit.SECONDS))
        val request = async(Dispatchers.IO) { LskyClient(site(), "token").profile() }
        assertTrue(withContext(Dispatchers.IO) { server.takeRequest(3, TimeUnit.SECONDS) } != null)
        delay(100)
        withTimeout(1_500) { request.cancelAndJoin() }
        assertTrue(request.isCancelled)
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private suspend fun failure(block: suspend () -> Unit): ApiException {
        try {
            block()
        } catch (error: ApiException) {
            return error
        }
        throw AssertionError("Expected API failure")
    }
}
