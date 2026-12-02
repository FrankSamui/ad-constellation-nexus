<template>
  <div>
    <div class="page-header"><div class="toolbar"><el-button circle @click="$router.back()"><el-icon><ArrowLeft/></el-icon></el-button><div><h1 class="page-title">{{ t('预测编号：') }}{{ task.task_no || t('加载中') }}</h1></div></div><div class="toolbar"><el-tag size="large" :type="statusType">{{ predictionStatusLabel(task.status) }}</el-tag><el-button v-if="canCancel" type="danger" plain @click="cancel">{{ t('取消预测') }}</el-button><el-button v-if="canRetry" type="warning" plain @click="retry">{{ t('重新分析') }}</el-button><el-button v-if="auth.isAdmin && terminal" type="danger" plain @click="removeTask">{{ t('删除预测') }}</el-button><el-button v-if="task.status==='SUCCEEDED'" type="primary" :loading="generating" @click="generateReport">{{ t('生成 PDF 报告') }}</el-button></div></div>
    <el-alert v-if="task.error_message" :title="task.error_message" type="error" show-icon :closable="false" style="margin-bottom:14px"/>
    <div v-if="initialLoading" class="panel">
      <div class="panel-body task-loading" role="status" aria-live="polite">
        <span class="task-loading-spinner" aria-hidden="true"></span>
        <h3>{{ t('正在加载预测结果') }}</h3>
      </div>
    </div>
    <div v-else-if="!terminal" class="panel">
      <div class="panel-body task-progress">
        <el-progress v-if="Number(task.progress || 0) > 0" type="dashboard" :percentage="task.progress || 0"/>
        <span v-else class="task-loading-spinner" aria-hidden="true"></span>
        <div><h3>{{ predictionProgressLabel(task.progress_message) || t('正在准备分析') }}</h3></div>
      </div>
    </div>
    <template v-if="task.status==='SUCCEEDED'">
      <div class="result-metrics">
        <div class="metric-card"><span>{{ t('预测类别') }}</span><strong class="result-label">{{ task.result?.predictedLabel }}</strong></div><div class="metric-card"><span>{{ t('自信') }}</span><strong>{{ confidenceLevel(task.result?.confidence) }}</strong></div><div class="metric-card"><span>{{ t('置信度') }}</span><strong>{{ formatConfidence(task.result?.confidence) }}</strong></div>
      </div>
      <el-tabs v-model="activeTab" class="panel result-tabs">
        <el-tab-pane :label="t('结果概览')" name="overview">
          <div class="result-grid"><div><h3>{{ t('输入信息') }}</h3><el-descriptions :column="2" border><el-descriptions-item :label="t('MRI 日期')">{{ formatDate(task.exam_date) }}</el-descriptions-item><el-descriptions-item :label="t('表格特征日期')">{{ formatDate(task.inputSnapshot?.clinicalRecordDate) }}</el-descriptions-item><el-descriptions-item :label="t('日期差')">{{ task.inputSnapshot?.dayDifference ?? '-' }} {{ t('天') }}</el-descriptions-item><el-descriptions-item :label="t('模型版本')">{{ task.model_version }}</el-descriptions-item><el-descriptions-item :label="t('完成时间')">{{ formatDateTime(task.completed_at) }}</el-descriptions-item></el-descriptions><h3 style="margin-top:20px">{{ t('表格特征输入') }}</h3><el-table :data="featureRows" size="small" border max-height="390"><el-table-column prop="name" :label="t('特征')"/><el-table-column prop="value" :label="t('值')"/><el-table-column prop="source" :label="t('来源')"/></el-table></div><AttributionBarChart :title="t('表格特征归因')" :items="tabAttributionItems" :max-items="18" /></div>
        </el-tab-pane>
        <el-tab-pane :label="t('解释结果')" name="explanation">
          <div class="explanation-charts"><AttributionBarChart :title="t('ROI 归因结果')" :items="sortedRois" :max-items="8" /><AttributionBarChart :title="t('全脑归因结果')" :items="task.explanation?.categoryItems || []" :max-items="8" /></div>
          <el-divider content-position="left">{{ t('体素星图') }}</el-divider><AttributionBarChart :title="t('星宿归因结果')" :items="clusterAttributionItems" :max-items="8" show-confidence /><el-table :data="visibleClusters" size="small" border><el-table-column prop="cluster_id" :label="t('体素簇')" width="80"/><el-table-column :label="t('节点数')" width="80"><template #default="s">{{ s.row.nodes?.length || 0 }}</template></el-table-column><el-table-column :label="t('贡献')" min-width="105"><template #default="s">{{ formatPerMille(attributionValue(s.row)) }}</template></el-table-column><el-table-column :label="t('聚类预测')" min-width="105"><template #default="s">{{ s.row.cluster_predicted_label || '-' }}</template></el-table-column><el-table-column :label="t('自信')" min-width="105"><template #default="s">{{ s.row.similarity_analysis==='available' ? formatConfidence(s.row.cluster_predicted_confidence) : '-' }}</template></el-table-column><el-table-column :label="t('主要 ROI')" min-width="130"><template #default="s">{{ s.row.top_roi_names?.join('、') || s.row.top_rois?.join('、') }}</template></el-table-column></el-table>
        </el-tab-pane>
        <el-tab-pane :label="t('MRI 可视化')" name="viewer" lazy><div class="embedded-viewer"><MriViewer v-if="exam.id" :exam="exam" :task-id="task.id" :visualization="task.visualization" @clusters-updated="onClustersUpdated" @gm-overlay-updated="onGmOverlayUpdated"/></div></el-tab-pane>
        <el-tab-pane :label="t('输入详情')" name="input">
          <el-descriptions :column="2" border>
            <el-descriptions-item :label="t('患者')">{{ patientDisplayName(task) }}</el-descriptions-item>
            <el-descriptions-item :label="t('MRI 日期')">{{ formatDate(task.exam_date) }}</el-descriptions-item>
            <el-descriptions-item :label="t('表格特征日期')">{{ formatDate(task.inputSnapshot?.clinicalRecordDate) }}</el-descriptions-item>
            <el-descriptions-item :label="t('匹配间隔')">{{ task.inputSnapshot?.dayDifference ?? '-' }} {{ t('天') }}</el-descriptions-item>
            <el-descriptions-item :label="t('模型')">{{ task.model_name }} {{ task.model_version }}</el-descriptions-item>
            
          </el-descriptions>
          <el-divider content-position="left">{{ t('用于本次预测的表格特征') }}</el-divider>
          <el-table :data="featureRows" size="small" border max-height="500">
            <el-table-column prop="name" :label="t('特征')" min-width="180"/>
            <el-table-column prop="value" :label="t('值')" min-width="130"/>
            <el-table-column prop="source" :label="t('来源')" min-width="120"/>
          </el-table>
        </el-tab-pane>
        <el-tab-pane :label="t('报告')" name="reports"><div class="toolbar" style="margin-bottom:14px"><el-button type="primary" :loading="generating" @click="generateReport">{{ t('生成新报告') }}</el-button></div><el-table :data="task.reports || []" border><el-table-column prop="report_no" :label="t('报告编号')"/><el-table-column prop="report_version" :label="t('版本')" width="90"/><el-table-column :label="t('生成时间')"><template #default="s">{{ formatDateTime(s.row.generated_at) }}</template></el-table-column><el-table-column :label="t('操作')" width="150"><template #default="s"><el-button link type="primary" @click="openReport(s.row.id,true)">{{ t('预览') }}</el-button><el-button link @click="openReport(s.row.id,false)">{{ t('下载') }}</el-button><el-button v-if="auth.isAdmin" link type="danger" @click="removeReport(s.row)">{{ t('删除') }}</el-button></template></el-table-column></el-table></el-tab-pane>
      </el-tabs>
    </template>
    <Teleport to="body">
      <div v-if="reportCaptureActive" class="report-capture-host" aria-hidden="true">
        <MriViewer
          ref="reportViewer"
          :exam="exam"
          :task-id="task.id"
          :visualization="task.visualization"
          report-mode
          @loaded="handleReportViewerLoaded"
          @load-error="handleReportViewerFailure"
        />
      </div>
    </Teleport>
    <AiDoctorPanel v-if="task.status==='SUCCEEDED' && task.id" :key="task.id" :task-id="Number(task.id)" />
  </div>
</template>
<script setup>
import { t } from '@/i18n'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import api, { apiData } from '@/api/client'
import { openReportFile } from '@/api/files'
import MriViewer from '@/components/MriViewer.vue'
import AttributionBarChart from '@/components/AttributionBarChart.vue'
import AiDoctorPanel from '@/components/AiDoctorPanel.vue'
import { useAuthStore } from '@/stores/auth'
import { predictionProgressLabel, formatDate, formatDateTime, patientDisplayName, predictionStatusLabel } from '@/utils/format'
import { confidenceLevel, formatConfidence } from '@/utils/confidence'
import { attributionValue, formatPerMille, tabFeatureAttributionItems } from '@/utils/attribution'
import { hydrateClusters, hydrateVisualization } from '@/utils/visualization'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const task = reactive({})
const exam = reactive({})
const activeTab = ref('overview')
const generating = ref(false)
const initialLoading = ref(true)
const reportCaptureActive = ref(false)
const reportViewer = ref()
let reportViewerResolve = null
let reportViewerReject = null
let reportViewerTimer = null
let timer = null
let requestInFlight = false

const terminal = computed(() => ['SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMEOUT'].includes(task.status))
const canCancel = computed(() => ['CREATED', 'VALIDATING', 'QUEUED'].includes(task.status))
const canRetry = computed(() => ['FAILED', 'TIMEOUT', 'CANCELLED'].includes(task.status))
const statusType = computed(() => ({ SUCCEEDED: 'success', FAILED: 'danger', TIMEOUT: 'danger', RUNNING: 'primary', QUEUED: 'warning', CANCELLED: 'info' }[task.status] || 'info'))
const featureRows = computed(() => Object.entries(task.inputSnapshot?.features || {}).map(([name, value]) => ({ name, value, source: featureSourceLabel(task.inputSnapshot?.featureSources?.[name]) })))
const sortedRois = computed(() => (task.explanation?.roiItems || []).slice().sort((a, b) => Math.abs(scoreOf(b)) - Math.abs(scoreOf(a))))
const tabAttributionItems = computed(() => tabFeatureAttributionItems(task.explanation, task.result, task.inputSnapshot))
const visibleClusters = computed(() => {
  const minimum = Number(task.visualization?.clusterConfig?.minClusterNodes ?? 5)
  return (task.visualization?.clusters || []).filter(item => Number(item.node_count || item.nodes?.length || 0) >= minimum)
})
const clusterAttributionItems = computed(() => visibleClusters.value.map((cluster, index) => ({
  label: t('体素簇 {0}', cluster.cluster_id ?? cluster.cluster_index ?? index + 1),
  scoreAlpha: attributionValue(cluster),
  confidence: cluster.cluster_predicted_confidence,
  dominantRoi: cluster.dominant_roi_name || cluster.top_roi_names?.[0] || cluster.top_rois?.[0],
})))

async function load({ render = true } = {}) {
  if (requestInFlight) return
  requestInFlight = true
  try {
    const previousStatus = task.status
    const detail = apiData(await api.get(`/predictions/${route.params.id}`))
    detail.visualization = hydrateVisualization(detail.visualization)
    Object.assign(task, detail)
    if (detail.status === 'SUCCEEDED' && !exam.id) {
      Object.assign(exam, apiData(await api.get(`/mri/${detail.mri_exam_id}`)))
    }
    if (detail.status === 'SUCCEEDED' && (render || previousStatus !== 'SUCCEEDED')) await nextTick()
    if (terminal.value) stopPolling()
  } finally {
    requestInFlight = false
    initialLoading.value = false
  }
}

function onClustersUpdated(result) {
  const visualization = { ...(task.visualization || {}), clusterConfig: result.clusterConfig || {} }
  task.visualization = { ...visualization, clusters: hydrateClusters(visualization, result.clusters || []) }
}

function onGmOverlayUpdated(gm) {
  task.visualization = { ...(task.visualization || {}), gm }
}

async function cancel() {
  await ElMessageBox.confirm(t('确认取消该等待中的预测？'), t('取消预测'), { type: 'warning' })
  await api.post(`/predictions/${task.id}/cancel`)
  await load()
}

async function retry() {
  await ElMessageBox.confirm(t('将使用原始输入信息重新分析，确认继续？'), t('重新分析'), { type: 'warning' })
  const created = apiData(await api.post(`/predictions/${task.id}/retry`))
  ElMessage.success(t('已开始重新分析'))
  router.push(`/predictions/${created.id}`)
}

async function removeTask() {
  await ElMessageBox.confirm(t('删除该预测及其报告？此操作无法撤销。'), t('删除预测'), { type: 'warning' })
  await api.delete(`/predictions/${task.id}`)
  ElMessage.success(t('已删除'))
  router.push('/predictions')
}

async function removeReport(row) {
  await ElMessageBox.confirm(t('删除报告 {0}？', row.report_no), t('删除报告'), { type: 'warning' })
  await api.delete(`/reports/${row.id}`)
  ElMessage.success(t('报告已删除'))
  await load()
}

function twoBrowserFrames() {
  return new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))
}

function withTimeout(promise, timeoutMs, message) {
  return new Promise((resolve, reject) => {
    const timerId = window.setTimeout(() => reject(new Error(message)), timeoutMs)
    Promise.resolve(promise).then(
      value => { window.clearTimeout(timerId); resolve(value) },
      error => { window.clearTimeout(timerId); reject(error) },
    )
  })
}

function dataUrlToBlob(dataUrl) {
  const [header, payload] = String(dataUrl || '').split(',', 2)
  if (!header?.startsWith('data:image/png;base64') || !payload) throw new Error(t('报告截图格式无效'))
  const binary = atob(payload)
  const bytes = new Uint8Array(binary.length)
  for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index)
  return new Blob([bytes], { type: 'image/png' })
}

function clearReportViewerWait() {
  window.clearTimeout(reportViewerTimer)
  reportViewerTimer = null
  reportViewerResolve = null
  reportViewerReject = null
}

function handleReportViewerLoaded() {
  const resolve = reportViewerResolve
  clearReportViewerWait()
  resolve?.()
}

function handleReportViewerFailure(message) {
  const reject = reportViewerReject
  clearReportViewerWait()
  reject?.(new Error(String(message || t('MRI 加载失败'))))
}

async function mountReportViewer() {
  const ready = new Promise((resolve, reject) => {
    reportViewerResolve = resolve
    reportViewerReject = reject
    reportViewerTimer = window.setTimeout(() => {
      clearReportViewerWait()
      reject(new Error(t('报告截图准备超时')))
    }, 120000)
  })
  reportCaptureActive.value = true
  await nextTick()
  await twoBrowserFrames()
  await ready
  await nextTick()
  reportViewer.value?.resetCameras?.()
  await twoBrowserFrames()
}

async function releaseReportViewer() {
  clearReportViewerWait()
  try {
    reportViewer.value?.dispose?.()
  } finally {
    reportCaptureActive.value = false
    await nextTick()
    await twoBrowserFrames()
  }
}

async function ensureReportSnapshots() {
  const status = apiData(await api.get(`/reports/prediction/${task.id}/snapshots`))
  if (status?.cached) return
  if (!status?.sourceDigest) throw new Error(t('报告截图校验信息缺失'))
  if (!exam.id) Object.assign(exam, apiData(await api.get(`/mri/${task.mri_exam_id}`)))
  try {
    await mountReportViewer()
    const images = await withTimeout(
      reportViewer.value?.capture?.(),
      60000,
      t('报告截图生成超时'),
    )
    if (!images?.axialScreenshot || !images?.coronalScreenshot || !images?.sagittalScreenshot) {
      throw new Error(t('报告截图未完整生成'))
    }
    const form = new FormData()
    form.append('sourceDigest', status.sourceDigest)
    form.append('axial', dataUrlToBlob(images.axialScreenshot), 'axial.png')
    form.append('coronal', dataUrlToBlob(images.coronalScreenshot), 'coronal.png')
    form.append('sagittal', dataUrlToBlob(images.sagittalScreenshot), 'sagittal.png')
    await api.post(`/reports/prediction/${task.id}/snapshots`, form, { timeout: 180000 })
  } finally {
    await releaseReportViewer()
  }
}

async function generateReport() {
  generating.value = true
  let report
  try {
    await ensureReportSnapshots()
    report = apiData(await api.post(`/reports/prediction/${task.id}`, null, { timeout: 120000 }))
    ElMessage.success(t('PDF 报告已生成'))
  } catch (error) {
    if (!error?.response) ElMessage.error(error?.message || t('报告生成失败'))
    return
  } finally {
    generating.value = false
  }

  try {
    await load()
  } catch {
    ElMessage.warning(t('报告已生成，报告列表刷新失败，请稍后刷新页面'))
  }
  try {
    await openReport(report.id, true)
  } catch {
    ElMessage.warning(t('报告已生成，自动预览失败，可在报告列表中打开'))
  }
}

async function openReport(id, inline) {
  await openReportFile(id, inline)
}

function featureSourceLabel(value) {
  return { CLINICAL_RECORD: t('表格特征'), PATIENT: t('患者属性'), MANUAL: t('手工补充') }[value] || value || ''
}

function scoreOf(item) {
  return attributionValue(item)
}

function stopPolling() {
  clearTimeout(timer)
  timer = null
}

function schedulePoll() {
  if (terminal.value) return
  stopPolling()
  timer = window.setTimeout(async () => {
    if (document.visibilityState === 'visible') {
      await load({ render: false })
    }
    schedulePoll()
  }, 1500)
}

watch(() => route.params.id, async () => {
  stopPolling()
  Object.keys(task).forEach(key => delete task[key])
  Object.keys(exam).forEach(key => delete exam[key])
  initialLoading.value = true
  activeTab.value = 'overview'
  await load()
  schedulePoll()
})

onMounted(async () => {
  await load()
  schedulePoll()
})
onBeforeUnmount(() => {
  stopPolling()
  clearReportViewerWait()
  reportViewer.value?.dispose?.()
})
</script>
<style scoped>
.task-progress,.task-loading{display:flex;align-items:center;justify-content:center;gap:30px;min-height:260px}.task-loading{flex-direction:column;gap:16px}.task-loading h3,.task-progress h3{margin:0}.task-loading-spinner{width:46px;height:46px;border:4px solid rgba(64,158,255,.22);border-top-color:#409eff;border-radius:50%;animation:task-loading-rotate .85s linear infinite;flex:0 0 auto}@keyframes task-loading-rotate{to{transform:rotate(360deg)}}.result-metrics{display:grid;grid-template-columns:repeat(3,1fr);gap:14px;margin-bottom:16px}.result-label{font-size:21px!important}.result-tabs{padding:0 18px 18px}.result-grid{display:grid;grid-template-columns:1fr 1fr;gap:22px}.explanation-charts{display:grid;grid-template-columns:1fr 1fr;gap:16px;margin-bottom:16px}.embedded-viewer{height:calc(100vh - 245px);min-height:650px}.report-capture-host{position:fixed;left:-10000px;top:0;width:800px;height:600px;pointer-events:none;overflow:hidden;z-index:-1}
@media (max-width:900px){.result-grid,.explanation-charts{grid-template-columns:1fr}.result-metrics{grid-template-columns:1fr}}
</style>
