<!--
  系统主题适配版 · 星级评分分布细线柱图
  设计灵感与交互结构源自 40-nordic-58-rating-distribution（MIT License · Copyright (c) 2026 夏夏的AI灵感）
  已全面接入各端系统语义色变量，自动匹配管理端蓝 / 商家端暖橙 / 用户端珊瑚红及浅色/深色双模
-->
<template>
  <section class="rd-card" :class="{ 'rd-card--compact': compact }" aria-label="星级评分分布">
    <div class="rd-head">
      <div class="rd-head-left">
        <span class="rd-eyebrow">{{ title }}</span>
        <span v-if="activeStar != null" class="rd-filter-pill" @click="clearFilter">
          仅看 {{ activeStar }} 星
          <span class="rd-filter-x" aria-hidden="true">×</span>
        </span>
      </div>
      <div class="rd-head-right">
        <button
          v-if="showSoundToggle"
          type="button"
          class="rd-sound-btn"
          :class="{ 'is-on': soundEnabled }"
          :aria-pressed="soundEnabled"
          :title="soundEnabled ? '点击关闭轻音反馈' : '点击开启轻音反馈'"
          @click="toggleSound"
        >
          <svg viewBox="0 0 16 16" width="13" height="13" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M2.5 6.2h2.6L8.8 3.2v9.6L5.1 9.8H2.5a.7.7 0 0 1-.7-.7V6.9a.7.7 0 0 1 .7-.7Z" />
            <path v-if="soundEnabled" d="M11.2 5.4a3.6 3.6 0 0 1 0 5.2M13 3.7a6 6 0 0 1 0 8.6" />
            <path v-else d="m11 6 3.2 4M14.2 6 11 10" />
          </svg>
          <span>{{ soundEnabled ? '轻音' : '静音' }}</span>
        </button>
      </div>
    </div>

    <div class="rd-grid">
      <!-- 左侧综合评分 -->
      <div class="rd-score-col">
        <div class="rd-score-main">
          <span class="rd-score-num tabular-nums">{{ formattedScore }}</span>
          <span class="rd-score-denom">/ 5.0</span>
        </div>
        <div class="rd-stars" :aria-label="`平均评分 ${formattedScore} 分`">
          <span v-for="i in 5" :key="i" class="rd-star-slot" aria-hidden="true">
            <svg viewBox="0 0 16 16" class="rd-star-svg rd-star-bg">
              <path d="M8 1.5l1.92 3.89 4.29.62-3.1 3.02.73 4.27L8 11.28 4.16 13.3l.73-4.27-3.1-3.02 4.29-.62L8 1.5z" />
            </svg>
            <span class="rd-star-fill-wrap" :style="{ width: starFillPercent(i) }">
              <svg viewBox="0 0 16 16" class="rd-star-svg rd-star-fg">
                <path d="M8 1.5l1.92 3.89 4.29.62-3.1 3.02.73 4.27L8 11.28 4.16 13.3l.73-4.27-3.1-3.02 4.29-.62L8 1.5z" />
              </svg>
            </span>
          </span>
        </div>
        <div class="rd-score-meta">
          <span class="rd-score-count tabular-nums">共 {{ safeTotal }} 条评价</span>
          <span v-if="goodRate != null" class="rd-good-pill tabular-nums">好评率 {{ Math.round(goodRate) }}%</span>
        </div>
      </div>

      <!-- 右侧 5★ → 1★ 细线柱图 -->
      <div class="rd-bars-col" role="group" aria-label="按星级筛选评价">
        <button
          v-for="row in rows"
          :key="row.star"
          type="button"
          class="rd-bar-btn"
          :class="{
            'is-active': activeStar === row.star,
            'is-dimmed': activeStar != null && activeStar !== row.star,
          }"
          :aria-pressed="activeStar === row.star"
          @click="onSelectBar(row.star)"
        >
          <span class="rd-bar-label tabular-nums">{{ row.star }} 星</span>
          <span class="rd-rail" aria-hidden="true">
            <span class="rd-fill" :style="{ width: `${row.pct}%` }"></span>
          </span>
          <span class="rd-bar-pct tabular-nums">{{ row.pct }}%</span>
          <span class="rd-bar-cnt tabular-nums">{{ row.count }}条</span>
        </button>
      </div>
    </div>

    <!-- 底部联动提示与扩展指标 -->
    <div class="rd-foot">
      <div class="rd-note" :class="{ 'is-active': activeStar != null }" aria-live="polite">
        <template v-if="activeRow">
          当前筛选：<b>{{ activeRow.star }} 星</b>（{{ activeRow.count }} 条 · 占 {{ activeRow.pct }}%）· 再次点击取消
        </template>
        <template v-else>
          轻点任意星级细线柱条，即可快速筛选对应评价
        </template>
      </div>
      <div v-if="extraMetrics && extraMetrics.length" class="rd-metrics">
        <span v-for="m in extraMetrics" :key="m.label" class="rd-metric-chip tabular-nums">
          <span class="rd-metric-k">{{ m.label }}</span>
          <b class="rd-metric-v">{{ m.value }}</b>
        </span>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue';

export interface RatingMetricItem {
  label: string;
  value: string | number;
}

const props = withDefaults(
  defineProps<{
    avgRating?: number | string;
    total?: number;
    distribution?: Record<string | number, number>;
    modelValue?: number | null;
    title?: string;
    goodRate?: number | null;
    extraMetrics?: RatingMetricItem[];
    compact?: boolean;
    showSoundToggle?: boolean;
  }>(),
  {
    avgRating: 5,
    total: 0,
    distribution: () => ({ 5: 0, 4: 0, 3: 0, 2: 0, 1: 0 }),
    modelValue: null,
    title: '星级评分分布',
    goodRate: null,
    extraMetrics: () => [],
    compact: false,
    showSoundToggle: true,
  },
);

const emit = defineEmits<{
  (e: 'update:modelValue', value: number | null): void;
  (e: 'select', value: number | null): void;
}>();

const soundEnabled = ref(false);
let audioCtx: AudioContext | null = null;

function playDropSound() {
  if (!soundEnabled.value) return;
  try {
    const AudioCtor = window.AudioContext || (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!AudioCtor) return;
    if (!audioCtx) audioCtx = new AudioCtor();
    if (audioCtx.state === 'suspended') audioCtx.resume().catch(() => {});
    const t = audioCtx.currentTime;
    const osc = audioCtx.createOscillator();
    const gain = audioCtx.createGain();
    osc.type = 'sine';
    osc.frequency.setValueAtTime(560, t);
    osc.frequency.exponentialRampToValueAtTime(340, t + 0.055);
    gain.gain.setValueAtTime(0.0001, t);
    gain.gain.linearRampToValueAtTime(0.04, t + 0.008);
    gain.gain.exponentialRampToValueAtTime(0.0001, t + 0.075);
    osc.connect(gain).connect(audioCtx.destination);
    osc.start(t);
    osc.stop(t + 0.085);
  } catch {
    /* 浏览器不支持或未解锁音频时静默忽略 */
  }
}

function toggleSound() {
  soundEnabled.value = !soundEnabled.value;
  if (soundEnabled.value) playDropSound();
}

const activeStar = computed<number | null>(() => {
  const v = props.modelValue;
  return v != null && v >= 1 && v <= 5 ? Number(v) : null;
});

const safeTotal = computed(() => {
  const explicit = Number(props.total ?? 0);
  if (explicit > 0) return explicit;
  const dist = props.distribution || {};
  return [5, 4, 3, 2, 1].reduce((sum, s) => sum + Number(dist[s] ?? dist[String(s)] ?? 0), 0);
});

const numericScore = computed(() => {
  const n = Number(props.avgRating);
  if (!Number.isFinite(n) || safeTotal.value === 0) return Number.isFinite(n) && n > 0 ? n : 5;
  return Math.max(0, Math.min(5, n));
});

const formattedScore = computed(() => numericScore.value.toFixed(1));

function starFillPercent(index: number): string {
  const delta = numericScore.value - (index - 1);
  if (delta >= 1) return '100%';
  if (delta <= 0) return '0%';
  return `${Math.round(delta * 100)}%`;
}

const rows = computed(() => {
  const dist = props.distribution || {};
  const counts = [5, 4, 3, 2, 1].map((star) => ({
    star,
    count: Math.max(0, Number(dist[star] ?? dist[String(star)] ?? 0)),
  }));
  const sum = counts.reduce((acc, r) => acc + r.count, 0);
  const denom = sum > 0 ? sum : safeTotal.value;
  return counts.map((r) => ({
    ...r,
    pct: denom > 0 ? Math.round((r.count * 100) / denom) : 0,
  }));
});

const activeRow = computed(() =>
  activeStar.value == null ? null : rows.value.find((r) => r.star === activeStar.value) || null,
);

function onSelectBar(star: number) {
  const next = activeStar.value === star ? null : star;
  playDropSound();
  emit('update:modelValue', next);
  emit('select', next);
}

function clearFilter() {
  if (activeStar.value == null) return;
  playDropSound();
  emit('update:modelValue', null);
  emit('select', null);
}

onUnmounted(() => {
  if (audioCtx) {
    audioCtx.close().catch(() => {});
    audioCtx = null;
  }
});
</script>

<style scoped>
.rd-card {
  /* 全面接入各端系统语义色变量，自动随浅色/深色模式与品牌色切换 */
  --rd-surface: var(--app-bg-surface, var(--wm-bg-card, #ffffff));
  --rd-subtle: var(--app-bg-subtle, var(--wm-bg-fill, rgba(118, 118, 128, 0.08)));
  --rd-ink: var(--app-text-primary, var(--wm-text-1, #1c1c1e));
  --rd-ink-secondary: var(--app-text-secondary, var(--wm-text-2, #48484a));
  --rd-ink-muted: var(--app-text-tertiary, var(--wm-text-3, #8e8e93));
  --rd-accent: var(--app-accent, var(--wm-primary, #007aff));
  --rd-accent-soft: var(--app-accent-soft, var(--wm-primary-50, rgba(0, 122, 255, 0.11)));
  --rd-border: var(--app-separator, var(--wm-border, rgba(60, 60, 67, 0.10)));
  --rd-border-strong: var(--app-separator-strong, var(--wm-hairline, rgba(60, 60, 67, 0.18)));
  --rd-rail: rgba(118, 118, 128, 0.18);
  --rd-shadow: var(--app-shadow-card, var(--wm-shadow-1, 0 1px 4px rgba(0, 0, 0, 0.04)));
  --rd-radius: var(--app-radius-lg, 18px);
  --rd-ease: cubic-bezier(0.22, 0.61, 0.36, 1);

  background: var(--rd-surface);
  border: 1px solid var(--rd-border);
  border-radius: var(--rd-radius);
  box-shadow: var(--rd-shadow);
  padding: 18px 22px 15px;
  color: var(--rd-ink);
  transition: border-color 0.2s var(--rd-ease), box-shadow 0.2s var(--rd-ease);
}

:global(html[data-theme="dark"]) .rd-card,
:global(html.dark) .rd-card {
  --rd-rail: rgba(255, 255, 255, 0.16);
}

.rd-card--compact {
  padding: 14px 15px 12px;
  border-radius: 18px;
}

.rd-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.rd-head-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.rd-eyebrow {
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: 0.02em;
  color: var(--rd-ink-secondary);
}

.rd-filter-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--rd-accent-soft);
  color: var(--rd-accent);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  transition: opacity 0.16s ease;
}
.rd-filter-pill:hover { opacity: 0.85; }
.rd-filter-x { font-size: 13px; line-height: 1; }

.rd-sound-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  border-radius: 999px;
  border: 1px solid var(--rd-border);
  background: transparent;
  color: var(--rd-ink-muted);
  font-size: 11px;
  font-family: inherit;
  cursor: pointer;
  transition: color 0.18s ease, border-color 0.18s ease, background-color 0.18s ease;
}
.rd-sound-btn:hover {
  color: var(--rd-ink);
  border-color: var(--rd-border-strong);
  background: var(--rd-subtle);
}
.rd-sound-btn.is-on {
  color: var(--rd-accent);
  border-color: var(--rd-accent);
  background: var(--rd-accent-soft);
}

.rd-grid {
  display: grid;
  grid-template-columns: minmax(136px, 174px) 1fr;
  gap: 22px;
  align-items: center;
}

.rd-card--compact .rd-grid {
  grid-template-columns: minmax(108px, 126px) 1fr;
  gap: 14px;
}

.rd-score-col {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  padding-right: 18px;
  border-right: 1px solid var(--rd-border);
}

.rd-card--compact .rd-score-col {
  align-items: center;
  padding-right: 12px;
}

.rd-score-main {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
}

.rd-score-num {
  font-size: 40px;
  font-weight: 300;
  line-height: 1;
  letter-spacing: -0.04em;
  color: var(--rd-ink);
}

.rd-card--compact .rd-score-num {
  font-size: 34px;
}

.rd-score-denom {
  font-size: 12px;
  color: var(--rd-ink-muted);
}

.rd-stars {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}

.rd-star-slot {
  position: relative;
  width: 14px;
  height: 14px;
  display: inline-block;
}

.rd-star-svg {
  width: 14px;
  height: 14px;
  display: block;
}

.rd-star-bg {
  fill: var(--rd-rail);
}

.rd-star-fill-wrap {
  position: absolute;
  inset: 0 auto 0 0;
  overflow: hidden;
  display: block;
}

.rd-star-fg {
  fill: var(--rd-accent);
}

.rd-score-meta {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 5px;
  margin-top: 2px;
}

.rd-card--compact .rd-score-meta {
  align-items: center;
}

.rd-score-count {
  font-size: 12px;
  color: var(--rd-ink-muted);
}

.rd-good-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--rd-accent-soft);
  color: var(--rd-accent);
  font-size: 11px;
  font-weight: 600;
}

.rd-bars-col {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.rd-bar-btn {
  display: grid;
  grid-template-columns: 36px 1fr 40px 44px;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 5px 8px;
  border: 1px solid transparent;
  border-radius: 9px;
  background: transparent;
  color: var(--rd-ink);
  font-family: inherit;
  cursor: pointer;
  text-align: left;
  transition: background-color 0.2s var(--rd-ease), border-color 0.2s var(--rd-ease), opacity 0.2s var(--rd-ease);
}

.rd-card--compact .rd-bar-btn {
  grid-template-columns: 32px 1fr 36px;
  gap: 8px;
  padding: 4px 6px;
}

.rd-card--compact .rd-bar-cnt {
  display: none;
}

.rd-bar-btn:hover {
  background: var(--rd-subtle);
}

.rd-bar-btn:focus-visible {
  outline: none;
  border-color: var(--rd-accent);
  background: var(--rd-accent-soft);
}

.rd-bar-btn.is-dimmed {
  opacity: 0.54;
}

.rd-bar-btn.is-dimmed:hover {
  opacity: 0.88;
}

.rd-bar-btn.is-active {
  background: var(--rd-accent-soft);
  border-color: var(--rd-border-strong);
}

.rd-bar-label {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--rd-ink-secondary);
  white-space: nowrap;
}

.rd-bar-btn.is-active .rd-bar-label {
  color: var(--rd-accent);
  font-weight: 600;
}

.rd-rail {
  height: 5px;
  border-radius: 999px;
  background: var(--rd-rail);
  overflow: hidden;
  display: block;
}

.rd-fill {
  display: block;
  height: 100%;
  border-radius: 999px;
  background: var(--rd-accent);
  opacity: 0.78;
  transition: width 0.42s var(--rd-ease), opacity 0.2s var(--rd-ease);
}

.rd-bar-btn:hover .rd-fill {
  opacity: 0.94;
}

.rd-bar-btn.is-active .rd-fill {
  opacity: 1;
}

.rd-bar-pct {
  font-size: 12px;
  font-weight: 500;
  color: var(--rd-ink-muted);
  text-align: right;
  white-space: nowrap;
}

.rd-bar-btn.is-active .rd-bar-pct {
  color: var(--rd-accent);
  font-weight: 600;
}

.rd-bar-cnt {
  font-size: 11.5px;
  color: var(--rd-ink-muted);
  text-align: right;
  white-space: nowrap;
}

.rd-foot {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--rd-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.rd-note {
  font-size: 12px;
  color: var(--rd-ink-muted);
  line-height: 1.45;
}

.rd-note.is-active {
  color: var(--rd-accent);
}

.rd-metrics {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.rd-metric-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--rd-subtle);
  font-size: 11.5px;
}

.rd-metric-k {
  color: var(--rd-ink-muted);
}

.rd-metric-v {
  color: var(--rd-ink);
  font-weight: 600;
}

.tabular-nums {
  font-variant-numeric: tabular-nums;
}

@media (max-width: 560px) {
  .rd-grid,
  .rd-card--compact .rd-grid {
    grid-template-columns: 1fr;
    gap: 12px;
  }

  .rd-score-col,
  .rd-card--compact .rd-score-col {
    flex-direction: row;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 8px 12px;
    padding-right: 0;
    padding-bottom: 12px;
    border-right: none;
    border-bottom: 1px solid var(--rd-border);
    min-width: 0;
  }

  .rd-score-meta,
  .rd-card--compact .rd-score-meta {
    align-items: flex-end;
    margin-top: 0;
  }

  .rd-bar-btn,
  .rd-card--compact .rd-bar-btn {
    grid-template-columns: 34px 1fr 38px;
    gap: 8px;
  }

  .rd-bar-cnt {
    display: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .rd-card,
  .rd-bar-btn,
  .rd-fill,
  .rd-sound-btn,
  .rd-filter-pill {
    transition: none !important;
  }
}
</style>
