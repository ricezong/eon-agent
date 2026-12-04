// 运维后管接口：管理员身份校验、用户额度列表与重置已消耗。
import { request } from './http'
import type { QuotaView } from './types'

export interface AdminMe {
  sub: string
}

export interface AdminUser {
  user_id: string
  total_quota_tokens: number
  used_tokens: number
  remaining_tokens: number
  exhausted: boolean
}

export function me(): Promise<AdminMe> {
  return request('/api/v1/admin/me')
}

export function users(query: string): Promise<AdminUser[]> {
  const suffix = query ? `?query=${encodeURIComponent(query)}` : ''
  return request(`/api/v1/admin/users${suffix}`)
}

export function reset(userId: string, reason: string): Promise<QuotaView> {
  return request(`/api/v1/admin/quota/${encodeURIComponent(userId)}/reset`, {
    method: 'POST',
    body: JSON.stringify({ reason }),
  })
}
