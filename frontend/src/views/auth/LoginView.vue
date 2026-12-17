<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus'
import { getHomePathByRole, useAuthStore } from '@/stores/auth'
import { COMPLIANCE_DISCLAIMER } from '@/utils/compliance'
import { ApiError } from '@/api/http'
import { useTheme } from '@/utils/theme'

const authStore = useAuthStore()
const router = useRouter()
const route = useRoute()
const { theme, toggleTheme } = useTheme()

const formRef = ref<FormInstance>()
const submitting = ref(false)
const errorMessage = ref('')

const form = reactive({
  username: '',
  password: ''
})

const rules: FormRules = {
  username: [
    { required: true, message: '请输入账号', trigger: 'blur' },
    { min: 3, max: 64, message: '账号长度须为 3-64 位', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, max: 128, message: '密码长度须至少 6 位', trigger: 'blur' }
  ]
}

const showDemoAccounts = import.meta.env.DEV || import.meta.env.VITE_USE_MOCK === 'true'

const demoAccounts = showDemoAccounts
  ? [
      { label: '市民端演示账号', roleTag: 'CITIZEN', username: 'citizen01', password: 'Citizen@2026', desc: '上传预检 · 自动定位 · 车牌预识别' },
      { label: '审核民警演示账号', roleTag: 'OFFICER', username: 'officer01', password: 'Officer@2026', desc: '警号 JC10001 · 三级队列 · 三栏终审' },
      { label: '系统管理员演示账号', roleTag: 'ADMIN', username: 'admin01', password: 'Admin@2026', desc: '效能看板 · 规则权重 · 只读巡检' }
    ]
  : []

function fillDemo(username: string, password: string) {
  form.username = username
  form.password = password
  errorMessage.value = ''
}

async function handleSubmit() {
  if (submitting.value || !formRef.value) {
    return
  }
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) {
    return
  }
  submitting.value = true
  errorMessage.value = ''
  try {
    const res = await authStore.login({
      username: form.username.trim(),
      password: form.password
    })
    ElMessage.success(`欢迎回来，${res.user.realName}`)
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : ''
    if (redirect && redirect.startsWith('/')) {
      const targetHome = getHomePathByRole(res.user.role)
      if (
        (res.user.role === 'ROLE_CITIZEN' && redirect.startsWith('/citizen')) ||
        (res.user.role === 'ROLE_OFFICER' && redirect.startsWith('/officer')) ||
        (res.user.role === 'ROLE_ADMIN' && (redirect.startsWith('/admin') || redirect.startsWith('/officer')))
      ) {
        await router.replace(redirect)
        return
      }
      await router.replace(targetHome)
      return
    }
    await router.replace(getHomePathByRole(res.user.role))
  } catch (err) {
    errorMessage.value = err instanceof ApiError ? err.message : '登录失败，请检查用户名与密码'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="relative min-h-screen min-h-dvh ui-studio-bg flex items-center justify-center p-4 sm:p-6 ui-shell-safe-top ui-shell-safe-bottom">
    <button
      type="button"
      data-testid="theme-toggle-btn"
      :aria-label="theme === 'dark' ? '切换浅色外观' : '切换暗黑外观'"
      class="ui-press fixed top-4 right-4 size-9 inline-flex items-center justify-center rounded-lg ui-surface text-muted-foreground hover:text-foreground cursor-pointer"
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

    <div class="max-w-[920px] w-full grid grid-cols-1 md:grid-cols-12 ui-surface rounded-2xl overflow-hidden">
      <section class="md:col-span-5 bg-canvas p-7 sm:p-8 border-b md:border-b-0 md:border-r border-border-subtle flex flex-col justify-between gap-7">
        <div class="flex flex-col gap-6">
          <div class="flex items-center gap-2.5">
            <div class="size-8 rounded-lg bg-primary text-primary-foreground flex items-center justify-center shrink-0">
              <svg aria-hidden="true" viewBox="0 0 24 24" class="size-4" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
                <path d="M4 9V6a2 2 0 012-2h3M15 4h3a2 2 0 012 2v3M20 15v3a2 2 0 01-2 2h-3M9 20H6a2 2 0 01-2-2v-3" />
                <circle cx="12" cy="12" r="2.5" />
              </svg>
            </div>
            <div class="flex items-baseline gap-2">
              <span class="text-sm font-semibold text-foreground tracking-tight">证审 ZHENGSHEN</span>
              <span class="text-[11px] font-mono text-muted-foreground">v1.3</span>
            </div>
          </div>

          <div class="flex flex-col gap-2.5">
            <h1 class="text-[26px] font-semibold text-foreground leading-[1.22] tracking-[-0.03em]">
              违法停车证据<br />智能预审工作台
            </h1>
            <p class="text-[13px] text-muted-foreground leading-relaxed">
              基于 YOLOX 与 RapidOCR 的离线视觉质检流水线，结合动态形式规则校验与四维价值分级，辅助审核民警高效完成人工终审。
            </p>
          </div>

          <div v-if="showDemoAccounts" class="flex flex-col gap-2">
            <div class="text-[11px] font-medium text-muted-foreground">
              演示账号 · 点击快捷填充
            </div>
            <button
              v-for="item in demoAccounts"
              :key="item.username"
              type="button"
              :data-testid="`demo-fill-${item.username}`"
              class="ui-press w-full text-left px-3.5 py-2.5 rounded-xl border cursor-pointer flex flex-col gap-1"
              :class="
                form.username === item.username
                  ? 'bg-card-elevated border-border-hover text-foreground'
                  : 'bg-card border-border-subtle text-foreground hover:border-border hover:bg-card-elevated/60'
              "
              @click="fillDemo(item.username, item.password)"
            >
              <div class="flex items-center justify-between gap-2">
                <span class="text-[13px] font-medium text-foreground inline-flex items-center gap-2">
                  <span
                    class="ui-status-dot"
                    :class="form.username === item.username ? 'bg-success' : 'bg-muted-foreground/40'"
                    aria-hidden="true"
                  />
                  {{ item.label }}
                </span>
                <span class="text-[11px] font-mono text-muted-foreground">
                  {{ item.username }}
                </span>
              </div>
              <div class="text-[11px] text-muted-foreground pl-3.5">{{ item.desc }}</div>
            </button>
          </div>
        </div>

        <p class="pt-4 border-t border-border-subtle text-[11px] text-muted-foreground leading-relaxed">
          {{ COMPLIANCE_DISCLAIMER }}
        </p>
      </section>

      <section class="md:col-span-7 p-7 sm:p-11 flex flex-col justify-between gap-8 bg-card">
        <div class="max-w-[348px] w-full mx-auto my-auto flex flex-col gap-6">
          <div class="flex flex-col gap-1.5">
            <h2 class="text-xl font-semibold text-foreground tracking-[-0.025em]">统一身份登录</h2>
            <p class="text-[13px] text-muted-foreground">输入账号密码后自动路由至对应角色工作台</p>
          </div>

          <el-alert
            v-if="errorMessage"
            :title="errorMessage"
            type="error"
            show-icon
            :closable="false"
          />

          <el-form
            ref="formRef"
            :model="form"
            :rules="rules"
            label-position="top"
            class="flex flex-col gap-1"
            @submit.prevent="handleSubmit"
          >
            <el-form-item label="用户名" prop="username">
              <el-input
                v-model="form.username"
                data-testid="login-username"
                placeholder="citizen01 / officer01 / admin01"
                size="large"
                autocomplete="username"
                autocapitalize="none"
                autocorrect="off"
              />
            </el-form-item>

            <el-form-item label="密码" prop="password">
              <el-input
                v-model="form.password"
                data-testid="login-password"
                type="password"
                show-password
                placeholder="请输入登录密码"
                size="large"
                autocomplete="current-password"
              />
            </el-form-item>

            <el-form-item class="!mb-0 pt-2">
              <el-button
                type="primary"
                size="large"
                class="w-full"
                data-testid="login-submit"
                :loading="submitting"
                native-type="submit"
              >
                登录系统
              </el-button>
            </el-form-item>
          </el-form>

          <div class="pt-4 border-t border-border-subtle flex items-center justify-between text-[13px] text-muted-foreground">
            <span>还没有市民账号？</span>
            <router-link to="/register" class="text-foreground hover:text-signal font-medium transition-colors">
              立即注册市民端账号 →
            </router-link>
          </div>
        </div>

        <div class="max-w-[348px] w-full mx-auto flex flex-wrap items-center justify-between gap-2 text-[11px] text-muted-foreground">
          <span>SHA-256 只读存证</span>
          <span>离线确定性推理</span>
          <span>民警人工终审</span>
        </div>
      </section>
    </div>
  </div>
</template>
