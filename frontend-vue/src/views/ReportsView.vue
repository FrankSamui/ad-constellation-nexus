<template>
  <div class="page-bg">
    <div class="page-header"><div><h1 class="page-title">{{ t('报告管理') }}</h1></div><el-button :loading="loading" @click="load">{{ t('刷新') }}</el-button></div>
    <div class="panel"><div class="panel-body">
      <div class="toolbar" style="margin-bottom: 15px"><el-input v-model="patientCode" clearable :placeholder="t('患者编号')" style="width: 220px" @keyup.enter="load" /><el-button type="primary" @click="load">{{ t('查询') }}</el-button><el-button @click="patientCode = ''; load()">{{ t('重置') }}</el-button></div>
      <el-table v-loading="loading" :data="reports" stripe>
        <el-table-column prop="report_no" :label="t('报告编号')" min-width="220" />
        <el-table-column :label="t('患者')" width="150" show-overflow-tooltip><template #default="scope">{{ patientDisplayName(scope.row) }}</template></el-table-column>
        <el-table-column prop="task_no" :label="t('预测编号')" min-width="220" />
        <el-table-column prop="model_name" :label="t('模型')" min-width="180" />
        <el-table-column prop="model_version" :label="t('版本')" width="100" />
        <el-table-column :label="t('生成时间')" width="180"><template #default="scope">{{ formatDateTime(scope.row.generated_at) }}</template></el-table-column>
        <el-table-column :label="t('操作')" width="210"><template #default="scope"><el-button link type="primary" @click="open(scope.row.id, true)">{{ t('预览') }}</el-button><el-button link @click="open(scope.row.id, false)">{{ t('下载') }}</el-button><el-button v-if="auth.isAdmin" link type="danger" @click="remove(scope.row)">{{ t('删除') }}</el-button></template></el-table-column>
      </el-table>
    </div></div>
  </div>
</template>
<script setup>
import { t } from '@/i18n'
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api, { apiData } from '@/api/client'
import { openReportFile } from '@/api/files'
import { useAuthStore } from '@/stores/auth'
import { formatDateTime, patientDisplayName } from '@/utils/format'
const auth = useAuthStore()
const loading = ref(false)
const patientCode = ref('')
const reports = ref([])
async function load() { loading.value = true; try { reports.value = apiData(await api.get('/reports', { params: { patientCode: patientCode.value.trim() || undefined } })) } finally { loading.value = false } }
async function open(id, inline) { await openReportFile(id, inline) }
async function remove(row) { await ElMessageBox.confirm(t('删除报告 {0}？', row.report_no), t('删除报告'), { type: 'warning' }); await api.delete(`/reports/${row.id}`); ElMessage.success(t('报告已删除')); await load() }
onMounted(load)
</script>
