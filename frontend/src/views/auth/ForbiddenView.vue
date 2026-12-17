<script setup lang="ts">
import { useRouter } from 'vue-router'
import { getHomePathByRole, useAuthStore } from '@/stores/auth'

const authStore = useAuthStore()
const router = useRouter()

function goHome() {
  router.replace(authStore.isAuthenticated ? getHomePathByRole(authStore.role) : '/login')
}

function switchAccount() {
  authStore.clearSession()
  router.replace('/login')
}
</script>

<template>
  <div class="min-h-screen min-h-dvh ui-studio-bg flex items-center justify-center p-4 sm:p-6">
    <div class="max-w-md w-full ui-surface rounded-2xl p-9 flex flex-col items-center text-center gap-5">
      <div class="size-12 rounded-xl bg-destructive-muted border border-destructive-border text-destructive-muted-foreground flex items-center justify-center">
        <svg aria-hidden="true" viewBox="0 0 24 24" class="size-5" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <rect x="3" y="11" width="18" height="11" rx="2" />
          <path d="M7 11V7a5 5 0 0110 0v4" />
        </svg>
      </div>
      <div class="flex flex-col gap-1.5">
        <span class="text-xs font-mono font-medium text-muted-foreground ui-tabular">ERROR 403</span>
        <h1 class="text-xl font-semibold text-foreground">无权访问当前页面</h1>
        <p class="text-[13px] text-muted-foreground leading-relaxed">
          您的当前角色无权限访问该业务端接口或视图，请返回所属工作台或切换账号。
        </p>
      </div>
      <div class="pt-1 flex items-center justify-center gap-2.5 w-full">
        <el-button type="primary" @click="goHome">返回我的工作台</el-button>
        <el-button data-testid="switch-account-btn" @click="switchAccount">切换账号</el-button>
      </div>
    </div>
  </div>
</template>
