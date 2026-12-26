<template>
  <div class="users-page">
    <el-card>
      <div class="toolbar">
        <div class="toolbar-left">
          <el-input
            v-model="keyword"
            placeholder="搜索昵称 / 手机号 / ID"
            clearable
            style="width: 220px"
            @keyup.enter="onSearch"
            @clear="onSearch"
          />
          <el-select
            v-model="statusFilter"
            placeholder="账号状态"
            clearable
            style="width: 115px"
            @change="onSearch"
          >
            <el-option label="正常" :value="1" />
            <el-option label="已封禁" :value="0" />
          </el-select>
          <el-select
            v-model="orderFilter"
            style="width: 125px"
            @change="onSearch"
          >
            <el-option label="全部用户" value="all" />
            <el-option label="有过下单" value="ordered" />
            <el-option label="暂无下单" value="unordered" />
          </el-select>
          <el-select
            v-model="sort"
            style="width: 135px"
            @change="onSearch"
          >
            <el-option label="最新注册" value="latest" />
            <el-option label="累计消费最高" value="spent" />
            <el-option label="有效订单最多" value="orders" />
          </el-select>
          <el-button type="primary" @click="onSearch">查询</el-button>
          <el-button plain @click="resetFilters">重置</el-button>
        </div>
        <span class="toolbar-tip">仅展示平台普通消费者账号（点击行或「详情」查看消费与最近点单）</span>
      </div>

      <el-table
        :data="records"
        v-loading="loading"
        row-class-name="clickable-row"
        @row-click="openDetail"
      >
        <el-table-column prop="id" label="ID" width="76" />
        <el-table-column label="用户" min-width="170">
          <template #default="{ row }">
            <div class="user-cell">
              <span class="u-avatar" :style="avatarStyle(row.avatar)">
                <template v-if="!row.avatar">{{ (row.nickname || '用')[0] }}</template>
              </span>
              <span class="u-name">{{ row.nickname || `用户#${row.id}` }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="phone" label="手机号" width="140" />
        <el-table-column label="有效订单" width="100">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.validOrderCount ?? 0 }} 笔</span>
          </template>
        </el-table-column>
        <el-table-column label="累计消费" width="120">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600; color: #007aff">
              ¥{{ money(row.totalSpent) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="最近下单" width="165">
          <template #default="{ row }">
            <span class="time-text tabular-nums">{{ fmtTime(row.lastOrderAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 1 ? 'success' : 'danger'">
              {{ row.status === 1 ? '正常' : '封禁' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="155" align="right">
          <template #default="{ row }">
            <el-button size="small" plain @click.stop="openDetail(row)">详情</el-button>
            <el-button
              size="small"
              :type="row.status === 1 ? 'danger' : 'success'"
              :loading="togglingId === row.id"
              @click.stop="toggle(row)"
            >
              {{ row.status === 1 ? '封禁' : '解封' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-if="total > size"
        style="margin-top: 16px; justify-content: flex-end"
        layout="total, prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page"
        @current-change="onPage"
      />
    </el-card>

    <!-- 用户详情与点单记录抽屉 -->
    <el-drawer
      v-model="drawerVisible"
      :title="detail.user ? `用户详情 · ${detail.user.nickname || detail.user.phone}` : '用户详情'"
      size="720px"
    >
      <div v-loading="detailLoading" class="drawer-body">
        <template v-if="detail.user">
          <!-- 用户头卡 -->
          <div class="profile-card">
            <div class="p-avatar" :style="avatarStyle(detail.user.avatar)">
              <template v-if="!detail.user.avatar">{{ (detail.user.nickname || '用')[0] }}</template>
            </div>
            <div class="p-info">
              <div class="p-name-row">
                <span class="p-name">{{ detail.user.nickname || `用户#${detail.user.id}` }}</span>
                <el-tag size="small" :type="detail.user.status === 1 ? 'success' : 'danger'">
                  {{ detail.user.status === 1 ? '正常' : '已封禁' }}
                </el-tag>
              </div>
              <div class="p-meta tabular-nums">
                ID {{ detail.user.id }} · 手机 {{ detail.user.phone || '—' }} · 注册于 {{ fmtTime(detail.user.createdAt) }}
              </div>
            </div>
            <el-button
              size="small"
              :type="detail.user.status === 1 ? 'danger' : 'success'"
              plain
              :loading="togglingId === detail.user.id"
              @click="toggle(detail.user)"
            >
              {{ detail.user.status === 1 ? '封禁账号' : '解除封禁' }}
            </el-button>
          </div>

          <!-- 4 项消费统计瓷砖 -->
          <div class="mini-kpi-grid">
            <div class="mini-kpi">
              <div class="mk-label">累计有效订单</div>
              <div class="mk-val tabular-nums">{{ detail.stats?.validOrders ?? 0 }} <small>笔</small></div>
              <div class="mk-sub tabular-nums">取消/退款 {{ detail.stats?.cancelledOrders ?? 0 }} 笔</div>
            </div>
            <div class="mini-kpi">
              <div class="mk-label">累计消费金额</div>
              <div class="mk-val tabular-nums" style="color: #007aff">¥{{ money(detail.stats?.totalSpent) }}</div>
              <div class="mk-sub tabular-nums">客单价 ¥{{ money(detail.stats?.avgOrderAmount) }}</div>
            </div>
            <div class="mini-kpi">
              <div class="mk-label">最近下单时间</div>
              <div class="mk-val mk-val-sm tabular-nums">{{ fmtShortTime(detail.stats?.lastOrderAt) }}</div>
              <div class="mk-sub tabular-nums">历史总单 {{ detail.stats?.totalOrders ?? 0 }} 笔</div>
            </div>
            <div class="mini-kpi">
              <div class="mk-label">互动与资产</div>
              <div class="mk-val mk-val-sm tabular-nums">
                {{ detail.stats?.favoriteShopCount ?? 0 }} 店 / {{ detail.stats?.favoriteDishCount ?? 0 }} 菜
              </div>
              <div class="mk-sub tabular-nums">
                地址 {{ detail.stats?.addressCount ?? 0 }} · 评价 {{ detail.stats?.reviewCount ?? 0 }}
              </div>
            </div>
          </div>

          <!-- 明细标签页 -->
          <div class="drawer-section">
            <el-tabs v-model="activeTab">
              <el-tab-pane :label="`最近点单 (${detail.recentOrders?.length || 0})`" name="orders">
                <el-table :data="detail.recentOrders || []" size="small" empty-text="该用户暂无点单记录">
                  <el-table-column prop="shopName" label="商家" min-width="120" show-overflow-tooltip />
                  <el-table-column prop="itemsSummary" label="所点菜品" min-width="170" show-overflow-tooltip />
                  <el-table-column label="实付" width="90">
                    <template #default="{ row }">
                      <span class="tabular-nums" style="font-weight: 600">¥{{ money(row.payAmount) }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="状态" width="88">
                    <template #default="{ row }">
                      <el-tag size="small" :type="statusTag(row.status)">{{ statusText(row.status) }}</el-tag>
                    </template>
                  </el-table-column>
                  <el-table-column label="下单时间" width="142">
                    <template #default="{ row }">
                      <span class="time-text tabular-nums">{{ fmtTime(row.createdAt) }}</span>
                    </template>
                  </el-table-column>
                </el-table>
              </el-tab-pane>

              <el-tab-pane :label="`收货地址 (${detail.addresses?.length || 0})`" name="addresses">
                <el-table :data="detail.addresses || []" size="small" empty-text="暂无收货地址">
                  <el-table-column prop="contact" label="联系人" width="95" />
                  <el-table-column prop="phone" label="电话" width="120" />
                  <el-table-column label="详细地址" min-width="200" show-overflow-tooltip>
                    <template #default="{ row }">
                      {{ `${row.province || ''}${row.city || ''}${row.district || ''}${row.detail || ''}` }}
                    </template>
                  </el-table-column>
                  <el-table-column label="默认" width="70">
                    <template #default="{ row }">
                      <el-tag v-if="row.isDefault === 1" size="small" type="primary">默认</el-tag>
                    </template>
                  </el-table-column>
                </el-table>
              </el-tab-pane>

              <el-tab-pane :label="`收藏店铺 (${detail.favoriteMerchants?.length || 0})`" name="favs">
                <el-table :data="detail.favoriteMerchants || []" size="small" empty-text="暂无收藏店铺">
                  <el-table-column prop="shopName" label="店铺名称" min-width="180" />
                  <el-table-column label="评分" width="90">
                    <template #default="{ row }">
                      <span class="tabular-nums">{{ row.rating ? Number(row.rating).toFixed(1) : '—' }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="收藏时间" width="160">
                    <template #default="{ row }">
                      <span class="time-text tabular-nums">{{ fmtTime(row.createdAt) }}</span>
                    </template>
                  </el-table-column>
                </el-table>
              </el-tab-pane>
            </el-tabs>
          </div>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { apiUsers, apiUserDetail, apiUserStatus } from '@/api';

const records = ref<any[]>([]);
const total = ref(0);
const page = ref(1);
const size = ref(10);
const keyword = ref('');
const statusFilter = ref<number | undefined>(undefined);
const orderFilter = ref('all');
const sort = ref('latest');
const loading = ref(false);
const togglingId = ref<number | null>(null);

const drawerVisible = ref(false);
const detailLoading = ref(false);
const activeTab = ref('orders');
const detail = ref<any>({});

function avatarStyle(url?: string) {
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

function fmtShortTime(t?: string) {
  if (!t) return '暂无下单';
  return String(t).replace('T', ' ').slice(5, 16);
}

function statusText(s?: string) {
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

function statusTag(s?: string): any {
  return (
    {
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

let loadSeq = 0;

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    // 用户管理仅展示普通消费者（USER），商户与骑手由各自管理模块维护
    const data: any = await apiUsers({
      role: 'USER',
      keyword: keyword.value.trim() || undefined,
      status: statusFilter.value,
      orderFilter: orderFilter.value === 'all' ? undefined : orderFilter.value,
      sort: sort.value,
      page: page.value,
      size: size.value,
    });
    if (seq !== loadSeq) return;
    records.value = data?.records || [];
    total.value = Number(data?.total || 0);
  } catch (e: any) {
    if (seq === loadSeq) ElMessage.error(e?.message || '用户列表加载失败');
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function onSearch() {
  page.value = 1;
  load();
}

function resetFilters() {
  keyword.value = '';
  statusFilter.value = undefined;
  orderFilter.value = 'all';
  sort.value = 'latest';
  page.value = 1;
  load();
}

function onPage(p: number) {
  page.value = p;
  load();
}

let detailReqId = 0;

async function openDetail(row: any) {
  const reqId = ++detailReqId;
  drawerVisible.value = true;
  detailLoading.value = true;
  activeTab.value = 'orders';
  try {
    const res = (await apiUserDetail(row.id)) || {};
    if (reqId !== detailReqId) return;
    detail.value = res;
  } catch (e: any) {
    if (reqId !== detailReqId) return;
    ElMessage.error(e?.message || '加载用户详情失败');
  } finally {
    if (reqId === detailReqId) detailLoading.value = false;
  }
}

async function toggle(row: any) {
  const nextStatus = row.status === 1 ? 0 : 1;
  const label = nextStatus === 0 ? '封禁账号' : '解除封禁';
  const name = row.nickname || row.phone || `用户#${row.id}`;
  try {
    await ElMessageBox.confirm(
      nextStatus === 0
        ? `确认封禁「${name}」吗？封禁后该用户将无法登录和下单。`
        : `确认解除对「${name}」的封禁吗？`,
      label,
      { type: nextStatus === 0 ? 'warning' : 'info', confirmButtonText: '确认', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  togglingId.value = row.id;
  try {
    await apiUserStatus(row.id, nextStatus);
    ElMessage.success(nextStatus === 0 ? '已封禁该用户' : '已解除封禁');
    load();
    if (drawerVisible.value && detail.value?.user?.id === row.id) {
      detail.value.user.status = nextStatus;
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    togglingId.value = null;
  }
}

onMounted(load);
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 16px;
}

.toolbar-left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.toolbar-tip {
  font-size: 12.5px;
  color: var(--app-text-tertiary);
}

:deep(.clickable-row) {
  cursor: pointer;
}

.user-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}

.u-avatar {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  background: linear-gradient(145deg, #2c95ff, #007aff);
  color: #fff;
  font-size: 12.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.u-name {
  font-weight: 500;
  color: var(--app-text-primary);
}

.time-text {
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

.drawer-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.profile-card {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px 18px;
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-card);
}

.p-avatar {
  width: 48px;
  height: 48px;
  border-radius: 50%;
  background: linear-gradient(145deg, #2c95ff, #007aff);
  color: #fff;
  font-size: 18px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.p-info {
  flex: 1;
  min-width: 0;
}

.p-name-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.p-name {
  font-size: 16px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.p-meta {
  margin-top: 5px;
  font-size: 12.5px;
  color: var(--app-text-tertiary);
}

.mini-kpi-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.mini-kpi {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-md);
  padding: 14px 16px;
}

.mk-label {
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

.mk-val {
  margin-top: 6px;
  font-size: 22px;
  font-weight: 700;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
}

.mk-val-sm {
  font-size: 17px;
}

.mk-val small {
  font-size: 12px;
  font-weight: 500;
  color: var(--app-text-secondary);
}

.mk-sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.drawer-section {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  padding: 12px 16px 16px;
  box-shadow: var(--app-shadow-card);
}
</style>
