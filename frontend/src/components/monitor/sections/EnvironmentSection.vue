<script setup lang="ts">
import { computed } from 'vue'
import Icon from '@/icons/Icon.vue'
import MonitorSection from '../MonitorSection.vue'
import { useMonitorStore } from '@/stores/monitor'

const monitor = useMonitorStore()
const env = computed(() => monitor.environment)
</script>

<template>
  <MonitorSection title="环境信息" :count="env ? 1 : 0" empty-text="暂无环境数据">
    <div v-if="env" class="env">
      <div class="env-row">
        <span class="ib ib-model"><Icon name="code" :size="13" /></span>
        <span class="val">模型 · {{ env.model }}</span>
      </div>
      <div class="env-row">
        <span class="ib ib-workspace"><Icon name="folder" :size="13" /></span>
        <span class="val" :title="env.workspace_root">工作区 · {{ env.workspace_root }}</span>
      </div>
      <div class="env-row">
        <span class="ib ib-running"><Icon name="clock" :size="13" /></span>
        <span class="val">运行态 · {{ env.running ? '运行中' : '空闲' }}</span>
      </div>
    </div>
  </MonitorSection>
</template>

<style scoped>
.env { display: flex; flex-direction: column; gap: 4px; }
.env-row { display: flex; align-items: center; gap: 10px; min-width: 0; padding: 4px 6px; border-radius: 6px; font-size: 13px; }
.ib { flex: 0 0 auto; width: 22px; height: 22px; border-radius: 6px; background: color-mix(in srgb, currentColor 16%, transparent); display: inline-flex; align-items: center; justify-content: center; }
.ib-model { color: color-mix(in srgb, #2563eb 62%, var(--fg)); }
.ib-workspace { color: var(--warning); }
.ib-running { color: var(--success); }
.val { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--fg); }
</style>
