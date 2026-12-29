<template>
  <div class="search-page">
    <!-- 顶部吸顶搜索栏 -->
    <header class="search-header">
      <button type="button" class="back-btn pressable" aria-label="返回" @click="$router.back()">
        <van-icon name="arrow-left" size="19" />
      </button>
      <div class="search-box">
        <van-icon name="search" size="15" class="search-ico" />
        <input
          v-model="keyword"
          type="search"
          class="search-input"
          placeholder="搜索商家、招牌菜、奶茶小吃"
          @keyup.enter="search"
        />
        <van-icon v-if="keyword" name="clear" size="16" class="clear-ico" @click="clearInput" />
      </div>
      <button type="button" class="search-btn pressable" @click="search">搜索</button>
    </header>

    <div class="page-inner">
      <!-- 未搜索状态：热门搜索 + 搜索历史 -->
      <template v-if="!searched">
        <section class="panel">
          <div class="panel-head">
            <h2 class="panel-title">
              <van-icon name="fire" size="15" class="fire-ico" />
              <span>大家都在搜</span>
            </h2>
            <span class="panel-sub">点选直达附近好店</span>
          </div>
          <div class="chip-grid">
            <button
              v-for="(item, i) in hotKeywords"
              :key="item.word"
              type="button"
              class="hot-chip pressable"
              :class="{ 'hot-chip--top': i < 3 }"
              @click="quickSearch(item.word)"
            >
              <span v-if="item.badge" class="hot-badge">{{ item.badge }}</span>
              <span>{{ item.word }}</span>
            </button>
          </div>
        </section>

        <section class="panel" v-if="history.length">
          <div class="panel-head">
            <h2 class="panel-title">
              <van-icon name="clock-o" size="15" class="clock-ico" />
              <span>搜索历史</span>
            </h2>
          </div>
          <div class="chip-grid">
            <button
              v-for="(h, i) in history"
              :key="i"
              type="button"
              class="history-chip pressable"
              @click="quickSearch(h)"
            >
              {{ h }}
            </button>
          </div>
        </section>
      </template>

      <!-- 搜索结果状态（仅展示相关商家，命中菜品排在商家菜品栏最右边） -->
      <template v-else>
        <!-- 排序栏 -->
        <div class="toolbar" v-if="merchants.length > 0">
          <div class="sort-row">
            <button
              v-for="opt in sortOptions"
              :key="opt.key"
              type="button"
              class="sort-pill"
              :class="{ active: sortType === opt.key }"
              @click="selectSort(opt.key)"
            >
              {{ opt.label }}
            </button>
          </div>
        </div>

        <!-- 骨架屏（仅首次无结果时显示，切排序保持列表挂载不闪烁） -->
        <div v-if="searching && !merchants.length" class="skeleton-wrap">
          <div class="panel" v-for="n in 3" :key="n">
            <van-skeleton title avatar :row="3" />
          </div>
        </div>

        <template v-else>
          <!-- 商家卡片列表 -->
          <section v-if="merchants.length" class="section-block" :class="{ 'is-updating': searching }">
            <div class="section-head">
              <span class="section-title">
                <van-icon name="shop-o" size="15" class="sec-ico" />
                相关商家
              </span>
              <span class="section-count">共 {{ merchants.length }} 家</span>
            </div>

            <article
              v-for="(m, idx) in merchants"
              :key="m.id"
              class="merchant-card"
              @click="openMerchant(m, idx)"
            >
              <div class="m-top">
                <div class="m-cover" :style="thumbStyle(m.logo || m.cover, m.id)">
                  <span v-if="!m.logo && !m.cover" class="m-letter">{{ (m.shopName || '店')[0] }}</span>
                </div>

                <div class="m-info">
                  <div class="m-title-row">
                    <h3 class="m-name">{{ m.shopName }}</h3>
                    <span v-if="m.isAd" class="ad-mini-tag">广告</span>
                    <span v-if="m.openStatus === 0" class="closed-pill">休息中</span>
                    <span v-else class="delivery-pill">平台专送</span>
                  </div>

                  <div class="m-stats-row">
                    <span class="m-rating">
                      <van-icon name="star" size="12" />
                      {{ Number(m.rating || 4.6).toFixed(1) }}
                    </span>
                    <span class="m-meta">月售 {{ m.monthlySales || 0 }}</span>
                    <span class="m-eta">
                      {{ m.etaMinutes || 28 }}分钟<template v-if="m.distanceKm != null"> · {{ Number(m.distanceKm).toFixed(1) }}km</template>
                    </span>
                  </div>

                  <div class="m-fee-row">
                    <span>起送 ¥{{ trimMoney(m.minOrderAmount) }}</span>
                    <span class="dot">·</span>
                    <span>{{ Number(m.deliveryFee || 0) <= 0 ? '免配送费' : ('配送 ¥' + trimMoney(m.deliveryFee)) }}</span>
                  </div>

                  <div class="m-tags" v-if="parseFullReduction(m.fullReductionJson).length || (m.coupons && m.coupons.length)">
                    <span
                      v-for="fr in parseFullReduction(m.fullReductionJson).slice(0, 2)"
                      :key="fr"
                      class="red-tag"
                    >
                      {{ fr }}
                    </span>
                    <span
                      v-for="c in (m.coupons || []).slice(0, 2)"
                      :key="c.id"
                      class="coupon-tag"
                    >
                      <van-icon name="coupon-o" size="10" />
                      {{ couponShortText(c) }}
                    </span>
                  </div>
                </div>
              </div>

              <!-- 店内菜品实拍横滑货架：符合搜索结果的菜品固定排在最左边 -->
              <div v-if="orderedDishes(m).length" class="m-dish-shelf no-scrollbar" @click.stop>
                <div
                  v-for="pd in orderedDishes(m)"
                  :key="pd.id"
                  class="mini-dish pressable"
                  :class="{ 'mini-dish--matched': pd._matched }"
                  @click="openDish(m, pd.id, idx)"
                >
                  <div class="mini-thumb" :style="thumbStyle(pd.image, pd.id)">
                    <span v-if="!pd.image" class="mini-letter">{{ (pd.name || '菜')[0] }}</span>
                    <span v-if="pd._matched" class="mini-badge mini-badge--hit">匹配</span>
                    <span v-else-if="pd.isRecommend === 1" class="mini-badge">招牌</span>
                  </div>
                  <div class="mini-name">
                    <template v-for="(seg, si) in splitHighlight(pd.name, searchedKeyword)" :key="si">
                      <mark v-if="seg.hit" class="kw-hit">{{ seg.text }}</mark>
                      <span v-else>{{ seg.text }}</span>
                    </template>
                  </div>
                  <div class="mini-price tabular-nums">¥{{ trimMoney(pd.price) }}</div>
                </div>
              </div>
            </article>
          </section>

          <!-- 空结果引导 -->
          <section v-else class="panel empty-panel">
            <van-empty description="没有找到匹配的商家" />
            <div class="empty-suggest">
              <span class="empty-hint">试试这些热门美食</span>
              <div class="chip-grid chip-grid--center">
                <button
                  v-for="item in hotKeywords.slice(0, 6)"
                  :key="item.word"
                  type="button"
                  class="hot-chip pressable"
                  @click="quickSearch(item.word)"
                >
                  {{ item.word }}
                </button>
              </div>
            </div>
          </section>
        </template>
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, watch, onMounted } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { getSavedLocation } from '@waimai/shared';
import { apiMerchantList, apiSearchHistory, apiSaveSearch, apiAdClick } from '@/api';
import { getVisitorKey, rememberAdClickLog, trackImpressions, type TrafficSource } from '@/utils/traffic';

const route = useRoute();
const router = useRouter();
const keyword = ref((route.query.keyword as string) || '');
const searchedKeyword = ref('');
const history = ref<string[]>([]);
const merchants = ref<any[]>([]);
const searched = ref(false);
const searching = ref(false);
const sortType = ref<'default' | 'rating' | 'sales' | 'distance'>('default');

const hotKeywords = [
  { word: '炒饭', badge: '热' },
  { word: '烧鹅', badge: '荐' },
  { word: '奶茶', badge: '热' },
  { word: '小炒', badge: '' },
  { word: '煲仔饭', badge: '' },
  { word: '咖啡', badge: '' },
  { word: '汉堡', badge: '' },
  { word: '甜品', badge: '' },
];

const sortOptions: { key: 'default' | 'rating' | 'sales' | 'distance'; label: string }[] = [
  { key: 'default', label: '综合排序' },
  { key: 'rating', label: '评分最高' },
  { key: 'sales', label: '销量最高' },
  { key: 'distance', label: '距离最近' },
];

const GRADIENTS = [
  'linear-gradient(135deg, #FFE8D6 0%, #FFD0B0 100%)',
  'linear-gradient(135deg, #FFF0CC 0%, #FFE099 100%)',
  'linear-gradient(135deg, #E2F4EA 0%, #CBEBD9 100%)',
  'linear-gradient(135deg, #E6F0FF 0%, #CFE1FF 100%)',
  'linear-gradient(135deg, #FCE8EC 0%, #F8CFD8 100%)',
];

function thumbStyle(url?: string, seed = 0) {
  if (url) {
    return {
      backgroundImage: `url(${url})`,
      backgroundSize: 'cover',
      backgroundPosition: 'center',
    };
  }
  return { background: GRADIENTS[Math.abs(Number(seed) || 0) % GRADIENTS.length] };
}

function trimMoney(v: any): string {
  const n = Number(v || 0);
  if (!Number.isFinite(n)) return '0';
  return Number.isInteger(n) ? String(n) : n.toFixed(2).replace(/0$/, '');
}

function parseFullReduction(raw?: string): string[] {
  if (!raw) return [];
  try {
    const arr = JSON.parse(raw);
    if (!Array.isArray(arr)) return [];
    return arr
      .filter((x: any) => Number(x.threshold) > 0 && Number(x.reduce) > 0)
      .map((x: any) => `满${x.threshold}减${x.reduce}`);
  } catch {
    return [];
  }
}

function couponShortText(c: any): string {
  if (!c) return '';
  if (Number(c.type) === 2 && Number(c.discountRate) > 0) {
    return `${(Number(c.discountRate) * 10).toFixed(1)}折券`;
  }
  const thresh = Number(c.thresholdAmount || 0);
  const disc = Number(c.discountAmount || 0);
  return thresh > 0 ? `满${trimMoney(thresh)}减${trimMoney(disc)}` : `立减${trimMoney(disc)}元`;
}

function splitHighlight(text: string, kw: string): { text: string; hit: boolean }[] {
  const raw = String(text || '');
  const k = String(kw || '').trim();
  if (!k) return [{ text: raw, hit: false }];
  const lower = raw.toLowerCase();
  const lk = k.toLowerCase();
  const idx = lower.indexOf(lk);
  if (idx < 0) return [{ text: raw, hit: false }];
  const res: { text: string; hit: boolean }[] = [];
  if (idx > 0) res.push({ text: raw.slice(0, idx), hit: false });
  res.push({ text: raw.slice(idx, idx + k.length), hit: true });
  if (idx + k.length < raw.length) res.push({ text: raw.slice(idx + k.length), hit: false });
  return res;
}

/** 商家菜品排序：符合搜索关键词的菜品统一放最左边，其余菜品在右侧 */
function orderedDishes(m: any): any[] {
  const raw: any[] = Array.isArray(m?.previewDishes) ? m.previewDishes : [];
  if (!raw.length) return [];
  const kw = searchedKeyword.value.trim().toLowerCase();
  const others: any[] = [];
  const matched: any[] = [];
  for (const d of raw) {
    const isHit = Boolean(d.matched) || (kw.length > 0 && String(d.name || '').toLowerCase().includes(kw));
    if (isHit) matched.push({ ...d, _matched: true });
    else others.push({ ...d, _matched: false });
  }
  return [...matched, ...others].slice(0, 4);
}

function clearInput() {
  keyword.value = '';
  searched.value = false;
  searchedKeyword.value = '';
  merchants.value = [];
}

watch(keyword, (val) => {
  if (!val.trim() && searched.value) {
    searched.value = false;
    searchedKeyword.value = '';
    merchants.value = [];
  }
});

function quickSearch(w: string) {
  keyword.value = w;
  search();
}

function selectSort(key: 'default' | 'rating' | 'sales' | 'distance') {
  if (sortType.value === key) return;
  sortType.value = key;
  search();
}

function openMerchant(m: any, idx: number) {
  if (m?.isAd && m?.adCampaignId) {
    apiAdClick(Number(m.adCampaignId), idx + 1, getVisitorKey())
      .then((res) => {
        if (res?.logId) rememberAdClickLog(Number(m.id), Number(res.logId));
      })
      .catch(() => {});
  }
  router.push({ path: `/merchant/${m.id}`, query: { source: m?.isAd ? 'SEARCH_AD' : 'SEARCH' } });
}

function openDish(m: any, dishId: number, idx: number) {
  if (!m?.id || !dishId) return;
  if (m?.isAd && m?.adCampaignId) {
    apiAdClick(Number(m.adCampaignId), idx + 1, getVisitorKey())
      .then((res) => {
        if (res?.logId) rememberAdClickLog(Number(m.id), Number(res.logId));
      })
      .catch(() => {});
  }
  router.push({
    path: `/merchant/${m.id}/dish/${dishId}`,
    query: { source: m?.isAd ? 'SEARCH_AD' : 'SEARCH' },
  });
}

let searchSeq = 0;

async function search() {
  const k = keyword.value.trim();
  if (!k) return;
  const seq = ++searchSeq;
  searched.value = true;
  searchedKeyword.value = k;
  searching.value = true;
  apiSaveSearch(k).catch(() => {});
  history.value = [k, ...history.value.filter((x) => x !== k)].slice(0, 10);
  const loc = getSavedLocation();
  try {
    const m: any = await apiMerchantList({ keyword: k, sort: sortType.value, lng: loc?.lng, lat: loc?.lat });
    if (seq !== searchSeq) return;
    merchants.value = m?.records || [];
    trackImpressions(
      merchants.value.map((x: any) => ({
        merchantId: x.id,
        source: (x.isAd ? 'SEARCH_AD' : 'SEARCH') as TrafficSource,
      }))
    );
  } catch {
    if (seq === searchSeq) merchants.value = [];
  } finally {
    if (seq === searchSeq) searching.value = false;
  }
}

onMounted(async () => {
  try {
    const data: any = await apiSearchHistory();
    history.value = Array.from(
      new Set((data.records || []).map((h: any) => String(h?.keyword || '').trim()).filter(Boolean))
    ).slice(0, 10);
  } catch {}
  if (keyword.value.trim()) search();
});
</script>

<style scoped>
.search-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: calc(76px + env(safe-area-inset-bottom));
}

/* ---------------- 顶部吸顶搜索栏 ---------------- */
.search-header {
  position: sticky;
  top: 0;
  z-index: 30;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  background: var(--wm-material-bg);
  backdrop-filter: var(--wm-material-blur);
  -webkit-backdrop-filter: var(--wm-material-blur);
  border-bottom: 0.5px solid var(--wm-border);
}

.section-block {
  transition: opacity 0.2s ease;
}

.section-block.is-updating {
  opacity: 0.62;
}

.back-btn {
  width: 34px;
  height: 34px;
  border: none;
  border-radius: 50%;
  background: transparent;
  color: var(--wm-text-1);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  cursor: pointer;
}

.search-box {
  flex: 1;
  min-width: 0;
  height: 38px;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 12px;
  border-radius: 999px;
  background: var(--wm-bg-fill);
  border: 1px solid var(--wm-border);
}

.search-ico {
  color: var(--wm-text-4);
  flex-shrink: 0;
}

.search-input {
  flex: 1;
  min-width: 0;
  border: none;
  outline: none;
  background: transparent;
  font-size: 14px;
  color: var(--wm-text-1);
}

.search-input::-webkit-search-cancel-button {
  -webkit-appearance: none;
  appearance: none;
  display: none;
}

.search-input::placeholder {
  color: var(--wm-text-4);
}

.clear-ico {
  color: var(--wm-text-4);
  cursor: pointer;
  flex-shrink: 0;
}

.search-btn {
  height: 34px;
  padding: 0 14px;
  border: none;
  border-radius: 999px;
  background: linear-gradient(135deg, var(--wm-primary) 0%, #ff5a4f 100%);
  color: #fff;
  font-size: 13px;
  font-weight: 600;
  flex-shrink: 0;
  cursor: pointer;
  box-shadow: 0 4px 12px rgba(255, 59, 48, 0.24);
}

.page-inner {
  max-width: 720px;
  margin: 0 auto;
  padding: 12px;
}

/* ---------------- 面板与发现卡片 ---------------- */
.panel {
  padding: 14px 16px;
  margin-bottom: 12px;
  background: var(--wm-bg-card);
  border-radius: 16px;
  box-shadow: var(--wm-shadow-1);
}

.panel-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 12px;
}

.panel-title {
  margin: 0;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 15px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.panel-sub {
  font-size: 12px;
  color: var(--wm-text-4);
}

.fire-ico {
  color: #ff5500;
}

.clock-ico {
  color: var(--wm-text-3);
}

.chip-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.chip-grid--center {
  justify-content: center;
}

.hot-chip,
.history-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 7px 13px;
  border-radius: 999px;
  font-size: 13px;
  border: 1px solid var(--wm-border);
  background: var(--wm-bg-fill);
  color: var(--wm-text-1);
  cursor: pointer;
}

.hot-chip--top {
  background: var(--wm-primary-50);
  border-color: rgba(255, 59, 48, 0.25);
  color: var(--wm-primary);
  font-weight: 600;
}

.hot-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: #ff5500;
  color: #fff;
  font-size: 10px;
  font-weight: 700;
}

/* ---------------- 排序条 ---------------- */
.toolbar {
  margin-bottom: 12px;
}

.sort-row {
  display: flex;
  align-items: center;
  gap: 8px;
  overflow-x: auto;
}

.sort-pill {
  padding: 5px 12px;
  border-radius: 999px;
  border: 1px solid var(--wm-border);
  background: var(--wm-bg-card);
  font-size: 12px;
  color: var(--wm-text-3);
  white-space: nowrap;
  cursor: pointer;
}

.sort-pill.active {
  background: var(--wm-primary-50);
  border-color: rgba(255, 59, 48, 0.35);
  color: var(--wm-primary);
  font-weight: 600;
}

/* ---------------- 区块头 ---------------- */
.section-block {
  margin-bottom: 16px;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 0 2px 10px;
}

.section-title {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 15px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.sec-ico {
  color: var(--wm-primary);
}

.section-count {
  font-size: 12px;
  color: var(--wm-text-4);
}

/* ---------------- 商家卡片 ---------------- */
.merchant-card {
  background: var(--wm-bg-card);
  border-radius: 16px;
  padding: 14px;
  margin-bottom: 12px;
  box-shadow: var(--wm-shadow-1);
  cursor: pointer;
}

.m-top {
  display: flex;
  gap: 12px;
}

.m-cover {
  position: relative;
  width: 72px;
  height: 72px;
  border-radius: 14px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
}

.m-letter {
  font-size: 26px;
  font-weight: 800;
  color: rgba(140, 70, 20, 0.72);
}

.m-info {
  flex: 1;
  min-width: 0;
}

.m-title-row {
  display: flex;
  align-items: center;
  gap: 5px;
}

.m-name {
  margin: 0;
  min-width: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 克制缩小的「广告」小标签 */
.ad-mini-tag {
  padding: 0 4px;
  height: 15px;
  line-height: 14px;
  border-radius: 3px;
  font-size: 9px;
  font-weight: 500;
  color: #b4783c;
  background: rgba(255, 168, 76, 0.1);
  border: 0.5px solid rgba(180, 120, 60, 0.35);
  flex-shrink: 0;
}

.delivery-pill {
  margin-left: auto;
  padding: 1px 6px;
  border-radius: 5px;
  background: rgba(0, 122, 255, 0.14);
  color: #3b82f6;
  font-size: 10px;
  font-weight: 600;
  flex-shrink: 0;
}

.closed-pill {
  margin-left: auto;
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--wm-bg-fill);
  color: var(--wm-text-3);
  font-size: 10px;
  font-weight: 600;
  flex-shrink: 0;
}

.m-stats-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 5px;
  font-size: 12px;
}

.m-rating {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  color: #ff6a00;
  font-weight: 700;
}

.m-meta {
  color: var(--wm-text-3);
}

.m-eta {
  margin-left: auto;
  color: var(--wm-text-4);
  font-size: 11.5px;
}

.m-fee-row {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-top: 3px;
  font-size: 12px;
  color: var(--wm-text-3);
}

.dot {
  color: var(--wm-text-4);
}

.m-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 6px;
}

.red-tag,
.coupon-tag {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 6px;
  border-radius: 5px;
  font-size: 10.5px;
  font-weight: 600;
}

.red-tag {
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  border: 0.5px solid rgba(255, 59, 48, 0.28);
}

.coupon-tag {
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
  border: 0.5px solid rgba(255, 149, 0, 0.28);
}

/* 商家内菜品实拍横滑货架：命中菜品贴最左侧高亮展示 */
.m-dish-shelf {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-top: 12px;
  padding-top: 10px;
  border-top: 0.5px solid var(--wm-border);
  overflow-x: auto;
}

.mini-dish {
  width: 82px;
  flex-shrink: 0;
  border-radius: 10px;
  padding: 3px;
  transition: transform 0.14s ease;
}

.mini-dish--matched {
  background: var(--wm-primary-50);
  box-shadow: inset 0 0 0 1px rgba(255, 59, 48, 0.28);
}

.mini-thumb {
  position: relative;
  width: 76px;
  height: 64px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  background-color: var(--wm-bg-fill);
}

.mini-letter {
  font-size: 20px;
  font-weight: 700;
  color: rgba(140, 70, 20, 0.65);
}

.mini-badge {
  position: absolute;
  top: 3px;
  left: 3px;
  padding: 1px 4px;
  border-radius: 4px;
  background: rgba(17, 24, 39, 0.68);
  color: #fff;
  font-size: 9px;
  font-weight: 600;
}

.mini-badge--hit {
  background: linear-gradient(135deg, #ff7a18 0%, #ff4500 100%);
}

.mini-name {
  margin-top: 4px;
  font-size: 11.5px;
  font-weight: 500;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.kw-hit {
  background: transparent;
  color: #ff5500;
  font-weight: 700;
}

.mini-price {
  margin-top: 2px;
  font-size: 12px;
  font-weight: 700;
  color: #ff4d4f;
}

/* ---------------- 空态与滚动条 ---------------- */
.empty-panel {
  text-align: center;
  padding-bottom: 24px;
}

.empty-suggest {
  margin-top: 4px;
}

.empty-hint {
  display: block;
  font-size: 12.5px;
  color: var(--wm-text-4);
  margin-bottom: 10px;
}

.no-scrollbar::-webkit-scrollbar {
  display: none;
}

.no-scrollbar {
  scrollbar-width: none;
}
</style>
