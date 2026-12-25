import { createRouter, createWebHistory } from 'vue-router';
import { hasRoleSession, clearAuth } from '@waimai/shared';

const routes = [
  { path: '/login', component: () => import('@/pages/Login.vue') },
  { path: '/', component: () => import('@/pages/Dashboard.vue') },
  { path: '/orders', component: () => import('@/pages/Orders.vue') },
  { path: '/orders/:id', component: () => import('@/pages/OrderDetail.vue') },
  { path: '/dishes', component: () => import('@/pages/Dishes.vue') },
  { path: '/wallet', component: () => import('@/pages/Wallet.vue') },
  { path: '/shop', component: () => import('@/pages/Shop.vue') },
  { path: '/coupons', component: () => import('@/pages/Coupons.vue') },
  { path: '/bid', component: () => import('@/pages/Bid.vue') },
  { path: '/hall', component: () => import('@/pages/Hall.vue') },
  { path: '/forecast', component: () => import('@/pages/Forecast.vue') },
  { path: '/traffic', component: () => import('@/pages/Traffic.vue') },
  { path: '/reviews', component: () => import('@/pages/Reviews.vue') },
  { path: '/im', component: () => import('@/pages/Im.vue') },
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
  if (!hasRoleSession('MERCHANT')) {
    clearAuth();
    return { path: '/login', query: to.fullPath && to.fullPath !== '/' ? { redirect: to.fullPath } : undefined };
  }
  return true;
});

export default router;
