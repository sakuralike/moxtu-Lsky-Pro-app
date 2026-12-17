package sbs.moxtu.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.serialization.json.*
import sbs.moxtu.app.data.*

@Composable
internal fun FeatureShares(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    var page by remember { mutableIntStateOf(1) }
    var search by remember { mutableStateOf("") }
    var applied by remember { mutableStateOf("") }
    val load = featureLoad(vm, "/user/shares", mapOf("page" to page.toString(), "per_page" to "20", "q" to "$applied sort:latest".trim()))
    val rows = load.data.featureRows()
    FeaturePage("我的分享", onBack, { TextButton(onClick = { navigate("share-new") }, enabled = vm.can("user:share:write")) { Text("创建") } }) {
        item { FeatureField(search, { search = it }, "搜索分享内容或标识"); TextButton(onClick = { applied = search; page = 1; load.reload() }) { Text("搜索") } }
        featureLoadState(load, rows.isEmpty())
        items(rows, key = { it.str("id") }) { row ->
            OutlinedCard(onClick = { navigate("share:${row.str("id")}") }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(row.str("content").ifBlank { if (row.str("type") == "album") "相册分享" else "图片分享" }, style = MaterialTheme.typography.titleMedium)
                    Text("${row.int("view_count")} 次浏览 · ${row.int("like_count")} 次喜欢", style = MaterialTheme.typography.bodySmall)
                    Text("到期：${featureDate(row.str("expired_at"))}")
                    if (row.str("password").isNotBlank()) Text("已设置访问密码", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        item { FeaturePager(page, load.data.featureHasNext(page, rows.size), load.loading) { page = it } }
    }
}

@Composable
internal fun FeatureShareEditor(vm: AppViewModel, id: String?, onBack: () -> Unit, navigate: (String) -> Unit) {
    val detail = if (id != null) featureLoad(vm, "/user/shares/${featurePath(id)}") else null
    var type by remember { mutableStateOf("photo") }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var content by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var expiry by remember { mutableStateOf("") }
    var forever by remember { mutableStateOf(true) }
    var picker by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var created by remember { mutableStateOf<JsonObject?>(null) }
    val action = rememberFeatureAction(vm)
    val context = LocalContext.current
    val prefs by vm.prefs.collectAsState()
    val data = created ?: detail?.data.asObject()
    LaunchedEffect(detail?.data) {
        detail?.data?.asObject()?.let { row ->
            type = row.str("type", "photo"); content = row.str("content"); expiry = row.str("expired_at"); forever = expiry.isBlank()
        }
    }
    FeaturePage(if (id == null) "创建分享" else "分享详情", onBack) {
        if (detail != null) featureLoadState(detail)
        if (id == null && created == null) item {
            FeatureChoices(listOf("photo" to "分享图片", "album" to "分享相册"), type) { type = it; selected = emptySet() }
            OutlinedButton(onClick = { picker = true }) { Text("选择${if (type == "album") "相册" else "图片"} · 已选 ${selected.size}") }
        }
        if (created != null) item { Text("分享已创建", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary) }
        if (data.str("slug").isNotBlank()) item {
            SelectionContainer { Text("分享标识：${data.str("slug")}", style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = { navigate("public-share:${data.str("slug")}") }) { Text("在应用中查看分享") }
            val returnedUrl = data.str("url").ifBlank { data.str("share_url") }
            if (returnedUrl.isNotBlank()) {
                TextButton(onClick = { featureCopy(context, returnedUrl); vm.message("分享地址已复制") }) { Text("复制分享地址") }
                TextButton(onClick = { featureOpenUrl(context, returnedUrl, vm) }) { Text("打开分享") }
            } else TextButton(onClick = { featureCopy(context, data.str("slug")); vm.message("分享标识已复制") }) { Text("复制分享标识") }
        }
        if (created == null) {
            item { FeatureField(content, { content = it }, "分享说明（最多两千字）", multiline = true) }
            item {
                FeatureField(password, { password = it }, if (id == null) "访问密码，可留空" else "新访问密码，留空保持不变", secret = true)
                if (id != null && data.str("password").isNotBlank()) Text("已设置密码。当前 API 不支持直接清除；需要无密码分享时请重新创建。", style = MaterialTheme.typography.bodySmall)
            }
            item { FeatureToggle("永不过期", forever) { forever = it }; if (!forever) { FeatureField(expiry, { expiry = it }, "到期时间（yyyy-MM-dd HH:mm:ss）"); Text("到期时间需晚于当前时间，且在一年以内。", style = MaterialTheme.typography.bodySmall) } }
            item {
                Button(onClick = {
                    action.run(if (id == null) "分享已创建" else "分享已保存", { detail?.reload() }) {
                        require(content.length <= 2000) { "分享说明最多两千字" }
                        require(forever || expiry.isNotBlank()) { "请填写到期时间" }
                        val body = buildJsonObject {
                            if (id == null) { require(selected.isNotEmpty()) { "请选择要分享的内容" }; put("type", type); put("ids", featureIdArray(selected)) }
                            put("content", content.trim()); put("expired_at", if (forever) JsonNull else JsonPrimitive(expiry.trim()))
                            if (password.isNotBlank() || id == null) put("password", password)
                        }
                        val result = vm.request(if (id == null) "POST" else "PUT", if (id == null) "/user/shares" else "/user/shares/${featurePath(id)}", body = body)
                        if (id == null) created = result.asObject()
                        password = ""
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy && vm.can("user:share:write") && (id == null || detail?.data != null)) { Text(if (id == null) "创建分享" else "保存修改") }
                if (!vm.can("user:share:write")) Text("当前令牌仅能查看分享，未获修改权限。", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (id != null) item { OutlinedButton(onClick = { deleting = true }, enabled = !action.busy && vm.can("user:share:write")) { Text("删除分享", color = MaterialTheme.colorScheme.error) } }
        item {
            TextButton(onClick = { featureOpenUrl(context, prefs.site.rootUrl, vm) }) { Text("在浏览器中打开站点") }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    if (picker) FeatureResourcePicker(vm, type, selected, if (type == "album") 1 else 100, { picker = false }) { selected = it; picker = false }
    if (deleting) FeatureConfirm("删除分享？", "分享链接将失效，原图片和相册不会删除。", { deleting = false }) {
        deleting = false
        action.run("分享已删除", onBack) { vm.request("DELETE", "/user/shares", body = featureIdArray(listOf(id!!))) }
    }
}

@Composable
internal fun FeatureSubscriptions(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    var type by remember { mutableStateOf(if (vm.can("user:group:read")) "groups" else "capacities") }
    var page by remember { mutableIntStateOf(1) }
    var deleting by remember { mutableStateOf<JsonObject?>(null) }
    val load = featureLoad(vm, "/user/$type", mapOf("page" to page.toString(), "per_page" to "20"))
    val rows = load.data.featureRows()
    val action = rememberFeatureAction(vm)
    FeaturePage("角色组与容量", onBack, { TextButton(onClick = { navigate("plans") }) { Text("购买套餐") } }) {
        item { FeatureChoices(buildList { if (vm.can("user:group:read")) add("groups" to "角色组"); if (vm.can("user:capacity:read")) add("capacities" to "储存容量") }, type) { type = it; page = 1 } }
        featureLoadState(load, rows.isEmpty())
        items(rows, key = { it.str("id") }) { row ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (type == "groups") row.obj("group").str("name", "角色组") else featureBytes((row.str("capacity").toDoubleOrNull() ?: 0.0) * 1024), style = MaterialTheme.typography.titleLarge)
                    if (type == "groups") {
                        Text(row.obj("group").str("intro"))
                        val options = row.obj("group").obj("options")
                        Text("单文件限制：${options.int("max_upload_size")} KB", style = MaterialTheme.typography.bodySmall)
                        Text("并发上传：${options.int("limit_concurrent_upload", 1)} · AI ${if (options.bool("ai_enabled")) "已开启" else "未开启"}", style = MaterialTheme.typography.bodySmall)
                    }
                    Text("生效：${if (row.str("started_at").isBlank()) "未指定" else featureDate(row.str("started_at"))}")
                    Text("到期：${featureDate(row.str("expired_at"))}")
                    Text("来源：${row.str("from")}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { deleting = row }, enabled = !action.busy && vm.can(if (type == "groups") "user:group:write" else "user:capacity:write")) { Text("删除此订阅", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        item { FeaturePager(page, load.data.featureHasNext(page, rows.size), load.loading) { page = it }; FeatureError(action.error) }
    }
    deleting?.let { row -> FeatureConfirm("删除订阅？", "该角色组或容量权益将失效，可能影响后续上传。此操作不能撤销。", { deleting = null }) {
        deleting = null
        action.run("订阅已删除", { load.reload(); vm.refresh() }) { vm.request("DELETE", "/user/$type/${featurePath(row.str("id"))}") }
    } }
}

@Composable
internal fun FeaturePlans(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    var page by remember { mutableIntStateOf(1) }
    val load = featureLoad(vm, "/plans", mapOf("page" to page.toString(), "per_page" to "20"), auth = false)
    val rows = load.data.featureRows()
    FeaturePage("套餐中心", onBack) {
        featureLoadState(load, rows.isEmpty())
        items(rows, key = { it.str("id") }) { row ->
            ElevatedCard(onClick = { navigate("plan:${row.str("id")}") }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (row.str("badge").isNotBlank()) Text(row.str("badge"), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    Text(row.str("name"), style = MaterialTheme.typography.titleLarge)
                    Text(row.str("intro"))
                    row.arr("features").forEach { Text(it.asString()) }
                    Text("查看价格与详情 →", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        item { FeaturePager(page, load.data.featureHasNext(page, rows.size), load.loading) { page = it } }
    }
}

@Composable
internal fun FeaturePlanDetail(vm: AppViewModel, id: String, onBack: () -> Unit, navigate: (String) -> Unit) {
    val load = featureLoad(vm, "/plans/${featurePath(id)}", auth = false)
    val plan = load.data.asObject()
    val session by vm.session.collectAsState()
    var price by remember { mutableStateOf("") }
    var coupon by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<JsonObject?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val action = rememberFeatureAction(vm)
    LaunchedEffect(load.data) { if (price.isBlank()) price = plan.arr("prices").firstOrNull().asObject().str("id") }
    val body = featureObject("price_id" to price.toLongOrNull(), "coupon_code" to coupon.trim().ifBlank { null })
    FeaturePage(plan.str("name", "套餐详情"), onBack) {
        featureLoadState(load)
        if (load.data != null) {
            item { Text(plan.str("intro")); plan.arr("features").forEach { Text(it.asString()) } }
            item { FeatureSection("选择价格方案") }
            items(plan.arr("prices").filterIsInstance<JsonObject>(), key = { it.str("id") }) { row ->
                OutlinedCard(onClick = { price = row.str("id"); preview = null }, modifier = Modifier.fillMaxWidth()) {
                    ListItem(headlineContent = { Text(row.str("name")) }, supportingContent = { Text("价格 ${row.str("price")} · 时长 ${row.int("duration") / 1440} 天") }, leadingContent = { RadioButton(selected = price == row.str("id"), onClick = { price = row.str("id"); preview = null }) })
                }
            }
            item {
                FeatureField(coupon, { coupon = it; preview = null }, "优惠券码，可留空")
                if (session == null) Button(onClick = { navigate("login") }, modifier = Modifier.fillMaxWidth()) { Text("登录后购买") }
                else if (!vm.can("user:order:write")) Text("当前令牌未授予创建订单权限，无法在应用中下单。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else {
                    OutlinedButton(onClick = { action.run(null) { require(price.isNotBlank()) { "请选择价格方案" }; preview = vm.request("POST", "/user/orders/preview", body = body).asObject() } }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy && price.isNotBlank()) { Text("预览应付金额") }
                    preview?.let { p ->
                        Text("应付金额：${p.str("amount")}", style = MaterialTheme.typography.titleLarge)
                        Text("优惠抵扣：${p.str("deduct_amount", "0")}")
                        Button(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy) { Text("确认创建订单") }
                    }
                }
                FeatureError(action.error)
                if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
    if (confirm) FeatureConfirm("确认创建订单？", "${plan.str("name")}\n应付金额：${preview?.str("amount").orEmpty()}\n最终金额以服务器订单为准。", { confirm = false }) {
        confirm = false
        action.run("订单已创建") {
            val result = vm.request("POST", "/user/orders", body = body).asObject()
            val trade = result.str("trade_no")
            require(trade.isNotBlank()) { "站点未返回订单号，请到订单列表确认" }
            navigate("order:$trade")
        }
    }
}

@Composable
internal fun FeatureOrders(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    var page by remember { mutableIntStateOf(1) }
    var status by remember { mutableStateOf("") }
    val query = if (status.isBlank()) "sort:latest" else "status:=:$status sort:latest"
    val load = featureLoad(vm, "/user/orders", mapOf("page" to page.toString(), "per_page" to "20", "q" to query))
    val rows = load.data.featureRows()
    FeaturePage("我的订单", onBack) {
        item { FeatureChoices(listOf("" to "全部", "unpaid" to "待支付", "paid" to "已支付", "cancelled" to "已取消"), status) { status = it; page = 1 } }
        featureLoadState(load, rows.isEmpty())
        items(rows, key = { it.str("trade_no") }) { row ->
            OutlinedCard(onClick = { navigate("order:${row.str("trade_no")}") }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(row.obj("snapshot").str("name", "套餐订单"), style = MaterialTheme.typography.titleMedium)
                    Text("${row.obj("product").str("name")} · 金额 ${row.str("amount")}")
                    Text(featureStatus(row.str("status")), color = MaterialTheme.colorScheme.primary)
                    Text(row.str("trade_no"), style = MaterialTheme.typography.bodySmall)
                    Text(featureDate(row.str("created_at")), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { FeaturePager(page, load.data.featureHasNext(page, rows.size), load.loading) { page = it } }
    }
}

@Composable
internal fun FeatureOrderDetail(vm: AppViewModel, trade: String, onBack: () -> Unit) {
    val load = featureLoad(vm, "/user/orders/${featurePath(trade)}")
    val row = load.data.asObject()
    val info by vm.info.collectAsState()
    val prefs by vm.prefs.collectAsState()
    val context = LocalContext.current
    val lifecycle = (context as? LifecycleOwner)?.lifecycle
    var pendingBrowser by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle, load) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME && pendingBrowser) { pendingBrowser = false; load.reload(); vm.refresh() } }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    val payments = info?.group?.arr("payments")?.filterIsInstance<JsonObject>().orEmpty()
    var paymentId by remember { mutableStateOf("") }
    var channel by remember { mutableStateOf("") }
    var method by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val payment = payments.firstOrNull { it.str("id") == paymentId }
    val channels = payment?.arr("channels")?.map { it.asString() }.orEmpty()
    val methods = payment?.arr("methods")?.map { it.asString() }?.filter { it in setOf("web", "h5") }.orEmpty()
    val action = rememberFeatureAction(vm)
    LaunchedEffect(payments) { if (paymentId.isBlank()) paymentId = payments.firstOrNull()?.str("id").orEmpty() }
    LaunchedEffect(paymentId) { channel = channels.firstOrNull().orEmpty(); method = methods.firstOrNull().orEmpty() }
    val webOrder = "${prefs.site.rootUrl.trimEnd('/')}/user/orders/${featurePath(trade)}"
    FeaturePage("订单详情", onBack, { TextButton(onClick = load::reload) { Text("刷新") } }) {
        featureLoadState(load)
        if (load.data != null) {
            item {
                Text(row.obj("snapshot").str("name", "套餐订单"), style = MaterialTheme.typography.headlineSmall)
                Text(row.obj("product").str("name"))
                SelectionContainer { Text("订单号：${row.str("trade_no", trade)}") }
                Text(featureStatus(row.str("status")), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge)
                Text("应付金额：${row.str("amount")}")
                Text("优惠抵扣：${row.str("deduct_amount", "0")}")
                Text("创建时间：${featureDate(row.str("created_at"))}")
                if (row.str("paid_at").isNotBlank()) Text("支付时间：${featureDate(row.str("paid_at"))}")
                row.obj("snapshot").arr("features").forEach { Text(it.asString()) }
            }
            if (row.str("status") == "unpaid") item {
                FeatureSection("选择支付方式")
                if (payments.isEmpty()) Text("当前角色组未配置支付驱动，请联系站点管理员或查看站点网页。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!vm.can("user:order:write")) Text("当前令牌未获支付或取消订单权限。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                FeatureChoices(payments.map { it.str("id") to it.str("name", it.str("platform")) }, paymentId) { paymentId = it }
                if (channels.isNotEmpty()) FeatureChoices(channels.map { it to it }, channel) { channel = it }
                if (methods.isNotEmpty()) FeatureChoices(methods.map { it to if (it == "h5") "手机网页" else "网页支付" }, method) { method = it }
                Button(onClick = {
                    action.run(null) {
                        require(payment != null && channel.isNotBlank() && method.isNotBlank()) { "此支付方式没有可用的网页渠道，请使用站点网页支付" }
                        val result = vm.request("POST", "/user/orders/${featurePath(trade)}/pay", body = featureObject("platform" to payment.str("platform"), "channel" to channel, "method" to method, "return_url" to webOrder, "cancel_url" to webOrder)).asObject()
                        val url = result.str("url")
                        if (url.isNotBlank()) { pendingBrowser = true; featureOpenUrl(context, url, vm) }
                        else { vm.message("该支付驱动未返回跳转地址，请在站点网页继续支付"); pendingBrowser = true; featureOpenUrl(context, webOrder, vm) }
                    }
                }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy && vm.can("user:order:write") && payment != null && method.isNotBlank()) { Text("在浏览器中支付") }
                Text("返回应用后会重新查询订单状态；浏览器显示成功不代表订单已到账。", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { pendingBrowser = true; featureOpenUrl(context, webOrder, vm) }) { Text("使用站点网页继续支付") }
                OutlinedButton(onClick = { confirmation = "cancel" }, enabled = !action.busy && vm.can("user:order:write")) { Text("取消订单") }
            }
            if (row.str("status") == "cancelled") item { OutlinedButton(onClick = { confirmation = "delete" }, enabled = !action.busy && vm.can("user:order:write")) { Text("删除订单", color = MaterialTheme.colorScheme.error) } }
        }
        item { FeatureError(action.error); if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth()) }
    }
    if (confirmation.isNotBlank()) FeatureConfirm(if (confirmation == "cancel") "取消订单？" else "删除订单？", if (confirmation == "cancel") "取消后将无法继续支付此订单。" else "此操作不能撤销。", { confirmation = "" }) {
        val operation = confirmation
        confirmation = ""
        action.run(if (operation == "cancel") "订单已取消" else "订单已删除", if (operation == "cancel") load::reload else onBack) {
            vm.request(if (operation == "cancel") "PUT" else "DELETE", "/user/orders/${featurePath(trade)}${if (operation == "cancel") "/cancel" else ""}")
        }
    }
}
