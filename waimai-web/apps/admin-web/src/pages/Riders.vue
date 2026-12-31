<template>
  <div class="riders-page">
    <el-card>
      <div class="top-bar">
        <el-tabs v-model="activeTab" @tab-change="onTabChange" style="flex: 1">
          <el-tab-pane label="全部骑手" name="all" />
          <el-tab-pane label="待审核" name="0" />
          <el-tab-pane label="已通过" name="1" />
          <el-tab-pane label="已驳回" name="2" />
        </el-tabs>
        <span class="top-tip">点击行或「详情」进入骑手完整档案页（接单城市、定位、常跑商户与履约明细）</span>
      </div>

      <div class="filter-bar">
        <el-input
          v-model="keyword"
          placeholder="搜索骑手姓名 / 手机号 / 接单城市"
          clearable
          style="width: 260px"
          @keyup.enter="onSearch"
          @clear="onSearch"
        />
        <el-select
          v-model="city"
          placeholder="接单城市"
          clearable
          style="width: 140px"
          @change="onSearch"
        >
          <el-option v-for="c in cityOptions" :key="c" :label="c" :value="c" />
        </el-select>
        <el-select
          v-model="workStatus"
          placeholder="开工状态"
          clearable
          style="width: 130px"
          @change="onSearch"
        >
          <el-option label="在线空闲" :value="1" />
          <el-option label="配送中" :value="2" />
          <el-option label="休息中" :value="0" />
        </el-select>
        <el-button type="primary" @click="onSearch">查询</el-button>
        <el-button plain @click="resetFilters">重置</el-button>
      </div>

      <el-table
        :data="records"
        v-loading="loading"
        row-class-name="clickable-row"
        @row-click="openDetail"
        empty-text="暂无骑手数据"
      >
        <el-table-column label="骑手" min-width="108" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="rider-cell">
              <span class="mini-avatar">{{ (row.realName || '骑')[0] }}</span>
              <div>
                <div class="rider-name">{{ row.realName || '—' }}</div>
                <div class="rider-sub tabular-nums">ID #{{ row.id }}</div>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="手机号" width="124">
          <template #default="{ row }">
            <span class="tabular-nums" style="white-space: nowrap">{{ row.phone || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="接单片区" min-width="104" show-overflow-tooltip>
          <template #default="{ row }">
            <el-tag v-if="row.city" size="small" effect="plain" type="primary">
              {{ row.serviceArea }}
            </el-tag>
            <span v-else class="muted-text">{{ row.serviceArea || '暂未接单' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="122">
          <template #default="{ row }">
            <el-tag size="small" :type="auditTag(row.auditStatus)">{{ auditText(row.auditStatus) }}</el-tag>
            <el-tag
              v-if="row.auditStatus === 1"
              size="small"
              :type="row.workStatus === 2 ? 'warning' : row.workStatus === 1 ? 'success' : 'info'"
              style="margin-left: 4px"
            >
              {{ row.workStatus === 2 ? '配送中' : row.workStatus === 1 ? '空闲' : '休息' }}
            </el-tag>
            <el-tag v-if="row.accountStatus === 0" size="small" type="danger" style="margin-left: 4px">已封禁</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="今日/在途" width="76" align="center">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.todayOrders || 0 }} / {{ row.activeOrders || 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="送达 / 里程" width="104">
          <template #default="{ row }">
            <div class="tabular-nums">
              <b>{{ row.totalDelivered || 0 }}</b> 单
              <span class="muted-text" style="margin-left: 3px">{{ Number(row.totalDistanceKm || 0).toFixed(1) }}km</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="均耗" width="64" align="center">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.avgDeliveryMinutes != null ? (row.avgDeliveryMinutes + '分') : '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="累计收入" width="86" align="right">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600; color: #28a745">¥{{ money(row.totalIncome) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="最近活跃" width="108" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="muted-text tabular-nums">{{ fmtTime(row.lastActiveAt || row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="128" align="right" fixed="right">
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
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { apiRiders, apiAuditRider } from '@/api';

const router = useRouter();
const activeTab = ref('all');
const keyword = ref('');
const city = ref<string | undefined>(undefined);
const cityOptions = ref<string[]>([]);
const workStatus = ref<number | undefined>(undefined);
const records = ref<any[]>([]);
const total = ref(0);
const page = ref(1);
const size = ref(10);
const loading = ref(false);
const actingId = ref<number | null>(null);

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

function openDetail(row: any) {
  if (!row?.id) return;
  router.push(`/riders/${row.id}`);
}

async function audit(row: any, pass: boolean) {
  let remark = '';
  try {
    if (pass) {
      await ElMessageBox.confirm(`确认审核通过骑手「${row.realName}」的入驻申请吗？`, '审核通过', {
        type: 'info',
        confirmButtonText: '确认通过',
        cancelButtonText: '取消',
      });
    } else {
      const res = await ElMessageBox.prompt(`请输入驳回骑手「${row.realName}」的原因`, '驳回入驻', {
        inputPlaceholder: '如：身份信息有误 / 资料不完整',
        inputValue: '资料审核未通过，请完善后重新提交',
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
    await apiAuditRider(row.id, pass, remark);
    ElMessage.success(pass ? '已审核通过' : '已驳回申请');
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '审核失败');
  } finally {
    actingId.value = null;
  }
}

let loadSeq = 0;

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const auditParam = activeTab.value === 'all' ? undefined : Number(activeTab.value);
    const data: any = await apiRiders({
      auditStatus: auditParam,
      workStatus: workStatus.value,
      city: city.value || undefined,
      keyword: keyword.value.trim() || undefined,
      page: page.value,
      size: size.value,
    });
    if (seq !== loadSeq) return;
    records.value = data?.records || [];
    total.value = Number(data?.total || 0);
    if (Array.isArray(data?.cityOptions)) {
      cityOptions.value = data.cityOptions;
    }
  } catch (e: any) {
    if (seq === loadSeq) ElMessage.error(e?.message || '骑手列表加载失败');
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function onTabChange() {
  page.value = 1;
  load();
}

function onSearch() {
  page.value = 1;
  load();
}

function resetFilters() {
  keyword.value = '';
  city.value = undefined;
  workStatus.value = undefined;
  page.value = 1;
  load();
}

function onPage(p: number) {
  page.value = p;
  load();
}

onMounted(load);
</script>

<style scoped>
.top-bar { display: flex; align-items: center; justify-content: space-between; gap: 16px; }
.top-tip { font-size: 12px; color: #909399; white-space: nowrap; }
.filter-bar { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; margin-bottom: 14px; }
.rider-cell { display: flex; align-items: center; gap: 10px; }
.mini-avatar {
  width: 32px; height: 32px; border-radius: 50%; background: linear-gradient(135deg, #24b45a 0%, #169c47 100%); color: #fff;
  font-size: 13px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0;
}
.rider-name { font-size: 14px; font-weight: 600; color: var(--app-text-primary); line-height: 1.3; }
.rider-sub { font-size: 11.5px; color: var(--app-text-tertiary); }
.muted-text { color: var(--app-text-tertiary); font-size: 12.5px; }
:deep(.clickable-row) { cursor: pointer; }
</style>
