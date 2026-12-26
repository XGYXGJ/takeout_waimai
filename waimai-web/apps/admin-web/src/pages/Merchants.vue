<template>
  <div class="merchants-page">
    <el-card>
      <div class="top-bar">
        <el-tabs v-model="activeTab" @tab-change="onTabChange" style="flex: 1">
          <el-tab-pane label="全部商户" name="all" />
          <el-tab-pane label="待审核" name="0" />
          <el-tab-pane label="已通过" name="1" />
          <el-tab-pane label="已驳回" name="2" />
        </el-tabs>
        <span class="top-tip">点击行或「详情」查看店铺经营数据、7 日流量与最近订单</span>
      </div>

      <div class="filter-bar">
        <el-input
          v-model="keyword"
          placeholder="搜索店铺名 / 电话 / 地址"
          clearable
          style="width: 240px"
          @keyup.enter="onSearch"
          @clear="onSearch"
        />
        <el-select
          v-model="openStatus"
          placeholder="营业状态"
          clearable
          style="width: 120px"
          @change="onSearch"
        >
          <el-option label="营业中" :value="1" />
          <el-option label="已打烊" :value="0" />
        </el-select>
        <el-select
          v-model="sort"
          style="width: 135px"
          @change="onSearch"
        >
          <el-option label="最新入驻" value="latest" />
          <el-option label="评分最高" value="rating" />
          <el-option label="月售最高" value="sales" />
        </el-select>
        <el-button type="primary" @click="onSearch">查询</el-button>
        <el-button plain @click="resetFilters">重置</el-button>
      </div>

      <el-table
        :data="records"
        v-loading="loading"
        row-class-name="clickable-row"
        @row-click="openDetail"
      >
        <el-table-column prop="shopName" label="店铺名称" min-width="145" show-overflow-tooltip />
        <el-table-column prop="phone" label="联系电话" width="122" />
        <el-table-column prop="address" label="店铺地址" min-width="160" show-overflow-tooltip />
        <el-table-column label="评分" width="68">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600; color: #ff9500">
              {{ row.rating ? Number(row.rating).toFixed(1) : '—' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="月售" width="72">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.monthlySales || 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="136">
          <template #default="{ row }">
            <el-tag size="small" :type="auditTag(row.auditStatus)">{{ auditText(row.auditStatus) }}</el-tag>
            <el-tag
              v-if="row.auditStatus === 1"
              size="small"
              :type="row.openStatus === 1 ? 'success' : 'info'"
              style="margin-left: 6px"
            >
              {{ row.openStatus === 1 ? '营业中' : '打烊' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="190" align="right">
          <template #default="{ row }">
            <el-button size="small" plain @click.stop="openDetail(row)">详情</el-button>
            <template v-if="row.auditStatus === 0">
              <el-button size="small" type="primary" :loading="actingId === row.id" @click.stop="audit(row, true)">通过</el-button>
              <el-button size="small" type="danger" :loading="actingId === row.id" @click.stop="audit(row, false)">驳回</el-button>
            </template>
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

    <!-- 商户详情、经营数据与最近订单抽屉 -->
    <el-drawer
      v-model="drawerVisible"
      :title="detail.merchant ? `商户详情 · ${detail.merchant.shopName}` : '商户详情'"
      size="760px"
    >
      <div v-loading="detailLoading" class="drawer-body">
        <template v-if="detail.merchant">
          <!-- 店铺头卡 -->
          <div class="shop-card">
            <div class="s-logo" :style="logoStyle(detail.merchant.logo)">
              <template v-if="!detail.merchant.logo">{{ (detail.merchant.shopName || '店')[0] }}</template>
            </div>
            <div class="s-info">
              <div class="s-name-row">
                <span class="s-name">{{ detail.merchant.shopName }}</span>
                <el-tag size="small" :type="auditTag(detail.merchant.auditStatus)">
                  {{ auditText(detail.merchant.auditStatus) }}
                </el-tag>
                <el-tag
                  v-if="detail.merchant.auditStatus === 1"
                  size="small"
                  :type="detail.merchant.openStatus === 1 ? 'success' : 'info'"
                >
                  {{ detail.merchant.openStatus === 1 ? '营业中' : '打烊' }}
                </el-tag>
                <el-tag v-if="detail.merchant.accountStatus === 0" size="small" type="danger">账号已封禁</el-tag>
              </div>
              <div class="s-meta">
                电话 {{ detail.merchant.phone || '—' }} · 营业 {{ detail.merchant.businessHours || '—' }} · 起送 ¥{{ money(detail.merchant.minOrderAmount) }}
              </div>
              <div class="s-meta">{{ detail.merchant.address || '未填写地址' }}</div>
            </div>
            <div class="s-actions">
              <template v-if="detail.merchant.auditStatus === 0">
                <el-button size="small" type="primary" :loading="actingId === detail.merchant.id" @click="audit(detail.merchant, true)">
                  审核通过
                </el-button>
                <el-button size="small" type="danger" :loading="actingId === detail.merchant.id" @click="audit(detail.merchant, false)">
                  驳回入驻
                </el-button>
              </template>
              <el-button size="small" type="primary" plain @click="goShopTraffic(detail.merchant.id)">
                流量分析
              </el-button>
              <el-button
                v-if="detail.merchant.userId"
                size="small"
                :type="detail.merchant.accountStatus === 1 ? 'danger' : 'success'"
                plain
                @click="toggleOwnerAccount"
              >
                {{ detail.merchant.accountStatus === 1 ? '封禁账号' : '解封账号' }}
              </el-button>
            </div>
          </div>

          <!-- 4 项经营与流量统计瓷砖 -->
          <div class="mini-kpi-grid">
            <div class="mini-kpi">
              <div class="mk-label">累计成交额 (GMV)</div>
              <div class="mk-val tabular-nums" style="color: #007aff">¥{{ money(detail.stats?.totalGmv) }}</div>
              <div class="mk-sub tabular-nums">
                商家实收 ¥{{ money(detail.stats?.merchantIncome) }} · 平台抽成 ¥{{ money(detail.stats?.platformIncome) }}
              </div>
            </div>
            <div class="mini-kpi">
              <div class="mk-label">累计有效订单</div>
              <div class="mk-val tabular-nums">{{ detail.stats?.totalOrders ?? 0 }} <small>笔</small></div>
              <div class="mk-sub tabular-nums">
                今日订单 {{ detail.stats?.todayOrders ?? 0 }} 笔 · 月售 {{ detail.merchant.monthlySales || 0 }}
              </div>
            </div>
            <div class="mini-kpi">
              <div class="mk-label">近 7 日流量与转化</div>
              <div class="mk-val mk-val-sm tabular-nums">
                曝光 {{ detail.stats?.traffic7d?.impressionUv ?? 0 }} / 进店 {{ detail.stats?.traffic7d?.enterUv ?? 0 }}
              </div>
              <div class="mk-sub tabular-nums">
                进店率 {{ fmtPct(detail.stats?.traffic7d?.enterRate) }} · 购买率 {{ fmtPct(detail.stats?.traffic7d?.purchaseRate) }}
              </div>
            </div>
            <div class="mini-kpi">
              <div class="mk-label">菜品与口碑</div>
              <div class="mk-val mk-val-sm tabular-nums">
                {{ detail.stats?.onSaleDishCount ?? 0 }} / {{ detail.stats?.dishCount ?? 0 }} 在售
              </div>
              <div class="mk-sub tabular-nums">
                评分 {{ detail.merchant.rating ? Number(detail.merchant.rating).toFixed(1) : '—' }} · 好评率 {{ fmtPct(detail.stats?.goodRate) }} ({{ detail.stats?.reviewCount ?? 0 }}评)
              </div>
            </div>
          </div>

          <!-- 明细标签页 -->
          <div class="drawer-section">
            <el-tabs v-model="drawerTab">
              <el-tab-pane :label="`最近订单 (${detail.recentOrders?.length || 0})`" name="orders">
                <el-table :data="detail.recentOrders || []" size="small" empty-text="该店铺暂无订单">
                  <el-table-column prop="userNickname" label="顾客" width="100" show-overflow-tooltip />
                  <el-table-column prop="itemsSummary" label="所点菜品" min-width="170" show-overflow-tooltip />
                  <el-table-column label="实付 / 实收" width="135">
                    <template #default="{ row }">
                      <span class="tabular-nums" style="font-weight: 600">¥{{ money(row.payAmount) }}</span>
                      <span class="sub-amt tabular-nums"> / ¥{{ money(row.merchantIncome) }}</span>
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

              <el-tab-pane :label="`热销菜品 (${detail.topDishes?.length || 0})`" name="dishes">
                <el-table :data="detail.topDishes || []" size="small" empty-text="暂无菜品">
                  <el-table-column prop="name" label="菜品名称" min-width="150" />
                  <el-table-column label="售价" width="90">
                    <template #default="{ row }">
                      <span class="tabular-nums">¥{{ money(row.price) }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column prop="monthlySales" label="月售" width="80" />
                  <el-table-column prop="stock" label="库存" width="80" />
                  <el-table-column label="状态" width="85">
                    <template #default="{ row }">
                      <el-tag size="small" :type="row.status === 1 ? 'success' : 'info'">
                        {{ row.status === 1 ? '上架' : '下架' }}
                      </el-tag>
                    </template>
                  </el-table-column>
                </el-table>
              </el-tab-pane>

              <el-tab-pane :label="`最近评价 (${detail.recentReviews?.length || 0})`" name="reviews">
                <el-table :data="detail.recentReviews || []" size="small" empty-text="暂无用户评价">
                  <el-table-column label="评分" width="76">
                    <template #default="{ row }">
                      <span class="tabular-nums" style="font-weight: 600; color: #ff9500">{{ row.rating }} 分</span>
                    </template>
                  </el-table-column>
                  <el-table-column prop="content" label="评价内容" min-width="200" show-overflow-tooltip />
                  <el-table-column label="情感" width="80">
                    <template #default="{ row }">
                      <el-tag
                        v-if="row.sentiment"
                        size="small"
                        :type="row.sentiment === 'NEG' ? 'danger' : row.sentiment === 'POS' ? 'success' : 'info'"
                      >
                        {{ row.sentiment === 'NEG' ? '负评' : row.sentiment === 'POS' ? '好评' : '中性' }}
                      </el-tag>
                      <span v-else class="time-text">—</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="时间" width="142">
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
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { apiMerchants, apiAuditMerchant, apiMerchantDetail, apiUserStatus } from '@/api';

const router = useRouter();
const activeTab = ref('all');
const keyword = ref('');
const openStatus = ref<number | undefined>(undefined);
const sort = ref('latest');
const records = ref<any[]>([]);
const total = ref(0);
const page = ref(1);
const size = ref(10);
const loading = ref(false);
const actingId = ref<number | null>(null);

const drawerVisible = ref(false);
const detailLoading = ref(false);
const drawerTab = ref('orders');
const detail = ref<any>({});

function logoStyle(url?: string) {
  if (!url) return {};
  return { backgroundImage: `url(${url})`, backgroundSize: 'cover', backgroundPosition: 'center' };
}

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

function fmtPct(v: any) {
  return `${Number(v || 0).toFixed(1)}%`;
}

function fmtTime(t?: string) {
  if (!t) return '—';
  return String(t).replace('T', ' ').slice(0, 16);
}

function auditText(s?: number) {
  return ({ 0: '待审核', 1: '已通过', 2: '已驳回' } as any)[s ?? -1] || '未知';
}

function auditTag(s?: number): any {
  return ({ 0: 'warning', 1: 'success', 2: 'danger' } as any)[s ?? -1] || 'info';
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

async function audit(row: any, pass: boolean) {
  let remark = '';
  try {
    if (pass) {
      await ElMessageBox.confirm(`确认审核通过商户「${row.shopName}」的入驻申请吗？`, '审核通过', {
        type: 'info',
        confirmButtonText: '确认通过',
        cancelButtonText: '取消',
      });
    } else {
      const res = await ElMessageBox.prompt(`请输入驳回「${row.shopName}」的原因`, '驳回入驻', {
        inputPlaceholder: '如：营业执照照片模糊 / 店铺地址信息不完整',
        inputValue: '资质信息不完整，请核对后重新提交',
        inputValidator: (v) => (v && v.trim() ? true : '请填写驳回原因'),
        confirmButtonText: '确认驳回',
        cancelButtonText: '取消',
      });
      remark = (res.value || '').trim();
    }
  } catch {
    return;
  }
  actingId.value = row.id;
  try {
    await apiAuditMerchant(row.id, pass, remark);
    ElMessage.success(pass ? '已审核通过' : '已驳回申请');
    await load();
    if (drawerVisible.value && detail.value?.merchant?.id === row.id) {
      detail.value.merchant.auditStatus = pass ? 1 : 2;
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    actingId.value = null;
  }
}

let loadSeq = 0;

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const statusParam = activeTab.value === 'all' ? undefined : Number(activeTab.value);
    const data: any = await apiMerchants({
      auditStatus: statusParam,
      openStatus: openStatus.value,
      keyword: keyword.value.trim() || undefined,
      sort: sort.value,
      page: page.value,
      size: size.value,
    });
    if (seq !== loadSeq) return;
    records.value = data?.records || [];
    total.value = Number(data?.total || 0);
  } catch (e: any) {
    if (seq === loadSeq) ElMessage.error(e?.message || '商户列表加载失败');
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
  openStatus.value = undefined;
  sort.value = 'latest';
  activeTab.value = 'all';
  page.value = 1;
  load();
}

function onTabChange() {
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
  drawerTab.value = 'orders';
  try {
    const res = (await apiMerchantDetail(row.id)) || {};
    if (reqId !== detailReqId) return;
    detail.value = res;
  } catch (e: any) {
    if (reqId !== detailReqId) return;
    ElMessage.error(e?.message || '加载商户详情失败');
  } finally {
    if (reqId === detailReqId) detailLoading.value = false;
  }
}

function goShopTraffic(merchantId: number) {
  drawerVisible.value = false;
  router.push({ path: '/traffic', query: { merchantId: String(merchantId) } });
}

async function toggleOwnerAccount() {
  const m = detail.value?.merchant;
  if (!m?.userId) return;
  const next = m.accountStatus === 1 ? 0 : 1;
  try {
    await ElMessageBox.confirm(
      next === 0
        ? `确认封禁商户「${m.shopName}」的登录账号吗？封禁后商户将无法登录经营后台。`
        : `确认解封商户「${m.shopName}」的登录账号吗？`,
      next === 0 ? '封禁商户账号' : '解封商户账号',
      { type: next === 0 ? 'warning' : 'info' },
    );
  } catch {
    return;
  }
  try {
    await apiUserStatus(m.userId, next);
    m.accountStatus = next;
    ElMessage.success(next === 0 ? '已封禁该商户账号' : '已解封该商户账号');
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  }
}

onMounted(load);
</script>

<style scoped>
.top-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.top-tip {
  font-size: 12.5px;
  color: var(--app-text-tertiary);
  margin-bottom: 12px;
}

.filter-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
}

:deep(.clickable-row) {
  cursor: pointer;
}

.drawer-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.shop-card {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  padding: 16px 18px;
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-card);
}

.s-logo {
  width: 52px;
  height: 52px;
  border-radius: 14px;
  background: linear-gradient(145deg, #ff8533, #ff6a00);
  color: #fff;
  font-size: 20px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.s-info {
  flex: 1;
  min-width: 0;
}

.s-name-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.s-name {
  font-size: 16px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.s-meta {
  margin-top: 5px;
  font-size: 12.5px;
  color: var(--app-text-tertiary);
  line-height: 1.4;
}

.s-actions {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex-shrink: 0;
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

.sub-amt {
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.time-text {
  font-size: 12.5px;
  color: var(--app-text-secondary);
}
</style>
