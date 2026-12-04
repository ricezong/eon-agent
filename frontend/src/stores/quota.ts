import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import * as agent from '@/api/agent'
import { setQuotaExhaustedHandler } from '@/api/http'
import type { QuotaView } from '@/api/types'
import { useUiStore } from './ui'

// 用户额度：剩余/总额展示，run_finished 与页面打开刷新；402 耗尽即时标记并提示。
export const useQuotaStore = defineStore('quota', () => {
  const ui = useUiStore()
  const quota = ref<QuotaView | null>(null)
  const exhausted = computed(() => quota.value?.exhausted ?? false)
  const remaining = computed(() => quota.value?.remaining_tokens ?? 0)
  const total = computed(() => quota.value?.total_quota_tokens ?? 0)
  const percent = computed(() => {
    if (!quota.value || quota.value.total_quota_tokens <= 0) return 0
    return Math.max(0, Math.min(100, Math.round((quota.value.remaining_tokens / quota.value.total_quota_tokens) * 100)))
  })

  async function refresh(): Promise<void> {
    const next = await agent.getQuota().catch(() => null)
    if (next) quota.value = next
  }

  // 402 耗尽：即时标记禁用输入，刷新真值并提示补充（不弹审批卡）。
  function markExhausted(): void {
    if (quota.value) quota.value = { ...quota.value, exhausted: true, remaining_tokens: 0 }
    ui.showToast('Token 额度已用完，请联系管理员补充', 'error')
    void refresh()
  }

  setQuotaExhaustedHandler(markExhausted)

  return { quota, exhausted, remaining, total, percent, refresh, markExhausted }
})