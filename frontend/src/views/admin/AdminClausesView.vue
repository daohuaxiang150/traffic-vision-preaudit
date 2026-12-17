<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import {
  createAdminClauseApi,
  deleteAdminClauseApi,
  listAdminClausesApi,
  updateAdminClauseApi
} from '@/api/admin'
import { ApiError } from '@/api/http'
import type { DefectCode, NormKnowledgeClauseItem } from '@/types/api'
import { formatDateTime } from '@/utils/format'

const DEFECT_CODE_OPTIONS: DefectCode[] = [
  'R01_PHOTO_MIN_COUNT',
  'R02_PHOTO_MIN_INTERVAL_SEC',
  'R03_VIDEO_MIN_DURATION_SEC',
  'MEDIA_MODE_INVALID',
  'R04_REPORT_DELAY_EXCEEDED',
  'R04_FUTURE_CAPTURE_TIME',
  'R05_EXIF_TIME_MISSING',
  'R05_SOFTWARE_EDITED',
  'R06_GPS_MISSING',
  'R06_GPS_DRIFT_EXCEEDED',
  'VISION_IMAGE_BLUR',
  'VISION_OVEREXPOSED',
  'VISION_UNDEREXPOSED',
  'VISION_BACKLIGHT',
  'VISION_OCCLUSION_RISK',
  'VISION_SUSPECTED_RESHOOT',
  'VISION_PLATE_MISMATCH',
  'VISION_PLATE_UNCLEAR',
  'VISION_VEHICLE_NOT_DETECTED',
  'VISION_VEHICLE_INCONSISTENT',
  'VISION_REFERENCE_MISSING',
  'AI_SERVICE_DEGRADED'
]

const loading = ref(false)
const records = ref<NormKnowledgeClauseItem[]>([])
const total = ref(0)

const query = reactive({
  page: 1,
  size: 10,
  defectCodeRef: '',
  enabled: '' as boolean | '',
  keyword: ''
})

const dialogVisible = ref(false)
const saving = ref(false)
const editingId = ref<string | null>(null)

const form = reactive({
  clauseCode: '',
  regulationName: '',
  articleNo: '',
  clauseText: '',
  defectCodeRef: '',
  templatePhrase: '',
  enabled: true
})

function handleSearch() {
  query.page = 1
  void fetchClauses()
}

function handleReset() {
  query.keyword = ''
  query.defectCodeRef = ''
  query.enabled = ''
  query.page = 1
  void fetchClauses()
}

async function fetchClauses() {
  loading.value = true
  try {
    const res = await listAdminClausesApi(query)
    records.value = res.records
    total.value = res.total
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '加载规范条文知识库失败')
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  form.clauseCode = ''
  form.regulationName = ''
  form.articleNo = ''
  form.clauseText = ''
  form.defectCodeRef = ''
  form.templatePhrase = ''
  form.enabled = true
  dialogVisible.value = true
}

function openEdit(row: NormKnowledgeClauseItem) {
  editingId.value = row.id
  form.clauseCode = row.clauseCode
  form.regulationName = row.regulationName
  form.articleNo = row.articleNo
  form.clauseText = row.clauseText
  form.defectCodeRef = row.defectCodeRef ?? ''
  form.templatePhrase = row.templatePhrase
  form.enabled = row.enabled
  dialogVisible.value = true
}

async function handleSave() {
  if (!form.clauseCode.trim() || !form.regulationName.trim() || !form.articleNo.trim() || !form.clauseText.trim() || !form.templatePhrase.trim()) {
    ElMessage.warning('请完整填写条文编码、法规名称、条号、正文及预审摘要片语')
    return
  }
  saving.value = true
  try {
    const payload = {
      clauseCode: form.clauseCode.trim(),
      regulationName: form.regulationName.trim(),
      articleNo: form.articleNo.trim(),
      clauseText: form.clauseText.trim(),
      defectCodeRef: (form.defectCodeRef || '').trim() || null,
      templatePhrase: form.templatePhrase.trim(),
      enabled: form.enabled
    }
    if (editingId.value) {
      await updateAdminClauseApi(editingId.value, payload)
      ElMessage.success('规范条文已更新')
    } else {
      await createAdminClauseApi(payload)
      ElMessage.success('规范条文已新增')
    }
    dialogVisible.value = false
    await fetchClauses()
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '保存规范条文失败')
  } finally {
    saving.value = false
  }
}

async function handleDelete(row: NormKnowledgeClauseItem) {
  try {
    await ElMessageBox.confirm(`确认删除规范条文 ${row.clauseCode}（${row.articleNo}）？`, '删除确认', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消'
    })
    await deleteAdminClauseApi(row.id)
    ElMessage.success('条文已删除')
    if (records.value.length === 1 && query.page > 1) {
      query.page -= 1
    }
    await fetchClauses()
  } catch (err) {
    if (err === 'cancel' || err === 'close') {
      return
    }
    ElMessage.error(err instanceof ApiError ? err.message : '删除条文失败')
  }
}

onMounted(() => {
  void fetchClauses()
})
</script>

<template>
  <div class="flex flex-col gap-5">
    <div class="flex items-end justify-between flex-wrap gap-3">
      <div class="flex flex-col gap-1">
        <h2 class="ui-page-title">规范条文知识库</h2>
        <p class="ui-page-subtitle">维护取证技术规范条文与 DefectCode 映射，驱动离线规则摘要生成</p>
      </div>
      <el-button type="primary" data-testid="create-clause-btn" @click="openCreate">新增规范条文</el-button>
    </div>

    <div class="flex flex-wrap items-center gap-2">
      <el-input
        v-model="query.keyword"
        placeholder="搜索法规/条文关键词"
        clearable
        class="!w-52"
        @keyup.enter="handleSearch"
      />
      <el-select
        v-model="query.defectCodeRef"
        placeholder="关联 DefectCode"
        clearable
        filterable
        class="!w-52"
      >
        <el-option v-for="code in DEFECT_CODE_OPTIONS" :key="code" :label="code" :value="code" />
      </el-select>
      <el-select v-model="query.enabled" placeholder="启用状态" clearable class="!w-28">
        <el-option label="已启用" :value="true" />
        <el-option label="已停用" :value="false" />
      </el-select>
      <el-button @click="handleSearch">查询</el-button>
      <el-button text @click="handleReset">重置</el-button>
    </div>

    <div class="ui-surface rounded-xl overflow-hidden">
      <el-table v-loading="loading" :data="records" class="w-full">
        <template #empty>
          <el-empty description="暂无符合条件的规范条文" :image-size="56" />
        </template>
        <el-table-column prop="clauseCode" label="条文编码" width="150">
          <template #default="{ row }">
            <span class="font-mono text-xs font-medium text-foreground">{{ row.clauseCode }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="regulationName" label="法规与标准名称" min-width="200" show-overflow-tooltip />
        <el-table-column prop="articleNo" label="条文编号" width="120" />
        <el-table-column label="关联瑕疵码" width="195">
          <template #default="{ row }">
            <el-tag v-if="row.defectCodeRef" size="small" type="warning" effect="plain" class="font-mono">
              {{ row.defectCodeRef }}
            </el-tag>
            <el-tag v-else size="small" type="success" effect="plain">通用基础条文</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="templatePhrase" label="预审摘要片语" min-width="220" show-overflow-tooltip />
        <el-table-column label="状态" width="84" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.enabled ? 'success' : 'info'">
              {{ row.enabled ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="更新时间" width="165">
          <template #default="{ row }">
            <span class="text-muted-foreground ui-tabular">{{ formatDateTime(row.updatedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link @click="openEdit(row)">编辑</el-button>
            <el-button type="danger" link @click="handleDelete(row)">删除</el-button>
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
          @current-change="(p: number) => { query.page = p; void fetchClauses() }"
        />
      </div>
    </div>

    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑规范条文' : '新增规范条文'" width="600px">
      <el-form label-position="top">
        <div class="grid grid-cols-1 sm:grid-cols-2 gap-x-4">
          <el-form-item label="条文编码">
            <el-input v-model="form.clauseCode" placeholder="例如：CL_CUSTOM_01" class="font-mono" />
          </el-form-item>
          <el-form-item label="条文编号">
            <el-input v-model="form.articleNo" placeholder="例如：第二十四条" />
          </el-form-item>
        </div>
        <el-form-item label="法规或取证规范名称">
          <el-input v-model="form.regulationName" placeholder="例如：GA/T 832 道路交通安全违法行为图像取证技术规范" />
        </el-form-item>
        <el-form-item label="关联 DefectCode（留空则作为通用基础条文）">
          <el-select
            v-model="form.defectCodeRef"
            clearable
            filterable
            placeholder="请选择 DefectCode，留空为通用条文"
            class="w-full"
          >
            <el-option v-for="code in DEFECT_CODE_OPTIONS" :key="code" :label="code" :value="code" />
          </el-select>
        </el-form-item>
        <el-form-item label="规范原文">
          <el-input v-model="form.clauseText" type="textarea" :rows="3" />
        </el-form-item>
        <el-form-item label="预审摘要规范片语（须符合证据预审辅助措辞要求）">
          <el-input v-model="form.templatePhrase" type="textarea" :rows="2" />
        </el-form-item>
        <el-form-item label="是否启用" class="!mb-0">
          <el-switch v-model="form.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="handleSave">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>
