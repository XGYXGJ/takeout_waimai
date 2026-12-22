<template>
  <div class="delivering">
    <van-nav-bar title="进行中订单">
      <template #right>
        <van-icon name="replay" size="18" @click="load" />
      </template>
    </van-nav-bar>

    <!-- 骑手本人信息条（本人、商家、客户三方信息闭环） -->
    <section class="rider-self-card" v-if="riderInfo">
      <div class="self-avatar">
        <van-icon name="logistics" size="18" />
      </div>
      <div class="self-main">
        <div class="self-top">
          <span class="self-badge">骑手本人</span>
          <span class="self-name">{{ riderInfo.realName || '骑手' }}</span>
        </div>
        <div class="self-sub">
          <span v-if="riderInfo.phone">
            <van-icon name="phone-o" size="12" /> {{ riderInfo.phone }}
          </span>
          <span class="self-loc" @click="router.push('/location')">
            <van-icon name="location-o" size="12" /> {{ currentLocText }}
          </span>
        </div>
      </div>
      <span class="self-count" v-if="activeCount > 0">在途 {{ activeCount }} 单</span>
    </section>

    <div class="order-grid">
      <article class="order-card" v-for="o in orders" :key="o.orderId">
        <div class="card-head">
          <div class="head-left">
            <span class="shop-name">{{ o.merchantName || '未知商家' }}</span>
            <span v-if="o.itemsSummary" class="goods-chip">{{ o.itemsSummary }}</span>
          </div>
          <span
            class="status-pill"
            :class="o.status === 'DELIVERING' ? 'status-pill--blue' : o.status === 'DELIVERED' ? 'status-pill--done' : 'status-pill--amber'"
          >
            {{ statusText(o.status) }}
          </span>
        </div>

        <!-- 商家与客户完整双段路线卡 -->
        <div class="party-route">
          <!-- 取餐商家 -->
          <div class="party-block">
            <div class="party-rail">
              <span class="party-dot party-dot--shop">取</span>
              <span class="party-line"></span>
            </div>
            <div class="party-content">
              <div class="party-title-row">
                <span class="party-role">商家 · {{ o.merchantName || '未知商家' }}</span>
                <span v-if="o.pickupDistanceKm != null" class="party-dist">
                  距你 {{ formatDistance(o.pickupDistanceKm) }}
                </span>
              </div>
              <div class="party-addr">{{ o.merchantAddress || '商家暂未填写地址' }}</div>
              <div class="party-contact" v-if="o.merchantPhone">
                <a class="tel-link" :href="`tel:${o.merchantPhone}`" @click.stop>
                  <van-icon name="phone-o" size="12" />
                  商家电话 {{ o.merchantPhone }}
                </a>
              </div>
            </div>
          </div>

          <!-- 收餐客户 -->
          <div class="party-block">
            <div class="party-rail">
              <span class="party-dot party-dot--user">送</span>
            </div>
            <div class="party-content">
              <div class="party-title-row">
                <span class="party-role">顾客 · {{ o.contact || '匿名顾客' }}</span>
                <span v-if="o.distanceKm != null" class="party-dist party-dist--green">
                  距店 {{ formatDistance(o.distanceKm) }}
                </span>
              </div>
              <div class="party-addr">{{ o.addressText || '未填写收货地址' }}</div>
              <div class="party-contact" v-if="o.phone">
                <a class="tel-link tel-link--user" :href="`tel:${o.phone}`" @click.stop>
                  <van-icon name="phone-o" size="12" />
                  顾客手机 {{ o.phone }}
                </a>
              </div>
            </div>
          </div>
        </div>

        <!-- 客户备注（点击可折叠/展开） -->
        <div
          v-if="o.remark && o.remark.trim()"
          class="remark-box"
          :class="{ collapsed: isCollapsed(o.orderId) }"
          @click="toggleRemark(o.orderId)"
        >
          <div class="remark-head">
            <span class="remark-tag">
              <van-icon name="notes-o" size="12" />
              顾客备注
            </span>
            <span class="remark-action">
              {{ isCollapsed(o.orderId) ? '展开' : '收起' }}
              <van-icon :name="isCollapsed(o.orderId) ? 'arrow-down' : 'arrow-up'" size="11" />
            </span>
          </div>
          <p class="remark-text" :class="{ clamp: isCollapsed(o.orderId) }">{{ o.remark }}</p>
        </div>

        <div class="fee-row">
          <div class="fee">
            <span class="fee-label">配送费</span>
            <span class="fee-value">{{ formatMoney(o.deliveryFee) }}</span>
          </div>
          <div class="fee">
            <span class="fee-label">配送里程</span>
            <span class="fee-value">{{ totalDistKm(o) == null ? '—' : formatDistance(totalDistKm(o)!) }}</span>
          </div>
          <div class="fee income">
            <span class="fee-label">本单到手</span>
            <span class="fee-value">{{ formatMoney(o.riderIncome) }}</span>
          </div>
        </div>

        <div class="card-foot">
          <span class="order-no">#{{ String(o.orderNo || '').slice(-6) || o.orderId }}</span>
          <div class="ops">
            <van-button size="small" round plain icon="chat-o" @click="goChat(o.orderId)">沟通</van-button>
            <van-button size="small" round plain icon="location-o" @click="goMap(o.orderId)">地图</van-button>
            <van-button
              v-if="o.status === 'ACCEPTED' || o.status === 'WAITING_PICKUP'"
              size="small"
              round
              type="primary"
              color="var(--rider-primary)"
              :loading="actingId === o.orderId"
              :disabled="actingId !== null"
              @click="pickup(o.orderId)"
            >
              {{ o.status === 'ACCEPTED' ? '我已取餐' : '确认取餐' }}
            </van-button>
            <van-button
              v-if="o.status === 'DELIVERING'"
              size="small"
              round
              type="success"
              color="var(--rider-primary)"
              :loading="actingId === o.orderId"
              :disabled="actingId !== null"
              @click="deliver(o.orderId)"
            >
              确认送达
            </van-button>
          </div>
        </div>
      </article>
    </div>

    <div v-if="loading && !orders.length" style="padding:72px 16px;display:flex;justify-content:center;">
      <van-loading size="24" vertical>正在加载进行中订单…</van-loading>
    </div>
    <van-empty v-else-if="!orders.length && !loadFailed" description="暂无进行中订单">
      <van-button round type="primary" color="var(--rider-primary)" size="small" @click="router.push('/')">
        去抢单大厅看看
      </van-button>
    </van-empty>

    <div v-if="loadFailed" class="load-failed">
      <van-empty :description="failMsg" />
      <van-button type="primary" round size="small" @click="load">重新加载</van-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue';
import { useRouter } from 'vue-router';
import { showToast, showConfirmDialog } from 'vant';
import { apiDeliveries, apiPickup, apiDeliver, apiRiderInfo } from '@/api';
import { formatDistance, formatMoney, getSavedLocation, locationLabel } from '@waimai/shared';

const router = useRouter();
const orders = ref<any[]>([]);
const loading = ref(true);
const riderInfo = ref<any>(null);
const actingId = ref<number | null>(null);
const loadFailed = ref(false);
const failMsg = ref('加载失败');
const collapsedMap = ref<Record<number, boolean>>({});
const savedLoc = ref(getSavedLocation());

const currentLocText = computed(() => (savedLoc.value ? locationLabel(savedLoc.value) : '点此设置定位'));
const activeCount = computed(() =>
  orders.value.filter(
    (o) => o.status === 'ACCEPTED' || o.status === 'WAITING_PICKUP' || o.status === 'DELIVERING'
  ).length
);

function isCollapsed(orderId: number) {
  return !!collapsedMap.value[orderId];
}

function toggleRemark(orderId: number) {
  collapsedMap.value = { ...collapsedMap.value, [orderId]: !collapsedMap.value[orderId] };
}

function goChat(orderId: number) {
  router.push(`/chat/${orderId}`);
}

function goMap(orderId: number) {
  router.push(`/map/${orderId}`);
}

function statusText(s?: string): string {
  return (
    {
      ACCEPTED: '商家备餐中',
      WAITING_PICKUP: '待取餐',
      DELIVERING: '配送中',
      DELIVERED: '已送达',
    }[s || ''] || s || ''
  );
}

async function pickup(id: number) {
  if (actingId.value !== null) return;
  actingId.value = id;
  try {
    await apiPickup(id);
    showToast('已取餐，开始配送');
    await load();
  } catch (e: any) {
    showToast(e.message || '操作失败');
  } finally {
    actingId.value = null;
  }
}

async function deliver(id: number) {
  if (actingId.value !== null) return;
  actingId.value = id;
  try {
    try {
      await showConfirmDialog({
        title: '确认送达',
        message: '请确认餐品已交到顾客手中或已按备注放置，送达后不可撤回。',
        confirmButtonText: '确认已送达',
      });
    } catch {
      return;
    }
    await apiDeliver(id);
    showToast('已确认送达');
    await load();
  } catch (e: any) {
    showToast(e.message || '操作失败');
  } finally {
    actingId.value = null;
  }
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

async function load() {
  loadFailed.value = false;
  savedLoc.value = getSavedLocation();
  try {
    const [list, info] = await Promise.all([
      apiDeliveries(),
      apiRiderInfo().catch(() => null),
    ]);
    orders.value = ((list as any[]) || []).filter(
      (o) => o.status === 'ACCEPTED' || o.status === 'WAITING_PICKUP' || o.status === 'DELIVERING'
    );
    if (info) riderInfo.value = info;
  } catch (e: any) {
    loadFailed.value = true;
    failMsg.value = e?.message || '加载失败，请确认后端已启动';
  } finally {
    loading.value = false;
  }
}

onMounted(load);
</script>

<style scoped>
.delivering {
  min-height: 100vh;
  padding-bottom: calc(74px + env(safe-area-inset-bottom));
  background: var(--rider-bg-page);
}

/* 骑手本人信息条 */
.rider-self-card {
  margin: 10px 12px 0;
  padding: 12px 14px;
  display: flex;
  align-items: center;
  gap: 10px;
  background: linear-gradient(135deg, var(--rider-primary-50) 0%, var(--rider-bg-card) 100%);
  border-radius: 16px;
  border: 0.5px solid rgba(36, 180, 90, 0.25);
  box-shadow: var(--rider-shadow-1);
}

.self-avatar {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  background: var(--rider-primary);
  color: #fff;
  display: grid;
  place-items: center;
  flex-shrink: 0;
}

.self-main {
  flex: 1;
  min-width: 0;
}

.self-top {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.self-badge {
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--rider-primary-50);
  color: var(--rider-primary-dark);
  font-size: 10.5px;
  font-weight: 700;
}

.self-name {
  font-size: 14.5px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.self-sub {
  margin-top: 4px;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 12px;
  color: var(--rider-text-3);
}

.self-loc {
  color: var(--rider-primary-dark);
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 210px;
}

.self-count {
  flex-shrink: 0;
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--rider-blue-50);
  color: var(--rider-blue);
  font-size: 11.5px;
  font-weight: 700;
}

/* 订单卡片 */
.order-grid {
  padding: 10px 12px 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.order-card {
  background: var(--rider-bg-card);
  border-radius: var(--rider-radius-lg);
  padding: 15px 14px 14px;
  border: 0.5px solid var(--rider-hairline);
  box-shadow: var(--rider-shadow-1);
}

.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  margin-bottom: 11px;
}

.head-left {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  min-width: 0;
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

.goods-chip {
  flex-shrink: 0;
  padding: 1px 7px;
  border-radius: 6px;
  background: var(--rider-bg-page);
  color: var(--rider-text-3);
  font-size: 11px;
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.status-pill {
  flex-shrink: 0;
  padding: 2px 9px;
  border-radius: var(--rider-radius-full);
  font-size: 11px;
  font-weight: 600;
}

.status-pill--amber {
  background: var(--rider-amber-50);
  color: var(--rider-amber-text);
}

.status-pill--blue {
  background: var(--rider-blue-50);
  color: var(--rider-blue);
}

.status-pill--done {
  background: var(--rider-bg-fill);
  color: var(--rider-text-3);
}

/* 商家 + 客户双段路线块 */
.party-route {
  padding: 11px 12px;
  border-radius: 13px;
  background: var(--rider-bg-page);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.party-block {
  display: flex;
  gap: 9px;
}

.party-rail {
  display: flex;
  flex-direction: column;
  align-items: center;
  flex-shrink: 0;
}

.party-dot {
  width: 22px;
  height: 22px;
  border-radius: 7px;
  display: grid;
  place-items: center;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
}

.party-dot--shop {
  background: linear-gradient(135deg, #ff9500 0%, #ff6b00 100%);
}

.party-dot--user {
  background: linear-gradient(135deg, #24b45a 0%, #169c46 100%);
}

.party-line {
  width: 1.5px;
  flex: 1;
  min-height: 16px;
  margin-top: 4px;
  background: repeating-linear-gradient(
    to bottom,
    rgba(60, 60, 67, 0.25) 0 4px,
    transparent 4px 8px
  );
}

.party-content {
  flex: 1;
  min-width: 0;
}

.party-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.party-role {
  font-size: 13px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.party-dist {
  flex-shrink: 0;
  font-size: 11px;
  font-weight: 600;
  color: var(--rider-blue);
}

.party-dist--green {
  color: var(--rider-primary-dark);
}

.party-addr {
  margin-top: 2px;
  font-size: 12.5px;
  color: var(--rider-text-2);
  line-height: 1.45;
  word-break: break-all;
}

.party-contact {
  margin-top: 4px;
}

.tel-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(255, 149, 0, 0.12);
  color: var(--rider-amber-text);
  font-size: 11.5px;
  font-weight: 600;
  text-decoration: none;
}

.tel-link--user {
  background: rgba(36, 180, 90, 0.12);
  color: var(--rider-primary-dark);
}

/* 备注区 */
.remark-box {
  margin-top: 9px;
  padding: 9px 11px;
  border-radius: 12px;
  background: var(--rider-amber-50);
  border: 0.5px solid rgba(255, 149, 0, 0.3);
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
  gap: 3px;
  font-size: 11.5px;
  font-weight: 700;
  color: var(--rider-amber-text);
}

.remark-action {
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
  color: var(--rider-amber-text);
  white-space: pre-wrap;
  word-break: break-word;
}

.remark-text.clamp {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

/* 费用与按钮 */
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

.fee.income .fee-value {
  color: var(--rider-primary);
  font-size: 17px;
}

.card-foot {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.order-no {
  color: var(--rider-text-4);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.ops {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  justify-content: flex-end;
}

.ops :deep(.van-button) {
  min-height: 34px;
  font-size: 12px;
}

.ops :deep(.van-button--success),
.ops :deep(.van-button--primary) {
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
