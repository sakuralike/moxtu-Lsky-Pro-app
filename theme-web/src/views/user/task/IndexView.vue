<script setup lang="ts">
import {computed, onBeforeUnmount, onMounted, ref} from 'vue'
import {NAlert, NButton, NCard, NEmpty, NInput, NModal, NProgress, NSelect, NSpin, NTag, useMessage} from 'naive-ui'
import Layout from '@/components/Layout.vue'
import Content from '@/components/Content.vue'
import {
  taskApi, useTaskAccess, durationText, rewardText, errorText, statusNames, periodNames,
  type MoxtuTask, type TaskClaim,
} from '@/api/moxtu'

const access = useTaskAccess()
const message = useMessage()
const tasks = ref<MoxtuTask[]>([])
const history = ref<TaskClaim[]>([])
const active = ref<Awaited<ReturnType<typeof taskApi.start>>>()
const loading = ref(false)
const failure = ref('')
const action = ref<number>()
const remaining = ref(0)
const expired = ref(false)
const received = ref('')
const selectedType = ref<'all' | MoxtuTask['type']>('all')
const shareFiles = ref<File[]>([])
const uploadedPhotoIds = ref<number[]>([])
const sharing = ref(false)
const typeOptions = [
  {label: '全部任务', value: 'all'},
  {label: '广告任务', value: 'ad'},
  {label: '图片分享', value: 'share'},
  {label: '连续签到', value: 'checkin'},
]
const filteredTasks = computed(() => selectedType.value === 'all'
  ? tasks.value
  : tasks.value.filter(task => task.type === selectedType.value))
const progress = computed(() => {
  if (!active.value) return 0
  return Math.max(0, 100 - Math.ceil(remaining.value / active.value.task.countdown_seconds * 100))
})
const adUrl = computed(() => {
  const link = active.value?.task.ad_url
  return link && /^https?:\/\//i.test(link) ? link : ''
})
let timer: number | undefined

function close() {
  window.clearInterval(timer)
  active.value = undefined
  shareFiles.value = []
  uploadedPhotoIds.value = []
}

async function load() {
  loading.value = true
  failure.value = ''
  try {
    await access.refresh()
    if (!access.eligible) {
      tasks.value = []
      history.value = []
      return
    }
    const [available, records] = await Promise.all([taskApi.list(), taskApi.history()])
    tasks.value = available
    history.value = records
  } catch (error) {
    failure.value = errorText(error)
  } finally {
    loading.value = false
  }
}

async function start(task: MoxtuTask) {
  if (action.value) return
  if (task.type === 'checkin') {
    action.value = task.id
    try {
      const result = await taskApi.checkIn(task.id)
      const streak = result.streak_days || task.validator_config.current_streak || 0
      received.value = result.rewarded
        ? `${rewardText(task.reward_type, task.reward_config)} · 连续签到 ${streak}/${result.streak_target || task.validator_config.streak_days || 0} 天`
        : result.already_checked_in
          ? `今日已签到，当前连续 ${streak} 天`
          : `今日签到成功，当前连续 ${streak}/${result.streak_target || task.validator_config.streak_days || 0} 天`
      if (result.rewarded) {
        await access.refreshBenefits().catch(() => undefined)
      }
      await load()
    } catch (error) {
      message.error(errorText(error))
    } finally {
      action.value = undefined
    }
    return
  }
  action.value = task.id
  try {
    const session = await taskApi.start(task.id, task.type)
    const receivedAt = performance.now()
    const tick = () => {
      const serverTime = (session.server_time || Date.now() / 1000) + Math.floor((performance.now() - receivedAt) / 1000)
      remaining.value = session.eligible_at === undefined
        ? 0
        : Math.max(0, Math.ceil(session.eligible_at - serverTime))
      expired.value = session.expires_at !== undefined && serverTime >= session.expires_at
      if (expired.value) window.clearInterval(timer)
    }
    active.value = session
    received.value = ''
    tick()
    timer = window.setInterval(tick, 250)
    task.claim_status = 'pending'
  } catch (error) {
    message.error(errorText(error))
    await load()
  } finally {
    action.value = undefined
  }
}

function recordClick() {
  const session = active.value
  if (session) taskApi.click(session.task.id, session.session_token).catch(() => undefined)
}

function chooseShareFiles(event: Event) {
  const input = event.target as HTMLInputElement
  shareFiles.value = input.files ? Array.from(input.files) : []
}

async function complete() {
  const session = active.value
  if (!session || action.value || remaining.value || expired.value) return
  const task = session.task
  action.value = task.id
  try {
    await taskApi.complete(task.id, session.session_token)
    received.value = [rewardText(task.reward_type, task.reward_config), validity(task)].join(' · ')
    if (task.reward_type !== 'capacity') access.eligible = false
    close()
    try {
      await access.refreshBenefits()
    } catch {
      message.warning('奖励已领取，请刷新页面查看最新权益。')
    }
    await load()
  } catch (error) {
    message.error(errorText(error))
    close()
    await load()
  } finally {
    action.value = undefined
  }
}

async function uploadSharePhotos() {
  const session = active.value
  if (!session || !shareFiles.value.length || sharing.value || remaining.value || expired.value) return
  sharing.value = true
  try {
    uploadedPhotoIds.value = await taskApi.uploadPhotos(shareFiles.value)
    shareFiles.value = []
    message.success('图片已上传，请继续创建图片分享')
  } catch (error) {
    message.error(errorText(error))
  } finally {
    sharing.value = false
  }
}

async function completeShare() {
  const session = active.value
  if (!session || !uploadedPhotoIds.value.length || sharing.value || remaining.value || expired.value) return
  sharing.value = true
  try {
    const shareId = await taskApi.createPhotoShare(uploadedPhotoIds.value)
    await taskApi.shareComplete(session.task.id, session.session_token, shareId)
    received.value = `${rewardText(session.task.reward_type, session.task.reward_config)} · 图片分享已完成`
    if (session.task.reward_type !== 'capacity') {
      await access.refreshBenefits().catch(() => undefined)
    }
    close()
    await load()
  } catch (error) {
    message.error(errorText(error))
  } finally {
    sharing.value = false
  }
}

function validity(task: MoxtuTask) {
  const {duration_seconds: duration, delay_seconds: delay} = task.reward_config
  return [delay ? `${durationText(delay)}后生效` : '', duration ? `有效期 ${durationText(duration)}` : '永久有效']
    .filter(Boolean).join(' · ')
}

onMounted(load)
onBeforeUnmount(close)
</script>

<template>
  <Layout header-title="任务中心" :toggle-header="false" :show-footer="false">
    <Content class="mx-auto w-full max-w-5xl gap-5 p-4 md:p-10">
      <NAlert v-if="received" type="success" title="奖励已领取">{{ received }}</NAlert>
      <NSpin v-if="loading" class="mt-12 self-center" />
      <NAlert v-else-if="failure" type="error" title="任务加载失败">
        {{ failure }} <NButton text type="primary" @click="load">重试</NButton>
      </NAlert>
      <NAlert v-else-if="!access.eligible" type="info">
        任务仅对已登录的系统默认组用户开放，恢复默认组后即可继续参与。
      </NAlert>
      <template v-else>
        <NCard title="可参与任务">
          <template #header-extra>
            <NSelect v-model:value="selectedType" :options="typeOptions" class="w-36" />
          </template>
          <NEmpty v-if="!filteredTasks.length" class="my-8" description="暂无可参与的任务" />
          <div v-for="task in filteredTasks" :key="task.id" class="flex flex-col gap-4 py-4 first:pt-0 last:pb-0 sm:flex-row sm:items-center sm:justify-between">
            <div class="min-w-0 space-y-2 break-words">
              <div class="flex flex-wrap items-center gap-2">
                <h3 class="text-base font-medium">{{ task.title }}</h3>
                <NTag size="small" :bordered="false">{{ task.type === 'ad' ? '广告任务' : task.type === 'share' ? '图片分享' : '连续签到' }}</NTag>
                <NTag v-if="task.type !== 'checkin'" size="small" :bordered="false">{{ periodNames[task.period] }}</NTag>
              </div>
              <p v-if="task.description" class="whitespace-pre-wrap text-gray-500 dark:text-gray-300">{{ task.description }}</p>
              <div class="flex flex-wrap items-center gap-2">
                <NTag type="success" :bordered="false">{{ rewardText(task.reward_type, task.reward_config) }}</NTag>
                <span class="text-sm text-gray-500 dark:text-gray-300">{{ validity(task) }}</span>
              </div>
              <p class="text-xs text-gray-500 dark:text-gray-300">
                <template v-if="task.type === 'ad'">浏览广告 {{ task.countdown_seconds }} 秒</template>
                <template v-else-if="task.type === 'share'">上传并分享 {{ task.validator_config.required_photo_count || 1 }} 张新图片</template>
                <template v-else>连续签到 {{ task.validator_config.current_streak || 0 }}/{{ task.validator_config.streak_days || 0 }} 天</template>
                <template v-if="task.claims_remaining != null"> · 还可领取 {{ task.claims_remaining }} 次</template>
                <template v-if="task.active_until"> · 截止 {{ task.active_until }}</template>
              </p>
            </div>
            <NButton type="primary" :loading="action === task.id"
                     :disabled="!!action || (task.type === 'checkin' && task.validator_config.checked_in_today)"
                     @click="start(task)">
              {{ task.type === 'checkin' ? task.validator_config.checked_in_today ? '今日已签到' : '今日签到' : task.claim_status === 'pending' ? '继续任务' : '开始任务' }}
            </NButton>
          </div>
        </NCard>
        <NCard v-if="history.length" title="领取记录">
          <div v-for="record in history" :key="record.id" class="flex items-center justify-between gap-3 py-2">
            <div class="min-w-0 break-words">
              <div>{{ record.task_title }}</div>
              <div class="text-xs text-gray-500 dark:text-gray-300">{{ record.completed_at || record.started_at }}</div>
            </div>
            <NTag :type="record.status === 'completed' ? 'success' : 'default'">{{ statusNames[record.status || ''] }}</NTag>
          </div>
        </NCard>
      </template>
    </Content>
  </Layout>
  <NModal :show="!!active" preset="card" :title="active?.task.type === 'ad' ? active?.task.ad_title : '图片分享任务'" :style="{width: 'min(92vw, 580px)'}"
          :closable="!action && !sharing" :mask-closable="!action && !sharing" :close-on-esc="!action && !sharing"
          @update:show="show => { if (!show && !action && !sharing) close() }">
    <div v-if="active" class="space-y-4 break-words">
      <div v-if="active.task.type === 'ad' && active.task.ad_image_url" class="relative mx-auto inline-block max-w-full align-top">
        <a v-if="adUrl" :href="adUrl" target="_blank" rel="noopener noreferrer"
           :aria-label="`打开广告：${active.task.ad_title || active.task.title}`" class="block cursor-pointer"
           @click="recordClick">
          <img :src="active.task.ad_image_url" :alt="active.task.ad_title" class="block max-h-[42vh] max-w-full rounded-lg object-contain" />
        </a>
        <img v-else :src="active.task.ad_image_url" :alt="active.task.ad_title" class="block max-h-[42vh] max-w-full rounded-lg object-contain" />
        <span class="pointer-events-none absolute right-2 top-2 rounded-full bg-black/70 px-2.5 py-1 text-xs font-medium text-white shadow-lg backdrop-blur-sm" aria-hidden="true">
          {{ expired ? '已过期' : remaining ? `${remaining} 秒` : '可领奖' }}
        </span>
      </div>
      <p v-if="active.task.type === 'ad' && active.task.ad_text" class="whitespace-pre-wrap">{{ active.task.ad_text }}</p>
      <template v-if="active.task.type === 'share'">
        <p>上传至少 {{ active.task.validator_config.required_photo_count || 1 }} 张新图片，并生成无密码的本站图片分享。</p>
        <template v-if="!uploadedPhotoIds.length">
          <input type="file" multiple accept="image/*" class="w-full text-sm" @change="chooseShareFiles" />
          <NButton type="primary" :loading="sharing"
                   :disabled="remaining > 0 || shareFiles.length < (active.task.validator_config.required_photo_count || 1)"
                   @click="uploadSharePhotos">上传图片</NButton>
        </template>
        <template v-else>
          <NAlert type="success">已上传 {{ uploadedPhotoIds.length }} 张新图片。请继续创建图片分享。</NAlert>
          <NButton type="primary" :loading="sharing" @click="completeShare">创建公开分享并领取奖励</NButton>
        </template>
      </template>
      <NAlert v-if="active.task.reward_type !== 'capacity'" type="warning">
        领取后将进入临时奖励组，期间无法参加其他任务。恢复默认组后可继续参与。
      </NAlert>
      <div class="font-medium">{{ rewardText(active.task.reward_type, active.task.reward_config) }} · {{ validity(active.task) }}</div>
      <NProgress v-if="active.task.type === 'ad'" type="line" :percentage="progress" :show-indicator="false" />
      <div class="flex flex-wrap items-center justify-between gap-2">
        <span class="sr-only" aria-live="polite">
          {{ expired ? '本次计时已过期' : remaining ? `还需等待 ${remaining} 秒` : active.task.type === 'ad' ? '倒计时已结束' : '请完成上传并创建分享' }}
        </span>
        <span aria-hidden="true">
          {{ expired ? '本次计时已过期' : active.task.type === 'ad' ? (remaining ? '查看广告，倒计时结束后领取奖励' : '倒计时已结束') : '请完成上传并创建分享' }}
        </span>
        <NButton v-if="expired" @click="close">返回任务列表</NButton>
        <NButton v-else-if="active.task.type === 'ad'" type="primary" :loading="!!action" :disabled="remaining > 0" @click="complete">领取奖励</NButton>
      </div>
    </div>
  </NModal>
</template>
