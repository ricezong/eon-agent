// 会话级 SSE：fetch + ReadableStream 读取（需 Authorization 与 Last-Event-ID，EventSource 不可用）。
// 断线自动重连并带 Last-Event-ID 增量回放；stream_reset 时清零回放起点。
import { getToken } from './http'
import type { SseEnvelope, SseFrame } from './types'

export interface SseHandlers {
  onEvent: (frame: SseFrame) => void
  onReset?: (reason: string) => void
  onState?: (connected: boolean) => void
  onHeartbeat?: () => void
  /** 服务端终态拒绝（401 未认证 / 404 会话不存在）后不再重连，调用方据此丢弃连接并按状态处理。 */
  onTerminated?: (status: number) => void
}

export interface SseConnection { close: () => void }

export function connectSse(sessionId: string, handlers: SseHandlers, initialLastEventId = 0): SseConnection {
  // 哨兵(MAX)仅用于首次跳过回放；收到真实帧 id 后锚定，断线重连才能增量补回丢失事件。
  let anchored = initialLastEventId !== Number.MAX_SAFE_INTEGER
  let closed = false
  let retry = 0
  let lastEventId = initialLastEventId
  let controller = new AbortController()
  // 静默看门狗：代理/网络可能吞掉上游断开的 RST 使流挂起；超过 3 个心跳周期无帧即主动 abort 重连。
  let lastActivity = Date.now()
  const watchdog = setInterval(() => {
    if (Date.now() - lastActivity > 45_000) {
      lastActivity = Date.now()
      handlers.onState?.(false)
      controller.abort()
    }
  }, 5_000)

  function handleFrame(frame: string): void {
    lastActivity = Date.now()
    let id: string | null = null
    let data = ''
    let commentOnly = true
    for (const line of frame.split('\n')) {
      const text = line.trimEnd()
      if (!text || text.startsWith(':')) continue
      commentOnly = false
      if (text.startsWith('id:')) id = text.slice(3).trim()
      else if (text.startsWith('data:')) data += text.slice(5).trim()
    }
    // 后端心跳是 SSE 注释帧，不是业务事件；用于连接活性与静默检测。
    if (commentOnly) {
      handlers.onHeartbeat?.()
      return
    }

    let frameId: number | null = null
    if (id) {
      const parsed = Number.parseInt(id, 10)
      if (!Number.isNaN(parsed)) {
        frameId = parsed
        if (!anchored) {
          lastEventId = parsed
          anchored = true
        } else {
          lastEventId = Math.max(lastEventId, parsed)
        }
      }
    }
    if (!data) return
    let env: SseEnvelope
    try {
      env = JSON.parse(data) as SseEnvelope
    } catch {
      return
    }
    if (env.type === 'stream_reset') {
      // 回放缓冲不可用：回到 live-only，由上层按 transcript 重建，避免全量回放重复。
      lastEventId = Number.MAX_SAFE_INTEGER
      anchored = false
      handlers.onReset?.(String(env.data?.reason ?? ''))
      return
    }
    handlers.onEvent({ env, id: frameId })
  }

  async function run(): Promise<void> {
    while (!closed) {
      controller = new AbortController()
      try {
        const headers: Record<string, string> = { Accept: 'text/event-stream' }
        const token = getToken()
        if (token) headers.Authorization = `Bearer ${token}`
        if (lastEventId > 0) headers['Last-Event-ID'] = String(lastEventId)
        const res = await fetch(`/api/v1/sessions/${sessionId}/events`, { headers, signal: controller.signal })
        // 连接已被调用方关闭：不再投递状态与终态回调，避免旧连接的 401 清掉刚换到的新凭证。
        if (closed) return
        if (res.status === 401) {
          clearInterval(watchdog)
          handlers.onState?.(false)
          handlers.onTerminated?.(401)
          return
        }
        // 会话已不存在：停止重连。
        if (res.status === 404) {
          clearInterval(watchdog)
          handlers.onState?.(false)
          handlers.onTerminated?.(404)
          return
        }
        if (!res.ok || !res.body) throw new Error(`SSE ${res.status}`)
        lastActivity = Date.now()
        handlers.onState?.(true)
        retry = 0
        const reader = res.body.getReader()
        const decoder = new TextDecoder()
        let buffer = ''
        for (;;) {
          const { done, value } = await reader.read()
          if (done) break
          buffer += decoder.decode(value, { stream: true })
          let idx = buffer.indexOf('\n\n')
          while (idx >= 0) {
            const frame = buffer.slice(0, idx)
            buffer = buffer.slice(idx + 2)
            handleFrame(frame)
            idx = buffer.indexOf('\n\n')
          }
        }
        handlers.onState?.(false)
      } catch {
        if (closed) return
        handlers.onState?.(false)
      }
      if (closed) return
      retry += 1
      await new Promise((r) => setTimeout(r, Math.min(1000 * retry, 5000)))
    }
  }

  void run()
  return {
    close: () => {
      closed = true
      clearInterval(watchdog)
      controller.abort()
    },
  }
}
