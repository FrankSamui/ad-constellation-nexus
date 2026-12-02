<template>
  <div class="page-bg">
    <div class="page-header">
      <div>
        <h1 class="page-title">{{ t('患者管理') }}</h1>
        
      </div>
      <el-button type="primary" @click="openCreate">
        <el-icon><Plus /></el-icon>{{ t('新增患者') }}
      </el-button>
    </div>

    <div class="panel">
      <div class="panel-body">
        <div class="toolbar query-bar">
          <el-input
            v-model="query.keyword"
            clearable
            :placeholder="t('搜索患者编号或姓名')"
            style="width: 280px"
            @keyup.enter="search"
          />
          <el-select v-model="query.sex" clearable :placeholder="t('性别')" style="width: 130px">
            <el-option :label="t('男')" value="男" />
            <el-option :label="t('女')" value="女" />
          </el-select>
          <el-button type="primary" @click="search">{{ t('查询') }}</el-button>
          <el-button @click="reset">{{ t('重置') }}</el-button>
        </div>

        <el-table v-loading="loading" :data="page.items" stripe>
          <el-table-column prop="patient_code" :label="t('患者编号')" min-width="150" />
          <el-table-column prop="patient_name" :label="t('姓名')" min-width="120">
            <template #default="scope">{{ scope.row.patient_name || '-' }}</template>
          </el-table-column>
          <el-table-column prop="sex" :label="t('性别')" width="80">
            <template #default="scope">{{ formatSex(scope.row.sex) }}</template>
          </el-table-column>
          <el-table-column prop="birth_date" :label="t('出生日期')" width="125">
            <template #default="scope">{{ formatDate(scope.row.birth_date) }}</template>
          </el-table-column>
          <el-table-column prop="table_feature_count" :label="t('表格特征')" width="105" />
          <el-table-column prop="diagnosis_count" :label="t('诊断记录')" width="105" />
          <el-table-column prop="mri_count" :label="t('图像')" width="80" />
          <el-table-column prop="prediction_count" :label="t('预测')" width="80" />
          <el-table-column :label="t('更新时间')" min-width="170">
            <template #default="scope">{{ formatDateTime(scope.row.updated_at) }}</template>
          </el-table-column>
          <el-table-column :label="t('操作')" width="190" fixed="right">
            <template #default="scope">
              <el-button link type="primary" @click="$router.push(`/patients/${scope.row.id}`)">{{ t('详情') }}</el-button>
              <el-button link @click="openEdit(scope.row)">{{ t('编辑') }}</el-button>
              <el-button v-if="auth.isAdmin" link type="danger" @click="remove(scope.row)">{{ t('删除') }}</el-button>
            </template>
          </el-table-column>
        </el-table>

        <div class="pagination-row">
          <el-pagination
            v-model:current-page="query.page"
            v-model:page-size="query.size"
            background
            layout="total, sizes, prev, pager, next"
            :total="page.total"
            :page-sizes="[10, 20, 50, 100]"
            @change="load"
          />
        </div>
      </div>
    </div>

    <el-dialog v-model="dialog.visible" :title="dialog.id ? t('编辑患者') : t('新增患者')" width="620px" destroy-on-close>
      <el-form ref="formRef" :model="dialog.form" :rules="rules" label-width="100px">
        <el-form-item :label="t('患者编号')" prop="patientCode">
          <el-input v-model="dialog.form.patientCode" maxlength="100" />
        </el-form-item>
        <el-form-item :label="t('姓名')">
          <el-input v-model="dialog.form.patientName" maxlength="100" />
        </el-form-item>
        <el-form-item :label="t('性别')">
          <el-select v-model="dialog.form.sex" clearable style="width: 100%">
            <el-option :label="t('男')" value="男" />
            <el-option :label="t('女')" value="女" />
          </el-select>
        </el-form-item>
        <el-form-item :label="t('出生日期')">
          <el-date-picker v-model="dialog.form.birthDate" type="date" value-format="YYYY-MM-DD" style="width: 100%" />
        </el-form-item>
        <el-form-item :label="t('备注')">
          <el-input v-model="dialog.form.notes" type="textarea" :rows="4" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialog.visible = false">{{ t('取消') }}</el-button>
        <el-button type="primary" :loading="dialog.saving" @click="save">{{ t('保存') }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { t } from '@/i18n'
import { formatSex } from '@/utils/format'
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api, { apiData } from '@/api/client'
import { useAuthStore } from '@/stores/auth'
import { formatDate, formatDateTime } from '@/utils/format'

const auth = useAuthStore()
const loading = ref(false)
const formRef = ref()
const query = reactive({ keyword: '', sex: '', page: 1, size: 20 })
const page = reactive({ items: [], total: 0 })
const emptyForm = () => ({ patientCode: '', patientName: '', sex: '', birthDate: null, notes: '' })
const dialog = reactive({ visible: false, id: null, saving: false, form: emptyForm() })
const rules = { patientCode: [{ required: true, get message() { return t('请输入患者编号') }, trigger: 'blur' }] }

async function load() {
  loading.value = true
  try {
    Object.assign(page, apiData(await api.get('/patients', { params: query })))
  } finally {
    loading.value = false
  }
}

function search() {
  query.page = 1
  load()
}

function reset() {
  Object.assign(query, { keyword: '', sex: '', page: 1, size: 20 })
  load()
}

function openCreate() {
  dialog.id = null
  dialog.form = emptyForm()
  dialog.visible = true
}

function openEdit(row) {
  dialog.id = row.id
  dialog.form = {
    patientCode: row.patient_code,
    patientName: row.patient_name || '',
    sex: row.sex || '',
    birthDate: row.birth_date ? formatDate(row.birth_date) : null,
    notes: row.notes || '',
  }
  dialog.visible = true
}

async function save() {
  await formRef.value.validate()
  dialog.saving = true
  try {
    if (dialog.id) await api.put(`/patients/${dialog.id}`, dialog.form)
    else await api.post('/patients', dialog.form)
    ElMessage.success(t('患者信息已保存'))
    dialog.visible = false
    await load()
  } finally {
    dialog.saving = false
  }
}

async function remove(row) {
  const impact = apiData(await api.get(`/patients/${row.id}/delete-impact`))
  await ElMessageBox.confirm(
    t('将删除 {0} 条表格特征、{1} 条诊断记录、{2} 条图像、{3} 条预测和 {4} 份报告。', impact.tableFeatures, impact.diagnosisRecords, impact.mriExams, impact.predictions, impact.reports),
    t('确认删除'),
    { type: 'warning', confirmButtonText: t('删除') },
  )
  await api.delete(`/patients/${row.id}`, {
    params: { confirmed: impact.predictions > 0 || impact.reports > 0 },
  })
  ElMessage.success(t('患者已删除'))
  await load()
}

onMounted(load)
</script>

<style scoped>
.query-bar { margin-bottom: 16px; }
.pagination-row { display: flex; justify-content: flex-end; margin-top: 16px; }
</style>
