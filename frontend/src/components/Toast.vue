<script setup lang="ts">
// 全局错误/提示弹窗：顶部浮层，自动消失，可手动关闭。
import Icon from '@/icons/Icon.vue'
import { useUiStore } from '@/stores/ui'

const ui = useUiStore()
</script>

<template>
  <Teleport to="body">
    <Transition name="toast-fade">
      <div v-if="ui.toast" class="toast card" :class="ui.toast.kind" role="alert">
        <Icon :name="ui.toast.kind === 'error' ? 'warning' : 'check'" :size="16" />
        <span class="toast-msg">{{ ui.toast.message }}</span>
        <button class="icon-btn toast-close" type="button" aria-label="关闭提示" @click="ui.dismissToast()">
          <Icon name="close" :size="14" />
        </button>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.toast {
  position: fixed; top: 16px; left: 50%; transform: translateX(-50%); z-index: 120;
  display: flex; align-items: center; gap: 10px; padding: 10px 14px;
  max-width: min(480px, calc(100vw - 32px));
  box-shadow: var(--shadow);
  border-radius: 14px;
}
.toast.error { border-color: color-mix(in srgb, var(--danger) 55%, var(--border)); }
.toast.error :deep(svg) { color: var(--danger); }
.toast.info { border-color: color-mix(in srgb, var(--accent) 45%, var(--border)); }
.toast.info :deep(svg) { color: var(--accent); }
.toast-msg { font-size: 13px; color: var(--fg); }
.toast-close { width: 24px; height: 24px; }
.toast-fade-enter-active, .toast-fade-leave-active { transition: opacity 0.18s ease, transform 0.18s ease; }
.toast-fade-enter-from, .toast-fade-leave-to { opacity: 0; transform: translateX(-50%) translateY(-8px); }
</style>