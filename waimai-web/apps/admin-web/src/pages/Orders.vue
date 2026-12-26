<template>
  <div class="orders-page">
    <!-- 1. 页头 -->
    <header class="page-head">
      <div class="head-left">
        <h2 class="head-title">全平台订单</h2>
        <span class="head-count tabular-nums">{{ total }} 笔 · {{ groups.length }} 家商户</span>
      </div>
      <div class="head-actions">
        <el-radio-group v-model="viewMode" size="small" @change="onViewModeChange">
          <el-radio-button value="merchant">按商户分组</el-radio-button>
          <el-radio-button value="flat">全部流水</el-radio-button>
        </el-radio-group>
        <el-button size="small" type="success" plain :loading="exporting" @click="onExportCsv">导出 CSV</el-button>
      </div>
    </header>

    <!-- 2. 单行液态玻璃筛选条 -->
    <section class="glass-filter-bar liquid-glass">
      <div class="filter-row">
        <el-input
          v-model="keyword"
          size="small"
          placeholder="搜订单号 / 商户 / 店铺地址 / 点单人"
          clearable
          style="width: 250px"
          @keyup.enter="onSearch"
          @clear="onSearch"
        />

        <el-select
          v-model="merchantId"
          size="small"
          placeholder="全部商户"
          clearable
          filterable
          style="width: 170px"
          @change="onSearch"
        >
          <el-option
            v-for="m in merchantOptions"
            :key="m.id"
            :label="m.shopName"
            :value="m.id"
          />
        </el-select>

        <el-select
          v-model="status"
          size="small"
          placeholder="全部状态"
          clearable
          style="width: 120px"
          @change="onSearch"
        >
          <el-option v-for="(v, k) in statusMap" :key="k" :label="v" :value="k" />
        </el-select>

        <el-date-picker
          v-model="dateRange"
          size="small"
          type="daterange"
          value-format="YYYY-MM-DD"
          range-separator="至"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          style="width: 220px"
          @change="onSearch"
        />

        <div class="filter-btns">
          <el-button size="small" type="primary" @click="onSearch">查询</el-button>
          <el-button size="small" plain @click="resetFilters">重置</el-button>
        </div>
      </div>
    </section>

    <!-- 视图一：按商户分组（默认） -->
    <div v-if="viewMode === 'merchant'" v-loading="loading" class="group-list">
      <div
        v-for="g in groups"
        :key="g.merchantId || g.shopName"
        class="merchant-group-card"
      >
        <div class="group-head" @click="toggleCollapse(g.merchantId)">
          <div class="gh-left">
            <span class="shop-badge" :style="logoStyle(g.logo)">
              <template v-if="!g.logo">{{ (g.shopName || '店')[0] }}</template>
            </span>
            <div>
              <div class="gh-title-row">
                <span class="gh-name">{{ g.shopName }}</span>
                <el-tag size="small" type="info">{{ g.orderCount }} 笔订单</el-tag>
                <el-tag v-if="g.activeCount > 0" size="small" type="warning">
                  {{ g.activeCount }} 笔进行中
                </el-tag>
              </div>
              <div class="gh-sub tabular-nums">
                有效成交 ¥{{ money(g.validGmv) }} · 最近下单 {{ fmtTime(g.latestOrderAt) }}
                <span v-if="g.address" class="gh-addr" :title="g.address"> · 📍 {{ g.address }}</span>
              </div>
            </div>
          </div>

          <div class="gh-right">
            <el-button
              v-if="g.merchantId && merchantId !== g.merchantId"
              size="small"
              plain
              @click.stop="focusMerchant(g.merchantId)"
            >
              只看本店
            </el-button>
            <el-icon class="collapse-icon" :class="{ folded: isCollapsed(g.merchantId) }">
              <ArrowDown />
            </el-icon>
          </div>
        </div>

        <div v-show="!isCollapsed(g.merchantId)" class="group-body">
          <el-table
            :data="g.orders"
            size="small"
            row-class-name="clickable-row"
            @row-click="openDetail"
          >
            <el-table-column label="下单时间" width="142">
              <template #default="{ row }">
                <span class="time-text tabular-nums">{{ fmtTime(row.createdAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="点单人" width="160">
              <template #default="{ row }">
                <div class="buyer-cell">
                  <span class="buyer-name">{{ row.userNickname }}</span>
                  <span v-if="row.userPhone" class="buyer-phone tabular-nums">{{ row.userPhone }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column prop="itemsSummary" label="所点菜品" min-width="200" show-overflow-tooltip />
            <el-table-column prop="orderNo" label="订单号" width="185" show-overflow-tooltip />
            <el-table-column label="实付金额" width="105">
              <template #default="{ row }">
                <span class="amt-text tabular-nums">¥{{ money(row.payAmount) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="96">
              <template #default="{ row }">
                <el-tag size="small" :type="statusTag(row.status)">
                  {{ statusMap[row.status] || row.status }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="140" align="right">
              <template #default="{ row }">
                <el-button size="small" plain @click.stop="openDetail(row)">详情</el-button>
                <el-button
                  v-if="canRefund(row.status)"
                  size="small"
                  type="danger"
                  :loading="refundingId === row.id"
                  @click.stop="refund(row)"
                >
                  退款
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </div>

      <el-card v-if="!loading && !groups.length">
        <el-empty description="当前筛选条件下暂无订单" />
      </el-card>
    </div>

    <!-- 视图二：全部流水 -->
    <el-card v-else v-loading="loading">
      <el-table
        :data="records"
        row-class-name="clickable-row"
        @row-click="openDetail"
        empty-text="当前筛选条件下暂无订单"
      >
        <el-table-column label="所属商户与店铺地址" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="shop-cell">
              <span class="shop-link">{{ row.shopName }}</span>
              <span v-if="row.merchantAddress" class="shop-addr" :title="row.merchantAddress">
                📍 {{ row.merchantAddress }}
              </span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="点单人" width="128" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="buyer-cell">
              <span class="buyer-name">{{ row.userNickname }}</span>
              <span v-if="row.userPhone" class="buyer-phone tabular-nums">{{ row.userPhone }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="下单时间" width="128">
          <template #default="{ row }">
            <span class="time-text tabular-nums">{{ fmtTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="itemsSummary" label="所点菜品" min-width="150" show-overflow-tooltip />
        <el-table-column prop="orderNo" label="订单号" width="148" show-overflow-tooltip />
        <el-table-column label="实付" width="88" align="right">
          <template #default="{ row }">
            <span class="amt-text tabular-nums">¥{{ money(row.payAmount) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="86">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTag(row.status)">
              {{ statusMap[row.status] || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="148" align="right" fixed="right">
          <template #default="{ row }">
            <div class="row-actions" @click.stop>
              <el-button size="small" plain @click="openDetail(row)">详情</el-button>
              <el-dropdown
                v-if="canRefund(row.status) || (row.merchantId && merchantId !== row.merchantId)"
                trigger="click"
                @command="(cmd: string) => onFlatRowCommand(cmd, row)"
              >
                <el-button size="small" plain>更多 ▾</el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item v-if="row.merchantId && merchantId !== row.merchantId" command="focus">
                      只看该商户
                    </el-dropdown-item>
                    <el-dropdown-item
                      v-if="canRefund(row.status)"
                      command="refund"
                      :disabled="refundingId !== null"
                      :divided="!!(row.merchantId && merchantId !== row.merchantId)"
                    >
                      <span style="color: var(--el-color-danger);">强制退款</span>
                    </el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 分页 -->
    <div v-if="total > pageSize" class="pager-wrap">
      <el-pagination
        layout="total, prev, pager, next"
        :total="total"
        :page-size="pageSize"
        :current-page="page"
        @current-change="onPage"
      />
    </div>

    <!-- 订单详情抽屉 -->
    <el-drawer
      v-model="drawerVisible"
      :title="detail.order ? `订单详情 · ${detail.order.orderNo}` : '订单详情'"
      size="740px"
    >
      <div v-loading="detailLoading" class="drawer-body">
        <template v-if="detail.order">
          <!-- 状态头卡 -->
          <div class="detail-head-card">
            <div>
              <div class="dh-row">
                <el-tag :type="statusTag(detail.order.status)" size="default">
                  {{ statusMap[detail.order.status] || detail.order.status }}
                </el-tag>
                <span class="dh-order-no tabular-nums">{{ detail.order.orderNo }}</span>
              </div>
              <div class="dh-meta tabular-nums">
                下单时间：{{ fmtTime(detail.order.createdAt) }}
                <template v-if="detail.order.payTime"> · 支付：{{ fmtTime(detail.order.payTime) }}</template>
                <template v-if="detail.order.deliveredTime"> · 送达：{{ fmtTime(detail.order.deliveredTime) }}</template>
              </div>
              <div v-if="detail.order.cancelReason" class="dh-cancel">
                取消原因：{{ detail.order.cancelReason }}
              </div>
            </div>
            <el-button
              v-if="canRefund(detail.order.status)"
              type="danger"
              size="small"
              :loading="refundingId === detail.order.id"
              @click="refund(detail.order)"
            >
              强制退款
            </el-button>
          </div>

          <!-- 商户 / 点单人 / 骑手三方卡片 -->
          <div class="party-grid">
            <div class="party-card">
              <div class="pc-label">所属商户</div>
              <div class="pc-title">{{ detail.merchant?.shopName || '—' }}</div>
              <div class="pc-sub">{{ detail.merchant?.phone || '—' }}</div>
              <div class="pc-sub">{{ detail.merchant?.address || '' }}</div>
            </div>
            <div class="party-card">
              <div class="pc-label">点单人与收货</div>
              <div class="pc-title">
                {{ detail.user?.nickname || '—' }}
                <small v-if="detail.user?.phone">{{ detail.user.phone }}</small>
              </div>
              <div class="pc-sub">
                收货：{{ detail.address?.contact || '' }} {{ detail.address?.phone || '' }}
              </div>
              <div class="pc-sub">{{ detail.address?.detail || '—' }}</div>
              <div v-if="detail.order.remark" class="pc-remark">备注：{{ detail.order.remark }}</div>
            </div>
            <div class="party-card">
              <div class="pc-label">配送骑手</div>
              <template v-if="detail.rider">
                <div class="pc-title">{{ detail.rider.realName }}</div>
                <div class="pc-sub">{{ detail.rider.phone }}</div>
              </template>
              <div v-else class="pc-sub">暂未分配骑手</div>
              <div v-if="detail.order.distanceKm != null" class="pc-sub tabular-nums">
                配送距离：{{ Number(detail.order.distanceKm).toFixed(2) }} km
              </div>
            </div>
          </div>

          <!-- 菜品明细 -->
          <div class="drawer-section">
            <div class="sec-title">所点菜品明细</div>
            <el-table :data="detail.items || []" size="small">
              <el-table-column prop="dishName" label="菜品名称" min-width="150" />
              <el-table-column label="规格" min-width="120">
                <template #default="{ row }">
                  <el-tag v-if="row.specText" size="small" type="warning" effect="plain">{{ row.specText }}</el-tag>
                  <span v-else style="color: #999">标准</span>
                </template>
              </el-table-column>
              <el-table-column label="单价" width="95">
                <template #default="{ row }">
                  <span class="tabular-nums">¥{{ money(row.price) }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="quantity" label="数量" width="75" />
              <el-table-column label="小计" width="105" align="right">
                <template #default="{ row }">
                  <span class="tabular-nums" style="font-weight: 600">
                    ¥{{ money(Number(row.price || 0) * Number(row.quantity || 0)) }}
                  </span>
                </template>
              </el-table-column>
            </el-table>
          </div>

          <!-- 费用与三方分账 -->
          <div class="drawer-section">
            <div class="sec-title">费用明细与三方分账</div>
            <div class="fee-grid tabular-nums">
              <div class="fee-item"><span>商品总额</span><b>¥{{ money(detail.order.dishAmount) }}</b></div>
              <div class="fee-item"><span>配送费</span><b>¥{{ money(detail.order.deliveryFee) }}</b></div>
              <div class="fee-item"><span>打包费</span><b>¥{{ money(detail.order.packageFee) }}</b></div>
              <div class="fee-item"><span>优惠抵扣</span><b style="color: #28a745">-¥{{ money(detail.order.discountAmount) }}</b></div>
              <div class="fee-item fee-total"><span>用户实付</span><b style="color: #007aff">¥{{ money(detail.order.payAmount) }}</b></div>
              <div class="fee-item"><span>商家实收</span><b>¥{{ money(detail.order.merchantIncome) }}</b></div>
              <div class="fee-item"><span>骑手收入</span><b>¥{{ money(detail.order.riderIncome) }}</b></div>
              <div class="fee-item"><span>平台抽成</span><b style="color: #ff3b30">¥{{ money(detail.order.platformIncome) }}</b></div>
            </div>
          </div>

          <!-- 状态流转日志 -->
          <div class="drawer-section" v-if="(detail.logs || []).length">
            <div class="sec-title">状态流转时间轴</div>
            <el-timeline>
              <el-timeline-item
                v-for="l in detail.logs"
                :key="l.id"
                :timestamp="fmtTime(l.createdAt)"
                type="primary"
                hollow
              >
                <span class="log-text">
                  {{ l.fromStatus ? `${statusMap[l.fromStatus] || l.fromStatus} → ` : '' }}
                  <b>{{ statusMap[l.toStatus] || l.toStatus }}</b>
                </span>
                <span v-if="l.operator" class="log-op">（操作人：{{ l.operator }}）</span>
              </el-timeline-item>
            </el-timeline>
          </div>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ArrowDown } from '@element-plus/icons-vue';
import { exportCsv } from '@waimai/shared';
import { apiOrders, apiOrderDetail, apiRefund } from '@/api';

const viewMode = ref<'merchant' | 'flat'>('merchant');
const keyword = ref('');
const merchantId = ref<number | undefined>(undefined);
const status = ref('');
const dateRange = ref<string[] | null>(null);
const page = ref(1);
const pageSize = computed(() => (viewMode.value === 'merchant' ? 40 : 15));

const loading = ref(false);
const exporting = ref(false);
const refundingId = ref<number | null>(null);
const total = ref(0);
const records = ref<any[]>([]);
const groups = ref<any[]>([]);
const merchantOptions = ref<any[]>([]);
const collapsedSet = ref<Set<number>>(new Set());

const drawerVisible = ref(false);
const detailLoading = ref(false);
const detail = ref<any>({});

const statusMap: Record<string, string> = {
  PENDING_PAYMENT: '待支付',
  PAID: '待接单',
  ACCEPTED: '备餐中',
  WAITING_PICKUP: '待取餐',
  DELIVERING: '配送中',
  DELIVERED: '已送达',
  CANCELLED: '已取消',
  REFUNDED: '已退款',
};

function statusTag(s?: string): any {
  return (
    {
      PENDING_PAYMENT: 'info',
      PAID: 'warning',
      ACCEPTED: 'primary',
      WAITING_PICKUP: 'primary',
      DELIVERING: 'primary',
      DELIVERED: 'success',
      CANCELLED: 'info',
      REFUNDED: 'danger',
    }[s || ''] || 'info'
  );
}

function canRefund(s?: string) {
  return !!s && !['PENDING_PAYMENT', 'DELIVERED', 'REFUNDED', 'CANCELLED'].includes(s);
}

function onFlatRowCommand(cmd: string, row: any) {
  if (cmd === 'focus' && row?.merchantId) focusMerchant(row.merchantId);
  else if (cmd === 'refund') refund(row);
}

function logoStyle(url?: string) {
  if (!url) return {};
  return { backgroundImage: `url(${url})`, backgroundSize: 'cover', backgroundPosition: 'center' };
}

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

function fmtTime(t?: string) {
  if (!t) return '—';
  return String(t).replace('T', ' ').slice(0, 16);
}

function isCollapsed(mid: number) {
  return collapsedSet.value.has(mid ?? -1);
}

function toggleCollapse(mid: number) {
  const key = mid ?? -1;
  const next = new Set(collapsedSet.value);
  if (next.has(key)) next.delete(key);
  else next.add(key);
  collapsedSet.value = next;
}

function focusMerchant(mid: number) {
  merchantId.value = mid;
  page.value = 1;
  load();
}

function onViewModeChange() {
  page.value = 1;
  load();
}

function onSearch() {
  page.value = 1;
  load();
}

function resetFilters() {
  keyword.value = '';
  merchantId.value = undefined;
  status.value = '';
  dateRange.value = null;
  page.value = 1;
  load();
}

async function onExportCsv() {
  exporting.value = true;
  try {
    const res: any = await apiOrders({
      status: status.value || undefined,
      merchantId: merchantId.value,
      keyword: keyword.value.trim() || undefined,
      startDate: dateRange.value?.[0],
      endDate: dateRange.value?.[1],
      page: 1,
      size: 1000,
    });
    const list = res?.records || [];
    if (!list.length) {
      ElMessage.warning('当前筛选条件下没有可导出的订单');
      return;
    }
    const headers = ['订单号', '状态', '商户', '店铺地址', '顾客', '收货地址', '菜品金额', '配送费', '优惠金额', '用户实付', '商家实得', '骑手实得', '平台抽成', '下单时间'];
    const data = list.map((o: any) => [
      o.orderNo,
      statusMap[o.status] || o.status,
      o.merchantName || o.shopName || `#${o.merchantId}`,
      o.merchantAddress || '',
      o.userNickname || o.userName || o.customerName || `#${o.userId}`,
      o.addressText || '',
      money(o.dishAmount),
      money(o.deliveryFee),
      money(o.discountAmount),
      money(o.payAmount),
      money(o.merchantIncome),
      money(o.riderIncome),
      money(o.platformIncome),
      fmtTime(o.createdAt),
    ]);
    exportCsv(`平台订单报表_${new Date().toISOString().slice(0, 10)}.csv`, headers, data);
    ElMessage.success(`已导出 ${list.length} 笔订单`);
  } catch (e: any) {
    ElMessage.error(e?.message || '导出失败');
  } finally {
    exporting.value = false;
  }
}

function onPage(p: number) {
  page.value = p;
  load();
}

let loadSeq = 0;

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const data: any = await apiOrders({
      keyword: keyword.value.trim() || undefined,
      status: status.value || undefined,
      merchantId: merchantId.value || undefined,
      startDate: dateRange.value?.[0] || undefined,
      endDate: dateRange.value?.[1] || undefined,
      page: page.value,
      size: pageSize.value,
    });
    if (seq !== loadSeq) return;
    records.value = data?.records || [];
    groups.value = data?.groups || [];
    total.value = Number(data?.total || 0);
    if (Array.isArray(data?.merchantOptions)) {
      merchantOptions.value = data.merchantOptions;
    }
  } catch (e: any) {
    if (seq === loadSeq) ElMessage.error(e?.message || '订单列表加载失败');
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

let detailReqId = 0;

async function openDetail(row: any) {
  const reqId = ++detailReqId;
  drawerVisible.value = true;
  detailLoading.value = true;
  try {
    const res = (await apiOrderDetail(row.id)) || {};
    if (reqId !== detailReqId) return;
    detail.value = res;
  } catch (e: any) {
    if (reqId !== detailReqId) return;
    ElMessage.error(e?.message || '订单详情加载失败');
  } finally {
    if (reqId === detailReqId) detailLoading.value = false;
  }
}

async function refund(row: any) {
  if (refundingId.value !== null) return;
  const amtText = row.payAmount != null ? `，实付金额 ¥${money(row.payAmount)}` : '';
  try {
    await ElMessageBox.confirm(
      `确认对订单 ${row.orderNo || row.id}${amtText} 执行平台强制退款吗？退款后金额将原路退回用户且操作不可撤销。`,
      '强制退款确认',
      { type: 'warning', confirmButtonText: '确认退款', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  refundingId.value = row.id;
  try {
    await apiRefund(row.id);
    ElMessage.success('已退款');
    load();
    if (drawerVisible.value && detail.value?.order?.id === row.id) {
      openDetail(row);
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '退款失败');
  } finally {
    refundingId.value = null;
  }
}

onMounted(load);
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
  flex-wrap: wrap;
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
  gap: 10px;
}

.glass-filter-bar {
  padding: 10px 14px;
  border-radius: 20px;
}

.filter-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.filter-btns {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: auto;
}

.row-actions {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
}

.group-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.merchant-group-card {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-card);
  overflow: hidden;
}

.group-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 18px;
  background: var(--app-bg-subtle);
  border-bottom: 1px solid var(--app-separator);
  cursor: pointer;
  user-select: none;
  transition: background-color 0.15s ease;
}

.group-head:hover {
  background: var(--app-accent-soft);
}

.gh-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.shop-badge {
  width: 38px;
  height: 38px;
  border-radius: 10px;
  background: linear-gradient(145deg, #2c95ff, #007aff);
  color: #fff;
  font-size: 16px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.gh-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.gh-name {
  font-size: 15px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.gh-sub {
  margin-top: 3px;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.gh-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.collapse-icon {
  color: var(--app-text-tertiary);
  transition: transform 0.2s ease;
}

.collapse-icon.folded {
  transform: rotate(-90deg);
}

.group-body {
  padding: 8px 14px 14px;
}

:deep(.clickable-row) {
  cursor: pointer;
}

.shop-link {
  font-weight: 600;
  color: var(--app-text-primary);
}
.shop-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.shop-addr {
  font-size: 12px;
  color: var(--app-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.gh-addr {
  color: var(--app-text-secondary);
}

.buyer-cell {
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}

.buyer-name {
  font-weight: 500;
  color: var(--app-text-primary);
  font-size: 13px;
}

.buyer-phone {
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

.time-text {
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

.amt-text {
  font-weight: 700;
  color: var(--app-text-primary);
}

.pager-wrap {
  display: flex;
  justify-content: flex-end;
}

/* 抽屉内部 */
.drawer-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.detail-head-card {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 16px 18px;
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
}

.dh-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.dh-order-no {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.dh-meta {
  margin-top: 8px;
  font-size: 12.5px;
  color: var(--app-text-tertiary);
}

.dh-cancel {
  margin-top: 6px;
  font-size: 12.5px;
  color: #ff3b30;
}

.party-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

@media (max-width: 720px) {
  .party-grid {
    grid-template-columns: 1fr;
  }
}

.party-card {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-md);
  padding: 14px 15px;
}

.pc-label {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--app-text-tertiary);
  margin-bottom: 6px;
}

.pc-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.pc-title small {
  font-weight: 400;
  color: var(--app-text-secondary);
  margin-left: 4px;
}

.pc-sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--app-text-secondary);
  line-height: 1.45;
}

.pc-remark {
  margin-top: 6px;
  padding: 5px 8px;
  border-radius: 8px;
  background: rgba(255, 149, 0, 0.14);
  color: var(--el-color-warning);
  font-size: 12px;
}

.drawer-section {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  padding: 16px 18px;
}

.sec-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-primary);
  margin-bottom: 12px;
}

.fee-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

@media (max-width: 720px) {
  .fee-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.fee-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--app-bg-subtle);
  font-size: 12px;
  color: var(--app-text-secondary);
}

.fee-item b {
  font-size: 15px;
  color: var(--app-text-primary);
}

.fee-total {
  background: var(--app-accent-soft);
}

.log-text {
  font-size: 13px;
  color: var(--app-text-primary);
}

.log-op {
  font-size: 12px;
  color: var(--app-text-tertiary);
}
</style>
