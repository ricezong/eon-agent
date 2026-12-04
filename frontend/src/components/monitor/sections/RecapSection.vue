<script setup lang="ts">
import { computed } from 'vue'
import MonitorSection from '../MonitorSection.vue'
import { useMonitorStore } from '@/stores/monitor'

const monitor = useMonitorStore()
const has = computed(() => !!monitor.recap)
</script>

<template>
  <MonitorSection title="任务回顾" :count="has ? 1 : 0" empty-text="暂无回顾数据">
    <p class="recap">{{ monitor.recap }}</p>
  </MonitorSection>
</template>

<style scoped>
.recap { margin: 0; font-size: 12.5px; line-height: 1.65; color: var(--fg); white-space: pre-wrap; word-break: break-word; }
</style>
