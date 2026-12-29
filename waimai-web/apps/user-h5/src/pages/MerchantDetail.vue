<template>
  <div class="merchant-detail">
    <!-- 顶部悬浮圆形液态玻璃返回 & 收藏按钮 -->
    <div class="detail-float-nav">
      <button type="button" class="glass-circle-btn liquid-glass pressable" aria-label="返回" @click="$router.back()">
        <van-icon name="arrow-left" size="18" />
      </button>
      <div class="detail-float-title liquid-glass ellipsis">{{ merchant.shopName || '商家详情' }}</div>
      <button
        type="button"
        class="glass-circle-btn liquid-glass pressable"
        :class="{ 'glass-circle-btn--active': merchantFavorited }"
        :aria-label="merchantFavorited ? '取消收藏店铺' : '收藏店铺'"
        @click="toggleShopFav"
      >
        <van-icon :name="merchantFavorited ? 'star' : 'star-o'" size="18" />
      </button>
    </div>

    <header class="shop" v-if="merchant.id">
      <div class="shop-main">
        <div class="shop-logo" :style="thumbStyle(merchant.logo || merchant.cover, merchant.id)" aria-hidden="true">
          <span v-if="!merchant.logo && !merchant.cover">{{ (merchant.shopName || '商')[0] }}</span>
          <span class="shop-brand-flag">品牌</span>
        </div>
        <div class="shop-info">
          <div class="shop-title-row">
            <h1 class="shop-name">{{ merchant.shopName }}</h1>
            <span class="shop-delivery-chip">平台专送</span>
          </div>
          <div class="shop-rate">
            <span class="shop-score">{{ Number(merchant.rating || 4.6).toFixed(1) }}分</span>
            <span class="shop-amber-pill">月售 {{ merchant.monthlySales || 0 }}</span>
            <span v-if="merchant.openStatus !== 1" class="shop-hours" style="color:#ff3b30;font-weight:600;">休息中 · 暂不接单</span>
            <span v-else class="shop-hours">{{ merchant.businessHours || '营业中' }}</span>
          </div>
          <div class="shop-ship">
            <span>起送 ¥{{ Number(merchant.minOrderAmount || 0).toFixed(2) }}</span>
            <span class="dot">·</span>
            <span>配送 ¥{{ Number(merchant.deliveryFee || 0).toFixed(2) }} 起</span>
            <template v-if="merchant.deliveryRadiusKm">
              <span class="dot">·</span>
              <span>范围 {{ merchant.deliveryRadiusKm }} km</span>
            </template>
          </div>
          <div class="shop-coupons" v-if="fullReductionTags.length || shopCoupons.length">
            <span class="shop-coupon-tag" v-for="(tag, idx) in fullReductionTags" :key="'fr-' + idx">
              <van-icon name="fire-o" size="11" />
              {{ tag }}
            </span>
            <span
              class="shop-coupon-tag"
              v-for="c in shopCoupons.slice(0, 3)"
              :key="c.couponId || c.id"
              style="cursor:pointer;"
              @click="couponSheetVisible = true"
            >
              <van-icon name="coupon-o" size="11" />
              {{ couponTagText(c) }} · 领券
            </span>
          </div>
        </div>
      </div>
      <div class="shop-notice" v-if="merchant.notice">
        <van-icon name="volume-o" size="14" class="notice-icon" />
        <span>{{ merchant.notice }}</span>
      </div>
    </header>

    <!-- 店铺主切换栏：点餐 / 独立评价子页 -->
    <div class="shop-subnav" v-if="merchant.id">
      <button type="button" class="subnav-tab active">点餐</button>
      <button type="button" class="subnav-tab" @click="goReviews">
        评价
        <span class="subnav-count">{{ reviews.total || 0 }}</span>
        <span class="subnav-rate" v-if="reviews.total">好评 {{ reviews.goodRate ?? 100 }}%</span>
        <van-icon name="arrow" size="11" />
      </button>
    </div>

    <!-- 吸顶毛玻璃分类快捷切换条 -->
    <nav class="cat-tabs no-scrollbar" v-if="dishCategories.length > 1">
      <button
        v-for="cat in dishCategories"
        :key="cat.id"
        type="button"
        class="cat-tab pressable"
        :class="{ active: activeCatId === cat.id }"
        @click="jumpCategory(cat.id)"
      >{{ cat.name }}</button>
    </nav>

    <!-- 菜品列表（按分类） -->
    <section
      class="cat-block"
      v-for="cat in dishCategories"
      :key="cat.id"
      :id="`cat-sec-${cat.id}`"
    >
      <h2 class="cat-title">{{ cat.name }}</h2>
      <article class="dish dish--clickable" v-for="d in dishesByCategory(cat.id)" :key="d.id" @click="goDishDetail(d)">
        <div class="dish-img" :style="thumbStyle(d.image, d.id)" aria-hidden="true">
          <span v-if="!d.image" class="dish-initial">{{ (d.name || '菜')[0] }}</span>
          <span v-if="d.isRecommend === 1" class="dish-sign-badge">招牌</span>
        </div>
        <div class="dish-body">
          <div class="dish-head-row">
            <h3 class="dish-name">{{ d.name }}</h3>
            <button
              type="button"
              class="dish-fav-btn pressable"
              :class="{ active: isDishFavorited(d.id) }"
              :aria-label="isDishFavorited(d.id) ? '取消收藏菜品' : '收藏菜品'"
              @click.stop="toggleDishFav(d)"
            >
              <van-icon :name="isDishFavorited(d.id) ? 'like' : 'like-o'" size="15" />
            </button>
          </div>
          <p class="dish-desc">{{ d.description || '精选食材，新鲜现做' }}</p>
          <div class="dish-meta">
            <span>月售 {{ d.monthlySales || 0 }}</span>
            <span v-if="d.stock != null && d.stock <= 0" class="stock-low">已售罄</span>
            <span v-else-if="d.stock != null && d.stock <= 10" class="stock-low">仅剩 {{ d.stock }} 份</span>
            <span class="dish-detail-hint">详情 ›</span>
          </div>
          <div class="dish-foot">
            <div class="dish-price-wrap">
              <span class="price">{{ d.price }}</span>
              <span v-if="d.originalPrice > d.price" class="origin-price">¥{{ d.originalPrice }}</span>
              <span v-if="d.originalPrice > d.price" class="discount-tag">{{ discountLabel(d) }}</span>
            </div>
            <div @click.stop>
              <van-button
                v-if="hasSpecs(d)"
                size="mini"
                round
                type="primary"
                color="var(--wm-primary)"
                :disabled="merchant.openStatus !== 1 || (d.stock != null && d.stock <= 0)"
                @click="openSpecPicker(d)"
              >{{ d.stock != null && d.stock <= 0 ? '已售罄' : (cartQty(d.id) > 0 ? '选规格 (' + cartQty(d.id) + ')' : '选规格') }}</van-button>
              <van-stepper
                v-else
                theme="round"
                button-size="24"
                :model-value="cartQty(d.id)"
                :min="0"
                :max="maxQty(d)"
                :disabled="merchant.openStatus !== 1 || (d.stock != null && d.stock <= 0)"
                @change="(v: any) => changeQty(d, Number(v))"
              />
            </div>
          </div>
        </div>
      </article>
    </section>

    <!-- 用户评价入口卡（完整评价已独立至评价子页） -->
    <section class="reviews-entry" @click="goReviews">
      <div class="re-left">
        <span class="re-title">用户评价</span>
        <span class="re-score">
          {{ reviews.avgRating ?? merchant.rating ?? 4.8 }}分 · 好评率 {{ reviews.goodRate ?? 100 }}%
        </span>
      </div>
      <span class="re-link">
        查看全部 {{ reviews.total || 0 }} 条
        <van-icon name="arrow" size="12" />
      </span>
    </section>

    <!-- 悬浮液态玻璃购物车胶囊（点击左侧展开店内已选明细，宽屏右下角紧凑悬浮） -->
    <div class="cart-bar liquid-glass-strong" v-if="totalQty > 0">
      <div class="cart-info" style="cursor:pointer;" @click="cartSheetVisible = true">
        <span class="cart-badge-circle">{{ totalQty }}</span>
        <div class="cart-info-text">
          <span class="cart-total">¥{{ totalAmount.toFixed(2) }}</span>
          <span class="cart-count">{{ totalQty }} 件 ▴</span>
          <span class="cart-gap" v-if="gapToMin > 0">还差 ¥{{ gapToMin.toFixed(2) }} 起送</span>
        </div>
      </div>
      <van-button
        type="primary"
        color="var(--wm-primary)"
        round
        :disabled="gapToMin > 0 || merchant.openStatus !== 1"
        @click="goCart"
      >{{ merchant.openStatus !== 1 ? '已打烊' : (gapToMin > 0 ? '未达起送价' : '去结算') }}</van-button>
    </div>

    <!-- 店内购物车明细弹层（支持删减多规格条目） -->
    <van-popup v-model:show="cartSheetVisible" position="bottom" round :style="{ padding: '16px 16px 24px', maxHeight: '60vh' }">
      <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:12px;">
        <strong style="font-size:15px;">已选商品（{{ totalQty }} 件）</strong>
        <van-button size="mini" plain type="danger" round @click="clearShopCart">清空本店</van-button>
      </div>
      <div style="max-height:42vh;overflow-y:auto;">
        <div
          v-for="(it, idx) in cartRecords"
          :key="`${it.dishId}-${it.specText || ''}-${idx}`"
          style="display:flex;align-items:center;gap:10px;padding:10px 0;border-bottom:0.5px solid var(--wm-hairline);"
        >
          <div style="flex:1;min-width:0;">
            <div style="font-size:14px;font-weight:500;color:var(--wm-text-1);">{{ it.dishName }}</div>
            <div v-if="it.specText" style="font-size:12px;color:var(--wm-primary);margin-top:2px;">{{ it.specText }}</div>
            <div style="font-size:13px;font-weight:600;color:var(--wm-text-1);margin-top:2px;">¥{{ Number(it.price || 0).toFixed(2) }}</div>
          </div>
          <van-stepper
            theme="round"
            button-size="22"
            :model-value="Number(it.quantity || 0)"
            :min="0"
            :max="maxQtyByDishId(it.dishId)"
            @change="(v: any) => changeCartRecordQty(it, Number(v))"
          />
        </div>
      </div>
    </van-popup>

    <!-- 进店领券 Sheet -->
    <van-popup v-model:show="couponSheetVisible" position="bottom" round closeable :style="{ padding: '16px 16px 24px', maxHeight: '60vh' }">
      <div style="font-size:16px;font-weight:700;text-align:center;margin-bottom:12px;color:var(--wm-text-1);">本店专属优惠券</div>
      <div v-if="!shopCoupons.length" style="text-align:center;color:var(--wm-text-3);padding:24px 0;">暂无可领优惠券</div>
      <div v-else style="display:flex;flex-direction:column;gap:10px;max-height:44vh;overflow-y:auto;">
        <div
          v-for="c in shopCoupons"
          :key="c.couponId || c.id"
          style="display:flex;align-items:center;justify-content:space-between;padding:12px 14px;border-radius:12px;background:var(--wm-primary-50);border:1px solid var(--wm-primary-100);"
        >
          <div>
            <div style="font-size:15px;font-weight:700;color:var(--wm-primary);">{{ couponTagText(c) }}</div>
            <div style="font-size:12px;color:var(--wm-text-3);margin-top:3px;">{{ c.name || '店铺通用券' }}</div>
          </div>
          <van-button
            size="small"
            round
            type="primary"
            color="var(--wm-primary)"
            :plain="claimedIds.has(Number(c.couponId || c.id))"
            :loading="claimingId === Number(c.couponId || c.id)"
            :disabled="claimedIds.has(Number(c.couponId || c.id))"
            @click="claimShopCoupon(c)"
          >
            {{ claimedIds.has(Number(c.couponId || c.id)) ? '已领取' : '立即领取' }}
          </van-button>
        </div>
      </div>
    </van-popup>

    <!-- 菜品多规格选择弹窗 -->
    <van-popup v-model:show="specPopupVisible" position="bottom" round :style="{ padding: '18px 16px 24px' }">
      <div v-if="specDish">
        <div style="display:flex;justify-content:space-between;align-items:baseline;margin-bottom:14px;">
          <strong style="font-size:16px;color:var(--wm-text-1);">{{ specDish.name }}</strong>
          <span style="font-size:18px;font-weight:700;color:var(--wm-primary);">¥{{ specComputedPrice.toFixed(2) }}</span>
        </div>
        <div v-for="(grp, gIdx) in activeSpecGroups" :key="gIdx" style="margin-bottom:14px;">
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
        <van-button
          round
          block
          type="primary"
          color="var(--wm-primary)"
          :loading="specAdding"
          @click="confirmAddSpec"
        >加入购物车 · ¥{{ specComputedPrice.toFixed(2) }}</van-button>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast, showConfirmDialog } from 'vant';
import {
  apiMerchantDetail, apiCartAdd, apiCartUpdate, apiCartList, apiCartClear, apiMerchantReviews,
  apiToggleFavorite, apiToggleDishFavorite, apiFavoriteStatus, apiReceiveCoupon,
} from '@/api';
import type { Dish } from '@waimai/shared';
import { normalizeSource, rememberShopSource, reportAdStay, trackTrafficEvent } from '@/utils/traffic';

const route = useRoute();
const router = useRouter();
const merchantId = Number(route.params.id);
const entrySource = normalizeSource(route.query.source);

const merchant = ref<any>({});
const shopCoupons = ref<any[]>([]);
const couponSheetVisible = ref(false);
const claimingId = ref<number | null>(null);
const claimedIds = ref<Set<number>>(new Set());

async function claimShopCoupon(c: any) {
  const cid = Number(c.couponId || c.id);
  if (!cid || claimingId.value === cid) return;
  claimingId.value = cid;
  try {
    await apiReceiveCoupon(cid);
    claimedIds.value = new Set([...claimedIds.value, cid]);
    showToast('领券成功，下单时自动抵扣');
  } catch (e: any) {
    const msg = e?.message || '领取失败';
    if (msg.includes('已领') || msg.includes('限领')) {
      claimedIds.value = new Set([...claimedIds.value, cid]);
    }
    showToast(msg);
  } finally {
    claimingId.value = null;
  }
}
const dishCategories = ref<any[]>([]);
const activeCatId = ref<number | null>(null);
const dishes = ref<Dish[]>([]);
const reviews = ref<any>({ records: [], avgRating: 0, total: 0, goodRate: 0 });
const merchantFavorited = ref(false);
const favoritedDishIds = ref<Set<number>>(new Set());

function isDishFavorited(dishId: number) {
  return favoritedDishIds.value.has(dishId);
}

function goReviews() {
  router.push(`/merchant/${merchantId}/reviews`);
}

function goDishDetail(d: any) {
  router.push(`/merchant/${merchantId}/dish/${d.id}`);
}

async function loadFavoriteStatus() {
  try {
    const res: any = await apiFavoriteStatus(merchantId);
    merchantFavorited.value = !!res?.merchantFavorited;
    favoritedDishIds.value = new Set((res?.favoritedDishIds || []).map((id: any) => Number(id)));
  } catch {
    /* 未登录静默忽略 */
  }
}

async function toggleShopFav() {
  try {
    const res: any = await apiToggleFavorite(merchantId);
    merchantFavorited.value = !!res?.favorited;
    showToast(merchantFavorited.value ? '已收藏店铺' : '已取消店铺收藏');
  } catch (e: any) {
    showToast(e?.message || '请先登录后收藏');
  }
}

async function toggleDishFav(d: Dish) {
  try {
    const res: any = await apiToggleDishFavorite(d.id);
    const next = new Set(favoritedDishIds.value);
    if (res?.favorited) next.add(d.id);
    else next.delete(d.id);
    favoritedDishIds.value = next;
    showToast(res?.favorited ? `已收藏「${d.name}」` : '已取消菜品收藏');
  } catch (e: any) {
    showToast(e?.message || '请先登录后收藏');
  }
}

const FALLBACK_BG = [
  'linear-gradient(135deg, #fff1eb 0%, #ffd8c2 100%)',
  'linear-gradient(135deg, #fff5e1 0%, #ffe0a3 100%)',
  'linear-gradient(135deg, #f0f7ff 0%, #d2e7ff 100%)',
  'linear-gradient(135deg, #eefaf2 0%, #c8efd5 100%)',
];

function thumbStyle(img?: string, seed = 0) {
  if (img) {
    return { backgroundImage: `url(${img})`, backgroundSize: 'cover', backgroundPosition: 'center' };
  }
  return { background: FALLBACK_BG[Math.abs(Number(seed || 0)) % FALLBACK_BG.length] };
}

function couponTagText(c: any) {
  if ((Number(c.type) === 2 || c.type === 'DISCOUNT') && c.discountRate) {
    return `${(Number(c.discountRate) * 10).toFixed(1)}折券`;
  }
  if (c.discountAmount) {
    return `满${Number(c.thresholdAmount || 0)}减${Number(c.discountAmount)}`;
  }
  return c.name || '店铺红包';
}

const fullReductionTags = computed(() => {
  const raw = merchant.value?.fullReductionJson;
  if (!raw) return [];
  try {
    const arr = JSON.parse(String(raw));
    if (!Array.isArray(arr)) return [];
    return arr
      .filter((x: any) => Number(x.threshold) > 0 && Number(x.reduce) > 0)
      .sort((a: any, b: any) => Number(a.threshold) - Number(b.threshold))
      .map((x: any) => `满${Number(x.threshold)}减${Number(x.reduce)}`);
  } catch {
    return [];
  }
});

interface SpecOption { label: string; delta: number }
interface SpecGroup { name: string; options: SpecOption[] }
const specPopupVisible = ref(false);
const specDish = ref<any>(null);
const activeSpecGroups = ref<SpecGroup[]>([]);
const specSelected = ref<Record<string, SpecOption>>({});
const specAdding = ref(false);

function parseDishSpecs(d: any): SpecGroup[] {
  if (!d?.specsJson) return [];
  try {
    const arr = JSON.parse(String(d.specsJson));
    if (!Array.isArray(arr)) return [];
    return arr
      .map((g: any) => ({
        name: String(g.name || ''),
        options: Array.isArray(g.options)
          ? g.options.map((o: any) => ({ label: String(o.label || ''), delta: Number(o.delta || 0) }))
          : [],
      }))
      .filter((g: SpecGroup) => g.name && g.options.length > 0);
  } catch {
    return [];
  }
}

function hasSpecs(d: any): boolean {
  return parseDishSpecs(d).length > 0;
}

function openSpecPicker(d: any) {
  const groups = parseDishSpecs(d);
  if (!groups.length) return;
  specDish.value = d;
  activeSpecGroups.value = groups;
  const init: Record<string, SpecOption> = {};
  for (const g of groups) {
    init[g.name] = g.options[0];
  }
  specSelected.value = init;
  specPopupVisible.value = true;
}

const specComputedPrice = computed(() => {
  if (!specDish.value) return 0;
  let total = Number(specDish.value.price || 0);
  for (const opt of Object.values(specSelected.value)) {
    total += Number(opt?.delta || 0);
  }
  return total;
});

async function confirmAddSpec() {
  if (!specDish.value || specAdding.value) return;
  const specText = activeSpecGroups.value
    .map((g) => specSelected.value[g.name]?.label)
    .filter(Boolean)
    .join(' / ');
  specAdding.value = true;
  try {
    await apiCartAdd(specDish.value.id, 1, specText);
    await loadCart();
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    trackTrafficEvent({ merchantId, eventType: 'CART_ADD', source: entrySource, dishId: specDish.value.id });
    specPopupVisible.value = false;
    showToast(`已加入：${specDish.value.name}（${specText}）`);
  } catch (e: any) {
    showToast(e?.message || '加购失败');
  } finally {
    specAdding.value = false;
  }
}

function jumpCategory(catId: number) {
  activeCatId.value = catId;
  const el = document.getElementById(`cat-sec-${catId}`);
  if (el) el.scrollIntoView({ behavior: 'smooth', block: 'start' });
}

/**
 * 购物车数量。必须是「进页面时从后端拉回来」的，不能只靠点 stepper 累积——
 * 旧实现从不调用 apiCartList()，所以从确认订单页返回时组件重建、cartMap 归零，
 * 底部购物车栏（v-if="totalQty > 0"）就凭空消失了。
 */
const cartMap = ref<Record<number, number>>({});
const cartRecords = ref<any[]>([]);
const cartSheetVisible = ref(false);
/** 防抖：同一次操作未完成前不允许再改，避免连点产生竞态 */
const pending = ref<Record<number, boolean>>({});

const MAX_QTY = 99;

function discountLabel(d: any) {
  if (!d.originalPrice || d.originalPrice <= 0) return '';
  const pct = Math.round((d.price / d.originalPrice) * 100) / 10;
  return pct + '折';
}

function dishesByCategory(catId: number) {
  return dishes.value.filter((d) => d.categoryId === catId);
}

function cartQty(dishId: number) {
  return cartMap.value[dishId] || 0;
}

/** 单个菜品的可选上限：库存、全局上限二者取小 */
function maxQty(d: Dish) {
  if (d.stock == null) return MAX_QTY;
  const stock = Number(d.stock);
  if (!Number.isFinite(stock)) return MAX_QTY;
  if (stock <= 0) return 0;
  return Math.min(stock, MAX_QTY);
}

/** 购物车抽屉按 dishId 查询真实菜品库存上限 */
function maxQtyByDishId(dishId: any) {
  const hit = dishes.value.find((d) => Number(d.id) === Number(dishId));
  return hit ? maxQty(hit) : MAX_QTY;
}

const totalQty = computed(() => Object.values(cartMap.value).reduce((a, b) => a + b, 0));
// 优先按后端购物车明细（含多规格加价）计算总价，避免规格加价未计入导致起送差额偏高
const totalAmount = computed(() => {
  if (cartRecords.value.length) {
    return cartRecords.value.reduce((sum, r) => sum + Number(r.price || 0) * Number(r.quantity || 0), 0);
  }
  return dishes.value.reduce((sum, d) => sum + cartQty(d.id) * Number(d.price), 0);
});
const minOrderAmount = computed(() => Number(merchant.value.minOrderAmount || 0));
const gapToMin = computed(() => Math.max(0, minOrderAmount.value - totalAmount.value));

function setQty(dishId: number, qty: number) {
  const next = { ...cartMap.value };
  if (qty > 0) next[dishId] = qty;
  else delete next[dishId];
  cartMap.value = next;
}

/**
 * stepper 给的是「目标数量」（绝对值），所以必须走 /cart/update（set 语义）。
 * 旧代码走的是 /cart/add（增量语义）：从 1 点到 2 会变成后端 1+2=3，
 * 页面显示 2、下单却是 3，金额凭空多出来。
 */
async function changeQty(d: Dish, v: number) {
  if (pending.value[d.id]) return;
  const qty = Math.max(0, Math.min(Number(v) || 0, maxQty(d)));
  const old = cartQty(d.id);
  if (qty === old) return;

  pending.value = { ...pending.value, [d.id]: true };
  setQty(d.id, qty); // 乐观更新，点下去立刻有反馈
  try {
    await apiCartUpdate(d.id, qty);
    await loadCart();
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    if (qty > old) {
      trackTrafficEvent({ merchantId, eventType: 'CART_ADD', source: entrySource, dishId: d.id });
    }
  } catch (e: any) {
    setQty(d.id, old); // 失败回滚，避免显示和实际不一致
    showToast(e?.message || '操作失败');
  } finally {
    const p = { ...pending.value };
    delete p[d.id];
    pending.value = p;
  }
}

function goCart() {
  if (merchant.value.openStatus !== 1) {
    showToast('商家已打烊，暂不支持结算');
    return;
  }
  if (gapToMin.value > 0) {
    showToast(`还差 ¥${gapToMin.value.toFixed(2)} 起送`);
    return;
  }
  router.push({ path: '/cart', query: { merchantId: String(merchantId) } });
}

async function changeCartRecordQty(it: any, v: number) {
  try {
    const cap = maxQtyByDishId(it.dishId);
    const nextQty = Math.max(0, Math.min(Number(v) || 0, cap));
    await apiCartUpdate(Number(it.dishId), nextQty, it.specText || undefined);
    await loadCart();
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    if (totalQty.value <= 0) cartSheetVisible.value = false;
  } catch (e: any) {
    showToast(e?.message || '操作失败');
  }
}

async function clearShopCart() {
  try {
    await showConfirmDialog({ title: '清空购物车', message: '确定清空当前店铺已选的全部商品吗？' });
  } catch {
    return;
  }
  try {
    await apiCartClear(merchantId);
  } catch {
    for (const it of [...cartRecords.value]) {
      try {
        await apiCartUpdate(Number(it.dishId), 0, it.specText || undefined);
      } catch { /* ignore */ }
    }
  }
  cartSheetVisible.value = false;
  await loadCart();
  window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
  showToast('已清空本店购物车');
}

/** 把当前店铺的购物车同步进页面（各店购物车完全独立，同菜多规格按菜品累加展示数量） */
let detailLoaded = false;

async function loadCart() {
  const cart: any = await apiCartList(merchantId);
  const records: any[] = cart?.records || [];
  if (!records.length) {
    cartMap.value = {};
    cartRecords.value = [];
    return;
  }
  const next: Record<number, number> = {};
  const validRecords: any[] = [];
  const staleCleanups: Promise<any>[] = [];
  for (const r of records) {
    const dishId = Number(r.dishId);
    // 仅当店铺详情成功加载后再执行下架菜品清理，严禁弱网失败时误清空整店购物车
    if (detailLoaded && !dishes.value.some((d) => d.id === dishId)) {
      staleCleanups.push(apiCartUpdate(dishId, 0, r.specText || undefined).catch(() => {})); // 菜品已下架，带 specText 清出购物车
      continue;
    }
    next[dishId] = (next[dishId] || 0) + Number(r.quantity || 0);
    validRecords.push(r);
  }
  cartMap.value = next;
  cartRecords.value = validRecords;
  if (staleCleanups.length) {
    Promise.allSettled(staleCleanups).then(() => {
      window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    });
  }
}

async function load() {
  detailLoaded = false;
  rememberShopSource(merchantId, entrySource);
  trackTrafficEvent({ merchantId, eventType: 'ENTER', source: entrySource });
  try {
    const data: any = await apiMerchantDetail(merchantId);
    // 后端 /merchant/{id} 返回的是「扁平」的商家 VO（categories/dishes 平铺在同一层），
    // 不是 { merchant: {...} }。写成 data.merchant 时永远是 undefined，
    // 导致店名/评分/营业时间/公告整块不渲染。
    merchant.value = data.merchant || data || {};
    shopCoupons.value = data.coupons || [];
    dishCategories.value = data.categories || [];
    activeCatId.value = dishCategories.value[0]?.id ?? null;
    dishes.value = data.dishes || [];
    detailLoaded = true;
    loadFavoriteStatus();
  } catch (e: any) {
    showToast(e.message || '店铺信息加载失败，请稍后重试');
    return;
  }
  // 必须先拿到 dishes 再同步购物车（要按菜品是否存在做校验）
  try {
    await loadCart();
  } catch {}
  try {
    const r: any = await apiMerchantReviews(merchantId);
    reviews.value = r || { records: [], avgRating: 0, total: 0, goodRate: 0 };
  } catch {}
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
  if (document.hidden) {
    flushAdStay();
  } else {
    stayStartMs = Date.now();
  }
}

onMounted(() => {
  stayStartMs = Date.now();
  document.addEventListener('visibilitychange', onVisibilityChange);
  load();
});

onUnmounted(() => {
  document.removeEventListener('visibilitychange', onVisibilityChange);
  flushAdStay();
});
</script>

<style scoped>
.merchant-detail {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: calc(84px + env(safe-area-inset-bottom));
}

/* ---------------- 店铺头部 ---------------- */
.shop {
  margin: 12px;
  padding: 16px;
  background: var(--wm-bg-card);
  border-radius: 18px;
  border: 0.5px solid var(--wm-hairline);
  box-shadow: var(--wm-shadow-1);
}

.shop-main {
  display: flex;
  gap: var(--wm-space-3);
}

.shop-logo {
  position: relative;
  flex: 0 0 70px;
  width: 70px;
  height: 70px;
  display: grid;
  place-items: center;
  border-radius: 14px;
  overflow: hidden;
  color: rgba(28, 28, 30, 0.72);
  font-size: 26px;
  font-weight: 700;
  border: 0.5px solid var(--wm-hairline);
}

.shop-brand-flag {
  position: absolute;
  top: 0;
  left: 0;
  padding: 2px 6px;
  border-bottom-right-radius: 8px;
  background: linear-gradient(135deg, #2c241b 0%, #4a3a26 100%);
  color: #f7d794;
  font-size: 10px;
  font-weight: 700;
}

.shop-info {
  flex: 1;
  min-width: 0;
}

.shop-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.shop-name {
  font-size: 18px;
  font-weight: 700;
  letter-spacing: -0.02em;
  line-height: var(--wm-leading-tight);
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.shop-delivery-chip {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 5px;
  border: 0.5px solid rgba(0, 122, 255, 0.35);
  background: rgba(0, 122, 255, 0.06);
  color: #007aff;
  font-size: 10px;
  font-weight: 500;
}

.shop-rate,
.shop-ship {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 6px;
  font-size: 12px;
  color: var(--wm-text-3);
  font-variant-numeric: tabular-nums;
}

.shop-ship {
  margin-top: 4px;
}

.shop-score {
  color: var(--wm-amber);
  font-weight: 700;
  font-size: 13px;
}

.shop-amber-pill {
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
  font-size: 11px;
  font-weight: 500;
}

.shop-hours {
  font-size: 11px;
  color: var(--wm-text-3);
}

.shop-coupons {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 6px;
}

.shop-coupon-tag {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 6px;
  border-radius: 5px;
  border: 0.5px solid rgba(255, 59, 48, 0.32);
  background: rgba(255, 59, 48, 0.04);
  color: #d93025;
  font-size: 11px;
}

.dot {
  color: var(--wm-text-4);
}

.shop-notice {
  display: flex;
  align-items: flex-start;
  gap: var(--wm-space-2);
  margin-top: 12px;
  padding: 8px 10px;
  border-radius: 10px;
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
  font-size: 12px;
  line-height: var(--wm-leading-normal);
}

.notice-icon {
  margin-top: 2px;
  flex-shrink: 0;
}

/* ---------------- 吸顶分类切换条 ---------------- */
.cat-tabs {
  position: sticky;
  top: 46px;
  z-index: 15;
  display: flex;
  gap: 8px;
  overflow-x: auto;
  padding: 8px 12px;
  background: var(--wm-material-bg);
  backdrop-filter: var(--wm-material-blur);
  -webkit-backdrop-filter: var(--wm-material-blur);
  border-bottom: 0.5px solid var(--wm-hairline);
}

.cat-tab {
  flex: 0 0 auto;
  border: none;
  padding: 6px 13px;
  border-radius: var(--wm-radius-full);
  background: var(--wm-bg-fill);
  color: var(--wm-text-2);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
}

.cat-tab.active {
  background: var(--wm-primary);
  color: #fff;
  font-weight: 600;
  box-shadow: 0 2px 8px rgba(255, 59, 48, 0.25);
}

/* ---------------- 菜品 ---------------- */
.cat-block {
  margin: 10px 12px;
  padding: 6px 14px 12px;
  background: var(--wm-bg-card);
  border-radius: 18px;
  border: 0.5px solid var(--wm-hairline);
  box-shadow: var(--wm-shadow-1);
  scroll-margin-top: 98px;
}

.cat-title {
  padding: 10px 0 8px;
  font-size: 15px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--wm-text-1);
}

.dish {
  display: flex;
  gap: 12px;
  padding: 12px 0;
  border-top: 0.5px solid var(--wm-hairline);
}

.dish:first-of-type {
  border-top: 0;
}

.dish-img {
  position: relative;
  flex: 0 0 84px;
  width: 84px;
  height: 84px;
  display: grid;
  place-items: center;
  border-radius: 12px;
  overflow: hidden;
  border: 0.5px solid var(--wm-hairline);
}

.dish-initial {
  font-size: 26px;
  font-weight: 700;
  color: rgba(28, 28, 30, 0.45);
}

.dish-sign-badge {
  position: absolute;
  top: 4px;
  left: 4px;
  padding: 1px 5px;
  border-radius: 5px;
  background: linear-gradient(90deg, #ff3b30, #ff6230);
  color: #fff;
  font-size: 10px;
  font-weight: 700;
}

.dish-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.dish-name {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--wm-text-1);
  letter-spacing: -0.01em;
  flex: 1;
  min-width: 0;
}

.dish-head-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.nav-fav-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px 10px;
  border-radius: 999px;
  border: 0.5px solid var(--wm-hairline);
  background: rgba(60, 60, 67, 0.06);
  color: var(--wm-text-2);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.nav-fav-btn.active {
  background: rgba(255, 149, 0, 0.14);
  border-color: rgba(255, 149, 0, 0.35);
  color: #d47a00;
}

.dish-fav-btn {
  flex-shrink: 0;
  width: 26px;
  height: 26px;
  border-radius: 50%;
  border: none;
  background: rgba(60, 60, 67, 0.05);
  color: var(--wm-text-4);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.dish-fav-btn.active {
  background: rgba(255, 59, 48, 0.12);
  color: #ff3b30;
}

.dish-desc {
  margin: 3px 0 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  color: var(--wm-text-3);
}

.dish-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 4px;
  font-size: 11px;
  color: var(--wm-text-4);
  font-variant-numeric: tabular-nums;
}

.stock-low {
  color: var(--wm-primary);
  font-weight: 600;
}

.dish-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--wm-space-2);
  margin-top: auto;
  padding-top: 6px;
}

.dish-price-wrap {
  display: flex;
  align-items: baseline;
  gap: 5px;
  min-width: 0;
}

.dish-price-wrap .price {
  font-size: 17px;
}

.origin-price {
  font-size: 12px;
  color: var(--wm-text-4);
  text-decoration: line-through;
  font-variant-numeric: tabular-nums;
}

.discount-tag {
  padding: 1px 5px;
  border: 0.5px solid rgba(255, 59, 48, 0.32);
  background: var(--wm-primary-50);
  border-radius: 5px;
  color: var(--wm-primary);
  font-size: 10px;
  font-weight: 600;
  line-height: 15px;
}

/* ---------------- 评价 ---------------- */
.reviews {
  margin: 10px 12px;
  padding: 14px 16px;
  background: var(--wm-bg-card);
  border-radius: 18px;
  border: 0.5px solid var(--wm-hairline);
  box-shadow: var(--wm-shadow-1);
}

.reviews-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--wm-space-2);
  margin-bottom: var(--wm-space-3);
}

.reviews-title {
  font-size: var(--wm-font-lg);
  font-weight: 600;
  color: var(--wm-text-1);
}

.reviews-score {
  display: inline-flex;
  align-items: center;
  gap: var(--wm-space-1);
  color: var(--wm-primary);
  font-weight: 600;
}

.reviews-sub {
  font-size: var(--wm-font-sm);
  color: var(--wm-text-3);
  font-weight: normal;
}

.review {
  padding: var(--wm-space-3) 0;
  border-bottom: 1px solid var(--wm-border);
}

.review:last-child {
  border-bottom: 0;
  padding-bottom: 0;
}

.review-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.review-time {
  font-size: var(--wm-font-sm);
  color: var(--wm-text-3);
}

.review-content {
  margin-top: var(--wm-space-2);
  font-size: var(--wm-font-md);
  line-height: var(--wm-leading-normal);
  color: var(--wm-text-2);
}

.review-reply {
  margin-top: var(--wm-space-2);
  padding: var(--wm-space-2) var(--wm-space-3);
  border-radius: var(--wm-radius-sm);
  background: var(--wm-primary-50);
  color: var(--wm-primary-dark);
  font-size: var(--wm-font-sm);
  line-height: var(--wm-leading-normal);
}

/* ---------------- Apple 悬浮毛玻璃购物车胶囊 ---------------- */
.cart-bar {
  position: fixed;
  left: 14px;
  right: 14px;
  bottom: calc(14px + env(safe-area-inset-bottom));
  z-index: 20;
  max-width: 1092px;
  margin: 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px 10px 18px;
  border-radius: var(--wm-radius-full);
  background: rgba(28, 28, 30, 0.88);
  backdrop-filter: var(--wm-material-blur);
  -webkit-backdrop-filter: var(--wm-material-blur);
  border: 0.5px solid rgba(255, 255, 255, 0.16);
  color: #fff;
  box-shadow: var(--wm-shadow-3);
}

.cart-info {
  display: flex;
  align-items: baseline;
  gap: var(--wm-space-2);
  min-width: 0;
}

.cart-total {
  color: var(--wm-primary-light);
  font-size: var(--wm-font-xl);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.cart-count {
  font-size: var(--wm-font-sm);
  color: rgba(255, 255, 255, 0.72);
}

.cart-gap {
  font-size: var(--wm-font-sm);
  color: var(--wm-warning);
}

/* ---------------- 点餐 / 评价子导航 & 菜品详情入口 ---------------- */
.shop-subnav {
  margin: var(--wm-space-3) var(--wm-space-4) 0;
  padding: 4px;
  display: flex;
  align-items: center;
  gap: 6px;
  background: var(--wm-bg-card);
  border-radius: var(--wm-radius-md);
  border: 0.5px solid var(--wm-hairline);
  box-shadow: var(--wm-shadow-1);
}

.subnav-tab {
  flex: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 36px;
  border: none;
  border-radius: calc(var(--wm-radius-md) - 3px);
  background: transparent;
  color: var(--wm-text-2);
  font-size: var(--wm-font-md);
  font-weight: 500;
  cursor: pointer;
  transition: background var(--wm-t-fast) var(--wm-ease),
              color var(--wm-t-fast) var(--wm-ease);
}

.subnav-tab.active {
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-weight: 600;
}

.subnav-count {
  font-size: var(--wm-font-xs);
  color: var(--wm-text-3);
  font-variant-numeric: tabular-nums;
}

.subnav-rate {
  padding: 1px 6px;
  border-radius: var(--wm-radius-full);
  background: rgba(255, 149, 0, 0.12);
  color: #b45309;
  font-size: 11px;
  font-weight: 600;
}

.dish--clickable {
  cursor: pointer;
  transition: background var(--wm-t-fast) var(--wm-ease);
}

.dish--clickable:active {
  background: var(--wm-bg-fill);
}

.dish-detail-hint {
  margin-left: auto;
  font-size: 11px;
  color: var(--wm-primary);
  font-weight: 500;
}

.reviews-entry {
  margin: var(--wm-space-3) var(--wm-space-4) 0;
  padding: 14px 16px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  background: var(--wm-bg-card);
  border-radius: var(--wm-radius-lg);
  border: 0.5px solid var(--wm-hairline);
  box-shadow: var(--wm-shadow-1);
  cursor: pointer;
}

.reviews-entry:active {
  background: var(--wm-bg-fill);
}

.re-left {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.re-title {
  font-size: var(--wm-font-md);
  font-weight: 600;
  color: var(--wm-text-1);
}

.re-score {
  font-size: var(--wm-font-xs);
  color: var(--wm-text-3);
}

.re-link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: var(--wm-font-sm);
  color: var(--wm-primary);
  font-weight: 600;
  white-space: nowrap;
}

/* ==================== Apple Liquid Glass 升级覆写 ==================== */
.detail-float-nav {
  position: sticky;
  top: 0;
  z-index: 40;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 14px;
}

.glass-circle-btn {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  color: var(--wm-text-1);
  cursor: pointer;
  flex-shrink: 0;
}

.glass-circle-btn--active {
  color: var(--wm-amber);
}

.detail-float-title {
  flex: 1;
  min-width: 0;
  height: 40px;
  padding: 0 16px;
  border-radius: 999px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 15px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.shop,
.shop-subnav,
.cat-block,
.reviews-entry {
  border-radius: var(--wm-radius-lg) !important;
  border: 1px solid var(--wm-border) !important;
  background: var(--wm-bg-card) !important;
}

.cat-tabs {
  background: var(--wm-glass-bg) !important;
  backdrop-filter: var(--wm-glass-blur);
  -webkit-backdrop-filter: var(--wm-glass-blur);
  border-bottom: 1px solid var(--wm-hairline);
}

.cart-bar.liquid-glass-strong {
  left: 14px !important;
  right: 14px !important;
  bottom: calc(14px + env(safe-area-inset-bottom)) !important;
  border-radius: 999px !important;
  padding: 8px 10px 8px 12px !important;
  background: var(--wm-glass-bg-strong) !important;
  color: var(--wm-text-1) !important;
}

.cart-bar .cart-info {
  display: flex;
  align-items: center;
  gap: 10px;
}

.cart-badge-circle {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  background: var(--wm-primary);
  color: #fff;
  font-size: 13px;
  font-weight: 800;
  display: grid;
  place-items: center;
  box-shadow: var(--wm-shadow-primary);
  flex-shrink: 0;
}

.cart-info-text {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 6px;
}

.cart-bar .cart-total {
  color: var(--wm-text-1) !important;
  font-weight: 800;
}

.cart-bar .cart-count {
  color: var(--wm-text-3) !important;
}

@media (min-width: 768px) {
  .merchant-detail {
    max-width: 1080px;
    margin: 0 auto;
    padding: 0 18px 96px;
  }

  .cart-bar.liquid-glass-strong {
    left: auto !important;
    right: 26px !important;
    bottom: 24px !important;
    min-width: 320px;
    max-width: 420px;
  }
}
</style>
