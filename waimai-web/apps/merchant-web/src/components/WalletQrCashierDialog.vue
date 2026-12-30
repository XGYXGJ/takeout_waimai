<template>
  <el-dialog
    :model-value="visible"
    :title="dialogTitle"
    width="440px"
    :close-on-click-modal="false"
    align-center
    destroy-on-close
    @update:model-value="onVisibleChange"
  >
    <div v-if="trade" class="qr-cashier">
      <div class="qr-badge-row">
        <el-tag type="warning" effect="light" size="small">模拟收银台 · 复用用户端扫码通道</el-tag>
        <el-tag :type="statusTagType" size="small">{{ statusLabel }}</el-tag>
      </div>

      <div class="qr-amount-box">
        <div class="qr-amount-label">{{ amountLabel }}</div>
        <div class="qr-amount-val">¥{{ money(trade.amount) }}</div>
        <div v-if="trade.bizType === 'WALLET_WITHDRAW'" class="qr-extra">
          手续费 ¥{{ money(trade.feeAmount) }} · 实际到账 <strong>¥{{ money(trade.actualAmount) }}</strong>
        </div>
        <div v-else-if="trade.bizType === 'REFUND_MAKEUP'" class="qr-extra">
          售后总额 ¥{{ money(trade.actualAmount) }}（钱包扣 ¥{{ money(trade.walletDeductAmount) }} + 本次扫码补缴 <strong>¥{{ money(trade.amount) }}</strong>）
        </div>
      </div>

      <div v-if="tradeStatus === 'SUCCESS'" class="qr-result qr-result--ok">
        <el-icon size="42"><CircleCheckFilled /></el-icon>
        <div class="qr-result-title">{{ successText }}</div>
        <div class="qr-result-sub">流水号：{{ trade.tradeNo }}</div>
      </div>

      <div v-else-if="tradeStatus === 'CLOSED' || tradeStatus === 'CANCELLED'" class="qr-result qr-result--closed">
        <el-icon size="42"><WarningFilled /></el-icon>
        <div class="qr-result-title">交易已关闭</div>
        <div class="qr-result-sub">{{ failReason || '已取消或超时关闭，提现冻结金额已自动退回' }}</div>
      </div>

      <template v-else>
        <div class="qr-img-wrap">
          <img v-if="qrDataUrl" :src="qrDataUrl" alt="扫码二维码" class="qr-img" />
          <div v-else class="qr-loading">二维码生成中…</div>
        </div>
        <div class="qr-tip">{{ scanTip }}</div>
        <div class="qr-url-box">{{ resolvedPayUrl }}</div>

        <el-divider>没有第二台设备？</el-divider>
        <el-button
          type="primary"
          style="width: 100%; height: 40px;"
          :loading="confirming"
          @click="mockConfirmHere"
        >
          {{ mockBtnText }}
        </el-button>
      </template>
    </div>

    <template #footer>
      <div class="qr-footer">
        <el-button
          v-if="tradeStatus === 'CREATED'"
          plain
          type="danger"
          :loading="cancelling"
          @click="cancelCurrentTrade"
        >
          {{ trade?.bizType === 'WALLET_WITHDRAW' ? '取消提现并解冻' : '取消交易' }}
        </el-button>
        <span v-else></span>
        <el-button @click="closeDialog">{{ tradeStatus === 'SUCCESS' ? '完成' : '关闭' }}</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, computed, watch, onUnmounted } from 'vue';
import { ElMessage } from 'element-plus';
import { CircleCheckFilled, WarningFilled } from '@element-plus/icons-vue';
import QRCode from 'qrcode';
import { normalizeCashierUrl } from '@waimai/shared';
import { apiPayTradeStatus, apiPayMockNotify, apiMerchantWalletCancelTrade } from '@/api';

const props = defineProps<{
  visible: boolean;
  trade: any | null;
}>();

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void;
  (e: 'success', trade: any): void;
  (e: 'cancelled', trade: any): void;
}>();

const qrDataUrl = ref('');
const tradeStatus = ref('CREATED');
const failReason = ref('');
const confirming = ref(false);
const cancelling = ref(false);
let pollTimer: number | null = null;

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

const dialogTitle = computed(() => props.trade?.title || '扫码收银台');
const amountLabel = computed(() => {
  const b = props.trade?.bizType;
  if (b === 'WALLET_WITHDRAW') return '扫码提现金额';
  if (b === 'REFUND_MAKEUP') return '需扫码补缴差额';
  if (b === 'DEBT_REPAY') return '扫码结清欠款';
  return '本次扫码充值金额';
});

const scanTip = computed(() => {
  const b = props.trade?.bizType;
  if (b === 'WALLET_WITHDRAW') return '请用手机「扫一扫」扫描上方二维码确认收款，提现金额将实时到账';
  if (b === 'REFUND_MAKEUP') return '请用手机「扫一扫」补缴差额，成功后将自动完成顾客售后退款';
  return '请用手机「扫一扫」扫描上方二维码完成模拟支付充值（需同一局域网）';
});

const mockBtnText = computed(() => {
  const b = props.trade?.bizType;
  if (b === 'WALLET_WITHDRAW') return '在本页直接模拟扫码确认提现';
  if (b === 'REFUND_MAKEUP') return '在本页直接模拟扫码补缴并完成退款';
  if (b === 'DEBT_REPAY') return '在本页直接模拟扫码还款';
  return '在本页直接模拟支付充值';
});

const successText = computed(() => {
  const b = props.trade?.bizType;
  if (b === 'WALLET_WITHDRAW') return '提现已确认到账';
  if (b === 'REFUND_MAKEUP') return '差额已补缴，售后退款已自动完成';
  if (b === 'DEBT_REPAY') return '欠款已成功结清';
  return '充值已实时到账';
});

const statusLabel = computed(() => {
  if (tradeStatus.value === 'SUCCESS') return '已完成';
  if (tradeStatus.value === 'CLOSED' || tradeStatus.value === 'CANCELLED') return '已关闭';
  return '等待扫码确认';
});

const statusTagType = computed<'success' | 'info' | 'warning'>(() => {
  if (tradeStatus.value === 'SUCCESS') return 'success';
  if (tradeStatus.value === 'CLOSED' || tradeStatus.value === 'CANCELLED') return 'info';
  return 'warning';
});

function stopPolling() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer);
    pollTimer = null;
  }
}

let pollInFlight = false;
let terminalHandled = false;

async function pollStatus() {
  if (unmounted || pollInFlight || terminalHandled || !props.trade?.tradeNo) return;
  const targetTradeNo = props.trade.tradeNo;
  pollInFlight = true;
  try {
    const res: any = await apiPayTradeStatus(targetTradeNo);
    if (unmounted || terminalHandled || props.trade?.tradeNo !== targetTradeNo) return;
    const st = String(res?.status || 'CREATED');
    tradeStatus.value = st;
    failReason.value = res?.failReason || '';
    if (st === 'SUCCESS') {
      terminalHandled = true;
      stopPolling();
      ElMessage.success(successText.value);
      emit('success', res);
    } else if (st === 'CLOSED' || st === 'CANCELLED') {
      terminalHandled = true;
      stopPolling();
    }
  } catch {
    /* 轮询忽略瞬时抖动 */
  } finally {
    pollInFlight = false;
  }
}

const resolvedPayUrl = computed(() => normalizeCashierUrl(props.trade?.payUrl));

let initSeq = 0;
let unmounted = false;

async function initCashier() {
  const seq = ++initSeq;
  stopPolling();
  pollInFlight = false;
  terminalHandled = false;
  qrDataUrl.value = '';
  if (!props.visible || !props.trade?.tradeNo) return;
  const targetTradeNo = props.trade.tradeNo;
  tradeStatus.value = String(props.trade.status || 'CREATED');
  failReason.value = props.trade.failReason || '';
  const targetUrl = normalizeCashierUrl(props.trade.payUrl);
  if (targetUrl) {
    try {
      const url = await QRCode.toDataURL(targetUrl, { width: 210, margin: 1 });
      if (unmounted || seq !== initSeq || !props.visible || props.trade?.tradeNo !== targetTradeNo) return;
      qrDataUrl.value = url;
    } catch {
      qrDataUrl.value = '';
    }
  }
  if (unmounted || seq !== initSeq || !props.visible || props.trade?.tradeNo !== targetTradeNo) return;
  if (tradeStatus.value === 'CREATED') {
    stopPolling();
    pollTimer = window.setInterval(pollStatus, 2000);
  }
}

async function mockConfirmHere() {
  if (!props.trade?.tradeNo || confirming.value || terminalHandled) return;
  const targetTradeNo = props.trade.tradeNo;
  confirming.value = true;
  stopPolling();
  try {
    await apiPayMockNotify(targetTradeNo);
    await pollStatus();
  } catch (e: any) {
    ElMessage.error(e?.message || '模拟确认失败，请重试');
    if (!unmounted && props.visible && !terminalHandled && props.trade?.tradeNo === targetTradeNo) {
      stopPolling();
      pollTimer = window.setInterval(pollStatus, 2000);
    }
  } finally {
    confirming.value = false;
  }
}

async function cancelCurrentTrade() {
  if (!props.trade?.tradeNo || cancelling.value) return;
  cancelling.value = true;
  try {
    const res: any = await apiMerchantWalletCancelTrade(props.trade.tradeNo);
    stopPolling();
    tradeStatus.value = 'CANCELLED';
    ElMessage.info(props.trade?.bizType === 'WALLET_WITHDRAW' ? '已取消提现，冻结金额已退回可用余额' : '已取消该交易单');
    emit('cancelled', res);
    emit('update:visible', false);
  } catch (e: any) {
    ElMessage.error(e?.message || '取消失败');
  } finally {
    cancelling.value = false;
  }
}

function onVisibleChange(val: boolean) {
  if (!val) stopPolling();
  emit('update:visible', val);
}

function closeDialog() {
  stopPolling();
  emit('update:visible', false);
}

watch(
  () => [props.visible, props.trade?.tradeNo],
  () => initCashier(),
  { immediate: true }
);

onUnmounted(() => {
  unmounted = true;
  stopPolling();
});
</script>

<style scoped>
.qr-cashier {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}

.qr-badge-row {
  width: 100%;
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.qr-amount-box {
  width: 100%;
  text-align: center;
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--app-accent-soft);
  border: 1px solid rgba(255, 106, 0, 0.28);
}

.qr-amount-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.qr-amount-val {
  font-size: 28px;
  font-weight: 800;
  color: var(--app-accent);
  margin-top: 2px;
}

.qr-extra {
  font-size: 12px;
  color: var(--app-text-secondary);
  margin-top: 4px;
}

.qr-img-wrap {
  width: 224px;
  height: 224px;
  border-radius: 14px;
  border: 1px solid var(--app-separator);
  display: flex;
  align-items: center;
  justify-content: center;
  /* 二维码容器在暗色模式下必须保持纯白高对比底色，防止扫码失败 */
  background: #ffffff;
}

.qr-img {
  width: 208px;
  height: 208px;
}

.qr-loading {
  font-size: 13px;
  color: var(--app-text-tertiary);
}

.qr-tip {
  font-size: 12px;
  color: var(--app-text-secondary);
  text-align: center;
  line-height: 1.5;
}

.qr-url-box {
  width: 100%;
  padding: 6px 10px;
  border-radius: 8px;
  background: var(--app-bg-subtle);
  font-size: 11px;
  color: var(--app-text-tertiary);
  word-break: break-all;
  text-align: center;
}

.qr-result {
  width: 100%;
  padding: 26px 16px;
  text-align: center;
  border-radius: 12px;
}

.qr-result--ok {
  background: rgba(36, 180, 90, 0.14);
  color: #24b45a;
}

.qr-result--closed {
  background: rgba(255, 59, 48, 0.14);
  color: #ff453a;
}

.qr-result-title {
  margin-top: 8px;
  font-size: 16px;
  font-weight: 700;
}

.qr-result-sub {
  margin-top: 4px;
  font-size: 12px;
  opacity: 0.85;
}

.qr-footer {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
}
</style>
