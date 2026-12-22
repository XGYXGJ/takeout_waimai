<template>
  <div class="track-page">
    <van-nav-bar title="骑手追踪" left-arrow @click-left="$router.back()" />

    <!-- 地图容器：必须有明确高度，改成自适应高度会导致地图塌陷 -->
    <div class="map-card">
      <div id="map" class="map"></div>
    </div>

    <section class="track-card">
      <div class="rider-row">
        <span class="rider-avatar">
          <van-icon name="logistics" size="20" />
        </span>
        <div class="rider-body">
          <h2 class="rider-name">骑手 {{ riderName || '配送中' }}</h2>
          <div class="rider-status">
            <span class="rider-dot" aria-hidden="true"></span>
            <span>{{ statusText }}</span>
          </div>
        </div>
      </div>
      <div class="track-tip">
        <van-icon name="location-o" size="13" />
        <span>地图上的标记会随骑手位置实时移动</span>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue';
import { useRoute } from 'vue-router';
import { getSharedWs, loadAmap } from '@waimai/shared';
import type { WsClient } from '@waimai/shared';
import { apiOrderDetail } from '@/api';

const route = useRoute();
// 路由定义为 /orders/:id/track，同时兼容 orderId 参数名
const orderId = Number(route.params.id || route.params.orderId);
const riderName = ref('');
const statusText = ref('骑手正在赶来');
let ws: WsClient | null = null;
let offLoc: (() => void) | null = null;
let offStatus: (() => void) | null = null;
let map: any = null;
let riderMarker: any = null;
let trackLine: any = null;
let unmounted = false;
let centeredOnce = false;
let initialCenter: [number, number] = [113.32, 23.096];

function initMap(center: [number, number]) {
  if (unmounted || !(window as any).AMap) return;
  map = new (window as any).AMap.Map('map', { zoom: 15, center });
  (window as any).AMap.plugin('AMap.Scale', () => {
    if (!unmounted && map) map.addControl(new (window as any).AMap.Scale());
  });
  riderMarker = new (window as any).AMap.Marker({ position: center });
  map.add(riderMarker);
  // 高德地图是 canvas 渲染，参数直接进绘图管线，不接受 CSS 变量，必须用真实色值
  trackLine = new (window as any).AMap.Polyline({ path: [center], strokeColor: '#ff6034', strokeWeight: 4 });
  map.add(trackLine);
}

onMounted(async () => {
  // 先加载订单详情拿骑手名与商家/顾客初始坐标
  try {
    if (Number.isFinite(orderId) && orderId > 0) {
      const detail: any = await apiOrderDetail(orderId);
      if (unmounted) return;
      const r = detail?.rider;
      riderName.value = typeof r === 'string' ? r : r?.realName || '';
      if (detail?.status === 'DELIVERED') statusText.value = '订单已送达';
      const lng = Number(detail?.rider?.lng ?? detail?.merchant?.lng ?? detail?.address?.lng);
      const lat = Number(detail?.rider?.lat ?? detail?.merchant?.lat ?? detail?.address?.lat);
      if (Number.isFinite(lng) && Number.isFinite(lat) && lng !== 0 && lat !== 0) {
        initialCenter = [lng, lat];
      }
    }
  } catch {
    /* 忽略详情拉取失败，仍可订阅实时轨迹 */
  }
  if (unmounted) return;

  // 复用全局 WS 单例订阅骑手位置（WsClient 会在 onopen 后自动重放订阅，不再因 CONNECTING 丢包或互踢）
  ws = getSharedWs();
  ws.subscribeOrder(orderId);
  offLoc = ws.on('RIDER_LOCATION', (msg) => {
    if (msg?.orderId != null && Number(msg.orderId) !== orderId) return;
    const lng = Number(msg.lng);
    const lat = Number(msg.lat);
    if (!Number.isFinite(lng) || !Number.isFinite(lat)) return;
    if (riderMarker) riderMarker.setPosition([lng, lat]);
    if (map && !centeredOnce) {
      map.setCenter([lng, lat]);
      centeredOnce = true;
    }
    if (trackLine) trackLine.setPath([...trackLine.getPath(), [lng, lat]]);
  });
  offStatus = ws.on('ORDER_STATUS', (msg) => {
    if (msg?.orderId != null && Number(msg.orderId) !== orderId) return;
    if (msg.to === 'DELIVERED' || msg.status === 'DELIVERED') statusText.value = '已送达';
  });

  // 加载地图
  const ok = await loadAmap(['AMap.Scale']);
  if (unmounted) return;
  initMap(initialCenter);
  if (!ok) statusText.value = '地图服务暂不可用，配送状态仍将实时更新';
});

onUnmounted(() => {
  unmounted = true;
  offLoc?.();
  offStatus?.();
  ws?.unsubscribeOrder(orderId);
  if (map) {
    try {
      map.destroy();
    } catch {}
    map = null;
  }
});
</script>

<style scoped>
.track-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: var(--wm-space-6);
}

/* 地图外层只做圆角裁切，不改变 #map 的高度语义 */
.map-card {
  overflow: hidden;
  margin: var(--wm-space-3) var(--wm-space-3) 0;
  border-radius: var(--wm-radius-lg);
  background: var(--wm-bg-card);
  box-shadow: var(--wm-shadow-1);
}

/* 明确高度：60vh，禁止改成 fit-content / auto */
.map {
  width: 100%;
  height: 60vh;
}

.track-card {
  margin: var(--wm-space-3);
  padding: var(--wm-space-4);
  background: var(--wm-bg-card);
  border-radius: var(--wm-radius-lg);
  box-shadow: var(--wm-shadow-1);
}

.rider-row {
  display: flex;
  align-items: center;
  gap: var(--wm-space-3);
}

.rider-avatar {
  flex: 0 0 44px;
  width: 44px;
  height: 44px;
  display: grid;
  place-items: center;
  border-radius: var(--wm-radius-full);
  background: var(--wm-primary-50);
  color: var(--wm-primary);
}

.rider-body {
  flex: 1;
  min-width: 0;
}

.rider-name {
  font-size: var(--wm-font-lg);
  font-weight: 600;
  line-height: var(--wm-leading-tight);
  color: var(--wm-text-1);
}

.rider-status {
  display: flex;
  align-items: center;
  gap: var(--wm-space-2);
  margin-top: var(--wm-space-1);
  font-size: var(--wm-font-sm);
  line-height: var(--wm-leading-normal);
  color: var(--wm-text-3);
}

.rider-dot {
  flex-shrink: 0;
  width: 8px;
  height: 8px;
  border-radius: var(--wm-radius-full);
  background: var(--wm-success);
}

.track-tip {
  display: flex;
  align-items: center;
  gap: var(--wm-space-1);
  margin-top: var(--wm-space-3);
  padding-top: var(--wm-space-3);
  border-top: 1px solid var(--wm-border);
  font-size: var(--wm-font-sm);
  color: var(--wm-text-4);
}
</style>
