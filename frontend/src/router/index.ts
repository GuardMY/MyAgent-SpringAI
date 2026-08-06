import { createRouter, createWebHistory, RouteRecordRaw } from 'vue-router'
import AppLayout from '@/components/layout/AppLayout.vue'
import { useAuthStore } from '@/stores/auth'

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/LoginView.vue'),
    meta: { title: '登录', guestOnly: true },
  },
  {
    path: '/',
    component: AppLayout,
    redirect: '/chat',
    meta: { requiresAuth: true },
    children: [
      {
        path: 'chat',
        name: 'Chat',
        component: () => import('@/views/ChatView.vue'),
        meta: { title: '对话' },
      },
      {
        path: 'config',
        name: 'Config',
        component: () => import('@/views/ConfigView.vue'),
        meta: { title: '配置管理', requiresAdmin: true },
      },
      {
        path: 'memory',
        name: 'Memory',
        component: () => import('@/views/MemoryView.vue'),
        meta: { title: '记忆管理' },
      },
      {
        path: 'tools',
        name: 'Tools',
        component: () => import('@/views/ToolsView.vue'),
        meta: { title: '工具管理', requiresAdmin: true },
      },
      {
        path: 'knowledge',
        name: 'Knowledge',
        component: () => import('@/views/KnowledgeView.vue'),
        meta: { title: '知识库', requiresAdmin: true },
      },
    ],
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
})

router.beforeEach(async (to) => {
  const authStore = useAuthStore()
  const requiresAuth = to.matched.some(record => record.meta.requiresAuth)

  if (requiresAuth) {
    const authenticated = await authStore.initialize()
    if (!authenticated) {
      return {
        name: 'Login',
        query: { redirect: to.fullPath },
      }
    }

    if (to.matched.some(record => record.meta.requiresAdmin) && !authStore.hasRole('ADMIN')) {
      return { name: 'Chat' }
    }
  }

  if (to.matched.some(record => record.meta.guestOnly)) {
    const authenticated = await authStore.initialize()
    if (authenticated) {
      const redirect = typeof to.query.redirect === 'string' && to.query.redirect.startsWith('/')
        && !to.query.redirect.startsWith('//')
        ? to.query.redirect
        : '/chat'
      return redirect
    }
  }

  return true
})

export default router
