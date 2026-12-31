<template>
  <div class="big-screen">
    <header class="bs-header">
      <div class="bs-left">
        <span class="live-dot"></span>
        <span class="bs-title">小饿外卖 · 实时运营指挥大屏</span>
      </div>
      <div class="bs-center tabular-nums">{{ nowText }}</div>
      <div class="bs-right">
        <el-button size="small" class="bs-btn bs-btn--primary" @click="refreshAll" :loading="loading">刷新</el-button>
        <el-button size="small" class="bs-btn" @click="toggleFullscreen">
          {{ isFullscreen ? '退出全屏' : '全屏展示' }}
        </el-button>
        <el-button size="small" class="bs-btn" @click="backToConsole">返回控制台</el-button>
      </div>
    </header>

    <section class="bs-kpis">
      <div class="kpi-tile" v-for="k in kpis" :key="k.label">
        <div class="kpi-label">{{ k.label }}</div>
        <div class="kpi-val tabular-nums" :style="{ color: k.color }">{{ k.value }}</div>
        <div class="kpi-sub">{{ k.sub }}</div>
      </div>
    </section>

    <section class="bs-grid">
      <div class="bs-panel bs-panel--wide">
        <div class="panel-title">近 7 天订单量实时趋势</div>
        <div ref="trendRef" class="chart-box"></div>
      </div>

      <div class="bs-panel">
        <div class="panel-title">多路推荐召回来源占比（近 7 天）</div>
        <div ref="sourceRef" class="chart-box"></div>
      </div>

      <div class="bs-panel">
        <div class="panel-title">推荐漏斗转化（曝光 → 点击 → 下单）</div>
        <div ref="funnelRef" class="chart-box"></div>
      </div>

      <div class="bs-panel bs-panel--wide">
        <div class="panel-title">平台 / 商家 / 骑手 三方实时收益构成</div>
        <div class="income-cards">
          <div class="inc-item" v-for="item in incomeItems" :key="item.label">
            <div class="inc-label">{{ item.label }}</div>
            <div class="inc-today tabular-nums">今日 ¥{{ money(item.today) }}</div>
            <div class="inc-meta tabular-nums">
              本月 ¥{{ money(item.month) }} · 累计 ¥{{ money(item.total) }}
            </div>
          </div>
        </div>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted, nextTick } from 'vue';
import { useRouter } from 'vue-router';
import { echarts, type ECharts } from '@waimai/shared/src/echarts';
import { apiDashboard, apiRecommendSourceStats, apiRecommendFunnel } from '@/api';

const router = useRouter();

const nowText = ref('');
const loading = ref(false);
const isFullscreen = ref(false);
const trendRef = ref<HTMLElement | null>(null);
const sourceRef = ref<HTMLElement | null>(null);
const funnelRef = ref<HTMLElement | null>(null);

let trendChart: ECharts | null = null;
let sourceChart: ECharts | null = null;
let funnelChart: ECharts | null = null;
let clockTimer: number | null = null;
let autoTimer: number | null = null;

const kpis = ref([
  { label: '累计订单量', value: '0', sub: '全平台履约订单', color: '#38bdf8' },
  { label: '今日 GMV', value: '¥0.00', sub: '实付交易总额', color: '#34d399' },
  { label: '在线骑手 / 配送中', value: '0 / 0', sub: '实时运力池', color: '#fbbf24' },
  { label: '入驻商户数', value: '0', sub: '营业与审核商户', color: '#a78bfa' },
  { label: '注册用户总数', value: '0', sub: '平台消费用户', color: '#fb7185' },
]);

const incomeItems = ref<any[]>([]);

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

function updateClock() {
  const d = new Date();
  const p = (n: number) => String(n).padStart(2, '0');
  nowText.value = `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`;
}

function toggleFullscreen() {
  if (!document.fullscreenElement) {
    document.documentElement.requestFullscreen?.().catch(() => {});
  } else {
    document.exitFullscreen?.().catch(() => {});
  }
}

async function backToConsole() {
  if (document.fullscreenElement) {
    try {
      await document.exitFullscreen();
    } catch {}
  }
  router.push('/');
}

function onFsChange() {
  isFullscreen.value = !!document.fullscreenElement;
  nextTick(() => {
    trendChart?.resize();
    sourceChart?.resize();
    funnelChart?.resize();
  });
}

let unmounted = false;
let refreshSeq = 0;

async function refreshAll() {
  const seq = ++refreshSeq;
  loading.value = true;
  try {
    const [dash, sources, funnel]: any[] = await Promise.all([
      apiDashboard(),
      apiRecommendSourceStats().catch(() => []),
      apiRecommendFunnel().catch(() => ({})),
    ]);
    if (unmounted || seq !== refreshSeq) return;

    const inc = dash?.income || {};
    const totalGmv = dash?.gmv?.total ?? inc?.total?.gmv ?? 0;
    const onlineRiders = dash?.riderOnline ?? dash?.onlineRiders ?? 0;
    const idleRiders = dash?.riderIdle ?? dash?.idleRiders ?? 0;
    const busyRiders = dash?.riderBusy ?? dash?.deliveringRiders ?? 0;

    kpis.value = [
      { label: '累计订单量', value: String(dash?.orderCount ?? 0), sub: '全平台履约订单', color: '#38bdf8' },
      { label: '今日 GMV', value: `¥${money(dash?.gmv?.today)}`, sub: `累计 ¥${money(totalGmv)}`, color: '#34d399' },
      {
        label: '在线骑手（空闲/配送中）',
        value: `${onlineRiders}（${idleRiders}/${busyRiders}）`,
        sub: '实时运力监控',
        color: '#fbbf24',
      },
      { label: '入驻商户数', value: String(dash?.merchantCount ?? 0), sub: '平台合作门店', color: '#a78bfa' },
      { label: '注册用户总数', value: String(dash?.userCount ?? 0), sub: '累计注册用户', color: '#fb7185' },
    ];

    incomeItems.value = [
      {
        label: '平台抽成收入',
        today: inc?.today?.platformIncome ?? inc?.today?.platform,
        month: inc?.month?.platformIncome ?? inc?.month?.platform,
        total: inc?.total?.platformIncome ?? inc?.total?.platform,
      },
      {
        label: '商家实得收入',
        today: inc?.today?.merchantIncome ?? inc?.today?.merchant,
        month: inc?.month?.merchantIncome ?? inc?.month?.merchant,
        total: inc?.total?.merchantIncome ?? inc?.total?.merchant,
      },
      {
        label: '骑手配送收入',
        today: inc?.today?.riderIncome ?? inc?.today?.rider,
        month: inc?.month?.riderIncome ?? inc?.month?.rider,
        total: inc?.total?.riderIncome ?? inc?.total?.rider,
      },
    ];

    await nextTick();
    if (unmounted || seq !== refreshSeq) return;
    renderTrend(dash?.orderTrend || []);
    renderSources(Array.isArray(sources) ? sources : []);
    renderFunnel(funnel || {});
  } catch (e: any) {
    // 防止定时器轮询刷新时出现未捕获 Promise rejection
    if (!unmounted && seq === refreshSeq) console.warn('[BigScreen] 大屏数据刷新失败:', e?.message || e);
  } finally {
    if (!unmounted && seq === refreshSeq) loading.value = false;
  }
}

function renderTrend(trend: any[]) {
  if (!trendRef.value) return;
  if (!trendChart) trendChart = echarts.init(trendRef.value);
  trendChart.setOption({
    backgroundColor: 'transparent',
    tooltip: { trigger: 'axis' },
    grid: { top: 24, right: 20, bottom: 28, left: 44 },
    xAxis: {
      type: 'category',
      data: trend.map((t: any) => String(t.date || t.day || '').slice(5)),
      axisLabel: { color: '#94a3b8' },
      axisLine: { lineStyle: { color: '#334155' } },
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: { color: '#94a3b8' },
      splitLine: { lineStyle: { color: 'rgba(148,163,184,0.12)' } },
    },
    series: [
      {
        name: '订单量',
        type: 'line',
        smooth: true,
        data: trend.map((t: any) => Number(t.count ?? t.cnt ?? 0)),
        lineStyle: { color: '#38bdf8', width: 3 },
        itemStyle: { color: '#38bdf8' },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color: 'rgba(56,189,248,0.4)' },
            { offset: 1, color: 'rgba(56,189,248,0.02)' },
          ]),
        },
      },
    ],
  });
}

const SOURCE_LABELS: Record<string, string> = {
  USERCF: '猜你喜欢',
  ITEMCF: '相似推荐',
  RECENT: '最近常点',
  HOT: '热门爆款',
  GEO: '附近好店',
  TAG: '口味匹配',
  HOME_HALL: '首页推荐',
  STAR_HALL: '本周星选',
  SEARCH: '搜索发现',
  SEARCH_AD: '搜索推广',
  RECOMMEND: '每日推荐',
  AI_CHAT: 'AI 客服',
  DIRECT: '直接进店',
  OTHER: '其他渠道',
};

function labelSource(raw?: string): string {
  const key = String(raw || '').trim().toUpperCase();
  return SOURCE_LABELS[key] || (raw ? String(raw) : '其他渠道');
}

function renderSources(list: any[]) {
  if (!sourceRef.value) return;
  if (!sourceChart) sourceChart = echarts.init(sourceRef.value);
  const data = list.map((x: any) => ({
    name: labelSource(x.source || x.name),
    value: Number(x.cnt ?? x.count ?? x.value ?? 0),
  }));
  sourceChart.setOption({
    backgroundColor: 'transparent',
    tooltip: { trigger: 'item' },
    legend: { bottom: 0, textStyle: { color: '#cbd5e1', fontSize: 11 } },
    series: [
      {
        type: 'pie',
        radius: ['42%', '68%'],
        center: ['50%', '44%'],
        label: { color: '#e2e8f0', fontSize: 11 },
        data: data.length ? data : [{ name: '暂无曝光', value: 1 }],
      },
    ],
  });
}

function renderFunnel(f: any) {
  if (!funnelRef.value) return;
  if (!funnelChart) funnelChart = echarts.init(funnelRef.value);
  const expose = Number(f.expose ?? f.impressions ?? 0);
  const click = Number(f.click ?? f.clicks ?? 0);
  const order = Number(f.order ?? f.orders ?? 0);
  funnelChart.setOption({
    backgroundColor: 'transparent',
    tooltip: { trigger: 'axis' },
    grid: { top: 20, right: 20, bottom: 28, left: 48 },
    xAxis: {
      type: 'category',
      data: ['推荐曝光', '菜品点击', '转化下单'],
      axisLabel: { color: '#94a3b8' },
      axisLine: { lineStyle: { color: '#334155' } },
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      axisLabel: { color: '#94a3b8' },
      splitLine: { lineStyle: { color: 'rgba(148,163,184,0.12)' } },
    },
    series: [
      {
        type: 'bar',
        barWidth: 36,
        data: [
          { value: expose, itemStyle: { color: '#38bdf8' } },
          { value: click, itemStyle: { color: '#a78bfa' } },
          { value: order, itemStyle: { color: '#34d399' } },
        ],
        itemStyle: { borderRadius: [8, 8, 0, 0] },
      },
    ],
  });
}

function onResize() {
  trendChart?.resize();
  sourceChart?.resize();
  funnelChart?.resize();
}

onMounted(() => {
  unmounted = false;
  updateClock();
  clockTimer = window.setInterval(updateClock, 1000);
  autoTimer = window.setInterval(refreshAll, 30000);
  document.addEventListener('fullscreenchange', onFsChange);
  window.addEventListener('resize', onResize);
  refreshAll();
});

onUnmounted(() => {
  unmounted = true;
  if (clockTimer) clearInterval(clockTimer);
  if (autoTimer) clearInterval(autoTimer);
  document.removeEventListener('fullscreenchange', onFsChange);
  window.removeEventListener('resize', onResize);
  trendChart?.dispose();
  sourceChart?.dispose();
  funnelChart?.dispose();
});
</script>

<style scoped>
.big-screen {
  min-height: 100vh; background: radial-gradient(circle at top left, #0f172a 0%, #020617 70%); color: #f8fafc;
  padding: 18px 24px 28px; box-sizing: border-box;
}
.bs-header {
  display: flex; align-items: center; justify-content: space-between; padding: 12px 20px; border-radius: 14px;
  background: rgba(15, 23, 42, 0.85); border: 1px solid rgba(56, 189, 248, 0.22); margin-bottom: 18px;
}
.bs-left { display: flex; align-items: center; gap: 10px; }
.live-dot { width: 10px; height: 10px; border-radius: 50%; background: #22c55e; box-shadow: 0 0 10px #22c55e; }
.bs-title { font-size: 20px; font-weight: 700; letter-spacing: 0.04em; }
.bs-center { font-size: 16px; font-weight: 600; color: #38bdf8; }
.bs-right { display: flex; gap: 8px; }
.bs-right :deep(.bs-btn) {
  background: rgba(30, 41, 59, 0.85) !important;
  border-color: rgba(148, 163, 184, 0.42) !important;
  color: #e2e8f0 !important;
  font-weight: 500;
}
.bs-right :deep(.bs-btn:hover),
.bs-right :deep(.bs-btn:focus-visible) {
  background: rgba(51, 65, 85, 0.95) !important;
  border-color: rgba(125, 211, 252, 0.72) !important;
  color: #ffffff !important;
}
.bs-right :deep(.bs-btn--primary) {
  background: rgba(14, 116, 144, 0.42) !important;
  border-color: rgba(56, 189, 248, 0.62) !important;
  color: #bae6fd !important;
}
.bs-right :deep(.bs-btn--primary:hover),
.bs-right :deep(.bs-btn--primary:focus-visible) {
  background: rgba(2, 132, 199, 0.62) !important;
  border-color: #38bdf8 !important;
  color: #ffffff !important;
}
.bs-kpis { display: grid; grid-template-columns: repeat(5, 1fr); gap: 14px; margin-bottom: 18px; }
.kpi-tile { padding: 16px 18px; border-radius: 14px; background: rgba(15, 23, 42, 0.78); border: 1px solid rgba(148, 163, 184, 0.16); }
.kpi-label { font-size: 12.5px; color: #94a3b8; }
.kpi-val { margin-top: 6px; font-size: 26px; font-weight: 800; }
.kpi-sub { margin-top: 4px; font-size: 12px; color: #64748b; }
.bs-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 16px; }
.bs-panel { padding: 16px 18px; border-radius: 14px; background: rgba(15, 23, 42, 0.78); border: 1px solid rgba(148, 163, 184, 0.16); }
.bs-panel--wide { grid-column: span 2; }
.panel-title { font-size: 14px; font-weight: 600; color: #e2e8f0; margin-bottom: 10px; }
.chart-box { height: 270px; width: 100%; }
.income-cards { display: grid; grid-template-columns: repeat(3, 1fr); gap: 14px; padding-top: 12px; }
.inc-item { padding: 18px; border-radius: 12px; background: rgba(30, 41, 59, 0.7); border: 1px solid rgba(56, 189, 248, 0.18); }
.inc-label { font-size: 13px; color: #94a3b8; }
.inc-today { margin-top: 8px; font-size: 22px; font-weight: 700; color: #34d399; }
.inc-meta { margin-top: 6px; font-size: 12px; color: #cbd5e1; }
@media (max-width: 1100px) {
  .bs-kpis { grid-template-columns: repeat(2, 1fr); }
  .bs-grid { grid-template-columns: 1fr; }
  .bs-panel--wide { grid-column: span 1; }
  .income-cards { grid-template-columns: 1fr; }
}
</style>
