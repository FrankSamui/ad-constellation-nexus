<template>
  <div class="longitudinal-root" v-loading="loading">
    <div class="longitudinal-toolbar">
      <el-select
        v-model="selectedIndicators"
        multiple
        filterable
        reserve-keyword
        collapse-tags
        collapse-tags-tooltip
        :placeholder="t('搜索并选择表格特征')"
        class="indicator-select"
        @change="renderChart"
      >
        <el-option v-for="name in data.indicators" :key="name" :label="name" :value="name" />
      </el-select>
      <el-date-picker
        v-model="dateRange"
        type="daterange"
        value-format="YYYY-MM-DD"
        :range-separator="t('至')"
        :start-placeholder="t('数据开始日期')"
        :end-placeholder="t('数据结束日期')"
        @change="load"
      />
      <el-button @click="load">{{ t('刷新') }}</el-button>
    </div>

    <div class="chart-toolbar">
      <span class="muted">{{ t('时间窗口') }}</span>
      <el-button-group>
        <el-button size="small" @click="zoomToDays(180)">{{ t('近 6 个月') }}</el-button>
        <el-button size="small" @click="zoomToDays(365)">{{ t('近 1 年') }}</el-button>
        <el-button size="small" @click="zoomToDays(1095)">{{ t('近 3 年') }}</el-button>
        <el-button size="small" @click="resetZoom">{{ t('全部') }}</el-button>
      </el-button-group>
      
    </div>
    <div ref="chartEl" class="trend-chart"></div>

    <el-divider content-position="left">{{ t('变化摘要') }}</el-divider>
    <el-table :data="summaries" size="small" border>
      <el-table-column prop="name" :label="t('特征')" min-width="140" />
      <el-table-column prop="first" :label="t('最早值')" />
      <el-table-column prop="latest" :label="t('最新值')" />
      <el-table-column prop="change" :label="t('绝对变化')" />
      <el-table-column prop="min" :label="t('最小值')" />
      <el-table-column prop="max" :label="t('最大值')" />
      <el-table-column prop="count" :label="t('记录次数')" />
      <el-table-column prop="spanDays" :label="t('跨度（天）')" />
      <el-table-column prop="annualized" :label="t('年化变化')" />
    </el-table>

    <el-divider content-position="left">{{ t('两次表格特征对比') }}</el-divider>
    <div class="toolbar compare-toolbar">
      <el-select v-model="compareA" filterable :placeholder="t('第一次记录')" style="width: 240px">
        <el-option
          v-for="record in data.records"
          :key="record.id"
          :label="t('{0} · 第 {1} 条', formatDate(record.record_date), record.sequence_no)"
          :value="record.id"
        />
      </el-select>
      <el-select v-model="compareB" filterable :placeholder="t('第二次记录')" style="width: 240px">
        <el-option
          v-for="record in data.records"
          :key="record.id"
          :label="t('{0} · 第 {1} 条', formatDate(record.record_date), record.sequence_no)"
          :value="record.id"
        />
      </el-select>
    </div>
    <el-table :data="comparison" size="small" border>
      <el-table-column prop="name" :label="t('特征')" />
      <el-table-column prop="a" :label="t('第一次')" />
      <el-table-column prop="b" :label="t('第二次')" />
      <el-table-column prop="delta" :label="t('变化量')" />
      <el-table-column prop="missing" :label="t('缺失')" />
    </el-table>

    <el-divider content-position="left">{{ t('患者时间轴') }}</el-divider>
    <el-timeline>
      <el-timeline-item
        v-for="item in data.timeline"
        :key="`${item.type}-${item.id}`"
        :timestamp="formatDateTime(item.date)"
        placement="top"
      >
        <el-tag size="small" :type="tagType(item.type)">{{ typeLabel(item.type) }}</el-tag>
        {{ item.label }}
      </el-timeline-item>
    </el-timeline>
  </div>
</template>

<script setup>
import { language, t } from '@/i18n'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import * as echarts from 'echarts'
import api, { apiData } from '@/api/client'
import { formatDate, formatDateTime } from '@/utils/format'

const props = defineProps({
  patientId: { type: Number, required: true },
  refreshToken: { type: Number, default: 0 },
})
const loading = ref(false)
const chartEl = ref()
const selectedIndicators = ref([])
const dateRange = ref([])
const compareA = ref()
const compareB = ref()
const data = reactive({ records: [], indicators: [], timeline: [] })
let chart
let resizeObserver

async function load() {
  loading.value = true
  try {
    const params = { patientId: props.patientId }
    if (dateRange.value?.length) {
      params.startDate = dateRange.value[0]
      params.endDate = dateRange.value[1]
    }
    const result = apiData(await api.get('/clinical-records/longitudinal', { params }))
    Object.assign(data, result)
    selectedIndicators.value = selectedIndicators.value.filter(name => data.indicators.includes(name))

    const validIds = new Set(data.records.map(record => record.id))
    if (!validIds.has(compareA.value)) compareA.value = data.records[0]?.id
    if (!validIds.has(compareB.value)) compareB.value = data.records.length > 1 ? data.records.at(-1)?.id : data.records[0]?.id

    await nextTick()
    renderChart()
    requestChartResize()
  } finally {
    loading.value = false
  }
}

function metricValues(name) {
  return data.records
    .map(record => ({
      date: formatDate(record.record_date),
      value: typeof record.features?.[name] === 'number' ? record.features[name] : null,
    }))
    .filter(item => item.value !== null)
    .sort((a, b) => a.date.localeCompare(b.date))
}

const summaries = computed(() => selectedIndicators.value.map((name) => {
  const values = metricValues(name)
  if (!values.length) return { name }
  const numbers = values.map(item => item.value)
  const first = values[0]
  const latest = values.at(-1)
  const span = Math.max(0, (new Date(latest.date) - new Date(first.date)) / 86_400_000)
  return {
    name,
    first: first.value,
    latest: latest.value,
    change: Number((latest.value - first.value).toFixed(4)),
    min: Math.min(...numbers),
    max: Math.max(...numbers),
    count: numbers.length,
    spanDays: span,
    annualized: span ? Number(((latest.value - first.value) * 365.25 / span).toFixed(4)) : null,
  }
}))

const comparison = computed(() => {
  const first = data.records.find(record => record.id === compareA.value)
  const second = data.records.find(record => record.id === compareB.value)
  if (!first || !second) return []
  const names = [...new Set([
    ...Object.keys(first.features || {}),
    ...Object.keys(second.features || {}),
  ])].sort((a, b) => a.localeCompare(b))
  return names.map((name) => {
    const a = first.features?.[name]
    const b = second.features?.[name]
    const numeric = typeof a === 'number' && typeof b === 'number'
    return {
      name,
      a: a ?? '',
      b: b ?? '',
      delta: numeric ? Number((b - a).toFixed(4)) : '',
      missing: a == null || b == null ? t('是') : t('否'),
    }
  })
})

watch(language, renderChart)

function renderChart() {
  if (!chartEl.value) return
  if (!chart) chart = echarts.init(chartEl.value)
  const markers = data.timeline
    .filter(item => item.type !== 'CLINICAL')
    .map(item => ({ xAxis: formatDate(item.date), name: typeLabel(item.type) }))
  const hasSeries = selectedIndicators.value.length > 0

  chart.setOption({
    animationDuration: 280,
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross' },
      valueFormatter: value => value == null ? '-' : String(value),
    },
    legend: { type: 'scroll', top: 4, show: hasSeries },
    toolbox: {
      right: 12,
      feature: {
        dataZoom: { yAxisIndex: 'none', title: { zoom: t('框选时间窗口'), back: t('返回上一步') } },
        restore: { title: t('恢复全部') },
        saveAsImage: { title: t('保存趋势图'), name: 'longitudinal-trend' },
      },
    },
    graphic: hasSeries ? [] : [{
      type: 'text',
      left: 'center',
      top: 'middle',
      silent: true,
      style: {
        text: data.indicators.length ? t('请先搜索并选择需要分析的表格特征') : t('暂无可绘制的数值型表格特征'),
        fill: '#7b8c9e',
        fontSize: 14,
      },
    }],
    grid: { left: 58, right: 30, top: 58, bottom: 74 },
    xAxis: {
      type: 'time',
      name: t('日期'),
      boundaryGap: false,
      axisLabel: { formatter: value => echarts.format.formatTime('yyyy-MM-dd', value) },
    },
    yAxis: { type: 'value', scale: true, name: t('特征值') },
    dataZoom: [
      { type: 'inside', xAxisIndex: 0, filterMode: 'none', zoomOnMouseWheel: true, moveOnMouseMove: true },
      { type: 'slider', xAxisIndex: 0, filterMode: 'none', height: 24, bottom: 18 },
    ],
    series: selectedIndicators.value.map((name, index) => ({
      name,
      type: 'line',
      connectNulls: false,
      showSymbol: true,
      symbolSize: 7,
      emphasis: { focus: 'series' },
      data: metricValues(name).map(item => [item.date, item.value]),
      markLine: index === 0 ? {
        silent: true,
        symbol: 'none',
        label: { formatter: item => item.name },
        data: markers,
      } : undefined,
    })),
  }, true)
}

function zoomToDays(days) {
  if (!chart || !data.records.length) return
  const end = new Date(Math.max(...data.records.map(record => new Date(`${formatDate(record.record_date)}T00:00:00`).getTime())))
  const start = new Date(end.getTime() - days * 86_400_000)
  chart.dispatchAction({ type: 'dataZoom', startValue: start, endValue: end })
}

function resetZoom() {
  chart?.dispatchAction({ type: 'dataZoom', start: 0, end: 100 })
}

function typeLabel(type) {
  return { CLINICAL: t('表格特征'), MRI: t('图像'), PREDICTION: t('预测'), REPORT: t('报告') }[type] || type
}

function tagType(type) {
  return { CLINICAL: '', MRI: 'success', PREDICTION: 'warning', REPORT: 'info' }[type] || 'info'
}

function requestChartResize() {
  window.requestAnimationFrame(() => {
    if (!chart || !chartEl.value) return
    chart.resize({ width: chartEl.value.clientWidth, height: chartEl.value.clientHeight })
  })
}

function resize() {
  requestChartResize()
}

watch(() => props.refreshToken, () => load())

onMounted(() => {
  load()
  window.addEventListener('resize', resize)
  if (typeof ResizeObserver !== 'undefined' && chartEl.value) {
    resizeObserver = new ResizeObserver(requestChartResize)
    resizeObserver.observe(chartEl.value)
    if (chartEl.value.parentElement) resizeObserver.observe(chartEl.value.parentElement)
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', resize)
  resizeObserver?.disconnect()
  chart?.dispose()
})
</script>

<style scoped>
.longitudinal-root { width: 100%; min-width: 0; overflow: hidden; }
.longitudinal-toolbar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 10px; }
.indicator-select { width: min(520px, 100%); }
.chart-toolbar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin: 4px 0 8px; }
.trend-chart { display: block; height: 430px; width: 100%; min-width: 0; border: 1px solid #e2e8ef; border-radius: 10px; }
.compare-toolbar { margin-bottom: 12px; }
</style>
