import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import * as agent from '@/api/agent'
import type { TaskMonitorView } from '@/api/types'

// 任务监控投影：后端统一口径，前端只消费分类视图。打开会话拉取，monitor_updated/run_finished 按版本刷新。
export const useMonitorStore = defineStore('monitor', () => {
  const projection = ref<TaskMonitorView | null>(null)
  const activeId = ref<string | null>(null)

  const recap = computed(() => projection.value?.recap ?? '')
  const sources = computed(() => projection.value?.sources ?? [])
  const outputs = computed(() => projection.value?.outputs ?? [])
  const browsedPages = computed(() => projection.value?.browsed_pages ?? [])
  const environment = computed(() => projection.value?.environment ?? null)

  async function load(id: string): Promise<void> {
    // 跨会话装载先丢弃旧投影：新投影回来前右栏不应显示上一个会话的来源与产出。
    if (projection.value && projection.value.session_id !== id) {
      projection.value = null
    }
    activeId.value = id
    apply(id, await agent.getMonitor(id).catch(() => null))
  }

  async function refresh(): Promise<void> {
    const id = activeId.value
    if (!id) return
    apply(id, await agent.getMonitor(id).catch(() => null))
  }

  // 按版本单调应用：丢弃过期或越会话的响应。初始装载与事件刷新并发在途时，
  // 晚到的旧投影（如受理瞬间的空快照）不会覆盖已刷出的新数据。
  function apply(id: string, next: TaskMonitorView | null): void {
    if (!next || activeId.value !== id) return
    const cur = projection.value
    if (cur && cur.session_id === id && next.version < cur.version) return
    projection.value = next
  }

  function clear(): void {
    activeId.value = null
    projection.value = null
  }

  return { projection, recap, sources, outputs, browsedPages, environment, load, refresh, clear }
})