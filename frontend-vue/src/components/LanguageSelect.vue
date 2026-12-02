<template>
  <select :value="language" :aria-label="t('界面语言')" class="language-select" @change="setLanguage($event.target.value)">
    <option value="en">English</option>
    <option value="zh-CN">简体中文</option>
  </select>
</template>

<script setup>
import { language, setLanguage, t } from '@/i18n'
</script>

<style scoped>
.language-select {
  flex: 0 0 auto;
  min-width: 115px;
  height: 30px;
  padding: 0 8px;
  color: #10263f;
  background: #fff;
  border: 1px solid #d0d8e2;
  border-radius: 6px;
  font: inherit;
  font-size: 13px;
}
</style>

