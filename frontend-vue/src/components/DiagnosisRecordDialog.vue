<template>
  <el-dialog :model-value="modelValue" :title="record?.id ? t('编辑诊断记录') : t('新增诊断记录')" width="680px" destroy-on-close @close="$emit('update:modelValue', false)">
    <el-form ref="formRef" :model="form" :rules="rules" label-width="100px">
      <el-form-item :label="t('诊断时间')" prop="diagnosisTime">
        <el-date-picker v-model="form.diagnosisTime" type="datetime" value-format="YYYY-MM-DD HH:mm:ss" format="YYYY-MM-DD HH:mm:ss" style="width:100%" />
      </el-form-item>
      <el-form-item :label="t('诊断')" prop="diagnosis">
        <el-input v-model="form.diagnosis" type="textarea" :rows="7" maxlength="10000" show-word-limit :placeholder="t('请输入诊断内容')" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="$emit('update:modelValue', false)">{{ t('取消') }}</el-button>
      <el-button type="primary" :loading="saving" @click="save">{{ t('保存') }}</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { t } from '@/i18n'
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import api from '@/api/client'
import { formatDateTime } from '@/utils/format'

const props = defineProps({ modelValue: Boolean, patientId: { type: Number, required: true }, record: Object })
const emit = defineEmits(['update:modelValue', 'saved'])
const formRef = ref()
const saving = ref(false)
const form = reactive({ diagnosisTime: '', diagnosis: '' })
const rules = {
  diagnosisTime: [{ required: true, message: t('请选择诊断时间'), trigger: 'change' }],
  diagnosis: [{ required: true, message: t('请输入诊断内容'), trigger: 'blur' }],
}

function reset() {
  form.diagnosisTime = props.record?.diagnosis_time ? formatDateTime(props.record.diagnosis_time) : formatDateTime(new Date())
  form.diagnosis = props.record?.diagnosis_text || ''
}

async function save() {
  await formRef.value.validate()
  const payload = { patientId: props.patientId, diagnosisTime: form.diagnosisTime, diagnosis: form.diagnosis.trim() }
  saving.value = true
  try {
    if (props.record?.id) await api.put(`/diagnosis-records/${props.record.id}`, payload)
    else await api.post('/diagnosis-records', payload)
    ElMessage.success(t('诊断记录已保存'))
    emit('update:modelValue', false)
    emit('saved')
  } finally {
    saving.value = false
  }
}

watch(() => props.modelValue, (value) => { if (value) reset() })
</script>
