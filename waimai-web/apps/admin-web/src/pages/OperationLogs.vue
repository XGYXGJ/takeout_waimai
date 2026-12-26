<template>
  <div class="logs-page">
    <!-- 页头 + 模式切换 + 导出 -->
    <header class="page-head">
      <div class="head-left">
        <h2 class="head-title">平台日志</h2>
        <span class="head-sub">追踪全平台四端点击行为、业务操作与管理员敏感审计留痕</span>
      </div>
      <div class="head-actions">
        <el-radio-group v-model="activeTab" size="small" @change="onTabChange">
          <el-radio-button value="platform">全平台行为日志</el-radio-button>
          <el-radio-button value="audit">管理员审计日志</el-radio-button>
        </el-radio-group>
        <el-button size="small" type="primary" plain @click="reloadCurrent">刷新</el-button>
        <el-button size="small" type="success" plain :loading="exporting" @click="onExport">
          导出 CSV
        </el-button>
      </div>
    </header>

    <!-- 全平台行为日志概览卡片 -->
    <section v-if="activeTab === 'platform'" class="stats-strip">
      <div class="stat-pill">
        <span class="sp-label">累计轨迹</span>
        <strong class="sp-val tabular-nums">{{ stats.totalAll }}</strong>
      </div>
      <div class="stat-pill">
        <span class="sp-label">今日活跃行为</span>
        <strong class="sp-val sp-blue tabular-nums">{{ stats.todayCount }}</strong>
      </div>
      <div class="stat-pill">
        <span class="sp-label">异常 / 失败</span>
        <strong class="sp-val sp-red tabular-nums">{{ stats.failCount }}</strong>
      </div>
      <div class="stat-pill stat-pill--roles">
        <span class="sp-label">角色分布</span>
        <div class="role-mini-list tabular-nums">
          <span v-for="(label, code) in ROLE_LABELS" :key="code" class="role-mini">
            {{ label }} <b>{{ stats.roleCounts?.[code] ?? 0 }}</b>
          </span>
        </div>
      </div>
    </section>

    <!-- Tab 1：全平台行为日志 -->
    <template v-if="activeTab === 'platform'">
      <section class="glass-filter-bar liquid-glass">
        <div class="filter-row">
          <el-input
            v-model="pf.keyword"
            size="small"
            placeholder="搜用户 / 手机号 / 行为详情 / 接口 / IP"
            clearable
            style="width: 245px"
            @keyup.enter="onPlatformFilter"
            @clear="onPlatformFilter"
          />
          <el-select
            v-model="pf.role"
            size="small"
            placeholder="全部角色"
            clearable
            style="width: 112px"
            @change="onPlatformFilter"
          >
            <el-option v-for="(label, code) in ROLE_LABELS" :key="code" :label="label" :value="code" />
          </el-select>
          <el-select
            v-model="pf.module"
            size="small"
            placeholder="全部模块"
            clearable
            style="width: 124px"
            @change="onPlatformFilter"
          >
            <el-option v-for="(label, code) in MODULE_LABELS" :key="code" :label="label" :value="code" />
          </el-select>
          <el-select
            v-model="pf.result"
            size="small"
            placeholder="全部结果"
            clearable
            style="width: 106px"
            @change="onPlatformFilter"
          >
            <el-option label="成功" value="SUCCESS" />
            <el-option label="失败/异常" value="FAIL" />
          </el-select>
          <el-date-picker
            v-model="pf.dateRange"
            size="small"
            type="daterange"
            value-format="YYYY-MM-DD"
            range-separator="至"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            style="width: 220px"
            @change="onPlatformFilter"
          />
          <div class="filter-btns">
            <el-button size="small" type="primary" @click="onPlatformFilter">查询</el-button>
            <el-button size="small" plain @click="resetPlatformFilters">重置</el-button>
          </div>
        </div>
      </section>

      <el-card class="table-card">
        <el-table :data="pfRows" v-loading="pfLoading" stripe empty-text="当前筛选条件下暂无平台行为日志">
          <el-table-column label="时间" width="136">
            <template #default="{ row }">
              <span class="mono-dim tabular-nums">{{ formatDateTime(row.createdAt) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作人" width="156" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="actor-cell">
                <el-tag size="small" :type="roleTagType(row.actorRole)" effect="light">
                  {{ ROLE_LABELS[row.actorRole] || row.actorRole }}
                </el-tag>
                <span class="actor-name" :title="row.actorName">{{ row.actorName || '匿名访客' }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="模块" width="84">
            <template #default="{ row }">
              <el-tag size="small" :type="moduleTagType(row.module)" effect="plain">
                {{ MODULE_LABELS[row.module] || row.module }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="点击 / 操作详情" min-width="195" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="summary-text">{{ row.summary }}</div>
            </template>
          </el-table-column>
          <el-table-column label="接口与耗时" min-width="160" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="endpoint-cell tabular-nums">
                <span class="http-method" :class="'m-' + String(row.method || 'GET').toLowerCase()">
                  {{ row.method || 'GET' }}
                </span>
                <span class="http-path">{{ row.path || '—' }}</span>
                <span v-if="row.durationMs != null" class="http-ms">{{ row.durationMs }}ms</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="结果" width="66" align="center">
            <template #default="{ row }">
              <el-tag size="small" :type="(row.statusCode || 200) < 400 ? 'success' : 'danger'">
                {{ (row.statusCode || 200) < 400 ? '成功' : row.statusCode }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="ip" label="来源 IP" width="114" show-overflow-tooltip>
            <template #default="{ row }">
              <span v-if="row.ip" class="mono-dim tabular-nums">{{ row.ip }}</span>
              <el-tooltip v-else content="由历史埋点/行为表自动回填（原表未采集 IP）；实时新操作均会自动记录来源 IP" placement="top">
                <el-tag size="small" type="info" effect="plain">历史回填</el-tag>
              </el-tooltip>
            </template>
          </el-table-column>
        </el-table>

        <div class="pager">
          <el-pagination
            v-model:current-page="pfPage"
            :page-size="pfSize"
            :total="pfTotal"
            layout="total, prev, pager, next"
            @current-change="loadPlatform"
          />
        </div>
      </el-card>
    </template>

    <!-- Tab 2：管理员敏感操作审计日志 -->
    <template v-else>
      <section class="glass-filter-bar liquid-glass">
        <div class="filter-row">
          <el-input
            v-model="audit.keyword"
            size="small"
            placeholder="搜详情内容 / IP / 目标类型"
            clearable
            style="width: 230px"
            @keyup.enter="onAuditFilter"
            @clear="onAuditFilter"
          />
          <el-select
            v-model="audit.action"
            size="small"
            placeholder="全部动作类型"
            clearable
            style="width: 170px"
            @change="onAuditFilter"
          >
            <el-option v-for="(label, code) in ACTION_LABELS" :key="code" :label="label" :value="code" />
          </el-select>
          <el-date-picker
            v-model="audit.dateRange"
            size="small"
            type="daterange"
            value-format="YYYY-MM-DD"
            range-separator="至"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            style="width: 220px"
            @change="onAuditFilter"
          />
          <div class="filter-btns">
            <el-button size="small" type="primary" @click="onAuditFilter">查询</el-button>
            <el-button size="small" plain @click="resetAuditFilters">重置</el-button>
          </div>
        </div>
      </section>

      <el-card class="table-card">
        <el-table :data="auditRows" v-loading="auditLoading" stripe empty-text="暂无管理员审计日志">
          <el-table-column prop="id" label="ID" width="76" />
          <el-table-column label="操作类型" width="150">
            <template #default="{ row }">
              <el-tag size="small" :type="actionTagType(row.action)">
                {{ ACTION_LABELS[row.action] || row.action }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="目标对象" width="170">
            <template #default="{ row }">
              <span>{{ TARGET_LABELS[row.targetType] || row.targetType }} #{{ row.targetId }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="detail" label="操作详情" min-width="260" show-overflow-tooltip />
          <el-table-column prop="adminId" label="管理员ID" width="96" />
          <el-table-column prop="ip" label="来源 IP" width="136" />
          <el-table-column label="操作时间" width="160">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
        </el-table>

        <div class="pager">
          <el-pagination
            v-model:current-page="auditPage"
            :page-size="auditSize"
            :total="auditTotal"
            layout="total, prev, pager, next"
            @current-change="loadAudit"
          />
        </div>
      </el-card>
    </template>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted } from 'vue';
import { ElMessage } from 'element-plus';
import { formatDateTime, exportCsv } from '@waimai/shared';
import { apiOperationLogs, apiPlatformLogs } from '@/api';

const ROLE_LABELS: Record<string, string> = {
  USER: '顾客',
  MERCHANT: '商户',
  RIDER: '骑手',
  ADMIN: '管理员',
  GUEST: '访客',
};

const MODULE_LABELS: Record<string, string> = {
  AUTH: '账号认证',
  BROWSE: '浏览点击',
  ORDER: '订单交易',
  DELIVERY: '骑手履约',
  WALLET: '钱包资金',
  MARKETING: '竞价星选',
  IM_AI: '客服与AI',
  ADMIN: '后台治理',
  SYSTEM: '系统',
};

const ACTION_LABELS: Record<string, string> = {
  AUDIT_MERCHANT: '审核商户',
  AUDIT_RIDER: '审核骑手',
  CHANGE_USER_STATUS: '用户启停/封禁',
  REFUND_ORDER: '人工退款',
  DELETE_REVIEW: '删除违规评价',
  AUDIT_CAMPAIGN: '审核竞价计划',
};

const TARGET_LABELS: Record<string, string> = {
  MERCHANT: '商户',
  RIDER: '骑手',
  USER: '用户',
  ORDER: '订单',
  REVIEW: '评价',
  BID_CAMPAIGN: '竞价计划',
};

function roleTagType(role?: string): 'success' | 'warning' | 'danger' | 'info' | 'primary' {
  if (role === 'ADMIN') return 'danger';
  if (role === 'MERCHANT') return 'warning';
  if (role === 'RIDER') return 'success';
  if (role === 'USER') return 'primary';
  return 'info';
}

function moduleTagType(mod?: string): 'success' | 'warning' | 'danger' | 'info' | 'primary' {
  if (mod === 'ADMIN') return 'danger';
  if (mod === 'WALLET' || mod === 'MARKETING') return 'warning';
  if (mod === 'DELIVERY') return 'success';
  if (mod === 'ORDER' || mod === 'IM_AI') return 'primary';
  return 'info';
}

function actionTagType(code?: string): 'success' | 'warning' | 'danger' | 'info' | 'primary' {
  if (code === 'REFUND_ORDER' || code === 'DELETE_REVIEW') return 'danger';
  if (code === 'CHANGE_USER_STATUS') return 'warning';
  if (code === 'AUDIT_MERCHANT' || code === 'AUDIT_RIDER') return 'success';
  return 'primary';
}

const activeTab = ref<'platform' | 'audit'>('platform');
const exporting = ref(false);

/* ---------- Tab 1: 全平台行为日志 ---------- */
const pf = reactive({
  keyword: '',
  role: '',
  module: '',
  result: '',
  dateRange: null as [string, string] | null,
});
const pfRows = ref<any[]>([]);
const pfTotal = ref(0);
const pfPage = ref(1);
const pfSize = 20;
const pfLoading = ref(false);
const stats = ref<any>({ totalAll: 0, todayCount: 0, failCount: 0, roleCounts: {} });
let pfLoadSeq = 0;

async function loadPlatform() {
  const seq = ++pfLoadSeq;
  pfLoading.value = true;
  try {
    const res: any = await apiPlatformLogs({
      keyword: pf.keyword.trim() || undefined,
      role: pf.role || undefined,
      module: pf.module || undefined,
      result: pf.result || undefined,
      startDate: pf.dateRange?.[0] || undefined,
      endDate: pf.dateRange?.[1] || undefined,
      page: pfPage.value,
      size: pfSize,
    });
    if (seq !== pfLoadSeq) return;
    pfRows.value = res?.records || [];
    pfTotal.value = Number(res?.total || 0);
    if (res?.stats) stats.value = res.stats;
  } catch (e: any) {
    if (seq === pfLoadSeq) ElMessage.error(e?.message || '加载平台日志失败');
  } finally {
    if (seq === pfLoadSeq) pfLoading.value = false;
  }
}

function onPlatformFilter() {
  pfPage.value = 1;
  loadPlatform();
}

function resetPlatformFilters() {
  pf.keyword = '';
  pf.role = '';
  pf.module = '';
  pf.result = '';
  pf.dateRange = null;
  onPlatformFilter();
}

/* ---------- Tab 2: 管理员审计日志 ---------- */
const audit = reactive({
  keyword: '',
  action: '',
  dateRange: null as [string, string] | null,
});
const auditRows = ref<any[]>([]);
const auditTotal = ref(0);
const auditPage = ref(1);
const auditSize = 20;
const auditLoading = ref(false);
let auditLoadSeq = 0;

async function loadAudit() {
  const seq = ++auditLoadSeq;
  auditLoading.value = true;
  try {
    const res: any = await apiOperationLogs({
      action: audit.action || undefined,
      keyword: audit.keyword.trim() || undefined,
      startDate: audit.dateRange?.[0] || undefined,
      endDate: audit.dateRange?.[1] || undefined,
      page: auditPage.value,
      size: auditSize,
    });
    if (seq !== auditLoadSeq) return;
    auditRows.value = res?.records || [];
    auditTotal.value = Number(res?.total || 0);
  } catch (e: any) {
    if (seq === auditLoadSeq) ElMessage.error(e?.message || '加载审计日志失败');
  } finally {
    if (seq === auditLoadSeq) auditLoading.value = false;
  }
}

function onAuditFilter() {
  auditPage.value = 1;
  loadAudit();
}

function resetAuditFilters() {
  audit.keyword = '';
  audit.action = '';
  audit.dateRange = null;
  onAuditFilter();
}

function reloadCurrent() {
  if (activeTab.value === 'platform') loadPlatform();
  else loadAudit();
}

function onTabChange() {
  reloadCurrent();
}

async function onExport() {
  exporting.value = true;
  try {
    const now = new Date();
    const today = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`;
    if (activeTab.value === 'platform') {
      const res: any = await apiPlatformLogs({
        keyword: pf.keyword.trim() || undefined,
        role: pf.role || undefined,
        module: pf.module || undefined,
        result: pf.result || undefined,
        startDate: pf.dateRange?.[0] || undefined,
        endDate: pf.dateRange?.[1] || undefined,
        page: 1,
        size: 500,
      });
      const list = res?.records || [];
      const total = Number(res?.total || list.length);
      if (!list.length) {
        ElMessage.warning('当前筛选条件下暂无可导出的平台日志');
        return;
      }
      const headers = ['ID', '时间', '角色', '操作人', '业务模块', '动作码', '行为详情', '方法', '接口路径', '状态码', '耗时(ms)', '来源IP'];
      const data = list.map((r: any) => [
        r.id,
        formatDateTime(r.createdAt),
        ROLE_LABELS[r.actorRole] || r.actorRole,
        r.actorName || '匿名访客',
        MODULE_LABELS[r.module] || r.module,
        r.action || '',
        r.summary || '',
        r.method || '',
        r.path || '',
        r.statusCode ?? 200,
        r.durationMs ?? 0,
        r.ip || '',
      ]);
      exportCsv(`全平台行为日志_${today}.csv`, headers, data);
      if (total > list.length) {
        ElMessage.success(`已导出最新 ${list.length} 条（当前筛选共 ${total} 条，可缩小日期范围分批导出）`);
      } else {
        ElMessage.success(`已导出 ${list.length} 条全平台行为日志`);
      }
    } else {
      const res: any = await apiOperationLogs({
        action: audit.action || undefined,
        keyword: audit.keyword.trim() || undefined,
        startDate: audit.dateRange?.[0] || undefined,
        endDate: audit.dateRange?.[1] || undefined,
        page: 1,
        size: 500,
      });
      const list = res?.records || [];
      const total = Number(res?.total || list.length);
      if (!list.length) {
        ElMessage.warning('当前筛选条件下暂无可导出的审计日志');
        return;
      }
      const headers = ['ID', '操作类型', '目标类型', '目标ID', '详情', '管理员ID', '来源IP', '时间'];
      const data = list.map((r: any) => [
        r.id,
        ACTION_LABELS[r.action] || r.action,
        TARGET_LABELS[r.targetType] || r.targetType,
        r.targetId,
        r.detail || '',
        r.adminId,
        r.ip || '',
        formatDateTime(r.createdAt),
      ]);
      exportCsv(`管理员审计日志_${today}.csv`, headers, data);
      if (total > list.length) {
        ElMessage.success(`已导出最新 ${list.length} 条（当前筛选共 ${total} 条，可缩小日期范围分批导出）`);
      } else {
        ElMessage.success(`已导出 ${list.length} 条审计日志`);
      }
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '导出失败');
  } finally {
    exporting.value = false;
  }
}

onMounted(loadPlatform);
</script>

<style scoped>
.logs-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.head-left {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}
.head-title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--app-text-primary);
}
.head-sub {
  font-size: 13px;
  color: var(--app-text-secondary);
}
.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.stats-strip {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}
.stat-pill {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: 14px;
  padding: 10px 16px;
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 120px;
  box-shadow: var(--app-shadow-card);
}
.stat-pill--roles {
  flex: 1;
  min-width: 260px;
}
.sp-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}
.sp-val {
  font-size: 20px;
  font-weight: 700;
  color: var(--app-text-primary);
}
.sp-blue {
  color: var(--app-accent);
}
.sp-red {
  color: var(--el-color-danger);
}
.role-mini-list {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  margin-top: 2px;
}
.role-mini {
  font-size: 12px;
  color: var(--app-text-secondary);
}
.role-mini b {
  color: var(--app-text-primary);
  margin-left: 3px;
}

.glass-filter-bar {
  padding: 12px 14px;
  border-radius: 16px;
}
.filter-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.filter-btns {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-left: auto;
}

.table-card {
  border-radius: var(--app-radius-lg);
}

.actor-cell {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.actor-name {
  font-weight: 500;
  color: var(--app-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.summary-text {
  color: var(--app-text-primary);
  font-weight: 500;
}
.endpoint-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}
.http-method {
  font-weight: 700;
  font-size: 11px;
  padding: 1px 5px;
  border-radius: 5px;
  background: var(--app-bg-subtle);
  color: var(--app-text-secondary);
}
.http-method.m-get {
  color: #0284c7;
  background: rgba(2, 132, 199, 0.12);
}
.http-method.m-post {
  color: #16a34a;
  background: rgba(22, 163, 74, 0.12);
}
.http-method.m-put {
  color: #d97706;
  background: rgba(217, 119, 6, 0.14);
}
.http-method.m-delete {
  color: #dc2626;
  background: rgba(220, 38, 38, 0.12);
}
:global(html[data-theme="dark"]) .http-method.m-get,
:global(html.dark) .http-method.m-get {
  color: #38bdf8;
  background: rgba(56, 189, 248, 0.18);
}
:global(html[data-theme="dark"]) .http-method.m-post,
:global(html.dark) .http-method.m-post {
  color: #4ade80;
  background: rgba(74, 222, 128, 0.18);
}
:global(html[data-theme="dark"]) .http-method.m-put,
:global(html.dark) .http-method.m-put {
  color: #fbbf24;
  background: rgba(251, 191, 36, 0.20);
}
:global(html[data-theme="dark"]) .http-method.m-delete,
:global(html.dark) .http-method.m-delete {
  color: #f87171;
  background: rgba(248, 113, 113, 0.20);
}
.http-path {
  color: var(--app-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.http-ms {
  color: var(--app-text-tertiary);
  flex-shrink: 0;
}
.mono-dim {
  font-size: 12px;
  color: var(--app-text-secondary);
}
.pager {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
}
</style>
