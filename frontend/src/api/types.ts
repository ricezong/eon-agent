// 后端 DTO 与 SSE 线协议类型（snake_case，与 Jackson 输出一致）。

export interface ChatAccepted {
  session_id: string
  stream_url: string
  title: string
}

export interface SessionSummary {
  session_id: string
  title: string
  created_at: string
  last_active_at: string
  message_count: number
  running: boolean
}

export interface SessionPage {
  items: SessionSummary[]
  next_cursor?: string
}

export interface ContextUsage {
  usable_input: number
  auto_compact_threshold: number
  system_prompt_tokens: number
  tool_schema_tokens: number
  message_tokens: number
  attachment_tokens: number
  used_input_tokens: number
  free_tokens: number
}

export interface Todo {
  id: string
  content: string
  status: string
}

export interface ToolCall {
  id: string
  name: string
  arguments: string
}

// 内容引用：path 为工作区相对路径（download/ 或 upload/ 前缀），前端拼 raw URL 取字节。
export interface ContentRefView {
  kind: string
  path: string
  media_type: string
  size: number
  name: string
}

// 发送前上传返回的引用（含所属会话）。
export interface UploadRef {
  session_id: string
  path: string
  kind: string
  media_type: string
  size: number
  name: string
}

// 用户 Token 额度视图。
export interface QuotaView {
  total_quota_tokens: number
  used_tokens: number
  remaining_tokens: number
  overdrawn_tokens: number
  exhausted: boolean
}

// ---- 任务监控投影 ----

export interface MonitorSource {
  path: string
  name: string
  size: number
  content_type: string
  kind: string
  uploaded_at: string | null
  available: boolean
  message_seq: number | null
}

export interface MonitorOutput {
  path: string
  name: string
  size: number
  content_type: string
  action: string
  tool_call_id: string | null
  available: boolean
}

export interface MonitorBrowsedPage {
  url: string
  host: string
  ok: boolean
  chars: number
  reason: string | null
}

export interface MonitorEnvironment {
  workspace_root: string
  model: string
  storage_dir: string
  running: boolean
}

export interface TaskMonitorView {
  session_id: string
  version: number
  recap: string | null
  environment: MonitorEnvironment
  outputs: MonitorOutput[]
  browsed_pages: MonitorBrowsedPage[]
  sources: MonitorSource[]
}

export interface TranscriptMessage {
  seq: number
  role: string
  text: string | null
  thinking: string | null
  tool_call_id: string | null
  tool_name: string | null
  tool_calls: ToolCall[]
  // 引擎按不透明值透传，transcript 回放里是 JSON 字符串；SSE 侧是已解析对象。
  tool_view: unknown
  content?: ContentRefView[] | null
}

export interface SessionDetail {
  session_id: string
  title: string
  created_at: string
  last_active_at: string
  message_count: number
  running: boolean
  context_usage: ContextUsage
  todos: Todo[]
  /** 当前页消息（按 seq 升序）；首次加载为最新一页。 */
  messages: TranscriptMessage[]
  /** 更早一页的上界（不含），null 表示没有更早历史。 */
  next_before_seq: number | null
  recap: string | null
  /** 待答问题；刷新后据此恢复问答卡，无待答时缺省。 */
  pending_question?: QuestionAskedData | null
  /** 待裁决审批；刷新后据此恢复审批卡，无待审批时缺省。 */
  pending_approval?: ApprovalRequestedData | null
}

export interface FileEntry {
  name: string
  path: string
  directory: boolean
  size: number
  last_modified: string
  content_type: string | null
}

export interface FileContent {
  path: string
  content: string
  truncated: boolean
  size: number
}

export interface AnswerItem {
  ask_id: string
  labels: string[]
  other?: string
}

// ---- tool_view：引擎 ToolResult.toolView 的 UI 结构化视图 ----

export interface SearchHitView {
  title: string
  url: string
  date?: string
}

export interface FetchItemView {
  url: string
  host: string
  ok: boolean
  chars: number
  reason?: string
}

export interface SearchResultsView {
  type: 'search_results'
  source: string
  query: string
  total: number
  truncated: boolean
  items: SearchHitView[]
}

export interface FetchResultsView {
  type: 'fetch_results'
  total: number
  truncated: boolean
  items: FetchItemView[]
}

export type ToolView = SearchResultsView | FetchResultsView

// ---- SSE ----

export interface SseEnvelope {
  v: number
  type: string
  session_id: string
  turn?: number
  timestamp: string
  data: Record<string, unknown>
}

/** 一帧 SSE：信封 + 连接级 id（stream_reset 帧无 id）。 */
export interface SseFrame {
  env: SseEnvelope
  id: number | null
}

export interface QuestionOption { id: string; label: string }
export interface QuestionAsk {
  id: string
  text: string
  options: QuestionOption[]
  multiple: boolean
}
export interface QuestionAskedData {
  question_id: string
  title: string
  questions: QuestionAsk[]
}
export interface ApprovalRequestedData {
  call_id: string
  name: string
  arguments: Record<string, unknown> | string | null
}
export interface ToolFinishedData {
  tool_call_id: string
  name: string
  status: string
  content: string
  tool_view?: unknown
  content_truncated?: boolean
}
export interface ContentDeltaData {
  kind?: string
  delta?: string
  tool_call_id?: string
  block_index?: number
  delta_truncated?: boolean
}
export interface RunFinishedData {
  reason: string
  message?: string
  permission_denials?: number
}
