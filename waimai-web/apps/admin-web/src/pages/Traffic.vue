<template>
  <div class="traffic-page" v-loading="loading">
    <!-- 顶部筛选栏：全平台 / 单店下钻 + 周期切换 -->
    <div class="toolbar">
      <div class="toolbar-left">
        <el-select
          v-model="selectedMerchantId"
          placeholder="全部店铺（全平台汇总）"
          clearable
          filterable
          style="width: 240px"
          @change="onMerchantChange"
        >
          <el-option
            v-for="m in merchantOptions"
            :key="m.id"
            :label="m.shopName"
            :value="m.id"
          />
        </el-select>

        <el-radio-group v-model="days" size="small" @change="load">
          <el-radio-button :value="1">今日</el-radio-button>
          <el-radio-button :value="7">近 7 天</el-radio-button>
          <el-radio-button :value="30">近 30 天</el-radio-button>
        </el-radio-group>

        <span class="date-range" v-if="overview.startDate">
          {{ overview.merchantName ? `当前店铺：${overview.merchantName} · ` : '全平台汇总 · ' }}
          {{ overview.startDate }} 至 {{ overview.endDate }}
        </span>
      </div>

      <div class="toolbar-right">
        <el-button v-if="selectedMerchantId" size="small" plain @click="clearShop">返回全平台</el-button>
        <el-button size="small" type="primary" :loading="loading" @click="load">刷新数据</el-button>
      </div>
    </div>

    <!-- 5 项核心指标 -->
    <div class="kpi-grid">
      <div class="kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">店外曝光人数</span>
          <span class="kpi-icon" style="background: rgba(0, 122, 255, 0.1); color: #007aff">
            <el-icon :size="16"><View /></el-icon>
          </span>
        </div>
        <div class="kpi-value tabular-nums">{{ fmtInt(summary.impressionUv) }}</div>
        <div class="kpi-sub tabular-nums">曝光次数 {{ fmtInt(summary.impressions) }} 次</div>
      </div>

      <div class="kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">点进店铺人数</span>
          <span class="kpi-icon" style="background: rgba(88, 86, 214, 0.1); color: #5856d6">
            <el-icon :size="16"><Shop /></el-icon>
          </span>
        </div>
        <div class="kpi-value tabular-nums" style="color: #007aff">{{ fmtInt(summary.enterUv) }}</div>
        <div class="kpi-sub tabular-nums">
          进店 {{ fmtInt(summary.enters) }} 次 · 曝光进店率 <b>{{ fmtPct(summary.enterRate) }}</b>
        </div>
      </div>

      <div class="kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">进店后购买率</span>
          <span class="kpi-icon" style="background: rgba(40, 167, 69, 0.11); color: #28a745">
            <el-icon :size="16"><ShoppingBag /></el-icon>
          </span>
        </div>
        <div class="kpi-value tabular-nums" style="color: #28a745">{{ fmtPct(summary.purchaseRate) }}</div>
        <div class="kpi-sub tabular-nums">
          下单 {{ fmtInt(summary.buyerUv) }} 人 · {{ fmtInt(summary.orderCount) }} 笔有效订单
        </div>
      </div>

      <div class="kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">有效成交额 (GMV)</span>
          <span class="kpi-icon" style="background: rgba(255, 149, 0, 0.12); color: #ff9500">
            <el-icon :size="16"><Money /></el-icon>
          </span>
        </div>
        <div class="kpi-value tabular-nums">¥{{ money(summary.gmv) }}</div>
        <div class="kpi-sub tabular-nums">客单价 ¥{{ money(summary.avgOrderAmount) }}</div>
      </div>

      <div class="kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">竞价投流 ROI</span>
          <span class="kpi-icon" style="background: rgba(255, 59, 48, 0.1); color: #ff3b30">
            <el-icon :size="16"><TrendCharts /></el-icon>
          </span>
        </div>
        <div class="kpi-value tabular-nums" style="color: #5856d6">
          {{ bidRoi.roi != null ? `${Number(bidRoi.roi).toFixed(2)}x` : '—' }}
        </div>
        <div class="kpi-sub tabular-nums">
          投流成交 ¥{{ money(bidRoi.paidGmv) }} / 投入 ¥{{ money(bidRoi.estimatedCost) }}
        </div>
      </div>
    </div>

    <!-- 趋势图 + 四步转化漏斗 -->
    <el-row :gutter="18">
      <el-col :span="15" :xs="24">
        <el-card>
          <template #header>
            <div class="card-hd">
              <span>曝光 / 进店 / 下单趋势</span>
              <span class="hd-tip">{{ days === 1 ? '按小时统计' : `近 ${days} 天走势` }}</span>
            </div>
          </template>
          <div ref="trendRef" style="height: 290px"></div>
        </el-card>
      </el-col>

      <el-col :span="9" :xs="24">
        <el-card style="height: 100%">
          <template #header>
            <div class="card-hd">
              <span>平台流量转化漏斗</span>
              <span class="hd-tip">总转化率 {{ fmtPct(summary.overallRate) }}</span>
            </div>
          </template>
          <div class="funnel-list">
            <div class="funnel-item" v-for="(f, idx) in funnel" :key="f.step">
              <div class="funnel-meta">
                <span class="funnel-name">{{ f.step }}</span>
                <span class="funnel-nums tabular-nums">
                  <b>{{ fmtInt(f.uv) }}</b> 人
                  <span class="funnel-pv">（{{ fmtInt(f.pv) }} 次）</span>
                </span>
              </div>
              <div class="funnel-track">
                <div
                  class="funnel-fill"
                  :style="{ width: funnelWidth(f.uv, idx) + '%', background: FUNNEL_COLORS[idx] }"
                ></div>
              </div>
              <div class="funnel-rate tabular-nums">
                <span v-if="idx === 0">流量入口基准</span>
                <span v-else-if="idx === 1">曝光 → 进店率：<b>{{ fmtPct(f.rate) }}</b></span>
                <span v-else-if="idx === 2">进店 → 加购率：<b>{{ fmtPct(f.rate) }}</b></span>
                <span v-else>进店 → 购买率：<b>{{ fmtPct(f.rate) }}</b></span>
              </div>
            </div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <!-- 进店方式与渠道分布 -->
    <el-card>
      <template #header>
        <div class="card-hd">
          <span>进店方式与流量来源分布</span>
          <span class="hd-tip">大厅列表、星选竞价、自然搜索、搜索竞价广告、爆品推荐、AI 助手</span>
        </div>
      </template>
      <el-table :data="channels">
        <el-table-column label="流量来源" min-width="170">
          <template #default="{ row }">
            <div class="source-cell">
              <span class="source-dot" :style="{ background: sourceColor(row.source) }"></span>
              <span class="source-name">{{ row.label }}</span>
              <el-tag v-if="row.isPaid" size="small" type="warning">竞价投流</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="店外曝光（人 / 次）" width="150">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.impressionUv }} / {{ row.impressions }}</span>
          </template>
        </el-table-column>
        <el-table-column label="进店浏览（人 / 次）" width="150">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600">{{ row.enterUv }} / {{ row.enters }}</span>
          </template>
        </el-table-column>
        <el-table-column label="进店占比" min-width="160">
          <template #default="{ row }">
            <div class="bar-cell">
              <div class="mini-track">
                <div class="mini-fill" :style="{ width: row.enterShare + '%', background: sourceColor(row.source) }"></div>
              </div>
              <span class="tabular-nums bar-num">{{ fmtPct(row.enterShare) }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="曝光进店率" width="110">
          <template #default="{ row }">
            <span class="tabular-nums">{{ fmtPct(row.ctr) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="下单数" width="90">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.orderCount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="进店购买率" width="115">
          <template #default="{ row }">
            <el-tag size="small" :type="row.purchaseRate >= 20 ? 'success' : row.purchaseRate > 0 ? 'primary' : 'info'">
              {{ fmtPct(row.purchaseRate) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="带来 GMV" width="120" align="right">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600">¥{{ money(row.gmv) }}</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 全平台店铺流量与转化排行 -->
    <el-card>
      <template #header>
        <div class="card-hd">
          <span>各店铺流量与转化排行</span>
          <span class="hd-tip">点击「查看详情」可下钻分析该店来源渠道、竞价收益与菜品购买率</span>
        </div>
      </template>
      <el-table :data="merchantRanking" empty-text="暂无店铺数据">
        <el-table-column prop="shopName" label="店铺名称" min-width="160" />
        <el-table-column label="店外曝光（人 / 次）" width="150">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.impressionUv }} / {{ row.impressions }}</span>
          </template>
        </el-table-column>
        <el-table-column label="进店浏览（人 / 次）" width="150">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600">{{ row.enterUv }} / {{ row.enters }}</span>
          </template>
        </el-table-column>
        <el-table-column label="曝光进店率" width="110">
          <template #default="{ row }">
            <span class="tabular-nums">{{ fmtPct(row.enterRate) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="topSource" label="主力进店来源" min-width="135" />
        <el-table-column label="订单数" width="90">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.orderCount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="进店购买率" width="115">
          <template #default="{ row }">
            <el-tag size="small" :type="row.purchaseRate >= 20 ? 'success' : row.purchaseRate > 0 ? 'primary' : 'info'">
              {{ fmtPct(row.purchaseRate) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="成交额 GMV" width="120" align="right">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600; color: #007aff">¥{{ money(row.gmv) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="105" align="right">
          <template #default="{ row }">
            <el-button
              size="small"
              :type="selectedMerchantId === row.merchantId ? 'primary' : 'default'"
              plain
              @click="selectShop(row.merchantId)"
            >
              {{ selectedMerchantId === row.merchantId ? '已选中' : '查看详情' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 商品购买率排行 -->
    <el-card>
      <template #header>
        <div class="card-hd">
          <span>{{ overview.merchantName ? `${overview.merchantName} · 商品购买率` : '全平台热销商品购买率 Top 20' }}</span>
          <span class="hd-tip">进店购买率 = 购买该商品人数 ÷ 统计范围内进店总人数</span>
        </div>
      </template>
      <el-table :data="dishes" empty-text="暂无商品数据">
        <el-table-column prop="dishName" label="商品名称" min-width="160" />
        <el-table-column v-if="!selectedMerchantId" prop="merchantName" label="所属店铺" min-width="140" />
        <el-table-column label="售价" width="100">
          <template #default="{ row }">
            <span class="tabular-nums">¥{{ money(row.price) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="加购（人 / 次）" width="130">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.cartAddUv }} / {{ row.cartAddCount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="购买人数 / 份数" width="140">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600">{{ row.buyerUv }} 人 / {{ row.orderQty }} 份</span>
          </template>
        </el-table-column>
        <el-table-column label="进店购买率" min-width="165">
          <template #default="{ row }">
            <div class="bar-cell">
              <div class="mini-track">
                <div class="mini-fill" :style="{ width: Math.min(100, row.shopPurchaseRate) + '%', background: '#28a745' }"></div>
              </div>
              <span class="tabular-nums bar-num">{{ fmtPct(row.shopPurchaseRate) }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="加购下单率" width="115">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.cartToOrderRate != null ? fmtPct(row.cartToOrderRate) : '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="销售额" width="120" align="right">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 600">¥{{ money(row.salesAmount) }}</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { useTrafficPanel } from '@waimai/shared/src/useTrafficPanel';
import { apiTrafficOverview } from '@/api';

const route = useRoute();
const router = useRouter();
const initialMid = route.query.merchantId ? Number(route.query.merchantId) : undefined;
const selectedMerchantId = ref<number | undefined>(
  initialMid && Number.isFinite(initialMid) ? initialMid : undefined
);
const FUNNEL_COLORS = ['#007aff', '#5856d6', '#ff9500', '#28a745'];

const {
  days, loading, overview, trendRef, summary, funnel, channels, dishes, bidRoi,
  sourceColor, fmtInt, money, fmtPct, funnelWidth, load,
} = useTrafficPanel({
  fetchOverview: (d) => apiTrafficOverview(d, selectedMerchantId.value),
  onError: (msg) => ElMessage.error(msg),
  palette: {
    impressions: '#007aff',
    impressionsAreaStart: 'rgba(0, 122, 255, 0.2)',
    impressionsAreaEnd: 'rgba(0, 122, 255, 0.0)',
    enters: '#5856d6',
    orders: '#28a745',
  },
});

const merchantOptions = computed<any[]>(() => overview.value?.merchantOptions || []);
const merchantRanking = computed<any[]>(() => overview.value?.merchantRanking || []);

function syncMerchant(val: number | undefined) {
  selectedMerchantId.value = val;
  const nextQuery = { ...route.query };
  if (val != null) nextQuery.merchantId = String(val);
  else delete nextQuery.merchantId;
  router.replace({ query: nextQuery });
  load();
}

const onMerchantChange = (val: number | undefined) => syncMerchant(val);
const selectShop = (id: number) => syncMerchant(id);
const clearShop = () => syncMerchant(undefined);

watch(
  () => route.query.merchantId,
  (val) => {
    const nextMid = val ? Number(val) : undefined;
    const normalized = nextMid && Number.isFinite(nextMid) ? nextMid : undefined;
    if (normalized !== selectedMerchantId.value) {
      selectedMerchantId.value = normalized;
      load();
    }
  },
);
</script>

<style scoped>
@import '@waimai/shared/src/styles/traffic-panel.css';
</style>
