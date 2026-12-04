<script setup lang="ts">
import { nextTick, onMounted, ref, toRef, watch } from 'vue'
import Icon from '@/icons/Icon.vue'
import { useStreamingMarkdown } from '@/composables/useStreamingMarkdown'
import { useUiStore } from '@/stores/ui'
import { codeCopyText, copyText } from '@/utils/copy'

const props = defineProps<{ text: string; streaming: boolean; copiable?: boolean; copyText?: string }>()
const ui = useUiStore()

// 流式与终态共用一条富渲染链：节流后的 html 变化才重建 DOM，光标由 CSS 伪元素承担。
const { html } = useStreamingMarkdown(toRef(props, 'text'), toRef(props, 'streaming'))
const wrap = ref<HTMLElement | null>(null)

// 链接卡片的 favicon 失败回退：移除图片，露出底层的首字图标。
function bindFavicons(): void {
  const images = wrap.value?.querySelectorAll<HTMLImageElement>('img.link-card-favicon')
  images?.forEach((image) => {
    if (image.complete && image.naturalWidth === 0) {
      image.remove()
      return
    }
    image.addEventListener('error', () => image.remove(), { once: true })
  })
}

watch(html, () => { void nextTick(bindFavicons) }, { flush: 'post' })
onMounted(bindFavicons)

function notifyCopied(ok: boolean): void {
  ui.showToast(ok ? '已复制' : '复制失败，请手动选择复制', ok ? 'info' : 'error')
}

// 复制动作可复制本轮完整正文（copyText），未提供时退回本条消息。
async function copyMessage(): Promise<void> {
  notifyCopied(await copyText(props.copyText || props.text))
}

// 代码块复制按钮由渲染链注入，经委托取代码文本。
function onClick(event: MouseEvent): void {
  const code = codeCopyText(event)
  if (code == null) return
  void copyText(code).then(notifyCopied)
}
</script>

<template>
  <div v-if="text" ref="wrap" class="agent-wrap" @click="onClick">
    <div class="md agent-text" :class="{ streaming }" v-html="html"></div>
    <div v-if="copiable" class="msg-actions">
      <button class="icon-btn" type="button" title="复制" aria-label="复制" @click="copyMessage">
        <Icon name="copy" :size="14" />
      </button>
    </div>
  </div>
</template>

<style scoped>
.agent-wrap { min-width: 0; }
.agent-text { font-size: 15px; line-height: 1.85; word-break: break-word; }
.msg-actions { display: flex; gap: 6px; margin-top: 4px; opacity: 0; transition: opacity 0.15s ease; }
.agent-wrap:hover .msg-actions, .agent-wrap:focus-within .msg-actions { opacity: 1; }
.msg-actions .icon-btn { width: 28px; height: 28px; }
</style>