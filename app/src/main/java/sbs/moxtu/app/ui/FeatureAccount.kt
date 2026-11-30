package sbs.moxtu.app.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.os.PersistableBundle
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import sbs.moxtu.app.data.*

@Composable
internal fun FeatureProfile(vm: AppViewModel, onBack: () -> Unit) {
    val info by vm.info.collectAsState()
    val appConfig = info?.config?.obj("app") ?: JsonObject(emptyMap())
    val verificationTypes = buildList { if (appConfig.bool("user_email_verify")) add("email" to "邮箱"); if (appConfig.bool("user_phone_verify")) add("phone" to "手机") }
    val load = featureLoad(vm, "/user/profile")
    val profile = load.data.asObject()
    val fields = remember { mutableStateMapOf<String, String>() }
    val labels = listOf("name" to "昵称", "username" to "用户名", "tagline" to "个性签名", "bio" to "个人简介", "url" to "个人链接", "location" to "所在地", "company" to "公司", "company_title" to "职位", "interests" to "兴趣爱好（逗号分隔，最多六项）", "socials" to "社交账号链接（逗号分隔，最多六项）")
    val action = rememberFeatureAction(vm)
    LaunchedEffect(load.data) {
        if (load.data != null) labels.forEach { (key, _) -> fields[key] = if (key in setOf("interests", "socials")) profile.arr(key).joinToString(", ") { it.asString() } else profile.str(key) }
    }
    var identityType by remember { mutableStateOf("email") }
    LaunchedEffect(verificationTypes) { if (verificationTypes.none { it.first == identityType }) identityType = verificationTypes.firstOrNull()?.first.orEmpty() }
    var destination by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("cn") }
    var code by remember { mutableStateOf("") }
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var deleteBackground by remember { mutableStateOf(false) }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) action.run("头像已更新", { load.reload(); vm.refresh() }) { vm.uploadProfileFile("avatar", uri) }
    }
    val backgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) action.run("背景已更新", { load.reload(); vm.refresh() }) { vm.uploadProfileFile("background", uri) }
    }
    FeaturePage("个人资料", onBack) {
        featureLoadState(load)
        item {
            FeatureSection("头像与背景")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { avatarPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !action.busy && vm.can("user:profile:write")) { Text("更换头像") }
                OutlinedButton(onClick = { backgroundPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !action.busy && vm.can("user:profile:write")) { Text("更换背景") }
            }
            if (profile.str("background_url").isNotBlank()) TextButton(onClick = { deleteBackground = true }, enabled = !action.busy && vm.can("user:profile:write")) { Text("移除背景图片") }
        }
        item { FeatureSection("基本资料") }
        items(labels) { (key, label) -> FeatureField(fields[key].orEmpty(), { fields[key] = it }, label, multiline = key == "bio") }
        item {
            Text("服务端不支持通过空文字清除已有资料；留空的文字字段将保持原值。", style = MaterialTheme.typography.bodySmall)
            Button(onClick = {
                action.run("资料已保存", { load.reload(); vm.refresh() }) {
                    val body = buildJsonObject {
                        labels.forEach { (key, _) ->
                            val value = fields[key].orEmpty().trim()
                            if (key in setOf("interests", "socials")) {
                                val values = value.split(',', '，').map(String::trim).filter(String::isNotEmpty)
                                require(values.size <= 6) { "兴趣与社交账号各自最多六项" }
                                put(key, JsonArray(values.map(::JsonPrimitive)))
                            } else if (value.isNotBlank()) put(key, value)
                        }
                    }
                    vm.request("POST", "/user/profile", body = body)
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy && load.data != null && vm.can("user:profile:write")) { Text("保存个人资料") }
            if (!vm.can("user:profile:write")) Text("当前令牌仅能读取资料，未获修改权限。", style = MaterialTheme.typography.bodySmall)
        }
        item {
            HorizontalDivider()
            FeatureSection("邮箱与手机验证")
            Text("邮箱：${profile.str("email", "未绑定")} · ${if (profile.str("email_verified_at").isBlank()) "未验证" else "已验证"}")
            Text("手机：${profile.str("phone", "未绑定")} · ${if (profile.str("phone_verified_at").isBlank()) "未验证" else "已验证"}")
            FeatureChoices(verificationTypes, identityType) { identityType = it; destination = ""; code = "" }
            FeatureField(destination, { destination = it }, if (identityType == "email") "新邮箱或当前邮箱" else "新手机号或当前手机号")
            if (identityType == "phone") FeatureField(country, { country = it.lowercase() }, "国家/地区代码，如 cn")
            FeatureVerification(vm, identityType, destination, country, "bind")
            FeatureField(code, { code = it }, "收到的验证码")
            Button(onClick = {
                action.run("绑定与验证已完成", { load.reload(); vm.refresh(); code = "" }) {
                    require(destination.isNotBlank() && code.isNotBlank()) { "请填写账号与验证码" }
                    val path = if (identityType == "email") "/user/bind_email" else "/user/bind_phone"
                    val body = buildJsonObject { put(if (identityType == "email") "email" else "phone", destination.trim()); put("code", code.trim()); if (identityType == "phone") put("country_code", country.trim().lowercase()) }
                    vm.request("POST", path, body = body)
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy && verificationTypes.isNotEmpty() && vm.can("user:profile:write")) { Text("绑定并验证") }
            if (verificationTypes.isEmpty()) Text("站点未开启邮箱或手机验证。", style = MaterialTheme.typography.bodySmall)
        }
        item {
            HorizontalDivider()
            FeatureSection("修改密码")
            Text("此操作需要账号密码登录产生的有效会话，将先验证当前密码。", style = MaterialTheme.typography.bodySmall)
            FeatureField(currentPassword, { currentPassword = it }, "当前密码", secret = true)
            FeatureField(newPassword, { newPassword = it }, "新密码（至少八位）", secret = true)
            FeatureField(confirmation, { confirmation = it }, "再次输入新密码", secret = true)
            Button(onClick = {
                action.run("密码已修改", { currentPassword = ""; newPassword = ""; confirmation = "" }) {
                    require(currentPassword.isNotBlank()) { "请输入当前密码" }
                    require(newPassword.length >= 8 && newPassword == confirmation) { "新密码至少八位且两次输入一致" }
                    val allowed = info?.config?.obj("site")?.arr("user_login_types")?.map { it.asString() }.orEmpty().ifEmpty { listOf("email", "username", "phone") }
                    val loginType = listOf("email", "username", "phone").firstOrNull { it in allowed && profile.str(it).isNotBlank() }.orEmpty()
                    val identifier = profile.str(loginType)
                    require(identifier.isNotBlank()) { "当前账号缺少可用的登录标识，请通过站点网页修改" }
                    vm.request("POST", "/login", body = featureObject("login_type" to loginType, "username" to identifier, "password" to currentPassword, "remember" to false, "country_code" to profile.str("country_code", "cn")), auth = false)
                    vm.request("PUT", "/user/password", body = featureObject("current_password" to currentPassword, "password" to newPassword, "password_confirmation" to confirmation))
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy && load.data != null) { Text("验证并修改密码") }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    if (deleteBackground) FeatureConfirm("移除背景图片？", "此操作将恢复默认背景。", { deleteBackground = false }) {
        deleteBackground = false
        action.run("背景已移除", { load.reload(); vm.refresh() }) { vm.request("DELETE", "/user/background") }
    }
}

@Composable
internal fun FeatureVerification(vm: AppViewModel, channel: String, destination: String, country: String, event: String) {
    val info by vm.info.collectAsState()
    val appConfig = info?.config?.obj("app") ?: JsonObject(emptyMap())
    val enabled = appConfig.bool(if (channel == "phone") "user_phone_verify" else "user_email_verify")
    if (!enabled || event in setOf("bind", "verify") && !vm.can("user:profile:write")) {
        Text(if (!enabled) "站点未开启此验证渠道。" else "当前令牌缺少修改用户资料权限。", style = MaterialTheme.typography.bodySmall)
        return
    }
    val action = rememberFeatureAction(vm)
    var captcha by remember(channel, destination) { mutableStateOf<JsonObject?>(null) }
    var answer by remember(channel, destination) { mutableStateOf("") }
    val image = remember(captcha) {
        runCatching { val bytes = Base64.decode(captcha?.str("img").orEmpty().substringAfter(","), Base64.DEFAULT); BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { action.run(null) { captcha = vm.request("GET", "/captcha", auth = event in setOf("bind", "verify")).asObject(); answer = "" } }, enabled = !action.busy) { Text(if (captcha == null) "获取图形验证码" else "刷新图形验证码") }
        if (captcha != null) {
            if (image != null) Image(image, "算术验证码", Modifier.height(60.dp).fillMaxWidth()) else Text("图形验证码加载失败，请刷新")
            FeatureField(answer, { answer = it }, "图形验证码计算结果")
            OutlinedButton(onClick = {
                action.run("验证码已发送，请查收") {
                    require(destination.isNotBlank() && answer.isNotBlank()) { "请填写账号与图形验证码" }
                    val body = buildJsonObject {
                        put("event", event); put(if (channel == "phone") "phone" else "email", destination.trim())
                        put("captcha", answer.trim()); put("captcha_key", captcha?.str("key").orEmpty())
                        if (channel == "phone") put("country_code", country.trim().lowercase())
                    }
                    vm.request("POST", if (channel == "phone") "/sms/send" else "/mail/send", body = body, auth = event in setOf("bind", "verify"))
                    captcha = null
                    answer = ""
                }
            }, enabled = !action.busy && answer.isNotBlank() && destination.isNotBlank()) { Text(if (channel == "phone") "发送短信验证码" else "发送邮件验证码") }
        }
        FeatureError(action.error)
    }
}

@Composable
internal fun FeatureRegistration(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    val info by vm.info.collectAsState()
    val config = info?.config?.obj("app") ?: JsonObject(emptyMap())
    val types = buildList { if (config.bool("user_email_verify") && config.bool("enable_email_register")) add("email" to "邮箱注册"); if (config.bool("user_phone_verify") && config.bool("enable_phone_register")) add("phone" to "手机注册") }
    var type by remember { mutableStateOf("email") }
    var identifier by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("cn") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val action = rememberFeatureAction(vm)
    LaunchedEffect(types) { if (types.none { it.first == type }) type = types.firstOrNull()?.first.orEmpty() }
    if (!config.bool("enable_registration") || types.isEmpty()) {
        FeaturePage("注册账号", onBack) { item { Text(if (info == null) "尚未取得站点配置，请先连接站点。" else "此站点当前未开启可用的注册渠道。"); TextButton(onClick = vm::refresh) { Text("刷新站点配置") } } }
        return
    }
    FeaturePage("注册账号", onBack) {
        item {
            FeatureChoices(types, type) { type = it; identifier = ""; code = "" }
            FeatureField(identifier, { identifier = it }, if (type == "email") "邮箱" else "手机号")
            if (type == "phone") FeatureField(country, { country = it.lowercase() }, "国家/地区代码，如 cn")
            FeatureField(username, { username = it }, "用户名（字母、数字、短横线或下划线）")
            FeatureField(name, { name = it }, "昵称")
            FeatureField(password, { password = it }, "密码（至少八位）", secret = true)
            FeatureField(confirmation, { confirmation = it }, "确认密码", secret = true)
            val needsCode = config.bool(if (type == "phone") "user_phone_register_verify" else "user_email_register_verify")
            if (needsCode) {
                FeatureVerification(vm, type, identifier, country, "register")
                FeatureField(code, { code = it }, "注册验证码")
            }
            Spacer(Modifier.height(12.dp))
            Button(onClick = {
                action.run("注册成功，请登录", { onBack(); navigate("login") }) {
                    require(identifier.isNotBlank() && name.isNotBlank() && username.isNotBlank()) { "请填写注册信息" }
                    require(username.matches(Regex("[A-Za-z0-9_-]+"))) { "用户名只能包含字母、数字、短横线和下划线" }
                    require(password.length >= 8 && password == confirmation) { "密码至少八位且两次输入一致" }
                    require(!needsCode || code.isNotBlank()) { "请输入注册验证码" }
                    val body = buildJsonObject {
                        put(if (type == "email") "email" else "phone", identifier.trim()); put("username", username.trim()); put("name", name.trim())
                        put("password", password); put("password_confirmation", confirmation)
                        if (code.isNotBlank()) put("code", code.trim())
                        if (type == "phone") put("country_code", country.trim().lowercase())
                    }
                    vm.request("POST", "/register", body = body, auth = false)
                    password = ""; confirmation = ""
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy) { Text("注册账号") }
            TextButton(onClick = { navigate("login") }) { Text("已有账号，去登录") }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun FeatureForgot(vm: AppViewModel, onBack: () -> Unit) {
    val info by vm.info.collectAsState()
    val config = info?.config?.obj("app") ?: JsonObject(emptyMap())
    val types = buildList { if (config.bool("user_email_verify")) add("email" to "邮箱找回"); if (config.bool("user_phone_verify")) add("phone" to "手机找回") }
    var type by remember { mutableStateOf("email") }
    var identifier by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("cn") }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val action = rememberFeatureAction(vm)
    LaunchedEffect(types) { if (types.none { it.first == type }) type = types.firstOrNull()?.first.orEmpty() }
    if (types.isEmpty()) {
        FeaturePage("找回密码", onBack) { item { Text(if (info == null) "尚未取得站点配置，请先连接站点。" else "此站点未开启邮箱或手机密码找回。"); TextButton(onClick = vm::refresh) { Text("刷新站点配置") } } }
        return
    }
    FeaturePage("找回密码", onBack) {
        item {
            FeatureChoices(types, type) { type = it; identifier = ""; code = "" }
            FeatureField(identifier, { identifier = it }, if (type == "email") "已注册邮箱" else "已注册手机号")
            if (type == "phone") FeatureField(country, { country = it.lowercase() }, "国家/地区代码，如 cn")
            FeatureVerification(vm, type, identifier, country, "forget_password")
            FeatureField(code, { code = it }, "收到的验证码")
            FeatureField(password, { password = it }, "新密码（至少八位）", secret = true)
            FeatureField(confirmation, { confirmation = it }, "确认新密码", secret = true)
            Button(onClick = {
                action.run("密码已重置，请重新登录", onBack) {
                    require(identifier.isNotBlank() && code.isNotBlank()) { "请输入账号与验证码" }
                    require(password.length >= 8 && password == confirmation) { "新密码至少八位且两次输入一致" }
                    val body = buildJsonObject {
                        put(if (type == "email") "email" else "phone", identifier.trim()); put("code", code.trim())
                        put("password", password); put("password_confirmation", confirmation)
                        if (type == "phone") put("country_code", country.trim().lowercase())
                    }
                    vm.request("POST", if (type == "email") "/mail/reset_password" else "/sms/reset_password", body = body, auth = false)
                    password = ""; confirmation = ""
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy) { Text("重置密码") }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun FeatureUserSettings(vm: AppViewModel, onBack: () -> Unit) {
    val profile = featureLoad(vm, "/user/profile")
    val info by vm.info.collectAsState()
    val toggles = remember { mutableStateMapOf<String, Boolean>() }
    val toggleLabels = listOf("show_original_photos" to "图库显示原图", "encode_copied_url" to "复制链接时编码 URL", "auto_upload_after_select" to "网页选择图片后自动上传", "default_public_upload" to "默认公开上传", "ai_auto_tags" to "自动生成标签", "ai_auto_description" to "自动生成描述")
    var language by remember { mutableStateOf("zh-CN") }
    var buttonAction by remember { mutableStateOf("select_files") }
    var storage by remember { mutableStateOf("") }
    var tagsDriver by remember { mutableStateOf("") }
    var descriptionDriver by remember { mutableStateOf("") }
    val aiEnabled = info?.group?.obj("group")?.obj("options")?.bool("ai_enabled") == true && vm.can("user:photo:write")
    val drivers = if (aiEnabled) featureLoad(vm, "/user/ai/drivers") else null
    val action = rememberFeatureAction(vm)
    LaunchedEffect(profile.data) {
        if (profile.data != null) {
            val options = profile.data.asObject().obj("options")
            toggleLabels.forEach { (key, _) -> toggles[key] = options.bool(key, key == "encode_copied_url") }
            language = options.str("language", "zh-CN"); buttonAction = options.str("upload_button_action", "select_files")
            storage = options.str("default_storage_id"); tagsDriver = options.str("ai_auto_tags_driver_id"); descriptionDriver = options.str("ai_auto_description_driver_id")
        }
    }
    FeaturePage("站点个人设置", onBack) {
        featureLoadState(profile)
        item { Text("这些设置保存在当前图床账号，应用自身的主题与网络设置请到“站点与应用设置”。", style = MaterialTheme.typography.bodySmall) }
        item { FeatureSection("基础设置") }
        item { FeatureField(language, { language = it }, "站点界面语言") }
        item { FeatureSection("上传偏好") }
        items(toggleLabels.filter { aiEnabled || !it.first.startsWith("ai_") }) { (key, label) -> FeatureToggle(label, toggles[key] ?: false) { toggles[key] = it } }
        item { FeatureSection("网页上传按钮"); FeatureChoices(listOf("select_files" to "选择文件", "open_queue" to "打开队列"), buttonAction) { buttonAction = it } }
        item {
            FeatureSection("默认储存")
            FeatureChoices(listOf("" to "跟随系统") + info?.storages.orEmpty().map { it.id to it.name }, storage) { storage = it }
        }
        item {
            FeatureSection("AI 默认驱动")
            val list = drivers?.data.featureRows()
            if (!aiEnabled) Text("当前角色组或令牌未开启 AI 配置能力。", style = MaterialTheme.typography.bodySmall)
            Text("生成标签", style = MaterialTheme.typography.labelLarge)
            FeatureChoices(listOf("" to "不指定") + list.filter { d -> d.arr("capabilities").any { it.asString() == "tagging" } }.map { it.str("id") to it.str("name") }, tagsDriver) { tagsDriver = it }
            Text("生成描述", style = MaterialTheme.typography.labelLarge)
            FeatureChoices(listOf("" to "不指定") + list.filter { d -> d.arr("capabilities").any { it.asString() == "description" } }.map { it.str("id") to it.str("name") }, descriptionDriver) { descriptionDriver = it }
            FeatureError(drivers?.error)
        }
        item {
            Button(onClick = {
                action.run("站点个人设置已保存", { profile.reload(); vm.refresh() }) {
                    vm.request("POST", "/user/setting", body = buildJsonObject {
                        put("language", language.trim()); put("upload_button_action", buttonAction)
                        toggleLabels.forEach { (key, _) -> put(key, toggles[key] ?: false) }
                        put("default_storage_id", storage.toLongOrNull()?.let(::JsonPrimitive) ?: JsonNull)
                        put("ai_auto_tags_driver_id", tagsDriver.toLongOrNull()?.let(::JsonPrimitive) ?: JsonNull)
                        put("ai_auto_description_driver_id", descriptionDriver.toLongOrNull()?.let(::JsonPrimitive) ?: JsonNull)
                    })
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy && profile.data != null) { Text("保存设置") }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun FeatureTokens(vm: AppViewModel, onBack: () -> Unit) {
    var page by remember { mutableIntStateOf(1) }
    var editing by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var expiry by remember { mutableStateOf("") }
    var abilities by remember { mutableStateOf(emptySet<String>()) }
    var newToken by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    val list = featureLoad(vm, "/user/tokens", mapOf("page" to page.toString(), "per_page" to "20"))
    val permissions = featureLoad(vm, "/token_permissions", auth = false)
    val rows = list.data.featureRows()
    val available = permissions.data.asObject().arr("permissions").filterIsInstance<JsonObject>()
    val action = rememberFeatureAction(vm)
    val context = LocalContext.current
    FeaturePage(if (editing) "创建访问令牌" else "访问令牌", onBack, action = { TextButton(onClick = { editing = !editing }, enabled = vm.can("user:token:write")) { Text(if (editing) "返回列表" else "创建") } }) {
        if (editing) {
            item { FeatureField(name, { name = it }, "令牌名称（最多四十字）"); FeatureField(expiry, { expiry = it }, "到期时间，可留空（yyyy-MM-dd HH:mm:ss）"); Text("明确勾选所需权限。未勾选时仅授予基础权限，不会创建全权限令牌。", style = MaterialTheme.typography.bodySmall) }
            featureLoadState(permissions)
            items(available, key = { it.str("value") }) { permission ->
                val value = permission.str("value")
                ListItem(headlineContent = { Text(permission.str("label", value)) }, supportingContent = { Text(permission.str("detail")) }, leadingContent = { Checkbox(checked = value in abilities, onCheckedChange = { checked -> abilities = if (checked) abilities + value else abilities - value }) }, modifier = Modifier.clickable { abilities = if (value in abilities) abilities - value else abilities + value })
            }
            item {
                Button(onClick = {
                    action.run("令牌已创建", { list.reload(); editing = false; name = ""; expiry = ""; abilities = emptySet() }) {
                        require(name.isNotBlank() && name.length <= 40) { "请输入不超过四十字的令牌名称" }
                        val result = vm.request("POST", "/user/tokens", body = featureObject("name" to name.trim(), "abilities" to JsonArray(abilities.map(::JsonPrimitive)), "expires_at" to expiry.trim().ifBlank { null })).asObject()
                        newToken = result.str("token")
                        require(newToken.isNotBlank()) { "站点未返回新令牌，请刷新列表确认" }
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy && permissions.data != null && vm.can("user:token:write")) { Text("创建令牌") }
            }
        } else {
            featureLoadState(list, rows.isEmpty())
            items(rows, key = { it.str("id") }) { row ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(row.str("name"), style = MaterialTheme.typography.titleMedium)
                        Text("到期：${featureDate(row.str("expires_at"))}")
                        Text("最近使用：${row.str("last_used_at").ifBlank { "尚未使用" }}", style = MaterialTheme.typography.bodySmall)
                        Text(row.arr("abilities").joinToString("、") { it.asString() }, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { deleting = row }, enabled = !action.busy && vm.can("user:token:write")) { Text("删除令牌", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            item { FeaturePager(page, list.data.featureHasNext(page, rows.size), list.loading) { page = it } }
        }
        item { FeatureError(action.error); if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth()) }
    }
    deleting?.let { row -> FeatureConfirm("删除访问令牌？", "使用“${row.str("name")}”的客户端将无法继续访问。", { deleting = null }) {
        deleting = null
        action.run("令牌已删除", list::reload) { vm.request("DELETE", "/user/tokens/${featurePath(row.str("id"))}") }
    } }
    if (newToken.isNotBlank()) AlertDialog(onDismissRequest = { newToken = "" }, title = { Text("请立即保存令牌") }, text = { Column { Text("明文只显示这一次。关闭后无法再次查看，请勿分享给他人。"); Spacer(Modifier.height(10.dp)); SelectionContainer { Text(newToken) } } }, confirmButton = { TextButton(onClick = { featureCopy(context, newToken, true); vm.message("令牌已复制") }) { Text("复制令牌") } }, dismissButton = { TextButton(onClick = { newToken = "" }) { Text("已保存并关闭") } })
}

internal fun featureCopy(context: Context, value: String, sensitive: Boolean = false) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(if (sensitive) "访问令牌" else "链接", value)
    if (sensitive && Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    clipboard.setPrimaryClip(clip)
}
