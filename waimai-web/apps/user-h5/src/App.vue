<template>
  <div class="app-shell" :class="{ 'app-shell--with-nav': showTabbar }">
    <!-- 宽屏（>=768px）左侧悬浮液态玻璃侧边栏 -->
    <aside v-if="showTabbar" class="desktop-sidebar liquid-glass" aria-label="主导航">
      <div class="sidebar-brand" @click="router.replace('/')">
        <span class="sidebar-logo" v-html="brandLogoSvg" aria-hidden="true"></span>
        <div class="sidebar-brand-txt">
          <div class="sidebar-title">小饿外卖</div>
          <div class="sidebar-sub">XiaoE Delivery</div>
        </div>
      </div>

      <nav ref="sidebarNavRef" class="sidebar-nav">
        <button
          v-for="item in navItems"
          :key="item.to"
          type="button"
          class="sidebar-item pressable"
          :class="{ active: isNavActive(item.to) }"
          @click="router.replace(item.to)"
        >
          <span class="sidebar-item-icon">
            <van-icon :name="item.icon" size="19" />
          </span>
          <span class="sidebar-item-label">{{ item.label }}</span>
          <span v-if="item.to === '/im' && unreadBadge" class="sidebar-badge">{{ unreadBadge }}</span>
        </button>
      </nav>

      <div class="sidebar-foot">
        <button
          type="button"
          class="theme-switch-btn pressable"
          :aria-label="resolvedTheme === 'dark' ? '切换浅色模式' : '切换暗色模式'"
          @click="handleToggleTheme"
        >
          <span class="theme-emoji">{{ resolvedTheme === 'dark' ? '☀️' : '🌙' }}</span>
          <span>{{ resolvedTheme === 'dark' ? '晴空浅色' : '深邃暗色' }}</span>
        </button>
      </div>
    </aside>

    <!-- 主视口内容（按 route.path 区分组件实例，避免 /merchant/A -> /merchant/B 同路由复用冻结旧店数据与错算停留） -->
    <div class="app-main">
      <router-view :key="route.path" />
    </div>

    <!-- 窄屏（<768px）悬浮液态玻璃胶囊底栏 -->
    <nav v-if="showTabbar" ref="bottomDockRef" class="floating-tabbar liquid-glass" aria-label="底部导航">
      <button
        v-for="item in navItems"
        :key="item.to"
        type="button"
        class="ftab-item pressable"
        :class="{ active: isNavActive(item.to) }"
        @click="router.replace(item.to)"
      >
        <span class="ftab-icon-wrap">
          <van-icon :name="item.icon" size="20" />
          <span v-if="item.to === '/im' && unreadBadge" class="ftab-badge">{{ unreadBadge }}</span>
        </span>
        <span class="ftab-label">{{ item.label }}</span>
      </button>
    </nav>

    <!-- 宽屏（>=768px）视口右下角紧凑液态玻璃悬浮购物车胶囊 -->
    <button
      v-if="showWideCartFab"
      type="button"
      class="wide-cart-fab liquid-glass-strong pressable"
      @click="openCartDrawer"
    >
      <span class="fab-icon-circle">
        <van-icon name="shopping-cart-o" size="18" />
        <span v-if="cartSummary.totalQty > 0" class="fab-count-pill">{{ cartSummary.totalQty > 99 ? '99+' : cartSummary.totalQty }}</span>
      </span>
      <span class="fab-meta">
        <span class="fab-title">{{ cartSummary.totalQty > 0 ? `点餐车 · ${cartSummary.totalQty} 件` : '点餐车' }}</span>
        <span class="fab-price">{{ cartSummary.totalQty > 0 ? `¥${cartSummary.totalAmount.toFixed(2)}` : '点击展开' }}</span>
      </span>
    </button>

    <!-- 宽屏（>=768px）右侧 320px 液态玻璃点餐车侧滑抽屉 -->
    <transition name="drawer-fade">
      <div v-if="cartDrawerOpen" class="cart-drawer-mask" @click="cartDrawerOpen = false">
        <aside class="cart-drawer liquid-glass-strong" @click.stop>
          <div class="drawer-head">
            <div>
              <h3 class="drawer-title">点餐车</h3>
              <p class="drawer-sub">
                {{ cartGroups.length ? `共 ${cartGroups.length} 家店铺 · ${cartSummary.totalQty} 件商品` : '各店购物车相互独立结算' }}
              </p>
            </div>
            <button type="button" class="drawer-close pressable" aria-label="收起点餐车" @click="cartDrawerOpen = false">
              <van-icon name="cross" size="16" />
            </button>
          </div>

          <div class="drawer-body no-scrollbar">
            <van-loading v-if="cartLoading" size="22" style="padding: 36px 0; text-align: center;">加载点餐车…</van-loading>
            <van-empty v-else-if="!cartGroups.length" description="点餐车还是空的，去逛逛好店吧" :image-size="68" />
            <div v-else class="drawer-groups">
              <div v-for="g in cartGroups" :key="g.merchantId" class="drawer-shop-card">
                <div class="drawer-shop-head" @click="goShopFromDrawer(g.merchantId)">
                  <span class="drawer-shop-name ellipsis">{{ g.merchantName || '商家' }}</span>
                  <van-icon name="arrow" size="12" />
                </div>
                <div class="drawer-items">
                  <div v-for="(it, idx) in g.items" :key="`${it.dishId}-${it.specText || ''}-${idx}`" class="drawer-item">
                    <div class="drawer-item-info">
                      <div class="drawer-item-name ellipsis">{{ it.dishName }}</div>
                      <div v-if="it.specText" class="drawer-item-spec">{{ it.specText }}</div>
                    </div>
                    <span class="drawer-item-qty">×{{ it.quantity }}</span>
                    <span class="drawer-item-price">¥{{ (Number(it.price || 0) * Number(it.quantity || 0)).toFixed(2) }}</span>
                  </div>
                </div>
                <div class="drawer-shop-foot">
                  <span class="price drawer-shop-total">{{ Number(g.dishAmount || 0).toFixed(2) }}</span>
                  <van-button
                    size="mini"
                    round
                    type="primary"
                    color="var(--wm-primary)"
                    @click="goCheckoutFromDrawer(g.merchantId)"
                  >去结算</van-button>
                </div>
              </div>
            </div>
          </div>

          <div class="drawer-foot">
            <van-button round block plain type="primary" color="var(--wm-primary)" @click="goFullCartFromDrawer">
              进入完整购物车
            </van-button>
          </div>
        </aside>
      </div>
    </transition>

    <!-- 本周星选餐厅已出炉系统公告弹窗 -->
    <StarHallNoticeModal />
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  hasValidSession,
  getSharedWs,
  closeSharedWs,
  buildBrandLogoSvg,
  resolveTheme,
  toggleTheme,
  subscribeTheme,
  createLiquidDropletController,
  type LiquidDropletController,
  type ResolvedTheme,
} from '@waimai/shared';
import { apiCartList, apiImSessions } from '@/api';
import StarHallNoticeModal from '@/components/StarHallNoticeModal.vue';

const route = useRoute();
const router = useRouter();
const brandLogoSvg = buildBrandLogoSvg('user', 36);

const navItems = [
  { to: '/', icon: 'wap-home-o', label: '首页' },
  { to: '/orders', icon: 'orders-o', label: '订单' },
  { to: '/im', icon: 'chat-o', label: '消息·AI' },
  { to: '/profile', icon: 'user-o', label: '我的' },
];

const showTabbar = computed(() => ['/', '/search', '/orders', '/im', '/profile'].includes(route.path));
const showWideCartFab = computed(() => ['/', '/search', '/orders', '/im', '/profile'].includes(route.path));

const sidebarNavRef = ref<HTMLElement | null>(null);
const bottomDockRef = ref<HTMLElement | null>(null);
let sideDroplet: LiquidDropletController | null = null;
let dockDroplet: LiquidDropletController | null = null;

function mountDroplets(animate = false) {
  if (sidebarNavRef.value && !sideDroplet) {
    sideDroplet = createLiquidDropletController({
      container: sidebarNavRef.value,
      activeSelector: '.sidebar-item.active',
      axis: 'y',
      accent: 'var(--wm-primary)',
      radius: '16px',
    });
  }
  if (bottomDockRef.value && !dockDroplet) {
    dockDroplet = createLiquidDropletController({
      container: bottomDockRef.value,
      activeSelector: '.ftab-item.active',
      axis: 'x',
      accent: 'var(--wm-primary)',
      radius: '999px',
    });
  }
  sideDroplet?.sync(animate);
  dockDroplet?.sync(animate);
}

function destroyDroplets() {
  sideDroplet?.destroy();
  sideDroplet = null;
  dockDroplet?.destroy();
  dockDroplet = null;
}

function isNavActive(target: string) {
  if (target === '/') return route.path === '/' || route.path === '/search';
  return route.path === target;
}

const resolvedTheme = ref<ResolvedTheme>(resolveTheme());
function handleToggleTheme(e?: MouseEvent) {
  resolvedTheme.value = toggleTheme(e);
}

const unreadCount = ref(0);
const unreadBadge = computed(() => {
  if (unreadCount.value <= 0) return undefined;
  return unreadCount.value > 99 ? '99+' : unreadCount.value;
});

const cartDrawerOpen = ref(false);
const cartLoading = ref(false);
const cartGroups = ref<any[]>([]);
const cartSummary = computed(() => {
  let totalQty = 0;
  let totalAmount = 0;
  for (const g of cartGroups.value) {
    totalQty += Number(g.totalQty || 0);
    totalAmount += Number(g.dishAmount || 0);
  }
  return { totalQty, totalAmount };
});

async function refreshCartSummary(showLoader = false) {
  if (!hasValidSession()) {
    cartGroups.value = [];
    window.dispatchEvent(new CustomEvent('waimai:cart-summary', { detail: { totalQty: 0, totalAmount: 0 } }));
    return;
  }
  if (showLoader) cartLoading.value = true;
  try {
    const res: any = await apiCartList();
    if (Array.isArray(res?.groups)) {
      cartGroups.value = res.groups;
    } else if (Array.isArray(res?.records) && res.records.length) {
      cartGroups.value = [
        {
          merchantId: res.merchantId,
          merchantName: res.merchantName || '商家',
          items: res.records,
          totalQty: res.records.reduce((s: number, it: any) => s + Number(it.quantity || 0), 0),
          dishAmount: res.records.reduce((s: number, it: any) => s + Number(it.price || 0) * Number(it.quantity || 0), 0),
        },
      ];
    } else {
      cartGroups.value = [];
    }
    window.dispatchEvent(new CustomEvent('waimai:cart-summary', { detail: cartSummary.value }));
  } catch {
    /* 静默 */
  } finally {
    if (showLoader) cartLoading.value = false;
  }
}

async function openCartDrawer() {
  cartDrawerOpen.value = true;
  await refreshCartSummary(true);
}

function goShopFromDrawer(merchantId: number) {
  cartDrawerOpen.value = false;
  router.push(`/merchant/${merchantId}`);
}

function goCheckoutFromDrawer(merchantId: number) {
  cartDrawerOpen.value = false;
  router.push({ path: '/cart', query: { merchantId: String(merchantId) } });
}

function goFullCartFromDrawer() {
  cartDrawerOpen.value = false;
  router.push('/cart');
}

async function refreshUnread() {
  if (!hasValidSession()) {
    unreadCount.value = 0;
    return;
  }
  try {
    const list: any = await apiImSessions();
    if (Array.isArray(list)) {
      unreadCount.value = list.reduce((sum, s) => sum + Number(s.unread || 0), 0);
    }
  } catch {
    /* 静默忽略未读角标拉取失败 */
  }
}

let wsOffIm: (() => void) | null = null;
let timer: number | null = null;
let unsubTheme: (() => void) | null = null;

function ensureWs() {
  if (!hasValidSession()) {
    wsOffIm?.();
    wsOffIm = null;
    closeSharedWs();
    unreadCount.value = 0;
    cartGroups.value = [];
    return;
  }
  if (!wsOffIm) {
    const ws = getSharedWs();
    wsOffIm = ws.on('IM_MESSAGE', () => refreshUnread());
  }
  refreshUnread();
  if (showWideCartFab.value) {
    refreshCartSummary(false);
  }
}

function onUnreadRefresh() {
  refreshUnread();
}

function onOpenCartDrawerEvent() {
  openCartDrawer();
}

function onCartUpdatedEvent() {
  refreshCartSummary(false);
}

watch(() => route.fullPath, ensureWs, { immediate: true });

watch(showTabbar, async (visible) => {
  if (!visible) {
    destroyDroplets();
    return;
  }
  await nextTick();
  mountDroplets(false);
});

watch(
  () => route.path,
  async () => {
    if (!showTabbar.value) return;
    await nextTick();
    requestAnimationFrame(() => mountDroplets(true));
  }
);

onMounted(async () => {
  unsubTheme = subscribeTheme(({ resolved }) => {
    resolvedTheme.value = resolved;
  });
  window.addEventListener('waimai:im-unread-refresh', onUnreadRefresh);
  window.addEventListener('waimai:open-cart-drawer', onOpenCartDrawerEvent);
  window.addEventListener('waimai:cart-updated', onCartUpdatedEvent);
  timer = window.setInterval(refreshUnread, 15000);
  if (showTabbar.value) {
    await nextTick();
    mountDroplets(false);
  }
});

onUnmounted(() => {
  unsubTheme?.();
  destroyDroplets();
  window.removeEventListener('waimai:im-unread-refresh', onUnreadRefresh);
  window.removeEventListener('waimai:open-cart-drawer', onOpenCartDrawerEvent);
  window.removeEventListener('waimai:cart-updated', onCartUpdatedEvent);
  if (timer) clearInterval(timer);
  wsOffIm?.();
  wsOffIm = null;
  closeSharedWs();
});
</script>

<style scoped>
.app-shell {
  min-height: 100vh;
  background: var(--wm-bg-page);
  position: relative;
}

.app-main {
  min-height: 100vh;
}

/* ---------- 手机窄屏（<768px）：底部悬浮液态玻璃胶囊 TabBar ---------- */
.desktop-sidebar,
.wide-cart-fab {
  display: none;
}

.floating-tabbar {
  position: fixed;
  left: 14px;
  right: 14px;
  bottom: calc(10px + env(safe-area-inset-bottom));
  z-index: 120;
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  align-items: center;
  gap: 4px;
  padding: 6px;
  border-radius: 999px;
}

.ftab-item {
  position: relative;
  z-index: 1;
  border: none;
  background: transparent;
  color: var(--wm-text-3);
  border-radius: 999px;
  padding: 6px 4px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  cursor: pointer;
  transition: color 0.22s ease;
}

.ftab-item.active {
  background: transparent;
  color: var(--wm-primary);
  font-weight: 700;
}

.ftab-icon-wrap {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.ftab-label {
  font-size: 11px;
  line-height: 1.1;
}

.ftab-badge {
  position: absolute;
  top: -5px;
  right: -10px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 999px;
  background: var(--wm-primary);
  color: #fff;
  font-size: 10px;
  font-weight: 700;
  line-height: 16px;
  text-align: center;
}

/* ---------- 宽屏（>=768px）：左侧悬浮液态玻璃侧边栏 + 右下角购物车胶囊 ---------- */
@media (min-width: 768px) {
  .floating-tabbar {
    display: none;
  }

  .desktop-sidebar {
    position: fixed;
    top: 16px;
    left: 16px;
    bottom: 16px;
    width: var(--wm-side-width);
    z-index: 120;
    border-radius: 26px;
    padding: 18px 12px 14px;
    display: flex;
    flex-direction: column;
    gap: 18px;
  }

  .sidebar-brand {
    display: flex;
    align-items: center;
    gap: 10px;
    padding: 4px 6px;
    cursor: pointer;
  }

  .sidebar-logo {
    flex-shrink: 0;
    display: inline-flex;
    filter: drop-shadow(0 4px 10px rgba(255, 59, 48, 0.22));
  }

  .sidebar-title {
    font-size: 15px;
    font-weight: 800;
    color: var(--wm-text-1);
    letter-spacing: -0.02em;
  }

  .sidebar-sub {
    font-size: 10px;
    color: var(--wm-text-4);
    margin-top: 1px;
  }

  .sidebar-nav {
    position: relative;
    display: flex;
    flex-direction: column;
    gap: 6px;
    flex: 1;
  }

  .sidebar-item {
    position: relative;
    z-index: 1;
    border: none;
    background: transparent;
    color: var(--wm-text-2);
    border-radius: 16px;
    padding: 11px 12px;
    display: flex;
    align-items: center;
    gap: 10px;
    font-size: 14px;
    font-weight: 500;
    cursor: pointer;
    text-align: left;
  }

  .sidebar-item:hover:not(.active) {
    background: var(--wm-bg-fill);
  }

  .sidebar-item.active {
    background: transparent;
    color: var(--wm-primary);
    font-weight: 700;
  }

  .sidebar-item-icon {
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }

  .sidebar-badge {
    margin-left: auto;
    min-width: 18px;
    height: 18px;
    padding: 0 5px;
    border-radius: 999px;
    background: var(--wm-primary);
    color: #fff;
    font-size: 10px;
    font-weight: 700;
    line-height: 18px;
    text-align: center;
  }

  .sidebar-foot {
    padding-top: 10px;
    border-top: 1px solid var(--wm-hairline);
  }

  .theme-switch-btn {
    width: 100%;
    border: 1px solid var(--wm-border);
    background: var(--wm-bg-fill);
    color: var(--wm-text-1);
    border-radius: 14px;
    padding: 9px 12px;
    font-size: 13px;
    font-weight: 600;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 7px;
    cursor: pointer;
  }

  .theme-emoji {
    font-size: 15px;
    line-height: 1;
  }

  /* 宽屏右下角紧凑型液态玻璃购物车胶囊 */
  .wide-cart-fab {
    position: fixed;
    right: 22px;
    bottom: 22px;
    z-index: 125;
    border-radius: 999px;
    padding: 8px 16px 8px 10px;
    display: inline-flex;
    align-items: center;
    gap: 10px;
    cursor: pointer;
    color: var(--wm-text-1);
  }

  .fab-icon-circle {
    position: relative;
    width: 36px;
    height: 36px;
    border-radius: 50%;
    background: var(--wm-primary);
    color: #fff;
    display: grid;
    place-items: center;
    box-shadow: var(--wm-shadow-primary);
  }

  .fab-count-pill {
    position: absolute;
    top: -4px;
    right: -6px;
    min-width: 18px;
    height: 18px;
    padding: 0 4px;
    border-radius: 999px;
    background: #1c1c1e;
    color: #fff;
    font-size: 10px;
    font-weight: 700;
    line-height: 18px;
    text-align: center;
    border: 1.5px solid #fff;
  }

  .fab-meta {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    line-height: 1.25;
  }

  .fab-title {
    font-size: 12px;
    font-weight: 700;
    color: var(--wm-text-1);
  }

  .fab-price {
    font-size: 13px;
    font-weight: 800;
    color: var(--wm-primary);
    font-variant-numeric: tabular-nums;
  }
}

/* ---------- 320px 液态玻璃侧滑点餐车抽屉 ---------- */
.cart-drawer-mask {
  position: fixed;
  inset: 0;
  z-index: 260;
  background: rgba(11, 12, 16, 0.28);
  backdrop-filter: blur(4px);
  display: flex;
  justify-content: flex-end;
  padding: 14px;
}

.cart-drawer {
  width: 320px;
  max-width: calc(100vw - 28px);
  height: 100%;
  border-radius: 24px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  color: var(--wm-text-1);
}

.drawer-head {
  padding: 18px 16px 12px;
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  border-bottom: 1px solid var(--wm-hairline);
}

.drawer-title {
  margin: 0;
  font-size: 17px;
  font-weight: 800;
  color: var(--wm-text-1);
}

.drawer-sub {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--wm-text-3);
}

.drawer-close {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  border: 1px solid var(--wm-border);
  background: var(--wm-bg-fill);
  color: var(--wm-text-2);
  display: grid;
  place-items: center;
  cursor: pointer;
}

.drawer-body {
  flex: 1;
  overflow-y: auto;
  padding: 12px 14px;
}

.drawer-groups {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.drawer-shop-card {
  background: var(--wm-bg-card);
  border-radius: 18px;
  border: 1px solid var(--wm-border);
  padding: 12px;
}

.drawer-shop-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 14px;
  font-weight: 700;
  color: var(--wm-text-1);
  padding-bottom: 8px;
  border-bottom: 1px solid var(--wm-hairline);
  cursor: pointer;
}

.drawer-items {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 8px 0;
}

.drawer-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.drawer-item-info {
  flex: 1;
  min-width: 0;
}

.drawer-item-name {
  color: var(--wm-text-1);
  font-weight: 500;
}

.drawer-item-spec {
  font-size: 11px;
  color: var(--wm-primary);
}

.drawer-item-qty {
  font-size: 12px;
  color: var(--wm-text-3);
}

.drawer-item-price {
  font-weight: 700;
  color: var(--wm-text-1);
  font-variant-numeric: tabular-nums;
}

.drawer-shop-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 8px;
  border-top: 1px solid var(--wm-hairline);
}

.drawer-shop-total {
  font-size: 16px;
}

.drawer-foot {
  padding: 12px 14px 16px;
  border-top: 1px solid var(--wm-hairline);
}

.drawer-fade-enter-active,
.drawer-fade-leave-active {
  transition: opacity 0.22s ease;
}
.drawer-fade-enter-from,
.drawer-fade-leave-to {
  opacity: 0;
}
</style>
