<template>
  <div class="page-bg">
    <div class="page-header">
      <div><h1 class="page-title">{{ t('预测记录') }}</h1></div>
      <el-button :loading="loading" @click="refresh">{{ t('刷新') }}</el-button>
    </div>
    <div class="panel"><div class="panel-body">
      <div class="toolbar" style="margin-bottom:16px">
        <el-select v-model="query.status" clearable :placeholder="t('分析状态')" style="width:180px" @change="search">
          <el-option v-for="status in statuses" :key="status" :label="predictionStatusLabel(status)" :value="status" />
        </el-select>
        <el-input v-model="query.patientCode" clearable :placeholder="t('患者编号')" style="width:180px" @keyup.enter="search" />
        <el-button type="primary" @click="search">{{ t('查询') }}</el-button>
      </div>
      <el-table v-loading="loading" :data="page.items" stripe>
        <el-table-column prop="task_no" :label="t('预测编号')" min-width="220" />
        <el-table-column :label="t('患者')" width="160" show-overflow-tooltip><template #default="scope">{{ patientDisplayName(scope.row) }}</template></el-table-column>
        <el-table-column :label="t('MRI 日期')" width="125"><template #default="scope">{{ formatDate(scope.row.exam_date) }}</template></el-table-column>
        <el-table-column prop="model_name" :label="t('模型')" min-width="180" show-overflow-tooltip />
        <el-table-column :label="t('状态')" width="120"><template #default="scope"><span :class="['status-dot', String(scope.row.status).toLowerCase()]"></span>{{ predictionStatusLabel(scope.row.status) }}</template></el-table-column>
        <el-table-column :label="t('进度')" width="210"><template #default="scope"><el-progress :percentage="scope.row.progress || 0" :status="['FAILED','TIMEOUT'].includes(scope.row.status)?'exception':scope.row.status==='SUCCEEDED'?'success':''" /><div class="progress-message">{{ predictionProgressLabel(scope.row.progress_message) || '-' }}</div></template></el-table-column>
        <el-table-column prop="duration_ms" :label="t('耗时（ms）')" width="110" />
        <el-table-column :label="t('创建时间')" width="175"><template #default="scope">{{ formatDateTime(scope.row.created_at) }}</template></el-table-column>
        <el-table-column :label="t('操作')" width="230" fixed="right"><template #default="scope">
          <el-button link type="primary" @click="$router.push(`/predictions/${scope.row.id}`)">{{ t('详情') }}</el-button>
          <el-button v-if="['CREATED','VALIDATING','QUEUED'].includes(scope.row.status)" link type="danger" @click="cancel(scope.row)">{{ t('取消') }}</el-button>
          <el-button v-if="['FAILED','TIMEOUT','CANCELLED'].includes(scope.row.status)" link type="warning" @click="retry(scope.row)">{{ t('重试') }}</el-button>
          <el-button v-if="auth.isAdmin && !['CREATED','VALIDATING','QUEUED','RUNNING'].includes(scope.row.status)" link type="danger" @click="remove(scope.row)">{{ t('删除') }}</el-button>
        </template></el-table-column>
      </el-table>
      <div class="pagination-row"><el-pagination v-model:current-page="query.page" v-model:page-size="query.size" background layout="total, sizes, prev, pager, next" :total="page.total" @change="refresh" /></div>
    </div></div>
  </div>
</template>
<script setup>
import { t } from '@/i18n'
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import api, { apiData } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { predictionProgressLabel, formatDate, formatDateTime, patientDisplayName, predictionStatusLabel } from '@/utils/format'

const router = useRouter()
const auth = useAuthStore()
const loading = ref(false)
const query = reactive({ status: '', patientCode: '', page: 1, size: 20 })
const page = reactive({ items: [], total: 0 })
const statuses = ['CREATED', 'VALIDATING', 'QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'TIMEOUT', 'CANCELLED']
let timer = null
let requestInFlight = false

async function load({ showLoading = false } = {}) {
  if (requestInFlight) return
  requestInFlight = true
  if (showLoading) loading.value = true
  try {
    Object.assign(page, apiData(await api.get('/predictions', { params: query })))
  } finally {
    if (showLoading) loading.value = false
    requestInFlight = false
  }
}

function refresh() {
  return load({ showLoading: true })
}

function search() {
  query.page = 1
  refresh()
}

async function cancel(row) {
  await ElMessageBox.confirm(t('确认取消预测 {0}？', row.task_no), t('取消预测'), { type: 'warning' })
  await api.post(`/predictions/${row.id}/cancel`)
  await refresh()
}

async function retry(row) {
  await ElMessageBox.confirm(t('将使用预测 {0} 的原始输入信息重新分析，确认继续？', row.task_no), t('重新分析'), { type: 'warning' })
  const created = apiData(await api.post(`/predictions/${row.id}/retry`))
  ElMessage.success(t('已开始重新分析'))
  router.push(`/predictions/${created.id}`)
}

async function remove(row) {
  await ElMessageBox.confirm(t('删除预测 {0} 及其报告？此操作无法撤销。', row.task_no), t('删除预测'), { type: 'warning' })
  await api.delete(`/predictions/${row.id}`)
  ElMessage.success(t('已删除'))
  await refresh()
}

function schedulePoll() {
  clearTimeout(timer)
  timer = window.setTimeout(async () => {
    if (document.visibilityState === 'visible') {
      await load()
    }
    schedulePoll()
  }, 1800)
}

onMounted(async () => {
  await refresh()
  schedulePoll()
})
onBeforeUnmount(() => clearTimeout(timer))
</script>
<style scoped>.pagination-row{display:flex;justify-content:flex-end;margin-top:16px}.progress-message{margin-top:3px;color:#778899;font-size:11px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}</style>
