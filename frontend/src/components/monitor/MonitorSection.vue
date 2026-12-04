<script setup lang="ts">
import { ref } from 'vue'

// 分组默认展开，点击标题可收起；无数据用一行灰色提示，分组之间靠留白分隔。
defineProps<{ title: string; count: number; emptyText: string }>()
const collapsed = ref(false)
</script>

<template>
  <section class="m-section" :class="{ collapsed }">
    <button class="m-head" type="button" :aria-expanded="!collapsed" @click="collapsed = !collapsed">
      <span class="m-title">{{ title }}</span>
    </button>
    <div v-if="!collapsed" class="m-body">
      <p v-if="count === 0" class="m-empty">{{ emptyText }}</p>
      <slot v-else />
    </div>
  </section>
</template>

<style scoped>
.m-section { padding-bottom: 18px; }
.m-section.collapsed { padding-bottom: 8px; }
.m-section + .m-section { margin-top: 10px; }
.m-head {
  display: flex; align-items: center; gap: 8px; width: 100%;
  padding: 0 2px 9px; background: none; border: 0; cursor: pointer;
  text-align: left; color: inherit; font-family: inherit;
}
.m-head:hover .m-title { color: var(--fg); }
.m-title { font-size: 13px; font-weight: 400; color: var(--muted); }
.m-body { padding: 0 2px; }
.m-empty { margin: 0; padding: 4px 0; font-size: 12px; color: var(--muted); }
</style>
