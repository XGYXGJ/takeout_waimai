<template>
  <div>
    <el-card>
      <div style="display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;margin-bottom:8px;">
        <el-tabs v-model="activeStatus" @tab-change="onTabChange" style="flex:1;min-width:420px;">
          <el-tab-pane label="全部" name="" />
          <el-tab-pane label="待接单" name="PAID" />
          <el-tab-pane label="备餐中" name="ACCEPTED" />
          <el-tab-pane label="待取餐" name="WAITING_PICKUP" />
          <el-tab-pane label="配送中" name="DELIVERING" />
          <el-tab-pane label="已完成" name="DELIVERED" />
          <el-tab-pane label="已取消/退款" name="CANCELLED,REFUNDED" />
        </el-tabs>
        <div style="display:flex;align-items:center;gap:8px;margin-bottom:10px;">
          <el-input
            v-model="keyword"
            size="small"
            placeholder="搜订单号 / 备注 / 地址"
            clearable
            style="width:190px;"
            @keyup.enter="onTabChange"
            @clear="onTabChange"
          />
          <el-button size="small" type="primary" plain @click="onTabChange">查询</el-button>
          <el-button size="small" plain :loading="loading" @click="load">刷新</el-button>
          <el-button size="small" type="success" plain :loading="exporting" @click="onExportCsv">导出 CSV</el-button>
        </div>
      </div>
      <el-table :data="orders" v-loading="loading">
        <el-table-column label="订单号 / 时间" width="180">
          <template #default="{ row }">
            <div class="tabular-nums" style="font-weight:600;font-size:13px;">{{ row.orderNo }}</div>
            <div class="tabular-nums" style="font-size:11.5px;color:#888;margin-top:2px;">{{ formatDateTime(row.createdAt) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="所点菜品与规格" min-width="210">
          <template #default="{ row }">
            <div v-if="(row.items || []).length" style="display:flex;flex-direction:column;gap:3px;">
              <div v-for="(it, idx) in row.items" :key="idx" style="font-size:12.5px;line-height:1.4;">
                <span>{{ it.dishName || it.name }}</span>
                <el-tag v-if="it.specText" size="small" type="warning" effect="plain" style="margin:0 4px;">{{ it.specText }}</el-tag>
                <span style="color:#888;">×{{ it.quantity }}</span>
              </div>
            </div>
            <span v-else style="color:#999;">—</span>
          </template>
        </el-table-column>
        <el-table-column label="顾客与地址" min-width="190">
          <template #default="{ row }">
            <div v-if="row.address?.contact || row.address?.phone" style="font-size:12.5px;font-weight:500;">
              {{ row.address?.contact || '顾客' }} <span class="tabular-nums" style="color:#666;">{{ row.address?.phone || '' }}</span>
            </div>
            <div style="font-size:12px;color:#666;" :title="row.addressText">{{ row.addressText || '—' }}</div>
            <div v-if="row.remark" style="font-size:11.5px;color:#e67e22;margin-top:2px;">备注：{{ row.remark }}</div>
          </template>
        </el-table-column>
        <el-table-column label="金额 / 实得" width="120">
          <template #default="{ row }">
            <div class="tabular-nums" style="font-weight: 600">¥{{ Number(row.payAmount || 0).toFixed(2) }}</div>
            <div class="tabular-nums" style="font-size:11.5px;color:#28a745;">预计 ¥{{ Number(row.merchantIncome || 0).toFixed(2) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.status)">{{ statusText(row.status) }}</el-tag>
            <div v-if="row.cancelReason" style="font-size:11px;color:#d93025;margin-top:3px;" :title="row.cancelReason">
              {{ String(row.cancelReason).slice(0, 14) }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="210" fixed="right">
          <template #default="{ row }">
            <el-button size="small" link type="primary" @click="openDetail(row.id)">详情</el-button>
            <el-button v-if="row.status === 'PAID'" size="small" type="primary" :loading="actingId === row.id" :disabled="actingId !== null" @click="accept(row.id)">接单</el-button>
            <el-button v-if="row.status === 'PAID'" size="small" type="danger" :loading="actingId === row.id" :disabled="actingId !== null" @click="reject(row.id)">拒单</el-button>
            <el-button v-if="row.status === 'ACCEPTED'" size="small" type="success" :loading="actingId === row.id" :disabled="actingId !== null" @click="ready(row.id)">出餐</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination
        style="margin-top: 16px"
        layout="total, prev, pager, next"
        :total="total"
        :page-size="10"
        :current-page="page"
        @current-change="onPage"
      />
    </el-card>

    <!-- 商户订单详情抽屉（完整菜品规格、顾客与骑手联系、费用分账与状态时间轴） -->
    <el-drawer v-model="detailVisible" :title="detailOrder.orderNo ? `订单详情 · ${detailOrder.orderNo}` : '订单详情'" size="560px">
      <div v-loading="detailLoading" style="display:flex;flex-direction:column;gap:16px;">
        <el-descriptions :column="2" border size="small" v-if="detailOrder.id">
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="statusTagType(detailOrder.status)">{{ statusText(detailOrder.status) }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="下单时间">{{ formatDateTime(detailOrder.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="收货人">{{ detailOrder.address?.contact || '—' }}</el-descriptions-item>
          <el-descriptions-item label="联系电话">{{ detailOrder.address?.phone || '—' }}</el-descriptions-item>
          <el-descriptions-item label="配送地址" :span="2">{{ detailOrder.address?.detail || detailOrder.addressText || '—' }}</el-descriptions-item>
          <el-descriptions-item label="配送骑手" :span="2">
            {{ detailOrder.rider ? `${detailOrder.rider.realName || '骑手'}（${detailOrder.rider.phone || '暂无电话'}）` : '暂未分配骑手' }}
          </el-descriptions-item>
          <el-descriptions-item label="顾客备注" :span="2">{{ detailOrder.remark || '无' }}</el-descriptions-item>
          <el-descriptions-item v-if="detailOrder.cancelReason" label="取消/退款原因" :span="2">
            <span style="color:#d93025;">{{ detailOrder.cancelReason }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <el-table :data="detailOrder.items || []" size="small" border>
          <el-table-column prop="dishName" label="菜品" min-width="130" />
          <el-table-column label="规格" min-width="100">
            <template #default="{ row }">
              <el-tag v-if="row.specText" size="small" type="warning" effect="plain">{{ row.specText }}</el-tag>
              <span v-else style="color:#999;">标准</span>
            </template>
          </el-table-column>
          <el-table-column prop="quantity" label="数量" width="65" />
          <el-table-column label="小计" width="90" align="right">
            <template #default="{ row }">¥{{ (Number(row.price || 0) * Number(row.quantity || 1)).toFixed(2) }}</template>
          </el-table-column>
        </el-table>

        <el-descriptions :column="2" border size="small" v-if="detailOrder.id">
          <el-descriptions-item label="商品金额">¥{{ Number(detailOrder.dishAmount || 0).toFixed(2) }}</el-descriptions-item>
          <el-descriptions-item label="打包/配送">¥{{ (Number(detailOrder.packageFee || 0) + Number(detailOrder.deliveryFee || 0)).toFixed(2) }}</el-descriptions-item>
          <el-descriptions-item label="优惠抵扣">-¥{{ Number(detailOrder.discountAmount || 0).toFixed(2) }}</el-descriptions-item>
          <el-descriptions-item label="顾客实付"><b>¥{{ Number(detailOrder.payAmount || 0).toFixed(2) }}</b></el-descriptions-item>
          <el-descriptions-item label="预计商家实得" :span="2">
            <b style="color:#28a745;">¥{{ Number(detailOrder.merchantIncome || 0).toFixed(2) }}</b>
          </el-descriptions-item>
        </el-descriptions>

        <div v-if="(detailOrder.statusLogs || []).length">
          <div style="font-size:13px;font-weight:600;margin-bottom:8px;">状态流转时间轴</div>
          <el-timeline>
            <el-timeline-item v-for="l in detailOrder.statusLogs" :key="l.id" :timestamp="formatDateTime(l.createdAt)">
              {{ l.fromStatus ? `${statusText(l.fromStatus)} → ` : '' }}<b>{{ statusText(l.toStatus) }}</b>
            </el-timeline-item>
          </el-timeline>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { exportCsv, formatDateTime } from '@waimai/shared';
import { apiMerchantOrders, apiOrderDetail, apiAcceptOrder, apiRejectOrder, apiReadyOrder } from '@/api';

const activeStatus = ref('');
const keyword = ref('');
const orders = ref<any[]>([]);
const loading = ref(false);
const exporting = ref(false);
const actingId = ref<number | null>(null);
const total = ref(0);
const page = ref(1);
const detailVisible = ref(false);
const detailLoading = ref(false);
const detailOrder = ref<any>({});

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

async function load() {
  loading.value = true;
  try {
    const data: any = await apiMerchantOrders(activeStatus.value, page.value, 10, keyword.value.trim() || undefined);
    orders.value = data.records || [];
    total.value = data.total || 0;
  } catch (e: any) {
    ElMessage.error(e?.message || '订单加载失败');
  } finally {
    loading.value = false;
  }
}

async function openDetail(id: number) {
  detailVisible.value = true;
  detailLoading.value = true;
  detailOrder.value = {};
  try {
    detailOrder.value = (await apiOrderDetail(id)) || {};
  } catch (e: any) {
    ElMessage.error(e?.message || '加载订单详情失败');
  } finally {
    detailLoading.value = false;
  }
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
    load();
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
    load();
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
    load();
  }
}

function onMerchantWs(ev: Event) {
  const detail = (ev as CustomEvent)?.detail;
  if (detail?.type === 'NEW_ORDER' || detail?.type === 'ORDER_STATUS') {
    load();
  }
}

onMounted(() => {
  load();
  window.addEventListener('waimai:merchant-ws', onMerchantWs);
});
onUnmounted(() => {
  window.removeEventListener('waimai:merchant-ws', onMerchantWs);
});
</script>
