import { createRouter, createWebHistory } from 'vue-router';
import { hasValidSession, clearAuth } from '@waimai/shared';

const routes = [
  { path: '/login', component: () => import('@/pages/Login.vue') },
  { path: '/', component: () => import('@/pages/Home.vue') },
  { path: '/search', component: () => import('@/pages/Search.vue') },
  { path: '/merchant/:id', component: () => import('@/pages/MerchantDetail.vue') },
  { path: '/merchant/:id/reviews', component: () => import('@/pages/MerchantReviews.vue') },
  { path: '/merchant/:merchantId/dish/:dishId', component: () => import('@/pages/DishDetail.vue') },
  { path: '/cart', component: () => import('@/pages/Cart.vue') },
  { path: '/pay/:orderId', component: () => import('@/pages/Pay.vue') },
  // 扫码收银台：手机扫二维码后访问，「网关视角」页面，无需登录
  { path: '/pay/cashier/:tradeNo', component: () => import('@/pages/PayCashier.vue') },
  { path: '/orders', component: () => import('@/pages/Orders.vue') },
  { path: '/orders/:id', component: () => import('@/pages/OrderDetail.vue') },
  { path: '/orders/:id/track', component: () => import('@/pages/Track.vue') },
  { path: '/orders/:id/review', component: () => import('@/pages/Review.vue') },
  { path: '/chat', component: () => import('@/pages/Chat.vue') },
  { path: '/im', component: () => import('@/pages/ImSessions.vue') },
  { path: '/im/:id', component: () => import('@/pages/ImChat.vue') },
  { path: '/tickets', component: () => import('@/pages/MyTickets.vue') },
  { path: '/profile', component: () => import('@/pages/Profile.vue') },
  { path: '/address', component: () => import('@/pages/Address.vue') },
  { path: '/location', component: () => import('@/pages/Location.vue') },
  { path: '/coupons', component: () => import('@/pages/Coupons.vue') },
  { path: '/coupon-hall', component: () => import('@/pages/CouponHall.vue') },
  { path: '/star-hall', component: () => import('@/pages/StarHall.vue') },
  { path: '/:pathMatch(.*)*', redirect: '/' },
];

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior(_to, _from, savedPosition) {
    return savedPosition || { top: 0 };
  },
});

const publicPaths = ['/login', '/coupon-hall'];

router.beforeEach((to) => {
  // /pay/cashier/** 是模拟网关的收银台页（手机扫码后匿名访问），/coupon-hall 允许先逛再领
  if (publicPaths.includes(to.path) || to.path.startsWith('/pay/cashier')) return true;
  // 只判断 access token 会在 2 小时后把 7/30 天的 refresh token 一并 clearAuth() 销毁，
  // 静默续期就永远没机会执行 → 这里改用「会话是否仍可用」
  if (!hasValidSession()) {
    clearAuth();
    return { path: '/login', query: { redirect: to.fullPath } };
  }
  return true;
});

export default router;
