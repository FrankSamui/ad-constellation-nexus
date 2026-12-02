<template>
  <section class="attribution-card">
    <header class="attribution-header" :class="{ 'with-confidence': showConfidence }">
      <h3>{{ title }}</h3>
      <span>{{ t('贡献') }}</span>
      <span v-if="showConfidence">{{ t('自信') }}</span>
    </header>
    <div v-if="rows.length" class="attribution-list">
      <div v-for="row in rows" :key="row.key" class="attribution-row">
        <div class="row-heading" :class="{ 'with-confidence': showConfidence }">
          <span class="row-label" :title="row.fullLabel">{{ row.fullLabel }}</span>
          <span class="row-value">{{ formatPerMille(row.value) }}</span>
          <span v-if="showConfidence" class="row-confidence">{{ row.confidence }}</span>
        </div>
        <div class="bar-track" aria-hidden="true">
          <span
            class="bar-fill"
            :class="row.value >= 0 ? 'positive' : 'negative'"
            :style="{ width: `${Math.max(1.5, Math.abs(row.value) / maximum * 100)}%` }"
          ></span>
        </div>
      </div>
    </div>
    <el-empty v-else :image-size="54" :description="t('暂无结果')" />
    <footer class="chart-legend">
      <span><i class="legend-dot positive"></i>{{ t('正向贡献') }}</span>
      <span><i class="legend-dot negative"></i>{{ t('负向贡献') }}</span>
    </footer>
  </section>
</template>

<script setup>
import { t } from '@/i18n'
import { computed } from 'vue'
import { attributionValue, formatPerMille } from '@/utils/attribution'

const props = defineProps({
  title: { type: String, required: true },
  items: { type: Array, default: () => [] },
  maxItems: { type: Number, default: 8 },
  showConfidence: { type: Boolean, default: false },
})

function valueOf(item) {
  return attributionValue(item)
}

function labelOf(item, index) {
  return String(item?.label ?? item?.name ?? item?.roi_name ?? item?.category ?? item?.clusterLabel ?? t('项目 {0}', index + 1))
}

function dominantRoiOf(item) {
  const roi = item?.dominantRoi ?? item?.dominant_roi ?? item?.dominant_roi_name
  if (roi) return String(roi)
  const list = item?.top_roi_names ?? item?.top_rois
  return Array.isArray(list) && list.length ? String(list[0]) : ''
}

function confidenceOf(item) {
  const value = item?.confidence ?? item?.cluster_predicted_confidence
  if (value == null || value === '') return '--'
  const numeric = Number(value)
  return Number.isFinite(numeric) ? Math.max(0, Math.min(1, numeric)).toFixed(3) : String(value)
}

const rows = computed(() => props.items
  .map((item, index) => {
    const label = labelOf(item, index)
    const dominantRoi = dominantRoiOf(item)
    return {
      key: `${label}-${index}`,
      fullLabel: dominantRoi ? t('{0} · 主导 ROI：{1}', label, dominantRoi) : label,
      value: valueOf(item),
      confidence: confidenceOf(item),
    }
  })
  .sort((first, second) => Math.abs(second.value) - Math.abs(first.value))
  .slice(0, Math.max(1, props.maxItems)))

const maximum = computed(() => Math.max(1e-8, ...rows.value.map(row => Math.abs(row.value))))


</script>

<style scoped>
.attribution-card {
  min-height: 220px;
  padding: 14px 16px 12px;
  border: 1px solid #c8d2df;
  border-radius: 7px;
  background: #fcfdff;
}
.attribution-header {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 76px;
  align-items: end;
  gap: 12px;
  margin-bottom: 12px;
  color: #475569;
  font-size: 12px;
  text-align: right;
}
.attribution-header.with-confidence { grid-template-columns: minmax(0, 1fr) 76px 64px; }
.attribution-header h3 {
  margin: 0;
  color: #111827;
  font-size: 15px;
  font-weight: 650;
  text-align: left;
}
.attribution-list { display: grid; gap: 10px; }
.attribution-row { min-width: 0; }
.row-heading {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 76px;
  align-items: center;
  gap: 12px;
  margin-bottom: 4px;
  font-size: 12px;
}
.row-heading.with-confidence { grid-template-columns: minmax(0, 1fr) 76px 64px; }
.row-label {
  overflow: hidden;
  color: #263244;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.row-value { color: #111827; text-align: right; font-variant-numeric: tabular-nums; }
.row-confidence { color: #64748b; text-align: right; font-variant-numeric: tabular-nums; }
.bar-track {
  position: relative;
  height: 6px;
  overflow: hidden;
  border-radius: 999px;
  background: #e2e6eb;
}
.bar-fill {
  position: absolute;
  inset: 0 auto 0 0;
  border-radius: inherit;
}
.bar-fill.positive, .legend-dot.positive { background: #b74742; }
.bar-fill.negative, .legend-dot.negative { background: #3d6fae; }
.chart-legend {
  display: flex;
  justify-content: flex-end;
  gap: 16px;
  margin-top: 13px;
  color: #64748b;
  font-size: 11px;
}
.chart-legend span { display: inline-flex; align-items: center; gap: 5px; }
.legend-dot { width: 8px; height: 8px; border-radius: 50%; }
:deep(.el-empty) { padding: 24px 0 12px; }
:deep(.el-empty__description) { margin-top: 5px; }
@media (max-width: 720px) {
  .attribution-card { padding: 12px; }
  .row-heading, .attribution-header { grid-template-columns: minmax(0, 1fr) 66px; }
  .row-heading.with-confidence, .attribution-header.with-confidence { grid-template-columns: minmax(0, 1fr) 66px; }
  .row-confidence, .attribution-header.with-confidence > span:last-child { display: none; }
}
</style>
