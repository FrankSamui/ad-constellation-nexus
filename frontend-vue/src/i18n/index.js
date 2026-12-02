import { computed, ref, watch } from 'vue'
import en from 'element-plus/es/locale/lang/en'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import englishMessages from './en'

const preferenceKey = 'adnc-language'

export const language = ref(localStorage.getItem(preferenceKey) === 'zh-CN' ? 'zh-CN' : 'en')
export const elementLocale = computed(() => language.value === 'zh-CN' ? zhCn : en)

export function setLanguage(value) {
  if (value === 'en' || value === 'zh-CN') language.value = value
}

watch(language, (value) => {
  document.documentElement.lang = value
  localStorage.setItem(preferenceKey, value)
}, { immediate: true })

export function t(message, ...values) {
  const text = language.value === 'en' && Object.hasOwn(englishMessages, message)
    ? englishMessages[message]
    : message
  return text.replace(/\{(\d+)\}/g, (match, index) => index < values.length ? String(values[index]) : match)
}

