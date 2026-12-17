@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package sbs.moxtu.app.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.ImageLoader
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import sbs.moxtu.app.data.*

@Composable
fun GalleryScreen(vm: AppViewModel, navigate: (String) -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val info by vm.info.collectAsState()
    val photos by vm.photos.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val more by vm.hasMorePhotos.collectAsState()
    var search by rememberSaveable(prefs.site.key, session?.scope) { mutableStateOf("") }
    var applied by rememberSaveable(prefs.site.key, session?.scope) { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("latest") }
    var selecting by remember(prefs.site.key, session?.scope) { mutableStateOf(false) }
    var selection by remember(prefs.site.key, session?.scope) { mutableStateOf(emptySet<String>()) }
    var dialog by remember { mutableStateOf("") }
    val action = rememberFeatureAction(vm)
    val canRead = session != null && ("*" in info?.permissions.orEmpty() || "user:photo:read" in info?.permissions.orEmpty())
    val query = "$applied sort:$sort".trim()
    val reload = { vm.loadPhotos(q = query) }
    LaunchedEffect(prefs.site.key, session?.scope, canRead) { if (canRead) reload() }
    BackHandler(selecting) { selecting = false; selection = emptySet() }
    Scaffold(topBar = {
        TopAppBar(title = { Text(if (selecting) "已选 ${selection.size} 张" else "图库") }, actions = {
            IconButton(onClick = reload, enabled = canRead && !loading) { Icon(Icons.Default.Refresh, "刷新图库") }
            TextButton(onClick = { selecting = !selecting; selection = emptySet() }, enabled = canRead && photos.isNotEmpty()) { Text(if (selecting) "取消" else "选择") }
        })
    }) { padding ->
        if (!canRead) LibraryAccess(Modifier.padding(padding), session != null, "图库", navigate)
        else Column(Modifier.fillMaxSize().padding(padding)) {
            LibrarySearch(search, { search = it }, "搜索图片名称、描述或文件名") { applied = search; vm.loadPhotos(q = "$search sort:$sort".trim()) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = sort == "latest", onClick = { sort = "latest"; vm.loadPhotos(q = "$applied sort:latest".trim()) }, label = { Text("最新上传") })
                FilterChip(selected = sort == "oldest", onClick = { sort = "oldest"; vm.loadPhotos(q = "$applied sort:oldest".trim()) }, label = { Text("最早上传") })
                Spacer(Modifier.weight(1f))
                if (selecting) TextButton(onClick = { selection = if (selection.size == photos.size) emptySet() else photos.map { it.id }.toSet() }) { Text(if (selection.size == photos.size) "取消全选" else "全选") }
            }
            if (selecting && selection.isNotEmpty()) FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (vm.can("user:photo:write")) {
                    TextButton(onClick = { dialog = "delete" }, enabled = !action.busy) { Text("删除", color = MaterialTheme.colorScheme.error) }
                    if (prefs.site.version == ApiVersion.V2) TextButton(onClick = { dialog = "edit" }) { Text("修改信息") }
                }
                if (prefs.site.version == ApiVersion.V2 && vm.can("user:album:write") && vm.can("user:album:read")) TextButton(onClick = { dialog = "album" }) { Text("加入相册") }
            }
            FeatureError(action.error)
            LibraryGrid(photos, loading || action.busy, error, more, selection, selecting,
                onSelect = { id -> selecting = true; selection = if (id in selection) selection - id else selection + id },
                onOpen = { vm.selectPhoto(it); navigate("photo") }, onRetry = reload, onMore = { vm.loadPhotos(false) }, modifier = Modifier.weight(1f), allowHttp = prefs.site.allowHttp)
        }
    }
    if (dialog == "delete") FeatureConfirm("删除 ${selection.size} 张图片？", "图片文件将从当前图床删除，此操作无法撤销。", { dialog = "" }) {
        val ids = selection.toList(); dialog = ""
        action.run("图片已删除", { selection = emptySet(); selecting = false; reload() }) { vm.client().deletePhotos(ids) }
    }
    if (dialog == "edit") LibraryPhotoEditor(vm, selection, null, { dialog = "" }) { dialog = ""; selection = emptySet(); selecting = false; reload() }
    if (dialog == "album") FeatureResourcePicker(vm, "album", emptySet(), 1, { dialog = "" }) { albums ->
        dialog = ""; val ids = selection.toList()
        action.run("已加入相册", { selection = emptySet(); selecting = false }) { vm.request("POST", "/user/albums/${featurePath(albums.first())}/photos", body = featureIdArray(ids)) }
    }
}

@Composable
fun AlbumsScreen(vm: AppViewModel, navigate: (String) -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val info by vm.info.collectAsState()
    val albums by vm.albums.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val more by vm.hasMoreAlbums.collectAsState()
    var query by rememberSaveable(prefs.site.key, session?.scope) { mutableStateOf("") }
    var applied by rememberSaveable { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Album?>(null) }
    val action = rememberFeatureAction(vm)
    val imageLoader = libraryImageLoader(prefs.site.allowHttp)
    val canRead = session != null && ("*" in info?.permissions.orEmpty() || "user:album:read" in info?.permissions.orEmpty())
    val canWrite = prefs.site.version == ApiVersion.V2 && vm.can("user:album:write")
    LaunchedEffect(prefs.site.key, session?.scope, canRead) { if (canRead) vm.loadAlbums(q = applied) }
    Scaffold(topBar = { TopAppBar(title = { Text("相册") }, actions = {
        IconButton(onClick = { vm.loadAlbums(q = applied) }, enabled = canRead && !loading) { Icon(Icons.Default.Refresh, "刷新相册") }
        if (canWrite) TextButton(onClick = { creating = true }) { Text("新建") }
    }) }) { padding ->
        if (!canRead) LibraryAccess(Modifier.padding(padding), session != null, "相册", navigate)
        else LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { LibrarySearch(query, { query = it }, "搜索相册名称或简介", false) { applied = query; vm.loadAlbums(q = query) } }
            if (loading || action.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (error != null || action.error != null) item { FeatureError(action.error ?: error); TextButton(onClick = { vm.loadAlbums(q = applied) }) { Text("重新加载") } }
            if (!loading && albums.isEmpty() && error == null) item { LibraryEmpty("还没有相册", if (canWrite) "点击右上角“新建”整理你的图片。" else "此站点暂未提供可浏览的相册。") }
            items(albums, key = { it.id }) { album ->
                OutlinedCard(
                    onClick = { vm.selectAlbum(album); navigate("album") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val cover = album.raw.arr("covers").firstOrNull().asString()
                        Box(
                            Modifier.size(92.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (cover.isNotBlank()) AsyncImage(libraryImageUrl(cover, prefs.site.allowHttp), "${album.name}封面", modifier = Modifier.fillMaxSize(), imageLoader = imageLoader, contentScale = ContentScale.Crop)
                            else Icon(Icons.Default.PhotoAlbum, null, tint = MaterialTheme.colorScheme.primary)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(album.name.ifBlank { "未命名相册" }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${album.imageCount} 张图片" + if (album.raw.bool("has_password")) " · 密码访问" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (album.intro.isNotBlank()) Text(album.intro, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                        if (canWrite || vm.can("user:album:delete")) IconButton(onClick = { deleting = album }) { Icon(Icons.Default.DeleteOutline, "删除${album.name}") }
                    }
                }
            }
            if (more) item { OutlinedButton(onClick = { vm.loadAlbums(false) }, enabled = !loading, modifier = Modifier.fillMaxWidth()) { Text("加载更多相册") } }
        }
    }
    if (creating) LibraryAlbumEditor(vm, null, { creating = false }) { creating = false; vm.loadAlbums(q = applied) }
    deleting?.let { album -> FeatureConfirm("删除相册？", "将删除“${album.name}”，此操作无法撤销。", { deleting = null }) {
        deleting = null; action.run("相册已删除", { vm.loadAlbums(q = applied) }) { vm.client().deleteAlbum(album.id) }
    } }
}

@Composable
private fun LibraryGrid(
    photos: List<Photo>, loading: Boolean, error: String?, hasMore: Boolean,
    selected: Set<String>, selecting: Boolean, onSelect: (String) -> Unit,
    onOpen: (Photo) -> Unit, onRetry: () -> Unit, onMore: () -> Unit,
    modifier: Modifier = Modifier, allowHttp: Boolean = false, header: (@Composable () -> Unit)? = null,
) {
    val imageLoader = libraryImageLoader(allowHttp)
    LazyVerticalGrid(columns = GridCells.Adaptive(144.dp), modifier = modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (header != null) item(span = { GridItemSpan(maxLineSpan) }) { header() }
        if (loading) item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (error != null) item(span = { GridItemSpan(maxLineSpan) }) { Column { FeatureError(error); TextButton(onClick = onRetry) { Text("重新加载") } } }
        if (photos.isEmpty() && !loading && error == null) item(span = { GridItemSpan(maxLineSpan) }) { LibraryEmpty("暂无图片", "上传图片或调整搜索条件后再查看。") }
        items(photos, key = { it.id }) { photo ->
            val checked = photo.id in selected
            OutlinedCard(
                modifier = Modifier.fillMaxWidth().combinedClickable(onClick = { if (selecting) onSelect(photo.id) else onOpen(photo) }, onLongClick = { onSelect(photo.id) }),
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(if (checked) 2.dp else 1.dp, if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    AsyncImage(libraryImageUrl(photo.thumbnail.ifBlank { photo.url }, allowHttp), photo.name, modifier = Modifier.fillMaxSize(), imageLoader = imageLoader, contentScale = ContentScale.Crop)
                    if (selecting) Checkbox(checked, { onSelect(photo.id) }, Modifier.align(Alignment.TopEnd).padding(6.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surface.copy(alpha = .9f)))
                }
                Text(photo.name.ifBlank { "未命名图片" }, Modifier.padding(horizontal = 12.dp, vertical = 10.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (hasMore) item(span = { GridItemSpan(maxLineSpan) }) { OutlinedButton(onClick = onMore, enabled = !loading, modifier = Modifier.fillMaxWidth()) { Text("加载更多图片") } }
        item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun LibrarySearch(value: String, change: (String) -> Unit, label: String, padding: Boolean = true, submit: () -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value, change, modifier = Modifier.fillMaxWidth().then(if (padding) Modifier.padding(horizontal = 16.dp, vertical = 4.dp) else Modifier), shape = MaterialTheme.shapes.large, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); submit() }),
        trailingIcon = { IconButton(onClick = { focus.clearFocus(); submit() }) { Icon(Icons.Default.Search, "搜索") } })
}

@Composable
private fun LibraryAccess(modifier: Modifier, loggedIn: Boolean, content: String, navigate: (String) -> Unit) {
    Column(modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
            Icon(Icons.Default.Collections, null, Modifier.padding(18.dp).size(36.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.height(20.dp))
        Text(if (loggedIn) "当前令牌没有读取${content}权限" else "登录后查看你的$content", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        if (!loggedIn) {
            Text("登录当前站点后即可浏览和管理内容。", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            Button(onClick = { navigate("login") }, shape = MaterialTheme.shapes.large) { Text("登录当前站点") }
        }
    }
}

@Composable
private fun LibraryEmpty(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
            Icon(Icons.Default.PhotoLibrary, null, Modifier.padding(18.dp).size(32.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun LibraryAlbumEditor(vm: AppViewModel, album: Album?, dismiss: () -> Unit, saved: () -> Unit) {
    var name by remember(album?.id) { mutableStateOf(album?.name.orEmpty()) }
    var intro by remember(album?.id) { mutableStateOf(album?.intro.orEmpty()) }
    var public by remember(album?.id) { mutableStateOf(album?.raw?.bool("is_public") ?: false) }
    val action = rememberFeatureAction(vm)
    AlertDialog(onDismissRequest = { if (!action.busy) dismiss() }, title = { Text(if (album == null) "新建相册" else "编辑相册") }, text = {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FeatureField(name, { name = it }, "相册名称")
            FeatureField(intro, { intro = it }, "相册简介", multiline = true)
            FeatureToggle("公开相册", public) { public = it }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }, confirmButton = { TextButton(enabled = !action.busy, onClick = {
        action.run(if (album == null) "相册已创建" else "相册已保存", saved) {
            require(name.isNotBlank() && name.length <= 200) { "请输入不超过两百字的相册名称" }
            require(intro.length <= 2000) { "简介最多两千字" }
            val result = vm.request(if (album == null) "POST" else "PUT", if (album == null) "/user/albums" else "/user/albums/${featurePath(album.id)}", body = featureObject("name" to name.trim(), "intro" to intro.trim(), "is_public" to public))
            if (album != null) vm.selectAlbum(album.copy(name = name.trim(), intro = intro.trim(), raw = JsonObject(album.raw + ("is_public" to JsonPrimitive(public)))))
            else if (result is JsonObject && result.str("id").isNotBlank()) vm.selectAlbum(parseAlbum(result))
        }
    }) { Text("保存") } }, dismissButton = { TextButton(onClick = dismiss, enabled = !action.busy) { Text("取消") } })
}

@Composable
private fun LibraryPhotoEditor(vm: AppViewModel, ids: Set<String>, photo: Photo?, dismiss: () -> Unit, saved: () -> Unit) {
    var name by remember { mutableStateOf(photo?.name.orEmpty()) }
    var intro by remember { mutableStateOf(photo?.raw?.str("intro").orEmpty()) }
    var tags by remember { mutableStateOf(photo?.raw?.arr("tags")?.joinToString("，") { it.asObject().str("name", it.asString()) }.orEmpty()) }
    var changeName by remember { mutableStateOf(photo != null) }
    var changeIntro by remember { mutableStateOf(photo != null) }
    var changeTags by remember { mutableStateOf(false) }
    var visibility by remember { mutableStateOf("keep") }
    val action = rememberFeatureAction(vm)
    AlertDialog(onDismissRequest = { if (!action.busy) dismiss() }, title = { Text(if (photo != null) "编辑图片信息" else "修改 ${ids.size} 张图片") }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FeatureToggle("修改名称", changeName) { changeName = it }; if (changeName) FeatureField(name, { name = it }, "图片名称") }
            item { FeatureToggle("修改描述", changeIntro) { changeIntro = it }; if (changeIntro) FeatureField(intro, { intro = it }, "图片描述", multiline = true) }
            item { FeatureToggle("替换标签", changeTags) { changeTags = it }; if (changeTags) { FeatureField(tags, { tags = it }, "标签，以逗号分隔"); Text("替换所选图片的全部标签；留空将清除标签。", style = MaterialTheme.typography.bodySmall) } }
            item { FeatureChoices(listOf("keep" to "保留可见性", "private" to "设为私密", "public" to "设为公开"), visibility) { visibility = it } }
            item { FeatureError(action.error); if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }
    }, confirmButton = { TextButton(enabled = !action.busy, onClick = {
        action.run("图片信息已保存", saved) {
            require(changeName || changeIntro || changeTags || visibility != "keep") { "请选择要修改的内容" }
            require(!changeName || (name.isNotBlank() && name.length <= 200)) { "名称需为一至两百字" }
            require(intro.length <= 2000) { "描述最多两千字" }
            val changes = buildJsonObject {
                if (changeName) put("name", name.trim())
                if (changeIntro) put("intro", intro.trim())
                if (changeTags) put("tags", JsonArray(libraryTags(tags).map(::JsonPrimitive)))
                if (visibility != "keep") put("is_public", visibility == "public")
            }
            vm.request("PUT", "/user/photos/update", body = JsonObject(changes + ("ids" to featureIdArray(ids))))
            if (photo != null) {
                val raw = JsonObject(photo.raw + changes)
                vm.selectPhoto(parsePhoto(raw))
            }
        }
    }) { Text("保存修改") } }, dismissButton = { TextButton(onClick = dismiss, enabled = !action.busy) { Text("取消") } })
}

private fun libraryTags(value: String): List<String> = value.split(',', '，', '\n').map(String::trim).filter(String::isNotBlank).distinct()

@Composable
fun PhotoScreen(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    val photo by vm.selectedPhoto.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val info by vm.info.collectAsState()
    val current = photo
    if (current == null) {
        FeaturePage("图片详情", onBack) { item { Text("请返回图库重新选择图片。") } }
        return
    }
    val context = LocalContext.current
    val imageLoader = libraryImageLoader(prefs.site.allowHttp)
    val action = rememberFeatureAction(vm)
    var dialog by remember(current.id) { mutableStateOf("") }
    var signedUrl by remember(current.id) { mutableStateOf("") }
    var minutes by remember { mutableStateOf("120") }
    var imageUrl by remember(current.id) { mutableStateOf(current.url) }
    var imageError by remember(current.id) { mutableStateOf(false) }
    var imageLoading by remember(current.id) { mutableStateOf(true) }
    var imageRevision by remember { mutableIntStateOf(0) }
    var zoom by remember(current.id) { mutableFloatStateOf(1f) }
    var pan by remember(current.id) { mutableStateOf(Offset.Zero) }
    var pendingRehandle by remember(current.id) { mutableStateOf(false) }
    val transform = rememberTransformableState { scale, offset, _ ->
        zoom = (zoom * scale).coerceIn(1f, 6f)
        pan = if (zoom <= 1f) Offset.Zero else pan + offset
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(current.raw.str("mimetype", "image/jpeg"))) { uri ->
        if (uri != null) action.run("图片已保存") { librarySaveToUri(context, imageUrl, uri, prefs.site.allowHttp) }
    }
    FeaturePage(current.name.ifBlank { "图片详情" }, onBack, {
        if (vm.can("user:photo:write")) IconButton(onClick = { dialog = "delete" }, enabled = !action.busy) { Icon(Icons.Default.DeleteOutline, "删除图片") }
    }) {
        item {
            Box(Modifier.fillMaxWidth().height(340.dp).background(MaterialTheme.colorScheme.surfaceVariant).clipToBounds().transformable(transform)
                .pointerInput(current.id) { detectTapGestures(onDoubleTap = { zoom = if (zoom > 1f) 1f else 2.5f; pan = Offset.Zero }) }, contentAlignment = Alignment.Center) {
                key(imageUrl, imageRevision) {
                    AsyncImage(libraryImageUrl(imageUrl, prefs.site.allowHttp), current.name, modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y), imageLoader = imageLoader, contentScale = ContentScale.Fit,
                        onLoading = { imageLoading = true; imageError = false }, onSuccess = { imageLoading = false; imageError = false }, onError = { imageLoading = false; imageError = true })
                }
                if (imageLoading) CircularProgressIndicator()
                if (imageError) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("原图加载失败", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { imageRevision++ }) { Text("重新加载") }
                }
            }
            Text("双指缩放，双击放大或复原", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Text(current.name, style = MaterialTheme.typography.titleLarge)
            SelectionContainer { Text("${current.width} × ${current.height} · ${featureBytes(current.size.toDouble() * 1024)}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            current.raw.str("created_at").takeIf(String::isNotBlank)?.let { Text(featureDate(it), style = MaterialTheme.typography.bodySmall) }
            if (current.raw.str("intro").isNotBlank()) SelectionContainer { Text(current.raw.str("intro"), Modifier.padding(top = 8.dp)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { current.raw.arr("tags").forEach { tag -> AssistChip(onClick = {}, label = { Text(tag.asObject().str("name", tag.asString())) }) } }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilledTonalButton(onClick = { featureCopy(context, libraryLink(current, prefs.linkFormat, imageUrl)); vm.message("链接已复制") }) { Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("复制链接") }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, libraryLink(current, prefs.linkFormat, imageUrl))
                    runCatching { context.startActivity(Intent.createChooser(send, "分享图片链接")) }.onFailure { vm.message("没有可用的分享应用") }
                }) { Text("分享链接") }
                OutlinedButton(enabled = !action.busy, onClick = {
                    if (Build.VERSION.SDK_INT >= 29) action.run("已保存到系统相册") { librarySaveToMediaStore(context, current, imageUrl, prefs.site.allowHttp) }
                    else saver.launch(libraryFileName(current))
                }) { Text("保存图片") }
            }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (prefs.site.version == ApiVersion.V2) {
            item {
                FeatureSection("图片管理")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (vm.can("user:photo:write")) OutlinedButton(onClick = { dialog = "edit" }) { Text("名称、描述与标签") }
                    if (vm.can("user:album:write") && vm.can("user:album:read")) OutlinedButton(onClick = { dialog = "album" }) { Text("加入相册") }
                    if (vm.can("user:photo:read")) OutlinedButton(onClick = { dialog = "private" }) { Text("生成私有链接") }
                    if (info?.group?.obj("group")?.obj("options")?.bool("allow_rehandle") == true && vm.can("user:photo:write")) OutlinedButton(onClick = { dialog = "rehandle" }, enabled = !action.busy) { Text("重新处理原图") }
                    if (info?.group?.obj("group")?.obj("options")?.bool("ai_enabled") == true) OutlinedButton(onClick = { navigate("ai") }) { Text("AI 图片处理") }
                }
                if (pendingRehandle) {
                    Text("已提交重处理，服务器完成前原图可能暂未更新。", style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = !action.busy, onClick = {
                        action.run(null) {
                            val result = vm.request("GET", "/user/photos/rehandle-status", mapOf("ids[]" to current.id)).asObject()
                            if (result.arr("completed").any { it.asString() == current.id }) {
                                pendingRehandle = false; imageRevision++; vm.message("图片处理已完成")
                            } else vm.message("服务器尚未确认完成，可稍后再次查询")
                        }
                    }) { Text("查询处理状态") }
                }
            }
        }
    }
    if (dialog == "delete") FeatureConfirm("删除图片？", "“${current.name}”及其文件将从图床删除，此操作无法撤销。", { dialog = "" }) {
        dialog = ""; action.run("图片已删除", { vm.loadPhotos(); onBack() }) { vm.client().deletePhotos(listOf(current.id)) }
    }
    if (dialog == "edit") LibraryPhotoEditor(vm, setOf(current.id), current, { dialog = "" }) { dialog = ""; vm.loadPhotos() }
    if (dialog == "album") FeatureResourcePicker(vm, "album", emptySet(), 1, { dialog = "" }) { ids ->
        dialog = ""; action.run("已加入相册") { vm.request("POST", "/user/albums/${featurePath(ids.first())}/photos", body = featureIdArray(listOf(current.id))) }
    }
    if (dialog == "rehandle") FeatureConfirm("重新处理并覆盖原图？", "将重新运行站点的水印、裁剪等图片处理驱动，并覆盖原图，此操作无法撤销。", { dialog = "" }) {
        dialog = ""; action.run("已提交重处理") {
            val result = vm.request("POST", "/user/photos/rehandle", body = featureObject("ids" to featureIdArray(listOf(current.id)))).asObject()
            pendingRehandle = result.arr("dispatched_ids").isNotEmpty()
            require(pendingRehandle) { "服务器未派发处理任务，请刷新图片后确认" }
        }
    }
    if (dialog == "private") AlertDialog(onDismissRequest = { if (!action.busy) dialog = "" }, title = { Text("生成私有访问链接") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("持有链接的人可以访问原图，请只分享给可信的人。")
            FeatureField(minutes, { minutes = it }, "有效分钟数，0 为永久", number = true)
            FeatureError(action.error)
        }
    }, confirmButton = { TextButton(enabled = !action.busy, onClick = {
        action.run(null) {
            val duration = minutes.toIntOrNull(); require(duration != null && duration >= 0) { "请输入有效的分钟数" }
            val result = vm.request("POST", "/user/photos/${featurePath(current.id)}/private-url", body = featureObject("minutes" to duration)).asObject()
            signedUrl = result.str("private_url"); require(signedUrl.isNotBlank()) { "站点没有返回私有链接" }
            imageUrl = signedUrl; dialog = "signed"
        }
    }) { Text("生成链接") } }, dismissButton = { TextButton(onClick = { dialog = "" }, enabled = !action.busy) { Text("取消") } })
    if (dialog == "signed") AlertDialog(onDismissRequest = { signedUrl = ""; dialog = "" }, title = { Text("私有访问链接") }, text = { SelectionContainer { Text(signedUrl) } }, confirmButton = { TextButton(onClick = { featureCopy(context, signedUrl, true); vm.message("私有链接已复制") }) { Text("复制链接") } }, dismissButton = { TextButton(onClick = { signedUrl = ""; dialog = "" }) { Text("关闭") } })
}

@Composable
fun AlbumScreen(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    val album by vm.selectedAlbum.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val info by vm.info.collectAsState()
    val photos by vm.photos.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val more by vm.hasMorePhotos.collectAsState()
    val current = album
    if (current == null) {
        FeaturePage("相册详情", onBack) { item { Text("请返回相册列表重新选择相册。") } }
        return
    }
    var selection by remember(current.id) { mutableStateOf(emptySet<String>()) }
    var selecting by remember(current.id) { mutableStateOf(false) }
    var dialog by remember(current.id) { mutableStateOf("") }
    var tags by remember(current.id) { mutableStateOf("") }
    var accessCode by remember(current.id) { mutableStateOf("") }
    val action = rememberFeatureAction(vm)
    val v2 = prefs.site.version == ApiVersion.V2
    val canWrite = v2 && vm.can("user:album:write")
    val hasPassword = current.raw.bool("has_password")
    val allowPassword = info?.group?.obj("group")?.obj("options")?.bool("allow_album_password") == true
    val reload = { vm.loadPhotos(albumId = current.id) }
    LaunchedEffect(current.id, prefs.site.key) { reload() }
    BackHandler(selecting) { selecting = false; selection = emptySet() }
    Scaffold(topBar = { TopAppBar(title = { Text(if (selecting) "已选 ${selection.size} 张" else current.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } }, actions = {
        IconButton(onClick = reload, enabled = !loading) { Icon(Icons.Default.Refresh, "刷新相册图片") }
        if (canWrite && photos.isNotEmpty()) TextButton(onClick = { selecting = !selecting; selection = emptySet() }) { Text(if (selecting) "取消" else "选择") }
    }) }) { padding ->
        LibraryGrid(photos, loading || action.busy, error, more, selection, selecting,
            onSelect = { id -> if (canWrite) { selecting = true; selection = if (id in selection) selection - id else selection + id } },
            onOpen = { vm.selectPhoto(it); navigate("photo") }, onRetry = reload, onMore = { vm.loadPhotos(false, albumId = current.id) }, modifier = Modifier.fillMaxSize().padding(padding), allowHttp = prefs.site.allowHttp) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${current.imageCount} 张图片" + if (current.raw.bool("is_public")) " · 公开相册" else " · 私密相册", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (current.intro.isNotBlank()) SelectionContainer { Text(current.intro) }
                val labels = current.raw.arr("tags").map { it.asObject().str("name", it.asString()) }.filter(String::isNotBlank)
                if (labels.isNotEmpty()) Text(labels.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                if (hasPassword) Text("已设置访问密码", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (canWrite) {
                        OutlinedButton(onClick = { dialog = "add" }) { Text("添加图片") }
                        TextButton(onClick = { dialog = "edit" }) { Text("编辑相册") }
                        TextButton(onClick = { tags = labels.joinToString("，"); dialog = "tags" }) { Text("设置标签") }
                        if (allowPassword) TextButton(onClick = { accessCode = ""; dialog = "password" }) { Text(if (hasPassword) "更改访问密码" else "设置访问密码") }
                        if (hasPassword) TextButton(onClick = { dialog = "clear-password" }) { Text("清除访问密码") }
                    }
                    if (canWrite || vm.can("user:album:delete")) TextButton(onClick = { dialog = "delete" }) { Text("删除相册", color = MaterialTheme.colorScheme.error) }
                }
                if (selecting && selection.isNotEmpty() && canWrite) {
                    OutlinedButton(onClick = { dialog = "remove" }, enabled = !action.busy) { Text("将 ${selection.size} 张图片移出相册") }
                }
                FeatureError(action.error)
            }
        }
    }
    if (dialog == "edit") LibraryAlbumEditor(vm, current, { dialog = "" }) { dialog = ""; vm.loadAlbums() }
    if (dialog == "add") FeatureResourcePicker(vm, "photo", emptySet(), 100, { dialog = "" }) { ids ->
        dialog = ""; action.run("图片已加入相册", { reload(); vm.loadAlbums() }) { vm.request("POST", "/user/albums/${featurePath(current.id)}/photos", body = featureIdArray(ids)) }
    }
    if (dialog == "remove") FeatureConfirm("移出所选图片？", "所选图片将从此相册移除，图片文件仍保留在图床中。", { dialog = "" }) {
        val ids = selection.toList(); dialog = ""
        action.run("图片已移出相册", { selection = emptySet(); selecting = false; reload(); vm.loadAlbums() }) { vm.request("DELETE", "/user/albums/${featurePath(current.id)}/photos", body = featureIdArray(ids)) }
    }
    if (dialog == "delete") FeatureConfirm("删除相册？", "将删除“${current.name}”，此操作无法撤销。", { dialog = "" }) {
        dialog = ""; action.run("相册已删除", { vm.loadAlbums(); onBack() }) { vm.client().deleteAlbum(current.id) }
    }
    if (dialog == "tags") AlertDialog(onDismissRequest = { if (!action.busy) dialog = "" }, title = { Text("设置相册标签") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { FeatureField(tags, { tags = it }, "标签，以逗号分隔"); Text("会替换相册的全部标签，留空将清除。", style = MaterialTheme.typography.bodySmall); FeatureError(action.error) }
    }, confirmButton = { TextButton(enabled = !action.busy, onClick = {
        action.run("相册标签已保存", { dialog = "" }) {
            val values = libraryTags(tags)
            vm.request("POST", "/user/albums/${featurePath(current.id)}/tags", body = JsonArray(values.map(::JsonPrimitive)))
            vm.selectAlbum(current.copy(raw = JsonObject(current.raw + ("tags" to JsonArray(values.map { featureObject("name" to it) })))) )
        }
    }) { Text("保存") } }, dismissButton = { TextButton(onClick = { dialog = "" }, enabled = !action.busy) { Text("取消") } })
    if (dialog == "password") AlertDialog(onDismissRequest = { if (!action.busy) dialog = "" }, title = { Text("设置相册访问密码") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("仅对公开相册生效。修改后，之前签发的访问令牌立即失效。")
            FeatureField(accessCode, { accessCode = it }, "4 至 32 位访问密码", secret = true)
            FeatureError(action.error)
        }
    }, confirmButton = { TextButton(enabled = !action.busy, onClick = {
        action.run("访问密码已保存", { accessCode = ""; dialog = "" }) {
            require(current.raw.bool("is_public")) { "请先将相册设置为公开后再设置访问密码" }
            require(accessCode.trim().length in 4..32) { "访问密码需为 4 至 32 个字符" }
            vm.request("PUT", "/user/albums/${featurePath(current.id)}/password", body = featureObject("password" to accessCode.trim()))
            vm.selectAlbum(current.copy(raw = JsonObject(current.raw + ("has_password" to JsonPrimitive(true)))))
        }
    }) { Text("设置密码") } }, dismissButton = { TextButton(onClick = { accessCode = ""; dialog = "" }, enabled = !action.busy) { Text("取消") } })
    if (dialog == "clear-password") FeatureConfirm("清除相册访问密码？", "清除后公开相册将无需密码访问，已签发的访问令牌立即失效。", { dialog = "" }) {
        dialog = ""; action.run("访问密码已清除") {
            vm.request("DELETE", "/user/albums/${featurePath(current.id)}/password")
            vm.selectAlbum(current.copy(raw = JsonObject(current.raw + ("has_password" to JsonPrimitive(false)))))
        }
    }
}

private fun libraryLink(photo: Photo, format: String, url: String): String {
    val alt = photo.name.replace("[", "\\[").replace("]", "\\]")
    val escaped = url.replace(" ", "%20").replace("(", "%28").replace(")", "%29")
    return when (format) {
        "markdown" -> "![$alt]($escaped)"
        "markdown_with_link", "markdown_link" -> "[![$alt]($escaped)]($escaped)"
        "html" -> "<img src=\"${url.replace("&", "&amp;").replace("\"", "&quot;")}\" alt=\"${photo.name.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")}\" />"
        "bbcode" -> "[img]$url[/img]"
        else -> url
    }
}

@Composable
private fun libraryImageLoader(allowHttp: Boolean): ImageLoader {
    val context = LocalContext.current.applicationContext
    return remember(context, allowHttp) {
        ImageLoader.Builder(context).okHttpClient(OkHttpClient.Builder().followSslRedirects(allowHttp).addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (url.scheme != "https" && !allowHttp) throw IOException("未允许 HTTP 图片")
            chain.proceed(chain.request())
        }.build()).build()
    }
}

private fun libraryImageUrl(value: String, allowHttp: Boolean): String? = value.toHttpUrlOrNull()?.takeIf {
    it.username.isEmpty() && it.password.isEmpty() && (it.scheme == "https" || allowHttp)
}?.toString()

private fun libraryFileName(photo: Photo): String {
    val name = photo.raw.str("filename").ifBlank { photo.raw.str("origin_name").ifBlank { photo.name } }
        .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(120).ifBlank { "moxtu-${System.currentTimeMillis()}" }
    return if ('.' in name) name else "$name.${photo.raw.str("extension", "jpg")}"
}

private suspend fun librarySaveToMediaStore(context: Context, photo: Photo, url: String, allowHttp: Boolean) = withContext(Dispatchers.IO) {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, libraryFileName(photo))
        put(MediaStore.Images.Media.MIME_TYPE, photo.raw.str("mimetype").takeIf { it.startsWith("image/") } ?: "image/jpeg")
        if (Build.VERSION.SDK_INT >= 29) { put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/萌心图床"); put(MediaStore.Images.Media.IS_PENDING, 1) }
    }
    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("无法创建系统相册文件")
    try {
        librarySaveToUri(context, url, uri, allowHttp)
        if (Build.VERSION.SDK_INT >= 29) context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
    } catch (failure: Throwable) {
        context.contentResolver.delete(uri, null, null)
        throw failure
    }
}

private suspend fun librarySaveToUri(context: Context, url: String, uri: Uri, allowHttp: Boolean) = withContext(Dispatchers.IO) {
    context.contentResolver.openOutputStream(uri)?.use { output -> libraryDownload(url, allowHttp, output) } ?: throw IOException("无法写入所选文件")
}

private suspend fun libraryDownload(value: String, allowHttp: Boolean, output: OutputStream): Unit = suspendCancellableCoroutine { continuation ->
    val url = value.toHttpUrlOrNull()
    if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty() || (url.scheme != "https" && !allowHttp)) {
        continuation.resumeWithException(IOException("图片地址不可用，HTTP 图片需先在站点设置中确认允许"))
        return@suspendCancellableCoroutine
    }
    val client = OkHttpClient.Builder().followSslRedirects(allowHttp).connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val next = chain.request().url
            if (next.scheme != "https" && !allowHttp) throw IOException("已阻止图片重定向到未授权的 HTTP 地址")
            chain.proceed(chain.request())
        }.build()
    val call = client.newCall(Request.Builder().url(url).build())
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, error: IOException) { if (continuation.isActive) continuation.resumeWithException(error) }
        override fun onResponse(call: Call, response: Response) {
            val result = runCatching {
                response.use {
                    if (!it.isSuccessful) throw IOException("下载失败（${it.code}），私有图片可先生成访问链接")
                    val body = it.body ?: throw IOException("服务器返回了空文件")
                    body.byteStream().use { input -> input.copyTo(output) }
                }
                Unit
            }
            if (continuation.isActive) continuation.resumeWith(result)
        }
    })
}
