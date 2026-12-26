<template>
  <div class="hall">
    <!-- 顶部悬浮液态玻璃定位导航胶囊 -->
    <header class="rider-nav liquid-glass-strong">
      <div class="nav-top">
        <button class="loc-pill pressable" type="button" @click="goLocation">
          <van-icon name="location" size="15" class="loc-pin" />
          <span class="loc-text">{{ locationText }}</span>
          <van-icon name="arrow-down" size="11" class="loc-caret" />
        </button>
        <div class="nav-actions">
          <button
            class="icon-btn pressable"
            type="button"
            :aria-label="resolvedTheme === 'dark' ? '切换浅色模式' : '切换暗色模式'"
            :title="resolvedTheme === 'dark' ? '切换浅色模式' : '切换暗色模式'"
            @click="handleToggleTheme"
          >
            <span class="theme-emoji">{{ resolvedTheme === 'dark' ? '☀️' : '🌙' }}</span>
          </button>
          <button
            class="icon-btn pressable"
            :class="{ spinning: locating }"
            type="button"
            aria-label="刷新定位"
            title="刷新定位"
            @click="refreshLocation"
          >
            <van-icon name="replay" size="15" />
          </button>
          <button
            class="icon-btn pressable"
            type="button"
            aria-label="地图选点"
            title="手动设置定位"
            @click="goLocation"
          >
            <van-icon name="aim" size="15" />
          </button>
          <button
            class="status-pill-btn pressable"
            type="button"
            :class="workStatus === null ? 'is-sync' : isOnline ? 'is-online' : 'is-offline'"
            :disabled="togglingOnline || workStatus === null"
            @click="toggleRiderOnline"
          >
            {{ togglingOnline ? '切换中…' : workStatus === null ? '状态同步中' : isOnline ? '● 接单中' : '○ 休息中' }}
          </button>
        </div>
      </div>

      <div class="sub-bar">
        <div class="sub-left">
          <span v-if="hasLoc" class="pulse-dot"></span>
          <van-icon v-else name="info-o" size="13" class="warn-ico" />
          <span class="sub-text">
            {{ hasLoc ? '已按实时距离排序 · 优先推荐附近商家' : '尚未确认位置，点击上方定位栏即可校准距离' }}
          </span>
        </div>
        <span class="hall-count" v-if="orders.length">{{ orders.length }} 单可抢</span>
      </div>
    </header>

    <!-- 宽屏双栏调度台（>=768px：左列表 + 右常驻实时地图与玻璃抢单底栏；<768px 回退单栏） -->
    <div class="dispatch-split">
      <div class="dispatch-list-pane">
        <van-pull-refresh v-model="refreshing" @refresh="load">
          <div class="order-grid">
            <article
              class="order-card"
              :class="{ 'order-card--selected': selectedOrder?.orderId === o.orderId }"
              v-for="o in orders"
              :key="o.orderId"
              @click="selectOrder(o.orderId)"
            >
              <div class="card-head">
                <div class="shop">
                  <span class="pickup-tag">取</span>
                  <span class="shop-name">{{ o.merchantName || '未知商家' }}</span>
                  <span v-if="o.pickupDistanceKm != null" class="dist-pill dist-pill--blue">
                    距你 {{ formatDistance(o.pickupDistanceKm) }}
                  </span>
                  <span v-else class="dist-pill">距离未知</span>
                </div>
                <span class="order-no">#{{ String(o.orderNo || '').slice(-6) || o.orderId }}</span>
              </div>

              <!-- 抢单大厅仅展示取餐商家信息（不泄露客户姓名、手机号与收货地址） -->
              <div class="merchant-box">
                <div class="merchant-line">
                  <van-icon name="shop-o" size="14" class="m-ico" />
                  <span class="m-addr">{{ o.merchantAddress || '商家暂未填写详细地址' }}</span>
                </div>
                <div class="merchant-meta">
                  <span class="meta-chip" v-if="o.itemsSummary">
                    <van-icon name="bag-o" size="12" />
                    {{ o.itemsSummary }}
                  </span>
                  <span class="meta-chip meta-chip--privacy">
                    <van-icon name="shield-o" size="12" />
                    接单后查看顾客地址与联系方式
                  </span>
                </div>
              </div>

              <!-- 顾客备注：默认收起美观预览，点击后平滑展开完整备注 -->
              <div
                v-if="o.remark && o.remark.trim()"
                class="remark-accordion"
                :class="{ expanded: isRemarkExpanded(o.orderId) }"
                role="button"
                tabindex="0"
                @click.stop="toggleRemark(o.orderId)"
                @keyup.enter.stop="toggleRemark(o.orderId)"
              >
                <div class="remark-head">
                  <span class="remark-badge">
                    <van-icon name="notes-o" size="12" />
                    备注
                  </span>
                  <span v-if="!isRemarkExpanded(o.orderId)" class="remark-preview">
                    {{ o.remark }}
                  </span>
                  <span v-else class="remark-preview remark-preview--label">订单备注详情</span>
                  <span class="remark-toggle">
                    {{ isRemarkExpanded(o.orderId) ? '收起' : '展开' }}
                    <van-icon :name="isRemarkExpanded(o.orderId) ? 'arrow-up' : 'arrow-down'" size="11" />
                  </span>
                </div>
                <transition name="remark-fade">
                  <div v-if="isRemarkExpanded(o.orderId)" class="remark-body">
                    {{ o.remark }}
                  </div>
                </transition>
              </div>

              <div class="fee-row">
                <div class="fee">
                  <span class="fee-label">配送费</span>
                  <span class="fee-value">{{ formatMoney(o.deliveryFee) }}</span>
                </div>
                <div class="fee">
                  <span class="fee-label">配送里程</span>
                  <span class="fee-value">{{ distText(totalDistKm(o)) }}</span>
                </div>
                <div class="fee income">
                  <span class="fee-label">预计到手</span>
                  <span class="fee-value">{{ formatMoney(o.riderIncome) }}</span>
                </div>
              </div>

              <div class="card-foot">
                <span class="time">{{ formatDateTime(o.createdAt) }} 下单</span>
                <van-button
                  size="small"
                  type="primary"
                  color="var(--rider-primary)"
                  round
                  :loading="grabbingId === o.orderId"
                  :disabled="grabbingId !== null"
                  @click.stop="grab(o.orderId)"
                >
                  立即抢单
                </van-button>
              </div>
            </article>
          </div>

          <div v-if="loading && !orders.length" style="padding:72px 16px;display:flex;justify-content:center;">
            <van-loading size="24" vertical>正在加载可抢订单…</van-loading>
          </div>
          <van-empty v-else-if="!orders.length && !loadFailed" description="暂无待接订单" />
          <div v-if="loadFailed" class="load-failed">
            <van-empty :description="failMsg" />
            <van-button type="primary" round size="small" @click="load">重新加载</van-button>
          </div>
        </van-pull-refresh>
      </div>

      <!-- 宽屏右侧常驻浅/暗自适应实时调度地图 + 液态玻璃浮层与抢单底栏 -->
      <aside class="dispatch-map-pane">
        <div class="dispatch-map-card">
          <div id="hall-dispatch-map" class="dispatch-map-canvas"></div>

          <!-- 地图顶栏液态玻璃浮层 -->
          <div class="dispatch-hud liquid-glass-strong">
            <div class="hud-left">
              <span class="hud-dot" :class="isOnline ? 'hud-dot--on' : ''"></span>
              <span class="hud-title">实时调度地图</span>
              <span class="hud-badge">{{ orders.length }} 单待抢</span>
            </div>
            <div class="hud-right">
              <button type="button" class="hud-btn pressable" @click="fitHallMap">全览</button>
              <button type="button" class="hud-btn pressable" @click="load">刷新</button>
            </div>
          </div>

          <!-- 地图底栏液态玻璃快捷抢单条 -->
          <div class="dispatch-bottom-bar liquid-glass-strong" v-if="selectedOrder">
            <div class="dbar-info">
              <div class="dbar-top">
                <span class="pickup-tag">取</span>
                <span class="dbar-shop ellipsis">{{ selectedOrder.merchantName || '未知商家' }}</span>
                <span v-if="selectedOrder.pickupDistanceKm != null" class="dist-pill dist-pill--blue">
                  距你 {{ formatDistance(selectedOrder.pickupDistanceKm) }}
                </span>
              </div>
              <div class="dbar-sub ellipsis">
                {{ selectedOrder.merchantAddress || '商家暂未填写详细地址' }}
              </div>
              <div class="dbar-metrics">
                <span>配送 {{ distText(totalDistKm(selectedOrder)) }}</span>
                <span>·</span>
                <span class="dbar-income">预计到手 {{ formatMoney(selectedOrder.riderIncome) }}</span>
              </div>
            </div>
            <van-button
              type="primary"
              color="var(--rider-primary)"
              round
              class="dbar-grab-btn"
              :loading="grabbingId === selectedOrder.orderId"
              :disabled="grabbingId !== null"
              @click="grab(selectedOrder.orderId)"
            >
              立即抢单
            </van-button>
          </div>

          <div class="dispatch-bottom-bar liquid-glass-strong dispatch-bottom-bar--empty" v-else>
            <span>{{ orders.length ? '点击左侧订单即可在地图上定位取餐商家' : '当前暂无待抢订单，保持上线自动接收新单' }}</span>
          </div>
        </div>
      </aside>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted, onUnmounted } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { apiHall, apiGrab, apiReportLocation, apiRiderInfo, apiSetOnline } from '@/api';
import {
  formatDistance,
  formatDateTime,
  formatMoney,
  loadAmap,
  reverseGeocode,
  getSavedLocation,
  setSavedLocation,
  locationLabel,
  convertWgs84ToGcj02,
  resolveTheme,
  toggleTheme,
  subscribeTheme,
  type ResolvedTheme,
} from '@waimai/shared';

const router = useRouter();
const orders = ref<any[]>([]);
const loading = ref(true);
const refreshing = ref(false);
const locating = ref(false);
const loadFailed = ref(false);
const failMsg = ref('加载失败');
const savedLoc = ref(getSavedLocation());
const expandedRemarks = ref<Record<number, boolean>>({});
const grabbingId = ref<number | null>(null);
const workStatus = ref<number | null>(null);
const togglingOnline = ref(false);
const isOnline = computed(() => (workStatus.value ?? 0) >= 1);

const resolvedTheme = ref<ResolvedTheme>(resolveTheme());
function handleToggleTheme(e?: MouseEvent) {
  resolvedTheme.value = toggleTheme(e);
}

const selectedOrderId = ref<number | null>(null);
const selectedOrder = computed(() => {
  if (!orders.value.length) return null;
  const found = orders.value.find((o) => o.orderId === selectedOrderId.value);
  return found || orders.value[0];
});

function selectOrder(orderId: number) {
  selectedOrderId.value = orderId;
  renderHallMapMarkers(true);
}

/* ==================== 宽屏常驻实时调度地图 ==================== */
let hallMap: any = null;
let hallMarkers: any[] = [];
let unsubTheme: (() => void) | null = null;
let resizeTimer: number | null = null;

function mapStyleFor(theme: ResolvedTheme) {
  return theme === 'dark' ? 'amap://styles/dark' : 'amap://styles/normal';
}

function isWideViewport() {
  return typeof window !== 'undefined' && window.innerWidth >= 768;
}

let unmounted = false;

async function ensureHallMap() {
  if (unmounted || !isWideViewport() || hallMap) return;
  const container = document.getElementById('hall-dispatch-map');
  if (!container) return;
  const ok = await loadAmap().catch(() => false);
  if (unmounted || !ok || !(window as any).AMap || hallMap) return;
  const A = (window as any).AMap;
  const center: [number, number] = savedLoc.value
    ? [savedLoc.value.lng, savedLoc.value.lat]
    : [116.397428, 39.90923];
  hallMap = new A.Map('hall-dispatch-map', {
    zoom: 13,
    center,
    mapStyle: mapStyleFor(resolvedTheme.value),
  });
  renderHallMapMarkers(false);
}

function escHtml(raw: string): string {
  return String(raw || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function buildHallPin(kind: 'self' | 'shop' | 'active', label: string, feeText?: string) {
  const safe = escHtml(label);
  if (kind === 'shop') {
    const safeFee = escHtml(feeText || '');
    const shortFee = safeFee ? `¥${safeFee}` : '取';
    return `
      <div title="${safe}" style="display:flex;align-items:center;gap:3px;padding:3px 7px;border-radius:999px;background:#ff7a00;color:#fff;font-size:11px;font-weight:700;white-space:nowrap;box-shadow:0 3px 10px rgba(255,122,0,0.34);border:1.5px solid #fff;">
        <span>${shortFee}</span>
      </div>
    `;
  }
  const bg = kind === 'self' ? '#007aff' : '#24b45a';
  const tag = kind === 'self' ? '我' : '取';
  const scale = kind === 'active' ? 'transform:scale(1.06);' : '';
  const rawLabel = String(label || '');
  const shown = escHtml(rawLabel.length > 10 ? rawLabel.slice(0, 10) + '…' : rawLabel);
  return `
    <div style="${scale}display:flex;align-items:center;gap:4px;padding:4px 8px 4px 5px;border-radius:999px;background:${bg};color:#fff;font-size:11px;font-weight:700;white-space:nowrap;box-shadow:0 4px 12px rgba(0,0,0,0.26);border:1.5px solid #fff;">
      <span style="width:16px;height:16px;border-radius:50%;background:rgba(255,255,255,0.24);display:inline-flex;align-items:center;justify-content:center;font-size:10px;">${tag}</span>
      <span>${shown}</span>
    </div>
  `;
}

function renderHallMapMarkers(panToSelected = false) {
  if (!hallMap || !(window as any).AMap) return;
  const A = (window as any).AMap;
  if (hallMarkers.length) {
    hallMap.remove(hallMarkers);
    hallMarkers = [];
  }

  if (savedLoc.value) {
    const selfM = new A.Marker({
      position: [savedLoc.value.lng, savedLoc.value.lat],
      content: buildHallPin('self', '我的位置'),
      anchor: 'bottom-center',
      zIndex: 120,
    });
    hallMarkers.push(selfM);
  }

  let selectedPos: [number, number] | null = null;
  for (const o of orders.value) {
    const lng = Number(o.merchantLng ?? o.lng);
    const lat = Number(o.merchantLat ?? o.lat);
    if (!Number.isFinite(lng) || !Number.isFinite(lat) || (lng === 0 && lat === 0)) continue;
    const isSel = selectedOrder.value?.orderId === o.orderId;
    if (isSel) selectedPos = [lng, lat];
    const feeNum = Number(o.riderIncome ?? o.deliveryFee);
    const feeVal = Number.isFinite(feeNum) ? feeNum.toFixed(1) : '';
    const m = new A.Marker({
      position: [lng, lat],
      content: buildHallPin(isSel ? 'active' : 'shop', o.merchantName || '取餐点', feeVal),
      anchor: 'bottom-center',
      zIndex: isSel ? 130 : 100,
    });
    m.on('click', () => {
      selectedOrderId.value = o.orderId;
      renderHallMapMarkers(true);
    });
    hallMarkers.push(m);
  }

  if (hallMarkers.length) {
    hallMap.add(hallMarkers);
    if (panToSelected && selectedPos) {
      hallMap.setCenter(selectedPos);
    } else {
      hallMap.setFitView(hallMarkers, false, [76, 120, 48, 48]);
    }
  }
}

function fitHallMap() {
  if (!hallMap || !hallMarkers.length) return;
  hallMap.setFitView(hallMarkers, false, [76, 120, 48, 48]);
}

function onWindowResize() {
  if (resizeTimer) clearTimeout(resizeTimer);
  resizeTimer = window.setTimeout(() => {
    if (isWideViewport()) {
      ensureHallMap();
      hallMap?.resize?.();
    }
  }, 180);
}

async function loadRiderStatus() {
  try {
    const info: any = await apiRiderInfo();
    workStatus.value = Number(info?.workStatus ?? 0);
  } catch { /* ignore */ }
}

async function toggleRiderOnline() {
  if (togglingOnline.value) return;
  const target = !isOnline.value;
  togglingOnline.value = true;
  try {
    await apiSetOnline(target);
    showToast(target ? '已上线，可正常抢单' : '已切换为休息中');
  } catch (e: any) {
    showToast(e?.message || '切换失败');
  } finally {
    await loadRiderStatus();
    togglingOnline.value = false;
  }
}

function compactLocLabel(raw: string): string {
  const text = String(raw || '').trim();
  if (!text) return '点击确认当前位置';
  // 去掉冗长的“XX省XX市XX区/县”前缀，窄屏下直接露出街道或商圈名，避免截断成“广东省...”
  const stripped = text.replace(/^[\u4e00-\u9fa5]{2,8}(?:省|自治区|特别行政区)/, '')
    .replace(/^[\u4e00-\u9fa5]{2,8}市/, '')
    .replace(/^[\u4e00-\u9fa5]{2,6}(?:区|县|旗)/, '')
    .trim();
  return stripped.length >= 2 ? stripped : text;
}

const locationText = computed(() => {
  if (locating.value) return '正在获取当前位置…';
  if (!savedLoc.value) return '点击确认当前位置';
  return compactLocLabel(locationLabel(savedLoc.value));
});

/** 本地已有定位或后端算出了「骑手 → 商家」距离，说明位置已上报 */
const hasLoc = computed(() => !!savedLoc.value || orders.value.some((o) => o.pickupDistanceKm != null));

function distText(km?: number | null): string {
  return km == null ? '—' : formatDistance(km);
}

/** 全程配送里程 = 骑手→商家 + 商家→顾客 */
function totalDistKm(o?: any): number | null {
  if (!o) return null;
  if (o.totalDistanceKm != null) return Number(o.totalDistanceKm);
  const pickup = o.pickupDistanceKm != null ? Number(o.pickupDistanceKm) : null;
  const delivery = o.distanceKm != null ? Number(o.distanceKm) : null;
  if (pickup != null && delivery != null) return Number((pickup + delivery).toFixed(2));
  return delivery ?? pickup;
}

function isRemarkExpanded(orderId: number) {
  return !!expandedRemarks.value[orderId];
}

function toggleRemark(orderId: number) {
  expandedRemarks.value = {
    ...expandedRemarks.value,
    [orderId]: !expandedRemarks.value[orderId],
  };
}

function goLocation() {
  router.push('/location');
}

async function grab(id: number) {
  if (grabbingId.value !== null) return;
  grabbingId.value = id;
  try {
    await apiGrab(id);
    showToast('抢单成功');
    router.push(`/map/${id}`);
  } catch (e: any) {
    showToast(e.message || '抢单失败');
    load();
  } finally {
    grabbingId.value = null;
  }
}

async function reportAndSave(lng: number, lat: number, silent = false) {
  let text = '';
  try {
    await loadAmap(['AMap.Geocoder']);
    const addr = await reverseGeocode(lng, lat);
    if (addr) text = addr;
  } catch {
    /* 逆地理编码失败时回退坐标展示，不再沿用旧定位地名 */
  }
  if (!text) text = `已定位 (${lat.toFixed(3)}, ${lng.toFixed(3)})`;
  savedLoc.value = setSavedLocation({ lng, lat, text });
  renderHallMapMarkers(false);
  try {
    await apiReportLocation(lng, lat);
    await load();
    if (!silent) showToast('位置已更新');
  } catch {
    if (!silent) showToast('定位上报失败，请稍后重试');
  }
}

function refreshLocation() {
  if (!navigator.geolocation) {
    showToast('浏览器不支持定位，请手动选点');
    goLocation();
    return;
  }
  locating.value = true;
  navigator.geolocation.getCurrentPosition(
    async (pos) => {
      if (unmounted) return;
      try {
        await loadAmap(['AMap.Geocoder']).catch(() => false);
        if (unmounted) return;
        const gcj = await convertWgs84ToGcj02(pos.coords.longitude, pos.coords.latitude);
        if (unmounted) return;
        await reportAndSave(gcj.lng, gcj.lat, false);
      } finally {
        if (!unmounted) locating.value = false;
      }
    },
    () => {
      if (unmounted) return;
      locating.value = false;
      showToast('定位失败，请点定位栏手动选点');
    },
    { enableHighAccuracy: true, timeout: 8000, maximumAge: 10000 }
  );
}

async function syncInitialLocation() {
  const cached = getSavedLocation();
  savedLoc.value = cached;
  if (cached) {
    apiReportLocation(cached.lng, cached.lat)
      .then(() => {
        if (!unmounted) load();
      })
      .catch(() => {});
    return;
  }
  if (!navigator.geolocation) return;
  locating.value = true;
  navigator.geolocation.getCurrentPosition(
    async (pos) => {
      if (unmounted) return;
      try {
        await loadAmap(['AMap.Geocoder']).catch(() => false);
        if (unmounted) return;
        const gcj = await convertWgs84ToGcj02(pos.coords.longitude, pos.coords.latitude);
        if (unmounted) return;
        await reportAndSave(gcj.lng, gcj.lat, true);
      } finally {
        if (!unmounted) locating.value = false;
      }
    },
    () => {
      if (!unmounted) locating.value = false;
    },
    { enableHighAccuracy: true, timeout: 8000, maximumAge: 30000 }
  );
}

async function load() {
  loadFailed.value = false;
  try {
    orders.value = (await apiHall()) as any[];
    if (orders.value.length && !orders.value.some((o) => o.orderId === selectedOrderId.value)) {
      selectedOrderId.value = orders.value[0].orderId;
    }
    renderHallMapMarkers(false);
  } catch (e: any) {
    loadFailed.value = true;
    failMsg.value = e?.message || '加载失败，请确认后端已启动';
  } finally {
    loading.value = false;
    refreshing.value = false;
  }
}

watch(resolvedTheme, (theme) => {
  hallMap?.setMapStyle?.(mapStyleFor(theme));
});

onMounted(async () => {
  unsubTheme = subscribeTheme(({ resolved }) => {
    resolvedTheme.value = resolved;
  });
  window.addEventListener('resize', onWindowResize);
  loadRiderStatus();
  await load();
  syncInitialLocation();
  ensureHallMap();
});

onUnmounted(() => {
  unmounted = true;
  window.removeEventListener('resize', onWindowResize);
  if (resizeTimer) clearTimeout(resizeTimer);
  unsubTheme?.();
  hallMap?.destroy?.();
  hallMap = null;
});
</script>

<style scoped>
.hall {
  min-height: 100vh;
  background: var(--rider-bg-page);
  padding: 10px 12px calc(92px + env(safe-area-inset-bottom));
}

/* ---------------- 顶部悬浮液态玻璃定位胶囊 ---------------- */
.rider-nav {
  position: sticky;
  top: 10px;
  z-index: 25;
  padding: 10px 12px 9px;
  border-radius: 22px;
  margin-bottom: 12px;
}

.nav-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.loc-pill {
  flex: 1;
  min-width: 0;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 36px;
  padding: 0 12px;
  border: 1px solid var(--rider-border);
  border-radius: var(--rider-radius-full);
  background: var(--rider-primary-soft);
  color: var(--rider-text-1);
  font-size: 13.5px;
  font-weight: 600;
  cursor: pointer;
  text-align: left;
}

.loc-pin {
  color: var(--rider-primary);
  flex-shrink: 0;
}

.loc-text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.loc-caret {
  color: var(--rider-text-3);
  flex-shrink: 0;
}

.nav-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.icon-btn {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  border: 1px solid var(--rider-border);
  background: var(--rider-bg-card);
  color: var(--rider-text-2);
  display: grid;
  place-items: center;
  cursor: pointer;
}

.theme-emoji {
  font-size: 14px;
  line-height: 1;
}

.status-pill-btn {
  height: 34px;
  padding: 0 11px;
  border-radius: 999px;
  border: 1px solid var(--rider-border);
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  white-space: nowrap;
}

.status-pill-btn.is-online {
  background: var(--rider-primary-soft);
  color: var(--rider-primary-dark);
  border-color: rgba(36, 180, 90, 0.28);
}

.status-pill-btn.is-offline,
.status-pill-btn.is-sync {
  background: var(--rider-bg-fill);
  color: var(--rider-text-3);
}

.icon-btn.spinning :deep(.van-icon) {
  animation: spin 0.9s linear infinite;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.sub-bar {
  margin-top: 7px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11.5px;
  color: var(--rider-text-3);
}

.sub-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.sub-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.warn-ico {
  color: var(--rider-amber-text);
  flex-shrink: 0;
}

.pulse-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--rider-primary);
  box-shadow: 0 0 0 3px rgba(36, 180, 90, 0.22);
  flex-shrink: 0;
}

.hall-count {
  flex-shrink: 0;
  padding: 2px 9px;
  border-radius: var(--rider-radius-full);
  background: var(--rider-primary-soft);
  color: var(--rider-primary-dark);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

/* ---------------- 调度双栏布局（默认单栏，<768px 隐藏地图侧） ---------------- */
.dispatch-map-pane {
  display: none;
}

/* ---------------- 订单卡片（22px 实底卡） ---------------- */
.order-grid {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.order-card {
  background: var(--rider-bg-card);
  padding: 16px 15px 14px;
  border-radius: var(--rider-radius-lg);
  border: 1px solid var(--rider-border);
  box-shadow: var(--rider-shadow-1);
  transition: border-color 0.2s ease, box-shadow 0.2s ease, transform 0.18s var(--rider-spring);
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.shop {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  min-width: 0;
}

.pickup-tag {
  flex-shrink: 0;
  width: 20px;
  height: 20px;
  border-radius: 6px;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #ff9500 0%, #ff6b00 100%);
  color: #fff;
  font-size: 11px;
  font-weight: 700;
}

.shop-name {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--rider-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dist-pill {
  flex-shrink: 0;
  padding: 2px 8px;
  border-radius: var(--rider-radius-full);
  background: var(--rider-bg-fill);
  color: var(--rider-text-3);
  font-size: 11px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.dist-pill--blue {
  background: var(--rider-blue-50);
  color: var(--rider-blue);
}

.order-no {
  font-size: 12px;
  color: var(--rider-text-4);
  font-variant-numeric: tabular-nums;
  flex-shrink: 0;
}

/* 商家信息盒（不展示客户隐私） */
.merchant-box {
  padding: 10px 12px;
  border-radius: 14px;
  background: var(--rider-bg-fill);
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.merchant-line {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  color: var(--rider-text-1);
  font-size: 13px;
  font-weight: 500;
  line-height: 1.45;
}

.m-ico {
  flex-shrink: 0;
  margin-top: 2px;
  color: var(--rider-amber);
}

.m-addr {
  word-break: break-all;
}

.merchant-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.meta-chip {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 8px;
  border-radius: 8px;
  background: var(--rider-bg-card);
  border: 1px solid var(--rider-border);
  color: var(--rider-text-2);
  font-size: 11.5px;
}

.meta-chip--privacy {
  color: var(--rider-text-3);
  background: transparent;
}

/* 备注折叠卡（浅/暗自适应） */
.remark-accordion {
  margin-top: 9px;
  padding: 9px 11px;
  border-radius: 14px;
  background: var(--rider-amber-50);
  border: 1px solid rgba(255, 149, 0, 0.25);
  cursor: pointer;
  transition: box-shadow 0.2s ease, border-color 0.2s ease;
}

.remark-accordion.expanded {
  border-color: rgba(255, 149, 0, 0.48);
}

.remark-head {
  display: flex;
  align-items: center;
  gap: 7px;
}

.remark-badge {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 7px;
  border-radius: 999px;
  background: rgba(255, 149, 0, 0.18);
  color: var(--rider-amber-text);
  font-size: 11px;
  font-weight: 700;
}

.remark-preview {
  flex: 1;
  min-width: 0;
  font-size: 12.5px;
  color: var(--rider-text-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.remark-preview--label {
  font-weight: 600;
  color: var(--rider-amber-text);
}

.remark-toggle {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--rider-amber-text);
}

.remark-body {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed rgba(255, 149, 0, 0.28);
  font-size: 13px;
  line-height: 1.55;
  color: var(--rider-text-1);
  white-space: pre-wrap;
  word-break: break-word;
}

.remark-fade-enter-active,
.remark-fade-leave-active {
  transition: opacity 0.18s ease, transform 0.18s ease;
}

.remark-fade-enter-from,
.remark-fade-leave-to {
  opacity: 0;
  transform: translateY(-3px);
}

/* 费用与底部 */
.fee-row {
  display: flex;
  align-items: center;
  margin: 12px 0;
  padding: 10px 0;
  border-top: 1px solid var(--rider-hairline);
  border-bottom: 1px solid var(--rider-hairline);
}

.fee {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 3px;
}

.fee + .fee {
  border-left: 1px solid var(--rider-hairline);
}

.fee-label {
  font-size: 11px;
  color: var(--rider-text-3);
}

.fee-value {
  font-size: 14px;
  font-weight: 700;
  color: var(--rider-text-1);
  font-variant-numeric: tabular-nums;
}

.income .fee-value {
  color: var(--rider-primary);
  font-size: 17px;
}

.card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.time {
  font-size: 12px;
  color: var(--rider-text-4);
  font-variant-numeric: tabular-nums;
}

:deep(.card-foot .van-button--primary) {
  min-width: 92px;
  height: 36px;
  font-size: 13px;
  font-weight: 600;
  box-shadow: var(--rider-shadow-primary);
}

.load-failed {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 20px 0;
}

.ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ==================== 宽屏双栏调度台（>= 768px） ==================== */
@media (min-width: 768px) {
  .hall {
    max-width: 1360px;
    margin: 0 auto;
    padding: 14px 4px 24px;
  }

  .dispatch-split {
    display: grid;
    grid-template-columns: minmax(340px, 440px) minmax(0, 1fr);
    gap: 16px;
    align-items: start;
  }

  .order-card {
    cursor: pointer;
  }

  .order-card--selected {
    border-color: var(--rider-primary);
    box-shadow: 0 0 0 2px var(--rider-primary-soft), var(--rider-shadow-2);
  }

  .dispatch-map-pane {
    display: block;
    position: sticky;
    top: 108px;
    height: calc(100vh - 126px);
    min-height: 460px;
  }

  .dispatch-map-card {
    position: relative;
    width: 100%;
    height: 100%;
    border-radius: 26px;
    overflow: hidden;
    isolation: isolate;
    transform: translateZ(0);
    -webkit-mask-image: -webkit-radial-gradient(white, black);
    border: 1px solid var(--rider-border);
    box-shadow: var(--rider-shadow-2);
    background: var(--rider-bg-card);
  }

  .dispatch-map-canvas {
    width: 100%;
    height: 100%;
  }

  .dispatch-hud {
    position: absolute;
    top: 14px;
    left: 14px;
    right: 14px;
    z-index: 12;
    padding: 10px 14px;
    border-radius: 18px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
  }

  .hud-left {
    display: flex;
    align-items: center;
    gap: 8px;
  }

  .hud-dot {
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--rider-text-4);
  }

  .hud-dot--on {
    background: var(--rider-primary);
    box-shadow: 0 0 0 4px var(--rider-primary-soft);
  }

  .hud-title {
    font-size: 13.5px;
    font-weight: 700;
    color: var(--rider-text-1);
  }

  .hud-badge {
    padding: 2px 8px;
    border-radius: 999px;
    background: var(--rider-primary-soft);
    color: var(--rider-primary-dark);
    font-size: 11px;
    font-weight: 700;
  }

  .hud-right {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  .hud-btn {
    height: 28px;
    padding: 0 11px;
    border-radius: 999px;
    border: 1px solid var(--rider-border);
    background: var(--rider-bg-card);
    color: var(--rider-text-2);
    font-size: 12px;
    font-weight: 600;
    cursor: pointer;
  }

  .dispatch-bottom-bar {
    position: absolute;
    left: 14px;
    right: 14px;
    bottom: 14px;
    z-index: 12;
    padding: 14px 16px;
    border-radius: 22px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 14px;
  }

  .dispatch-bottom-bar--empty {
    justify-content: center;
    font-size: 13px;
    color: var(--rider-text-3);
  }

  .dbar-info {
    flex: 1;
    min-width: 0;
  }

  .dbar-top {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  .dbar-shop {
    font-size: 15px;
    font-weight: 700;
    color: var(--rider-text-1);
  }

  .dbar-sub {
    margin-top: 4px;
    font-size: 12px;
    color: var(--rider-text-3);
  }

  .dbar-metrics {
    margin-top: 6px;
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 12px;
    color: var(--rider-text-2);
    font-variant-numeric: tabular-nums;
  }

  .dbar-income {
    font-weight: 700;
    color: var(--rider-primary);
  }

  .dbar-grab-btn {
    flex-shrink: 0;
    min-width: 108px;
    height: 40px;
    font-weight: 700;
    box-shadow: var(--rider-shadow-primary);
  }
}
</style>
