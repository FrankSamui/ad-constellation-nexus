<template>
  <el-container class="app-shell">
    <el-aside :width="collapsed ? '72px' : '280px'" class="app-sidebar">
      <div class="brand" :class="{ collapsed }">
        <img class="brand-mark" src="/images/logo.png" alt="AD Constellation Nexus" />
        <div v-if="!collapsed" class="brand-copy">
          <strong>AD Constellation Nexus</strong>
          <span>v{{ version }}</span>
        </div>
      </div>
      <el-menu :default-active="route.path" router class="nav-menu" :collapse="collapsed">
        <el-menu-item index="/dashboard"><el-icon><DataAnalysis /></el-icon><template #title>{{ t('首页') }}</template></el-menu-item>
        <el-menu-item index="/patients"><el-icon><User /></el-icon><template #title>{{ t('患者管理') }}</template></el-menu-item>
        <el-menu-item index="/predictions"><el-icon><Cpu /></el-icon><template #title>{{ t('预测记录') }}</template></el-menu-item>
        <el-menu-item index="/reports"><el-icon><Document /></el-icon><template #title>{{ t('报告管理') }}</template></el-menu-item>
        <el-menu-item v-if="auth.isAdmin" index="/admin"><el-icon><Setting /></el-icon><template #title>{{ t('系统管理') }}</template></el-menu-item>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="app-header">
        <el-button text circle @click="collapsed = !collapsed"><el-icon><Fold v-if="!collapsed" /><Expand v-else /></el-icon></el-button>
        <div class="header-title">{{ t('阿尔茨海默病患者数据管理与智能预测平台') }}</div>
        <LanguageSelect />
        <el-dropdown @command="onCommand">
          <span class="user-entry"><el-avatar :size="30">{{ initials }}</el-avatar>{{ auth.user?.displayName }}<el-icon><ArrowDown /></el-icon></span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="password">{{ t('修改密码') }}</el-dropdown-item>
              <el-dropdown-item divided command="logout">{{ t('退出登录') }}</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </el-header>
      <el-main class="app-main"><router-view /></el-main>
      <footer class="app-footer">
        <img src="/images/footerBanner.png" alt="" role="presentation" class="footer-banner" />
      </footer>
    </el-container>
  </el-container>

  <el-dialog v-model="passwordDialog.visible" :title="t('修改密码')" width="460px" destroy-on-close>
    <el-form label-width="120px">
      <el-form-item :label="t('当前密码')"><el-input v-model="passwordDialog.currentPassword" type="password" show-password autocomplete="current-password" /></el-form-item>
      <el-form-item :label="t('新密码')"><el-input v-model="passwordDialog.newPassword" type="password" show-password autocomplete="new-password" /></el-form-item>
      <el-form-item :label="t('确认密码')"><el-input v-model="passwordDialog.confirmPassword" type="password" show-password autocomplete="new-password" /></el-form-item>
    </el-form>
    <el-alert :title="t('密码至少 8 位，必须同时包含字母和数字。修改后其他设备需要重新登录。')" type="info" :closable="false" />
    <template #footer>
      <el-button @click="passwordDialog.visible=false">{{ t('取消') }}</el-button>
      <el-button type="primary" :loading="passwordDialog.submitting" @click="submitPassword">{{ t('保存') }}</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { t } from '@/i18n'
import LanguageSelect from '@/components/LanguageSelect.vue'
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import pkg from '../../package.json'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const collapsed = ref(false)
const version = pkg.version
const passwordDialog = reactive({ visible: false, currentPassword: '', newPassword: '', confirmPassword: '', submitting: false })
const initials = computed(() => (auth.user?.displayName || auth.user?.username || 'U').slice(0, 1).toUpperCase())

async function onCommand(command) {
  if (command === 'password') {
    Object.assign(passwordDialog, { visible: true, currentPassword: '', newPassword: '', confirmPassword: '', submitting: false })
    return
  }
  if (command === 'logout') {
    await auth.logout()
    router.push('/login')
  }
}

async function submitPassword() {
  if (!passwordDialog.currentPassword || !passwordDialog.newPassword) {
    ElMessage.warning(t('请填写当前密码和新密码'))
    return
  }
  if (passwordDialog.newPassword !== passwordDialog.confirmPassword) {
    ElMessage.warning(t('两次输入的新密码不一致'))
    return
  }
  passwordDialog.submitting = true
  try {
    await auth.changePassword(passwordDialog.currentPassword, passwordDialog.newPassword)
    ElMessage.success(t('密码已修改，其他设备需要重新登录'))
    passwordDialog.visible = false
  } finally {
    passwordDialog.submitting = false
  }
}
</script>

<style scoped>
.brand-mark {
  width: 42px;
  height: 42px;
  border-radius: 12px;
  object-fit: cover;
  flex: none;
}
.collapsed .brand-mark {
  width: 36px;
  height: 36px;
}
.app-header {
  background-image: url('/images/topBanner.png');
  background-size: cover;
  background-position: center;
  color: #ffffff;
}
.app-header .header-title {
  color: #ffffff;
  text-shadow: 0 1px 3px rgba(0, 0, 0, 0.4);
}
.app-header .user-entry {
  color: #ffffff;
  text-shadow: 0 1px 3px rgba(0, 0, 0, 0.4);
}
.app-footer {
  height: 40px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: #f8fafc;
  border-top: 1px solid #e2e8f0;
  position: relative;
  z-index: 10;
}
.footer-banner {
  height: 100%;
  width: 100%;
  object-fit: cover;
  object-position: center;
}
</style>
