<script setup lang="ts">
// 运维后管：扫码身份 + 管理员白名单校验通过后，列表展示全部用户并支持搜索与重置已消耗。
import { onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import UnlockModal from '@/components/UnlockModal.vue'
import { useUnlock } from '@/composables/useUnlock'
import * as adminApi from '@/api/admin'
import type { AdminUser } from '@/api/admin'
import { ApiError } from '@/api/http'
import { useIdentityStore } from '@/stores/identity'

const identity = useIdentityStore()
const unlock = reactive(useUnlock())
const router = useRouter()

const authorized = ref(false)
const forbidden = ref(false)
const checking = ref(false)
const users = ref<AdminUser[]>([])
const keyword = ref('')
const loading = ref(false)
const resetting = ref<string | null>(null)
const resetReason = ref('')
const resetBusy = ref(false)
const error = ref('')
const notice = ref('')
let searchTimer: ReturnType<typeof setTimeout> | undefined
let loadSeq = 0

function messageOf(cause: unknown): string {
  return cause instanceof Error ? cause.message : '请求失败，请稍后重试'
}

function format(value: number): string {
  return value.toLocaleString('zh-CN')
}

async function loadUsers(): Promise<void> {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const rows = await adminApi.users(keyword.value.trim())
    if (seq !== loadSeq) return // 丢弃过期响应
    users.value = rows
  } catch (cause) {
    if (seq === loadSeq) error.value = messageOf(cause)
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function onKeyword(): void {
  if (searchTimer) clearTimeout(searchTimer)
  searchTimer = setTimeout(() => { void loadUsers() }, 300)
}

async function checkAccess(): Promise<void> {
  if (!identity.ready) {
    identity.openGate()
    return
  }
  checking.value = true
  error.value = ''
  try {
    await adminApi.me()
    authorized.value = true
    forbidden.value = false
    await loadUsers()
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 403) {
      forbidden.value = true
      authorized.value = false
    } else {
      error.value = messageOf(cause)
    }
  } finally {
    checking.value = false
  }
}

function askReset(userId: string): void {
  resetting.value = userId
  resetReason.value = ''
  notice.value = ''
}

async function confirmReset(userId: string): Promise<void> {
  if (resetBusy.value) return
  resetBusy.value = true
  error.value = ''
  notice.value = ''
  try {
    await adminApi.reset(userId, resetReason.value.trim())
    notice.value = `已重置 ${userId} 的已消耗额度`
    resetting.value = null
    await loadUsers()
  } catch (cause) {
    error.value = messageOf(cause)
  } finally {
    resetBusy.value = false
  }
}

watch(() => identity.gateOpen, async (open) => {
  if (open) {
    // 已有扫码会话时直接换 token，并立即重校验权限
    if (await identity.refresh()) {
      await checkAccess()
    } else {
      await unlock.requestCode().catch(() => undefined)
    }
  } else {
    unlock.stopPolling()
  }
}, { immediate: true })

watch(() => unlock.unlocked, async (unlocked) => {
  if (unlocked) {
    await identity.refresh()
    await checkAccess()
  }
})

onMounted(() => {
  if (identity.ready) void checkAccess()
  else identity.openGate()
})

onBeforeUnmount(() => {
  unlock.stopPolling()
  if (searchTimer) clearTimeout(searchTimer)
})
</script>

<template>
  <div class="admin">
    <header class="admin-head">
      <h1>运维后管</h1>
      <button class="link" type="button" @click="router.push('/')">返回应用</button>
    </header>

    <p v-if="checking" class="muted">正在校验管理员身份…</p>

    <section v-else-if="forbidden" class="card">
      <p>当前账号无管理权限。</p>
      <button class="btn" type="button" @click="identity.clear(); identity.openGate()">切换账号</button>
    </section>

    <section v-else-if="authorized" class="panel">
      <div class="toolbar">
        <input v-model="keyword" placeholder="搜索用户标识" @input="onKeyword" />
        <button class="btn" type="button" :disabled="loading" @click="loadUsers">
          {{ loading ? '加载中…' : '刷新' }}
        </button>
      </div>

      <div class="table">
        <div class="thead">
          <span>用户标识</span><span>总额</span><span>已用</span><span>剩余</span><span>状态</span><span>操作</span>
        </div>
        <p v-if="!users.length && !loading" class="empty">暂无用户</p>
        <template v-for="user in users" :key="user.user_id">
          <div class="tr">
            <span class="sub" :title="user.user_id">{{ user.user_id }}</span>
            <span class="mono">{{ format(user.total_quota_tokens) }}</span>
            <span class="mono">{{ format(user.used_tokens) }}</span>
            <span class="mono">{{ format(user.remaining_tokens) }}</span>
            <span :class="['state', user.exhausted ? 'bad' : 'good']">{{ user.exhausted ? '已耗尽' : '正常' }}</span>
            <button class="btn sm" type="button" @click="askReset(user.user_id)">重置</button>
          </div>
          <div v-if="resetting === user.user_id" class="confirm">
            <input v-model="resetReason" placeholder="原因（选填，写入审计）" />
            <button class="btn sm danger" type="button" :disabled="resetBusy" @click="confirmReset(user.user_id)">确认重置</button>
            <button class="btn sm" type="button" @click="resetting = null">取消</button>
          </div>
        </template>
      </div>

      <p v-if="notice" class="ok">{{ notice }}</p>
      <p v-if="error" class="err">{{ error }}</p>
    </section>

    <p v-else-if="error" class="err">{{ error }}</p>

    <UnlockModal
      :open="identity.gateOpen"
      :code="unlock.code"
      :error="unlock.error"
      :loading="unlock.checking"
      qr-src="/wechat-qr.jpg"
      wechat-name="Eon元"
      @close="identity.closeGate()"
      @retry="unlock.requestCode()"
    />
  </div>
</template>

<style scoped>
.admin { max-width: 980px; margin: 40px auto; padding: 0 20px; display: flex; flex-direction: column; gap: 16px; }
.admin-head { display: flex; align-items: center; justify-content: space-between; }
.admin-head h1 { font-size: 20px; margin: 0; }
.link { background: none; border: none; color: var(--muted); cursor: pointer; font-size: 13px; }
.card, .panel { border: 1px solid var(--border); border-radius: 10px; padding: 20px; display: flex; flex-direction: column; gap: 16px; }
.toolbar { display: flex; gap: 10px; }
.toolbar input { flex: 1; min-width: 0; padding: 8px 12px; border: 1px solid var(--border); border-radius: 7px; background: transparent; color: var(--fg); font: inherit; font-size: 13px; }
.table { display: flex; flex-direction: column; }
.thead, .tr { display: grid; grid-template-columns: minmax(0, 2.4fr) 1fr 1fr 1fr 0.8fr 0.7fr; gap: 12px; align-items: center; padding: 10px 4px; border-bottom: 1px solid var(--border); font-size: 13px; }
.thead { color: var(--muted); font-size: 12px; }
.sub { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.mono { font-variant-numeric: tabular-nums; }
.state.good { color: var(--ok, #067647); }
.state.bad { color: var(--danger, #b42318); }
.confirm { display: flex; gap: 10px; padding: 10px 4px; border-bottom: 1px solid var(--border); }
.confirm input { flex: 1; min-width: 0; padding: 6px 10px; border: 1px solid var(--border); border-radius: 7px; background: transparent; color: var(--fg); font: inherit; font-size: 13px; }
.btn { padding: 7px 14px; border: 1px solid var(--border); border-radius: 7px; background: transparent; color: var(--fg); cursor: pointer; font-size: 13px; }
.btn:hover { background: var(--hover); }
.btn:disabled { opacity: 0.5; cursor: not-allowed; }
.btn.sm { padding: 4px 10px; font-size: 12px; }
.btn.danger { border-color: var(--danger, #b42318); color: var(--danger, #b42318); }
.empty { color: var(--muted); font-size: 13px; padding: 24px 4px; }
.ok { color: var(--ok, #067647); font-size: 13px; }
.err { color: var(--danger, #b42318); font-size: 13px; }
.muted { color: var(--muted); font-size: 13px; }
</style>
