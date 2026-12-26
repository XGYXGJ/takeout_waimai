<template>
  <div class="hall-page">
    <van-nav-bar title="领券大厅" left-arrow @click-left="$router.back()">
      <template #right>
        <button type="button" class="nav-link" @click="router.push('/coupons')">
          我的券
        </button>
      </template>
    </van-nav-bar>

    <div class="hall-wrap">
      <!-- 顶部聚合横幅 -->
      <section class="hall-banner">
        <div class="banner-main">
          <div class="banner-title">
            <van-icon name="coupon" size="18" />
            <span>天天领好券 · 点餐更划算</span>
          </div>
          <p class="banner-sub">
            当前可领 <b>{{ receivableCount }}</b> 张 · 共 {{ coupons.length }} 张在架活动券
          </p>
        </div>
        <button type="button" class="banner-cta" @click="router.push('/coupons')">
          我的优惠券
          <van-icon name="arrow" size="12" />
        </button>
      </section>

      <!-- 筛选与商家搜索 -->
      <section class="filter-bar">
        <div class="filter-chips">
          <button
            v-for="f in filterOptions"
            :key="f.value"
            type="button"
            class="filter-chip"
            :class="{ active: activeFilter === f.value }"
            @click="activeFilter = f.value"
          >
            {{ f.label }}
          </button>
        </div>
        <div class="search-box">
          <van-icon name="search" size="14" class="search-ico" />
          <input
            v-model="keyword"
            type="text"
            class="search-input"
            placeholder="搜商家名称或券名"
          />
          <van-icon v-if="keyword" name="clear" size="14" class="search-clear" @click="keyword = ''" />
        </div>
      </section>

      <!-- 票券列表 -->
      <article
        class="coupon-card"
        v-for="c in filteredCoupons"
        :key="c.couponId"
        :class="{
          'coupon-card--discount': c.type === 2 && !c.soldOut,
          'coupon-card--soldout': c.soldOut,
        }"
      >
        <div class="coupon-left">
          <div class="coupon-amount" v-if="c.type === 2">
            {{ formatDiscountRate(c.discountRate) }}<span class="coupon-unit">折</span>
          </div>
          <div class="coupon-amount" v-else>
            <span class="coupon-unit">¥</span>{{ formatFace(c.discountAmount) }}
          </div>
          <div class="coupon-label" v-if="Number(c.thresholdAmount) > 0">
            满{{ formatFace(c.thresholdAmount) }}可用
          </div>
          <div class="coupon-label" v-else>无门槛</div>
        </div>

        <!-- 票券锯齿分割线 -->
        <div class="coupon-divider" aria-hidden="true"></div>

        <div class="coupon-info">
          <div class="coupon-head">
            <h3 class="coupon-name">{{ c.name }}</h3>
            <span class="coupon-type-tag">{{ c.type === 2 ? '折扣券' : '满减券' }}</span>
          </div>

          <!-- 可点击的商家入口 -->
          <button
            type="button"
            class="coupon-merchant"
            @click="goMerchant(c)"
          >
            <img v-if="c.merchantLogo" :src="c.merchantLogo" :alt="c.merchantName" class="merchant-mini-logo" />
            <van-icon v-else name="shop-o" size="13" />
            <span class="merchant-name-text">{{ c.merchantName || '全平台通用' }}</span>
            <van-icon name="arrow" size="11" class="merchant-arrow" />
          </button>

          <div class="coupon-meta">
            <span class="coupon-time">
              <van-icon name="clock-o" size="11" />
              有效期至 {{ formatDate(c.endTime) }}
            </span>
            <span v-if="c.totalCount > 0 && !c.soldOut" class="coupon-remain">
              剩 {{ c.remainCount }} 张
            </span>
          </div>

          <div v-if="c.totalCount > 0" class="progress-track">
            <div class="progress-fill" :style="{ width: `${receivedPct(c)}%` }"></div>
          </div>
        </div>

        <div class="coupon-action">
          <!-- 可领取：立即领取 + 进店逛逛 -->
          <template v-if="canReceive(c)">
            <van-button
              size="small"
              round
              type="danger"
              color="var(--wm-primary)"
              :loading="receivingId === c.couponId"
              @click="receive(c)"
            >
              立即领取
            </van-button>
            <button type="button" class="go-shop-link" @click="goMerchant(c)">
              {{ c.merchantId > 0 ? '进店逛逛' : '去首页' }} ›
            </button>
          </template>

          <!-- 已领达限：直接引导去商家消费使用 -->
          <template v-else-if="c.reachLimit && !c.soldOut">
            <van-button
              size="small"
              round
              type="warning"
              color="#ff8a00"
              @click="goMerchant(c)"
            >
              去使用
            </van-button>
            <span class="claimed-hint">已领取</span>
          </template>

          <!-- 已抢完 -->
          <template v-else>
            <van-button size="small" round disabled>已抢完</van-button>
            <button type="button" class="go-shop-link" @click="goMerchant(c)">
              {{ c.merchantId > 0 ? '进店看看' : '逛逛首页' }} ›
            </button>
          </template>
        </div>
      </article>

      <van-empty
        v-if="!loading && !filteredCoupons.length"
        :description="coupons.length ? '没有符合筛选条件的优惠券' : '暂无优惠券可领'"
      >
        <van-button v-if="coupons.length" size="small" round plain type="primary" @click="resetFilter">
          查看全部优惠券
        </van-button>
      </van-empty>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { hasValidSession } from '@waimai/shared';
import { apiCouponHall, apiReceiveCoupon } from '@/api';

const router = useRouter();
const loading = ref(true);
const coupons = ref<any[]>([]);
const receivingId = ref<number | null>(null);
const activeFilter = ref<'all' | 'receivable' | 'minus' | 'discount'>('all');
const keyword = ref('');

const filterOptions = [
  { label: '全部', value: 'all' as const },
  { label: '可领取', value: 'receivable' as const },
  { label: '满减券', value: 'minus' as const },
  { label: '折扣券', value: 'discount' as const },
];

const receivableCount = computed(() => coupons.value.filter((c) => canReceive(c)).length);

const filteredCoupons = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return coupons.value.filter((c) => {
    if (activeFilter.value === 'receivable' && !canReceive(c)) return false;
    if (activeFilter.value === 'minus' && c.type === 2) return false;
    if (activeFilter.value === 'discount' && c.type !== 2) return false;
    if (!kw) return true;
    return [c.name, c.merchantName]
      .filter(Boolean)
      .join(' ')
      .toLowerCase()
      .includes(kw);
  });
});

function canReceive(c: any) {
  return !c.soldOut && !c.reachLimit;
}

function formatFace(v: any) {
  const n = Number(v || 0);
  return Number.isInteger(n) ? String(n) : n.toFixed(1);
}

function formatDiscountRate(rate: any) {
  const val = Number(rate || 0) * 10;
  return Number.isInteger(val) ? String(val) : val.toFixed(1);
}

function formatDate(raw?: string) {
  if (!raw) return '长期有效';
  return String(raw).replace('T', ' ').slice(0, 10);
}

function receivedPct(c: any) {
  if (!c.totalCount || c.totalCount <= 0) return 0;
  return Math.min(100, Math.round(((c.receivedCount || 0) / c.totalCount) * 100));
}

function goMerchant(c: any) {
  if (c.merchantId && Number(c.merchantId) > 0) {
    router.push(`/merchant/${c.merchantId}`);
  } else {
    router.push('/');
  }
}

function resetFilter() {
  activeFilter.value = 'all';
  keyword.value = '';
}

async function receive(c: any) {
  if (!canReceive(c) || receivingId.value) return;
  if (!hasValidSession()) {
    showToast('请先登录后再领取优惠券');
    router.push({ path: '/login', query: { redirect: '/coupon-hall' } });
    return;
  }
  receivingId.value = c.couponId;
  try {
    await apiReceiveCoupon(c.couponId);
    showToast('领取成功，快去进店使用吧');
    await load();
  } catch (e: any) {
    showToast(e.message || '领取失败');
  } finally {
    receivingId.value = null;
  }
}

async function load() {
  loading.value = true;
  try {
    const data: any = await apiCouponHall();
    coupons.value = data?.records || [];
  } catch {
    /* 静默 */
  } finally {
    loading.value = false;
  }
}

onMounted(load);
</script>

<style scoped>
.hall-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: var(--wm-space-8);
}

.nav-link {
  border: none;
  background: transparent;
  color: var(--wm-primary);
  font-size: 13.5px;
  font-weight: 600;
  cursor: pointer;
}

.hall-wrap {
  max-width: 780px;
  margin: 0 auto;
  padding: 12px;
}

/* 顶部聚合横幅 */
.hall-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 16px;
  margin-bottom: 12px;
  border-radius: 18px;
  background: linear-gradient(135deg, #ff5f43 0%, #ff3b30 100%);
  color: #fff;
  box-shadow: 0 8px 20px rgba(255, 59, 48, 0.22);
}

.banner-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 16px;
  font-weight: 700;
}

.banner-sub {
  margin: 5px 0 0;
  font-size: 12px;
  opacity: 0.92;
}

.banner-cta {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 7px 12px;
  border: none;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.95);
  color: var(--wm-primary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

/* 筛选栏 */
.filter-bar {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-bottom: 12px;
}

.filter-chips {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.filter-chip {
  border: 0.5px solid var(--wm-border);
  background: var(--wm-bg-card);
  color: var(--wm-text-2);
  border-radius: 999px;
  padding: 5px 13px;
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
}

.filter-chip.active {
  background: var(--wm-primary-50);
  border-color: var(--wm-primary);
  color: var(--wm-primary);
  font-weight: 600;
}

.search-box {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 12px;
  border-radius: 12px;
  background: var(--wm-bg-card);
  border: 0.5px solid var(--wm-hairline);
}

.search-ico,
.search-clear {
  color: var(--wm-text-4);
}

.search-input {
  flex: 1;
  border: none;
  outline: none;
  background: transparent;
  font-size: 13px;
  color: var(--wm-text-1);
}

/* 票券卡片 */
.coupon-card {
  position: relative;
  display: flex;
  align-items: stretch;
  margin-bottom: 12px;
  background: var(--wm-bg-card);
  border-radius: 16px;
  box-shadow: var(--wm-shadow-1);
  overflow: hidden;
}

.coupon-card--soldout {
  opacity: 0.72;
}

.coupon-left {
  flex: 0 0 88px;
  width: 88px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
  padding: 14px 6px;
  background: linear-gradient(155deg, #ff5d47 0%, #ff3b30 100%);
  color: #fff;
}

.coupon-card--discount .coupon-left {
  background: linear-gradient(155deg, #ffa024 0%, #ff7a00 100%);
}

.coupon-card--soldout .coupon-left {
  background: #aeaeb2;
}

.coupon-amount {
  display: flex;
  align-items: baseline;
  gap: 1px;
  font-size: 26px;
  font-weight: 700;
  line-height: 1.1;
  font-variant-numeric: tabular-nums;
}

.coupon-unit {
  font-size: 13px;
  font-weight: 500;
}

.coupon-label {
  font-size: 11px;
  opacity: 0.92;
}

/* 票券虚线 + 上下缺口 */
.coupon-divider {
  position: relative;
  width: 1px;
  border-left: 1px dashed rgba(60, 60, 67, 0.14);
}

.coupon-divider::before,
.coupon-divider::after {
  content: '';
  position: absolute;
  left: -7px;
  width: 13px;
  height: 13px;
  border-radius: 50%;
  background: var(--wm-bg-page);
}

.coupon-divider::before { top: -7px; }
.coupon-divider::after { bottom: -7px; }

.coupon-info {
  flex: 1;
  min-width: 0;
  padding: 12px 8px 12px 10px;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 5px;
}

.coupon-head {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
}

.coupon-name {
  margin: 0;
  flex: 1;
  min-width: 0;
  font-size: 14.5px;
  font-weight: 700;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.coupon-type-tag {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-size: 10px;
  font-weight: 600;
}

.coupon-merchant {
  align-self: flex-start;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  max-width: 100%;
  padding: 3px 8px 3px 5px;
  border: none;
  border-radius: 999px;
  background: var(--wm-bg-page);
  color: var(--wm-text-1);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}

.merchant-mini-logo {
  width: 16px;
  height: 16px;
  border-radius: 4px;
  object-fit: cover;
}

.merchant-name-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.merchant-arrow {
  color: var(--wm-text-4);
}

.coupon-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px 6px;
  font-size: 11px;
  color: var(--wm-text-3);
}

.coupon-time {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  white-space: nowrap;
}

.coupon-remain {
  color: var(--wm-amber-text);
  font-weight: 600;
  white-space: nowrap;
  flex-shrink: 0;
  font-variant-numeric: tabular-nums;
}

.progress-track {
  height: 4px;
  border-radius: 999px;
  background: var(--wm-bg-fill);
  overflow: hidden;
}

.progress-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #ff8a00, #ff3b30);
}

.coupon-action {
  flex-shrink: 0;
  width: 82px;
  padding: 12px 8px 12px 2px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
}

.coupon-action :deep(.van-button) {
  width: 100%;
  height: 32px;
  font-weight: 600;
}

.go-shop-link {
  border: none;
  background: transparent;
  color: var(--wm-primary);
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
  padding: 2px 4px;
}

.claimed-hint {
  font-size: 11px;
  color: var(--wm-text-4);
}
</style>
