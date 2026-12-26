<template>
  <div class="pay-page">
    <van-nav-bar title="支付" left-arrow @click-left="onBack" />

    <!-- 首屏拉取订单信息，避免闪现“支付已超时”与 ¥0.00 -->
    <div v-if="initialLoading" class="init-loading">
      <van-loading size="28" vertical>正在加载订单信息…</van-loading>
    </div>

    <!-- 订单已经不能再支付（超时被系统取消 / 已支付 / 已退款） -->
    <div v-else-if="invalid" class="invalid-box">
      <div class="invalid-icon">
        <van-icon name="clock-o" size="34" />
      </div>
      <div class="invalid-text">{{ invalidText }}</div>
      <van-button round type="primary" color="var(--wm-primary)" class="invalid-btn" @click="goDetail">
        查看订单详情
      </van-button>
      <van-button round plain class="invalid-btn" @click="goHome">回到首页</van-button>
    </div>

    <div v-else class="pay-body">
      <!-- 支付金额 -->
      <section class="card amount-card">
        <div class="amount-label">{{ order.merchantName ? `${order.merchantName} · 支付金额` : '支付金额' }}</div>
        <!-- .price 自带 ¥ 前缀与等宽数字，不再手写货币符号 -->
        <div class="amount-value price">{{ money(amount) }}</div>
        <div v-if="orderAddressText" class="amount-addr">
          <van-icon name="location-o" size="13" />
          <span>{{ orderAddressText }}</span>
        </div>
      </section>

      <!-- 支付倒计时：与后端 MQ 延迟队列（15 分钟）同源，超时会自动取消 -->
      <section class="card countdown-card" :class="{ urgent: remain <= 60 }">
        <template v-if="remain > 0">
          <van-icon name="clock-o" size="16" class="cd-icon" />
          <span class="cd-text">
            请在 <span class="cd-num">{{ mmss }}</span> 内完成支付，超时订单将自动取消
          </span>
        </template>
        <template v-else>
          <van-icon name="clock-o" size="16" class="cd-icon" />
          <span class="cd-text">支付时间已结束，正在确认订单状态…</span>
        </template>
      </section>

      <!-- 费用明细 -->
      <section class="card detail-card">
        <h2 class="card-title">
          <van-icon name="orders-o" size="16" class="title-icon" />
          费用明细
        </h2>
        <div class="dish-list" v-if="order.items && order.items.length">
          <div class="dish-row" v-for="(item, idx) in order.items" :key="`${item.dishId}-${item.specText || ''}-${idx}`">
            <span class="dish-name">
              {{ item.dishName }}<span v-if="item.specText" style="color:#ff6034;font-size:12px;">（{{ item.specText }}）</span> × {{ item.quantity }}
            </span>
            <span class="dish-money">¥{{ money(item.price * item.quantity) }}</span>
          </div>
        </div>
        <div class="fee-row">
          <span class="fee-label">商品小计</span>
          <span class="fee-value">¥{{ money(order.dishAmount) }}</span>
        </div>
        <div class="fee-row">
          <span class="fee-label">配送费</span>
          <span class="fee-value">¥{{ money(order.deliveryFee) }}</span>
        </div>
        <div class="fee-row">
          <span class="fee-label">打包费</span>
          <span class="fee-value">¥{{ money(order.packageFee) }}</span>
        </div>
        <div class="fee-row" v-if="order.discountAmount > 0">
          <span class="fee-label">优惠抵扣（满减/券）</span>
          <span class="fee-value fee-cut">-¥{{ money(order.discountAmount) }}</span>
        </div>
      </section>

      <!-- 操作区 -->
      <section class="card actions-card">
        <van-button
          round block type="primary" color="var(--wm-primary)" class="act-btn"
          :loading="paying" :disabled="expired || checking" @click="pay"
        >{{ expired ? '支付已超时' : '确认支付' }}</van-button>
        <van-button
          round block plain class="act-btn act-btn--cancel"
          :loading="cancelling" :disabled="paying" @click="cancel"
        >取消订单</van-button>
        <div class="tip">模拟支付，不产生真实扣款</div>
      </section>
    </div>

    <!-- 模拟收银台浮层：二维码 + 轮询支付结果 -->
    <van-popup v-model:show="showCashier" position="bottom" round :close-on-click-overlay="false" @closed="stopPolling">
      <div class="cashier">
        <div class="cashier-head">
          <span class="cashier-title">模拟收银台</span>
          <van-tag plain type="warning">模拟支付环境</van-tag>
        </div>
        <div class="cashier-amount price">{{ money(amount) }}</div>
        <div class="cashier-qr-wrap">
          <img v-if="qrDataUrl" :src="qrDataUrl" class="cashier-qr" alt="支付二维码" />
          <div v-else class="cashier-qr-loading">二维码生成中…</div>
        </div>
        <div class="cashier-tip">请用手机「扫一扫」扫描二维码完成支付<br />（需与服务器在同一局域网）</div>
        <div class="cashier-url">{{ payUrl }}</div>
        <van-divider hairline>没有第二台设备？</van-divider>
        <van-button
          round block type="primary" color="var(--wm-primary)" class="cashier-btn"
          :loading="mockPaying" @click="mockPayHere"
        >在本页直接模拟支付</van-button>
        <van-button round block plain class="cashier-btn cashier-btn--cancel" @click="closeCashier">取消</van-button>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast, showConfirmDialog } from 'vant';
import QRCode from 'qrcode';
import { normalizeCashierUrl } from '@waimai/shared';
import { apiOrderDetail, apiOrderPay, apiOrderCancel, apiPayStatus, apiPayNotify } from '@/api';

const route = useRoute();
const router = useRouter();
const orderId = Number(route.params.orderId);

const amount = ref(0);
const order = ref<any>({});
const initialLoading = ref(true);
const paying = ref(false);
const cancelling = ref(false);
/** 倒计时剩余秒数，由绝对截止时间戳 deadlineMs 计算，防止弹窗/切后台导致本地递减漂移 */
const remain = ref(0);
let deadlineMs = 0;
/** 正在刷新订单状态（倒计时归零 / 支付被拒后） */
const checking = ref(false);
/** 订单已不可支付 */
const invalid = ref(false);
const invalidText = ref('订单已失效');

// 后端 ResultCode：订单状态已变更（超时自动取消、商家已接单等）
const CODE_ORDER_STATUS_CHANGED = 40010;

/** 兜底用的默认支付时限，与后端 RabbitMQConfig.ORDER_PAY_TIMEOUT_MINUTES 一致 */
const DEFAULT_TIMEOUT_SECONDS = 15 * 60;

let timer: number | null = null;

const expired = computed(() => !initialLoading.value && remain.value <= 0);
const orderAddressText = computed(() => {
  const o = order.value || {};
  return o.addressText || o.address?.detail || '';
});

const mmss = computed(() => {
  const m = Math.floor(remain.value / 60);
  const s = remain.value % 60;
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
});

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

function stopTimer() {
  if (timer !== null) {
    clearInterval(timer);
    timer = null;
  }
}

function syncDeadlineFromSeconds(seconds: number) {
  const sec = Math.max(0, Math.floor(Number(seconds) || 0));
  deadlineMs = Date.now() + sec * 1000;
  remain.value = sec;
}

function startTimer() {
  stopTimer();
  const tick = () => {
    const left = Math.max(0, Math.ceil((deadlineMs - Date.now()) / 1000));
    remain.value = left;
    if (left <= 0) {
      stopTimer();
      // 本地倒计时归零不代表订单一定被取消了（MQ 可能有微量延迟），以服务端为准
      refreshStatus();
    }
  };
  tick();
  if (remain.value > 0) {
    timer = window.setInterval(tick, 1000);
  }
}

const STATUS_TEXT: Record<string, string> = {
  PAID: '该订单已支付',
  ACCEPTED: '商家已接单，订单进入备餐',
  WAITING_PICKUP: '订单备餐完成，等待骑手取餐',
  DELIVERING: '订单正在配送中',
  DELIVERED: '订单已送达',
  CANCELLED: '订单已取消',
  REFUNDED: '订单已退款',
};

/** 拉一次订单状态；若不再是待支付，就把页面切到「不可支付」态 */
async function refreshStatus() {
  if (checking.value) return;
  checking.value = true;
  try {
    const data: any = await apiOrderDetail(orderId);
    order.value = data;
    const st = String(data?.status || '');
    if (st && st !== 'PENDING_PAYMENT') {
      invalid.value = true;
      invalidText.value = st === 'CANCELLED'
        ? '订单已超时取消（15 分钟内未支付）'
        : (STATUS_TEXT[st] || '订单状态已变更');
    } else if (typeof data?.payRemainSeconds === 'number') {
      // 服务端还认为可支付：按服务端剩余秒数重建绝对截止时间戳
      syncDeadlineFromSeconds(Number(data.payRemainSeconds));
      if (remain.value > 0) startTimer();
    }
  } catch {
    // 拉取失败不阻塞用户，等下一次交互再试
  } finally {
    checking.value = false;
  }
}

function resolveCashierUrl(rawUrl: string): string {
  return normalizeCashierUrl(rawUrl);
}

async function pay() {
  if (unmounted || expired.value || paying.value) return;
  paying.value = true;
  try {
    // 创建支付单：订单状态由网关回调驱动，本页展示二维码并轮询支付结果
    const res: any = await apiOrderPay(orderId);
    if (unmounted) return;
    tradeNo.value = res?.tradeNo || '';
    payUrl.value = resolveCashierUrl(res?.payUrl || '');
    try {
      qrDataUrl.value = payUrl.value
        ? await QRCode.toDataURL(payUrl.value, { width: 220, margin: 1 })
        : '';
    } catch {
      qrDataUrl.value = '';
    }
    if (unmounted) return;
    paidHandled = false;
    pollInFlight = false;
    stopTimer();
    showCashier.value = true;
    startPolling();
  } catch (e: any) {
    if (unmounted) return;
    // 超时被系统取消 / 商家已接单 等：刷新成真实状态，而不是只弹一句 toast
    if (e?.code === CODE_ORDER_STATUS_CHANGED) {
      showToast(e.message || '订单状态已变更');
      await refreshStatus();
      return;
    }
    showToast(e.message || '创建支付单失败');
  } finally {
    if (!unmounted) paying.value = false;
  }
}

/* ================= 模拟收银台 ================= */

const showCashier = ref(false);
const tradeNo = ref('');
const payUrl = ref('');
const qrDataUrl = ref('');
const mockPaying = ref(false);
let pollTimer: number | null = null;
let unmounted = false;
let pollInFlight = false;
let paidHandled = false;

function startPolling() {
  stopPolling();
  if (unmounted || paidHandled) return;
  pollTimer = window.setInterval(async () => {
    if (unmounted || pollInFlight || paidHandled || !tradeNo.value) return;
    pollInFlight = true;
    try {
      const st: any = await apiPayStatus(orderId);
      if (unmounted || paidHandled) return;
      if (st?.status === 'SUCCESS') {
        onPaid();
      } else if (st?.status === 'CLOSED') {
        stopPolling();
        showCashier.value = false;
        showToast('支付单已关闭（订单超时取消）');
        await refreshStatus();
      }
    } catch {
      /* 轮询失败忽略，下一轮再试 */
    } finally {
      pollInFlight = false;
    }
  }, 2000);
}

function stopPolling() {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

let navTimer: number | null = null;
function scheduleOrderDetailNav() {
  if (unmounted) return;
  if (navTimer !== null) clearTimeout(navTimer);
  navTimer = window.setTimeout(() => {
    navTimer = null;
    if (!unmounted) router.replace(`/orders/${orderId}`);
  }, 450);
}

function onPaid() {
  if (unmounted || paidHandled) return;
  paidHandled = true;
  mockPaying.value = false;
  paying.value = false;
  stopPolling();
  stopTimer();
  showCashier.value = false;
  invalid.value = true;
  invalidText.value = '支付成功，正在跳转订单详情…';
  showToast('支付成功');
  scheduleOrderDetailNav();
}

/** 桌面端无第二台设备时的兜底：直接在本页触发模拟网关回调 */
async function mockPayHere() {
  if (unmounted || mockPaying.value || paidHandled || !tradeNo.value) return;
  mockPaying.value = true;
  stopPolling();
  try {
    await apiPayNotify(tradeNo.value);
    if (!unmounted) onPaid();
  } catch (e: any) {
    if (!unmounted) {
      // 兜底核查真实支付状态：避免后端已完成支付而前端因偶发网络波动或重复回调误停在收银台
      try {
        const st: any = await apiPayStatus(orderId);
        if (!unmounted && st?.status === 'SUCCESS') {
          onPaid();
          return;
        }
      } catch { /* ignore */ }
      showToast(e?.message || '模拟支付失败，请重试');
      if (showCashier.value && !paidHandled) startPolling();
    }
  } finally {
    if (!unmounted) mockPaying.value = false;
  }
}

function closeCashier() {
  showCashier.value = false;
  stopPolling();
  // 关闭扫码弹窗后立即同步服务端剩余时间与订单状态，避免倒计时暂停后显示失真
  refreshStatus();
}

async function cancel() {
  try {
    await showConfirmDialog({
      title: '取消订单',
      message: '取消后已使用的优惠券会退回，确定取消这笔订单吗？',
      confirmButtonText: '取消订单',
      confirmButtonColor: 'var(--wm-danger)',
      cancelButtonText: '再想想',
    });
  } catch {
    return;
  }
  cancelling.value = true;
  try {
    await apiOrderCancel(orderId);
    stopTimer();
    showToast('订单已取消');
    scheduleOrderDetailNav();
  } catch (e: any) {
    showToast(e.message || '取消失败');
    await refreshStatus();
  } finally {
    cancelling.value = false;
  }
}

function goDetail() {
  router.replace(`/orders/${orderId}`);
}

function goHome() {
  router.replace('/');
}

function onBack() {
  router.back();
}

onMounted(async () => {
  initialLoading.value = true;
  try {
    const data: any = await apiOrderDetail(orderId);
    order.value = data;
    amount.value = Number(data?.payAmount || 0);
    const st = String(data?.status || '');
    if (st && st !== 'PENDING_PAYMENT') {
      invalid.value = true;
      invalidText.value = STATUS_TEXT[st] || '订单状态已变更';
      return;
    }
    const initSec = typeof data?.payRemainSeconds === 'number'
      ? Math.max(0, Number(data.payRemainSeconds))
      : DEFAULT_TIMEOUT_SECONDS;
    syncDeadlineFromSeconds(initSec);
    if (remain.value > 0) startTimer();
    else refreshStatus();
  } catch (e: any) {
    invalid.value = true;
    invalidText.value = e?.message || '订单加载失败，请返回重试';
  } finally {
    initialLoading.value = false;
  }
});

onUnmounted(() => {
  unmounted = true;
  if (navTimer !== null) {
    clearTimeout(navTimer);
    navTimer = null;
  }
  stopTimer();
  stopPolling();
});
</script>

<style scoped>
.pay-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: calc(var(--wm-space-6) + env(safe-area-inset-bottom));
}

.pay-body {
  padding-top: var(--wm-space-3);
}

.init-loading {
  padding: 96px 16px;
  display: flex;
  justify-content: center;
}

.amount-addr {
  margin-top: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  max-width: 100%;
  font-size: var(--wm-font-xs);
  color: var(--wm-text-3);
}

/* ---------------- 卡片：与 Home / MerchantDetail 同一套壳 ---------------- */
.card {
  margin: var(--wm-space-3);
  padding: var(--wm-space-4);
  background: var(--wm-bg-card);
  border-radius: var(--wm-radius-lg);
  box-shadow: var(--wm-shadow-1);
}

.card-title {
  display: flex;
  align-items: center;
  gap: var(--wm-space-2);
  margin-bottom: var(--wm-space-3);
  font-size: var(--wm-font-lg);
  font-weight: 600;
  line-height: var(--wm-leading-tight);
  color: var(--wm-text-1);
}

.title-icon {
  color: var(--wm-primary);
}

/* ---------------- 支付金额 ---------------- */
.amount-card {
  text-align: center;
}

.amount-label {
  font-size: var(--wm-font-sm);
  color: var(--wm-text-3);
}

.amount-value {
  margin-top: var(--wm-space-2);
  font-size: var(--wm-font-2xl);
  font-weight: 700;
  line-height: var(--wm-leading-tight);
}

/* ---------------- 倒计时 ---------------- */
.countdown-card {
  display: flex;
  align-items: center;
  gap: var(--wm-space-2);
  background: var(--wm-primary-50);
  box-shadow: none;
}

.cd-icon {
  flex-shrink: 0;
  color: var(--wm-primary);
}

.cd-text {
  font-size: var(--wm-font-sm);
  line-height: var(--wm-leading-normal);
  color: var(--wm-primary-dark);
}

.cd-num {
  font-size: var(--wm-font-lg);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  color: var(--wm-primary);
}

.countdown-card.urgent .cd-icon,
.countdown-card.urgent .cd-num {
  color: var(--wm-danger);
}

.countdown-card.urgent .cd-text {
  color: var(--wm-danger);
}

/* ---------------- 费用明细 ---------------- */
.dish-list {
  padding-bottom: var(--wm-space-2);
  margin-bottom: var(--wm-space-2);
  border-bottom: 1px solid var(--wm-border);
}

.dish-row,
.fee-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--wm-space-3);
  min-height: var(--wm-tap-min);
  font-size: var(--wm-font-md);
}

.dish-name,
.fee-label {
  flex: 1;
  min-width: 0;
  color: var(--wm-text-2);
}

.dish-money,
.fee-value {
  flex-shrink: 0;
  color: var(--wm-text-1);
  font-variant-numeric: tabular-nums;
}

.fee-cut {
  color: var(--wm-primary);
}

/* ---------------- 操作区 ---------------- */
.actions-card {
  padding-bottom: var(--wm-space-3);
}

.act-btn {
  min-height: var(--wm-tap-min);
  font-size: var(--wm-font-lg);
}

.act-btn--cancel {
  margin-top: var(--wm-space-3);
  font-size: var(--wm-font-md);
  color: var(--wm-text-2);
}

.tip {
  margin-top: var(--wm-space-3);
  text-align: center;
  font-size: var(--wm-font-xs);
  color: var(--wm-text-4);
}

/* ---------------- 不可支付态 ---------------- */
.invalid-box {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin: var(--wm-space-3);
  padding: var(--wm-space-8) var(--wm-space-4);
  background: var(--wm-bg-card);
  border-radius: var(--wm-radius-lg);
  box-shadow: var(--wm-shadow-1);
  text-align: center;
}

.invalid-icon {
  width: calc(var(--wm-tap-min) + var(--wm-space-5));
  height: calc(var(--wm-tap-min) + var(--wm-space-5));
  display: grid;
  place-items: center;
  border-radius: var(--wm-radius-full);
  background: var(--wm-primary-50);
  color: var(--wm-text-4);
}

.invalid-text {
  margin-top: var(--wm-space-4);
  font-size: var(--wm-font-lg);
  font-weight: 600;
  line-height: var(--wm-leading-normal);
  color: var(--wm-text-1);
}

.invalid-btn {
  min-height: var(--wm-tap-min);
  margin-top: var(--wm-space-4);
  align-self: stretch;
}

/* ---------------- 模拟收银台浮层 ---------------- */
.cashier {
  padding: var(--wm-space-5) var(--wm-space-4) calc(var(--wm-space-4) + env(safe-area-inset-bottom));
  text-align: center;
}

.cashier-head {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--wm-space-2);
}

.cashier-title {
  font-size: var(--wm-font-lg);
  font-weight: 600;
  color: var(--wm-text-1);
}

.cashier-amount {
  margin-top: var(--wm-space-2);
  font-size: var(--wm-font-2xl);
  font-weight: 700;
}

.cashier-qr-wrap {
  display: grid;
  place-items: center;
  width: 220px;
  height: 220px;
  margin: var(--wm-space-4) auto 0;
  background: #fff;
  border-radius: var(--wm-radius-md);
  border: 1px solid var(--wm-border);
}

.cashier-qr {
  width: 200px;
  height: 200px;
  display: block;
}

.cashier-qr-loading {
  font-size: var(--wm-font-sm);
  color: var(--wm-text-4);
}

.cashier-tip {
  margin-top: var(--wm-space-3);
  font-size: var(--wm-font-sm);
  line-height: var(--wm-leading-normal);
  color: var(--wm-text-3);
}

.cashier-url {
  margin-top: var(--wm-space-2);
  padding: 0 var(--wm-space-4);
  font-size: var(--wm-font-xs);
  word-break: break-all;
  color: var(--wm-text-4);
}

.cashier-btn {
  min-height: var(--wm-tap-min);
  font-size: var(--wm-font-md);
}

.cashier-btn--cancel {
  margin-top: var(--wm-space-3);
  color: var(--wm-text-2);
}
</style>
