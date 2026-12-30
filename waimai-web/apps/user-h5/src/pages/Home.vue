<template>
  <div class="home">
    <!-- 顶部悬浮液态玻璃胶囊：定位 + 搜索 + 主题切换 + 宽屏购物车角标 -->
    <div class="nav-float-wrap">
      <header class="apple-nav liquid-glass">
        <div class="nav-top">
          <div class="nav-left">
            <span class="nav-brand-logo" v-html="brandLogoSvg" aria-hidden="true"></span>
            <button class="loc-pill pressable" type="button" @click="goLocation">
              <van-icon name="location" size="15" class="loc-pin" />
              <span class="loc-text">{{ locationText }}</span>
              <van-icon name="arrow-down" size="11" class="loc-caret" />
            </button>
          </div>
          <div class="nav-actions">
            <button
              class="icon-btn theme-btn pressable"
              type="button"
              :aria-label="resolvedTheme === 'dark' ? '切换浅色模式' : '切换暗色模式'"
              :title="resolvedTheme === 'dark' ? '切换浅色模式' : '切换暗色模式'"
              @click.stop="handleToggleTheme"
            >
              <span class="theme-emoji">{{ resolvedTheme === 'dark' ? '☀️' : '🌙' }}</span>
            </button>
            <button class="icon-btn pressable" type="button" aria-label="刷新定位" @click.stop="refreshLocation">
              <van-icon name="replay" size="15" />
            </button>
            <button
              class="icon-btn nav-cart-btn pressable"
              type="button"
              aria-label="打开点餐车"
              @click.stop="openWideCartDrawer"
            >
              <van-icon name="shopping-cart-o" size="16" />
              <span v-if="cartCount > 0" class="nav-cart-badge">{{ cartBadge }}</span>
            </button>
          </div>
        </div>

        <div class="search-wrap">
          <div class="ios-search">
            <van-icon name="search" size="15" class="search-icon" />
            <input
              v-model="keyword"
              class="search-input"
              type="search"
              placeholder="搜索附近商家、招牌菜品"
              @keyup.enter="goSearch"
            />
            <button v-if="keyword" class="search-clear" type="button" @click="keyword = ''">
              <van-icon name="clear" size="14" />
            </button>
            <button class="search-go pressable" type="button" @click="goSearch">搜索</button>
          </div>
        </div>
      </header>
    </div>

    <!-- 分类入口：Apple Squircle 柔色图标行 -->
    <nav class="cats no-scrollbar" v-if="categories.length" aria-label="商家分类">
      <button
        class="cat-item pressable"
        :class="{ active: categoryId === undefined }"
        type="button"
        @click="filterCategory(undefined)"
      >
        <span class="cat-squircle cat-squircle--all">
          <van-icon name="apps-o" size="20" />
        </span>
        <span class="cat-label">全部</span>
      </button>
      <button
        v-for="(c, idx) in categories"
        :key="c.id"
        class="cat-item pressable"
        :class="{ active: categoryId === c.id }"
        type="button"
        @click="filterCategory(c.id)"
      >
        <span class="cat-squircle" :class="`cat-tone--${idx % 5}`">
          <van-icon :name="c.icon || 'shop-o'" size="20" />
        </span>
        <span class="cat-label">{{ c.name }}</span>
      </button>
    </nav>

    <main class="feed">
      <!-- 卡片 1：仿参考图「爆品团 / AI 每日精选」双层大卡片 -->
      <section class="feed-card promo-card" v-if="recommends.length || recLoading">
        <div class="card-head">
          <div class="brand-tile brand-tile--promo">
            <div class="brand-tile-top">
              <span class="brand-tile-word">AI 精选</span>
            </div>
            <div class="brand-tile-foot">超值外卖</div>
          </div>

          <div class="head-meta">
            <h2 class="head-title">AI 严选好味 · 一口价直达</h2>
            <div class="head-subrow">
              <span class="meta-text">智能口味匹配 · 1份起送</span>
              <span class="meta-eta">最快25分钟送达</span>
            </div>
            <div class="pill-row">
              <span class="soft-pill soft-pill--amber">{{ recDegraded ? '全城热销榜' : 'AI 口味严选' }}</span>
              <span class="soft-pill soft-pill--primary">领券更省</span>
            </div>
          </div>
        </div>

        <!-- 骨架屏（仅首次无数据时展示，刷新时不卸载列表防闪烁） -->
        <div class="shelf no-scrollbar" v-if="recLoading && !recommends.length">
          <div class="dish-tile skeleton-tile" v-for="i in 4" :key="i">
            <van-skeleton :row="3" :row-width="['100%','80%','55%']" />
          </div>
        </div>

        <!-- 底部横向货架：左侧「官方补贴 / 领券」竖卡 + AI 推荐菜品横向滑条 -->
        <div class="shelf no-scrollbar" v-else>
          <article class="promo-pillar pressable" @click="$router.push('/coupon-hall')">
            <div class="promo-pillar-body">
              <span class="promo-pillar-big">领券<br />补贴</span>
            </div>
            <div class="promo-pillar-foot">爆品好货</div>
          </article>

          <article
            class="dish-tile pressable"
            v-for="r in recommends"
            :key="r.dishId"
            @click="clickRecommend(r)"
          >
            <div class="dish-thumb" :style="thumbStyle(r.image, r.dishId)">
              <span v-if="!r.image" class="thumb-initial">{{ (r.dishName || '菜')[0] }}</span>
              <span
                v-if="sourceLabel(r.source)"
                class="thumb-badge"
                :class="`badge--${(r.source || 'hot').toLowerCase()}`"
              >
                {{ sourceLabel(r.source) }}
              </span>
              <span class="thumb-caption">{{ r.reason || r.merchantName || '近期热门' }}</span>
            </div>
            <h3 class="dish-name">{{ r.dishName }}</h3>
            <div class="dish-price-row">
              <div class="dish-price-group">
                <span class="price dish-price">{{ formatPrice(r.price) }}</span>
                <span class="price-note">一口价</span>
              </div>
              <button
                class="quick-add pressable"
                type="button"
                aria-label="加入购物车"
                @click.stop="quickAdd(r.dishId, r.dishName, r.merchantId, 'RECOMMEND', r.specsJson)"
              >
                <van-icon name="plus" size="12" />
              </button>
            </div>
          </article>
        </div>
      </section>

      <!-- 本周星选（按当前城市展示当选前 3 名；展示店铺照片及最多 3 道招牌菜，无 TOP 标签） -->
      <section class="star-strip" v-if="winners.length">
        <div class="strip-head">
          <span class="strip-title">
            <van-icon name="medal" size="14" class="strip-icon" />
            本周星选
            <span v-if="starCity" class="strip-city-tag">{{ starCity }}</span>
          </span>
          <button type="button" class="strip-more-btn pressable" @click="router.push('/star-hall')">
            星选专场 ›
          </button>
        </div>
        <div class="star-row no-scrollbar">
          <article
            class="star-card pressable"
            v-for="w in winners"
            :key="w.merchantId"
            @click="goMerchant(w.merchantId, 'STAR_HALL')"
          >
            <div class="star-shop-head">
              <div class="star-avatar" :style="thumbStyle(w.logo || w.cover, w.merchantId)">
                <span v-if="!w.logo && !w.cover" class="star-avatar-letter">{{ (w.shopName || '店')[0] }}</span>
              </div>
              <div class="star-info">
                <div class="star-name-row">
                  <span class="star-name">{{ w.shopName }}</span>
                  <span class="star-rating">
                    <van-icon name="star" size="10" />
                    {{ Number(w.rating || 4.8).toFixed(1) }}
                  </span>
                </div>
                <div class="star-meta">
                  月售{{ salesText(w.monthlySales) }}<template v-if="w.distanceKm != null"> · {{ w.distanceKm }}km</template>
                </div>
              </div>
            </div>

            <div class="star-dishes" v-if="w.showcaseDishes && w.showcaseDishes.length" @click.stop>
              <div
                v-for="d in w.showcaseDishes.slice(0, 3)"
                :key="d.id"
                class="star-dish-mini pressable"
                @click="goStarDish(w.merchantId, d.id)"
              >
                <div class="star-dish-thumb" :style="thumbStyle(d.image, d.id)">
                  <span v-if="!d.image" class="star-dish-letter">{{ (d.name || '菜')[0] }}</span>
                </div>
                <div class="star-dish-name">{{ d.name }}</div>
                <div class="star-dish-price price">{{ formatPrice(d.price) }}</div>
              </div>
            </div>
          </article>
        </div>
      </section>

      <!-- 筛选与排序分段条（Apple Segmented 风格） -->
      <div class="sort-bar">
        <h2 class="sort-heading">
          附近好店
          <van-loading v-if="loading && merchants.length" size="13" class="sort-inline-spin" />
        </h2>
        <div ref="sortSegRef" class="segmented">
          <button
            v-for="opt in sortItems"
            :key="opt.key"
            type="button"
            class="seg-btn"
            :class="{ active: sortType === opt.key }"
            @click="selectSort(opt.key)"
          >{{ opt.label }}</button>
        </div>
      </div>

      <!-- 骨架屏（仅首次加载无数据时显示；切换排序/分类保持列表挂载，杜绝高度塌缩与整屏闪烁） -->
      <div v-if="loading && !merchants.length" class="feed-card">
        <van-skeleton title avatar :row="4" />
      </div>

      <!-- 卡片 2：商家双层信息流卡片（含真实菜品横向加购） -->
      <div class="merchant-grid" :class="{ 'is-updating': loading && merchants.length }" v-else>
        <article
          class="feed-card merchant-card"
          v-for="(m, idx) in merchants"
          :key="m.id"
          @click="openMerchantCard(m, idx)"
        >
          <!-- 上半部：商家头像 + 完整经营/评价/优惠标签 -->
          <div class="card-head">
            <div class="merchant-avatar" :style="thumbStyle(m.logo || m.cover, m.id)">
              <span v-if="!m.logo && !m.cover" class="avatar-letter">{{ (m.shopName || '店')[0] }}</span>
              <span class="corner-flag" :class="m.isAd ? 'corner-flag--ad' : 'corner-flag--brand'">
                {{ m.isAd ? '广告' : (isWinner(m.id) ? '星选' : '品牌') }}
              </span>
            </div>

            <div class="head-meta head-meta--clean">
              <!-- 第 1 层：店名 + 评分角标 -->
              <div class="merchant-title-row">
                <h3 class="head-title merchant-name">{{ m.shopName }}</h3>
                <span class="rating-pill">
                  <van-icon name="star" size="11" />
                  {{ Number(m.rating || 4.6).toFixed(1) }}
                </span>
              </div>

              <!-- 第 2 层：月售 · 时效/距离 · 起送与配送费 -->
              <div class="head-subrow">
                <span class="meta-text">
                  月售{{ salesText(m.monthlySales) }} · 起送¥{{ trimMoney(m.minOrderAmount) }} · 配送¥{{ trimMoney(m.deliveryFee) }}
                </span>
                <span class="meta-eta">
                  {{ m.etaMinutes || 28 }}分钟<template v-if="m.distanceKm"> · {{ m.distanceKm }}km</template>
                </span>
              </div>

              <!-- 第 3 层：最多 1-2 个柔和胶囊标签（去多余红框描边） -->
              <div class="soft-tag-row">
                <span
                  v-for="tag in merchantCompactTags(m)"
                  :key="tag.text"
                  class="soft-pill"
                  :class="tag.tone"
                >
                  {{ tag.text }}
                </span>
              </div>
            </div>
          </div>

          <!-- 下半部：横向菜品预览货架（带店铺红包竖卡 + 真实菜品一键 + 加购） -->
          <div class="shelf no-scrollbar" v-if="m.previewDishes && m.previewDishes.length">
            <!-- 若商家有生效优惠券，左侧渲染仿「超级吃货卡」暖金红包竖卡 -->
            <div
              class="coupon-pillar pressable"
              v-if="m.coupons && m.coupons.length"
              @click.stop="goMerchant(m.id, m.isAd ? 'SEARCH_AD' : 'HOME_HALL')"
            >
              <span class="coupon-pillar-top">
                <van-icon name="diamond" size="10" /> 店铺红包
              </span>
              <div class="coupon-pillar-val" v-if="isDiscountCoupon(m.coupons[0])">
                {{ (Number(m.coupons[0].discountRate) * 10).toFixed(1) }}<span class="coupon-yuan">折</span>
              </div>
              <div class="coupon-pillar-val" v-else>
                <span class="coupon-yuan">¥</span>{{ trimMoney(m.coupons[0].discountAmount || 5) }}
              </div>
              <div class="coupon-pillar-desc">
                满{{ trimMoney(m.coupons[0].thresholdAmount || 20) }}可用
              </div>
              <div class="coupon-pillar-btn">进店领券 ›</div>
            </div>

            <div
              class="dish-tile pressable"
              v-for="dish in m.previewDishes"
              :key="dish.id"
              @click.stop="goMerchant(m.id, m.isAd ? 'SEARCH_AD' : 'HOME_HALL')"
            >
              <div class="dish-thumb" :style="thumbStyle(dish.image, dish.id)">
                <span v-if="!dish.image" class="thumb-initial">{{ (dish.name || '菜')[0] }}</span>
                <span class="thumb-badge" :class="dish.isRecommend === 1 ? 'badge--sign' : 'badge--hot'">
                  {{ dish.isRecommend === 1 ? '招牌' : '热销' }}
                </span>
                <span class="thumb-caption">{{ dishSubtitle(dish) }}</span>
              </div>
              <h4 class="dish-name">{{ dish.name }}</h4>
              <div class="dish-price-row">
                <span class="price dish-price">{{ formatPrice(dish.price) }}</span>
                <button
                  class="quick-add pressable"
                  type="button"
                  aria-label="加入购物车"
                  @click.stop="quickAdd(dish.id, dish.name, m.id, m.isAd ? 'SEARCH_AD' : 'HOME_HALL', dish.specsJson)"
                >
                  <van-icon name="plus" size="12" />
                </button>
              </div>
            </div>
          </div>
        </article>
      </div>

      <van-empty v-if="!loading && !merchants.length" :description="emptyDesc" />
    </main>

    <!-- Apple 毛玻璃悬浮购物车胶囊 -->
    <button class="cart-pill pressable" type="button" aria-label="去购物车结算" @click="goCart">
      <van-badge :content="cartBadge" :show-zero="false" :offset="[-1, 2]">
        <van-icon name="shopping-cart" size="20" />
      </van-badge>
      <span class="cart-pill-text">购物车</span>
    </button>

    <!-- 口味偏好问卷 Sheet（Apple Bottom Sheet 样式） -->
    <van-popup v-model:show="showPreference" position="bottom" round :style="{ maxHeight: '72vh' }">
      <div class="pref-sheet">
        <div class="sheet-handle"></div>
        <h3 class="pref-title">选择你偏好的口味</h3>
        <p class="pref-sub">AI 将结合你的偏好实时调整首页推荐排序</p>
        <div class="pref-tags">
          <button
            v-for="tag in prefOptions"
            :key="tag"
            class="pref-tag pressable"
            :class="{ active: selectedPref.has(tag) }"
            type="button"
            @click="togglePref(tag)"
          >{{ tag }}</button>
        </div>
        <van-button
          block type="primary" color="var(--wm-primary)" round class="pref-confirm"
          :disabled="selectedPref.size === 0"
          @click="submitPreference"
        >完成设置</van-button>
        <van-button block plain round class="pref-skip" @click="skipPreference">
          暂不设置
        </van-button>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, nextTick, onMounted, onUnmounted, computed } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import {
  apiHome,
  apiMerchantList,
  apiDailyRecommend,
  apiRecommendPreference,
  apiRecommendFeedback,
  apiHallWinners,
  apiAdClick,
  apiCartList,
  apiCartAdd,
} from '@/api';
import {
  getSavedLocation,
  setSavedLocation,
  locationLabel,
  buildBrandLogoSvg,
  convertWgs84ToGcj02,
  resolveTheme,
  toggleTheme,
  subscribeTheme,
  createLiquidDropletController,
  type LiquidDropletController,
  type ResolvedTheme,
  type RecommendItem,
} from '@waimai/shared';
import {
  getVisitorKey,
  registerPendingAdClick,
  trackImpressions,
  trackTrafficEvent,
  rememberShopSource,
  type TrafficSource,
} from '@/utils/traffic';

const brandLogoSvg = buildBrandLogoSvg('user', 30);

const resolvedTheme = ref<ResolvedTheme>(resolveTheme());
let unsubTheme: (() => void) | null = null;
function handleToggleTheme(e?: MouseEvent) {
  resolvedTheme.value = toggleTheme(e);
}
function openWideCartDrawer() {
  window.dispatchEvent(new CustomEvent('waimai:open-cart-drawer'));
}

/** 商家卡第 3 层：严控最多 2 个柔和胶囊标签 */
function merchantCompactTags(m: any): { text: string; tone: string }[] {
  const tags: { text: string; tone: string }[] = [];
  const frs = parseFullReduction(m.fullReductionJson);
  if (frs.length) {
    tags.push({ text: frs[0], tone: 'soft-pill--primary' });
  } else if (m.coupons && m.coupons.length) {
    tags.push({ text: couponShortText(m.coupons[0]), tone: 'soft-pill--primary' });
  }
  if (tags.length < 2) {
    if (m.isAd) {
      tags.push({ text: '推广', tone: 'soft-pill--muted' });
    } else if (isWinner(m.id)) {
      tags.push({ text: '本周星选', tone: 'soft-pill--amber' });
    } else if (m.categoryName) {
      tags.push({ text: m.categoryName, tone: 'soft-pill--muted' });
    } else {
      tags.push({ text: ratingBadge(m.rating), tone: 'soft-pill--amber' });
    }
  }
  return tags.slice(0, 2);
}

const router = useRouter();
const keyword = ref('');

const cartCount = ref(0);
const cartBadge = computed(() => (cartCount.value > 99 ? '99+' : String(cartCount.value)));

const recLoading = ref(true);
const recDegraded = ref(false);

const showPreference = ref(false);
const selectedPref = ref(new Set<string>());
const prefOptions = ['辣', '不辣', '川菜', '粤菜', '快餐', '甜品', '烧烤', '火锅', '面食', '日料', '健康轻食', '夜宵'];

const cachedLocation = getSavedLocation();
const lng = ref<number | undefined>(cachedLocation?.lng);
const lat = ref<number | undefined>(cachedLocation?.lat);
const locationText = ref(cachedLocation ? locationLabel(cachedLocation) : '定位中...');

const categories = ref<any[]>([]);
const recommends = ref<RecommendItem[]>([]);
const winners = ref<any[]>([]);
const starCity = ref('');
const merchants = ref<any[]>([]);
const loading = ref(true);
const sortType = ref('综合');
const categoryId = ref<number | undefined>();
const sortSegRef = ref<HTMLElement | null>(null);
let sortDroplet: LiquidDropletController | null = null;

const sortItems = [
  { key: '综合', label: '综合' },
  { key: 'sales', label: '销量' },
  { key: 'rating', label: '口碑' },
  { key: 'distance', label: '距离' },
];

const emptyDesc = computed(() =>
  lng.value && lat.value
    ? '当前位置附近没有可配送商家，可点击右上角刷新或切换定位'
    : '暂无商家'
);

const FALLBACK_GRADIENTS = [
  'linear-gradient(135deg, #fff1eb 0%, #ffd8c2 100%)',
  'linear-gradient(135deg, #fff5e1 0%, #ffe0a3 100%)',
  'linear-gradient(135deg, #f0f7ff 0%, #d2e7ff 100%)',
  'linear-gradient(135deg, #eefaf2 0%, #c8efd5 100%)',
  'linear-gradient(135deg, #fdf0f6 0%, #fad4e6 100%)',
];

function thumbStyle(img?: string, seed = 0) {
  if (img) {
    return { backgroundImage: `url(${img})`, backgroundSize: 'cover', backgroundPosition: 'center' };
  }
  return { background: FALLBACK_GRADIENTS[Math.abs(Number(seed || 0)) % FALLBACK_GRADIENTS.length] };
}

function isWinner(merchantId: number) {
  return winners.value.some((w) => Number(w.merchantId) === Number(merchantId));
}

function salesText(sales?: number) {
  const n = Number(sales || 0);
  if (n >= 1000) return `${Math.floor(n / 100) * 100}+`;
  return String(n);
}

function trimMoney(v: any) {
  const num = Number(v || 0);
  return Number.isInteger(num) ? String(num) : num.toFixed(1);
}

function formatPrice(v: any) {
  const num = Number(v || 0);
  return Number.isInteger(num) ? String(num) : num.toFixed(1);
}

function ratingBadge(rating?: number) {
  const r = Number(rating || 4.6);
  if (r >= 4.8) return '近期百人好评';
  if (r >= 4.5) return '食客口碑优选';
  return '品质稳定好店';
}

function isDiscountCoupon(c: any): boolean {
  return (Number(c?.type) === 2 || c?.type === 'DISCOUNT') && Number(c?.discountRate) > 0;
}

function couponShortText(c: any) {
  if (isDiscountCoupon(c)) {
    return `${(Number(c.discountRate) * 10).toFixed(1)}折券`;
  }
  if (c.discountAmount) {
    return `满${trimMoney(c.thresholdAmount)}减${trimMoney(c.discountAmount)}`;
  }
  return c.name || '店铺红包';
}

function parseFullReduction(raw?: string): string[] {
  if (!raw) return [];
  try {
    const arr = JSON.parse(String(raw));
    if (!Array.isArray(arr)) return [];
    return arr
      .filter((x: any) => Number(x.threshold) > 0 && Number(x.reduce) > 0)
      .sort((a: any, b: any) => Number(a.threshold) - Number(b.threshold))
      .map((x: any) => `满${trimMoney(x.threshold)}减${trimMoney(x.reduce)}`);
  } catch {
    return [];
  }
}

function dishSubtitle(dish: any) {
  if (dish.tags) {
    const first = String(dish.tags).split(/[,，]/)[0]?.trim();
    if (first) return first;
  }
  return `月售 ${dish.monthlySales || 0}`;
}

function sourceLabel(source?: string): string {
  const map: Record<string, string> = {
    USERCF: '猜你喜欢',
    RECENT: '最近常点',
    ITEMCF: '最近常点',
    TAG: '口味匹配',
    HOT: '热销',
    GEO: '附近热卖',
  };
  return map[source || ''] || '推荐';
}

function togglePref(tag: string) {
  if (selectedPref.value.has(tag)) selectedPref.value.delete(tag);
  else selectedPref.value.add(tag);
  selectedPref.value = new Set(selectedPref.value);
}

async function submitPreference() {
  try {
    const tags = [...selectedPref.value];
    await apiRecommendPreference(tags);
    localStorage.setItem('wm_pref_done', '1');
    showPreference.value = false;
    await loadRecommend();
  } catch {
    showPreference.value = false;
  }
}

async function loadCartCount() {
  try {
    const data: any = await apiCartList();
    const records: any[] = data?.records || [];
    cartCount.value = records.reduce((sum, r) => sum + Number(r.quantity || 0), 0);
  } catch {
    cartCount.value = 0;
  }
}

async function quickAdd(
  dishId: number,
  dishName?: string,
  mId?: number,
  source: TrafficSource = 'HOME_HALL',
  specsJson?: string,
) {
  // 多规格菜品引导进店选规格，避免绕过必选规格
  if (specsJson) {
    try {
      const parsed = JSON.parse(String(specsJson));
      if (Array.isArray(parsed) && parsed.length > 0 && mId) {
        showToast('该菜品含多规格，请进店选择口味/份量');
        goMerchant(mId, source);
        return;
      }
    } catch { /* ignore */ }
  }
  try {
    await apiCartAdd(dishId, 1);
    cartCount.value += 1;
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    if (mId) {
      rememberShopSource(mId, source);
      trackTrafficEvent({ merchantId: mId, eventType: 'CART_ADD', source, dishId });
    }
    showToast({ message: `已加购「${dishName || '菜品'}」`, position: 'bottom' });
  } catch (e: any) {
    showToast(e?.message || '加购失败，请进店查看');
  }
}

function goCart() {
  router.push('/cart');
}

function selectSort(key: string) {
  if (sortType.value === key) return;
  sortType.value = key;
  nextTick(() => sortDroplet?.sync(true));
  loadMerchants();
}

function skipPreference() {
  sessionStorage.setItem('wm_pref_skip', '1');
  showPreference.value = false;
}

function goSearch() {
  const k = keyword.value.trim();
  // 搜索历史统一由 Search.vue 的 search() 写入一次，避免首页跳转时双写
  if (k) {
    router.push({ path: '/search', query: { keyword: k } });
  } else {
    router.push('/search');
  }
}

function filterCategory(id?: number) {
  categoryId.value = id;
  loadMerchants();
}

function goMerchant(id: number, source: TrafficSource = 'HOME_HALL') {
  rememberShopSource(id, source);
  router.push({ path: `/merchant/${id}`, query: { source } });
}

function goStarDish(merchantId: number, dishId: number) {
  rememberShopSource(merchantId, 'STAR_HALL');
  trackTrafficEvent({ merchantId, eventType: 'ENTER', source: 'STAR_HALL', dishId });
  router.push({ path: `/merchant/${merchantId}/dish/${dishId}`, query: { source: 'STAR_HALL' } });
}

function openMerchantCard(m: any, idx: number) {
  if (m?.isAd && m?.adCampaignId) {
    registerPendingAdClick(Number(m.id), apiAdClick(Number(m.adCampaignId), idx + 1, getVisitorKey()));
  }
  goMerchant(m.id, m?.isAd ? 'SEARCH_AD' : 'HOME_HALL');
}

function goLocation() {
  router.push('/location');
}

async function loadHome() {
  try {
    const data: any = await apiHome(lng.value, lat.value);
    categories.value = data.categories || [];
    merchants.value = data.merchants || [];
    trackImpressions(
      merchants.value.map((m: any) => ({
        merchantId: m.id,
        source: m.isAd ? 'SEARCH_AD' : 'HOME_HALL',
      }))
    );
  } catch (e: any) {
    showToast(e.message);
  } finally {
    loading.value = false;
  }
}

let merchantLoadSeq = 0;

async function loadMerchants() {
  const seq = ++merchantLoadSeq;
  loading.value = true;
  try {
    const data: any = await apiMerchantList({
      lng: lng.value,
      lat: lat.value,
      categoryId: categoryId.value,
      sort: sortType.value,
    });
    if (seq !== merchantLoadSeq) return;
    merchants.value = data.records || [];
    trackImpressions(
      merchants.value.map((m: any) => ({
        merchantId: m.id,
        source: m.isAd ? 'SEARCH_AD' : 'HOME_HALL',
      }))
    );
  } catch (e: any) {
    if (seq === merchantLoadSeq) showToast(e.message);
  } finally {
    if (seq === merchantLoadSeq) loading.value = false;
  }
}

async function loadRecommend() {
  recLoading.value = true;
  try {
    const data: any = await apiDailyRecommend(lng.value, lat.value);
    recommends.value = data.items || [];
    recDegraded.value = !!data.degraded;
    trackImpressions(
      recommends.value
        .filter((r: any) => r.merchantId)
        .map((r: any) => ({ merchantId: r.merchantId, source: 'RECOMMEND' as TrafficSource }))
    );
  } catch {
    recommends.value = [];
  } finally {
    recLoading.value = false;
  }
}

function clickRecommend(r: any) {
  if (r.logId) {
    apiRecommendFeedback(r.logId, 'click').catch(() => {});
  }
  goMerchant(r.merchantId, 'RECOMMEND');
}

function extractCityFromText(text?: string): string | undefined {
  if (!text) return undefined;
  const m = text.match(/(?:省|自治区)?([\u4e00-\u9fa5]{2,6}?市)/);
  if (m?.[1]) {
    const hit = m[1];
    const idx = hit.lastIndexOf('省');
    return idx >= 0 ? hit.slice(idx + 1) : hit;
  }
  return undefined;
}

async function loadWinners() {
  try {
    const loc = getSavedLocation();
    const res: any = await apiHallWinners(lng.value, lat.value, extractCityFromText(loc?.text || locationText.value));
    if (Array.isArray(res)) {
      winners.value = res;
    } else {
      starCity.value = res?.city || '';
      winners.value = Array.isArray(res?.winners) ? res.winners : [];
    }
    trackImpressions(
      winners.value
        .filter((w: any) => w.merchantId)
        .map((w: any) => ({ merchantId: w.merchantId, source: 'STAR_HALL' as TrafficSource }))
    );
  } catch {
    winners.value = [];
  }
}

function locate(manual = false) {
  if (!navigator.geolocation) {
    const saved = getSavedLocation();
    locationText.value = saved ? locationLabel(saved) : '未定位（点击设置）';
    if (manual) showToast('当前浏览器不支持定位，请手动设置');
    if (!saved) {
      loadHome();
      loadRecommend();
    }
    return;
  }
  if (manual) showToast('正在刷新定位...');
  navigator.geolocation.getCurrentPosition(
    async (pos) => {
      const gcj = await convertWgs84ToGcj02(pos.coords.longitude, pos.coords.latitude);
      lng.value = gcj.lng;
      lat.value = gcj.lat;
      const saved = setSavedLocation({ lng: lng.value!, lat: lat.value! });
      locationText.value = locationLabel(saved);
      if (manual) showToast('定位已更新');
      loadHome();
      loadRecommend();
      loadWinners();
    },
    () => {
      const saved = getSavedLocation();
      locationText.value = saved ? locationLabel(saved) : '未定位（点击设置）';
      if (manual) showToast('定位失败，可点右上角手动设置');
      if (!saved) {
        loadHome();
        loadRecommend();
      }
    },
    { timeout: 5000 }
  );
}

function refreshLocation() {
  locate(true);
}

function onCartSummaryEvent(ev: Event) {
  const detail = (ev as CustomEvent)?.detail;
  if (detail && typeof detail.count === 'number') {
    cartCount.value = Math.max(0, detail.count);
  } else {
    loadCartCount();
  }
}

function onCartUpdatedEvent() {
  loadCartCount();
}

onMounted(() => {
  unsubTheme = subscribeTheme(({ resolved }) => {
    resolvedTheme.value = resolved;
  });
  window.addEventListener('waimai:cart-summary', onCartSummaryEvent);
  window.addEventListener('waimai:cart-updated', onCartUpdatedEvent);
  nextTick(() => {
    if (sortSegRef.value) {
      sortDroplet = createLiquidDropletController({
        container: sortSegRef.value,
        activeSelector: '.seg-btn.active',
        axis: 'x',
        accent: 'var(--wm-primary)',
        radius: '999px',
      });
      sortDroplet.sync(false);
    }
  });
  loadCartCount();
  loadWinners();
  if (cachedLocation) {
    loadHome();
    loadRecommend();
  } else {
    locate(false);
  }
  if (!localStorage.getItem('wm_pref_done') && !sessionStorage.getItem('wm_pref_skip')) {
    prefTimer = window.setTimeout(() => {
      prefTimer = null;
      if (!localStorage.getItem('wm_pref_done') && !sessionStorage.getItem('wm_pref_skip') && recommends.value.length > 0) {
        showPreference.value = true;
      }
    }, 1500);
  }
});

let prefTimer: number | null = null;

onUnmounted(() => {
  window.removeEventListener('waimai:cart-summary', onCartSummaryEvent);
  window.removeEventListener('waimai:cart-updated', onCartUpdatedEvent);
  if (prefTimer !== null) {
    clearTimeout(prefTimer);
    prefTimer = null;
  }
  unsubTheme?.();
  sortDroplet?.destroy();
  sortDroplet = null;
});
</script>

<style scoped>
.home {
  min-height: 100vh;
  padding-bottom: calc(82px + env(safe-area-inset-bottom));
  background: var(--wm-bg-page);
}

/* ==================== Apple 毛玻璃顶部导航 ==================== */
.apple-nav {
  position: sticky;
  top: 0;
  z-index: 30;
  padding: 10px 14px 10px;
  background: var(--wm-material-bg);
  backdrop-filter: var(--wm-material-blur);
  -webkit-backdrop-filter: var(--wm-material-blur);
  border-bottom: 0.5px solid var(--wm-hairline);
}

.nav-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.loc-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  max-width: 72%;
  padding: 6px 10px 6px 8px;
  border: none;
  border-radius: var(--wm-radius-full);
  background: var(--wm-bg-fill);
  color: var(--wm-text-1);
  cursor: pointer;
}

.loc-pin {
  color: var(--wm-primary);
  flex-shrink: 0;
}

.loc-text {
  font-size: 14px;
  font-weight: 600;
  letter-spacing: -0.01em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.loc-caret {
  color: var(--wm-text-3);
  flex-shrink: 0;
}

.nav-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.icon-btn {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  border: none;
  border-radius: var(--wm-radius-full);
  background: var(--wm-bg-fill);
  color: var(--wm-text-1);
  cursor: pointer;
}

.search-wrap {
  margin-top: 8px;
}

.ios-search {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 38px;
  padding: 0 4px 0 12px;
  border-radius: var(--wm-radius-full);
  background: var(--wm-bg-fill);
}

.search-icon {
  color: var(--wm-text-3);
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

.search-input::placeholder {
  color: var(--wm-text-4);
}

.search-clear {
  border: none;
  background: transparent;
  color: var(--wm-text-4);
  padding: 4px;
  display: grid;
  place-items: center;
  cursor: pointer;
}

.search-go {
  height: 30px;
  padding: 0 14px;
  border: none;
  border-radius: var(--wm-radius-full);
  background: var(--wm-primary);
  color: #fff;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}

/* ==================== 分类入口 ==================== */
.cats {
  display: flex;
  gap: 10px;
  overflow-x: auto;
  padding: 12px 14px 4px;
}

.cat-item {
  flex: 0 0 auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 5px;
  min-width: 54px;
  border: none;
  background: transparent;
  cursor: pointer;
}

.cat-squircle {
  width: 44px;
  height: 44px;
  border-radius: 13px;
  display: grid;
  place-items: center;
  background: var(--wm-bg-card);
  color: var(--wm-text-1);
  box-shadow: var(--wm-shadow-1);
  border: 0.5px solid var(--wm-hairline);
  transition: all 0.2s var(--wm-spring);
}

.cat-squircle--all {
  background: var(--wm-primary-50);
  color: var(--wm-primary);
}
.cat-tone--0 { background: rgba(255, 149, 0, 0.13); color: #e86c00; }
.cat-tone--1 { background: rgba(0, 122, 255, 0.12); color: #007aff; }
.cat-tone--2 { background: rgba(36, 180, 90, 0.12); color: #248a3d; }
.cat-tone--3 { background: rgba(124, 58, 237, 0.12); color: #7c3aed; }
.cat-tone--4 { background: rgba(225, 29, 72, 0.12); color: #e11d48; }

:global(html[data-theme="dark"]) .cat-tone--0 { background: rgba(255, 159, 10, 0.22); color: #ffb340; }
:global(html[data-theme="dark"]) .cat-tone--1 { background: rgba(10, 132, 255, 0.22); color: #5ac8fa; }
:global(html[data-theme="dark"]) .cat-tone--2 { background: rgba(48, 209, 88, 0.22); color: #4ade80; }
:global(html[data-theme="dark"]) .cat-tone--3 { background: rgba(168, 85, 247, 0.22); color: #c084fc; }
:global(html[data-theme="dark"]) .cat-tone--4 { background: rgba(244, 63, 94, 0.22); color: #fb7185; }

.cat-item.active .cat-squircle {
  background: var(--wm-primary);
  color: #fff;
  box-shadow: var(--wm-shadow-primary);
  border-color: transparent;
}

.cat-label {
  font-size: 11px;
  color: var(--wm-text-2);
  font-weight: 500;
}

.cat-item.active .cat-label {
  color: var(--wm-primary);
  font-weight: 600;
}

/* ==================== 信息流主容器 ==================== */
.feed {
  padding: 10px 12px 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* 仿参考图 + Apple 分组卡片统一基底 */
.feed-card {
  background: var(--wm-bg-card);
  border-radius: 18px;
  padding: 13px 12px 14px;
  box-shadow: var(--wm-shadow-1);
  border: 0.5px solid var(--wm-hairline);
}

.card-head {
  display: flex;
  gap: 11px;
  align-items: flex-start;
}

/* 顶部爆品精选左侧圆角徽标 */
.brand-tile {
  flex: 0 0 68px;
  width: 68px;
  height: 68px;
  border-radius: 13px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  box-shadow: 0 2px 8px rgba(255, 59, 48, 0.16);
}

.brand-tile--promo {
  background: linear-gradient(160deg, var(--wm-primary-50) 0%, rgba(255, 59, 48, 0.18) 100%);
  border: 0.5px solid rgba(255, 59, 48, 0.22);
}

.brand-tile-top {
  flex: 1;
  display: grid;
  place-items: center;
}

.brand-tile-word {
  font-size: 15px;
  font-weight: 800;
  color: var(--wm-text-1);
  letter-spacing: -0.02em;
}

.brand-tile-foot {
  height: 22px;
  display: grid;
  place-items: center;
  background: linear-gradient(90deg, #ff2d55 0%, #ff3b30 100%);
  color: #fff;
  font-size: 10px;
  font-weight: 600;
}

/* 商家卡片左侧封面 + 品牌/星选角标 */
.merchant-avatar {
  position: relative;
  flex: 0 0 74px;
  width: 74px;
  height: 74px;
  border-radius: 13px;
  overflow: hidden;
  display: grid;
  place-items: center;
  border: 0.5px solid var(--wm-hairline);
}

.avatar-letter {
  font-size: 26px;
  font-weight: 700;
  color: rgba(28, 28, 30, 0.72);
}

.corner-flag {
  position: absolute;
  top: 0;
  left: 0;
  padding: 2px 6px;
  border-bottom-right-radius: 8px;
  font-size: 10px;
  font-weight: 700;
  line-height: 1.25;
}

.corner-flag--brand {
  background: linear-gradient(135deg, #2c241b 0%, #4a3a26 100%);
  color: #f7d794;
}

.corner-flag--ad {
  background: rgba(28, 28, 30, 0.72);
  color: #fff;
}

/* 右侧元信息列 */
.head-meta {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.merchant-title-row {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
}

.promo-tag {
  flex-shrink: 0;
  padding: 1px 5px;
  border-radius: 5px;
  background: linear-gradient(90deg, #ff2d55 0%, #ff5147 100%);
  color: #fff;
  font-size: 10px;
  font-weight: 700;
}

.promo-tag--ad {
  background: linear-gradient(90deg, #ff9500 0%, #ff6b00 100%);
}

.head-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--wm-text-1);
  letter-spacing: -0.02em;
  line-height: 1.25;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.merchant-name {
  flex: 1;
  min-width: 0;
}

.delivery-chip {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 5px;
  border: 0.5px solid rgba(0, 122, 255, 0.35);
  color: #007aff;
  background: rgba(0, 122, 255, 0.06);
  font-size: 10px;
  font-weight: 500;
}

.head-subrow {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 12px;
  color: var(--wm-text-3);
  font-variant-numeric: tabular-nums;
}

.meta-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta-accent {
  font-style: normal;
  color: var(--wm-primary);
  font-weight: 600;
}

.meta-eta {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--wm-text-3);
}

/* 评分与口碑胶囊行 */
.pill-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.rating-score {
  font-size: 13px;
  font-weight: 700;
  color: var(--wm-amber);
  font-variant-numeric: tabular-nums;
}

.amber-pill {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px 6px;
  border-radius: 5px;
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
  font-size: 11px;
  font-weight: 500;
}

/* 细线标签行 */
.outline-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
}

.red-outline-tag {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 6px;
  border-radius: 5px;
  border: 0.5px solid rgba(255, 59, 48, 0.32);
  color: #d93025;
  background: rgba(255, 59, 48, 0.04);
  font-size: 11px;
}

.mint-tag {
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--wm-mint-bg);
  color: var(--wm-mint-text);
  font-size: 11px;
  font-weight: 500;
}

.gray-tag {
  padding: 1px 6px;
  border-radius: 5px;
  border: 0.5px solid var(--wm-border);
  color: var(--wm-text-3);
  font-size: 11px;
}

/* ==================== 底部横向菜品货架（核心仿图区） ==================== */
.shelf {
  display: flex;
  gap: 9px;
  overflow-x: auto;
  margin-top: 11px;
  padding-bottom: 2px;
  scroll-snap-type: x proximity;
}

/* 顶部卡片左侧「领券补贴」竖卡 */
.promo-pillar {
  flex: 0 0 84px;
  width: 84px;
  border-radius: 12px;
  overflow: hidden;
  border: 1.5px solid var(--wm-primary);
  background: var(--wm-bg-card);
  display: flex;
  flex-direction: column;
  cursor: pointer;
  scroll-snap-align: start;
}

.promo-pillar-body {
  flex: 1;
  display: grid;
  place-items: center;
  padding: 8px 4px;
  text-align: center;
}

.promo-pillar-big {
  font-size: 20px;
  font-weight: 800;
  line-height: 1.18;
  color: #ff3b30;
  letter-spacing: 0.02em;
}

.promo-pillar-foot {
  height: 30px;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #ff3b30 0%, #ff5b37 100%);
  color: #fff;
  font-size: 11px;
  font-weight: 700;
}

/* 商家卡片左侧「店铺红包」暖金竖卡（仿超级吃货卡） */
.coupon-pillar {
  flex: 0 0 86px;
  width: 86px;
  border-radius: 12px;
  padding: 8px 6px 7px;
  background: linear-gradient(180deg, #fffaf0 0%, #ffeed1 100%);
  border: 0.5px solid rgba(217, 130, 43, 0.28);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: space-between;
  cursor: pointer;
  scroll-snap-align: start;
}

.coupon-pillar-top {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: 10px;
  font-weight: 600;
  color: #a15c13;
}

.coupon-pillar-val {
  font-size: 23px;
  font-weight: 800;
  color: #b85d00;
  line-height: 1.1;
  font-variant-numeric: tabular-nums;
}

.coupon-yuan {
  font-size: 13px;
  font-weight: 700;
}

.coupon-pillar-desc {
  font-size: 10px;
  color: #8f6230;
}

.coupon-pillar-btn {
  width: 100%;
  text-align: center;
  padding: 4px 0;
  border-radius: 8px;
  background: #f6d59c;
  color: #7a3e00;
  font-size: 11px;
  font-weight: 700;
}

/* 横向单个菜品卡 */
.dish-tile {
  flex: 0 0 102px;
  width: 102px;
  display: flex;
  flex-direction: column;
  cursor: pointer;
  scroll-snap-align: start;
}

.skeleton-tile {
  padding: 6px;
}

.dish-thumb {
  position: relative;
  width: 102px;
  height: 102px;
  border-radius: 12px;
  overflow: hidden;
  display: grid;
  place-items: center;
  border: 0.5px solid var(--wm-hairline);
}

.thumb-initial {
  font-size: 28px;
  font-weight: 700;
  color: rgba(28, 28, 30, 0.45);
}

.thumb-badge {
  position: absolute;
  top: 5px;
  left: 5px;
  padding: 2px 5px;
  border-radius: 5px;
  font-size: 10px;
  font-weight: 700;
  color: #fff;
  background: rgba(255, 59, 48, 0.9);
  backdrop-filter: blur(6px);
}

.badge--sign { background: linear-gradient(90deg, #ff3b30, #ff6230); }
.badge--hot { background: rgba(235, 77, 75, 0.9); }
.badge--usercf { background: rgba(255, 149, 0, 0.92); }
.badge--itemcf { background: rgba(0, 122, 255, 0.88); }
.badge--tag { background: rgba(52, 199, 89, 0.9); }

.thumb-caption {
  position: absolute;
  left: 4px;
  right: 4px;
  bottom: 4px;
  padding: 2px 5px;
  border-radius: 6px;
  background: rgba(255, 248, 238, 0.92);
  backdrop-filter: blur(8px);
  color: #9e4f00;
  font-size: 10px;
  font-weight: 600;
  text-align: center;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dish-name {
  margin: 6px 0 3px;
  font-size: 13px;
  font-weight: 600;
  color: var(--wm-text-1);
  line-height: 1.25;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dish-price-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
}

.dish-price-group {
  display: flex;
  align-items: baseline;
  gap: 2px;
  min-width: 0;
}

.dish-price {
  font-size: 15px;
}

.price-note {
  font-size: 10px;
  color: var(--wm-primary);
  font-weight: 500;
}

.quick-add {
  flex-shrink: 0;
  width: 22px;
  height: 22px;
  border: none;
  border-radius: 50%;
  background: var(--wm-primary);
  color: #fff;
  display: grid;
  place-items: center;
  cursor: pointer;
  box-shadow: 0 2px 6px rgba(255, 59, 48, 0.3);
}

/* ==================== 本周星选（店铺照片 + 3 道招牌菜，无 TOP 角标） ==================== */
.badge--recent {
  background: linear-gradient(135deg, #5856d6, #4f46e5);
}

.star-strip {
  background: var(--wm-bg-card);
  border-radius: var(--wm-radius-lg);
  padding: 13px 13px 14px;
  border: 1px solid var(--wm-border);
  box-shadow: var(--wm-shadow-1);
}

.strip-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.strip-title {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 15px;
  font-weight: 700;
  color: var(--wm-text-1);
  letter-spacing: -0.015em;
}

.strip-icon {
  color: var(--wm-amber);
}

.strip-sub {
  font-size: 11.5px;
  color: var(--wm-text-3);
}

.strip-city-tag {
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
  font-size: 11px;
  font-weight: 600;
}

.strip-more-btn {
  border: none;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  padding: 4px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 700;
  cursor: pointer;
}

.star-row {
  display: flex;
  gap: 10px;
  overflow-x: auto;
  scroll-snap-type: x proximity;
  padding-bottom: 2px;
}

.star-card {
  flex: 0 0 278px;
  scroll-snap-align: start;
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 11px;
  border-radius: 18px;
  background: var(--wm-bg-page);
  border: 1px solid var(--wm-hairline);
  cursor: pointer;
}

.star-shop-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.star-avatar {
  width: 44px;
  height: 44px;
  border-radius: 12px;
  flex-shrink: 0;
  display: grid;
  place-items: center;
  overflow: hidden;
  border: 1px solid var(--wm-hairline);
}

.star-avatar-letter {
  font-size: 17px;
  font-weight: 700;
  color: rgba(28, 28, 30, 0.55);
}

.star-info {
  flex: 1;
  min-width: 0;
}

.star-name-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.star-name {
  font-size: 14px;
  font-weight: 700;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.star-rating {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
  font-size: 11px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.star-meta {
  margin-top: 3px;
  font-size: 11.5px;
  color: var(--wm-text-3);
  font-variant-numeric: tabular-nums;
}

.star-dishes {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 7px;
}

.star-dish-mini {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.star-dish-thumb {
  width: 100%;
  aspect-ratio: 1 / 1;
  border-radius: 11px;
  display: grid;
  place-items: center;
  overflow: hidden;
  border: 1px solid var(--wm-hairline);
}

.star-dish-letter {
  font-size: 16px;
  font-weight: 700;
  color: rgba(28, 28, 30, 0.45);
}

.star-dish-name {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.star-dish-price {
  font-size: 12.5px;
  line-height: 1.1;
}

@media (min-width: 768px) {
  .star-row {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
    overflow-x: visible;
  }

  .star-card {
    flex: auto;
  }
}

/* ==================== Apple Segmented 排序栏 ==================== */
.sort-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 2px 2px 0;
}

.sort-heading {
  margin: 0;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 17px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--wm-text-1);
}

.sort-inline-spin {
  opacity: 0.72;
}

.merchant-grid {
  display: flex;
  flex-direction: column;
  gap: 12px;
  transition: opacity 0.2s ease;
}

.merchant-grid.is-updating {
  opacity: 0.62;
}

.segmented {
  position: relative;
  display: inline-flex;
  padding: 3px;
  border-radius: 999px;
  background: var(--wm-bg-fill);
}

.seg-btn {
  position: relative;
  z-index: 1;
  border: none;
  background: transparent;
  padding: 5px 11px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 500;
  color: var(--wm-text-3);
  cursor: pointer;
  transition: color 0.2s ease;
}

.seg-btn.active {
  background: transparent;
  color: var(--wm-primary);
  font-weight: 700;
}

/* ==================== 悬浮毛玻璃购物车胶囊 ==================== */
.cart-pill {
  position: fixed;
  right: 16px;
  bottom: calc(68px + env(safe-area-inset-bottom));
  z-index: 25;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 44px;
  padding: 0 16px 0 14px;
  border: 0.5px solid rgba(255, 255, 255, 0.25);
  border-radius: var(--wm-radius-full);
  background: rgba(28, 28, 30, 0.88);
  backdrop-filter: var(--wm-material-blur);
  -webkit-backdrop-filter: var(--wm-material-blur);
  color: #fff;
  box-shadow: var(--wm-shadow-3);
  cursor: pointer;
}

.cart-pill-text {
  font-size: 13px;
  font-weight: 600;
}

/* ==================== Apple 口味偏好 Sheet ==================== */
.pref-sheet {
  padding: 10px 20px 24px;
}

.sheet-handle {
  width: 36px;
  height: 5px;
  border-radius: 999px;
  background: rgba(60, 60, 67, 0.22);
  margin: 0 auto 14px;
}

.pref-title {
  font-size: 19px;
  font-weight: 700;
  color: var(--wm-text-1);
  letter-spacing: -0.02em;
}

.pref-sub {
  margin-top: 4px;
  font-size: 13px;
  color: var(--wm-text-3);
}

.pref-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 16px 0 20px;
}

.pref-tag {
  padding: 7px 14px;
  border-radius: var(--wm-radius-full);
  border: 0.5px solid var(--wm-border);
  background: var(--wm-bg-page);
  color: var(--wm-text-2);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
}

.pref-tag.active {
  background: var(--wm-primary-50);
  border-color: var(--wm-primary);
  color: var(--wm-primary);
  font-weight: 600;
}

.pref-confirm {
  margin-bottom: 10px;
}

/* ==================== 桌面端响应式（>= 768px） ==================== */
.nav-float-wrap {
  position: sticky;
  top: 0;
  z-index: 30;
  padding: 10px 12px 6px;
}

.apple-nav.liquid-glass {
  position: static;
  border-radius: 24px;
  padding: 10px 12px 11px;
}

.theme-btn .theme-emoji {
  font-size: 15px;
  line-height: 1;
}

.nav-cart-btn {
  display: none;
  position: relative;
}

.nav-cart-badge {
  position: absolute;
  top: -4px;
  right: -4px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 999px;
  background: var(--wm-primary);
  color: #fff;
  font-size: 10px;
  font-weight: 700;
  line-height: 16px;
  text-align: center;
}

.feed-card {
  border-radius: var(--wm-radius-lg);
  border: 1px solid var(--wm-border);
}

.head-meta--clean {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.rating-pill {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
  font-size: 12px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.soft-tag-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.soft-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  line-height: 1.25;
}

.soft-pill--primary {
  background: var(--wm-primary-50);
  color: var(--wm-primary);
}

.soft-pill--amber {
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
}

.soft-pill--muted {
  background: var(--wm-bg-fill);
  color: var(--wm-text-3);
}

.cart-pill {
  bottom: calc(82px + env(safe-area-inset-bottom));
  background: var(--wm-glass-bg-strong);
  border: var(--wm-glass-border);
  box-shadow: var(--wm-glass-highlight), var(--wm-glass-shadow);
  color: var(--wm-text-1);
}

@media (min-width: 768px) {
  .home {
    max-width: 1280px;
    margin: 0 auto;
    padding-bottom: 88px;
  }

  .nav-float-wrap {
    padding: 14px 4px 8px;
  }

  .apple-nav.liquid-glass {
    border-radius: 999px;
    padding: 8px 12px 8px 14px;
    display: flex;
    align-items: center;
    gap: 12px;
  }

  .apple-nav .nav-top {
    flex: 0 1 auto;
    display: contents;
  }

  .apple-nav .nav-left {
    order: 1;
    flex: 0 0 auto;
    max-width: 240px;
  }

  .apple-nav .search-wrap {
    order: 2;
    flex: 1;
    margin-top: 0;
  }

  .apple-nav .nav-actions {
    order: 3;
    flex: 0 0 auto;
  }

  .nav-cart-btn {
    display: grid;
  }

  .cats {
    padding: 10px 4px 4px;
  }

  .feed {
    padding: 12px 4px 0;
  }

  .merchant-grid {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 16px;
  }

  /* 宽屏下使用 App.vue 统一的右下角液态玻璃购物车胶囊与 320px 抽屉 */
  .cart-pill {
    display: none;
  }
}

@media (min-width: 1180px) {
  .merchant-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
.nav-left {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
}

.nav-brand-logo {
  flex: 0 0 auto;
  width: 30px;
  height: 30px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  filter: drop-shadow(0 3px 8px rgba(255, 59, 68, 0.24));
}
</style>

<style>
/* 暗色模式：首页店铺红包竖卡与 AI 精选/菜品底部理由胶囊（使用非 scoped 样式确保 html[data-theme="dark"] 稳定命中） */
html[data-theme="dark"] .home .coupon-pillar {
  background: linear-gradient(180deg, rgba(255, 179, 64, 0.20) 0%, rgba(255, 149, 0, 0.11) 100%) !important;
  border-color: rgba(255, 179, 64, 0.34) !important;
}

html[data-theme="dark"] .home .coupon-pillar-top,
html[data-theme="dark"] .home .coupon-pillar-desc {
  color: #f5c97a !important;
}

html[data-theme="dark"] .home .coupon-pillar-val {
  color: #ffd485 !important;
}

html[data-theme="dark"] .home .coupon-pillar-btn {
  background: rgba(255, 179, 64, 0.28) !important;
  color: #ffe2ad !important;
}

html[data-theme="dark"] .home .thumb-caption {
  background: rgba(36, 30, 22, 0.88) !important;
  color: #ffd38a !important;
  border: 0.5px solid rgba(255, 196, 102, 0.28) !important;
}
</style>
