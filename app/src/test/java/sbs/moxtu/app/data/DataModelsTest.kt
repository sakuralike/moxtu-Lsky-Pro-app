package sbs.moxtu.app.data

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DataModelsTest {
    @Test fun emptyAddressUsesOfficialSite() {
        val site = SiteConfig.normalize("  ")
        assertEquals(OFFICIAL_URL, site.rootUrl)
        assertTrue(site.isOfficial)
        assertEquals("https://moxtu.sbs/api/v2/", site.apiBase)
    }

    @Test fun normalizationRetainsDeploymentPathAndCanonicalizesOrigin() {
        val site = SiteConfig.normalize(" HTTPS://EXAMPLE.COM:443/lsky/ ")
        assertEquals("https://example.com/lsky", site.rootUrl)
        assertEquals("https://example.com/lsky/api/v2/", site.apiBase)
        assertEquals("example.com", site.host)
        assertFalse(site.isOfficial)
        assertEquals(site.key, SiteConfig.normalize("example.com/lsky").key)
    }

    @Test fun httpNeedsExplicitPerSiteConsent() {
        assertThrows(IllegalArgumentException::class.java) { SiteConfig.normalize("http://example.com") }
        val allowed = SiteConfig.normalize("http://example.com", allowHttp = true)
        assertTrue(allowed.allowHttp)
        assertEquals("http://example.com/api/v2/", allowed.apiBase)
        assertThrows(IllegalArgumentException::class.java) { allowed.copy(allowHttp = false) }
    }

    @Test fun addressRejectsCredentialsAndAmbiguousApiRoots() {
        listOf(
            "https://user:password@example.com", "https://example.com?x=1", "https://example.com/#token",
            "https://example.com/api/v1", "https://example.com/lsky/api/v2/", "javascript:alert(1)",
        ).forEach { value ->
            assertThrows(value, IllegalArgumentException::class.java) { SiteConfig.normalize(value) }
        }
    }

    @Test fun credentialScopeChangesWithTokenSitePathAndApiVersion() {
        val site = SiteConfig.normalize("https://example.com")
        val scope = credentialScope(site, "first-token")
        assertEquals(scope, credentialScope(site, "first-token"))
        assertEquals(64, scope.length)
        assertFalse(scope.contains("first-token"))
        assertNotEquals(scope, credentialScope(site, "second-token"))
        assertNotEquals(scope, credentialScope(site.copy(version = ApiVersion.V1), "first-token"))
        assertNotEquals(scope, credentialScope(SiteConfig.normalize("https://example.com/other"), "first-token"))
        assertFalse(Session("secret-token", scope).toString().contains("secret-token"))
    }

    @Test fun envelopesRecognizeVersionAndBusinessFailures() {
        val v1 = apiJson.parseToJsonElement("""{"status":true,"data":{"token":"test"},"future":7}""")
        assertEquals("test", unwrapEnvelope(ApiVersion.V1, 200, v1).asObject().str("token"))
        val v2 = apiJson.parseToJsonElement("""{"status":"success","data":{"id":8}}""")
        assertEquals(8, unwrapEnvelope(ApiVersion.V2, 201, v2).asObject().int("id"))
        val failure = apiJson.parseToJsonElement("""{"status":"error","message":"超出上传限制"}""")
        val error = assertThrows(ApiException::class.java) { unwrapEnvelope(ApiVersion.V2, 200, failure) }
        assertEquals("超出上传限制", error.message)
        assertEquals(200, error.statusCode)
        assertThrows(ApiException::class.java) { unwrapEnvelope(ApiVersion.V2, 200, v1) }
        assertThrows(ApiException::class.java) { unwrapEnvelope(ApiVersion.V1, 200, v2) }
        assertEquals(JsonNull, unwrapEnvelope(ApiVersion.V2, 204, JsonNull))
    }

    @Test fun paginationHandlesLegacyAndResourceEnvelopes() {
        val legacy = apiJson.parseToJsonElement("""{"current_page":2,"last_page":3,"data":[{"id":"a"}],"next_page_url":"https://example.com/api/v1/images?page=3"}""")
        val page1 = parsePage(legacy, 1) { it.asObject().str("id") }
        assertEquals(listOf("a"), page1.items)
        assertEquals(2, page1.page)
        assertTrue(page1.hasMore)
        val modern = apiJson.parseToJsonElement("""{"data":[{"id":9}],"links":{"next":null},"meta":{"current_page":4,"last_page":4}}""")
        val page2 = parsePage(modern, 1) { it.asObject().str("id") }
        assertEquals(listOf("9"), page2.items)
        assertEquals(4, page2.page)
        assertFalse(page2.hasMore)
    }

    @Test fun photoParsingPreservesUnknownFieldsAndNormalizesSize() {
        val element = apiJson.parseToJsonElement("""{"key":"Abc12","origin_name":"cat.png","size":"1.5","width":"400","links":{"url":"https://cdn.example.com/cat.png","thumbnail_url":"https://cdn.example.com/thumb.png"},"future":{"x":1}}""")
        val photo = parsePhoto(element)
        assertEquals("Abc12", photo.id)
        assertEquals("cat.png", photo.name)
        assertEquals(1536L, photo.size)
        assertEquals(400, photo.width)
        assertEquals("https://cdn.example.com/cat.png", photo.url)
        assertEquals(1, photo.raw.obj("future").int("x"))
        assertEquals(JsonObject(emptyMap()), JsonNull.asObject())
    }
}
