package sbs.moxtu.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MoxtuTaskClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: MoxtuTaskClient

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        client = MoxtuTaskClient(server.url("/").toString().toHttpUrl(), "task-token")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun taskClientUsesRootScopedApiAndBearerToken() = runBlocking {
        server.enqueue(json("""{"status":"success","data":{"eligible":true,"is_admin":false}}"""))
        server.enqueue(json("""{"status":"success","data":[{"id":4,"title":"看广告","type":"ad","validator_config":{},"reward_config":{"capacity_kib":1024,"duration_seconds":60},"countdown_seconds":5,"period":"daily","max_claims":2,"reward_type":"capacity","claim_status":"pending","claims_remaining":1}]}"""))

        val access = client.access()
        val tasks = client.tasks()

        assertTrue(access.eligible)
        assertFalse(access.isAdmin)
        assertEquals(1, tasks.size)
        assertEquals(4L, tasks.single().id)
        assertEquals(1024L, tasks.single().reward.capacityKib)
        assertEquals(1L, tasks.single().claimsRemaining)
        val accessRequest = server.takeRequest()
        assertEquals("/api/moxtu/access", accessRequest.path)
        assertEquals("Bearer task-token", accessRequest.getHeader("Authorization"))
        assertEquals("/api/moxtu/tasks", server.takeRequest().path)
    }

    @Test
    fun taskCenterSupportsLoggedInApiV2Sites() {
        val thirdParty = SiteConfig.normalize("https://example.com")
        assertTrue(taskCenterSupported(SiteConfig(), true))
        assertTrue(taskCenterSupported(thirdParty, true))
        assertFalse(taskCenterSupported(SiteConfig(), false))
        assertFalse(taskCenterSupported(SiteConfig().copy(version = ApiVersion.V1), true))
        assertNotNull(MoxtuTaskClient.forSite(SiteConfig(), "token"))
        assertNotNull(MoxtuTaskClient.forSite(thirdParty, "token"))
        assertNull(MoxtuTaskClient.forSite(SiteConfig().copy(version = ApiVersion.V1), "token"))
        assertNull(MoxtuTaskClient.forSite(thirdParty, ""))
    }

    @Test
    fun taskProbeKeysAreIsolatedBySiteAndCredentialScope() {
        val first = SiteConfig.normalize("https://example.com")
        val second = SiteConfig.normalize("https://other.example")
        assertNotEquals(taskProbeKey(first, "alpha"), taskProbeKey(second, "alpha"))
        assertNotEquals(taskProbeKey(first, "alpha"), taskProbeKey(first, "beta"))
        assertNotEquals(taskProbeKey(first, "alpha"), taskProbeKey(first, null))
    }

    @Test
    fun deploymentPrefixIsPreservedAndTraversalIsRejected() {
        val prefixed = MoxtuTaskClient(server.url("/lsky/").toString().toHttpUrl(), "token")
        assertEquals("/lsky/api/moxtu/tasks/9/click", prefixed.resolve("tasks/9/click").encodedPath)
        val thirdParty = MoxtuTaskClient.forSite(SiteConfig.normalize("https://example.com/lsky"), "token")
        assertNotNull(thirdParty)
        assertEquals("/lsky/api/moxtu/access", thirdParty!!.resolve("access").encodedPath)
        listOf("../outside", "../../outside", "%2e%2e/outside", "https://example.com/a.png", "//example.com/api/moxtu/").forEach { path ->
            assertThrows(path, IllegalArgumentException::class.java) { prefixed.resolve(path) }
        }
    }

    @Test
    fun availabilityProbeRequiresACompleteJsonEnvelope() = runBlocking {
        server.enqueue(json("""{"status":"success","data":{"eligible":false,"is_admin":false}}"""))
        assertTrue(client.isAvailable())
        assertEquals("/api/moxtu/access", server.takeRequest().path)

        server.enqueue(json("""{"status":"success","data":{}}"""))
        assertFalse(client.isAvailable())

        server.enqueue(json("""{"status":"success","data":{"eligible":"true","is_admin":false}}"""))
        assertFalse(client.isAvailable())

        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        assertFalse(client.isAvailable())

        server.enqueue(MockResponse().setResponseCode(401))
        assertFalse(client.isAvailable())

        server.enqueue(MockResponse().setResponseCode(403))
        assertFalse(client.isAvailable())

        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>not found</html>"))
        assertFalse(client.isAvailable())
    }

    @Test
    fun sessionClickShareAndCheckInUseExpectedBodies() = runBlocking {
        server.enqueue(json("""{"status":"success","data":{"task":{"id":1,"title":"广告","type":"ad","validator_config":{},"reward_config":{}},"claim_id":11,"session_token":"${"a".repeat(64)}","server_time":1000.5,"eligible_at":1005.5,"expires_at":1600.5}}"""))
        server.enqueue(json("""{"status":"success","data":{"clicked":true}}"""))
        server.enqueue(json("""{"status":"success","data":{"rewards":[],"share_id":8,"photo_count":1}}"""))
        server.enqueue(json("""{"status":"success","data":{"checked_in_today":true,"already_checked_in":false,"streak_days":2,"streak_target":7,"rewarded":false,"rewards":[]}}"""))

        val session = client.startAd(1)
        assertEquals(11L, session.claimId)
        assertEquals(5.0, session.eligibleAt!! - session.serverTime!!, 0.001)
        assertTrue(client.click(1, session.sessionToken))
        client.completeShare(1, session.sessionToken, 8)
        val checked = client.checkIn(2)
        assertEquals(2, checked.streakDays)
        assertEquals(7, checked.streakTarget)
        assertFalse(checked.rewarded)

        assertEquals("/api/moxtu/tasks/1/ad-session", server.takeRequest().path)
        val click = server.takeRequest()
        assertEquals("/api/moxtu/tasks/1/click", click.path)
        assertEquals("""{"session_token":"${"a".repeat(64)}"}""", click.body.readUtf8())
        val share = server.takeRequest()
        assertEquals("/api/moxtu/tasks/1/share-complete", share.path)
        assertTrue(share.body.readUtf8().contains(""""share_id":8"""))
        assertEquals("/api/moxtu/tasks/2/check-in", server.takeRequest().path)
    }

    @Test
    fun redirectsAreRejectedWithoutLeakingBearerToken() = runBlocking {
        val other = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", other.url("/api/moxtu/access")))
            val error = assertThrows(ApiException::class.java) { runBlocking { client.access() } }
            assertEquals(302, error.statusCode)
            assertEquals("Bearer task-token", server.takeRequest().getHeader("Authorization"))
            assertEquals(0, other.requestCount)

            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", other.url("/api/moxtu/access")))
            assertFalse(client.isAvailable())
            assertEquals("Bearer task-token", server.takeRequest().getHeader("Authorization"))
            assertEquals(0, other.requestCount)
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun disabledTaskSystemIsReportedClearly() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        val error = assertThrows(ApiException::class.java) { runBlocking { client.access() } }
        assertEquals(404, error.statusCode)
        assertEquals("当前站点任务中心尚未启用或任务不存在", error.message)
    }

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
