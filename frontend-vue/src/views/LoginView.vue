<template>
  <div class="login-page">
    <!-- 左侧登录区 -->
    <div class="login-panel">
      <div class="login-container">
        <div class="login-header">
          <div class="login-language"><LanguageSelect /></div>
          <h2 class="login-title">{{ t('欢迎登录') }}</h2>
          <p class="login-desc">{{ t('请输入您的账号信息以继续') }}</p>
        </div>

        <el-form
          ref="formRef"
          :model="form"
          :rules="rules"
          label-position="top"
          @keyup.enter="submit"
          class="login-form"
        >
          <el-form-item :label="t('用户名')" prop="username">
            <el-input
              v-model="form.username"
              size="large"
              autocomplete="username"
              :placeholder="t('请输入用户名')"
            />
          </el-form-item>
          <el-form-item :label="t('密码')" prop="password">
            <el-input
              v-model="form.password"
              size="large"
              type="password"
              show-password
              autocomplete="current-password"
              :placeholder="t('请输入密码')"
            />
          </el-form-item>
          <el-button
            type="primary"
            size="large"
            class="login-button"
            :loading="loading"
            @click="submit"
          >
            {{ t('登录') }}
          </el-button>
        </el-form>

        <div class="login-footer">
          <div class="footer-line"></div>
          <span class="footer-text">AD Constellation Nexus · v{{ pkg.version }}</span>
        </div>
      </div>
    </div>

    <!-- 右侧品牌区 -->
    <div class="login-visual">
      <div class="visual-content">
        <div class="brand-section">
          <h1 class="brand-title">AD Constellation Nexus</h1>
          <div class="brand-divider"></div>
          <p class="brand-subtitle">{{ t('阿尔茨海默病患者数据管理与智能预测平台') }}</p>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { t } from '@/i18n'
import LanguageSelect from '@/components/LanguageSelect.vue'
import { computed, reactive, ref } from 'vue'
import pkg from '../../package.json'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const router = useRouter()
const auth = useAuthStore()
const formRef = ref()
const loading = ref(false)
const form = reactive({ username: '', password: '' })
const rules = computed(() => ({ username: [{ required: true, message: t('请输入用户名') }], password: [{ required: true, message: t('请输入密码') }] }))
async function submit() {
  await formRef.value.validate()
  loading.value = true
  try { await auth.login(form.username, form.password); router.push('/dashboard') } finally { loading.value = false }
}
</script>

<style scoped>
/* ── 设计令牌 ── */
:root {
  /* 医学中性色系统 */
  --med-bg-canvas: #f4f7f8;
  --med-bg-surface: #ffffff;
  --med-bg-subtle: #edf2f3;
  
  --med-text-primary: #172126;
  --med-text-secondary: rgba(23, 33, 38, 0.68);
  --med-text-tertiary: rgba(23, 33, 38, 0.46);
  
  --med-border-subtle: rgba(23, 33, 38, 0.08);
  --med-border-default: rgba(23, 33, 38, 0.14);
  
  /* 品牌色 */
  --med-brand: #147d8a;
  --med-brand-hover: #106c77;
  --med-brand-soft: rgba(20, 125, 138, 0.10);
  
  /* 间距系统 */
  --space-1: 4px;
  --space-2: 8px;
  --space-3: 12px;
  --space-4: 16px;
  --space-5: 24px;
  --space-6: 32px;
  --space-7: 48px;
  --space-8: 64px;
  
  /* 圆角系统 */
  --radius-sm: 8px;
  --radius-md: 10px;
  --radius-lg: 14px;
  --radius-xl: 16px;
}

/* ── 页面整体 ── */
.login-page {
  height: 100%;
  min-height: 720px;
  display: grid;
  grid-template-columns: 1fr 1.15fr;
  background-image: url('/images/uploadIllustration.png');
  background-size: cover;
  background-position: center;
}

/* ── 左侧登录区 ── */
.login-panel {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-8) 56px;
  overflow: hidden;
}

.login-container {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 360px;
}

/* ── 头部 ── */
.login-language { margin-bottom: 16px; }

.login-header {
  margin-bottom: 40px;
}

.login-title {
  margin: 0 0 var(--space-2);
  font-size: 24px;
  font-weight: 600;
  color: #ffffff;
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.login-desc {
  margin: 0;
  font-size: 14px;
  color: rgba(255, 255, 255, 0.75);
  line-height: 1.5;
}

/* ── 表单 ── */
.login-form {
  margin-bottom: 36px;
}

.login-form :deep(.el-form-item) {
  margin-bottom: 20px;
}

.login-form :deep(.el-form-item__label) {
  font-size: 13px;
  font-weight: 500;
  color: rgba(255, 255, 255, 0.85);
  padding-bottom: 6px;
}

.login-form :deep(.el-input__wrapper) {
  border-radius: var(--radius-md);
  box-shadow: 0 0 0 1px rgba(255, 255, 255, 0.25);
  background: rgba(255, 255, 255, 0.12);
  transition: all 180ms cubic-bezier(0.2, 0, 0, 1);
}

.login-form :deep(.el-input__wrapper:hover) {
  box-shadow: 0 0 0 1px rgba(255, 255, 255, 0.4);
}

.login-form :deep(.el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1.5px var(--med-brand);
}

.login-form :deep(.el-input__inner) {
  color: #ffffff;
}

.login-form :deep(.el-input__inner::placeholder) {
  color: rgba(255, 255, 255, 0.5);
}

.login-button {
  width: 100%;
  height: 44px;
  font-size: 14px;
  font-weight: 500;
  margin-top: var(--space-2);
  border-radius: var(--radius-md);
  letter-spacing: 0.01em;
  background: var(--med-brand);
  border-color: var(--med-brand);
  transition: all 180ms ease;
}

.login-button:hover {
  background: var(--med-brand-hover);
  border-color: var(--med-brand-hover);
}

/* ── 底部 ── */
.login-footer {
  text-align: center;
}

.footer-line {
  width: 28px;
  height: 1px;
  background: var(--med-border-subtle);
  margin: 0 auto var(--space-4);
}

.footer-text {
  font-size: 12px;
  color: var(--med-text-tertiary);
  letter-spacing: 0.02em;
}

/* ── 右侧品牌区 ── */
.login-visual {
  position: relative;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
}

.visual-content {
  position: relative;
  z-index: 1;
  color: #ffffff;
  padding: var(--space-8) 72px;
  max-width: 900px;
}

.brand-section {
  position: relative;
  margin-bottom: 52px;
  padding: 40px 160px;
  background: rgba(13, 20, 30, 0.75);
  border-radius: var(--radius-lg);
}

.brand-title {
  margin: 0 0 18px;
  font-size: 34px;
  font-weight: 600;
  letter-spacing: -0.03em;
  line-height: 1.15;
  color: #ffffff;
}

.brand-divider {
  width: 216px;
  height: 2px;
  background: rgba(255, 255, 255, 0.4);
  margin-bottom: var(--space-4);
}

.brand-subtitle {
  margin: 0;
  font-size: 14px;
  line-height: 1.7;
  color: #ffffff;
  font-weight: 400;
}
</style>
