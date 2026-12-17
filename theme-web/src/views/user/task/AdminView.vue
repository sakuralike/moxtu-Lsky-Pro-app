<script setup lang="ts">
import {computed, h, onMounted, ref, watch} from 'vue'
import {
  NAlert, NButton, NCard, NDataTable, NDatePicker, NDivider, NForm, NFormItem,
  NInput, NInputNumber, NModal, NSelect, NSpace, NSpin, NSwitch, NTabs, NTabPane,
  NTag, useDialog, useMessage, type DataTableColumns,
} from 'naive-ui'
import Layout from '@/components/Layout.vue'
import Content from '@/components/Content.vue'
import {
  taskApi, useTaskAccess, errorText, rewardText, statusNames, periodNames,
  type MoxtuTask, type RewardRow, type TaskClaim, type TaskType,
} from '@/api/moxtu'

const access = useTaskAccess()
const message = useMessage()
const dialog = useDialog()
const tasks = ref<MoxtuTask[]>([])
const claims = ref<TaskClaim[]>([])
const rewards = ref<RewardRow[]>([])
const groups = ref<Awaited<ReturnType<typeof taskApi.adminGroups>>>([])
const visible = ref(false)
const loading = ref(true)
const saving = ref(false)
const failure = ref('')
const image = ref<File>()
const preview = ref('')
const periodOptions = Object.entries(periodNames).map(([value, label]) => ({value, label}))
const taskTypeOptions: Array<{label: string; value: TaskType}> = [
  {label: '广告任务', value: 'ad'},
  {label: '图片分享', value: 'share'},
  {label: '连续签到', value: 'checkin'},
]
const rewardOptions = [
  {label: '空间容量', value: 'capacity'},
  {label: '上传角色组', value: 'group'},
  {label: '空间容量和上传角色组', value: 'combined'},
]
const groupOptions = computed(() => groups.value.map(group => ({
  label: `${group.name} · 并发 ${group.limit_concurrent_upload} · 每分钟 ${group.limit_per_minute} 张`,
  value: group.id,
})))
const form = ref(makeForm())

function makeForm(task?: MoxtuTask) {
  return {
    id: task?.id,
    type: task?.type ?? 'ad',
    title: task?.title || '',
    description: task?.description || '',
    ad_title: task?.ad_title || '',
    ad_text: task?.ad_text || '',
    ad_url: task?.ad_url || '',
    ad_image_url: task?.ad_image_url,
    countdown_seconds: task?.countdown_seconds ?? 15,
    period: task?.period ?? 'daily',
    max_claims: task?.max_claims ?? 0,
    reward_type: task?.reward_type ?? 'capacity',
    capacity_kib: Number(task?.reward_config.capacity_kib ?? 1024),
    group_id: task?.reward_config.group_id ? Number(task.reward_config.group_id) : groups.value[0]?.id,
    duration_seconds: Number(task?.reward_config.duration_seconds ?? 0),
    delay_seconds: Number(task?.reward_config.delay_seconds ?? 0),
    active_from: task?.active_from || null,
    active_until: task?.active_until || null,
    enabled: task?.enabled ?? false,
    sort: task?.sort ?? 0,
    required_photo_count: Number(task?.validator_config?.required_photo_count ?? 1),
    streak_days: Number(task?.validator_config?.streak_days ?? 7),
  }
}

watch(image, (file, previous, onCleanup) => {
  const url = file ? URL.createObjectURL(file) : ''
  preview.value = url
  if (file) onCleanup(() => URL.revokeObjectURL(url))
})

function openForm(task?: MoxtuTask) {
  form.value = makeForm(task)
  image.value = undefined
  visible.value = true
}

function chooseImage(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (file && (!/^image\/(jpeg|png|webp|gif)$/.test(file.type) || file.size > 10 * 1024 * 1024)) {
    input.value = ''
    image.value = undefined
    message.warning('请选择 10 MB 以内的 JPG、PNG、GIF 或 WebP 图片')
    return
  }
  image.value = file
}

async function load() {
  loading.value = true
  failure.value = ''
  try {
    await access.refresh()
    if (!access.admin) return
    const results = await Promise.all([
      taskApi.adminTasks(), taskApi.adminGroups(), taskApi.adminClaims(), taskApi.adminRewards(),
    ])
    tasks.value = results[0]
    groups.value = results[1]
    claims.value = results[2]
    rewards.value = results[3]
  } catch (error) {
    failure.value = errorText(error)
  } finally {
    loading.value = false
  }
}

async function mutate(operation: () => Promise<unknown>, text: string) {
  if (saving.value) return
  saving.value = true
  try {
    await operation()
    message.success(text)
    visible.value = false
    await load()
  } catch (error) {
    message.error(errorText(error))
  } finally {
    saving.value = false
  }
}

function save() {
  const values = form.value
  if (!values.title.trim()) {
    return message.warning('请填写任务标题')
  }
  if (values.type === 'ad' && (!values.ad_title.trim() || (!image.value && !values.ad_image_url))) {
    return message.warning('广告任务请填写广告标题并上传广告图片')
  }
  if (values.type === 'ad' && values.ad_url.trim() && !/^https?:\/\//i.test(values.ad_url.trim())) {
    return message.warning('广告链接须以 http:// 或 https:// 开头')
  }
  if (values.type === 'share' && (!Number.isInteger(values.required_photo_count) || values.required_photo_count < 1)) {
    return message.warning('请设置至少 1 张图片')
  }
  if (values.type === 'checkin' && (!Number.isInteger(values.streak_days) || values.streak_days < 2)) {
    return message.warning('连续签到天数至少为 2 天')
  }
  if (values.active_from && values.active_until && values.active_until <= values.active_from) {
    return message.warning('结束时间须晚于开始时间')
  }
  if (values.reward_type !== 'capacity' && (!values.group_id || !values.duration_seconds)) {
    return message.warning('请选择奖励角色组并填写有效期')
  }
  const body = new FormData()
  for (const key of ['title', 'description',
    'max_claims', 'active_from', 'active_until', 'sort', 'reward_type'] as const) {
    body.append(key, String(values[key] ?? '').trim())
  }
  body.append('type', values.type)
  body.append('period', values.type === 'checkin' ? 'daily' : values.period)
  body.append('countdown_seconds', values.type === 'ad' ? String(values.countdown_seconds) : '0')
  if (values.type === 'ad') {
    body.append('ad_title', values.ad_title)
    body.append('ad_text', values.ad_text)
    body.append('ad_url', values.ad_url)
  }
  if (values.type === 'share') body.append('validator_config[required_photo_count]', String(values.required_photo_count))
  if (values.type === 'checkin') body.append('validator_config[streak_days]', String(values.streak_days))
  body.append('enabled', values.enabled ? '1' : '0')
  if (values.reward_type !== 'group') body.append('reward_config[capacity_kib]', String(values.capacity_kib))
  if (values.reward_type !== 'capacity') body.append('reward_config[group_id]', String(values.group_id))
  body.append('reward_config[duration_seconds]', String(values.duration_seconds ?? 0))
  body.append('reward_config[delay_seconds]', String(values.reward_type === 'capacity' ? values.delay_seconds ?? 0 : 0))
  if (values.type === 'ad' && image.value) body.append('ad_image', image.value)
  return mutate(() => taskApi.saveAdminTask(body, values.id), '任务已保存')
}

function confirmAction(title: string, content: string, operation: () => Promise<unknown>) {
  dialog.warning({
    title, content, positiveText: '确认', negativeText: '取消',
    onPositiveClick: () => mutate(operation, '操作成功'),
  })
}

const taskColumns: DataTableColumns<MoxtuTask> = [
  {title: '排序', key: 'sort', width: 66},
  {title: '任务标题', key: 'title', minWidth: 160},
  {title: '类型', key: 'type', width: 100, render: task => task.type === 'ad' ? '广告' : task.type === 'share' ? '图片分享' : '连续签到'},
  {title: '周期', key: 'period', width: 120, render: task =>
    task.type === 'checkin' ? `连续 ${task.validator_config.streak_days || 0} 天` : periodNames[task.period]},
  {title: '倒计时', key: 'countdown_seconds', width: 90, render: task => `${task.countdown_seconds} 秒`},
  {title: '奖励内容', key: 'reward_type', minWidth: 150, render: task => rewardText(task.reward_type, task.reward_config)},
  {title: '状态', key: 'enabled', width: 90, render: task => h(NTag, {type: task.enabled ? 'success' : 'default'}, () => task.enabled ? '启用' : '停用')},
  {title: '操作', key: 'actions', width: 220, render: task => h(NSpace, {}, () => [
    h(NButton, {size: 'small', onClick: () => openForm(task)}, () => '编辑'),
    h(NButton, {size: 'small', disabled: saving.value, onClick: () =>
      mutate(() => taskApi.setAdminTaskEnabled(task.id, !task.enabled), task.enabled ? '任务已停用' : '任务已启用')},
    () => task.enabled ? '停用' : '启用'),
    h(NButton, {size: 'small', type: 'error', ghost: true, onClick: () =>
      confirmAction('删除任务', `确定删除「${task.title}」？已发放的奖励和领取记录将保留。`, () => taskApi.deleteAdminTask(task.id))}, () => '删除'),
  ])},
]
const claimColumns: DataTableColumns<TaskClaim> = [
  {title: '任务', key: 'task_title', minWidth: 160},
  {title: '用户', key: 'username', width: 120, render: row => row.username || `#${row.user_id}`},
  {title: '状态', key: 'status', width: 90, render: row => statusNames[row.status || '']},
  {title: '开始时间', key: 'started_at', width: 180},
  {title: '点击链接', key: 'clicked_at', width: 180, render: row => row.clicked_at || '—'},
  {title: '领取时间', key: 'completed_at', width: 180, render: row => row.completed_at || '—'},
]
const rewardColumns: DataTableColumns<RewardRow> = [
  {title: '任务', key: 'task_title', minWidth: 150},
  {title: '用户', key: 'username', width: 110, render: row => row.username || `#${row.user_id}`},
  {title: '奖励', key: 'reward_type', width: 150, render: row => rewardText(row.reward_type, row.metadata || {})},
  {title: '状态', key: 'status', width: 100, render: row => row.can_revoke ? '待生效' : statusNames[row.status || '']},
  {title: '生效时间', key: 'starts_at', width: 180},
  {title: '到期时间', key: 'expires_at', width: 180, render: row => row.expires_at || '永久'},
  {title: '操作', key: 'actions', width: 82, render: row => row.can_revoke ? h(NButton, {
    size: 'small', type: 'warning', ghost: true, onClick: () =>
      confirmAction('作废奖励', `确认作废「${row.task_title}」尚未生效的奖励？`, () => taskApi.revokeReward(row.id)),
  }, () => '作废') : '—'},
]

onMounted(load)
</script>

<template>
  <Layout header-title="任务管理" :toggle-header="false" :show-footer="false">
    <Content class="mx-auto w-full max-w-7xl gap-5 p-4 md:p-10">
      <NSpin v-if="loading" class="mt-12 self-center" />
      <NAlert v-else-if="failure" type="error">{{ failure }} <NButton text @click="load">重试</NButton></NAlert>
      <NAlert v-else-if="!access.admin" type="warning">仅管理员可以访问任务管理。</NAlert>
      <NCard v-else title="任务管理">
        <template #header-extra>
          <NButton type="primary" @click="openForm()">新建任务</NButton>
        </template>
        <NTabs type="line">
          <NTabPane name="tasks" tab="任务列表">
            <NDataTable :columns="taskColumns" :data="tasks" :scroll-x="900" :bordered="false" :pagination="{pageSize: 20}" />
          </NTabPane>
          <NTabPane name="claims" tab="领取记录">
            <NDataTable :columns="claimColumns" :data="claims" :scroll-x="920" :bordered="false" :pagination="{pageSize: 20}" />
          </NTabPane>
          <NTabPane name="rewards" tab="奖励记录">
            <NDataTable :columns="rewardColumns" :data="rewards" :scroll-x="960" :bordered="false" :pagination="{pageSize: 20}" />
          </NTabPane>
        </NTabs>
      </NCard>
    </Content>
  </Layout>
  <NModal v-model:show="visible" preset="card" :title="form.id ? '编辑任务' : '新建任务'"
          :style="{width: 'min(94vw, 760px)'}" :content-style="{maxHeight: '68vh', overflow: 'auto'}"
          :mask-closable="false" :closable="!saving" :close-on-esc="!saving">
    <NForm label-placement="top" :show-feedback="false" class="grid grid-cols-1 gap-4 md:grid-cols-2">
      <NFormItem label="任务标题" required class="md:col-span-2">
        <NInput v-model:value="form.title" placeholder="在任务列表显示的名称" :maxlength="160" />
      </NFormItem>
      <NFormItem label="任务说明" class="md:col-span-2">
        <NInput v-model:value="form.description" type="textarea" :rows="2" placeholder="简要说明参与方式" />
      </NFormItem>
      <NFormItem label="任务类型" required>
        <NSelect v-model:value="form.type" :options="taskTypeOptions" />
      </NFormItem>
      <NFormItem v-if="form.type !== 'checkin'" label="任务周期"><NSelect v-model:value="form.period" :options="periodOptions" /></NFormItem>
      <NFormItem :label="form.type === 'checkin' ? '每人累计奖励周期上限（0 表示不限）' : '每人累计领取上限（0 表示不限）'">
        <NInputNumber v-model:value="form.max_claims" :min="0" :precision="0" class="w-full" />
      </NFormItem>
      <NFormItem label="开始时间（北京时间）">
        <NDatePicker v-model:formatted-value="form.active_from" type="datetime" value-format="yyyy-MM-dd HH:mm:ss" clearable placeholder="立即开始" class="w-full" />
      </NFormItem>
      <NFormItem label="结束时间（北京时间）">
        <NDatePicker v-model:formatted-value="form.active_until" type="datetime" value-format="yyyy-MM-dd HH:mm:ss" clearable placeholder="长期有效" class="w-full" />
      </NFormItem>
      <NFormItem label="排序（数字小的靠前）"><NInputNumber v-model:value="form.sort" :precision="0" class="w-full" /></NFormItem>
      <NFormItem label="启用任务"><NSwitch v-model:value="form.enabled" /></NFormItem>
      <template v-if="form.type === 'ad'">
        <NDivider class="md:col-span-2">广告内容</NDivider>
        <NFormItem label="广告图片（JPG、PNG、GIF 或 WebP，最大 10 MB）" required class="md:col-span-2">
          <div class="w-full space-y-2">
            <img v-if="preview || form.ad_image_url" :src="preview || form.ad_image_url" class="max-h-32 max-w-full rounded-lg" alt="广告预览" />
            <input type="file" accept="image/png,image/jpeg,image/webp,image/gif" aria-label="广告图片" class="w-full text-sm" @change="chooseImage" />
          </div>
        </NFormItem>
        <NFormItem label="广告标题" required><NInput v-model:value="form.ad_title" :maxlength="160" placeholder="在广告页显示的标题" /></NFormItem>
        <NFormItem label="倒计时（秒）" required><NInputNumber v-model:value="form.countdown_seconds" :min="1" :max="3600" :precision="0" class="w-full" /></NFormItem>
        <NFormItem label="广告文字" class="md:col-span-2"><NInput v-model:value="form.ad_text" type="textarea" :rows="3" placeholder="仅支持纯文本" /></NFormItem>
        <NFormItem label="广告链接" class="md:col-span-2"><NInput v-model:value="form.ad_url" placeholder="https://…" :maxlength="2048" /></NFormItem>
      </template>
      <template v-else-if="form.type === 'share'">
        <NFormItem label="每次任务需要的新图片数量" required class="md:col-span-2">
          <NInputNumber v-model:value="form.required_photo_count" :min="1" :max="20" :precision="0" class="w-full" />
        </NFormItem>
        <NAlert class="md:col-span-2">用户将在任务中心上传新图片并创建无密码的本站图片分享。</NAlert>
      </template>
      <template v-else>
        <NFormItem label="连续签到天数" required class="md:col-span-2">
          <NInputNumber v-model:value="form.streak_days" :min="2" :max="365" :precision="0" class="w-full" />
        </NFormItem>
        <NAlert class="md:col-span-2">用户每天点击一次签到，漏签后连续天数从第 1 天重新开始。</NAlert>
      </template>
      <NDivider class="md:col-span-2">奖励配置</NDivider>
      <NFormItem label="奖励类型"><NSelect v-model:value="form.reward_type" :options="rewardOptions" /></NFormItem>
      <NFormItem v-if="form.reward_type !== 'group'" label="奖励容量（KiB，1024 KiB = 1 MiB）" required>
        <NInputNumber v-model:value="form.capacity_kib" :min="1" :precision="0" class="w-full" />
      </NFormItem>
      <NFormItem v-if="form.reward_type !== 'capacity'" label="奖励角色组" required class="md:col-span-2">
        <NSelect v-model:value="form.group_id" :options="groupOptions" placeholder="选择专用奖励组" />
      </NFormItem>
      <NFormItem :label="form.reward_type === 'capacity' ? '有效期（秒，0 表示永久）' : '有效期（秒，至少 1 秒）'" required>
        <NInputNumber v-model:value="form.duration_seconds" :min="form.reward_type === 'capacity' ? 0 : 1" :precision="0" class="w-full" />
      </NFormItem>
      <NFormItem v-if="form.reward_type === 'capacity'" label="生效延迟（秒，0 表示立即生效）">
        <NInputNumber v-model:value="form.delay_seconds" :min="0" :precision="0" class="w-full" />
      </NFormItem>
      <NAlert v-else type="warning" class="md:col-span-2">临时角色组生效期间，用户无法参加其他任务。</NAlert>
    </NForm>
    <template #footer>
      <NSpace justify="end">
        <NButton :disabled="saving" @click="visible = false">取消</NButton>
        <NButton type="primary" :loading="saving" @click="save">保存</NButton>
      </NSpace>
    </template>
  </NModal>
</template>
