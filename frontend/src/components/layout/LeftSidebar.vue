<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import Icon from '@/icons/Icon.vue'
import LogoMark from '../LogoMark.vue'
import type { SessionSummary } from '@/api/types'
import { useChatStore } from '@/stores/chat'
import { useSessionsStore } from '@/stores/sessions'
import { useUiStore } from '@/stores/ui'
import { useQuotaStore } from '@/stores/quota'

const sessions = useSessionsStore()
const chat = useChatStore()
const ui = useUiStore()
const quota = useQuotaStore()
const pendingDelete = ref<SessionSummary | null>(null)

async function open(id: string): Promise<void> {
  if (window.innerWidth < 900) ui.leftOpen = false
  await chat.openSession(id)
}

function askRemove(s: SessionSummary): void {
  pendingDelete.value = s
}

async function confirmRemove(): Promise<void> {
  const s = pendingDelete.value
  pendingDelete.value = null
  if (!s) return
  try {
    await sessions.remove(s.session_id)
  } catch (cause) {
    ui.showToast(cause instanceof Error ? cause.message : '删除失败，请稍后重试', 'error')
    return
  }
  chat.closeSession(s.session_id)
  ui.showToast('会话已删除', 'info')
  if (!sessions.currentId) chat.newChat()
}

function onKey(event: KeyboardEvent): void {
  if (event.key === 'Escape') pendingDelete.value = null
}
watch(pendingDelete, (v) => {
  if (v) document.addEventListener('keydown', onKey)
  else document.removeEventListener('keydown', onKey)
})
onBeforeUnmount(() => document.removeEventListener('keydown', onKey))

function newChat(): void {
  chat.newChat()
  ui.rightOpen = false
  if (window.innerWidth < 900) ui.leftOpen = false
}

function goHome(): void {
  newChat()
}
</script>

<template>
  <aside class="left">
    <div class="left-head">
      <button class="left-brand" type="button" aria-label="返回首页" @click="goHome">
        <LogoMark class="logo" />
        <span class="logo-text">Eon Agent</span>
      </button>
      <button class="icon-btn left-collapse" type="button" aria-label="收起会话列表" @click="ui.leftOpen = false">
        <Icon name="menu" :size="16" />
      </button>
    </div>
    <button class="btn btn-primary new-chat" type="button" @click="newChat()">
      <Icon name="plus" :size="16" /> 新建会话
    </button>
    <div class="session-list">
      <div
        v-for="s in sessions.list"
        :key="s.session_id"
        class="session-item"
        :class="{ active: s.session_id === sessions.currentId }"
        @click="open(s.session_id)"
      >
        <Icon v-if="s.running" name="loader" :size="15" class="session-spin" />
        <Icon v-else name="session" :size="15" />
        <span class="session-title">{{ s.title }}</span>
        <button
          class="icon-btn session-del" type="button"
          :disabled="s.running"
          :aria-label="s.running ? '运行中不可删除' : '删除会话'"
          :title="s.running ? '运行中不可删除' : '删除会话'"
          @click.stop="askRemove(s)"
        >
          <Icon name="trash" :size="14" />
        </button>
      </div>
      <button v-if="sessions.cursor" class="load-more muted" type="button" @click="sessions.loadMore()">加载更多</button>
      <p v-if="!sessions.list.length" class="muted empty">还没有会话，从一个问题开始</p>
    </div>
    <div v-if="quota.quota" class="quota" :class="{ exhausted: quota.exhausted }">
      <div class="quota-row">
        <span class="quota-label">Token 额度</span>
        <button class="quota-refresh" type="button" @click="quota.refresh()">刷新</button>
      </div>
      <div class="quota-value">{{ quota.remaining.toLocaleString() }} / {{ quota.total.toLocaleString() }}</div>
      <div class="quota-bar"><span :style="{ width: quota.percent + '%' }"></span></div>
      <p v-if="quota.exhausted" class="quota-warn">额度已用完，请联系管理员补充</p>
    </div>
    <div class="left-foot">
      <span class="guest"><span class="guest-avatar"><LogoMark /></span> 游客</span>
      <button class="icon-btn" type="button" :aria-label="ui.theme === 'dark' ? '切换日间' : '切换夜间'" @click="ui.toggleTheme()">
        <Icon :name="ui.theme === 'dark' ? 'sun' : 'moon'" :size="16" />
      </button>
    </div>

    <Teleport to="body">
      <div v-if="pendingDelete" class="del-overlay" @click.self="pendingDelete = null">
        <section class="del-dialog card" role="dialog" aria-modal="true" aria-label="删除会话">
          <h3 class="del-title">删除会话</h3>
          <p class="muted del-text">确定删除「{{ pendingDelete.title }}」？删除后不可恢复。</p>
          <div class="del-actions">
            <button class="btn" type="button" @click="pendingDelete = null">取消</button>
            <button class="btn btn-danger" type="button" @click="confirmRemove">删除</button>
          </div>
        </section>
      </div>
    </Teleport>
  </aside>
</template>

<style scoped>
.left { display: flex; flex-direction: column; height: 100%; padding: 14px 12px 10px; gap: 12px; }
.left-head { display: flex; align-items: center; gap: 10px; height: 52px; flex: 0 0 auto; padding: 0 6px; }
.left-brand { display: inline-flex; align-items: center; gap: 10px; padding: 0; border: none; background: none; cursor: pointer; color: var(--fg); }
.left-collapse { margin-left: auto; }
.logo { width: 30px; height: 30px; color: var(--fg); }
.logo-text {
  font-family: "Eon Wordmark", var(--font-display); font-weight: 700; font-size: 16.5px; letter-spacing: 0.01em;
  color: var(--fg);
}
.left-brand:hover .logo-text { color: var(--muted); }
.new-chat {
  width: 100%; height: 40px;
  background: transparent; border: 1px solid var(--border); border-radius: var(--radius-sm); color: var(--muted);
  font-weight: 600; letter-spacing: 0.02em;
  position: relative; overflow: hidden;
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.new-chat:hover { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.session-list { flex: 1; overflow-y: auto; display: flex; flex-direction: column; gap: 2px; padding-top: 2px; }
.session-item {
  position: relative;
  display: flex; align-items: center; gap: 8px; padding: 8px 10px;
  border-radius: 10px; cursor: pointer; color: var(--fg);
  transition: background 0.16s ease;
}
.session-item:hover { background: var(--hover); }
.session-item.active { background: var(--hover); }
.session-item.active::before {
  content: ''; position: absolute; left: 0; top: 8px; bottom: 8px; width: 2px;
  border-radius: 2px; background: var(--fg);
}
.session-item.active :deep(svg) { color: var(--accent); }
.session-title { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 13px; }
.session-item.active .session-title { font-weight: 500; }
.session-del { width: 26px; height: 26px; opacity: 0; }
.session-item:hover .session-del:not(:disabled) { opacity: 1; }
.session-del:disabled { opacity: 0.35; cursor: not-allowed; }
.session-spin { color: var(--accent); animation: session-spin 1s linear infinite; }
@keyframes session-spin { to { transform: rotate(360deg); } }
.load-more { padding: 10px; font-size: 12px; color: var(--muted); }
.load-more:hover { color: var(--accent); }
.empty { padding: 10px 8px; font-size: 12px; line-height: 1.6; }
.left-foot { display: flex; align-items: center; gap: 4px; border-top: 1px solid var(--border); padding-top: 10px; }
.quota { border-top: 1px solid var(--border); padding-top: 10px; display: flex; flex-direction: column; gap: 6px; }
.quota-row { display: flex; align-items: center; justify-content: space-between; }
.quota-label { font-size: 12px; color: var(--muted); }
.quota-refresh { font-size: 11px; color: var(--muted); background: none; border: 0; cursor: pointer; }
.quota-refresh:hover { color: var(--accent); }
.quota-value { font-size: 12.5px; color: var(--fg); font-variant-numeric: tabular-nums; }
.quota-bar { height: 4px; border-radius: 2px; background: var(--panel-2); overflow: hidden; }
.quota-bar span { display: block; height: 100%; background: var(--fg); }
.quota.exhausted .quota-bar span { background: var(--danger); }
.quota-warn { margin: 0; font-size: 11px; color: var(--danger); }
.guest { flex: 1; display: inline-flex; align-items: center; gap: 8px; color: var(--muted); font-size: 12.5px; }
.guest-avatar {
  width: 28px; height: 28px; border-radius: 50%; flex: 0 0 auto;
  background: var(--panel); border: 1px solid var(--border);
  color: var(--accent);
  display: inline-flex; align-items: center; justify-content: center;
}
.guest-avatar svg { width: 16px; height: 16px; }
.del-overlay {
  position: fixed; inset: 0; z-index: 70;
  background: rgba(0, 0, 0, 0.6);
  display: flex; align-items: center; justify-content: center; padding: 20px;
}
.del-dialog { width: min(380px, 100%); padding: 20px; background: var(--surface-solid); border-color: var(--border-strong); }
.del-title { margin: 0 0 8px; font-size: 15px; letter-spacing: 0.01em; }
.del-text { margin: 0 0 18px; font-size: 13px; word-break: break-all; }
.del-actions { display: flex; justify-content: flex-end; gap: 8px; }
</style>