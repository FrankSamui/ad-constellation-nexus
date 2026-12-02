<template>
  <el-dialog :model-value="modelValue" :title="record?.id ? t('编辑表格特征') : t('新增表格特征')" width="760px" destroy-on-close @close="$emit('update:modelValue', false)">
    <el-form ref="formRef" :model="form" :rules="rules" label-width="100px">
      <div class="form-grid">
        <el-form-item :label="t('记录日期')" prop="recordDate"><el-date-picker v-model="form.recordDate" type="date" value-format="YYYY-MM-DD" /></el-form-item>
        <el-form-item :label="t('数据来源')"><el-input v-model="form.source" /></el-form-item>
        <el-form-item :label="t('备注')" class="full-span"><el-input v-model="form.notes" type="textarea" :rows="2" /></el-form-item>
      </div>
      <div class="feature-header"><strong>{{ t('表格特征') }}</strong><el-button size="small" @click="addFeature"><el-icon><Plus /></el-icon>{{ t('添加字段') }}</el-button></div>
      <el-table :data="featureRows" size="small" border>
        <el-table-column :label="t('字段名')" min-width="220"><template #default="scope"><el-input v-model="scope.row.name" :placeholder="t('例如 MMSE')" /></template></el-table-column>
        <el-table-column :label="t('数值或文本')" min-width="240"><template #default="scope"><el-input v-model="scope.row.value" /></template></el-table-column>
        <el-table-column :label="t('操作')" width="80"><template #default="scope"><el-button link type="danger" @click="featureRows.splice(scope.$index,1)">{{ t('删除') }}</el-button></template></el-table-column>
      </el-table>
    </el-form>
    <template #footer><el-button @click="$emit('update:modelValue', false)">{{ t('取消') }}</el-button><el-button type="primary" :loading="saving" @click="save">{{ t('保存') }}</el-button></template>
  </el-dialog>
</template>
<script setup>
import { t } from '@/i18n'
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import api from '@/api/client'
import { formatDate } from '@/utils/format'
const props=defineProps({modelValue:Boolean,patientId:{type:Number,required:true},record:Object})
const emit=defineEmits(['update:modelValue','saved'])
const formRef=ref(),saving=ref(false),featureRows=reactive([])
const form=reactive({recordDate:'',source:'',notes:''})
const rules={recordDate:[{required:true,get message(){return t('请选择记录日期')}}]}
function reset(){form.recordDate=props.record?.record_date?formatDate(props.record.record_date):'';form.source=props.record?.source||'';form.notes=props.record?.notes||'';featureRows.splice(0);const features=props.record?.features||{};Object.entries(features).forEach(([name,value])=>featureRows.push({name,value:String(value??'')}));if(!featureRows.length)addFeature()}
function addFeature(){featureRows.push({name:'',value:''})}
async function save(){await formRef.value.validate();const features={};for(const row of featureRows){const name=row.name.trim();if(!name||String(row.value).trim()==='')continue;const numeric=Number(row.value);features[name]=Number.isFinite(numeric)?numeric:String(row.value).trim()}const payload={patientId:props.patientId,recordDate:form.recordDate,source:form.source,notes:form.notes,features};saving.value=true;try{if(props.record?.id)await api.put(`/clinical-records/${props.record.id}`,payload);else await api.post('/clinical-records',payload);ElMessage.success(t('表格特征已保存'));emit('update:modelValue',false);emit('saved')}finally{saving.value=false}}
watch(()=>props.modelValue,(value)=>{if(value)reset()})
</script>
<style scoped>.feature-header{display:flex;align-items:center;justify-content:space-between;margin:8px 0 10px}</style>
