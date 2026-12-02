<template>
  <main class="report-render-page">
    <MriViewer
      v-if="mounted && payload.exam"
      ref="viewer"
      :exam="payload.exam"
      :task-id="payload.taskId"
      :visualization="payload.visualization"
      :report-token="token"
      report-mode
      @loaded="handleLoaded"
      @load-error="handleFailure"
    />
  </main>
</template>

<script setup>
import { t } from '@/i18n'
import { nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import MriViewer from '@/components/MriViewer.vue'

const route = useRoute()
const token = String(route.params.token || '')
const viewer = ref()
const mounted = ref(true)
const payload = reactive({})
let capturePromise = null

function setState(state, error = '') {
  window.__ADNC_REPORT_RENDER_STATE__ = state
  window.__ADNC_REPORT_RENDER_ERROR__ = error
}

function twoFrames() {
  return new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))
}

async function handleLoaded() {
  await nextTick()
  window.dispatchEvent(new Event('resize'))
  viewer.value?.resetCameras?.()
  await twoFrames()
  setState('READY')
}

function handleFailure(message) {
  setState('FAILED', String(message || t('MRI 加载失败')))
}

async function captureReport() {
  if (capturePromise) return capturePromise
  capturePromise = (async () => {
    if (window.__ADNC_REPORT_RENDER_STATE__ !== 'READY' || !viewer.value) {
      throw new Error(t('报告渲染场景尚未就绪'))
    }
    setState('CAPTURING')
    try {
      const result = await viewer.value.capture()
      setState('CAPTURED')
      return result
    } catch (error) {
      setState('FAILED', error?.message || String(error))
      throw error
    }
  })()
  return capturePromise
}

async function releaseReport() {
  try {
    viewer.value?.dispose?.()
  } finally {
    capturePromise = null
    Object.keys(payload).forEach(key => delete payload[key])
    delete window.__ADNC_CAPTURE_REPORT__
    mounted.value = false
    await nextTick()
    await twoFrames()
    setState('RELEASED')
  }
}

onMounted(async () => {
  document.documentElement.classList.add('report-render-document')
  setState('LOADING')
  window.__ADNC_CAPTURE_REPORT__ = captureReport
  window.__ADNC_RELEASE_REPORT__ = releaseReport
  try {
    const response = await fetch(`/api/internal/report-render/${encodeURIComponent(token)}`, { cache: 'no-store' })
    const body = await response.json().catch(() => ({}))
    if (!response.ok || body?.success === false) throw new Error(body?.message || t('请求失败（{0}）', response.status))
    Object.assign(payload, body?.data || {})
    if (!payload.exam) throw new Error(t('报告渲染数据不完整'))
  } catch (error) {
    setState('FAILED', error?.message || String(error))
  }
})

onBeforeUnmount(() => {
  document.documentElement.classList.remove('report-render-document')
  delete window.__ADNC_CAPTURE_REPORT__
  delete window.__ADNC_RELEASE_REPORT__
})
</script>

<style scoped>
.report-render-page {
  width: 800px;
  height: 600px;
  margin: 0;
  overflow: hidden;
  background: #07111a;
}
</style>

<style>
html.report-render-document,
html.report-render-document body,
html.report-render-document #app {
  width: 800px;
  min-width: 800px;
  height: 600px;
  margin: 0;
  overflow: hidden;
  background: #07111a;
}
</style>
