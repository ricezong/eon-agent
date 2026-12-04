import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { getToken, setToken, setUnauthorizedHandler } from '@/api/http'
import { fetchIdentity } from '@/api/scan'

const SUB_KEY = 'eon.identity.sub'

// 身份与扫码门禁：token 存 localStorage；401 时清空并重开门禁。
export const useIdentityStore = defineStore('identity', () => {
  const token = ref<string | null>(getToken())
  const sub = ref<string | null>(localStorage.getItem(SUB_KEY))
  const gateOpen = ref(false)
  const ready = computed(() => !!token.value)

  function openGate(): void { gateOpen.value = true }
  function closeGate(): void { gateOpen.value = false }

  function adoptIdentity(id: { token: string; sub: string }): void {
    setToken(id.token)
    token.value = id.token
    sub.value = id.sub
    localStorage.setItem(SUB_KEY, id.sub)
    closeGate()
  }

  function clear(): void {
    setToken(null)
    token.value = null
    sub.value = null
    localStorage.removeItem(SUB_KEY)
  }

  // 凭 EON_SESSION cookie 尝试换取新 token；成功返回 true。
  async function refresh(): Promise<boolean> {
    const id = await fetchIdentity()
    if (id) {
      adoptIdentity(id)
      return true
    }
    return false
  }

  setUnauthorizedHandler(() => {
    clear()
    openGate()
  })

  return { token, sub, gateOpen, ready, openGate, closeGate, adoptIdentity, clear, refresh }
})