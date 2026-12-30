<template>
  <div class="rwallet-page">
    <van-nav-bar title="我的钱包">
      <template #right>
        <van-icon name="replay" size="18" @click="refreshAll" />
      </template>
    </van-nav-bar>

    <!-- 骑手钱包资产卡片 -->
    <div class="hero-card">
      <div class="hero-top">
        <span class="hero-label">可用余额（元）</span>
        <span class="hero-frozen">冻结中 ¥{{ money(overview.frozenBalance) }}</span>
      </div>
      <div class="hero-balance">{{ money(overview.balance) }}</div>
      <div class="hero-stats">
        <div class="hero-stat">
          <span class="hs-label">累计配送收入</span>
          <span class="hs-val">¥{{ money(overview.totalIncome) }}</span>
        </div>
        <div class="hero-stat">
          <span class="hs-label">累计扫码提现</span>
          <span class="hs-val">¥{{ money(overview.totalWithdraw) }}</span>
        </div>
        <div class="hero-stat">
          <span class="hs-label">今日剩余提现额</span>
          <span class="hs-val">¥{{ money(overview.todayWithdrawRemain) }}</span>
        </div>
      </div>

      <div class="hero-btns">
        <van-button
          round
          block
          class="btn-withdraw"
          :disabled="Number(overview.balance) < Number(overview.minWithdrawAmount || 1)"
          @click="openWithdraw"
        >
          扫码提现
        </van-button>
        <van-button round block plain class="btn-recharge" @click="openRecharge">
          扫码充值
        </van-button>
      </div>
    </div>

    <!-- 进行中的扫码交易单 -->
    <div v-if="(overview.pendingTrades || []).length" class="pending-box">
      <div class="pending-head">进行中的扫码单（提现未完成可取消解冻）</div>
      <div v-for="t in overview.pendingTrades" :key="t.tradeNo" class="pending-row">
        <div class="pending-left">
          <van-tag type="warning" size="small">{{ t.bizTypeText }}</van-tag>
          <span class="pending-amt">¥{{ money(t.amount) }}</span>
        </div>
        <div class="pending-right">
          <van-button size="mini" type="primary" color="var(--rider-primary, #00b894)" @click="openCashier(t)">去扫码</van-button>
          <van-button size="mini" plain type="danger" @click="cancelPendingTrade(t)">取消</van-button>
        </div>
      </div>
    </div>

    <!-- 资金流水筛选与列表 -->
    <div class="ledger-section">
      <div class="ledger-head">
        <span class="ledger-title">资金收支明细</span>
        <div class="filter-pills">
          <button type="button" class="fpill" :class="{ active: filterDir === '' }" @click="setDir('')">全部</button>
          <button type="button" class="fpill" :class="{ active: filterDir === 'IN' }" @click="setDir('IN')">收入</button>
          <button type="button" class="fpill" :class="{ active: filterDir === 'OUT' }" @click="setDir('OUT')">提现/支出</button>
        </div>
      </div>

      <van-loading v-if="loadingLedgers" size="22" style="padding: 28px 0; text-align: center;">加载明细中…</van-loading>
      <van-empty v-else-if="!ledgers.length" description="暂无资金流水" :image-size="68" />
      <div v-else class="ledger-list">
        <div v-for="item in ledgers" :key="item.id" class="ledger-row">
          <div class="ledger-main">
            <div class="ledger-top">
              <span class="ledger-biz">{{ item.bizTypeText }}</span>
              <span class="ledger-amt" :class="item.direction === 'IN' ? 'amt-in' : 'amt-out'">
                {{ item.direction === 'IN' ? '+' : '-' }}¥{{ money(item.amount) }}
              </span>
            </div>
            <div class="ledger-remark">{{ item.remark || item.refNo || '—' }}</div>
            <div class="ledger-foot">
              <span>{{ fmtTime(item.createdAt) }}</span>
              <span>余额 ¥{{ money(item.balanceAfter) }}</span>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 扫码提现底部弹窗 -->
    <van-popup v-model:show="showWithdraw" position="bottom" round :style="{ padding: '18px 16px 24px' }">
      <div class="sheet-title">扫码提现</div>
      <div class="sheet-sub">
        可提现 ¥{{ money(overview.balance) }} · 最低 ¥{{ money(overview.minWithdrawAmount) }} ·
        手续费 {{ (Number(overview.withdrawFeeRate || 0) * 100).toFixed(2) }}%
      </div>
      <van-field
        v-model="withdrawInput"
        type="number"
        label="提现金额"
        placeholder="请输入提现金额"
      >
        <template #button>
          <van-button size="mini" plain type="primary" @click="withdrawInput = String(maxWithdrawNow)">全部</van-button>
        </template>
      </van-field>
      <div class="sheet-tip">
        发起提现后对应金额会暂时冻结，扫描收款二维码确认后实时到账；取消或超时将自动解冻退回。
      </div>
      <van-button
        round
        block
        type="primary"
        color="var(--rider-primary, #00b894)"
        :loading="submitting"
        style="margin-top: 14px;"
        @click="submitWithdraw"
      >
        生成提现二维码
      </van-button>
    </van-popup>

    <!-- 扫码充值底部弹窗 -->
    <van-popup v-model:show="showRecharge" position="bottom" round :style="{ padding: '18px 16px 24px' }">
      <div class="sheet-title">钱包扫码充值</div>
      <div class="preset-chips">
        <button
          v-for="amt in [20, 50, 100, 200]"
          :key="amt"
          type="button"
          class="pchip"
          :class="{ active: Number(rechargeInput) === amt }"
          @click="rechargeInput = String(amt)"
        >
          ¥{{ amt }}
        </button>
      </div>
      <van-field v-model="rechargeInput" type="number" label="充值金额" placeholder="请输入充值金额" />
      <van-button
        round
        block
        type="primary"
        color="var(--rider-primary, #00b894)"
        :loading="submitting"
        style="margin-top: 14px;"
        @click="submitRecharge"
      >
        生成充值二维码
      </van-button>
    </van-popup>

    <!-- 统一扫码收银台浮层（复用用户端 /pay/cashier/:tradeNo） -->
    <van-popup
      v-model:show="showCashier"
      position="bottom"
      round
      :close-on-click-overlay="false"
      @closed="stopPolling"
    >
      <div v-if="activeTrade" class="cashier-box">
        <div class="cashier-head">
          <span class="cashier-title">{{ activeTrade.title || '扫码收银台' }}</span>
          <van-tag plain type="warning">复用统一收银台</van-tag>
        </div>
        <div class="cashier-amount">¥{{ money(activeTrade.amount) }}</div>
        <div v-if="activeTrade.bizType === 'WALLET_WITHDRAW'" class="cashier-extra">
          手续费 ¥{{ money(activeTrade.feeAmount) }} · 实际到账 ¥{{ money(activeTrade.actualAmount) }}
        </div>
        <div class="cashier-qr-wrap">
          <img v-if="qrDataUrl" :src="qrDataUrl" alt="扫码二维码" class="cashier-qr" />
          <div v-else class="cashier-loading">二维码生成中…</div>
        </div>
        <div class="cashier-tip">
          {{ activeTrade.bizType === 'WALLET_WITHDRAW' ? '请用手机扫码确认收款提现' : '请用手机扫码完成充值支付' }}
        </div>
        <div class="cashier-url">{{ resolvedPayUrl }}</div>
        <van-divider hairline>没有第二台设备？</van-divider>
        <van-button
          round
          block
          type="primary"
          color="var(--rider-primary, #00b894)"
          :loading="mockConfirming"
          @click="mockConfirmHere"
        >
          {{ activeTrade.bizType === 'WALLET_WITHDRAW' ? '在本页直接模拟扫码确认提现' : '在本页直接模拟支付充值' }}
        </van-button>
        <van-button
          round
          block
          plain
          type="danger"
          style="margin-top: 8px;"
          :loading="cancelling"
          @click="cancelActiveTrade"
        >
          {{ activeTrade.bizType === 'WALLET_WITHDRAW' ? '取消提现并解冻' : '取消交易' }}
        </van-button>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import QRCode from 'qrcode';
import { normalizeCashierUrl } from '@waimai/shared';
import {
  apiRiderWallet,
  apiRiderWalletLedgers,
  apiRiderWalletRecharge,
  apiRiderWalletWithdraw,
  apiRiderWalletCancelTrade,
  apiPayTradeStatus,
  apiPayMockNotify,
} from '@/api';

const router = useRouter();
const overview = ref<any>({
  balance: 0,
  frozenBalance: 0,
  totalIncome: 0,
  totalWithdraw: 0,
  minWithdrawAmount: 1,
  withdrawFeeRate: 0,
  todayWithdrawRemain: 5000,
  pendingTrades: [],
});

const ledgers = ref<any[]>([]);
const loadingLedgers = ref(false);
const filterDir = ref('');

const showWithdraw = ref(false);
const withdrawInput = ref('');
const showRecharge = ref(false);
const rechargeInput = ref('50');
const submitting = ref(false);

const showCashier = ref(false);
const activeTrade = ref<any>(null);
const qrDataUrl = ref('');
const mockConfirming = ref(false);
const cancelling = ref(false);
let pollTimer: number | null = null;

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

function fmtTime(v?: string) {
  if (!v) return '';
  return String(v).replace('T', ' ').slice(0, 16);
}

const maxWithdrawNow = computed(() => {
  const bal = Math.max(0, Number(overview.value.balance || 0));
  const rem = Math.max(0, Number(overview.value.todayWithdrawRemain || 0));
  return Number(Math.min(bal, rem).toFixed(2));
});

async function loadOverview() {
  try {
    overview.value = await apiRiderWallet();
  } catch (e: any) {
    showToast(e?.message || '钱包加载失败');
  }
}

async function loadLedgers() {
  loadingLedgers.value = true;
  try {
    const res: any = await apiRiderWalletLedgers({
      direction: filterDir.value || undefined,
      page: 1,
      size: 30,
    });
    ledgers.value = Array.isArray(res?.records) ? res.records : [];
  } catch (e: any) {
    showToast(e?.message || '流水加载失败');
  } finally {
    loadingLedgers.value = false;
  }
}

function setDir(d: string) {
  filterDir.value = d;
  loadLedgers();
}

async function refreshAll() {
  await Promise.all([loadOverview(), loadLedgers()]);
}

function openWithdraw() {
  withdrawInput.value = String(maxWithdrawNow.value);
  showWithdraw.value = true;
}

function openRecharge() {
  rechargeInput.value = '50';
  showRecharge.value = true;
}

async function submitWithdraw() {
  const amt = Number(withdrawInput.value);
  if (!Number.isFinite(amt) || amt <= 0) {
    showToast('请输入有效的提现金额');
    return;
  }
  submitting.value = true;
  try {
    const trade = await apiRiderWalletWithdraw({ amount: amt });
    showWithdraw.value = false;
    await loadOverview();
    await openCashier(trade);
  } catch (e: any) {
    showToast(e?.message || '发起提现失败');
  } finally {
    submitting.value = false;
  }
}

async function submitRecharge() {
  const amt = Number(rechargeInput.value);
  if (!Number.isFinite(amt) || amt < 0.01) {
    showToast('请输入有效的充值金额');
    return;
  }
  submitting.value = true;
  try {
    const trade = await apiRiderWalletRecharge({ amount: amt, bizType: 'WALLET_RECHARGE' });
    showRecharge.value = false;
    await openCashier(trade);
  } catch (e: any) {
    showToast(e?.message || '创建充值单失败');
  } finally {
    submitting.value = false;
  }
}

function stopPolling() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer);
    pollTimer = null;
  }
}

const resolvedPayUrl = computed(() => normalizeCashierUrl(activeTrade.value?.payUrl));

let cashierSeq = 0;
let unmounted = false;

async function openCashier(trade: any) {
  const seq = ++cashierSeq;
  stopPolling();
  pollInFlight = false;
  tradeTerminalHandled = false;
  activeTrade.value = trade;
  qrDataUrl.value = '';
  showCashier.value = true;
  const targetUrl = normalizeCashierUrl(trade?.payUrl);
  if (targetUrl) {
    try {
      const url = await QRCode.toDataURL(targetUrl, { width: 200, margin: 1 });
      if (unmounted || seq !== cashierSeq || !showCashier.value) return;
      qrDataUrl.value = url;
    } catch {
      qrDataUrl.value = '';
    }
  }
  if (unmounted || seq !== cashierSeq || !showCashier.value) return;
  pollTimer = window.setInterval(pollTradeStatus, 2000);
}

let pollInFlight = false;
let tradeTerminalHandled = false;

async function pollTradeStatus() {
  if (unmounted || pollInFlight || tradeTerminalHandled || !activeTrade.value?.tradeNo) return;
  const targetTradeNo = activeTrade.value.tradeNo;
  const bizType = activeTrade.value.bizType;
  pollInFlight = true;
  try {
    const res: any = await apiPayTradeStatus(targetTradeNo);
    if (unmounted || activeTrade.value?.tradeNo !== targetTradeNo || tradeTerminalHandled) return;
    if (res?.status === 'SUCCESS') {
      tradeTerminalHandled = true;
      stopPolling();
      showCashier.value = false;
      showToast(bizType === 'WALLET_WITHDRAW' ? '提现已到账' : '充值已到账');
      await refreshAll();
    } else if (res?.status === 'CLOSED' || res?.status === 'CANCELLED') {
      tradeTerminalHandled = true;
      stopPolling();
      showCashier.value = false;
      showToast('交易已关闭');
      await refreshAll();
    }
  } catch {
    /* 静默 */
  } finally {
    pollInFlight = false;
  }
}

async function mockConfirmHere() {
  if (!activeTrade.value?.tradeNo || mockConfirming.value) return;
  const targetTradeNo = activeTrade.value.tradeNo;
  mockConfirming.value = true;
  stopPolling();
  try {
    await apiPayMockNotify(targetTradeNo);
    await pollTradeStatus();
  } catch (e: any) {
    showToast(e?.message || '模拟确认失败');
    if (!unmounted && showCashier.value && !tradeTerminalHandled && activeTrade.value?.tradeNo === targetTradeNo) {
      stopPolling();
      pollTimer = window.setInterval(pollTradeStatus, 2000);
    }
  } finally {
    mockConfirming.value = false;
  }
}

async function cancelActiveTrade() {
  if (!activeTrade.value?.tradeNo || cancelling.value) return;
  cancelling.value = true;
  try {
    await apiRiderWalletCancelTrade(activeTrade.value.tradeNo);
    stopPolling();
    showCashier.value = false;
    showToast(activeTrade.value.bizType === 'WALLET_WITHDRAW' ? '已取消提现，金额已解冻' : '已取消交易');
    await refreshAll();
  } catch (e: any) {
    showToast(e?.message || '取消失败');
  } finally {
    cancelling.value = false;
  }
}

let cancellingPendingNo: string | null = null;
async function cancelPendingTrade(t: any) {
  if (!t?.tradeNo || cancellingPendingNo) return;
  cancellingPendingNo = t.tradeNo;
  try {
    await apiRiderWalletCancelTrade(t.tradeNo);
    showToast(t.bizType === 'WALLET_WITHDRAW' ? '已取消提现并解冻' : '已取消');
    await refreshAll();
  } catch (e: any) {
    showToast(e?.message || '取消失败');
  } finally {
    cancellingPendingNo = null;
  }
}

onMounted(refreshAll);
onUnmounted(() => {
  unmounted = true;
  stopPolling();
});
</script>

<style scoped>
.rwallet-page {
  min-height: 100vh;
  background: var(--rider-bg-page, #f5f6f8);
  padding-bottom: calc(96px + env(safe-area-inset-bottom));
}

@media (min-width: 768px) {
  .rwallet-page {
    padding-bottom: 28px;
  }
}

.hero-card {
  margin: 12px;
  padding: 18px 16px;
  border-radius: 18px;
  background: linear-gradient(135deg, #00b894 0%, #008b6e 100%);
  color: #fff;
  box-shadow: 0 10px 24px rgba(0, 184, 148, 0.25);
}

.hero-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12px;
  opacity: 0.9;
}

.hero-frozen {
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.18);
}

.hero-balance {
  margin-top: 8px;
  font-size: 34px;
  font-weight: 800;
  letter-spacing: -0.5px;
}

.hero-stats {
  margin-top: 14px;
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 8px;
  padding-top: 12px;
  border-top: 1px solid rgba(255, 255, 255, 0.2);
}

.hero-stat {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.hs-label {
  font-size: 11px;
  opacity: 0.85;
}

.hs-val {
  font-size: 13px;
  font-weight: 700;
}

.hero-btns {
  margin-top: 14px;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

.btn-withdraw {
  background: #fff !important;
  color: #008b6e !important;
  border: none !important;
  font-weight: 700;
}

.btn-recharge {
  background: rgba(255, 255, 255, 0.16) !important;
  color: #fff !important;
  border: 1px solid rgba(255, 255, 255, 0.55) !important;
}

.pending-box {
  margin: 0 12px 12px;
  padding: 12px 14px;
  border-radius: 14px;
  background: var(--rider-amber-50);
  border: 1px solid rgba(255, 149, 0, 0.32);
}

.pending-head {
  font-size: 12px;
  font-weight: 600;
  color: var(--rider-amber-text);
  margin-bottom: 8px;
}

.pending-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 0;
}

.pending-left,
.pending-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.pending-amt {
  font-weight: 700;
  color: var(--rider-text-1);
}

.ledger-section {
  margin: 0 12px;
  padding: 14px;
  border-radius: 16px;
  background: var(--rider-bg-card);
  border: 0.5px solid var(--rider-border);
}

.ledger-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.ledger-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.filter-pills {
  display: flex;
  gap: 6px;
}

.fpill {
  border: none;
  background: var(--rider-bg-fill);
  color: var(--rider-text-2);
  font-size: 11px;
  padding: 4px 10px;
  border-radius: 999px;
}

.fpill.active {
  background: var(--rider-primary);
  color: #fff;
  font-weight: 600;
}

.ledger-list {
  display: flex;
  flex-direction: column;
}

.ledger-row {
  padding: 11px 0;
  border-bottom: 1px solid var(--rider-hairline);
}

.ledger-row:last-child {
  border-bottom: none;
}

.ledger-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.ledger-biz {
  font-size: 14px;
  font-weight: 600;
  color: var(--rider-text-1);
}

.ledger-amt {
  font-size: 15px;
  font-weight: 700;
}

.amt-in {
  color: var(--rider-primary);
}

.amt-out {
  color: var(--rider-danger);
}

.ledger-remark {
  margin-top: 4px;
  font-size: 12px;
  color: var(--rider-text-2);
}

.ledger-foot {
  margin-top: 4px;
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--rider-text-3);
}

.sheet-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--rider-text-1);
  text-align: center;
  margin-bottom: 6px;
}

.sheet-sub {
  font-size: 12px;
  color: var(--rider-text-3);
  text-align: center;
  margin-bottom: 12px;
}

.sheet-tip {
  margin-top: 8px;
  font-size: 12px;
  color: var(--rider-text-3);
  line-height: 1.5;
}

.preset-chips {
  display: flex;
  gap: 8px;
  justify-content: center;
  margin-bottom: 12px;
}

.pchip {
  border: 1px solid var(--rider-border);
  background: var(--rider-bg-fill);
  border-radius: 999px;
  padding: 6px 14px;
  font-size: 13px;
  color: var(--rider-text-1);
}

.pchip.active {
  border-color: var(--rider-primary);
  background: var(--rider-primary-50);
  color: var(--rider-primary);
  font-weight: 700;
}

.cashier-box {
  padding: 18px 16px 24px;
  display: flex;
  flex-direction: column;
  align-items: center;
  color: var(--rider-text-1);
}

.cashier-head {
  width: 100%;
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.cashier-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.cashier-amount {
  margin-top: 10px;
  font-size: 30px;
  font-weight: 800;
  color: var(--rider-primary);
}

.cashier-extra {
  margin-top: 4px;
  font-size: 12px;
  color: var(--rider-text-3);
}

.cashier-qr-wrap {
  margin: 12px 0 8px;
  width: 210px;
  height: 210px;
  border-radius: 12px;
  background: #ffffff;
  border: 1px solid var(--rider-border);
  display: flex;
  align-items: center;
  justify-content: center;
}

.cashier-qr {
  width: 196px;
  height: 196px;
}

.cashier-loading {
  font-size: 12px;
  color: #666;
}

.cashier-tip {
  font-size: 12px;
  color: var(--rider-text-2);
}

.cashier-url {
  margin-top: 4px;
  font-size: 11px;
  color: var(--rider-text-3);
  word-break: break-all;
  text-align: center;
}
</style>
