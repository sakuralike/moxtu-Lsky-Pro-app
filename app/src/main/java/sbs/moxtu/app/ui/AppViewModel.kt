package sbs.moxtu.app.ui

import android.app.Application
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import sbs.moxtu.app.MoxtuApplication
import sbs.moxtu.app.data.*

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AppViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as MoxtuApplication
    val prefs = app.store.preferences
    val session = MutableStateFlow<Session?>(null)
    val info = MutableStateFlow<SiteInfo?>(null)
    val photos = MutableStateFlow<List<Photo>>(emptyList())
    val albums = MutableStateFlow<List<Album>>(emptyList())
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val hasMorePhotos = MutableStateFlow(false)
    val hasMoreAlbums = MutableStateFlow(false)
    val selectedPhoto = MutableStateFlow<Photo?>(null)
    val selectedAlbum = MutableStateFlow<Album?>(null)
    val importing = MutableStateFlow(false)
    val initialized = MutableStateFlow(false)
    private val notices = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages = notices.asSharedFlow()
    val uploads = combine(prefs.map { it.site.key }.distinctUntilChanged().flatMapLatest { app.database.uploads().observe(it) }, session) { records, current ->
        records.filter { it.credentialScope == "guest" || it.credentialScope == current?.scope }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private var memoryClient: LskyClient? = null
    private var memoryScope = ""
    private var memoryTaskClient: MoxtuTaskClient? = null
    private var memoryTaskScope = ""
    private var photoPage = 0
    private var albumPage = 0
    private var photoQuery = ""
    private var albumQuery = ""
    private var photoAlbum: String? = null
    private var photosBusy = false
    private var albumsBusy = false
    private var photoJob: Job? = null
    private var albumJob: Job? = null

    init {
        viewModelScope.launch {
            prefs.map { it.site }.distinctUntilChanged().collectLatest {
                photoJob?.cancel()
                albumJob?.cancel()
                photosBusy = false
                albumsBusy = false
                memoryClient = null
                memoryTaskClient = null
                session.value = app.store.session(it)
                info.value = null
                photos.value = emptyList()
                albums.value = emptyList()
                selectedPhoto.value = null
                selectedAlbum.value = null
                error.value = null
                photoPage = 0
                albumPage = 0
                try { refreshSite() } finally { initialized.value = true }
            }
        }
    }

    fun message(text: String) { if (text.isNotBlank()) notices.tryEmit(text.take(600)) }

    fun can(ability: String): Boolean {
        if (session.value == null) return false
        val permissions = info.value?.permissions.orEmpty()
        return "*" in permissions || ability in permissions
    }

    suspend fun client(): LskyClient {
        val site = prefs.value.site
        val saved = app.store.session(site)
        val key = "${site.key}|${saved?.scope ?: "guest"}"
        if (memoryClient == null || memoryScope != key) {
            memoryClient = LskyClient(site, saved?.token)
            memoryScope = key
        }
        return memoryClient!!
    }

    suspend fun request(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JsonElement? = null,
        auth: Boolean = true,
        headers: Map<String, String> = emptyMap(),
    ): JsonElement = client().request(method, path, query, body, auth, headers)

    suspend fun taskClient(): MoxtuTaskClient {
        val site = prefs.value.site
        val saved = app.store.session(site)
        require(taskCenterSupported(site, saved != null)) { "当前站点未启用任务中心" }
        val key = taskProbeKey(site, saved!!.scope)
        if (memoryTaskClient == null || memoryTaskScope != key) {
            memoryTaskClient = MoxtuTaskClient.forSite(site, saved.token)
            memoryTaskScope = key
        }
        return memoryTaskClient!!
    }

    private suspend fun prepareTaskPhoto(uri: Uri): Pair<File, Pair<String, String>> = withContext(Dispatchers.IO) {
        require(uri.scheme == "content") { "不支持的图片来源" }
        val mime = app.contentResolver.getType(uri) ?: "image/*"
        require(mime.startsWith("image/")) { "只能选择图片文件" }
        var name = "task-${System.currentTimeMillis()}.jpg"
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor: Cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.let { name = it }
        }
        val safeName = name.substringAfterLast('/').substringAfterLast('\\').take(240)
        val file = File(app.cacheDir, "task-upload-${UUID.randomUUID()}")
        try {
            app.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            } ?: error("无法读取所选图片")
            require(file.length() > 0) { "图片内容为空" }
            require(file.length() <= 100L * 1024 * 1024) { "单个图片不能超过 100 MB" }
            file to (safeName to mime)
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
    }

    suspend fun uploadTaskPhoto(uri: Uri): Photo {
        val (file, descriptor) = prepareTaskPhoto(uri)
        try {
            var siteInfo = info.value
            if (siteInfo?.storages.isNullOrEmpty()) {
                siteInfo = client().initialize()
                info.value = siteInfo
            }
            val storageId = siteInfo?.storages?.firstOrNull()?.id
                ?: error("当前账号没有可用的存储策略")
            val maximum = siteInfo.group.obj("group").obj("options").int("max_upload_size")
            require(maximum <= 0 || file.length() <= maximum.toLong() * 1024) { "文件超过当前角色组大小限制" }
            return client().upload(
                file,
                descriptor.first,
                descriptor.second,
                mapOf("storage_id" to storageId, "is_public" to "0"),
            ) { _, _ -> }
        } finally {
            file.delete()
        }
    }

    suspend fun createTaskPhotoShare(photoIds: List<Long>): Long {
        require(photoIds.isNotEmpty()) { "请先上传图片" }
        val result = client().request(
            "POST",
            "user/shares",
            body = buildJsonObject {
                put("type", "photo")
                put("ids", JsonArray(photoIds.map(::JsonPrimitive)))
                put("password", "")
            },
        ).asObject()
        return result.long("id").also { require(it > 0) { "图片分享创建失败" } }
    }

    suspend fun login(identifier: String, loginPassword: String, loginType: String = "email") {
        require(identifier.isNotBlank() && loginPassword.isNotEmpty()) { "请输入账号和密码" }
        val site = prefs.value.site
        val next = LskyClient(site)
        val token = next.login(identifier.trim(), loginPassword, loginType)
        saveLogin(site, next, token)
        refreshSite()
        message("登录成功")
    }
    suspend fun loginToken(token: String) {
        require(token.isNotBlank() && '\n' !in token && '\r' !in token) { "请输入有效的访问令牌" }
        val site = prefs.value.site
        val next = LskyClient(site, token.trim())
        val result = next.initialize()
        saveLogin(site, next, token.trim(), result.profile?.str("id").orEmpty())
        info.value = result
        error.value = null
        message("令牌已验证并保存")
    }

    private suspend fun saveLogin(site: SiteConfig, next: LskyClient, token: String, userId: String = "") {
        app.uploads.withQueueLock {
            require(prefs.value.site.key == site.key) { "站点已变化，请重新登录" }
            require(!importing.value && app.database.uploads().activeCount() == 0) { "请先完成或取消正在上传的文件" }
            if (app.store.session(site)?.token != token) app.database.uploads().pauseWaiting(site.key)
            app.store.saveSession(site, token, userId)
            session.value = app.store.session(site)
            memoryClient = next
            memoryScope = "${site.key}|${session.value?.scope}"
            memoryTaskClient = null
            photos.value = emptyList()
            albums.value = emptyList()
            info.value = null
        }
    }

    fun logout() = viewModelScope.launch {
        val loggedOut = app.uploads.withQueueLock {
            if (importing.value || app.database.uploads().activeCount() > 0) return@withQueueLock false
            val site = prefs.value.site
            app.database.uploads().pauseWaiting(site.key)
            val scope = session.value?.scope
            app.store.clearSession(site)
            if (scope != null) app.database.cache().clear("${site.key}|$scope|")
            session.value = null
            memoryClient = null
            memoryTaskClient = null
            photos.value = emptyList()
            albums.value = emptyList()
            info.value = null
            true
        }
        if (!loggedOut) { message("请先完成或取消正在上传的文件"); return@launch }
        refreshSite()
        message("已退出当前账号")
    }

    fun refresh() { viewModelScope.launch { refreshSite() } }

    private suspend fun refreshSite() {
        val siteKey = prefs.value.site.key
        loading.value = true
        try {
            val result = client().initialize()
            if (prefs.value.site.key == siteKey) { info.value = result; error.value = null }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Throwable) {
            if (prefs.value.site.key == siteKey) error.value = failure.message ?: "无法连接站点"
        } finally { loading.value = false }
    }

    suspend fun changeSite(candidate: SiteConfig) {
        app.uploads.withQueueLock {
            require(!importing.value && app.database.uploads().activeCount() == 0) { "请先完成或取消正在上传的文件" }
            val previous = prefs.value.site
            if (previous != candidate) {
                app.database.uploads().pauseWaiting(previous.key)
                app.store.setSite(candidate)
                prefs.first { it.site == candidate }
            }
        }
        message(if (candidate.isOfficial) "已切换到官方站点" else "已切换到 ${candidate.host}")
    }

    fun selectPhoto(photo: Photo) { selectedPhoto.value = photo }
    fun selectAlbum(album: Album) { selectedAlbum.value = album }

    fun loadPhotos(reset: Boolean = true, q: String = "", albumId: String? = null) {
        if (photosBusy) return
        photoJob = viewModelScope.launch {
            photosBusy = true
            loading.value = true
            val site = prefs.value.site
            val scope = session.value?.scope ?: "guest"
            if (reset) { photoPage = 0; photoQuery = q; photoAlbum = albumId }
            val key = "${site.key}|$scope|photos|$photoQuery|$photoAlbum"
            try {
                val result = client().photos(if (reset) 1 else photoPage + 1, photoQuery, photoAlbum)
                if (prefs.value.site.key == site.key && session.value?.scope == scope) {
                    photos.value = if (reset) result.items else (photos.value + result.items).distinctBy { it.id }
                    photoPage = result.page
                    hasMorePhotos.value = result.hasMore
                    error.value = null
                    if (reset) app.database.cache().save(CacheRecord(key, JsonArray(result.items.map { it.raw }).toString()))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Throwable) {
                if (prefs.value.site.key == site.key && session.value?.scope == scope) {
                    if (reset) {
                        val cached = app.database.cache().get(key)
                        photos.value = cached?.let { Json.parseToJsonElement(it.content).asArray().map { entry -> parsePhoto(entry, site.version) } }.orEmpty()
                        hasMorePhotos.value = false
                    }
                    error.value = (if (photos.value.isNotEmpty()) "离线缓存 · " else "") + (failure.message ?: "加载图片失败")
                }
            } finally { photosBusy = false; loading.value = false }
        }
    }

    fun loadAlbums(reset: Boolean = true, q: String = "") {
        if (albumsBusy) return
        albumJob = viewModelScope.launch {
            albumsBusy = true
            loading.value = true
            val site = prefs.value.site
            val scope = session.value?.scope ?: "guest"
            if (reset) { albumPage = 0; albumQuery = q }
            val key = "${site.key}|$scope|albums|$albumQuery"
            try {
                val result = client().albums(if (reset) 1 else albumPage + 1, albumQuery)
                if (prefs.value.site.key == site.key && session.value?.scope == scope) {
                    albums.value = if (reset) result.items else (albums.value + result.items).distinctBy { it.id }
                    albumPage = result.page
                    hasMoreAlbums.value = result.hasMore
                    error.value = null
                    if (reset) app.database.cache().save(CacheRecord(key, JsonArray(result.items.map { it.raw }).toString()))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Throwable) {
                if (prefs.value.site.key == site.key && session.value?.scope == scope) {
                    if (reset) albums.value = app.database.cache().get(key)?.let { Json.parseToJsonElement(it.content).asArray().map(::parseAlbum) }.orEmpty()
                    hasMoreAlbums.value = false
                    error.value = (if (albums.value.isNotEmpty()) "离线缓存 · " else "") + (failure.message ?: "加载相册失败")
                }
            } finally { albumsBusy = false; loading.value = false }
        }
    }

    fun enqueue(uris: List<Uri>, params: Map<String, String>) = viewModelScope.launch {
        if (uris.isEmpty() || importing.value) return@launch
        importing.value = true
        try {
            val count = app.uploads.enqueue(uris, params)
            message("已加入 $count 张图片")
            app.uploads.startFromUser()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Throwable) { message(failure.message ?: "无法加入上传任务") }
        finally { importing.value = false }
    }

    suspend fun uploadProfileFile(kind: String, uri: Uri) {
        require(kind in setOf("avatar", "background"))
        require(uri.scheme == "content") { "不支持的文件来源" }
        val file = withContext(Dispatchers.IO) {
            File.createTempFile("profile-", ".image", app.cacheDir).also { target ->
                try {
                    app.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
                        ?: error("无法读取图片")
                } catch (failure: Throwable) { target.delete(); throw failure }
            }
        }
        try {
            val mime = app.contentResolver.getType(uri) ?: "image/jpeg"
            val extension = when (mime) { "image/png" -> "png"; "image/gif" -> "gif"; "image/webp" -> "webp"; else -> "jpg" }
            require(file.length() <= if (kind == "avatar") 2 * 1024 * 1024 else 5 * 1024 * 1024) { "图片大小超过限制" }
            client().multipart(if (kind == "avatar") "user/profile" else "user/background", file, "$kind.$extension", mime, kind)
            refreshSite()
        } finally { withContext(Dispatchers.IO) { file.delete() } }
    }
}
