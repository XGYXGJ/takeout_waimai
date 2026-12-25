<template>
  <div class="cashier-page">
    <van-nav-bar :title="navTitle" />

    <!-- 加载中 -->
    <div v-if="loading" class="state-box">
      <van-loading size="28" />
      <div class="state-text">正在获取交易信息…</div>
    </div>

    <!-- 待确认：展示金额，短暂确认后自动执行（访问即确认） -->
    <div v-else-if="phase === 'created'" class="state-box">
      <div class="brand-icon">
        <van-icon :name="bizIcon" size="34" />
      </div>
      <van-tag plain type="warning" class="env-tag">模拟收银台 · 不产生真实资金划扣</van-tag>
      <div class="biz-title" v-if="tradeTitle">{{ tradeTitle }}</div>
      <div class="amount price">{{ money(amount) }}</div>
      <div class="order-no">{{ orderLabel }} {{ orderNo }}</div>
      <div v-if="bizType === 'WALLET_WITHDRAW'" class="extra-hint">
        手续费 ¥{{ money(feeAmount) }} · 实际到账 ¥{{ money(actualAmount) }}
      </div>
      <div v-else-if="bizType === 'REFUND_MAKEUP'" class="extra-hint">
        售后总额 ¥{{ money(actualAmount) }}（钱包扣 ¥{{ money(walletDeductAmount) }} + 本次扫码补缴 ¥{{ money(amount) }}）
      </div>
      <van-button
        round block type="primary" color="var(--wm-primary)" class="pay-btn"
        :loading="paying" loading-text="处理中"
        @click="doPay"
      >{{ actionText }}（{{ countdown }}s）</van-button>
      <div class="tip">页面将于倒计时结束后自动确认</div>
    </div>

    <!-- 处理中 -->
    <div v-else-if="phase === 'paying'" class="state-box">
      <van-loading size="34" />
      <div class="state-text">交易处理中，请稍候…</div>
    </div>

    <!-- 成功 -->
    <div v-else-if="phase === 'success'" class="state-box">
      <div class="result-icon ok">
        <van-icon name="passed" size="44" />
      </div>
      <div class="result-text">{{ successText }}</div>
      <div class="order-no">{{ orderLabel }} {{ orderNo }}</div>
      <div class="tip">本页面为模拟收银台环境，可以直接关闭</div>
    </div>

    <!-- 已关闭 -->
    <div v-else-if="phase === 'closed'" class="state-box">
      <div class="result-icon">
        <van-icon name="clock-o" size="44" />
      </div>
      <div class="result-text">交易单已关闭</div>
      <div class="order-no">{{ failReason || '交易已超时或取消' }}</div>
    </div>

    <!-- 不存在 -->
    <div v-else class="state-box">
      <div class="result-icon">
        <van-icon name="info-o" size="44" />
      </div>
      <div class="result-text">支付单不存在</div>
      <div class="order-no">请核对二维码是否有效</div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue';
import { useRoute } from 'vue-router';
import { showToast } from 'vant';
import { apiPayTrade, apiPayNotify } from '@/api';

const route = useRoute();
const tradeNo = String(route.params.tradeNo || '');

const loading = ref(true);
/** created(待支付) / paying(处理中) / success / closed / notfound */
const phase = ref<'created' | 'paying' | 'success' | 'closed' | 'notfound'>('created');
const amount = ref(0);
const feeAmount = ref(0);
const actualAmount = ref(0);
const walletDeductAmount = ref(0);
const bizType = ref('ORDER_PAY');
const tradeTitle = ref('');
const orderNo = ref('');
const failReason = ref('');
const paying = ref(false);
const countdown = ref(3);

const navTitle = computed(() => {
  if (bizType.value === 'WALLET_WITHDRAW') return '扫码提现确认';
  if (bizType.value === 'WALLET_RECHARGE' || bizType.value === 'AD_RECHARGE') return '扫码充值收银台';
  if (bizType.value === 'REFUND_MAKEUP') return '售后补缴收银台';
  if (bizType.value === 'DEBT_REPAY') return '欠款还款收银台';
  return '模拟收银台';
});

const bizIcon = computed(() => {
  if (bizType.value === 'WALLET_WITHDRAW') return 'gold-coin-o';
  if (bizType.value === 'REFUND_MAKEUP') return 'refund-o';
  return 'coupon-o';
});

const orderLabel = computed(() => {
  if (bizType.value === 'ORDER_PAY') return '订单号';
  if (bizType.value === 'REFUND_MAKEUP') return '关联订单';
  return '交易流水号';
});

const actionText = computed(() => {
  if (bizType.value === 'WALLET_WITHDRAW') return '确认收款（提现到账）';
  if (bizType.value === 'WALLET_RECHARGE' || bizType.value === 'AD_RECHARGE') return '确认充值到账';
  if (bizType.value === 'REFUND_MAKEUP') return '确认补缴并完成退款';
  if (bizType.value === 'DEBT_REPAY') return '确认扫码还款';
  return '确认支付';
});

const successText = computed(() => {
  if (bizType.value === 'WALLET_WITHDRAW') return '提现已到账';
  if (bizType.value === 'WALLET_RECHARGE' || bizType.value === 'AD_RECHARGE') return '充值已到账';
  if (bizType.value === 'REFUND_MAKEUP') return '补缴成功，已自动完成顾客退款';
  if (bizType.value === 'DEBT_REPAY') return '欠款已结清';
  return '支付成功';
});

let autoTimer: number | null = null;
let cdTimer: number | null = null;

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

let unmounted = false;

function clearTimers() {
  if (autoTimer !== null) { clearTimeout(autoTimer); autoTimer = null; }
  if (cdTimer !== null) { clearInterval(cdTimer); cdTimer = null; }
}

/** 模拟网关回调：幂等，入口即清理自动定时器防止手动点击后 3 秒定时重复触发 */
async function doPay() {
  if (unmounted || paying.value) return;
  clearTimers();
  countdown.value = 0;
  paying.value = true;
  phase.value = 'paying';
  try {
    await apiPayNotify(tradeNo);
    if (unmounted) return;
    phase.value = 'success';
  } catch (e: any) {
    if (unmounted) return;
    // 订单超时取消 / 支付单已关闭 / 模拟失败率触发
    if (e?.code === 40010) {
      await load(); // 重新拉状态，通常会落到 closed
    } else if (e?.code === 40017) {
      phase.value = 'closed';
      failReason.value = e?.message || '支付单已关闭';
    } else {
      // 模拟支付失败后停止自动倒计时，改为由用户手动点击重试，避免每 3 秒无限死循环扣款
      clearTimers();
      countdown.value = 0;
      phase.value = 'created';
      showToast(e?.message || '模拟支付失败，请手动点击重试');
    }
  } finally {
    if (!unmounted) paying.value = false;
  }
}

async function load() {
  loading.value = true;
  try {
    const t: any = await apiPayTrade(tradeNo);
    if (unmounted) return;
    orderNo.value = t?.orderNo || t?.tradeNo || '';
    amount.value = Number(t?.amount || 0);
    feeAmount.value = Number(t?.feeAmount || 0);
    actualAmount.value = Number(t?.actualAmount || t?.amount || 0);
    walletDeductAmount.value = Number(t?.walletDeductAmount || 0);
    bizType.value = String(t?.bizType || 'ORDER_PAY');
    tradeTitle.value = String(t?.title || '');
    failReason.value = t?.failReason || '';
    const st = String(t?.status || '');
    if (st === 'CREATED') {
      phase.value = 'created';
      startCountdown();
    } else if (st === 'SUCCESS') {
      phase.value = 'success';
    } else if (st === 'CLOSED' || st === 'REFUNDED' || st === 'CANCELLED') {
      phase.value = 'closed';
    } else {
      phase.value = 'notfound';
    }
  } catch {
    if (!unmounted) phase.value = 'notfound';
  } finally {
    if (!unmounted) loading.value = false;
  }
}

/** 倒计时结束自动确认支付（「访问二维码即支付」的模拟语义） */
function startCountdown() {
  if (unmounted) return;
  clearTimers();
  countdown.value = 3;
  cdTimer = window.setInterval(() => {
    if (unmounted) { clearTimers(); return; }
    countdown.value -= 1;
    if (countdown.value <= 0) clearTimers();
  }, 1000);
  autoTimer = window.setTimeout(() => {
    if (!unmounted && phase.value === 'created') doPay();
  }, 3200);
}

onMounted(load);
onUnmounted(() => {
  unmounted = true;
  clearTimers();
});
</script>

<style scoped>
.cashier-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
}

.state-box {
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

.brand-icon {
  width: calc(var(--wm-tap-min) + var(--wm-space-5));
  height: calc(var(--wm-tap-min) + var(--wm-space-5));
  display: grid;
  place-items: center;
  border-radius: var(--wm-radius-full);
  background: var(--wm-primary-50);
  color: var(--wm-primary);
}

.env-tag {
  margin-top: var(--wm-space-3);
}

.biz-title {
  margin-top: var(--wm-space-3);
  font-size: 16px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.extra-hint {
  margin-top: 6px;
  padding: 6px 12px;
  border-radius: 10px;
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
  font-size: 12px;
  line-height: 1.5;
  text-align: center;
}

.amount {
  margin-top: var(--wm-space-4);
  font-size: var(--wm-font-2xl);
  font-weight: 700;
}

.order-no {
  margin-top: var(--wm-space-2);
  font-size: var(--wm-font-xs);
  word-break: break-all;
  color: var(--wm-text-4);
}

.result-icon {
  color: var(--wm-text-4);
}

.result-icon.ok {
  color: var(--wm-primary);
}

.result-text {
  margin-top: var(--wm-space-4);
  font-size: var(--wm-font-lg);
  font-weight: 600;
  color: var(--wm-text-1);
}

.state-text {
  margin-top: var(--wm-space-3);
  font-size: var(--wm-font-md);
  color: var(--wm-text-2);
}

.pay-btn {
  min-height: var(--wm-tap-min);
  margin-top: var(--wm-space-5);
  align-self: stretch;
  font-size: var(--wm-font-lg);
  font-weight: 600;
}

.tip {
  margin-top: var(--wm-space-3);
  font-size: var(--wm-font-xs);
  color: var(--wm-text-4);
}
</style>
