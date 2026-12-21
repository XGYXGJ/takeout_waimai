<template>
  <div class="bid-page">
    <!-- 欠费 / 低余额醒目提醒 -->
    <el-alert
      v-if="wallet.isArrears"
      type="error"
      show-icon
      :closable="false"
      style="margin-bottom: 14px"
    >
      <template #title>
        <div style="display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap">
          <span>
            <b>推广账户已欠费</b>：当前可用余额 ¥{{ money(wallet.adBalance) }}，低于平台单次点击价 ¥{{ money(wallet.unitBid) }}，搜索推广广告已自动暂停展示，请立即充值恢复曝光！
          </span>
          <el-button size="small" type="danger" @click="openRecharge">立即充值</el-button>
        </div>
      </template>
    </el-alert>

    <el-alert
      v-else-if="wallet.isLowBalance"
      type="warning"
      show-icon
      :closable="false"
      style="margin-bottom: 14px"
    >
      <template #title>
        <div style="display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap">
          <span>
            <b>推广余额偏低预警</b>：当前余额 ¥{{ money(wallet.adBalance) }}（建议保持 ¥{{ money(wallet.lowThreshold) }} 以上），请及时充值以免高峰期停投。
          </span>
          <el-button size="small" type="warning" plain @click="openRecharge">去充值</el-button>
        </div>
      </template>
    </el-alert>

    <!-- 推广钱包概览卡片 -->
    <div class="wallet-grid">
      <div class="wallet-card wallet-card--primary">
        <div class="wc-label">推广账户可用余额</div>
        <div class="wc-val-row">
          <span class="wc-val tabular-nums" :class="{ 'wc-val--danger': wallet.isArrears }">
            ¥{{ money(wallet.adBalance) }}
          </span>
          <el-tag v-if="wallet.isArrears" size="small" type="danger">已欠费</el-tag>
          <el-tag v-else-if="wallet.isLowBalance" size="small" type="warning">余额偏低</el-tag>
          <el-tag v-else size="small" type="success">正常</el-tag>
        </div>
        <div class="wc-actions">
          <el-button size="small" type="primary" @click="openRecharge">在线充值</el-button>
          <el-button size="small" plain @click="showHistory = true">充值记录 ({{ (wallet.recharges || []).length }})</el-button>
        </div>
      </div>

      <div class="wallet-card">
        <div class="wc-label">平台统一单次点击价</div>
        <div class="wc-val tabular-nums" style="color: #ff6a00">¥{{ money(rules.unitBid) }} <small>/ 次</small></div>
        <div class="wc-sub">由平台管理端统一调整，实时同步生效</div>
      </div>

      <div class="wallet-card">
        <div class="wc-label">今日推广总消耗</div>
        <div class="wc-val tabular-nums">¥{{ money(wallet.todayTotalSpent) }}</div>
        <div class="wc-sub">按用户实际点击广告进店扣费</div>
      </div>

      <div class="wallet-card">
        <div class="wc-label">生效中投放计划</div>
        <div class="wc-val tabular-nums" style="color: #2563eb">{{ wallet.activeCampaignCount ?? 0 }} <small>条</small></div>
        <div class="wc-sub">单次搜索最多展示 {{ rules.maxAdsPerSearch }} 个推广位</div>
      </div>
    </div>

    <!-- 投放计划列表 -->
    <el-card>
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 14px; flex-wrap: wrap; gap: 10px">
        <div>
          <span style="font-weight: 600">搜索关键词推广计划</span>
          <span style="margin-left: 10px; font-size: 12.5px; color: #909399">
            商户可灵活设置关键词、日预算（最低 ¥{{ money(rules.minDailyBudget) }}）与投放有效期；单次点击价统一按平台配置 ¥{{ money(rules.unitBid) }}/次 执行
          </span>
        </div>
        <el-button type="primary" @click="openCreate">新建投放</el-button>
      </div>

      <el-table :data="campaigns" v-loading="loading" empty-text="暂无搜索关键词推广计划">
        <el-table-column prop="keyword" label="关键词" min-width="130" />
        <el-table-column label="单次点击价（平台统一）" width="175">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600; color: #ff6a00">¥{{ money(row.bid ?? rules.unitBid) }}</span>
            <el-tag size="small" type="info" effect="plain" style="margin-left: 6px">平台统一定价</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="日预算" width="110">
          <template #default="{ row }"><span class="tabular-nums">¥{{ money(row.dailyBudget) }}</span></template>
        </el-table-column>
        <el-table-column label="今日花费" width="110">
          <template #default="{ row }"><span class="tabular-nums">¥{{ money(row.todaySpent) }}</span></template>
        </el-table-column>
        <el-table-column label="投放有效期" width="205">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.startDate && row.endDate ? (row.startDate + ' ~ ' + row.endDate) : '长期有效' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="campaignState(row).type" size="small">{{ campaignState(row).text }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <el-button
              size="small"
              plain
              @click="openEdit(row)"
            >
              编辑
            </el-button>
            <el-button
              size="small"
              :type="row.status === 1 ? 'danger' : 'success'"
              :disabled="campaignState(row).expired"
              :loading="togglingId === row.id"
              @click="toggle(row)"
            >
              {{ campaignState(row).expired ? '已结束' : (row.status === 1 ? '暂停' : '开启') }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 新建 / 编辑计划弹窗（仅允许设置关键词、日预算、有效期；单次点击价只读展示平台统一价） -->
    <el-dialog v-model="showCreate" :title="editingId ? '编辑推广计划' : '新建推广计划'" width="520px">
      <el-alert
        type="info"
        :closable="false"
        style="margin-bottom: 16px"
        :title="`平台当前统一单次点击计费：¥${money(rules.unitBid)} / 次（由平台管理端统一设定，商户端仅需控制日预算与投放周期）`"
      />
      <el-form label-width="100px">
        <el-form-item label="推广关键词" required>
          <el-input v-model="form.keyword" placeholder="如：炒饭、烧鹅、奶茶" maxlength="30" />
        </el-form-item>
        <el-form-item label="日预算上限" required>
          <el-input-number v-model="form.dailyBudget" :min="rules.minDailyBudget" :precision="2" :step="5" />
          <span style="margin-left: 8px; font-size: 12px; color: #909399">
            元/天（最低 ¥{{ money(rules.minDailyBudget) }}）
          </span>
        </el-form-item>
        <el-form-item label="投放有效期" required>
          <el-date-picker
            v-model="dateRange"
            type="daterange"
            range-separator="至"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            value-format="YYYY-MM-DD"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showCreate = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="saveCampaign">{{ editingId ? '保存修改' : '确认创建' }}</el-button>
      </template>
    </el-dialog>

    <!-- 推广账户在线充值弹窗 -->
    <el-dialog v-model="showRecharge" title="推广账户充值" width="460px">
      <div class="recharge-summary">
        <span>当前可用余额：</span>
        <b class="tabular-nums" :style="{ color: wallet.isArrears ? '#f56c6c' : '#28a745', fontSize: '18px' }">
          ¥{{ money(wallet.adBalance) }}
        </b>
      </div>
      <div class="preset-row">
        <button
          v-for="amt in [20, 50, 100, 200, 500]"
          :key="amt"
          type="button"
          class="preset-chip"
          :class="{ active: rechargeAmount === amt }"
          @click="rechargeAmount = amt"
        >
          ¥{{ amt }}
        </button>
      </div>
      <el-form label-width="86px" style="margin-top: 14px">
        <el-form-item label="充值金额">
          <el-input-number v-model="rechargeAmount" :min="1" :max="50000" :precision="2" :step="10" style="width: 180px" />
          <span style="margin-left: 8px; font-size: 12px; color: #909399">元（复用用户端扫码收银台，直充统一钱包）</span>
        </el-form-item>
        <el-form-item label="充值备注">
          <el-input v-model="rechargeRemark" placeholder="选填，如：12 月推广预算补充" maxlength="60" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showRecharge = false">取消</el-button>
        <el-button type="primary" :loading="recharging" @click="submitRecharge">生成充值二维码 ¥{{ money(rechargeAmount) }}</el-button>
      </template>
    </el-dialog>

    <!-- 复用统一扫码收银台弹窗 -->
    <WalletQrCashierDialog
      v-model:visible="cashierVisible"
      :trade="activeTrade"
      @success="onCashierSuccess"
      @cancelled="load"
    />

    <!-- 充值流水抽屉 -->
    <el-drawer v-model="showHistory" title="推广账户充值记录" size="480px">
      <el-table :data="wallet.recharges || []" size="small" empty-text="暂无充值记录">
        <el-table-column label="充值金额" width="105">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600; color: #28a745">+¥{{ money(row.amount) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="充后余额" width="105">
          <template #default="{ row }">
            <span class="tabular-nums">¥{{ money(row.balanceAfter) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="120" show-overflow-tooltip />
        <el-table-column label="时间" width="140">
          <template #default="{ row }">
            <span class="tabular-nums" style="color: #909399; font-size: 12px">{{ fmtTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
      </el-table>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  apiBidRules,
  apiBidWallet,
  apiBidRecharge,
  apiCampaigns,
  apiCreateCampaign,
  apiUpdateCampaign,
  apiCampaignStatus,
} from '@/api';
import WalletQrCashierDialog from '@/components/WalletQrCashierDialog.vue';

const campaigns = ref<any[]>([]);
const loading = ref(false);
const creating = ref(false);
const togglingId = ref<number | null>(null);
const showCreate = ref(false);
const editingId = ref<number | null>(null);

const showRecharge = ref(false);
const showHistory = ref(false);
const recharging = ref(false);
const rechargeAmount = ref<number>(50);
const rechargeRemark = ref('');
const cashierVisible = ref(false);
const activeTrade = ref<any>(null);

const rules = ref({
  unitBid: 0.3,
  minDailyBudget: 5.0,
  defaultDailyBudget: 30.0,
  maxAdsPerSearch: 3,
});

const wallet = ref<any>({
  adBalance: 0,
  unitBid: 0.3,
  isArrears: false,
  isLowBalance: false,
  lowThreshold: 5,
  todayTotalSpent: 0,
  activeCampaignCount: 0,
  recharges: [],
});

const form = ref<any>({ keyword: '', dailyBudget: 30 });
const dateRange = ref<string[]>([]);

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

function fmtTime(t?: string) {
  if (!t) return '—';
  return String(t).replace('T', ' ').slice(0, 16);
}

function todayStr(offsetDays = 0) {
  const d = new Date(Date.now() + offsetDays * 86400_000);
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

function campaignState(row: any): { text: string; type: any; expired: boolean } {
  const today = todayStr();
  if (row.endDate && String(row.endDate) < today) {
    return { text: '已过期', type: 'warning', expired: true };
  }
  if (row.status !== 1) {
    return { text: '已暂停', type: 'info', expired: false };
  }
  if (row.startDate && String(row.startDate) > today) {
    return { text: '未开始', type: 'info', expired: false };
  }
  if (wallet.value.isArrears) {
    return { text: '欠费停投', type: 'danger', expired: false };
  }
  if (Number(row.todaySpent || 0) >= Number(row.dailyBudget || 0)) {
    return { text: '已达日预算', type: 'warning', expired: false };
  }
  return { text: '投放中', type: 'success', expired: false };
}

function openCreate() {
  editingId.value = null;
  form.value = {
    keyword: '',
    dailyBudget: rules.value.defaultDailyBudget,
  };
  dateRange.value = [todayStr(0), todayStr(30)];
  showCreate.value = true;
}

function openEdit(row: any) {
  editingId.value = row.id;
  form.value = {
    keyword: row.keyword || '',
    dailyBudget: Number(row.dailyBudget ?? rules.value.defaultDailyBudget),
  };
  dateRange.value = [row.startDate || todayStr(0), row.endDate || todayStr(30)];
  showCreate.value = true;
}

function openRecharge() {
  rechargeAmount.value = 50;
  rechargeRemark.value = '';
  showRecharge.value = true;
}

async function submitRecharge() {
  const amt = Number(rechargeAmount.value || 0);
  if (amt < 1 || amt > 50000) {
    ElMessage.warning('充值金额需在 ¥1 ~ ¥50,000 之间');
    return;
  }
  recharging.value = true;
  try {
    const trade: any = await apiBidRecharge(amt, rechargeRemark.value.trim() || undefined);
    showRecharge.value = false;
    if (trade?.tradeNo && trade?.payUrl) {
      activeTrade.value = trade;
      cashierVisible.value = true;
    } else {
      ElMessage.success('充值成功');
      await Promise.all([loadWallet(), load()]);
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '生成充值扫码单失败');
  } finally {
    recharging.value = false;
  }
}

async function onCashierSuccess() {
  await Promise.all([loadWallet(), load()]);
}

async function saveCampaign() {
  const kw = String(form.value.keyword || '').trim();
  if (!kw) {
    ElMessage.warning('请填写推广关键词');
    return;
  }
  const budget = Number(form.value.dailyBudget || 0);
  if (budget < rules.value.minDailyBudget || budget < rules.value.unitBid) {
    ElMessage.warning(`日预算不能低于 ¥${money(rules.value.minDailyBudget)} 且不能低于单次点击价`);
    return;
  }
  if (!dateRange.value || dateRange.value.length < 2) {
    ElMessage.warning('请选择投放有效期');
    return;
  }
  const payload = {
    keyword: kw,
    dailyBudget: budget,
    startDate: dateRange.value[0],
    endDate: dateRange.value[1],
  };
  creating.value = true;
  try {
    if (editingId.value) {
      await apiUpdateCampaign(editingId.value, payload);
      ElMessage.success('推广计划已更新');
    } else {
      await apiCreateCampaign(payload);
      ElMessage.success('推广计划创建成功');
    }
    showCreate.value = false;
    await Promise.all([load(), loadWallet()]);
  } catch (e: any) {
    ElMessage.error(e?.message || (editingId.value ? '更新失败' : '创建失败'));
  } finally {
    creating.value = false;
  }
}

async function toggle(row: any) {
  const nextStatus = row.status === 1 ? 0 : 1;
  try {
    await ElMessageBox.confirm(
      nextStatus === 0 ? `确定暂停关键词「${row.keyword}」的投放吗？` : `确定开启关键词「${row.keyword}」的投放吗？`,
      nextStatus === 0 ? '暂停投放' : '开启投放',
      { type: nextStatus === 0 ? 'warning' : 'info' },
    );
  } catch {
    return;
  }
  togglingId.value = row.id;
  try {
    await apiCampaignStatus(row.id, nextStatus);
    ElMessage.success(nextStatus === 1 ? '已开启投放' : '已暂停投放');
    await Promise.all([load(), loadWallet()]);
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    togglingId.value = null;
  }
}

async function loadRules() {
  try {
    const r: any = await apiBidRules();
    if (r) {
      rules.value = {
        unitBid: Number(r.unitBid ?? r.defaultBid ?? 0.3),
        minDailyBudget: Number(r.minDailyBudget ?? 5.0),
        defaultDailyBudget: Number(r.defaultDailyBudget ?? 30.0),
        maxAdsPerSearch: Number(r.maxAdsPerSearch ?? 3),
      };
    }
  } catch {}
}

async function loadWallet() {
  try {
    const w: any = await apiBidWallet();
    if (w) wallet.value = w;
  } catch {}
}

async function load() {
  loading.value = true;
  try {
    campaigns.value = (await apiCampaigns()) as any[];
  } catch (e: any) {
    ElMessage.error(e?.message || '加载投放计划失败');
  } finally {
    loading.value = false;
  }
}

onMounted(async () => {
  await Promise.all([loadRules(), loadWallet(), load()]);
});
</script>

<style scoped>
.wallet-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 14px;
  margin-bottom: 16px;
}

.wallet-card {
  background: var(--app-bg-surface);
  border-radius: 12px;
  padding: 16px 18px;
  border: 1px solid var(--app-separator);
  box-shadow: var(--app-shadow-card);
}

.wallet-card--primary {
  background: linear-gradient(135deg, var(--app-accent-soft) 0%, var(--app-bg-surface) 100%);
  border-color: rgba(255, 106, 0, 0.28);
}

.wc-label {
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

.wc-val-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
}

.wc-val {
  margin-top: 6px;
  font-size: 26px;
  font-weight: 700;
  color: var(--app-text-primary);
  line-height: 1.2;
}

.wc-val-row .wc-val {
  margin-top: 0;
}

.wc-val--danger {
  color: var(--el-color-danger);
}

.wc-val small {
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text-tertiary);
}

.wc-sub {
  margin-top: 6px;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.wc-actions {
  margin-top: 12px;
  display: flex;
  gap: 8px;
}

.recharge-summary {
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--app-bg-subtle);
  margin-bottom: 14px;
  font-size: 13.5px;
  color: var(--app-text-secondary);
}

.preset-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.preset-chip {
  flex: 1;
  min-width: 70px;
  padding: 9px 10px;
  border-radius: 10px;
  border: 1px solid var(--app-separator-strong);
  background: var(--app-bg-surface);
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-primary);
  cursor: pointer;
  transition: all 0.15s ease;
}

.preset-chip.active {
  border-color: var(--app-accent);
  background: var(--app-accent-soft);
  color: var(--app-accent);
}
</style>
