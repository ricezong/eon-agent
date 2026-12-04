import { defineStore } from 'pinia'
import { ref } from 'vue'

const THEME_KEY = 'eon.ui.theme'

// 界面状态：明暗主题、左/右抽屉、设置抽屉。
export const useUiStore = defineStore('ui', () => {
  const theme = ref<'dark' | 'light'>(
    (localStorage.getItem(THEME_KEY) as 'dark' | 'light') || 'dark',
  )
  const leftOpen = ref(window.innerWidth >= 900)
  const rightOpen = ref(false)
  const toast = ref<{ message: string; kind: 'error' | 'info' } | null>(null)
  let toastTimer: ReturnType<typeof setTimeout> | undefined

  function showToast(message: string, kind: 'error' | 'info' = 'error'): void {
    toast.value = { message, kind }
    if (toastTimer) clearTimeout(toastTimer)
    toastTimer = setTimeout(() => { toast.value = null }, 4000)
  }

  function dismissToast(): void {
    if (toastTimer) clearTimeout(toastTimer)
    toast.value = null
  }

  function applyTheme(): void {
    document.documentElement.classList.toggle('dark', theme.value === 'dark')
    localStorage.setItem(THEME_KEY, theme.value)
  }

  function toggleTheme(): void {
    theme.value = theme.value === 'dark' ? 'light' : 'dark'
    applyTheme()
  }

  applyTheme()

  return { theme, leftOpen, rightOpen, toast, toggleTheme, showToast, dismissToast }
})