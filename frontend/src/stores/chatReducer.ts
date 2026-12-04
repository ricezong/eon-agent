import type {
  ApprovalRequestedData, ContextUsage, ContentRefView, QuestionAskedData,
  SseFrame, Todo, ToolView, TranscriptMessage,
} from '@/api/types'
import { formatArgs, normalizeToolView, plainContent } from '@/utils/toolPresentation'

// SSE 帧 → 渲染模型的唯一归约入口。实时层按 (turn, block_index) 定位内容块；
// 历史层由 transcript 消息纯构建；两者在 store 中拼接，互不覆盖。

export type Phase = 'idle' | 'submitting' | 'awaiting_model' | 'thinking' | 'streaming' | 'preparing_tool' | 'running_tool' | 'finished'
export type ToolStatus = 'preparing' | 'running' | 'success' | 'failed' | 'denied'
export type Tone = 'normal' | 'warn' | 'error'

/** 手动压缩的本地进行中状态行；完成后由 context_compacted 替换。 */
export const COMPACT_PENDING_KEY = 'compact-pending'

interface BaseItem {
  key: string
  streaming: boolean
}

export type StreamItem =
  | (BaseItem & { kind: 'user'; text: string; content: ContentRefView[] })
  | (BaseItem & { kind: 'agent'; text: string })
  | (BaseItem & { kind: 'thinking'; text: string })
  | (BaseItem & {
      kind: 'tool'; id: string; name: string; status: ToolStatus; content: string
      args: string | null; view: ToolView | null; truncated: boolean
      startedAt: number; durationMs: number | null
    })
  | (BaseItem & { kind: 'status'; text: string; tone: Tone; detail: string | null })

export type ToolItem = Extract<StreamItem, { kind: 'tool' }>
export type TextItem = Extract<StreamItem, { kind: 'agent' | 'thinking' }>

export interface ChatState {
  /** 已加载的 transcript 消息（升序），向上翻页时向前拼接。 */
  history: TranscriptMessage[]
  /** 当前 run 的实时项，run 结束对账后清空。 */
  live: StreamItem[]
  phase: Phase
  running: boolean
  connected: boolean
  todos: Todo[]
  approval: ApprovalRequestedData | null
  question: QuestionAskedData | null
  context: ContextUsage | null
  /** 已应用的 SSE 帧 id 水位，用于重连回放去重。 */
  lastAppliedId: number
  /** run 结束后待用 transcript 对账。 */
  needsReconcile: boolean
  needsContextRefresh: boolean
}

/** 归约中间态：不进 Vue 响应式树。 */
export interface ChatInternals {
  /** block key（turn:index）→ 文本项或工具项。 */
  blocks: Map<string, TextItem | ToolItem>
  /** tool_call_id → 工具项。 */
  tools: Map<string, ToolItem>
}

export function createChatState(): ChatState {
  return {
    history: [],
    live: [],
    phase: 'idle',
    running: false,
    connected: false,
    todos: [],
    approval: null,
    question: null,
    context: null,
    lastAppliedId: 0,
    needsReconcile: false,
    needsContextRefresh: false,
  }
}

export function createInternals(): ChatInternals {
  return { blocks: new Map(), tools: new Map() }
}

/** 清空会话级状态（切换/新建会话）。 */
export function resetForSession(state: ChatState, internals: ChatInternals): void {
  state.history = []
  resetLive(state, internals)
  state.phase = 'idle'
  state.running = false
  state.todos = []
  state.approval = null
  state.question = null
  state.context = null
  state.lastAppliedId = 0
  state.needsReconcile = false
  state.needsContextRefresh = false
}

/** 清空当前 run 的实时项与索引（新 run 或对账后）。 */
export function resetLive(state: ChatState, internals: ChatInternals): void {
  state.live = []
  internals.blocks.clear()
  internals.tools.clear()
}

const s = (v: unknown, fallback = ''): string =>
  typeof v === 'string' ? v : v == null ? fallback : String(v)
const n = (v: unknown, fallback = 0): number =>
  typeof v === 'number' && Number.isFinite(v) ? v : fallback
const isTruthy = (v: unknown): boolean => v === true
const contentRefs = (v: unknown): ContentRefView[] =>
  Array.isArray(v)
    ? v.filter((row): row is ContentRefView =>
        typeof row === 'object' && row !== null
        && typeof (row as ContentRefView).kind === 'string'
        && typeof (row as ContentRefView).path === 'string'
        && typeof (row as ContentRefView).media_type === 'string')
    : []
const TOOL_STATUSES: ToolStatus[] = ['preparing', 'running', 'success', 'failed', 'denied']

const kTokens = (v: number): string => (v >= 1000 ? `${(v / 1000).toFixed(1)}k` : String(v))

const REASON_TEXT: Record<string, string> = {
  end_turn: '本轮完成',
  aborted: '已中断',
  error: '运行出错',
  max_turns: '达到步数上限',
  max_output_tokens: '达到输出上限',
  max_tokens: '达到输出上限',
  refusal: '模型拒答',
}

function keyOf(frame: SseFrame, prefix: string): string {
  return `${prefix}${frame.id ?? `${frame.env.turn ?? 0}:${Date.now()}`}`
}

/** 块键：同一次 run 内由 turn + block_index 唯一定位，缺失 start 也能归位。 */
function blockKey(turn: number, index: number): string {
  return `b${turn}:${index}`
}

function pushTextBlock(state: ChatState, internals: ChatInternals, turn: number, index: number,
                       kind: 'agent' | 'thinking'): TextItem {
  const key = blockKey(turn, index)
  state.live.push({ key, kind, streaming: true, text: '' })
  const stored = state.live[state.live.length - 1] as TextItem
  internals.blocks.set(key, stored)
  return stored
}

function ensureTool(state: ChatState, internals: ChatInternals, id: string, name: string,
                    args: string | null): ToolItem {
  const found = internals.tools.get(id)
  if (found) {
    if (name && !found.name) found.name = name
    if (args && !found.args) found.args = args
    return found
  }
  const item: ToolItem = {
    key: `t${id}`, kind: 'tool', streaming: false,
    id, name, status: 'running', content: '', args, view: null, truncated: false,
    startedAt: Date.now(), durationMs: null,
  }
  state.live.push(item)
  // 响应式数组的索引才是代理对象，后续改字段才会触发更新。
  const stored = state.live[state.live.length - 1] as ToolItem
  internals.tools.set(id, stored)
  return stored
}

function closeStreaming(state: ChatState): void {
  for (let i = state.live.length - 1; i >= 0; i--) {
    const item = state.live[i]
    if (item.kind === 'agent' || item.kind === 'thinking') {
      item.streaming = false
      if (!item.text) state.live.splice(i, 1) // 空块不留在渲染列表
    }
  }
}

/**
 * 应用一帧 SSE。返回是否真正应用（false 表示被水位去重）。
 * 文本增量直接写入对应块，不再经过二次缓冲层。
 */
export function applyFrame(state: ChatState, internals: ChatInternals, frame: SseFrame): boolean {
  if (frame.id !== null && frame.id <= state.lastAppliedId) return false
  if (frame.id !== null) state.lastAppliedId = frame.id

  const env = frame.env
  const d: Record<string, unknown> = env.data ?? {}
  const type = env.type
  const turn = env.turn ?? 0

  switch (type) {
    case 'user_message':
      state.live.push({
        key: keyOf(frame, 'u'), kind: 'user', streaming: false,
        text: s(d.text), content: contentRefs(d.content),
      })
      break

    case 'run_started':
      // 新 run 的 turn 从 1 重新计数：清空上一轮实时层，避免块键复用到旧内容。
      resetLive(state, internals)
      state.running = true
      state.phase = 'awaiting_model'
      state.needsReconcile = false
      break

    case 'turn_started':
      state.phase = 'awaiting_model'
      break

    case 'tool_preparing':
      // 工具参数还在缓冲，工具块尚未提交；只更新等待提示，不创建工具项。
      if (state.phase !== 'running_tool') state.phase = 'preparing_tool'
      break

    case 'message_start':
      closeStreaming(state)
      state.phase = 'streaming'
      break

    case 'content_block_start': {
      const index = n(d.block_index, -1)
      const blockType = s(d.block_type)
      const key = blockKey(turn, index)
      if (internals.blocks.has(key)) break // 增量先于 start 到达时已建块
      if (blockType === 'thinking' || blockType === 'text') {
        pushTextBlock(state, internals, turn, index, blockType === 'thinking' ? 'thinking' : 'agent')
        state.phase = blockType === 'thinking' ? 'thinking' : 'streaming'
      } else if (blockType === 'tool_use') {
        const id = s(d.tool_call_id)
        if (id) {
          const item = ensureTool(state, internals, id, s(d.name), null)
          item.status = 'preparing'
          internals.blocks.set(key, item)
        }
        state.phase = 'preparing_tool'
      }
      break
    }

    case 'content_block_delta': {
      const index = n(d.block_index, -1)
      const kind = s(d.kind)
      const delta = s(d.delta)
      if (kind === 'input_json_delta') {
        const id = s(d.tool_call_id)
        if (id) {
          const tool = ensureTool(state, internals, id, '', null)
          tool.args = (tool.args ?? '') + delta
        }
        break
      }
      if (!delta) break
      const key = blockKey(turn, index)
      let item = internals.blocks.get(key)
      if (!item || item.kind === 'tool') {
        item = pushTextBlock(state, internals, turn, index, kind.includes('thinking') ? 'thinking' : 'agent')
      }
      item.text += delta
      item.streaming = true
      state.phase = item.kind === 'thinking' ? 'thinking' : 'streaming'
      break
    }

    case 'content_block_stop': {
      const key = blockKey(turn, n(d.block_index, -1))
      const item = internals.blocks.get(key)
      if (item) {
        item.streaming = false
        if (item.kind !== 'tool' && !item.text) {
          const index = state.live.indexOf(item)
          if (index >= 0) state.live.splice(index, 1)
          internals.blocks.delete(key)
        }
      }
      break
    }

    case 'tool_started': {
      const id = s(d.tool_call_id)
      const name = s(d.name)
      const item = ensureTool(state, internals, id, name, null)
      item.args = formatArgs(item.args) ?? item.args
      if (item.status === 'preparing') item.status = 'running'
      state.phase = 'running_tool'
      break
    }

    case 'tool_finished': {
      const id = s(d.tool_call_id)
      const name = s(d.name)
      const rawStatus = s(d.status)
      const status: ToolStatus = TOOL_STATUSES.includes(rawStatus as ToolStatus)
        ? rawStatus as ToolStatus : 'failed'
      const item = ensureTool(state, internals, id, name, null)
      item.status = status
      item.content = s(d.content)
      item.view = normalizeToolView(d.tool_view)
      item.truncated = isTruthy(d.content_truncated)
      item.durationMs = Date.now() - item.startedAt
      state.phase = 'awaiting_model'
      break
    }

    case 'todos_updated':
      state.todos = Array.isArray(d.todos) ? d.todos as Todo[] : []
      break

    case 'approval_requested':
      state.approval = d as unknown as ApprovalRequestedData
      break

    case 'approval_resolved':
      if (state.approval?.call_id === s(d.call_id)) {
        state.live.push({
          key: keyOf(frame, 's'), kind: 'status', streaming: false,
          text: '审批未获裁决，已自动拒绝', tone: 'warn', detail: null,
        })
        state.approval = null
      }
      break

    case 'question_asked':
      state.question = d as unknown as QuestionAskedData
      break

    case 'question_closed':
      if (state.question?.question_id === s(d.question_id)) {
        const reason = s(d.reason)
        if (reason === 'timeout' || reason === 'cancelled') {
          state.live.push({
            key: keyOf(frame, 's'), kind: 'status', streaming: false,
            text: reason === 'timeout' ? '提问超时未答，模型按默认继续' : '提问已取消',
            tone: 'warn', detail: null,
          })
        }
        state.question = null
      }
      break

    case 'context_compacted': {
      state.live = state.live.filter((item) => item.key !== COMPACT_PENDING_KEY)
      state.needsContextRefresh = true
      const trigger = s(d.trigger)
      const label = trigger === 'manual' ? '手动'
        : trigger === 'micro' ? '微压缩'
        : trigger === 'reactive' ? '溢出重试' : '自动'
      state.live.push({
        key: keyOf(frame, 'c'), kind: 'status', streaming: false,
        text: `上下文已压缩（${label}） ${kTokens(n(d.before_tokens))} → ${kTokens(n(d.after_tokens))} tokens`,
        tone: 'normal', detail: null,
      })
      break
    }

    case 'run_finished': {
      const reason = s(d.reason, 'end_turn')
      const message = s(d.message)
      state.running = false
      state.phase = 'finished'
      state.needsReconcile = true
      state.approval = null
      state.question = null
      state.needsContextRefresh = true
      closeStreaming(state)
      const tone: Tone = reason === 'error' ? 'error'
        : ['aborted', 'max_turns', 'max_output_tokens', 'max_tokens', 'refusal'].includes(reason) ? 'warn'
          : 'normal'
      const showDetail = tone !== 'normal' && reason !== 'aborted' && message.length > 0
      state.live.push({
        key: keyOf(frame, 's'), kind: 'status', streaming: false,
        text: REASON_TEXT[reason] ?? `运行结束（${reason}）`,
        tone, detail: showDetail ? message : null,
      })
      break
    }

    default:
      break
  }
  return true
}

/**
 * 从 transcript 消息纯构建历史渲染项。工具调用与结果分处两条消息时按 tool_call_id 合并。
 */
export function buildHistoryItems(messages: TranscriptMessage[]): StreamItem[] {
  const items: StreamItem[] = []
  const tools = new Map<string, ToolItem>()

  for (const msg of messages) {
    if (msg.role === 'user') {
      items.push({
        key: `h${msg.seq}`, kind: 'user', streaming: false,
        text: msg.text ?? '', content: contentRefs(msg.content),
      })
      continue
    }
    if (msg.role === 'assistant') {
      if (msg.thinking) {
        items.push({ key: `h${msg.seq}:thinking`, kind: 'thinking', streaming: false, text: msg.thinking })
      }
      if (msg.text) {
        items.push({ key: `h${msg.seq}:text`, kind: 'agent', streaming: false, text: msg.text })
      }
      for (const call of msg.tool_calls) {
        if (tools.has(call.id)) continue
        const item: ToolItem = {
          key: `t${call.id}`, kind: 'tool', streaming: false,
          id: call.id, name: call.name, status: 'running', content: '',
          args: formatArgs(call.arguments), view: null, truncated: false,
          startedAt: 0, durationMs: null,
        }
        items.push(item)
        tools.set(call.id, item)
      }
      continue
    }
    if (msg.role === 'tool') {
      const id = msg.tool_call_id ?? `h${msg.seq}`
      const text = plainContent(msg.text ?? '')
      let item = tools.get(id)
      if (!item) {
        item = {
          key: `t${id}`, kind: 'tool', streaming: false,
          id, name: msg.tool_name ?? 'tool', status: 'running', content: '',
          args: null, view: null, truncated: false, startedAt: 0, durationMs: null,
        }
        items.push(item)
        tools.set(id, item)
      }
      item.status = text.startsWith('执行失败: ') ? 'failed' : 'success'
      item.content = text
      item.view = normalizeToolView(msg.tool_view)
      item.durationMs = null
    }
  }
  return items
}
