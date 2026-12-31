<template>
  <div class="forecast-page">
    <!-- 顶部 KPI 概览 -->
    <div class="kpi-row">
      <div class="kpi-card">
        <div class="kpi-label">覆盖菜品</div>
        <div class="kpi-value tabular-nums">{{ items.length }}</div>
        <div class="kpi-hint">参与销量建模的在售菜品</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">明日预计总销量</div>
        <div class="kpi-value tabular-nums accent">{{ totalForecast }} 份</div>
        <div class="kpi-hint">Holt 阻尼双指数平滑预测</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">建议总备货</div>
        <div class="kpi-value tabular-nums">{{ totalSuggestion }} 份</div>
        <div class="kpi-hint">含约 15% 峰值安全冗余</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">预测算法</div>
        <div class="kpi-value model-tag">Holt Damped</div>
        <div class="kpi-hint">α=0.6 · β=0.4 · φ=0.8（回测 MAPE 13.98%）</div>
      </div>
    </div>

    <!-- 主趋势图：点击下方任意菜品切换 -->
    <el-card v-if="activeItem" class="main-chart-card">
      <template #header>
        <div class="chart-head">
          <div>
            <span class="chart-title">{{ activeItem.dishName }} · 近 28 天日销与明日预测</span>
            <span class="chart-sub">实线为历史实际销量，橙色虚线延伸至明日预测点</span>
          </div>
          <div class="chart-pills">
            <el-tag type="warning" effect="plain">明日预测 {{ activeItem.forecast }} 份</el-tag>
            <el-tag type="danger" effect="plain">建议备货 {{ activeItem.suggestion }} 份</el-tag>
          </div>
        </div>
      </template>
      <div ref="mainChartRef" class="main-chart"></div>
    </el-card>

    <!-- 菜品预测明细表 -->
    <el-card v-loading="loading">
      <template #header>
        <div class="table-head">
          <span>各菜品明日备货清单（点击行查看上方大图）</span>
          <el-input
            v-model="keyword"
            size="small"
            clearable
            placeholder="搜索菜品名称"
            style="width: 200px"
          />
        </div>
      </template>
      <el-table
        :data="filteredItems"
        highlight-current-row
        @row-click="selectDish"
        row-class-name="clickable-row"
        empty-text="暂无历史销量数据"
      >
        <el-table-column prop="dishName" label="菜品名称" min-width="160" />
        <el-table-column label="近7日均销" width="120">
          <template #default="{ row }">
            <span class="tabular-nums">{{ avg7(row) }} 份/天</span>
          </template>
        </el-table-column>
        <el-table-column label="明日预计销量" width="130">
          <template #default="{ row }">
            <b class="tabular-nums forecast-num">{{ row.forecast }} 份</b>
          </template>
        </el-table-column>
        <el-table-column label="建议备货" width="130">
          <template #default="{ row }">
            <el-tag type="warning">{{ row.suggestion }} 份</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="近28天趋势" min-width="200">
          <template #default="{ row }">
            <div :ref="(el) => setSparkRef(row.dishId, el)" style="width: 100%; height: 42px"></div>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { echarts, type ECharts } from '@waimai/shared/src/echarts';
import { ElMessage } from 'element-plus';
import { subscribeTheme } from '@waimai/shared';
import { apiForecast } from '@/api';

let unsubTheme: (() => void) | null = null;
function isDarkMode() {
  return document.documentElement.dataset.theme === 'dark' || document.documentElement.classList.contains('dark');
}

const items = ref<any[]>([]);
const loading = ref(false);
const keyword = ref('');
const activeDishId = ref<number | null>(null);
const mainChartRef = ref<HTMLElement | null>(null);
const sparkRefs = new Map<number, HTMLElement>();
const sparkCharts = new Map<number, ECharts>();
let mainChart: ECharts | null = null;

const filteredItems = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  if (!kw) return items.value;
  return items.value.filter((i) => String(i.dishName || '').toLowerCase().includes(kw));
});

const activeItem = computed(() =>
  items.value.find((i) => i.dishId === activeDishId.value) || items.value[0] || null,
);

const totalForecast = computed(() =>
  items.value.reduce((sum, i) => sum + Number(i.forecast || 0), 0),
);
const totalSuggestion = computed(() =>
  items.value.reduce((sum, i) => sum + Number(i.suggestion || 0), 0),
);

function avg7(row: any) {
  const hist = Array.isArray(row.history) ? row.history : [];
  const last7 = hist.slice(-7);
  if (!last7.length) return '0.0';
  const sum = last7.reduce((s: number, h: any) => s + Number(h.qty || 0), 0);
  return (sum / last7.length).toFixed(1);
}

function setSparkRef(dishId: number, el: any) {
  if (el) sparkRefs.set(dishId, el);
  else sparkRefs.delete(dishId);
}

function selectDish(row: any) {
  activeDishId.value = row.dishId;
  renderMainChart();
}

let unmounted = false;

function renderMainChart() {
  nextTick(() => {
    if (unmounted) return;
    const item = activeItem.value;
    if (!item || !mainChartRef.value || !mainChartRef.value.isConnected) return;
    if (!mainChart) {
      mainChart = echarts.init(mainChartRef.value);
    }
    const history = Array.isArray(item.history) ? item.history : [];
    const dates = [...history.map((h: any) => String(h.date || '').slice(5)), '明日预测'];
    const histSeries = [...history.map((h: any) => Number(h.qty || 0)), null];
    const forecastSeries: (number | null)[] = history.map(() => null);
    if (history.length) {
      forecastSeries[history.length - 1] = Number(history[history.length - 1].qty || 0);
    }
    forecastSeries.push(Number(item.forecast || 0));

    const dark = isDarkMode();
    const axisColor = dark ? 'rgba(255, 255, 255, 0.16)' : '#e5e5ea';
    const splitColor = dark ? 'rgba(255, 255, 255, 0.08)' : '#f2f2f7';
    const labelColor = dark ? '#a1a1aa' : '#6e6e73';
    const tipBg = dark ? 'rgba(28, 28, 30, 0.94)' : 'rgba(255, 255, 255, 0.96)';
    const tipBorder = dark ? 'rgba(255, 255, 255, 0.14)' : 'rgba(60, 60, 67, 0.12)';
    const tipText = dark ? '#f5f5f7' : '#1d1d1f';

    mainChart.setOption({
      tooltip: {
        trigger: 'axis',
        backgroundColor: tipBg,
        borderColor: tipBorder,
        textStyle: { color: tipText },
      },
      legend: {
        data: ['历史实际销量', '明日预测'],
        top: 0,
        right: 8,
        textStyle: { color: labelColor },
      },
      grid: { top: 34, right: 20, bottom: 26, left: 42 },
      xAxis: {
        type: 'category',
        data: dates,
        axisLine: { lineStyle: { color: axisColor } },
        axisLabel: { color: labelColor, fontSize: 11 },
      },
      yAxis: {
        type: 'value',
        splitLine: { lineStyle: { color: splitColor } },
        axisLabel: { color: labelColor, fontSize: 11 },
      },
      series: [
        {
          name: '历史实际销量',
          type: 'line',
          data: histSeries,
          smooth: true,
          symbolSize: 5,
          lineStyle: { color: '#ff6b2c', width: 2.5 },
          itemStyle: { color: '#ff6b2c' },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(255, 107, 44, 0.22)' },
              { offset: 1, color: 'rgba(255, 107, 44, 0.01)' },
            ]),
          },
        },
        {
          name: '明日预测',
          type: 'line',
          data: forecastSeries,
          symbolSize: 9,
          lineStyle: { color: '#ff3b30', width: 2.5, type: 'dashed' },
          itemStyle: { color: '#ff3b30' },
        },
      ],
    });
  });
}

function renderSparklines() {
  nextTick(() => {
    if (unmounted) return;
    // 先释放已卸载旧 DOM 上残留的 ECharts 实例，避免筛选后切回列表时迷你图变空白
    sparkCharts.forEach((c) => {
      try { c.dispose(); } catch {}
    });
    sparkCharts.clear();
    sparkRefs.forEach((el, dishId) => {
      if (!el || !el.isConnected) return;
      const item = items.value.find((i) => i.dishId === dishId);
      if (!item) return;
      const chart = echarts.init(el);
      sparkCharts.set(dishId, chart);
      const dates = (item.history || []).map((h: any) => h.date);
      const qtys = (item.history || []).map((h: any) => h.qty);
      chart.setOption({
        grid: { top: 5, bottom: 5, left: 4, right: 4 },
        xAxis: { type: 'category', data: dates, show: false },
        yAxis: { type: 'value', show: false },
        series: [{
          type: 'line',
          data: qtys,
          smooth: true,
          showSymbol: false,
          lineStyle: { color: '#ff6a00', width: 2 },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(255, 106, 0, 0.22)' },
              { offset: 1, color: 'rgba(255, 106, 0, 0.0)' },
            ]),
          },
        }],
      });
    });
  });
}

watch(filteredItems, () => {
  renderSparklines();
});

function onResize() {
  mainChart?.resize();
  sparkCharts.forEach((c) => c.resize());
}

onMounted(async () => {
  unmounted = false;
  window.addEventListener('resize', onResize);
  unsubTheme = subscribeTheme(() => {
    if (!unmounted) renderMainChart();
  });
  loading.value = true;
  try {
    const data: any = await apiForecast();
    if (unmounted) return;
    items.value = data.items || [];
    if (items.value.length) activeDishId.value = items.value[0].dishId;
    renderMainChart();
    renderSparklines();
  } catch (e: any) {
    if (!unmounted) ElMessage.error(e?.message || '销量预测数据加载失败');
  } finally {
    if (!unmounted) loading.value = false;
  }
});

onUnmounted(() => {
  unmounted = true;
  window.removeEventListener('resize', onResize);
  unsubTheme?.();
  mainChart?.dispose();
  mainChart = null;
  sparkCharts.forEach((c) => c.dispose());
  sparkCharts.clear();
});
</script>

<style scoped>
.forecast-page { display: flex; flex-direction: column; gap: 16px; }
.kpi-row { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 14px; }
.kpi-card {
  background: var(--app-bg-surface); border: 1px solid var(--app-separator); border-radius: var(--app-radius-lg);
  padding: 16px 18px; box-shadow: var(--app-shadow-card);
}
.kpi-label { font-size: 12.5px; color: var(--app-text-secondary); }
.kpi-value { margin: 6px 0 4px; font-size: 24px; font-weight: 700; color: var(--app-text-primary); }
.kpi-value.accent { color: #ff6b2c; }
.kpi-value.model-tag { font-size: 20px; color: #007aff; }
.kpi-hint { font-size: 11.5px; color: var(--app-text-tertiary); }
.chart-head, .table-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.chart-title { font-size: 15px; font-weight: 600; color: var(--app-text-primary); }
.chart-sub { margin-left: 10px; font-size: 12px; color: var(--app-text-tertiary); }
.chart-pills { display: flex; gap: 8px; }
.main-chart { width: 100%; height: 260px; }
.forecast-num { color: #ff6b2c; }
.tabular-nums { font-variant-numeric: tabular-nums; }
:deep(.clickable-row) { cursor: pointer; }
</style>
