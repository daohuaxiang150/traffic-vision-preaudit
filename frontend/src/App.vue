<script setup lang="ts">
import { onMounted, onUnmounted } from 'vue'
import { RouterView, useRouter } from 'vue-router'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { useAuthStore } from '@/stores/auth'
import type { AuthTokenResponse } from '@/types/api'

const authStore = useAuthStore()
const router = useRouter()

function onAuthUpdated(event: Event) {
  const customEvent = event as CustomEvent<AuthTokenResponse>
  if (customEvent.detail) {
    authStore.syncSession(customEvent.detail)
  }
}

function onAuthExpired() {
  authStore.clearSession(false)
  if (router.currentRoute.value.path !== '/login') {
    router.replace({ path: '/login', query: { redirect: router.currentRoute.value.fullPath } })
  }
}

onMounted(() => {
  window.addEventListener('zhengshen:auth-updated', onAuthUpdated)
  window.addEventListener('zhengshen:auth-expired', onAuthExpired)
})

onUnmounted(() => {
  window.removeEventListener('zhengshen:auth-updated', onAuthUpdated)
  window.removeEventListener('zhengshen:auth-expired', onAuthExpired)
})
</script>

<template>
  <el-config-provider :locale="zhCn">
    <RouterView />
  </el-config-provider>
</template>
