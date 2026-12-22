<template>
  <div class="rider-shell" :class="{ 'rider-shell--with-nav': showWideRail }">
    <!-- 宽屏（>=768px）：左侧 72px 悬浮液态玻璃图标+文字轻侧栏 -->
    <aside v-if="showWideRail" class="rider-side-rail liquid-glass-strong" aria-label="骑手端主导航">
      <div class="rail-brand" title="小饿骑手" @click="router.push('/')">
        <span class="rail-logo" v-html="brandLogoSvg"></span>
      </div>

      <nav ref="railNavRef" class="rail-nav">
        <router-link
          v-for="item in navItems"
          :key="item.to"
          :to="item.to"
          class="rail-item pressable"
          :class="{ active: isNavActive(item.to) }"
        >
          <span class="rail-icon-wrap">
            <van-icon :name="item.icon" size="20" />
            <span v-if="item.to === '/messages' && unreadBadge" class="rail-badge">{{ unreadBadge }}</span>
          </span>
          <span class="rail-label">{{ item.label }}</span>
        </router-link>
      </nav>

      <div class="rail-foot">
        <button
          type="button"
          class="rail-theme-btn pressable"
          :title="resolvedTheme === 'dark' ? '切换浅色模式' : '切换暗色模式'"
          @click="handleToggleTheme"
        >
          <span class="rail-theme-ico">{{ resolvedTheme === 'dark' ? '☀️' : '🌙' }}</span>
          <span class="rail-theme-txt">{{ resolvedTheme === 'dark' ? '浅色' : '暗色' }}</span>
        </button>
      </div>
    </aside>

    <!-- 主内容区 -->
    <div class="rider-main">
      <router-view />
    </div>

    <RiderAnnouncementCenter v-if="isLoggedIn" ref="annCenterRef" />

    <!-- 手机窄屏（<768px）：底部悬浮液态玻璃胶囊 TabBar + 流动水滴指示器 -->
    <nav v-if="showTabbar" ref="bottomDockRef" class="rider-bottom-dock liquid-glass-strong" aria-label="底部导航">
      <router-link
        v-for="item in navItems"
        :key="item.to"
        :to="item.to"
        replace
        class="dock-item pressable"
        :class="{ active: isNavActive(item.to) }"
      >
        <span class="dock-pill">
          <span class="dock-icon-wrap">
            <van-icon :name="item.icon" size="20" />
            <span v-if="item.to === '/messages' && unreadBadge" class="dock-badge">{{ unreadBadge }}</span>
          </span>
          <span class="dock-label">{{ item.label }}</span>
        </span>
      </router-link>
    </nav>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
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
import { apiImSessions } from '@/api';
import RiderAnnouncementCenter from '@/components/RiderAnnouncementCenter.vue';

const route = useRoute();
const router = useRouter();
const brandLogoSvg = buildBrandLogoSvg('rider', 36);

const navItems = [
  { to: '/', icon: 'orders-o', label: '抢单' },
  { to: '/delivering', icon: 'logistics', label: '配送' },
  { to: '/messages', icon: 'chat-o', label: '消息' },
  { to: '/wallet', icon: 'balance-o', label: '钱包' },
  { to: '/me', icon: 'contact-o', label: '我的' },
];

/** 窄屏底部导航仅在主 Tab 页展示；二级页（地图/聊天/定位）保持原有隐藏行为 */
const showTabbar = computed(() => ['/', '/delivering', '/messages', '/wallet', '/history', '/me'].includes(route.path));
/** 宽屏下除登录页外常驻左侧 72px 轻侧栏，地图页与列表页无缝切换 */
const showWideRail = computed(() => route.path !== '/login');

const railNavRef = ref<HTMLElement | null>(null);
const bottomDockRef = ref<HTMLElement | null>(null);
let railDroplet: LiquidDropletController | null = null;
let dockDroplet: LiquidDropletController | null = null;

function mountDroplets(animate = false) {
  if (railNavRef.value && !railDroplet) {
    railDroplet = createLiquidDropletController({
      container: railNavRef.value,
      activeSelector: '.rail-item.active',
      axis: 'y',
      accent: 'var(--rider-primary)',
      radius: '16px',
    });
  }
  if (bottomDockRef.value && !dockDroplet) {
    dockDroplet = createLiquidDropletController({
      container: bottomDockRef.value,
      activeSelector: '.dock-item.active',
      axis: 'x',
      accent: 'var(--rider-primary)',
      radius: '999px',
      inset: { x: 2, y: 1 },
    });
  }
  railDroplet?.sync(animate);
  dockDroplet?.sync(animate);
}

function destroyDroplets() {
  railDroplet?.destroy();
  railDroplet = null;
  dockDroplet?.destroy();
  dockDroplet = null;
}

function isNavActive(target: string) {
  if (target === '/') return route.path === '/';
  if (target === '/delivering') return route.path === '/delivering' || route.path.startsWith('/map/');
  if (target === '/messages') return route.path === '/messages' || route.path.startsWith('/chat/');
  if (target === '/me') return route.path === '/me' || route.path === '/history';
  return route.path === target;
}

const resolvedTheme = ref<ResolvedTheme>(resolveTheme());
function handleToggleTheme(e?: MouseEvent) {
  resolvedTheme.value = toggleTheme(e);
}

const isLoggedIn = ref(hasValidSession());
const annCenterRef = ref<InstanceType<typeof RiderAnnouncementCenter> | null>(null);

const unreadCount = ref(0);
const unreadBadge = computed(() => {
  if (unreadCount.value <= 0) return undefined;
  return unreadCount.value > 99 ? '99+' : unreadCount.value;
});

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
    /* 静默 */
  }
}

let wsOffIm: (() => void) | null = null;
let timer: number | null = null;
let unsubTheme: (() => void) | null = null;

function ensureWs() {
  const authed = hasValidSession() && route.path !== '/login';
  isLoggedIn.value = authed;
  if (!authed) {
    wsOffIm?.();
    wsOffIm = null;
    closeSharedWs();
    unreadCount.value = 0;
    return;
  }
  if (!wsOffIm) {
    const ws = getSharedWs();
    wsOffIm = ws.on('IM_MESSAGE', (payload) => {
      refreshUnread();
      window.dispatchEvent(new CustomEvent('waimai:rider-ws', { detail: { type: 'IM_MESSAGE', payload } }));
      if (!route.path.startsWith('/chat') && route.path !== '/messages') {
        showToast({ message: '收到新的顾客/商家消息', position: 'top' });
      }
    });
  }
  refreshUnread();
}

function onUnreadRefresh() {
  refreshUnread();
}

watch(() => route.fullPath, ensureWs, { immediate: true });

watch([showTabbar, showWideRail], async () => {
  if (!showTabbar.value) {
    dockDroplet?.destroy();
    dockDroplet = null;
  }
  if (!showWideRail.value) {
    railDroplet?.destroy();
    railDroplet = null;
  }
  await nextTick();
  mountDroplets(false);
});

watch(
  () => route.path,
  async () => {
    await nextTick();
    requestAnimationFrame(() => mountDroplets(true));
  }
);

onMounted(async () => {
  window.addEventListener('waimai:im-unread-refresh', onUnreadRefresh);
  timer = window.setInterval(refreshUnread, 15000);
  unsubTheme = subscribeTheme(({ resolved }) => {
    resolvedTheme.value = resolved;
  });
  await nextTick();
  mountDroplets(false);
});

onUnmounted(() => {
  window.removeEventListener('waimai:im-unread-refresh', onUnreadRefresh);
  if (timer) clearInterval(timer);
  unsubTheme?.();
  destroyDroplets();
  wsOffIm?.();
  wsOffIm = null;
  closeSharedWs();
});
</script>

<style scoped>
.rider-shell {
  min-height: 100vh;
  background: var(--rider-bg-page);
}

.rider-main {
  min-height: 100vh;
}

/* ==================== 手机窄屏底部悬浮液态玻璃胶囊 ==================== */
.rider-bottom-dock {
  position: fixed;
  left: 12px;
  right: 12px;
  bottom: calc(10px + env(safe-area-inset-bottom));
  z-index: 100;
  height: 62px;
  padding: 5px 6px;
  border-radius: 999px;
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  align-items: center;
  gap: 2px;
}

.dock-item {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  text-decoration: none;
  color: var(--rider-text-3);
}

.dock-pill {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  width: 100%;
  height: 50px;
  border-radius: 999px;
  transition: color 0.18s ease, transform 0.18s var(--rider-spring);
}

.dock-item.active .dock-pill {
  background: transparent;
  color: var(--rider-primary);
}

.dock-icon-wrap {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.dock-badge {
  position: absolute;
  top: -5px;
  right: -11px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 999px;
  background: var(--rider-danger);
  color: #fff;
  font-size: 10px;
  font-weight: 700;
  line-height: 16px;
  text-align: center;
  box-shadow: 0 2px 6px rgba(255, 59, 48, 0.35);
}

.dock-label {
  font-size: 10.5px;
  font-weight: 600;
  line-height: 1.1;
}

/* ==================== 宽屏（>=768px）72px 左侧悬浮液态玻璃轻侧栏 ==================== */
.rider-side-rail {
  display: none;
}

@media (min-width: 768px) {
  .rider-bottom-dock {
    display: none;
  }

  .rider-side-rail {
    position: fixed;
    top: 14px;
    left: 14px;
    bottom: 14px;
    width: var(--rider-rail-w);
    z-index: 95;
    border-radius: 26px;
    padding: 14px 8px;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 12px;
  }

  .rail-brand {
    cursor: pointer;
    display: grid;
    place-items: center;
    padding-bottom: 4px;
  }

  .rail-logo {
    display: inline-flex;
    width: 38px;
    height: 38px;
    border-radius: 12px;
    overflow: hidden;
    box-shadow: 0 4px 12px rgba(36, 180, 90, 0.24);
  }

  .rail-nav {
    position: relative;
    flex: 1;
    width: 100%;
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 6px;
    overflow-y: auto;
  }

  .rail-item {
    position: relative;
    z-index: 1;
    width: 56px;
    padding: 8px 4px;
    border-radius: 16px;
    text-decoration: none;
    color: var(--rider-text-3);
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 3px;
    transition: background-color 0.2s var(--rider-spring), color 0.18s ease;
  }

  .rail-item:hover:not(.active) {
    background: var(--rider-bg-fill);
    color: var(--rider-text-1);
  }

  .rail-item.active {
    background: transparent;
    color: var(--rider-primary);
  }

  .rail-icon-wrap {
    position: relative;
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }

  .rail-badge {
    position: absolute;
    top: -6px;
    right: -10px;
    min-width: 16px;
    height: 16px;
    padding: 0 4px;
    border-radius: 999px;
    background: var(--rider-danger);
    color: #fff;
    font-size: 10px;
    font-weight: 700;
    line-height: 16px;
    text-align: center;
  }

  .rail-label {
    font-size: 11px;
    font-weight: 600;
    line-height: 1.1;
  }

  .rail-foot {
    padding-top: 8px;
    border-top: 1px solid var(--rider-hairline);
    width: 100%;
    display: flex;
    justify-content: center;
  }

  .rail-theme-btn {
    width: 54px;
    padding: 7px 4px;
    border-radius: 16px;
    border: 1px solid var(--rider-border);
    background: var(--rider-bg-fill);
    color: var(--rider-text-2);
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 2px;
    cursor: pointer;
  }

  .rail-theme-ico {
    font-size: 15px;
    line-height: 1;
  }

  .rail-theme-txt {
    font-size: 10px;
    font-weight: 600;
  }
}
</style>
