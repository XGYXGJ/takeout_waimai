<template>
  <div class="map-page">
    <van-nav-bar title="配送地图" left-arrow @click-left="$router.back()">
      <template #right>
        <span class="nav-fit" @click="fitAll">全览</span>
      </template>
    </van-nav-bar>

    <div class="map-dispatch-shell">
      <div class="map-stage">
        <div class="map-wrap">
          <div id="map" class="map"></div>
          <!-- 悬浮液态玻璃阶段与路径规划摘要条 -->
          <div class="route-hud liquid-glass-strong" v-if="routeSummary">
            <span class="hud-phase" :class="isDelivering ? 'hud-phase--deliver' : 'hud-phase--pickup'">
              {{ isDelivering ? '配送中' : '待取餐' }}
            </span>
            <span class="hud-text">{{ routeSummary }}</span>
          </div>

          <!-- 三方图例悬浮液态玻璃胶囊 -->
          <div class="legend liquid-glass">
            <span class="lg"><i class="dot self"></i>我的位置</span>
            <span class="lg" v-if="merchantInfo.shopName">
              <i class="dot shop"></i>商家 {{ merchantInfo.shopName }}
            </span>
            <span class="lg">
              <i class="dot user"></i>顾客 {{ customerInfo.contact || '收货人' }}
            </span>
            <span v-if="remainKm != null" class="lg dist">距目标 {{ remainKm }}km</span>
          </div>
        </div>

        <!-- 液态玻璃底部快捷操作胶囊栏 -->
        <div class="map-ops liquid-glass-strong">
          <van-button size="small" round plain icon="chat-o" @click="go(`/chat/${orderId}`)">沟通</van-button>
          <van-button
            v-if="order?.status === 'ACCEPTED' || order?.status === 'WAITING_PICKUP'"
            size="small"
            round
            type="primary"
            color="var(--rider-primary)"
            :loading="acting"
            @click="doPickup"
          >{{ order?.status === 'ACCEPTED' ? '我已取餐' : '确认取餐' }}</van-button>
          <van-button
            v-else-if="order?.status === 'DELIVERING'"
            size="small"
            round
            type="success"
            color="var(--rider-primary)"
            :loading="acting"
            @click="doDeliver"
          >确认送达</van-button>
          <van-button size="small" round plain icon="logistics" @click="go('/delivering')">进行中订单</van-button>
        </div>
      </div>

      <div class="map-controls">
      <!-- 路径规划信息卡 -->
      <section class="panel-card route-plan-card">
        <div class="panel-head">
          <div class="panel-title">
            <van-icon name="guide-o" size="15" class="ico-blue" />
            <span>骑行路径规划</span>
          </div>
          <span class="source-pill" :class="routeSource === 'amap' ? 'source-pill--amap' : ''">
            {{ routeSource === 'amap' ? '高德骑行规划' : routeSource === 'linear' ? '直线预估' : '规划中…' }}
          </span>
        </div>

        <div class="route-legs">
          <div class="leg-item" :class="{ active: !isDelivering }">
            <span class="leg-tag leg-tag--shop">取餐段</span>
            <div class="leg-main">
              <div class="leg-label">骑手 → {{ merchantInfo.shopName || '取餐商家' }}</div>
              <div class="leg-val" v-if="pickupLeg">
                {{ formatMeters(pickupLeg.distanceMeters) }} · 约 {{ formatMinutes(pickupLeg.durationSeconds) }}
              </div>
              <div class="leg-val muted" v-else>暂缺商家或当前坐标</div>
            </div>
          </div>

          <div class="leg-item" :class="{ active: isDelivering }">
            <span class="leg-tag leg-tag--user">送达段</span>
            <div class="leg-main">
              <div class="leg-label">
                {{ isDelivering ? '骑手' : (merchantInfo.shopName || '商家') }} → {{ customerInfo.contact || '顾客' }}
              </div>
              <div class="leg-val" v-if="deliveryLeg">
                {{ formatMeters(deliveryLeg.distanceMeters) }} · 约 {{ formatMinutes(deliveryLeg.durationSeconds) }}
              </div>
              <div class="leg-val muted" v-else>暂缺收货坐标</div>
            </div>
          </div>
        </div>

        <div class="sim-row">
          <div class="sim-left">
            <span class="sim-title">模拟骑行</span>
            <span class="sim-sub">{{ statusText }}</span>
          </div>
          <van-switch v-model="simulate" size="20" active-color="var(--rider-primary)" @change="onSimulateChange" />
        </div>
      </section>

      <!-- 本人 / 商家 / 客户 三方完整信息卡 -->
      <section class="panel-card parties-card">
        <div class="panel-head">
          <div class="panel-title">
            <van-icon name="friends-o" size="15" class="ico-green" />
            <span>三方配送信息</span>
          </div>
          <span class="order-no-tag" v-if="order?.orderNo">#{{ String(order.orderNo).slice(-6) }}</span>
        </div>

        <!-- 1. 骑手本人 -->
        <div class="party-row">
          <span class="role-badge role-badge--self">我</span>
          <div class="party-body">
            <div class="party-top">
              <span class="party-name">
                骑手本人 · {{ riderDisplayName }}
              </span>
            </div>
            <div class="party-addr">{{ selfLocationDesc }}</div>
            <div class="party-foot" v-if="riderDisplayPhone">
              <span class="phone-chip phone-chip--self">
                <van-icon name="phone-o" size="12" /> {{ riderDisplayPhone }}
              </span>
            </div>
          </div>
        </div>

        <!-- 2. 取餐商家 -->
        <div class="party-row">
          <span class="role-badge role-badge--shop">取</span>
          <div class="party-body">
            <div class="party-top">
              <span class="party-name">商家 · {{ merchantInfo.shopName || '未知商家' }}</span>
              <span v-if="merchantInfo.lng && merchantInfo.lat" class="coord-ok">已标点</span>
            </div>
            <div class="party-addr">{{ merchantInfo.address || '商家暂未填写详细地址' }}</div>
            <div class="party-foot" v-if="merchantInfo.phone">
              <a class="phone-chip phone-chip--shop" :href="`tel:${merchantInfo.phone}`">
                <van-icon name="phone-o" size="12" /> 拨打商家 {{ merchantInfo.phone }}
              </a>
            </div>
          </div>
        </div>

        <!-- 3. 收餐客户 -->
        <div class="party-row">
          <span class="role-badge role-badge--user">送</span>
          <div class="party-body">
            <div class="party-top">
              <span class="party-name">顾客 · {{ customerInfo.contact || '匿名顾客' }}</span>
              <span v-if="hasDest()" class="coord-ok">已标点</span>
            </div>
            <div class="party-addr">{{ customerInfo.detail || '未填写收货地址' }}</div>
            <div class="party-foot" v-if="customerInfo.phone">
              <a class="phone-chip phone-chip--user" :href="`tel:${customerInfo.phone}`">
                <van-icon name="phone-o" size="12" /> 拨打顾客 {{ customerInfo.phone }}
              </a>
            </div>
          </div>
        </div>

        <!-- 订单备注（美观可点击展开/收起） -->
        <div
          v-if="order?.remark && String(order.remark).trim()"
          class="remark-box"
          @click="remarkExpanded = !remarkExpanded"
        >
          <div class="remark-head">
            <span class="remark-tag">
              <van-icon name="notes-o" size="12" />
              顾客备注
            </span>
            <span class="remark-toggle">
              {{ remarkExpanded ? '收起' : '展开' }}
              <van-icon :name="remarkExpanded ? 'arrow-up' : 'arrow-down'" size="11" />
            </span>
          </div>
          <p class="remark-text" :class="{ clamp: !remarkExpanded }">{{ order.remark }}</p>
        </div>

        <!-- 商品摘要 -->
        <div class="goods-box" v-if="orderItems.length">
          <div class="goods-title">餐品明细（共 {{ totalItemQty }} 件）</div>
          <div class="goods-row" v-for="(it, idx) in orderItems" :key="idx">
            <span class="goods-name">
              {{ it.dishName }}<span v-if="it.specText" style="color: var(--rider-amber); font-size: 11px;">（{{ it.specText }}）</span>
            </span>
            <span class="goods-qty">× {{ it.quantity }}</span>
          </div>
        </div>
      </section>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast, showConfirmDialog } from 'vant';
import {
  getSharedWs,
  loadAmap,
  formatDistance,
  distanceKm,
  getSavedLocation,
  locationLabel,
  convertWgs84ToGcj02,
  resolveTheme,
  subscribeTheme,
  type ResolvedTheme,
} from '@waimai/shared';
import {
  apiReportLocation,
  apiOrderDetail,
  apiGetDeliveryRoute,
  apiRiderInfo,
  apiPickup,
  apiDeliver,
} from '@/api';

interface RouteLeg {
  points: [number, number][];
  distanceMeters: number;
  durationSeconds: number;
  source: 'amap' | 'linear' | 'none';
}

const route = useRoute();
const router = useRouter();
const orderId = Number(route.params.orderId);

function go(path: string) {
  router.push(path);
}

const simulate = ref(true);
const acting = ref(false);
const remarkExpanded = ref(true);
const statusText = ref('正在初始化…');
const order = ref<any>(null);
const riderProfile = ref<any>(null);
const remainKm = ref<number | null>(null);
const pickupLeg = ref<RouteLeg | null>(null);
const deliveryLeg = ref<RouteLeg | null>(null);
const routeSource = ref<'amap' | 'linear' | 'none'>('none');

let map: any = null;
let selfMarker: any = null;
let shopMarker: any = null;
let userMarker: any = null;
let primaryPolyline: any = null;
let secondaryPolyline: any = null;
let timer: number | null = null;
let geoWatch: number | null = null;
let unmounted = false;
let unsubTheme: (() => void) | null = null;

function mapStyleFor(theme: ResolvedTheme) {
  return theme === 'dark' ? 'amap://styles/dark' : 'amap://styles/normal';
}

/** 骑手当前位置 */
let selfLng: number | null = null;
let selfLat: number | null = null;
/** 商家（取餐地址）坐标 */
let shopLng: number | null = null;
let shopLat: number | null = null;
const shopCoord = ref<{ lng: number; lat: number } | null>(null);
/** 顾客（收货地址）坐标 */
let destLng: number | null = null;
let destLat: number | null = null;
const destCoord = ref<{ lng: number; lat: number } | null>(null);

const savedLoc = ref(getSavedLocation());

const isDelivering = computed(() => order.value?.status === 'DELIVERING');

const merchantInfo = computed(() => {
  const m = order.value?.merchant || {};
  return {
    shopName: m.shopName || order.value?.merchantName || '',
    address: m.address || '',
    phone: m.phone || '',
    lng: shopCoord.value?.lng ?? null,
    lat: shopCoord.value?.lat ?? null,
  };
});

const customerInfo = computed(() => {
  const a = order.value?.address || {};
  return {
    contact: a.contact || '',
    phone: a.phone || '',
    detail: a.detail || '',
  };
});

const riderDisplayName = computed(
  () => riderProfile.value?.realName || order.value?.rider?.realName || '当前骑手'
);
const riderDisplayPhone = computed(
  () => riderProfile.value?.phone || order.value?.rider?.phone || ''
);
const selfLocationDesc = computed(() => {
  if (savedLoc.value) return locationLabel(savedLoc.value);
  if (selfLng != null && selfLat != null) {
    return `当前坐标 (${selfLat.toFixed(4)}, ${selfLng.toFixed(4)})`;
  }
  return '正在同步骑手实时位置';
});

const orderItems = computed<any[]>(() => order.value?.items || []);
const totalItemQty = computed(() =>
  orderItems.value.reduce((sum, it) => sum + Number(it.quantity || 0), 0)
);

const routeSummary = computed(() => {
  const leg = isDelivering.value ? deliveryLeg.value : pickupLeg.value || deliveryLeg.value;
  if (!leg) return '';
  const target = isDelivering.value ? '送达顾客' : '到店取餐';
  return `${target} ${formatMeters(leg.distanceMeters)} · 预计 ${formatMinutes(leg.durationSeconds)}`;
});

function hasShop() {
  return shopCoord.value != null || (shopLng != null && shopLat != null);
}

function hasDest() {
  return destCoord.value != null || (destLng != null && destLat != null);
}

function formatMeters(m?: number) {
  const val = Number(m || 0);
  if (val <= 0) return '—';
  if (val < 1000) return `${Math.round(val)}m`;
  return `${(val / 1000).toFixed(2)}km`;
}

function formatMinutes(sec?: number) {
  const mins = Math.max(1, Math.round(Number(sec || 0) / 60));
  return `${mins} 分钟`;
}

function buildPinHtml(kind: 'self' | 'shop' | 'user', label: string) {
  const safe = String(label || '').replace(/[<>&"]/g, '');
  const styles: Record<string, { bg: string; tag: string }> = {
    self: { bg: '#007aff', tag: '我' },
    shop: { bg: '#ff7a00', tag: '取' },
    user: { bg: '#24b45a', tag: '送' },
  };
  const cfg = styles[kind];
  return `
    <div style="display:flex;align-items:center;gap:4px;padding:4px 8px 4px 5px;border-radius:999px;background:${cfg.bg};color:#fff;font-size:11px;font-weight:700;white-space:nowrap;box-shadow:0 3px 10px rgba(0,0,0,0.22);border:1.5px solid #fff;">
      <span style="width:16px;height:16px;border-radius:50%;background:rgba(255,255,255,0.24);display:inline-flex;align-items:center;justify-content:center;font-size:10px;">${cfg.tag}</span>
      <span>${safe}</span>
    </div>
  `;
}

function initMap() {
  if (!(window as any).AMap) return;
  const A = (window as any).AMap;
  map = new A.Map('map', {
    zoom: 13,
    mapStyle: mapStyleFor(resolveTheme()),
  });

  // 1) 商家取餐点 Marker
  if (hasShop()) {
    shopMarker = new A.Marker({
      position: [shopLng, shopLat],
      content: buildPinHtml('shop', merchantInfo.value.shopName || '取餐商家'),
      anchor: 'bottom-center',
      zIndex: 110,
    });
    map.add(shopMarker);
  }

  // 2) 顾客收货点 Marker
  if (hasDest()) {
    userMarker = new A.Marker({
      position: [destLng, destLat],
      content: buildPinHtml('user', customerInfo.value.contact || '顾客'),
      anchor: 'bottom-center',
      zIndex: 110,
    });
    map.add(userMarker);
  }

  // 3) 骑手本人 Marker
  if (selfLng != null && selfLat != null) {
    selfMarker = new A.Marker({
      position: [selfLng, selfLat],
      content: buildPinHtml('self', '我的位置'),
      anchor: 'bottom-center',
      zIndex: 120,
    });
    map.add(selfMarker);
  }

  fitAll();
}

function drawPolylines() {
  if (!map || !(window as any).AMap) return;
  const A = (window as any).AMap;

  if (primaryPolyline) {
    map.remove(primaryPolyline);
    primaryPolyline = null;
  }
  if (secondaryPolyline) {
    map.remove(secondaryPolyline);
    secondaryPolyline = null;
  }

  if (isDelivering.value) {
    // 配送中：高亮绿色实线画「骑手 → 顾客」
    const mainPts = deliveryLeg.value?.points;
    if (mainPts && mainPts.length > 1) {
      primaryPolyline = new A.Polyline({
        path: mainPts,
        strokeColor: '#16a34a',
        strokeWeight: 6,
        strokeOpacity: 0.92,
        lineJoin: 'round',
        lineCap: 'round',
        showDir: true,
        zIndex: 60,
      });
      map.add(primaryPolyline);
    }
  } else {
    // 待取餐：蓝色实线「骑手 → 商家」（当前优先段）+ 绿色虚线「商家 → 顾客」（后续段）
    if (deliveryLeg.value?.points && deliveryLeg.value.points.length > 1) {
      secondaryPolyline = new A.Polyline({
        path: deliveryLeg.value.points,
        strokeColor: '#24b45a',
        strokeWeight: 4,
        strokeOpacity: 0.7,
        strokeStyle: 'dashed',
        strokeDasharray: [8, 6],
        lineJoin: 'round',
        zIndex: 50,
      });
      map.add(secondaryPolyline);
    }
    if (pickupLeg.value?.points && pickupLeg.value.points.length > 1) {
      primaryPolyline = new A.Polyline({
        path: pickupLeg.value.points,
        strokeColor: '#007aff',
        strokeWeight: 6,
        strokeOpacity: 0.94,
        lineJoin: 'round',
        lineCap: 'round',
        showDir: true,
        zIndex: 65,
      });
      map.add(primaryPolyline);
    }
  }

  fitAll();
}

/** 把三方 Marker 与已规划路线完整框入视野 */
function fitAll() {
  if (!map) return;
  const overlays: any[] = [];
  if (selfMarker) overlays.push(selfMarker);
  if (shopMarker) overlays.push(shopMarker);
  if (userMarker) overlays.push(userMarker);
  if (primaryPolyline) overlays.push(primaryPolyline);
  if (secondaryPolyline) overlays.push(secondaryPolyline);
  if (!overlays.length) return;
  try {
    if (overlays.length === 1 && overlays[0].getPosition) {
      map.setZoomAndCenter(15, overlays[0].getPosition());
    } else {
      map.setFitView(overlays, false, [60, 50, 50, 50], 17);
    }
  } catch (e) {
    console.warn('[map] setFitView 失败', e);
  }
}

function updateRemain() {
  const targetLng = isDelivering.value ? destLng : (hasShop() ? shopLng : destLng);
  const targetLat = isDelivering.value ? destLat : (hasShop() ? shopLat : destLat);
  if (targetLng == null || targetLat == null || selfLng == null || selfLat == null) {
    remainKm.value = null;
    return;
  }
  remainKm.value = Number(distanceKm(selfLng, selfLat, targetLng, targetLat).toFixed(2));
}

function applyPosition(lng: number, lat: number, report = true) {
  selfLng = lng;
  selfLat = lat;
  if (report) apiReportLocation(lng, lat, orderId).catch(() => {});
  if (selfMarker) selfMarker.setPosition([lng, lat]);
  updateRemain();
  if (!map) return;
  if (!userMarker && !shopMarker) map.setZoomAndCenter(15, [lng, lat]);
}

/* ---------------- 路径规划与模拟骑行 ---------------- */

let simPoints: [number, number][] = [];
let currentIndex = 0;

function makeLinearLeg(fromLng: number, fromLat: number, toLng: number, toLat: number): RouteLeg {
  const pts: [number, number][] = [];
  const steps = 12;
  for (let i = 0; i <= steps; i++) {
    const t = i / steps;
    pts.push([
      Number((fromLng + (toLng - fromLng) * t).toFixed(6)),
      Number((fromLat + (toLat - fromLat) * t).toFixed(6)),
    ]);
  }
  const distM = Math.round(distanceKm(fromLng, fromLat, toLng, toLat) * 1000);
  return {
    points: pts,
    distanceMeters: distM,
    durationSeconds: Math.max(60, Math.round(distM / 4.0)),
    source: 'linear',
  };
}

function normalizeLeg(raw: any): RouteLeg | null {
  if (!raw || !Array.isArray(raw.points) || raw.points.length < 2) return null;
  const points = raw.points.map((p: any) => [Number(p[0]), Number(p[1])] as [number, number]);
  return {
    points,
    distanceMeters: Number(raw.distanceMeters || 0),
    durationSeconds: Number(raw.durationSeconds || 0),
    source: raw.source === 'amap' ? 'amap' : 'linear',
  };
}

let routeSeq = 0;

async function buildRoutes() {
  const seq = ++routeSeq;
  pickupLeg.value = null;
  deliveryLeg.value = null;
  simPoints = [];
  currentIndex = 0;

  // 1) 调用后端分段路径规划接口（带骑手实时位置）
  let res: any = null;
  try {
    res = await apiGetDeliveryRoute(orderId, selfLng ?? undefined, selfLat ?? undefined);
  } catch {
    res = null;
  }
  if (unmounted || seq !== routeSeq) return;

  const r2m = normalizeLeg(res?.riderToMerchant);
  const m2c = normalizeLeg(res?.merchantToCustomer);
  const r2c = normalizeLeg(res?.riderToCustomer);

  // 取餐段（骑手 → 商家）
  if (r2m) {
    pickupLeg.value = r2m;
  } else if (selfLng != null && selfLat != null && hasShop()) {
    pickupLeg.value = makeLinearLeg(selfLng, selfLat, shopLng as number, shopLat as number);
  }

  // 送达段（配送中用 骑手→顾客；待取餐用 商家→顾客）
  if (isDelivering.value) {
    if (r2c) {
      deliveryLeg.value = r2c;
    } else if (selfLng != null && selfLat != null && hasDest()) {
      deliveryLeg.value = makeLinearLeg(selfLng, selfLat, destLng as number, destLat as number);
    } else if (m2c) {
      deliveryLeg.value = m2c;
    }
  } else {
    if (m2c) {
      deliveryLeg.value = m2c;
    } else if (hasShop() && hasDest()) {
      deliveryLeg.value = makeLinearLeg(shopLng as number, shopLat as number, destLng as number, destLat as number);
    } else if (selfLng != null && selfLat != null && hasDest()) {
      deliveryLeg.value = makeLinearLeg(selfLng, selfLat, destLng as number, destLat as number);
    }
  }

  const activeLeg = isDelivering.value ? deliveryLeg.value : (pickupLeg.value || deliveryLeg.value);
  routeSource.value = activeLeg?.source || 'none';

  // 模拟点序列：待取餐先骑向商家，配送中骑向顾客
  if (activeLeg?.points?.length) {
    simPoints = activeLeg.points;
  }

  drawPolylines();
}

let modeSeq = 0;

async function startSimulate() {
  const seq = ++modeSeq;
  stopSimulate();
  stopRealGps();
  await buildRoutes();
  if (unmounted || seq !== modeSeq || !simulate.value) return;
  if (!simPoints.length) {
    statusText.value = '缺少目标坐标，已按当前位置循环上报';
    timer = window.setInterval(() => {
      if (unmounted || seq !== modeSeq || !simulate.value) {
        stopSimulate();
        return;
      }
      if (selfLng != null && selfLat != null) applyPosition(selfLng, selfLat);
    }, 5000);
    return;
  }
  const stage = isDelivering.value ? '前往顾客' : '前往商家取餐';
  statusText.value =
    routeSource.value === 'amap'
      ? `高德骑行路线模拟中（${stage}）…`
      : `模拟骑行中（${stage} · 直线预估）…`;

  timer = window.setInterval(() => {
    if (unmounted || seq !== modeSeq || !simulate.value) {
      stopSimulate();
      return;
    }
    if (currentIndex >= simPoints.length) {
      stopSimulate();
      statusText.value = isDelivering.value
        ? `已到达顾客附近（距目标 ${formatDistance(remainKm.value ?? 0)}）`
        : '已到达商家门口，请点击下方「确认取餐」';
      return;
    }
    const [lng, lat] = simPoints[currentIndex++];
    applyPosition(lng, lat);
    if (currentIndex >= simPoints.length - 2) fitAll();
  }, 2000);
}

function stopSimulate() {
  if (timer) {
    clearInterval(timer);
    timer = null;
  }
}

function stopRealGps() {
  if (geoWatch != null) {
    navigator.geolocation.clearWatch(geoWatch);
    geoWatch = null;
  }
}

function startRealGps() {
  const seq = ++modeSeq;
  stopSimulate();
  stopRealGps();
  if (!navigator.geolocation) {
    statusText.value = '浏览器不支持定位，请使用模拟骑行';
    simulate.value = true;
    startSimulate();
    return;
  }
  statusText.value = '真实 GPS 定位上报中…';
  geoWatch = navigator.geolocation.watchPosition(
    async (pos) => {
      if (unmounted || seq !== modeSeq || simulate.value) return;
      const gcj = await convertWgs84ToGcj02(pos.coords.longitude, pos.coords.latitude);
      if (unmounted || seq !== modeSeq || simulate.value) return;
      applyPosition(gcj.lng, gcj.lat);
      statusText.value = '真实 GPS 定位上报中…';
    },
    () => {
      if (unmounted || seq !== modeSeq || simulate.value) return;
      statusText.value = '定位失败，已切换为模拟骑行';
      simulate.value = true;
      startSimulate();
    },
    { enableHighAccuracy: true, maximumAge: 3000, timeout: 5000 }
  );
}

function onSimulateChange(v: boolean) {
  if (v) startSimulate();
  else startRealGps();
}

async function doPickup() {
  if (acting.value) return;
  acting.value = true;
  try {
    await apiPickup(orderId);
    showToast('已确认取餐，路线已切换至顾客');
    await loadOrder();
    if (unmounted) return;
    if (simulate.value) await startSimulate();
    else await buildRoutes();
  } catch (e: any) {
    showToast(e?.message || '操作失败');
  } finally {
    acting.value = false;
  }
}

async function doDeliver() {
  if (acting.value) return;
  acting.value = true;
  try {
    try {
      await showConfirmDialog({
        title: '确认送达',
        message: '请确认餐品已交付给顾客，确认送达后订单将完成且不可撤回。',
        confirmButtonText: '确认已送达',
      });
    } catch {
      return;
    }
    await apiDeliver(orderId);
    showToast('已确认送达');
    stopSimulate();
    stopRealGps();
    await loadOrder();
  } catch (e: any) {
    showToast(e?.message || '操作失败');
  } finally {
    acting.value = false;
  }
}

async function loadOrder() {
  try {
    const data: any = await apiOrderDetail(orderId);
    order.value = data;
    const m = data?.merchant;
    if (m) {
      const mlng = Number(m.lng);
      const mlat = Number(m.lat);
      if (Number.isFinite(mlng) && Number.isFinite(mlat) && mlng !== 0 && mlat !== 0) {
        shopLng = mlng;
        shopLat = mlat;
        shopCoord.value = { lng: mlng, lat: mlat };
      }
    }
    const addr = data?.address;
    if (addr) {
      const lng = Number(addr.lng);
      const lat = Number(addr.lat);
      if (Number.isFinite(lng) && Number.isFinite(lat) && lng !== 0 && lat !== 0) {
        destLng = lng;
        destLat = lat;
        destCoord.value = { lng, lat };
      }
    }
    return true;
  } catch {
    return false;
  }
}

function initSelfPosition() {
  // 优先采用骑手在首页/定位页确认好的位置，无缓存再尝试 GPS
  const cached = getSavedLocation();
  savedLoc.value = cached;
  if (cached) {
    selfLng = cached.lng;
    selfLat = cached.lat;
    apiReportLocation(cached.lng, cached.lat, orderId).catch(() => {});
    return Promise.resolve();
  }
  return new Promise<void>((resolve) => {
    if (!navigator.geolocation) return resolve();
    navigator.geolocation.getCurrentPosition(
      async (pos) => {
        if (unmounted) {
          resolve();
          return;
        }
        const gcj = await convertWgs84ToGcj02(pos.coords.longitude, pos.coords.latitude);
        if (unmounted) {
          resolve();
          return;
        }
        applyPosition(gcj.lng, gcj.lat);
        resolve();
      },
      () => resolve(),
      { enableHighAccuracy: true, timeout: 4500, maximumAge: 60000 }
    );
  });
}

onMounted(async () => {
  unmounted = false;
  unsubTheme = subscribeTheme(({ resolved }) => {
    map?.setMapStyle?.(mapStyleFor(resolved));
  });
  // 复用全局 WS 单例保持在线态，不新建独立连接也不在子页卸载时关闭
  getSharedWs();
  await Promise.all([
    loadOrder(),
    apiRiderInfo().then((r) => { riderProfile.value = r; }).catch(() => {}),
  ]);
  if (unmounted) return;

  await initSelfPosition();
  if (unmounted) return;
  if (selfLng == null) {
    // 桌面无 GPS 时兜底放在商家附近约 600m 处，确保三方点和路线都能清晰呈现
    if (hasShop()) {
      selfLng = Number(((shopLng as number) - 0.0045).toFixed(6));
      selfLat = Number(((shopLat as number) - 0.0035).toFixed(6));
    } else if (hasDest()) {
      selfLng = Number(((destLng as number) - 0.0045).toFixed(6));
      selfLat = Number(((destLat as number) - 0.0035).toFixed(6));
    }
  }

  try {
    const mapOk = await loadAmap();
    if (unmounted) return;
    if (!mapOk) {
      statusText.value = '在线地图暂不可用，仍可正常配送并上报实时位置';
    }
    initMap();
    updateRemain();
  } catch (e: any) {
    console.warn('[map] 初始化失败，降级为无地图上报', e);
    statusText.value = '地图初始化失败，仍在按当前位置上报';
  }
  if (unmounted) return;

  const st = order.value?.status;
  if (st === 'ACCEPTED' || st === 'WAITING_PICKUP' || st === 'DELIVERING') {
    startSimulate();
  } else {
    simulate.value = false;
    await buildRoutes();
    statusText.value = '该订单已结束，地图仅作历史路线展示';
  }
});

onUnmounted(() => {
  unmounted = true;
  unsubTheme?.();
  stopSimulate();
  if (geoWatch != null) navigator.geolocation.clearWatch(geoWatch);
  map?.destroy?.();
  map = null;
});
</script>

<style scoped>
.map-page {
  min-height: 100vh;
  background: var(--rider-bg-page);
  padding-bottom: calc(84px + env(safe-area-inset-bottom));
}

.nav-fit {
  font-size: 13px;
  font-weight: 600;
  color: var(--rider-primary-dark);
  cursor: pointer;
}

.map-dispatch-shell {
  display: flex;
  flex-direction: column;
}

.map-stage {
  position: relative;
}

.map-wrap {
  position: relative;
}

.map {
  width: 100%;
  height: 46vh;
  min-height: 280px;
}

.route-hud {
  position: absolute;
  top: 12px;
  left: 12px;
  right: 12px;
  z-index: 10;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 13px;
  border-radius: 18px;
}

.hud-phase {
  flex-shrink: 0;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
  color: #fff;
}

.hud-phase--pickup {
  background: #007aff;
}

.hud-phase--deliver {
  background: var(--rider-primary);
}

.hud-text {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--rider-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 三方图例悬浮玻璃条 */
.legend {
  position: absolute;
  left: 12px;
  right: 12px;
  bottom: 12px;
  z-index: 10;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
  padding: 8px 13px;
  border-radius: 16px;
  font-size: 11.5px;
  color: var(--rider-text-1);
}

.lg {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
}

.dot.self {
  background: #007aff;
}

.dot.shop {
  background: #ff7a00;
}

.dot.user {
  background: #24b45a;
}

.dist {
  margin-left: auto;
  color: var(--rider-primary-dark);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

/* 卡片区 */
.map-controls {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.panel-card {
  padding: 15px 15px;
  background: var(--rider-bg-card);
  border-radius: var(--rider-radius-lg);
  border: 1px solid var(--rider-border);
  box-shadow: var(--rider-shadow-1);
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.panel-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 14.5px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.ico-blue {
  color: #007aff;
}

.ico-green {
  color: var(--rider-primary);
}

.source-pill {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--rider-bg-page);
  color: var(--rider-text-3);
  font-size: 11px;
  font-weight: 600;
}

.source-pill--amap {
  background: var(--rider-blue-50);
  color: var(--rider-blue);
}

.order-no-tag {
  font-size: 12px;
  color: var(--rider-text-4);
  font-variant-numeric: tabular-nums;
}

/* 路径规划双段 */
.route-legs {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.leg-item {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 9px 10px;
  border-radius: 14px;
  background: var(--rider-bg-fill);
  border: 1px solid transparent;
}

.leg-item.active {
  background: var(--rider-blue-50);
  border-color: rgba(10, 132, 255, 0.30);
}

.leg-tag {
  flex-shrink: 0;
  padding: 2px 7px;
  border-radius: 6px;
  font-size: 11px;
  font-weight: 700;
  color: #fff;
}

.leg-tag--shop {
  background: #ff7a00;
}

.leg-tag--user {
  background: #24b45a;
}

.leg-main {
  flex: 1;
  min-width: 0;
}

.leg-label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--rider-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.leg-val {
  margin-top: 2px;
  font-size: 12px;
  font-weight: 700;
  color: var(--rider-primary-dark);
  font-variant-numeric: tabular-nums;
}

.leg-val.muted {
  font-weight: 400;
  color: var(--rider-text-4);
}

.sim-row {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 0.5px solid var(--rider-hairline);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.sim-left {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.sim-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--rider-text-1);
}

.sim-sub {
  font-size: 11.5px;
  color: var(--rider-text-3);
}

/* 三方信息行 */
.party-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 9px 0;
  border-top: 0.5px solid var(--rider-hairline);
}

.party-row:first-of-type {
  border-top: 0;
  padding-top: 2px;
}

.role-badge {
  flex-shrink: 0;
  width: 24px;
  height: 24px;
  border-radius: 8px;
  display: grid;
  place-items: center;
  color: #fff;
  font-size: 11.5px;
  font-weight: 700;
  margin-top: 1px;
}

.role-badge--self {
  background: #007aff;
}

.role-badge--shop {
  background: #ff7a00;
}

.role-badge--user {
  background: #24b45a;
}

.party-body {
  flex: 1;
  min-width: 0;
}

.party-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.party-name {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.coord-ok {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--rider-primary-50);
  color: var(--rider-primary-dark);
  font-size: 10.5px;
  font-weight: 600;
}

.party-addr {
  margin-top: 3px;
  font-size: 12.5px;
  color: var(--rider-text-2);
  line-height: 1.45;
  word-break: break-all;
}

.party-foot {
  margin-top: 5px;
}

.phone-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  text-decoration: none;
}

.phone-chip--self {
  background: var(--rider-blue-50);
  color: var(--rider-blue);
}

.phone-chip--shop {
  background: var(--rider-amber-50);
  color: var(--rider-amber-text);
}

.phone-chip--user {
  background: var(--rider-primary-soft);
  color: var(--rider-primary-dark);
}

/* 备注 */
.remark-box {
  margin-top: 8px;
  padding: 9px 11px;
  border-radius: 14px;
  background: var(--rider-amber-50);
  border: 1px solid rgba(255, 149, 0, 0.28);
  cursor: pointer;
}

.remark-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.remark-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  font-weight: 700;
  color: var(--rider-amber-text);
}

.remark-toggle {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: 11px;
  color: var(--rider-amber-text);
  font-weight: 600;
}

.remark-text {
  margin: 5px 0 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--rider-text-1);
  white-space: pre-wrap;
  word-break: break-word;
}

.remark-text.clamp {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 餐品明细 */
.goods-box {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 0.5px solid var(--rider-hairline);
}

.goods-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--rider-text-3);
  margin-bottom: 5px;
}

.goods-row {
  display: flex;
  justify-content: space-between;
  font-size: 12.5px;
  color: var(--rider-text-2);
  padding: 2px 0;
}

.goods-qty {
  color: var(--rider-text-3);
  font-variant-numeric: tabular-nums;
}

.map-ops {
  position: fixed;
  left: 12px;
  right: 12px;
  bottom: calc(12px + env(safe-area-inset-bottom));
  z-index: 40;
  display: flex;
  gap: 10px;
  justify-content: center;
  align-items: center;
  padding: 10px 14px;
  border-radius: 999px;
}

.map-ops :deep(.van-button) {
  height: 36px;
  padding: 0 14px;
  font-weight: 600;
}

@media (min-width: 768px) {
  .map-page {
    max-width: 1360px;
    margin: 0 auto;
    padding-bottom: 20px;
  }

  .map-dispatch-shell {
    display: grid;
    grid-template-columns: minmax(340px, 410px) minmax(0, 1fr);
    gap: 16px;
    padding: 12px 4px 0;
    align-items: start;
  }

  .map-controls {
    order: 1;
    padding: 0;
  }

  .map-stage {
    order: 2;
    position: sticky;
    top: 60px;
    height: calc(100vh - 80px);
    min-height: 500px;
    border-radius: 26px;
    overflow: hidden;
    border: 1px solid var(--rider-border);
    box-shadow: var(--rider-shadow-2);
    background: var(--rider-bg-card);
  }

  .map-wrap {
    height: 100%;
  }

  .map {
    height: 100%;
    min-height: 500px;
  }

  .legend {
    bottom: 76px;
  }

  .map-ops {
    position: absolute;
    left: 16px;
    right: 16px;
    bottom: 14px;
    z-index: 15;
  }
}
</style>
