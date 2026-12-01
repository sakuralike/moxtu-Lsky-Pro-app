package sbs.moxtu.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import sbs.moxtu.app.BuildConfig
import sbs.moxtu.app.R
import sbs.moxtu.app.data.*

private val mainTabs = listOf("upload" to "上传", "gallery" to "图库", "albums" to "相册", "explore" to "广场", "account" to "我的")

@Composable
fun MoxtuApp(vm: AppViewModel, sharedImages: List<Uri>, clearShared: () -> Unit) {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    MoxtuTheme(prefs.theme) {
        key(prefs.site.key) {
            val navigation = rememberNavController()
            val stack by navigation.currentBackStackEntryAsState()
            val current = stack?.destination?.route ?: "upload"
            val snackbar = remember { SnackbarHostState() }
            var login by remember { mutableStateOf(false) }
            val go: (String) -> Unit = { route ->
                when {
                    route == "login" -> login = true
                    route in mainTabs.map { it.first } -> navigation.navigate(route) {
                        popUpTo(navigation.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                    route in listOf("photo", "album", "settings") -> navigation.navigate(route) { launchSingleTop = true }
                    else -> navigation.navigate("feature/${Uri.encode(route)}") { launchSingleTop = true }
                }
            }
            LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
            LaunchedEffect(sharedImages) { if (sharedImages.isNotEmpty()) go("upload") }
            Scaffold(
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = {
                    if (current in mainTabs.map { it.first }) NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        tonalElevation = 3.dp,
                    ) {
                        mainTabs.forEachIndexed { index, (route, label) ->
                            val icon = when (index) {
                                0 -> Icons.Outlined.CloudUpload
                                1 -> Icons.Outlined.PhotoLibrary
                                2 -> Icons.Outlined.PhotoAlbum
                                3 -> Icons.Outlined.Explore
                                else -> Icons.Outlined.PersonOutline
                            }
                            NavigationBarItem(
                                selected = current == route,
                                onClick = { go(route) },
                                icon = { Icon(icon, label) },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                },
            ) { padding ->
                NavHost(navigation, startDestination = "upload", modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    composable("upload") { UploadScreen(vm, go, sharedImages, clearShared) }
                    composable("gallery") { GalleryScreen(vm, go) }
                    composable("albums") { AlbumsScreen(vm, go) }
                    composable("explore") { ExploreScreen(vm, go) }
                    composable("account") { AccountScreen(vm, go) }
                    composable("settings") { SettingsScreen(vm) { navigation.popBackStack() } }
                    composable("photo") { PhotoScreen(vm, { navigation.popBackStack() }, go) }
                    composable("album") { AlbumScreen(vm, { navigation.popBackStack() }, go) }
                    composable("feature/{key}") { entry ->
                        val route = entry.arguments?.getString("key").orEmpty()
                        if (route.startsWith("explore-") || route.startsWith("public-share:")) {
                            ExploreDetailScreen(route, vm, { navigation.popBackStack() }, go)
                        } else FeatureScreen(route, vm, { navigation.popBackStack() }, go)
                    }
                }
            }
            if (login) LoginDialog(vm, { login = false }, go)
        }
    }
}

@Composable
private fun UploadScreen(vm: AppViewModel, navigate: (String) -> Unit, shared: List<Uri>, clearShared: () -> Unit) {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val info by vm.info.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val tasks by vm.uploads.collectAsStateWithLifecycle()
    val importing by vm.importing.collectAsStateWithLifecycle()
    val failure by vm.error.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    var images by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var uncertain by remember { mutableStateOf<UploadRecord?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { images = it }
    LaunchedEffect(shared) { if (shared.isNotEmpty()) { images = shared; clearShared() } }
    val options = info?.group?.obj("group")?.obj("options") ?: JsonObject(emptyMap())
    val guestAllowed = info?.config?.obj("app")?.bool("guest_upload", true) ?: true
    val uploadAllowed = session == null && guestAllowed || vm.can("upload:write")
    LazyColumn(contentPadding = PaddingValues(start = 20.dp, top = 14.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Image(painterResource(R.drawable.ic_moxtu), null, Modifier.size(44.dp))
                    Column {
                        Text("萌心图床", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("图片上传", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                IconButton(onClick = { navigate("settings") }) {
                    Icon(Icons.Outlined.Settings, "设置", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
                        Icon(
                            if (prefs.site.allowHttp) Icons.Outlined.Public else Icons.Outlined.VerifiedUser,
                            null,
                            Modifier.padding(10.dp).size(22.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(if (prefs.site.isOfficial) "官方图床" else "第三方图床", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text("·", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(if (session == null) "游客" else "已登录", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(prefs.site.host, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { navigate("settings") }) { Text("管理") }
                }
            }
        }
        if (failure != null) item {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.padding(14.dp)) {
                    Text(failure.orEmpty(), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = vm::refresh) { Text("重新连接") }
                }
            }
        }
        if (loading && info == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        item {
            Card(
                onClick = {
                if (!uploadAllowed) navigate("login") else picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                        Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.padding(18.dp).size(40.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    Text(if (uploadAllowed) "选择图片开始上传" else "登录后上传图片", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("支持多选，也可从其他应用分享图片", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(
                        onClick = {
                            if (!uploadAllowed) navigate("login") else picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        enabled = !importing,
                    ) {
                        Icon(Icons.Outlined.Add, null)
                        Spacer(Modifier.width(6.dp))
                        Text("选择图片")
                    }
                }
            }
        }
        if (options.isNotEmpty()) item {
            val max = options.int("max_upload_size")
            val parallel = options.int("limit_concurrent_upload", 1)
            Text(buildList {
                if (max > 0) add("单张最大 ${appBytes(max * 1024L)}")
                add("并发上限 $parallel")
                if (options.int("limit_per_day") > 0) add("每天 ${options.int("limit_per_day")} 张")
            }.joinToString("   ·   "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (importing) item { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Text("正在保存所选图片，请稍候")
        } }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("上传任务", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                if (tasks.any { it.state in setOf("SUCCESS", "CANCELLED") }) TextButton(onClick = {
                    scope.launch { vm.app.database.uploads().clearFinished(prefs.site.key) }
                }) { Text("清除已完成") }
            }
        }
        if (tasks.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.CloudQueue, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("还没有上传任务", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("选择图片后，在这里查看进度与结果", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(tasks, key = { it.id }) { task ->
            Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (java.io.File(task.filePath).isFile) AsyncImage(java.io.File(task.filePath), null, Modifier.size(48.dp), contentScale = ContentScale.Crop)
                        else Icon(if (task.state == "SUCCESS") Icons.Outlined.CheckCircle else Icons.Outlined.Image, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(task.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                            Text("${uploadState(task.state)} · ${appBytes(task.total)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (task.state == "RUNNING") LinearProgressIndicator(progress = { if (task.total > 0) (task.bytes.toFloat() / task.total).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth())
                    if (task.error.isNotBlank()) Text(task.error, style = MaterialTheme.typography.bodySmall,
                        color = if (task.state in setOf("FAILED", "UNCERTAIN")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (task.state in setOf("QUEUED", "RUNNING", "PAUSED", "FAILED", "UNCERTAIN")) TextButton(onClick = { scope.launch { vm.app.uploads.cancel(task.id) } }) { Text("取消") }
                        if (task.state in setOf("PAUSED", "FAILED", "UNCERTAIN")) TextButton(onClick = {
                            if (task.state == "UNCERTAIN") uncertain = task else scope.launch {
                                try { vm.app.uploads.retry(task.id); vm.app.uploads.startFromUser() } catch (error: Exception) { vm.message(error.message.orEmpty()) }
                            }
                        }) { Text("重试") }
                        if (task.state == "SUCCESS") TextButton(onClick = {
                            val raw = runCatching { Json.parseToJsonElement(task.result).asObject() }.getOrDefault(JsonObject(emptyMap()))
                            val url = raw.str("public_url").ifBlank { raw.str("url").ifBlank { raw.obj("links").str("url") } }
                            if (url.isNotBlank()) copyAppText(context, makeLink(url, task.name, prefs.linkFormat), vm) else vm.message("此响应没有可复制的图片地址")
                        }) { Text("复制链接") }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
    if (images.isNotEmpty()) UploadOptions(vm, images, { images = emptyList() }) { params ->
        if (Build.VERSION.SDK_INT >= 33 && ContextCompatCompat.notificationMissing(context)) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        vm.enqueue(images, params)
        images = emptyList()
    }
    uncertain?.let { record -> AlertDialog(onDismissRequest = { uncertain = null }, title = { Text("确认重试？") },
        text = { Text("服务器可能已收到这张图片。请先检查图库，重试可能产生重复图片。") },
        confirmButton = { TextButton(onClick = { uncertain = null; scope.launch {
            try { vm.app.uploads.retry(record.id); vm.app.uploads.startFromUser() } catch (error: Exception) { vm.message(error.message.orEmpty()) }
        } }) { Text("仍然重试") } }, dismissButton = { TextButton(onClick = { uncertain = null }) { Text("返回检查") } }) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UploadOptions(vm: AppViewModel, uris: List<Uri>, dismiss: () -> Unit, confirm: (Map<String, String>) -> Unit) {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val info by vm.info.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val albums by vm.albums.collectAsStateWithLifecycle()
    var storage by remember { mutableStateOf(info?.storages?.firstOrNull()?.id.orEmpty()) }
    var album by remember { mutableStateOf("") }
    var public by remember { mutableStateOf(false) }
    var intro by rememberSaveable { mutableStateOf("") }
    var tags by rememberSaveable { mutableStateOf("") }
    var expire by rememberSaveable { mutableStateOf("") }
    var invalid by remember { mutableStateOf("") }
    val options = info?.group?.obj("group")?.obj("options") ?: JsonObject(emptyMap())
    LaunchedEffect(Unit) { if (session != null && vm.can("user:album:read")) vm.loadAlbums() }
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("上传 ${uris.size} 张图片", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.CloudUpload, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text(prefs.site.host, style = MaterialTheme.typography.titleSmall)
                        Text(if (session == null) "游客上传" else "当前登录账号", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                uris.take(5).forEach { AsyncImage(it, null, Modifier.size(52.dp).clip(MaterialTheme.shapes.small), contentScale = ContentScale.Crop) }
                if (uris.size > 5) Text("+${uris.size - 5}")
            }
            AppDropdown("${if (prefs.site.version == ApiVersion.V1) "储存策略" else "储存"}", storage,
                info?.storages.orEmpty().map { it.id to it.name }, { storage = it })
            if (prefs.site.version == ApiVersion.V2) {
                if (session != null && albums.isNotEmpty()) AppDropdown("上传到相册", album,
                    listOf("" to "不指定相册") + albums.map { it.id to it.name }, { album = it })
                if (options.bool("allow_public_upload")) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("公开图片"); Text("可在站点广场展示", style = MaterialTheme.typography.bodySmall) }
                    Switch(public, { public = it })
                }
                OutlinedTextField(intro, { if (it.length <= 500) intro = it }, label = { Text("描述（可选）") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                OutlinedTextField(tags, { tags = it }, label = { Text("标签（逗号分隔，最多 10 个）") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(expire, { expire = it }, label = { Text("到期时间（可选，站点时间）") }, placeholder = { Text("yyyy-MM-dd HH:mm:ss") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
            if (invalid.isNotBlank()) Text(invalid, color = MaterialTheme.colorScheme.error)
            Button(onClick = {
                val fields = mutableMapOf<String, String>()
                if (storage.isBlank()) { invalid = "请选择可用的储存或策略"; return@Button }
                fields[if (prefs.site.version == ApiVersion.V1) "strategy_id" else "storage_id"] = storage
                if (prefs.site.version == ApiVersion.V2) {
                    fields["is_public"] = if (public) "1" else "0"
                    if (album.isNotBlank()) fields["album_id"] = album
                    if (intro.isNotBlank()) fields["intro"] = intro
                    val tagList = tags.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                    if (tagList.size > 10) { invalid = "最多填写 10 个标签"; return@Button }
                    tagList.forEachIndexed { index, tag -> fields["tags[$index]"] = tag }
                    if (expire.isNotBlank()) {
                        if (runCatching { java.time.LocalDateTime.parse(expire, java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")) }.isFailure) {
                            invalid = "请按 yyyy-MM-dd HH:mm:ss 填写时间"; return@Button
                        }
                        fields["expired_at"] = expire
                    }
                }
                confirm(fields)
            }, modifier = Modifier.fillMaxWidth()) { Text("确认并开始上传") }
            Text("上传任务将固定使用此站点和当前账号。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(vm: AppViewModel, back: () -> Unit) {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf(if (prefs.site.isOfficial) "" else prefs.site.rootUrl) }
    var http by rememberSaveable { mutableStateOf(prefs.site.allowHttp) }
    var checking by remember { mutableStateOf(false) }
    var detected by remember { mutableStateOf<SiteConfig?>(null) }
    var problem by remember { mutableStateOf("") }
    var confirmHttp by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf("") }
    var availableUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    fun check() {
        checking = true
        problem = ""
        val checkedInput = input
        val allowedHttp = http
        scope.launch {
            try {
                val candidate = LskyClient.discover(checkedInput, allowedHttp)
                if (input == checkedInput && http == allowedHttp) detected = candidate
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Throwable) { detected = null; problem = failure.message ?: "检测失败" }
            finally { checking = false }
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("设置", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("图床站点", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("留空使用萌心图床官方站点。填写其他兰空站点后，账号、图片和任务会分别保存。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(input, { input = it; http = false; detected = null; problem = "" }, modifier = Modifier.fillMaxWidth(), label = { Text("第三方图床地址") },
                placeholder = { Text("https://example.com") }, supportingText = { Text("官方：https://moxtu.sbs · 支持端口及部署子路径") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            if (input.trim().startsWith("http://", true)) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(http, { if (it) confirmHttp = true else { http = false; detected = null } })
                Text("允许该站点使用 HTTP 明文传输", style = MaterialTheme.typography.bodyMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = {
                    if (input.trim().startsWith("http://", true) && !http) confirmHttp = true else check()
                }, enabled = !checking) { if (checking) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.WifiFind, null); Spacer(Modifier.width(6.dp)); Text("检测连接") }
                TextButton(onClick = { input = ""; http = false; detected = SiteConfig(); problem = "" }) { Text("使用官方地址") }
            }
            detected?.let {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("连接成功 · ${it.version.name} · ${it.host}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }
            if (problem.isNotBlank()) Text(problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Button(onClick = { scope.launch {
                try {
                    val target = if (input.isBlank()) SiteConfig() else detected ?: error("请先检测连接")
                    val sameSite = target.key == prefs.site.key
                    vm.changeSite(target)
                    if (sameSite) back()
                } catch (failure: Exception) { problem = failure.message.orEmpty() }
            } }, enabled = !checking && (input.isBlank() || detected != null), modifier = Modifier.fillMaxWidth()) { Text("保存站点") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("应用偏好", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            AppDropdown("外观", prefs.theme, listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色"), { scope.launch { vm.app.store.setTheme(it) } })
            AppDropdown("默认复制格式", prefs.linkFormat, listOf("direct" to "图片直链", "markdown" to "Markdown", "html" to "HTML", "bbcode" to "BBCode"), { scope.launch { vm.app.store.setLinkFormat(it) } })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("仅不计费网络上传"); Text("受网络条件限制时保留任务", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Switch(prefs.wifiOnly, { scope.launch { vm.app.store.setWifiOnly(it) } })
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text("萌心图床 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(
                    enabled = !checkingUpdate,
                    onClick = {
                        checkingUpdate = true
                        updateStatus = ""
                        scope.launch {
                            try {
                                availableUpdate = AppUpdateClient.check()
                                if (availableUpdate == null) updateStatus = "已是最新版本"
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                updateStatus = "检查更新失败，请重试"
                            } finally {
                                checkingUpdate = false
                            }
                        }
                    },
                ) { Text(if (checkingUpdate) "正在检查…" else "检查更新") }
                if (updateStatus.isNotEmpty()) {
                    Text(updateStatus, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text("当前站点：${prefs.site.rootUrl}\n接口：${prefs.site.version.name}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("HTTPS 站点需要有效证书。HTTP 确认不会关闭 HTTPS 证书校验。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirmHttp) AlertDialog(onDismissRequest = { confirmHttp = false }, title = { Text("允许 HTTP 连接？") },
        text = { Text("此站点未使用加密连接，登录信息、Token 和图片可能被网络中的其他人读取。只在你信任的网络和站点使用。") },
        confirmButton = { TextButton(onClick = { http = true; confirmHttp = false; detected = null }) { Text("允许此站点") } },
        dismissButton = { TextButton(onClick = { confirmHttp = false }) { Text("取消") } })
    availableUpdate?.let { update ->
        AlertDialog(
            onDismissRequest = { availableUpdate = null },
            title = { Text("发现新版本 ${update.versionName}") },
            confirmButton = {
                TextButton(onClick = {
                    availableUpdate = null
                    featureOpenUrl(context, update.releasePage, vm)
                }) { Text("前往下载") }
            },
            dismissButton = { TextButton(onClick = { availableUpdate = null }) { Text("稍后") } },
        )
    }
}

@Composable
private fun LoginDialog(vm: AppViewModel, dismiss: () -> Unit, navigate: (String) -> Unit) {
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val info by vm.info.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val config = info?.config?.obj("app") ?: JsonObject(emptyMap())
    val recoveryAllowed = config.bool("user_email_verify") || config.bool("user_phone_verify")
    val registrationAllowed = config.bool("enable_registration") && (config.bool("enable_email_register") || config.bool("enable_phone_register"))
    val context = LocalContext.current
    var tokenMode by rememberSaveable { mutableStateOf(false) }
    var identifier by rememberSaveable { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("email") }
    var visible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = { if (!busy) dismiss() }, icon = {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
            Icon(Icons.Outlined.Lock, null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }, title = { Text("登录图床") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(prefs.site.rootUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!tokenMode, { tokenMode = false; secret = "" }, label = { Text("账号密码") })
                FilterChip(tokenMode, { tokenMode = true; secret = "" }, label = { Text("访问令牌") })
            }
            if (!tokenMode) {
                if (prefs.site.version == ApiVersion.V2) {
                    val configured = info?.config?.obj("site")?.arr("user_login_types")?.map { it.asString() }.orEmpty()
                    val options = (configured.ifEmpty { listOf("email", "username") }).map { it to when (it) { "email" -> "邮箱"; "phone" -> "手机号"; else -> "用户名" } }
                    AppDropdown("登录方式", type, options, { type = it })
                }
                OutlinedTextField(identifier, { identifier = it }, label = { Text(if (prefs.site.version == ApiVersion.V1 || type == "email") "邮箱" else if (type == "phone") "手机号" else "用户名") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
            OutlinedTextField(secret, { secret = it }, label = { Text(if (tokenMode) "个人访问令牌" else "密码") },
                visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { IconButton(onClick = { visible = !visible }) { Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, "显示或隐藏") } },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            if (tokenMode) Text("在站点创建个人 Token 后粘贴。App 会按令牌权限开放功能。", style = MaterialTheme.typography.bodySmall)
            if (failure.isNotBlank()) Text(failure, color = MaterialTheme.colorScheme.error)
            if (tokenMode && config.arr("socialites").isNotEmpty()) TextButton(onClick = {
                featureOpenUrl(context, "${prefs.site.rootUrl}/login", vm)
            }) { Text("在浏览器中授权登录") }
            if (prefs.site.version == ApiVersion.V2 && (registrationAllowed || recoveryAllowed)) Row {
                if (registrationAllowed) TextButton(onClick = { dismiss(); navigate("register") }) { Text("注册账号") }
                if (recoveryAllowed) TextButton(onClick = { dismiss(); navigate("forgot") }) { Text("找回密码") }
            }
        }
    }, confirmButton = { Button(onClick = {
        busy = true; failure = ""
        scope.launch {
            try {
                if (tokenMode) vm.loginToken(secret) else vm.login(identifier, secret, if (prefs.site.version == ApiVersion.V1) "email" else type)
                secret = ""; dismiss()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Throwable) { failure = error.message ?: "登录失败" }
            finally { busy = false }
        }
    }, enabled = !busy && secret.isNotBlank() && (tokenMode || identifier.isNotBlank())) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("登录")
    } }, dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("取消") } })
}

@Composable
fun AppDropdown(label: String, value: String, options: List<Pair<String, String>>, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedCard(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(14.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(options.firstOrNull { it.first == value }?.second ?: "请选择", style = MaterialTheme.typography.bodyLarge)
                }
                Icon(Icons.Outlined.ExpandMore, null)
            }
        }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { (key, title) -> DropdownMenuItem(text = { Text(title) }, onClick = { select(key); expanded = false }) }
            if (options.isEmpty()) DropdownMenuItem(text = { Text("暂无可用选项") }, onClick = { expanded = false }, enabled = false)
        }
    }
}

fun appBytes(value: Long): String = when {
    value >= 1024 * 1024 * 1024 -> "%.1f GB".format(value / (1024.0 * 1024 * 1024))
    value >= 1024 * 1024 -> "%.1f MB".format(value / (1024.0 * 1024))
    value >= 1024 -> "%.0f KB".format(value / 1024.0)
    else -> "$value B"
}

private fun uploadState(state: String): String = when (state) {
    "QUEUED" -> "等待上传"; "RUNNING" -> "正在上传"; "PAUSED" -> "已暂停"; "SUCCESS" -> "上传成功"
    "FAILED" -> "上传失败"; "CANCELLED" -> "已取消"; "UNCERTAIN" -> "结果待确认"; else -> state
}

fun makeLink(url: String, name: String, format: String): String = when (format) {
    "markdown" -> "![${name.replace("]", "\\]")}]($url)"
    "html" -> "<img src=\"${url.replace("&", "&amp;").replace("\"", "&quot;")}\" alt=\"${name.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")}\" />"
    "bbcode" -> "[img]$url[/img]"
    else -> url
}

fun copyAppText(context: Context, text: String, vm: AppViewModel) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("图片链接", text))
    vm.message("已复制")
}

private object ContextCompatCompat {
    fun notificationMissing(context: Context): Boolean = androidx.core.content.ContextCompat.checkSelfPermission(context,
        Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
}
