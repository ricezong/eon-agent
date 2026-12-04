import { defineStore } from 'pinia'
import { ref } from 'vue'
import * as agent from '@/api/agent'
import type { SessionDetail, SessionSummary } from '@/api/types'

// 会话索引与当前会话详情；历史分页状态由 chat store 与已加载消息同生命周期维护。
export const useSessionsStore = defineStore('sessions', () => {
  const list = ref<SessionSummary[]>([])
  const cursor = ref<string | undefined>(undefined)
  const currentId = ref<string | null>(null)
  const detail = ref<SessionDetail | null>(null)
  const loading = ref(false)
  let detailSeq = 0

  async function loadList(): Promise<void> {
    loading.value = true
    try {
      const page = await agent.listSessions()
      list.value = page.items
      cursor.value = page.next_cursor
    } finally {
      loading.value = false
    }
  }

  async function loadMore(): Promise<void> {
    if (!cursor.value) return
    const page = await agent.listSessions(cursor.value)
    list.value = [...list.value, ...page.items]
    cursor.value = page.next_cursor
  }

  // 只接受最后一次请求、且仍属于当前会话的响应，避免后发先至与跨会话串味。
  async function loadDetail(id: string): Promise<void> {
    const seq = ++detailSeq
    const result = await agent.getSession(id)
    if (seq !== detailSeq || currentId.value !== id) return
    detail.value = result
  }

  async function select(id: string): Promise<void> {
    currentId.value = id
    await loadDetail(id)
  }

  async function remove(id: string): Promise<void> {
    await agent.deleteSession(id)
    list.value = list.value.filter((s) => s.session_id !== id)
    if (currentId.value === id) {
      currentId.value = null
      detail.value = null
    }
  }

  function upsertSummary(id: string, title: string): void {
    const existing = list.value.find((s) => s.session_id === id)
    if (existing) existing.title = title
    else list.value.unshift({ session_id: id, title, created_at: new Date().toISOString(), last_active_at: new Date().toISOString(), message_count: 1, running: false })
  }

  function setRunning(id: string, running: boolean): void {
    const existing = list.value.find((s) => s.session_id === id)
    if (existing) existing.running = running
  }

  // 无 SSE 连接的会话（刷新后/连接被驱逐）运行态失去实时来源，按列表首页低频校正。
  async function syncRunning(): Promise<void> {
    const page = await agent.listSessions().catch(() => null)
    if (!page) return
    for (const item of page.items) {
      const existing = list.value.find((s) => s.session_id === item.session_id)
      if (existing) existing.running = item.running
    }
  }

  return {
    list, cursor, currentId, detail, loading,
    loadList, loadMore, loadDetail, select, remove, upsertSummary, setRunning, syncRunning,
  }
})