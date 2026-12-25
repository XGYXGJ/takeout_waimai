<template>
  <div class="orders-page">
    <!-- 1. 页头 -->
    <header class="page-head">
      <div class="head-left">
        <h2 class="head-title">订单中心</h2>
        <span class="head-count tabular-nums">共 {{ total }} 笔</span>
      </div>
      <div class="head-actions">
        <el-button size="small" plain :loading="loading" @click="load()">刷新</el-button>
        <el-button size="small" type="success" plain :loading="exporting" @click="onExportCsv">导出 CSV</el-button>
      </div>
    </header>

    <!-- 2. 单行液态玻璃筛选条 -->
    <section class="glass-filter-bar liquid-glass">
      <div class="status-pills no-scrollbar">
        <button
          v-for="tab in statusTabs"
          :key="tab.name"
          type="button"
          class="status-pill"
          :class="{ active: activeStatus === tab.name }"
          @click="selectStatus(tab.name)"
        >
          {{ tab.label }}
        </button>
      </div>
      <div class="filter-right">
        <el-input
          v-model="keyword"
          size="small"
          placeholder="搜订单号 / 备注 / 地址"
          clearable
          style="width: 200px;"
          @keyup.enter="onTabChange"
          @clear="onTabChange"
        />
        <el-button size="small" type="primary" @click="onTabChange">查询</el-button>
      </div>
    </section>

    <!-- 3. 22px 实底表格卡 -->
    <el-card class="table-card">
      <el-table :data="orders" row-key="id" :row-class-name="tableRowClassName" v-loading="loading">
        <el-table-column label="订单号 / 时间" width="180">
          <template #default="{ row }">
            <button type="button" class="order-link tabular-nums" @click="openDetail(row.id)">
              {{ row.orderNo }}
            </button>
            <div class="tabular-nums cell-muted">{{ formatDateTime(row.createdAt) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="所点菜品与规格" min-width="210">
          <template #default="{ row }">
            <div v-if="(row.items || []).length" class="dish-stack">
              <div v-for="(it, idx) in row.items" :key="idx" class="dish-line">
                <span>{{ it.dishName || it.name }}</span>
                <el-tag v-if="it.specText" size="small" type="warning" effect="plain" style="margin:0 4px;">{{ it.specText }}</el-tag>
                <span class="cell-muted-inline">×{{ it.quantity }}</span>
              </div>
            </div>
            <span v-else class="cell-muted-inline">—</span>
          </template>
        </el-table-column>
        <el-table-column label="顾客与地址" min-width="190">
          <template #default="{ row }">
            <div v-if="row.address?.contact || row.address?.phone" class="cell-buyer">
              {{ maskPersonName(row.address?.contact) }}
              <span class="tabular-nums cell-muted-inline">{{ maskPhoneNumber(row.address?.phone) }}</span>
            </div>
            <div class="cell-addr" :title="row.addressText">{{ row.addressText || '—' }}</div>
            <div v-if="row.remark" class="cell-remark">备注：{{ row.remark }}</div>
          </template>
        </el-table-column>
        <el-table-column label="金额 / 实得" width="126">
          <template #default="{ row }">
            <div class="tabular-nums cell-strong">¥{{ Number(row.payAmount || 0).toFixed(2) }}</div>
            <div class="tabular-nums cell-income">预计 ¥{{ Number(row.merchantIncome || 0).toFixed(2) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="115">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.status)">{{ statusText(row.status) }}</el-tag>
            <div v-if="row.cancelReason" class="cell-cancel" :title="row.cancelReason">
              {{ String(row.cancelReason).slice(0, 14) }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="186" fixed="right" align="right">
          <template #default="{ row }">
            <div class="row-actions">
              <!-- 待接单：保留主操作「接单」+ 「更多 ▾」收拢详情/打印/拒单 -->
              <template v-if="row.status === 'PAID'">
                <el-button size="small" type="primary" :loading="actingId === row.id" :disabled="actingId !== null" @click="accept(row.id)">接单</el-button>
                <el-dropdown trigger="click" @command="(cmd: string) => onRowCommand(cmd, row)">
                  <el-button size="small" plain>更多 ▾</el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item command="detail">订单详情</el-dropdown-item>
                      <el-dropdown-item command="print">打印外卖单据</el-dropdown-item>
                      <el-dropdown-item command="reject" :disabled="actingId !== null" divided>
                        <span style="color: var(--el-color-danger);">拒单并退款</span>
                      </el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </template>
              <!-- 备餐中：出餐 + 更多（详情 / 打印单据） -->
              <template v-else-if="row.status === 'ACCEPTED'">
                <el-button size="small" type="success" :loading="actingId === row.id" :disabled="actingId !== null" @click="ready(row.id)">出餐</el-button>
                <el-dropdown trigger="click" @command="(cmd: string) => onRowCommand(cmd, row)">
                  <el-button size="small" plain>更多 ▾</el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item command="detail">订单详情</el-dropdown-item>
                      <el-dropdown-item command="print">打印外卖单据</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </template>
              <!-- 其余状态：详情 + 打印单据 -->
              <template v-else>
                <el-button size="small" plain @click="openDetail(row.id)">详情</el-button>
                <el-button size="small" type="primary" plain @click="openPrint(row.id)">打印</el-button>
              </template>
            </div>
          </template>
        </el-table-column>
      </el-table>
      <div class="pager-wrap">
        <el-pagination
          layout="total, prev, pager, next"
          :total="total"
          :page-size="10"
          :current-page="page"
          @current-change="onPage"
        />
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { exportCsv, formatDateTime } from '@waimai/shared';
import { apiMerchantOrders, apiAcceptOrder, apiRejectOrder, apiReadyOrder } from '@/api';
import { maskPersonName, maskPhoneNumber } from '@/utils/mask';

const router = useRouter();
const activeStatus = ref('');
const statusTabs = [
  { label: '全部', name: '' },
  { label: '待接单', name: 'PAID' },
  { label: '备餐中', name: 'ACCEPTED' },
  { label: '待取餐', name: 'WAITING_PICKUP' },
  { label: '配送中', name: 'DELIVERING' },
  { label: '已完成', name: 'DELIVERED' },
  { label: '已取消/退款', name: 'CANCELLED,REFUNDED' },
];
function selectStatus(name: string) {
  if (activeStatus.value === name) return;
  activeStatus.value = name;
  onTabChange();
}
function onRowCommand(cmd: string, row: any) {
  if (cmd === 'detail') openDetail(row.id);
  else if (cmd === 'print') openPrint(row.id);
  else if (cmd === 'reject') reject(row.id);
}
const keyword = ref('');
const orders = ref<any[]>([]);
const loading = ref(false);
const exporting = ref(false);
const actingId = ref<number | null>(null);
const total = ref(0);
const page = ref(1);
const freshOrderIds = ref<Set<number>>(new Set());
const freshTimers = new Map<number, number>();
let loadSeq = 0;
let hasLoadedOnce = false;
let unmounted = false;

function tableRowClassName({ row }: { row: any }): string {
  return freshOrderIds.value.has(Number(row?.id)) ? 'order-row--slide-in' : '';
}

function markFreshOrders(ids: number[]) {
  if (!ids.length) return;
  const next = new Set(freshOrderIds.value);
  for (const id of ids) {
    next.add(id);
    const oldTimer = freshTimers.get(id);
    if (oldTimer !== undefined) clearTimeout(oldTimer);
    const tid = window.setTimeout(() => {
      freshTimers.delete(id);
      if (unmounted) return;
      const updated = new Set(freshOrderIds.value);
      updated.delete(id);
      freshOrderIds.value = updated;
    }, 3800);
    freshTimers.set(id, tid);
  }
  freshOrderIds.value = next;
}

function clearFreshTimers() {
  freshTimers.forEach((tid) => clearTimeout(tid));
  freshTimers.clear();
  freshOrderIds.value = new Set();
}

/** 订单状态文案。必须是函数（el-table 插槽里按 statusText(row.status) 调用）。 */
function statusText(s?: string): string {
  return (
    {
      PENDING_PAYMENT: '待支付', PAID: '待接单', ACCEPTED: '备餐中', WAITING_PICKUP: '待取餐',
      DELIVERING: '配送中', DELIVERED: '已送达', CANCELLED: '已取消', REFUNDED: '已退款',
    }[s || ''] || s || ''
  );
}

function statusTagType(s?: string): any {
  return (
    {
      PAID: 'warning',
      ACCEPTED: 'primary',
      WAITING_PICKUP: 'primary',
      DELIVERING: 'primary',
      DELIVERED: 'success',
      CANCELLED: 'info',
      REFUNDED: 'info',
    }[s || ''] || 'info'
  );
}

async function load(opts?: { silent?: boolean; highlightNew?: boolean }) {
  const silent = Boolean(opts?.silent);
  const seq = ++loadSeq;
  if (!silent) loading.value = true;
  const prevIds = new Set(orders.value.map((o) => Number(o?.id)));
  try {
    const data: any = await apiMerchantOrders(activeStatus.value, page.value, 10, keyword.value.trim() || undefined);
    if (unmounted || seq !== loadSeq) return;
    const nextRecords: any[] = data.records || [];
    const newlyArrived =
      silent && opts?.highlightNew && hasLoadedOnce && page.value === 1
        ? nextRecords.map((r) => Number(r?.id)).filter((id) => id > 0 && !prevIds.has(id))
        : [];
    orders.value = nextRecords;
    total.value = data.total || 0;
    hasLoadedOnce = true;
    if (newlyArrived.length) {
      markFreshOrders(newlyArrived);
    }
  } catch (e: any) {
    if (unmounted || seq !== loadSeq) return;
    if (!silent) ElMessage.error(e?.message || '订单加载失败');
  } finally {
    if (!silent && !unmounted && seq === loadSeq) {
      loading.value = false;
    }
  }
}

function openDetail(id: number) {
  router.push(`/orders/${id}`);
}

function openPrint(id: number) {
  router.push({ path: `/orders/${id}`, query: { print: '1' } });
}

function onPage(p: number) {
  page.value = p;
  load();
}

/**
 * 切换状态筛选：必须回到第 1 页。
 * 原来直接 @tab-change="load"，page 沿用上一页 —— 在「已完成」翻到第 3 页再切到
 * 「待接单」，会请求 ?status=PAID&page=3，表格空白但总数和页码还停在原处。
 */
function onTabChange() {
  page.value = 1;
  load();
}

async function onExportCsv() {
  exporting.value = true;
  try {
    const data: any = await apiMerchantOrders(activeStatus.value, 1, 500, keyword.value.trim() || undefined);
    const list = data?.records || [];
    if (!list.length) {
      ElMessage.warning('暂无可导出的订单');
      return;
    }
    const headers = ['订单号', '状态', '收货地址', '商品额', '配送费', '用户实付', '商家预计实得', '备注', '下单时间'];
    const csvRows = list.map((o: any) => [
      o.orderNo || '',
      statusText(o.status),
      o.addressText || '',
      Number(o.dishAmount || 0).toFixed(2),
      Number(o.deliveryFee || 0).toFixed(2),
      Number(o.payAmount || 0).toFixed(2),
      Number(o.merchantIncome || 0).toFixed(2),
      o.remark || '',
      String(o.createdAt || '').replace('T', ' ').slice(0, 19),
    ]);
    exportCsv(`本店订单明细_${new Date().toISOString().slice(0, 10)}.csv`, headers, csvRows);
    ElMessage.success(`已导出 ${list.length} 笔订单`);
  } catch (e: any) {
    ElMessage.error(e?.message || '导出失败');
  } finally {
    exporting.value = false;
  }
}

// 接单/拒单/出餐都可能被服务端拒绝（例如单子已被骑手抢走），
// 不 catch 的话点击后毫无反应，用户会以为按钮坏了
async function accept(id: number) {
  if (actingId.value !== null) return;
  actingId.value = id;
  try {
    await apiAcceptOrder(id);
    ElMessage.success('已接单');
    window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
  } catch (e: any) {
    ElMessage.error(e?.message || '接单失败');
  } finally {
    actingId.value = null;
    load({ silent: true });
  }
}
async function reject(id: number) {
  if (actingId.value !== null) return;
  let reason = '商家拒单';
  try {
    const res: any = await ElMessageBox.prompt('请输入拒单原因（将自动全额退款给顾客）', '确认拒单', {
      confirmButtonText: '确认拒单',
      cancelButtonText: '取消',
      inputValue: '菜品售罄或暂无法出餐',
    });
    if (res?.value && String(res.value).trim()) reason = String(res.value).trim();
  } catch {
    return;
  }
  actingId.value = id;
  try {
    await apiRejectOrder(id, reason);
    ElMessage.success('已拒单并退款');
    window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
  } catch (e: any) {
    ElMessage.error(e?.message || '拒单失败');
  } finally {
    actingId.value = null;
    load({ silent: true });
  }
}
async function ready(id: number) {
  if (actingId.value !== null) return;
  actingId.value = id;
  try {
    await apiReadyOrder(id);
    ElMessage.success('已出餐');
    window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    actingId.value = null;
    load({ silent: true });
  }
}

function onMerchantWs(ev: Event) {
  const detail = (ev as CustomEvent)?.detail;
  if (detail?.type === 'NEW_ORDER') {
    load({ silent: true, highlightNew: true });
  } else if (detail?.type === 'ORDER_STATUS') {
    const nextStatus = detail?.msg?.to || detail?.msg?.status;
    load({ silent: true, highlightNew: nextStatus === 'PAID' });
  }
}

onMounted(() => {
  load();
  window.addEventListener('waimai:merchant-ws', onMerchantWs);
});
onUnmounted(() => {
  unmounted = true;
  clearFreshTimers();
  window.removeEventListener('waimai:merchant-ws', onMerchantWs);
});
</script>

<style scoped>
.orders-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 2px 4px;
}

.head-left {
  display: flex;
  align-items: center;
  gap: 10px;
}

.head-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
}

.head-count {
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--app-accent-soft);
  color: var(--app-accent);
  font-size: 12px;
  font-weight: 600;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.glass-filter-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px;
  border-radius: 20px;
  flex-wrap: wrap;
}

.status-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  overflow-x: auto;
}

.status-pill {
  height: 32px;
  padding: 0 13px;
  border-radius: 999px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--app-text-secondary);
  font-size: 13px;
  font-weight: 500;
  white-space: nowrap;
  cursor: pointer;
  transition: background-color 0.18s ease, color 0.16s ease;
}

.status-pill:hover {
  background: var(--app-bg-subtle);
  color: var(--app-text-primary);
}

.status-pill.active {
  background: var(--app-accent-soft);
  color: var(--app-accent);
  font-weight: 700;
}

.filter-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.table-card :deep(.el-card__body) {
  padding: 16px 18px 18px !important;
}

.order-link {
  padding: 0;
  border: none;
  background: transparent;
  font-weight: 700;
  font-size: 13px;
  color: var(--app-accent);
  cursor: pointer;
  text-align: left;
}

.order-link:hover {
  text-decoration: underline;
}

.cell-strong {
  font-weight: 600;
  font-size: 13px;
  color: var(--app-text-primary);
}

.cell-muted {
  font-size: 11.5px;
  color: var(--app-text-tertiary);
  margin-top: 2px;
}

.cell-muted-inline {
  color: var(--app-text-tertiary);
}

.dish-stack {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.dish-line {
  font-size: 12.5px;
  line-height: 1.4;
  color: var(--app-text-primary);
}

.cell-buyer {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--app-text-primary);
}

.cell-addr {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.cell-remark {
  font-size: 11.5px;
  color: var(--el-color-warning);
  margin-top: 2px;
}

.cell-income {
  font-size: 11.5px;
  color: var(--el-color-success);
}

.cell-cancel {
  font-size: 11px;
  color: var(--el-color-danger);
  margin-top: 3px;
}

.row-actions {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
}

.pager-wrap {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
}
</style>
