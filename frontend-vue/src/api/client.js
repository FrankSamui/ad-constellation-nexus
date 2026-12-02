import { language, t } from '@/i18n'

import axios from 'axios'
import { ElMessage } from 'element-plus'

const api = axios.create({
  baseURL: import.meta.env.VITE_API_BASE || '/api',
  timeout: 60_000,
})

api.interceptors.request.use((config) => {
  const token = localStorage.getItem('adnc-token')
  config.headers.set('Accept-Language', language.value)
  if (token) config.headers.Authorization = `Bearer ${token}`
  return config
})

api.interceptors.response.use(
  response => response.data,
  (error) => {
    if (axios.isCancel(error) || error?.code === 'ERR_CANCELED') {
      return Promise.reject(error)
    }
    const message = t(error.response?.data?.message || error.message || '请求失败')
    if (error.response?.status === 401) {
      localStorage.removeItem('adnc-token')
      localStorage.removeItem('adnc-user')
      ElMessage.error(message)
      if (location.pathname !== '/login') {
        window.setTimeout(() => {
          location.href = '/login'
        }, 600)
      }
    } else {
      ElMessage.error(message)
    }
    return Promise.reject(error)
  },
)

export function apiData(response) {
  return response?.data
}

export default api
