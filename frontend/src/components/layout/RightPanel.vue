<script setup lang="ts">
import MonitorPanel from '../monitor/MonitorPanel.vue'
</script>

<template>
  <aside class="right">
    <MonitorPanel />
  </aside>
</template>

<style scoped>
.right {
  box-sizing: border-box;
  height: 100%; overflow-y: auto; padding: 14px 14px 20px;
  display: flex; flex-direction: column;
  background: var(--surface-solid);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
}
</style>
