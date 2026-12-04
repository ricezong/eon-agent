import { nextTick, onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'

// 自动滚动：更新前判定用户是否贴底，更新后再滚动；上翻时保留阅读位置。
// deps 返回 [条目数, 末尾文本长度]，避免对整个 items 做 deep watch。
export function useAutoScroll(el: Ref<HTMLElement | null>, deps: () => [number, number]) {
  const pinned = ref(true)
  let observer: ResizeObserver | undefined

  function onScroll(): void {
    const node = el.value
    if (!node) return
    const distance = node.scrollHeight - node.scrollTop - node.clientHeight
    pinned.value = distance < 80
  }

  function follow(): void {
    const node = el.value
    if (node && pinned.value) node.scrollTop = node.scrollHeight
  }

  watch(deps, async () => {
    const shouldFollow = pinned.value
    await nextTick()
    const node = el.value
    if (!node) return
    if (shouldFollow) node.scrollTop = node.scrollHeight
  })

  // 组件内部展开（工具卡片、思考块）也会改变内容高度，贴底时一并跟随。
  onMounted(() => {
    const content = el.value?.firstElementChild
    if (!content || typeof ResizeObserver === 'undefined') return
    observer = new ResizeObserver(() => follow())
    observer.observe(content)
  })
  onBeforeUnmount(() => observer?.disconnect())

  function scrollToBottom(): void {
    const node = el.value
    if (!node) return
    node.scrollTo({ top: node.scrollHeight, behavior: 'smooth' })
    pinned.value = true
  }

  // 打开/切换会话后强制贴底：不受上一个会话的 pinned 状态影响。
  function forceBottom(): void {
    pinned.value = true
    const node = el.value
    if (node) node.scrollTop = node.scrollHeight
  }

  // 新建/回到首页时回到顶部，并清掉上一个会话遗留的回底状态。
  function forceTop(): void {
    pinned.value = true
    const node = el.value
    if (node) node.scrollTop = 0
  }

  return { pinned, onScroll, scrollToBottom, forceBottom, forceTop }
}
