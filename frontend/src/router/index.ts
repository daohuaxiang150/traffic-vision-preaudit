import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import AppLayout from '@/layouts/AppLayout.vue'
import { getHomePathByRole, useAuthStore } from '@/stores/auth'
import type { UserRole } from '@/types/api'

declare module 'vue-router' {
  interface RouteMeta {
    requiresAuth?: boolean
    roles?: UserRole[]
    title?: string
    guestOnly?: boolean
  }
}

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'root',
    redirect: () => {
      const authStore = useAuthStore()
      return authStore.isAuthenticated ? getHomePathByRole(authStore.role) : '/login'
    }
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/auth/LoginView.vue'),
    meta: { guestOnly: true, title: '统一登录门户' }
  },
  {
    path: '/register',
    name: 'register',
    component: () => import('@/views/auth/RegisterView.vue'),
    meta: { guestOnly: true, title: '市民账号注册' }
  },
  {
    path: '/403',
    name: 'forbidden',
    component: () => import('@/views/auth/ForbiddenView.vue'),
    meta: { title: '无权限访问' }
  },
  {
    path: '/citizen',
    component: AppLayout,
    redirect: '/citizen/upload',
    meta: { requiresAuth: true, roles: ['ROLE_CITIZEN'] },
    children: [
      {
        path: 'upload',
        name: 'citizen-upload',
        component: () => import('@/views/citizen/CitizenUploadView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_CITIZEN'], title: '证据上传与预检' }
      },
      {
        path: 'packages',
        name: 'citizen-packages',
        component: () => import('@/views/citizen/CitizenPackageListView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_CITIZEN'], title: '我的举报记录' }
      },
      {
        path: 'packages/:id',
        name: 'citizen-package-detail',
        component: () => import('@/views/citizen/CitizenPackageDetailView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_CITIZEN'], title: '证据包详情与瑕疵说明' }
      }
    ]
  },
  {
    path: '/officer',
    component: AppLayout,
    redirect: '/officer/queue',
    meta: { requiresAuth: true, roles: ['ROLE_OFFICER', 'ROLE_ADMIN'] },
    children: [
      {
        path: 'queue',
        name: 'officer-queue',
        component: () => import('@/views/officer/OfficerQueueView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_OFFICER', 'ROLE_ADMIN'], title: '三级优先级复核队列' }
      },
      {
        path: 'reviews/:packageId',
        name: 'officer-workbench',
        component: () => import('@/views/officer/OfficerWorkbenchView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_OFFICER', 'ROLE_ADMIN'], title: '民警人工终审工作台' }
      },
      {
        path: 'logs',
        name: 'officer-logs',
        component: () => import('@/views/officer/OfficerLogsView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_OFFICER', 'ROLE_ADMIN'], title: '历史签发日志与个人效能' }
      }
    ]
  },
  {
    path: '/admin',
    component: AppLayout,
    redirect: '/admin/dashboard',
    meta: { requiresAuth: true, roles: ['ROLE_ADMIN'] },
    children: [
      {
        path: 'dashboard',
        name: 'admin-dashboard',
        component: () => import('@/views/admin/AdminDashboardView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_ADMIN'], title: '效能与瑕疵统计看板' }
      },
      {
        path: 'rules',
        name: 'admin-rules',
        component: () => import('@/views/admin/AdminRulesView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_ADMIN'], title: '动态合规规则配置' }
      },
      {
        path: 'weights',
        name: 'admin-weights',
        component: () => import('@/views/admin/AdminWeightsView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_ADMIN'], title: '复核评分权重与分级阈值' }
      },
      {
        path: 'clauses',
        name: 'admin-clauses',
        component: () => import('@/views/admin/AdminClausesView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_ADMIN'], title: '规范条文知识库' }
      },
      {
        path: 'users',
        name: 'admin-users',
        component: () => import('@/views/admin/AdminUsersView.vue'),
        meta: { requiresAuth: true, roles: ['ROLE_ADMIN'], title: '账号与角色管理' }
      }
    ]
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/'
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

const APP_TITLE = '证审 · 违法停车证据智能预审系统'

router.beforeEach(async (to) => {
  const authStore = useAuthStore()

  if (authStore.accessToken && !authStore.sessionVerified) {
    await authStore.fetchCurrentUser()
  }

  if (to.meta.guestOnly && authStore.isAuthenticated) {
    return getHomePathByRole(authStore.role)
  }

  if (to.meta.requiresAuth && !authStore.isAuthenticated) {
    return {
      path: '/login',
      query: { redirect: to.fullPath }
    }
  }

  const allowedRoles = to.meta.roles
  if (allowedRoles && allowedRoles.length > 0) {
    if (!authStore.role || !allowedRoles.includes(authStore.role)) {
      return '/403'
    }
  }

  return true
})

router.afterEach((to) => {
  if (typeof document !== 'undefined') {
    document.title = to.meta.title ? `${to.meta.title} - ${APP_TITLE}` : APP_TITLE
  }
})

export default router
