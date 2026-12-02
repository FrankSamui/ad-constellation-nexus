<template>
  <div>
    <div class="page-header"><div class="toolbar"><el-button circle @click="$router.back()"><el-icon><ArrowLeft/></el-icon></el-button><div><h1 class="page-title">{{ t('新建预测') }}</h1></div></div></div>
    <div class="prediction-layout">
      <div class="panel"><div class="panel-body">
        <el-steps :active="step" finish-status="success" align-center><el-step :title="t('选择数据')"/><el-step :title="t('匹配特征')"/><el-step :title="t('确认提交')"/></el-steps>
        <el-form label-width="110px" style="margin-top:28px">
          <el-form-item :label="t('MRI 检查')"><el-select v-model="form.mriExamId" :placeholder="t('选择可用 MRI')" style="width:100%" @change="prepare"><el-option v-for="item in mriExams" :key="item.id" :disabled="item.status!=='READY'" :label="`${formatDate(item.exam_date)} · ${mriStatusLabel(item.status)}`" :value="item.id"/></el-select></el-form-item>
          <el-form-item :label="t('预测模型')"><el-select v-model="form.modelId" :placeholder="t('选择模型')" style="width:100%" @change="prepare"><el-option v-for="item in models" :key="item.id" :label="`${item.model_name} · ${item.model_version}`" :value="item.id"/></el-select></el-form-item>
          <el-form-item :label="t('解释精度')"><el-radio-group v-model="form.analysisPrecision"><el-radio-button value="LOW">{{ t('快速') }}</el-radio-button><el-radio-button value="MEDIUM">{{ t('标准') }}</el-radio-button><el-radio-button value="HIGH">{{ t('精细') }}</el-radio-button></el-radio-group></el-form-item>
        </el-form>
        <template v-if="prepared">
          <el-divider content-position="left">{{ t('表格特征匹配') }}</el-divider>
          <el-alert v-if="!prepared.matched" :title="t('MRI 日期前后 30 天内没有表格特征，将使用患者基础信息并手工补充其余字段。')" type="warning" :closable="false"/>
          <el-radio-group v-else v-model="form.clinicalRecordId" @change="prepare" class="record-options"><el-radio border v-for="record in prepared.candidates" :key="record.id" :value="record.id">{{ t('{0} · 相差 {1} 天 · 第 {2} 条', formatDate(record.record_date), record.dayDifference, record.sequence_no) }}</el-radio></el-radio-group>
          <el-divider content-position="left">{{ t('模型输入特征') }}</el-divider>
          <el-table :data="featureRows" border size="small">
            <el-table-column prop="name" :label="t('字段')" min-width="180"/><el-table-column :label="t('值')" min-width="180"><template #default="scope"><el-input-number v-model="scope.row.value" :controls="false" style="width:100%" @change="scope.row.source='MANUAL'"/></template></el-table-column><el-table-column prop="source" :label="t('来源')" width="170"><template #default="scope"><el-tag :type="sourceType(scope.row.source)" size="small">{{ sourceLabel(scope.row.source) }}</el-tag></template></el-table-column><el-table-column :label="t('状态')" width="100"><template #default="scope"><el-tag :type="scope.row.value===null||scope.row.value===undefined?'danger':'success'" size="small">{{ scope.row.value===null||scope.row.value===undefined?t('缺失'):t('完整') }}</el-tag></template></el-table-column>
          </el-table>
          <el-checkbox v-if="!form.clinicalRecordId" v-model="form.saveManualAsClinicalRecord" style="margin-top:14px">{{ t('将本次手工输入另存为 MRI 当日表格特征') }}</el-checkbox>
          <el-divider content-position="left">{{ t('输入确认') }}</el-divider>
          <el-descriptions :column="2" border><el-descriptions-item :label="t('MRI 日期')">{{ formatDate(prepared.mriExam.exam_date) }}</el-descriptions-item><el-descriptions-item :label="t('MRI 状态')">{{ mriStatusLabel(prepared.mriExam.status) }}</el-descriptions-item><el-descriptions-item :label="t('表格特征')">{{ selectedRecord ? formatDate(selectedRecord.record_date) : t('无') }}</el-descriptions-item><el-descriptions-item :label="t('日期差')">{{ prepared.dayDifference ?? '-' }} {{ t('天') }}</el-descriptions-item><el-descriptions-item :label="t('模型')">{{ prepared.model.model_name }}</el-descriptions-item><el-descriptions-item :label="t('版本')">{{ prepared.model.model_version }}</el-descriptions-item></el-descriptions>
          <div class="submit-row"><el-button type="primary" size="large" :loading="submitting" :disabled="missingCount>0" @click="submit">{{ t('开始预测') }}</el-button><span :class="missingCount?'missing-text':'ready-text'">{{ missingCount ? t('仍有 {0} 个特征缺失', missingCount) : t('输入完整，可以提交') }}</span></div>
        </template>
      </div></div>
      <div class="panel side-summary"><div class="panel-body"><h3>{{ t('业务规则') }}</h3><ol><li>{{ t('表格特征日期与 MRI 日期相差不超过 30 天。') }}</li><li>{{ t('可匹配 MRI 日期之前或之后的表格特征。') }}</li><li>{{ t('优先使用绝对日期差最小的记录，同日多条记录必须选择。') }}</li><li>{{ t('手工补充的数值将用于本次预测。') }}</li></ol><el-alert :title="t('预测结果用于科研和辅助分析，不构成临床诊断。')" type="info" :closable="false"/></div></div>
    </div>
  </div>
</template>
<script setup>
import { t } from '@/i18n'
import { computed,onMounted,reactive,ref } from 'vue'
import { useRoute,useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import api,{apiData} from '@/api/client'
import { formatDate, mriStatusLabel, patientDisplayName } from '@/utils/format'
const route=useRoute(),router=useRouter(),patientId=Number(route.params.patientId),patient=reactive({}),mriExams=ref([]),models=ref([]),prepared=ref(null),featureRows=ref([]),submitting=ref(false),step=ref(0)
const form=reactive({mriExamId:null,modelId:null,clinicalRecordId:null,saveManualAsClinicalRecord:false,analysisPrecision:'MEDIUM'})
const selectedRecord=computed(()=>prepared.value?.candidates?.find(item=>item.id===form.clinicalRecordId))
const missingCount=computed(()=>featureRows.value.filter(item=>item.value===null||item.value===undefined||!Number.isFinite(Number(item.value))).length)
async function load(){const [p,mri,modelList]=await Promise.all([api.get(`/patients/${patientId}`),api.get('/mri',{params:{patientId}}),api.get('/models')]);Object.assign(patient,apiData(p));mriExams.value=apiData(mri);models.value=apiData(modelList)}
async function prepare(){if(!form.mriExamId||!form.modelId)return;const params={patientId,mriExamId:form.mriExamId,modelId:form.modelId};if(form.clinicalRecordId)params.clinicalRecordId=form.clinicalRecordId;const result=apiData(await api.get('/predictions/prepare',{params}));prepared.value=result;if(result.multiple&&!form.clinicalRecordId){featureRows.value=[];step.value=1;return}if(result.selectedClinicalRecord)form.clinicalRecordId=result.selectedClinicalRecord.id;featureRows.value=result.requiredFeatures.map(name=>({name,value:result.resolvedFeatures[name]??null,source:result.featureSources[name]||'MISSING'}));step.value=2}
async function submit(){if(missingCount.value){ElMessage.warning(t('请补充全部缺失特征'));return}const manualFeatures={};for(const item of featureRows.value){if(item.source==='MANUAL'||!Object.prototype.hasOwnProperty.call(prepared.value.resolvedFeatures,item.name)||Number(prepared.value.resolvedFeatures[item.name])!==Number(item.value))manualFeatures[item.name]=Number(item.value)}submitting.value=true;try{const task=apiData(await api.post('/predictions',{patientId,mriExamId:form.mriExamId,modelId:form.modelId,clinicalRecordId:form.clinicalRecordId,manualFeatures,saveManualAsClinicalRecord:form.saveManualAsClinicalRecord,analysisPrecision:form.analysisPrecision}));ElMessage.success(t('预测已开始'));router.push(`/predictions/${task.id}`)}finally{submitting.value=false}}
function sourceType(source){return {CLINICAL_RECORD:'success',PATIENT:'info',MANUAL:'warning',MISSING:'danger'}[source]||'info'}
function sourceLabel(source){return {CLINICAL_RECORD:t('表格特征'),PATIENT:t('患者信息'),MANUAL:t('手工补充'),MISSING:t('缺失')}[source]||source}
onMounted(load)
</script>
<style scoped>.prediction-layout{display:grid;grid-template-columns:minmax(700px,1fr) 330px;gap:16px}.record-options{display:flex;flex-wrap:wrap;gap:8px}.record-options .el-radio{margin:0}.side-summary ol{padding-left:20px;color:#52667a;line-height:1.85}.submit-row{display:flex;align-items:center;gap:14px;margin-top:20px}.missing-text{color:#d34f4f}.ready-text{color:#329063}
</style>
