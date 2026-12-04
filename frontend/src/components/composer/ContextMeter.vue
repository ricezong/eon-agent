<script setup lang="ts">
// 上下文用量圆环 + 点击弹窗：进度条、分项占用、压缩上下文按钮。
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useChatStore } from '@/stores/chat'
import { useQuotaStore } from '@/stores/quota'
import { useSessionsStore } from '@/stores/sessions'

const chat = useChatStore()
const sessions = useSessionsStore()
const quota = useQuotaStore()
const R = 9
const C = 2 * Math.PI * R
const open = ref(false)
const wrapRef = ref<HTMLElement | null>(null)
let closeTimer: ReturnType<typeof setTimeout> | undefined

// 鼠标移入立即弹窗；移入弹窗保持，离开短暂宽限后关闭。
function onEnter(): void {
  if (closeTimer) clearTimeout(closeTimer)
  open.value = true
}
function onLeave(): void {
  if (closeTimer) clearTimeout(closeTimer)
  closeTimer = setTimeout(() => { open.value = false }, 200)
}
function cancelClose(): void {
  if (closeTimer) clearTimeout(closeTimer)
}
function toggle(): void {
  if (closeTimer) clearTimeout(closeTimer)
  open.value = !open.value
}

const breakdown = computed(() => {
  const c = chat.context
  if (!c) return [] as { label: string; tokens: number }[]
  const known = c.system_prompt_tokens + c.tool_schema_tokens + c.message_tokens + c.attachment_tokens
  const rows = [
    { label: '系统提示词', tokens: c.system_prompt_tokens },
    { label: '工具定义', tokens: c.tool_schema_tokens },
    { label: '对话消息', tokens: c.message_tokens },
    { label: '附件', tokens: c.attachment_tokens },
    { label: '其他', tokens: Math.max(0, c.used_input_tokens - known) },
  ]
  return rows.filter((r) => r.tokens > 0)
})

function pct(tokens: number): string {
  const usable = chat.context?.usable_input ?? 0
  if (usable <= 0) return '0%'
  const p = (tokens / usable) * 100
  return p > 0 && p < 1 ? '<1%' : `${Math.round(p)}%`
}

function onDocClick(event: MouseEvent): void {
  if (wrapRef.value && !wrapRef.value.contains(event.target as Node)) open.value = false
}
function onKey(event: KeyboardEvent): void {
  if (event.key === 'Escape') open.value = false
}
watch(open, (v) => {
  if (v) {
    document.addEventListener('click', onDocClick)
    document.addEventListener('keydown', onKey)
  } else {
    document.removeEventListener('click', onDocClick)
    document.removeEventListener('keydown', onKey)
  }
})
onBeforeUnmount(() => {
  document.removeEventListener('click', onDocClick)
  document.removeEventListener('keydown', onKey)
  if (closeTimer) clearTimeout(closeTimer)
})
</script>

<template>
  <span ref="wrapRef" class="meter-wrap">
    <button
      class="meter"
      type="button"
      aria-label="上下文窗口"
      @click="toggle"
      @mouseenter="onEnter"
      @mouseleave="onLeave"
    >
      <svg width="24" height="24" viewBox="0 0 24 24" aria-hidden="true">
        <circle cx="12" cy="12" :r="R" fill="none" stroke="currentColor" stroke-width="2.5" opacity="0.35" />
        <circle
          cx="12" cy="12" :r="R" fill="none"
          stroke="currentColor" stroke-width="2.5" stroke-linecap="round"
          :stroke-dasharray="`${(C * chat.contextPercent) / 100} ${C}`"
          transform="rotate(-90 12 12)"
        />
        <text x="12" y="12" text-anchor="middle" dominant-baseline="central" class="meter-num">
          {{ chat.contextPercent }}
        </text>
      </svg>
    </button>

    <div v-if="open" class="ctx-pop card" role="dialog" aria-label="上下文窗口" @mouseenter="cancelClose" @mouseleave="onLeave">
      <div class="ctx-head">
        <strong>上下文窗口</strong>
        <span class="mono">{{ chat.contextPercent }}%</span>
      </div>
      <p class="ctx-desc muted">展示当前会话的上下文占用情况；压缩会摘要早期内容。</p>
      <div class="ctx-bar"><div class="ctx-bar-fill" :style="{ width: chat.contextPercent + '%' }"></div></div>
      <ul class="ctx-rows">
        <li v-for="r in breakdown" :key="r.label">
          <span class="dot"></span>
          <span class="ctx-label">{{ r.label }}</span>
          <span class="mono muted">{{ pct(r.tokens) }}</span>
        </li>
        <li v-if="!breakdown.length" class="muted">暂无占用数据</li>
      </ul>
      <button
        class="btn ctx-compact"
        type="button"
        :disabled="chat.running || chat.phase === 'submitting' || chat.compacting || !sessions.currentId || quota.exhausted"
        :title="chat.compacting ? '正在压缩…' : chat.running || chat.phase === 'submitting' ? '运行中不可压缩' : quota.exhausted ? 'Token 额度已用完，无法压缩' : '压缩上下文'"
        @click="chat.compactContext()"
      >
        {{ chat.compacting ? '压缩中…' : '压缩上下文' }}
      </button>
    </div>
  </span>
</template>

<style scoped>
.meter-wrap { position: relative; display: inline-flex; }
.meter { display: inline-flex; align-items: center; padding: 0; border: 1px solid var(--border); border-radius: 50%; background: transparent; color: var(--muted); transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease; }
.meter:hover { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.meter-num { font-size: 8px; fill: currentColor; font-family: var(--font-mono); }
.ctx-pop {
  position: absolute; bottom: calc(100% + 12px); right: 0; z-index: 60;
  width: 300px; padding: 16px;
  background: var(--surface-solid);
  border-color: var(--border-strong);
  box-shadow: var(--shadow);
  text-align: left;
}
.ctx-head { display: flex; align-items: center; justify-content: space-between; font-size: 13px; }
.ctx-desc { margin: 6px 0 12px; font-size: 12px; line-height: 1.6; }
.ctx-bar {
  height: 6px; border-radius: 999px; overflow: hidden;
  background: var(--hover);
}
.ctx-bar-fill {
  height: 100%; border-radius: 999px;
  background: var(--fg);
}
.ctx-rows { list-style: none; margin: 12px 0; padding: 0; display: flex; flex-direction: column; gap: 7px; }
.ctx-rows li { display: flex; align-items: center; gap: 8px; font-size: 12px; }
.dot {
  width: 7px; height: 7px; border-radius: 50%; flex: 0 0 auto;
  background: var(--fg);
}
.ctx-label { flex: 1; }
.ctx-compact { width: 100%; }
</style>