import axios from 'axios'
import {ref} from 'vue'
import {defineStore} from 'pinia'
import {useUserStore} from '@/stores/user'
import {getGroup} from '@/api'
import {useConfigStore} from '@/stores/config'

export type TaskRewardConfig = {
  capacity_kib?: number
  group_id?: number
  group_name?: string
  duration_seconds?: number
  delay_seconds?: number
}

export type TaskType = 'ad' | 'share' | 'checkin'

export type MoxtuTask = {
  id: number
  slug: string
  title: string
  description?: string
  type: TaskType
  validator_config: {
    required_photo_count?: number
    streak_days?: number
    current_streak?: number
    checked_in_today?: boolean
  }
  ad_image_url?: string
  ad_title?: string
  ad_text?: string
  ad_url?: string
  countdown_seconds: number
  period: 'once' | 'daily' | 'weekly' | 'monthly'
  max_claims: number
  reward_type: 'capacity' | 'group' | 'combined'
  reward_config: TaskRewardConfig
  active_from?: string
  active_until?: string
  enabled: boolean
  sort: number
  claim_status?: string
  claims_remaining?: number | null
}

export type TaskClaim = {
  id?: number
  user_id?: number
  username?: string
  clicked_at?: string
  task_id?: number
  task_title?: string
  period_key?: string
  status?: string
  started_at?: string
  eligible_at?: string
  expires_at?: string
  completed_at?: string
}

export type RewardRow = {
  id: number
  user_id?: number
  username?: string
  task_title?: string
  reward_type: string
  starts_at?: string
  expires_at?: string
  status?: string
  metadata?: TaskRewardConfig
  can_revoke?: boolean
}

const http = axios.create({
  baseURL: '/api/moxtu',
  headers: {Accept: 'application/json'},
  withXSRFToken: true,
})

http.interceptors.request.use((config) => {
  const token = useUserStore().token
  if (token) config.headers.Authorization = `Bearer ${token}`
  return config
})

export function errorText(error: unknown) {
  if (axios.isAxiosError(error)) {
    const data = error.response?.data
    const detail = Object.values(data?.errors ?? {}).flat()[0]
    return String(detail || data?.message || '请求失败，请稍后再试')
  }
  return error instanceof Error ? error.message : '请求失败，请稍后再试'
}

export const periodNames = {
  once: '仅一次', daily: '每日一次', weekly: '每周一次', monthly: '每月一次',
}
export const statusNames: Record<string, string> = {
  pending: '进行中', completed: '已领取', rejected: '已拒绝', expired: '已过期',
  granted: '已发放', revoked: '已作废', scheduled: '待生效',
}

export function durationText(seconds: number) {
  if (!seconds) return '永久有效'
  if (seconds % 86400 === 0) return `${seconds / 86400} 天`
  if (seconds % 3600 === 0) return `${seconds / 3600} 小时`
  if (seconds % 60 === 0) return `${seconds / 60} 分钟`
  return `${seconds} 秒`
}

export function rewardText(type: string, config: TaskRewardConfig) {
  const parts = []
  if (type !== 'group' && config?.capacity_kib) {
    const value = Number(config.capacity_kib)
    parts.push(value % 1024 === 0 ? `+${value / 1024} MiB` : `+${value} KiB`)
  }
  if (type !== 'capacity') parts.push(config?.group_name || '上传权益')
  return parts.join(' · ') || '容量奖励'
}

export const useTaskAccess = defineStore('moxtu-access', () => {
  const user = useUserStore()
  const site = useConfigStore()
  const eligible = ref(false)
  const admin = ref(false)
  let pending: Promise<void> | undefined
  let owner: string | null = null
  async function refresh() {
    const token = user.token
    if (owner !== token || !user.isLoggedIn) {
      eligible.value = admin.value = false
      owner = token
      pending = undefined
    }
    if (!user.isLoggedIn || !token) return
    if (!pending) {
      pending = taskApi.access().then(result => {
        if (token !== user.token) return
        eligible.value = result.eligible
        admin.value = result.is_admin
      }).catch(error => {
        if (token === user.token) eligible.value = admin.value = false
        throw error
      }).finally(() => {
        if (owner === token) pending = undefined
      })
    }
    return pending
  }
  async function refreshBenefits() {
    await Promise.all([refresh(), user.fetchUserProfile(), getGroup().then(result => {
      if (result.data?.status === 'success') site.setGroup(result.data.data)
    })])
  }
  return {eligible, admin, refresh, refreshBenefits}
})

const nativeHttp = axios.create({
  baseURL: '/api/v2',
  headers: {Accept: 'application/json'},
  withXSRFToken: true,
})

nativeHttp.interceptors.request.use((config) => {
  const token = useUserStore().token
  if (token) config.headers.Authorization = `Bearer ${token}`
  return config
})

function unwrap<T>(response: {data: {status?: string; data?: T; message?: string}}): T {
  if (response.data?.status !== 'success') {
    throw new Error(response.data?.message || '请求失败')
  }
  return response.data.data as T
}

export const taskApi = {
  async access() {
    return unwrap<{is_admin: boolean; eligible: boolean}>(await http.get('/access'))
  },
  async list() {
    return unwrap<MoxtuTask[]>(await http.get('/tasks'))
  },
  async history() {
    return unwrap<TaskClaim[]>(await http.get('/tasks/history'))
  },
  async start(taskId: number, type: TaskType = 'ad') {
    const endpoint = type === 'share' ? 'share-session' : 'ad-session'
    return unwrap<{
      task: MoxtuTask
      session_token: string
      server_time?: number
      eligible_at?: number
      expires_at?: number
    }>(await http.post(`/tasks/${taskId}/${endpoint}`))
  },
  async click(taskId: number, sessionToken: string) {
    return unwrap<{clicked: boolean}>(await http.post(`/tasks/${taskId}/click`, {session_token: sessionToken}))
  },
  async complete(taskId: number, sessionToken: string) {
    return unwrap<{rewards: unknown[]}>(await http.post(`/tasks/${taskId}/complete`, {session_token: sessionToken}))
  },
  async shareComplete(taskId: number, sessionToken: string, shareId: number) {
    return unwrap<{rewards: unknown[]}>(await http.post(`/tasks/${taskId}/share-complete`, {
      session_token: sessionToken,
      share_id: shareId,
    }))
  },
  async checkIn(taskId: number) {
    try {
      return unwrap<{
        checked_in_today: boolean
        already_checked_in?: boolean
        streak_days: number
        streak_target: number
        rewarded: boolean
        rewards?: unknown[]
      }>(await http.post(`/tasks/${taskId}/check-in`))
    } catch (error) {
      const data = axios.isAxiosError(error) ? error.response?.data as {
        message?: string
        already_checked_in?: boolean
        data?: {already_checked_in?: boolean}
      } | undefined : undefined
      if (axios.isAxiosError(error) && error.response?.status === 409
        && (data?.already_checked_in || data?.data?.already_checked_in || data?.message?.includes('已签到'))) {
        return {checked_in_today: true, already_checked_in: true, streak_days: 0, streak_target: 0, rewarded: false}
      }
      throw error
    }
  },
  async uploadPhotos(files: File[]) {
    const response = await getGroup()
    const data = response.data?.data
    const storageId = data?.storages?.find((storage: {provider?: string; id?: number}) => storage.provider === 'local')?.id
      ?? data?.storages?.[0]?.id
    if (!storageId) throw new Error('没有可用的存储策略')
    const photoIds: number[] = []
    for (const file of files) {
      const body = new FormData()
      body.append('file', file)
      body.append('storage_id', String(storageId))
      body.append('is_public', '0')
      const upload = await nativeHttp.post('/upload', body)
      const photoId = upload.data?.data?.id
      if (!photoId) throw new Error(upload.data?.message || '图片上传失败')
      photoIds.push(Number(photoId))
    }
    return photoIds
  },
  async createPhotoShare(photoIds: number[]) {
    const share = await nativeHttp.post('/user/shares', {
      type: 'photo',
      ids: photoIds,
      password: '',
    })
    const shareId = share.data?.data?.id
    if (!shareId) throw new Error(share.data?.message || '图片分享创建失败')
    return Number(shareId)
  },
  async adminTasks() {
    return unwrap<MoxtuTask[]>(await http.get('/admin/tasks'))
  },
  async adminGroups() {
    return unwrap<Array<{id: number; name: string; limit_concurrent_upload: number; limit_per_minute: number}>>(
      await http.get('/admin/groups'),
    )
  },
  async saveAdminTask(task: FormData, id?: number) {
    if (id) task.append('_method', 'PUT')
    return unwrap<MoxtuTask>(await http.post(id ? `/admin/tasks/${id}` : '/admin/tasks', task))
  },
  async deleteAdminTask(id: number) {
    return unwrap<{deleted: boolean}>(await http.delete(`/admin/tasks/${id}`))
  },
  async setAdminTaskEnabled(id: number, enabled: boolean) {
    return unwrap<MoxtuTask>(await http.post(`/admin/tasks/${id}/${enabled ? 'enable' : 'disable'}`))
  },
  async adminClaims() {
    return unwrap<TaskClaim[]>(await http.get('/admin/claims'))
  },
  async adminRewards() {
    return unwrap<RewardRow[]>(await http.get('/admin/rewards'))
  },
  async revokeReward(id: number) {
    return unwrap<RewardRow>(await http.post(`/admin/rewards/${id}/revoke`))
  },
}
