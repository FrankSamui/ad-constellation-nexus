<template>
  <div class="dashboard-page">
    <div class="dashboard-hero">
      <div class="hero-content">
        <h1 class="hero-title">{{ t('欢迎使用 AD Constellation Nexus') }}</h1>
        <p class="hero-subtitle">{{ t('阿尔茨海默病患者数据管理与智能预测平台') }}</p>
      </div>
    </div>

    <div class="page-header">
      <div>
        <h1 class="page-title">{{ t('工作台') }}</h1>
      </div>
      <el-button :loading="loading" @click="load">{{ t('刷新') }}</el-button>
    </div>

    <div class="metric-grid dashboard-metrics">
      <div v-for="item in metrics" :key="item.label" class="metric-card">
        <span>{{ item.label }}</span>
        <strong>{{ item.value }}</strong>
      </div>
    </div>

    <div class="dashboard-sections">
      <div class="panel">
        <div class="panel-body">
          <h3>{{ t('最近预测记录') }}</h3>
          <el-table :data="data.recentTasks" stripe>
            <el-table-column prop="task_no" :label="t('预测编号')" min-width="180" />
            <el-table-column :label="t('患者')" width="150" show-overflow-tooltip>
              <template #default="scope">{{ patientDisplayName(scope.row) }}</template>
            </el-table-column>
            <el-table-column prop="model_name" :label="t('模型')" min-width="150" show-overflow-tooltip />
            <el-table-column :label="t('状态')" width="110">
              <template #default="scope">
                <span :class="['status-dot', String(scope.row.status).toLowerCase()]"></span>{{ predictionStatusLabel(scope.row.status) }}
              </template>
            </el-table-column>
            <el-table-column :label="t('创建时间')" width="170">
              <template #default="scope">{{ formatDateTime(scope.row.created_at) }}</template>
            </el-table-column>
            <el-table-column :label="t('操作')" width="80">
              <template #default="scope">
                <el-button link type="primary" @click="$router.push(`/predictions/${scope.row.id}`)">{{ t('查看') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </div>

      <div class="panel">
        <div class="panel-body">
          <h3>{{ t('最近报告') }}</h3>
          <el-table :data="data.recentReports" stripe>
            <el-table-column prop="report_no" :label="t('报告编号')" min-width="180" />
            <el-table-column :label="t('患者')" width="150" show-overflow-tooltip>
              <template #default="scope">{{ patientDisplayName(scope.row) }}</template>
            </el-table-column>
            <el-table-column :label="t('生成时间')" min-width="170">
              <template #default="scope">{{ formatDateTime(scope.row.generated_at) }}</template>
            </el-table-column>
            <el-table-column :label="t('操作')" width="80">
              <template #default="scope">
                <el-button link type="primary" @click="openReport(scope.row.id)">{{ t('预览') }}</el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { t } from '@/i18n'
import { computed, onMounted, reactive, ref } from 'vue'
import api, { apiData } from '@/api/client'
import { openReportFile } from '@/api/files'
import { formatDateTime, patientDisplayName, predictionStatusLabel } from '@/utils/format'

const loading = ref(false)
const data = reactive({
  patientCount: 0,
  tableFeatureCount: 0,
  imageCount: 0,
  successPredictionCount: 0,
  activePredictionCount: 0,
  recentTasks: [],
  recentReports: [],
})

const metrics = computed(() => [
  { label: t('患者数量'), value: data.patientCount },
  { label: t('表格记录数量'), value: data.tableFeatureCount },
  { label: t('图像数量'), value: data.imageCount },
  { label: t('成功预测数量'), value: data.successPredictionCount },
  { label: t('进行中预测数量'), value: data.activePredictionCount },
])

async function load() {
  loading.value = true
  try {
    Object.assign(data, apiData(await api.get('/dashboard')))
  } finally {
    loading.value = false
  }
}

async function openReport(id) {
  await openReportFile(id, true)
}

onMounted(load)
</script>

<style scoped>
.dashboard-page {
  position: relative;
  min-height: 100%;
}

.dashboard-page::before {
  content: '';
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  bottom: 0;
  background-image: url('/images/heroBackground.png');
  background-size: cover;
  background-position: center;
  background-attachment: fixed;
  opacity: 0.40;
  z-index: 0;
  pointer-events: none;
}

.dashboard-page > * {
  position: relative;
  z-index: 1;
}

.dashboard-hero {
  position: relative;
  margin: -22px -22px 22px -22px;
  padding: 48px 32px;
  background: url('/images/startBackground.png') center/cover no-repeat;
  color: white;
  overflow: hidden;
}
.hero-content {
  position: relative;
  z-index: 1;
  max-width: 600px;
}
.hero-title {
  margin: 0 0 12px;
  font-size: 36px;
  font-weight: 700;
  letter-spacing: -0.5px;
}
.hero-subtitle {
  margin: 0;
  font-size: 16px;
  color: rgba(255, 255, 255, 0.85);
  line-height: 1.6;
}
.dashboard-metrics { grid-template-columns: repeat(5, minmax(0, 1fr)); }
@media (max-width: 1200px) {
  .dashboard-metrics { grid-template-columns: repeat(3, minmax(0, 1fr)); }
}
.dashboard-sections { display: grid; gap: 16px; margin-top: 16px; }
</style>
