<script setup lang="ts">
import { onMounted, reactive, ref, watch } from 'vue'
import {
  createAdminUserApi,
  listAdminUsersApi,
  updateAdminUserApi,
  updateAdminUserStatusApi
} from '@/api/admin'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import type { AdminUserItem, UserRole, UserStatus } from '@/types/api'
import { formatDateTime, getRoleLabel } from '@/utils/format'

const authStore = useAuthStore()
const loading = ref(false)
const togglingUserId = ref<string | null>(null)
const records = ref<AdminUserItem[]>([])
const total = ref(0)

const query = reactive({
  page: 1,
  size: 10,
  role: '' as UserRole | '',
  status: '' as UserStatus | '',
  keyword: ''
})

const dialogVisible = ref(false)
const saving = ref(false)
const editingId = ref<string | null>(null)

const form = reactive({
  username: '',
  password: '',
  realName: '',
  badgeNo: '',
  phone: '',
  role: 'ROLE_OFFICER' as UserRole
})

watch(
  () => form.role,
  (nextRole) => {
    if (nextRole !== 'ROLE_OFFICER') {
      form.badgeNo = ''
    }
  }
)

function handleSearch() {
  query.page = 1
  void fetchUsers()
}

function handleReset() {
  query.keyword = ''
  query.role = ''
  query.status = ''
  query.page = 1
  void fetchUsers()
}

async function fetchUsers() {
  loading.value = true
  try {
    const res = await listAdminUsersApi(query)
    records.value = res.records
    total.value = res.total
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '加载用户列表失败')
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  form.username = ''
  form.password = ''
  form.realName = ''
  form.badgeNo = ''
  form.phone = ''
  form.role = 'ROLE_OFFICER'
  dialogVisible.value = true
}

function openEdit(row: AdminUserItem) {
  editingId.value = row.id
  form.username = row.username
  form.password = ''
  form.realName = row.realName
  form.badgeNo = row.badgeNo ?? ''
  form.phone = row.phone ?? ''
  form.role = row.role
  dialogVisible.value = true
}

async function handleSave() {
  if (!form.realName.trim()) {
    ElMessage.warning('请填写真实姓名')
    return
  }
  if (form.role === 'ROLE_OFFICER' && !form.badgeNo.trim()) {
    ElMessage.warning('审核民警账号必须配置非空执勤警号')
    return
  }
  if (!editingId.value && (!form.username.trim() || form.password.length < 8)) {
    ElMessage.warning('新建账号须填写用户名且密码不少于 8 位')
    return
  }
  if (editingId.value && form.password && form.password.length < 8) {
    ElMessage.warning('重置密码长度不得少于 8 位')
    return
  }

  saving.value = true
  const resolvedBadgeNo = form.role === 'ROLE_OFFICER' ? form.badgeNo.trim() || null : null
  try {
    if (editingId.value) {
      await updateAdminUserApi(editingId.value, {
        realName: form.realName.trim(),
        badgeNo: resolvedBadgeNo,
        phone: form.phone.trim() || null,
        role: form.role,
        password: form.password ? form.password : null
      })
      ElMessage.success('账号信息已更新')
    } else {
      await createAdminUserApi({
        username: form.username.trim(),
        password: form.password,
        realName: form.realName.trim(),
        badgeNo: resolvedBadgeNo,
        phone: form.phone.trim() || null,
        role: form.role
      })
      ElMessage.success('账号已创建')
    }
    dialogVisible.value = false
    await fetchUsers()
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '保存账号失败')
  } finally {
    saving.value = false
  }
}

async function handleToggleStatus(row: AdminUserItem) {
  if (row.id === authStore.user?.id) {
    ElMessage.warning('不允许停用当前登录的管理员账号')
    return
  }
  const nextStatus: UserStatus = row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  const actionLabel = nextStatus === 'ACTIVE' ? '启用' : '停用'
  try {
    await ElMessageBox.confirm(`确认${actionLabel}账号 ${row.username}（${row.realName}）？`, `${actionLabel}确认`, {
      type: nextStatus === 'DISABLED' ? 'warning' : 'info',
      confirmButtonText: `确认${actionLabel}`,
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  togglingUserId.value = row.id
  try {
    await updateAdminUserStatusApi(row.id, { status: nextStatus })
    ElMessage.success(`账号 ${row.username} 已${actionLabel}`)
    await fetchUsers()
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '更新账号状态失败')
  } finally {
    togglingUserId.value = null
  }
}

onMounted(() => {
  void fetchUsers()
})
</script>

<template>
  <div class="flex flex-col gap-5">
    <div class="flex items-end justify-between flex-wrap gap-3">
      <div class="flex flex-col gap-1">
        <h2 class="ui-page-title">账号与角色管理</h2>
        <p class="ui-page-subtitle">审核民警账号须绑定非空执勤警号方可执行领取与终审签发</p>
      </div>
      <el-button type="primary" @click="openCreate">新建账号</el-button>
    </div>

    <div class="flex flex-wrap items-center gap-2">
      <el-input
        v-model="query.keyword"
        placeholder="用户名 / 姓名 / 警号"
        clearable
        class="!w-52"
        @keyup.enter="handleSearch"
      />
      <el-select v-model="query.role" placeholder="全部角色" clearable class="!w-36">
        <el-option label="市民举报端" value="ROLE_CITIZEN" />
        <el-option label="审核民警" value="ROLE_OFFICER" />
        <el-option label="系统管理员" value="ROLE_ADMIN" />
      </el-select>
      <el-select v-model="query.status" placeholder="账号状态" clearable class="!w-32">
        <el-option label="启用 (ACTIVE)" value="ACTIVE" />
        <el-option label="停用 (DISABLED)" value="DISABLED" />
      </el-select>
      <el-button @click="handleSearch">查询</el-button>
      <el-button text @click="handleReset">重置</el-button>
    </div>

    <div class="ui-surface rounded-xl overflow-hidden">
      <el-table v-loading="loading" :data="records" class="w-full">
        <template #empty>
          <el-empty description="暂无符合条件的系统账号" :image-size="56" />
        </template>
        <el-table-column prop="id" label="用户 ID" width="190">
          <template #default="{ row }">
            <span class="font-mono text-xs text-muted-foreground ui-tabular">{{ row.id }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="username" label="用户名" width="140">
          <template #default="{ row }">
            <span class="font-mono text-xs font-medium text-foreground">{{ row.username }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="realName" label="真实姓名" width="120" />
        <el-table-column label="角色" width="130">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.role === 'ROLE_ADMIN' ? 'danger' : row.role === 'ROLE_OFFICER' ? 'success' : 'primary'"
            >
              {{ getRoleLabel(row.role) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="执勤警号" width="120">
          <template #default="{ row }">
            <span v-if="row.badgeNo" class="font-mono text-xs text-foreground ui-tabular">{{ row.badgeNo }}</span>
            <span v-else class="text-muted-foreground">-</span>
          </template>
        </el-table-column>
        <el-table-column label="联系电话" width="140">
          <template #default="{ row }">
            <span class="font-mono text-xs text-muted-foreground ui-tabular">{{ row.phone || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="88" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'">
              {{ row.status === 'ACTIVE' ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="165">
          <template #default="{ row }">
            <span class="text-muted-foreground ui-tabular">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link @click="openEdit(row)">编辑</el-button>
            <el-button
              :type="row.status === 'ACTIVE' ? 'warning' : 'success'"
              link
              :disabled="row.id === authStore.user?.id"
              :loading="togglingUserId === row.id"
              @click="handleToggleStatus(row)"
            >
              {{ row.status === 'ACTIVE' ? '停用' : '启用' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="px-4 py-3 border-t border-border-subtle flex justify-end">
        <el-pagination
          background
          layout="total, prev, pager, next"
          :total="total"
          :page-size="query.size"
          :current-page="query.page"
          @current-change="(p: number) => { query.page = p; void fetchUsers() }"
        />
      </div>
    </div>

    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑账号' : '新建账号'" width="500px">
      <el-form label-position="top">
        <div class="grid grid-cols-1 sm:grid-cols-2 gap-x-4">
          <el-form-item label="用户名">
            <el-input v-model="form.username" :disabled="Boolean(editingId)" autocapitalize="none" autocorrect="off" />
          </el-form-item>
          <el-form-item label="真实姓名">
            <el-input v-model="form.realName" />
          </el-form-item>
        </div>
        <div class="grid grid-cols-1 sm:grid-cols-2 gap-x-4">
          <el-form-item label="系统角色">
            <el-select v-model="form.role" class="w-full">
              <el-option label="市民举报端 (ROLE_CITIZEN)" value="ROLE_CITIZEN" />
              <el-option label="审核民警 (ROLE_OFFICER)" value="ROLE_OFFICER" />
              <el-option label="系统管理员 (ROLE_ADMIN)" value="ROLE_ADMIN" />
            </el-select>
          </el-form-item>
          <el-form-item label="执勤警号（审核民警必填）">
            <el-input v-model="form.badgeNo" placeholder="例如：JC10002" :disabled="form.role !== 'ROLE_OFFICER'" class="font-mono" />
          </el-form-item>
        </div>
        <el-form-item label="联系电话（选填）">
          <el-input v-model="form.phone" type="tel" inputmode="tel" />
        </el-form-item>
        <el-form-item :label="editingId ? '重置密码（留空则不修改）' : '初始密码（至少 8 位）'" class="!mb-0">
          <el-input v-model="form.password" type="password" show-password />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="handleSave">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>
