<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import type { FormInstance, FormRules } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { ApiError } from '@/api/http'
import { useTheme } from '@/utils/theme'

const authStore = useAuthStore()
const router = useRouter()
const { theme, toggleTheme } = useTheme()

const formRef = ref<FormInstance>()
const submitting = ref(false)
const errorMessage = ref('')

const form = reactive({
  username: '',
  realName: '',
  phone: '',
  password: '',
  confirmPassword: ''
})

const rules: FormRules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 3, max: 64, message: '用户名长度须为 3-64 位', trigger: 'blur' },
    { pattern: /^[A-Za-z0-9_]{3,64}$/, message: '用户名仅支持 3-64 位字母、数字或下划线', trigger: 'blur' }
  ],
  realName: [
    { required: true, message: '请输入真实姓名或称呼', trigger: 'blur' },
    { max: 64, message: '姓名不超过 64 位', trigger: 'blur' }
  ],
  phone: [
    {
      validator: (_rule, value: string, callback) => {
        const trimmed = (value || '').trim()
        if (!trimmed) {
          callback()
          return
        }
        if (/^(?:1[3-9]\d{9}|0\d{2,3}-?\d{7,8}|\+?\d{7,20})$/.test(trimmed)) {
          callback()
        } else {
          callback(new Error('请输入有效的手机或联系电话'))
        }
      },
      trigger: 'blur'
    }
  ],
  password: [
    { required: true, message: '请设置密码', trigger: 'blur' },
    { min: 8, max: 128, message: '密码长度须至少 8 位', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请再次输入密码', trigger: 'blur' },
    {
      validator: (_rule, value, callback) => {
        if (value !== form.password) {
          callback(new Error('两次输入的密码不一致'))
        } else {
          callback()
        }
      },
      trigger: 'blur'
    }
  ]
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
    await authStore.register({
      username: form.username.trim(),
      realName: form.realName.trim(),
      phone: form.phone.trim() || null,
      password: form.password
    })
    ElMessage.success('市民账号注册成功，已自动登录')
    await router.replace('/citizen/upload')
  } catch (err) {
    errorMessage.value = err instanceof ApiError ? err.message : '注册失败，请检查输入信息'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="relative min-h-screen min-h-dvh ui-studio-bg flex items-center justify-center p-4 sm:p-6 ui-shell-safe-top ui-shell-safe-bottom">
    <button
      type="button"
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

    <div class="max-w-xl w-full ui-surface rounded-2xl p-7 sm:p-9 flex flex-col gap-6">
      <div class="flex items-start justify-between gap-3">
        <div class="flex items-center gap-3 min-w-0">
          <div class="size-9 rounded-lg bg-primary text-primary-foreground flex items-center justify-center shrink-0">
            <svg aria-hidden="true" viewBox="0 0 24 24" class="size-4" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
              <path d="M4 9V6a2 2 0 012-2h3M15 4h3a2 2 0 012 2v3M20 15v3a2 2 0 01-2 2h-3M9 20H6a2 2 0 01-2-2v-3" />
              <circle cx="12" cy="12" r="2.5" />
            </svg>
          </div>
          <div class="min-w-0">
            <h1 class="text-lg font-semibold text-foreground tracking-[-0.02em]">市民账号注册</h1>
            <p class="text-xs text-muted-foreground mt-0.5">自助注册账号仅授予市民举报端权限</p>
          </div>
        </div>
        <span class="text-[11px] font-mono px-2 py-0.5 rounded-full bg-muted border border-border text-muted-foreground shrink-0">
          ROLE_CITIZEN
        </span>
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
        @submit.prevent="handleSubmit"
      >
        <div class="grid grid-cols-1 sm:grid-cols-2 gap-x-4">
          <el-form-item label="用户名" prop="username">
            <el-input
              v-model="form.username"
              placeholder="3-64 位字母、数字或下划线"
              autocomplete="username"
              autocapitalize="none"
              autocorrect="off"
            />
          </el-form-item>

          <el-form-item label="真实姓名" prop="realName">
            <el-input v-model="form.realName" placeholder="请输入您的姓名" autocomplete="name" />
          </el-form-item>
        </div>

        <el-form-item label="联系电话（选填）" prop="phone">
          <el-input
            v-model="form.phone"
            type="tel"
            inputmode="tel"
            placeholder="用于后续补正提醒（选填）"
            autocomplete="tel"
          />
        </el-form-item>

        <div class="grid grid-cols-1 sm:grid-cols-2 gap-x-4">
          <el-form-item label="登录密码" prop="password">
            <el-input
              v-model="form.password"
              type="password"
              show-password
              placeholder="至少 8 位密码"
              autocomplete="new-password"
            />
          </el-form-item>

          <el-form-item label="确认密码" prop="confirmPassword">
            <el-input
              v-model="form.confirmPassword"
              type="password"
              show-password
              placeholder="请再次输入密码"
              autocomplete="new-password"
            />
          </el-form-item>
        </div>

        <el-form-item class="!mb-0 pt-2">
          <el-button type="primary" class="w-full" size="large" :loading="submitting" native-type="submit">
            完成注册并登录
          </el-button>
        </el-form-item>
      </el-form>

      <div class="pt-4 border-t border-border-subtle flex items-center justify-between text-[13px] text-muted-foreground">
        <span>已有账号？</span>
        <router-link to="/login" class="text-foreground hover:text-signal font-medium transition-colors">
          返回登录 →
        </router-link>
      </div>
    </div>
  </div>
</template>
