<script setup lang="ts">
// 首页空态：logo + 标语 + 真实数据概览 + 能力引导。
import { onMounted, ref } from 'vue'
import * as agent from '@/api/agent'
import { useIdentityStore } from '@/stores/identity'
import { useSessionsStore } from '@/stores/sessions'
import LogoMark from '../LogoMark.vue'

const identity = useIdentityStore()
const sessions = useSessionsStore()
const memoryCount = ref(0)
const capabilities = [
  { name: '查资料', desc: '网页、新闻多轮检索，关键结论交叉核实' },
  { name: '找资源', desc: '视频、音乐、小说、漫画，给出可访问地址' },
  { name: '读文档', desc: '阅读附件与文档，图片也可识别' },
  { name: '写报告', desc: '整理资料与时间线，带来源落盘报告' },
]

onMounted(async () => {
  memoryCount.value = (await agent.memories().catch(() => [])).length
})
</script>

<template>
  <div class="home">
    <LogoMark class="home-logo" animated />
    <h1 class="home-title">不止于检索</h1>
    <p class="home-sub muted">Eon Agent · 找资源、读资料、写报告</p>
    <p class="home-stats muted">{{ sessions.list.length }} 个会话 · {{ memoryCount }} 条记忆</p>
    <div class="home-caps">
      <div v-for="c in capabilities" :key="c.name" class="cap">
        <span class="cap-name">{{ c.name }}</span>
        <span class="cap-desc muted">{{ c.desc }}</span>
      </div>
    </div>
    <button v-if="!identity.ready" class="btn btn-primary home-gate" type="button" @click="identity.openGate()">
      扫码开始体验
    </button>
  </div>
</template>

<style scoped>
.home {
  position: relative; flex: 1; min-height: 0;
  display: flex; flex-direction: column; align-items: center; justify-content: center;
  gap: 8px; padding: 32px 0 20px; text-align: center;
}
.home > * { position: relative; z-index: 1; }
.home-logo {
  width: 74px; height: 74px; padding: 16px;
  color: var(--accent);
  border: 1px solid var(--border-strong); border-radius: 24px;
  background: var(--surface-solid);
}
.home-title {
  margin: 12px 0 0;
  font-size: 46px; font-weight: 700; letter-spacing: -0.01em; line-height: 1.2;
  color: var(--fg);
}
.home-sub { margin: 0; font-size: 14.5px; color: var(--fg); opacity: 0.72; }
.home-stats {
  display: inline-flex; align-items: center; gap: 8px;
  margin: 8px 0 0; padding: 4px 12px;
  font-size: 11.5px; color: var(--muted);
  border: 1px solid var(--border); border-radius: 999px;
  background: var(--panel);


}
.home-caps {
  width: min(600px, 100%); margin-top: 28px; padding-top: 0;
  border-top: 0;
  display: grid; grid-template-columns: repeat(2, 1fr); gap: 12px;
}
.cap {
  position: relative; overflow: hidden;
  display: flex; flex-direction: column; align-items: flex-start;
  gap: 6px; padding: 18px; text-align: left;
  background: var(--panel);
  border: 1px solid var(--border); border-radius: 16px;


}
.cap::before {
  content: ''; position: absolute; inset: 0 0 auto 0; height: 1px;
  background: var(--fg); opacity: 0.5;
}
.cap-name { font-size: 13.5px; font-weight: 600; color: var(--fg); }
.cap-desc { font-size: 12.5px; line-height: 1.6; }
.home-gate { margin-top: 20px; }
@media (max-width: 640px) {
  .home-title { font-size: 34px; }
  .home-caps { grid-template-columns: 1fr; gap: 10px; }
}
</style>
