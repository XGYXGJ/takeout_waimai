<template>
  <div class="rider-shell">
    <router-view />
    <RiderAnnouncementCenter v-if="isLoggedIn" ref="annCenterRef" />
    <van-tabbar route v-if="showTabbar" class="apple-tabbar" :border="false" :style="{ zIndex: 100 }" safe-area-inset-bottom>
      <van-tabbar-item replace to="/" icon="orders-o">抢单大厅</van-tabbar-item>
      <van-tabbar-item replace to="/delivering" icon="logistics">进行中</van-tabbar-item>
      <van-tabbar-item replace to="/messages" icon="chat-o" :badge="unreadBadge">消息</van-tabbar-item>
      <van-tabbar-item replace to="/history" icon="clock-o">历史</van-tabbar-item>
      <van-tabbar-item replace to="/me" icon="contact-o">我的</van-tabbar-item>
    </van-tabbar>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { showToast } from 'vant';
import { hasValidSession, WsClient } from '@waimai/shared';
import { apiImSessions } from '@/api';
import RiderAnnouncementCenter from '@/components/RiderAnnouncementCenter.vue';

const route = useRoute();
/** 只有这几个是 tab 页；地图/沟通是二级页，隐藏 tabbar 由页面自己给出入口 */
const showTabbar = computed(() => ['/', '/delivering', '/messages', '/history', '/me'].includes(route.path));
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

let ws: WsClient | null = null;
let timer: number | null = null;

function ensureWs() {
  const authed = hasValidSession() && route.path !== '/login';
  isLoggedIn.value = authed;
  if (!authed) {
    ws?.close();
    ws = null;
    unreadCount.value = 0;
    return;
  }
  if (!ws) {
    ws = new WsClient();
    ws.connect();
    ws.on('IM_MESSAGE', (payload) => {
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

onMounted(() => {
  window.addEventListener('waimai:im-unread-refresh', onUnreadRefresh);
  timer = window.setInterval(refreshUnread, 15000);
});

onUnmounted(() => {
  window.removeEventListener('waimai:im-unread-refresh', onUnreadRefresh);
  if (timer) clearInterval(timer);
  ws?.close();
});
</script>

<style scoped>
.rider-shell {
  min-height: 100vh;
  background: var(--rider-bg-page);
}

.apple-tabbar {
  height: 54px;
  box-shadow: 0 -1px 0 var(--rider-hairline);
}

.apple-tabbar :deep(.van-tabbar-item__icon) {
  font-size: 21px;
  margin-bottom: 3px;
}

.apple-tabbar :deep(.van-tabbar-item--active) {
  font-weight: 600;
}
</style>
