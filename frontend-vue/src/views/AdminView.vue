<template>
  <div class="page-bg">
    <div class="page-header"><div><h1 class="page-title">{{ t('系统管理') }}</h1></div></div>
    <div class="panel"><el-tabs v-model="active" class="admin-tabs">
      <el-tab-pane :label="t('用户管理')" name="users">
        <div class="tab-toolbar"><el-button type="primary" @click="openUser()"><el-icon><Plus/></el-icon>{{ t('新增用户') }}</el-button><el-button @click="loadUsers">{{ t('刷新') }}</el-button></div>
        <el-table :data="users" stripe><el-table-column prop="username" :label="t('用户名')"/><el-table-column prop="display_name" :label="t('显示名称')"/><el-table-column prop="role" :label="t('角色')" width="110"/><el-table-column :label="t('状态')" width="100"><template #default="s"><el-tag :type="s.row.enabled?'success':'danger'">{{ s.row.enabled?t('启用'):t('停用') }}</el-tag></template></el-table-column><el-table-column :label="t('创建时间')"><template #default="s">{{ formatDateTime(s.row.created_at) }}</template></el-table-column><el-table-column :label="t('操作')" width="190"><template #default="s"><el-button link type="primary" @click="openUser(s.row)">{{ t('编辑') }}</el-button><el-button link @click="resetPassword(s.row)">{{ t('重置密码') }}</el-button></template></el-table-column></el-table>
      </el-tab-pane>
      <el-tab-pane :label="t('模型管理')" name="models">
        <div class="tab-toolbar"><div class="toolbar"><el-button type="primary" :loading="syncing" @click="syncModels">{{ t('同步模型清单') }}</el-button><el-button @click="loadModels">{{ t('刷新') }}</el-button></div></div>
        <el-table :data="models" stripe>
          <el-table-column prop="model_code" :label="t('模型编号')" min-width="220"/>
          <el-table-column prop="model_name" :label="t('名称')" min-width="220"/>
          <el-table-column prop="model_version" :label="t('版本')" width="120"/>
          <el-table-column :label="t('特征数')" width="90"><template #default="s">{{ s.row.featureRequirements?.length || 0 }}</template></el-table-column>
          <el-table-column :label="t('状态')" width="90"><template #default="s"><el-tag :type="s.row.enabled ? 'success' : 'info'">{{ s.row.enabled ? t('启用') : t('停用') }}</el-tag></template></el-table-column>
          <el-table-column :label="t('操作')" width="150"><template #default="s"><el-button link type="primary" @click="openModel(s.row)">{{ t('编辑') }}</el-button><el-button link type="danger" @click="deleteModel(s.row)">{{ t('删除') }}</el-button></template></el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane :label="t('操作日志')" name="logs">
        <div class="toolbar" style="margin-bottom:14px"><el-input v-model="logQuery.username" clearable :placeholder="t('用户名')" style="width:160px"/><el-input v-model="logQuery.action" clearable :placeholder="t('操作类型')" style="width:190px"/><el-date-picker v-model="logDates" type="daterange" value-format="YYYY-MM-DD" :start-placeholder="t('开始日期')" :end-placeholder="t('结束日期')"/><el-button type="primary" @click="searchLogs">{{ t('查询') }}</el-button></div>
        <el-table :data="logPage.items" stripe><el-table-column :label="t('时间')" width="180"><template #default="s">{{ formatDateTime(s.row.created_at) }}</template></el-table-column><el-table-column prop="username" :label="t('用户')" width="120"/><el-table-column prop="action" :label="t('操作')" width="190"/><el-table-column prop="object_type" :label="t('对象类型')" width="130"/><el-table-column prop="object_id" :label="t('对象编号')" width="110"/><el-table-column :label="t('结果')" width="80"><template #default="s"><el-tag :type="s.row.success?'success':'danger'">{{ s.row.success?t('成功'):t('失败') }}</el-tag></template></el-table-column><el-table-column prop="detail" :label="t('说明')" min-width="260" show-overflow-tooltip/></el-table><div style="display:flex;justify-content:flex-end;margin-top:14px"><el-pagination v-model:current-page="logQuery.page" v-model:page-size="logQuery.size" background layout="total, prev, pager, next" :total="logPage.total" @change="loadLogs"/></div>
      </el-tab-pane>

      <el-tab-pane :label="t('系统诊断')" name="diagnostics">
        <div class="tab-toolbar">
          <div class="toolbar"><el-button type="primary" :loading="diagnosing" @click="loadDiagnostics">{{ t('重新扫描') }}</el-button><el-button @click="cleanupSessions">{{ t('清理过期登录记录') }}</el-button><el-button :loading="organizing" @click="organizeStorage">{{ t('整理存储目录') }}</el-button></div>
          
        </div>
        <el-row :gutter="14" class="diagnostic-cards">
          <el-col :span="6"><div class="metric-card"><span>{{ t('平台版本') }}</span><strong>{{ diagnostics.version || '-' }}</strong></div></el-col>
          <el-col :span="6"><div class="metric-card"><span>{{ t('分析服务') }}</span><strong>{{ diagnostics.python?.status || '-' }}</strong></div></el-col>
          <el-col :span="6"><div class="metric-card"><span>{{ t('缺失受管文件') }}</span><strong>{{ (diagnostics.storage?.missingMriCount||0)+(diagnostics.storage?.missingReportCount||0)+(diagnostics.storage?.missingSnapshotFileCount||0) }}</strong></div></el-col>
          <el-col :span="6"><div class="metric-card"><span>{{ t('孤立文件') }}</span><strong>{{ diagnostics.storage?.orphanFileCount || 0 }}</strong></div></el-col>
        </el-row>
        <el-divider content-position="left">{{ t('数据库概况') }}</el-divider>
        <el-descriptions :column="4" border>
          <el-descriptions-item :label="t('用户')">{{ diagnostics.database?.users ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('有效登录记录')">{{ diagnostics.database?.sessions ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('过期登录记录')">{{ diagnostics.database?.expiredSessions ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('患者')">{{ diagnostics.database?.patients ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('表格特征')">{{ diagnostics.database?.clinicalRecords ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('MRI 检查')">{{ diagnostics.database?.mriExams ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('MRI 文件')">{{ diagnostics.database?.mriFiles ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('预测记录')">{{ diagnostics.database?.predictionTasks ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('报告')">{{ diagnostics.database?.reports ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('启用模型')">{{ diagnostics.database?.enabledModels ?? '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('存储根目录')" :span="2">{{ diagnostics.storage?.root || '-' }}</el-descriptions-item>
          <el-descriptions-item :label="t('可用空间')">{{ formatBytes(diagnostics.storage?.usableBytes) }}</el-descriptions-item>
        </el-descriptions>
        <el-divider content-position="left">{{ t('预测记录状态') }}</el-divider>
        <el-table :data="diagnostics.predictionStatuses || []" size="small" border><el-table-column :label="t('状态')"><template #default="s">{{ predictionStatusLabel(s.row.status) }}</template></el-table-column><el-table-column prop="count" :label="t('数量')"/><el-table-column :label="t('最早创建时间')"><template #default="s">{{ formatDateTime(s.row.oldest_created_at) }}</template></el-table-column><el-table-column :label="t('最近创建时间')"><template #default="s">{{ formatDateTime(s.row.newest_created_at) }}</template></el-table-column></el-table>
        <el-divider content-position="left">{{ t('文件异常') }}</el-divider>
        <el-alert v-if="!(diagnostics.storage?.missingMriCount||diagnostics.storage?.missingReportCount||diagnostics.storage?.missingSnapshotFileCount||diagnostics.storage?.orphanFileCount)" :title="t('数据库记录与存储文件一致')" type="success" show-icon :closable="false" style="margin-bottom:14px"/>
        <el-tabs>
          <el-tab-pane :label="t('历史输入文件缺失 ({0})', diagnostics.storage?.missingSnapshotFileCount||0)"><el-table :data="diagnostics.storage?.missingSnapshotFiles || []" size="small" border><el-table-column prop="taskNo" :label="t('预测编号')" min-width="190"/><el-table-column prop="fileRole" :label="t('角色')" width="120"/><el-table-column prop="originalName" :label="t('文件名')" min-width="220"/><el-table-column prop="path" :label="t('路径')" min-width="320" show-overflow-tooltip/><el-table-column prop="error" :label="t('错误')" min-width="220"/></el-table></el-tab-pane>
          <el-tab-pane :label="t('缺失 MRI ({0})', diagnostics.storage?.missingMriCount||0)"><el-table :data="diagnostics.storage?.missingMriFiles || []" size="small" border><el-table-column prop="patientCode" :label="t('患者')" width="120"/><el-table-column prop="examId" :label="t('检查编号')" width="90"/><el-table-column prop="fileRole" :label="t('角色')" width="120"/><el-table-column prop="originalName" :label="t('文件名')" min-width="220"/><el-table-column prop="path" :label="t('路径')" min-width="320" show-overflow-tooltip/></el-table></el-tab-pane>
          <el-tab-pane :label="t('缺失报告 ({0})', diagnostics.storage?.missingReportCount||0)"><el-table :data="diagnostics.storage?.missingReports || []" size="small" border><el-table-column prop="reportNo" :label="t('报告编号')" min-width="180"/><el-table-column prop="taskNo" :label="t('预测编号')" min-width="180"/><el-table-column prop="path" :label="t('路径')" min-width="320" show-overflow-tooltip/></el-table></el-tab-pane>
          <el-tab-pane :label="t('孤立文件 ({0})', diagnostics.storage?.orphanFileCount||0)"><el-table :data="diagnostics.storage?.orphanFiles || []" size="small" border><el-table-column prop="path" :label="t('路径')" min-width="420" show-overflow-tooltip/><el-table-column :label="t('大小')" width="130"><template #default="s">{{ formatBytes(s.row.sizeBytes) }}</template></el-table-column><el-table-column prop="error" :label="t('扫描错误')" min-width="220"/></el-table></el-tab-pane>
        </el-tabs>
      </el-tab-pane>
    </el-tabs></div>

    <el-dialog v-model="userDialog.visible" :title="userDialog.id?t('编辑用户'):t('新增用户')" width="560px"><el-form label-width="95px"><el-form-item :label="t('用户名')"><el-input v-model="userDialog.form.username" :disabled="Boolean(userDialog.id)"/></el-form-item><el-form-item v-if="!userDialog.id" :label="t('初始密码')"><el-input v-model="userDialog.form.password" type="password" show-password/></el-form-item><el-form-item :label="t('显示名称')"><el-input v-model="userDialog.form.displayName"/></el-form-item><el-form-item :label="t('角色')"><el-radio-group v-model="userDialog.form.role"><el-radio value="USER">{{ t('普通用户') }}</el-radio><el-radio value="ADMIN">{{ t('管理员') }}</el-radio></el-radio-group></el-form-item><el-form-item :label="t('启用')"><el-switch v-model="userDialog.form.enabled"/></el-form-item></el-form><template #footer><el-button @click="userDialog.visible=false">{{ t('取消') }}</el-button><el-button type="primary" @click="saveUser">{{ t('保存') }}</el-button></template></el-dialog>
    <el-dialog v-model="modelDialog.visible" :title="t('编辑模型信息')" width="650px">
      <el-form label-width="110px">
        <el-form-item :label="t('模型名称')"><el-input v-model="modelDialog.form.modelName"/></el-form-item>
        <el-form-item :label="t('模型版本')"><el-input v-model="modelDialog.form.modelVersion"/></el-form-item>
        <el-form-item :label="t('模型说明')"><el-input v-model="modelDialog.form.description" type="textarea" :rows="3"/></el-form-item>
        <el-form-item :label="t('启用')"><el-switch v-model="modelDialog.form.enabled"/></el-form-item>
      </el-form>
      <el-divider content-position="left">{{ t('模型输入字段') }}</el-divider>
      <div class="feature-tags"><el-tag v-for="name in modelDialog.features" :key="name" size="small">{{ name }}</el-tag></div>
      <template #footer><el-button @click="modelDialog.visible=false">{{ t('取消') }}</el-button><el-button type="primary" @click="saveModel">{{ t('保存') }}</el-button></template>
    </el-dialog>
  </div>
</template>
<script setup>
import { t } from '@/i18n'
import { onMounted,reactive,ref,watch } from 'vue'
import { ElMessage,ElMessageBox } from 'element-plus'
import api,{apiData} from '@/api/client'
import { formatDateTime, predictionStatusLabel } from '@/utils/format'
const active=ref('users'),users=ref([]),models=ref([]),syncing=ref(false),diagnosing=ref(false),organizing=ref(false),diagnostics=reactive({}),logDates=ref([]),logPage=reactive({items:[],total:0}),logQuery=reactive({username:'',action:'',page:1,size:30})
const userDialog=reactive({visible:false,id:null,form:{}}),modelDialog=reactive({visible:false,id:null,form:{},features:[]})
async function loadUsers(){users.value=apiData(await api.get('/admin/users'))}
function openUser(row=null){userDialog.id=row?.id||null;userDialog.form=row?{username:row.username,displayName:row.display_name,role:row.role,enabled:Boolean(row.enabled)}:{username:'',password:'',displayName:'',role:'USER',enabled:true};userDialog.visible=true}
async function saveUser(){const f=userDialog.form;if(!f.username||!f.displayName||(!userDialog.id&&(!f.password||f.password.length<8||!/[A-Za-z]/.test(f.password)||!/\d/.test(f.password)))){ElMessage.warning(t('请完整填写用户信息，初始密码至少 8 位且包含字母和数字'));return}if(userDialog.id)await api.put(`/admin/users/${userDialog.id}`,f);else await api.post('/admin/users',f);ElMessage.success(t('用户信息已保存'));userDialog.visible=false;loadUsers()}
async function resetPassword(row){const {value}=await ElMessageBox.prompt(t('输入 {0} 的新密码', row.username),t('重置密码'),{inputType:'password',inputValidator:v=>(v?.length>=8&&/[A-Za-z]/.test(v)&&/\d/.test(v))||t('密码至少 8 位且包含字母和数字')});await api.post(`/admin/users/${row.id}/reset-password`,{password:value});ElMessage.success(t('密码已重置'))}
async function loadModels(){models.value=apiData(await api.get('/models',{params:{includeDisabled:true}}))}
async function syncModels(){syncing.value=true;try{await api.post('/models/sync');ElMessage.success(t('模型清单已同步'));loadModels()}finally{syncing.value=false}}
function openModel(row){modelDialog.id=row.id;modelDialog.form={modelName:row.model_name,modelVersion:row.model_version,description:row.description||'',enabled:Boolean(row.enabled)};modelDialog.features=row.featureRequirements||[];modelDialog.visible=true}
async function saveModel(){await api.put(`/models/${modelDialog.id}`,modelDialog.form);ElMessage.success(t('模型信息已保存'));modelDialog.visible=false;loadModels()}
async function deleteModel(row){
  await ElMessageBox.confirm(t('删除模型“{0}”的管理记录？模型文件仍存在时，下次同步会重新发现该模型。', row.model_name),t('删除模型'),{type:'warning',confirmButtonText:t('删除')})
  await api.delete(`/models/${row.id}`)
  ElMessage.success(t('模型已删除'))
  await loadModels()
}

async function loadDiagnostics(){diagnosing.value=true;try{Object.assign(diagnostics,apiData(await api.get('/admin/diagnostics')))}finally{diagnosing.value=false}}
async function cleanupSessions(){const result=apiData(await api.post('/admin/diagnostics/cleanup-sessions'));ElMessage.success(t('已清理 {0} 个过期登录记录', result.deleted||0));loadDiagnostics()}
async function organizeStorage(){
  await ElMessageBox.confirm(t('将平台已管理的 MRI 和报告文件整理到可读目录。整理期间不能有正在运行的预测。是否继续？'),t('整理存储目录'),{type:'warning',confirmButtonText:t('开始整理')})
  organizing.value=true
  try{
    const result=apiData(await api.post('/admin/diagnostics/organize-storage'))
    ElMessage.success(t('整理完成：MRI {0} 个，报告 {1} 个', result.mriFilesMoved||0, result.reportsMoved||0))
    await loadDiagnostics()
  }finally{organizing.value=false}
}
function formatBytes(value){const bytes=Number(value);if(!Number.isFinite(bytes)||bytes<0)return '-';if(bytes<1024)return `${bytes} B`;const units=['KB','MB','GB','TB'];let size=bytes,index=-1;do{size/=1024;index++}while(size>=1024&&index<units.length-1);return `${size.toFixed(2)} ${units[index]}`}
async function loadLogs(){const params={...logQuery};if(logDates.value?.length){params.startDate=logDates.value[0];params.endDate=logDates.value[1]}Object.assign(logPage,apiData(await api.get('/admin/audit-logs',{params})))}
function searchLogs(){logQuery.page=1;loadLogs()}
watch(active,value=>{if(value==='users')loadUsers();if(value==='models')loadModels();if(value==='logs')loadLogs();if(value==='diagnostics')loadDiagnostics()})
onMounted(()=>{loadUsers();loadModels()})
</script>
<style scoped>.admin-tabs{padding:0 18px 18px}.tab-toolbar{display:flex;align-items:center;justify-content:space-between;margin:4px 0 14px}.feature-tags{display:flex;gap:6px;flex-wrap:wrap;max-height:170px;overflow:auto}.diagnostic-cards{margin-bottom:16px}.diagnostic-cards .metric-card{min-height:100px}</style>
