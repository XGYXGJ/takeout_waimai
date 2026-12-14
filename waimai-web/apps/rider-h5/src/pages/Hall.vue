<template>
  <div class="hall">
    <!-- 顶部 Apple 毛玻璃导航头：像用户端一样直接展示骑手当前定位，方便确认与切换 -->
    <header class="rider-nav">
      <div class="nav-top">
        <button class="loc-pill pressable" type="button" @click="goLocation">
          <van-icon name="location" size="15" class="loc-pin" />
          <span class="loc-text">{{ locationText }}</span>
          <van-icon name="arrow-down" size="11" class="loc-caret" />
        </button>
        <div class="nav-actions">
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
            class="icon-btn pressable"
            type="button"
            :style="{
              width: 'auto',
              padding: '0 10px',
              fontSize: '12px',
              fontWeight: 600,
              background: workStatus === null ? 'rgba(100,116,139,0.12)' : isOnline ? 'rgba(16,185,129,0.14)' : 'rgba(100,116,139,0.14)',
              color: workStatus === null ? '#94a3b8' : isOnline ? '#059669' : '#64748b',
            }"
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

    <van-pull-refresh v-model="refreshing" @refresh="load">
      <div class="order-grid">
        <article class="order-card" v-for="o in orders" :key="o.orderId">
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
            @click="toggleRemark(o.orderId)"
            @keyup.enter="toggleRemark(o.orderId)"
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
              <span class="fee-value">{{ distText(o.distanceKm) }}</span>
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
              @click="grab(o.orderId)"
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
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue';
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

const locationText = computed(() => {
  if (locating.value) return '正在获取当前位置…';
  if (!savedLoc.value) return '点击确认当前位置';
  return locationLabel(savedLoc.value);
});

/** 本地已有定位或后端算出了「骑手 → 商家」距离，说明位置已上报 */
const hasLoc = computed(() => !!savedLoc.value || orders.value.some((o) => o.pickupDistanceKm != null));

function distText(km?: number | null): string {
  return km == null ? '—' : formatDistance(km);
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
      try {
        await loadAmap(['AMap.Geocoder']).catch(() => false);
        const gcj = await convertWgs84ToGcj02(pos.coords.longitude, pos.coords.latitude);
        await reportAndSave(gcj.lng, gcj.lat, false);
      } finally {
        locating.value = false;
      }
    },
    () => {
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
    // 已有骑手确认过的位置：先立刻同步给后端按距离排序
    apiReportLocation(cached.lng, cached.lat)
      .then(() => load())
      .catch(() => {});
    return;
  }
  if (!navigator.geolocation) return;
  locating.value = true;
  navigator.geolocation.getCurrentPosition(
    async (pos) => {
      try {
        await loadAmap(['AMap.Geocoder']).catch(() => false);
        const gcj = await convertWgs84ToGcj02(pos.coords.longitude, pos.coords.latitude);
        await reportAndSave(gcj.lng, gcj.lat, true);
      } finally {
        locating.value = false;
      }
    },
    () => {
      locating.value = false;
    },
    { enableHighAccuracy: true, timeout: 8000, maximumAge: 30000 }
  );
}

async function load() {
  loadFailed.value = false;
  try {
    orders.value = (await apiHall()) as any[];
  } catch (e: any) {
    loadFailed.value = true;
    failMsg.value = e?.message || '加载失败，请确认后端已启动';
  } finally {
    loading.value = false;
    refreshing.value = false;
  }
}

onMounted(async () => {
  loadRiderStatus();
  await load();
  syncInitialLocation();
});
</script>

<style scoped>
.hall {
  min-height: 100vh;
  background: var(--rider-bg-page);
  padding-bottom: calc(74px + env(safe-area-inset-bottom));
}

/* ---------------- 顶部 Apple 毛玻璃定位头（对齐用户端首页体验） ---------------- */
.rider-nav {
  position: sticky;
  top: 0;
  z-index: 20;
  padding: 10px 12px 9px;
  background: rgba(255, 255, 255, 0.88);
  backdrop-filter: blur(18px);
  -webkit-backdrop-filter: blur(18px);
  border-bottom: 0.5px solid var(--rider-hairline);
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
  border: 0.5px solid rgba(36, 180, 90, 0.25);
  border-radius: var(--rider-radius-full);
  background: var(--rider-primary-50);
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
  border: 0.5px solid var(--rider-hairline);
  background: var(--rider-bg-card);
  color: var(--rider-text-2);
  display: grid;
  place-items: center;
  cursor: pointer;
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
  padding: 1px 8px;
  border-radius: var(--rider-radius-full);
  background: var(--rider-primary-50);
  color: var(--rider-primary-dark);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

/* ---------------- 订单卡片 ---------------- */
.order-grid {
  padding: 10px 12px 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.order-card {
  background: var(--rider-bg-card);
  padding: 15px 14px 14px;
  border-radius: var(--rider-radius-lg);
  border: 0.5px solid var(--rider-hairline);
  box-shadow: var(--rider-shadow-1);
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
  padding: 2px 7px;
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
  border-radius: 12px;
  background: var(--rider-bg-page);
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
  color: #e67700;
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
  border-radius: 6px;
  background: var(--rider-bg-card);
  border: 0.5px solid var(--rider-hairline);
  color: var(--rider-text-2);
  font-size: 11.5px;
}

.meta-chip--privacy {
  color: var(--rider-text-3);
  background: rgba(60, 60, 67, 0.04);
}

/* 备注折叠卡（美观可点击展开） */
.remark-accordion {
  margin-top: 9px;
  padding: 9px 11px;
  border-radius: 12px;
  background: linear-gradient(180deg, #fffaf0 0%, #fff6e5 100%);
  border: 0.5px solid rgba(255, 149, 0, 0.28);
  cursor: pointer;
  transition: box-shadow 0.2s ease, border-color 0.2s ease;
}

.remark-accordion.expanded {
  border-color: rgba(255, 149, 0, 0.5);
  box-shadow: 0 3px 10px rgba(255, 149, 0, 0.1);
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
  background: rgba(255, 149, 0, 0.16);
  color: #b45309;
  font-size: 11px;
  font-weight: 700;
}

.remark-preview {
  flex: 1;
  min-width: 0;
  font-size: 12.5px;
  color: #7c4a03;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.remark-preview--label {
  font-weight: 600;
  color: #9a5b04;
}

.remark-toggle {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: 11.5px;
  font-weight: 600;
  color: #d97706;
}

.remark-body {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 0.5px dashed rgba(217, 119, 6, 0.28);
  font-size: 13px;
  line-height: 1.55;
  color: #5c3702;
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
  border-top: 0.5px solid var(--rider-hairline);
  border-bottom: 0.5px solid var(--rider-hairline);
}

.fee {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 3px;
}

.fee + .fee {
  border-left: 0.5px solid var(--rider-hairline);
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
  min-width: 88px;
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

@media (min-width: 768px) {
  .order-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 14px;
  }
}
</style>
