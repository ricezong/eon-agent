<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import Icon from '@/icons/Icon.vue'
import type { AnswerItem } from '@/api/types'
import { useChatStore } from '@/stores/chat'

const chat = useChatStore()

const NO_PREFERENCE = '无偏好'

const page = ref(0)
const selections = ref<Record<string, string[]>>({})
const others = ref<Record<string, string>>({})
const submitting = ref(false)
const confirmingTerminate = ref(false)
const expandedAskId = ref<string | null>(null)
const otherInput = ref<HTMLInputElement | null>(null)

const asks = computed(() => chat.question?.questions ?? [])
const current = computed(() => asks.value[page.value])
const isLast = computed(() => page.value >= asks.value.length - 1)
const answered = (id: string): boolean =>
  (selections.value[id]?.length ?? 0) > 0 || (others.value[id]?.trim().length ?? 0) > 0
const canNext = computed(() => !!current.value && !isLast.value
  && answered(current.value.id) && !submitting.value)
const isSelected = (optionId: string): boolean =>
  !!current.value && (selections.value[current.value.id] ?? []).includes(optionId)
const otherExpanded = computed(() => !!current.value && expandedAskId.value === current.value.id)

// 自由文本与选项同一题互不覆盖，提交时一并带给模型
const otherText = computed({
  get: () => (current.value ? others.value[current.value.id] ?? '' : ''),
  set: (value: string) => {
    if (current.value) others.value[current.value.id] = value
  },
})

let advanceTimer: number | undefined
let terminateTimer: number | undefined

function clearAdvance(): void {
  if (advanceTimer !== undefined) {
    window.clearTimeout(advanceTimer)
    advanceTimer = undefined
  }
}

function clearTerminate(): void {
  if (terminateTimer !== undefined) {
    window.clearTimeout(terminateTimer)
    terminateTimer = undefined
  }
  confirmingTerminate.value = false
}

// 给选中态留出可见时间，再自动进入下一题
function scheduleAdvance(): void {
  clearAdvance()
  advanceTimer = window.setTimeout(() => {
    advanceTimer = undefined
    advance()
  }, 260)
}

function choose(optionId: string): void {
  const ask = current.value
  if (!ask || submitting.value) return
  clearTerminate()
  if (ask.multiple) {
    const selected = selections.value[ask.id] ?? []
    selections.value[ask.id] = selected.includes(optionId)
      ? selected.filter((id) => id !== optionId)
      : [...selected, optionId]
    return
  }
  selections.value[ask.id] = [optionId]
  others.value[ask.id] = ''
  expandedAskId.value = null
  if (!isLast.value) scheduleAdvance()
}

// 跳过本题：按「无偏好」记录并前进
function skip(): void {
  const ask = current.value
  if (!ask || submitting.value) return
  clearTerminate()
  selections.value[ask.id] = []
  others.value[ask.id] = NO_PREFERENCE
  expandedAskId.value = null
  if (!isLast.value) scheduleAdvance()
}

// 非末题前进；末题的 Enter 与 → 等价于提交
function advance(): void {
  clearAdvance()
  const ask = current.value
  if (!ask || submitting.value || !answered(ask.id)) return
  if (!isLast.value) {
    page.value += 1
    expandedAskId.value = null
    return
  }
  void submitAll()
}

async function submitAll(): Promise<void> {
  if (submitting.value) return
  clearAdvance()
  const missing = asks.value.findIndex((ask) => !answered(ask.id))
  if (missing >= 0) {
    page.value = missing
    return
  }
  submitting.value = true
  try {
    const answers: AnswerItem[] = asks.value.map((ask) => ({
      ask_id: ask.id,
      // 后端把 labels 直接拼为答案文本，须提交选项 label 而非 id。
      labels: (selections.value[ask.id] ?? []).map(
        (id) => ask.options.find((option) => option.id === id)?.label ?? id),
      other: others.value[ask.id]?.trim() || undefined,
    }))
    await chat.answerQuestion(answers)
  } finally {
    submitting.value = false
  }
}

function goTo(index: number): void {
  if (index < 0 || index >= asks.value.length) return
  clearAdvance()
  clearTerminate()
  page.value = index
  expandedAskId.value = null
}

function back(): void {
  goTo(page.value - 1)
}

// 「其他补充…」展开为输入框并聚焦；跳过写入的无偏好不带入输入框
function expandOther(): void {
  const ask = current.value
  if (!ask) return
  if (expandedAskId.value !== ask.id) {
    if (others.value[ask.id] === NO_PREFERENCE) others.value[ask.id] = ''
    expandedAskId.value = ask.id
  }
  void nextTick(() => otherInput.value?.focus())
}

// 终止：× 二次确认后中断当前任务，卡片随 run_finished 关闭
async function terminate(): Promise<void> {
  if (!confirmingTerminate.value) {
    confirmingTerminate.value = true
    terminateTimer = window.setTimeout(() => {
      terminateTimer = undefined
      confirmingTerminate.value = false
    }, 3000)
    return
  }
  clearTerminate()
  await chat.interrupt()
}

// 新提问到来时重置全部本地状态
watch(() => chat.question?.question_id, () => {
  clearAdvance()
  clearTerminate()
  page.value = 0
  selections.value = {}
  others.value = {}
  submitting.value = false
  expandedAskId.value = null
})

onBeforeUnmount(() => {
  clearAdvance()
  clearTerminate()
})
</script>

<template>
  <div class="question">
    <div class="w-head">
      <span class="w-question" :title="current?.text">{{ current?.text }}</span>
      <div class="w-nav">
        <button class="w-nav-btn" type="button" :disabled="page === 0" aria-label="上一题" @click="back">‹</button>
        <span class="w-page">{{ page + 1 }} / {{ asks.length }}</span>
        <button class="w-nav-btn" type="button" :disabled="!canNext" aria-label="下一题" @click="advance">›</button>
        <button class="w-close" :class="{ confirming: confirmingTerminate }" type="button"
                :aria-label="confirmingTerminate ? '确认终止任务' : '终止任务'" @click="terminate">
          {{ confirmingTerminate ? '确认终止' : '×' }}
        </button>
      </div>
    </div>
    <div class="w-sep"></div>

    <Transition name="q-swap" mode="out-in">
      <div v-if="current" :key="current.id" class="w-list">
        <div
          v-for="(option, index) in current.options"
          :key="option.id"
          class="w-row"
          :class="{ on: isSelected(option.id) }"
          role="button" tabindex="0"
          :aria-pressed="isSelected(option.id)"
          @click="choose(option.id)"
          @keydown.enter.prevent="choose(option.id)"
          @keydown.space.prevent="choose(option.id)"
        >
          <span class="w-badge">{{ index + 1 }}</span>
          <span class="w-label">{{ option.label }}</span>
          <button v-if="isSelected(option.id) && current.multiple" class="w-arrow" type="button"
                  aria-label="进入下一题" @click.stop="advance">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor"
                 stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M4 12h14M14 6l6 6-6 6" />
            </svg>
          </button>
          <span v-else-if="isSelected(option.id)" class="w-arrow">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor"
                 stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M4 12h14M14 6l6 6-6 6" />
            </svg>
          </span>
        </div>

        <div class="w-row w-other" @click="expandOther">
          <Icon name="edit" :size="14" />
          <input v-if="otherExpanded" ref="otherInput" v-model="otherText" class="w-other-input" type="text"
                 :placeholder="current.options.length ? '输入其他答案，或粘贴链接' : '输入答案，或粘贴链接'"
                 @click.stop @keydown.enter.exact.prevent.stop="advance" />
          <span v-else class="w-other-open" role="button" tabindex="0"
                @keydown.enter.prevent="expandOther" @keydown.space.prevent="expandOther">其他补充…</span>
        </div>
      </div>
    </Transition>

    <div class="w-foot">
      <button v-if="!isLast" class="w-skip" type="button" :disabled="submitting" @click="skip">跳过</button>
      <button v-if="isLast" class="w-submit" type="button" :disabled="submitting" @click="submitAll">
        {{ submitting ? '提交中…' : '提交答案' }}
      </button>
    </div>
  </div>
</template>

<style scoped>
.question {
  box-sizing: border-box;
  padding: 14px 16px 12px;
  border-radius: 14px;
  background: var(--surface-solid);
  border: 1px solid var(--border);
}
.w-head { display: flex; align-items: center; justify-content: space-between; gap: 16px; min-width: 0; }
.w-question { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 14px; line-height: 1.5; color: var(--fg); }
.w-nav { display: flex; align-items: center; gap: 12px; flex: 0 0 auto; }
.w-nav-btn { width: 22px; height: 22px; padding: 0; display: inline-flex; align-items: center; justify-content: center; background: transparent; color: var(--muted); border: 1px solid var(--border); border-radius: 6px; font-size: 17px; line-height: 1; cursor: pointer; transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease; }
.w-nav-btn:hover:not(:disabled) { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.w-nav-btn:disabled { opacity: 0.35; cursor: not-allowed; }
.w-page { font-size: 12.5px; color: var(--muted); white-space: nowrap; }
.w-close { padding: 2px 6px; background: transparent; color: var(--muted); border: 1px solid var(--border); border-radius: 6px; font-size: 16px; line-height: 1; cursor: pointer; transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease; }
.w-close:hover { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.w-close.confirming { padding: 4px 10px; border: 1px solid var(--danger); border-radius: 999px; background: var(--surface-solid); color: var(--danger); font-size: 12px; }
.w-sep { height: 1px; background: var(--border); margin: 12px 0 8px; }
.w-list { display: flex; flex-direction: column; }
.w-row { display: flex; align-items: center; gap: 12px; min-width: 0; padding: 9px 10px; border-bottom: 1px solid var(--border); font-size: 13px; color: var(--fg); cursor: pointer; }
.w-row:last-child { border-bottom: 0; }
.w-row:focus-visible { outline: 2px solid var(--accent); outline-offset: -2px; }
.w-row.on { background: var(--hover); color: var(--fg); border-radius: 8px; border-bottom-color: transparent; }
.w-badge { flex: 0 0 auto; width: 22px; height: 22px; border-radius: 6px; background: var(--panel-2); color: var(--muted); display: inline-flex; align-items: center; justify-content: center; font-size: 12px; }
.w-row.on .w-badge { background: var(--fg); color: var(--bg); }
.w-label { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.w-arrow { flex: 0 0 auto; width: 22px; height: 22px; padding: 0; display: inline-flex; align-items: center; justify-content: center; background: transparent; color: var(--muted); border: 1px solid var(--border); border-radius: 6px; transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease; }
.w-arrow:hover { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.w-row.on .w-arrow { color: var(--fg); border-color: var(--border-strong); }
button.w-arrow { cursor: pointer; }
.w-other { color: var(--muted); }
.w-other-open { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 13px; }
.w-other-input { flex: 1; min-width: 0; border: 0; background: transparent; color: var(--fg); font: inherit; font-size: 13px; outline: none; cursor: text; }
.w-other-input::placeholder { color: var(--muted); }
.w-foot { display: flex; align-items: center; justify-content: flex-end; gap: 8px; margin-top: 12px; }
.w-skip, .w-submit { height: 28px; padding: 0 14px; border-radius: 999px; background: transparent; color: var(--muted); border: 1px solid var(--border); font-family: inherit; font-size: 12.5px; cursor: pointer; transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease; }
.w-submit { font-weight: 500; }
.w-skip:hover:not(:disabled), .w-submit:hover:not(:disabled) { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.w-skip:disabled, .w-submit:disabled { opacity: 0.45; cursor: not-allowed; }
.q-swap-enter-active, .q-swap-leave-active { transition: opacity 0.16s ease, transform 0.16s ease; }
.q-swap-enter-from { opacity: 0; transform: translateY(6px); }
.q-swap-leave-to { opacity: 0; transform: translateY(-4px); }
</style>
