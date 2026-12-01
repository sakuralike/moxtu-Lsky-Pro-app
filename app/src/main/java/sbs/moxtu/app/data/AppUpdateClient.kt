package sbs.moxtu.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import sbs.moxtu.app.BuildConfig

internal data class AppUpdate(val versionName: String, val releasePage: String)

internal object AppUpdateClient {
    private val endpoint = "https://gx.lycwd.com/moxtu-update/latest.json".toHttpUrl()
    private const val RELEASE_PAGE = "https://gx.lycwd.com/FOl0W/"
    private const val MAX_RESPONSE_BYTES = 4096L
    private val client = OkHttpClient.Builder()
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun check(): AppUpdate? = check(endpoint, BuildConfig.APPLICATION_ID, BuildConfig.VERSION_CODE)

    internal suspend fun check(
        endpoint: HttpUrl,
        packageName: String,
        installedVersionCode: Int,
        httpClient: OkHttpClient = client,
    ): AppUpdate? = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(endpoint).header("Accept", "application/json").build()
        val call = httpClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        if (!it.isSuccessful) throw IOException("更新服务器返回 HTTP ${it.code}")
                        val body = it.peekBody(MAX_RESPONSE_BYTES + 1)
                        if (body.contentLength() > MAX_RESPONSE_BYTES) throw IOException("更新信息超出大小限制")
                        parse(body.string(), packageName, installedVersionCode)
                    }
                })
            }
        })
    }

    private fun parse(body: String, packageName: String, installedVersionCode: Int): AppUpdate? {
        val metadata = try {
            Json.parseToJsonElement(body) as? JsonObject ?: throw invalidMetadata()
        } catch (error: SerializationException) {
            throw IOException("应用更新信息无效", error)
        }
        val remotePackage = (metadata["packageName"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val versionName = (metadata["versionName"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val versionCode = (metadata["versionCode"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        val releaseId = (metadata["releaseId"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        if (remotePackage != packageName || versionName.isNullOrBlank() ||
            versionCode == null || versionCode <= 0 || releaseId == null || releaseId <= 0
        ) {
            throw invalidMetadata()
        }
        return if (versionCode > installedVersionCode) AppUpdate(versionName, "$RELEASE_PAGE$releaseId") else null
    }

    private fun invalidMetadata() = IOException("应用更新信息无效")
}
