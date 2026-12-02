import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import api, { apiData } from '@/api/client'

export const useAuthStore = defineStore('auth', () => {
  const token = ref(localStorage.getItem('adnc-token') || '')
  const storedUser = localStorage.getItem('adnc-user')
  const user = ref(storedUser ? JSON.parse(storedUser) : null)

  const authenticated = computed(() => Boolean(token.value))
  const isAdmin = computed(() => user.value?.role === 'ADMIN')

  async function login(username, password) {
    const payload = apiData(await api.post('/auth/login', { username, password }))
    token.value = payload.token
    user.value = payload.user
    localStorage.setItem('adnc-token', token.value)
    localStorage.setItem('adnc-user', JSON.stringify(user.value))
  }

  async function loadMe() {
    if (!token.value) return
    user.value = apiData(await api.get('/auth/me'))
    localStorage.setItem('adnc-user', JSON.stringify(user.value))
  }

  async function changePassword(currentPassword, newPassword) {
    await api.post('/auth/change-password', { currentPassword, newPassword })
  }

  async function logout() {
    try {
      await api.post('/auth/logout')
    } finally {
      token.value = ''
      user.value = null
      localStorage.removeItem('adnc-token')
      localStorage.removeItem('adnc-user')
    }
  }

  return { token, user, authenticated, isAdmin, login, loadMe, changePassword, logout }
})
