<script setup lang="ts">
import { ref, watch } from 'vue'
import Icon from '@/icons/Icon.vue'

const props = defineProps<{ text: string; streaming: boolean }>()
const open = ref(false)

// 流式期间自动展开可见思考内容，结束自动收起；手动点击可随时切换。
watch(() => props.streaming, (v) => { open.value = v }, { immediate: true })
</script>

<template>
  <div class="thinking stream-row">
    <button class="row-head" type="button" :aria-expanded="open" @click="open = !open">
      <Icon class="row-icon" name="circle" :size="15" />
      <span class="row-action">{{ streaming ? '思考中' : '思考过程' }}</span>
      <span v-if="streaming" class="dots" aria-hidden="true"><i></i><i></i><i></i></span>
      <Icon class="row-chevron" :name="open ? 'chevron-down' : 'chevron-right'" :size="13" />
    </button>
    <pre v-if="open" class="thinking-body mono muted">{{ text }}</pre>
  </div>
</template>

<style scoped>
.thinking-body {
  margin: 4px 0 2px 10px; padding: 4px 0 2px 12px;
  border-left: 2px solid var(--border);
  font-size: 12px; white-space: pre-wrap; word-break: break-word;
  max-height: 240px; overflow: auto;
}
.dots { display: inline-flex; align-items: center; gap: 3px; margin-left: 2px; }
.dots i { width: 4px; height: 4px; border-radius: 50%; background: var(--accent); opacity: 0.35; animation: dot-pulse 1.2s ease-in-out infinite; }
.dots i:nth-child(2) { animation-delay: 0.2s; }
.dots i:nth-child(3) { animation-delay: 0.4s; }
@keyframes dot-pulse { 0%, 100% { opacity: 0.3; } 50% { opacity: 1; } }
</style>
