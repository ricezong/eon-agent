<script setup lang="ts">
import { computed, ref, watch } from 'vue'

interface TurnItem {
  key: string
  text: string
}

const props = defineProps<{ turns: TurnItem[]; activeKey: string }>()
const emit = defineEmits<{ jump: [key: string] }>()

// 刻度多时收紧间距，避免目录超出聊天区。
const gap = computed(() => Math.max(2, Math.min(10, 360 / Math.max(props.turns.length, 1))))

const hovered = ref<TurnItem | null>(null)
const tipStyle = ref({ top: '0px', left: '0px' })

function show(turn: TurnItem, event: MouseEvent | FocusEvent): void {
  const target = event.currentTarget
  if (!(target instanceof HTMLElement)) return
  const rect = target.getBoundingClientRect()
  hovered.value = turn
  tipStyle.value = {
    top: `${rect.top + rect.height / 2}px`,
    left: `${rect.left - 10}px`,
  }
}

function hide(): void {
  hovered.value = null
}

// 会话切换/历史补充导致目录变化时，收起旧的气泡。
watch(() => props.turns, hide)

function jump(key: string): void {
  hide()
  emit('jump', key)
}
</script>

<template>
  <div class="turn-rail-wrap">
    <nav class="turn-rail" aria-label="对话目录" :style="{ gap: `${gap}px` }" @scroll="hide">
      <button
        v-for="turn in turns"
        :key="turn.key"
        class="turn-tick"
        :class="{ active: turn.key === activeKey }"
        type="button"
        :aria-current="turn.key === activeKey ? 'true' : undefined"
        :aria-label="`跳到该轮用户消息：${turn.text.slice(0, 40)}`"
        @click="jump(turn.key)"
        @mouseenter="show(turn, $event)"
        @mouseleave="hide"
        @focus="show(turn, $event)"
        @blur="hide"
      />
    </nav>
    <Teleport to="body">
      <div v-if="hovered" class="turn-tip" :style="tipStyle" role="tooltip">
        <span class="turn-tip-text">{{ hovered.text }}</span>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.turn-rail-wrap {
  position: absolute; right: 18px; top: 50%; transform: translateY(-50%);
  z-index: 6;
}
.turn-rail {
  display: flex; flex-direction: column; align-items: flex-end;
  max-height: min(60vh, 520px);
  overflow-y: auto; scrollbar-width: none;
  padding: 4px 0;
}
.turn-rail::-webkit-scrollbar { display: none; }
.turn-tick {
  position: relative; display: flex; align-items: center; justify-content: flex-end;
  width: 24px; height: 8px; padding: 0; border: 0; background: transparent; cursor: pointer;
}
.turn-tick::before {
  content: ''; width: 12px; height: 2px; border-radius: 2px;
  background: var(--border-strong);
  transition: width 0.16s ease, height 0.16s ease, background 0.16s ease;
}
.turn-tick:hover::before, .turn-tick:focus-visible::before {
  width: 18px; background: var(--fg);
}
.turn-tick.active::before {
  width: 20px; height: 3px; background: var(--fg);
}
.turn-tick:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; border-radius: 4px; }
.turn-tip {
  position: fixed; z-index: 30; transform: translate(-100%, -50%);
  width: max-content; max-width: min(300px, 42vw);
  padding: 8px 10px;
  color: var(--fg); font-size: 12px; line-height: 1.5; text-align: left;
  background: var(--surface-solid);
  border: 1px solid var(--border-strong); border-radius: 10px;
  box-shadow: var(--shadow);
  pointer-events: none;
}
.turn-tip-text {
  display: -webkit-box; -webkit-line-clamp: 5; -webkit-box-orient: vertical;
  overflow: hidden; white-space: pre-wrap; overflow-wrap: anywhere;
}
@media (max-width: 900px) {
  .turn-rail-wrap { display: none; }
}
</style>
