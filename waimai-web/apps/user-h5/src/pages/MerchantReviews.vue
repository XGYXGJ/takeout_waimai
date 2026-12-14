<template>
  <div class="reviews-page">
    <van-nav-bar :title="shopName ? `${shopName} · 评价` : '用户评价'" left-arrow @click-left="$router.back()" />

    <div class="reviews-wrap">
      <!-- 评分总览卡 -->
      <section class="score-card">
        <div class="score-left">
          <div class="score-big tabular-nums">{{ Number(summary.total > 0 ? (summary.avgRating ?? 5) : 5).toFixed(1) }}</div>
          <van-rate :model-value="Number(summary.total > 0 ? (summary.avgRating ?? 5) : 5)" allow-half readonly :size="14" color="#ff8a00" />
          <div class="score-sub">共 {{ summary.total || 0 }} 条评价</div>
        </div>
        <div class="score-divider"></div>
        <div class="score-right">
          <div class="rate-row">
            <span class="rate-label">好评率</span>
            <span class="rate-val tabular-nums">{{ summary.total > 0 ? (summary.goodRate ?? 0) : 100 }}%</span>
          </div>
          <div class="rate-row">
            <span class="rate-label">有图评价</span>
            <span class="rate-val tabular-nums">{{ withImageCount }} 条</span>
          </div>
          <div class="rate-row">
            <span class="rate-label">差评数</span>
            <span class="rate-val tabular-nums">{{ badCount }} 条</span>
          </div>
        </div>
      </section>

      <!-- 筛选胶囊 -->
      <section class="filter-chips">
        <button
          v-for="f in filters"
          :key="f.value"
          type="button"
          class="chip"
          :class="{ active: filter === f.value }"
          @click="filter = f.value"
        >
          {{ f.label }}
          <span class="chip-num">{{ f.count }}</span>
        </button>
      </section>

      <!-- 评价列表 -->
      <section class="review-list" v-if="filteredRecords.length">
        <article class="review-card" v-for="r in filteredRecords" :key="r.id">
          <div class="rc-head">
            <div class="rc-avatar">{{ (r.userName || '匿').slice(0, 1) }}</div>
            <div class="rc-user">
              <div class="rc-name">{{ r.userName || '匿名食客' }}</div>
              <div class="rc-stars">
                <van-rate :model-value="r.rating" readonly :size="12" color="#ff8a00" />
                <span class="rc-time">{{ (r.createdAt || '').slice(0, 10) }}</span>
              </div>
            </div>
            <span v-if="r.sentiment === 'POS'" class="sent-pill sent-pill--pos">好评</span>
            <span v-else-if="r.sentiment === 'NEG'" class="sent-pill sent-pill--neg">差评</span>
          </div>

          <p class="rc-content">{{ r.content }}</p>

          <div class="rc-imgs" v-if="parseImages(r.images).length">
            <van-image
              v-for="(img, idx) in parseImages(r.images)"
              :key="idx"
              :src="img"
              width="78"
              height="78"
              fit="cover"
              radius="8"
              @click="preview(parseImages(r.images), idx)"
            />
          </div>

          <div class="rc-reply" v-if="r.reply">
            <span class="rc-reply-label">商家回复：</span>
            <span>{{ r.reply }}</span>
          </div>
        </article>
      </section>

      <van-empty v-else-if="!loading" description="该分类下暂无评价" />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute } from 'vue-router';
import { showImagePreview } from 'vant';
import { apiMerchantDetail, apiMerchantReviews } from '@/api';

const route = useRoute();
const merchantId = Number(route.params.id);

const loading = ref(true);
const shopName = ref('');
const filter = ref<'all' | 'good' | 'image' | 'bad'>('all');
const summary = ref<any>({ avgRating: 5, total: 0, goodRate: 100, records: [] });

function parseImages(raw: any): string[] {
  if (!raw) return [];
  if (Array.isArray(raw)) return raw.filter(Boolean);
  try {
    const parsed = JSON.parse(String(raw));
    if (Array.isArray(parsed)) return parsed.filter(Boolean);
  } catch {
    /* ignore */
  }
  return String(raw).split(',').map((s) => s.trim()).filter(Boolean);
}

const allRecords = computed<any[]>(() => summary.value.records || []);
const goodCount = computed(() => allRecords.value.filter((r) => Number(r.rating || 0) >= 4).length);
const badCount = computed(() => allRecords.value.filter((r) => Number(r.rating || 0) <= 2 || r.sentiment === 'NEG').length);
const withImageCount = computed(() => allRecords.value.filter((r) => parseImages(r.images).length > 0).length);

const filters = computed(() => [
  { label: '全部', value: 'all' as const, count: allRecords.value.length },
  { label: '好评', value: 'good' as const, count: goodCount.value },
  { label: '有图', value: 'image' as const, count: withImageCount.value },
  { label: '差评', value: 'bad' as const, count: badCount.value },
]);

const filteredRecords = computed(() =>
  allRecords.value.filter((r) => {
    if (filter.value === 'good') return Number(r.rating || 0) >= 4;
    if (filter.value === 'image') return parseImages(r.images).length > 0;
    if (filter.value === 'bad') return Number(r.rating || 0) <= 2 || r.sentiment === 'NEG';
    return true;
  }),
);

function preview(images: string[], startPosition: number) {
  showImagePreview({ images, startPosition });
}

onMounted(async () => {
  loading.value = true;
  try {
    const [revRes, mRes] = await Promise.allSettled([
      apiMerchantReviews(merchantId),
      apiMerchantDetail(merchantId),
    ]);
    if (revRes.status === 'fulfilled' && revRes.value) {
      summary.value = revRes.value;
    }
    if (mRes.status === 'fulfilled' && mRes.value) {
      const m: any = mRes.value;
      const name = m.shopName || m.merchant?.shopName;
      if (name) shopName.value = name;
    }
  } finally {
    loading.value = false;
  }
});
</script>

<style scoped>
.reviews-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: 32px;
}

.reviews-wrap {
  max-width: 780px;
  margin: 0 auto;
  padding: 12px;
}

.score-card {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 18px 16px;
  margin-bottom: 12px;
  border-radius: 18px;
  background: var(--wm-bg-card);
  box-shadow: var(--wm-shadow-1);
}

.score-left {
  flex: 0 0 116px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
}

.score-big {
  font-size: 32px;
  font-weight: 700;
  color: var(--wm-primary);
  line-height: 1;
}

.score-sub {
  font-size: 11.5px;
  color: var(--wm-text-3);
}

.score-divider {
  width: 1px;
  height: 58px;
  background: var(--wm-hairline);
}

.score-right {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.rate-row {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
}

.rate-label {
  color: var(--wm-text-3);
}

.rate-val {
  font-weight: 600;
  color: var(--wm-text-1);
}

.filter-chips {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.chip {
  border: 0.5px solid var(--wm-border);
  background: var(--wm-bg-card);
  color: var(--wm-text-2);
  border-radius: 999px;
  padding: 5px 12px;
  font-size: 12.5px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.chip.active {
  background: var(--wm-primary-50);
  border-color: var(--wm-primary);
  color: var(--wm-primary);
  font-weight: 600;
}

.chip-num {
  font-size: 11px;
  opacity: 0.85;
  font-variant-numeric: tabular-nums;
}

.review-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.review-card {
  padding: 14px 15px;
  border-radius: 16px;
  background: var(--wm-bg-card);
  box-shadow: var(--wm-shadow-1);
}

.rc-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.rc-avatar {
  flex: 0 0 34px;
  width: 34px;
  height: 34px;
  border-radius: 50%;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-size: 13.5px;
  font-weight: 700;
  display: grid;
  place-items: center;
}

.rc-user {
  flex: 1;
  min-width: 0;
}

.rc-name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--wm-text-1);
}

.rc-stars {
  margin-top: 2px;
  display: flex;
  align-items: center;
  gap: 8px;
}

.rc-time {
  font-size: 11px;
  color: var(--wm-text-4);
  font-variant-numeric: tabular-nums;
}

.sent-pill {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 600;
}

.sent-pill--pos {
  background: var(--wm-mint-bg);
  color: var(--wm-mint-text);
}

.sent-pill--neg {
  background: var(--wm-primary-50);
  color: var(--wm-primary);
}

.rc-content {
  margin: 10px 0 0;
  font-size: 14px;
  line-height: 1.55;
  color: var(--wm-text-1);
}

.rc-imgs {
  margin-top: 10px;
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.rc-reply {
  margin-top: 10px;
  padding: 8px 10px;
  border-radius: 10px;
  background: var(--wm-bg-page);
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--wm-text-2);
}

.rc-reply-label {
  font-weight: 600;
  color: var(--wm-text-1);
}

.tabular-nums {
  font-variant-numeric: tabular-nums;
}
</style>
