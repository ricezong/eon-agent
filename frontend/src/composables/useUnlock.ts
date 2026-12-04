import { ref } from 'vue'

// 扫码解锁状态机，照搬 z-eon useUnlock：请求口令 → 轮询 status → unlocked。
interface ApiResult<T> {
  code: number
  msg: string
  data: T
}

interface UnlockCodeData {
  code: string
  expiresInSeconds: number
}

interface UnlockStatusData {
  unlocked: boolean
}

export interface UnlockStateOptions {
  fetchImpl?: typeof fetch
  pollIntervalMs?: number
  timeoutMs?: number
}

export function createUnlockState(options: UnlockStateOptions = {}) {
  const fetchImpl = options.fetchImpl ?? globalThis.fetch?.bind(globalThis)
  const pollIntervalMs = options.pollIntervalMs ?? 2000
  const timeoutMs = options.timeoutMs ?? 5 * 60 * 1000

  const unlocked = ref(false)
  const checking = ref(false)
  const checked = ref(false)
  const code = ref('')
  const expiresInSeconds = ref(0)
  const polling = ref(false)
  const error = ref('')
  let timer: ReturnType<typeof setTimeout> | undefined
  let deadline = 0
  let pendingCheck: Promise<boolean> | undefined

  async function readResult<T>(response: Response): Promise<T> {
    let payload: ApiResult<T> | undefined
    try {
      payload = await response.json() as ApiResult<T>
    } catch {
      throw new Error(`接口返回异常（${response.status}）`)
    }
    if (!response.ok || payload.code !== 200) {
      throw new Error(payload?.msg || `请求失败（${response.status}）`)
    }
    return payload.data
  }

  async function fetchStatus(): Promise<boolean> {
    if (!fetchImpl) {
      throw new Error('当前环境不支持网络请求')
    }
    const response = await fetchImpl('/api/auth/unlock/status', {
      credentials: 'include',
      headers: { Accept: 'application/json' },
    })
    const data = await readResult<UnlockStatusData>(response)
    return data.unlocked === true
  }

  async function checkStatus(): Promise<boolean> {
    checking.value = true
    error.value = ''
    try {
      const value = await fetchStatus()
      unlocked.value = value
      checked.value = true
      return value
    } catch (cause) {
      error.value = message(cause)
      checked.value = true
      return false
    } finally {
      checking.value = false
    }
  }

  async function ensureStatus(): Promise<boolean> {
    if (checked.value) {
      return unlocked.value
    }
    if (!pendingCheck) {
      pendingCheck = checkStatus().finally(() => {
        pendingCheck = undefined
      })
    }
    return pendingCheck
  }

  async function requestCode(): Promise<string> {
    if (!fetchImpl) {
      throw new Error('当前环境不支持网络请求')
    }
    error.value = ''
    const response = await fetchImpl('/api/auth/unlock/request', {
      method: 'POST',
      credentials: 'include',
      headers: { Accept: 'application/json' },
    })
    const data = await readResult<UnlockCodeData>(response)
    code.value = data.code
    expiresInSeconds.value = data.expiresInSeconds
    startPolling()
    return data.code
  }

  function startPolling() {
    stopPolling()
    if (unlocked.value) {
      return
    }
    polling.value = true
    error.value = ''
    deadline = Date.now() + timeoutMs
    void poll()
  }

  async function poll() {
    if (!polling.value) {
      return
    }
    if (Date.now() > deadline) {
      error.value = '验证超时，请重新获取口令'
      stopPolling()
      return
    }
    try {
      const value = await fetchStatus()
      if (value) {
        unlocked.value = true
        checked.value = true
        stopPolling()
        return
      }
    } catch (cause) {
      error.value = message(cause)
      stopPolling()
      return
    }
    timer = setTimeout(poll, pollIntervalMs)
  }

  function stopPolling() {
    polling.value = false
    if (timer) {
      clearTimeout(timer)
      timer = undefined
    }
  }

  return {
    unlocked,
    checking,
    checked,
    code,
    expiresInSeconds,
    polling,
    error,
    ensureStatus,
    checkStatus,
    requestCode,
    startPolling,
    stopPolling,
  }
}

const shared = createUnlockState()

export function useUnlock() {
  return shared
}

function message(cause: unknown): string {
  return cause instanceof Error ? cause.message : '网络异常，请稍后重试'
}