<template>
  <div>
    <el-tabs v-model="activeTab" type="border-card">
      <!-- Tab 1：本周星选竞价大厅 -->
      <el-tab-pane label="本周星选竞价大厅" name="hall">
        <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; flex-wrap: wrap; gap: 8px">
          <div>
            <span style="font-weight: 600">本周实时出价榜（{{ weekKey || '—' }}）</span>
            <span style="color: #909399; font-size: 12.5px; margin-left: 10px">
              首页「本周星选」共 3 个展示位 · 价高者得 · 同价先到先得 · 每周一凌晨自动结算
            </span>
          </div>
          <el-button size="small" :loading="loadingHall" @click="loadHall">刷新</el-button>
        </div>

        <el-table :data="board" v-loading="loadingHall" empty-text="本周暂无商户出价" style="margin-bottom: 20px">
          <el-table-column prop="rank" label="排名" width="80" />
          <el-table-column prop="shopName" label="商家" min-width="180" />
          <el-table-column label="周出价（元）" width="140">
            <template #default="{ row }">¥{{ Number(row.amount || 0).toFixed(2) }}</template>
          </el-table-column>
          <el-table-column label="首次出价时间" width="170">
            <template #default="{ row }">{{ fmtTime(row.offerTime) }}</template>
          </el-table-column>
          <el-table-column label="展示位" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.onSlot" type="success" size="small">本周星选</el-tag>
              <el-tag v-else type="info" size="small">未上榜</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="营业状态" width="100">
            <template #default="{ row }">
              <el-tag v-if="row.open" type="success" size="small">营业中</el-tag>
              <el-tag v-else type="danger" size="small">未营业</el-tag>
            </template>
          </el-table-column>
        </el-table>

        <div style="font-weight: 600; margin-bottom: 10px">历史周中标存档</div>
        <el-table :data="history" v-loading="loadingHall" empty-text="暂无结算存档，每周一凌晨自动结算上一周榜单">
          <el-table-column prop="weekKey" label="周" width="120" />
          <el-table-column prop="rankNo" label="名次" width="80" />
          <el-table-column prop="shopName" label="中标商家" min-width="180" />
          <el-table-column label="中标价（元）" width="140">
            <template #default="{ row }">¥{{ Number(row.amount || 0).toFixed(2) }}</template>
          </el-table-column>
          <el-table-column label="结算时间" width="170">
            <template #default="{ row }">{{ fmtTime(row.settledAt) }}</template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- Tab 2：搜索关键词竞价审核 -->
      <el-tab-pane label="搜索关键词竞价审核" name="campaigns">
        <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; flex-wrap: wrap; gap: 8px">
          <div style="display: flex; gap: 8px; align-items: center; flex-wrap: wrap">
            <el-input
              v-model="campaignKw"
              placeholder="搜索投放关键词"
              clearable
              size="small"
              style="width: 200px"
              @keyup.enter="loadCampaigns"
              @clear="loadCampaigns"
            />
            <el-select
              v-model="campaignStatus"
              placeholder="全部状态"
              clearable
              size="small"
              style="width: 120px"
              @change="loadCampaigns"
            >
              <el-option label="投放中" :value="1" />
              <el-option label="已暂停/下架" :value="0" />
            </el-select>
            <el-button size="small" type="primary" @click="loadCampaigns">查询</el-button>
          </div>
          <span style="color: #909399; font-size: 12.5px">共 {{ campaigns.length }} 条关键词投放计划</span>
        </div>

        <el-table :data="campaigns" v-loading="loadingCampaigns" empty-text="暂无搜索关键词竞价计划">
          <el-table-column prop="id" label="ID" width="70" />
          <el-table-column prop="shopName" label="投放商家" min-width="150" show-overflow-tooltip />
          <el-table-column prop="keyword" label="关键词" min-width="130" />
          <el-table-column label="出价（元/点击）" width="130">
            <template #default="{ row }">¥{{ Number(row.bid || 0).toFixed(2) }}</template>
          </el-table-column>
          <el-table-column label="日预算 / 今日已耗" width="160">
            <template #default="{ row }">
              ¥{{ Number(row.dailyBudget || 0).toFixed(2) }} / ¥{{ Number(row.todaySpent || 0).toFixed(2) }}
            </template>
          </el-table-column>
          <el-table-column label="有效期" width="200">
            <template #default="{ row }">
              <span class="tabular-nums">{{ row.startDate && row.endDate ? (row.startDate + ' ~ ' + row.endDate) : '长期有效' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="campaignState(row).type" size="small">
                {{ campaignState(row).text }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="创建时间" width="160">
            <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="审核操作" width="150" fixed="right">
            <template #default="{ row }">
              <el-button
                v-if="row.status !== 1"
                size="small"
                type="success"
                :disabled="campaignState(row).expired"
                :loading="actingId === row.id"
                @click="auditCampaign(row, true)"
              >
                {{ campaignState(row).expired ? '已结束' : '通过恢复' }}
              </el-button>
              <el-button
                v-else
                size="small"
                type="danger"
                :disabled="campaignState(row).expired"
                :loading="actingId === row.id"
                @click="auditCampaign(row, false)"
              >
                {{ campaignState(row).expired ? '已结束' : '驳回下架' }}
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { apiBidHall, apiBidHallHistory, apiBidCampaigns, apiAuditCampaign } from '@/api';

const activeTab = ref('hall');
const weekKey = ref('');
const board = ref<any[]>([]);
const history = ref<any[]>([]);
const loadingHall = ref(false);

const campaigns = ref<any[]>([]);
const loadingCampaigns = ref(false);
const campaignKw = ref('');
const campaignStatus = ref<number | undefined>(undefined);
const actingId = ref<number | null>(null);

function todayStr() {
  const d = new Date();
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

function campaignState(row: any): { text: string; type: any; expired: boolean } {
  const today = todayStr();
  if (row.endDate && String(row.endDate) < today) {
    return { text: '已过期', type: 'warning', expired: true };
  }
  if (row.status !== 1) {
    return { text: '已下架', type: 'info', expired: false };
  }
  if (row.startDate && String(row.startDate) > today) {
    return { text: '未开始', type: 'info', expired: false };
  }
  return { text: '投放中', type: 'success', expired: false };
}

function fmtTime(v?: string) {
  if (!v) return '—';
  return String(v).replace('T', ' ').slice(0, 16);
}

async function loadHall() {
  loadingHall.value = true;
  try {
    const [hallData, histData]: any = await Promise.all([apiBidHall(), apiBidHallHistory()]);
    weekKey.value = hallData?.weekKey || '';
    board.value = hallData?.board || [];
    history.value = Array.isArray(histData) ? histData : [];
  } catch (e: any) {
    ElMessage.error(e?.message || '加载竞价大厅失败');
  } finally {
    loadingHall.value = false;
  }
}

async function loadCampaigns() {
  loadingCampaigns.value = true;
  try {
    const res: any = await apiBidCampaigns({
      status: campaignStatus.value,
      keyword: campaignKw.value.trim() || undefined,
    });
    campaigns.value = res?.records || [];
  } catch (e: any) {
    ElMessage.error(e?.message || '加载关键词投放失败');
  } finally {
    loadingCampaigns.value = false;
  }
}

async function auditCampaign(row: any, pass: boolean) {
  try {
    await ElMessageBox.confirm(
      pass
        ? `确认审核通过并恢复「${row.shopName}」的关键词「${row.keyword}」投放吗？`
        : `确认驳回并下架「${row.shopName}」的关键词「${row.keyword}」投放吗？`,
      pass ? '通过投放' : '下架投放',
      { type: pass ? 'info' : 'warning' },
    );
  } catch {
    return;
  }
  actingId.value = row.id;
  try {
    await apiAuditCampaign(row.id, pass);
    ElMessage.success(pass ? '已通过恢复投放' : '已驳回下架');
    await loadCampaigns();
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    actingId.value = null;
  }
}

onMounted(() => {
  loadHall();
  loadCampaigns();
});
</script>
