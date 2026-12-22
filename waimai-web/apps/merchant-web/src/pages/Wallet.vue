<template>
  <div class="wallet-page">
    <!-- 欠款提醒横幅 -->
    <el-alert
      v-if="overview.inDebt"
      type="error"
      show-icon
      :closable="false"
      class="debt-alert"
    >
      <template #title>
        <div class="debt-alert-row">
          <span>
            当前商家钱包存在欠款 <strong>¥{{ money(overview.debtAmount) }}</strong>（因平台售后退款扣款产生），
            搜索推广已自动暂停，后续订单收入将优先抵扣欠款，您也可以立即扫码结清。
          </span>
          <el-button type="danger" size="small" @click="openDebtRepay">立即扫码还清欠款</el-button>
        </div>
      </template>
    </el-alert>

    <!-- 顶部 4 宫格钱包资产概览 -->
    <el-row :gutter="16" class="kpi-row">
      <el-col :xs="24" :sm="12" :md="6">
        <div class="kpi-card kpi-card--primary">
          <div class="kpi-label">可用余额（经营与推广共用）</div>
          <div class="kpi-val" :class="{ 'kpi-val--danger': Number(overview.balance) < 0 }">
            ¥{{ money(overview.balance) }}
          </div>
          <div class="kpi-sub">
            冻结中：¥{{ money(overview.frozenBalance) }}
          </div>
        </div>
      </el-col>
      <el-col :xs="24" :sm="12" :md="6">
        <div class="kpi-card">
          <div class="kpi-label">累计订单结算收入</div>
          <div class="kpi-val kpi-val--green">¥{{ money(overview.totalIncome) }}</div>
          <div class="kpi-sub">订单送达后自动入账钱包</div>
        </div>
      </el-col>
      <el-col :xs="24" :sm="12" :md="6">
        <div class="kpi-card">
          <div class="kpi-label">累计推广与售后扣款</div>
          <div class="kpi-val">¥{{ money(overview.totalExpense) }}</div>
          <div class="kpi-sub">含搜索点击扣费、售后退款/赔付</div>
        </div>
      </el-col>
      <el-col :xs="24" :sm="12" :md="6">
        <div class="kpi-card">
          <div class="kpi-label">累计充值 / 累计提现</div>
          <div class="kpi-val kpi-val--sm">
            +¥{{ money(overview.totalRecharge) }} / -¥{{ money(overview.totalWithdraw) }}
          </div>
          <div class="kpi-sub">今日剩余可提现：¥{{ money(overview.todayWithdrawRemain) }}</div>
        </div>
      </el-col>
    </el-row>

    <!-- 操作工具条 -->
    <el-card class="action-card" shadow="never">
      <div class="action-bar">
        <div class="action-left">
          <el-button type="primary" @click="openRechargeDialog">扫码充值</el-button>
          <el-button
            type="success"
            plain
            :disabled="Number(overview.balance) < Number(overview.minWithdrawAmount || 1)"
            @click="openWithdrawDialog"
          >
            扫码提现
          </el-button>
          <el-button v-if="overview.inDebt" type="danger" plain @click="openDebtRepay">
            扫码还清欠款 (¥{{ money(overview.debtAmount) }})
          </el-button>
          <el-button @click="router.push('/bid')">前往竞价投放</el-button>
        </div>
        <div class="action-right">
          <span class="rule-hint">
            最低提现 ¥{{ money(overview.minWithdrawAmount) }} ·
            手续费 {{ (Number(overview.withdrawFeeRate || 0) * 100).toFixed(2) }}% ·
            单日上限 ¥{{ money(overview.dailyWithdrawLimit) }}
          </span>
          <el-button :loading="loading" @click="refreshAll">刷新</el-button>
        </div>
      </div>

      <!-- 待完成扫码单快捷恢复区 -->
      <div v-if="(overview.pendingTrades || []).length" class="pending-trades">
        <div class="pending-title">进行中的扫码交易单（点击继续扫码或取消解冻）</div>
        <div class="pending-list">
          <div v-for="t in overview.pendingTrades" :key="t.tradeNo" class="pending-item">
            <div class="pending-info">
              <el-tag size="small" type="warning">{{ t.bizTypeText }}</el-tag>
              <strong>¥{{ money(t.amount) }}</strong>
              <span class="pending-no">{{ t.tradeNo }}</span>
            </div>
            <div class="pending-ops">
              <el-button size="small" type="primary" link @click="openCashier(t)">继续扫码</el-button>
              <el-button size="small" type="danger" link @click="cancelPendingTrade(t)">取消</el-button>
            </div>
          </div>
        </div>
      </div>
    </el-card>

    <!-- 资金流水与扫码单记录 -->
    <el-card shadow="never" class="table-card">
      <el-tabs v-model="activeTab" @tab-change="onTabChange">
        <el-tab-pane label="资金收支流水" name="ledgers">
          <div class="filter-bar">
            <el-select v-model="filterBiz" placeholder="业务类型" clearable size="small" style="width: 160px" @change="loadLedgers(1)">
              <el-option label="全部类型" value="" />
              <el-option label="订单结算收入" value="ORDER_INCOME" />
              <el-option label="搜索推广扣费" value="AD_CLICK" />
              <el-option label="售后退款扣款" value="REFUND_DEDUCT" />
              <el-option label="扫码充值" value="RECHARGE" />
              <el-option label="扫码提现" value="WITHDRAW" />
              <el-option label="欠款扫码还款" value="DEBT_REPAY" />
              <el-option label="历史期初入账" value="INIT_SETTLE" />
            </el-select>
            <el-radio-group v-model="filterDir" size="small" @change="loadLedgers(1)">
              <el-radio-button value="">全部</el-radio-button>
              <el-radio-button value="IN">仅收入</el-radio-button>
              <el-radio-button value="OUT">仅支出</el-radio-button>
            </el-radio-group>
          </div>

          <el-table :data="ledgers" v-loading="loadingLedgers" stripe empty-text="暂无资金流水">
            <el-table-column label="时间" width="165">
              <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="类型" width="130">
              <template #default="{ row }">
                <el-tag size="small" :type="row.direction === 'IN' ? 'success' : 'warning'">
                  {{ row.bizTypeText }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="变动金额" width="125" align="right">
              <template #default="{ row }">
                <span :class="row.direction === 'IN' ? 'amt-in' : 'amt-out'">
                  {{ row.direction === 'IN' ? '+' : '-' }}¥{{ money(row.amount) }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="变动前" width="110" align="right">
              <template #default="{ row }">¥{{ money(row.balanceBefore) }}</template>
            </el-table-column>
            <el-table-column label="变动后" width="110" align="right">
              <template #default="{ row }"><strong>¥{{ money(row.balanceAfter) }}</strong></template>
            </el-table-column>
            <el-table-column prop="refNo" label="关联单号" width="180" show-overflow-tooltip>
              <template #default="{ row }">{{ row.refNo || '—' }}</template>
            </el-table-column>
            <el-table-column prop="remark" label="备注说明" min-width="200" show-overflow-tooltip />
          </el-table>

          <div class="pager-wrap">
            <el-pagination
              background
              layout="total, prev, pager, next"
              :total="ledgerTotal"
              :page-size="ledgerSize"
              :current-page="ledgerPage"
              @current-change="loadLedgers"
            />
          </div>
        </el-tab-pane>

        <el-tab-pane label="扫码充值 / 提现记录" name="trades">
          <el-table :data="trades" v-loading="loadingTrades" stripe empty-text="暂无扫码交易单">
            <el-table-column prop="tradeNo" label="交易流水号" width="200" />
            <el-table-column label="业务类型" width="150">
              <template #default="{ row }">{{ row.bizTypeText }}</template>
            </el-table-column>
            <el-table-column label="金额" width="110" align="right">
              <template #default="{ row }"><strong>¥{{ money(row.amount) }}</strong></template>
            </el-table-column>
            <el-table-column label="手续费" width="90" align="right">
              <template #default="{ row }">¥{{ money(row.feeAmount) }}</template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag size="small" :type="tradeStatusType(row.status)">{{ tradeStatusText(row.status) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="创建时间" width="165">
              <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="150">
              <template #default="{ row }">
                <template v-if="row.status === 'CREATED'">
                  <el-button size="small" type="primary" link @click="openCashier(row)">去扫码</el-button>
                  <el-button size="small" type="danger" link @click="cancelPendingTrade(row)">取消</el-button>
                </template>
                <span v-else class="muted-text">{{ row.payTime ? fmtTime(row.payTime) : (row.failReason || '—') }}</span>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 扫码充值弹窗 -->
    <el-dialog v-model="rechargeVisible" title="钱包扫码充值" width="440px" destroy-on-close>
      <div class="preset-row">
        <el-button
          v-for="amt in [20, 50, 100, 200, 500]"
          :key="amt"
          :type="rechargeAmount === amt ? 'primary' : 'default'"
          plain
          size="small"
          @click="rechargeAmount = amt"
        >
          ¥{{ amt }}
        </el-button>
      </div>
      <el-form label-width="88px" style="margin-top: 14px;">
        <el-form-item label="充值金额">
          <el-input-number v-model="rechargeAmount" :min="1" :max="50000" :precision="2" :step="10" style="width: 100%;" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="rechargeRemark" placeholder="可选，如：补充经营及推广余额" />
        </el-form-item>
      </el-form>
      <div class="dialog-tip">提交后将复用用户端模拟扫码收银台生成支付二维码，扫码或一键模拟确认后即时到账。</div>
      <template #footer>
        <el-button @click="rechargeVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitRecharge">生成充值二维码</el-button>
      </template>
    </el-dialog>

    <!-- 扫码提现弹窗 -->
    <el-dialog v-model="withdrawVisible" title="钱包扫码提现" width="440px" destroy-on-close>
      <div class="withdraw-summary">
        <div>当前可提现余额：<strong>¥{{ money(overview.balance) }}</strong></div>
        <div>今日剩余额度：<strong>¥{{ money(overview.todayWithdrawRemain) }}</strong></div>
      </div>
      <el-form label-width="88px" style="margin-top: 14px;">
        <el-form-item label="提现金额">
          <div class="withdraw-input-row">
            <el-input-number
              v-model="withdrawAmount"
              :min="canWithdraw ? Number(overview.minWithdrawAmount || 1) : 0"
              :max="maxWithdrawNow"
              :disabled="!canWithdraw"
              :precision="2"
              :step="10"
              style="flex: 1;"
            />
            <el-button link type="primary" :disabled="!canWithdraw" @click="withdrawAmount = maxWithdrawNow">全部提现</el-button>
          </div>
        </el-form-item>
        <el-form-item label="预计到账">
          <span>
            <strong style="color: #15803d;">¥{{ money(withdrawActualPreview) }}</strong>
            <span class="muted-text" style="margin-left: 6px;">（手续费 ¥{{ money(withdrawFeePreview) }}）</span>
          </span>
        </el-form-item>
      </el-form>
      <div class="dialog-tip">
        发起提现后对应金额将先进入「冻结中」以防重复提现；使用手机扫描收款二维码确认后实时到账，取消或超时将自动解冻。
      </div>
      <template #footer>
        <el-button @click="withdrawVisible = false">取消</el-button>
        <el-button type="success" :disabled="!canWithdraw" :loading="submitting" @click="submitWithdraw">生成提现二维码</el-button>
      </template>
    </el-dialog>

    <!-- 统一扫码收银台弹窗 -->
    <WalletQrCashierDialog
      v-model:visible="cashierVisible"
      :trade="activeTrade"
      @success="onCashierSuccess"
      @cancelled="refreshAll"
    />
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import {
  apiMerchantWallet,
  apiMerchantWalletLedgers,
  apiMerchantWalletTrades,
  apiMerchantWalletRecharge,
  apiMerchantWalletWithdraw,
  apiMerchantWalletCancelTrade,
} from '@/api';
import WalletQrCashierDialog from '@/components/WalletQrCashierDialog.vue';

const router = useRouter();
const loading = ref(false);
const overview = ref<any>({
  balance: 0,
  frozenBalance: 0,
  debtAmount: 0,
  inDebt: false,
  totalIncome: 0,
  totalExpense: 0,
  totalRecharge: 0,
  totalWithdraw: 0,
  minWithdrawAmount: 1,
  withdrawFeeRate: 0,
  dailyWithdrawLimit: 5000,
  todayWithdrawRemain: 5000,
  pendingTrades: [],
});

const activeTab = ref('ledgers');
const loadingLedgers = ref(false);
const ledgers = ref<any[]>([]);
const ledgerTotal = ref(0);
const ledgerPage = ref(1);
const ledgerSize = ref(15);
const filterBiz = ref('');
const filterDir = ref('');

const loadingTrades = ref(false);
const trades = ref<any[]>([]);

const rechargeVisible = ref(false);
const rechargeAmount = ref(50);
const rechargeRemark = ref('');

const withdrawVisible = ref(false);
const withdrawAmount = ref(10);
const submitting = ref(false);

const cashierVisible = ref(false);
const activeTrade = ref<any>(null);

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

function fmtTime(v?: string) {
  if (!v) return '';
  return String(v).replace('T', ' ').slice(0, 19);
}

function tradeStatusText(s?: string) {
  if (s === 'SUCCESS') return '已完成';
  if (s === 'CREATED') return '待扫码';
  if (s === 'CANCELLED') return '已取消';
  if (s === 'CLOSED') return '已超时关闭';
  return s || '';
}

function tradeStatusType(s?: string): 'success' | 'warning' | 'info' {
  if (s === 'SUCCESS') return 'success';
  if (s === 'CREATED') return 'warning';
  return 'info';
}

const maxWithdrawNow = computed(() => {
  const bal = Math.max(0, Number(overview.value.balance || 0));
  const rem = Math.max(0, Number(overview.value.todayWithdrawRemain || 0));
  return Number(Math.min(bal, rem).toFixed(2));
});

const canWithdraw = computed(() => maxWithdrawNow.value >= Number(overview.value.minWithdrawAmount || 1));

const withdrawFeePreview = computed(() => {
  const rate = Number(overview.value.withdrawFeeRate || 0);
  return Number((Number(withdrawAmount.value || 0) * rate).toFixed(2));
});

const withdrawActualPreview = computed(() =>
  Math.max(0, Number((Number(withdrawAmount.value || 0) - withdrawFeePreview.value).toFixed(2)))
);

async function loadOverview() {
  loading.value = true;
  try {
    overview.value = await apiMerchantWallet();
  } catch (e: any) {
    ElMessage.error(e?.message || '钱包加载失败');
  } finally {
    loading.value = false;
  }
}

async function loadLedgers(page = ledgerPage.value) {
  ledgerPage.value = page;
  loadingLedgers.value = true;
  try {
    const res: any = await apiMerchantWalletLedgers({
      bizType: filterBiz.value || undefined,
      direction: filterDir.value || undefined,
      page,
      size: ledgerSize.value,
    });
    ledgers.value = Array.isArray(res?.records) ? res.records : [];
    ledgerTotal.value = Number(res?.total || 0);
  } catch (e: any) {
    ElMessage.error(e?.message || '流水加载失败');
  } finally {
    loadingLedgers.value = false;
  }
}

async function loadTrades() {
  loadingTrades.value = true;
  try {
    const res: any = await apiMerchantWalletTrades(30);
    trades.value = Array.isArray(res) ? res : [];
  } catch (e: any) {
    ElMessage.error(e?.message || '交易记录加载失败');
  } finally {
    loadingTrades.value = false;
  }
}

function onTabChange(name: string | number) {
  if (name === 'trades') loadTrades();
  else loadLedgers(1);
}

async function refreshAll() {
  await Promise.all([loadOverview(), loadLedgers(1), loadTrades()]);
}

function openRechargeDialog() {
  rechargeAmount.value = 50;
  rechargeRemark.value = '';
  rechargeVisible.value = true;
}

function openWithdrawDialog() {
  withdrawAmount.value = Math.min(maxWithdrawNow.value, Math.max(Number(overview.value.minWithdrawAmount || 1), 10));
  withdrawVisible.value = true;
}

async function openDebtRepay() {
  const debt = Number(overview.value.debtAmount || 0);
  if (debt <= 0 || submitting.value) return;
  submitting.value = true;
  try {
    const trade = await apiMerchantWalletRecharge({
      amount: debt,
      bizType: 'DEBT_REPAY',
      remark: '结清商家钱包欠款',
    });
    openCashier(trade);
  } catch (e: any) {
    ElMessage.error(e?.message || '创建还款扫码单失败');
  } finally {
    submitting.value = false;
  }
}

async function submitRecharge() {
  submitting.value = true;
  try {
    const trade = await apiMerchantWalletRecharge({
      amount: rechargeAmount.value,
      bizType: 'WALLET_RECHARGE',
      remark: rechargeRemark.value || '商家钱包扫码充值',
    });
    rechargeVisible.value = false;
    openCashier(trade);
  } catch (e: any) {
    ElMessage.error(e?.message || '生成充值扫码单失败');
  } finally {
    submitting.value = false;
  }
}

async function submitWithdraw() {
  submitting.value = true;
  try {
    const trade = await apiMerchantWalletWithdraw({ amount: withdrawAmount.value });
    withdrawVisible.value = false;
    await loadOverview();
    openCashier(trade);
  } catch (e: any) {
    ElMessage.error(e?.message || '发起提现失败');
  } finally {
    submitting.value = false;
  }
}

function openCashier(trade: any) {
  activeTrade.value = trade;
  cashierVisible.value = true;
}

let cancellingPendingNo: string | null = null;
async function cancelPendingTrade(t: any) {
  if (!t?.tradeNo || cancellingPendingNo) return;
  cancellingPendingNo = t.tradeNo;
  try {
    await apiMerchantWalletCancelTrade(t.tradeNo);
    ElMessage.info(t.bizType === 'WALLET_WITHDRAW' ? '已取消提现并解冻金额' : '已取消扫码单');
    await refreshAll();
  } catch (e: any) {
    ElMessage.error(e?.message || '取消失败');
  } finally {
    cancellingPendingNo = null;
  }
}

async function onCashierSuccess() {
  await refreshAll();
}

onMounted(refreshAll);
</script>

<style scoped>
.wallet-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.debt-alert {
  border-radius: 12px;
}

.debt-alert-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.kpi-row {
  margin-bottom: 0;
}

.kpi-card {
  background: var(--app-bg-surface);
  border-radius: 14px;
  padding: 18px 20px;
  border: 1px solid var(--app-separator);
  height: 100%;
}

.kpi-card--primary {
  background: linear-gradient(135deg, var(--app-accent-soft) 0%, var(--app-bg-surface) 100%);
  border-color: rgba(255, 106, 0, 0.3);
}

.kpi-label {
  font-size: 13px;
  color: var(--app-text-secondary);
}

.kpi-val {
  margin-top: 8px;
  font-size: 26px;
  font-weight: 800;
  color: var(--app-text-primary);
}

.kpi-val--green {
  color: var(--el-color-success);
}

.kpi-val--danger {
  color: var(--el-color-danger);
}

.kpi-val--sm {
  font-size: 18px;
  margin-top: 12px;
}

.kpi-sub {
  margin-top: 6px;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.action-card,
.table-card {
  border-radius: 14px;
}

.action-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.action-left,
.action-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.rule-hint {
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.pending-trades {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed var(--app-separator-strong);
}

.pending-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-accent);
  margin-bottom: 8px;
}

.pending-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.pending-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 12px;
  border-radius: 10px;
  background: var(--app-accent-soft);
  border: 1px solid rgba(255, 106, 0, 0.28);
}

.pending-info {
  display: flex;
  align-items: center;
  gap: 10px;
}

.pending-no {
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.filter-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.amt-in {
  color: var(--el-color-success);
  font-weight: 700;
}

.amt-out {
  color: var(--el-color-danger);
  font-weight: 700;
}

.pager-wrap {
  margin-top: 14px;
  display: flex;
  justify-content: flex-end;
}

.preset-row {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.withdraw-summary {
  display: flex;
  justify-content: space-between;
  padding: 10px 14px;
  border-radius: 10px;
  background: var(--app-bg-subtle);
  color: var(--app-text-primary);
  font-size: 13px;
}

.withdraw-input-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}

.dialog-tip {
  font-size: 12px;
  color: var(--app-text-tertiary);
  line-height: 1.6;
  margin-top: 8px;
}

.muted-text {
  font-size: 12px;
  color: var(--app-text-tertiary);
}
</style>
