// 业务接口 HTTP 封装：自动带 Bearer token；401 scan_required 触发全局门禁。
const TOKEN_KEY = 'eon.identity.token'

export function getToken(): string | null {
  return localStorage.getItem(TOKEN_KEY)
}

export function setToken(token: string | null): void {
  if (token) localStorage.setItem(TOKEN_KEY, token)
  else localStorage.removeItem(TOKEN_KEY)
}

export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string) {
    super(message)
  }
}

let unauthorizedHandler: (() => void) | null = null
export function setUnauthorizedHandler(fn: () => void): void {
  unauthorizedHandler = fn
}

let quotaExhaustedHandler: (() => void) | null = null
export function setQuotaExhaustedHandler(fn: () => void): void {
  quotaExhaustedHandler = fn
}

export async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers)
  const token = getToken()
  if (token) headers.set('Authorization', `Bearer ${token}`)
  // FormData 由浏览器自设 multipart 边界，不能强加 JSON Content-Type。
  if (init.body && !(init.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }
  const res = await fetch(path, { ...init, headers })
  if (res.status === 401) {
    unauthorizedHandler?.()
    throw new ApiError(401, 'scan_required', '尚未完成扫码确认或凭证已失效')
  }
  if (!res.ok) {
    let code = 'error'
    let message = res.statusText
    try {
      const body = await res.json() as { code?: string; message?: string }
      code = body.code || code
      message = body.message || message
    } catch { /* 忽略非 JSON 错误体 */ }
    if (res.status >= 500 && message === res.statusText) message = '服务内部错误，请稍后重试'
    if (res.status === 402 && code === 'token_quota_exceeded') quotaExhaustedHandler?.()
    throw new ApiError(res.status, code, message)
  }
  // 202/204 等空响应体直接返回 undefined，避免 res.json() 抛错。
  const text = await res.text()
  if (!text) return undefined as T
  return JSON.parse(text) as T
}