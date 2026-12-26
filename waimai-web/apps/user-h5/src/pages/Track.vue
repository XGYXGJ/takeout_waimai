<template>
  <div class="track-page">
    <van-nav-bar title="骑手追踪" left-arrow @click-left="$router.back()" />

    <!-- 地图容器：必须有明确高度，改成自适应高度会导致地图塌陷 -->
    <div class="map-card">
      <div id="map" class="map"></div>
      <div v-if="mapOverlayText" class="map-overlay">
        <van-icon :name="mapOverlayIcon" size="28" class="map-overlay-ico" />
        <p class="map-overlay-text">{{ mapOverlayText }}</p>
      </div>
    </div>

    <section class="track-card">
      <div class="rider-row">
        <span class="rider-avatar" :class="{ 'rider-avatar--waiting': !hasRider }">
          <van-icon :name="hasRider ? 'logistics' : 'clock-o'" size="20" />
        </span>
        <div class="rider-body">
          <h2 class="rider-name">{{ headerTitle }}</h2>
          <div class="rider-status">
            <span class="rider-dot" :class="statusDotClass" aria-hidden="true"></span>
            <span>{{ statusText }}</span>
          </div>
        </div>
      </div>
      <div class="track-tip">
        <van-icon name="location-o" size="13" />
        <span>{{ tipText }}</span>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue';
import { useRoute } from 'vue-router';
import { getSharedWs, loadAmap, resolveTheme, subscribeTheme, type ResolvedTheme } from '@waimai/shared';
import type { WsClient } from '@waimai/shared';
import { apiOrderDetail } from '@/api';

const route = useRoute();
// 路由定义为 /orders/:id/track，同时兼容 orderId 参数名
const orderId = Number(route.params.id || route.params.orderId);
const riderName = ref('');
const orderStatus = ref('');
const statusText = ref('正在获取订单进度…');
const mapLoaded = ref(false);
const mapUnavailable = ref(false);
let ws: WsClient | null = null;
let offLoc: (() => void) | null = null;
let offStatus: (() => void) | null = null;
let unsubTheme: (() => void) | null = null;
let map: any = null;
let riderMarker: any = null;
let trackLine: any = null;
let unmounted = false;
let centeredOnce = false;
let initialCenter: [number, number] = [113.32, 23.096];

const hasRider = computed(() => Boolean(riderName.value));

const headerTitle = computed(() => {
  if (hasRider.value) return `骑手 ${riderName.value}`;
  switch (orderStatus.value) {
    case 'PENDING_PAYMENT': return '订单待支付';
    case 'PAID': return '等待商家接单';
    case 'ACCEPTED': return '商家正在备餐';
    case 'WAITING_PICKUP': return '等待骑手接单';
    case 'DELIVERED': return '订单已送达';
    case 'CANCELLED': return '订单已取消';
    case 'REFUNDED': return '订单已退款';
    default: return '骑手配送追踪';
  }
});

const statusDotClass = computed(() => {
  if (orderStatus.value === 'CANCELLED' || orderStatus.value === 'REFUNDED') return 'is-muted';
  if (!hasRider.value && ['PENDING_PAYMENT', 'PAID', 'ACCEPTED', 'WAITING_PICKUP'].includes(orderStatus.value)) {
    return 'is-waiting';
  }
  return '';
});

const tipText = computed(() => {
  if (['PENDING_PAYMENT', 'PAID', 'ACCEPTED'].includes(orderStatus.value) && !hasRider.value) {
    return '骑手接单后将自动在地图上实时展示配送轨迹';
  }
  if (orderStatus.value === 'DELIVERED') return '本次配送已完成，感谢使用小饿外卖';
  if (orderStatus.value === 'CANCELLED' || orderStatus.value === 'REFUNDED') return '当前订单已结束，不再追踪实时位置';
  return '地图上的标记会随骑手位置实时移动';
});

const mapOverlayText = computed(() => {
  if (mapUnavailable.value) return '地图服务暂不可用，配送状态仍将实时更新';
  if (!mapLoaded.value) return '正在加载地图定位…';
  return '';
});

const mapOverlayIcon = computed(() => (mapUnavailable.value ? 'warning-o' : 'location-o'));

function applyStatusFromCode(st: string) {
  orderStatus.value = st;
  switch (st) {
    case 'PENDING_PAYMENT':
      statusText.value = '订单尚未支付，支付后将通知商家接单';
      break;
    case 'PAID':
      statusText.value = '订单已支付，等待商家接单后安排骑手';
      break;
    case 'ACCEPTED':
      statusText.value = hasRider.value ? '骑手已接单，正在赶往商家取餐' : '商家正在备餐，即将为您分配骑手';
      break;
    case 'WAITING_PICKUP':
      statusText.value = hasRider.value ? '商家已出餐，骑手正在到店取餐' : '商家已出餐，等待骑手抢单取餐';
      break;
    case 'DELIVERING':
      statusText.value = '骑手已取餐，正在火速为您配送';
      break;
    case 'DELIVERED':
      statusText.value = '订单已送达';
      break;
    case 'CANCELLED':
      statusText.value = '订单已取消';
      break;
    case 'REFUNDED':
      statusText.value = '订单已退款';
      break;
    default:
      statusText.value = hasRider.value ? '骑手正在赶来' : '等待骑手接单';
  }
}

function mapStyleFor(theme: ResolvedTheme) {
  return theme === 'dark' ? 'amap://styles/dark' : 'amap://styles/normal';
}

function initMap(center: [number, number]) {
  if (unmounted || !(window as any).AMap) return;
  map = new (window as any).AMap.Map('map', {
    zoom: 15,
    center,
    mapStyle: mapStyleFor(resolveTheme()),
  });
  (window as any).AMap.plugin('AMap.Scale', () => {
    if (!unmounted && map) map.addControl(new (window as any).AMap.Scale());
  });
  riderMarker = new (window as any).AMap.Marker({ position: center });
  map.add(riderMarker);
  // 高德地图是 canvas 渲染，参数直接进绘图管线，不接受 CSS 变量，必须用真实色值
  trackLine = new (window as any).AMap.Polyline({ path: [center], strokeColor: '#ff6034', strokeWeight: 4 });
  map.add(trackLine);
  mapLoaded.value = true;
}

onMounted(async () => {
  unsubTheme = subscribeTheme(({ resolved }) => {
    map?.setMapStyle?.(mapStyleFor(resolved));
  });
  // 先加载订单详情拿骑手名与商家/顾客初始坐标
  try {
    if (Number.isFinite(orderId) && orderId > 0) {
      const detail: any = await apiOrderDetail(orderId);
      if (unmounted) return;
      const r = detail?.rider;
      riderName.value = typeof r === 'string' ? r : r?.realName || '';
      applyStatusFromCode(String(detail?.status || ''));
      const lng = Number(detail?.rider?.lng ?? detail?.merchant?.lng ?? detail?.address?.lng);
      const lat = Number(detail?.rider?.lat ?? detail?.merchant?.lat ?? detail?.address?.lat);
      if (Number.isFinite(lng) && Number.isFinite(lat) && lng !== 0 && lat !== 0) {
        initialCenter = [lng, lat];
      }
    }
  } catch {
    statusText.value = '订单进度加载中，实时轨迹将自动更新';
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
    const next = String(msg?.to || msg?.status || '');
    if (next) applyStatusFromCode(next);
  });

  // 加载地图
  const ok = await loadAmap(['AMap.Scale']);
  if (unmounted) return;
  if (ok) {
    initMap(initialCenter);
  } else {
    mapUnavailable.value = true;
  }
});

onUnmounted(() => {
  unmounted = true;
  unsubTheme?.();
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
  position: relative;
  overflow: hidden;
  margin: var(--wm-space-3) var(--wm-space-3) 0;
  border-radius: var(--wm-radius-lg);
  background: var(--wm-bg-card);
  box-shadow: var(--wm-shadow-1);
}

.map-overlay {
  position: absolute;
  inset: 0;
  z-index: 4;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 20px;
  background: var(--wm-bg-card);
  color: var(--wm-text-3);
  text-align: center;
}

.map-overlay-ico {
  color: var(--wm-primary);
  opacity: 0.8;
}

.map-overlay-text {
  font-size: var(--wm-font-sm);
  line-height: 1.5;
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

.rider-avatar--waiting {
  background: var(--wm-bg-fill);
  color: var(--wm-warning);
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

.rider-dot.is-waiting {
  background: var(--wm-warning);
}

.rider-dot.is-muted {
  background: var(--wm-text-4);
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
