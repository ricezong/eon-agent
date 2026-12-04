import { createRouter, createWebHistory } from 'vue-router'

export default createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'home', component: () => import('@/components/layout/AppShell.vue') },
    { path: '/s/:id', name: 'session', component: () => import('@/components/layout/AppShell.vue') },
    { path: '/admin', name: 'admin', component: () => import('@/components/admin/AdminView.vue') },
  ],
})