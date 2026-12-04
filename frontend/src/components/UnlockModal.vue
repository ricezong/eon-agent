<script setup lang="ts">
// 扫码解锁模态，照搬 z-eon UnlockModal：props 驱动 + 焦点陷阱 + Escape + 过渡。
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'

const props = defineProps<{
  open: boolean
  code: string
  error: string
  loading: boolean
  qrSrc: string
  wechatName: string
}>()

const emit = defineEmits<{
  close: []
  retry: []
}>()

const dialogRef = ref<HTMLElement | null>(null)
const closeRef = ref<HTMLButtonElement | null>(null)
let previousActive: HTMLElement | null = null

watch(() => props.open, async (open) => {
  if (open) {
    if (typeof document !== 'undefined') {
      previousActive = document.activeElement instanceof HTMLElement ? document.activeElement : null
      document.addEventListener('keydown', onKeydown)
    }
    await nextTick()
    closeRef.value?.focus()
  } else {
    if (typeof document !== 'undefined') {
      document.removeEventListener('keydown', onKeydown)
    }
    previousActive?.focus()
    previousActive = null
  }
})

onBeforeUnmount(() => {
  if (typeof document !== 'undefined') {
    document.removeEventListener('keydown', onKeydown)
  }
})

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    event.preventDefault()
    emit('close')
    return
  }
  if (event.key === 'Tab') {
    trapFocus(event)
  }
}

function trapFocus(event: KeyboardEvent) {
  const dialog = dialogRef.value
  if (!dialog) {
    return
  }
  const focusable = Array.from(dialog.querySelectorAll<HTMLElement>(
    'button:not([disabled]), [href], input, select, textarea, [tabindex]:not([tabindex="-1"])',
  ))
  if (focusable.length === 0) {
    return
  }
  const first = focusable[0]
  const last = focusable[focusable.length - 1]
  if (event.shiftKey && document.activeElement === first) {
    event.preventDefault()
    last.focus()
  } else if (!event.shiftKey && document.activeElement === last) {
    event.preventDefault()
    first.focus()
  }
}
</script>

<template>
  <Teleport to="body">
    <Transition name="unlock-fade">
      <div v-if="open" class="unlock-overlay" @click.self="emit('close')">
        <section
          ref="dialogRef"
          class="unlock-dialog"
          role="dialog"
          aria-modal="true"
          aria-labelledby="unlock-title"
          aria-describedby="unlock-instructions"
        >
          <h2 id="unlock-title" class="sr-only">扫码解锁全部功能</h2>

          <button ref="closeRef" class="unlock-close" type="button" aria-label="关闭" @click="emit('close')">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true">
              <path d="m6 6 12 12M18 6 6 18" />
            </svg>
          </button>

          <p class="unlock-brand" aria-hidden="true">EON AGENT</p>

          <div id="unlock-instructions" class="unlock-instructions" aria-live="polite">
            <p class="unlock-hint">扫码或搜索公众号 <strong>{{ wechatName }}</strong></p>
            <p class="unlock-send">
              发送 <strong>{{ code || (loading ? '生成中…' : '—') }}</strong>
            </p>
            <p class="unlock-note">即可解锁全部功能</p>
          </div>

          <p v-if="error" class="unlock-error" role="alert">
            {{ error }}
            <button type="button" class="unlock-retry" @click="emit('retry')">重试</button>
          </p>

          <img
            class="unlock-qr"
            :src="qrSrc"
            alt="公众号二维码"
            width="220"
            height="220"
            loading="lazy"
          />
        </section>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.sr-only {
  position: absolute; width: 1px; height: 1px; margin: -1px;
  padding: 0; overflow: hidden; clip: rect(0 0 0 0); white-space: nowrap; border: 0;
}
.unlock-overlay {
  position: fixed; inset: 0; z-index: 100;
  display: flex; padding: clamp(0.75rem, 3vw, 1.25rem); align-items: center; justify-content: center;
  background: rgba(0, 0, 0, 0.72);

}
html:not(.dark) .unlock-overlay { background: rgba(0, 0, 0, 0.55); }
.unlock-dialog {
  position: relative; overflow: auto; width: 100%; max-width: min(400px, 100%);
  max-height: calc(100dvh - 2.5rem);
  padding: 26px 24px 24px;
  border: 1px solid var(--border-strong);
  border-radius: 24px;
  background: var(--surface-solid);
  color: var(--fg); text-align: center;
  box-shadow: var(--shadow);
}
html:not(.dark) .unlock-dialog {
  box-shadow: var(--shadow-sm);
}
.unlock-brand {
  margin: 0 0 16px;
  font-family: var(--font-mono); font-size: 11px; font-weight: 600; letter-spacing: 0.34em;
  color: var(--fg);
}
.unlock-close {
  position: absolute; top: 12px; right: 12px;
  display: inline-flex; width: 32px; height: 32px; padding: 0;
  align-items: center; justify-content: center;
  border: 1px solid var(--border); border-radius: 50%;
  background: transparent; color: var(--muted); cursor: pointer;
  transition: background 0.16s ease, border-color 0.16s ease, color 0.16s ease;
}
.unlock-close svg { width: 15px; height: 15px; }
.unlock-close:hover { background: var(--hover); border-color: var(--border-strong); color: var(--fg); }
.unlock-qr {
  display: block; width: clamp(150px, min(54vw, 34vh), 210px); height: auto; aspect-ratio: 1;
  margin: 18px auto 0; padding: 10px;
  border: 0; border-radius: 16px;
  background: #ffffff;
  object-fit: contain;
}
.unlock-instructions { display: flex; flex-direction: column; gap: 4px; }
.unlock-instructions p { margin: 0; color: var(--muted); font-size: 13px; line-height: 1.7; }
.unlock-instructions strong { color: var(--fg); font-weight: 600; }
.unlock-instructions .unlock-send { margin-top: 2px; font-size: 12px; }
.unlock-send strong {
  display: inline-block; margin-left: 8px;
  font-family: var(--font-mono); font-size: 26px; letter-spacing: 0.14em; line-height: 1.35;
  vertical-align: -0.1em;
  color: var(--fg);
}
.unlock-instructions .unlock-note { font-size: 12px; }
.unlock-error { margin: 0.85rem 0 0; color: var(--danger); font-size: 0.78rem; line-height: 1.6; }
.unlock-retry {
  padding: 0; border: 0; background: none; color: var(--accent);
  font: inherit; text-decoration: underline; cursor: pointer;
}
.unlock-fade-enter-active, .unlock-fade-leave-active { transition: opacity 150ms ease; }
.unlock-fade-enter-active .unlock-dialog, .unlock-fade-leave-active .unlock-dialog { transition: transform 180ms ease; }
.unlock-fade-enter-from, .unlock-fade-leave-to { opacity: 0; }
.unlock-fade-enter-from .unlock-dialog, .unlock-fade-leave-to .unlock-dialog { transform: translateY(8px) scale(0.985); }
</style>