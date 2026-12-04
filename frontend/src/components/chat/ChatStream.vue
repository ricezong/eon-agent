<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useChatStore } from '@/stores/chat'
import { useAutoScroll } from '@/composables/useAutoScroll'
import Icon from '@/icons/Icon.vue'
import HomeHero from './HomeHero.vue'
import UserMessage from './UserMessage.vue'
import AgentMessage from './AgentMessage.vue'
import ThinkingBlock from './ThinkingBlock.vue'
import ToolBlock from './ToolBlock.vue'
import StatusLine from './StatusLine.vue'
import WaitingIndicator from './WaitingIndicator.vue'
import TurnRail from './TurnRail.vue'

const chat = useChatStore()
const scrollEl = ref<HTMLElement | null>(null)

// 只监听条目数与末尾文本长度，不再对整个 items 做 deep watch。
const { pinned, onScroll: followScroll, scrollToBottom, forceBottom, forceTop } = useAutoScroll(scrollEl, () => {
  const items = chat.items
  const last = items[items.length - 1]
  const tail = last && (last.kind === 'agent' || last.kind === 'thinking') ? last.text.length : 0
  return [items.length, tail]
})

// 打开会话贴底看最新；新建/回首页回到顶部。
watch(() => chat.sessionEpoch, async () => {
  await nextTick()
  if (chat.items.length === 0) forceTop()
  else forceBottom()
  scheduleActive()
})

// 运行结束后若仍停在顶部，补一次更早历史加载（滚动事件可能不会再来）。
watch(() => chat.running, async (running) => {
  if (running) return
  await nextTick()
  void loadEarlierIfNeeded()
  scheduleActive()
})

// 距顶部 200px 内自动加载更早一页；前插后用高度差回补 scrollTop，阅读位置不跳。
async function loadEarlierIfNeeded(): Promise<void> {
  const el = scrollEl.value
  if (!el || el.scrollTop >= 200) return
  if (chat.running || !chat.hasMoreBefore || chat.earlierLoading) return
  const previousHeight = el.scrollHeight
  if (await chat.loadEarlier()) {
    await nextTick()
    el.scrollTop += el.scrollHeight - previousHeight
    scheduleActive()
  }
}

function onScroll(): void {
  followScroll()
  scheduleActive()
  void loadEarlierIfNeeded()
}

// 每条用户消息对应目录里的一个刻度；hover 显示该轮用户输入。
const turns = computed(() => {
  const list: { key: string; text: string }[] = []
  for (const item of chat.items) {
    if (item.kind !== 'user') continue
    const text = item.text.trim()
    list.push({ key: item.key, text: text || (item.content.length > 0 ? '附件' : '空消息') })
  }
  return list
})

const activeKey = ref('')
let activeFrame: number | undefined

// 以聊天区顶部为基准，取当前视口上方最近的一条用户消息作为高亮轮次。
function updateActiveTurn(): void {
  const el = scrollEl.value
  if (!el) return
  const nodes = Array.from(el.querySelectorAll<HTMLElement>('[data-item-kind="user"]'))
  if (nodes.length === 0) {
    activeKey.value = ''
    return
  }
  // 贴底时高亮最新一轮，避免最后一条用户消息被长长的回复顶出视口后目录停在前一轮。
  if (el.scrollHeight - el.scrollTop - el.clientHeight < 80) {
    activeKey.value = nodes[nodes.length - 1].dataset.itemKey ?? ''
    return
  }
  const top = el.getBoundingClientRect().top + 24
  let current = ''
  for (const node of nodes) {
    if (node.getBoundingClientRect().top <= top) current = node.dataset.itemKey ?? ''
    else break
  }
  activeKey.value = current || nodes[0]?.dataset.itemKey || ''
}

function scheduleActive(): void {
  if (typeof requestAnimationFrame !== 'function') {
    updateActiveTurn()
    return
  }
  if (activeFrame !== undefined) return
  activeFrame = requestAnimationFrame(() => {
    activeFrame = undefined
    updateActiveTurn()
  })
}

// 点击目录刻度：把该轮用户消息滚到聊天区顶部附近。
function jumpToTurn(key: string): void {
  const el = scrollEl.value
  if (!el) return
  const node = Array.from(el.querySelectorAll<HTMLElement>('[data-item-key]'))
    .find((item) => item.dataset.itemKey === key)
  if (!node) return
  const top = node.getBoundingClientRect().top - el.getBoundingClientRect().top + el.scrollTop - 14
  el.scrollTo({ top: Math.max(0, top), behavior: 'smooth' })
}

watch(() => chat.items.length, async () => {
  await nextTick()
  scheduleActive()
})

onMounted(() => {
  void nextTick().then(scheduleActive)
})

onBeforeUnmount(() => {
  if (activeFrame !== undefined) cancelAnimationFrame(activeFrame)
})

// 空列表只有在会话详情已就位时才代表"没有内容"；加载中的空列表是中间态，不能渲染首页。
const showHero = computed(() =>
  !chat.loadingSession && chat.items.length === 0
  && (chat.phase === 'idle' || chat.phase === 'finished'))
</script>

<template>
  <div class="stream-area">
    <div ref="scrollEl" class="stream" @scroll="onScroll">
      <div class="stream-inner">
        <div v-if="chat.loadingSession" class="earlier-hint muted">正在加载会话…</div>
        <div v-if="chat.earlierLoading" class="earlier-hint muted">正在加载更早的消息…</div>
        <div
          v-for="item in chat.items"
          :key="item.key"
          class="stream-item"
          :data-item-key="item.key"
          :data-item-kind="item.kind"
        >
          <UserMessage v-if="item.kind === 'user'" :text="item.text" :content="item.content" />
          <AgentMessage
            v-else-if="item.kind === 'agent'"
            :text="item.text"
            :streaming="item.streaming"
            :copiable="item.key === chat.runCopyKey"
            :copy-text="chat.runCopyText ?? undefined"
          />
          <ThinkingBlock v-else-if="item.kind === 'thinking'" :text="item.text" :streaming="item.streaming" />
          <ToolBlock v-else-if="item.kind === 'tool'" :item="item" />
          <StatusLine v-else :text="item.text" :tone="item.tone" :detail="item.detail" />
        </div>
        <WaitingIndicator
          :phase="chat.phase"
          :running="chat.running"
          :connected="chat.connected"
        />
        <HomeHero v-if="showHero" />
      </div>
    </div>
    <TurnRail v-if="turns.length > 1" :turns="turns" :active-key="activeKey" @jump="jumpToTurn" />
    <button
      v-if="!pinned && chat.items.length > 0"
      class="jump-latest"
      type="button"
      title="回到最新"
      aria-label="回到最新"
      @click="scrollToBottom"
    >
      <Icon name="arrow-down" :size="16" />
    </button>
  </div>
</template>

<style scoped>
.stream-area {
  position: relative; flex: 1; min-height: 0; min-width: 0;
  display: flex;
}
.stream { flex: 1; min-width: 0; overflow-y: auto; overflow-x: hidden; position: relative; }
.stream-inner {
  min-height: 100%; max-width: 800px; margin: 0 auto;
  padding: 26px calc(var(--main-gutter) + var(--content-inset)) 18px;
  display: flex; flex-direction: column; gap: 20px;
}
.earlier-hint { text-align: center; font-size: 11.5px; padding: 2px 0; color: var(--muted); }
.jump-latest {
  position: absolute; left: 50%; bottom: 14px; transform: translateX(-50%);
  z-index: 7;
  width: 36px; height: 36px; padding: 0;
  display: inline-flex; align-items: center; justify-content: center;
  color: var(--muted); background: transparent;
  border: 1px solid var(--border); border-radius: 50%;
  box-shadow: var(--shadow-sm);
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.jump-latest:hover {
  background: var(--hover); border-color: var(--border-strong); color: var(--fg);
}
@media (max-width: 640px) {
  .stream-inner { padding-top: 18px; gap: 16px; }
  .jump-latest { bottom: 10px; }
}
</style>
