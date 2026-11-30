package sbs.moxtu.app.ui

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.View
import android.widget.TextView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import sbs.moxtu.app.data.*

@Composable
internal fun FeatureTickets(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    var page by remember { mutableIntStateOf(1) }
    var filter by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var applied by remember { mutableStateOf("") }
    val query = listOf(applied, if (filter.isNotBlank()) "status:=:$filter" else "", "sort:latest").filter(String::isNotBlank).joinToString(" ")
    val load = featureLoad(vm, "/user/tickets", mapOf("page" to page.toString(), "per_page" to "20", "q" to query))
    val rows = load.data.featureRows()
    FeaturePage("服务工单", onBack, { TextButton(onClick = { navigate("ticket-new") }, enabled = vm.can("user:ticket:write")) { Text("提交工单") } }) {
        item {
            FeatureChoices(listOf("" to "全部", "in_progress" to "处理中", "completed" to "已完成"), filter) { filter = it; page = 1 }
            FeatureField(search, { search = it }, "搜索标题或工单号")
            TextButton(onClick = { applied = search; page = 1; load.reload() }) { Text("搜索") }
        }
        featureLoadState(load, rows.isEmpty())
        items(rows, key = { it.str("issue_no") }) { row ->
            OutlinedCard(onClick = { navigate("ticket:${row.str("issue_no")}") }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(row.str("title"), style = MaterialTheme.typography.titleMedium)
                    Text("${featureStatus(row.str("status"))} · 优先级${featureStatus(row.str("level"))}", color = MaterialTheme.colorScheme.primary)
                    Text(row.str("issue_no"), style = MaterialTheme.typography.bodySmall)
                    Text(featureDate(row.str("created_at")), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { FeaturePager(page, load.data.featureHasNext(page, rows.size), load.loading) { page = it } }
    }
}

@Composable
internal fun FeatureTicketCreate(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    var title by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var level by remember { mutableStateOf("medium") }
    val action = rememberFeatureAction(vm)
    FeaturePage("提交工单", onBack) {
        item {
            FeatureField(title, { title = it }, "问题标题（最多两百字）")
            FeatureSection("优先级")
            FeatureChoices(listOf("low" to "低", "medium" to "中", "high" to "高"), level) { level = it }
            FeatureField(content, { content = it }, "问题描述（最多两千字）", multiline = true)
            Button(onClick = {
                action.run("工单已提交") {
                    require(title.isNotBlank() && title.length <= 200) { "请填写不超过两百字的标题" }
                    require(content.isNotBlank() && content.length <= 2000) { "请填写不超过两千字的问题描述" }
                    val result = vm.request("POST", "/user/tickets", body = featureObject("title" to title.trim(), "level" to level, "content" to content.trim())).asObject()
                    val issue = result.str("issue_no")
                    require(issue.isNotBlank()) { "站点未返回工单号，请到工单列表确认" }
                    title = ""; content = ""
                    navigate("ticket:$issue")
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy) { Text("提交工单") }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun FeatureTicketDetail(vm: AppViewModel, issue: String, onBack: () -> Unit) {
    val path = "/user/tickets/${featurePath(issue)}"
    val load = featureLoad(vm, path)
    var page by remember { mutableIntStateOf(1) }
    val replies = featureLoad(vm, "$path/replies", mapOf("page" to page.toString(), "per_page" to "20"))
    val row = load.data.asObject()
    val rows = replies.data.featureRows()
    var content by remember { mutableStateOf("") }
    var notify by remember { mutableStateOf(true) }
    var confirmation by remember { mutableStateOf("") }
    val action = rememberFeatureAction(vm)
    FeaturePage("工单详情", onBack, { TextButton(onClick = { load.reload(); replies.reload() }) { Text("刷新") } }) {
        featureLoadState(load)
        if (load.data != null) item {
            Text(row.str("title"), style = MaterialTheme.typography.headlineSmall)
            Text("$issue · ${featureStatus(row.str("status"))}", color = MaterialTheme.colorScheme.primary)
            Text("优先级：${featureStatus(row.str("level"))}")
        }
        featureLoadState(replies, rows.isEmpty())
        items(rows, key = { it.str("id") }) { reply ->
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(reply.obj("user").str("name", "用户"), style = MaterialTheme.typography.titleSmall)
                    FeatureRichText(reply.str("content"), vm)
                    Text(featureDate(reply.str("created_at")), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { FeaturePager(page, replies.data.featureHasNext(page, rows.size), replies.loading) { page = it } }
        if (row.str("status") != "completed" && load.data != null && vm.can("user:ticket:write")) item {
            FeatureField(content, { content = it }, "回复内容（最多两千字）", multiline = true)
            FeatureToggle("接收回复通知", notify) { notify = it }
            Button(onClick = {
                action.run("回复已发送", { replies.reload(); load.reload(); content = "" }) {
                    require(content.isNotBlank() && content.length <= 2000) { "请输入不超过两千字的回复" }
                    vm.request("POST", "$path/reply", body = featureObject("content" to content.trim(), "is_notify" to notify))
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy) { Text("发送回复") }
            OutlinedButton(onClick = { confirmation = "close" }, enabled = !action.busy) { Text("关闭工单") }
        }
        if (load.data != null && !vm.can("user:ticket:write")) item { Text("当前令牌仅能查看工单，未获回复、关闭或删除权限。", style = MaterialTheme.typography.bodySmall) }
        if (load.data != null) item { TextButton(onClick = { confirmation = "delete" }, enabled = !action.busy && vm.can("user:ticket:write")) { Text("删除工单", color = MaterialTheme.colorScheme.error) } }
        item { FeatureError(action.error); if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth()) }
    }
    if (confirmation.isNotBlank()) FeatureConfirm(if (confirmation == "close") "关闭工单？" else "删除工单？", if (confirmation == "close") "关闭后无法继续回复。" else "工单及其对话记录将被删除，此操作不能撤销。", { confirmation = "" }) {
        val operation = confirmation
        confirmation = ""
        action.run(if (operation == "close") "工单已关闭" else "工单已删除", if (operation == "close") load::reload else onBack) {
            vm.request(if (operation == "close") "PUT" else "DELETE", path + if (operation == "close") "/close" else "")
        }
    }
}

@Composable
internal fun FeatureAi(vm: AppViewModel, onBack: () -> Unit, navigate: (String) -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val context = LocalContext.current
    val persistence = remember(context) { context.getSharedPreferences("ai_task_ids", Context.MODE_PRIVATE) }
    val storageKey = "${prefs.site.key}|${session?.scope.orEmpty()}"
    var ids by remember(storageKey) { mutableStateOf(persistence.getStringSet(storageKey, emptySet()).orEmpty().toSet()) }
    val drivers = featureLoad(vm, "/user/ai/drivers")
    var mode by remember { mutableStateOf("tags") }
    var driver by remember { mutableStateOf("") }
    var selection by remember { mutableStateOf(emptySet<String>()) }
    var picking by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf(false) }
    var confirmOverwrite by remember { mutableStateOf(false) }
    val capability = when (mode) { "enhance" -> "image_enhance"; "description" -> "description"; else -> "tagging" }
    val available = drivers.data.featureRows().filter { d -> d.arr("capabilities").any { it.asString() == capability } }
    val tasks = if (ids.isNotEmpty()) featureLoad(vm, "/user/ai/tasks", mapOf("ids" to ids.joinToString(","))) else null
    val rows = tasks?.data.featureRows().sortedByDescending { it.long("id") }
    val action = rememberFeatureAction(vm)
    LaunchedEffect(mode, drivers.data) { driver = available.firstOrNull()?.str("id").orEmpty() }
    LaunchedEffect(tasks, tasks?.loading, tasks?.data, tasks?.error) {
        if (tasks != null && !tasks.loading && tasks.error == null && tasks.data.featureRows().any { it.str("status") in setOf("pending", "processing", "queued") }) {
            delay(3000)
            tasks.reload()
        }
    }
    val submit: () -> Unit = {
        action.run("AI 任务已提交") {
            require(selection.size in 1..20) { "请选择一至二十张图片" }
            require(driver.isNotBlank()) { "当前角色组没有此能力的可用 AI 驱动" }
            if (mode == "enhance") require(prompt.isNotBlank() && prompt.length <= 1000) { "润色描述需为一至一千字" }
            val result = vm.request("POST", "/user/ai/$mode", body = buildJsonObject {
                put("photo_ids", featureIdArray(selection)); put("driver_id", driver.toLongOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(driver))
                if (mode == "enhance") { put("prompt", prompt.trim()); put("replace", replace) }
            }).asObject()
            val newIds = result.arr("task_ids").map { it.asString() }.filter(String::isNotBlank)
            require(newIds.isNotEmpty()) { "站点未返回任务编号，请稍后检查图片" }
            ids = ids + newIds
            persistence.edit().putStringSet(storageKey, ids).apply()
            selection = emptySet()
            tasks?.reload()
        }
    }
    FeaturePage("AI 图片处理", onBack) {
        item {
            Text("处理任务由当前图床服务器执行，额度与能力由角色组决定。", style = MaterialTheme.typography.bodySmall)
            FeatureChoices(listOf("tags" to "生成标签", "description" to "生成描述", "enhance" to "图片润色"), mode) { mode = it }
        }
        featureLoadState(drivers)
        item {
            if (!drivers.loading && drivers.error == null && available.isEmpty()) Text("当前没有可用的此类 AI 驱动。")
            FeatureChoices(available.map { it.str("id") to it.str("name") }, driver) { driver = it }
            OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text("选择图片 · 已选 ${selection.size}/20") }
            if (mode == "enhance") {
                FeatureField(prompt, { prompt = it }, "描述希望如何润色图片", multiline = true)
                FeatureToggle("覆盖原图", replace) { replace = it }
                Text(if (replace) "覆盖原图不可撤销，提交前请确认。" else "处理成功后生成新图片，保留原图。", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = { if (mode == "enhance" && replace) confirmOverwrite = true else submit() }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy && available.isNotEmpty() && selection.isNotEmpty()) { Text("提交处理任务") }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        item { HorizontalDivider(); FeatureSection("本应用提交的任务"); Text("任务记录按站点与账号隔离，处理中会自动刷新。", style = MaterialTheme.typography.bodySmall) }
        if (tasks == null) item { Text("暂无任务") }
        else {
            featureLoadState(tasks, rows.isEmpty())
            items(rows, key = { it.str("id") }) { row ->
                OutlinedCard(onClick = { navigate("ai-task:${row.str("id")}") }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("任务 ${row.str("id")} · 图片 ${row.str("photo_id")}", style = MaterialTheme.typography.titleMedium)
                        Text(featureStatus(row.str("status")), color = if (row.str("status") == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                        if (row.str("error").isNotBlank()) Text(row.str("error"), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            item { TextButton(onClick = tasks::reload) { Text("刷新任务") } }
        }
    }
    if (picking) FeatureResourcePicker(vm, "photo", selection, 20, { picking = false }) { selection = it; picking = false }
    if (confirmOverwrite) FeatureConfirm("覆盖原图？", "选中的 ${selection.size} 张图片将交由 AI 处理并覆盖原图，此操作不能撤销。", { confirmOverwrite = false }) { confirmOverwrite = false; submit() }
}

@Composable
internal fun FeatureAiTask(vm: AppViewModel, id: String, onBack: () -> Unit) {
    val load = featureLoad(vm, "/user/ai/tasks/${featurePath(id)}")
    val row = load.data.asObject()
    val context = LocalContext.current
    LaunchedEffect(load.loading, load.data, load.error) {
        if (!load.loading && load.error == null && row.str("status") in setOf("pending", "processing", "queued")) { delay(3000); load.reload() }
    }
    FeaturePage("AI 任务详情", onBack, { TextButton(onClick = load::reload) { Text("刷新") } }) {
        featureLoadState(load)
        if (load.data != null) item {
            Text("任务 $id", style = MaterialTheme.typography.headlineSmall)
            Text("图片：${row.str("photo_id")}")
            Text("状态：${featureStatus(row.str("status"))}", color = MaterialTheme.colorScheme.primary)
            Text("类型：${when (row.str("type")) { "enhance" -> "图片润色"; "tagging" -> "生成标签"; "description" -> "生成描述"; else -> row.str("type") }}")
            if (row.str("prompt").isNotBlank()) Text(row.str("prompt"))
            FeatureError(row.str("error"))
            Text(featureDate(row.str("created_at")))
            val photo = row.obj("new_photo")
            if (photo.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FeatureSection("生成的图片")
                Text(photo.str("name", photo.str("filename")))
                val url = photo.str("public_url")
                AsyncImage(model = featureImageUrl(photo.str("thumbnail_url", url)), contentDescription = photo.str("name"), modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 300.dp), imageLoader = LocalFeatureImageLoader.current)
                if (url.isNotBlank()) {
                    TextButton(onClick = { featureCopy(context, url); vm.message("图片地址已复制") }) { Text("复制图片地址") }
                    TextButton(onClick = { featureOpenUrl(context, url, vm) }) { Text("打开原图") }
                }
            }
        }
    }
}

@Composable
internal fun FeatureContentList(vm: AppViewModel, pages: Boolean, onBack: () -> Unit, navigate: (String) -> Unit) {
    var page by remember { mutableIntStateOf(1) }
    val load = featureLoad(vm, if (pages) "/pages" else "/notices", mapOf("page" to page.toString(), "per_page" to "20"), auth = false)
    val rows = load.data.featureRows()
    val context = LocalContext.current
    FeaturePage(if (pages) "站点页面" else "站内公告", onBack) {
        featureLoadState(load, rows.isEmpty())
        items(rows, key = { it.str("id") }) { row ->
            FeatureNavigationRow(row.str("title", row.str("name")), if (pages) { if (row.str("type") == "external") "外部网页" else "站点文章" } else featureDate(row.str("created_at"))) {
                if (pages && row.str("type") == "external") featureOpenUrl(context, row.str("url"), vm)
                else navigate(if (pages) "page:${row.str("slug")}" else "notice:${row.str("id")}")
            }
        }
        item { FeaturePager(page, load.data.featureHasNext(page, rows.size), load.loading) { page = it } }
    }
}

@Composable
internal fun FeatureContentDetail(vm: AppViewModel, pages: Boolean, id: String, onBack: () -> Unit) {
    val load = featureLoad(vm, "${if (pages) "/pages" else "/notices"}/${featurePath(id)}", auth = false)
    val row = load.data.asObject()
    val context = LocalContext.current
    FeaturePage(row.str("title", if (pages) "站点页面" else "公告详情"), onBack) {
        featureLoadState(load)
        if (load.data != null) item {
            Text(row.str("title", row.str("name")), style = MaterialTheme.typography.headlineMedium)
            if (row.str("created_at").isNotBlank()) Text(featureDate(row.str("created_at")), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(16.dp))
            FeatureRichText(row.str("content"), vm)
            if (row.str("url").isNotBlank()) TextButton(onClick = { featureOpenUrl(context, row.str("url"), vm) }) { Text("打开关联网页") }
        }
    }
}

@Composable
internal fun FeatureFeedback(vm: AppViewModel, onBack: () -> Unit) {
    val info by vm.info.collectAsState()
    var type by remember { mutableStateOf("general") }
    var title by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(info?.profile?.str("name").orEmpty()) }
    var email by remember { mutableStateOf(info?.profile?.str("email").orEmpty()) }
    var content by remember { mutableStateOf("") }
    val action = rememberFeatureAction(vm)
    FeaturePage("反馈与建议", onBack) {
        item {
            FeatureChoices(listOf("general" to "一般反馈", "dmca" to "侵权投诉"), type) { type = it }
            FeatureField(title, { title = it }, "标题（最多两百字）")
            FeatureField(name, { name = it }, "称呼")
            FeatureField(email, { email = it }, "联系邮箱")
            FeatureField(content, { content = it }, "详细内容（最多两千字）", multiline = true)
            Button(onClick = {
                action.run("反馈已提交", { title = ""; content = "" }) {
                    require(title.isNotBlank() && title.length <= 200) { "请填写不超过两百字的标题" }
                    require(name.isNotBlank() && name.length <= 80) { "请填写不超过八十字的称呼" }
                    require(email.isNotBlank() && email.length <= 100 && android.util.Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches()) { "请输入有效的联系邮箱" }
                    require(content.isNotBlank() && content.length <= 2000) { "请填写不超过两千字的内容" }
                    vm.request("POST", "/feedback", body = featureObject("type" to type, "title" to title.trim(), "name" to name.trim(), "email" to email.trim(), "content" to content.trim()), auth = false)
                }
            }, modifier = Modifier.fillMaxWidth(), enabled = !action.busy) { Text("提交反馈") }
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun FeatureRichText(content: String, vm: AppViewModel) {
    val context = LocalContext.current
    val color = MaterialTheme.colorScheme.onSurface.toArgb()
    val linkColor = MaterialTheme.colorScheme.primary.toArgb()
    val spanned = remember(content) {
        val html = if (Regex("<[^>]+>").containsMatchIn(content)) content else content.lines().joinToString("\n") { line ->
            val escaped = android.text.TextUtils.htmlEncode(line)
            when {
                line.startsWith("### ") -> "<h3>${android.text.TextUtils.htmlEncode(line.drop(4))}</h3>"
                line.startsWith("## ") -> "<h2>${android.text.TextUtils.htmlEncode(line.drop(3))}</h2>"
                line.startsWith("# ") -> "<h1>${android.text.TextUtils.htmlEncode(line.drop(2))}</h1>"
                line.isBlank() -> "<br>"
                else -> "<p>${escaped.replace(Regex("\\*\\*(.+?)\\*\\*"), "<b>$1</b>").replace(Regex("\\[([^]]+)]\\((https?://[^ )]+)\\)"), "<a href=\"$2\">$1</a>")}</p>"
            }
        }
        SpannableStringBuilder(HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY)).apply {
            getSpans(0, length, URLSpan::class.java).forEach { span ->
                val start = getSpanStart(span); val end = getSpanEnd(span); val url = span.url
                removeSpan(span)
                setSpan(object : URLSpan(url) { override fun onClick(widget: View) { featureOpenUrl(context, url, vm) } }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
    AndroidView(factory = { TextView(it).apply { textSize = 16f; typeface = Typeface.DEFAULT; setTextIsSelectable(true); movementMethod = LinkMovementMethod.getInstance(); setPadding(0, 0, 0, 0) } }, update = { it.text = spanned; it.setTextColor(color); it.setLinkTextColor(linkColor) }, modifier = Modifier.fillMaxWidth())
}
