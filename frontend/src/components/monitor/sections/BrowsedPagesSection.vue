<script setup lang="ts">
import { computed, ref } from 'vue'
import Icon from '@/icons/Icon.vue'
import MonitorSection from '../MonitorSection.vue'
import { useMonitorStore } from '@/stores/monitor'

const monitor = useMonitorStore()
const expanded = ref(false)
const visible = computed(() => expanded.value ? monitor.browsedPages : monitor.browsedPages.slice(0, 5))
const hiddenCount = computed(() => Math.max(0, monitor.browsedPages.length - 5))
</script>

<template>
  <MonitorSection title="网页查询" :count="monitor.browsedPages.length" empty-text="暂无网页查询数据">
    <ul class="list">
      <li v-for="(p, i) in visible" :key="i" class="row"
          :title="`${p.url} · ${p.ok ? p.chars + ' 字符' : (p.reason || '失败')}`">
        <span class="ib"><Icon name="globe" :size="13" /></span>
        <a class="link" :href="p.url" target="_blank" rel="noopener noreferrer">{{ p.host || p.url }}</a>
        <span v-if="!p.ok" class="gone">失败</span>
      </li>
    </ul>
    <button v-if="hiddenCount > 0" class="more" type="button" @click="expanded = !expanded">
      {{ expanded ? '收起' : `查看更多 (${hiddenCount})` }}
    </button>
  </MonitorSection>
</template>

<style scoped>
.list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 3px; }
.row { display: flex; align-items: center; gap: 10px; min-width: 0; padding: 5px 6px; border-radius: 6px; font-size: 13px; }
.row:hover { background: var(--hover); }
.ib { flex: 0 0 auto; width: 22px; height: 22px; border-radius: 6px; background: color-mix(in srgb, currentColor 16%, transparent); color: color-mix(in srgb, #0891b2 62%, var(--fg)); display: inline-flex; align-items: center; justify-content: center; }
.link { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--fg); text-decoration: none; }
.link:hover { color: var(--accent); }
.gone { flex: 0 0 auto; font-size: 11px; color: var(--muted); }
.more { margin: 10px 0 0 6px; padding: 2px 0; background: none; border: 0; font-family: inherit; font-size: 12px; color: var(--muted); cursor: pointer; }
.more:hover { color: var(--fg); }
</style>
