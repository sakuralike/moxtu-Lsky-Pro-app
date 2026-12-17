package sbs.moxtu.app.ui

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import sbs.moxtu.app.data.*

private class TaskCenterState {
    var access by mutableStateOf<TaskAccess?>(null)
    var tasks by mutableStateOf<List<MoxtuTask>>(emptyList())
    var history by mutableStateOf<List<TaskClaim>>(emptyList())
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)

    fun reload() {
        revision++
    }

    suspend fun load(vm: AppViewModel) {
        loading = true
        error = null
        try {
            val client = vm.taskClient()
            val result = client.access()
            access = result
            if (result.eligible) {
                coroutineScope {
                    val taskRequest = async { client.tasks() }
                    val historyRequest = async { client.history() }
                    tasks = taskRequest.await()
                    history = historyRequest.await()
                }
            } else {
                tasks = emptyList()
                history = emptyList()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            error = taskFailureMessage(failure)
        } finally {
            loading = false
        }
    }
}

@Composable
private fun rememberTaskCenterState(vm: AppViewModel): TaskCenterState {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val state = remember(vm, prefs.site.key, session?.scope) { TaskCenterState() }
    LaunchedEffect(state, state.revision) {
        if (taskCenterSupported(prefs.site, session != null)) state.load(vm)
        else {
            state.loading = false
            state.access = null
        }
    }
    return state
}

@Composable
internal fun FeatureTasks(vm: AppViewModel, onBack: () -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val state = rememberTaskCenterState(vm)
    var selectedType by remember(prefs.site.key, session?.scope) { mutableStateOf("all") }
    var busyTask by remember(prefs.site.key, session?.scope) { mutableStateOf<Long?>(null) }
    var openTaskId by remember(prefs.site.key, session?.scope) { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    BackHandler(enabled = openTaskId != null) {
        openTaskId = null
        state.reload()
        vm.refresh()
    }
    openTaskId?.let { taskId ->
        FeatureTaskDetail(vm, taskId, onBack = {
            openTaskId = null
            state.reload()
            vm.refresh()
        })
        return
    }
    FeaturePage("任务中心", onBack, { TextButton(onClick = {
        state.reload()
        vm.refresh()
    }) { Text("刷新") } }) {
        if (!taskCenterSupported(prefs.site, session != null)) {
            item { Text("任务中心仅对已登录的 API v2 账号开放。") }
            return@FeaturePage
        }
        if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        state.error?.let { message ->
            item { FeatureError(message); TextButton(onClick = state::reload) { Text("重新加载") } }
        }
        if (!state.loading && state.error == null && state.access?.eligible == false) item {
            Text("任务仅对已登录的系统默认组用户开放，恢复默认组后即可继续参与。")
        }
        if (state.access?.eligible == true) {
            item {
                FeatureChoices(
                    listOf("all" to "全部", "ad" to "广告任务", "share" to "图片分享", "checkin" to "连续签到"),
                    selectedType,
                ) { selectedType = it }
            }
            val visible = if (selectedType == "all") state.tasks else state.tasks.filter { it.type == selectedType }
            if (!state.loading && visible.isEmpty()) item { Text("暂无可参与的任务", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(visible, key = { "task-${it.id}" }) { task ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(task.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            AssistChip(onClick = {}, label = { Text(taskTypeLabel(task.type), style = MaterialTheme.typography.labelSmall) })
                        }
                        if (task.description.isNotBlank()) Text(task.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(taskRewardText(task), color = MaterialTheme.colorScheme.primary)
                        Text(taskValidity(task), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(taskHint(task), style = MaterialTheme.typography.bodySmall)
                        if (task.type == "checkin") {
                            Button(
                                onClick = {
                                    if (busyTask != null) return@Button
                                    busyTask = task.id
                                    scope.launch {
                                        try {
                                            val result = vm.taskClient().checkIn(task.id)
                                            val message = when {
                                                result.rewarded -> "签到奖励已领取，连续签到 ${result.streakDays}/${result.streakTarget} 天"
                                                result.alreadyCheckedIn -> "今日已签到，当前连续 ${result.streakDays} 天"
                                                else -> "今日签到成功，当前连续 ${result.streakDays}/${result.streakTarget} 天"
                                            }
                                            vm.message(message)
                                            state.reload()
                                            vm.refresh()
                                        } catch (error: Exception) {
                                            vm.message(taskFailureMessage(error))
                                        } finally {
                                            busyTask = null
                                        }
                                    }
                                },
                                enabled = busyTask == null && !task.validator.checkedInToday,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(if (task.validator.checkedInToday) "今日已签到" else "今日签到") }
                        } else {
                            Button(
                                onClick = { openTaskId = task.id },
                                enabled = busyTask == null,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(if (task.claimStatus == "pending") "继续任务" else "开始任务") }
                        }
                    }
                }
            }
        }
        if (state.access?.eligible == true && state.history.isNotEmpty()) {
            item { FeatureSection("最近领取记录") }
            items(state.history.take(20), key = { "claim-${it.id}" }) { row ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(row.taskTitle.ifBlank { "任务 ${row.taskId}" }, fontWeight = FontWeight.Medium)
                        Text("${taskClaimStatusLabel(row.status)} · ${row.completedAt.ifBlank { row.startedAt }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
internal fun FeatureTaskDetail(vm: AppViewModel, taskId: Long?, onBack: () -> Unit) {
    val prefs by vm.prefs.collectAsState()
    val session by vm.session.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val action = rememberFeatureAction(vm)
    var task by remember(taskId, prefs.site.key, session?.scope) { mutableStateOf<MoxtuTask?>(null) }
    var loading by remember(taskId, prefs.site.key, session?.scope) { mutableStateOf(true) }
    var error by remember(taskId, prefs.site.key, session?.scope) { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var active by remember(prefs.site.key, session?.scope) { mutableStateOf<TaskSession?>(null) }
    var startedAt by remember(prefs.site.key, session?.scope) { mutableLongStateOf(0L) }
    var nowMono by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var selectedUris by remember(prefs.site.key, session?.scope) { mutableStateOf<List<Uri>>(emptyList()) }
    var uploadedIds by remember(prefs.site.key, session?.scope) { mutableStateOf<List<Long>>(emptyList()) }
    var createdShareId by remember(prefs.site.key, session?.scope) { mutableStateOf<Long?>(null) }
    var adAspect by remember(prefs.site.key, session?.scope) { mutableFloatStateOf(16f / 9f) }
    var result by remember(prefs.site.key, session?.scope) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        val need = ((task?.validator?.requiredPhotoCount ?: 1) - uploadedIds.size).coerceAtLeast(1)
        selectedUris = uris.take(need)
    }
    LaunchedEffect(taskId, prefs.site.key, session?.scope, revision) {
        if (!taskCenterSupported(prefs.site, session != null)) return@LaunchedEffect
        if (taskId == null) {
            error = "任务编号无效"
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        try {
            task = vm.taskClient().task(taskId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            error = taskFailureMessage(failure)
        } finally {
            loading = false
        }
    }
    LaunchedEffect(active?.sessionToken) {
        if (active != null) {
            while (isActive) {
                nowMono = SystemClock.elapsedRealtime()
                delay(250)
            }
        }
    }
    val currentTask = task
    val remaining = remainingSeconds(active?.serverTime, active?.eligibleAt, startedAt, nowMono)
    val activeExpiresAt = active?.expiresAt
    val activeServerTime = active?.serverTime
    val expired = activeExpiresAt != null &&
        (activeServerTime ?: 0.0) + (nowMono - startedAt) / 1000.0 >= activeExpiresAt
    FeaturePage(
        title = when (currentTask?.type) {
            "ad" -> "广告任务"
            "share" -> "图片分享任务"
            else -> "任务详情"
        },
        onBack = onBack,
        action = { if (result == null) TextButton(onClick = { revision++; vm.refresh() }) { Text("刷新") } },
    ) {
        if (!taskCenterSupported(prefs.site, session != null)) {
            item { Text("任务中心仅对已登录的 API v2 账号开放。") }
            return@FeaturePage
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { item { FeatureError(it); TextButton(onClick = { revision++ }) { Text("重新加载") } } }
        result?.let { message ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                        Text(message, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("返回任务列表") }
                }
            }
        }
        if (currentTask != null && currentTask.type !in setOf("ad", "share")) item {
            Text("该任务类型请在任务列表中操作。")
        }
        if (currentTask != null && currentTask.type in setOf("ad", "share")) {
            item {
                Text(currentTask.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                if (currentTask.description.isNotBlank()) Text(currentTask.description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(taskRewardText(currentTask), color = MaterialTheme.colorScheme.primary)
                Text(taskValidity(currentTask), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (active == null && result == null) item {
                Button(
                    onClick = {
                        if (action.busy) return@Button
                        action.run(success = null, after = { vm.refresh() }) {
                            val client = vm.taskClient()
                            active = if (currentTask.type == "ad") client.startAd(currentTask.id) else client.startShare(currentTask.id)
                            startedAt = SystemClock.elapsedRealtime()
                            nowMono = startedAt
                            adAspect = 16f / 9f
                            result = null
                        }
                    },
                    enabled = !action.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (currentTask.claimStatus == "pending") "继续任务" else "开始任务") }
            }
        }
        if (currentTask != null && currentTask.type == "ad" && active != null) {
            item {
                val adUrl = featureImageUrl(currentTask.adUrl)
                val imageUrl = featureImageUrl(currentTask.adImageUrl)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(adAspect)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .then(if (adUrl != null) Modifier.clickable(role = Role.Button, onClickLabel = "打开广告") {
                            val token = active?.sessionToken
                            if (token != null) scope.launch { runCatching { vm.taskClient().click(currentTask.id, token) } }
                            featureOpenUrl(context, adUrl, vm)
                        } else Modifier),
                ) {
                    if (imageUrl != null) AsyncImage(
                        model = imageUrl,
                        contentDescription = currentTask.adTitle,
                        contentScale = ContentScale.Fit,
                        imageLoader = LocalFeatureImageLoader.current,
                        modifier = Modifier.fillMaxSize(),
                        onSuccess = { state ->
                            val size = state.painter.intrinsicSize
                            if (size.width > 0f && size.height > 0f) {
                                adAspect = (size.width / size.height).coerceIn(1f, 2.4f)
                            }
                        },
                    ) else Icon(Icons.Outlined.Image, contentDescription = null, modifier = Modifier.align(Alignment.Center).size(56.dp))
                    Surface(
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                        shape = RoundedCornerShape(50),
                        color = Color.Black.copy(alpha = 0.72f),
                        contentColor = Color.White,
                    ) {
                        Text(
                            if (expired) "已过期" else if (remaining > 0) "${remaining} 秒" else "可领奖",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                if (currentTask.adText.isNotBlank()) Text(currentTask.adText, modifier = Modifier.padding(top = 10.dp))
                if (adUrl == null) Text("该广告未配置可用链接。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                if (remaining > 0) LinearProgressIndicator(
                    progress = { 1f - remaining.toFloat() / currentTask.countdownSeconds.coerceAtLeast(1).toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        val current = active ?: return@Button
                        if (action.busy) return@Button
                        action.run("奖励已领取", after = {
                            active = null
                            result = "奖励已领取"
                            vm.refresh()
                        }) {
                            vm.taskClient().completeAd(currentTask.id, current.sessionToken)
                        }
                    },
                    enabled = !action.busy && remaining == 0 && !expired,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (expired) "本次计时已过期" else if (remaining > 0) "还需等待 ${remaining} 秒" else "领取奖励") }
            }
        }
        if (currentTask != null && currentTask.type == "share" && active != null) {
            val required = currentTask.validator.requiredPhotoCount.coerceAtLeast(1)
            item {
                Text("步骤 1：上传至少 $required 张新图片", fontWeight = FontWeight.SemiBold)
                Text("已上传 ${uploadedIds.size}/$required 张。上传阶段不会创建分享或发放奖励。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (remaining > 0) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("还需等待 ${remaining} 秒后开始上传", color = MaterialTheme.colorScheme.primary)
                } else if (uploadedIds.size < required) {
                    OutlinedButton(
                        onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        enabled = !action.busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("选择图片") }
                    if (selectedUris.isNotEmpty()) {
                        Text("已选择 ${selectedUris.size} 张图片")
                        Button(
                            onClick = {
                                val uris = selectedUris
                                if (action.busy) return@Button
                                action.run("图片已上传，请继续创建分享", after = {
                                    selectedUris = emptyList()
                                }) {
                                    val added = mutableListOf<Long>()
                                    var failure: Throwable? = null
                                    for (uri in uris) {
                                        try {
                                            val photo = vm.uploadTaskPhoto(uri)
                                            val photoId = photo.id.toLongOrNull() ?: error("站点未返回有效的图片编号")
                                            added += photoId
                                            uploadedIds = uploadedIds + photoId
                                            selectedUris = selectedUris.drop(1)
                                        } catch (error: Throwable) {
                                            failure = error
                                            break
                                        }
                                    }
                                    if (failure != null) throw failure
                                }
                            },
                            enabled = !action.busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("上传图片") }
                    }
                } else {
                    Text("图片已上传完成。下一步会创建无密码、不过期的本站图片分享。", color = MaterialTheme.colorScheme.primary)
                }
            }
            if (uploadedIds.size >= required) item {
                Text("步骤 2：创建公开分享并领取奖励", fontWeight = FontWeight.SemiBold)
                Button(
                    onClick = {
                        val current = active ?: return@Button
                        if (action.busy) return@Button
                        action.run("奖励已领取", after = {
                            active = null
                            uploadedIds = emptyList()
                            selectedUris = emptyList()
                            createdShareId = null
                            result = "图片分享任务已完成"
                            vm.refresh()
                        }) {
                            val shareId = createdShareId ?: vm.createTaskPhotoShare(uploadedIds).also { createdShareId = it }
                            vm.taskClient().completeShare(currentTask.id, current.sessionToken, shareId)
                        }
                    },
                    enabled = !action.busy && !expired,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (createdShareId == null) "创建公开分享并领取奖励" else "继续核验并领取奖励") }
            }
        }
        if (error == null && currentTask != null && active != null && remaining == 0 && expired) item {
            Button(onClick = {
                active = null
                uploadedIds = emptyList()
                selectedUris = emptyList()
                createdShareId = null
            }, modifier = Modifier.fillMaxWidth()) { Text("重新开始任务") }
        }
        item {
            FeatureError(action.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

internal fun remainingSeconds(serverTime: Double?, eligibleAt: Double?, receivedAtMono: Long, nowMono: Long): Int {
    if (serverTime == null || eligibleAt == null) return 0
    val serverNow = serverTime + (nowMono - receivedAtMono).coerceAtLeast(0L) / 1000.0
    return ceil((eligibleAt - serverNow).coerceAtLeast(0.0)).toInt()
}

private fun taskFailureMessage(error: Throwable): String = when ((error as? ApiException)?.statusCode) {
    401 -> "登录或会话验证失败，请重新登录后重试。"
    403 -> "当前账号没有任务参与资格，或登录令牌权限不足。${error.message.orEmpty()}"
    404 -> "当前站点任务中心尚未启用，或任务不可用。"
    409, 410 -> error.message ?: "任务状态已变化，请刷新后重试。"
    else -> error.message ?: "任务请求失败，请重试。"
}

private fun taskTypeLabel(type: String): String = when (type) {
    "ad" -> "广告"
    "share" -> "图片分享"
    "checkin" -> "连续签到"
    else -> type
}

private fun taskPeriodLabel(period: String): String = when (period) {
    "once" -> "仅一次"
    "daily" -> "每日一次"
    "weekly" -> "每周一次"
    "monthly" -> "每月一次"
    else -> period
}

private fun taskClaimStatusLabel(status: String): String = when (status) {
    "pending" -> "进行中"
    "completed" -> "已领取"
    "rejected" -> "已拒绝"
    "expired" -> "已过期"
    else -> status
}

private fun durationText(seconds: Long): String = when {
    seconds <= 0 -> "永久有效"
    seconds % 86400 == 0L -> "${seconds / 86400} 天"
    seconds % 3600 == 0L -> "${seconds / 3600} 小时"
    seconds % 60 == 0L -> "${seconds / 60} 分钟"
    else -> "$seconds 秒"
}

private fun taskValidity(task: MoxtuTask): String {
    val parts = buildList {
        if (task.reward.delaySeconds > 0) add("${durationText(task.reward.delaySeconds)}后生效")
        add(if (task.reward.durationSeconds > 0) "有效期 ${durationText(task.reward.durationSeconds)}" else "永久有效")
    }
    return parts.joinToString(" · ")
}

private fun taskRewardText(task: MoxtuTask): String {
    val parts = buildList {
        if (task.rewardType != "group" && task.reward.capacityKib > 0) {
            add(if (task.reward.capacityKib % 1024 == 0L) "+${task.reward.capacityKib / 1024} MiB" else "+${task.reward.capacityKib} KiB")
        }
        if (task.rewardType != "capacity") add(task.reward.groupName.ifBlank { "上传权益" })
    }
    return parts.joinToString(" · ").ifBlank { "任务奖励" }
}

private fun taskHint(task: MoxtuTask): String = when (task.type) {
    "ad" -> "点击广告图片查看内容，倒计时结束后领取奖励"
    "share" -> "上传并分享 ${task.validator.requiredPhotoCount} 张新图片"
    "checkin" -> "连续签到 ${task.validator.currentStreak}/${task.validator.streakDays} 天"
    else -> taskPeriodLabel(task.period)
}
