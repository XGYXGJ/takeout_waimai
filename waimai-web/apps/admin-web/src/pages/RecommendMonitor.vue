<template>
  <div class="page">
    <div class="toolbar">
      <span class="refresh-hint" v-if="refreshedAt">上次刷新：{{ refreshedAt }}</span>
      <span v-else class="refresh-hint">实时推荐引擎与召回监控</span>
      <div class="toolbar-actions">
        <el-button :loading="recomputing" @click="recompute">立即重算协同过滤</el-button>
        <el-button type="primary" :loading="loading" @click="load">刷新指标</el-button>
      </div>
    </div>

    <!-- 整体指标卡片 -->
    <div class="kpi-row">
      <div class="kpi-card" v-for="k in kpis" :key="k.label">
        <div class="kpi-label">{{ k.label }}</div>
        <div class="kpi-value tabular-nums" :style="k.color ? `color:${k.color}` : ''">{{ k.value }}</div>
        <div class="kpi-hint" v-if="k.hint">{{ k.hint }}</div>
      </div>
    </div>

    <!-- UserCF 状态 -->
    <div class="card">
      <h2 class="card-title">UserCF 批量计算状态</h2>
      <div class="cf-status">
        <div class="cf-row">
          <span class="cf-label">上次运行时间</span>
          <span class="cf-val tabular-nums">{{ lastRun }}</span>
        </div>
        <div class="cf-row">
          <span class="cf-label">覆盖菜品数（样本）</span>
          <span class="cf-val tabular-nums">{{ stats.sampled_dishes ?? '—' }}</span>
        </div>
        <div class="cf-row">
          <span class="cf-label">总曝光次数</span>
          <span class="cf-val tabular-nums">{{ fmtNum(stats.total_exposes) }}</span>
        </div>
        <div class="cf-row">
          <span class="cf-label">总点击次数</span>
          <span class="cf-val tabular-nums">{{ fmtNum(stats.total_clicks) }}</span>
        </div>
      </div>
    </div>

    <!-- 召回来源分布 -->
    <div class="card">
      <h2 class="card-title">近 7 天推荐曝光来源分布</h2>
      <div class="source-chart">
        <div
          v-for="s in sources"
          :key="s.label"
          class="source-bar-row"
        >
          <span class="source-label">{{ s.label }}</span>
          <div class="source-track">
            <div class="source-fill" :style="`width:${s.pct}%;background:${s.color}`"></div>
          </div>
          <span class="source-pct tabular-nums">{{ s.pct }}%</span>
        </div>
        <el-empty v-if="!sources.length" description="暂无来源统计" :image-size="60" />
      </div>
    </div>

    <!-- 漏斗：曝光 → 点击 → 下单 -->
    <div class="card">
      <h2 class="card-title">推荐转化漏斗</h2>
      <div class="funnel">
        <div class="funnel-step" v-for="f in funnel" :key="f.label">
          <div class="funnel-bar-wrap">
            <div class="funnel-bar" :style="`width:${f.pct}%;background:${f.color}`"></div>
          </div>
          <div class="funnel-meta">
            <span class="funnel-label">{{ f.label }}</span>
            <span class="funnel-num tabular-nums">{{ fmtNum(f.value) }}</span>
            <span class="funnel-rate tabular-nums" v-if="f.rate != null">{{ f.rate }}%</span>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import { get } from '@waimai/shared'
import { apiRecomputeRecommend } from '@/api'

const loading = ref(false)
const recomputing = ref(false)
const stats = ref<any>({})
const sourceData = ref<{ source: string; count: number }[]>([])
const funnelData = ref({ expose: 0, click: 0, order: 0 })
const refreshedAt = ref('')

const SOURCE_COLOR: Record<string, string> = {
  USERCF: '#007aff',
  RECENT: '#5856d6',
  ITEMCF: '#5856d6',
  TAG: '#ff9500',
  HOT: '#ff3b30',
  GEO: '#28a745',
}
const SOURCE_LABEL: Record<string, string> = {
  USERCF: '猜你喜欢 (UserCF)',
  RECENT: '最近常点 (近7天)',
  ITEMCF: '最近常点 (近7天)',
  TAG: '口味匹配 (Tag)',
  HOT: '近期热门 (Hot)',
  GEO: '附近热销 (Geo)',
}

const lastRun = computed(() => {
  const ts = stats.value.usercf_last_run
  if (!ts) return '—'
  const d = new Date(Number(ts) * 1000)
  return d.toLocaleString('zh-CN')
})

const overallCtr = computed(() => {
  const c = stats.value.overall_ctr
  return c != null ? (c * 100).toFixed(2) + '%' : '—'
})

const kpis = computed(() => [
  { label: '整体 CTR', value: overallCtr.value, color: '#007aff', hint: '点击 / 曝光' },
  { label: '总曝光', value: fmtNum(stats.value.total_exposes), hint: '近 7 天累计' },
  { label: '总点击', value: fmtNum(stats.value.total_clicks), hint: '近 7 天累计' },
  { label: '覆盖菜品', value: stats.value.sampled_dishes ?? '—', hint: 'CTR 有记录的菜品数' },
])

const sources = computed(() => {
  const total = sourceData.value.reduce((s, r) => s + r.count, 0) || 1
  return sourceData.value
    .map(r => ({
      label: SOURCE_LABEL[r.source] || r.source,
      pct: Math.round((r.count / total) * 100),
      color: SOURCE_COLOR[r.source] || '#8e8e93',
    }))
    .sort((a, b) => b.pct - a.pct)
})

const funnel = computed(() => {
  const e = funnelData.value.expose || 0
  const c = funnelData.value.click || 0
  const o = funnelData.value.order || 0
  const max = Math.max(e, 1)
  return [
    { label: '曝光', value: e, pct: 100, color: '#8e8e93', rate: null },
    { label: '点击', value: c, pct: Math.round((c / max) * 100), color: '#007aff', rate: e ? ((c / e) * 100).toFixed(1) : '0.0' },
    { label: '下单', value: o, pct: Math.round((o / max) * 100), color: '#28a745', rate: c ? ((o / c) * 100).toFixed(1) : '0.0' },
  ]
})

function fmtNum(v: any) {
  const n = Number(v)
  if (!v && v !== 0) return '—'
  if (n >= 10000) return (n / 10000).toFixed(1) + 'w'
  return n.toLocaleString()
}

async function load() {
  loading.value = true
  try {
    const [statsRes, srcRes, funnelRes] = await Promise.allSettled([
      get('/recommend/stats'),
      get('/admin/recommend/source-stats'),
      get('/admin/recommend/funnel'),
    ])
    const failed: string[] = []
    if (statsRes.status === 'fulfilled') {
      stats.value = (statsRes.value as any) || {}
    } else {
      failed.push('运行指标')
    }
    if (srcRes.status === 'fulfilled') {
      const src: any = srcRes.value
      sourceData.value = Array.isArray(src) ? src : (src?.data || [])
    } else {
      failed.push('召回来源分布')
    }
    if (funnelRes.status === 'fulfilled') {
      funnelData.value = (funnelRes.value as any) || {}
    } else {
      failed.push('转化漏斗')
    }
    if (failed.length) {
      ElMessage.warning(`部分推荐监控数据加载失败：${failed.join('、')}`)
    }
    refreshedAt.value = new Date().toLocaleTimeString('zh-CN')
  } finally {
    loading.value = false
  }
}

async function recompute() {
  recomputing.value = true
  try {
    const res: any = await apiRecomputeRecommend()
    const users = res?.users ?? 0
    const simDishes = res?.itemSimDishes ?? 0
    const elapsed = res?.elapsedMs ?? 0
    ElMessage.success(`协同过滤重算完成：用户 ${users} 人，相似菜品 ${simDishes} 道（耗时 ${elapsed}ms）`)
    await load()
  } catch (e: any) {
    ElMessage.error(e?.message || '重算失败，请确认后端服务已更新')
  } finally {
    recomputing.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.refresh-hint {
  font-size: 13px;
  color: var(--app-text-tertiary);
}

/* KPI 卡片 */
.kpi-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

@media (max-width: 900px) {
  .kpi-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.kpi-card {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  padding: 18px 20px;
  box-shadow: var(--app-shadow-card);
}

.kpi-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text-secondary);
}

.kpi-value {
  font-size: 28px;
  font-weight: 700;
  margin: 8px 0 4px;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
}

.kpi-hint {
  font-size: 12px;
  color: var(--app-text-tertiary);
}

/* 通用卡片 */
.card {
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  padding: 20px;
  box-shadow: var(--app-shadow-card);
}

.card-title {
  margin: 0 0 16px;
  font-size: 15px;
  font-weight: 600;
  color: var(--app-text-primary);
  letter-spacing: -0.01em;
}

/* CF 状态 */
.cf-status {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

@media (max-width: 768px) {
  .cf-status {
    grid-template-columns: 1fr;
  }
}

.cf-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border-radius: var(--app-radius-md);
  background: var(--app-bg-subtle);
  font-size: 13.5px;
}

.cf-label {
  color: var(--app-text-secondary);
}

.cf-val {
  color: var(--app-text-primary);
  font-weight: 600;
}

/* 来源分布 */
.source-chart {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.source-bar-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.source-label {
  min-width: 170px;
  font-size: 13px;
  color: var(--app-text-secondary);
}

.source-track {
  flex: 1;
  height: 10px;
  background: var(--app-bg-subtle);
  border-radius: 999px;
  overflow: hidden;
}

.source-fill {
  height: 100%;
  border-radius: 999px;
  transition: width 0.6s ease;
}

.source-pct {
  min-width: 40px;
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text-primary);
  text-align: right;
}

/* 漏斗 */
.funnel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.funnel-step {
  display: flex;
  align-items: center;
  gap: 14px;
}

.funnel-bar-wrap {
  flex: 1;
  height: 22px;
  background: var(--app-bg-subtle);
  border-radius: 8px;
  overflow: hidden;
}

.funnel-bar {
  height: 100%;
  border-radius: 8px;
  transition: width 0.6s ease;
}

.funnel-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 175px;
}

.funnel-label {
  font-size: 13px;
  color: var(--app-text-secondary);
  min-width: 32px;
}

.funnel-num {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.funnel-rate {
  font-size: 12px;
  font-weight: 600;
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--app-accent-soft);
  color: var(--app-accent);
}
</style>
