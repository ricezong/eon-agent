<script setup lang="ts">
import { ref } from 'vue'
import Icon from '@/icons/Icon.vue'
import MonitorSection from '../MonitorSection.vue'
import FilePreview, { type PreviewTarget } from '@/components/chat/FilePreview.vue'
import { useMonitorStore } from '@/stores/monitor'
import { formatSize } from '@/utils/attachmentPresentation'
import type { MonitorSource } from '@/api/types'

const monitor = useMonitorStore()
const preview = ref<PreviewTarget | null>(null)

function open(s: MonitorSource): void {
  preview.value = { path: s.path, name: s.name, kind: s.kind, mediaType: s.content_type }
}
function tone(s: MonitorSource): string {
  if (s.content_type.startsWith('image/')) return 'tone-image'
  if (s.content_type.startsWith('text/') || /\.(md|txt|json|html?|csv|pdf|docx?)$/i.test(s.name)) return 'tone-doc'
  return 'tone-plain'
}
function glyph(s: MonitorSource): string {
  return s.content_type.startsWith('image/') ? 'palette' : 'file'
}
</script>

<template>
  <MonitorSection title="来源" :count="monitor.sources.length" empty-text="暂无来源数据">
    <ul class="list">
      <li v-for="s in monitor.sources" :key="s.path">
        <button class="row" type="button" :disabled="!s.available"
                :title="`${s.kind} · ${formatSize(s.size)} · ${s.path}`" @click="open(s)">
          <span class="ib" :class="tone(s)"><Icon :name="glyph(s)" :size="13" /></span>
          <span class="name">{{ s.name }}</span>
          <span v-if="!s.available" class="gone">不可用</span>
        </button>
      </li>
    </ul>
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
.tone-plain { background: var(--panel-2); color: var(--muted); }
.name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; text-align: left; }
.gone { flex: 0 0 auto; font-size: 11px; color: var(--muted); }
</style>
