<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import * as agent from '@/api/agent'
import { getToken } from '@/api/http'
import { useSessionsStore } from '@/stores/sessions'
import type { ContentRefView } from '@/api/types'
import { displayName } from '@/utils/attachmentPresentation'

const props = defineProps<{ image: ContentRefView }>()
const emit = defineEmits<{ preview: [] }>()
const sessions = useSessionsStore()
const url = ref<string | null>(null)
const failed = ref(false)

// raw 端点带 Bearer 鉴权：fetch 字节转 objectURL，不能直接 img src。
async function load(): Promise<void> {
  failed.value = false
  if (!sessions.currentId) return
  const token = getToken()
  const res = await fetch(agent.fileRawUrl(sessions.currentId, props.image.path), {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  }).catch(() => null)
  if (!res || !res.ok) {
    failed.value = true
    return
  }
  const blob = await res.blob()
  revoke()
  url.value = URL.createObjectURL(blob)
}

function revoke(): void {
  if (url.value) URL.revokeObjectURL(url.value)
  url.value = null
}

watch(() => [sessions.currentId, props.image.path], load, { immediate: true })
onBeforeUnmount(revoke)
</script>

<template>
  <img v-if="url" class="thumb" :src="url" :alt="displayName(image.path)" :title="displayName(image.path)"
    role="button" tabindex="0" @click="emit('preview')" @keydown.enter="emit('preview')" />
  <span v-else-if="failed" class="thumb-failed muted">图片不可读</span>
  <span v-else class="thumb-loading muted">加载中…</span>
</template>

<style scoped>
.thumb {
  width: 76px; height: 76px; object-fit: cover;
  border: 1px solid var(--border); border-radius: 12px;
  cursor: zoom-in;
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}
.thumb:hover {
  border-color: color-mix(in srgb, var(--accent) 50%, var(--border));
}
.thumb-failed, .thumb-loading {
  font-size: 11px; padding: 6px 10px;
  border: 1px dashed var(--border); border-radius: 10px;
}
</style>