<template>
  <div class="rider-msg-page">
    <!-- 顶部毛玻璃导航栏 -->
    <header class="rm-header">
      <div class="rm-title-group">
        <h1 class="rm-title">消息</h1>
        <span v-if="totalUnread > 0" class="rm-unread-pill">{{ totalUnread }} 条未读</span>
      </div>
      <div class="rm-header-actions">
        <button
          type="button"
          class="rm-icon-btn rm-ann-btn"
          aria-label="平台公告箱"
          title="平台公告箱"
          @click="openAnnouncements"
        >
          <van-icon name="volume-o" size="20" />
          <span v-if="annUnread > 0" class="rm-ann-badge">{{ annUnread > 99 ? '99+' : annUnread }}</span>
        </button>
        <button
          type="button"
          class="rm-icon-btn"
          aria-label="全部已读"
          title="一键清除未读"
          @click="markAllRead"
        >
          <van-icon name="brush-o" size="20" />
        </button>
      </div>
    </header>

    <div class="rm-body">
      <!-- 双列柔和分色概览卡 -->
      <section class="rm-bento">
        <div class="rm-card rm-card--mint" @click="router.push('/delivering')">
          <div class="rm-card-head">
            <span class="rm-card-title rm-card-title--mint">活跃配送沟通</span>
            <van-icon name="arrow" size="12" class="rm-arrow" />
          </div>
          <div class="rm-card-num">{{ activeSessions.length }}</div>
          <div class="rm-card-sub">送达后 15 天内均可随时联系</div>
        </div>

        <div class="rm-card rm-card--amber" @click="showTickets = true">
          <div class="rm-card-head">
            <span class="rm-card-title rm-card-title--amber">关联售后工单</span>
            <span v-if="pendingTickets.length" class="red-dot"></span>
            <van-icon name="arrow" size="12" class="rm-arrow" />
          </div>
          <div class="rm-card-num">{{ tickets.length }}</div>
          <div class="rm-card-sub">
            {{ pendingTickets.length ? `${pendingTickets.length} 笔待商家处理（只读）` : '暂无待处理工单' }}
          </div>
        </div>
      </section>

      <!-- 会话列表 -->
      <section class="rm-list">
        <!-- 已结束聊天分组 -->
        <template v-if="closedSessions.length">
          <div class="chat-row" @click="showClosed = !showClosed">
            <div class="chat-avatar chat-avatar--closed">
              <van-icon name="clock" size="21" />
            </div>
            <div class="chat-main">
              <div class="chat-top">
                <span class="chat-name">已结束聊天</span>
                <span class="chat-time">{{ formatShortTime(closedSessions[0]?.lastMsgAt) }}</span>
              </div>
              <div class="chat-bottom">
                <span class="chat-preview">
                  共 {{ closedSessions.length }} 条历史会话（记录永久保存，{{ showClosed ? '收起' : '展开查看' }}）
                </span>
                <van-icon :name="showClosed ? 'arrow-up' : 'arrow-down'" size="12" class="rm-arrow" />
              </div>
            </div>
          </div>

          <div v-if="showClosed" class="closed-group">
            <div
              class="chat-row chat-row--closed"
              v-for="s in closedSessions"
              :key="s.id"
              @click="openChat(s)"
            >
              <div class="chat-avatar">
                <img v-if="s.merchantLogo" :src="s.merchantLogo" :alt="s.merchantName" class="avatar-img" />
                <span v-else>{{ (s.merchantName || '商').slice(0, 1) }}</span>
              </div>
              <div class="chat-main">
                <div class="chat-top">
                  <span class="chat-name">
                    <span class="ellipsis">{{ s.merchantName || '商家' }}</span>
                    <span class="mini-tag mini-tag--muted">已结束</span>
                  </span>
                  <span class="chat-time">{{ formatShortTime(s.lastMsgAt) }}</span>
                </div>
                <div class="chat-bottom">
                  <span class="chat-preview">{{ s.lastMsg || '点击查看历史记录' }}</span>
                </div>
              </div>
            </div>
          </div>
        </template>

        <!-- 活跃会话 -->
        <div
          class="chat-row"
          v-for="s in activeSessions"
          :key="s.id"
          @click="openChat(s)"
        >
          <div class="chat-avatar">
            <img v-if="s.merchantLogo" :src="s.merchantLogo" :alt="s.merchantName" class="avatar-img" />
            <span v-else>{{ (s.merchantName || '商').slice(0, 1) }}</span>
          </div>
          <div class="chat-main">
            <div class="chat-top">
              <span class="chat-name">
                <span class="ellipsis">{{ s.merchantName || '商家' }}</span>
                <span v-if="s.customerName" class="mini-tag">{{ s.customerName }}</span>
              </span>
              <span class="chat-time">{{ formatShortTime(s.lastMsgAt) }}</span>
            </div>
            <div class="chat-bottom">
              <span class="chat-preview">{{ s.lastMsg || defaultPreview(s) }}</span>
              <span v-if="s.unread" class="unread-dot">{{ s.unread > 99 ? '99+' : s.unread }}</span>
            </div>
          </div>
        </div>

        <div v-if="!loading && !sessions.length" class="rm-empty">
          <van-empty description="还没有订单沟通消息" :image-size="68">
            <van-button size="small" round type="primary" color="var(--rider-primary)" @click="router.push('/delivering')">
              查看进行中订单
            </van-button>
          </van-empty>
        </div>
      </section>
    </div>

    <!-- 关联工单只读抽屉 -->
    <van-popup v-model:show="showTickets" position="bottom" round :style="{ maxHeight: '72%' }">
      <div class="ticket-sheet">
        <div class="sheet-title">关联售后工单（骑手只读）</div>
        <div v-if="tickets.length" class="sheet-list">
          <div class="sheet-item" v-for="t in tickets" :key="t.id" @click="goTicketOrder(t)">
            <div class="si-top">
              <span class="si-type">{{ t.typeText }} · ¥{{ t.amount ?? 0 }}</span>
              <span class="si-status">{{ t.statusText }}</span>
            </div>
            <div class="si-reason">{{ t.reason }}</div>
            <div class="si-foot">
              <span>单号 {{ t.orderNo || `#${t.orderId}` }}</span>
              <span>{{ formatDateTime(t.createdAt) }}</span>
            </div>
          </div>
        </div>
        <van-empty v-else description="暂无关联售后工单" :image-size="56" />
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { formatDateTime } from '@waimai/shared';
import { apiImMarkAllRead, apiImSessions, apiImTickets, apiAnnouncements } from '@/api';

const router = useRouter();
const loading = ref(true);
const sessions = ref<any[]>([]);
const tickets = ref<any[]>([]);
const showClosed = ref(false);
const showTickets = ref(false);
const annUnread = ref(0);

function openAnnouncements() {
  window.dispatchEvent(new CustomEvent('waimai:rider-open-announcements'));
}

function onAnnUnread(e: Event) {
  annUnread.value = Number((e as CustomEvent).detail || 0);
}

const STATUS_MAP: Record<string, string> = {
  PAID: '待接单',
  ACCEPTED: '商家备餐中',
  WAITING_PICKUP: '待取餐',
  DELIVERING: '配送中',
  DELIVERED: '已送达',
  CANCELLED: '已取消',
  REFUNDED: '已退款',
};

const activeSessions = computed(() => sessions.value.filter((s) => s.chatOpen !== false));
const closedSessions = computed(() => sessions.value.filter((s) => s.chatOpen === false));
const pendingTickets = computed(() =>
  tickets.value.filter((t) => ['PENDING', 'PROCESSING'].includes(t.status)),
);
const totalUnread = computed(() =>
  sessions.value.reduce((sum, s) => sum + Number(s.unread || 0), 0),
);

function defaultPreview(s: any) {
  const st = STATUS_MAP[s.orderStatus] || '';
  return st ? `订单${st} · 点击与顾客/商家沟通` : '点击进入三方订单沟通';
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
    return ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六'][dt.getDay()];
  }
  return `${String(dt.getFullYear()).slice(2)}/${String(dt.getMonth() + 1).padStart(2, '0')}/${String(dt.getDate()).padStart(2, '0')}`;
}

function openChat(s: any) {
  router.push(`/chat/${s.orderId}`);
}

function goTicketOrder(t: any) {
  showTickets.value = false;
  if (t.orderId) router.push(`/chat/${t.orderId}`);
}

let markingAllRead = false;
async function markAllRead() {
  if (markingAllRead) return;
  markingAllRead = true;
  try {
    await apiImMarkAllRead();
    sessions.value = sessions.value.map((s) => ({ ...s, unread: 0 }));
    window.dispatchEvent(new CustomEvent('waimai:im-unread-refresh'));
    showToast('已全部标为已读');
  } catch {
    showToast('操作失败');
  } finally {
    markingAllRead = false;
  }
}

async function load() {
  try {
    const [sRes, tRes, aRes] = await Promise.allSettled([apiImSessions(), apiImTickets(), apiAnnouncements()]);
    if (sRes.status === 'fulfilled' && Array.isArray(sRes.value)) {
      sessions.value = sRes.value;
    }
    if (tRes.status === 'fulfilled' && Array.isArray(tRes.value)) {
      tickets.value = tRes.value;
    }
    if (aRes.status === 'fulfilled' && aRes.value) {
      annUnread.value = Number((aRes.value as any).unreadCount || 0);
    }
  } finally {
    loading.value = false;
  }
}

let unmounted = false;
function onRiderWs() {
  if (!unmounted) load();
}
onMounted(async () => {
  window.addEventListener('waimai:rider-ws', onRiderWs);
  window.addEventListener('waimai:rider-ann-unread', onAnnUnread);
  await load();
});
onUnmounted(() => {
  unmounted = true;
  window.removeEventListener('waimai:rider-ws', onRiderWs);
  window.removeEventListener('waimai:rider-ann-unread', onAnnUnread);
});
</script>

<style scoped>
.rider-msg-page {
  min-height: 100vh;
  background: var(--rider-bg-page);
  padding-bottom: calc(74px + env(safe-area-inset-bottom));
}

.rm-header {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px 10px;
  background: var(--rider-material-bg);
  backdrop-filter: var(--rider-material-blur);
  -webkit-backdrop-filter: var(--rider-material-blur);
}

.rm-title-group {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.rm-title {
  margin: 0;
  font-size: 21px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.rm-unread-pill {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--rider-primary-50);
  color: var(--rider-primary-dark);
  font-size: 11px;
  font-weight: 600;
}

.rm-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.rm-ann-btn {
  position: relative;
}

.rm-ann-badge {
  position: absolute;
  top: -4px;
  right: -4px;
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

.rm-icon-btn {
  width: 36px;
  height: 36px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: var(--rider-text-1);
  display: grid;
  place-items: center;
  cursor: pointer;
}

.rm-body {
  padding: 4px 14px 16px;
}

.rm-bento {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  margin-bottom: 14px;
}

.rm-card {
  border-radius: 15px;
  padding: 12px 13px;
  cursor: pointer;
}

.rm-card--mint {
  background: linear-gradient(180deg, var(--rider-primary-50) 0%, rgba(36, 180, 90, 0.05) 100%);
  border: 0.5px solid var(--rider-border);
}

.rm-card--amber {
  background: linear-gradient(180deg, var(--rider-amber-50) 0%, rgba(255, 149, 0, 0.05) 100%);
  border: 0.5px solid var(--rider-border);
}

.rm-card-head {
  display: flex;
  align-items: center;
  gap: 4px;
}

.rm-card-title {
  font-size: 13px;
  font-weight: 700;
}

.rm-card-title--mint { color: #1b7f4c; }
.rm-card-title--amber { color: #c46b00; }

.rm-arrow {
  color: var(--rider-text-4);
}

.red-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #ff3b30;
}

.rm-card-num {
  margin: 6px 0 2px;
  font-size: 22px;
  font-weight: 700;
  color: var(--rider-text-1);
  font-variant-numeric: tabular-nums;
}

.rm-card-sub {
  font-size: 11px;
  color: var(--rider-text-3);
}

.rm-list {
  display: flex;
  flex-direction: column;
}

.chat-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 2px;
  border-bottom: 0.5px solid var(--rider-hairline);
  cursor: pointer;
}

.chat-row:last-child {
  border-bottom: none;
}

.chat-row--closed {
  padding-left: 8px;
  opacity: 0.85;
}

.closed-group {
  background: var(--rider-bg-fill);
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
  background: linear-gradient(145deg, #34c759, #20a846);
  color: #fff;
  font-size: 17px;
  font-weight: 700;
  display: grid;
  place-items: center;
}

.chat-avatar--closed {
  background: linear-gradient(145deg, #63d471, #30b955);
}

.avatar-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.chat-main {
  flex: 1;
  min-width: 0;
}

.chat-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.chat-name {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--rider-text-1);
}

.ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mini-tag {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--rider-primary-50);
  color: var(--rider-primary-dark);
  font-size: 10px;
  font-weight: 600;
}

.mini-tag--muted {
  background: var(--rider-bg-fill);
  color: var(--rider-text-3);
}

.chat-time {
  flex-shrink: 0;
  font-size: 11.5px;
  color: var(--rider-text-4);
  font-variant-numeric: tabular-nums;
}

.chat-bottom {
  margin-top: 4px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.chat-preview {
  flex: 1;
  min-width: 0;
  font-size: 13px;
  color: var(--rider-text-3);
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
}

.rm-empty {
  padding: 24px 0;
}

.ticket-sheet {
  padding: 16px 14px calc(18px + env(safe-area-inset-bottom));
}

.sheet-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--rider-text-1);
  margin-bottom: 12px;
}

.sheet-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.sheet-item {
  padding: 12px;
  border-radius: 12px;
  background: var(--rider-bg-page);
  cursor: pointer;
}

.si-top {
  display: flex;
  justify-content: space-between;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--rider-text-1);
}

.si-status {
  color: var(--rider-primary-dark);
  font-size: 12px;
}

.si-reason {
  margin: 5px 0;
  font-size: 12.5px;
  color: var(--rider-text-2);
}

.si-foot {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--rider-text-4);
}
</style>
