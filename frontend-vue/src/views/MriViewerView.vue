<template>
  <el-dialog :model-value="modelValue" :title="t('上传 MRI 检查')" width="760px" destroy-on-close @close="close">
    <div class="upload-hero">
      <img src="/images/uploadIllustration.png" :alt="t('数据上传引导')" class="upload-illustration" />
    </div>

    <el-alert
      :title="t('请选择原始 MRI；同时选中匹配的 GM 图像和形变场时，系统会自动完成配对。')"
      type="info"
      :closable="false"
      style="margin-bottom: 18px"
    />

    <el-form ref="formRef" :model="form" :rules="rules" label-width="110px">
      <el-form-item :label="t('检查日期')" prop="examDate">
        <el-date-picker v-model="form.examDate" type="date" value-format="YYYY-MM-DD" />
      </el-form-item>
      <el-form-item :label="t('原始 MRI')" prop="original">
        <input
          ref="originalInput"
          hidden
          type="file"
          accept=".nii,.nii.gz"
          multiple
          @change="pickOriginalSet"
        />
        <el-button type="primary" plain @click="openOriginalPicker">{{ t('选择原始 MRI') }}</el-button>
        <span class="file-name">{{ form.original?.name || t('未选择') }}</span>
      </el-form-item>
      <el-form-item v-if="autoPickMessage">
        <span class="muted">{{ autoPickMessage }}</span>
      </el-form-item>
      <el-form-item :label="t('GM 图像')" prop="gm">
        <input class="file-input" type="file" accept=".nii,.nii.gz" @change="pick('gm', $event)" />
        <span class="file-name">{{ form.gm?.name || expectedNames.gm || t('未选择') }}</span>
      </el-form-item>
      <el-form-item :label="t('形变场')" prop="deformation">
        <input class="file-input" type="file" accept=".nii,.nii.gz" @change="pick('deformation', $event)" />
        <span class="file-name">{{ form.deformation?.name || expectedNames.deformation || t('未选择') }}</span>
      </el-form-item>
      <el-form-item :label="t('备注')"><el-input v-model="form.notes" type="textarea" :rows="3" /></el-form-item>
    </el-form>

    <div v-if="uploading" class="upload-progress">
      <img src="/images/scanning.png" :alt="t('正在分析')" class="scanning-image" />
      <el-progress :percentage="progress" :status="progress === 100 ? 'success' : ''" />
      <p class="progress-text">{{ t('正在上传和处理影像文件...') }}</p>
    </div>

    <template #footer>
      <el-button :disabled="uploading" @click="close">{{ t('取消') }}</el-button>
      <el-button type="primary" :loading="uploading" @click="submit">{{ t('上传并校验') }}</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { t } from '@/i18n'
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import api from '@/api/client'
import { expectedCompanionNames, identifyMriCompanions, isOriginalMriName } from '@/utils/mriFiles'

const props = defineProps({ modelValue: Boolean, patientId: { type: Number, required: true } })
const emit = defineEmits(['update:modelValue', 'saved'])
const formRef = ref()
const originalInput = ref()
const uploading = ref(false)
const progress = ref(0)
const autoPickMessage = ref('')
const form = reactive({ examDate: '', notes: '', original: null, gm: null, deformation: null })
const expectedNames = computed(() => expectedCompanionNames(form.original?.name))
const rules = {
  examDate: [{ required: true, message: t('请选择检查日期') }],
  original: [{ required: true, message: t('请选择原始 MRI') }],
  gm: [{ required: true, message: t('请选择 GM 图像') }],
  deformation: [{ required: true, message: t('请选择形变场') }],
}

function pick(key, event) {
  form[key] = event.target.files?.[0] || null
  formRef.value?.validateField(key)
}

function openOriginalPicker() {
  if (!originalInput.value) return
  originalInput.value.value = ''
  originalInput.value.click()
}

function pickOriginalSet(event) {
  const selectedFiles = Array.from(event.target.files || [])
  if (!selectedFiles.length) return

  const identified = identifyMriCompanions(selectedFiles)
  if (!identified.original) {
    const firstOriginal = selectedFiles.find(file => isOriginalMriName(file.name))
    if (!firstOriginal) {
      ElMessage.warning(t('请选择原始 MRI，不能选择 mwp1 或 y_ 开头的文件'))
      return
    }
    form.original = firstOriginal
    form.gm = null
    form.deformation = null
    autoPickMessage.value = t('检测到多个原始 MRI，请只选择一个病例。')
    ElMessage.warning(autoPickMessage.value)
    return
  }

  form.original = identified.original
  form.gm = identified.gm
  form.deformation = identified.deformation
  if (identified.examDate && !form.examDate) form.examDate = identified.examDate
  formRef.value?.clearValidate(['original', 'gm', 'deformation'])

  if (identified.gm && identified.deformation) {
    autoPickMessage.value = t('已识别原始 MRI、GM 图像和形变场。')
    ElMessage.success(t('三份影像已自动配对'))
  } else {
    const missing = [!identified.gm ? identified.expected.gm : null, !identified.deformation ? identified.expected.deformation : null]
      .filter(Boolean)
      .join('、')
    autoPickMessage.value = t('未找到 {0}，请手动补充。', missing)
    ElMessage.warning(autoPickMessage.value)
  }
}

function close() {
  if (!uploading.value) emit('update:modelValue', false)
}

function reset() {
  Object.assign(form, { examDate: '', notes: '', original: null, gm: null, deformation: null })
  progress.value = 0
  autoPickMessage.value = ''
}

async function submit() {
  await formRef.value.validate()
  const data = new FormData()
  data.append('original', form.original)
  data.append('gm', form.gm)
  data.append('deformation', form.deformation)
  uploading.value = true
  progress.value = 0
  try {
    await api.post('/mri', data, {
      params: { patientId: props.patientId, examDate: form.examDate, notes: form.notes },
      timeout: 0,
      onUploadProgress: (event) => {
        if (event.total) progress.value = Math.round(event.loaded / event.total * 100)
      },
    })
    ElMessage.success(t('MRI 三文件上传和校验完成'))
    emit('update:modelValue', false)
    emit('saved')
  } finally {
    uploading.value = false
  }
}

watch(() => props.modelValue, (value) => {
  if (value) reset()
})
</script>

<style scoped>
.upload-hero {
  display: flex;
  justify-content: center;
  margin-bottom: 20px;
  padding: 16px;
  background: linear-gradient(135deg, #f0f9ff 0%, #e0f2fe 100%);
  border-radius: 12px;
}
.upload-illustration {
  max-width: 100%;
  max-height: 200px;
  object-fit: contain;
}
.upload-progress {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 24px;
  margin: 20px 0;
  background: linear-gradient(135deg, #f0f9ff 0%, #e0f2fe 100%);
  border-radius: 12px;
}
.scanning-image {
  width: 120px;
  height: 120px;
  object-fit: contain;
  margin-bottom: 16px;
  animation: pulse 2s ease-in-out infinite;
}
@keyframes pulse {
  0%, 100% { opacity: 1; transform: scale(1); }
  50% { opacity: 0.8; transform: scale(1.05); }
}
.progress-text {
  margin: 12px 0 0;
  color: #0369a1;
  font-size: 14px;
  font-weight: 500;
}
.file-input { width: 210px; }
.file-name { margin-left: 10px; color: #52687d; max-width: 420px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>
