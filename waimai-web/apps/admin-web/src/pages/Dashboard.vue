<template>
  <div class="dashboard">
    <div class="kpi-grid">
      <div class="stat-card" v-for="c in stats" :key="c.label">
        <div class="stat-top">
          <span class="stat-label">{{ c.label }}</span>
          <span class="stat-icon" :style="{ background: c.bg, color: c.color }">
            <el-icon :size="16"><component :is="c.icon" /></el-icon>
          </span>
        </div>
        <div class="stat-value tabular-nums" :style="{ color: c.highlight ? c.color : undefined }">
          {{ c.value }}
        </div>
      </div>
    </div>

    <el-row :gutter="18" class="section-row">
      <el-col :span="14" :xs="24">
        <el-card>
          <template #header>订单量趋势（近 7 天）</template>
          <div ref="trendRef" style="height: 300px"></div>
        </el-card>
      </el-col>
      <el-col :span="10" :xs="24">
        <el-card style="height: 100%">
          <template #header>GMV 概览</template>
          <div class="gmv-list">
            <div class="gmv-item" v-for="(v, k) in gmv" :key="k">
              <span class="gmv-label">{{ gmvLabel(String(k)) }}</span>
              <span class="gmv-value tabular-nums">¥{{ money(v) }}</span>
            </div>
            <el-empty v-if="!Object.keys(gmv).length" description="暂无数据" :image-size="64" />
          </div>
        </el-card>
      </el-col>
    </el-row>

    <!-- 收入构成：平台 / 商家 / 骑手（今日 · 本月 · 累计） -->
    <el-row :gutter="18" class="section-row">
      <el-col :span="24">
        <el-card>
          <template #header>
            <div class="hd">
              <span>收入构成（今日 · 本月 · 累计）</span>
              <div style="display:flex;gap:8px;">
                <el-button size="small" type="success" plain @click="$router.push('/screen')">进入全屏大屏</el-button>
                <el-button size="small" type="primary" plain @click="$router.push('/income')">查看收入结算</el-button>
              </div>
            </div>
          </template>
          <div class="income-grid">
            <div class="income-tile" v-for="r in incomeRows" :key="r.label">
              <div class="income-title">{{ r.label }}</div>
              <div class="income-today tabular-nums">
                <span class="income-tag">今日</span>
                <b>¥{{ money(r.today) }}</b>
              </div>
              <div class="income-sub tabular-nums">
                <span>本月 ¥{{ money(r.month) }}</span>
                <span class="dot">·</span>
                <span>累计 ¥{{ money(r.total) }}</span>
              </div>
            </div>
          </div>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted, nextTick } from 'vue';
import * as echarts from 'echarts';
import { subscribeTheme } from '@waimai/shared';
import { apiDashboard } from '@/api';

const stats = ref([
  { label: '用户总数', value: '0', icon: 'User', color: '#007aff', bg: 'rgba(0, 122, 255, 0.1)', highlight: false },
  { label: '商户总数', value: '0', icon: 'Shop', color: '#ff9500', bg: 'rgba(255, 149, 0, 0.12)', highlight: false },
  { label: '订单总数', value: '0', icon: 'List', color: '#5856d6', bg: 'rgba(88, 86, 214, 0.1)', highlight: true },
  { label: '骑手上线', value: '0', icon: 'Van', color: '#28a745', bg: 'rgba(40, 167, 69, 0.1)', highlight: false },
  { label: '空闲 / 配送中', value: '0 / 0', icon: 'Odometer', color: '#007aff', bg: 'rgba(0, 122, 255, 0.09)', highlight: false },
]);
const gmv = ref<any>({});
const trendRef = ref<any>(null);
/** ECharts 实例句柄：重复进入要 dispose，卸载也要 dispose */
let chart: any = null;
let trendData: any[] = [];
let unsubTheme: (() => void) | null = null;
/** 收入构成三行：平台 / 商家 / 骑手 */
const incomeRows = ref<any[]>([]);

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

function buildIncomeRows(income: any) {
  const t = income?.today || {};
  const mo = income?.month || {};
  const all = income?.total || {};
  return [
    { label: '平台抽成收入', today: t.platformIncome, month: mo.platformIncome, total: all.platformIncome },
    { label: '商家实收', today: t.merchantIncome, month: mo.merchantIncome, total: all.merchantIncome },
    { label: '骑手配送收入', today: t.riderIncome, month: mo.riderIncome, total: all.riderIncome },
  ];
}

function gmvLabel(k: string) {
  return { today: '今日 GMV', week: '近 7 天 GMV', month: '本月 GMV' }[k] || k;
}

function renderTrendChart() {
  if (!trendRef.value) return;
  if (chart) chart.dispose();
  chart = echarts.init(trendRef.value);
  const isDark =
    typeof document !== 'undefined' &&
    (document.documentElement.getAttribute('data-theme') === 'dark' ||
      document.documentElement.classList.contains('dark'));
  const axisLabelColor = isDark ? '#a1a1aa' : '#6e6e73';
  const yLabelColor = isDark ? 'rgba(161, 161, 170, 0.82)' : '#8e8e93';
  const axisLineColor = isDark ? 'rgba(255, 255, 255, 0.16)' : 'rgba(60, 60, 67, 0.14)';
  const splitLineColor = isDark ? 'rgba(255, 255, 255, 0.08)' : 'rgba(60, 60, 67, 0.08)';
  const dates = trendData.map((t: any) => String(t?.date || '').slice(5));
  const counts = trendData.map((t: any) => t.count);
  chart.setOption({
    grid: { top: 20, right: 16, bottom: 26, left: 36 },
    tooltip: {
      trigger: 'axis',
      backgroundColor: isDark ? 'rgba(28, 28, 30, 0.94)' : 'rgba(255, 255, 255, 0.94)',
      borderColor: axisLineColor,
      textStyle: { color: isDark ? '#f5f5f7' : '#1d1d1f', fontSize: 13 },
    },
    xAxis: {
      type: 'category',
      data: dates,
      axisLine: { lineStyle: { color: axisLineColor } },
      axisLabel: { color: axisLabelColor, fontSize: 12 },
    },
    yAxis: {
      type: 'value',
      splitLine: { lineStyle: { color: splitLineColor, type: 'dashed' } },
      axisLabel: { color: yLabelColor, fontSize: 12 },
    },
    series: [
      {
        type: 'line',
        data: counts,
        smooth: true,
        symbolSize: 7,
        lineStyle: { color: '#007aff', width: 2.5 },
        itemStyle: { color: '#007aff' },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(0, 122, 255, 0.22)' },
            { offset: 1, color: 'rgba(0, 122, 255, 0.0)' },
          ]),
        },
      },
    ],
  });
}

let unmounted = false;

onMounted(async () => {
  unmounted = false;
  window.addEventListener('resize', onResize);
  unsubTheme = subscribeTheme(() => {
    if (!unmounted) renderTrendChart();
  });
  try {
    const data: any = await apiDashboard();
    if (unmounted) return;
    stats.value[0].value = String(data.userCount || 0);
    stats.value[1].value = String(data.merchantCount || 0);
    stats.value[2].value = String(data.orderCount || 0);
    stats.value[3].value = String(data.riderOnline || 0);
    stats.value[4].value = `${data.riderIdle || 0} / ${data.riderBusy || 0}`;
    gmv.value = data.gmv || {};
    incomeRows.value = buildIncomeRows(data.income);
    trendData = Array.isArray(data.orderTrend) ? data.orderTrend : [];

    await nextTick();
    if (unmounted) return;
    renderTrendChart();
  } catch {}
});

function onResize() {
  chart?.resize();
}

onUnmounted(() => {
  unmounted = true;
  unsubTheme?.();
  unsubTheme = null;
  window.removeEventListener('resize', onResize);
  chart?.dispose();
  chart = null;
});
</script>

<style scoped>
.dashboard {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 16px;
}

@media (max-width: 1200px) {
  .kpi-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 768px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.stat-card {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  padding: 18px 20px;
  box-shadow: var(--app-shadow-card);
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}

.stat-card:hover {
  transform: translateY(-1px);
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.045);
}

.stat-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.stat-label {
  color: var(--app-text-secondary);
  font-size: 13px;
  font-weight: 500;
}

.stat-icon {
  width: 32px;
  height: 32px;
  border-radius: 9px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.stat-value {
  font-size: 26px;
  font-weight: 700;
  margin-top: 12px;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
}

.hd {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.gmv-list {
  display: flex;
  flex-direction: column;
}

.gmv-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 18px 4px;
  border-bottom: 1px solid var(--app-separator);
  font-size: 14.5px;
}

.gmv-item:last-child {
  border-bottom: none;
}

.gmv-label {
  color: var(--app-text-secondary);
  font-weight: 500;
}

.gmv-value {
  font-size: 20px;
  font-weight: 700;
  color: var(--app-accent);
  letter-spacing: -0.02em;
}

.income-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
}

@media (max-width: 900px) {
  .income-grid {
    grid-template-columns: 1fr;
  }
}

.income-tile {
  background: var(--app-bg-subtle);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-md);
  padding: 16px 18px;
}

.income-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text-secondary);
}

.income-today {
  margin-top: 10px;
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.income-tag {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--app-accent-soft);
  color: var(--app-accent);
}

.income-today b {
  font-size: 22px;
  font-weight: 700;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
}

.income-sub {
  margin-top: 8px;
  font-size: 12.5px;
  color: var(--app-text-tertiary);
  display: flex;
  align-items: center;
  gap: 6px;
}

.income-sub .dot {
  opacity: 0.5;
}
</style>
