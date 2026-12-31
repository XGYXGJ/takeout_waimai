import { ref, computed, onMounted, onUnmounted, nextTick } from 'vue';
import { echarts, type ECharts } from './echarts';
import { subscribeTheme } from './theme';
import { isDarkDocument, fixedMoney } from './format';

export const TRAFFIC_SOURCE_COLORS: Record<string, string> = {
  HOME_HALL: '#007aff',
  STAR_HALL: '#ff6a00',
  SEARCH: '#24b45a',
  SEARCH_AD: '#ff9500',
  RECOMMEND: '#af52de',
  AI_CHAT: '#5856d6',
  DIRECT: '#8e8e93',
};

export interface TrafficPanelOptions {
  fetchOverview: (days: number) => Promise<any>;
  onError: (msg: string) => void;
  palette: {
    impressions: string;
    impressionsAreaStart: string;
    impressionsAreaEnd: string;
    enters: string;
    orders: string;
  };
}

/** 商户端 & 管理端共用的流量与转化分析面板逻辑（ECharts 暗色自适应 + 漏斗/渠道/菜品聚合） */
export function useTrafficPanel(opts: TrafficPanelOptions) {
  const days = ref(7);
  const loading = ref(false);
  const overview = ref<any>({});
  const trendRef = ref<HTMLElement | null>(null);
  let chart: ECharts | null = null;
  let unsubTheme: (() => void) | null = null;
  let unmounted = false;

  const summary = computed(() => overview.value?.summary || {});
  const funnel = computed<any[]>(() => overview.value?.funnel || []);
  const channels = computed<any[]>(() => overview.value?.channels || []);
  const dishes = computed<any[]>(() => overview.value?.dishes || []);
  const bidRoi = computed(() => overview.value?.bidRoi || {});

  const sourceColor = (src: string) => TRAFFIC_SOURCE_COLORS[src] || '#8e8e93';
  const fmtInt = (v: any) => Number(v || 0).toLocaleString();
  const money = (v: any) => fixedMoney(v);
  const fmtPct = (v: any) => `${Number(v || 0).toFixed(1)}%`;

  function funnelWidth(uv: number, idx: number): number {
    const base = Math.max(...funnel.value.map((item) => Number(item?.uv || 0)), 1);
    if (uv <= 0) return idx === 0 ? 4 : 0;
    return Math.max(6, Math.min(100, Math.round((uv / base) * 100)));
  }

  function renderChart() {
    if (unmounted || !trendRef.value) return;
    if (chart) chart.dispose();
    chart = echarts.init(trendRef.value);
    const trend: any[] = overview.value?.trend || [];
    const dark = isDarkDocument();
    const axisLabelColor = dark ? '#a1a1aa' : '#6e6e73';
    const yLabelColor = dark ? 'rgba(161, 161, 170, 0.82)' : '#8e8e93';
    const axisLineColor = dark ? 'rgba(255, 255, 255, 0.16)' : 'rgba(60, 60, 67, 0.14)';
    const splitLineColor = dark ? 'rgba(255, 255, 255, 0.08)' : 'rgba(60, 60, 67, 0.08)';

    chart.setOption({
      tooltip: {
        trigger: 'axis',
        backgroundColor: dark ? 'rgba(28, 28, 30, 0.94)' : 'rgba(255, 255, 255, 0.94)',
        borderColor: axisLineColor,
        textStyle: { color: dark ? '#f5f5f7' : '#1d1d1f', fontSize: 13 },
      },
      legend: { top: 0, right: 4, textStyle: { color: axisLabelColor, fontSize: 12 } },
      grid: { top: 34, right: 16, bottom: 26, left: 40 },
      xAxis: {
        type: 'category',
        data: trend.map((t) => t.label),
        axisLine: { lineStyle: { color: axisLineColor } },
        axisLabel: { color: axisLabelColor, fontSize: 12 },
      },
      yAxis: {
        type: 'value',
        minInterval: 1,
        splitLine: { lineStyle: { color: splitLineColor, type: 'dashed' } },
        axisLabel: { color: yLabelColor, fontSize: 12 },
      },
      series: [
        {
          name: '店外曝光',
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: trend.map((t) => t.impressions),
          lineStyle: { color: opts.palette.impressions, width: 2.2 },
          itemStyle: { color: opts.palette.impressions },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: opts.palette.impressionsAreaStart },
              { offset: 1, color: opts.palette.impressionsAreaEnd },
            ]),
          },
        },
        {
          name: '进店浏览',
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: trend.map((t) => t.enters),
          lineStyle: { color: opts.palette.enters, width: 2.4 },
          itemStyle: { color: opts.palette.enters },
        },
        {
          name: '有效订单',
          type: 'line',
          smooth: true,
          symbolSize: 6,
          data: trend.map((t) => t.orders),
          lineStyle: { color: opts.palette.orders, width: 2.4 },
          itemStyle: { color: opts.palette.orders },
        },
      ],
    });
  }

  function onResize() { chart?.resize(); }

  let loadSeq = 0;

  async function load() {
    const seq = ++loadSeq;
    loading.value = true;
    try {
      const data = (await opts.fetchOverview(days.value)) || {};
      if (unmounted || seq !== loadSeq) return;
      overview.value = data;
      await nextTick();
      if (unmounted || seq !== loadSeq) return;
      renderChart();
    } catch (e: any) {
      if (!unmounted && seq === loadSeq) opts.onError(e?.message || '流量数据加载失败');
    } finally {
      if (!unmounted && seq === loadSeq) loading.value = false;
    }
  }

  onMounted(() => {
    unmounted = false;
    load();
    window.addEventListener('resize', onResize);
    unsubTheme = subscribeTheme(() => { if (!unmounted) renderChart(); });
  });

  onUnmounted(() => {
    unmounted = true;
    unsubTheme?.();
    unsubTheme = null;
    window.removeEventListener('resize', onResize);
    chart?.dispose();
    chart = null;
  });

  return {
    days, loading, overview, trendRef,
    summary, funnel, channels, dishes, bidRoi,
    sourceColor, fmtInt, money, fmtPct, funnelWidth, renderChart, load,
  };
}
