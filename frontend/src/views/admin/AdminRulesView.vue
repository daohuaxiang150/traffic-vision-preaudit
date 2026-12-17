<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { listAdminRulesApi, updateAdminRuleApi } from '@/api/admin'
import { ApiError } from '@/api/http'
import type { DefectSeverity, RuleConfigItem } from '@/types/api'
import { formatDateTime, getSeverityMeta } from '@/utils/format'

const loading = ref(false)
const togglingRuleCode = ref<string | null>(null)
const rules = ref<RuleConfigItem[]>([])

const dialogVisible = ref(false)
const saving = ref(false)
const editingRuleCode = ref('')
const editingValueType = ref('')

const form = reactive({
  ruleName: '',
  ruleValue: '',
  severity: 'HARD' as DefectSeverity,
  legalBasis: '',
  enabled: true,
  description: ''
})

async function fetchRules() {
  loading.value = true
  try {
    rules.value = await listAdminRulesApi()
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '加载合规规则失败')
  } finally {
    loading.value = false
  }
}

function openEdit(row: RuleConfigItem) {
  editingRuleCode.value = row.ruleCode
  editingValueType.value = row.valueType
  form.ruleName = row.ruleName
  form.ruleValue = row.ruleValue
  form.severity = row.severity
  form.legalBasis = row.legalBasis ?? ''
  form.enabled = row.enabled
  form.description = row.description ?? ''
  dialogVisible.value = true
}

function validateRuleValue(valueType: string, rawValue: string): string | null {
  if (!rawValue) {
    return '规则阈值不能为空'
  }
  const normalizedType = valueType.toUpperCase()
  if (normalizedType === 'INT') {
    if (!/^\d+$/.test(rawValue)) {
      return '整型规则阈值必须为非负整数'
    }
    const parsed = Number(rawValue)
    if (!Number.isSafeInteger(parsed) || parsed > 2147483647) {
      return '整型规则阈值超出有效范围'
    }
    return null
  }
  if (normalizedType === 'DECIMAL') {
    if (!/^\d+(?:\.\d+)?$/.test(rawValue) || !Number.isFinite(Number(rawValue))) {
      return '数值型规则阈值必须为非负合法数值'
    }
    return null
  }
  if (normalizedType === 'BOOLEAN') {
    const lower = rawValue.toLowerCase()
    if (lower !== 'true' && lower !== 'false') {
      return '布尔型规则值仅支持 true 或 false'
    }
    return null
  }
  return null
}

async function handleSave() {
  const trimmed = form.ruleValue.trim()
  const errMsg = validateRuleValue(editingValueType.value, trimmed)
  if (errMsg) {
    ElMessage.warning(errMsg)
    return
  }
  const normalizedValue = editingValueType.value.toUpperCase() === 'BOOLEAN' ? trimmed.toLowerCase() : trimmed
  saving.value = true
  try {
    await updateAdminRuleApi(editingRuleCode.value, {
      ruleValue: normalizedValue,
      severity: form.severity,
      legalBasis: form.legalBasis.trim() || null,
      enabled: form.enabled,
      description: form.description.trim() || null
    })
    ElMessage.success(`规则 ${editingRuleCode.value} 已更新并自动刷新缓存`)
    dialogVisible.value = false
    await fetchRules()
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '保存规则配置失败')
  } finally {
    saving.value = false
  }
}

async function handleToggleEnabled(row: RuleConfigItem, enabled: boolean) {
  if (togglingRuleCode.value === row.ruleCode) {
    return
  }
  togglingRuleCode.value = row.ruleCode
  try {
    await updateAdminRuleApi(row.ruleCode, {
      ruleValue: row.ruleValue,
      severity: row.severity,
      legalBasis: row.legalBasis,
      enabled,
      description: row.description
    })
    ElMessage.success(`规则 ${row.ruleCode} 已${enabled ? '启用' : '停用'}`)
    await fetchRules()
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '更新状态失败')
    await fetchRules()
  } finally {
    togglingRuleCode.value = null
  }
}

onMounted(() => {
  void fetchRules()
})
</script>

<template>
  <div class="flex flex-col gap-5">
    <div class="flex items-end justify-between flex-wrap gap-3">
      <div class="flex flex-col gap-1">
        <h2 class="ui-page-title">动态形式合规规则</h2>
        <p class="ui-page-subtitle">修改后实时失效 Valkey 缓存，对后续新提交与重跑证据包立即生效</p>
      </div>
      <el-button size="small" @click="fetchRules">刷新</el-button>
    </div>

    <div class="ui-surface rounded-xl overflow-hidden">
      <el-table v-loading="loading" :data="rules" class="w-full">
        <template #empty>
          <el-empty description="暂未加载到合规规则配置" :image-size="56" />
        </template>
        <el-table-column prop="ruleCode" label="规则编码" width="230">
          <template #default="{ row }">
            <span class="font-mono text-xs font-semibold text-foreground">{{ row.ruleCode }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="ruleName" label="规则名称" min-width="150" />
        <el-table-column label="当前阈值" width="120">
          <template #default="{ row }">
            <el-tag type="primary" effect="plain" class="font-mono ui-tabular">{{ row.ruleValue }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="valueType" label="类型" width="90">
          <template #default="{ row }">
            <span class="font-mono text-xs text-muted-foreground">{{ row.valueType }}</span>
          </template>
        </el-table-column>
        <el-table-column label="瑕疵级别" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="getSeverityMeta(row.severity).type">
              {{ getSeverityMeta(row.severity).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="legalBasis" label="规范依据" min-width="180" show-overflow-tooltip />
        <el-table-column label="启用状态" width="100" align="center">
          <template #default="{ row }">
            <el-switch
              :model-value="row.enabled"
              :loading="togglingRuleCode === row.ruleCode"
              :aria-label="`切换规则 ${row.ruleCode} 启用状态`"
              @change="(val: string | number | boolean) => handleToggleEnabled(row, Boolean(val))"
            />
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="165">
          <template #default="{ row }">
            <span class="text-muted-foreground ui-tabular">{{ formatDateTime(row.updatedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="84" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link @click="openEdit(row)">编辑</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="dialogVisible" :title="`编辑规则：${editingRuleCode}`" width="520px">
      <el-form label-position="top">
        <el-form-item label="规则名称">
          <el-input :model-value="form.ruleName" disabled />
        </el-form-item>
        <div class="grid grid-cols-1 sm:grid-cols-2 gap-x-4">
          <el-form-item :label="`规则阈值 (${editingValueType})`">
            <el-select v-if="editingValueType === 'BOOLEAN'" v-model="form.ruleValue" class="w-full">
              <el-option label="true（启用校验）" value="true" />
              <el-option label="false（关闭校验）" value="false" />
            </el-select>
            <el-input v-else v-model="form.ruleValue" class="font-mono ui-tabular" />
          </el-form-item>
          <el-form-item label="瑕疵级别">
            <el-select v-model="form.severity" class="w-full">
              <el-option label="硬性瑕疵 (HARD)" value="HARD" />
              <el-option label="风险预警 (RISK)" value="RISK" />
              <el-option label="一般瑕疵 (SOFT)" value="SOFT" />
            </el-select>
          </el-form-item>
        </div>
        <el-form-item label="规范依据">
          <el-input v-model="form.legalBasis" />
        </el-form-item>
        <el-form-item label="规则说明">
          <el-input v-model="form.description" type="textarea" :rows="3" />
        </el-form-item>
        <el-form-item label="是否启用" class="!mb-0">
          <el-switch v-model="form.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="handleSave">保存并刷新缓存</el-button>
      </template>
    </el-dialog>
  </div>
</template>
