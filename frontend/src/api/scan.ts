// eon-scan 扫码/身份接口：同源 /api/auth，凭 EON_SESSION cookie，不带 Bearer。
interface Result<T> { code: number; msg: string; data: T }

async function scan<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(path, {
    credentials: 'include',
    headers: { Accept: 'application/json', ...(init?.body ? { 'Content-Type': 'application/json' } : {}) },
    ...init,
  })
  const payload = await res.json().catch(() => null) as Result<T> | null
  if (!res.ok || !payload || payload.code !== 200) {
    throw new Error(payload?.msg || `请求失败（${res.status}）`)
  }
  return payload.data
}

export function requestCode(): Promise<{ code: string; expiresInSeconds: number }> {
  return scan('/api/auth/unlock/request', { method: 'POST' })
}

export function fetchStatus(): Promise<{ unlocked: boolean }> {
  return scan('/api/auth/unlock/status')
}

export interface Identity { token: string; sub: string; expiresAt: number }

// 已确认会话换取身份 token；未确认返回 null。
export async function fetchIdentity(): Promise<Identity | null> {
  const res = await fetch('/api/auth/identity', { credentials: 'include', headers: { Accept: 'application/json' } })
  if (res.status === 401) return null
  const payload = await res.json().catch(() => null) as Result<Identity> | null
  if (!res.ok || !payload || payload.code !== 200) return null
  return payload.data
}