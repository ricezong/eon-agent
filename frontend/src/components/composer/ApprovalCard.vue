<script setup lang="ts">
import { computed } from 'vue'
import Icon from '@/icons/Icon.vue'
import { useChatStore } from '@/stores/chat'
import { toolLabel } from '@/utils/toolPresentation'

const chat = useChatStore()

const argsText = computed(() => {
  const args = chat.approval?.arguments
  if (args == null) return ''
  return typeof args === 'string' ? args : JSON.stringify(args, null, 2)
})

// 审批卡面向用户说话：工具名译成动作，路径/URL 单列一行。
const actionLabel = computed(() => toolLabel(chat.approval?.name ?? '') || '执行操作')
const target = computed(() => {
  const args = chat.approval?.arguments
  if (!args || typeof args === 'string') return ''
  const record = args as Record<string, unknown>
  if (typeof record.path === 'string') return record.path
  if (typeof record.url === 'string') return record.url
  return ''
})
</script>

<template>
  <div class="approval card">
    <div class="approval-head">
      <span class="approval-icon"><Icon name="warning" :size="17" /></span>
      <div class="approval-title">
        <strong>需要你确认</strong>
        <span class="approval-action" :title="target || undefined">
          {{ actionLabel }}<template v-if="target"> · <span class="approval-path">{{ target }}</span></template>
        </span>
      </div>
    </div>
    <pre v-if="argsText" class="approval-args mono">{{ argsText }}</pre>
    <p class="approval-note">该操作会写入或下载文件到工作区；拒绝后模型会收到结果并调整方案。</p>
    <div class="approval-actions">
      <button class="btn" type="button" @click="chat.resolveApproval(false)">拒绝</button>
      <button class="btn btn-primary" type="button" @click="chat.resolveApproval(true)">允许</button>
    </div>
  </div>
</template>

<style scoped>
.approval {
  padding: 16px 18px;
  border-color: color-mix(in srgb, var(--warning) 32%, var(--border));
}
.approval-head { display: flex; align-items: flex-start; gap: 12px; }
.approval-icon {
  display: inline-flex; align-items: center; justify-content: center;
  width: 34px; height: 34px; flex: 0 0 auto;
  border-radius: 10px;
  color: var(--warning);
  background: color-mix(in srgb, var(--warning) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--warning) 28%, transparent);
}
.approval-title { display: flex; flex-direction: column; gap: 2px; min-width: 0; flex: 1; }
.approval-title strong { font-size: 13.5px; font-weight: 600; }
.approval-action {
  font-size: 12px; color: var(--muted);
  min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.approval-path { color: var(--accent); font-family: var(--font-mono); font-size: 11.5px; }
.approval-args {
  margin: 10px 0; padding: 10px 12px;
  max-height: 180px; overflow: auto;
  background: var(--code-bg); border: 1px solid var(--border); border-radius: 10px;
  font-size: 11.5px; line-height: 1.6;
}
.approval-note { margin: 0 0 14px; font-size: 12px; line-height: 1.65; color: var(--muted); }
.approval-actions { display: flex; justify-content: flex-end; gap: 8px; }
</style>