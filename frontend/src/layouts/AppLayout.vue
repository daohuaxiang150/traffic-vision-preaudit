<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { getRoleLabel } from '@/utils/format'
import { useTheme } from '@/utils/theme'

type NavIconKey =
  | 'upload'
  | 'list'
  | 'layers'
  | 'history'
  | 'chart'
  | 'sliders'
  | 'scale'
  | 'book'
  | 'users'

interface NavItem {
  path: string
  label: string
  icon: NavIconKey
  badge?: string
}

const authStore = useAuthStore()
const route = useRoute()
const router = useRouter()
const { theme, toggleTheme } = useTheme()
const mobileMenuOpen = ref(false)

const navGroups = computed<{ title: string; items: NavItem[] }[]>(() => {
  const role = authStore.role
  if (role === 'ROLE_CITIZEN') {
    return [
      {
        title: '市民上报',
        items: [
          { path: '/citizen/upload', label: '上传证据包', icon: 'upload' },
          { path: '/citizen/packages', label: '我的举报记录', icon: 'list' }
        ]
      }
    ]
  }
  if (role === 'ROLE_OFFICER') {
    return [
      {
        title: '人工终审',
        items: [
          { path: '/officer/queue', label: '三级优先级队列', icon: 'layers' },
          { path: '/officer/logs', label: '签发日志与效能', icon: 'history' }
        ]
      }
    ]
  }
  if (role === 'ROLE_ADMIN') {
    return [
      {
        title: '概览',
        items: [
          { path: '/admin/dashboard', label: '效能与瑕疵看板', icon: 'chart' }
        ]
      },
      {
        title: '规则与治理',
        items: [
          { path: '/admin/rules', label: '合规规则阈值', icon: 'sliders' },
          { path: '/admin/weights', label: '复核评分权重', icon: 'scale' },
          { path: '/admin/clauses', label: '规范条文知识库', icon: 'book' },
          { path: '/admin/users', label: '账号与角色管理', icon: 'users' }
        ]
      },
      {
        title: '只读巡检',
        items: [
          { path: '/officer/queue', label: '终审队列巡检', icon: 'layers', badge: '只读' },
          { path: '/officer/logs', label: '终审审计日志', icon: 'history' }
        ]
      }
    ]
  }
  return []
})

const activeMenu = computed(() => {
  if (route.path.startsWith('/citizen/packages')) {
    return '/citizen/packages'
  }
  if (route.path.startsWith('/officer/reviews')) {
    return '/officer/queue'
  }
  return route.path
})

const activeGroupTitle = computed(() => {
  const matched = navGroups.value.find((group) =>
    group.items.some((item) => item.path === activeMenu.value)
  )
  return matched?.title ?? ''
})

const displayName = computed(
  () => authStore.user?.realName || authStore.user?.username || ''
)

const userInitial = computed(() => {
  const name = displayName.value.trim()
  return name ? name.slice(0, 1).toUpperCase() : 'U'
})

function handleSelect(index: string) {
  mobileMenuOpen.value = false
  if (index !== route.path) {
    router.push(index)
  }
}

function handleLogout() {
  mobileMenuOpen.value = false
  authStore.clearSession()
  router.replace('/login')
}
</script>

<template>
  <div class="min-h-screen min-h-dvh flex bg-background text-foreground">
    <aside class="hidden lg:flex w-[236px] shrink-0 bg-sidebar text-sidebar-foreground flex-col sticky top-0 h-dvh px-3 py-3.5">
      <div class="px-2 pb-4 flex items-center justify-between gap-2">
        <div class="flex items-center gap-2.5 min-w-0">
          <div class="size-7 rounded-lg bg-primary text-primary-foreground flex items-center justify-center shrink-0">
            <svg aria-hidden="true" viewBox="0 0 24 24" class="size-4" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
              <path d="M4 9V6a2 2 0 012-2h3M15 4h3a2 2 0 012 2v3M20 15v3a2 2 0 01-2 2h-3M9 20H6a2 2 0 01-2-2v-3" />
              <circle cx="12" cy="12" r="2.5" />
            </svg>
          </div>
          <div class="min-w-0 flex items-baseline gap-1.5">
            <span class="text-sm font-semibold tracking-tight text-sidebar-foreground truncate">证审</span>
            <span class="text-[11px] font-mono text-sidebar-muted">v1.3</span>
          </div>
        </div>
        <span class="text-[10px] font-mono text-sidebar-muted px-1.5 py-0.5 rounded bg-sidebar-elevated border border-sidebar-border shrink-0">
          YOLO
        </span>
      </div>

      <nav aria-label="主导航" class="flex-1 overflow-y-auto flex flex-col gap-5 py-1">
        <div v-for="group in navGroups" :key="group.title" class="flex flex-col gap-0.5">
          <div class="px-2.5 pb-1.5 text-[11px] font-medium text-sidebar-muted">
            {{ group.title }}
          </div>
          <button
            v-for="item in group.items"
            :key="item.path"
            type="button"
            :aria-current="activeMenu === item.path ? 'page' : undefined"
            class="ui-press w-full flex items-center justify-between gap-2 px-2.5 py-[7px] rounded-lg text-[13px] text-left cursor-pointer border border-transparent"
            :class="
              activeMenu === item.path
                ? 'ui-nav-active'
                : 'text-sidebar-muted hover:bg-sidebar-hover hover:text-sidebar-foreground'
            "
            @click="handleSelect(item.path)"
          >
            <span class="flex items-center gap-2.5 min-w-0">
              <svg v-if="item.icon === 'upload'" aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 16V4m0 0l-4 4m4-4l4 4" />
                <path d="M4 17v2a1 1 0 001 1h14a1 1 0 001-1v-2" />
              </svg>
              <svg v-else-if="item.icon === 'list'" aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
                <path d="M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01" />
              </svg>
              <svg v-else-if="item.icon === 'layers'" aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3l9 4.5-9 4.5-9-4.5L12 3z" />
                <path d="M3 12l9 4.5 9-4.5" />
                <path d="M3 16.5L12 21l9-4.5" />
              </svg>
              <svg v-else-if="item.icon === 'history'" aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
                <path d="M9 12l2 2 4-4" />
                <path d="M14 2H6a2 2 0 00-2 2v16a2 2 0 002 2h12a2 2 0 002-2V8z" />
                <path d="M14 2v6h6" />
              </svg>
              <svg v-else-if="item.icon === 'chart'" aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
                <path d="M4 19h16" />
                <path d="M7 15v-4M12 15V7M17 15v-6" />
              </svg>
              <svg v-else-if="item.icon === 'sliders'" aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
                <path d="M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3M2 14h4M10 8h4M18 16h4" />
              </svg>
              <svg v-else-if="item.icon === 'scale'" aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3v18M5 7h14M7 21h10" />
                <path d="M5 7l-2.5 5.5a3 3 0 005 0L5 7zM19 7l-2.5 5.5a3 3 0 005 0L19 7z" />
              </svg>
              <svg v-else-if="item.icon === 'book'" aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
                <path d="M4 5.5A2.5 2.5 0 016.5 3H20v18H6.5A2.5 2.5 0 014 18.5v-13z" />
                <path d="M8 7h8M8 11h6" />
              </svg>
              <svg v-else aria-hidden="true" viewBox="0 0 24 24" class="size-4 shrink-0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
                <path d="M16 21v-2a4 4 0 00-4-4H6a4 4 0 00-4 4v2" />
                <circle cx="9" cy="7" r="4" />
                <path d="M22 21v-2a4 4 0 00-3-3.87M16 3.13a4 4 0 010 7.75" />
              </svg>
              <span class="truncate">{{ item.label }}</span>
            </span>
            <span
              v-if="item.badge"
              class="text-[10px] px-1.5 py-0.5 rounded-full font-medium shrink-0 bg-sidebar-elevated text-sidebar-muted border border-sidebar-border"
            >
              {{ item.badge }}
            </span>
          </button>
        </div>
      </nav>

      <div class="pt-3 mt-2 border-t border-sidebar-border flex flex-col gap-2.5">
        <div class="px-2.5 py-2 rounded-lg bg-sidebar-elevated border border-sidebar-border flex items-start gap-2 text-[11px]">
          <span class="ui-status-dot bg-success mt-1" aria-hidden="true" />
          <div class="flex flex-col gap-0.5 min-w-0">
            <span class="font-medium text-sidebar-foreground">人工终审保护</span>
            <span class="text-sidebar-muted leading-snug">仅辅助预审，严禁自动定性</span>
          </div>
        </div>
      </div>
    </aside>

    <el-drawer
      v-model="mobileMenuOpen"
      direction="ltr"
      size="256px"
      :with-header="false"
      class="lg:hidden"
      body-class="!p-0 bg-sidebar"
    >
      <div class="h-full bg-sidebar text-sidebar-foreground flex flex-col px-3 py-4 ui-shell-safe-top ui-shell-safe-bottom">
        <div class="px-2 pb-4 border-b border-sidebar-border flex items-center justify-between gap-2">
          <div class="flex items-center gap-2.5 min-w-0">
            <div class="size-7 rounded-lg bg-primary text-primary-foreground flex items-center justify-center shrink-0">
              <svg aria-hidden="true" viewBox="0 0 24 24" class="size-4" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                <path d="M4 9V6a2 2 0 012-2h3M15 4h3a2 2 0 012 2v3M20 15v3a2 2 0 01-2 2h-3M9 20H6a2 2 0 01-2-2v-3" />
                <circle cx="12" cy="12" r="2.5" />
              </svg>
            </div>
            <span class="text-sm font-semibold text-sidebar-foreground truncate">证审 · 智能预审平台</span>
          </div>
          <button
            type="button"
            aria-label="关闭导航菜单"
            class="ui-press size-8 inline-flex items-center justify-center rounded-md text-sidebar-muted hover:text-sidebar-foreground hover:bg-sidebar-hover cursor-pointer shrink-0"
            @click="mobileMenuOpen = false"
          >
            <svg aria-hidden="true" viewBox="0 0 24 24" class="size-4" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
              <path d="M6 6l12 12M18 6L6 18" />
            </svg>
          </button>
        </div>

        <nav aria-label="移动端导航" class="flex-1 overflow-y-auto py-4 flex flex-col gap-5">
          <div v-for="group in navGroups" :key="`mobile-${group.title}`" class="flex flex-col gap-0.5">
            <div class="px-2.5 pb-1 text-[11px] font-medium text-sidebar-muted">
              {{ group.title }}
            </div>
            <button
              v-for="item in group.items"
              :key="`mobile-${item.path}`"
              type="button"
              :aria-current="activeMenu === item.path ? 'page' : undefined"
              class="ui-press w-full flex items-center justify-between gap-2 px-3 py-2.5 rounded-lg text-sm text-left cursor-pointer border border-transparent"
              :class="
                activeMenu === item.path
                  ? 'ui-nav-active'
                  : 'text-sidebar-muted hover:bg-sidebar-hover hover:text-sidebar-foreground'
              "
              @click="handleSelect(item.path)"
            >
              <span class="truncate">{{ item.label }}</span>
              <span
                v-if="item.badge"
                class="text-[10px] px-1.5 py-0.5 rounded-full font-medium shrink-0 bg-sidebar-elevated text-sidebar-muted border border-sidebar-border"
              >
                {{ item.badge }}
              </span>
            </button>
          </div>
        </nav>

        <div class="pt-3 border-t border-sidebar-border">
          <div class="rounded-lg bg-sidebar-elevated border border-sidebar-border px-3 py-2.5 flex items-start gap-2 text-xs">
            <span class="ui-status-dot bg-success mt-1" aria-hidden="true" />
            <div class="flex flex-col gap-0.5 min-w-0">
              <span class="font-medium text-sidebar-foreground">人工终审保护</span>
              <span class="text-sidebar-muted leading-snug">仅辅助预审，严禁自动定性</span>
            </div>
          </div>
        </div>
      </div>
    </el-drawer>

    <div class="flex-1 min-w-0 flex flex-col lg:my-2 lg:mr-2 lg:rounded-xl lg:border lg:border-border bg-canvas overflow-x-clip">
      <header class="sticky top-0 z-30 h-12 bg-canvas-glass backdrop-blur-md border-b border-border-subtle px-4 lg:px-6 flex items-center justify-between gap-3 shrink-0 ui-shell-safe-top lg:rounded-t-xl">
        <div class="flex items-center gap-2.5 min-w-0">
          <button
            type="button"
            aria-label="打开导航菜单"
            class="ui-press lg:hidden inline-flex items-center justify-center size-8 rounded-md border border-border bg-card text-foreground hover:bg-accent cursor-pointer shrink-0"
            @click="mobileMenuOpen = true"
          >
            <svg aria-hidden="true" viewBox="0 0 24 24" class="size-4" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round">
              <path d="M4 6h16M4 12h16M4 18h16" />
            </svg>
          </button>
          <div class="flex items-center gap-2 min-w-0 text-[13px]">
            <span v-if="activeGroupTitle" class="hidden md:inline text-muted-foreground shrink-0">
              {{ activeGroupTitle }}
            </span>
            <span v-if="activeGroupTitle" aria-hidden="true" class="hidden md:inline text-muted-foreground/45">/</span>
            <h1 class="text-[13px] font-medium text-foreground truncate tracking-normal">
              {{ (route.meta.title as string) || '违法停车证据智能预审系统' }}
            </h1>
          </div>
        </div>

        <div class="flex items-center gap-2 shrink-0">
          <button
            type="button"
            data-testid="theme-toggle-btn"
            :aria-label="theme === 'dark' ? '切换浅色外观' : '切换暗黑外观'"
            :title="theme === 'dark' ? '切换浅色外观' : '切换暗黑外观'"
            class="ui-press size-8 inline-flex items-center justify-center rounded-md text-muted-foreground hover:text-foreground hover:bg-accent cursor-pointer"
            @click="toggleTheme"
          >
            <svg v-if="theme === 'dark'" aria-hidden="true" viewBox="0 0 24 24" class="size-4" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
              <circle cx="12" cy="12" r="4" />
              <path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41" />
            </svg>
            <svg v-else aria-hidden="true" viewBox="0 0 24 24" class="size-4" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round">
              <path d="M21 12.79A9 9 0 1111.21 3 7 7 0 0021 12.79z" />
            </svg>
          </button>

          <span aria-hidden="true" class="hidden sm:inline-block h-4 w-px bg-border" />

          <div class="hidden sm:flex items-center gap-2 px-1">
            <span
              aria-hidden="true"
              class="size-6 rounded-full bg-secondary border border-border text-foreground text-[11px] font-semibold inline-flex items-center justify-center shrink-0"
            >
              {{ userInitial }}
            </span>
            <span class="text-[13px] text-foreground font-medium truncate max-w-28">
              {{ displayName }}
            </span>
            <span class="text-[11px] text-muted-foreground px-1.5 py-0.5 rounded-full bg-muted border border-border-subtle">
              {{ getRoleLabel(authStore.role) }}
            </span>
          </div>

          <span
            v-if="authStore.user?.badgeNo"
            class="hidden md:inline-flex items-center gap-1.5 text-[11px] font-mono text-success-muted-foreground px-2 py-0.5 rounded-full bg-success-muted border border-success-border ui-tabular"
          >
            <span class="ui-status-dot bg-success" aria-hidden="true" />
            警号 {{ authStore.user.badgeNo }}
          </span>

          <button
            type="button"
            class="ui-press h-7 px-2.5 rounded-md text-xs font-medium text-muted-foreground hover:text-foreground hover:bg-accent border border-transparent hover:border-border cursor-pointer"
            @click="handleLogout"
          >
            退出登录
          </button>
        </div>
      </header>

      <main class="flex-1 p-5 lg:p-7 overflow-x-hidden">
        <div class="max-w-[1520px] mx-auto w-full">
          <router-view />
        </div>
      </main>
    </div>
  </div>
</template>
