<template>
  <div class="msg-center">
    <!-- 顶部栏：仿美团消息中心 + Apple 毛玻璃质感 -->
    <header class="mc-header">
      <div class="mc-title-group">
        <h1 class="mc-title">消息</h1>
        <span v-if="totalUnread > 0" class="mc-unread-pill">{{ totalUnread }} 条未读</span>
      </div>
      <div class="mc-actions">
        <button
          type="button"
          class="mc-icon-btn mc-icon-btn--ann"
          aria-label="平台公告箱"
          title="平台公告箱"
          @click="openAnnouncements"
        >
          <van-icon name="volume-o" size="20" />
          <span v-if="annUnread > 0" class="mc-ann-badge">{{ annUnread > 99 ? '99+' : annUnread }}</span>
        </button>
        <button
          type="button"
          class="mc-icon-btn"
          aria-label="全部已读"
          title="一键清除未读"
          @click="markAllRead"
        >
          <van-icon name="brush-o" size="20" />
        </button>
        <button
          type="button"
          class="mc-icon-btn mc-icon-btn--ai"
          aria-label="AI 智能客服"
          title="进入 AI 智能客服"
          @click="router.push('/chat')"
        >
          <van-icon name="service-o" size="20" />
        </button>
      </div>
    </header>

    <div class="mc-body">
      <!-- 顶部置顶：AI 智能客服入口卡片 -->
      <section class="ai-entry-card" @click="router.push('/chat')">
        <div class="ai-entry-avatar">
          <van-icon name="service-o" size="22" />
        </div>
        <div class="ai-entry-main">
          <div class="ai-entry-top">
            <span class="ai-entry-name">小饿 AI 智能客服</span>
            <span class="ai-online-tag">24h 在线</span>
          </div>
          <p class="ai-entry-sub">{{ aiPreviewText }}</p>
        </div>
        <span class="ai-entry-cta">
          去提问
          <van-icon name="arrow" size="12" />
        </span>
      </section>

      <!-- 双列柔和分色卡片区（参考美团消息中心顶部 Bento 卡片） -->
      <section class="bento-grid">
        <div class="bento-col-left">
          <!-- 订单动态 -->
          <div class="bento-card bento-card--blue" @click="goLatestOrder">
            <div class="bento-head">
              <span class="bento-title bento-title--blue">订单动态</span>
              <span v-if="hasActiveOrder" class="red-dot"></span>
              <van-icon name="arrow" size="12" class="bento-arrow" />
            </div>
            <div class="bento-order-row">
              <div class="bento-sq-icon bento-sq-icon--orange">
                <van-icon name="shop-o" size="18" />
              </div>
              <div class="bento-text">
                <div class="bento-item-title">{{ latestOrderTitle }}</div>
                <div class="bento-item-sub">{{ latestOrderSub }}</div>
              </div>
            </div>
          </div>

          <!-- 吃货福利 -->
          <div class="bento-card bento-card--cream" @click="router.push('/coupon-hall')">
            <div class="bento-head">
              <span class="bento-title bento-title--amber">吃货福利</span>
              <van-icon name="arrow" size="12" class="bento-arrow" />
            </div>
            <div class="bento-cream-sub">
              {{ usableCouponCount > 0 ? `当前有 ${usableCouponCount} 张可用神券，点击领更多` : '领券大厅每日发券，点餐更划算' }}
            </div>
          </div>
        </div>

        <!-- 右列：服务提醒 -->
        <div class="bento-card bento-card--pink">
          <div class="bento-head" @click="router.push('/tickets')">
            <span class="bento-title bento-title--rose">服务提醒</span>
            <span v-if="pendingTicketCount > 0" class="red-dot"></span>
            <van-icon name="arrow" size="12" class="bento-arrow" />
          </div>

          <div class="remind-list">
            <div class="remind-row" @click="router.push('/tickets')">
              <span class="remind-icon remind-icon--blue">
                <van-icon name="records-o" size="15" />
              </span>
              <div class="bento-text">
                <div class="bento-item-title">售后工单</div>
                <div class="bento-item-sub">{{ ticketSummary }}</div>
              </div>
            </div>

            <div class="remind-row" @click="router.push('/coupons')">
              <span class="remind-icon remind-icon--rose">
                <van-icon name="coupon-o" size="15" />
              </span>
              <div class="bento-text">
                <div class="bento-item-title">我的优惠券</div>
                <div class="bento-item-sub">{{ usableCouponCount > 0 ? `${usableCouponCount} 张待使用` : '暂无可用券' }}</div>
              </div>
            </div>

            <div class="remind-row" @click="router.push('/orders')">
              <span class="remind-icon remind-icon--amber">
                <van-icon name="logistics" size="15" />
              </span>
              <div class="bento-text">
                <div class="bento-item-title">配送与订单</div>
                <div class="bento-item-sub">{{ orderCountSub }}</div>
              </div>
            </div>
          </div>
        </div>
      </section>

      <!-- 会话列表区 -->
      <section class="chat-list-panel">
        <!-- 已结束聊天分组行（绿色时钟图标，与参考图一致，点击展开仍可查看全部历史记录） -->
        <template v-if="closedSessions.length">
          <div class="chat-row chat-row--folder" @click="showClosed = !showClosed">
            <div class="chat-avatar chat-avatar--closed">
              <van-icon name="clock" size="22" />
            </div>
            <div class="chat-row-main">
              <div class="chat-row-top">
                <span class="chat-row-name">已结束聊天</span>
                <span class="chat-row-time">{{ formatShortTime(closedSessions[0]?.lastMsgAt) }}</span>
              </div>
              <div class="chat-row-bottom">
                <span class="chat-row-preview">
                  共 {{ closedSessions.length }} 条历史会话（记录已永久保存，{{ showClosed ? '点击收起' : '点击查看' }}）
                </span>
                <span v-if="closedUnread > 0" class="unread-dot">{{ closedUnread > 99 ? '99+' : closedUnread }}</span>
                <van-icon :name="showClosed ? 'arrow-up' : 'arrow-down'" size="12" class="folder-chevron" />
              </div>
            </div>
          </div>

          <div v-if="showClosed" class="closed-group">
            <div
              class="chat-row chat-row--closed-item"
              v-for="s in closedSessions"
              :key="s.id"
              @click="openSession(s)"
            >
              <div class="chat-avatar">
                <img v-if="s.merchantLogo" :src="s.merchantLogo" :alt="s.merchantName" class="avatar-img" />
                <span v-else class="avatar-fallback">{{ (s.merchantName || '商').slice(0, 1) }}</span>
              </div>
              <div class="chat-row-main">
                <div class="chat-row-top">
                  <span class="chat-row-name">
                    {{ s.merchantName || '商家' }}
                    <span class="mini-tag mini-tag--muted">已结束</span>
                  </span>
                  <span class="chat-row-time">{{ formatShortTime(s.lastMsgAt) }}</span>
                </div>
                <div class="chat-row-bottom">
                  <span class="chat-row-preview">{{ s.lastMsg || '点击查看历史聊天记录' }}</span>
                  <span v-if="s.unread" class="unread-dot">{{ s.unread > 99 ? '99+' : s.unread }}</span>
                </div>
              </div>
            </div>
          </div>
        </template>

        <!-- 活跃中的商家/骑手会话（支付后至送达 15 天内均可随时沟通） -->
        <div
          class="chat-row"
          v-for="s in activeSessions"
          :key="s.id"
          @click="openSession(s)"
        >
          <div class="chat-avatar">
            <img v-if="s.merchantLogo" :src="s.merchantLogo" :alt="s.merchantName" class="avatar-img" />
            <span v-else class="avatar-fallback">{{ (s.merchantName || '商').slice(0, 1) }}</span>
          </div>
          <div class="chat-row-main">
            <div class="chat-row-top">
              <span class="chat-row-name">
                <span class="name-ellipsis">{{ s.merchantName || '商家' }}</span>
                <span v-if="s.riderName" class="mini-tag mini-tag--rider">含骑手</span>
              </span>
              <span class="chat-row-time">{{ formatShortTime(s.lastMsgAt) }}</span>
            </div>
            <div class="chat-row-bottom">
              <span class="chat-row-preview">{{ s.lastMsg || defaultPreview(s) }}</span>
              <span v-if="s.unread" class="unread-dot">{{ s.unread > 99 ? '99+' : s.unread }}</span>
            </div>
          </div>
        </div>

        <div v-if="!loading && !sessions.length" class="empty-wrap">
          <van-empty description="还没有商家或骑手聊天记录" :image-size="68">
            <van-button size="small" round type="primary" color="var(--wm-primary)" @click="router.push('/orders')">
              去订单联系商家 / 骑手
            </van-button>
          </van-empty>
        </div>
      </section>
    </div>

    <UserAnnouncementDrawer ref="annDrawerRef" @unread-change="onAnnUnreadChange" />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { getSharedWs } from '@waimai/shared';
import {
  apiAiHistory,
  apiImMarkAllRead,
  apiImSessions,
  apiImTickets,
  apiMyCoupons,
  apiMyOrders,
  apiReadAll,
} from '@/api';
import UserAnnouncementDrawer from '@/components/UserAnnouncementDrawer.vue';

const router = useRouter();
const loading = ref(true);
const sessions = ref<any[]>([]);
const orders = ref<any[]>([]);
const tickets = ref<any[]>([]);
const coupons = ref<any[]>([]);
const lastAiMsg = ref('');
const showClosed = ref(false);
const annUnread = ref(0);
const annDrawerRef = ref<InstanceType<typeof UserAnnouncementDrawer> | null>(null);

function openAnnouncements() {
  annDrawerRef.value?.open();
}

function onAnnUnreadChange(count: number) {
  annUnread.value = count;
}

const ORDER_STATUS_TEXT: Record<string, string> = {
  PENDING_PAYMENT: '待支付',
  PAID: '已支付待接单',
  ACCEPTED: '商家备餐中',
  WAITING_PICKUP: '待骑手取餐',
  DELIVERING: '骑手配送中',
  DELIVERED: '已送达',
  CANCELLED: '已取消',
  REFUNDED: '已退款',
};

const activeSessions = computed(() => sessions.value.filter((s) => s.chatOpen !== false));
const closedSessions = computed(() => sessions.value.filter((s) => s.chatOpen === false));
const closedUnread = computed(() =>
  closedSessions.value.reduce((sum, s) => sum + Number(s.unread || 0), 0),
);

const totalUnread = computed(() =>
  sessions.value.reduce((sum, s) => sum + Number(s.unread || 0), 0),
);

const aiPreviewText = computed(() =>
  lastAiMsg.value
    ? lastAiMsg.value.replace(/\*\*/g, '').replace(/\s+/g, ' ').slice(0, 34)
    : '查订单 · 追骑手 · 找附近美食 · 一键申请售后',
);

const latestOrder = computed(() => orders.value[0] || null);
const hasActiveOrder = computed(() =>
  orders.value.some((o) => ['PAID', 'ACCEPTED', 'WAITING_PICKUP', 'DELIVERING'].includes(o.status)),
);
const latestOrderTitle = computed(() =>
  latestOrder.value ? (latestOrder.value.merchantName || `订单 #${latestOrder.value.id}`) : '美食外卖',
);
const latestOrderSub = computed(() => {
  if (!latestOrder.value) return '暂无近期订单';
  return ORDER_STATUS_TEXT[latestOrder.value.status] || latestOrder.value.status;
});

const pendingTicketCount = computed(() =>
  tickets.value.filter((t) => ['PENDING', 'PROCESSING'].includes(t.status)).length,
);
const ticketSummary = computed(() => {
  if (pendingTicketCount.value > 0) return `${pendingTicketCount.value} 笔售后处理中`;
  if (tickets.value.length > 0) return `共 ${tickets.value.length} 笔历史工单`;
  return '暂无售后工单';
});

const usableCouponCount = computed(() => coupons.value.length);

const orderCountSub = computed(() =>
  orders.value.length ? `近期待看 ${orders.value.length} 笔订单` : '查看全部订单',
);

function defaultPreview(s: any) {
  const st = ORDER_STATUS_TEXT[s.orderStatus] || '';
  return st ? `订单${st}，点击与商家/骑手沟通` : '点击进入三方沟通频道';
}

function formatShortTime(raw?: string) {
  if (!raw) return '';
  const dt = new Date(raw.replace(' ', 'T'));
  if (Number.isNaN(dt.getTime())) return raw.slice(5, 16);
  const now = new Date();
  const sameDay =
    dt.getFullYear() === now.getFullYear() &&
    dt.getMonth() === now.getMonth() &&
    dt.getDate() === now.getDate();
  if (sameDay) {
    return `${String(dt.getHours()).padStart(2, '0')}:${String(dt.getMinutes()).padStart(2, '0')}`;
  }
  const diffDays = Math.floor((now.setHours(0, 0, 0, 0) - new Date(dt).setHours(0, 0, 0, 0)) / 86400000);
  if (diffDays === 1) return '昨天';
  if (diffDays > 1 && diffDays < 7) {
    const weeks = ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六'];
    return weeks[dt.getDay()];
  }
  const yy = String(dt.getFullYear()).slice(2);
  const mm = String(dt.getMonth() + 1).padStart(2, '0');
  const dd = String(dt.getDate()).padStart(2, '0');
  return `${yy}/${mm}/${dd}`;
}

function openSession(s: any) {
  router.push(`/im/${s.id}`);
}

function goLatestOrder() {
  if (latestOrder.value?.id) {
    router.push(`/orders/${latestOrder.value.id}`);
  } else {
    router.push('/orders');
  }
}

async function markAllRead() {
  try {
    await Promise.allSettled([apiImMarkAllRead(), apiReadAll()]);
    sessions.value = sessions.value.map((s) => ({ ...s, unread: 0 }));
    window.dispatchEvent(new CustomEvent('waimai:im-unread-refresh'));
    showToast('已全部标为已读');
  } catch {
    showToast('操作失败');
  }
}

async function loadAll() {
  loading.value = true;
  try {
    const [sessRes, orderRes, ticketRes, couponRes, aiRes] = await Promise.allSettled([
      apiImSessions(),
      apiMyOrders(undefined, 1, 10),
      apiImTickets(),
      apiMyCoupons(0),
      apiAiHistory(2),
    ]);
    if (sessRes.status === 'fulfilled') {
      sessions.value = Array.isArray(sessRes.value) ? sessRes.value : [];
      if (closedUnread.value > 0) showClosed.value = true;
    }
    if (orderRes.status === 'fulfilled') {
      const ov: any = orderRes.value;
      orders.value = Array.isArray(ov) ? ov : (ov?.records || []);
    }
    if (ticketRes.status === 'fulfilled') {
      tickets.value = Array.isArray(ticketRes.value) ? ticketRes.value : [];
    }
    if (couponRes.status === 'fulfilled') {
      const cv: any = couponRes.value;
      coupons.value = Array.isArray(cv) ? cv : (cv?.records || []);
    }
    if (aiRes.status === 'fulfilled' && Array.isArray(aiRes.value) && aiRes.value.length) {
      const last = aiRes.value[aiRes.value.length - 1];
      lastAiMsg.value = last?.content || '';
    }
  } finally {
    loading.value = false;
  }
}

let offImMsg: (() => void) | null = null;
let unmounted = false;

onMounted(() => {
  unmounted = false;
  loadAll();
  const ws = getSharedWs();
  offImMsg = ws.on('IM_MESSAGE', () => {
    if (!unmounted) loadAll();
  });
});

onUnmounted(() => {
  unmounted = true;
  offImMsg?.();
  offImMsg = null;
});
</script>

<style scoped>
.msg-center {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: 72px;
}

/* 顶部栏 */
.mc-header {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px 10px;
  background: var(--wm-material-bg);
  backdrop-filter: var(--wm-material-blur);
  -webkit-backdrop-filter: var(--wm-material-blur);
}

.mc-title-group {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.mc-title {
  margin: 0;
  font-size: 21px;
  font-weight: 700;
  color: var(--wm-text-1);
  letter-spacing: -0.02em;
}

.mc-unread-pill {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-size: 11px;
  font-weight: 600;
}

.mc-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.mc-icon-btn {
  width: 36px;
  height: 36px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: var(--wm-text-1);
  display: grid;
  place-items: center;
  cursor: pointer;
}

.mc-icon-btn:active {
  background: var(--wm-bg-fill);
}

.mc-icon-btn--ai {
  background: var(--wm-primary-50);
  color: var(--wm-primary);
}

.mc-icon-btn--ann {
  position: relative;
}

.mc-ann-badge {
  position: absolute;
  top: 0;
  right: 0;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 999px;
  background: #ff3b30;
  color: #fff;
  font-size: 10px;
  font-weight: 700;
  line-height: 16px;
  text-align: center;
}

.mc-body {
  padding: 4px 14px 16px;
}

/* 顶部 AI 智能客服入口卡片 */
.ai-entry-card {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 13px 14px;
  margin-bottom: 12px;
  border-radius: 16px;
  background: linear-gradient(135deg, var(--wm-primary-50) 0%, var(--wm-amber-bg) 100%);
  border: 0.5px solid var(--wm-primary-100);
  cursor: pointer;
  transition: transform 0.16s var(--wm-spring);
}

.ai-entry-card:active {
  transform: scale(0.985);
}

.ai-entry-avatar {
  flex: 0 0 42px;
  width: 42px;
  height: 42px;
  border-radius: 13px;
  background: linear-gradient(145deg, #ff6b4a 0%, #ff3b30 100%);
  color: #fff;
  display: grid;
  place-items: center;
  box-shadow: 0 4px 12px rgba(255, 59, 48, 0.25);
}

.ai-entry-main {
  flex: 1;
  min-width: 0;
}

.ai-entry-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.ai-entry-name {
  font-size: 15px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.ai-online-tag {
  padding: 1px 6px;
  border-radius: 999px;
  background: rgba(52, 199, 89, 0.14);
  color: #1b7f4c;
  font-size: 10px;
  font-weight: 600;
}

.ai-entry-sub {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--wm-text-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ai-entry-cta {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 6px 11px;
  border-radius: 999px;
  background: var(--wm-bg-card);
  color: var(--wm-primary);
  font-size: 12px;
  font-weight: 600;
  box-shadow: 0 2px 6px rgba(255, 59, 48, 0.12);
}

/* 双列柔和分色 Bento 卡片（美团消息中心风格） */
.bento-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.08fr);
  gap: 10px;
  margin-bottom: 14px;
  max-width: 100%;
  overflow: hidden;
}

.bento-col-left {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}

.bento-card {
  border-radius: 15px;
  padding: 12px;
  cursor: pointer;
  min-width: 0;
  overflow: hidden;
  box-sizing: border-box;
  transition: transform 0.16s var(--wm-spring);
}

.bento-card:active {
  transform: scale(0.985);
}

.bento-card--blue {
  background: linear-gradient(180deg, rgba(36, 104, 242, 0.11) 0%, rgba(36, 104, 242, 0.05) 100%);
  border: 0.5px solid var(--wm-border);
}

.bento-card--cream {
  background: linear-gradient(180deg, var(--wm-amber-bg) 0%, rgba(255, 149, 0, 0.05) 100%);
  border: 0.5px solid var(--wm-border);
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
}

.bento-card--pink {
  background: linear-gradient(180deg, var(--wm-primary-50) 0%, rgba(255, 59, 48, 0.04) 100%);
  border: 0.5px solid var(--wm-border);
  display: flex;
  flex-direction: column;
}

.bento-head {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-bottom: 8px;
}

.bento-title {
  font-size: 13.5px;
  font-weight: 700;
}

.bento-title--blue { color: #2468f2; }
.bento-title--amber { color: #c46b00; }
.bento-title--rose { color: #e03c31; }

.bento-arrow {
  color: var(--wm-text-4);
  margin-left: 1px;
}

.red-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #ff3b30;
}

.bento-order-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.bento-sq-icon {
  flex: 0 0 32px;
  width: 32px;
  height: 32px;
  border-radius: 9px;
  display: grid;
  place-items: center;
}

.bento-sq-icon--orange {
  background: var(--wm-amber-bg);
  color: var(--wm-amber);
}

.bento-cream-sub {
  font-size: 11.5px;
  color: var(--wm-text-3);
  line-height: 1.45;
}

.remind-list {
  display: flex;
  flex-direction: column;
  gap: 9px;
  flex: 1;
  justify-content: space-between;
}

.remind-row {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
}

.remind-icon {
  flex: 0 0 28px;
  width: 28px;
  height: 28px;
  border-radius: 8px;
  display: grid;
  place-items: center;
  color: #fff;
}

.remind-icon--blue { background: #3b82f6; }
.remind-icon--rose { background: #ff4d6d; }
.remind-icon--amber { background: #f59e0b; }

.bento-text {
  flex: 1;
  min-width: 0;
}

.bento-item-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.bento-item-sub {
  margin-top: 1px;
  font-size: 11px;
  color: var(--wm-text-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 会话消息列表（高洁净度白底行） */
.chat-list-panel {
  display: flex;
  flex-direction: column;
}

.chat-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 2px;
  border-bottom: 0.5px solid var(--wm-hairline);
  cursor: pointer;
  transition: background-color 0.14s ease;
}

.chat-row:last-child {
  border-bottom: none;
}

.chat-row:active {
  background: rgba(60, 60, 67, 0.04);
  border-radius: 10px;
}

.chat-row--closed-item {
  padding-left: 10px;
  opacity: 0.86;
}

.closed-group {
  background: var(--wm-bg-fill);
  border-radius: 12px;
  padding: 2px 8px;
  margin-bottom: 6px;
}

.chat-avatar {
  flex: 0 0 46px;
  width: 46px;
  height: 46px;
  border-radius: 12px;
  overflow: hidden;
  background: linear-gradient(145deg, #ff7a59, #ff3b30);
  display: grid;
  place-items: center;
  color: #fff;
  font-size: 17px;
  font-weight: 700;
}

.chat-avatar--closed {
  background: linear-gradient(145deg, #4cd964, #28b946);
  box-shadow: 0 3px 10px rgba(52, 199, 89, 0.22);
}

.avatar-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.avatar-fallback {
  line-height: 1;
}

.chat-row-main {
  flex: 1;
  min-width: 0;
}

.chat-row-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.chat-row-name {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--wm-text-1);
}

.name-ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mini-tag {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 600;
}

.mini-tag--rider {
  background: var(--wm-mint-bg);
  color: var(--wm-mint-text);
}

.mini-tag--muted {
  background: var(--wm-bg-fill);
  color: var(--wm-text-3);
}

.chat-row-time {
  flex-shrink: 0;
  font-size: 11.5px;
  color: var(--wm-text-4);
  font-variant-numeric: tabular-nums;
}

.chat-row-bottom {
  margin-top: 4px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.chat-row-preview {
  flex: 1;
  min-width: 0;
  font-size: 13px;
  color: var(--wm-text-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.unread-dot {
  flex-shrink: 0;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  background: #ff3b30;
  color: #fff;
  font-size: 10.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-variant-numeric: tabular-nums;
}

.folder-chevron {
  color: var(--wm-text-4);
  flex-shrink: 0;
}

.empty-wrap {
  padding: 24px 0 8px;
}
</style>
