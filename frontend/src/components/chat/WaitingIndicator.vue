<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{
  phase: string
  running: boolean
  connected: boolean
}>()

const message = computed(() => {
  if (props.phase === 'submitting') return '正在提交请求…'
  if (!props.running) return ''
  if (!props.connected) return '连接已断开，正在重连…'
  switch (props.phase) {
    case 'awaiting_model': return '正在等待模型响应…'
    case 'thinking': return '正在整理思路…'
    case 'preparing_tool': return '正在准备工具调用…'
    case 'running_tool': return '正在执行工具…'
    default: return ''
  }
})

const warn = computed(() => !props.connected)
</script>

<template>
  <div v-if="message" class="waiting" :class="{ warn }" role="status" aria-live="polite">
    <span class="dots" aria-hidden="true"><i></i><i></i><i></i></span>
    <span>{{ message }}</span>
  </div>
</template>

<style scoped>
.waiting {
  display: inline-flex; align-items: center; gap: 8px; align-self: flex-start;
  font-size: 12.5px; color: var(--muted); padding: 4px 2px;
}
.waiting.warn { color: var(--warning); }
.dots { display: inline-flex; align-items: center; gap: 4px; }
.dots i {
  width: 5px; height: 5px; border-radius: 50%;
  background: currentColor; opacity: 0.35;
  animation: dot-pulse 1.2s ease-in-out infinite;
}
.dots i:nth-child(2) { animation-delay: 0.2s; }
.dots i:nth-child(3) { animation-delay: 0.4s; }
@keyframes dot-pulse { 0%, 100% { opacity: 0.3; transform: translateY(0); } 50% { opacity: 1; transform: translateY(-2px); } }
@media (prefers-reduced-motion: reduce) {
  .dots i { animation: none; opacity: 0.7; }
}
</style>
