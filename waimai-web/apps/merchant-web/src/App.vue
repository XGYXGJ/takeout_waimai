<template>
  <el-container v-if="showShell" class="apple-shell">
    <el-aside width="232px" class="apple-aside liquid-glass-strong">
      <div class="brand">
        <div class="brand-badge brand-badge--svg" v-html="brandLogoSvg" aria-hidden="true"></div>
        <div class="brand-text">
          <div class="brand-title">小饿商户</div>
          <div class="brand-sub">Merchant Studio</div>
        </div>
      </div>

      <div ref="navScrollRef" class="nav-scroll">
        <div class="nav-group-label">日常经营</div>
        <el-menu :default-active="activeMenuPath" class="apple-menu" router>
          <el-menu-item index="/"><el-icon><HomeFilled /></el-icon><span>工作台</span></el-menu-item>
          <el-menu-item index="/orders">
            <el-icon><List /></el-icon>
            <span class="menu-label">订单管理</span>
            <span v-if="pendingOrders > 0" class="menu-badge">{{ pendingOrders > 99 ? '99+' : pendingOrders }}</span>
          </el-menu-item>
          <el-menu-item index="/dishes"><el-icon><Food /></el-icon><span>菜品管理</span></el-menu-item>
          <el-menu-item index="/wallet"><el-icon><Wallet /></el-icon><span>我的钱包</span></el-menu-item>
          <el-menu-item index="/shop"><el-icon><Shop /></el-icon><span>店铺设置</span></el-menu-item>
        </el-menu>

        <div class="nav-group-label">营销与增长</div>
        <el-menu :default-active="activeMenuPath" class="apple-menu" router>
          <el-menu-item index="/traffic"><el-icon><PieChart /></el-icon><span>流量分析</span></el-menu-item>
          <el-menu-item index="/coupons"><el-icon><Ticket /></el-icon><span>优惠券</span></el-menu-item>
          <el-menu-item index="/bid"><el-icon><TrendCharts /></el-icon><span>竞价投放</span></el-menu-item>
          <el-menu-item index="/hall"><el-icon><Trophy /></el-icon><span>本周当选</span></el-menu-item>
          <el-menu-item index="/forecast"><el-icon><DataAnalysis /></el-icon><span>销量预测</span></el-menu-item>
        </el-menu>

        <div class="nav-group-label">顾客服务</div>
        <el-menu :default-active="activeMenuPath" class="apple-menu" router>
          <el-menu-item index="/reviews"><el-icon><ChatDotRound /></el-icon><span>评价管理</span></el-menu-item>
          <el-menu-item index="/im">
            <el-icon><ChatLineRound /></el-icon>
            <span class="menu-label">顾客会话</span>
            <span v-if="imUnread > 0" class="menu-badge">{{ imUnread > 99 ? '99+' : imUnread }}</span>
          </el-menu-item>
        </el-menu>
      </div>

      <!-- 侧栏底部 ☀️/🌙 主题切换 -->
      <div class="aside-footer">
        <button
          type="button"
          class="theme-toggle-pill"
          :title="resolvedTheme === 'dark' ? '切换浅色模式' : '切换暗色模式'"
          @click="handleToggleTheme"
        >
          <span class="theme-toggle-ico">{{ resolvedTheme === 'dark' ? '☀️' : '🌙' }}</span>
          <span class="theme-toggle-label">{{ resolvedTheme === 'dark' ? '浅色模式' : '暗色模式' }}</span>
        </button>
      </div>
    </el-aside>

    <el-container class="apple-content-wrap">
      <el-header class="apple-header liquid-glass">
        <div class="header-left">
          <h1 class="page-heading">{{ currentTitle }}</h1>
        </div>
        <div class="header-right">
          <button type="button" class="ann-header-btn" @click="openAnnouncementInbox" title="平台公告箱">
            <el-icon><Bell /></el-icon>
            <span>公告箱</span>
            <span v-if="annUnread > 0" class="ann-header-badge">{{ annUnread > 99 ? '99+' : annUnread }}</span>
          </button>
          <el-dropdown @command="handleCommand" trigger="click">
            <div class="account-pill">
              <span class="account-avatar">{{ avatarChar }}</span>
              <span class="account-name">{{ shopName || '商户' }}</span>
              <el-icon class="account-chevron"><ArrowDown /></el-icon>
            </div>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="shop">店铺设置</el-dropdown-item>
                <el-dropdown-item command="password">修改密码</el-dropdown-item>
                <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>

      <el-main class="apple-main">
        <div class="main-inner">
          <router-view />
        </div>
      </el-main>
    </el-container>
  </el-container>
  <router-view v-else />

  <AnnouncementCenter v-if="showShell" ref="annCenterRef" @unread-change="onAnnUnreadChange" />

  <!-- 右下角新订单提醒浮层（持续 5 秒，悬停暂停，点击直达对应订单详情页） -->
  <transition-group v-if="showShell" name="new-order-pop" tag="div" class="new-order-dock" aria-live="polite">
    <div
      v-for="item in newOrderPopups"
      :key="item.uid"
      class="new-order-card liquid-glass-strong"
      role="button"
      tabindex="0"
      @click="openNewOrderDetail(item)"
      @keyup.enter="openNewOrderDetail(item)"
      @mouseenter="pauseNewOrderPopup(item.uid)"
      @mouseleave="resumeNewOrderPopup(item.uid)"
    >
      <div class="noc-head">
        <div class="noc-title-wrap">
          <span class="noc-pulse" aria-hidden="true"></span>
          <span class="noc-title">收到新订单</span>
          <span v-if="item.pickupNo" class="noc-pickup tabular-nums">#{{ item.pickupNo }}</span>
        </div>
        <button
          type="button"
          class="noc-close"
          aria-label="关闭提醒"
          @click.stop="dismissNewOrderPopup(item.uid)"
        >×</button>
      </div>

      <div class="noc-body">
        <div class="noc-meta">
          <span class="noc-order-no tabular-nums">{{ item.orderNo || `订单 #${item.orderId || ''}` }}</span>
          <span v-if="item.payAmount != null" class="noc-amount tabular-nums">¥{{ Number(item.payAmount).toFixed(2) }}</span>
        </div>
        <div class="noc-sub">顾客已完成支付，点击查看订单详情并打印单据 ›</div>
      </div>

      <div class="noc-progress-track">
        <div
          class="noc-progress-bar"
          :class="{ 'is-paused': item.paused }"
          :style="{ animationDuration: `${item.durationMs}ms` }"
        ></div>
      </div>
    </div>
  </transition-group>

  <el-dialog v-model="pwdDialogVisible" title="修改登录密码" width="420px" destroy-on-close>
    <el-form label-width="84px">
      <el-form-item label="原密码">
        <el-input v-model="pwdForm.oldPassword" type="password" show-password placeholder="请输入原密码" />
      </el-form-item>
      <el-form-item label="新密码">
        <el-input v-model="pwdForm.newPassword" type="password" show-password placeholder="至少 6 位新密码" />
      </el-form-item>
      <el-form-item label="确认密码">
        <el-input v-model="pwdForm.confirmPassword" type="password" show-password placeholder="请再次输入新密码" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="pwdDialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="pwdSubmitting" @click="submitChangePassword">确认修改</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, computed, watch, nextTick, onMounted, onUnmounted } from 'vue';
import { useRouter, useRoute } from 'vue-router';
import { ElNotification, ElMessage, ElMessageBox } from 'element-plus';
import {
  hasRoleSession,
  logoutServer,
  apiChangePassword,
  clearAuth,
  get,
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
import { apiImSessions, apiImTickets, apiMerchantOrders } from '@/api';
import AnnouncementCenter from '@/components/AnnouncementCenter.vue';

const brandLogoSvg = buildBrandLogoSvg('merchant', 38);

const router = useRouter();
const route = useRoute();

const resolvedTheme = ref<ResolvedTheme>(resolveTheme());
function handleToggleTheme(e?: MouseEvent) {
  resolvedTheme.value = toggleTheme(e);
}
let unsubTheme: (() => void) | null = null;
const navScrollRef = ref<HTMLElement | null>(null);
let navDroplet: LiquidDropletController | null = null;

function syncNavDroplet(animate = false) {
  if (!navScrollRef.value) return;
  if (!navDroplet) {
    navDroplet = createLiquidDropletController({
      container: navScrollRef.value,
      activeSelector: '.el-menu-item.is-active',
      axis: 'y',
      accent: 'var(--app-accent)',
      radius: '12px',
    });
  }
  navDroplet.sync(animate);
}

function destroyNavDroplet() {
  navDroplet?.destroy();
  navDroplet = null;
}

const TITLE_MAP: Record<string, string> = {
  '/': '经营工作台',
  '/orders': '订单管理',
  '/dishes': '菜品管理',
  '/wallet': '我的钱包',
  '/shop': '店铺设置',
  '/coupons': '优惠券管理',
  '/bid': '竞价投放',
  '/hall': '本周当选',
  '/forecast': 'AI 销量预测',
  '/traffic': '店铺流量分析',
  '/reviews': '评价管理',
  '/im': '顾客会话与售后',
};

const activeMenuPath = computed(() => (route.path.startsWith('/orders/') ? '/orders' : route.path));

const currentTitle = computed(() => {
  if (route.path.startsWith('/orders/')) return '订单详情';
  return TITLE_MAP[route.path] || '商户中心';
});

const loggedIn = ref(hasRoleSession('MERCHANT'));
const shopName = ref('');
const pendingOrders = ref(0);
const imUnread = ref(0);
const annUnread = ref(0);
const annCenterRef = ref<InstanceType<typeof AnnouncementCenter> | null>(null);

function openAnnouncementInbox() {
  annCenterRef.value?.openInbox();
}

function onAnnUnreadChange(count: number) {
  annUnread.value = count;
}

let wsUnsubList: Array<() => void> = [];
let wsConnected = false;
let pollTimer: number | null = null;
let sharedAudioCtx: AudioContext | null = null;

/* ---------- 右下角新订单 5 秒浮层弹窗 ---------- */
interface NewOrderPopupItem {
  uid: number;
  orderId?: number;
  orderNo: string;
  payAmount: number | null;
  pickupNo: string;
  durationMs: number;
  remainingMs: number;
  startedAt: number;
  paused: boolean;
  timerId: number | null;
}

const NEW_ORDER_POPUP_MS = 5000;
const newOrderPopups = ref<NewOrderPopupItem[]>([]);
let popupSeq = 0;
let paidBaselineReady = false;
let baselineMaxPaidId = 0;
const seenPaidOrderIds = new Set<number>();

function computePickupNo(orderNo?: string, orderId?: number): string {
  const digits = String(orderNo || '').replace(/\D/g, '');
  if (digits.length >= 2) {
    const tail = Number(digits.slice(-2));
    if (Number.isFinite(tail) && tail > 0) return String(tail).padStart(2, '0');
  }
  const id = Number(orderId || 0);
  if (id > 0) return String((id % 99) + 1).padStart(2, '0');
  return '';
}

function dismissNewOrderPopup(uid: number) {
  const idx = newOrderPopups.value.findIndex((p) => p.uid === uid);
  if (idx === -1) return;
  const target = newOrderPopups.value[idx];
  if (target.timerId !== null) {
    clearTimeout(target.timerId);
    target.timerId = null;
  }
  newOrderPopups.value.splice(idx, 1);
}

function clearAllNewOrderPopups() {
  for (const p of newOrderPopups.value) {
    if (p.timerId !== null) clearTimeout(p.timerId);
  }
  newOrderPopups.value = [];
}

function schedulePopupDismiss(item: NewOrderPopupItem) {
  if (item.timerId !== null) clearTimeout(item.timerId);
  item.startedAt = Date.now();
  item.paused = false;
  item.timerId = window.setTimeout(() => {
    dismissNewOrderPopup(item.uid);
  }, Math.max(200, item.remainingMs));
}

function pauseNewOrderPopup(uid: number) {
  const item = newOrderPopups.value.find((p) => p.uid === uid);
  if (!item || item.paused) return;
  if (item.timerId !== null) {
    clearTimeout(item.timerId);
    item.timerId = null;
  }
  const elapsed = Date.now() - item.startedAt;
  item.remainingMs = Math.max(0, item.remainingMs - elapsed);
  item.paused = true;
}

function resumeNewOrderPopup(uid: number) {
  const item = newOrderPopups.value.find((p) => p.uid === uid);
  if (!item || !item.paused) return;
  if (item.remainingMs <= 120) {
    dismissNewOrderPopup(uid);
    return;
  }
  schedulePopupDismiss(item);
}

function pushNewOrderPopup(payload: { orderId?: number; orderNo?: string; payAmount?: number | string | null }) {
  const oid = Number(payload.orderId || 0);
  if (oid > 0) {
    if (oid > baselineMaxPaidId) baselineMaxPaidId = oid;
    if (seenPaidOrderIds.has(oid)) return;
    seenPaidOrderIds.add(oid);
    if (seenPaidOrderIds.size > 300) {
      const first = seenPaidOrderIds.values().next().value;
      if (first !== undefined) seenPaidOrderIds.delete(first);
    }
  }
  playChime();
  const amtNum = payload.payAmount != null && payload.payAmount !== '' ? Number(payload.payAmount) : null;
  const item: NewOrderPopupItem = {
    uid: ++popupSeq,
    orderId: oid > 0 ? oid : undefined,
    orderNo: String(payload.orderNo || '').trim(),
    payAmount: amtNum !== null && Number.isFinite(amtNum) ? amtNum : null,
    pickupNo: computePickupNo(payload.orderNo, oid),
    durationMs: NEW_ORDER_POPUP_MS,
    remainingMs: NEW_ORDER_POPUP_MS,
    startedAt: Date.now(),
    paused: false,
    timerId: null,
  };
  // 最多同时堆叠 3 张，避免高峰期遮挡视野
  while (newOrderPopups.value.length >= 3) {
    dismissNewOrderPopup(newOrderPopups.value[0].uid);
  }
  newOrderPopups.value.push(item);
  schedulePopupDismiss(item);
}

function openNewOrderDetail(item: NewOrderPopupItem) {
  dismissNewOrderPopup(item.uid);
  if (item.orderId) {
    router.push(`/orders/${item.orderId}`);
  } else {
    router.push('/orders');
  }
}

/** 轻柔提示音（复用单例 AudioContext 避免反复创建导致浏览器硬件槽位耗尽） */
function playChime() {
  try {
    const AudioCtx = window.AudioContext || (window as any).webkitAudioContext;
    if (!AudioCtx) return;
    if (!sharedAudioCtx || sharedAudioCtx.state === 'closed') {
      sharedAudioCtx = new AudioCtx();
    }
    const ctx = sharedAudioCtx;
    if (ctx.state === 'suspended') {
      ctx.resume().catch(() => {});
    }
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.type = 'sine';
    osc.frequency.setValueAtTime(880, ctx.currentTime);
    gain.gain.setValueAtTime(0.06, ctx.currentTime);
    gain.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + 0.22);
    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start();
    osc.stop(ctx.currentTime + 0.24);
  } catch {
    /* 忽略浏览器音频策略限制 */
  }
}

async function refreshBadges() {
  if (!hasRoleSession('MERCHANT')) {
    pendingOrders.value = 0;
    imUnread.value = 0;
    return;
  }
  const [ordRes, sessRes, tickRes] = await Promise.allSettled([
    apiMerchantOrders('PAID', 1, 20),
    apiImSessions(),
    apiImTickets('PENDING'),
  ]);
  if (ordRes.status === 'fulfilled') {
    const ov: any = ordRes.value;
    const records: any[] = Array.isArray(ov?.records) ? ov.records : [];
    pendingOrders.value = Number(ov?.total ?? records.length);
    if (!paidBaselineReady) {
      records.forEach((r) => {
        const id = Number(r?.id || 0);
        if (id > 0) {
          seenPaidOrderIds.add(id);
          if (id > baselineMaxPaidId) baselineMaxPaidId = id;
        }
      });
      paidBaselineReady = true;
    } else {
      // 轮询兜底：仅对晚于当前最大基线 ID 且未提醒过的新待接单弹窗，避免积压超 5 笔时逐单接单误报旧单
      for (const r of records) {
        const id = Number(r?.id || 0);
        if (id > baselineMaxPaidId && !seenPaidOrderIds.has(id)) {
          baselineMaxPaidId = id;
          const payload = { orderId: id, orderNo: r?.orderNo, payAmount: r?.payAmount };
          pushNewOrderPopup(payload);
          window.dispatchEvent(new CustomEvent('waimai:merchant-ws', { detail: { type: 'NEW_ORDER', msg: payload } }));
        }
      }
    }
  }
  let unread = 0;
  if (sessRes.status === 'fulfilled' && Array.isArray(sessRes.value)) {
    unread += sessRes.value.reduce((s: number, x: any) => s + Number(x.unread || 0), 0);
  }
  if (tickRes.status === 'fulfilled' && Array.isArray(tickRes.value)) {
    unread += tickRes.value.length;
  }
  imUnread.value = unread;
}

function connectWs() {
  if (wsConnected || !hasRoleSession('MERCHANT')) return;
  const ws = getSharedWs();
  wsConnected = true;
  wsUnsubList = [
    ws.on('NEW_ORDER', (msg: any) => {
      pushNewOrderPopup({
        orderId: msg?.orderId ?? msg?.id,
        orderNo: msg?.orderNo,
        payAmount: msg?.payAmount,
      });
      refreshBadges();
      window.dispatchEvent(new CustomEvent('waimai:merchant-ws', { detail: { type: 'NEW_ORDER', msg } }));
    }),
    ws.on('ORDER_STATUS', (msg: any) => {
      const nextStatus = msg?.to || msg?.status;
      if (nextStatus === 'PAID') {
        pushNewOrderPopup({
          orderId: msg?.orderId ?? msg?.id,
          orderNo: msg?.orderNo,
          payAmount: msg?.payAmount,
        });
      }
      refreshBadges();
      window.dispatchEvent(new CustomEvent('waimai:merchant-ws', { detail: { type: 'ORDER_STATUS', msg } }));
    }),
    ws.on('IM_MESSAGE', (msg: any) => {
      refreshBadges();
      window.dispatchEvent(new CustomEvent('waimai:merchant-ws', { detail: { type: 'IM_MESSAGE', msg } }));
      if (route.path !== '/im') {
        playChime();
        ElNotification({
          title: '收到新的顾客/骑手消息',
          message: '点击查看并回复三方订单会话',
          type: 'info',
          duration: 4500,
          onClick: () => router.push('/im'),
        });
      }
    }),
    ws.on('TICKET_UPDATE', (msg: any) => {
      refreshBadges();
      window.dispatchEvent(new CustomEvent('waimai:merchant-ws', { detail: { type: 'TICKET_UPDATE', msg } }));
      if (route.path !== '/im') {
        playChime();
        ElNotification({
          title: '有新的售后工单动态',
          message: '顾客发起或更新了售后退款/赔偿工单，请及时处理',
          type: 'warning',
          duration: 5000,
          onClick: () => router.push('/im'),
        });
      }
    }),
  ];
}

function disconnectWs() {
  wsUnsubList.forEach((off) => off());
  wsUnsubList = [];
  wsConnected = false;
  closeSharedWs();
}

function syncAuth() {
  loggedIn.value = hasRoleSession('MERCHANT');
}

watch(() => route.fullPath, syncAuth, { immediate: true });

const showShell = computed(() => route.path !== '/login' && loggedIn.value);
const avatarChar = computed(() => (shopName.value ? shopName.value.slice(0, 1) : '商'));

async function loadShopInfo() {
  if (!hasRoleSession('MERCHANT')) return;
  try {
    const data: any = await get('/merchant/shop/info');
    shopName.value = data?.shopName || '';
  } catch {
    /* 忽略店铺信息拉取失败 */
  }
}

watch(
  showShell,
  async (visible) => {
    if (visible) {
      loadShopInfo();
      refreshBadges();
      connectWs();
      await nextTick();
      requestAnimationFrame(() => syncNavDroplet(false));
    } else {
      shopName.value = '';
      pendingOrders.value = 0;
      imUnread.value = 0;
      paidBaselineReady = false;
      baselineMaxPaidId = 0;
      seenPaidOrderIds.clear();
      clearAllNewOrderPopups();
      disconnectWs();
      destroyNavDroplet();
    }
  },
  { immediate: true }
);

watch(() => route.path, async () => {
  if (showShell.value) {
    refreshBadges();
    await nextTick();
    requestAnimationFrame(() => syncNavDroplet(true));
  }
});

const pwdDialogVisible = ref(false);
const pwdSubmitting = ref(false);
const pwdForm = ref({ oldPassword: '', newPassword: '', confirmPassword: '' });

async function submitChangePassword() {
  if (!pwdForm.value.oldPassword || pwdForm.value.newPassword.length < 6) {
    ElMessage.warning('请输入原密码，且新密码至少 6 位');
    return;
  }
  if (pwdForm.value.newPassword !== pwdForm.value.confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致');
    return;
  }
  pwdSubmitting.value = true;
  try {
    await apiChangePassword(pwdForm.value.oldPassword, pwdForm.value.newPassword);
    pwdDialogVisible.value = false;
    clearAuth();
    syncAuth();
    ElMessage.success('密码修改成功，请使用新密码重新登录');
    router.replace('/login');
  } catch (e: any) {
    ElMessage.error(e?.message || '修改失败');
  } finally {
    pwdSubmitting.value = false;
  }
}

async function handleCommand(cmd: string) {
  if (cmd === 'shop') {
    router.push('/shop');
    return;
  }
  if (cmd === 'password') {
    pwdForm.value = { oldPassword: '', newPassword: '', confirmPassword: '' };
    pwdDialogVisible.value = true;
    return;
  }
  if (cmd === 'logout') {
    try {
      await ElMessageBox.confirm('确定要退出当前商户账号吗？', '退出登录', {
        type: 'warning',
        confirmButtonText: '确认退出',
        cancelButtonText: '取消',
      });
    } catch {
      return;
    }
    closeSharedWs();
    await logoutServer();
    await router.replace('/login');
    syncAuth();
  }
}

function onRefreshBadgesEvent() {
  if (showShell.value) refreshBadges();
}

function onShopUpdatedEvent() {
  if (showShell.value) loadShopInfo();
}

onMounted(() => {
  unsubTheme = subscribeTheme(({ resolved }) => {
    resolvedTheme.value = resolved;
  });
  window.addEventListener('storage', syncAuth);
  window.addEventListener('waimai:merchant-badges', onRefreshBadgesEvent);
  window.addEventListener('waimai:merchant-shop-updated', onShopUpdatedEvent);
  pollTimer = window.setInterval(() => {
    if (showShell.value) refreshBadges();
  }, 15000);
});

onUnmounted(() => {
  unsubTheme?.();
  destroyNavDroplet();
  clearAllNewOrderPopups();
  window.removeEventListener('storage', syncAuth);
  window.removeEventListener('waimai:merchant-badges', onRefreshBadgesEvent);
  window.removeEventListener('waimai:merchant-shop-updated', onShopUpdatedEvent);
  if (pollTimer) clearInterval(pollTimer);
  if (sharedAudioCtx && sharedAudioCtx.state !== 'closed') {
    sharedAudioCtx.close().catch(() => {});
    sharedAudioCtx = null;
  }
  disconnectWs();
});
</script>

<style scoped>
.apple-shell {
  height: 100vh;
  padding: 12px;
  gap: 14px;
  background: var(--app-bg-page);
  overflow: hidden;
}

.apple-aside {
  border-radius: 26px;
  display: flex;
  flex-direction: column;
  user-select: none;
  overflow: hidden;
}

.aside-footer {
  padding: 10px 12px 12px;
  border-top: 1px solid var(--app-separator);
}

.theme-toggle-pill {
  width: 100%;
  height: 38px;
  padding: 0 12px;
  border-radius: 14px;
  border: 1px solid var(--app-separator);
  background: var(--app-bg-subtle);
  color: var(--app-text-primary);
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  cursor: pointer;
  transition: background-color 0.16s ease, transform 0.14s ease;
}

.theme-toggle-pill:hover {
  background: var(--app-accent-soft);
  color: var(--app-accent);
}

.theme-toggle-ico {
  font-size: 15px;
  line-height: 1;
}

.brand {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 18px 18px 14px;
}

.brand-badge {
  width: 36px;
  height: 36px;
  border-radius: 10px;
  background: linear-gradient(145deg, #ff8533, #ff6a00);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 4px 12px rgba(255, 106, 0, 0.28);
  flex-shrink: 0;
}

.menu-label {
  flex: 1;
}

.menu-badge {
  margin-left: auto;
  min-width: 18px;
  height: 18px;
  padding: 0 6px;
  border-radius: 999px;
  background: #ff3b30;
  color: #fff;
  font-size: 11px;
  font-weight: 600;
  line-height: 18px;
  text-align: center;
  font-variant-numeric: tabular-nums;
}

.brand-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.brand-sub {
  font-size: 11px;
  color: var(--app-text-tertiary);
  margin-top: 2px;
  letter-spacing: 0.01em;
}

.nav-scroll {
  position: relative;
  flex: 1;
  overflow-y: auto;
  padding: 4px 10px 18px;
}

.nav-group-label {
  position: relative;
  z-index: 1;
  font-size: 11px;
  font-weight: 600;
  color: var(--app-text-tertiary);
  padding: 12px 12px 5px;
  letter-spacing: 0.02em;
}

.apple-menu {
  position: relative;
  z-index: 1;
  border-right: none !important;
  background: transparent !important;
}

.apple-menu :deep(.el-menu-item) {
  height: 38px;
  line-height: 38px;
  border-radius: 10px;
  margin-bottom: 2px;
  padding: 0 12px !important;
  color: var(--app-text-secondary);
  font-size: 13.5px;
  font-weight: 500;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.apple-menu :deep(.el-menu-item .el-icon) {
  font-size: 16px;
  margin-right: 10px;
  color: var(--app-text-tertiary);
  transition: color 0.16s ease;
}

.apple-menu :deep(.el-menu-item:hover:not(.is-active)) {
  background: var(--app-bg-subtle) !important;
  color: var(--app-text-primary);
}

.apple-menu :deep(.el-menu-item:hover .el-icon) {
  color: var(--app-text-primary);
}

.apple-menu :deep(.el-menu-item.is-active) {
  background: transparent !important;
  color: var(--app-accent) !important;
  font-weight: 600;
}

.apple-menu :deep(.el-menu-item.is-active .el-icon) {
  color: var(--app-accent);
}

.apple-content-wrap {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.apple-header {
  height: 58px !important;
  border-radius: 20px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 0 22px !important;
  z-index: 10;
}

.page-heading {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
}

.header-right {
  display: inline-flex;
  align-items: center;
  gap: 12px;
}

.ann-header-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 36px;
  padding: 0 13px;
  border-radius: 999px;
  border: 1px solid var(--app-separator);
  background: var(--app-accent-soft);
  color: var(--app-accent);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 0.16s ease, border-color 0.16s ease;
}

.ann-header-btn:hover {
  background: var(--app-accent-soft-hover);
}

.ann-header-badge {
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  background: #ff3b30;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  line-height: 18px;
  text-align: center;
}

.account-pill {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 12px 4px 5px;
  border-radius: 999px;
  background: var(--app-bg-subtle);
  border: 1px solid var(--app-separator);
  cursor: pointer;
  transition: background-color 0.16s ease;
}

.account-pill:hover {
  background: var(--app-accent-soft);
}

.account-avatar {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  background: linear-gradient(145deg, #ff8533, #ff6a00);
  color: #fff;
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.account-name {
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text-primary);
}

.account-chevron {
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.apple-main {
  flex: 1;
  overflow-y: auto;
  padding: 4px 2px 24px !important;
  background: transparent;
}

.main-inner {
  max-width: 1440px;
  margin: 0 auto;
}
.brand-badge--svg {
  background: transparent !important;
  box-shadow: none !important;
  width: 38px !important;
  height: 38px !important;
  filter: drop-shadow(0 4px 10px rgba(234, 88, 12, 0.26));
}

/* ---------- 右下角新订单 5 秒浮层弹窗 ---------- */
.new-order-dock {
  position: fixed;
  right: 24px;
  bottom: 24px;
  z-index: 3200;
  display: flex;
  flex-direction: column;
  gap: 12px;
  width: 344px;
  max-width: calc(100vw - 32px);
  pointer-events: none;
}

.new-order-card {
  position: relative;
  pointer-events: auto;
  overflow: hidden;
  padding: 14px 16px 16px;
  border-radius: 20px;
  border: 1px solid rgba(255, 106, 0, 0.34);
  box-shadow: 0 18px 42px rgba(15, 23, 42, 0.18), 0 4px 12px rgba(255, 106, 0, 0.14);
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}

.new-order-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 22px 48px rgba(15, 23, 42, 0.22), 0 6px 16px rgba(255, 106, 0, 0.20);
}

.noc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.noc-title-wrap {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.noc-pulse {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: var(--app-accent);
  box-shadow: 0 0 0 0 rgba(255, 106, 0, 0.55);
  animation: nocPulse 1.4s ease-out infinite;
}

@keyframes nocPulse {
  0% { box-shadow: 0 0 0 0 rgba(255, 106, 0, 0.55); }
  70% { box-shadow: 0 0 0 9px rgba(255, 106, 0, 0); }
  100% { box-shadow: 0 0 0 0 rgba(255, 106, 0, 0); }
}

.noc-title {
  font-size: 14.5px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.noc-pickup {
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--app-accent);
  color: #ffffff;
  font-size: 12px;
  font-weight: 800;
}

.noc-close {
  width: 24px;
  height: 24px;
  border: none;
  border-radius: 50%;
  background: var(--app-bg-subtle);
  color: var(--app-text-tertiary);
  font-size: 15px;
  line-height: 1;
  cursor: pointer;
  display: grid;
  place-items: center;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.noc-close:hover {
  background: var(--app-accent-soft);
  color: var(--app-accent);
}

.noc-body {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.noc-meta {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.noc-order-no {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text-secondary);
}

.noc-amount {
  font-size: 17px;
  font-weight: 800;
  color: var(--app-accent);
}

.noc-sub {
  font-size: 12px;
  font-weight: 500;
  color: var(--app-accent);
}

.noc-progress-track {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 3px;
  background: var(--app-bg-subtle);
}

.noc-progress-bar {
  height: 100%;
  width: 100%;
  transform-origin: left center;
  background: linear-gradient(90deg, #ff8a00, #ff5500);
  animation-name: nocShrink;
  animation-timing-function: linear;
  animation-fill-mode: forwards;
}

.noc-progress-bar.is-paused {
  animation-play-state: paused;
}

@keyframes nocShrink {
  from { transform: scaleX(1); }
  to { transform: scaleX(0); }
}

.new-order-pop-enter-active {
  transition: opacity 0.38s ease, transform 0.44s cubic-bezier(0.16, 1, 0.3, 1);
}

.new-order-pop-leave-active {
  transition: opacity 0.32s ease, transform 0.34s cubic-bezier(0.4, 0, 1, 1);
}

.new-order-pop-enter-from,
.new-order-pop-leave-to {
  opacity: 0;
  transform: translate3d(24px, 16px, 0) scale(0.96);
}
</style>
