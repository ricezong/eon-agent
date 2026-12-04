import type { FetchItemView, SearchHitView, ToolView } from '@/api/types'

const LABELS: Record<string, string> = {
  web_search: '网页搜索',
  web_fetch: '抓取网页',
  music_search: '音乐搜索',
  video_search: '视频搜索',
  read_file: '读取文件',
  write_file: '写入文件',
  list_dir: '列出目录',
  download_file: '下载文件',
  unzip_file: '解压文件',
  update_memory: '记录偏好',
  ask_question: '向用户提问',
  todo_write: '更新待办',
}

export function toolLabel(name: string): string {
  return LABELS[name] ?? name
}

export function statusLabel(status: string): string {
  switch (status) {
    case 'preparing': return '正在准备参数'
    case 'running': return '执行中'
    case 'success': return '已完成'
    case 'failed': return '执行失败'
    case 'denied': return '已拒绝'
    default: return status || '未知状态'
  }
}

type RecordLike = Record<string, unknown>
const isRecord = (v: unknown): v is RecordLike => typeof v === 'object' && v !== null && !Array.isArray(v)
const str = (v: unknown): string => (typeof v === 'string' ? v : v == null ? '' : String(v))

/**
 * tool_view 在两处形态不同：SSE 是 EventFormatter 解析后的对象，transcript 回放是
 * 引擎不透明透传的 JSON 字符串。统一归一为判别联合，并做字段级类型守卫。
 */
export function normalizeToolView(raw: unknown): ToolView | null {
  if (!raw) return null
  let value: unknown = raw
  if (typeof raw === 'string') {
    try {
      value = JSON.parse(raw) as unknown
    } catch {
      return null
    }
  }
  if (!isRecord(value)) return null
  if (value.type !== 'search_results' && value.type !== 'fetch_results') return null
  const rows = Array.isArray(value.items) ? value.items.filter(isRecord) : []
  const total = typeof value.total === 'number' ? value.total : rows.length
  const truncated = value.truncated === true

  if (value.type === 'search_results') {
    const items: SearchHitView[] = rows
      .map((row) => ({
        title: str(row.title),
        url: str(row.url),
        ...(str(row.date) ? { date: str(row.date) } : {}),
      }))
      .filter((item) => item.url.length > 0)
    return { type: 'search_results', source: str(value.source), query: str(value.query), total, truncated, items }
  }

  const items: FetchItemView[] = rows.map((row) => ({
    url: str(row.url),
    host: str(row.host),
    ok: row.ok === true,
    chars: typeof row.chars === 'number' ? row.chars : 0,
    ...(str(row.reason) ? { reason: str(row.reason) } : {}),
  }))
  return { type: 'fetch_results', total, truncated, items }
}

export function viewSummary(view: ToolView | null): string {
  if (!view) return ''
  if (view.type === 'search_results') {
    return `共 ${view.total} 条结果 · ${view.source || '检索'}`
  }
  const ok = view.items.filter((item) => item.ok).length
  return `${ok}/${view.total} 个页面抓取成功`
}

export function formatArgs(raw: unknown): string | null {
  if (raw == null || raw === '') return null
  if (typeof raw === 'string') {
    try {
      return JSON.stringify(JSON.parse(raw), null, 2)
    } catch {
      return raw
    }
  }
  try {
    return JSON.stringify(raw, null, 2)
  } catch {
    return null
  }
}

/** 剥掉给模型看的防注入包裹标签，UI 不展示协议细节。 */
export function plainContent(text: string): string {
  return text.replace(/<\/?untrusted[^>]*>/g, '').trim()
}

const TAIL_PUNCT = /[.,;:!?，。；：！？、）》」』\]}>]+$/

export function normalizeUrl(raw: string): string | null {
  const cleaned = raw.replace(/^[([{<]+/, '').replace(TAIL_PUNCT, '')
  if (!cleaned) return null
  try {
    const parsed = new URL(cleaned)
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return null
    return cleaned
  } catch {
    return null
  }
}

export function extractUrls(text: string): string[] {
  const matches = text.match(/https?:\/\/[^\s<>"'`]+/g) ?? []
  const result: string[] = []
  for (const raw of matches) {
    const url = normalizeUrl(raw)
    if (url && !result.includes(url)) result.push(url)
  }
  return result
}

// ---- 流内轻量行的统一呈现模型：组件只渲染，不判断工具语义 ----

/** 与 ToolItem 结构兼容，避免 utils 反向依赖 store。 */
export interface ToolHeadlineSource {
  name: string
  status: string
  args: string | null
  view: ToolView | null
  durationMs: number | null
}

export interface ToolHeadline {
  icon: string
  action: string
  subject: string
  tone: 'normal' | 'pending' | 'error'
  title: string
}

const TOOL_ICONS: Record<string, string> = {
  web_search: 'globe',
  web_fetch: 'globe',
  music_search: 'music',
  video_search: 'play',
  novel_search: 'book-open',
  comic_search: 'palette',
  read_file: 'file',
  write_file: 'edit',
  list_dir: 'folder',
  download_file: 'download',
  unzip_file: 'folder',
  update_memory: 'bubble',
  ask_question: 'bubble',
  todo_write: 'check',
}

/** 主行只表达「动作 + 对象」；状态、耗时、技术名退到 title 与展开区。 */
export function toolHeadline(item: ToolHeadlineSource): ToolHeadline {
  const pending = item.status === 'preparing' || item.status === 'running'
  const failed = item.status === 'failed' || item.status === 'denied'
  const tone = failed ? 'error' : pending ? 'pending' : 'normal'
  const icon = failed
    ? (item.status === 'denied' ? 'close' : 'warning')
    : (TOOL_ICONS[item.name] ?? 'circle')
  const subject = item.status === 'preparing'
    ? `参数生成中…${item.args?.length ? ` ${item.args.length} 字` : ''}`
    : primarySubject(item)
  const title = [item.name, statusLabel(item.status), durationText(item.durationMs), viewSummary(item.view)]
    .filter(Boolean).join(' · ')
  return { icon, action: toolLabel(item.name), subject, tone, title }
}

/** preparing 阶段参数是不完整 JSON，只在参数完整后解析主参数。 */
function primarySubject(item: ToolHeadlineSource): string {
  if (item.args) {
    try {
      const args = JSON.parse(item.args) as unknown
      if (isRecord(args)) {
        const subject = subjectFromArgs(item.name, args)
        if (subject) return subject
      }
    } catch { /* 参数不完整或历史格式异常，回退结构化摘要 */ }
  }
  return viewSummary(item.view)
}

function subjectFromArgs(name: string, args: RecordLike): string {
  switch (name) {
    case 'web_search': return str(args.query)
    case 'web_fetch': {
      const urls = Array.isArray(args.urls) ? args.urls.map(str).filter(Boolean) : []
      if (!urls.length) return ''
      return urls.length === 1 ? urls[0] : `${urls[0]} 等 ${urls.length} 个网址`
    }
    case 'read_file':
    case 'write_file':
    case 'list_dir': return str(args.path)
    case 'music_search': return str(args.query)
    case 'video_search': return str(args.query) || str(args.page_url)
    case 'download_file': return str(args.path) || str(args.url)
    case 'unzip_file': return str(args.path)
    case 'update_memory': return clipText(str(args.content), 80)
    case 'ask_question': return str(args.title) || str(args.text)
    case 'todo_write': return Array.isArray(args.todos) ? `${args.todos.length} 项待办` : ''
    default: return ''
  }
}

function clipText(value: string, max: number): string {
  return value.length <= max ? value : value.slice(0, max) + '…'
}

function durationText(ms: number | null): string {
  if (ms == null || ms < 100) return ''
  return ms < 1000 ? `${ms}ms` : `${(ms / 1000).toFixed(1)}s`
}
