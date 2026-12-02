<template>
  <div>
    <div class="page-header">
      <div class="toolbar">
        <el-button circle @click="$router.push('/patients')"><el-icon><ArrowLeft /></el-icon></el-button>
        <div>
          <h1 class="page-title">{{ t('患者') }} {{ patientDisplayName(patient) }}</h1>
          
        </div>
      </div>
      <div class="toolbar">
        <el-button @click="loadAll">{{ t('刷新') }}</el-button>
        <el-button type="primary" @click="$router.push(`/patients/${patientId}/predictions/new`)">
          <el-icon><Cpu /></el-icon>{{ t('新建预测') }}
        </el-button>
      </div>
    </div>

    <el-descriptions v-loading="loading" class="panel patient-summary" :column="4" border>
      <el-descriptions-item :label="t('患者编号')">{{ patient.patient_code || '-' }}</el-descriptions-item>
      <el-descriptions-item :label="t('姓名')">{{ patient.patient_name || '-' }}</el-descriptions-item>
      <el-descriptions-item :label="t('性别')">{{ formatSex(patient.sex) }}</el-descriptions-item>
      <el-descriptions-item :label="t('出生日期')">{{ formatDate(patient.birth_date) }}</el-descriptions-item>
      <el-descriptions-item :label="t('备注')" :span="4">{{ patient.notes || '-' }}</el-descriptions-item>
    </el-descriptions>

    <div class="panel detail-tabs">
      <el-tabs v-model="activeTab" class="patient-tabs">
        <el-tab-pane :label="t('表格特征')" name="table-features">
          <div class="tab-toolbar">
            <div class="toolbar">
              <el-button type="primary" @click="openTableFeature()"><el-icon><Plus /></el-icon>{{ t('新增表格特征') }}</el-button>
              <el-button @click="triggerImport">{{ t('Excel 导入') }}</el-button>
              <el-button @click="exportExcel">{{ t('Excel 导出') }}</el-button>
              <input ref="importInput" hidden type="file" accept=".xlsx,.xls" @change="previewImport" />
            </div>
            <span class="muted">{{ t('共 {0} 条', tableFeatures.length) }}</span>
          </div>
          <el-table :data="tableFeatures" stripe>
            <el-table-column prop="record_date" :label="t('记录日期')" width="125" sortable><template #default="scope">{{ formatDate(scope.row.record_date) }}</template></el-table-column>
            <el-table-column prop="source" :label="t('来源')" width="130">
              <template #default="scope">{{ scope.row.source || '-' }}</template>
            </el-table-column>
            <el-table-column :label="t('特征字段')" min-width="360">
              <template #default="scope">
                <div class="feature-tags">
                  <el-tag v-for="(value, key) in scope.row.features" :key="key" size="small" effect="plain">
                    {{ key }}: {{ value }}
                  </el-tag>
                </div>
              </template>
            </el-table-column>
            <el-table-column prop="notes" :label="t('备注')" min-width="150" show-overflow-tooltip />
            <el-table-column :label="t('更新时间')" width="170">
              <template #default="scope">{{ formatDateTime(scope.row.updated_at) }}</template>
            </el-table-column>
            <el-table-column :label="t('操作')" width="130" fixed="right">
              <template #default="scope">
                <el-button link type="primary" @click="openTableFeature(scope.row)">{{ t('编辑') }}</el-button>
                <el-button v-if="auth.isAdmin" link type="danger" @click="deleteTableFeature(scope.row)">{{ t('删除') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>


        <el-tab-pane :label="t('图像数据')" name="mri">
          <div class="tab-toolbar">
            <el-button type="primary" @click="mriUploadVisible = true"><el-icon><Upload /></el-icon>{{ t('上传 MRI 三文件') }}</el-button>
            
          </div>
          <el-table :data="mriExams" stripe>
            <el-table-column prop="exam_date" :label="t('检查日期')" width="125" sortable><template #default="scope">{{ formatDate(scope.row.exam_date) }}</template></el-table-column>
            <el-table-column :label="t('状态')" width="170">
              <template #default="scope"><span :class="['status-dot', String(scope.row.status).toLowerCase()]"></span>{{ mriStatusLabel(scope.row.status) }}</template>
            </el-table-column>
            <el-table-column prop="file_count" :label="t('文件数')" width="90" />
            <el-table-column prop="notes" :label="t('备注')" min-width="180" />
            <el-table-column :label="t('上传时间')" width="175">
              <template #default="scope">{{ formatDateTime(scope.row.created_at) }}</template>
            </el-table-column>
            <el-table-column :label="t('操作')" width="260" fixed="right">
              <template #default="scope">
                <el-button link type="primary" @click="$router.push(`/mri/${scope.row.id}/viewer`)">{{ t('查看') }}</el-button>
                <el-button link @click="showMriFiles(scope.row)">{{ t('文件') }}</el-button>
                <el-button link @click="openReplace(scope.row)">{{ t('替换') }}</el-button>
                <el-button v-if="auth.isAdmin" link type="danger" @click="deleteMri(scope.row)">{{ t('删除') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane :label="t('纵向分析')" name="longitudinal" lazy>
          <LongitudinalPanel :patient-id="patientId" :refresh-token="tableFeatureRefreshToken" />
        </el-tab-pane>

        <el-tab-pane :label="t('预测历史')" name="predictions">
          <div class="tab-toolbar">
            <el-button type="primary" @click="$router.push(`/patients/${patientId}/predictions/new`)">{{ t('新建预测') }}</el-button>
            <span class="muted">{{ t('共 {0} 条', predictions.length) }}</span>
          </div>
          <el-table :data="predictions" stripe>
            <el-table-column prop="task_no" :label="t('预测编号')" min-width="200" />
            <el-table-column prop="model_name" :label="t('模型')" min-width="180" />
            <el-table-column prop="model_version" :label="t('版本')" width="100" />
            <el-table-column :label="t('状态')" width="120">
              <template #default="scope"><span :class="['status-dot', String(scope.row.status).toLowerCase()]"></span>{{ predictionStatusLabel(scope.row.status) }}</template>
            </el-table-column>
            <el-table-column :label="t('创建时间')" width="175">
              <template #default="scope">{{ formatDateTime(scope.row.created_at) }}</template>
            </el-table-column>
            <el-table-column :label="t('操作')" width="90">
              <template #default="scope"><el-button link type="primary" @click="$router.push(`/predictions/${scope.row.id}`)">{{ t('查看') }}</el-button></template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane :label="t('报告历史')" name="reports">
          <el-table :data="reports" stripe>
            <el-table-column prop="report_no" :label="t('报告编号')" min-width="210" />
            <el-table-column prop="task_no" :label="t('预测编号')" min-width="200" />
            <el-table-column prop="report_version" :label="t('版本')" width="90" />
            <el-table-column :label="t('生成时间')" width="180">
              <template #default="scope">{{ formatDateTime(scope.row.generated_at) }}</template>
            </el-table-column>
            <el-table-column :label="t('操作')" width="150">
              <template #default="scope">
                <el-button link type="primary" @click="openReport(scope.row.id, true)">{{ t('预览') }}</el-button>
                <el-button link @click="openReport(scope.row.id, false)">{{ t('下载') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
        <el-tab-pane :label="t('诊断记录')" name="diagnosis-records">
          <div class="tab-toolbar">
            <el-button type="primary" @click="openDiagnosisRecord()"><el-icon><Plus /></el-icon>{{ t('新增诊断记录') }}</el-button>
            <span class="muted">{{ t('共 {0} 条', diagnosisRecords.length) }}</span>
          </div>
          <el-table :data="diagnosisRecords" stripe>
            <el-table-column :label="t('诊断时间')" width="180" sortable>
              <template #default="scope">{{ formatDateTime(scope.row.diagnosis_time) }}</template>
            </el-table-column>
            <el-table-column :label="t('诊断')" min-width="420">
              <template #default="scope"><div class="diagnosis-text">{{ scope.row.diagnosis_text }}</div></template>
            </el-table-column>
            <el-table-column :label="t('更新时间')" width="180">
              <template #default="scope">{{ formatDateTime(scope.row.updated_at) }}</template>
            </el-table-column>
            <el-table-column :label="t('操作')" width="130" fixed="right">
              <template #default="scope">
                <el-button link type="primary" @click="openDiagnosisRecord(scope.row)">{{ t('编辑') }}</el-button>
                <el-button v-if="auth.isAdmin" link type="danger" @click="deleteDiagnosisRecord(scope.row)">{{ t('删除') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

      </el-tabs>
    </div>

    <DiagnosisRecordDialog v-model="diagnosisDialogVisible" :patient-id="patientId" :record="editingDiagnosisRecord" @saved="loadDiagnosisRecords" />
    <ClinicalRecordDialog
      v-model="tableFeatureDialogVisible"
      :patient-id="patientId"
      :record="editingTableFeature"
      @saved="refreshTableFeatures"
    />
    <MriUploadDialog v-model="mriUploadVisible" :patient-id="patientId" @saved="loadMri" />

    <el-dialog v-model="importDialog.visible" :title="t('Excel 导入预览')" width="880px">
      <el-alert
        :title="t('可导入 {0} 行，跳过 {1} 行，拒绝 {2} 行', importDialog.result.readyCount || 0, importDialog.result.skippedCount || 0, importDialog.result.failureCount || 0)"
        :type="importDialog.result.failureCount ? 'warning' : 'success'"
        :closable="false"
      />
      <el-table :data="importDialog.result.rows" max-height="330" style="margin-top: 12px">
        <el-table-column prop="row" :label="t('行')" width="70" />
        <el-table-column prop="patientCode" :label="t('患者编号')" />
        <el-table-column prop="recordDate" :label="t('日期')" />
        <el-table-column :label="t('处理结果')" min-width="170">
          <template #default="scope">
            <el-tag :type="importStatusType(scope.row.status)" size="small">{{ importStatusLabel(scope.row.status) }}</el-tag>
            <div class="import-row-message">{{ scope.row.message }}</div>
          </template>
        </el-table-column>
        <el-table-column :label="t('特征')" min-width="320"><template #default="scope">{{ featureSummary(scope.row.features) }}</template></el-table-column>
      </el-table>
      <el-table :data="importDialog.result.errors" max-height="180" style="margin-top: 12px">
        <el-table-column prop="row" :label="t('错误行')" width="90" />
        <el-table-column prop="reason" :label="t('原因')" />
      </el-table>
      <template #footer>
        <el-button @click="importDialog.visible = false">{{ t('关闭') }}</el-button>
        <el-button type="primary" :disabled="!importFile || !(importDialog.result.readyCount > 0)" :loading="importDialog.committing" @click="commitImport">{{ t('确认导入') }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="filesDialog.visible" :title="t('MRI 文件')" width="900px">
      <el-descriptions :column="3" border>
        <el-descriptions-item :label="t('检查日期')">{{ formatDate(filesDialog.exam?.exam_date) }}</el-descriptions-item>
        <el-descriptions-item :label="t('状态')">{{ mriStatusLabel(filesDialog.exam?.status) }}</el-descriptions-item>
        <el-descriptions-item :label="t('校验信息')">{{ validationMessage }}</el-descriptions-item>
      </el-descriptions>
      <el-table :data="filesDialog.exam?.files || []" style="margin-top: 14px">
        <el-table-column prop="file_role" :label="t('类型')" width="130" />
        <el-table-column prop="original_name" :label="t('原始文件名')" min-width="260" />
        <el-table-column prop="size_bytes" :label="t('大小')" width="110"><template #default="scope">{{ formatBytes(scope.row.size_bytes) }}</template></el-table-column>
        <el-table-column :label="t('上传时间')" width="175"><template #default="scope">{{ formatDateTime(scope.row.uploaded_at) }}</template></el-table-column>
        <el-table-column :label="t('操作')" width="90"><template #default="scope"><el-button link type="primary" @click="downloadMriFile(scope.row)">{{ t('下载') }}</el-button></template></el-table-column>
      </el-table>
    </el-dialog>

    <el-dialog v-model="replaceDialog.visible" :title="t('替换 MRI 三文件')" width="720px">
      <el-alert :title="t('请选择原始 MRI；同时选中匹配的 GM 图像和形变场时，系统会自动完成配对。历史预测引用的旧版本会被保留。')" type="warning" :closable="false" />
      <div class="replace-files">
        <label class="replace-file-row">
          <span>{{ t('原始 MRI') }}</span>
          <input ref="replaceOriginalInput" hidden type="file" accept=".nii,.nii.gz" multiple @change="pickReplaceOriginalSet" />
          <el-button type="primary" plain @click="openReplaceOriginalPicker">{{ t('选择原始 MRI') }}</el-button>
          <b>{{ replaceDialog.original?.name || t('未选择') }}</b>
        </label>
        <div v-if="replaceDialog.autoPickMessage" class="muted">{{ replaceDialog.autoPickMessage }}</div>
        <label class="replace-file-row">
          <span>{{ t('GM 图像') }}</span>
          <input type="file" accept=".nii,.nii.gz" @change="pickReplaceFile('gm', $event)" />
          <b>{{ replaceDialog.gm?.name || replaceExpectedNames.gm || t('未选择') }}</b>
        </label>
        <label class="replace-file-row">
          <span>{{ t('形变场') }}</span>
          <input type="file" accept=".nii,.nii.gz" @change="pickReplaceFile('deformation', $event)" />
          <b>{{ replaceDialog.deformation?.name || replaceExpectedNames.deformation || t('未选择') }}</b>
        </label>
      </div>
      <div v-if="replaceDialog.saving" class="replace-progress">
        <img :src="'/images/scanning.png'" :alt="t('正在分析')" class="scanning-image" />
        <el-progress :percentage="replaceDialog.progress" :status="replaceDialog.progress === 100 ? 'success' : ''" />
        <p class="progress-text">{{ t('正在替换和处理影像文件...') }}</p>
      </div>
      <template #footer>
        <el-button @click="replaceDialog.visible = false">{{ t('取消') }}</el-button>
        <el-button type="primary" :loading="replaceDialog.saving" @click="replaceFiles">{{ t('替换并校验') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { t } from '@/i18n'
import { formatSex } from '@/utils/format'
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import api, { apiData } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { openReportFile } from '@/api/files'
import { formatDate, formatDateTime, mriStatusLabel, patientDisplayName, predictionStatusLabel } from '@/utils/format'
import { expectedCompanionNames, identifyMriCompanions, isOriginalMriName } from '@/utils/mriFiles'
import ClinicalRecordDialog from '@/components/ClinicalRecordDialog.vue'
import DiagnosisRecordDialog from '@/components/DiagnosisRecordDialog.vue'
import MriUploadDialog from '@/components/MriUploadDialog.vue'
import LongitudinalPanel from '@/components/LongitudinalPanel.vue'

const auth = useAuthStore()
const route = useRoute()
const patientId = Number(route.params.id)
const loading = ref(false)
const activeTab = ref('table-features')
const patient = reactive({})
const tableFeatures = ref([])
const diagnosisRecords = ref([])
const diagnosisDialogVisible = ref(false)
const editingDiagnosisRecord = ref(null)
const tableFeatureRefreshToken = ref(0)
const mriExams = ref([])
const predictions = ref([])
const reports = ref([])
const tableFeatureDialogVisible = ref(false)
const editingTableFeature = ref(null)
const mriUploadVisible = ref(false)
const importInput = ref()
const replaceOriginalInput = ref()
const importFile = ref(null)
const importDialog = reactive({ visible: false, committing: false, result: { rows: [], errors: [] } })
const filesDialog = reactive({ visible: false, exam: null })
const replaceDialog = reactive({
  visible: false,
  exam: null,
  original: null,
  gm: null,
  deformation: null,
  saving: false,
  progress: 0,
  autoPickMessage: '',
})

const replaceExpectedNames = computed(() => expectedCompanionNames(replaceDialog.original?.name))

const validationMessage = computed(() => {
  const raw = filesDialog.exam?.validation_message
  if (!raw) return '-'
  try {
    return JSON.parse(raw).message || raw
  } catch {
    return raw
  }
})

function importStatusLabel(status) {
  return {
    READY: t('可导入'),
    SKIPPED_EXISTING: t('已存在，跳过'),
    SKIPPED_DUPLICATE: t('重复行，跳过'),
  }[status] || status || '-'
}

function importStatusType(status) {
  return status === 'READY' ? 'success' : 'info'
}

function featureSummary(features) {
  const entries = Object.entries(features || {})
  if (!entries.length) return '-'
  const preview = entries.slice(0, 6).map(([name, value]) => `${name}: ${value}`).join('；')
  return entries.length > 6 ? t('{0}；另有 {1} 项', preview, entries.length - 6) : preview
}

async function loadAll() {
  loading.value = true
  try {
    const detail = apiData(await api.get(`/patients/${patientId}`))
    Object.assign(patient, detail)
    predictions.value = detail.predictions || []
    reports.value = detail.reports || []
    diagnosisRecords.value = detail.diagnosisRecords || []
    await Promise.all([loadTableFeatures(), loadMri()])
  } finally {
    loading.value = false
  }
}

async function loadTableFeatures() {
  tableFeatures.value = apiData(await api.get('/clinical-records', { params: { patientId } }))
}

async function loadDiagnosisRecords() {
  diagnosisRecords.value = apiData(await api.get('/diagnosis-records', { params: { patientId } }))
}

function openDiagnosisRecord(record = null) {
  editingDiagnosisRecord.value = record
  diagnosisDialogVisible.value = true
}

async function deleteDiagnosisRecord(row) {
  await ElMessageBox.confirm(t('确认删除 {0} 的诊断记录？', formatDateTime(row.diagnosis_time)), t('删除诊断记录'), { type: 'warning' })
  await api.delete(`/diagnosis-records/${row.id}`)
  ElMessage.success(t('诊断记录已删除'))
  await loadDiagnosisRecords()
}

async function refreshTableFeatures() {
  await loadTableFeatures()
  tableFeatureRefreshToken.value += 1
}

async function loadMri() {
  mriExams.value = apiData(await api.get('/mri', { params: { patientId } }))
}

function openTableFeature(record = null) {
  editingTableFeature.value = record
  tableFeatureDialogVisible.value = true
}

async function deleteTableFeature(row) {
  await ElMessageBox.confirm(t('确认删除 {0} 的表格特征？', formatDate(row.record_date)), t('删除表格特征'), { type: 'warning' })
  await api.delete(`/clinical-records/${row.id}`)
  ElMessage.success(t('表格特征已删除'))
  await refreshTableFeatures()
}

function triggerImport() {
  importInput.value.value = ''
  importInput.value.click()
}

async function previewImport(event) {
  importFile.value = event.target.files?.[0]
  if (!importFile.value) return
  const form = new FormData()
  form.append('file', importFile.value)
  importDialog.result = apiData(await api.post('/clinical-records/import', form, { params: { commit: false } }))
  importDialog.visible = true
}

async function commitImport() {
  const form = new FormData()
  form.append('file', importFile.value)
  importDialog.committing = true
  try {
    importDialog.result = apiData(await api.post('/clinical-records/import', form, { params: { commit: true } }))
    ElMessage.success(t('已导入 {0} 行，跳过 {1} 行，拒绝 {2} 行', importDialog.result.committedCount || 0, importDialog.result.skippedCount || 0, importDialog.result.failureCount || 0))
    await refreshTableFeatures()
  } finally {
    importDialog.committing = false
  }
}

async function exportExcel() {
  const blob = await api.get('/clinical-records/export', { params: { patientId }, responseType: 'blob' })
  downloadBlob(blob, `${patient.patient_code}-table-features.xlsx`)
}

async function showMriFiles(row) {
  filesDialog.exam = apiData(await api.get(`/mri/${row.id}`))
  filesDialog.visible = true
}

function openReplace(row) {
  Object.assign(replaceDialog, {
    visible: true,
    exam: row,
    original: null,
    gm: null,
    deformation: null,
    saving: false,
    progress: 0,
    autoPickMessage: '',
  })
}

function openReplaceOriginalPicker() {
  if (!replaceOriginalInput.value) return
  replaceOriginalInput.value.value = ''
  replaceOriginalInput.value.click()
}

function pickReplaceFile(key, event) {
  replaceDialog[key] = event.target.files?.[0] || null
}

function pickReplaceOriginalSet(event) {
  const selectedFiles = Array.from(event.target.files || [])
  if (!selectedFiles.length) return
  const identified = identifyMriCompanions(selectedFiles)
  if (!identified.original) {
    const original = selectedFiles.find(file => isOriginalMriName(file.name))
    if (!original) {
      ElMessage.warning(t('请选择原始 MRI，不能选择 mwp1 或 y_ 开头的文件'))
      return
    }
    replaceDialog.original = original
    replaceDialog.gm = null
    replaceDialog.deformation = null
    replaceDialog.autoPickMessage = t('检测到多个原始 MRI，请只选择一个病例。')
    ElMessage.warning(replaceDialog.autoPickMessage)
    return
  }
  replaceDialog.original = identified.original
  replaceDialog.gm = identified.gm
  replaceDialog.deformation = identified.deformation
  if (identified.gm && identified.deformation) {
    replaceDialog.autoPickMessage = t('已识别原始 MRI、GM 图像和形变场。')
    ElMessage.success(t('三份影像已自动配对'))
  } else {
    const missing = [!identified.gm ? identified.expected.gm : null, !identified.deformation ? identified.expected.deformation : null]
      .filter(Boolean).join('、')
    replaceDialog.autoPickMessage = t('未找到 {0}，请手动补充。', missing)
    ElMessage.warning(replaceDialog.autoPickMessage)
  }
}

async function replaceFiles() {
  if (!replaceDialog.original || !replaceDialog.gm || !replaceDialog.deformation) {
    ElMessage.warning(t('请选择三个文件'))
    return
  }
  const form = new FormData()
  form.append('original', replaceDialog.original)
  form.append('gm', replaceDialog.gm)
  form.append('deformation', replaceDialog.deformation)
  replaceDialog.saving = true
  try {
    await api.put(`/mri/${replaceDialog.exam.id}/files`, form, {
      timeout: 0,
      onUploadProgress: (event) => {
        if (event.total) replaceDialog.progress = Math.round(event.loaded / event.total * 100)
      },
    })
    ElMessage.success(t('MRI 文件已替换'))
    replaceDialog.visible = false
    await loadMri()
  } finally {
    replaceDialog.saving = false
  }
}

async function deleteMri(row) {
  await ElMessageBox.confirm(t('确认删除 {0} 的 MRI 检查？', formatDate(row.exam_date)), t('删除 MRI'), { type: 'warning' })
  await api.delete(`/mri/${row.id}`)
  ElMessage.success(t('MRI 检查已删除'))
  await loadMri()
}

async function downloadMriFile(file) {
  const blob = await api.get(`/mri/files/${file.id}`, { responseType: 'blob' })
  downloadBlob(blob, file.original_name)
}

async function openReport(id, inline) {
  await openReportFile(id, inline)
}

function downloadBlob(blob, name) {
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = name
  anchor.click()
  URL.revokeObjectURL(url)
}

function formatBytes(value) {
  const bytes = Number(value || 0)
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 ** 2) return `${(bytes / 1024).toFixed(1)} KB`
  if (bytes < 1024 ** 3) return `${(bytes / 1024 ** 2).toFixed(1)} MB`
  return `${(bytes / 1024 ** 3).toFixed(2)} GB`
}

onMounted(loadAll)
</script>

<style scoped>
.patient-summary { margin-bottom: 16px; }
.detail-tabs { padding: 0 18px 18px; }
.patient-tabs { min-height: 540px; width: 100%; min-width: 0; }
.patient-tabs :deep(.el-tabs__content), .patient-tabs :deep(.el-tab-pane) { width: 100%; min-width: 0; }
.tab-toolbar { display: flex; align-items: center; justify-content: space-between; margin: 2px 0 15px; }
.feature-tags { display: flex; gap: 6px; flex-wrap: wrap; }
.replace-files { display: grid; gap: 16px; margin: 22px 0; }
.replace-file-row { display: grid; grid-template-columns: 88px 150px minmax(0, 1fr); align-items: center; gap: 12px; color: #3c5065; }
.replace-file-row b { overflow: hidden; color: #52687d; font-weight: 400; text-overflow: ellipsis; white-space: nowrap; }
.replace-progress {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 24px;
  margin: 20px 0;
  background: linear-gradient(135deg, #f0f9ff 0%, #e0f2fe 100%);
  border-radius: 12px;
}
.replace-progress .scanning-image {
  width: 120px;
  height: 120px;
  object-fit: contain;
  margin-bottom: 16px;
  animation: pulse 2s ease-in-out infinite;
}
.replace-progress .progress-text {
  margin: 12px 0 0;
  color: #0369a1;
  font-size: 14px;
  font-weight: 500;
}
@keyframes pulse {
  0%, 100% { opacity: 1; transform: scale(1); }
  50% { opacity: 0.8; transform: scale(1.05); }
}
.import-row-message { margin-top: 4px; color: #64748b; font-size: 12px; }
.diagnosis-text { white-space: pre-wrap; line-height: 1.6; overflow-wrap: anywhere; }
</style>
