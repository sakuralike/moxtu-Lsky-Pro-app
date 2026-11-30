package sbs.moxtu.app.data

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer

class ApiException(
    message: String,
    val statusCode: Int = 0,
    val response: JsonElement = JsonNull,
) : IOException(message)

internal val apiJson = Json { ignoreUnknownKeys = true }

class LskyClient(val site: SiteConfig, private var token: String? = null) {
    private val base = site.apiBase.toHttpUrl()
    private val client = OkHttpClient.Builder()
        .cookieJar(SiteCookieJar(base))
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    suspend fun initialize(): SiteInfo {
        if (site.version == ApiVersion.V1) {
            val strategies = request("GET", "strategies").asObject()
            return SiteInfo(
                config = JsonObject(emptyMap()),
                group = JsonObject(emptyMap()),
                profile = if (hasToken) optionalProfile() else null,
                permissions = if (hasToken) setOf(
                    "upload:write", "user:profile:read", "user:photo:read", "user:photo:write",
                    "user:album:read", "user:album:delete",
                ) else emptySet(),
                storages = strategies.arr("strategies").mapNotNull(::parseStorage),
            )
        }
        val config = request("GET", "configs").asObject()
        val group = request("GET", "group").asObject()
        val user = if (hasToken) optionalProfile() else null
        val permissions = if (hasToken) {
            try {
                request("GET", "user/tokens/permissions").asObject().arr("abilities")
                    .map { it.asString() }.filter { it.isNotBlank() }.toSet()
                    .let { if ("api:client" in it) it + "*" else it }
            } catch (error: ApiException) {
                if (error.statusCode !in setOf(403, 404)) throw error
                emptySet()
            }
        } else emptySet()
        return SiteInfo(config, group, user, permissions, group.arr("storages").mapNotNull(::parseStorage))
    }

    suspend fun login(
        identifier: String,
        password: String,
        loginType: String = "email",
        countryCode: String = "cn",
    ): String {
        val payload = buildJsonObject {
            if (site.version == ApiVersion.V1) {
                put("email", identifier)
            } else {
                put("login_type", loginType)
                put("username", identifier)
                put("remember", true)
                if (loginType == "phone") put("country_code", countryCode)
            }
            put("password", password)
        }
        val result = request("POST", if (site.version == ApiVersion.V1) "tokens" else "login", body = payload, auth = false)
        return result.asObject().str("token").ifBlank { throw ApiException("登录响应未包含访问令牌") }
            .also { token = it }
    }

    suspend fun profile(): JsonObject =
        request("GET", if (site.version == ApiVersion.V1) "profile" else "user/profile").asObject()

    suspend fun photos(page: Int = 1, q: String = "", albumId: String? = null): Page<Photo> {
        val query = mutableMapOf("page" to page.toString())
        if (q.isNotBlank()) {
            if (site.version == ApiVersion.V1) {
                val sort = Regex("(?:^|\\s)sort:(latest|oldest)(?=\\s|$)")
                sort.find(q)?.groupValues?.get(1)?.let { query["order"] = if (it == "oldest") "earliest" else "newest" }
                q.replace(sort, " ").trim().takeIf(String::isNotBlank)?.let { query["keyword"] = it }
            } else query["q"] = q
        }
        if (!albumId.isNullOrBlank()) query["album_id"] = albumId
        return parsePage(request("GET", if (site.version == ApiVersion.V1) "images" else "user/photos", query), page) {
            parsePhoto(it, site.version)
        }
    }

    suspend fun albums(page: Int = 1, q: String = ""): Page<Album> {
        val query = mutableMapOf("page" to page.toString())
        if (q.isNotBlank()) query[if (site.version == ApiVersion.V1) "keyword" else "q"] = q
        return parsePage(request("GET", if (site.version == ApiVersion.V1) "albums" else "user/albums", query), page, ::parseAlbum)
    }

    suspend fun photo(id: String): Photo {
        checkV2("API v1 不提供图片详情接口，请从图库选择图片")
        return parsePhoto(request("GET", "user/photos/${pathId(id)}"))
    }

    suspend fun deletePhotos(ids: List<String>) {
        if (ids.isEmpty()) return
        if (site.version == ApiVersion.V1) {
            ids.forEach { request("DELETE", "images/${pathId(it)}") }
        } else {
            request("DELETE", "user/photos", body = JsonArray(ids.map(::idValue)))
        }
    }

    suspend fun deleteAlbum(id: String) {
        request("DELETE", "${if (site.version == ApiVersion.V1) "albums" else "user/albums"}/${pathId(id)}")
    }

    suspend fun upload(
        file: File,
        name: String,
        mime: String,
        params: Map<String, String>,
        progress: (Long, Long) -> Unit,
    ): Photo {
        require(file.isFile) { "待上传文件不存在" }
        val data = MultipartBody.Builder().setType(MultipartBody.FORM)
        params.filterKeys { it != "file" }.forEach { (key, value) -> data.addFormDataPart(key, value) }
        data.addFormDataPart("file", name, ProgressBody(file.asRequestBody(mime.toMediaTypeOrNull()), progress))
        val url = apiUrl("upload", emptyMap())
        val request = requestBuilder(url, true).post(data.build()).build()
        return parsePhoto(execute(request), site.version)
    }

    suspend fun multipart(
        path: String,
        file: File,
        name: String,
        mime: String,
        field: String = "file",
        fields: Map<String, String> = emptyMap(),
    ): JsonElement {
        require(file.isFile) { "待上传文件不存在" }
        val data = MultipartBody.Builder().setType(MultipartBody.FORM)
        fields.filterKeys { it != field }.forEach { (key, value) -> data.addFormDataPart(key, value) }
        data.addFormDataPart(field, name, file.asRequestBody(mime.toMediaTypeOrNull()))
        return execute(requestBuilder(apiUrl(path, emptyMap()), true).post(data.build()).build())
    }

    suspend fun request(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JsonElement? = null,
        auth: Boolean = true,
        headers: Map<String, String> = emptyMap(),
    ): JsonElement {
        val verb = method.uppercase()
        require(verb in setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")) { "不支持的请求方法" }
        val content = when {
            verb == "GET" || verb == "HEAD" -> null
            body != null -> body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            verb in setOf("POST", "PUT", "PATCH") -> "".toRequestBody(null)
            else -> null
        }
        return execute(requestBuilder(apiUrl(path, query), auth, headers).method(verb, content).build())
    }

    private val hasToken: Boolean get() = !token.isNullOrBlank()

    private suspend fun optionalProfile(): JsonObject? = try {
        profile()
    } catch (error: ApiException) {
        if (error.statusCode != 403) throw error
        null
    }

    private fun requestBuilder(url: HttpUrl, auth: Boolean, headers: Map<String, String> = emptyMap()): Request.Builder {
        require(isScopedApiUrl(base, url)) { "已阻止向站点 API 范围之外发送请求" }
        return Request.Builder().url(url).header("Accept", "application/json").apply {
            if (auth && hasToken) header("Authorization", "Bearer $token")
            headers.forEach { (name, value) ->
                require(name.lowercase() in setOf("x-album-token") && name.none(Char::isISOControl) && value.none(Char::isISOControl)) {
                    "不允许覆盖此请求头"
                }
                header(name, value)
            }
        }
    }

    private fun apiUrl(path: String, query: Map<String, String>): HttpUrl {
        require("://" !in path && !path.startsWith("//") && '\\' !in path && '?' !in path && '#' !in path &&
            !Regex("%2f|%5c", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
            "API 路径不合法"
        }
        val url = base.resolve(path.trimStart('/')) ?: throw IllegalArgumentException("API 路径不合法")
        require(isScopedApiUrl(base, url)) { "API 路径超出本站范围" }
        return url.newBuilder().apply { query.forEach { (key, value) -> addQueryParameter(key, value) } }.build()
    }

    private suspend fun execute(request: Request): JsonElement = client.newCall(request).await { response ->
            if (response.code in 300..399) throw ApiException("API 发生重定向，已停止发送凭据，请检查站点地址", response.code)
            if (response.code == 204) return@await JsonNull
            val text = response.body?.string().orEmpty()
            val document = try {
                if (text.isBlank()) JsonNull else apiJson.parseToJsonElement(text)
            } catch (_: IllegalArgumentException) {
                throw ApiException(if (response.isSuccessful) "服务器未返回兼容的 JSON 数据" else "服务器请求失败（${response.code}）", response.code)
            }
            unwrapEnvelope(site.version, response.code, document)
    }

    private fun checkV2(message: String) {
        if (site.version != ApiVersion.V2) throw ApiException(message)
    }

    companion object {
        suspend fun discover(input: String, allowHttp: Boolean = false): SiteConfig {
            val normalized = SiteConfig.normalize(input, allowHttp)
            val v2 = normalized.copy(version = ApiVersion.V2)
            try {
                val data = LskyClient(v2).request("GET", "configs", auth = false).asObject()
                if (data["app"] is JsonObject) return v2
            } catch (_: IOException) {
            }
            val v1 = normalized.copy(version = ApiVersion.V1)
            try {
                val data = LskyClient(v1).request("GET", "strategies", auth = false).asObject()
                if (data["strategies"] is JsonArray) return v1
            } catch (_: IOException) {
            }
            throw ApiException("未识别到兼容的兰空 API，请确认站点地址及 API 是否已开启")
        }
    }
}

suspend fun discover(input: String, allowHttp: Boolean = false): SiteConfig = LskyClient.discover(input, allowHttp)

internal fun unwrapEnvelope(version: ApiVersion, statusCode: Int, document: JsonElement): JsonElement {
    val envelope = document as? JsonObject
    if (statusCode !in 200..299) {
        throw ApiException(envelope?.str("message")?.ifBlank { null } ?: "服务器请求失败（$statusCode）", statusCode, document)
    }
    if (statusCode == 204) return JsonNull
    val success = when (version) {
        ApiVersion.V1 -> (envelope?.get("status") as? JsonPrimitive)?.booleanOrNull == true
        ApiVersion.V2 -> envelope?.str("status") == "success"
    }
    if (!success) throw ApiException(envelope?.str("message")?.ifBlank { null } ?: "服务器返回格式不兼容", statusCode, document)
    return envelope?.get("data") ?: JsonNull
}

internal fun <T> parsePage(data: JsonElement, requestedPage: Int, map: (JsonElement) -> T): Page<T> {
    val root = data.asObject()
    val meta = root.obj("meta")
    val page = meta.int("current_page", root.int("current_page", requestedPage))
    val last = meta.int("last_page", root.int("last_page", page))
    val items = if (data is JsonArray) data else root.arr("data")
    val next = root.str("next_page_url").ifBlank { root.obj("links").str("next") }
    return Page(items.map(map), page, next.isNotBlank() || page < last)
}

internal fun parsePhoto(element: JsonElement): Photo = parsePhoto(element, ApiVersion.V2)

internal fun parsePhoto(element: JsonElement, version: ApiVersion): Photo {
    val raw = element.asObject()
    val links = raw.obj("links")
    val url = raw.str("public_url").ifBlank { raw.str("url").ifBlank { links.str("url") } }
    val size = raw.str("size").toDoubleOrNull()?.times(1024)?.toLong() ?: 0L
    return Photo(
        id = if (version == ApiVersion.V1) raw.str("key").ifBlank { raw.str("id") }
            else raw.str("id").ifBlank { raw.str("key") },
        name = raw.str("origin_name").ifBlank { raw.str("name").ifBlank { raw.str("filename") } },
        url = url,
        thumbnail = raw.str("thumbnail_url").ifBlank { links.str("thumbnail_url").ifBlank { url } },
        width = raw.int("width"), height = raw.int("height"), size = size,
        isPublic = raw.bool("is_public", raw.str("permission") == "public"), raw = raw,
    )
}

internal fun parseAlbum(element: JsonElement): Album {
    val raw = element.asObject()
    return Album(raw.str("id"), raw.str("name"), raw.str("intro"), raw.int("photo_count", raw.int("image_num")), raw)
}

private fun parseStorage(element: JsonElement): Storage? {
    val raw = element.asObject()
    return raw.str("id").takeIf { it.isNotBlank() }?.let { Storage(it, raw.str("name")) }
}

internal fun isScopedApiUrl(base: HttpUrl, url: HttpUrl): Boolean =
    base.scheme == url.scheme && base.host == url.host && base.port == url.port &&
        url.encodedPath.startsWith(base.encodedPath)

private fun pathId(value: String): String {
    require(value.isNotBlank() && value.all { it.isLetterOrDigit() || it == '-' || it == '_' }) { "资源 ID 不合法" }
    return value
}

private fun idValue(value: String): JsonPrimitive = value.toLongOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(value)

private class SiteCookieJar(private val base: HttpUrl) : CookieJar {
    private val cookies = mutableListOf<Cookie>()
    @Synchronized override fun saveFromResponse(url: HttpUrl, values: List<Cookie>) {
        if (!isScopedApiUrl(base, url)) return
        values.forEach { incoming ->
            cookies.removeAll { it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path }
            if (incoming.expiresAt > System.currentTimeMillis()) cookies += incoming
        }
    }
    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!isScopedApiUrl(base, url)) return emptyList()
        cookies.removeAll { it.expiresAt <= System.currentTimeMillis() }
        return cookies.filter { it.matches(url) }
    }
}

private class ProgressBody(private val delegate: RequestBody, private val progress: (Long, Long) -> Unit) : RequestBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun writeTo(sink: BufferedSink) {
        val total = contentLength()
        var sent = 0L
        progress(0L, total)
        val counting = object : ForwardingSink(sink) {
            override fun write(source: okio.Buffer, byteCount: Long) {
                super.write(source, byteCount)
                sent += byteCount
                progress(sent, total)
            }
        }.buffer()
        delegate.writeTo(counting)
        counting.flush()
    }
}

private suspend fun Call.await(read: (Response) -> JsonElement): JsonElement = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, error: IOException) {
            if (continuation.isActive) continuation.resumeWithException(error)
        }
        override fun onResponse(call: Call, response: Response) {
            val result = runCatching { response.use(read) }
            if (continuation.isActive) continuation.resumeWith(result)
        }
    })
}
