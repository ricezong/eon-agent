<script setup lang="ts">
import { computed, ref } from 'vue'
import Icon from '@/icons/Icon.vue'
import MonitorSection from '../MonitorSection.vue'
import FilePreview, { type PreviewTarget } from '@/components/chat/FilePreview.vue'
import { useMonitorStore } from '@/stores/monitor'
import { formatSize } from '@/utils/attachmentPresentation'
import type { MonitorOutput } from '@/api/types'

const monitor = useMonitorStore()
const preview = ref<PreviewTarget | null>(null)
const expanded = ref(false)
const visible = computed(() => expanded.value ? monitor.outputs : monitor.outputs.slice(0, 5))
const hiddenCount = computed(() => Math.max(0, monitor.outputs.length - 5))

function isDir(o: MonitorOutput): boolean {
  return o.content_type === 'inode/directory'
}
function open(o: MonitorOutput): void {
  if (isDir(o)) return
  preview.value = { path: o.path, name: o.name, mediaType: o.content_type }
}
function actionLabel(action: string): string {
  if (action === 'download') return '下载'
  if (action === 'extract') return '解压'
  return '写入'
}
function tone(o: MonitorOutput): string {
  if (isDir(o)) return 'tone-folder'
  if (o.content_type.startsWith('image/')) return 'tone-image'
  if (o.content_type.startsWith('text/') || /\.(md|txt|json|html?|csv|pdf|docx?)$/i.test(o.name)) return 'tone-doc'
  return 'tone-plain'
}
function glyph(o: MonitorOutput): string {
  if (isDir(o)) return 'folder'
  return o.content_type.startsWith('image/') ? 'palette' : 'file'
}
</script>

<template>
  <MonitorSection title="产出" :count="monitor.outputs.length" empty-text="暂无产出数据">
    <ul class="list">
      <li v-for="o in visible" :key="o.path">
        <button class="row" type="button" :disabled="!o.available || isDir(o)"
                :title="`${actionLabel(o.action)} · ${formatSize(o.size)} · ${o.path}`" @click="open(o)">
          <span class="ib" :class="tone(o)"><Icon :name="glyph(o)" :size="13" /></span>
          <span class="name">{{ o.name }}</span>
          <span v-if="!o.available" class="gone">不可用</span>
        </button>
      </li>
    </ul>
    <button v-if="hiddenCount > 0" class="more" type="button" @click="expanded = !expanded">
      {{ expanded ? '收起' : `查看更多 (${hiddenCount})` }}
    </button>
    <FilePreview :target="preview" @close="preview = null" />
  </MonitorSection>
</template>

<style scoped>
.list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 3px; }
.row { display: flex; align-items: center; gap: 10px; width: 100%; padding: 5px 6px; background: none; border: 0; border-radius: 6px; cursor: pointer; color: var(--fg); font-size: 13px; }
.row:hover:not(:disabled) { background: var(--hover); }
.row:disabled { opacity: 0.55; cursor: not-allowed; }
.ib { flex: 0 0 auto; width: 22px; height: 22px; border-radius: 6px; display: inline-flex; align-items: center; justify-content: center; }
.tone-doc { background: color-mix(in srgb, currentColor 16%, transparent); color: color-mix(in srgb, #2563eb 62%, var(--fg)); }
.tone-image { background: color-mix(in srgb, currentColor 16%, transparent); color: color-mix(in srgb, #7c3aed 62%, var(--fg)); }
.tone-folder { background: color-mix(in srgb, currentColor 16%, transparent); color: color-mix(in srgb, #d97706 62%, var(--fg)); }
.tone-plain { background: var(--panel-2); color: var(--muted); }
.name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; text-align: left; }
.gone { flex: 0 0 auto; font-size: 11px; color: var(--muted); }
.more { margin: 10px 0 0 6px; padding: 2px 0; background: none; border: 0; font-family: inherit; font-size: 12px; color: var(--muted); cursor: pointer; }
.more:hover { color: var(--fg); }
</style>
