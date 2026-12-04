<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import Icon from '@/icons/Icon.vue'
import { useChatStore } from '@/stores/chat'
import { useSessionsStore } from '@/stores/sessions'

const chat = useChatStore()
const sessions = useSessionsStore()
const open = ref(false)
let closeTimer: ReturnType<typeof setTimeout> | undefined

// 鼠标移入立即弹列表；移入卡片保持，离开短暂宽限后关闭；点击兜底触屏。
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

const completed = computed(() => chat.todos.filter((t) => t.status === 'completed').length)
const pillIcon = computed(() => (chat.running ? 'clock' : 'circle'))

// 显隐由后端待办状态驱动（全部完成即清空隐藏）；切换会话重置展开态。
watch(() => sessions.currentId, () => { open.value = false })

onBeforeUnmount(() => {
  if (closeTimer) clearTimeout(closeTimer)
})

function statusIcon(status: string): string {
  if (status === 'completed') return 'check'
  if (status === 'in_progress') return 'clock'
  return 'circle'
}
</script>

<template>
  <div v-if="chat.todos.length > 0" class="task-wrap">
    <div
      v-if="open" class="task card"
      @mouseenter="cancelClose" @mouseleave="onLeave"
    >
      <div v-for="t in chat.todos" :key="t.id" class="task-row" :class="t.status">
        <Icon :name="statusIcon(t.status)" :size="14" />
        <span>{{ t.content }}</span>
      </div>
    </div>
    <button
      class="step-pill mono"
      :class="{ running: chat.running }"
      type="button"
      :aria-expanded="open"
      title="展开/收起任务列表"
      @click="toggle"
      @mouseenter="onEnter"
      @mouseleave="onLeave"
    >
      <Icon :name="pillIcon" :size="12" :class="{ spin: chat.running }" />
      步骤 {{ completed }} / {{ chat.todos.length }}
    </button>
  </div>
</template>

<style scoped>
.task-wrap {
  position: relative; width: fit-content; margin: 0 auto;
  display: flex; flex-direction: column; align-items: center; gap: 6px;
}
.task {
  position: absolute; bottom: calc(100% + 8px); left: 50%; transform: translateX(-50%);
  z-index: 10; width: max-content; max-width: min(420px, 90vw);
  max-height: 260px; overflow-y: auto;
  padding: 12px 16px; display: flex; flex-direction: column; gap: 8px;
  background: var(--surface-solid);
  border-color: var(--border-strong);
}
.task-row { display: flex; align-items: flex-start; gap: 8px; font-size: 13px; text-align: left; color: var(--fg); }
.task-row :deep(svg) { flex: 0 0 auto; margin-top: 2px; color: var(--muted); }
.task-row.completed { color: var(--muted); text-decoration: line-through; }
.task-row.completed :deep(svg) { color: var(--success); }
.task-row.in_progress { color: var(--accent); }
.task-row.in_progress :deep(svg) { color: var(--warning); }
.step-pill {
  display: inline-flex; align-items: center; gap: 6px;
  font-size: 11.5px; color: var(--muted);
  background: transparent;
  border: 1px solid var(--border); border-radius: 999px; padding: 4px 12px; cursor: pointer;
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.step-pill:hover { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.step-pill.running {
  color: var(--fg);
  border-color: transparent;
  background:
    linear-gradient(var(--surface-solid), var(--surface-solid)) padding-box,
    linear-gradient(115deg, #0891b2 0%, #4f46e5 52%, #9333ea 100%) border-box;
  box-shadow: 0 0 18px color-mix(in srgb, #6366f1 22%, transparent);
}
:global(html.dark) .step-pill.running {
  background:
    linear-gradient(var(--surface-solid), var(--surface-solid)) padding-box,
    linear-gradient(115deg, #22d3ee 0%, #6366f1 52%, #c084fc 100%) border-box;
}
.step-pill.running:hover { box-shadow: 0 0 24px color-mix(in srgb, #6366f1 32%, transparent); }
.step-pill.running :deep(svg) { color: var(--warning); }
.spin { animation: task-spin 1s linear infinite; }
@keyframes task-spin { to { transform: rotate(360deg); } }
</style>
