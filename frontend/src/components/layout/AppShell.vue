<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, watch, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useIdentityStore } from '@/stores/identity'
import { useSessionsStore } from '@/stores/sessions'
import { useUiStore } from '@/stores/ui'
import { useChatStore } from '@/stores/chat'
import { useQuotaStore } from '@/stores/quota'
import { useUnlock } from '@/composables/useUnlock'
import Icon from '@/icons/Icon.vue'
import LeftSidebar from './LeftSidebar.vue'
import TopBar from './TopBar.vue'
import RightPanel from './RightPanel.vue'
import ChatStream from '../chat/ChatStream.vue'
import Composer from '../composer/Composer.vue'
import UnlockModal from '../UnlockModal.vue'
import Toast from '../Toast.vue'

const identity = useIdentityStore()
const sessions = useSessionsStore()
const ui = useUiStore()
const chat = useChatStore()
const quota = useQuotaStore()
const unlock = reactive(useUnlock())
const route = useRoute()
const router = useRouter()
const started = computed(() => !!sessions.currentId || chat.items.length > 0)
// 首页（未开始对话）不展示右栏；TopBar 也会隐藏，届时没有切换按钮可关它。
const rightVisible = computed(() => ui.rightOpen && started.value)

// URL ↔ 当前会话双向同步：刷新按 /s/:id 恢复会话，而非回到首页。
watch(() => route.params.id, (id) => {
  const sid = typeof id === 'string' ? id : null
  if (sid) {
    if (sessions.currentId !== sid) void chat.openSession(sid).catch(() => undefined)
  } else if (sessions.currentId) {
    chat.newChat()
  }
}, { immediate: true })
watch(() => sessions.currentId, (id) => {
  if (id) {
    if (route.params.id !== id) void router.replace(`/s/${id}`)
  } else if (route.path !== '/') {
    void router.replace('/')
  }
})

async function boot(): Promise<void> {
  if (identity.ready) {
    await sessions.loadList().catch(() => undefined)
    void quota.refresh()
  } else identity.openGate()
}

onMounted(boot)
// 重扫码拿到新 token 后刷新列表并按 URL 恢复会话。
watch(() => identity.ready, async (ready) => {
  if (!ready) return
  await sessions.loadList().catch(() => undefined)
  void quota.refresh()
  const sid = typeof route.params.id === 'string' ? route.params.id : null
  if (sid) await chat.openSession(sid).catch(() => undefined)
})
// 门禁打开：已有解锁会话直接换 token，否则请求口令并轮询；关闭则停轮询。
watch(() => identity.gateOpen, async (open) => {
  if (open) {
    if (!(await identity.refresh())) await unlock.requestCode().catch(() => undefined)
  } else {
    unlock.stopPolling()
  }
}, { immediate: true })
watch(() => unlock.unlocked, async (unlocked) => {
  if (unlocked) await identity.refresh()
})
onBeforeUnmount(() => {
  unlock.stopPolling()
  chat.closeAll()
  chat.dispose()
})
</script>

<template>
  <div class="shell" :class="{ 'left-open': ui.leftOpen, 'right-open': rightVisible }">
    <div v-if="ui.leftOpen" class="scrim left-scrim" @click="ui.leftOpen = false"></div>
    <LeftSidebar class="shell-left" />
    <main class="shell-main">
      <button v-if="!started && !ui.leftOpen" class="home-menu icon-btn" type="button" aria-label="展开会话列表" @click="ui.leftOpen = true">
        <Icon name="menu" :size="18" />
      </button>
      <TopBar />
      <ChatStream />
      <Composer />
    </main>
    <div v-if="rightVisible" class="scrim right-scrim" @click="ui.rightOpen = false"></div>
    <RightPanel class="shell-right" />
    <UnlockModal
      :open="identity.gateOpen"
      :code="unlock.code"
      :error="unlock.error"
      :loading="unlock.checking"
      qr-src="/wechat-qr.jpg"
      wechat-name="Eon元"
      @close="identity.closeGate()"
      @retry="unlock.requestCode().catch(() => undefined)"
    />
    <Toast />
  </div>
</template>

<style scoped>
.shell { display: flex; height: 100%; overflow: hidden; }
.shell-left {
  width: var(--left-w); flex: 0 0 auto;
  background: var(--bg-sidebar);


  border-right: 1px solid var(--border);
}
.shell-main { flex: 1; min-width: 0; display: flex; flex-direction: column; position: relative; }
.shell-right { width: var(--right-w); flex: 0 0 auto; }
.scrim {
  position: fixed; inset: 0; z-index: 30;
  background: rgba(0, 0, 0, 0.55);


}
.home-menu {
  display: inline-flex; position: fixed; top: 14px; left: 14px; z-index: 20;
  width: 36px; height: 36px;
  background: transparent; color: var(--muted); border: 1px solid var(--border); border-radius: 10px;
  box-shadow: var(--shadow-sm);
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.home-menu:hover { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }

/* 宽屏：右栏静态显隐，左栏常显 */
@media (min-width: 1280px) {
  .shell:not(.right-open) .shell-right { display: none; }
  .right-scrim { display: none; }
}
/* 中屏：右栏抽屉 */
@media (max-width: 1279px) {
  .shell-right {
    position: fixed; right: 0; top: 0; bottom: 0; z-index: 40;
    transform: translateX(100%); transition: transform 0.25s ease; box-shadow: var(--shadow);
  }
  /* 抽屉脱离文档流，需要不透明底板保证可读性。 */
  .shell .shell-right { background: var(--surface-solid); }
  .shell.right-open .shell-right { transform: none; }
  .shell:not(.right-open) .right-scrim { display: none; }
}
/* 窄屏：左栏亦抽屉 */
@media (max-width: 899px) {
  .shell-left {
    position: fixed; left: 0; top: 0; bottom: 0; z-index: 40;
    transform: translateX(-100%); transition: transform 0.25s ease; box-shadow: var(--shadow);
  }
  .shell .shell-left { background: var(--surface-solid); }
  .shell.left-open .shell-left { transform: none; }
  .shell:not(.left-open) .left-scrim { display: none; }
}
@media (min-width: 900px) {
  .left-scrim { display: none; }
  .shell:not(.left-open) .shell-left { display: none; }
}
</style>