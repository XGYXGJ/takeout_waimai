<template>
  <div class="app-shell">
    <router-view />
    <van-tabbar route v-if="showTabbar" class="apple-tabbar" :border="false" safe-area-inset-bottom>
      <van-tabbar-item replace to="/" icon="wap-home-o">首页</van-tabbar-item>
      <van-tabbar-item replace to="/orders" icon="orders-o">订单</van-tabbar-item>
      <van-tabbar-item
        replace
        to="/im"
        icon="chat-o"
        :badge="unreadBadge"
      >客服</van-tabbar-item>
      <van-tabbar-item replace to="/profile" icon="user-o">我的</van-tabbar-item>
    </van-tabbar>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { hasValidSession, WsClient } from '@waimai/shared';
import { apiImSessions } from '@/api';

const route = useRoute();
const showTabbar = computed(() => ['/', '/search', '/orders', '/im', '/profile'].includes(route.path));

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
    /* 静默忽略未读角标拉取失败 */
  }
}

let ws: WsClient | null = null;
let timer: number | null = null;

function ensureWs() {
  if (!hasValidSession()) {
    ws?.close();
    ws = null;
    unreadCount.value = 0;
    return;
  }
  if (!ws) {
    ws = new WsClient();
    ws.connect();
    ws.on('IM_MESSAGE', () => refreshUnread());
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
.app-shell {
  min-height: 100vh;
  background: var(--wm-bg-page);
}

.apple-tabbar {
  height: 54px;
  box-shadow: 0 -1px 0 var(--wm-hairline);
}

.apple-tabbar :deep(.van-tabbar-item__icon) {
  font-size: 21px;
  margin-bottom: 3px;
}

.apple-tabbar :deep(.van-tabbar-item--active) {
  font-weight: 600;
}
</style>
