<template>
  <div class="slider-with-buttons">
    <el-button
      class="slider-step-button"
      size="small"
      :disabled="disabled || atMinimum"
      :aria-label="decreaseLabel"
      @click="adjust(-1)"
    >−</el-button>
    <el-slider
      class="slider-control"
      :model-value="modelValue"
      :min="min"
      :max="max"
      :step="step"
      :disabled="disabled"
      @update:model-value="updateValue"
      @input="forwardInput"
      @change="forwardChange"
    />
    <el-button
      class="slider-step-button"
      size="small"
      :disabled="disabled || atMaximum"
      :aria-label="increaseLabel"
      @click="adjust(1)"
    >+</el-button>
  </div>
</template>

<script setup>
import { t } from '@/i18n'
import { computed } from 'vue'

const props = defineProps({
  modelValue: { type: Number, required: true },
  min: { type: Number, required: true },
  max: { type: Number, required: true },
  step: { type: Number, default: 1 },
  disabled: { type: Boolean, default: false },
  decreaseLabel: { type: String, default: t('减少') },
  increaseLabel: { type: String, default: t('增加') },
})

const emit = defineEmits(['update:modelValue', 'input', 'change'])

const atMinimum = computed(() => Number(props.modelValue) <= Number(props.min))
const atMaximum = computed(() => Number(props.modelValue) >= Number(props.max))

function decimalPlaces(value) {
  const text = String(value)
  if (text.includes('e-')) return Number(text.split('e-')[1]) || 0
  return text.includes('.') ? text.length - text.indexOf('.') - 1 : 0
}

function normalizedValue(value) {
  const minimum = Number(props.min)
  const maximum = Number(props.max)
  const step = Math.max(Number(props.step) || 1, Number.EPSILON)
  const precision = Math.min(12, decimalPlaces(step))
  const factor = 10 ** precision
  const clamped = Math.max(minimum, Math.min(maximum, Number(value)))
  return Math.round(clamped * factor) / factor
}

function updateValue(value) {
  emit('update:modelValue', normalizedValue(value))
}

function forwardInput(value) {
  emit('input', normalizedValue(value))
}

function forwardChange(value) {
  emit('change', normalizedValue(value))
}

function adjust(direction) {
  if (props.disabled) return
  const nextValue = normalizedValue(Number(props.modelValue) + direction * Number(props.step || 1))
  if (nextValue === Number(props.modelValue)) return
  emit('update:modelValue', nextValue)
  emit('input', nextValue)
  emit('change', nextValue)
}
</script>

<style scoped>
.slider-with-buttons {
  width: 100%;
  display: grid;
  grid-template-columns: 26px minmax(0, 1fr) 26px;
  align-items: center;
  gap: 7px;
}
.slider-control { min-width: 0; }
.slider-step-button {
  width: 26px;
  min-width: 26px;
  height: 26px;
  padding: 0;
  border-color: #365369;
  background: #162b3b;
  color: #dbe8f1;
  font-size: 17px;
  line-height: 1;
}
.slider-step-button:hover:not(.is-disabled),
.slider-step-button:focus-visible:not(.is-disabled) {
  border-color: #5d91b5;
  background: #1d3b50;
  color: #ffffff;
}
</style>
