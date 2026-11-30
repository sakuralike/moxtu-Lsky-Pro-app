package sbs.moxtu.app.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val OFFICIAL_URL = "https://moxtu.sbs"

enum class ApiVersion { V1, V2 }

data class SiteConfig(
    val rootUrl: String = OFFICIAL_URL,
    val version: ApiVersion = ApiVersion.V2,
    val allowHttp: Boolean = false,
) {
    private val root: HttpUrl = parseRoot(rootUrl, allowHttp)
    val key: String get() = "${root.toString().trimEnd('/')}#${version.name.lowercase()}"
    val isOfficial: Boolean get() = root.toString().trimEnd('/') == OFFICIAL_URL
    val host: String get() = root.host
    val apiBase: String get() = "${root.toString().trimEnd('/')}/api/${version.name.lowercase()}/"

    companion object {
        fun normalize(input: String, allowHttp: Boolean = false): SiteConfig {
            val value = input.trim().ifEmpty { OFFICIAL_URL }
            val url = parseRoot(if ("://" in value) value else "https://$value", allowHttp)
            return SiteConfig(url.toString().trimEnd('/'), allowHttp = allowHttp)
        }

        private fun parseRoot(value: String, allowHttp: Boolean): HttpUrl {
            val url = value.toHttpUrlOrNull() ?: throw IllegalArgumentException("请输入有效的站点域名")
            require(url.scheme == "https" || (url.scheme == "http" && allowHttp)) {
                "此站点使用 HTTP，请先确认允许明文连接"
            }
            require(url.username.isEmpty() && url.password.isEmpty()) { "站点地址不能包含账号或密码" }
            require(url.query == null && url.fragment == null) {
                "站点地址不能包含查询参数或片段"
            }
            require(!Regex("/api/v[12]/?$", RegexOption.IGNORE_CASE).containsMatchIn(url.encodedPath)) {
                "请输入图床地址，不要包含 /api/v1 或 /api/v2"
            }
            return url
        }
    }
}

data class Storage(val id: String, val name: String)

data class SiteInfo(
    val config: JsonObject,
    val group: JsonObject,
    val profile: JsonObject? = null,
    val permissions: Set<String> = emptySet(),
    val storages: List<Storage> = emptyList(),
)

data class Photo(
    val id: String,
    val name: String,
    val url: String,
    val thumbnail: String,
    val width: Int = 0,
    val height: Int = 0,
    val size: Long = 0,
    val isPublic: Boolean = false,
    val raw: JsonObject,
)

data class Album(
    val id: String,
    val name: String,
    val intro: String,
    val imageCount: Int,
    val raw: JsonObject,
)

data class Page<T>(val items: List<T>, val page: Int, val hasMore: Boolean)

data class Session(val token: String, val scope: String, val userId: String = "") {
    override fun toString(): String = "Session(token=<redacted>, scope=$scope, userId=$userId)"
}

data class AppPreferences(
    val site: SiteConfig = SiteConfig(),
    val theme: String = "system",
    val linkFormat: String = "direct",
    val wifiOnly: Boolean = false,
)

fun JsonObject.str(key: String, fallback: String = ""): String =
    (get(key) as? JsonPrimitive)?.contentOrNull ?: fallback

fun JsonObject.int(key: String, fallback: Int = 0): Int =
    (get(key) as? JsonPrimitive)?.intOrNull ?: str(key).toDoubleOrNull()?.toInt() ?: fallback

fun JsonObject.long(key: String, fallback: Long = 0): Long =
    (get(key) as? JsonPrimitive)?.longOrNull ?: str(key).toDoubleOrNull()?.toLong() ?: fallback

fun JsonObject.bool(key: String, fallback: Boolean = false): Boolean =
    (get(key) as? JsonPrimitive)?.booleanOrNull
        ?: when (str(key).lowercase()) { "1" -> true; "0" -> false; else -> fallback }

fun JsonObject.obj(key: String): JsonObject = get(key).asObject()
fun JsonObject.arr(key: String): JsonArray = get(key).asArray()
fun JsonElement?.asObject(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
fun JsonElement?.asArray(): JsonArray = this as? JsonArray ?: JsonArray(emptyList())
fun JsonElement?.asString(fallback: String = ""): String =
    if (this == null || this is JsonNull) fallback else (this as? JsonPrimitive)?.contentOrNull ?: fallback
