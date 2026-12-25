<template>
  <div class="dashboard-page">
    <div class="kpi-grid">
      <div class="kpi-card" v-for="card in cards" :key="card.label">
        <div class="kpi-top">
          <span class="kpi-label">{{ card.label }}</span>
          <span class="kpi-icon" :style="{ background: card.bg, color: card.color }">
            <el-icon :size="16"><component :is="card.icon" /></el-icon>
          </span>
        </div>
        <div class="kpi-value tabular-nums" :style="{ color: card.highlight ? card.color : undefined }">
          {{ card.value }}
        </div>
      </div>
    </div>

    <el-card class="orders-card">
      <template #header>
        <div class="card-hd">
          <div style="display:flex;align-items:center;gap:10px;">
            <span>今日待处理订单</span>
            <el-tag v-if="pendingOrders.length" type="warning" size="small">
              {{ pendingOrders.length }} 笔待处理
            </el-tag>
            <el-tag v-else type="info" size="small">全部已处理</el-tag>
          </div>
          <div style="display:flex;gap:8px;">
            <el-button size="small" plain :loading="loadingOrders" @click="loadOrders()">刷新</el-button>
            <el-button size="small" type="primary" link @click="$router.push('/orders')">查看全部订单 →</el-button>
          </div>
        </div>
      </template>
      <el-table :data="pendingOrders" row-key="id" :row-class-name="tableRowClassName" v-loading="loadingOrders" empty-text="暂无待处理订单">
        <el-table-column label="订单号" width="172">
          <template #default="{ row }">
            <button type="button" class="dash-order-link tabular-nums" @click="$router.push(`/orders/${row.id}`)">
              {{ row.orderNo }}
            </button>
          </template>
        </el-table-column>
        <el-table-column label="所点菜品与规格" min-width="200">
          <template #default="{ row }">
            <div v-if="(row.items || []).length" style="display:flex;flex-direction:column;gap:2px;">
              <div v-for="(it, idx) in row.items" :key="idx" style="font-size:12.5px;">
                {{ it.dishName || it.name }}
                <el-tag v-if="it.specText" size="small" type="warning" effect="plain" style="margin:0 4px;">{{ it.specText }}</el-tag>
                <span style="color:#888;">×{{ it.quantity }}</span>
              </div>
            </div>
            <span v-else style="color:#999;">—</span>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" width="130" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.remark" style="color:#e67e22;">{{ row.remark }}</span>
            <span v-else style="color:#bbb;">无</span>
          </template>
        </el-table-column>
        <el-table-column prop="addressText" label="配送地址" min-width="160" show-overflow-tooltip />
        <el-table-column label="实付金额" width="100">
          <template #default="{ row }">
            <span class="amount-text tabular-nums">¥{{ Number(row.payAmount || 0).toFixed(2) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="95">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.status)">{{ statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" align="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 'PAID'" size="small" type="primary" :loading="actingId === row.id" :disabled="actingId !== null" @click="accept(row.id)">接单</el-button>
            <el-button v-if="row.status === 'PAID'" size="small" type="danger" plain :loading="actingId === row.id" :disabled="actingId !== null" @click="reject(row.id)">拒单</el-button>
            <el-button v-if="row.status === 'ACCEPTED'" size="small" type="success" :loading="actingId === row.id" :disabled="actingId !== null" @click="ready(row.id)">出餐</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { apiDashboard, apiMerchantOrders, apiAcceptOrder, apiRejectOrder, apiReadyOrder } from '@/api';

const cards = ref([
  { label: '今日营业额', value: '¥0.00', icon: 'Money', color: '#ff6a00', bg: 'rgba(255, 106, 0, 0.1)', highlight: true },
  { label: '今日订单量', value: '0', icon: 'List', color: '#007aff', bg: 'rgba(0, 122, 255, 0.1)', highlight: false },
  { label: '热销菜品', value: '-', icon: 'Food', color: '#24b45a', bg: 'rgba(36, 180, 90, 0.1)', highlight: false },
  { label: '店铺评分', value: '-', icon: 'Star', color: '#ff9500', bg: 'rgba(255, 149, 0, 0.12)', highlight: false },
]);
const pendingOrders = ref<any[]>([]);
const loadingOrders = ref(false);
const actingId = ref<number | null>(null);
const freshOrderIds = ref<Set<number>>(new Set());
const freshTimers = new Map<number, number>();
let ordersSeq = 0;
let hasLoadedOrdersOnce = false;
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

/** 订单状态文案。必须是函数（模板插槽里按 statusText(row.status) 调用）。 */
function statusText(s?: string): string {
  return (
    {
      PENDING_PAYMENT: '待支付',
      PAID: '待接单',
      ACCEPTED: '备餐中',
      WAITING_PICKUP: '待取餐',
      DELIVERING: '配送中',
      DELIVERED: '已送达',
      CANCELLED: '已取消',
      REFUNDED: '已退款',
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

async function loadDashboard() {
  try {
    const data: any = await apiDashboard();
    // 后端字段名是 todayGmv / todayOrders，原来这里读 todayAmount，条件永远不成立，
    // 「今日营业额」卡一直是 ¥0。
    if (data.todayGmv !== undefined) cards.value[0].value = `¥${Number(data.todayGmv).toFixed(2)}`;
    if (data.todayOrders !== undefined) cards.value[1].value = String(data.todayOrders);
    // 热销菜品：后端返回 [{dishName, count}]，取第一名；没有就保持 '-'
    const hot = Array.isArray(data.hotDishes) ? data.hotDishes[0] : null;
    cards.value[2].value = hot ? `${hot.dishName} (${hot.count})` : '-';
    if (data.rating !== undefined && data.rating !== null) {
      cards.value[3].value = Number(data.rating).toFixed(1);
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '工作台数据加载失败');
  }
}

async function loadOrders(opts?: { silent?: boolean; highlightNew?: boolean }) {
  const silent = Boolean(opts?.silent);
  const seq = ++ordersSeq;
  if (!silent) loadingOrders.value = true;
  const prevIds = new Set(pendingOrders.value.map((o) => Number(o?.id)));
  try {
    // 直接按 PAID,ACCEPTED 状态拉取待处理订单（最多 50 笔），彻底避免被最近 10 笔已完成订单截断漏单
    const data: any = await apiMerchantOrders('PAID,ACCEPTED', 1, 50);
    if (unmounted || seq !== ordersSeq) return;
    const nextRecords: any[] = data?.records || [];
    const newlyArrived =
      silent && opts?.highlightNew && hasLoadedOrdersOnce
        ? nextRecords.map((r) => Number(r?.id)).filter((id) => id > 0 && !prevIds.has(id))
        : [];
    pendingOrders.value = nextRecords;
    hasLoadedOrdersOnce = true;
    if (newlyArrived.length) {
      markFreshOrders(newlyArrived);
    }
  } catch (e: any) {
    if (unmounted || seq !== ordersSeq) return;
    if (!silent) ElMessage.error(e?.message || '待处理订单加载失败');
  } finally {
    if (!silent && !unmounted && seq === ordersSeq) {
      loadingOrders.value = false;
    }
  }
}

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
    loadOrders({ silent: true });
    loadDashboard();
  }
}

async function reject(id: number) {
  if (actingId.value !== null) return;
  let reason = '商家拒单';
  try {
    const res: any = await ElMessageBox.prompt('请输入拒单原因（确认后将自动全额退款给顾客）', '确认拒单', {
      confirmButtonText: '确认拒单并退款',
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
    loadOrders({ silent: true });
    loadDashboard();
  }
}

async function ready(id: number) {
  if (actingId.value !== null) return;
  actingId.value = id;
  try {
    await apiReadyOrder(id);
    ElMessage.success('已出餐，等待骑手取餐');
    window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    actingId.value = null;
    loadOrders({ silent: true });
  }
}

function onMerchantWs(ev: Event) {
  const detail = (ev as CustomEvent)?.detail;
  if (detail?.type === 'NEW_ORDER') {
    loadOrders({ silent: true, highlightNew: true });
    loadDashboard();
  } else if (detail?.type === 'ORDER_STATUS') {
    const nextStatus = detail?.msg?.to || detail?.msg?.status;
    loadOrders({ silent: true, highlightNew: nextStatus === 'PAID' });
    loadDashboard();
  }
}

onMounted(() => {
  loadDashboard();
  loadOrders();
  // 复用 App.vue 唯一全局 WS，通过事件同步刷新，彻底避免双重弹窗
  window.addEventListener('waimai:merchant-ws', onMerchantWs);
});
onUnmounted(() => {
  unmounted = true;
  clearFreshTimers();
  window.removeEventListener('waimai:merchant-ws', onMerchantWs);
});
</script>

<style scoped>
.dashboard-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

@media (max-width: 1024px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.kpi-card {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  padding: 18px 20px;
  box-shadow: var(--app-shadow-card);
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}

.kpi-card:hover {
  transform: translateY(-1px);
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.045);
}

.dash-order-link {
  padding: 0;
  border: none;
  background: transparent;
  font-weight: 700;
  font-size: 13px;
  color: var(--app-accent);
  cursor: pointer;
  text-align: left;
}

.dash-order-link:hover {
  text-decoration: underline;
}

.kpi-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.kpi-label {
  color: var(--app-text-secondary);
  font-size: 13px;
  font-weight: 500;
}

.kpi-icon {
  width: 32px;
  height: 32px;
  border-radius: 9px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.kpi-value {
  font-size: 26px;
  font-weight: 700;
  color: var(--app-text-primary);
  margin-top: 12px;
  letter-spacing: -0.02em;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.card-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.amount-text {
  font-weight: 600;
  color: var(--app-text-primary);
}
</style>
