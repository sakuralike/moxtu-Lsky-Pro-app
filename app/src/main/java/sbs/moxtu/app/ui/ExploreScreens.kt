package sbs.moxtu.app.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.key as compositionKey
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import sbs.moxtu.app.createAppImageLoader
import sbs.moxtu.app.data.*

@Composable
fun ExploreScreen(vm: AppViewModel, navigate: (String) -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val info by vm.info.collectAsState()
    val session by vm.session.collectAsState()
    val context = LocalContext.current
    val imageLoader = remember(context, prefs.site.allowHttp) { createAppImageLoader(context, prefs.site.allowHttp) }
    if (prefs.site.version == ApiVersion.V1) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("广场", style = MaterialTheme.typography.headlineMedium)
                    Text("当前 API v1 未提供广场接口。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { featureOpenUrl(context, prefs.site.rootUrl, vm) }, shape = MaterialTheme.shapes.large) { Text("在浏览器中打开站点") }
                }
            }
        }
        return
    }
    if (info == null || !info!!.config.obj("app").bool("enable_explore") || session != null && !vm.can("explore:read")) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("广场", style = MaterialTheme.typography.headlineMedium)
                    Text(prefs.site.rootUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Text(when { info == null -> "尚未取得站点配置，请先连接站点。"; !info!!.config.obj("app").bool("enable_explore") -> "当前站点未开启广场。"; else -> "当前令牌未获浏览广场权限。" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = vm::refresh) { Text("刷新站点配置") }
                }
            }
        }
        return
    }
    CompositionLocalProvider(LocalFeatureImageLoader provides imageLoader) { compositionKey(prefs.site.key) {
        var type by remember { mutableStateOf("photos") }
        var page by remember { mutableIntStateOf(1) }
        var search by remember { mutableStateOf("") }
        var queryText by remember { mutableStateOf("") }
        var order by remember { mutableStateOf("newest") }
        var tag by remember { mutableStateOf("") }
        var shareSlug by remember { mutableStateOf("") }
        val tags = featureLoad(vm, "/explore/photos/popular-tags", mapOf("limit" to "12"), auth = false)
        val query = buildMap {
            put("page", page.toString()); put("per_page", "20"); put("q", queryText)
            if (type == "photos") { put("order", order); if (tag.isNotBlank()) put("tags", tag) }
        }
        val load = featureLoad(vm, "/explore/$type", query)
        val rows = load.data.featureRows()
        LazyVerticalGrid(columns = GridCells.Adaptive(150.dp), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("广场", style = MaterialTheme.typography.headlineMedium)
                        Text(prefs.site.rootUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        Text("浏览当前站点公开分享的图片与相册。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FeatureChoices(listOf("photos" to "图片", "albums" to "相册"), type) { type = it; page = 1 }
                        FeatureField(search, { search = it }, "搜索名称、简介或标签")
                        TextButton(onClick = { queryText = search.trim(); page = 1; load.reload() }, shape = MaterialTheme.shapes.large) { Text("搜索") }
                        if (type == "photos") {
                            FeatureChoices(listOf("newest" to "最新", "oldest" to "最早", "most_liked" to "最受喜欢"), order) { order = it; page = 1 }
                            if (tags.data.featureRows().isNotEmpty()) FeatureChoices(listOf("" to "全部标签") + tags.data.featureRows().map { it.str("name") to it.str("name") }, tag) { page = 1 }
                        }
                    }
                }
            }
            if (load.loading) item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            load.error?.let { error -> item(span = { GridItemSpan(maxLineSpan) }) { Column { FeatureError(error); TextButton(onClick = load::reload) { Text("重试") } } } }
            if (!load.loading && load.error == null && rows.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(28.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Collections, null, tint = MaterialTheme.colorScheme.primary)
                        Text("暂无公开内容", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            gridItems(rows, key = { "$type:${it.str("id")}" }) { row ->
                ExploreTile(row, type == "albums") { navigate(if (type == "photos") "explore-photo:${row.str("id")}" else "explore-album:${row.str("id")}") }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { FeaturePager(page, load.data.featureHasNext(page, rows.size), load.loading) { page = it } }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    HorizontalDivider()
                    Spacer(Modifier.height(12.dp))
                    FeatureSection("打开站内分享")
                    FeatureField(shareSlug, { shareSlug = it }, "分享标识")
                    TextButton(onClick = { navigate("public-share:${shareSlug.trim()}") }, enabled = shareSlug.isNotBlank()) { Text("查看分享") }
                }
            }
        }
    } }
}

@Composable
fun ExploreDetailScreen(key: String, vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val info by vm.info.collectAsState()
    val context = LocalContext.current
    val imageLoader = remember(context, prefs.site.allowHttp) { createAppImageLoader(context, prefs.site.allowHttp) }
    CompositionLocalProvider(LocalFeatureSiteUrl provides prefs.site.rootUrl, LocalFeatureImageLoader provides imageLoader) {
    if (prefs.site.version == ApiVersion.V1 || info == null || key.startsWith("explore-") && !info!!.config.obj("app").bool("enable_explore") || session != null && !vm.can("explore:read")) {
        FeaturePage("公开内容", onBack) { item { Text(when { prefs.site.version == ApiVersion.V1 -> "API v1 未提供此项公开内容接口。"; info == null -> "尚未取得站点配置，请先连接站点。"; session != null && !vm.can("explore:read") -> "当前令牌未获浏览公开内容权限。"; else -> "此站点未开启广场。" }) } }
    } else compositionKey(key, prefs.site.key, session?.scope) {
        when {
            key.startsWith("explore-photo:") -> ExplorePhoto(vm, key.substringAfter(':'), onBack, navigate)
            key.startsWith("explore-album:") -> ExploreAlbum(vm, key.substringAfter(':'), onBack, navigate)
            key.startsWith("explore-user:") -> ExploreUser(vm, key.substringAfter(':'), onBack, navigate)
            key.startsWith("public-share:") -> ExploreShare(vm, key.substringAfter(':'), onBack, navigate)
            else -> FeaturePage("公开内容", onBack) { item { Text("未找到该页面") } }
        }
    }
    }
}

@Composable
private fun ExploreTile(row: JsonObject, album: Boolean, click: () -> Unit) {
    OutlinedCard(
        onClick = click,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        val url = if (album) row.arr("covers").firstOrNull().asString() else row.str("thumbnail_url", row.str("public_url"))
        if (url.isNotBlank()) AsyncImage(model = featureImageUrl(url), contentDescription = row.str("name"), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium), imageLoader = LocalFeatureImageLoader.current)
        else Surface(Modifier.fillMaxWidth().aspectRatio(1f), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(Modifier.padding(20.dp)) { Text(if (row.bool("is_locked")) "加密相册" else "暂无封面", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.str("name", row.str("filename", "图片")), style = MaterialTheme.typography.titleSmall, maxLines = 2)
            if (album) Text("${row.int("photo_count")} 张图片${if (row.bool("has_password")) " · 已加密" else ""}", style = MaterialTheme.typography.bodySmall)
            val user = row.obj("user")
            if (user.str("name").isNotBlank()) Text(user.str("name"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ExplorePhoto(vm: AppViewModel, id: String, onBack: () -> Unit, navigate: (String) -> Unit) {
    val path = "/explore/photos/${featurePath(id)}"
    val load = featureLoad(vm, path)
    val row = load.data.asObject()
    var fullscreen by remember { mutableStateOf(false) }
    FeaturePage(row.str("name", "公开图片"), onBack) {
        featureLoadState(load)
        if (load.data != null) {
            item {
                AsyncImage(model = featureImageUrl(row.str("public_url", row.str("thumbnail_url"))), contentDescription = row.str("name"), modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = 440.dp).clickable { fullscreen = true }, imageLoader = LocalFeatureImageLoader.current)
                Text(row.str("name"), style = MaterialTheme.typography.headlineSmall)
                if (row.str("intro").isNotBlank()) FeatureRichText(row.str("intro"), vm)
                Text("${row.int("width")} × ${row.int("height")} · ${row.str("extension").uppercase()}", style = MaterialTheme.typography.bodySmall)
            }
            item { ExploreAuthor(row.obj("user"), navigate) }
            item { ExploreTags(row.arr("tags")) }
            item { ExploreImageActions(row, vm) }
            item { ExploreInteractions(vm, path, row, navigate, load::reload) }
        }
    }
    if (fullscreen) ExplorePhotoViewer(row, vm) { fullscreen = false }
}

@Composable
private fun ExploreAlbum(vm: AppViewModel, id: String, onBack: () -> Unit, navigate: (String) -> Unit) {
    var token by remember { mutableStateOf("") }
    var accessCode by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(1) }
    var preview by remember { mutableStateOf<JsonObject?>(null) }
    val headers = if (token.isBlank()) emptyMap() else mapOf("X-Album-Token" to token)
    val path = "/explore/albums/${featurePath(id)}"
    val load = featureLoad(vm, path, headers = headers)
    val row = load.data.asObject()
    val locked = row.bool("is_locked")
    val photos = if (load.data != null && !locked) featureLoad(vm, "$path/photos", mapOf("page" to page.toString(), "per_page" to "20"), headers = headers) else null
    val rows = photos?.data.featureRows()
    val action = rememberFeatureAction(vm)
    LaunchedEffect(token) { if (token.isNotBlank()) { delay(120L * 60 * 1000); token = ""; vm.message("相册访问令牌已到期，请重新解锁") } }
    FeaturePage(row.str("name", "公开相册"), onBack, { TextButton(onClick = { load.reload(); photos?.reload() }) { Text("刷新") } }) {
        featureLoadState(load)
        if (load.data != null) {
            item {
                Text(row.str("name"), style = MaterialTheme.typography.headlineSmall)
                if (row.str("intro").isNotBlank()) FeatureRichText(row.str("intro"), vm)
                Text("${row.int("photo_count")} 张图片")
                ExploreAuthor(row.obj("user"), navigate)
                ExploreTags(row.arr("tags"))
            }
            if (locked) item {
                Text("此相册已加密，请输入访问密码。", style = MaterialTheme.typography.titleMedium)
                FeatureField(accessCode, { accessCode = it }, "相册访问密码", secret = true)
                Button(onClick = {
                    action.run("相册已解锁") {
                        require(accessCode.trim().isNotBlank() && accessCode.trim().length <= 32) { "请输入不超过三十二字的访问密码" }
                        val result = vm.request("POST", "$path/unlock", body = featureObject("password" to accessCode.trim()), auth = false).asObject()
                        val value = result.str("token")
                        require(value.isNotBlank()) { "站点未返回相册访问令牌" }
                        token = value; accessCode = ""; page = 1
                    }
                }, enabled = !action.busy) { Text("解锁相册") }
                Text("密码不持久保存，访问令牌仅保留在当前页面内存中。", style = MaterialTheme.typography.bodySmall)
                FeatureError(action.error)
            }
            if (!locked && photos != null) {
                featureLoadState(photos, rows.isEmpty())
                if (photos.error != null && token.isNotBlank()) item { TextButton(onClick = { token = ""; load.reload() }) { Text("重新输入相册密码") } }
                explorePhotoRows(rows) { preview = it }
                item { FeaturePager(page, photos.data.featureHasNext(page, rows.size), photos.loading) { page = it } }
            }
            item { ExploreInteractions(vm, path, row, navigate, load::reload) }
        }
    }
    preview?.let { photo -> ExplorePhotoViewer(photo, vm) { preview = null } }
}

@Composable
private fun ExploreUser(vm: AppViewModel, username: String, onBack: () -> Unit, navigate: (String) -> Unit) {
    val path = "/explore/users/${featurePath(username)}"
    val load = featureLoad(vm, path, auth = false)
    val row = load.data.asObject()
    var type by remember { mutableStateOf("photos") }
    var page by remember { mutableIntStateOf(1) }
    var report by remember { mutableStateOf(false) }
    val content = featureLoad(vm, "$path/$type", mapOf("page" to page.toString(), "per_page" to "20"))
    val rows = content.data.featureRows()
    val context = LocalContext.current
    FeaturePage(row.str("name", "用户主页"), onBack) {
        featureLoadState(load)
        if (load.data != null) item {
            if (row.str("background_url").isNotBlank()) AsyncImage(model = featureImageUrl(row.str("background_url")), contentDescription = "用户主页背景", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(150.dp), imageLoader = LocalFeatureImageLoader.current)
            if (row.str("avatar_url").isNotBlank()) AsyncImage(model = featureImageUrl(row.str("avatar_url")), contentDescription = "用户头像", contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp).clip(CircleShape), imageLoader = LocalFeatureImageLoader.current)
            Text(row.str("name"), style = MaterialTheme.typography.headlineMedium)
            Text("@${row.str("username", username)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (row.str("bio").isNotBlank()) Text(row.str("bio"))
            if (row.str("location").isNotBlank()) Text(row.str("location"))
            Text("${row.int("photo_count")} 张公开图片 · ${row.int("album_count")} 个公开相册")
            if (row.arr("interests").isNotEmpty()) Text(row.arr("interests").joinToString(" · ") { it.asString() })
            row.arr("socials").forEach { social -> val url = social.asString(); TextButton(onClick = { featureOpenUrl(context, url, vm) }) { Text(url, maxLines = 1) } }
            TextButton(onClick = { report = true }) { Text("举报用户") }
            FeatureChoices(listOf("photos" to "公开图片", "albums" to "公开相册"), type) { type = it; page = 1 }
        }
        featureLoadState(content, rows.isEmpty())
        if (type == "photos") explorePhotoRows(rows) { navigate("explore-photo:${it.str("id")}") }
        else items(rows.chunked(2)) { pair -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { pair.forEach { album -> Box(Modifier.weight(1f)) { ExploreTile(album, true) { navigate("explore-album:${album.str("id")}") } } }; if (pair.size == 1) Spacer(Modifier.weight(1f)) } }
        item { FeaturePager(page, content.data.featureHasNext(page, rows.size), content.loading) { page = it } }
    }
    if (report) ExploreReport(vm, "$path/report") { report = false }
}

@Composable
private fun ExploreShare(vm: AppViewModel, slug: String, onBack: () -> Unit, navigate: (String) -> Unit) {
    var accessCode by remember { mutableStateOf("") }
    var submittedCode by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(1) }
    var preview by remember { mutableStateOf<JsonObject?>(null) }
    val path = "/shares/${featurePath(slug)}"
    val query = if (submittedCode.isBlank()) emptyMap() else mapOf("password" to submittedCode)
    val load = featureLoad(vm, path, query)
    val row = load.data.asObject()
    val valid = load.data != null && row.bool("is_valid")
    val photos = if (valid) featureLoad(vm, "$path/photos", query + mapOf("page" to page.toString(), "per_page" to "20")) else null
    val rows = photos?.data.featureRows()
    FeaturePage("公开分享", onBack) {
        featureLoadState(load)
        if (load.error != null) item { Text("该分享可能不存在、已过期或暂时无法访问，请根据站点提示重试。", style = MaterialTheme.typography.bodySmall) }
        if (load.data != null && !valid) item {
            Text("此分享需要正确的访问密码。", style = MaterialTheme.typography.titleMedium)
            FeatureField(accessCode, { accessCode = it }, "分享访问密码", secret = true)
            Button(onClick = { submittedCode = accessCode; page = 1; load.reload() }, enabled = accessCode.isNotBlank()) { Text("查看分享") }
        }
        if (valid) {
            item {
                Text(row.str("content").ifBlank { row.obj("album").str("name", "图片分享") }, style = MaterialTheme.typography.headlineSmall)
                if (row.str("content").isNotBlank()) FeatureRichText(row.str("content"), vm)
                Text("到期：${featureDate(row.str("expired_at"))}", style = MaterialTheme.typography.bodySmall)
                Text("${row.int("view_count")} 次浏览 · ${row.int("like_count")} 次喜欢", style = MaterialTheme.typography.bodySmall)
                ExploreAuthor(row.obj("user"), navigate)
            }
            if (photos != null) {
                featureLoadState(photos, rows.isEmpty())
                if (photos.data != null && photos.data.asObject().containsKey("is_valid") && !photos.data.asObject().bool("is_valid")) item { Text("访问权限已失效，请返回重新输入分享密码。", color = MaterialTheme.colorScheme.error) }
                explorePhotoRows(rows) { preview = it }
                item { FeaturePager(page, photos.data.featureHasNext(page, rows.size), photos.loading) { page = it } }
            }
            item { ExploreInteractions(vm, path, row, navigate, load::reload) }
        }
    }
    preview?.let { photo -> ExplorePhotoViewer(photo, vm) { preview = null } }
}

private fun LazyListScope.explorePhotoRows(rows: List<JsonObject>, select: (JsonObject) -> Unit) {
    items(rows.chunked(2)) { pair ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            pair.forEach { photo -> Box(Modifier.weight(1f)) { ExploreTile(photo, false) { select(photo) } } }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun ExploreAuthor(user: JsonObject, navigate: (String) -> Unit) {
    if (user.str("username").isNotBlank()) ListItem(headlineContent = { Text(user.str("name", user.str("username"))) }, supportingContent = { Text("@${user.str("username")}") }, leadingContent = {
        if (user.str("avatar_url").isNotBlank()) AsyncImage(model = featureImageUrl(user.str("avatar_url")), contentDescription = "作者头像", contentScale = ContentScale.Crop, modifier = Modifier.size(40.dp).clip(CircleShape), imageLoader = LocalFeatureImageLoader.current)
    }, trailingContent = { Text("主页 ›") }, modifier = Modifier.clickable { navigate("explore-user:${user.str("username")}") })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExploreTags(tags: JsonArray) {
    if (tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.forEach { tag -> Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) { Text(tag.asObject().str("name", tag.asString()), modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium) } }
    }
}

@Composable
private fun ExploreInteractions(vm: AppViewModel, path: String, row: JsonObject, navigate: (String) -> Unit, refresh: () -> Unit) {
    val session by vm.session.collectAsState()
    var reporting by remember { mutableStateOf(false) }
    val action = rememberFeatureAction(vm)
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                if (session == null) navigate("login")
                else action.run(if (row.bool("is_liked")) "已取消喜欢" else "已喜欢", refresh) {
                    vm.request(if (row.bool("is_liked")) "DELETE" else "POST", "$path/${if (row.bool("is_liked")) "unlike" else "like"}")
                }
            }, enabled = !action.busy && (session == null || vm.can("explore:write"))) { Text(if (row.bool("is_liked")) "取消喜欢" else "喜欢") }
            TextButton(onClick = { reporting = true }) { Text("举报") }
        }
        FeatureError(action.error)
        if (session != null && !vm.can("explore:write")) Text("当前令牌未授予点赞等互动权限。", style = MaterialTheme.typography.bodySmall)
    }
    if (reporting) ExploreReport(vm, "$path/report") { reporting = false }
}

@Composable
private fun ExploreReport(vm: AppViewModel, path: String, dismiss: () -> Unit) {
    var reason by remember { mutableStateOf("") }
    val action = rememberFeatureAction(vm)
    AlertDialog(onDismissRequest = { if (!action.busy) dismiss() }, title = { Text("提交举报") }, text = {
        Column {
            Text("请具体描述问题，举报会发送给当前站点管理员。")
            FeatureField(reason, { reason = it }, "举报原因", multiline = true)
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }, confirmButton = { TextButton(onClick = { action.run("举报已提交", dismiss) { require(reason.isNotBlank()) { "请填写举报原因" }; vm.request("POST", path, body = featureObject("content" to reason.trim()), auth = false) } }, enabled = !action.busy && reason.isNotBlank()) { Text("提交举报") } }, dismissButton = { TextButton(onClick = dismiss, enabled = !action.busy) { Text("取消") } })
}

@Composable
private fun ExploreImageActions(photo: JsonObject, vm: AppViewModel) {
    val context = LocalContext.current
    val url = featureImageUrl(photo.str("public_url", photo.str("thumbnail_url"))).orEmpty()
    if (url.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { featureCopy(context, url); vm.message("图片链接已复制") }) { Text("复制链接") }
        TextButton(onClick = { featureOpenUrl(context, url, vm) }) { Text("打开原图") }
        TextButton(onClick = { runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, url) }, "分享图片链接")) }.onFailure { vm.message("无法打开系统分享") } }) { Text("分享") }
    }
}

@Composable
private fun ExplorePhotoViewer(photo: JsonObject, vm: AppViewModel, dismiss: () -> Unit) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(0.94f)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(photo.str("name", photo.str("filename", "图片")), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium); TextButton(onClick = dismiss) { Text("关闭") } }
                AsyncImage(model = featureImageUrl(photo.str("public_url", photo.str("thumbnail_url"))), contentDescription = photo.str("name"), modifier = Modifier.fillMaxWidth().weight(1f), imageLoader = LocalFeatureImageLoader.current)
                if (photo.str("intro").isNotBlank()) Text(photo.str("intro"), maxLines = 3)
                Text("${photo.int("width")} × ${photo.int("height")}", style = MaterialTheme.typography.bodySmall)
                ExploreImageActions(photo, vm)
            }
        }
    }
}
