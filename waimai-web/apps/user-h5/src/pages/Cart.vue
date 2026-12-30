<template>
  <div class="cart-page" :class="{ 'cart-page--list': isGroupListView }">
    <van-nav-bar :title="isGroupListView ? '购物车' : '确认订单'" left-arrow @click-left="$router.back()">
      <template #right>
        <span v-if="isGroupListView && cartGroups.length" class="nav-clear" @click="confirmClearAll">清空全部</span>
        <span v-else-if="!isGroupListView && items.length" class="nav-clear" @click="confirmClear">清空本店</span>
      </template>
    </van-nav-bar>

    <!-- 加载中 -->
    <van-loading v-if="loading" class="page-loading" vertical>加载中...</van-loading>

    <!-- 多店购物车分组列表（各店互不干扰，独立结算） -->
    <template v-else-if="isGroupListView">
      <div class="multi-shop-bar">
        <van-icon name="shop-o" size="15" />
        <span>共 {{ cartGroups.length }} 家店铺，各店购物车相互独立、分别结算</span>
      </div>

      <section class="card group-card" v-for="g in cartGroups" :key="g.merchantId">
        <div class="group-head">
          <div class="group-shop" @click="$router.push(`/merchant/${g.merchantId}`)">
            <span
              class="squircle-icon squircle-icon--shop group-logo"
              :style="g.logo ? { backgroundImage: `url(${g.logo})`, backgroundSize: 'cover', backgroundPosition: 'center' } : {}"
            >
              <van-icon v-if="!g.logo" name="shop-o" size="17" />
            </span>
            <h2 class="group-shop-name">{{ g.merchantName || '商家' }}</h2>
            <van-tag v-if="g.openStatus !== 1" type="default" round size="mini">休息中</van-tag>
            <van-icon name="arrow" size="12" class="row-arrow" />
          </div>
          <button type="button" class="group-clear-btn" @click="confirmClearGroup(g)">清空</button>
        </div>

        <div class="cart-item" v-for="it in g.items" :key="itemKey(it)">
          <div
            class="ci-thumb"
            :style="it.image ? { backgroundImage: `url(${it.image})`, backgroundSize: 'cover', backgroundPosition: 'center' } : {}"
            aria-hidden="true"
          >
            <span v-if="!it.image">{{ (it.dishName || '菜')[0] }}</span>
          </div>
          <div class="ci-main">
            <div class="ci-name" :title="it.dishName">
              <span class="ci-name-text">{{ it.dishName }}</span>
            </div>
            <div class="ci-spec" v-if="it.specText">{{ it.specText }}</div>
            <div class="ci-price">
              <span class="price">{{ money(it.price) }}</span>
              <span class="ci-unit"> × {{ Number(it.quantity || 0) }}</span>
            </div>
          </div>
          <van-stepper
            theme="round"
            button-size="22"
            :model-value="Number(it.quantity || 0)"
            :min="0"
            :max="groupItemMax(it)"
            :disabled="groupUpdatingKeys.has(itemKey(it))"
            @change="(v: any) => onGroupItemQtyChange(it, Number(v))"
          />
          <span class="ci-subtotal">¥{{ money(Number(it.price) * Number(it.quantity || 0)) }}</span>
        </div>

        <div class="group-foot">
          <div class="group-summary">
            <span class="group-count">共 {{ g.totalQty }} 件</span>
            <span class="price group-amount">{{ money(g.dishAmount) }}</span>
            <span class="group-gap" v-if="groupGapToMin(g) > 0">
              还差 ¥{{ money(groupGapToMin(g)) }} 起送
            </span>
          </div>
          <van-button
            round
            size="small"
            type="primary"
            color="var(--wm-primary)"
            :disabled="g.openStatus !== 1 || groupGapToMin(g) > 0"
            @click="enterCheckout(g.merchantId)"
          >
            {{ g.openStatus !== 1 ? '休息中' : groupGapToMin(g) > 0 ? '未达起送价' : '去结算' }}
          </van-button>
        </div>
      </section>
    </template>

    <!-- 空购物车 -->
    <van-empty
      v-else-if="!items.length"
      :description="otherGroupsCount > 0 ? '本店购物车已空' : '购物车是空的'"
    >
      <div class="empty-actions">
        <van-button
          v-if="otherGroupsCount > 0"
          round
          type="primary"
          color="var(--wm-primary)"
          @click="$router.replace('/cart')"
        >查看其余 {{ otherGroupsCount }} 家店铺</van-button>
        <van-button
          round
          :type="otherGroupsCount > 0 ? 'default' : 'primary'"
          :color="otherGroupsCount > 0 ? undefined : 'var(--wm-primary)'"
          @click="$router.back()"
        >回去逛逛</van-button>
      </div>
    </van-empty>

    <template v-else>
      <!-- 店铺 -->
      <section class="card">
        <div class="row">
          <span class="squircle-icon squircle-icon--shop">
            <van-icon name="shop-o" size="18" />
          </span>
          <div class="row-main">
            <h2 class="shop-name">{{ merchantName || '商家' }}</h2>
            <p class="shop-status" v-if="shopStatusLabel">{{ shopStatusLabel }}</p>
          </div>
        </div>
      </section>

      <!-- 收货地址 -->
      <section class="card card--tap pressable" v-if="selectedAddress" @click="showAddress = true">
        <div class="row">
          <span class="squircle-icon squircle-icon--loc">
            <van-icon name="location" size="18" />
          </span>
          <div class="row-main">
            <div class="addr-detail">{{ selectedAddress.detail }}</div>
            <div class="addr-contact">{{ selectedAddress.contact }} {{ selectedAddress.phone }}</div>
          </div>
          <van-tag v-if="!hasCoords(selectedAddress)" type="warning" round size="mini">未设位置</van-tag>
          <van-icon name="arrow" size="12" class="row-arrow" />
        </div>
      </section>
      <section class="card card--tap pressable" v-else @click="allOutOfRange ? addAddress() : openAddressPicker()">
        <div class="row">
          <span class="squircle-icon squircle-icon--loc">
            <van-icon name="location" size="18" />
          </span>
          <div class="row-main">
            <div class="addr-empty">
              {{ allOutOfRange ? '当前地址均超出配送范围，请填写新地址' : '请填写收货地址' }}
            </div>
            <div class="addr-contact" v-if="allOutOfRange">
              该商家配送范围 {{ Number(radiusKm || 5).toFixed(1) }} km，点击立即新增附近地址
            </div>
          </div>
          <van-button
            v-if="allOutOfRange"
            size="mini"
            round
            type="primary"
            color="var(--wm-primary)"
            @click.stop="addAddress"
          >填写新地址</van-button>
          <van-icon v-else name="arrow" size="12" class="row-arrow" />
        </div>
      </section>

      <!-- 无可用范围内地址 / 超出配送范围提示 -->
      <div class="range-alert" v-if="(selectedAddress && !inRange) || allOutOfRange">
        <van-icon name="warning-o" size="16" class="range-alert-ico" />
        <span class="range-alert-text">
          {{
            allOutOfRange
              ? `您的 ${outOfRangeAddresses.length} 个收货地址均超出该商家 ${Number(radiusKm || 5).toFixed(1)} km 配送范围，请新增附近地址后再下单`
              : (rangeTip || '收货地址超出商家配送范围')
          }}
        </span>
        <van-button size="mini" round plain type="danger" @click="addAddress">新增地址</van-button>
      </div>

      <!-- 商品清单 -->
      <section class="card">
        <h2 class="card-title">商品清单</h2>
        <div class="cart-item" v-for="item in items" :key="itemKey(item)">
          <div
            class="ci-thumb"
            :style="item.image ? { backgroundImage: `url(${item.image})`, backgroundSize: 'cover', backgroundPosition: 'center' } : {}"
            aria-hidden="true"
          >
            <span v-if="!item.image">{{ (item.dishName || '菜')[0] }}</span>
          </div>
          <div class="ci-main">
            <div class="ci-name" :title="item.dishName">
              <span class="ci-name-text">{{ item.dishName }}</span>
              <van-tag v-if="item.dishStatus !== undefined && item.dishStatus !== 1" type="danger" round size="mini">已下架</van-tag>
              <van-tag v-else-if="isStockShort(item)" type="warning" round size="mini">库存不足</van-tag>
            </div>
            <div class="ci-spec" v-if="item.specText">{{ item.specText }}</div>
            <div class="ci-price">
              <span class="price">{{ money(item.price) }}</span>
              <span class="ci-unit"> × {{ qtyOf(item) }}</span>
            </div>
          </div>
          <van-stepper
            theme="round"
            button-size="22"
            :model-value="qtyOf(item)"
            :min="0"
            :max="maxQty(item)"
            :disabled="item.dishStatus !== undefined && item.dishStatus !== 1"
            @change="(v: any) => onQtyChange(item, Number(v))"
          />
          <span class="ci-subtotal">¥{{ money(Number(item.price) * qtyOf(item)) }}</span>
        </div>

        <div class="fee-row">
          <div class="fee-main">
            <span class="fee-label">配送费</span>
            <span class="fee-sub" v-if="selectedAddress && distanceKm !== null">
              配送距离约 {{ Number(distanceKm).toFixed(1) }} km（配送范围 {{ Number(radiusKm).toFixed(1) }} km）
            </span>
            <span class="fee-sub" v-else-if="!selectedAddress">
              选择配送范围内的收货地址后自动计算
            </span>
          </div>
          <span v-if="!selectedAddress" class="fee-value fee-value--muted">待选地址</span>
          <span v-else-if="!inRange" class="fee-value fee-value--warn">超出配送范围</span>
          <span v-else class="fee-value">¥{{ money(deliveryFee) }}</span>
        </div>
        <div class="fee-row">
          <span class="fee-label">打包费</span>
          <span class="fee-value">¥{{ money(packageFee) }}</span>
        </div>
      </section>

      <!-- 店铺满减 & 优惠券 -->
      <section class="card">
        <div class="row row--static" v-if="fullReductionAmount > 0">
          <span class="row-label">店铺满减（{{ fullReductionLabel || '满减优惠' }}）</span>
          <span class="row-value row-value--coupon">-¥{{ money(fullReductionAmount) }}</span>
        </div>
        <div class="row row--tap" @click="showCoupons = true">
          <span class="row-label">优惠券</span>
          <span class="row-value" :class="{ 'row-value--coupon': discount > 0 }">{{ couponValueText }}</span>
          <van-icon name="arrow" size="12" class="row-arrow" />
        </div>
        <div class="row row--static" v-if="minOrderAmount > 0">
          <span class="row-label">起送价</span>
          <span class="row-value">¥{{ money(minOrderAmount) }}</span>
        </div>
        <div class="row row--static" v-if="gapToMin > 0">
          <span class="row-label">还差</span>
          <span class="row-value row-value--warn">¥{{ money(gapToMin) }} 起送</span>
        </div>
      </section>

      <!-- 备注 -->
      <section class="card card--flat">
        <van-field
          v-model="remark"
          label="备注"
          placeholder="口味、偏好等"
          maxlength="100"
          show-word-limit
          class="remark-field"
        />
      </section>

      <!-- 悬浮液态玻璃结算条 -->
      <div class="submit-bar liquid-glass-strong">
        <div class="total">
          <div>合计：<span class="price total-price">{{ money(totalAmount) }}</span></div>
          <div v-if="totalDiscount > 0" style="font-size:11px;color:#ff6034;margin-top:2px;">已优惠 ¥{{ money(totalDiscount) }}</div>
        </div>
        <van-button
          type="primary"
          color="var(--wm-primary)"
          round
          :loading="submitting"
          :disabled="!canSubmit"
          @click="submit"
        >{{ submitText }}</van-button>
      </div>
    </template>

    <!-- 地址选择（自动分组：可配送地址可选，超距地址置灰不可选） -->
    <van-popup v-model:show="showAddress" position="bottom" round :style="{ maxHeight: '75%' }">
      <div class="sheet-handle"></div>
      <div class="popup-title">选择收货地址</div>
      <div class="popup-body">
        <template v-if="inRangeAddresses.length">
          <div class="addr-group-label">可配送地址（{{ inRangeAddresses.length }}）</div>
          <van-cell
            v-for="a in inRangeAddresses"
            :key="a.id"
            clickable
            :title="a.detail"
            :label="`${a.contact} ${a.phone}${addressDistText(a)}`"
            @click="chooseAddress(a)"
          >
            <template #right-icon>
              <van-icon v-if="selectedAddress?.id === a.id" name="success" color="var(--wm-primary)" />
              <van-icon name="edit" color="var(--wm-text-3)" class="addr-edit" @click.stop="editAddress(a)" />
            </template>
          </van-cell>
        </template>

        <div v-else class="no-inrange-tip">
          <van-icon name="warning-o" size="16" />
          <span>当前没有在商家 {{ Number(radiusKm || 5).toFixed(1) }} km 配送范围内的地址，请新增附近地址</span>
        </div>

        <template v-if="outOfRangeAddresses.length">
          <div class="addr-group-label addr-group-label--disabled">
            超出配送范围 · 不可选（{{ outOfRangeAddresses.length }}）
          </div>
          <van-cell
            v-for="a in outOfRangeAddresses"
            :key="a.id"
            class="addr-cell-disabled"
            :title="a.detail"
            :label="`${a.contact} ${a.phone} · 距商家约 ${Number(addrDistanceKm(a)).toFixed(1)} km`"
            @click="showToast('该地址超出商家配送范围，无法选择')"
          >
            <template #right-icon>
              <van-tag plain type="danger" round size="mini" class="addr-oor-tag">超距不可选</van-tag>
              <van-icon name="edit" color="var(--wm-text-3)" class="addr-edit" @click.stop="editAddress(a)" />
            </template>
          </van-cell>
        </template>

        <van-empty v-if="!addresses.length" description="暂无地址，请新增" />
        <div class="popup-actions">
          <van-button round block type="primary" color="var(--wm-primary)" icon="plus" @click="addAddress">新增收货地址</van-button>
        </div>
      </div>
    </van-popup>

    <!-- 地址编辑（下单时可直接填写详细地址） -->
    <van-popup v-model:show="showEditor" position="bottom" round :style="{ height: '90%' }">
      <div class="sheet-handle"></div>
      <div class="popup-title">{{ editingAddress?.id ? '编辑收货地址' : '新增收货地址' }}</div>
      <div class="popup-body">
        <AddressEditor v-if="showEditor" :address="editingAddress" @saved="onAddressSaved" />
      </div>
    </van-popup>

    <!-- 优惠券选择 -->
    <van-popup v-model:show="showCoupons" position="bottom" round :style="{ maxHeight: '60%' }">
      <div class="sheet-handle"></div>
      <div class="popup-title">选择优惠券</div>
      <van-cell title="不使用优惠券" clickable @click="clearCoupon">
        <template #right-icon>
          <van-icon v-if="!selectedCoupon" name="success" color="var(--wm-primary)" />
        </template>
      </van-cell>
      <van-cell
        v-for="c in usableCoupons"
        :key="c.couponId"
        clickable
        :title="c.name"
        :label="couponLabel(c)"
        @click="selectCoupon(c)"
      >
        <template #right-icon>
          <van-icon v-if="selectedCoupon?.couponId === c.couponId" name="success" color="var(--wm-primary)" />
        </template>
      </van-cell>
      <van-empty v-if="!usableCoupons.length" description="暂无满足条件的优惠券">
        <van-button round plain type="primary" color="var(--wm-primary)" @click="goCouponHall">
          去领券中心看看
        </van-button>
      </van-empty>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast, showConfirmDialog } from 'vant';
import AddressEditor from '@/components/AddressEditor.vue';
import {
  apiCartList, apiCartClear, apiAddresses, apiOrderCreate, apiOrderPreview, apiReceiveCoupon, apiCartUpdate,
  type CartMerchantGroup,
} from '@/api';
import { getShopSource } from '@/utils/traffic';

/** 业务错误码（与后端 ResultCode 对应）：用来把「重复提交」「状态已变更」分流处理 */
const CODE_REPEAT_SUBMIT = 40013;
const CODE_ORDER_STATUS_CHANGED = 40010;
const CODE_OUT_OF_RANGE = 40014;

const route = useRoute();
const router = useRouter();
const cartGroups = ref<CartMerchantGroup[]>([]);
const queryMerchantId = computed(() => {
  const v = Number(route.query.merchantId);
  return Number.isFinite(v) && v > 0 ? v : null;
});
/** 从全局入口进入且存在多家店铺时展示按店分组列表；带 merchantId 或仅 1 家店时直接进确认订单 */
const isGroupListView = computed(() => !queryMerchantId.value && cartGroups.value.length > 1);
const otherGroupsCount = computed(() =>
  cartGroups.value.filter((g) => Number(g.merchantId) !== Number(merchantId.value)).length,
);
const items = ref<any[]>([]);
const addresses = ref<any[]>([]);
const selectedAddress = ref<any>(null);
const usableCoupons = ref<any[]>([]);
const selectedCoupon = ref<any>(null);
const remark = ref('');
const showAddress = ref(false);
const showEditor = ref(false);
const showCoupons = ref(false);
const editingAddress = ref<any>(null);
const submitting = ref(false);
const loading = ref(true);
const deliveryFee = ref(0);
const packageFee = ref(0);
const merchantId = ref<number | null>(null);
const merchantName = ref('');
const merchantLng = ref<number | null>(null);
const merchantLat = ref<number | null>(null);
const openStatus = ref(1);
const minOrderAmount = ref(0);
// 后端 /order/preview 返回的菜品金额。之前这里用前端 reduce 自己算，
// 口径和落库金额未必一致；现在一律以后端为准。
const dishAmount = ref(0);
/** 配送距离/商家配送范围/是否在范围内 —— 全部由后端按所选地址算出 */
const distanceKm = ref<number | null>(null);
const radiusKm = ref(0);
const inRange = ref(true);
const rangeTip = ref('');
/**
 * stepper 的目标数量。用独立的 map 而不是直接改 items，
 * 这样请求失败时把值改回去能立刻反映到 stepper 上（items 值没变就不会重渲染）。
 */
const qtyMap = ref<Record<string, number>>({});
const fullReductionAmount = ref(0);
const fullReductionLabel = ref('');
/** 用户主动点了「不使用优惠券」，之后调整数量就不要自动帮他选券了 */
const couponOptOut = ref(false);
/**
 * 下单幂等令牌：一个「下单意图」始终复用同一个 token。
 * 连点 / 弱网重试时后端靠它保证只落一笔订单；
 * 下单成功后页面会跳走，下次进来重新生成。
 */
const clientToken = ref(newToken());

function newToken() {
  const c = (globalThis as any).crypto;
  if (c?.randomUUID) return String(c.randomUUID()).replace(/-/g, '');
  return `t${Date.now().toString(36)}${Math.random().toString(36).slice(2, 12)}`;
}

const MAX_QTY = 99;

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

const discount = computed(() => {
  const c = selectedCoupon.value;
  if (!c) return 0;
  // 必须用 discountedAmount（后端按门槛/折扣率算好的真实优惠额）。
  // discountAmount 只是券面额：折扣券(type=2) 该字段为 null，
  // 用它会导致「选了 8 折券，合计一分钱没减」。
  return Number(c.discountedAmount ?? c.discountAmount ?? 0);
});

const totalAmount = computed(() => {
  const totalDiscount = Math.min(dishAmount.value, fullReductionAmount.value + discount.value);
  return Math.max(0.01, dishAmount.value + deliveryFee.value + packageFee.value - totalDiscount);
});

const gapToMin = computed(() => Math.max(0, minOrderAmount.value - dishAmount.value));

const hasOfflineItem = computed(() => items.value.some((i) => i.dishStatus !== undefined && i.dishStatus !== 1));

const shopClosed = computed(() => openStatus.value !== 1);
const hasStockShortItem = computed(() => items.value.some((it) => isStockShort(it)));
const totalDiscount = computed(() =>
  Math.min(dishAmount.value, Number(discount.value || 0) + Number(fullReductionAmount.value || 0))
);

const canSubmit = computed(() =>
  !submitting.value
  && items.value.length > 0
  && !hasOfflineItem.value
  && !hasStockShortItem.value
  && !shopClosed.value
  && gapToMin.value <= 0
  && !!selectedAddress.value
  && inRange.value
);

const submitText = computed(() => {
  if (!items.value.length) return '购物车为空';
  if (shopClosed.value) return '店铺休息中';
  if (hasOfflineItem.value) return '有商品已下架';
  if (hasStockShortItem.value) return '有商品库存不足';
  if (gapToMin.value > 0) return `差 ¥${money(gapToMin.value)} 起送`;
  if (!selectedAddress.value) return allOutOfRange.value ? '请填写新地址' : '请选择收货地址';
  if (!inRange.value) return '超出配送范围';
  return '提交订单';
});

const shopStatusLabel = computed(() => {
  const parts: string[] = [];
  if (openStatus.value !== 1) parts.push('店铺休息中，暂不能下单');
  if (minOrderAmount.value > 0) parts.push(`起送 ¥${money(minOrderAmount.value)}`);
  if (selectedAddress.value && inRange.value && deliveryFee.value > 0) {
    parts.push(`配送 ¥${money(deliveryFee.value)}`);
  } else if (radiusKm.value > 0) {
    parts.push(`配送范围 ${Number(radiusKm.value).toFixed(1)} km`);
  }
  return parts.join(' · ');
});

const couponValueText = computed(() => {
  if (discount.value > 0) return `-¥${money(discount.value)}`;
  if (usableCoupons.value.length) return `可用 ${usableCoupons.value.length} 张`;
  return '暂无可用';
});

/* ---------- 数量增减 ---------- */

function itemKey(item: any): string {
  return String(item?.cartKey || (item?.specText ? `${item.dishId}#${item.specText}` : item?.dishId));
}

function qtyOf(item: any) {
  const v = qtyMap.value[itemKey(item)];
  return v === undefined ? Number(item.quantity || 0) : v;
}

function maxQty(item: any) {
  if (item.stock === null || item.stock === undefined) return MAX_QTY;
  const stock = Number(item.stock);
  if (!Number.isFinite(stock) || stock < 0) return MAX_QTY;
  if (stock === 0) return 0;
  return Math.max(1, Math.min(stock, MAX_QTY));
}

function isStockShort(item: any) {
  if (item.stock === null || item.stock === undefined) return false;
  const stock = Number(item.stock);
  if (!Number.isFinite(stock)) return false;
  return stock <= 0 || qtyOf(item) > stock;
}

function setQty(key: string, qty: number) {
  const next = { ...qtyMap.value };
  if (qty > 0) next[key] = qty;
  else delete next[key];
  qtyMap.value = next;
}

/** 数量变化：乐观更新 → 调后端（set 语义，带 specText）→ 重拉预览；失败回滚 */
async function onQtyChange(item: any, v: number) {
  if (submitting.value) return;
  const qty = Math.max(0, Math.min(Number(v) || 0, maxQty(item)));
  const old = qtyOf(item);
  if (qty === old) return;
  const k = itemKey(item);
  setQty(k, qty);
  try {
    await apiCartUpdate(item.dishId, qty, item.specText);
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    await refreshAfterCartChange();
  } catch (e: any) {
    setQty(k, old);
    showToast(e.message || '修改数量失败');
  }
}

/** 金额/优惠券都是后端算的，改完数量必须重拉，否则合计还是旧的 */
async function refreshAfterCartChange() {
  await fetchPreview();
  if (!items.value.length) {
    selectedCoupon.value = null;
    usableCoupons.value = [];
    return;
  }
  reconcileCoupon();
}

/** 数量变了之后，选中的券可能不再满足门槛 —— 要么同步成新的券对象，要么失效清掉 */
function reconcileCoupon() {
  const c = selectedCoupon.value;
  if (c) {
    const hit = usableCoupons.value.find((x: any) => x.couponId === c.couponId);
    if (hit) {
      // 不能直接沿用旧对象：门槛变了 discountedAmount 也变了，合计会算错
      selectedCoupon.value = hit;
      return;
    }
    selectedCoupon.value = null;
  }
  if (!couponOptOut.value) autoPickCoupon();
}

/* ---------- 优惠券 ---------- */

/** 券面描述：告诉用户「这券能减多少 / 还没领」 */
function couponLabel(c: any) {
  const d = Number(c.discountedAmount ?? 0);
  const rule = Number(c.thresholdAmount) > 0
    ? `满 ${c.thresholdAmount} 减 ${d}`
    : `立减 ${d}`;
  return c.received ? rule : `${rule}（未领取，选用后自动领取）`;
}

function clearCoupon() {
  couponOptOut.value = true;
  selectedCoupon.value = null;
  showCoupons.value = false;
}

function goCouponHall() {
  showCoupons.value = false;
  router.push('/coupon-hall');
}

async function selectCoupon(c: any) {
  showCoupons.value = false;
  couponOptOut.value = false;
  if (c.received) {
    selectedCoupon.value = c;
    return;
  }
  // 未领取的券必须先领：下单接口只认 userCouponId，
  // 直接选用会导致 create() 里 loadCoupon 抛「优惠券不可用」。
  try {
    await apiReceiveCoupon(c.couponId);
    await fetchPreview();
    const hit = usableCoupons.value.find((x: any) => x.couponId === c.couponId);
    if (hit) {
      selectedCoupon.value = hit;
      showToast(`已领取，立减 ¥${money(hit.discountedAmount)}`);
    } else {
      showToast('已领取，请重新选择');
    }
  } catch (e: any) {
    showToast(e.message || '领取失败');
  }
}

/**
 * 默认自动选中优惠最大的券（列表已按 discountedAmount 降序）。
 * 若这张券还没领，顺手替用户领掉——否则「金额明明够了满减却一分没减」。
 * 领取失败就退回不使用优惠券，不挡下单。
 */
async function autoPickCoupon() {
  if (couponOptOut.value) return;
  const best = usableCoupons.value[0];
  if (!best) {
    selectedCoupon.value = null;
    return;
  }
  if (best.received) {
    selectedCoupon.value = best;
    return;
  }
  try {
    await apiReceiveCoupon(best.couponId);
    await fetchPreview(); // 重新拉一次，这次该券会带上 userCouponId
    selectedCoupon.value =
      usableCoupons.value.find((x: any) => x.couponId === best.couponId) || null;
  } catch {
    selectedCoupon.value = null;
  }
}

/* ---------- 地址（按商家配送半径过滤，超距地址不可选也不默认选） ---------- */

function hasCoords(a: any) {
  return a && a.lng != null && a.lat != null && Number(a.lng) !== 0 && Number(a.lat) !== 0;
}

function calcHaversineKm(lat1: number, lng1: number, lat2: number, lng2: number): number {
  const toRad = (d: number) => (d * Math.PI) / 180;
  const R = 6371;
  const dLat = toRad(lat2 - lat1);
  const dLng = toRad(lng2 - lng1);
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLng / 2) ** 2;
  return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

function addrDistanceKm(a: any): number | null {
  if (!hasCoords(a) || merchantLat.value == null || merchantLng.value == null) return null;
  if (Number(merchantLat.value) === 0 || Number(merchantLng.value) === 0) return null;
  return calcHaversineKm(merchantLat.value, merchantLng.value, Number(a.lat), Number(a.lng));
}

function isAddressInRange(a: any): boolean {
  const d = addrDistanceKm(a);
  if (d === null) return true; // 地址或商家缺坐标时放行，与后端 PricingService.inRange 一致
  const r = radiusKm.value > 0 ? radiusKm.value : 5.0;
  return d <= r + 1e-6;
}

const inRangeAddresses = computed(() =>
  addresses.value
    .filter((a) => isAddressInRange(a))
    .sort((a, b) => {
      if ((b.isDefault === 1 ? 1 : 0) !== (a.isDefault === 1 ? 1 : 0)) {
        return (b.isDefault === 1 ? 1 : 0) - (a.isDefault === 1 ? 1 : 0);
      }
      const da = addrDistanceKm(a) ?? 9999;
      const db = addrDistanceKm(b) ?? 9999;
      return da - db;
    }),
);

const outOfRangeAddresses = computed(() =>
  addresses.value.filter((a) => !isAddressInRange(a)),
);

const allOutOfRange = computed(() =>
  addresses.value.length > 0 && inRangeAddresses.value.length === 0,
);

function addressDistText(a: any) {
  const d = addrDistanceKm(a);
  return d === null ? '' : ` · 约 ${d.toFixed(1)} km`;
}

/** 自动选中配送范围内的最优地址（优先默认地址，其次最近备用地址；都不在范围则置空并引导填新地址） */
function pickBestInRangeAddress(preferredId?: number): boolean {
  const prevId = selectedAddress.value?.id;
  if (preferredId) {
    const pref = inRangeAddresses.value.find((a) => a.id === preferredId);
    if (pref) {
      selectedAddress.value = pref;
      return selectedAddress.value?.id !== prevId;
    }
  }
  if (selectedAddress.value) {
    const stillValid = inRangeAddresses.value.find((a) => a.id === selectedAddress.value.id);
    if (stillValid) {
      selectedAddress.value = stillValid;
      return false;
    }
  }
  selectedAddress.value = inRangeAddresses.value[0] || null;
  return selectedAddress.value?.id !== prevId;
}

function openAddressPicker() {
  showAddress.value = true;
}

function chooseAddress(a: any) {
  if (!isAddressInRange(a)) {
    showToast('该地址超出商家配送范围，无法选择');
    return;
  }
  selectedAddress.value = a;
  showAddress.value = false;
  // 配送费随收货地址变化（按距离计费），换地址必须重新预览
  fetchPreview().catch(() => {});
}

function addAddress() {
  editingAddress.value = null;
  showAddress.value = false;
  showEditor.value = true;
}

function editAddress(a: any) {
  editingAddress.value = a;
  showAddress.value = false;
  showEditor.value = true;
}

async function onAddressSaved(id: number) {
  showEditor.value = false;
  await loadAddresses();
  const saved = addresses.value.find((a) => a.id === id);
  if (saved && !isAddressInRange(saved)) {
    showToast(`该地址距商家约 ${Number(addrDistanceKm(saved)).toFixed(1)} km，超出配送范围，请重新选择附近位置`);
    pickBestInRangeAddress();
    showAddress.value = true;
    return;
  }
  pickBestInRangeAddress(id);
  await fetchPreview().catch(() => {});
}

/* ---------- 下单 ---------- */

async function submit() {
  if (!items.value.length) {
    showToast('购物车是空的');
    return;
  }
  if (shopClosed.value) {
    showToast('店铺休息中，暂不能下单');
    return;
  }
  if (hasOfflineItem.value) {
    showToast('有商品已下架，请先移除');
    return;
  }
  if (gapToMin.value > 0) {
    showToast(`还差 ¥${money(gapToMin.value)} 起送`);
    return;
  }
  if (!selectedAddress.value) {
    showToast('请填写收货地址');
    showAddress.value = true;
    return;
  }
  if (!inRange.value) {
    showToast(rangeTip.value || '收货地址超出商家配送范围，请更换地址');
    return;
  }
  if (!selectedAddress.value.detail || !String(selectedAddress.value.detail).trim()) {
    showToast('请填写详细地址（方便骑手送达）');
    return;
  }
  submitting.value = true;
  try {
    // 兜底：万一选中的券还没领（例如自动领取那一步失败了），这里再补一次，
    // 否则后端 loadCoupon 找不到 userCouponId 会直接抛「优惠券不可用」。
    let couponId = selectedCoupon.value?.userCouponId;
    if (selectedCoupon.value && !selectedCoupon.value.received) {
      try {
        await apiReceiveCoupon(selectedCoupon.value.couponId);
        await fetchPreview();
        couponId = usableCoupons.value
          .find((x: any) => x.couponId === selectedCoupon.value.couponId)?.userCouponId;
      } catch {
        couponId = undefined; // 领不到就按不使用优惠券下单
      }
    }
    const order: any = await apiOrderCreate({
      merchantId: merchantId.value,
      addressId: selectedAddress.value.id,
      userCouponId: couponId,
      remark: remark.value,
      clientToken: clientToken.value,
      source: merchantId.value ? getShopSource(merchantId.value) : 'DIRECT',
    });
    const orderId = order?.id ?? order?.orderId;
    if (!orderId) {
      // 别让用户跳到一个 /pay/undefined 的死页面
      showToast('下单成功，请到订单列表查看');
      router.replace('/orders');
      return;
    }
    // idempotent=true 说明这一单其实之前已经提交过（连点/弱网重试命中幂等），
    // 不重复提示「下单成功」，直接带去支付页。
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    showToast(order?.idempotent ? '该订单已提交，正在跳转' : '下单成功');
    router.replace(`/pay/${orderId}`);
  } catch (e: any) {
    if (e?.code === CODE_REPEAT_SUBMIT) {
      // 并发的另一笔请求刚刚落库：订单已经是存在的，别让用户再点一次
      showToast(e.message || '订单已提交');
      if (navTimer !== null) clearTimeout(navTimer);
      navTimer = window.setTimeout(() => {
        navTimer = null;
        router.replace('/orders');
      }, 800);
      return;
    }
    showToast(e.message || '下单失败');
    if (e?.code === CODE_OUT_OF_RANGE) {
      // 服务端判定超范围（例如地址改了但前端还没刷新）：同步一次真实状态
      fetchPreview().catch(() => {});
      return;
    }
    if (e?.code === CODE_ORDER_STATUS_CHANGED) {
      router.replace('/orders');
      return;
    }
    // 下单失败多半是库存被抢完了，刷新一下让用户看到最新数量/总价
    try { await refreshAfterCartChange(); } catch {}
  } finally {
    submitting.value = false;
  }
}

/* ---------- 多店分组操作 ---------- */

function groupGapToMin(g: CartMerchantGroup) {
  return Math.max(0, Number(g.minOrderAmount || 0) - Number(g.dishAmount || 0));
}

function enterCheckout(mId: number) {
  router.push({ path: '/cart', query: { merchantId: String(mId) } });
}

const groupUpdatingKeys = ref<Set<string>>(new Set());

function groupItemMax(it: any): number {
  const stock = Number(it?.stock);
  if (Number.isFinite(stock) && stock > 0) {
    return Math.min(MAX_QTY, Math.max(stock, Number(it?.quantity || 0)));
  }
  return MAX_QTY;
}

async function onGroupItemQtyChange(it: any, v: number) {
  const key = itemKey(it);
  if (groupUpdatingKeys.value.has(key)) return;
  const maxAllowed = groupItemMax(it);
  const qty = Math.max(0, Math.min(Number(v) || 0, maxAllowed));
  if (qty === Number(it.quantity || 0)) return;
  const nextSet = new Set(groupUpdatingKeys.value);
  nextSet.add(key);
  groupUpdatingKeys.value = nextSet;
  try {
    await apiCartUpdate(Number(it.dishId), qty, (it as any).specText);
    if (unmounted) return;
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    const all: any = await apiCartList();
    if (unmounted) return;
    cartGroups.value = all?.groups || [];
    // 若删减后只剩 0 或 1 家店，重新走 load() 确保结算页预览和地址状态完整初始化
    if (cartGroups.value.length <= 1) {
      await load();
    }
  } catch (e: any) {
    if (!unmounted) showToast(e?.message || '修改数量失败');
  } finally {
    const doneSet = new Set(groupUpdatingKeys.value);
    doneSet.delete(key);
    groupUpdatingKeys.value = doneSet;
  }
}

async function confirmClearGroup(g: CartMerchantGroup) {
  try {
    await showConfirmDialog({
      title: '清空本店购物车',
      message: `确定要清空「${g.merchantName || '该商家'}」的 ${g.totalQty} 件商品吗？其他店铺不受影响。`,
      confirmButtonText: '清空',
      confirmButtonColor: 'var(--wm-danger)',
    });
  } catch {
    return;
  }
  try {
    await apiCartClear(g.merchantId);
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    showToast(`已清空「${g.merchantName || '该商家'}」`);
    await load();
  } catch (e: any) {
    showToast(e?.message || '清空失败');
  }
}

async function confirmClearAll() {
  try {
    await showConfirmDialog({
      title: '清空全部购物车',
      message: `确定要清空全部 ${cartGroups.value.length} 家店铺的购物车吗？`,
      confirmButtonText: '全部清空',
      confirmButtonColor: 'var(--wm-danger)',
    });
  } catch {
    return;
  }
  try {
    await apiCartClear();
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    cartGroups.value = [];
    items.value = [];
    qtyMap.value = {};
    usableCoupons.value = [];
    selectedCoupon.value = null;
    couponOptOut.value = false;
    dishAmount.value = 0;
    showToast('已清空全部购物车');
  } catch (e: any) {
    showToast(e?.message || '清空失败');
  }
}

/* ---------- 清空本店购物车 ---------- */

async function confirmClear() {
  try {
    await showConfirmDialog({
      title: '清空本店购物车',
      message: `确定要清空「${merchantName.value || '当前商家'}」的购物车吗？其他店铺的商品不会受影响。`,
      confirmButtonText: '清空',
      confirmButtonColor: 'var(--wm-danger)',
    });
  } catch {
    return; // 用户点了取消
  }
  try {
    await apiCartClear(merchantId.value ?? undefined);
    window.dispatchEvent(new CustomEvent('waimai:cart-updated'));
    cartGroups.value = cartGroups.value.filter((g) => Number(g.merchantId) !== Number(merchantId.value));
    items.value = [];
    qtyMap.value = {};
    usableCoupons.value = [];
    selectedCoupon.value = null;
    couponOptOut.value = false;
    dishAmount.value = 0;
    showToast('已清空本店购物车');
  } catch (e: any) {
    showToast(e.message || '清空失败');
  }
}

/* ---------- 加载 ---------- */

async function loadAddresses() {
  try {
    const list: any = await apiAddresses();
    addresses.value = list?.records || list || [];
  } catch {}
}

/** 金额、动态配送费与可用券全部以后端 /order/preview 为准，避免前端自己算导致显示与实付不一致 */
async function fetchPreview() {
  const data: any = await apiOrderPreview(merchantId.value as number, selectedAddress.value?.id);
  items.value = data.items || [];
  merchantName.value = data.merchantName || merchantName.value;
  if (data.merchantLng !== undefined && data.merchantLng !== null) merchantLng.value = Number(data.merchantLng);
  if (data.merchantLat !== undefined && data.merchantLat !== null) merchantLat.value = Number(data.merchantLat);
  if (data.openStatus !== undefined) openStatus.value = Number(data.openStatus);
  dishAmount.value = Number(data.dishAmount || 0);
  deliveryFee.value = Number(data.deliveryFee || 0);
  packageFee.value = Number(data.packageFee || 0);
  fullReductionAmount.value = Number(data.fullReductionAmount || 0);
  fullReductionLabel.value = String(data.fullReductionLabel || '');
  minOrderAmount.value = Number(data.minOrderAmount || 0);
  // 距离与范围校验结果
  distanceKm.value = data.distanceKm === undefined || data.distanceKm === null ? null : Number(data.distanceKm);
  radiusKm.value = Number(data.deliveryRadiusKm || 0);
  inRange.value = data.inRange !== false;
  rangeTip.value = data.rangeTip || '';
  usableCoupons.value = data.couponOptions || [];
  // qtyMap 与后端对齐，按 cartKey 区分同一菜品的不同规格
  const next: Record<string, number> = {};
  for (const it of items.value) next[itemKey(it)] = Number(it.quantity || 0);
  qtyMap.value = next;
}

let loadSeq = 0;
let unmounted = false;

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  // 切换店铺/视图时重置结算状态与坐标/费用快照，避免上一家店的地址/范围/优惠券串台
  items.value = [];
  qtyMap.value = {};
  usableCoupons.value = [];
  selectedCoupon.value = null;
  couponOptOut.value = false;
  selectedAddress.value = null;
  merchantLng.value = null;
  merchantLat.value = null;
  distanceKm.value = null;
  radiusKm.value = 0;
  inRange.value = true;
  rangeTip.value = '';
  deliveryFee.value = 0;
  packageFee.value = 0;
  fullReductionAmount.value = 0;
  fullReductionLabel.value = '';
  minOrderAmount.value = 0;
  remark.value = '';
  dishAmount.value = 0;
  clientToken.value = newToken();
  try {
    const [, allCart]: any[] = await Promise.all([loadAddresses(), apiCartList()]);
    if (unmounted || seq !== loadSeq) return;
    const groups: CartMerchantGroup[] = allCart?.groups || [];
    cartGroups.value = groups;

    // 决定目标结算店铺：有 query.merchantId 则锁定该店；否则若只有 1 家店直接进结算；多家店留在分组列表
    let targetGroup: CartMerchantGroup | undefined;
    if (queryMerchantId.value) {
      merchantId.value = queryMerchantId.value;
      targetGroup = groups.find((g) => Number(g.merchantId) === queryMerchantId.value);
    } else if (groups.length === 1) {
      targetGroup = groups[0];
      merchantId.value = Number(targetGroup.merchantId);
    } else {
      merchantId.value = null;
      return;
    }

    if (!targetGroup || !targetGroup.items?.length) {
      items.value = [];
      return;
    }

    items.value = targetGroup.items;
    merchantName.value = targetGroup.merchantName || '';
    if (targetGroup.openStatus !== undefined) openStatus.value = Number(targetGroup.openStatus);

    // 第 1 次拉取拿到商家坐标与配送半径，再严格筛选范围内地址（绝不默认选中超距地址）
    await fetchPreview();
    if (unmounted || seq !== loadSeq) return;
    const changed = pickBestInRangeAddress();
    if (changed || (!selectedAddress.value && !inRange.value)) {
      if (selectedAddress.value) {
        await fetchPreview();
        if (unmounted || seq !== loadSeq) return;
      } else {
        deliveryFee.value = 0;
        distanceKm.value = null;
        inRange.value = false;
      }
    }
    await autoPickCoupon();
  } catch (e: any) {
    if (!unmounted && seq === loadSeq) {
      showToast(e.message || '加载购物车失败');
    }
  } finally {
    if (!unmounted && seq === loadSeq) {
      loading.value = false;
    }
  }
}

let navTimer: number | null = null;

watch(queryMerchantId, () => {
  load();
});

onMounted(load);
onUnmounted(() => {
  unmounted = true;
  if (navTimer !== null) {
    clearTimeout(navTimer);
    navTimer = null;
  }
});
</script>

<style scoped>
/* 页面外层：底部按「固定提交栏高度 + 安全区」留白，避免内容被遮挡 */
.cart-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: calc(var(--wm-tap-min) + var(--wm-space-8) + var(--wm-space-3) + env(safe-area-inset-bottom));
}

.page-loading {
  padding: var(--wm-space-8) 0;
}

.nav-clear {
  display: inline-flex;
  align-items: center;
  min-height: var(--wm-tap-min);
  color: var(--wm-text-3);
  font-size: var(--wm-font-md);
  cursor: pointer;
}

/* ---------------- Apple Inset Grouped 卡片与行 ---------------- */
.card {
  margin: 10px 12px;
  padding: 14px 16px;
  background: var(--wm-bg-card);
  border-radius: 18px;
  border: 0.5px solid var(--wm-hairline);
  box-shadow: var(--wm-shadow-1);
}

.card--tap {
  cursor: pointer;
}

.card--tap:active {
  box-shadow: var(--wm-shadow-2);
}

.range-alert {
  margin: 0 12px 10px;
  padding: 10px 12px;
  border-radius: 14px;
  background: var(--wm-primary-50);
  border: 0.5px solid var(--wm-primary-200);
  display: flex;
  align-items: center;
  gap: 8px;
}

.range-alert-ico {
  color: var(--wm-primary);
  flex-shrink: 0;
}

.range-alert-text {
  flex: 1;
  font-size: 12.5px;
  line-height: 1.45;
  color: var(--wm-text-1);
}

.fee-value--muted {
  color: var(--wm-text-3);
  font-weight: 500;
}

.fee-value--warn {
  color: var(--wm-danger);
  font-weight: 600;
}

.addr-group-label {
  padding: 10px 16px 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--wm-text-2);
  background: var(--wm-bg-page);
}

.addr-group-label--disabled {
  color: var(--wm-text-3);
}

.addr-cell-disabled {
  opacity: 0.56;
  background: var(--wm-bg-fill);
}

.addr-oor-tag {
  margin-right: 6px;
}

.no-inrange-tip {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 10px 16px;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--wm-primary-50);
  color: var(--wm-primary-dark);
  font-size: 12.5px;
  line-height: 1.45;
}

.squircle-icon {
  flex: 0 0 36px;
  width: 36px;
  height: 36px;
  border-radius: 11px;
  display: grid;
  place-items: center;
}

.squircle-icon--shop {
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
}

.squircle-icon--loc {
  background: var(--wm-primary-50);
  color: var(--wm-primary);
}

/* 备注卡片：内边距交给 van-field 自己，避免双层留白 */
.card--flat {
  padding: 4px 0;
}

.card-title {
  margin-bottom: 6px;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: -0.015em;
  line-height: var(--wm-leading-tight);
  color: var(--wm-text-1);
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--wm-space-2);
  min-height: var(--wm-tap-min);
}

.row--tap {
  cursor: pointer;
}

.row--tap:active {
  background: var(--wm-primary-50);
  border-radius: var(--wm-radius-sm);
}

.row--static {
  border-top: 1px solid var(--wm-border);
}

.row-main {
  flex: 1;
  min-width: 0;
}

.row-icon {
  flex-shrink: 0;
  color: var(--wm-primary);
}

.row-arrow {
  flex-shrink: 0;
  color: var(--wm-text-4);
}

.row-label {
  flex: 1;
  min-width: 0;
  font-size: var(--wm-font-md);
  color: var(--wm-text-2);
}

.row-value {
  flex-shrink: 0;
  font-size: var(--wm-font-md);
  color: var(--wm-text-3);
  font-variant-numeric: tabular-nums;
}

.row-value--coupon,
.row-value--warn {
  color: var(--wm-primary);
  font-weight: 600;
}

/* ---------------- 店铺 / 地址 ---------------- */
.shop-name {
  font-size: var(--wm-font-lg);
  font-weight: 600;
  line-height: var(--wm-leading-tight);
  color: var(--wm-text-1);
}

.shop-status {
  margin-top: var(--wm-space-1);
  font-size: var(--wm-font-sm);
  color: var(--wm-text-3);
}

.addr-detail {
  font-size: var(--wm-font-md);
  font-weight: 600;
  line-height: var(--wm-leading-normal);
  color: var(--wm-text-1);
}

.addr-contact {
  margin-top: var(--wm-space-1);
  font-size: var(--wm-font-sm);
  color: var(--wm-text-3);
}

.addr-empty {
  font-size: var(--wm-font-md);
  color: var(--wm-text-3);
}

/* 超出配送范围提示（背景/文字均取自 token） */
.range-notice {
  margin: var(--wm-space-3);
  border-radius: var(--wm-radius-md);
}

/* ---------------- 商品清单 ---------------- */
.cart-item {
  display: flex;
  align-items: center;
  gap: var(--wm-space-2);
  min-height: var(--wm-tap-min);
  padding: var(--wm-space-3) 0;
  font-size: var(--wm-font-md);
}

.cart-item + .cart-item {
  border-top: 0.5px solid var(--wm-hairline);
}

.ci-thumb {
  flex: 0 0 46px;
  width: 46px;
  height: 46px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-size: 16px;
  font-weight: 700;
  border: 0.5px solid var(--wm-hairline);
  overflow: hidden;
}

.ci-main {
  flex: 1;
  min-width: 0;
  padding-right: 4px;
}

.ci-name {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  color: var(--wm-text-1);
}

.ci-name-text {
  display: block;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
}

.ci-spec {
  margin-top: 3px;
  font-size: 11px;
  line-height: 1.35;
  color: var(--wm-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ci-price {
  display: flex;
  align-items: center;
  gap: var(--wm-space-1);
  margin-top: var(--wm-space-1);
  font-size: var(--wm-font-sm);
}

.ci-unit {
  color: var(--wm-text-3);
}

.ci-subtotal {
  flex-shrink: 0;
  min-width: calc(var(--wm-space-8) + var(--wm-space-6));
  text-align: right;
  color: var(--wm-text-1);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.fee-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--wm-space-3);
  min-height: var(--wm-tap-min);
  padding-top: var(--wm-space-3);
  border-top: 0.5px solid var(--wm-hairline);
}

.fee-main {
  display: flex;
  flex-direction: column;
  gap: var(--wm-space-1);
  min-width: 0;
}

.fee-label {
  font-size: var(--wm-font-md);
  color: var(--wm-text-2);
}

.fee-sub {
  font-size: var(--wm-font-xs);
  line-height: var(--wm-leading-normal);
  color: var(--wm-text-4);
}

.fee-value {
  flex-shrink: 0;
  font-size: var(--wm-font-md);
  color: var(--wm-text-2);
  font-variant-numeric: tabular-nums;
}

/* ---------------- 备注 ---------------- */
.remark-field {
  padding: var(--wm-space-3) var(--wm-space-4);
  background: transparent;
}

/* ---------------- Apple 毛玻璃底部提交栏 ---------------- */
.submit-bar {
  position: fixed;
  bottom: 0;
  left: 0;
  right: 0;
  z-index: 20;
  max-width: 1120px;
  margin: 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--wm-space-3);
  padding: 10px 16px;
  padding-bottom: calc(10px + env(safe-area-inset-bottom));
  background: var(--wm-material-bg);
  backdrop-filter: var(--wm-material-blur);
  -webkit-backdrop-filter: var(--wm-material-blur);
  border-top: 0.5px solid var(--wm-border);
}

.total {
  flex: 1;
  min-width: 0;
  font-size: 14px;
  color: var(--wm-text-2);
}

.total-price {
  font-size: 21px;
}

/* ---------------- Apple Sheet 弹层 ---------------- */
.sheet-handle {
  width: 36px;
  height: 5px;
  border-radius: 999px;
  background: rgba(60, 60, 67, 0.22);
  margin: 8px auto 2px;
}

.popup-title {
  padding: 10px 16px 12px;
  text-align: center;
  font-size: 16px;
  font-weight: 600;
  line-height: var(--wm-leading-tight);
  color: var(--wm-text-1);
  border-bottom: 0.5px solid var(--wm-hairline);
}

.popup-body {
  max-height: 70vh;
  overflow-y: auto;
  padding-bottom: var(--wm-space-6);
}

/* 弹层内的可点行同样保证 44px 触控高度 */
.popup-body :deep(.van-cell) {
  align-items: center;
  min-height: var(--wm-tap-min);
  padding: var(--wm-space-3) var(--wm-space-4);
}

.popup-actions {
  margin: var(--wm-space-4);
}

.cart-page--list {
  padding-bottom: calc(28px + env(safe-area-inset-bottom));
}

.multi-shop-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 10px 12px 4px;
  padding: 9px 14px;
  border-radius: 12px;
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
  font-size: 12.5px;
}

.group-card {
  padding-bottom: 12px;
}

.group-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 10px;
  border-bottom: 0.5px solid var(--wm-hairline);
}

.group-shop {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1;
  min-width: 0;
  cursor: pointer;
}

.group-logo {
  flex: 0 0 30px;
  width: 30px;
  height: 30px;
  border-radius: 8px;
}

.group-shop-name {
  margin: 0;
  font-size: 15.5px;
  font-weight: 700;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.group-clear-btn {
  flex-shrink: 0;
  border: none;
  background: transparent;
  padding: 4px 8px;
  font-size: 12.5px;
  color: var(--wm-text-3);
  cursor: pointer;
}

.group-clear-btn:active {
  color: var(--wm-danger);
}

.group-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-top: 10px;
  border-top: 0.5px solid var(--wm-hairline);
}

.group-summary {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 6px;
  min-width: 0;
}

.group-count {
  font-size: 12px;
  color: var(--wm-text-3);
}

.group-amount {
  font-size: 17px;
  font-weight: 700;
}

.group-gap {
  font-size: 11.5px;
  color: var(--wm-warning);
}

.empty-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 10px;
}

.addr-edit {
  margin-left: var(--wm-space-3);
}

/* ==================== Apple Liquid Glass 升级覆写 ==================== */
.card,
.group-card {
  border-radius: var(--wm-radius-lg) !important;
  border: 1px solid var(--wm-border) !important;
  background: var(--wm-bg-card) !important;
}

.submit-bar.liquid-glass-strong {
  left: 14px !important;
  right: 14px !important;
  bottom: calc(12px + env(safe-area-inset-bottom)) !important;
  border-radius: 999px !important;
  padding: 10px 12px 10px 18px !important;
  background: var(--wm-glass-bg-strong) !important;
  border: var(--wm-glass-border) !important;
  box-shadow: var(--wm-glass-highlight), var(--wm-glass-shadow) !important;
}

@media (min-width: 768px) {
  .cart-page {
    max-width: 880px;
    margin: 0 auto;
    padding-bottom: 108px;
  }

  .submit-bar.liquid-glass-strong {
    left: 50% !important;
    right: auto !important;
    transform: translateX(-50%);
    width: min(840px, calc(100vw - 48px));
  }
}
</style>

<style>
/* 暗色模式：空购物车描述文字与操作按钮高对比度适配（非 scoped 确保穿透 Vant 子节点） */
html[data-theme="dark"] .cart-page .van-empty__description {
  color: #d4d4d8 !important;
}

html[data-theme="dark"] .cart-page .empty-actions .van-button--primary {
  color: #ffffff !important;
}

html[data-theme="dark"] .cart-page .empty-actions .van-button--default {
  background: rgba(255, 255, 255, 0.14) !important;
  border-color: rgba(255, 255, 255, 0.26) !important;
  color: #f5f5f7 !important;
}
</style>
