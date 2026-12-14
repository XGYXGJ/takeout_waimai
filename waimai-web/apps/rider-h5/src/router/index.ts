import { createRouter, createWebHistory } from 'vue-router';
import { hasRoleSession, clearAuth } from '@waimai/shared';

const routes = [
  { path: '/login', component: () => import('@/pages/Login.vue') },
  { path: '/', component: () => import('@/pages/Hall.vue') },
  { path: '/delivering', component: () => import('@/pages/Delivering.vue') },
  { path: '/messages', component: () => import('@/pages/Messages.vue') },
  { path: '/history', component: () => import('@/pages/History.vue') },
  { path: '/map/:orderId', component: () => import('@/pages/Map.vue') },
  { path: '/location', component: () => import('@/pages/Location.vue') },
  { path: '/chat/:orderId', component: () => import('@/pages/Chat.vue') },
  { path: '/me', component: () => import('@/pages/Me.vue') },
  { path: '/wallet', component: () => import('@/pages/Wallet.vue') },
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
  if (!hasRoleSession('RIDER')) {
    clearAuth();
    return { path: '/login', query: to.fullPath && to.fullPath !== '/' ? { redirect: to.fullPath } : undefined };
  }
  return true;
});

export default router;
