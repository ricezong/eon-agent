<script setup lang="ts">
import Icon from '@/icons/Icon.vue'

withDefaults(defineProps<{
  text: string
  tone?: 'normal' | 'warn' | 'error'
  detail?: string | null
}>(), { tone: 'normal', detail: null })
</script>

<template>
  <div class="status-line stream-row" :class="tone" role="status">
    <div class="row-head">
      <Icon class="row-icon" :name="tone === 'normal' ? 'check' : 'warning'" :size="15" />
      <span class="row-action">{{ text }}</span>
      <span v-if="detail" class="row-subject" :title="detail">{{ detail }}</span>
    </div>
  </div>
</template>

<style scoped>
.status-line.normal { color: var(--muted); }
.status-line.normal .row-action { color: var(--muted); }
.status-line.warn { color: var(--warning); }
.status-line.warn :deep(.row-icon), .status-line.warn .row-action { color: var(--warning); }
.status-line.error { color: var(--danger); }
.status-line.error :deep(.row-icon), .status-line.error .row-action { color: var(--danger); }
</style>
