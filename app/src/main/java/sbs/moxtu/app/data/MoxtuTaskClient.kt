package sbs.moxtu.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

data class TaskAccess(val eligible: Boolean, val isAdmin: Boolean)

data class TaskValidatorConfig(
    val requiredPhotoCount: Int = 1,
    val streakDays: Int = 0,
    val currentStreak: Int = 0,
    val checkedInToday: Boolean = false,
)

data class TaskRewardConfig(
    val capacityKib: Long = 0,
    val groupName: String = "",
    val durationSeconds: Long = 0,
    val delaySeconds: Long = 0,
)

data class MoxtuTask(
    val id: Long,
    val title: String,
    val description: String,
    val type: String,
    val validator: TaskValidatorConfig,
    val adImageUrl: String,
    val adTitle: String,
    val adText: String,
    val adUrl: String,
    val countdownSeconds: Int,
    val period: String,
    val maxClaims: Int,
    val rewardType: String,
    val reward: TaskRewardConfig,
    val activeUntil: String,
    val claimStatus: String,
    val claimsRemaining: Long?,
)

data class TaskSession(
    val task: MoxtuTask?,
    val claimId: Long?,
    val sessionToken: String,
    val serverTime: Double?,
    val eligibleAt: Double?,
    val expiresAt: Double?,
)

data class TaskClaim(
    val id: Long,
    val taskId: Long,
    val taskTitle: String,
    val periodKey: String,
    val status: String,
    val startedAt: String,
    val completedAt: String,
)

data class TaskCheckInResult(
    val checkedInToday: Boolean,
    val alreadyCheckedIn: Boolean,
    val streakDays: Int,
    val streakTarget: Int,
    val rewarded: Boolean,
    val rewards: JsonArray,
)

class MoxtuTaskClient internal constructor(
    root: HttpUrl,
    private val token: String,
) {
    private val base: HttpUrl = root.newBuilder()
        .encodedPath(root.encodedPath.trimEnd('/') + "/api/moxtu/")
        .build()
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    init {
        require(token.isNotBlank() && token.none(Char::isISOControl)) { "访问令牌格式不合法" }
    }

    suspend fun access(): TaskAccess {
        val data = request("GET", "access").asObject()
        val eligible = (data["eligible"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        val admin = (data["is_admin"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        if (eligible == null || admin == null) {
            throw ApiException("任务接口返回结构不兼容")
        }
        return TaskAccess(eligible, admin)
    }

    suspend fun isAvailable(): Boolean {
        return try {
            access()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun tasks(): List<MoxtuTask> = request("GET", "tasks").objects().map(::parseTask)

    suspend fun task(id: Long): MoxtuTask = parseTask(request("GET", "tasks/$id").asObject())

    suspend fun history(): List<TaskClaim> = request("GET", "tasks/history").objects().map(::parseClaim)

    suspend fun startAd(id: Long): TaskSession = parseSession(request("POST", "tasks/$id/ad-session").asObject())

    suspend fun startShare(id: Long): TaskSession = parseSession(request("POST", "tasks/$id/share-session").asObject())

    suspend fun click(id: Long, sessionToken: String): Boolean {
        return request("POST", "tasks/$id/click", body = buildJsonObject {
            put("session_token", sessionToken)
        }).asObject().bool("clicked")
    }

    suspend fun completeAd(id: Long, sessionToken: String) {
        request("POST", "tasks/$id/complete", body = buildJsonObject {
            put("session_token", sessionToken)
        })
    }

    suspend fun completeShare(id: Long, sessionToken: String, shareId: Long) {
        request("POST", "tasks/$id/share-complete", body = buildJsonObject {
            put("session_token", sessionToken)
            put("share_id", shareId)
        })
    }

    suspend fun checkIn(id: Long): TaskCheckInResult {
        val data = request("POST", "tasks/$id/check-in").asObject()
        return TaskCheckInResult(
            checkedInToday = data.bool("checked_in_today", true),
            alreadyCheckedIn = data.bool("already_checked_in"),
            streakDays = data.int("streak_days"),
            streakTarget = data.int("streak_target"),
            rewarded = data.bool("rewarded"),
            rewards = data["rewards"] as? JsonArray ?: JsonArray(emptyList()),
        )
    }

    internal fun resolve(path: String, query: Map<String, String> = emptyMap()): HttpUrl {
        require("://" !in path && !path.startsWith("//") && '\\' !in path && '?' !in path && '#' !in path &&
            !Regex("%2f|%5c", RegexOption.IGNORE_CASE).containsMatchIn(path)) {
            "任务 API 路径不合法"
        }
        val url = base.resolve(path.trimStart('/')) ?: throw IllegalArgumentException("任务 API 路径不合法")
        require(isScopedApiUrl(base, url)) { "任务 API 路径超出站点范围" }
        return url.newBuilder().apply {
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
    }

    private suspend fun request(method: String, path: String, body: JsonElement? = null): JsonElement {
        val verb = method.uppercase()
        val content = when {
            verb == "GET" -> null
            body != null -> body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            verb in setOf("POST", "PUT", "PATCH") -> "".toRequestBody(null)
            else -> null
        }
        val request = Request.Builder()
            .url(resolve(path))
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $token")
            .method(verb, content)
            .build()
        return client.newCall(request).awaitJson()
    }

    private suspend fun Call.awaitJson(): JsonElement = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use { result ->
                        if (result.code in 300..399) {
                            throw ApiException("任务接口发生重定向，已停止发送凭据", result.code)
                        }
                        if (result.code == 404) {
                            throw ApiException("当前站点任务中心尚未启用或任务不存在", result.code)
                        }
                        if (result.code == 401) {
                            throw ApiException("登录状态已失效，请重新登录", result.code)
                        }
                        val text = result.body?.string().orEmpty()
                        val document = try {
                            if (text.isBlank()) kotlinx.serialization.json.JsonNull
                            else apiJson.parseToJsonElement(text)
                        } catch (_: IllegalArgumentException) {
                            throw ApiException(
                                if (result.isSuccessful) "任务接口未返回兼容的 JSON 数据" else "任务请求失败（${result.code}）",
                                result.code,
                            )
                        }
                        unwrapEnvelope(ApiVersion.V2, result.code, document)
                    }
                }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }

    companion object {
        fun forSite(site: SiteConfig, token: String): MoxtuTaskClient? {
            if (site.version != ApiVersion.V2 || token.isBlank()) return null
            return MoxtuTaskClient(site.rootUrl.toHttpUrl(), token)
        }
    }
}

fun taskCenterSupported(site: SiteConfig, loggedIn: Boolean): Boolean =
    loggedIn && site.version == ApiVersion.V2

internal fun taskProbeKey(site: SiteConfig, scope: String?): String =
    "${site.key}|${scope ?: "guest"}"

private fun parseTask(row: JsonObject): MoxtuTask {
    val validator = row.obj("validator_config")
    val reward = row.obj("reward_config")
    val remaining = row["claims_remaining"]?.let { (it as? JsonPrimitive)?.longOrNull }
    return MoxtuTask(
        id = row.long("id"),
        title = row.str("title"),
        description = row.str("description"),
        type = row.str("type", "ad"),
        validator = TaskValidatorConfig(
            requiredPhotoCount = validator.int("required_photo_count", 1).coerceAtLeast(1),
            streakDays = validator.int("streak_days"),
            currentStreak = validator.int("current_streak"),
            checkedInToday = validator.bool("checked_in_today"),
        ),
        adImageUrl = row.str("ad_image_url"),
        adTitle = row.str("ad_title"),
        adText = row.str("ad_text"),
        adUrl = row.str("ad_url"),
        countdownSeconds = row.int("countdown_seconds"),
        period = row.str("period"),
        maxClaims = row.int("max_claims"),
        rewardType = row.str("reward_type", "capacity"),
        reward = TaskRewardConfig(
            capacityKib = reward.long("capacity_kib"),
            groupName = reward.str("group_name"),
            durationSeconds = reward.long("duration_seconds"),
            delaySeconds = reward.long("delay_seconds"),
        ),
        activeUntil = row.str("active_until"),
        claimStatus = row.str("claim_status"),
        claimsRemaining = remaining,
    )
}

private fun parseSession(data: JsonObject): TaskSession = TaskSession(
    task = (data["task"] as? JsonObject)?.let(::parseTask),
    claimId = (data["claim_id"] as? JsonPrimitive)?.longOrNull,
    sessionToken = data.str("session_token"),
    serverTime = (data["server_time"] as? JsonPrimitive)?.doubleOrNull,
    eligibleAt = (data["eligible_at"] as? JsonPrimitive)?.doubleOrNull,
    expiresAt = (data["expires_at"] as? JsonPrimitive)?.doubleOrNull,
)

private fun parseClaim(row: JsonObject): TaskClaim = TaskClaim(
    id = row.long("id"),
    taskId = row.long("task_id"),
    taskTitle = row.str("task_title"),
    periodKey = row.str("period_key"),
    status = row.str("status"),
    startedAt = row.str("started_at"),
    completedAt = row.str("completed_at"),
)

private fun JsonElement.objects(): List<JsonObject> = when (this) {
    is JsonArray -> filterIsInstance<JsonObject>()
    is JsonObject -> (get("data") as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()
    else -> emptyList()
}
