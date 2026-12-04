import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

// 开发代理：业务接口默认本地 eon-agent(8080)，扫码/微信回调默认远程已部署 eon-scan。
// 远程 scan 的 EON_SESSION 为 Domain=.kong.gz.cn，localhost 开发需重写 cookie 域才能存下。
const scanTarget = process.env.EON_SCAN_TARGET || 'https://scan.kong.gz.cn'
const agentTarget = process.env.EON_AGENT_TARGET || 'http://127.0.0.1:8080'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    port: 5173,
    proxy: {
      '/api/v1': { target: agentTarget, changeOrigin: true },
      '/api/auth': { target: scanTarget, changeOrigin: true, cookieDomainRewrite: 'localhost' },
      '/api/wechat': { target: scanTarget, changeOrigin: true, cookieDomainRewrite: 'localhost' },
      '/api/health': { target: scanTarget, changeOrigin: true },
    },
  },
  build: {
    outDir: 'dist',
    emptyOutDir: true,
  },
})