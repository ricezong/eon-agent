import { onBeforeUnmount, ref, watch, type Ref } from 'vue'
import { renderAgentMarkdown } from '@/utils/markdown'

// 流式正文的富渲染调度：文本增量按「最小间隔 + 累积字符」双阈值节流，
// 避免每个 delta 都做全量 md.render 与 v-html 整块重建；块结束时立即做最终渲染。
const MIN_INTERVAL_MS = 80
const MIN_CHARS = 120

export function useStreamingMarkdown(text: Ref<string>, streaming: Ref<boolean>) {
  const html = ref('')
  let timer: number | undefined
  let lastAt = 0
  let lastLength = 0

  function renderNow(): void {
    // 流式即成卡（不带 favicon），终态补 favicon，避免 img 节点随增量反复重建。
    html.value = renderAgentMarkdown(text.value, streaming.value)
    lastAt = performance.now()
    lastLength = text.value.length
  }

  function schedule(): void {
    if (timer !== undefined) return
    const elapsed = performance.now() - lastAt
    const grown = text.value.length - lastLength
    const wait = elapsed >= MIN_INTERVAL_MS || grown >= MIN_CHARS
      ? 0 : MIN_INTERVAL_MS - elapsed
    timer = window.setTimeout(() => {
      timer = undefined
      renderNow()
    }, Math.max(0, wait))
  }

  watch(text, () => {
    if (streaming.value) schedule()
    else renderNow()
  })

  // 进入流式时立即出首帧；退出时清掉待渲染并用最终全文收尾。
  watch(streaming, () => {
    if (timer !== undefined) {
      window.clearTimeout(timer)
      timer = undefined
    }
    renderNow()
  }, { immediate: true })

  onBeforeUnmount(() => {
    if (timer !== undefined) window.clearTimeout(timer)
  })

  return { html }
}
