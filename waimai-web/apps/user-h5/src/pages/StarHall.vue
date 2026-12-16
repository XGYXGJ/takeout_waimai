<template>
  <div class="star-hall-page">
    <!-- 炫酷流光液态玻璃 Hero 区 -->
    <section class="hero-stage">
      <div class="hero-orb hero-orb--gold" aria-hidden="true"></div>
      <div class="hero-orb hero-orb--rose" aria-hidden="true"></div>
      <div class="hero-orb hero-orb--cyan" aria-hidden="true"></div>

      <div class="hero-topbar">
        <button type="button" class="glass-circle-btn pressable" aria-label="返回" @click="goBack">
          <van-icon name="arrow-left" size="18" />
        </button>
        <div class="hero-city-pill liquid-glass">
          <van-icon name="location" size="13" />
          <span>{{ city || '当前城市' }}</span>
          <span class="hero-week-dot">·</span>
          <span>{{ weekKey || '本周' }}</span>
        </div>
        <button type="button" class="glass-circle-btn pressable" aria-label="刷新" @click="load">
          <van-icon name="replay" size="16" :class="{ spinning: loading }" />
        </button>
      </div>

      <div class="hero-content">
        <div class="hero-kicker">
          <van-icon name="medal" size="13" />
          <span>WEEKLY STAR SELECTION</span>
        </div>
        <h1 class="hero-title">本周星选餐厅</h1>
        <p class="hero-sub">
          {{ city ? `${city}全城优选口碑好店` : '同城优选口碑好店' }} · 招牌美味直达 · 每周一焕新揭晓
        </p>
      </div>
    </section>

    <!-- 星选餐厅大卡列表（按名次顺序呈现，无 TOP 标签） -->
    <main class="star-body">
      <div v-if="loading && !winners.length" class="star-skeleton-grid">
        <div v-for="i in 3" :key="i" class="star-skeleton-card">
          <van-skeleton title avatar :row="4" />
        </div>
      </div>

      <div v-else-if="winners.length" class="star-cards-grid">
        <article
          v-for="(w, idx) in winners"
          :key="w.merchantId"
          class="spotlight-card"
          :style="{ '--stagger': `${idx * 70}ms` }"
          @click="enterShop(w.merchantId)"
        >
          <!-- 门店封面视觉头图 -->
          <div class="spot-banner" :style="coverFallbackStyle(w.merchantId)">
            <img
              v-if="w.cover || w.logo"
              :src="resolveAssetUrl(w.cover || w.logo)"
              alt=""
              class="spot-banner-img"
              loading="lazy"
            />
            <div class="spot-banner-scrim"></div>
            <div class="spot-banner-inner">
              <div class="spot-avatar" :style="thumbFallbackStyle(w.merchantId)">
                <img
                  v-if="w.logo || w.cover"
                  :src="resolveAssetUrl(w.logo || w.cover)"
                  :alt="w.shopName || '门店'"
                  class="spot-cover-img"
                  loading="lazy"
                />
                <span v-else class="spot-avatar-letter">{{ (w.shopName || '店')[0] }}</span>
              </div>
              <div class="spot-head-meta">
                <div class="spot-name-row">
                  <h2 class="spot-name">{{ w.shopName }}</h2>
                  <span class="spot-rating">
                    <van-icon name="star" size="11" />
                    {{ Number(w.rating || 4.8).toFixed(1) }}
                  </span>
                </div>
                <div class="spot-metrics tabular-nums">
                  <span>月售 {{ salesText(w.monthlySales) }}</span>
                  <span>·</span>
                  <span>起送 ¥{{ trimMoney(w.minOrderAmount) }}</span>
                  <span>·</span>
                  <span>{{ Number(w.deliveryFee || 0) <= 0 ? '免配送费' : `配送 ¥${trimMoney(w.deliveryFee)}` }}</span>
                  <template v-if="w.distanceKm != null">
                    <span>·</span>
                    <span>{{ w.distanceKm }}km</span>
                  </template>
                </div>
                <div v-if="w.notice || w.address" class="spot-notice">
                  {{ w.notice || w.address }}
                </div>
              </div>
            </div>
          </div>

          <!-- 3 道精选招牌菜 -->
          <div class="spot-dishes-section" @click.stop>
            <div class="spot-dishes-head">
              <span class="spot-dishes-title">星选招牌菜</span>
              <button type="button" class="spot-enter-btn pressable" @click="enterShop(w.merchantId)">
                进店选购
                <van-icon name="arrow" size="11" />
              </button>
            </div>

            <div class="spot-dishes-grid" v-if="w.showcaseDishes && w.showcaseDishes.length">
              <div
                v-for="d in w.showcaseDishes.slice(0, 3)"
                :key="d.id"
                class="spot-dish-card pressable"
                @click="openDish(w.merchantId, d.id)"
              >
                <div class="spot-dish-img" :style="thumbFallbackStyle(d.id)">
                  <img
                    v-if="d.image"
                    :src="resolveAssetUrl(d.image)"
                    :alt="d.name || '招牌菜'"
                    class="spot-cover-img"
                    loading="lazy"
                  />
                  <span v-else class="spot-dish-letter">{{ (d.name || '菜')[0] }}</span>
                  <span class="spot-dish-sales tabular-nums">月售 {{ d.monthlySales || 0 }}</span>
                </div>
                <div class="spot-dish-name">{{ d.name }}</div>
                <div class="spot-dish-foot">
                  <span class="price spot-dish-price">{{ trimMoney(d.price) }}</span>
                  <button
                    type="button"
                    class="spot-add-btn pressable"
                    aria-label="加入购物车"
                    @click.stop="quickAdd(w.merchantId, d)"
                  >
                    <van-icon name="plus" size="12" />
                  </button>
                </div>
              </div>
            </div>
          </div>
        </article>
      </div>

      <div v-else class="star-empty-card">
        <van-empty :description="`${city || '当前城市'}本周星选餐厅筹备中，去首页看看附近好店吧`" />
        <van-button round type="primary" color="var(--wm-primary)" size="small" @click="router.replace('/')">
          返回首页逛逛
        </van-button>
      </div>
    </main>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { getSavedLocation, resolveAssetUrl } from '@waimai/shared';
import { apiHallWinners, apiCartAdd } from '@/api';
import { trackImpressions, trackTrafficEvent, rememberShopSource } from '@/utils/traffic';

const router = useRouter();
const loading = ref(true);
const weekKey = ref('');
const city = ref('');
const winners = ref<any[]>([]);

const FALLBACK_GRADIENTS = [
  'linear-gradient(135deg, #fff1eb 0%, #ffd8c2 100%)',
  'linear-gradient(135deg, #fff5e1 0%, #ffe0a3 100%)',
  'linear-gradient(135deg, #f0f7ff 0%, #d2e7ff 100%)',
  'linear-gradient(135deg, #eefaf2 0%, #c8efd5 100%)',
];

function extractCity(text?: string): string | undefined {
  if (!text) return undefined;
  const m = text.match(/(?:省|自治区)?([\u4e00-\u9fa5]{2,6}?市)/);
  if (m?.[1]) {
    const hit = m[1];
    const idx = hit.lastIndexOf('省');
    return idx >= 0 ? hit.slice(idx + 1) : hit;
  }
  return undefined;
}

function thumbFallbackStyle(seed = 0) {
  return { background: FALLBACK_GRADIENTS[Math.abs(Number(seed || 0)) % FALLBACK_GRADIENTS.length] };
}

function coverFallbackStyle(seed = 0) {
  const darkGradients = [
    'linear-gradient(135deg, #3b1d0a 0%, #8c3b0e 100%)',
    'linear-gradient(135deg, #1b2440 0%, #3a4f8a 100%)',
    'linear-gradient(135deg, #2a183b 0%, #69308c 100%)',
  ];
  return { background: darkGradients[Math.abs(Number(seed || 0)) % darkGradients.length] };
}

function trimMoney(v: any) {
  const n = Number(v || 0);
  if (!Number.isFinite(n)) return '0';
  return Number.isInteger(n) ? String(n) : n.toFixed(1);
}

function salesText(sales?: number) {
  const n = Number(sales || 0);
  if (n >= 1000) return `${Math.floor(n / 100) * 100}+`;
  return String(n);
}

function goBack() {
  if (window.history.length > 1) router.back();
  else router.replace('/');
}

function enterShop(merchantId: number) {
  rememberShopSource(merchantId, 'STAR_HALL');
  router.push({ path: `/merchant/${merchantId}`, query: { source: 'STAR_HALL' } });
}

function openDish(merchantId: number, dishId: number) {
  rememberShopSource(merchantId, 'STAR_HALL');
  trackTrafficEvent({ merchantId, eventType: 'ENTER', source: 'STAR_HALL', dishId });
  router.push({ path: `/merchant/${merchantId}/dish/${dishId}`, query: { source: 'STAR_HALL' } });
}

async function quickAdd(merchantId: number, dish: any) {
  if (dish?.specsJson) {
    try {
      const parsed = JSON.parse(String(dish.specsJson));
      if (Array.isArray(parsed) && parsed.length > 0) {
        showToast('该菜品含多规格，请进店选择口味/份量');
        openDish(merchantId, dish.id);
        return;
      }
    } catch { /* ignore */ }
  }
  try {
    await apiCartAdd(dish.id, 1);
    rememberShopSource(merchantId, 'STAR_HALL');
    trackTrafficEvent({ merchantId, eventType: 'CART_ADD', source: 'STAR_HALL', dishId: dish.id });
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    showToast({ message: `已加购「${dish.name || '招牌菜'}」`, position: 'bottom' });
  } catch (e: any) {
    showToast(e?.message || '加购失败，请进店查看');
  }
}

async function load() {
  loading.value = true;
  try {
    const loc = getSavedLocation();
    const res: any = await apiHallWinners(loc?.lng, loc?.lat, extractCity(loc?.text));
    if (Array.isArray(res)) {
      winners.value = res;
    } else {
      weekKey.value = res?.weekKey || '';
      city.value = res?.city || '';
      winners.value = Array.isArray(res?.winners) ? res.winners : [];
    }
    if (winners.value.length) {
      trackImpressions(
        winners.value
          .filter((w: any) => w.merchantId)
          .map((w: any) => ({ merchantId: w.merchantId, source: 'STAR_HALL' as const }))
      );
    }
  } catch {
    winners.value = [];
  } finally {
    loading.value = false;
  }
}

onMounted(load);
</script>

<style scoped>
.star-hall-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: calc(36px + env(safe-area-inset-bottom));
}

/* ==================== 星耀流光 Hero ==================== */
.hero-stage {
  position: relative;
  overflow: hidden;
  padding: 14px 16px 34px;
  background: linear-gradient(145deg, #12131c 0%, #1d1a2c 48%, #261816 100%);
  color: #fff;
  border-radius: 0 0 30px 30px;
  box-shadow: 0 14px 36px rgba(15, 23, 42, 0.22);
}

.hero-orb {
  position: absolute;
  border-radius: 50%;
  filter: blur(44px);
  opacity: 0.65;
  pointer-events: none;
  animation: orbFloat 9s ease-in-out infinite alternate;
}

.hero-orb--gold {
  width: 220px;
  height: 220px;
  top: -70px;
  left: -40px;
  background: radial-gradient(circle, #ffb800 0%, rgba(255, 136, 0, 0) 70%);
}

.hero-orb--rose {
  width: 240px;
  height: 240px;
  top: -50px;
  right: -60px;
  background: radial-gradient(circle, #ff3b30 0%, rgba(255, 59, 48, 0) 70%);
  animation-delay: -3s;
}

.hero-orb--cyan {
  width: 180px;
  height: 180px;
  bottom: -80px;
  left: 42%;
  background: radial-gradient(circle, #5e5ce6 0%, rgba(94, 92, 230, 0) 70%);
  animation-delay: -5s;
}

@keyframes orbFloat {
  from { transform: translate(0, 0) scale(1); }
  to { transform: translate(14px, 10px) scale(1.12); }
}

.hero-topbar {
  position: relative;
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  max-width: 1100px;
  margin: 0 auto 22px;
}

.glass-circle-btn {
  width: 38px;
  height: 38px;
  border-radius: 50%;
  border: 1px solid rgba(255, 255, 255, 0.28);
  background: rgba(255, 255, 255, 0.14);
  backdrop-filter: blur(18px);
  -webkit-backdrop-filter: blur(18px);
  color: #fff;
  display: grid;
  place-items: center;
  cursor: pointer;
}

.hero-city-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 6px 14px;
  border-radius: 999px;
  font-size: 12.5px;
  font-weight: 600;
  color: #fff;
  background: rgba(255, 255, 255, 0.14);
  border: 1px solid rgba(255, 255, 255, 0.26);
}

.hero-week-dot {
  opacity: 0.6;
}

.hero-content {
  position: relative;
  z-index: 2;
  max-width: 1100px;
  margin: 0 auto;
  text-align: center;
}

.hero-kicker {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 12px;
  border-radius: 999px;
  background: rgba(255, 196, 61, 0.16);
  border: 1px solid rgba(255, 214, 102, 0.35);
  color: #ffd666;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.12em;
}

.hero-title {
  margin: 12px 0 6px;
  font-size: 30px;
  font-weight: 800;
  letter-spacing: -0.025em;
  background: linear-gradient(120deg, #fff7df 0%, #ffd666 42%, #ff9f43 100%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}

.hero-sub {
  margin: 0;
  font-size: 13px;
  color: rgba(255, 255, 255, 0.78);
}

.spinning {
  animation: spin 0.9s linear infinite;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

/* ==================== 星选门店大卡 ==================== */
.star-body {
  max-width: 1100px;
  margin: -18px auto 0;
  padding: 0 14px;
  position: relative;
  z-index: 4;
}

.star-skeleton-grid,
.star-cards-grid {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.star-skeleton-card {
  padding: 18px;
  border-radius: 24px;
  background: var(--wm-bg-card);
  border: 1px solid var(--wm-border);
}

.spotlight-card {
  background: var(--wm-bg-card);
  border-radius: 26px;
  border: 1px solid var(--wm-border);
  box-shadow: var(--wm-shadow-2);
  overflow: hidden;
  cursor: pointer;
  animation: cardRise 0.5s cubic-bezier(0.22, 1, 0.36, 1) both;
  animation-delay: var(--stagger, 0ms);
}

@keyframes cardRise {
  from { opacity: 0; transform: translateY(16px); }
  to { opacity: 1; transform: translateY(0); }
}

.spot-banner {
  position: relative;
  padding: 18px 16px 16px;
  min-height: 118px;
  display: flex;
  align-items: flex-end;
  overflow: hidden;
}

.spot-banner-img {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.spot-cover-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.spot-banner-scrim {
  position: absolute;
  inset: 0;
  background: linear-gradient(180deg, rgba(14, 15, 22, 0.34) 0%, rgba(14, 15, 22, 0.84) 100%);
}

.spot-banner-inner {
  position: relative;
  z-index: 1;
  width: 100%;
  display: flex;
  align-items: center;
  gap: 12px;
  color: #fff;
}

.spot-avatar {
  width: 58px;
  height: 58px;
  border-radius: 16px;
  flex-shrink: 0;
  border: 2px solid rgba(255, 255, 255, 0.72);
  box-shadow: 0 6px 18px rgba(0, 0, 0, 0.32);
  display: grid;
  place-items: center;
  overflow: hidden;
}

.spot-avatar-letter {
  font-size: 22px;
  font-weight: 800;
  color: rgba(28, 28, 30, 0.65);
}

.spot-head-meta {
  flex: 1;
  min-width: 0;
}

.spot-name-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.spot-name {
  margin: 0;
  font-size: 18px;
  font-weight: 800;
  color: #fff;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.spot-rating {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 9px;
  border-radius: 999px;
  background: rgba(255, 204, 0, 0.22);
  border: 1px solid rgba(255, 214, 102, 0.48);
  color: #ffd666;
  font-size: 12px;
  font-weight: 700;
}

.spot-metrics {
  margin-top: 5px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.86);
}

.spot-notice {
  margin-top: 4px;
  font-size: 11.5px;
  color: rgba(255, 255, 255, 0.68);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 招牌菜陈列 */
.spot-dishes-section {
  padding: 14px 15px 16px;
}

.spot-dishes-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 11px;
}

.spot-dishes-title {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.spot-enter-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 5px 12px;
  border-radius: 999px;
  border: none;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}

.spot-dishes-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.spot-dish-card {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
}

.spot-dish-img {
  position: relative;
  width: 100%;
  aspect-ratio: 1 / 1;
  border-radius: 14px;
  overflow: hidden;
  display: grid;
  place-items: center;
  border: 1px solid var(--wm-hairline);
}

.spot-dish-letter {
  font-size: 20px;
  font-weight: 700;
  color: rgba(28, 28, 30, 0.45);
}

.spot-dish-sales {
  position: absolute;
  left: 6px;
  bottom: 6px;
  padding: 2px 6px;
  border-radius: 6px;
  background: rgba(15, 23, 42, 0.62);
  backdrop-filter: blur(8px);
  color: #fff;
  font-size: 10px;
  font-weight: 600;
}

.spot-dish-name {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.spot-dish-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
}

.spot-dish-price {
  font-size: 14.5px;
}

.spot-add-btn {
  width: 24px;
  height: 24px;
  border-radius: 50%;
  border: none;
  background: var(--wm-primary);
  color: #fff;
  display: grid;
  place-items: center;
  cursor: pointer;
  box-shadow: 0 3px 10px rgba(255, 59, 48, 0.30);
}

.star-empty-card {
  padding: 36px 16px;
  border-radius: 24px;
  background: var(--wm-bg-card);
  border: 1px solid var(--wm-border);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}

@media (min-width: 768px) {
  .hero-stage {
    padding: 20px 24px 44px;
  }

  .hero-title {
    font-size: 36px;
  }

  .star-cards-grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(330px, 1fr));
    gap: 18px;
  }
}
</style>
