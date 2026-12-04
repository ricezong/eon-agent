<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import Icon from '@/icons/Icon.vue'
import * as agent from '@/api/agent'
import type { UploadRef } from '@/api/types'
import { useChatStore } from '@/stores/chat'
import { useIdentityStore } from '@/stores/identity'
import { useSessionsStore } from '@/stores/sessions'
import { useUiStore } from '@/stores/ui'
import { useQuotaStore } from '@/stores/quota'
import { formatSize } from '@/utils/attachmentPresentation'
import TaskCard from './TaskCard.vue'
import ApprovalCard from './ApprovalCard.vue'
import QuestionCard from './QuestionCard.vue'
import ContextMeter from './ContextMeter.vue'

const chat = useChatStore()
const identity = useIdentityStore()
const sessions = useSessionsStore()
const ui = useUiStore()
const quota = useQuotaStore()
const draft = ref('')
const taRef = ref<HTMLTextAreaElement | null>(null)
const fileRef = ref<HTMLInputElement | null>(null)

// 暂存附件：选入/粘贴只在前端持本地文件，点发送时才统一上传（移除/未发送不会留下孤儿文件）。
// 上传失败保留草稿与芯片可重试；发送中门控按钮，成功后清空。
interface Staged {
  id: number
  file: File
  kind: 'image' | 'file' | 'text'
  url: string | null
  name: string
  size: number
  status: 'local' | 'uploading' | 'ready' | 'failed'
  ref: UploadRef | null
}
const staged = ref<Staged[]>([])
// 发送阶段首次上传缺省会话即建，后续上传与受理复用同一会话。
const stagedSessionId = ref<string | null>(null)
const sending = ref(false)
let stagedSeq = 0

// 粘贴转文件阈值，按码点计数。
const PASTE_INLINE_CHARS = 8000
const IMAGE_MAX_BYTES = 5 * 1024 * 1024
const FILE_MAX_BYTES = 50 * 1024 * 1024

function pasteFileName(): string {
  return `paste-${new Date().toISOString().replace(/[:.]/g, '-')}.txt`
}

function stageFile(file: File, kind?: Staged['kind']): void {
  const isImage = file.type.startsWith('image/')
  const resolved = kind ?? (isImage ? 'image' : 'file')
  if (resolved === 'image' && file.size > IMAGE_MAX_BYTES) {
    ui.showToast('图片超过 5MB 上限', 'error')
    return
  }
  if (resolved !== 'image' && file.size > FILE_MAX_BYTES) {
    ui.showToast('文件超过 50MB 上限', 'error')
    return
  }
  // 用 reactive 创建：推入数组与上传改的是同一响应式代理，状态变更即时触发重渲染。
  const item = reactive<Staged>({
    id: ++stagedSeq,
    file,
    kind: resolved,
    url: resolved === 'image' ? URL.createObjectURL(file) : null,
    name: file.name,
    size: file.size,
    status: 'local',
    ref: null,
  })
  staged.value.push(item)
}

async function doUpload(item: Staged): Promise<void> {
  item.status = 'uploading'
  try {
    const sid = stagedSessionId.value ?? sessions.currentId ?? undefined
    const ref = await agent.upload(item.file, sid)
    item.ref = ref
    item.status = 'ready'
    stagedSessionId.value = ref.session_id
  } catch {
    item.status = 'failed'
  }
}

function retry(item: Staged): void {
  void doUpload(item)
}

function unstage(item: Staged): void {
  if (item.url) URL.revokeObjectURL(item.url)
  staged.value = staged.value.filter((entry) => entry.id !== item.id)
}

function clearStaged(): void {
  for (const item of staged.value) if (item.url) URL.revokeObjectURL(item.url)
  staged.value = []
  stagedSessionId.value = null
}

function onPick(event: Event): void {
  const input = event.target as HTMLInputElement
  for (const file of Array.from(input.files ?? [])) stageFile(file)
  input.value = ''
}

// 超阈粘贴整段转 chip，不插入输入框；限内粘贴保持默认行为。
function onPaste(event: ClipboardEvent): void {
  const text = event.clipboardData?.getData('text') ?? ''
  if ([...text].length > PASTE_INLINE_CHARS) {
    event.preventDefault()
    stageFile(new File([text], pasteFileName(), { type: 'text/plain' }), 'text')
  }
}

const draftOver = computed(() => [...draft.value].length > PASTE_INLINE_CHARS)
const canSend = computed(() => !chat.compacting && !sending.value && !quota.exhausted
  && (draft.value.trim().length > 0 || staged.value.length > 0))
// 运行中空输入显示中断，输入内容后同一位置切换为发送。
const showStop = computed(() => chat.running && draft.value.trim().length === 0)

// 上区输入框：3 行起，随内容自动增高，8 行封顶后内部滚动。
const LINE = 21
function autosize(): void {
  const el = taRef.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = `${Math.min(el.scrollHeight, LINE * 8)}px`
}
watch(draft, autosize)
onMounted(autosize)
onBeforeUnmount(clearStaged)

// 回填横栏内容到输入框，便于修改后重新发送。
function editSteer(row: { id: string; text: string }): void {
  draft.value = row.text
  chat.removeSteer(row.id)
  autosize()
  taRef.value?.focus()
}

async function submit(): Promise<void> {
  if (!identity.ready) {
    identity.openGate()
    return
  }
  if (chat.compacting) {
    ui.showToast('正在压缩上下文，请稍候', 'info')
    return
  }
  if (chat.running) {
    // 运行中发送：生成待插入的引导横栏，不发起新 run。
    chat.addSteer(draft.value)
    draft.value = ''
    autosize()
    return
  }
  if (sending.value) return
  sending.value = true
  try {
    // 发送时才上传：串行传暂存附件（复用同一会话），仅传未就绪项，失败保留可重试。
    for (const item of staged.value) {
      if (item.status !== 'ready') await doUpload(item)
    }
    if (staged.value.some((item) => item.status === 'failed')) {
      ui.showToast('附件上传失败，请重试或移除后发送', 'error')
      return
    }
    let text = draft.value
    const paths = staged.value.filter((item) => item.ref).map((item) => item.ref!.path)
    // 超阈草稿发送时整段转文件附件（先上传再按引用发送）。
    if (draftOver.value) {
      try {
        const sid = stagedSessionId.value ?? sessions.currentId ?? undefined
        const ref = await agent.upload(new File([text], pasteFileName(), { type: 'text/plain' }), sid)
        stagedSessionId.value = ref.session_id
        paths.push(ref.path)
        text = ''
      } catch {
        ui.showToast('长文本转文件上传失败，请稍后重试', 'error')
        return
      }
    }
    if (!text.trim() && paths.length === 0) return
    const sid = stagedSessionId.value ?? sessions.currentId ?? undefined
    if (await chat.send(text, paths, sid)) {
      draft.value = ''
      clearStaged()
    }
  } finally {
    sending.value = false
  }
}

function onKey(event: KeyboardEvent): void {
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault()
    void submit()
  }
}
</script>

<template>
  <div class="composer">
    <TaskCard v-if="chat.todos.length" />
    <ApprovalCard v-if="chat.approval" />
    <QuestionCard v-if="chat.question" />
    <div v-else class="input-box">
      <div v-if="staged.length" class="staged">
        <div v-for="item in staged" :key="item.id" class="staged-item" :class="[item.kind, item.status]">
          <img v-if="item.kind === 'image' && item.url" :src="item.url" :alt="item.name" :title="item.name" />
          <template v-else>
            <Icon name="file" :size="14" />
            <span class="staged-name" :title="item.name">{{ item.name }}</span>
            <span class="staged-size muted">{{ formatSize(item.size) }}</span>
          </template>
          <span v-if="item.status === 'uploading'" class="staged-status muted">上传中…</span>
          <button v-else-if="item.status === 'failed'" class="staged-retry" type="button" @click="retry(item)">
            上传失败，重试
          </button>
          <button class="staged-x" type="button" aria-label="移除附件" @click="unstage(item)">
            <Icon name="close" :size="11" />
          </button>
        </div>
      </div>
      <div v-if="chat.pendingSteers.length" class="steer-rows">
        <div v-for="row in chat.pendingSteers" :key="row.id" class="steer-row">
          <span class="steer-text" :title="row.text">{{ row.text }}</span>
          <button class="steer-act" type="button" title="插入会话" @click="chat.insertSteer(row.id)">
            <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="M8 13.5V3M4 7l4-4 4 4" stroke="currentColor" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round"/></svg>
          </button>
          <button class="steer-act" type="button" title="修改" @click="editSteer(row)">
            <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="M11.5 2.5 13.5 4.5 5.5 12.5 3 13 3.5 10.5 11.5 2.5Z" stroke="currentColor" stroke-width="1.1" stroke-linejoin="round"/></svg>
          </button>
          <button class="steer-act" type="button" title="删除" @click="chat.removeSteer(row.id)">
            <svg width="14" height="14" viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="M3 4.5h10M6.5 4.5V3h3v1.5M4.5 4.5l.6 9h5.8l.6-9" stroke="currentColor" stroke-width="1.1" stroke-linecap="round" stroke-linejoin="round"/></svg>
          </button>
        </div>
      </div>
      <textarea
        ref="taRef"
        v-model="draft"
        rows="3"
        :disabled="quota.exhausted"
        :placeholder="quota.exhausted ? 'Token 额度已用完，请联系管理员补充' : (sessions.currentId ? '继续追问，或补充材料…' : '描述你要找的资源，或要调研的问题…')"
        @keydown="onKey"
        @input="autosize"
        @paste="onPaste"
      ></textarea>
      <p v-if="draftOver" class="paste-hint muted">超过 8000 字，发送时将整段转为文件附件。</p>
      <div class="input-toolbar">
        <button class="icon-btn attach" type="button" title="上传附件（图片/文件）"
          @click="fileRef?.click()">
          <Icon name="clip" :size="15" />
        </button>
        <input ref="fileRef" type="file" multiple class="file-input" @change="onPick" />
        <span class="spacer"></span>
        <ContextMeter v-if="chat.context" />
        <button v-if="showStop" class="icon-btn stop" type="button" title="中断" @click="chat.interrupt()">
          <Icon name="stop" :size="15" />
        </button>
        <button v-else class="send" type="button" :class="{ busy: sending }" :disabled="!canSend"
          :title="sending ? '正在上传附件…' : chat.running ? '插入引导' : '发送'" @click="submit">
          <Icon :name="sending ? 'loader' : 'send'" :size="15" />
        </button>
      </div>
    </div>
    <p class="disclaimer muted">内容由 AI 生成，请仔细甄别</p>
  </div>
</template>

<style scoped>
.composer {
  padding: 10px var(--main-gutter) 8px;
  display: flex; flex-direction: column; gap: 10px;
  max-width: 800px; margin: 0 auto; width: 100%;
}
.input-box {
  position: relative;
  padding: 12px 14px 10px;
  border: 1px solid var(--border-strong);
  background: var(--surface-solid);


  border-radius: 20px;
  box-shadow: var(--composer-shadow);
  transition: box-shadow 0.2s ease;
}
.input-box:focus-within { box-shadow: 0 0 0 3px var(--accent-soft), var(--composer-shadow); }
.staged { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 8px; }
.staged-item {
  position: relative; display: flex; align-items: center; gap: 6px;
  max-width: 232px; padding: 6px 8px;
  background: var(--panel-2); border: 1px solid var(--border); border-radius: 10px;
  font-size: 12px;
}
.staged-item.image { padding: 4px; }
.steer-rows { display: flex; flex-direction: column; border-bottom: 1px solid var(--border); margin-bottom: 8px; }
.steer-row { display: flex; align-items: center; gap: 10px; padding: 7px 2px; border-bottom: 1px solid var(--border); }
.steer-row:last-child { border-bottom: none; }
.steer-text { flex: 1; min-width: 0; font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--fg); }
.steer-act { flex: none; background: none; border: none; color: var(--muted); cursor: pointer; padding: 0; display: inline-flex; }
.steer-act:hover { color: var(--fg); }
.staged-item.failed { border-color: color-mix(in srgb, var(--danger) 55%, var(--border)); }
.staged-item img { display: block; width: 64px; height: 64px; object-fit: cover; border-radius: 8px; }
.staged-item :deep(svg) { flex: 0 0 auto; color: var(--accent); }
.staged-name { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.staged-size { flex: 0 0 auto; font-size: 11px; }
.staged-status { flex: 0 0 auto; font-size: 11px; }
.staged-retry {
  flex: 0 0 auto; font-size: 11px; color: var(--danger);
  background: transparent; border: 0; cursor: pointer; text-decoration: underline;
}
.staged-x {
  position: absolute; top: -8px; right: -8px;
  display: flex; align-items: center; justify-content: center;
  width: 20px; height: 20px; border-radius: 50%;
  background: transparent; border: 1px solid var(--border); color: var(--muted);
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.staged-x:hover { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.input-box textarea {
  display: block; width: 100%; border: none; outline: none; background: transparent; resize: none;
  color: var(--fg); font: inherit; font-size: 14.5px; line-height: 1.6;
  min-height: 66px; max-height: 168px; overflow-y: auto;
}
.input-box textarea::placeholder { color: var(--muted); }
.input-toolbar {
  display: flex; align-items: center; gap: 8px;
  margin-top: 4px; padding-top: 8px;
}
.spacer { flex: 1; }
.attach {
  width: 30px; height: 30px; border-radius: 50%;
  background: transparent; border: 1px solid var(--border); color: var(--muted);
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.attach:hover {
  background: var(--hover); color: var(--fg);
  border-color: var(--border-strong);
}
.file-input { display: none; }
.paste-hint { font-size: 11px; margin: 6px 0 0; }
.stop {
  width: 34px; height: 34px; border-radius: 50%;
  border: 1px solid color-mix(in srgb, var(--danger) 55%, transparent);
  background: var(--danger-soft); color: var(--danger);
  transition: background 0.16s ease, border-color 0.16s ease;
}
.stop:hover { background: color-mix(in srgb, var(--danger) 18%, transparent); border-color: var(--danger); }
.send {
  display: inline-flex; align-items: center; justify-content: center;
  width: 34px; height: 34px; border-radius: 50%;
  background: transparent; color: var(--muted); border: 1px solid var(--border);
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.send:hover:not(:disabled) { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.send:disabled {
  background: transparent; color: var(--muted); border-color: var(--border);
  opacity: 0.45; cursor: not-allowed;
}
.send.busy :deep(svg) { animation: spin 0.9s linear infinite; }
@keyframes spin { to { transform: rotate(360deg); } }
.disclaimer { text-align: center; font-size: 11px; margin: 0; }
@media (max-width: 640px) {
  .composer { padding: 8px var(--main-gutter) 6px; }
}
</style>