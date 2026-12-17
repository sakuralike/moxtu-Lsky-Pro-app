package sbs.moxtu.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.key as compositionKey
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import sbs.moxtu.app.data.*
import sbs.moxtu.app.createAppImageLoader
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val LocalFeatureSiteUrl = staticCompositionLocalOf { "" }
internal val LocalFeatureImageLoader = staticCompositionLocalOf<ImageLoader> { error("Feature image loader is not provided") }

@Composable
fun AccountScreen(vm: AppViewModel, navigate: (String) -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val info by vm.info.collectAsState()
    val loading by vm.loading.collectAsState()
    val context = LocalContext.current
    val profile = info?.profile ?: JsonObject(emptyMap())
    val appConfig = info?.config?.obj("app") ?: JsonObject(emptyMap())
    val registerAllowed = appConfig.bool("enable_registration") && (appConfig.bool("user_email_verify") && appConfig.bool("enable_email_register") || appConfig.bool("user_phone_verify") && appConfig.bool("enable_phone_register"))
    val recoveryAllowed = appConfig.bool("user_email_verify") || appConfig.bool("user_phone_verify")
    val isV2 = prefs.site.version == ApiVersion.V2
    var confirmLogout by remember { mutableStateOf(false) }
    val probeKey = taskProbeKey(prefs.site, session?.scope)
    var taskAvailable by remember(probeKey) { mutableStateOf(prefs.site.isOfficial) }
    LaunchedEffect(probeKey, info, loading) {
        taskAvailable = when {
            !isV2 || session == null -> false
            prefs.site.isOfficial -> true
            loading || info == null -> taskAvailable
            else -> vm.taskClient().isAvailable()
        }
    }
    LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("我的", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            if (prefs.site.isOfficial) "萌心图床 · 官方站点" else "第三方图床",
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            prefs.site.rootUrl,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (session == null) "登录你的图床" else profile.str("name", profile.str("username", "已登录")),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (session == null) {
                        Text("登录后管理图片、相册和个人空间。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = { navigate("login") }, modifier = Modifier.fillMaxWidth()) { Text("登录") }
                        if (isV2) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (registerAllowed) TextButton(onClick = { navigate("register") }) { Text("注册账号") }
                            if (recoveryAllowed) TextButton(onClick = { navigate("forgot") }) { Text("找回密码") }
                        }
                    } else {
                        Text(profile.str("email", profile.str("username")), style = MaterialTheme.typography.bodyMedium)
                        if (profile.containsKey("total_storage")) {
                            Text("已用 ${featureBytes((profile.str("used_storage").toDoubleOrNull() ?: 0.0) * 1024)} / ${featureBytes((profile.str("total_storage").toDoubleOrNull() ?: 0.0) * 1024)}")
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(
                                modifier = Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = MaterialTheme.shapes.medium,
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("${profile.int("photo_count")}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                    Text("张图片", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Surface(
                                modifier = Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = MaterialTheme.shapes.medium,
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("${profile.int("album_count")}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                    Text("个相册", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (isV2 && vm.can("user:profile:read")) TextButton(onClick = { navigate("profile") }) { Text("编辑个人资料") }
                    }
                }
            }
        }
        if (session != null && isV2) {
            item { FeatureSection("我的空间") }
            val accountEntries = buildList {
                if (taskAvailable) add("tasks" to "任务中心")
                if (vm.can("user:share:read")) add("shares" to "我的分享")
                if (vm.can("user:group:read") || vm.can("user:capacity:read")) add("subscriptions" to "角色组与容量")
                add("plans" to "套餐中心")
                if (vm.can("user:order:read")) add("orders" to "我的订单")
                if (vm.can("user:token:read")) add("tokens" to "访问令牌")
                if (vm.can("user:ticket:read")) add("tickets" to "服务工单")
                if (vm.can("user:photo:read") && vm.can("user:photo:write") && info?.group?.obj("group")?.obj("options")?.bool("ai_enabled") == true) add("ai" to "AI 图片处理")
                if (vm.can("user:profile:read") && vm.can("user:profile:write")) add("settings-user" to "站点个人设置")
            }
            items(accountEntries) { (key, title) -> FeatureNavigationRow(title) { navigate(key) } }
        }
        if (isV2) {
            item { FeatureSection("站点服务") }
            items(listOf("announcements" to "站内公告", "pages" to "站点页面", "feedback" to "反馈与建议")) { (key, title) ->
                FeatureNavigationRow(title) { navigate(key) }
            }
        } else {
            item {
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("当前连接 API v1", style = MaterialTheme.typography.titleMedium)
                        Text("此版本仅开放基础图床接口，更多账号服务请前往站点。")
                        TextButton(onClick = { featureOpenUrl(context, prefs.site.rootUrl, vm) }) { Text("打开站点") }
                    }
                }
            }
        }
        item { FeatureSection("应用") }
        item { FeatureNavigationRow("站点与应用设置") { navigate("settings") } }
        if (session != null) item { OutlinedButton(onClick = { confirmLogout = true }, modifier = Modifier.fillMaxWidth()) { Text("退出当前账号") } }
    }
    if (confirmLogout) FeatureConfirm("退出当前账号？", "本地登录信息将被移除，已入队任务不会改投其他站点。", { confirmLogout = false }) {
        vm.logout()
        confirmLogout = false
    }
}

@Composable
fun FeatureScreen(key: String, vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val context = LocalContext.current
    val imageLoader = remember(context, prefs.site.allowHttp) { createAppImageLoader(context, prefs.site.allowHttp) }
    CompositionLocalProvider(
        LocalFeatureSiteUrl provides prefs.site.rootUrl,
        LocalFeatureImageLoader provides imageLoader,
    ) { FeatureRouteScreen(key, vm, onBack, navigate) }
}

@Composable
private fun FeatureRouteScreen(key: String, vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val info by vm.info.collectAsState()
    val loading by vm.loading.collectAsState()
    val siteError by vm.error.collectAsState()
    val isPublicFeature = key.substringBefore(':') in setOf("register", "forgot", "plans", "plan", "announcements", "notice", "pages", "page", "feedback")
    val context = LocalContext.current
    if (prefs.site.version == ApiVersion.V1) {
        FeaturePage("站点服务", onBack) {
            item {
                Text("此站点使用 API v1，未提供该项原生接口。")
                Spacer(Modifier.height(12.dp))
                Button(onClick = { featureOpenUrl(context, prefs.site.rootUrl, vm) }) { Text("在浏览器中打开站点") }
            }
        }
        return
    }
    if (!isPublicFeature && session == null) {
        FeaturePage("需要登录", onBack) {
            item {
                Text("请先登录当前站点后继续。")
                Button(onClick = { navigate("login") }) { Text("登录") }
            }
        }
        return
    }
    val isTaskFeature = key.substringBefore(':') in setOf("tasks", "task")
    if (isTaskFeature && prefs.site.version != ApiVersion.V2) {
        FeaturePage("任务中心", onBack) {
            item { Text("任务中心仅支持 API v2 站点。") }
        }
        return
    }
    val requiredRead = when (key.substringBefore(':')) {
        "profile" -> "user:profile:read"
        "settings-user" -> "user:profile:write"
        "tokens" -> "user:token:read"
        "shares", "share" -> "user:share:read"
        "share-new" -> "user:share:write"
        "orders", "order" -> "user:order:read"
        "tickets", "ticket" -> "user:ticket:read"
        "ticket-new" -> "user:ticket:write"
        "ai", "ai-task" -> "user:photo:write"
        else -> null
    }
    val hasPermission = (requiredRead == null || vm.can(requiredRead)) && (key != "settings-user" || vm.can("user:profile:read"))
    val hasSubscriptionPermission = key != "subscriptions" || vm.can("user:group:read") || vm.can("user:capacity:read")
    if (!isPublicFeature && !isTaskFeature && (info == null || !hasPermission || !hasSubscriptionPermission)) {
        FeaturePage("站点权限", onBack) {
            item {
                Text(prefs.site.rootUrl, style = MaterialTheme.typography.bodySmall)
                if (info == null || loading) { if (loading) LinearProgressIndicator(Modifier.fillMaxWidth()); Text(if (loading) "正在获取站点账号权限…" else "尚未取得站点账号权限，请重新连接。"); FeatureError(siteError); TextButton(onClick = vm::refresh) { Text("重新连接") } }
                else Text("当前访问令牌未获此项权限，请在站点重新创建包含所需权限的令牌。", color = MaterialTheme.colorScheme.error)
            }
        }
        return
    }
    if (key.substringBefore(':') in setOf("ai", "ai-task") && (!vm.can("user:photo:read") || info?.group?.obj("group")?.obj("options")?.bool("ai_enabled") != true)) {
        FeaturePage("AI 图片处理", onBack) { item { Text(if (!vm.can("user:photo:read")) "当前令牌未获图片读取权限。" else "当前角色组未开启 AI 图片处理。") } }
        return
    }
    compositionKey(key, prefs.site.key, session?.scope) {
        when {
            key == "tasks" -> FeatureTasks(vm, onBack)
            key.startsWith("task:") -> FeatureTaskDetail(vm, key.substringAfter(':').toLongOrNull(), onBack)
            key == "profile" -> FeatureProfile(vm, onBack)
            key == "register" -> FeatureRegistration(vm, onBack, navigate)
            key == "forgot" -> FeatureForgot(vm, onBack)
            key == "settings-user" -> FeatureUserSettings(vm, onBack)
            key == "tokens" -> FeatureTokens(vm, onBack)
            key == "shares" -> FeatureShares(vm, onBack, navigate)
            key.startsWith("share:") -> FeatureShareEditor(vm, key.substringAfter(':'), onBack, navigate)
            key == "share-new" -> FeatureShareEditor(vm, null, onBack, navigate)
            key == "subscriptions" -> FeatureSubscriptions(vm, onBack, navigate)
            key == "plans" -> FeaturePlans(vm, onBack, navigate)
            key.startsWith("plan:") -> FeaturePlanDetail(vm, key.substringAfter(':'), onBack, navigate)
            key == "orders" -> FeatureOrders(vm, onBack, navigate)
            key.startsWith("order:") -> FeatureOrderDetail(vm, key.substringAfter(':'), onBack)
            key == "tickets" -> FeatureTickets(vm, onBack, navigate)
            key == "ticket-new" -> FeatureTicketCreate(vm, onBack, navigate)
            key.startsWith("ticket:") -> FeatureTicketDetail(vm, key.substringAfter(':'), onBack)
            key == "ai" -> FeatureAi(vm, onBack, navigate)
            key.startsWith("ai-task:") -> FeatureAiTask(vm, key.substringAfter(':'), onBack)
            key == "announcements" -> FeatureContentList(vm, false, onBack, navigate)
            key == "pages" -> FeatureContentList(vm, true, onBack, navigate)
            key.startsWith("notice:") -> FeatureContentDetail(vm, false, key.substringAfter(':'), onBack)
            key.startsWith("page:") -> FeatureContentDetail(vm, true, key.substringAfter(':'), onBack)
            key == "feedback" -> FeatureFeedback(vm, onBack)
            else -> FeaturePage("站点服务", onBack) { item { Text("未找到该页面，请返回重试。") } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeaturePage(title: String, onBack: () -> Unit, action: (@Composable () -> Unit)? = null, content: LazyListScope.() -> Unit) {
    val siteUrl = LocalFeatureSiteUrl.current
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                actions = { action?.invoke() },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (siteUrl.isNotBlank()) item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        siteUrl,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            content()
        }
    }
}

@Composable
internal fun FeatureSection(title: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Surface(
            modifier = Modifier.width(4.dp).height(20.dp),
            color = MaterialTheme.colorScheme.primary,
            shape = MaterialTheme.shapes.extraSmall,
        ) {}
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun FeatureNavigationRow(title: String, subtitle: String = "", onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun FeatureField(value: String, change: (String) -> Unit, label: String, secret: Boolean = false, multiline: Boolean = false, number: Boolean = false, enabled: Boolean = true) {
    OutlinedTextField(
        value = value,
        onValueChange = change,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = !multiline,
        minLines = if (multiline) 3 else 1,
        shape = MaterialTheme.shapes.medium,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = when { secret -> KeyboardType.Password; number -> KeyboardType.Number; else -> KeyboardType.Text }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
            focusedLabelColor = MaterialTheme.colorScheme.primary,
            cursorColor = MaterialTheme.colorScheme.primary,
        ),
    )
}

@Composable
internal fun FeatureToggle(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        ListItem(
            headlineContent = { Text(label) },
            trailingContent = { Switch(checked = value, onCheckedChange = change) },
            modifier = Modifier.clickable { change(!value) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeatureChoices(options: List<Pair<String, String>>, value: String, change: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { (id, label) -> FilterChip(selected = value == id, onClick = { change(id) }, label = { Text(label) }) }
    }
}

@Composable
internal fun FeatureError(message: String?) {
    if (!message.isNullOrBlank()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.errorContainer,
            shape = MaterialTheme.shapes.small,
        ) {
            Text(
                message,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
internal fun FeatureConfirm(title: String, text: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(text) }, confirmButton = { TextButton(onClick = confirm) { Text("确认") } }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

internal class FeatureAction(private val vm: AppViewModel, private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    fun run(success: String? = "操作成功", after: () -> Unit = {}, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                block()
                success?.let(vm::message)
                after()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = featureFailureMessage(e); vm.message(error.orEmpty()) }
            finally { busy = false }
        }
    }
}

@Composable
internal fun rememberFeatureAction(vm: AppViewModel): FeatureAction {
    val scope = rememberCoroutineScope()
    return remember(vm, scope) { FeatureAction(vm, scope) }
}

internal class FeatureLoad {
    var data by mutableStateOf<JsonElement?>(null)
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)
    fun reload() { revision++ }
}

@Composable
internal fun featureLoad(vm: AppViewModel, path: String, query: Map<String, String> = emptyMap(), auth: Boolean = true, headers: Map<String, String> = emptyMap()): FeatureLoad {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val state = remember(vm, path, query, headers, prefs.site.key, session?.scope) { FeatureLoad() }
    LaunchedEffect(state, state.revision) {
        state.loading = true
        state.error = null
        try { state.data = vm.request("GET", path, query, auth = auth, headers = headers) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { state.error = featureFailureMessage(e) }
        finally { state.loading = false }
    }
    return state
}

internal fun LazyListScope.featureLoadState(load: FeatureLoad, empty: Boolean = false) {
    if (load.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    load.error?.let { error -> item { FeatureError(error); TextButton(onClick = load::reload) { Text("重新加载") } } }
    if (!load.loading && load.error == null && empty) item { Text("暂无内容", color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

internal fun JsonElement?.featureRows(): List<JsonObject> = when (this) {
    is JsonArray -> filterIsInstance<JsonObject>()
    is JsonObject -> (get("data") as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList()
    else -> emptyList()
}

internal fun JsonElement?.featureHasNext(page: Int, count: Int): Boolean {
    val obj = this.asObject()
    val last = obj.int("last_page", obj.obj("meta").int("last_page"))
    return if (last > 0) page < last else count >= 20
}

@Composable
internal fun FeaturePager(page: Int, hasNext: Boolean, loading: Boolean, change: (Int) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            TextButton(onClick = { change(page - 1) }, enabled = page > 1 && !loading) { Text("上一页") }
            Text("第 $page 页", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { change(page + 1) }, enabled = hasNext && !loading) { Text("下一页") }
        }
    }
}

internal fun featureObject(vararg values: Pair<String, Any?>): JsonObject = buildJsonObject {
    values.forEach { (key, value) -> put(key, when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }) }
}

internal fun featureIdArray(ids: Collection<String>): JsonArray = JsonArray(ids.map { id -> id.toLongOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(id) })
internal fun featurePath(value: String): String = Uri.encode(value)
internal fun featureDate(value: String): String = if (value.isBlank()) "长期有效" else runCatching {
    OffsetDateTime.parse(value).atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA))
}.getOrElse { value.replace('T', ' ').removeSuffix("Z") }
internal fun featureBytes(value: Double): String = when {
    value >= 1073741824 -> String.format(Locale.CHINA, "%.2f GB", value / 1073741824)
    value >= 1048576 -> String.format(Locale.CHINA, "%.1f MB", value / 1048576)
    value >= 1024 -> String.format(Locale.CHINA, "%.1f KB", value / 1024)
    else -> "${value.toLong()} B"
}
internal fun featureStatus(value: String): String = mapOf("unpaid" to "待支付", "paid" to "已支付", "cancelled" to "已取消", "in_progress" to "处理中", "completed" to "已完成", "pending" to "等待处理", "processing" to "处理中", "failed" to "失败", "low" to "低", "medium" to "中", "high" to "高")[value] ?: value

internal fun featureFailureMessage(error: Exception): String = when ((error as? ApiException)?.statusCode) {
    401 -> "登录或会话验证失败（401），请重新登录后重试。${error.message.orEmpty()}"
    403 -> "当前账号、令牌权限或站点设置不允许此操作（403）。${error.message.orEmpty()}"
    else -> error.message ?: "请求失败，请重试"
}

internal fun featureImageUrl(value: String): String? = runCatching {
    Uri.parse(value).takeIf { it.scheme?.lowercase() in setOf("http", "https") && !it.host.isNullOrBlank() && it.userInfo.isNullOrEmpty() }?.toString()
}.getOrNull()

internal fun featureOpenUrl(context: Context, url: String, vm: AppViewModel) {
    val uri = runCatching { Uri.parse(url) }.getOrNull()
    val scheme = uri?.scheme?.lowercase()
    if (uri == null || scheme !in setOf("https", "http") || uri.host.isNullOrBlank() || !uri.userInfo.isNullOrEmpty()) {
        vm.message("站点未返回有效的网页地址")
        return
    }
    if (scheme == "http" && !vm.prefs.value.site.allowHttp) {
        vm.message("当前站点未允许 HTTP 网页")
        return
    }
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { vm.message("未找到可打开网页的浏览器") }
}

@Composable
internal fun FeatureResourcePicker(vm: AppViewModel, type: String, selected: Set<String>, limit: Int, dismiss: () -> Unit, confirm: (Set<String>) -> Unit) {
    var page by remember { mutableIntStateOf(1) }
    var choice by remember { mutableStateOf(selected) }
    val load = featureLoad(vm, if (type == "album") "/user/albums" else "/user/photos", mapOf("page" to page.toString(), "per_page" to "20"))
    val rows = load.data.featureRows()
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (type == "album") "选择相册" else "选择图片（最多 $limit 张）") }, text = {
        Column {
            if (load.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            FeatureError(load.error)
            if (load.error != null) TextButton(onClick = load::reload) { Text("重试") }
            LazyColumn(Modifier.heightIn(max = 350.dp)) {
                if (rows.isEmpty() && !load.loading && load.error == null) item { Text("暂无可选内容") }
                items(rows, key = { it.str("id") }) { row ->
                    val id = row.str("id")
                    ListItem(headlineContent = { Text(row.str("name", row.str("filename", "编号 $id"))) }, leadingContent = { Checkbox(checked = id in choice, onCheckedChange = { checked ->
                        choice = if (!checked) choice - id else if (limit == 1) setOf(id) else if (choice.size < limit) choice + id else choice
                    }) }, modifier = Modifier.clickable { choice = if (id in choice) choice - id else if (limit == 1) setOf(id) else if (choice.size < limit) choice + id else choice })
                }
            }
            FeaturePager(page, load.data.featureHasNext(page, rows.size), load.loading) { page = it }
            Text("已选择 ${choice.size} 项", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = { confirm(choice) }, enabled = choice.isNotEmpty()) { Text("确定") } }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}
