import { createRouter, createWebHistory } from 'vue-router';
import { hasRoleSession, clearAuth } from '@waimai/shared';

const routes = [
  { path: '/login', component: () => import('@/pages/Login.vue') },
  { path: '/', component: () => import('@/pages/Dashboard.vue') },
  { path: '/merchants', component: () => import('@/pages/Merchants.vue') },
  { path: '/users', component: () => import('@/pages/Users.vue') },
  { path: '/riders', component: () => import('@/pages/Riders.vue') },
  { path: '/riders/:id', component: () => import('@/pages/RiderDetail.vue') },
  { path: '/orders', component: () => import('@/pages/Orders.vue') },
  { path: '/income', component: () => import('@/pages/Income.vue') },
  { path: '/traffic', component: () => import('@/pages/Traffic.vue') },
  { path: '/reviews', component: () => import('@/pages/Reviews.vue') },
  { path: '/bid', component: () => import('@/pages/Bid.vue') },
  { path: '/announcements', component: () => import('@/pages/Announcements.vue') },
  { path: '/config', component: () => import('@/pages/Config.vue') },
  { path: '/ai-models', component: () => import('@/pages/AiModels.vue') },
  { path: '/recommend-monitor', component: () => import('@/pages/RecommendMonitor.vue') },
  { path: '/operation-logs', component: () => import('@/pages/OperationLogs.vue') },
  { path: '/screen', component: () => import('@/pages/BigScreen.vue') },
  { path: '/:pathMatch(.*)*', redirect: '/' },
];

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior(_to, _from, savedPosition) {
    return savedPosition || { top: 0 };
  },
});

router.beforeEach((to) => {
  if (to.path === '/login') return true;
  if (!hasRoleSession('ADMIN')) {
    clearAuth();
    return { path: '/login', query: to.fullPath && to.fullPath !== '/' ? { redirect: to.fullPath } : undefined };
  }
  return true;
});

export default router;
