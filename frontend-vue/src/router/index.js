import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const routes = [
  { path: '/login', name: 'login', component: () => import('@/views/LoginView.vue'), meta: { public: true } },
  {
    path: '/',
    component: () => import('@/layout/AppLayout.vue'),
    children: [
      { path: '', redirect: '/dashboard' },
      { path: 'dashboard', name: 'dashboard', component: () => import('@/views/DashboardView.vue') },
      { path: 'patients', name: 'patients', component: () => import('@/views/PatientsView.vue') },
      { path: 'patients/:id', name: 'patient-detail', component: () => import('@/views/PatientDetailView.vue') },
      { path: 'mri/:id/viewer', name: 'mri-viewer', component: () => import('@/views/MriViewerView.vue') },
      { path: 'patients/:patientId/predictions/new', name: 'prediction-new', component: () => import('@/views/NewPredictionView.vue') },
      { path: 'predictions', name: 'predictions', component: () => import('@/views/PredictionsView.vue') },
      { path: 'predictions/:id', name: 'prediction-result', component: () => import('@/views/PredictionResultView.vue') },
      { path: 'reports', name: 'reports', component: () => import('@/views/ReportsView.vue') },
      { path: 'admin', name: 'admin', component: () => import('@/views/AdminView.vue'), meta: { admin: true } },
    ],
  },
]

const router = createRouter({ history: createWebHistory(), routes })
router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (to.meta.public) {
    return auth.authenticated && to.name === 'login' ? '/dashboard' : true
  }
  if (!auth.authenticated) return '/login'
  if (!auth.user) {
    try { await auth.loadMe() } catch { return '/login' }
  }
  if (to.meta.admin && !auth.isAdmin) return '/dashboard'
  return true
})

export default router
