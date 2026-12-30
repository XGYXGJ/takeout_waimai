<template>
  <div class="dish-detail-page">
    <!-- 顶部主图轮播 + 悬浮返回/收藏栏 -->
    <section class="hero-media">
      <div class="hero-top-actions">
        <button type="button" class="hero-btn" aria-label="返回" @click="router.back()">
          <van-icon name="arrow-left" size="18" />
        </button>
        <div class="hero-right-btns">
          <button
            type="button"
            class="hero-btn"
            :class="{ active: favorited }"
            aria-label="收藏菜品"
            @click="toggleFav"
          >
            <van-icon :name="favorited ? 'like' : 'like-o'" size="18" />
          </button>
          <button type="button" class="hero-btn" aria-label="去店铺" @click="goShop">
            <van-icon name="shop-o" size="18" />
          </button>
        </div>
      </div>

      <van-swipe v-if="galleryImages.length" class="hero-swipe" :autoplay="0" indicator-color="#fff">
        <van-swipe-item v-for="(img, idx) in galleryImages" :key="idx" @click="preview(galleryImages, idx)">
          <img :src="img" :alt="dish.name" class="hero-img" />
        </van-swipe-item>
      </van-swipe>
      <div v-else class="hero-placeholder">
        <span class="hero-initial">{{ (dish.name || '菜')[0] }}</span>
      </div>
      <span v-if="galleryImages.length > 1" class="hero-count">{{ galleryImages.length }} 张实拍</span>
    </section>

    <div class="detail-wrap" v-if="dish.id">
      <!-- 价格与标题主卡 -->
      <section class="card main-card">
        <div class="price-row">
          <div class="price-left">
            <span class="price-currency">¥</span>
            <span class="price-now tabular-nums">{{ Number(dish.price || 0).toFixed(2) }}</span>
            <span v-if="dish.originalPrice > dish.price" class="price-origin tabular-nums">
              ¥{{ Number(dish.originalPrice).toFixed(2) }}
            </span>
            <span v-if="dish.originalPrice > dish.price" class="discount-pill">
              {{ discountLabel }}
            </span>
          </div>
          <span class="sales-text">月售 {{ dish.monthlySales || 0 }}</span>
        </div>

        <div class="title-row">
          <div class="title-left">
            <span v-if="dish.isRecommend === 1" class="sign-tag">招牌</span>
            <h1 class="dish-title">{{ dish.name }}</h1>
          </div>
          <van-button
            v-if="hasSpecs"
            size="small"
            round
            type="primary"
            color="var(--wm-primary)"
            :disabled="merchant.openStatus !== 1 || (dish.stock != null && dish.stock <= 0)"
            @click="openSpecPicker"
          >
            {{ dish.stock != null && dish.stock <= 0 ? '已售罄' : (cartQty > 0 ? '选规格 (' + cartQty + ')' : '选规格') }}
          </van-button>
          <van-stepper
            v-else-if="cartQty > 0"
            theme="round"
            button-size="26"
            :model-value="cartQty"
            :min="0"
            :max="maxQty"
            :disabled="merchant.openStatus !== 1"
            @change="(v: any) => changeQty(Number(v))"
          />
          <van-button
            v-else
            size="small"
            round
            type="primary"
            color="var(--wm-primary)"
            :disabled="merchant.openStatus !== 1 || (dish.stock != null && dish.stock <= 0)"
            @click="changeQty(1)"
          >
            {{ dish.stock != null && dish.stock <= 0 ? '已售罄' : '+ 加入购物车' }}
          </van-button>
        </div>

        <div class="tag-strip" v-if="tagList.length || dish.portion || dish.flavor">
          <span v-if="dish.portion" class="meta-tag">{{ dish.portion }}</span>
          <span v-if="dish.flavor" class="meta-tag meta-tag--amber">{{ dish.flavor }}</span>
          <span v-for="t in tagList" :key="t" class="meta-tag">{{ t }}</span>
        </div>

        <p class="dish-intro" v-if="dish.description">{{ dish.description }}</p>
      </section>

      <!-- 套餐内容（结构化展示，参考图 3） -->
      <section class="card" v-if="comboGroups.length">
        <div class="sec-head">
          <h2 class="sec-title">套餐内容</h2>
          <span class="sec-sub">共 {{ comboTotalItems }} 项</span>
        </div>
        <div class="combo-group" v-for="g in comboGroups" :key="g.group">
          <div class="combo-group-name">{{ g.group }}</div>
          <div class="combo-row" v-for="(it, idx) in g.items" :key="idx">
            <div class="combo-main">
              <div class="combo-name">{{ it.name }}</div>
              <div class="combo-desc" v-if="it.desc">{{ it.desc }}</div>
            </div>
            <span class="combo-qty">{{ it.qty || '1份' }}</span>
          </div>
        </div>
      </section>

      <!-- 商品详情：用料、份量、口味与商家注释 -->
      <section class="card">
        <div class="sec-head">
          <h2 class="sec-title">商品详情</h2>
          <span class="sec-sub">{{ merchant.shopName }}</span>
        </div>

        <div class="info-grid">
          <div class="info-row">
            <span class="info-k">主要用料</span>
            <span class="info-v">{{ dish.ingredients || dish.description || '精选当日新鲜食材现制' }}</span>
          </div>
          <div class="info-row">
            <span class="info-k">份量规格</span>
            <span class="info-v">{{ dish.portion || (dish.unit ? `1${dish.unit}` : '标准 1 人份') }}</span>
          </div>
          <div class="info-row">
            <span class="info-k">口味说明</span>
            <span class="info-v">{{ dish.flavor || (tagList.length ? tagList.join(' · ') : '经典原味，可下单备注口味偏好') }}</span>
          </div>
          <div class="info-row">
            <span class="info-k">库存状态</span>
            <span class="info-v">
              {{ dish.stock != null && dish.stock <= 0 ? '已售罄' : dish.stock != null && dish.stock <= 10 ? `仅剩 ${dish.stock} 份` : '现做充足' }}
            </span>
          </div>
        </div>

        <!-- 商家注释 / 温馨提示 -->
        <div class="merchant-note">
          <van-icon name="info-o" size="15" class="note-ico" />
          <div class="note-body">
            <div class="note-title">商家注释</div>
            <p class="note-text">
              {{ dish.merchantNote || merchant.notice || '本店所有菜品均现点现做，建议签收后尽快享用风味更佳；如有忌口请在下单备注中说明。' }}
            </p>
          </div>
        </div>
      </section>

      <!-- 商品评价精选 -->
      <section class="card">
        <div class="sec-head clickable" @click="router.push(`/merchant/${merchantId}/reviews`)">
          <h2 class="sec-title">
            商品评价
            <span class="review-count-badge">({{ reviewInfo.total || 0 }})</span>
          </h2>
          <span class="sec-link">
            好评率 {{ reviewInfo.goodRate ?? 100 }}% · 查看全部
            <van-icon name="arrow" size="12" />
          </span>
        </div>

        <div class="review-preview-list" v-if="previewReviews.length">
          <article class="rp-item" v-for="r in previewReviews" :key="r.id">
            <div class="rp-head">
              <span class="rp-avatar">{{ (r.userName || '匿').slice(0, 1) }}</span>
              <div class="rp-meta">
                <div class="rp-user-row">
                  <span class="rp-name">{{ r.userName || '匿名食客' }}</span>
                  <span v-if="r.isDishReview" class="rp-match-tag">买过该商品</span>
                </div>
                <div class="rp-stars">
                  <van-rate :model-value="r.rating" readonly :size="11" color="#ff8a00" />
                  <span class="rp-date">{{ (r.createdAt || '').slice(0, 10) }}</span>
                </div>
              </div>
            </div>
            <div class="rp-body">
              <p class="rp-text">{{ r.content }}</p>
              <img
                v-if="parseImages(r.images)[0]"
                :src="parseImages(r.images)[0]"
                class="rp-thumb"
                @click="preview(parseImages(r.images), 0)"
              />
            </div>
            <div class="rp-reply" v-if="r.reply">商家回复：{{ r.reply }}</div>
          </article>
        </div>
        <div v-else class="rp-empty">暂无评价，下单后快来写下第一条体验吧~</div>
      </section>

      <!-- 商品实拍图文详情（参考图 3 底部大图展示） -->
      <section class="card" v-if="detailPhotoList.length">
        <div class="sec-head">
          <h2 class="sec-title">实拍详情</h2>
          <span class="sec-sub">点击可查看大图</span>
        </div>
        <div class="detail-photos">
          <img
            v-for="(img, idx) in detailPhotoList"
            :key="idx"
            :src="img"
            :alt="`${dish.name} 实拍 ${idx + 1}`"
            class="detail-photo"
            @click="preview(detailPhotoList, idx)"
          />
        </div>
      </section>
    </div>

    <!-- 菜品多规格选择弹窗 -->
    <van-popup v-model:show="specPopupVisible" position="bottom" round :style="{ padding: '18px 16px 24px' }">
      <div style="display:flex;justify-content:space-between;align-items:baseline;margin-bottom:14px;">
        <strong style="font-size:16px;color:var(--wm-text-1);">{{ dish.name }}</strong>
        <span style="font-size:18px;font-weight:700;color:var(--wm-primary);">¥{{ specComputedPrice.toFixed(2) }}</span>
      </div>
      <div v-for="(grp, gIdx) in specGroups" :key="gIdx" style="margin-bottom:14px;">
        <div style="font-size:13px;color:var(--wm-text-3);margin-bottom:8px;">{{ grp.name }}</div>
        <div style="display:flex;flex-wrap:wrap;gap:8px;">
          <button
            v-for="(opt, oIdx) in grp.options"
            :key="oIdx"
            type="button"
            @click="specSelected[grp.name] = opt"
            :style="{
              padding: '6px 14px',
              borderRadius: '999px',
              fontSize: '13px',
              border: specSelected[grp.name]?.label === opt.label ? '1px solid var(--wm-primary)' : '1px solid var(--wm-border)',
              background: specSelected[grp.name]?.label === opt.label ? 'var(--wm-primary-50)' : 'var(--wm-bg-fill)',
              color: specSelected[grp.name]?.label === opt.label ? 'var(--wm-primary)' : 'var(--wm-text-1)',
              cursor: 'pointer',
            }"
          >
            {{ opt.label }}<span v-if="opt.delta > 0"> +¥{{ opt.delta }}</span>
          </button>
        </div>
      </div>
      <van-button block round type="primary" color="var(--wm-primary)" :loading="specAdding" @click="confirmAddSpec">
        加入购物车（¥{{ specComputedPrice.toFixed(2) }}）
      </van-button>
    </van-popup>

    <!-- 底部悬浮购物车条 -->
    <div class="cart-dock">
      <div class="dock-left" @click="goShop">
        <van-badge :content="totalCartQty || undefined">
          <span class="dock-bag"><van-icon name="shopping-cart-o" size="20" /></span>
        </van-badge>
        <div class="dock-price-box">
          <div class="dock-total tabular-nums">¥{{ totalCartAmount.toFixed(2) }}</div>
          <div class="dock-sub">
            {{
              merchant.openStatus === 0
                ? '店铺休息中，暂不可下单'
                : gapToMin > 0
                  ? `还差 ¥${gapToMin.toFixed(2)} 起送`
                  : Number(merchant.deliveryFee ?? 3) <= 0
                    ? '免配送费'
                    : `另需配送费 ¥${Number(merchant.deliveryFee ?? 3).toFixed(2)} 起`
            }}
          </div>
        </div>
      </div>
      <van-button
        round
        type="primary"
        color="var(--wm-primary)"
        :disabled="merchant.openStatus === 0 || totalCartQty <= 0 || gapToMin > 0"
        @click="router.push({ path: '/cart', query: { merchantId: String(merchantId) } })"
      >
        {{ merchant.openStatus === 0 ? '店铺休息中' : totalCartQty <= 0 ? '未选购商品' : gapToMin > 0 ? '未达起送价' : '去结算' }}
      </van-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showImagePreview, showToast } from 'vant';
import {
  apiCartAdd,
  apiCartList,
  apiCartUpdate,
  apiDishDetail,
  apiFavoriteStatus,
  apiToggleDishFavorite,
} from '@/api';
import { normalizeSource, rememberShopSource, reportAdStay, trackTrafficEvent } from '@/utils/traffic';

const route = useRoute();
const router = useRouter();
const merchantId = Number(route.params.merchantId);
const dishId = Number(route.params.dishId);
const entrySource = normalizeSource(route.query.source);

function goShop() {
  rememberShopSource(merchantId, entrySource);
  router.push({ path: `/merchant/${merchantId}`, query: { source: entrySource } });
}

const dish = ref<any>({});
const merchant = ref<any>({});
const reviewInfo = ref<any>({ total: 0, goodRate: 100, records: [] });
const cartItems = ref<any[]>([]);
const favorited = ref(false);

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

const detailPhotoList = computed(() => parseImages(dish.value.detailImages));

const galleryImages = computed(() => {
  const list: string[] = [];
  if (dish.value.image) list.push(dish.value.image);
  for (const img of detailPhotoList.value) {
    if (!list.includes(img)) list.push(img);
  }
  return list;
});

const tagList = computed(() =>
  String(dish.value.tags || '')
    .split(/[,，]/)
    .map((s) => s.trim())
    .filter(Boolean),
);

const discountLabel = computed(() => {
  const p = Number(dish.value.price || 0);
  const o = Number(dish.value.originalPrice || 0);
  if (!o || o <= p) return '';
  return `${((p / o) * 10).toFixed(1)}折`;
});

const comboItems = computed<any[]>(() => {
  const raw = dish.value.comboItems;
  if (!raw) return [];
  if (Array.isArray(raw)) return raw;
  try {
    const parsed = JSON.parse(String(raw));
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
});

const comboGroups = computed(() => {
  const map = new Map<string, any[]>();
  for (const it of comboItems.value) {
    const g = it.group || '套餐明细';
    if (!map.has(g)) map.set(g, []);
    map.get(g)!.push(it);
  }
  return Array.from(map.entries()).map(([group, items]) => ({ group, items }));
});

const comboTotalItems = computed(() => comboItems.value.length);
const previewReviews = computed(() => (reviewInfo.value.records || []).slice(0, 2));

const specPopupVisible = ref(false);
const specAdding = ref(false);
const specSelected = ref<Record<string, { label: string; delta: number }>>({});

const specGroups = computed<Array<{ name: string; options: Array<{ label: string; delta: number }> }>>(() => {
  const raw = dish.value?.specsJson;
  if (!raw) return [];
  try {
    const arr = JSON.parse(String(raw));
    if (!Array.isArray(arr)) return [];
    return arr
      .map((g: any) => ({
        name: String(g.name || ''),
        options: Array.isArray(g.options)
          ? g.options.map((o: any) => ({ label: String(o.label || ''), delta: Number(o.delta || 0) }))
          : [],
      }))
      .filter((g) => g.name && g.options.length > 0);
  } catch {
    return [];
  }
});

const hasSpecs = computed(() => specGroups.value.length > 0);

const specComputedPrice = computed(() => {
  let total = Number(dish.value?.price || 0);
  for (const opt of Object.values(specSelected.value)) {
    total += Number(opt?.delta || 0);
  }
  return total;
});

function openSpecPicker() {
  const init: Record<string, { label: string; delta: number }> = {};
  for (const g of specGroups.value) {
    init[g.name] = g.options[0];
  }
  specSelected.value = init;
  specPopupVisible.value = true;
}

async function confirmAddSpec() {
  if (specAdding.value) return;
  const specText = specGroups.value
    .map((g) => specSelected.value[g.name]?.label)
    .filter(Boolean)
    .join(' / ');
  specAdding.value = true;
  try {
    await apiCartAdd(dishId, 1, specText);
    trackTrafficEvent({ merchantId, eventType: 'CART_ADD', source: entrySource, dishId });
    await loadCart();
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    specPopupVisible.value = false;
    showToast(`已加入：${dish.value.name}（${specText}）`);
  } catch (e: any) {
    showToast(e?.message || '加购失败');
  } finally {
    specAdding.value = false;
  }
}

const cartQty = computed(() =>
  cartItems.value
    .filter((i) => Number(i.dishId) === dishId)
    .reduce((sum, i) => sum + Number(i.quantity || 0), 0),
);

const totalCartQty = computed(() =>
  cartItems.value.reduce((s, i) => s + Number(i.quantity || 0), 0),
);

const totalCartAmount = computed(() =>
  cartItems.value.reduce((s, i) => s + Number(i.price || 0) * Number(i.quantity || 0), 0),
);

const gapToMin = computed(() =>
  Math.max(0, Number(merchant.value.minOrderAmount || 0) - totalCartAmount.value),
);

const maxQty = computed(() => {
  const st = Number(dish.value.stock ?? 99);
  if (st <= 0) return 0;
  return Math.min(st, 99);
});

function preview(images: string[], startPosition: number) {
  showImagePreview({ images, startPosition });
}

async function loadCart() {
  try {
    const res: any = await apiCartList(merchantId);
    cartItems.value = res?.records || [];
  } catch {
    /* ignore */
  }
}

let changingQty = false;
async function changeQty(qty: number) {
  if (changingQty) return;
  changingQty = true;
  try {
    const prevQty = cartQty.value;
    const nextQty = Math.max(0, qty);
    await apiCartUpdate(dishId, nextQty);
    if (nextQty > prevQty) {
      trackTrafficEvent({ merchantId, eventType: 'CART_ADD', source: entrySource, dishId });
    }
    await loadCart();
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
  } catch (e: any) {
    showToast(e?.message || '操作失败');
  } finally {
    changingQty = false;
  }
}

async function toggleFav() {
  try {
    const res: any = await apiToggleDishFavorite(dishId);
    favorited.value = !!res?.favorited;
    showToast(favorited.value ? '已收藏菜品' : '已取消收藏');
  } catch (e: any) {
    showToast(e?.message || '请先登录');
  }
}

let stayStartMs = Date.now();

function flushAdStay() {
  if (!stayStartMs) return;
  const elapsedSec = Math.round((Date.now() - stayStartMs) / 1000);
  stayStartMs = 0;
  if (elapsedSec >= 1) {
    reportAdStay(merchantId, elapsedSec);
  }
}

function onVisibilityChange() {
  if (document.hidden) flushAdStay();
  else stayStartMs = Date.now();
}

onMounted(async () => {
  stayStartMs = Date.now();
  document.addEventListener('visibilitychange', onVisibilityChange);
  rememberShopSource(merchantId, entrySource);
  trackTrafficEvent({ merchantId, eventType: 'ENTER', source: entrySource, dishId });
  try {
    const data: any = await apiDishDetail(dishId);
    dish.value = data?.dish || {};
    merchant.value = data?.merchant || {};
    reviewInfo.value = data?.reviews || { total: 0, goodRate: 100, records: [] };
  } catch (e: any) {
    showToast(e?.message || '加载商品详情失败');
  }
  loadCart();
  apiFavoriteStatus(merchantId)
    .then((res: any) => {
      const ids = (res?.favoritedDishIds || []).map((x: any) => Number(x));
      favorited.value = ids.includes(dishId);
    })
    .catch(() => {});
});

onUnmounted(() => {
  document.removeEventListener('visibilitychange', onVisibilityChange);
  flushAdStay();
});
</script>

<style scoped>
.dish-detail-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: 84px;
}

.hero-media {
  position: relative;
  width: 100%;
  max-width: 780px;
  margin: 0 auto;
  height: 280px;
  background: var(--wm-bg-fill);
  overflow: hidden;
}

.hero-top-actions {
  position: absolute;
  top: 12px;
  left: 12px;
  right: 12px;
  z-index: 10;
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.hero-right-btns {
  display: flex;
  gap: 8px;
}

.hero-btn {
  width: 36px;
  height: 36px;
  border: none;
  border-radius: 50%;
  background: rgba(28, 28, 30, 0.48);
  backdrop-filter: blur(10px);
  color: #fff;
  display: grid;
  place-items: center;
  cursor: pointer;
}

.hero-btn.active {
  color: #ff4d4f;
  background: rgba(255, 255, 255, 0.92);
}

.hero-swipe {
  width: 100%;
  height: 100%;
}

.hero-img {
  width: 100%;
  height: 280px;
  object-fit: cover;
  display: block;
}

.hero-placeholder {
  width: 100%;
  height: 100%;
  display: grid;
  place-items: center;
}

.hero-initial {
  font-size: 64px;
  font-weight: 700;
  color: var(--wm-primary);
  opacity: 0.45;
}

.hero-count {
  position: absolute;
  right: 12px;
  bottom: 12px;
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(28, 28, 30, 0.56);
  color: #fff;
  font-size: 11px;
}

.detail-wrap {
  max-width: 780px;
  margin: -14px auto 0;
  padding: 0 12px;
  position: relative;
  z-index: 2;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.card {
  background: var(--wm-bg-card);
  border-radius: 18px;
  padding: 15px;
  box-shadow: var(--wm-shadow-1);
}

.price-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.price-left {
  display: flex;
  align-items: baseline;
  gap: 4px;
}

.price-currency {
  color: var(--wm-primary);
  font-size: 14px;
  font-weight: 700;
}

.price-now {
  color: var(--wm-primary);
  font-size: 26px;
  font-weight: 700;
}

.price-origin {
  margin-left: 4px;
  color: var(--wm-text-4);
  font-size: 13px;
  text-decoration: line-through;
}

.discount-pill {
  margin-left: 4px;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-size: 11px;
  font-weight: 600;
}

.sales-text {
  font-size: 12px;
  color: var(--wm-text-3);
}

.title-row {
  margin-top: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.title-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.sign-tag {
  flex-shrink: 0;
  padding: 2px 6px;
  border-radius: 5px;
  background: linear-gradient(90deg, #ff3b30, #ff6b2c);
  color: #fff;
  font-size: 11px;
  font-weight: 600;
}

.dish-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.tag-strip {
  margin-top: 10px;
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.meta-tag {
  padding: 3px 8px;
  border-radius: 6px;
  background: var(--wm-bg-page);
  color: var(--wm-text-2);
  font-size: 11.5px;
}

.meta-tag--amber {
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
}

.dish-intro {
  margin: 10px 0 0;
  font-size: 13.5px;
  line-height: 1.55;
  color: var(--wm-text-2);
}

.sec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.sec-head.clickable {
  cursor: pointer;
}

.sec-title {
  margin: 0;
  font-size: 15.5px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.review-count-badge {
  font-size: 13px;
  font-weight: 500;
  color: var(--wm-text-3);
}

.sec-sub,
.sec-link {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: 12px;
  color: var(--wm-text-3);
}

.sec-link {
  color: var(--wm-primary);
  font-weight: 500;
}

/* 套餐内容 */
.combo-group + .combo-group {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 0.5px solid var(--wm-hairline);
}

.combo-group-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--wm-text-1);
  margin-bottom: 6px;
}

.combo-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  padding: 5px 0;
}

.combo-name {
  font-size: 13.5px;
  color: var(--wm-text-1);
}

.combo-desc {
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--wm-text-3);
}

.combo-qty {
  flex-shrink: 0;
  font-size: 12.5px;
  color: var(--wm-text-3);
}

/* 商品详情用料表 */
.info-grid {
  display: flex;
  flex-direction: column;
  gap: 9px;
}

.info-row {
  display: flex;
  gap: 12px;
  font-size: 13px;
  line-height: 1.5;
}

.info-k {
  flex: 0 0 64px;
  color: var(--wm-text-3);
}

.info-v {
  flex: 1;
  color: var(--wm-text-1);
}

.merchant-note {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: 12px;
  background: var(--wm-amber-bg);
  display: flex;
  align-items: flex-start;
  gap: 8px;
}

.note-ico {
  color: var(--wm-amber-text);
  margin-top: 2px;
  flex-shrink: 0;
}

.note-title {
  font-size: 12.5px;
  font-weight: 700;
  color: var(--wm-amber-text);
}

.note-text {
  margin: 3px 0 0;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--wm-text-2);
}

/* 评价精选 */
.review-preview-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.rp-item + .rp-item {
  padding-top: 12px;
  border-top: 0.5px solid var(--wm-hairline);
}

.rp-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.rp-avatar {
  width: 30px;
  height: 30px;
  border-radius: 50%;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-size: 12px;
  font-weight: 700;
  display: grid;
  place-items: center;
}

.rp-user-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.rp-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--wm-text-1);
}

.rp-match-tag {
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--wm-mint-bg);
  color: var(--wm-mint-text);
  font-size: 10px;
  font-weight: 600;
}

.rp-stars {
  margin-top: 2px;
  display: flex;
  align-items: center;
  gap: 6px;
}

.rp-date {
  font-size: 11px;
  color: var(--wm-text-4);
}

.rp-body {
  margin-top: 8px;
  display: flex;
  justify-content: space-between;
  gap: 10px;
}

.rp-text {
  flex: 1;
  margin: 0;
  font-size: 13.5px;
  line-height: 1.55;
  color: var(--wm-text-1);
}

.rp-thumb {
  flex: 0 0 60px;
  width: 60px;
  height: 60px;
  border-radius: 8px;
  object-fit: cover;
}

.rp-reply {
  margin-top: 8px;
  padding: 6px 10px;
  border-radius: 8px;
  background: var(--wm-bg-page);
  font-size: 12px;
  color: var(--wm-text-3);
}

.rp-empty {
  text-align: center;
  padding: 12px 0;
  font-size: 12.5px;
  color: var(--wm-text-3);
}

/* 实拍图文 */
.detail-photos {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.detail-photo {
  width: 100%;
  border-radius: 12px;
  display: block;
  object-fit: cover;
}

/* 底部悬浮结算栏 */
.cart-dock {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 30;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 16px calc(10px + env(safe-area-inset-bottom));
  background: var(--wm-material-bg);
  backdrop-filter: var(--wm-material-blur);
  -webkit-backdrop-filter: var(--wm-material-blur);
  border-top: 0.5px solid var(--wm-border);
}

.dock-left {
  display: flex;
  align-items: center;
  gap: 12px;
  cursor: pointer;
}

.dock-bag {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  background: var(--wm-primary);
  color: #fff;
  display: grid;
  place-items: center;
  box-shadow: var(--wm-shadow-primary);
}

.dock-total {
  font-size: 18px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.dock-sub {
  font-size: 11px;
  color: var(--wm-text-3);
}

.tabular-nums {
  font-variant-numeric: tabular-nums;
}
</style>
