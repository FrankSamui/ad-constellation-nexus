import { t } from '@/i18n'

export function confidenceLevel(value) {
  const confidence = Number(value)
  if (confidence > 0.9) return t('很高')
  if (confidence > 0.8) return t('较高')
  if (confidence > 0.7) return t('中等')
  if (confidence > 0.6) return t('犹豫')
  return t('非常犹豫')
}

export function formatConfidence(value) {
  const confidence = Number(value)
  if (!Number.isFinite(confidence)) return '--'
  return Math.max(0, Math.min(1, confidence)).toFixed(3)
}
