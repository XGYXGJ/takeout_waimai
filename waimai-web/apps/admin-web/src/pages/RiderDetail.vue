<template>
  <div class="rider-detail-page" v-loading="loading">
    <!-- 顶部面包屑与操作条 -->
    <div class="page-head">
      <div class="head-left">
        <el-button plain size="small" @click="goBack">← 返回骑手管理</el-button>
        <span class="head-crumb">骑手档案详情</span>
        <span v-if="rider.id" class="head-id tabular-nums">ID #{{ rider.id }}</span>
      </div>
      <div class="head-actions" v-if="rider.id">
        <el-button size="small" @click="load">刷新数据</el-button>
        <template v-if="rider.auditStatus === 0">
          <el-button size="small" type="primary" :loading="acting" @click="audit(true)">审核通过</el-button>
          <el-button size="small" type="danger" :loading="acting" @click="audit(false)">驳回入驻</el-button>
        </template>
        <el-button
          v-if="rider.userId"
          size="small"
          :type="rider.accountStatus === 1 ? 'danger' : 'success'"
          plain
          :loading="acting"
          @click="toggleAccount"
        >
          {{ rider.accountStatus === 1 ? '封禁账号' : '解封账号' }}
        </el-button>
      </div>
    </div>

    <template v-if="rider.id">
      <!-- 骑手头部身份卡 -->
      <el-card class="hero-card">
        <div class="hero-wrap">
          <div class="hero-avatar">{{ (rider.realName || '骑')[0] }}</div>
          <div class="hero-main">
            <div class="hero-title-row">
              <h2 class="hero-name">{{ rider.realName }}</h2>
              <el-tag size="small" :type="auditTag(rider.auditStatus)">{{ auditText(rider.auditStatus) }}</el-tag>
              <el-tag
                v-if="rider.auditStatus === 1"
                size="small"
                :type="rider.workStatus === 2 ? 'warning' : rider.workStatus === 1 ? 'success' : 'info'"
              >
                {{ rider.workStatus === 2 ? '配送中' : rider.workStatus === 1 ? '在线空闲' : '休息中' }}
              </el-tag>
              <el-tag v-if="rider.accountStatus === 0" size="small" type="danger">账号已封禁</el-tag>
            </div>
            <div class="hero-meta tabular-nums">
              <span>手机号：<b>{{ rider.phone || '—' }}</b></span>
              <span class="sep">·</span>
              <span>接单城市：<b>{{ rider.serviceArea || '暂未接单' }}</b></span>
              <span class="sep">·</span>
              <span>入驻时间：{{ fmtTime(rider.createdAt) }}</span>
              <span class="sep">·</span>
              <span>最近活跃：{{ fmtTime(rider.lastActiveAt) }}</span>
            </div>
            <div v-if="(rider.activeCities || []).length" class="city-tags">
              <span class="city-label">历史活跃城市：</span>
              <el-tag
                v-for="c in rider.activeCities"
                :key="c.city"
                size="small"
                effect="plain"
                type="primary"
              >
                {{ c.city }}（{{ c.orders }} 单）
              </el-tag>
            </div>
          </div>
        </div>
      </el-card>

      <!-- 核心履约 KPI 六宫格 -->
      <div class="kpi-grid">
        <div class="kpi-card">
          <div class="kpi-label">累计送达单量</div>
          <div class="kpi-value tabular-nums">{{ stats.totalDelivered ?? 0 }} <small>单</small></div>
          <div class="kpi-sub tabular-nums">历史总接单 {{ stats.totalOrders ?? 0 }} 单 · 完成率 {{ stats.completionRate ?? 100 }}%</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-label">累计配送收入</div>
          <div class="kpi-value tabular-nums" style="color: #28a745">¥{{ money(stats.totalIncome) }}</div>
          <div class="kpi-sub tabular-nums">单均到手 ¥{{ money(stats.avgIncomePerOrder) }}</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-label">今日完成 / 当前在途</div>
          <div class="kpi-value tabular-nums" style="color: #007aff">
            {{ stats.todayOrders ?? 0 }} <small>/ {{ stats.activeOrders ?? 0 }} 单</small>
          </div>
          <div class="kpi-sub">在途含待取餐与配送中订单</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-label">累计配送里程</div>
          <div class="kpi-value tabular-nums">{{ Number(stats.totalDistanceKm || 0).toFixed(1) }} <small>km</small></div>
          <div class="kpi-sub tabular-nums">平均单程 {{ Number(stats.avgDistanceKm || 0).toFixed(1) }} km</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-label">平均配送耗时</div>
          <div class="kpi-value tabular-nums">
            {{ stats.avgDeliveryMinutes != null ? stats.avgDeliveryMinutes : '—' }}
            <small v-if="stats.avgDeliveryMinutes != null">分钟</small>
          </div>
          <div class="kpi-sub">从取餐/接单到送达平均时长</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-label">异常 / 取消单</div>
          <div class="kpi-value tabular-nums" :style="{ color: (stats.cancelledOrders || 0) > 0 ? '#e6a23c' : 'var(--app-text-primary)' }">
            {{ stats.cancelledOrders ?? 0 }} <small>单</small>
          </div>
          <div class="kpi-sub">含取消与退款订单</div>
        </div>
      </div>

      <!-- 双栏详细信息：服务档案 + 常跑商户 Top5 -->
      <div class="info-grid">
        <el-card>
          <template #header>
            <span class="card-title">服务档案与定位信息</span>
          </template>
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="主接单城市">{{ rider.city || '暂未接单' }}</el-descriptions-item>
            <el-descriptions-item label="常驻接单片区">{{ rider.district || '—' }}</el-descriptions-item>
            <el-descriptions-item label="关联账号 ID" class-name="tabular-nums">{{ rider.userId || '—' }}</el-descriptions-item>
            <el-descriptions-item label="账号状态">
              <el-tag size="small" :type="rider.accountStatus === 1 ? 'success' : 'danger'">
                {{ rider.accountStatus === 1 ? '正常' : '已封禁' }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="最近定位坐标" :span="2">
              <span v-if="rider.latestLocation" class="tabular-nums">
                经度 {{ Number(rider.latestLocation.lng).toFixed(6) }}，纬度 {{ Number(rider.latestLocation.lat).toFixed(6) }}
                （上报于 {{ fmtTime(rider.latestLocation.updatedAt) }}）
              </span>
              <span v-else class="muted-text">暂无实时定位上报记录</span>
            </el-descriptions-item>
            <el-descriptions-item label="入驻时间">{{ fmtTime(rider.createdAt) }}</el-descriptions-item>
            <el-descriptions-item label="最近活跃时间">{{ fmtTime(rider.lastActiveAt) }}</el-descriptions-item>
          </el-descriptions>
        </el-card>

        <el-card>
          <template #header>
            <span class="card-title">常跑取餐商户 Top 5</span>
          </template>
          <el-table :data="topMerchants" size="small" empty-text="暂无配送记录">
            <el-table-column prop="shopName" label="取餐商户" min-width="130" show-overflow-tooltip />
            <el-table-column prop="address" label="商户地址" min-width="150" show-overflow-tooltip />
            <el-table-column label="单量" width="75">
              <template #default="{ row }">
                <span class="tabular-nums"><b>{{ row.orderCount }}</b> 单</span>
              </template>
            </el-table-column>
            <el-table-column label="累计收入" width="95">
              <template #default="{ row }">
                <span class="tabular-nums" style="color: #28a745; font-weight: 600">¥{{ money(row.totalIncome) }}</span>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </div>

      <!-- 近期配送订单完整记录 -->
      <el-card style="margin-top: 16px">
        <template #header>
          <div style="display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px">
            <span class="card-title">近期配送记录（共 {{ filteredOrders.length }} 笔）</span>
            <el-radio-group v-model="orderStatusFilter" size="small">
              <el-radio-button value="">全部</el-radio-button>
              <el-radio-button value="ACTIVE">在途</el-radio-button>
              <el-radio-button value="DELIVERED">已送达</el-radio-button>
              <el-radio-button value="CANCELLED">取消/退款</el-radio-button>
            </el-radio-group>
          </div>
        </template>
        <el-table :data="filteredOrders" size="small" empty-text="该状态下暂无配送记录">
          <el-table-column prop="orderNo" label="订单号" width="175" show-overflow-tooltip />
          <el-table-column prop="shopName" label="取餐商户" min-width="130" show-overflow-tooltip />
          <el-table-column prop="userNickname" label="顾客" width="95" show-overflow-tooltip />
          <el-table-column prop="addressText" label="送达地址" min-width="180" show-overflow-tooltip />
          <el-table-column label="距离" width="80">
            <template #default="{ row }">
              <span class="tabular-nums">{{ row.distanceKm != null ? (Number(row.distanceKm).toFixed(1) + 'km') : '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="配送耗时" width="88">
            <template #default="{ row }">
              <span class="tabular-nums">{{ row.deliveryMinutes != null ? (row.deliveryMinutes + ' 分钟') : '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="骑手到手" width="95">
            <template #default="{ row }">
              <span class="tabular-nums" style="font-weight: 600; color: #28a745">¥{{ money(row.riderIncome) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="statusTag(row.status)">{{ statusText(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="完成 / 下单时间" width="145">
            <template #default="{ row }">
              <span class="muted-text tabular-nums">{{ fmtTime(row.deliveredTime || row.createdAt) }}</span>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </template>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { apiRiderDetail, apiAuditRider, apiUserStatus } from '@/api';

const route = useRoute();
const router = useRouter();
const riderId = computed(() => Number(route.params.id));

const loading = ref(false);
const acting = ref(false);
const detail = ref<any>({});
const orderStatusFilter = ref('');

const rider = computed(() => detail.value?.rider || {});
const stats = computed(() => detail.value?.stats || {});
const topMerchants = computed(() => detail.value?.topMerchants || []);
const recentOrders = computed(() => detail.value?.recentOrders || []);

const filteredOrders = computed(() => {
  const f = orderStatusFilter.value;
  if (!f) return recentOrders.value;
  if (f === 'ACTIVE') {
    return recentOrders.value.filter(
      (o: any) => o.status === 'ACCEPTED' || o.status === 'WAITING_PICKUP' || o.status === 'DELIVERING'
    );
  }
  if (f === 'CANCELLED') {
    return recentOrders.value.filter((o: any) => o.status === 'CANCELLED' || o.status === 'REFUNDED');
  }
  return recentOrders.value.filter((o: any) => o.status === f);
});

function money(v: any) {
  return Number(v || 0).toFixed(2);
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
      ACCEPTED: '商家备餐中',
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
      ACCEPTED: 'warning',
      WAITING_PICKUP: 'warning',
      DELIVERING: 'primary',
      DELIVERED: 'success',
      CANCELLED: 'info',
      REFUNDED: 'danger',
    }[s || ''] || 'info'
  );
}

function goBack() {
  router.push('/riders');
}

async function audit(pass: boolean) {
  let remark = '';
  try {
    if (pass) {
      await ElMessageBox.confirm(`确认审核通过骑手「${rider.value.realName}」的入驻申请吗？`, '审核通过', {
        type: 'info',
      });
    } else {
      const res = await ElMessageBox.prompt(`请输入驳回骑手「${rider.value.realName}」的原因`, '驳回入驻', {
        inputValue: '资料审核未通过，请完善后重新提交',
        inputValidator: (v) => (v && v.trim() ? true : '请填写驳回原因'),
      });
      remark = (res.value || '').trim();
    }
  } catch {
    return;
  }
  acting.value = true;
  try {
    await apiAuditRider(rider.value.id, pass, remark);
    ElMessage.success(pass ? '已审核通过' : '已驳回申请');
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    acting.value = false;
  }
}

async function toggleAccount() {
  const next = rider.value.accountStatus === 1 ? 0 : 1;
  try {
    await ElMessageBox.confirm(
      next === 0 ? `确定封禁骑手「${rider.value.realName}」的账号吗？封禁后将无法登录和接单。` : `确定解封骑手「${rider.value.realName}」的账号吗？`,
      next === 0 ? '封禁账号' : '解封账号',
      { type: 'warning' },
    );
  } catch {
    return;
  }
  acting.value = true;
  try {
    await apiUserStatus(rider.value.userId, next);
    ElMessage.success(next === 0 ? '账号已封禁' : '账号已解封');
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    acting.value = false;
  }
}

let loadSeq = 0;

async function load() {
  const id = riderId.value;
  if (!id || !Number.isFinite(id)) return;
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const res = (await apiRiderDetail(id)) || {};
    if (seq !== loadSeq) return;
    detail.value = res;
  } catch (e: any) {
    if (seq !== loadSeq) return;
    ElMessage.error(e?.message || '骑手详情加载失败');
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

watch(riderId, () => {
  load();
});

onMounted(load);
</script>

<style scoped>
.rider-detail-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
}

.head-left {
  display: flex;
  align-items: center;
  gap: 10px;
}

.head-crumb {
  font-size: 15px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.head-id {
  font-size: 12.5px;
  color: var(--app-text-tertiary);
}

.head-actions {
  display: flex;
  gap: 8px;
}

.hero-wrap {
  display: flex;
  align-items: center;
  gap: 18px;
}

.hero-avatar {
  width: 62px;
  height: 62px;
  border-radius: 50%;
  background: linear-gradient(135deg, #24b45a 0%, #159947 100%);
  color: #fff;
  font-size: 26px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  box-shadow: 0 6px 16px rgba(36, 180, 90, 0.25);
}

.hero-main {
  flex: 1;
  min-width: 0;
}

.hero-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.hero-name {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.hero-meta {
  margin-top: 8px;
  font-size: 13px;
  color: var(--app-text-secondary);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.sep {
  color: var(--app-separator-strong);
}

.city-tags {
  margin-top: 10px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.city-label {
  font-size: 12.5px;
  color: var(--app-text-tertiary);
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(190px, 1fr));
  gap: 12px;
}

.kpi-card {
  background: var(--app-bg-surface);
  border-radius: 12px;
  padding: 16px;
  border: 1px solid var(--app-separator);
  box-shadow: var(--app-shadow-card);
}

.kpi-label {
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

.kpi-value {
  margin-top: 8px;
  font-size: 24px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.kpi-value small {
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text-secondary);
}

.kpi-sub {
  margin-top: 6px;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.info-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}

@media (max-width: 1024px) {
  .info-grid {
    grid-template-columns: 1fr;
  }
}

.card-title {
  font-weight: 600;
  font-size: 14.5px;
  color: var(--app-text-primary);
}

.muted-text {
  color: var(--app-text-tertiary);
  font-size: 12.5px;
}
</style>
