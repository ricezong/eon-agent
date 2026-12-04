<script setup lang="ts">
import { computed, ref } from 'vue'
import Icon from '@/icons/Icon.vue'
import ImageThumb from './ImageThumb.vue'
import FilePreview, { type PreviewTarget } from './FilePreview.vue'
import type { ContentRefView } from '@/api/types'
import { displayName, formatSize } from '@/utils/attachmentPresentation'

const props = defineProps<{ text: string; content?: ContentRefView[] }>()
const preview = ref<PreviewTarget | null>(null)

// 结构化内容引用直接驱动渲染：图片出缩略图，其余出类型卡；正文不再解析散文。
const refs = computed(() => props.content ?? [])
const thumbs = computed(() => refs.value.filter((r) => r.kind === 'image'))
const cards = computed(() => refs.value.filter((r) => r.kind !== 'image'))
const body = computed(() => (props.text ?? '').trim())

function open(ref: ContentRefView): void {
  preview.value = {
    path: ref.path,
    name: ref.name || displayName(ref.path),
    kind: ref.kind,
    mediaType: ref.media_type,
  }
}
</script>

<template>
  <div class="user-row">
    <div class="user-col">
      <div v-if="thumbs.length || cards.length" class="attachments">
        <ImageThumb v-for="image in thumbs" :key="image.path" :image="image" @preview="open(image)" />
        <button v-for="card in cards" :key="card.path" class="attach-card" type="button"
          :title="card.name || displayName(card.path)" @click="open(card)">
          <Icon name="file" :size="16" />
          <span class="attach-name">{{ card.name || displayName(card.path) }}</span>
          <span v-if="card.size" class="attach-size muted">{{ formatSize(card.size) }}</span>
        </button>
      </div>
      <div v-if="body" class="user-bubble">{{ body }}</div>
    </div>
    <FilePreview :target="preview" @close="preview = null" />
  </div>
</template>

<style scoped>
.user-row { display: flex; justify-content: flex-end; }
.user-col { display: flex; flex-direction: column; align-items: flex-end; gap: 8px; max-width: 76%; }
.attachments {
  display: flex; flex-wrap: wrap; gap: 8px;
  justify-content: flex-end; align-items: flex-end;
}
.user-bubble {
  border: 1px solid var(--border-strong);
  color: var(--fg);
  background: var(--panel);
  border-radius: 14px 14px 4px 14px;
  padding: 10px 14px;
  font-size: 14px; line-height: 1.7;
  white-space: pre-wrap; word-break: break-word;
}
.attach-card {
  display: flex; align-items: center; gap: 8px;
  width: 232px; height: 48px; padding: 0 12px;
  background: var(--panel); border: 1px solid var(--border);
  border-radius: 12px;
  font-size: 12px; color: var(--fg); cursor: pointer;
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}
.attach-card:hover {
  border-color: var(--border-strong);
}
.attach-card :deep(svg) { flex: 0 0 auto; color: var(--accent); }
.attach-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; text-align: left; }
.attach-size { flex: 0 0 auto; font-size: 11px; }
</style>