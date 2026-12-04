<script setup lang="ts">
import { computed } from 'vue'
import Icon from '@/icons/Icon.vue'
import { useChatStore } from '@/stores/chat'
import { useSessionsStore } from '@/stores/sessions'
import { useUiStore } from '@/stores/ui'

const sessions = useSessionsStore()
const chat = useChatStore()
const ui = useUiStore()
// 未开始对话（首页/新会话）不展示顶栏。
const started = computed(() => !!sessions.currentId || chat.items.length > 0)
// 详情属于上一个会话时不能拿来当标题；切换期间用列表里的标题占位，避免闪旧标题。
const title = computed(() => {
  const detail = sessions.detail
  if (detail && detail.session_id === sessions.currentId) return detail.title
  return sessions.list.find((item) => item.session_id === sessions.currentId)?.title || '新会话'
})
</script>

<template>
  <header v-if="started" class="topbar">
    <button v-if="!ui.leftOpen" class="icon-btn hamburger" type="button" aria-label="展开会话列表" @click="ui.leftOpen = true">
      <Icon name="menu" :size="18" />
    </button>
    <h1 class="title">{{ title }}</h1>
    <button class="icon-btn right-toggle" :class="{ active: ui.rightOpen }" type="button"
      :aria-label="ui.rightOpen ? '收起右栏' : '展开右栏'" @click="ui.rightOpen = !ui.rightOpen">
      <Icon name="panel" :size="18" />
    </button>
  </header>
</template>

<style scoped>
.topbar {
  position: relative; z-index: 5;
  display: flex; align-items: center; gap: 10px;
  height: 56px; flex: 0 0 auto; padding: 0 var(--main-gutter);
  border-bottom: 1px solid var(--border);
  background: var(--bg);


}
.title {
  display: block;
  flex: 1; min-width: 0; margin: 0;
  font-size: 15px; font-weight: 600; letter-spacing: 0.005em;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.title::before {
  content: ''; display: inline-block;
  width: 7px; height: 7px; margin-right: 10px;
  border-radius: 50%;
  background: var(--fg);
  vertical-align: middle;
}
.hamburger { display: inline-flex; }
.right-toggle.active { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
</style>