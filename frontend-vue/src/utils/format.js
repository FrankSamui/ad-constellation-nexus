import { t } from '@/i18n'

const APP_TIME_ZONE = 'Asia/Shanghai'
const DATE_ONLY_PATTERN = /^\d{4}-\d{2}-\d{2}$/
const LOCAL_DATE_TIME_PATTERN = /^(\d{4}-\d{2}-\d{2})[T ](\d{2}):(\d{2})(?::(\d{2}))?(?:\.\d+)?$/
const ZONED_PATTERN = /(Z|[+-]\d{2}:?\d{2})$/i

function zonedParts(value) {
  const date = value instanceof Date ? value : new Date(value)
  if (Number.isNaN(date.getTime())) return null
  const parts = new Intl.DateTimeFormat('zh-CN', {
    timeZone: APP_TIME_ZONE,
    year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit',
    hourCycle: 'h23',
  }).formatToParts(date)
  const values = Object.fromEntries(parts.map((part) => [part.type, part.value]))
  return {
    date: `${values.year}-${values.month}-${values.day}`,
    time: `${values.hour}:${values.minute}:${values.second}`,
  }
}

export function formatDate(value) {
  if (value === null || value === undefined || value === '') return '-'
  const text = String(value).trim()
  if (DATE_ONLY_PATTERN.test(text)) return text
  const local = text.match(LOCAL_DATE_TIME_PATTERN)
  if (local && !ZONED_PATTERN.test(text)) return local[1]
  const parts = zonedParts(value)
  return parts?.date || text.slice(0, 10)
}

export function formatDateTime(value) {
  if (value === null || value === undefined || value === '') return '-'
  const text = String(value).trim()
  if (DATE_ONLY_PATTERN.test(text)) return `${text} 00:00:00`
  const local = text.match(LOCAL_DATE_TIME_PATTERN)
  if (local && !ZONED_PATTERN.test(text)) {
    return `${local[1]} ${local[2]}:${local[3]}:${local[4] || '00'}`
  }
  const parts = zonedParts(value)
  return parts ? `${parts.date} ${parts.time}` : text.replace('T', ' ').replace(/\.\d+Z?$/, '')
}

export function formatFileSize(value) {
  const bytes = Number(value)
  if (!Number.isFinite(bytes) || bytes < 0) return '-'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 ** 2) return `${(bytes / 1024).toFixed(1)} KB`
  if (bytes < 1024 ** 3) return `${(bytes / 1024 ** 2).toFixed(1)} MB`
  return `${(bytes / 1024 ** 3).toFixed(2)} GB`
}

export function formatSex(value) {
  return t(value || '-')
}

const PREDICTION_STATUS = {
  CREATED: '准备中', VALIDATING: '检查数据', QUEUED: '等待分析', RUNNING: '分析中',
  SUCCEEDED: '已完成', FAILED: '失败', TIMEOUT: '超时', CANCELLED: '已取消',
}
const MRI_STATUS = {
  UPLOADING: '上传中', VALIDATING: '检查中', READY: '可用', VALIDATION_FAILED: '校验失败',
}

export function predictionProgressLabel(message) {
  const value = String(message || '')
  const progress = value.match(/^(.+?)（([^）]+)）$/)
  if (!progress) return t(value)
  const label = t(progress[1])
  return label === progress[1] ? value : `${label} (${progress[2]})`
}

export function predictionStatusLabel(value) {
  return t(PREDICTION_STATUS[value] || String(value || '-'))
}

export function mriStatusLabel(value) {
  return t(MRI_STATUS[value] || String(value || '-'))
}

export function precisionLabel(value) {
  const map = { LOW: t('快速'), MEDIUM: t('标准'), HIGH: t('精细'), Low: t('快速'), Medium: t('标准'), High: t('精细') }
  return map[String(value || '')] || String(value || '-')
}

export function patientDisplayName(value) {
  const code = String(value?.patient_code || value?.patientCode || '').trim()
  const name = String(value?.patient_name || value?.patientName || '').trim()
  if (code && name) return `${code} · ${name}`
  return code || name || '-'
}
