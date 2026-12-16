<template>
  <div class="bid-admin-page">
    <el-tabs v-model="activeTab" type="border-card">
      <!-- Tab 1：本周当选与下周竞选（按城市独立分榜） -->
      <el-tab-pane label="本周当选与下周竞选" name="hall">
        <div class="bar-head">
          <div class="bar-left">
            <span class="sec-heading">按城市评选前 {{ slots }} 名</span>
            <el-select
              v-model="selectedCity"
              size="small"
              clearable
              placeholder="全部城市"
              style="width: 150px"
              @change="onCityChange"
            >
              <el-option v-for="c in cities" :key="c" :label="c" :value="c" />
            </el-select>
            <span class="sec-hint">
              本周当选（{{ currentWeekKey || '—' }}）已生效 · 商户出价仅竞选下周（{{ nextWeekKey || '—' }}）且互相保密
            </span>
          </div>
          <el-button size="small" :loading="loadingHall" @click="loadHall">刷新</el-button>
        </div>

        <!-- 本周当选名单 -->
        <div class="sub-heading">本周当选名单（{{ currentWeekKey || '—' }}）</div>
        <el-table :data="currentWinners" v-loading="loadingHall" empty-text="当前城市本周暂无当选门店" style="margin-bottom: 20px">
          <el-table-column prop="city" label="城市" width="110">
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{ row.city || '默认城市' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="rankNo" label="名次" width="80">
            <template #default="{ row }">第 {{ row.rankNo }} 名</template>
          </el-table-column>
          <el-table-column prop="shopName" label="当选商家" min-width="180" />
          <el-table-column label="中标价（元）" width="130">
            <template #default="{ row }">
              <span class="tabular-nums">¥{{ Number(row.amount || 0).toFixed(2) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="招牌菜配置" width="130">
            <template #default="{ row }">
              <el-tag size="small" :type="row.customShowcaseCount > 0 ? 'primary' : 'info'">
                {{ row.customShowcaseCount > 0 ? `自选 ${row.customShowcaseCount} 道` : '默认销量最高' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="营业状态" width="100">
            <template #default="{ row }">
              <el-tag v-if="row.open" type="success" size="small">营业中</el-tag>
              <el-tag v-else type="danger" size="small">未营业</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="生效时间" width="165">
            <template #default="{ row }">{{ fmtTime(row.settledAt) }}</template>
          </el-table-column>
        </el-table>

        <!-- 下周实时竞选榜（管理端可见完整报价） -->
        <div class="sub-heading">下周密封竞选实时榜（{{ nextWeekKey || '—' }} · 管理端审计可见报价）</div>
        <el-table :data="nextBoard" v-loading="loadingHall" empty-text="下周暂无商户出价" style="margin-bottom: 20px">
          <el-table-column prop="city" label="城市" width="110">
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{ row.city || '默认城市' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="rank" label="同城排名" width="95">
            <template #default="{ row }">第 {{ row.rank }} 名</template>
          </el-table-column>
          <el-table-column prop="shopName" label="参选商家" min-width="180" />
          <el-table-column label="下周出价（元）" width="140">
            <template #default="{ row }">
              <span class="tabular-nums" style="font-weight: 700">¥{{ Number(row.amount || 0).toFixed(2) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="首次出价时间" width="165">
            <template #default="{ row }">{{ fmtTime(row.offerTime) }}</template>
          </el-table-column>
          <el-table-column label="预计席位" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.onSlot" type="success" size="small">预计入围</el-tag>
              <el-tag v-else type="info" size="small">暂未入围</el-tag>
            </template>
          </el-table-column>
        </el-table>

        <!-- 历史周存档 -->
        <div class="sub-heading">历史周当选存档</div>
        <el-table :data="history" v-loading="loadingHall" empty-text="暂无结算存档，每周一凌晨自动按城市结算">
          <el-table-column prop="weekKey" label="周" width="115" />
          <el-table-column prop="city" label="城市" width="110">
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{ row.city || '默认城市' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="rankNo" label="名次" width="80" />
          <el-table-column prop="shopName" label="当选商家" min-width="180" />
          <el-table-column label="中标价（元）" width="130">
            <template #default="{ row }">¥{{ Number(row.amount || 0).toFixed(2) }}</template>
          </el-table-column>
          <el-table-column label="结算时间" width="165">
            <template #default="{ row }">{{ fmtTime(row.settledAt) }}</template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- Tab 2：星选渠道转化数据统计 -->
      <el-tab-pane label="星选渠道转化统计" name="analytics">
        <div class="bar-head">
          <div class="bar-left">
            <el-radio-group v-model="analyticsDays" size="small" @change="loadAnalytics">
              <el-radio-button :value="7">近 7 天</el-radio-button>
              <el-radio-button :value="14">近 14 天</el-radio-button>
              <el-radio-button :value="30">近 30 天</el-radio-button>
            </el-radio-group>
            <el-select
              v-model="selectedCity"
              size="small"
              clearable
              placeholder="全部城市"
              style="width: 150px"
              @change="onCityChange"
            >
              <el-option v-for="c in cities" :key="c" :label="c" :value="c" />
            </el-select>
          </div>
          <el-button size="small" type="primary" plain :loading="loadingAnalytics" @click="loadAnalytics">刷新统计</el-button>
        </div>

        <div class="kpi-grid" v-loading="loadingAnalytics">
          <div class="kpi-card">
            <span class="kpi-label">星选曝光人数（UV）</span>
            <strong class="kpi-val tabular-nums">{{ starSummary.impressionUv ?? 0 }}</strong>
            <span class="kpi-sub tabular-nums">曝光次数 {{ starSummary.impressionPv ?? 0 }}</span>
          </div>
          <div class="kpi-card">
            <span class="kpi-label">星选点击进入人数（UV）</span>
            <strong class="kpi-val kpi-val--accent tabular-nums">{{ starSummary.enterUv ?? 0 }}</strong>
            <span class="kpi-sub tabular-nums">进入次数 {{ starSummary.enterPv ?? 0 }} · 点击率 {{ starSummary.ctr ?? 0 }}%</span>
          </div>
          <div class="kpi-card">
            <span class="kpi-label">星选加购人数（UV）</span>
            <strong class="kpi-val tabular-nums">{{ starSummary.cartAddUv ?? 0 }}</strong>
            <span class="kpi-sub tabular-nums">进店加购率 {{ starSummary.enterToCartRate ?? 0 }}%</span>
          </div>
          <div class="kpi-card">
            <span class="kpi-label">星选成交订单 / 人数</span>
            <strong class="kpi-val tabular-nums">{{ starSummary.orderCount ?? 0 }} 单</strong>
            <span class="kpi-sub tabular-nums">成交人数 {{ starSummary.orderUv ?? 0 }} · GMV ¥{{ Number(starSummary.gmv || 0).toFixed(2) }}</span>
          </div>
          <div class="kpi-card">
            <span class="kpi-label">进店 → 下单转化率</span>
            <strong class="kpi-val kpi-val--green tabular-nums">{{ starSummary.enterToOrderRate ?? 0 }}%</strong>
            <span class="kpi-sub tabular-nums">曝光综合转化 {{ starSummary.impressionToOrderRate ?? 0 }}%</span>
          </div>
        </div>

        <div class="sub-heading" style="margin-top: 18px">各星选门店渠道转化明细</div>
        <el-table :data="starByMerchant" v-loading="loadingAnalytics" empty-text="统计周期内暂无星选渠道点击与转化数据">
          <el-table-column prop="city" label="城市" width="105">
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{ row.city || '默认城市' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="shopName" label="商家" min-width="160" />
          <el-table-column prop="impressionUv" label="曝光人数" width="95" align="right" />
          <el-table-column prop="enterUv" label="点击进入人数" width="115" align="right">
            <template #default="{ row }">
              <b class="tabular-nums" style="color: var(--app-accent)">{{ row.enterUv }}</b>
            </template>
          </el-table-column>
          <el-table-column prop="enterPv" label="进入次数" width="95" align="right" />
          <el-table-column label="点击率" width="90" align="right">
            <template #default="{ row }">{{ row.ctr }}%</template>
          </el-table-column>
          <el-table-column prop="cartAddUv" label="加购人数" width="95" align="right" />
          <el-table-column prop="orderCount" label="成交单数" width="95" align="right" />
          <el-table-column label="进店转化率" width="105" align="right">
            <template #default="{ row }">
              <b class="tabular-nums" style="color: var(--el-color-success)">{{ row.enterToOrderRate }}%</b>
            </template>
          </el-table-column>
          <el-table-column label="星选 GMV" width="115" align="right">
            <template #default="{ row }">¥{{ Number(row.gmv || 0).toFixed(2) }}</template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- Tab 3：搜索关键词竞价审核 -->
      <el-tab-pane label="搜索关键词竞价审核" name="campaigns">
        <div class="bar-head">
          <div class="bar-left">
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
          <span class="sec-hint">共 {{ campaigns.length }} 条关键词投放计划</span>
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
import {
  apiBidHall,
  apiBidHallHistory,
  apiBidHallAnalytics,
  apiBidCampaigns,
  apiAuditCampaign,
} from '@/api';

const activeTab = ref('hall');
const currentWeekKey = ref('');
const nextWeekKey = ref('');
const slots = ref(3);
const cities = ref<string[]>([]);
const selectedCity = ref('');
const currentWinners = ref<any[]>([]);
const nextBoard = ref<any[]>([]);
const history = ref<any[]>([]);
const loadingHall = ref(false);

const analyticsDays = ref(7);
const loadingAnalytics = ref(false);
const starSummary = ref<any>({});
const starByMerchant = ref<any[]>([]);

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

function onCityChange() {
  loadHall();
  loadAnalytics();
}

async function loadHall() {
  loadingHall.value = true;
  try {
    const cityParam = selectedCity.value || undefined;
    const [hallData, histData]: any = await Promise.all([
      apiBidHall(cityParam),
      apiBidHallHistory(cityParam),
    ]);
    currentWeekKey.value = hallData?.currentWeekKey || hallData?.weekKey || '';
    nextWeekKey.value = hallData?.nextWeekKey || '';
    if (hallData?.slots != null) slots.value = Number(hallData.slots) || 3;
    if (Array.isArray(hallData?.cities)) cities.value = hallData.cities;
    currentWinners.value = Array.isArray(hallData?.currentWinners) ? hallData.currentWinners : [];
    nextBoard.value = Array.isArray(hallData?.nextBoard) ? hallData.nextBoard : [];
    history.value = Array.isArray(histData) ? histData : [];
  } catch (e: any) {
    ElMessage.error(e?.message || '加载本周当选数据失败');
  } finally {
    loadingHall.value = false;
  }
}

async function loadAnalytics() {
  loadingAnalytics.value = true;
  try {
    const res: any = await apiBidHallAnalytics(analyticsDays.value, selectedCity.value || undefined);
    starSummary.value = res?.summary || {};
    starByMerchant.value = Array.isArray(res?.byMerchant) ? res.byMerchant : [];
  } catch (e: any) {
    ElMessage.error(e?.message || '加载星选渠道转化统计失败');
  } finally {
    loadingAnalytics.value = false;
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
  loadAnalytics();
  loadCampaigns();
});
</script>

<style scoped>
.bar-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 14px;
  flex-wrap: wrap;
  gap: 10px;
}

.bar-left {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.sec-heading {
  font-weight: 700;
  font-size: 14.5px;
  color: var(--app-text-primary);
}

.sec-hint {
  color: var(--app-text-secondary);
  font-size: 12.5px;
}

.sub-heading {
  font-weight: 700;
  font-size: 14px;
  color: var(--app-text-primary);
  margin-bottom: 10px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(175px, 1fr));
  gap: 12px;
}

.kpi-card {
  padding: 14px 16px;
  border-radius: 16px;
  background: var(--app-bg-subtle);
  border: 1px solid var(--app-separator);
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.kpi-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.kpi-val {
  font-size: 24px;
  font-weight: 800;
  color: var(--app-text-primary);
}

.kpi-val--accent {
  color: var(--app-accent);
}

.kpi-val--green {
  color: var(--el-color-success);
}

.kpi-sub {
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}
</style>
