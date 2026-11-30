package sbs.moxtu.app.upload

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Intent
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import sbs.moxtu.app.MainActivity
import sbs.moxtu.app.MoxtuApplication
import sbs.moxtu.app.R
import sbs.moxtu.app.data.ApiVersion
import sbs.moxtu.app.data.ApiException
import sbs.moxtu.app.data.LskyClient
import sbs.moxtu.app.data.SiteConfig
import sbs.moxtu.app.data.UploadRecord
import sbs.moxtu.app.data.int
import sbs.moxtu.app.data.obj

class UploadCoordinator(private val app: MoxtuApplication) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runner = Mutex()
    private val queueLock = Mutex()
    private val intakeLock = Mutex()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val dao get() = app.database.uploads()
    private val recovery = scope.async { queueLock.withLock { dao.recover() } }
    @Volatile private var draining = false

    fun recover() { recovery.start() }

    suspend fun <T> withQueueLock(block: suspend () -> T): T {
        recovery.await()
        return queueLock.withLock { block() }
    }

    suspend fun enqueue(uris: List<Uri>, params: Map<String, String>): Int = withContext(Dispatchers.IO) { intakeLock.withLock {
        val identity = withQueueLock {
            val site = app.store.preferences.value.site
            site to app.store.session(site)
        }
        val site = identity.first
        val session = identity.second
        val directory = File(app.filesDir, "pending").apply { mkdirs() }
        val pendingBytes = directory.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        val records = mutableListOf<UploadRecord>()
        val files = mutableListOf<File>()
        var copiedTotal = 0L
        var inserted = false
        try {
            require(uris.size <= MAX_URI_COUNT) { "一次最多选择 $MAX_URI_COUNT 张图片" }
            uris.forEach { uri ->
                require(uri.scheme == "content") { "不支持的图片来源" }
                val mime = app.contentResolver.getType(uri) ?: "image/*"
                require(mime.startsWith("image/")) { "只能选择图片文件" }
                var originalName = "图片_${System.currentTimeMillis()}.jpg"
                var reportedSize = -1L
                app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor: Cursor ->
                    if (cursor.moveToFirst()) {
                        originalName = cursor.getString(0) ?: originalName
                        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) reportedSize = cursor.getLong(sizeColumn)
                    }
                }
                require(reportedSize <= MAX_SINGLE_BYTES || reportedSize < 0) { "单个图片不能超过 ${MAX_SINGLE_BYTES / (1024 * 1024)} MB" }
                require(copiedTotal + reportedSize <= MAX_TOTAL_BYTES || reportedSize < 0) { "本次上传总大小不能超过 ${MAX_TOTAL_BYTES / (1024 * 1024)} MB" }
                require(pendingBytes + copiedTotal + reportedSize <= MAX_PENDING_BYTES || reportedSize < 0) { "待上传文件总量不能超过 ${MAX_PENDING_BYTES / (1024 * 1024)} MB，请先完成或取消部分任务" }
                require(StatFs(directory.path).availableBytes > MIN_FREE_BYTES) { "设备存储空间不足，请先清理空间" }
                val id = UUID.randomUUID().toString()
                val file = File(directory, id)
                files += file
                app.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        require(StatFs(directory.path).availableBytes > MIN_FREE_BYTES) { "设备存储空间不足，请先清理空间" }
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        require(copied <= MAX_SINGLE_BYTES) { "单个图片不能超过 ${MAX_SINGLE_BYTES / (1024 * 1024)} MB" }
                        require(copiedTotal + copied <= MAX_TOTAL_BYTES) { "本次上传总大小不能超过 ${MAX_TOTAL_BYTES / (1024 * 1024)} MB" }
                        require(pendingBytes + copiedTotal + copied <= MAX_PENDING_BYTES) { "待上传文件总量不能超过 ${MAX_PENDING_BYTES / (1024 * 1024)} MB，请先完成或取消部分任务" }
                        require(StatFs(directory.path).availableBytes >= MIN_FREE_BYTES + count) { "设备存储空间不足，请先清理空间" }
                        output.write(buffer, 0, count)
                    }
                    copiedTotal += copied
                } }
                    ?: error("无法读取所选图片")
                require(file.length() > 0) { "图片内容为空" }
                val safeName = originalName.substringAfterLast('/').substringAfterLast('\\').take(240)
                records += UploadRecord(id, site.key, site.rootUrl, site.version.name, site.allowHttp,
                    session?.scope ?: "guest", file.absolutePath, safeName, mime,
                    JsonObject(params.mapValues { JsonPrimitive(it.value) }).toString(), total = file.length())
            }
            withContext(NonCancellable) {
                withQueueLock {
                    val activeSite = app.store.preferences.value.site
                    val activeSession = app.store.session(activeSite)
                    require(UploadPolicy.canRun(
                        site.key,
                        session?.scope ?: "guest",
                        activeSite.key,
                        activeSession?.scope,
                        site.allowHttp,
                        activeSite.allowHttp,
                    )) { "站点、账号或 HTTP 许可已变化，请重新选择图片" }
                    dao.insertAll(records)
                    inserted = true
                }
            }
            records.size
        } catch (error: Throwable) {
            if (!inserted) files.forEach { it.delete() }
            throw error
        }
    } }

    fun startFromUser() {
        if (draining) return
        val prefs = app.store.preferences.value
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                val job = JobInfo.Builder(JOB_ID, ComponentName(app, UploadJobService::class.java))
                    .setUserInitiated(true)
                    .setRequiredNetworkType(if (prefs.wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                    .build()
                if (app.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS) return
            } catch (_: IllegalStateException) { }
            catch (_: SecurityException) { }
        }
        try { ContextCompat.startForegroundService(app, Intent(app, UploadService::class.java)); return }
        catch (_: IllegalStateException) { }
        catch (_: SecurityException) { }
        scheduleDeferred()
    }

    private fun scheduleDeferred() {
        val wifi = app.store.preferences.value.wifiOnly
        val work = OneTimeWorkRequestBuilder<UploadWorker>().setConstraints(
            Constraints.Builder().setRequiredNetworkType(if (wifi) NetworkType.UNMETERED else NetworkType.CONNECTED).build()
        ).build()
        WorkManager.getInstance(app).enqueueUniqueWork("moxtu-upload", ExistingWorkPolicy.APPEND_OR_REPLACE, work)
    }

    suspend fun drain(onProgress: (String) -> Unit = {}) = runner.withLock {
        recovery.await()
        withQueueLock { draining = true }
        try {
            while (true) {
                val batch = withQueueLock {
                    dao.waiting(app.store.preferences.value.site.key).also { if (it.isEmpty()) draining = false }
                }
                if (batch.isEmpty()) break
                val identity = withQueueLock {
                    val site = app.store.preferences.value.site
                    site to app.store.session(site)
                }
                val info = try { LskyClient(identity.first, identity.second?.token).initialize() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                val hasGuest = batch.any { it.credentialScope == "guest" }
                val parallel = if (hasGuest) 1 else (info?.group?.obj("group")?.obj("options")?.int("limit_concurrent_upload", 1) ?: 1).coerceIn(1, 3)
                val semaphore = Semaphore(parallel)
                coroutineScope {
                    batch.map { record ->
                        launch {
                            semaphore.withPermit {
                                try { send(record.id, onProgress) }
                                finally { jobs.remove(record.id) }
                            }
                        }
                    }.joinAll()
                }
            }
        } finally {
            withContext(NonCancellable) { withQueueLock { draining = false } }
        }
    }

    private suspend fun send(id: String, onProgress: (String) -> Unit) {
        val currentJob = currentCoroutineContext()[Job]!!
        val claim = withContext(NonCancellable) {
            withQueueLock {
                val candidate = dao.get(id) ?: return@withQueueLock null
                if (candidate.state != "QUEUED") return@withQueueLock null
                val site = SiteConfig(candidate.rootUrl, ApiVersion.valueOf(candidate.version), candidate.allowHttp)
                val activePrefs = app.store.preferences.value
                val activeSession = app.store.session(site)
                if (!UploadPolicy.canRun(
                        candidate.siteKey,
                        candidate.credentialScope,
                        activePrefs.site.key,
                        activeSession?.scope,
                        candidate.allowHttp,
                        activePrefs.site.allowHttp,
                    )) {
                    dao.transition(id, "QUEUED", "PAUSED", candidate.bytes, error = "站点、登录账号或 HTTP 许可已变化，请返回原设置后重试")
                    return@withQueueLock null
                }
                if (activePrefs.wifiOnly) {
                    val manager = app.getSystemService(ConnectivityManager::class.java)
                    if (manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true) {
                        dao.transition(id, "QUEUED", "PAUSED", candidate.bytes, error = "等待不计费网络")
                        return@withQueueLock null
                    }
                }
                if (dao.claim(id) != 1) return@withQueueLock null
                jobs[id] = currentJob
                Triple(candidate.copy(state = "RUNNING", bytes = 0, error = "", attempts = candidate.attempts + 1), site,
                    if (candidate.credentialScope == "guest") null else activeSession?.token)
            }
        } ?: return
        val record = claim.first
        val site = claim.second
        val client = LskyClient(site, claim.third)
        val file = File(record.filePath)
        var sent = 0L
        var lastUpdate = 0L
        try {
            require(file.isFile) { "待上传文件已丢失，请重新选择" }
            val group = client.initialize().group.obj("group").obj("options")
            val maximum = group.int("max_upload_size", 0).toLong() * 1024
            require(maximum <= 0 || file.length() <= maximum) { "文件超过当前角色组大小限制" }
            val fields = (Json.parseToJsonElement(record.params) as JsonObject).mapValues { it.value.jsonPrimitive.content }
            val photo = client.upload(file, record.name, record.mime, fields) { bytes, total ->
                sent = bytes
                val now = System.currentTimeMillis()
                if (now - lastUpdate > 250 || bytes == total) {
                    lastUpdate = now
                    scope.launch { dao.progress(record.id, bytes, total) }
                    onProgress("正在上传 ${record.name}  ${if (total > 0) bytes * 100 / total else 0}%")
                }
            }
            val completed = withQueueLock { dao.transition(record.id, "RUNNING", "SUCCESS", file.length(), photo.raw.toString()) }
            if (completed == 1) {
                file.delete()
                onProgress("${record.name} 上传完成")
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                withQueueLock {
                    dao.transition(record.id, "RUNNING", UploadPolicy.interruptedState(sent), sent,
                        error = if (sent > 0) "上传被中断，服务器结果待确认" else "上传已暂停")
                }
            }
            throw cancelled
        } catch (error: Throwable) {
            val message = error.message ?: "上传失败"
            val network = error is java.io.IOException && error !is ApiException
            try {
                if (network && UploadPolicy.canRetryAutomatically(sent, record.attempts, 0)) {
                    val queued = withQueueLock { dao.transition(record.id, "RUNNING", "QUEUED", sent, error = "连接失败，稍后重试") }
                    if (queued == 1) delay(1_000L shl record.attempts)
                } else {
                    val state = UploadPolicy.failedState(sent, (error as? ApiException)?.statusCode ?: 0)
                    withQueueLock { dao.transition(record.id, "RUNNING", state, sent,
                        error = if (state == "UNCERTAIN") "服务器可能已收到图片，请先检查图库再重试：$message" else message) }
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { withQueueLock { dao.transition(record.id, "RUNNING", UploadPolicy.interruptedState(sent), sent, error = "上传已中断，请确认服务器结果后重试") } }
                throw cancelled
            }
        } finally {
            withContext(NonCancellable) {
                val latest = dao.get(record.id)
                if (latest == null || latest.state in setOf("SUCCESS", "CANCELLED")) file.delete()
            }
        }
    }

    suspend fun cancel(id: String) = withQueueLock {
        val record = dao.get(id) ?: return@withQueueLock
        if (record.state !in setOf("QUEUED", "RUNNING", "PAUSED", "FAILED", "UNCERTAIN")) return@withQueueLock
        val changed = dao.transition(id, record.state, "CANCELLED", record.bytes, record.result,
            if (record.state in setOf("RUNNING", "UNCERTAIN")) "已取消，请检查服务器是否已收到图片" else "已取消")
        if (changed != 1) return@withQueueLock
        jobs[id]?.cancel()
        if (record.state != "RUNNING") File(record.filePath).delete()
    }

    suspend fun retry(id: String) = withQueueLock {
        val record = dao.get(id) ?: return@withQueueLock
        val prefs = app.store.preferences.value
        val session = app.store.session(prefs.site)
        require(UploadPolicy.canRun(
            record.siteKey,
            record.credentialScope,
            prefs.site.key,
            session?.scope,
            record.allowHttp,
            prefs.site.allowHttp,
        )) { "请切换回任务所属站点、账号和 HTTP 许可设置" }
        require(File(record.filePath).isFile) { "本地文件已清理，请重新选择图片" }
        require(record.state in setOf("PAUSED", "FAILED", "UNCERTAIN")) { "此任务不处于可重试状态" }
        require(dao.retry(id) == 1) { "任务状态已变化，请刷新后重试" }
    }

    fun notification(text: String = "正在准备上传"): Notification {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "图片上传", NotificationManager.IMPORTANCE_LOW))
        val pending = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_moxtu)
            .setContentTitle("萌心图床").setContentText(text).setContentIntent(pending)
            .setOnlyAlertOnce(true).setOngoing(true).build()
    }

    companion object {
        const val MAX_URI_COUNT = 200
        const val MAX_SINGLE_BYTES = 512L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024
        const val MAX_PENDING_BYTES = 1024L * 1024 * 1024
        const val MIN_FREE_BYTES = 100L * 1024 * 1024
        const val JOB_ID = 58989
        const val NOTIFICATION_ID = 2301
        const val CHANNEL = "moxtu-uploads"
    }
}
