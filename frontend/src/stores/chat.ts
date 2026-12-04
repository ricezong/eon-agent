import { defineStore } from 'pinia'
import { computed, ref, watch } from 'vue'
import * as agent from '@/api/agent'
import { ApiError } from '@/api/http'
import { connectSse, type SseConnection } from '@/api/sse'
import type { AnswerItem, SessionDetail, SseFrame, TranscriptMessage } from '@/api/types'
import { useIdentityStore } from './identity'
import { useSessionsStore } from './sessions'
import { useUiStore } from './ui'
import { useQuotaStore } from './quota'
import { useMonitorStore } from './monitor'
import {
  applyFrame, buildHistoryItems, COMPACT_PENDING_KEY, createChatState, createInternals,
  resetForSession, resetLive, type StreamItem,
} from './chatReducer'

export type { StreamItem, ToolItem, TextItem, Phase, ToolStatus, Tone } from './chatReducer'

const LIVE_ONLY = Number.MAX_SAFE_INTEGER
const MAX_CONNS = 3
const SUBMIT_HINT_MS = 8_000
const INTERRUPT_FALLBACK_MS = 20_000

// 连接管理 + 流式归约 + 事务对账；transcript 是唯一真相，SSE 只维护当前 run 的实时覆盖层。
export const useChatStore = defineStore('chat', () => {
  const sessions = useSessionsStore()
  const identity = useIdentityStore()
  const ui = useUiStore()
  const quota = useQuotaStore()
  const monitor = useMonitorStore()

  const state = ref(createChatState())
  const internals = createInternals()
  /** 已加载 transcript 的渲染项，只在历史变化时重建。 */
  const historyItems = ref<StreamItem[]>([])
  /** 历史项 + 当前 run 的实时项；两者分离，delta 不会触碰历史。 */
  const items = computed(() => [...historyItems.value, ...state.value.live])
  /** 运行结束后最后一条正文的 key 与其所属本轮完整正文。 */
  const runCopyKey = ref<string | null>(null)
  const runCopyText = ref<string | null>(null)
  /** 正在手动压缩的会话集合：按会话隔离，切换会话不误禁新会话的按钮。 */
  const compactingIds = ref<Set<string>>(new Set())
  const compacting = computed(() =>
    sessions.currentId !== null && compactingIds.value.has(sessions.currentId))
  /** 会话详情加载中：此时 items 为空是中间态，不代表首页或无消息。 */
  const loadingSession = ref(false)

  const conns = new Map<string, SseConnection>()
  const connSeen = new Map<string, number>()
  let activeId: string | null = null
  let openSeq = 0
  let reconcileSeq = 0
  const sessionEpoch = ref(0) // 每次打开会话自增，供视图强制贴底
  const nextBeforeSeq = ref<number | null>(null) // 更早一页的上界（不含），与已加载历史同生命周期
  const earlierLoading = ref(false) // 更早一页正在加载

  // 运行态同步到会话列表，侧边栏 spinner 与禁删由此驱动；切换会话期间置闩避免瞬态误清。
  let switching = false
  watch(() => state.value.running, (running) => {
    if (activeId && !switching) sessions.setRunning(activeId, running)
    if (!running) flushSteers()
  })

  // 列表存在运行中会话时低频校正运行态（覆盖无连接会话跑完后的归位）。
  let runningPoll: ReturnType<typeof setInterval> | undefined
  watch(() => sessions.list.some((s) => s.running), (need) => {
    if (need && runningPoll === undefined) {
      runningPoll = setInterval(() => { void sessions.syncRunning() }, 15_000)
    } else if (!need && runningPoll !== undefined) {
      clearInterval(runningPoll)
      runningPoll = undefined
    }
  }, { immediate: true })

  function notifyFailure(cause: unknown): void {
    ui.showToast(cause instanceof Error ? cause.message : '操作失败，请稍后重试', 'error')
  }

  const contextPercent = computed(() => {
    const usage = state.value.context
    if (!usage || usage.usable_input <= 0) return 0
    return Math.min(100, Math.round((usage.used_input_tokens / usage.usable_input) * 100))
  })

  function dispose(): void {
    if (runningPoll !== undefined) clearInterval(runningPoll)
  }

  function clearRunCopy(): void {
    runCopyKey.value = null
    runCopyText.value = null
  }

  function setLiveStatus(key: string, text: string): void {
    state.value.live = state.value.live.filter((item) => item.key !== key)
    state.value.live.push({ key, kind: 'status', streaming: false, text, tone: 'normal', detail: null })
  }

  function removeLiveStatus(key: string): void {
    state.value.live = state.value.live.filter((item) => item.key !== key)
  }

  function markCompacting(id: string): void {
    const next = new Set(compactingIds.value)
    next.add(id)
    compactingIds.value = next
  }

  function unmarkCompacting(id: string): void {
    if (!compactingIds.value.has(id)) return
    const next = new Set(compactingIds.value)
    next.delete(id)
    compactingIds.value = next
  }

  // 本轮完整正文：最后一条用户消息之后的所有 agent 正文；只在非运行态暴露复制入口。
  function updateRunCopy(): void {
    if (state.value.running) {
      clearRunCopy()
      return
    }
    let lastUser = -1
    for (let i = items.value.length - 1; i >= 0; i--) {
      if (items.value[i].kind === 'user') {
        lastUser = i
        break
      }
    }
    const agents = items.value.slice(lastUser + 1)
      .filter((item): item is Extract<StreamItem, { kind: 'agent' }> => item.kind === 'agent' && !!item.text)
    const last = agents[agents.length - 1]
    runCopyKey.value = last?.key ?? null
    runCopyText.value = agents.length > 0 ? agents.map((item) => item.text).join('\n\n') : null
  }

  function dropConn(id: string): void {
    conns.get(id)?.close()
    conns.delete(id)
    connSeen.delete(id)
  }

  function closeSession(id: string): void {
    pendingSteers.value = []
    dropConn(id)
    if (activeId === id) {
      activeId = null
      state.value.connected = false
    }
  }

  function closeAll(): void {
    for (const conn of conns.values()) conn.close()
    conns.clear()
    connSeen.clear()
    activeId = null
    state.value.connected = false
  }

  async function refreshContext(): Promise<void> {
    if (!sessions.currentId) return
    state.value.context = await agent.getContext(sessions.currentId).catch(() => null)
  }

  // 保留当前实时层末尾的状态行（本轮完成/已中断），对账重建后补回。
  function trailingStatuses(): StreamItem[] {
    const preserved: StreamItem[] = []
    for (let i = state.value.live.length - 1; i >= 0 && state.value.live[i].kind === 'status'; i--) {
      preserved.unshift(state.value.live[i])
    }
    return preserved
  }

  // 用会话详情重建历史；对账时保留已加载的更早页与末尾状态行。
  function applyDetail(detail: SessionDetail, preserveStatus: boolean, preserveOlder: boolean): void {
    const preserved = preserveStatus ? trailingStatuses() : []
    const firstSeq = detail.messages[0]?.seq ?? Number.MAX_SAFE_INTEGER
    const older = preserveOlder ? state.value.history.filter((msg) => msg.seq < firstSeq) : []
    const history = older.length > 0 ? [...older, ...detail.messages] : detail.messages
    state.value.history = history
    historyItems.value = buildHistoryItems(history)
    resetLive(state.value, internals)
    state.value.live.push(...preserved)
    state.value.todos = detail.todos
    state.value.context = detail.context_usage
    // 待答与待审批只会随运行中的 run 存在：非运行态仍带 pending 说明快照已过期，按无卡片处理。
    state.value.question = detail.running ? detail.pending_question ?? null : null
    state.value.approval = detail.running ? detail.pending_approval ?? null : null
    state.value.running = detail.running
    state.value.phase = detail.running ? 'awaiting_model' : 'finished'
    state.value.needsReconcile = false
    state.value.needsContextRefresh = false
    // 游标取已加载历史的最早 seq；为 1 表示已到最早，无需再向上翻页。
    nextBeforeSeq.value = history[0] && history[0].seq > 1 ? history[0].seq : null
    updateRunCopy()
  }

  // 从最新页向前翻，直到覆盖已知历史（seq <= knownSeq + 1）或到达最早，避免长 run 对账出现缺口。
  async function fetchCovering(id: string, knownSeq: number): Promise<{ detail: SessionDetail; messages: TranscriptMessage[] }> {
    let before: number | undefined
    let detail: SessionDetail | null = null
    let messages: TranscriptMessage[] = []
    for (let pageNo = 0; pageNo < 50; pageNo++) {
      const page = await agent.getSession(id, before, 200)
      if (!detail) detail = page
      messages = [...page.messages, ...messages]
      const first = page.messages[0]?.seq
      if (page.next_before_seq === null || first === undefined || first <= knownSeq + 1) break
      before = page.next_before_seq
    }
    if (!detail) throw new Error('会话不存在')
    return { detail, messages }
  }

  // 运行结束/断线恢复后以 transcript 为准对账；期间若已开始新 run 则放弃，避免覆盖实时增量。
  async function reconcile(preserveStatus = true): Promise<void> {
    const id = activeId
    if (!id) return
    const seq = ++reconcileSeq
    const knownSeq = state.value.history.reduce((max, msg) => Math.max(max, msg.seq), 0)
    try {
      const { detail, messages } = await fetchCovering(id, knownSeq)
      if (seq !== reconcileSeq || activeId !== id || state.value.running
        || state.value.phase === 'submitting') return
      applyDetail({ ...detail, messages }, preserveStatus, true)
      sessions.detail = detail
    } catch {
      // 对账失败保留实时项；下次 run 结束会再次尝试。
    }
  }

  function afterFrame(): void {
    const current = state.value
    if (current.running) clearRunCopy() // 运行中不暴露复制入口（含其他标签页触发的 run_started）
    if (current.needsContextRefresh) {
      current.needsContextRefresh = false
      void refreshContext()
    }
    if (current.needsReconcile) {
      current.needsReconcile = false
      updateRunCopy() // 先按实时层给出复制入口，对账完成后以 transcript 为准再更新
      void reconcile(true)
    }
  }

  function ensureConn(id: string, fromStart: boolean): void {
    activeId = id
    if (conns.has(id)) {
      state.value.connected = true
      return
    }
    const conn = connectSse(id, {
      onEvent: (frame: SseFrame) => {
        // 非当前会话的连接也同步列表运行态，避免切走后 spinner 不归位。
        if (frame.env.type === 'run_started') sessions.setRunning(frame.env.session_id, true)
        if (frame.env.type === 'run_finished') {
          sessions.setRunning(frame.env.session_id, false)
          void quota.refresh()
          void monitor.refresh()
        }
        if (frame.env.type === 'monitor_updated') void monitor.refresh()
        if (frame.env.session_id !== activeId) return
        // 帧 id 回退＝服务重启后计数归零：旧水位会吞掉全部新帧，清零后按运行态处理。
        if (frame.id !== null) {
          const seen = connSeen.get(id)
          if (seen !== undefined && frame.id < seen && state.value.lastAppliedId > 0) {
            state.value.lastAppliedId = 0
            void recover()
          }
          connSeen.set(id, frame.id)
        }
        applyFrame(state.value, internals, frame)
        afterFrame()
      },
      onReset: () => { if (activeId === id) void recover() },
      onState: (online) => {
        if (activeId !== id) return
        state.value.connected = online
        if (online) void reconcileIfStale(id)
      },
      onHeartbeat: () => { if (activeId === id) state.value.connected = true },
      // 401：清 token 使 ready 由 true 变 false；重扫码后 AppShell 的 ready 监听重建连接与列表。
      // 404：会话已不存在，只丢弃连接，不重连。
      onTerminated: (status) => {
        dropConn(id)
        if (activeId === id) state.value.connected = false
        if (status === 401) {
          identity.clear()
          identity.openGate()
        }
      },
    }, fromStart ? 0 : LIVE_ONLY)
    conns.set(id, conn)
    if (conns.size > MAX_CONNS) {
      const oldest = conns.keys().next().value as string
      if (oldest !== id) closeSession(oldest)
    }
  }

  // 重连对账：本地仍 running 而服务端已结束（服务重启丢运行态）时按 transcript 重建并解锁输入。
  async function reconcileIfStale(id: string): Promise<void> {
    if (!state.value.running) return
    const knownSeq = state.value.history.reduce((max, msg) => Math.max(max, msg.seq), 0)
    const detail = await fetchCovering(id, knownSeq).catch(() => null)
    if (!detail || activeId !== id || detail.detail.running || !state.value.running) return
    applyDetail({ ...detail.detail, messages: detail.messages }, false, true)
    sessions.detail = detail.detail
    sessions.setRunning(id, false)
    state.value.live.push({
      key: `rc${Date.now()}`, kind: 'status', streaming: false,
      text: '服务已重启，已从会话记录恢复', tone: 'normal', detail: null,
    })
  }

  // stream_reset / 帧 id 回退：运行中保留实时项等结束对账；非运行态从 transcript 恢复。
  async function recover(): Promise<void> {
    const id = activeId
    if (!id) return
    state.value.lastAppliedId = 0
    if (state.value.running) return
    await reconcile(false)
    if (activeId !== id) return
    state.value.live.push({
      key: `r${Date.now()}`, kind: 'status', streaming: false,
      text: '连接已重置，已从会话记录恢复', tone: 'normal', detail: null,
    })
    updateRunCopy()
  }

  async function openSession(id: string): Promise<void> {
    pendingSteers.value = []
    const seq = ++openSeq
    switching = true
    activeId = id
    // 先清空再拉详情；这段窗口由 loadingSession 标记，视图不能当成首页。
    loadingSession.value = true
    resetForSession(state.value, internals)
    historyItems.value = []
    clearRunCopy()
    nextBeforeSeq.value = null
    // 右栏投影属于上一个会话，装载期间不能继续展示。
    monitor.clear()
    // transcript 尾页会重建历史，重开一条 live-only 连接，避免旧 SSE 回放造成重复。
    dropConn(id)
    try {
      // 投影与详情并行拉取；两者都带会话与版本校验，乱序响应不会串味。
      void monitor.load(id)
      await sessions.select(id)
      if (seq !== openSeq || activeId !== id) return
      if (sessions.detail) applyDetail(sessions.detail, false, false)
      sessions.setRunning(id, state.value.running)
      sessionEpoch.value += 1
      ensureConn(id, false)
    } finally {
      // 快速连续切换时，只有最后一次请求有权结束加载态。
      if (seq === openSeq) {
        switching = false
        loadingSession.value = false
      }
    }
  }

  /** 向上翻页：加载更早一页并只重建历史项；实时项不受影响。 */
  async function loadEarlier(): Promise<boolean> {
    const id = sessions.currentId
    const beforeSeq = nextBeforeSeq.value
    if (!id || beforeSeq === null || state.value.running || earlierLoading.value) return false
    earlierLoading.value = true
    try {
      const page = await agent.getSession(id, beforeSeq)
      // 请求期间若发生会话切换或重建（游标已变），旧页作废，避免前插到新历史里造成缺口。
      if (sessions.currentId !== id || nextBeforeSeq.value !== beforeSeq) return false
      nextBeforeSeq.value = page.next_before_seq
      if (page.messages.length === 0) return false
      const known = new Set(state.value.history.map((msg) => msg.seq))
      const fresh = page.messages.filter((msg) => !known.has(msg.seq))
      if (fresh.length === 0) return false
      state.value.history = [...fresh, ...state.value.history]
      historyItems.value = buildHistoryItems(state.value.history)
      updateRunCopy()
      return true
    } catch {
      return false
    } finally {
      earlierLoading.value = false
    }
  }

  function newChat(): void {
    pendingSteers.value = []
    switching = true
    activeId = null
    loadingSession.value = false
    resetForSession(state.value, internals)
    historyItems.value = []
    clearRunCopy()
    state.value.connected = false
    sessions.currentId = null
    sessions.detail = null
    nextBeforeSeq.value = null
    monitor.clear()
    switching = false
    sessionEpoch.value += 1
  }

  async function send(message: string, uploads: string[] = [], targetSessionId?: string): Promise<boolean> {
    const text = message.trim()
    if ((!text && uploads.length === 0) || state.value.running || compacting.value) return false
    clearRunCopy()
    state.value.phase = 'submitting'
    // 提交后长时间无 run_started 时给出提示，避免界面看似无响应。
    window.setTimeout(() => {
      if (state.value.phase === 'submitting') {
        state.value.phase = 'awaiting_model'
        ui.showToast('请求已提交，服务响应较慢，请稍候', 'info')
      }
    }, SUBMIT_HINT_MS)
    try {
      const existing = sessions.currentId
      const target = targetSessionId ?? existing
      if (existing) ensureConn(existing, false)
      const accepted = await agent.chat(text, target ?? undefined, uploads)
      handleAccepted(accepted, !existing)
      return true
    } catch (cause) {
      state.value.phase = 'finished'
      state.value.running = false
      notifyFailure(cause)
      return false
    }
  }

  // 待插入的引导横栏：运行中输入并发送时生成，插入或删除后移除。
  const pendingSteers = ref<{ id: string; text: string }[]>([])
  let steerSeq = 0

  function addSteer(text: string): void {
    const value = text.trim()
    if (!value || !state.value.running) return
    steerSeq += 1
    pendingSteers.value = [...pendingSteers.value, { id: `steer-${steerSeq}`, text: value }]
  }

  function removeSteer(id: string): void {
    pendingSteers.value = pendingSteers.value.filter((row) => row.id !== id)
  }

  // 点插入：走 steer 接口；run 已结束时回退为普通消息发送。
  async function insertSteer(id: string): Promise<void> {
    const row = pendingSteers.value.find((item) => item.id === id)
    const sid = sessions.currentId
    if (!row || !sid) return
    try {
      await agent.steer(sid, row.text)
      removeSteer(id)
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 409) {
        removeSteer(id)
        void send(row.text)
      } else {
        notifyFailure(cause)
      }
    }
  }

  // 运行结束：未插入的横栏合并成一条消息发出，避免输入丢失。
  function flushSteers(): void {
    const rows = pendingSteers.value
    if (!rows.length) return
    pendingSteers.value = []
    if (!sessions.currentId) return
    void send(rows.map((row) => row.text).join(String.fromCharCode(10)))
  }

  function handleAccepted(accepted: { session_id: string; title: string }, isNew: boolean): void {
    sessions.upsertSummary(accepted.session_id, accepted.title)
    if (!isNew) return
    sessions.currentId = accepted.session_id
    activeId = accepted.session_id
    resetForSession(state.value, internals)
    historyItems.value = []
    clearRunCopy()
    state.value.phase = 'submitting'
    nextBeforeSeq.value = null
    sessionEpoch.value += 1
    ensureConn(accepted.session_id, true)
    // 新会话同样装载监控投影：发送建的会话不走 openSession，缺这一步 activeId 为空，运行期 refresh 全部空转。
    void monitor.load(accepted.session_id)
    // 新会话同步详情，顶栏与右栏才能拿到标题/上下文，而不是停留在「新会话」。
    void sessions.loadDetail(accepted.session_id).catch(() => undefined)
  }

  async function interrupt(): Promise<void> {
    const id = sessions.currentId
    if (!id) return
    try {
      await agent.interrupt(id)
      // 中断若因断线收不到 run_finished，超时后解锁输入，避免永久卡在 running；仅作用于发起时的会话。
      window.setTimeout(() => {
        if (activeId !== id || !state.value.running) return
        state.value.running = false
        state.value.phase = 'finished'
        ui.showToast('已请求中断；若任务仍在运行，请刷新会话', 'info')
      }, INTERRUPT_FALLBACK_MS)
    } catch (cause) {
      notifyFailure(cause)
    }
  }

  async function answerQuestion(answers: AnswerItem[]): Promise<void> {
    if (!sessions.currentId || !state.value.question) return
    try {
      await agent.answer(sessions.currentId, state.value.question.question_id, answers)
      state.value.question = null
    } catch (cause) {
      notifyFailure(cause)
    }
  }

  async function resolveApproval(allowed: boolean): Promise<void> {
    const id = sessions.currentId
    if (!id || !state.value.approval) return
    // 先本地关闭卡片：超时自动拒绝事件到达时卡片仍在，才推「超时」状态行，避免与用户裁决竞态。
    const pending = state.value.approval
    state.value.approval = null
    try {
      await agent.approve(id, pending.call_id, allowed)
    } catch (cause) {
      if (activeId === id) state.value.approval = pending
      notifyFailure(cause)
    }
  }

  async function compactContext(): Promise<void> {
    const id = sessions.currentId
    if (!id || compactingIds.value.has(id) || state.value.running) return
    markCompacting(id)
    setLiveStatus(COMPACT_PENDING_KEY, '正在压缩上下文…')
    try {
      try {
        await agent.compact(id)
      } catch (cause) {
        if (sessions.currentId === id) removeLiveStatus(COMPACT_PENDING_KEY)
        notifyFailure(cause)
        return
      }
      // 压缩事件经 SSE 推流内状态行；这里同步用量与回顾，右栏摘要立即刷新。
      if (sessions.currentId === id) {
        await Promise.all([refreshContext(), sessions.loadDetail(id)]).catch(() => undefined)
      }
    } finally {
      unmarkCompacting(id)
      if (sessions.currentId === id) {
        const pending = state.value.live.find((item) => item.key === COMPACT_PENDING_KEY)
        if (pending && pending.kind === 'status') pending.text = '上下文压缩已结束' // SSE 未到达时兜底
      }
    }
  }

  return {
    items,
    phase: computed(() => state.value.phase),
    running: computed(() => state.value.running),
    connected: computed(() => state.value.connected),
    todos: computed(() => state.value.todos),
    approval: computed(() => state.value.approval),
    question: computed(() => state.value.question),
    context: computed(() => state.value.context),
    hasMoreBefore: computed(() => nextBeforeSeq.value !== null),
    earlierLoading: computed(() => earlierLoading.value),
    sessionEpoch: computed(() => sessionEpoch.value),
    runCopyKey: computed(() => runCopyKey.value),
    runCopyText: computed(() => runCopyText.value),
    compacting,
    contextPercent,
    pendingSteers,
    loadingSession,
    openSession, newChat, loadEarlier, send, interrupt, answerQuestion, resolveApproval, compactContext,
    addSteer, removeSteer, insertSteer,
    refreshContext, closeSession, closeAll, dispose,
  }
})
