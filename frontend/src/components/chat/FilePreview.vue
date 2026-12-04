<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import Icon from '@/icons/Icon.vue'
import * as agent from '@/api/agent'
import { getToken } from '@/api/http'
import { useSessionsStore } from '@/stores/sessions'
import { useUiStore } from '@/stores/ui'
import { renderMarkdown } from '@/utils/markdown'
import { codeCopyText, copyText } from '@/utils/copy'

// 附件/产出共享预览：按结构化类型优先，扩展名兜底；Markdown 渲染、HTML/SVG 沙箱、文本、图片/视频/音频直读、二进制仅下载。
export interface PreviewTarget { path: string; name: string; kind?: string; mediaType?: string }

const props = defineProps<{ target: PreviewTarget | null }>()
const emit = defineEmits<{ close: [] }>()
const sessions = useSessionsStore()
const ui = useUiStore()

type RenderKind = 'markdown' | 'html' | 'text' | 'image' | 'video' | 'audio' | 'binary'
const kind = ref<RenderKind>('text')
const content = ref('')
const truncated = ref(false)
const mediaUrl = ref<string | null>(null)
const failed = ref(false)
const tab = ref<'render' | 'source'>('render')
let loadSeq = 0

function resolveKind(target: PreviewTarget): RenderKind {
  const mime = (target.mediaType ?? '').toLowerCase()
  if (target.kind === 'image' || mime.startsWith('image/')) return 'image'
  if (target.kind === 'video' || mime.startsWith('video/')) return 'video'
  if (target.kind === 'audio' || mime.startsWith('audio/')) return 'audio'
  const lower = target.name.toLowerCase()
  if (/\.(md|markdown)$/.test(lower)) return 'markdown'
  if (/\.(html?|svg)$/.test(lower)) return 'html'
  if (/\.(png|jpe?g|gif|webp|bmp|ico)$/.test(lower)) return 'image'
  if (/\.(mp4|webm|mov|mkv)$/.test(lower)) return 'video'
  if (/\.(mp3|wav|ogg|m4a|flac)$/.test(lower)) return 'audio'
  if (/\.(txt|log|json|csv|xml|ya?ml|ts|js|java|py|sh)$/.test(lower)) return 'text'
  return 'binary'
}

// 不可信 HTML/SVG 走 sandbox iframe：禁脚本、禁同源、禁外部资源加载与 Referer 泄露。
const CSP_META = `<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'">`
function sandboxedHtml(source: string): string {
  return /<head[^>]*>/i.test(source)
    ? source.replace(/<head[^>]*>/i, (tag) => tag + CSP_META)
    : CSP_META + source
}

const srcdoc = computed(() => (kind.value === 'html' ? sandboxedHtml(content.value) : ''))
const renderedMd = computed(() => (kind.value === 'markdown' ? renderMarkdown(content.value) : ''))
const showRendered = computed(() => tab.value === 'render' && (kind.value === 'markdown' || kind.value === 'html'))

function revokeMedia(): void {
  if (mediaUrl.value) URL.revokeObjectURL(mediaUrl.value)
  mediaUrl.value = null
}

async function load(): Promise<void> {
  const seq = ++loadSeq
  revokeMedia()
  failed.value = false
  content.value = ''
  truncated.value = false
  tab.value = 'render'
  const target = props.target
  if (!target || !sessions.currentId) return
  kind.value = resolveKind(target)
  if (kind.value === 'image' || kind.value === 'video' || kind.value === 'audio') {
    const token = getToken()
    const res = await fetch(agent.fileRawUrl(sessions.currentId, target.path), {
      headers: token ? { Authorization: `Bearer ${token}` } : {},
    }).catch(() => null)
    if (seq !== loadSeq) return
    if (!res || !res.ok) {
      failed.value = true
      return
    }
    mediaUrl.value = URL.createObjectURL(await res.blob())
    return
  }
  if (kind.value === 'binary') return
  const file = await agent.fileContent(sessions.currentId, target.path).catch(() => null)
  if (seq !== loadSeq) return
  if (!file) {
    failed.value = true
    return
  }
  content.value = file.content
  truncated.value = file.truncated
}

async function download(): Promise<void> {
  const target = props.target
  if (!target || !sessions.currentId) return
  const token = getToken()
  const res = await fetch(agent.fileRawUrl(sessions.currentId, target.path), {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  }).catch(() => null)
  if (!res || !res.ok) {
    ui.showToast('下载失败，请稍后重试', 'error')
    return
  }
  const url = URL.createObjectURL(await res.blob())
  const a = document.createElement('a')
  a.href = url
  a.download = target.name
  a.click()
  URL.revokeObjectURL(url)
}

function onMdClick(event: MouseEvent): void {
  const code = codeCopyText(event)
  if (code == null) return
  void copyText(code).then((ok) => ui.showToast(ok ? '已复制' : '复制失败，请手动选择复制', ok ? 'info' : 'error'))
}

function onKey(event: KeyboardEvent): void {
  if (event.key === 'Escape') emit('close')
}
watch(() => props.target, (v) => {
  if (v) document.addEventListener('keydown', onKey)
  else document.removeEventListener('keydown', onKey)
}, { immediate: true })
onBeforeUnmount(() => {
  document.removeEventListener('keydown', onKey)
  revokeMedia()
})

watch(() => props.target, load, { immediate: true })
</script>

<template>
  <Teleport to="body">
    <div v-if="target" class="preview-overlay" @click.self="emit('close')">
      <section class="preview card" role="dialog" aria-modal="true">
        <div class="preview-head">
          <strong>{{ target.name }}</strong>
          <div class="preview-tools">
            <template v-if="kind === 'markdown' || kind === 'html'">
              <button class="tab" type="button" :class="{ active: tab === 'render' }"
                aria-label="渲染预览" title="渲染预览" @click="tab = 'render'">
                <Icon name="eye" :size="14" />
              </button>
              <button class="tab" type="button" :class="{ active: tab === 'source' }"
                aria-label="查看源码" title="查看源码" @click="tab = 'source'">
                <Icon name="code" :size="14" />
              </button>
            </template>
            <button class="icon-btn" type="button" aria-label="下载" title="下载" @click="download">
              <Icon name="download" :size="14" />
            </button>
            <button class="icon-btn" type="button" aria-label="关闭" @click="emit('close')">
              <Icon name="close" />
            </button>
          </div>
        </div>
        <p v-if="failed" class="preview-body muted">文件不可读或已被删除。</p>
        <img v-else-if="kind === 'image' && mediaUrl" class="preview-image" :src="mediaUrl" :alt="target.name" />
        <video v-else-if="kind === 'video' && mediaUrl" class="preview-media" :src="mediaUrl" controls></video>
        <audio v-else-if="kind === 'audio' && mediaUrl" class="preview-audio" :src="mediaUrl" controls></audio>
        <p v-else-if="kind === 'binary'" class="preview-body muted">该文件类型不支持预览，请下载后查看。</p>
        <iframe
          v-else-if="showRendered && kind === 'html'"
          class="preview-frame" sandbox="" referrerpolicy="no-referrer"
          :srcdoc="srcdoc" :title="target.name"
        ></iframe>
        <div v-else-if="showRendered" class="md preview-body" v-html="renderedMd" @click="onMdClick"></div>
        <pre v-else class="preview-body mono">{{ content }}</pre>
        <p v-if="truncated" class="preview-note muted">内容超过 200KB，仅预览前段，完整文件请下载。</p>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.preview-overlay {
  position: fixed; inset: 0; z-index: 55;
  background: rgba(0, 0, 0, 0.6);


  display: flex; align-items: center; justify-content: center;
  padding: clamp(0.75rem, 3vw, 1.5rem);
}
html:not(.dark) .preview-overlay { background: rgba(0, 0, 0, 0.3); }
.preview {
  width: min(760px, 100%); height: min(520px, calc(100dvh - 3rem));
  max-height: calc(100dvh - 3rem); display: flex; flex-direction: column;
  background: var(--surface-solid);
  border-color: var(--border-strong);
}
.preview-head {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 14px 18px; border-bottom: 1px solid var(--border); flex: 0 0 auto;
}
.preview-head strong { font-size: 13.5px; font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.preview-tools { display: flex; align-items: center; gap: 4px; }
.tab {
  display: inline-flex; align-items: center; justify-content: center;
  width: 30px; height: 30px; padding: 0;
  border: 1px solid var(--border); border-radius: 9px; color: var(--muted); background: transparent;
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.tab:hover { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.tab.active { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.preview-body {
  flex: 1 1 0; min-height: 0;
  padding: 18px; overflow: auto; margin: 0; white-space: pre-wrap; word-break: break-word;
}
.preview-image { flex: 1 1 0; min-height: 0; object-fit: contain; padding: 14px; }
.preview-media { flex: 1 1 0; min-height: 0; width: 100%; padding: 14px; background: #000; }
.preview-audio { width: calc(100% - 36px); margin: 18px; }
.preview-frame { flex: 1 1 0; min-height: 0; width: 100%; border: 0; background: var(--panel); }
.preview-note { font-size: 11px; margin: 0; padding: 0 18px 14px; }
</style>