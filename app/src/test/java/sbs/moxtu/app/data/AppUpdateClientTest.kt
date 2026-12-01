package sbs.moxtu.app.data

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class AppUpdateClientTest {
    private lateinit var server: MockWebServer
    private val endpoint get() = server.url("/moxtu-update/latest.json")

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() { server.shutdown() }

    @Test fun newerBuildUsesReleasePageAndDoesNotSendCredentials() = runBlocking {
        enqueueMetadata()
        val update = AppUpdateClient.check(endpoint, "sbs.moxtu.app", 2)
        assertEquals(AppUpdate("1.0.2", "https://gx.lycwd.com/FOl0W/4"), update)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/moxtu-update/latest.json", request.path)
        assertNull(request.getHeader("Authorization"))
        assertNull(request.getHeader("Cookie"))
    }

    @Test fun sameAndNewerInstalledBuildsAreUpToDate() = runBlocking {
        for (installedVersionCode in listOf(3, 4)) {
            enqueueMetadata()
            assertNull(AppUpdateClient.check(endpoint, "sbs.moxtu.app", installedVersionCode))
        }
    }

    @Test fun malformedOrMismatchedMetadataFailsTheCheck() {
        for (body in listOf(
            "{",
            "{}",
            """{"packageName":"sbs.other.app","versionName":"1.0.2","versionCode":3,"releaseId":4}""",
            """{"packageName":"sbs.moxtu.app","versionName":"1.0.2","versionCode":"3","releaseId":4}""",
            """{"packageName":"sbs.moxtu.app","versionName":"1.0.2","versionCode":3,"releaseId":0}""",
        )) {
            enqueueMetadata(body)
            assertThrows(IOException::class.java) {
                runBlocking { AppUpdateClient.check(endpoint, "sbs.moxtu.app", 2) }
            }
        }
    }

    @Test fun upstreamErrorFailsTheCheck() {
        server.enqueue(MockResponse().setResponseCode(502))
        assertThrows(IOException::class.java) {
            runBlocking { AppUpdateClient.check(endpoint, "sbs.moxtu.app", 2) }
        }
    }

    @Test fun updateEndpointDoesNotFollowRedirects() {
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/other")))
        enqueueMetadata()
        assertThrows(IOException::class.java) {
            runBlocking { AppUpdateClient.check(endpoint, "sbs.moxtu.app", 2) }
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun connectionTimeoutFailsTheCheck() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val client = OkHttpClient.Builder().callTimeout(250, TimeUnit.MILLISECONDS).build()
        assertThrows(InterruptedIOException::class.java) {
            runBlocking { AppUpdateClient.check(endpoint, "sbs.moxtu.app", 2, client) }
        }
    }

    private fun enqueueMetadata(
        body: String = """{"packageName":"sbs.moxtu.app","versionName":"1.0.2","versionCode":3,"releaseId":4}""",
    ) {
        server.enqueue(MockResponse().addHeader("Content-Type", "application/json").setBody(body))
    }
}
