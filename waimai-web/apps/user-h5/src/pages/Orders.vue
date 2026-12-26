<template>
  <div class="orders-page">
    <!-- 顶部吸顶搜索栏 + 售后快捷入口 -->
    <header class="orders-header">
      <div class="search-wrap">
        <van-icon name="search" size="15" class="search-ico" />
        <input
          v-model="keyword"
          type="search"
          class="search-input"
          placeholder="搜索我的订单（店名 / 菜品 / 订单号）"
          @keyup.enter="onSearch"
        />
        <van-icon v-if="keyword" name="clear" size="15" class="clear-ico" @click="clearSearch" />
      </div>
      <button type="button" class="hdr-btn pressable" @click="onSearch" v-if="keyword.trim()">
        搜索
      </button>
      <button type="button" class="hdr-icon-btn pressable" @click="router.push('/tickets')" v-else>
        <van-icon name="service-o" size="18" />
        <span>售后</span>
      </button>
    </header>

    <!-- 5 态分类 Tab -->
    <div class="tabs-shell">
      <van-tabs v-model:active="activeTab" line-width="22px" line-height="3px" color="var(--wm-primary)">
        <van-tab v-for="t in tabs" :key="t.key" :title="t.label" :name="t.key" />
      </van-tabs>
    </div>

    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        finished-text=""
        @load="load"
        class="order-list"
        :class="{ 'is-switching': switching }"
      >
        <article class="order-card" v-for="o in orders" :key="o.id" @click="goDetail(o.id)">
          <!-- 卡片头部：品牌店铺名 + 进店箭头 | 订单状态 -->
          <div class="card-head">
            <div class="shop-link" @click.stop="goShop(o.merchantId)">
              <span class="shop-badge-ico">
                <van-icon name="shop" size="12" />
              </span>
              <span class="shop-name">{{ o.merchantName || '外卖门店' }}</span>
              <van-icon name="arrow" size="12" class="shop-arrow" />
            </div>
            <span class="status-text" :class="statusClass(o.status)">
              <i v-if="isActiveStatus(o.status)" class="status-dot" aria-hidden="true"></i>
              {{ statusText(o.status) }}
            </span>
          </div>

          <!-- 卡片主体：菜品实拍图 + 菜品/时间/地址信息 + 右侧价格 -->
          <div class="card-body">
            <div class="dish-thumb" :style="thumbStyle(o.coverImage, o.merchantId || o.id)">
              <span v-if="!o.coverImage" class="thumb-letter">{{ (o.merchantName || '餐')[0] }}</span>
              <span v-if="Number(o.itemCount || 0) > 1" class="thumb-count">共{{ o.itemCount }}件</span>
            </div>

            <div class="card-mid">
              <div class="goods-title">
                {{ goodsTitle(o) }}
              </div>
              <div class="goods-spec" v-if="firstSpec(o)">
                {{ firstSpec(o) }}
              </div>
              <div class="meta-line" v-if="o.createdAt">
                下单时间：{{ formatDateTime(o.createdAt) }}
              </div>
              <div class="meta-line meta-addr" v-if="o.addressText || o.address?.detail">
                <van-icon name="location-o" size="11" />
                <span>{{ o.addressText || o.address?.detail }}</span>
              </div>
              <div class="cancel-tag" v-if="(o.status === 'CANCELLED' || o.status === 'REFUNDED') && o.cancelReason">
                {{ o.cancelReason }}
              </div>
            </div>

            <div class="card-price">
              <div class="price-val tabular-nums">
                <span class="yen">¥</span>{{ trimMoney(o.payAmount) }}
              </div>
              <div class="qty-sub tabular-nums" v-if="Number(o.itemCount || 0) > 0">
                共 {{ o.itemCount }} 件
              </div>
            </div>
          </div>

          <!-- 卡片底部：联系商家/详情 + 状态主操作按钮 + 再来一单 -->
          <div class="card-foot">
            <button type="button" class="more-link" @click.stop="goDetail(o.id)">
              查看详情
            </button>
            <div class="actions">
              <van-button
                v-if="o.status === 'PENDING_PAYMENT'"
                size="small"
                round
                type="primary"
                color="var(--wm-primary)"
                class="act-pill"
                @click.stop="goPay(o.id)"
              >
                去支付
              </van-button>
              <van-button
                v-if="(o.status === 'ACCEPTED' && o.riderId) || o.status === 'WAITING_PICKUP' || o.status === 'DELIVERING'"
                size="small"
                round
                type="primary"
                color="var(--wm-primary)"
                class="act-pill"
                @click.stop="goTrack(o.id)"
              >
                追踪骑手
              </van-button>
              <van-button
                v-if="o.status !== 'PENDING_PAYMENT'"
                size="small"
                round
                plain
                class="act-pill act-pill--ghost"
                :loading="imOpeningId === o.id"
                @click.stop="contactShop(o)"
              >
                联系商家
              </van-button>
              <van-button
                v-if="o.status === 'DELIVERED' && !o.reviewed"
                size="small"
                round
                plain
                class="act-pill act-pill--ghost"
                @click.stop="goReview(o.id)"
              >
                评价
              </van-button>
              <van-button
                v-if="o.status !== 'PENDING_PAYMENT'"
                size="small"
                round
                plain
                type="primary"
                color="var(--wm-primary)"
                class="act-pill act-pill--reorder"
                :loading="reorderingId === o.id"
                @click.stop="reorder(o)"
              >
                再来一单
              </van-button>
            </div>
          </div>
        </article>

        <van-empty
          v-if="finished && !orders.length && !loadFailed"
          :description="appliedKeyword ? '没有找到匹配的订单' : '暂无相关订单'"
        >
          <van-button v-if="appliedKeyword" round size="small" plain type="primary" @click="clearSearch">
            查看全部订单
          </van-button>
          <van-button v-else round size="small" type="primary" color="var(--wm-primary)" @click="router.push('/')">
            去首页逛逛美食
          </van-button>
        </van-empty>

        <div v-if="loadFailed" class="load-failed">
          <van-empty :description="failMsg" />
          <van-button type="primary" round size="small" @click="retry">重新加载</van-button>
        </div>
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { formatDateTime } from '@waimai/shared';
import { apiMyOrders, apiCartAdd, apiImOpen } from '@/api';

const router = useRouter();

const tabs = [
  { key: '', label: '全部' },
  { key: 'PENDING_PAYMENT', label: '待支付' },
  { key: 'IN_PROGRESS', label: '进行中' },
  { key: 'UNREVIEWED', label: '待评价' },
  { key: 'REFUND_AFTER_SALE', label: '退款/售后' },
];

const PAGE_SIZE = 10;
const activeTab = ref('');
const keyword = ref('');
const appliedKeyword = ref('');
const orders = ref<any[]>([]);
const loading = ref(false);
const refreshing = ref(false);
const finished = ref(false);
const loadFailed = ref(false);
const failMsg = ref('加载失败');
const page = ref(1);
const switching = ref(false);
const reorderingId = ref<number | null>(null);
const imOpeningId = ref<number | null>(null);
let orderReqSeq = 0;

const GRADIENTS = [
  'linear-gradient(135deg, #FFE8D6 0%, #FFD0B0 100%)',
  'linear-gradient(135deg, #FFF0CC 0%, #FFE099 100%)',
  'linear-gradient(135deg, #E2F4EA 0%, #CBEBD9 100%)',
  'linear-gradient(135deg, #E6F0FF 0%, #CFE1FF 100%)',
];

function thumbStyle(url?: string, seed = 0) {
  if (url) {
    return {
      backgroundImage: `url(${url})`,
      backgroundSize: 'cover',
      backgroundPosition: 'center',
    };
  }
  return { background: GRADIENTS[Math.abs(Number(seed) || 0) % GRADIENTS.length] };
}

function trimMoney(v: any): string {
  const n = Number(v || 0);
  if (!Number.isFinite(n)) return '0';
  return Number.isInteger(n) ? String(n) : n.toFixed(2).replace(/0$/, '');
}

function goodsTitle(o: any): string {
  const items: any[] = Array.isArray(o?.items) ? o.items : [];
  if (!items.length) return o.orderNo ? `订单 ${o.orderNo}` : '外卖订单';
  const first = items[0].dishName || '餐品';
  if (items.length > 1) return `${first} 等 ${items.length} 道菜`;
  return first;
}

function firstSpec(o: any): string {
  const items: any[] = Array.isArray(o?.items) ? o.items : [];
  return items[0]?.specText ? String(items[0].specText) : '';
}

function isActiveStatus(s?: string): boolean {
  return ['PENDING_PAYMENT', 'PAID', 'ACCEPTED', 'WAITING_PICKUP', 'DELIVERING'].includes(s || '');
}

function statusClass(s?: string): string {
  if (s === 'PENDING_PAYMENT') return 'st--warn';
  if (['PAID', 'ACCEPTED', 'WAITING_PICKUP', 'DELIVERING'].includes(s || '')) return 'st--active';
  if (s === 'DELIVERED') return 'st--done';
  return 'st--muted';
}

function statusText(s?: string): string {
  return (
    {
      PENDING_PAYMENT: '待支付',
      PAID: '待商家接单',
      ACCEPTED: '备餐中',
      WAITING_PICKUP: '待骑手取餐',
      DELIVERING: '配送中',
      DELIVERED: '已完成',
      CANCELLED: '已取消',
      REFUNDED: '已退款',
    }[s || ''] || s || ''
  );
}

function resetAndReload() {
  page.value = 1;
  finished.value = false;
  loadFailed.value = false;
  switching.value = orders.value.length > 0;
  load();
}

watch(activeTab, () => {
  resetAndReload();
});

function onSearch() {
  const next = keyword.value.trim();
  if (next === appliedKeyword.value) {
    onRefresh();
    return;
  }
  appliedKeyword.value = next;
  resetAndReload();
}

function clearSearch() {
  keyword.value = '';
  if (appliedKeyword.value) {
    appliedKeyword.value = '';
    resetAndReload();
  }
}

async function load() {
  if (loadFailed.value) {
    loading.value = false;
    return;
  }
  const seq = ++orderReqSeq;
  const reqPage = page.value;
  loading.value = true;
  try {
    const res: any = await apiMyOrders(
      activeTab.value || undefined,
      reqPage,
      PAGE_SIZE,
      appliedKeyword.value || undefined,
    );
    if (seq !== orderReqSeq) return;
    const list: any[] = res?.records || [];
    if (reqPage === 1) orders.value = list;
    else orders.value.push(...list);
    page.value = reqPage + 1;
    if (list.length < PAGE_SIZE || (res?.total != null && orders.value.length >= Number(res.total))) {
      finished.value = true;
    }
  } catch (e: any) {
    if (seq !== orderReqSeq) return;
    loadFailed.value = true;
    failMsg.value = e?.message || '订单加载失败';
    finished.value = true;
  } finally {
    if (seq === orderReqSeq) {
      loading.value = false;
      refreshing.value = false;
      switching.value = false;
    }
  }
}

function onRefresh() {
  refreshing.value = true;
  page.value = 1;
  finished.value = false;
  loadFailed.value = false;
  load();
}

function retry() {
  loadFailed.value = false;
  finished.value = false;
  load();
}

function goDetail(id: number) {
  router.push(`/orders/${id}`);
}

function goShop(merchantId: number) {
  if (merchantId) router.push(`/merchant/${merchantId}`);
}

function goPay(id: number) {
  router.push(`/pay/${id}`);
}

function goTrack(id: number) {
  router.push(`/orders/${id}/track`);
}

function goReview(id: number) {
  router.push(`/orders/${id}/review`);
}

async function contactShop(o: any) {
  if (imOpeningId.value !== null) return;
  imOpeningId.value = o.id;
  try {
    const sess: any = await apiImOpen(o.id);
    if (sess?.id) router.push(`/im/${sess.id}`);
  } catch (e: any) {
    showToast(e?.message || '打开会话失败');
  } finally {
    imOpeningId.value = null;
  }
}

async function reorder(o: any) {
  if (reorderingId.value !== null) return;
  const items: any[] = Array.isArray(o?.items) ? o.items : [];
  if (!items.length) {
    goShop(o.merchantId);
    return;
  }
  reorderingId.value = o.id;
  let added = 0;
  try {
    for (const it of items) {
      if (!it?.dishId) continue;
      try {
        await apiCartAdd(Number(it.dishId), Math.max(1, Number(it.quantity || 1)), it.specText || undefined);
        added++;
      } catch {
        // 单道菜售罄或下架时跳过其余继续加购
      }
    }
    if (added > 0) {
      window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
      showToast(added === items.length ? '已加入购物车' : `已加购 ${added}/${items.length} 道可售菜品`);
      router.push({ path: '/cart', query: { merchantId: String(o.merchantId) } });
    } else {
      showToast('原订单菜品暂不可售，为您进入门店选购');
      goShop(o.merchantId);
    }
  } finally {
    reorderingId.value = null;
  }
}
</script>

<style scoped>
.orders-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: calc(74px + env(safe-area-inset-bottom));
}

/* ---------------- 顶部吸顶搜索栏 ---------------- */
.orders-header {
  position: sticky;
  top: 0;
  z-index: 30;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 14px 8px;
  background: var(--wm-material-bg);
  backdrop-filter: var(--wm-material-blur);
  -webkit-backdrop-filter: var(--wm-material-blur);
}

.order-list {
  transition: opacity 0.2s ease;
}

.order-list.is-switching {
  opacity: 0.62;
}

.search-wrap {
  flex: 1;
  min-width: 0;
  height: 36px;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 12px;
  border-radius: 999px;
  background: var(--wm-bg-fill);
}

.search-ico,
.clear-ico {
  color: var(--wm-text-4);
  flex-shrink: 0;
}

.clear-ico {
  cursor: pointer;
}

.search-input {
  flex: 1;
  min-width: 0;
  border: none;
  outline: none;
  background: transparent;
  font-size: 13.5px;
  color: var(--wm-text-1);
}

.search-input::placeholder {
  color: var(--wm-text-4);
}

.hdr-btn {
  height: 32px;
  padding: 0 13px;
  border: none;
  border-radius: 999px;
  background: var(--wm-primary);
  color: #fff;
  font-size: 12.5px;
  font-weight: 600;
  flex-shrink: 0;
  cursor: pointer;
}

.hdr-icon-btn {
  display: inline-flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 1px;
  border: none;
  background: transparent;
  color: var(--wm-text-2);
  font-size: 10px;
  padding: 2px 4px;
  flex-shrink: 0;
  cursor: pointer;
}

/* ---------------- Tab 栏 ---------------- */
.tabs-shell {
  position: sticky;
  top: 54px;
  z-index: 25;
  background: var(--wm-material-bg);
  backdrop-filter: var(--glass-blur);
  -webkit-backdrop-filter: var(--glass-blur);
  border-bottom: 0.5px solid var(--wm-border);
}

.tabs-shell :deep(.van-tab) {
  font-size: 13.5px;
  color: var(--wm-text-3);
}

.tabs-shell :deep(.van-tab--active) {
  font-weight: 700;
  color: var(--wm-text-1);
}

/* ---------------- 订单卡片流 ---------------- */
.order-list {
  padding: 10px 12px;
}

.order-card {
  margin-bottom: 12px;
  padding: 14px;
  background: var(--wm-bg-card);
  border-radius: 16px;
  box-shadow: var(--wm-shadow-1);
  cursor: pointer;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 11px;
}

.shop-link {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  cursor: pointer;
}

.shop-badge-ico {
  width: 20px;
  height: 20px;
  border-radius: 6px;
  background: linear-gradient(135deg, #ff8a34 0%, #ff5500 100%);
  color: #fff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.shop-name {
  font-size: 15.5px;
  font-weight: 700;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.shop-arrow {
  color: var(--wm-text-4);
  flex-shrink: 0;
}

.status-text {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 13px;
  font-weight: 600;
  flex-shrink: 0;
}

.status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.st--warn {
  color: #ff5500;
}

.st--active {
  color: #007aff;
}

.st--done {
  color: var(--wm-text-3);
  font-weight: 500;
}

.st--muted {
  color: var(--wm-text-4);
  font-weight: 500;
}

/* ---------------- 卡片主体 ---------------- */
.card-body {
  display: flex;
  align-items: flex-start;
  gap: 11px;
}

.dish-thumb {
  position: relative;
  width: 70px;
  height: 70px;
  border-radius: 12px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  background-color: var(--wm-bg-fill);
}

.thumb-letter {
  font-size: 24px;
  font-weight: 800;
  color: rgba(140, 70, 20, 0.65);
}

.thumb-count {
  position: absolute;
  right: 0;
  bottom: 0;
  padding: 1px 5px;
  border-top-left-radius: 7px;
  background: rgba(17, 24, 39, 0.65);
  color: #fff;
  font-size: 10px;
}

.card-mid {
  flex: 1;
  min-width: 0;
}

.goods-title {
  font-size: 14.5px;
  font-weight: 600;
  color: var(--wm-text-1);
  line-height: 1.35;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.goods-spec {
  margin-top: 2px;
  font-size: 11.5px;
  color: #ff6034;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta-line {
  margin-top: 4px;
  font-size: 12px;
  color: var(--wm-text-4);
  line-height: 1.35;
}

.meta-addr {
  display: flex;
  align-items: center;
  gap: 3px;
}

.meta-addr span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cancel-tag {
  display: inline-block;
  margin-top: 5px;
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-size: 11px;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.card-price {
  text-align: right;
  flex-shrink: 0;
  padding-left: 4px;
}

.price-val {
  font-size: 16px;
  font-weight: 700;
  color: var(--wm-text-1);
  line-height: 1.2;
}

.yen {
  font-size: 11.5px;
  font-weight: 600;
  margin-right: 1px;
}

.qty-sub {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--wm-text-4);
}

/* ---------------- 底部操作栏 ---------------- */
.card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 12px;
  padding-top: 10px;
  border-top: 0.5px solid var(--wm-border);
}

.more-link {
  border: none;
  background: transparent;
  padding: 4px 2px;
  font-size: 12.5px;
  color: var(--wm-text-4);
  cursor: pointer;
  flex-shrink: 0;
}

.actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 7px;
}

.act-pill {
  height: 29px;
  padding: 0 12px;
  font-size: 12.5px;
  font-weight: 600;
}

.act-pill--ghost {
  color: var(--wm-text-2);
  border-color: var(--wm-border);
}

.act-pill--reorder {
  background: var(--wm-primary-50);
}

.load-failed {
  text-align: center;
  padding-bottom: 24px;
}
</style>
