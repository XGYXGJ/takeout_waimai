<template>
  <div class="ai-card">
    <div class="ai-card-head" v-if="card.title || card.subtitle">
      <div class="ai-card-titles">
        <h4 class="ai-card-title">{{ card.title || '服务卡片' }}</h4>
        <p class="ai-card-sub" v-if="card.subtitle">{{ card.subtitle }}</p>
      </div>
      <span class="ai-card-tag">{{ typeLabel }}</span>
    </div>

    <!-- 1. 订单详情卡片 -->
    <div v-if="card.cardType === 'order_detail'" class="ai-card-body">
      <div class="kv-row" v-if="d.merchantName">
        <span class="kv-k">商家</span>
        <span class="kv-v">{{ d.merchantName }}</span>
      </div>
      <div class="kv-row" v-if="d.statusText">
        <span class="kv-k">状态</span>
        <span class="kv-v kv-primary">{{ d.statusText }}</span>
      </div>
      <div class="item-list" v-if="Array.isArray(d.items) && d.items.length">
        <div class="item-row" v-for="(it, idx) in d.items" :key="idx">
          <span class="item-name">{{ it.name || it.dishName }} × {{ it.quantity }}</span>
          <span class="item-price">¥{{ money(it.price) }}</span>
        </div>
      </div>
      <div class="kv-row" v-if="d.payAmount != null">
        <span class="kv-k">实付金额</span>
        <span class="kv-v kv-price">¥{{ money(d.payAmount) }}</span>
      </div>
      <div class="kv-row" v-if="addressText">
        <span class="kv-k">收货地址</span>
        <span class="kv-v">{{ addressText }}</span>
      </div>
      <div class="kv-row" v-if="d.rider && d.rider.realName">
        <span class="kv-k">配送骑手</span>
        <span class="kv-v">{{ d.rider.realName }} {{ d.rider.phone || '' }}</span>
      </div>
    </div>

    <!-- 2. 订单列表卡片 -->
    <div v-else-if="card.cardType === 'order_list'" class="ai-card-body list-body">
      <div
        class="mini-row clickable"
        v-for="o in (d.orders || [])"
        :key="o.id"
        @click="openUrl(`/orders/${o.id}`)"
      >
        <div class="mini-main">
          <div class="mini-title">{{ o.merchantName || `订单 #${o.id}` }}</div>
          <div class="mini-sub">{{ o.statusText || o.status }} · {{ o.orderNo }}</div>
        </div>
        <div class="mini-right">¥{{ money(o.payAmount) }}</div>
      </div>
      <div v-if="!d.orders?.length" class="empty-tip">暂无符合条件的订单</div>
    </div>

    <!-- 3. 附近商户列表卡片 -->
    <div v-else-if="card.cardType === 'merchant_list'" class="ai-card-body list-body">
      <div
        class="mini-row clickable"
        v-for="m in (d.merchants || []).slice(0, 6)"
        :key="m.id"
        @click="openUrl(`/merchant/${m.id}`)"
      >
        <div class="mini-main">
          <div class="mini-title">{{ m.name || m.shopName }}</div>
          <div class="mini-sub">
            ★ {{ m.rating || 4.5 }} · 月售 {{ m.monthlySales || 0 }}
            <template v-if="m.distanceKm != null"> · {{ m.distanceKm }}km</template>
          </div>
        </div>
        <div class="mini-right">
          <span class="fee-text">配送 ¥{{ money(m.deliveryFee) }}</span>
          <van-icon name="arrow" size="12" />
        </div>
      </div>
      <div v-if="!d.merchants?.length" class="empty-tip">附近暂无匹配商家</div>
    </div>

    <!-- 4. 商户菜单卡片 -->
    <div v-else-if="card.cardType === 'dish_list'" class="ai-card-body list-body">
      <div
        class="mini-row"
        style="cursor:pointer;"
        v-for="dish in (d.dishes || []).slice(0, 8)"
        :key="dish.id"
        @click="openDish(dish)"
      >
        <div class="mini-main">
          <div class="mini-title">{{ dish.name }}</div>
          <div class="mini-sub">{{ dish.categoryName || '热销菜品' }} · 月售 {{ dish.monthlySales || 0 }}</div>
        </div>
        <div class="mini-right kv-price">¥{{ money(dish.price) }} ›</div>
      </div>
      <div v-if="!d.dishes?.length" class="empty-tip">该商家暂未上架菜品</div>
    </div>

    <!-- 5. 骑手实时追踪卡片 -->
    <div v-else-if="card.cardType === 'rider_track_map'" class="ai-card-body">
      <div class="kv-row" v-if="d.orderNo">
        <span class="kv-k">订单号</span>
        <span class="kv-v">{{ d.orderNo }}</span>
      </div>
      <div class="kv-row">
        <span class="kv-k">配送状态</span>
        <span class="kv-v kv-primary">{{ d.riderAssigned ? '骑手已接单' : '等待骑手接单' }}</span>
      </div>
      <div class="kv-row" v-if="d.riderName">
        <span class="kv-k">骑手</span>
        <span class="kv-v">{{ d.riderName }} {{ d.riderPhone || '' }}</span>
      </div>
      <div class="kv-row" v-if="d.riderLocation && d.riderLocation.lng != null">
        <span class="kv-k">最新坐标</span>
        <span class="kv-v">{{ Number(d.riderLocation.lng).toFixed(4) }}, {{ Number(d.riderLocation.lat).toFixed(4) }}</span>
      </div>
    </div>

    <!-- 6. 支付详情 / 重新支付卡片 -->
    <div v-else-if="card.cardType === 'payment_detail' || card.cardType === 'payment_qr_code'" class="ai-card-body">
      <div class="kv-row" v-if="d.tradeNo">
        <span class="kv-k">交易号</span>
        <span class="kv-v">{{ d.tradeNo }}</span>
      </div>
      <div class="kv-row" v-if="d.amount != null">
        <span class="kv-k">金额</span>
        <span class="kv-v kv-price">¥{{ money(d.amount) }}</span>
      </div>
      <div class="kv-row" v-if="d.statusText || d.status">
        <span class="kv-k">状态</span>
        <span class="kv-v kv-primary">{{ d.statusText || d.status }}</span>
      </div>
      <div class="kv-row" v-if="d.failReason">
        <span class="kv-k">原因</span>
        <span class="kv-v">{{ d.failReason }}</span>
      </div>
    </div>

    <!-- 7. 退款表单卡片（交互提交） -->
    <div v-else-if="card.cardType === 'refund_form'" class="ai-card-body">
      <p class="form-tip">请选择退款原因（订单 #{{ d.orderId }}）：</p>
      <div class="reason-chips">
        <button
          v-for="r in (d.refundReasons || ['商品质量问题', '送错商品', '配送超时', '不想要了', '其他原因'])"
          :key="r"
          type="button"
          class="reason-chip"
          :class="{ active: refundReason === r }"
          @click="refundReason = r"
        >{{ r }}</button>
      </div>
      <van-button
        size="small"
        type="danger"
        block
        round
        :disabled="!refundReason || submitting || formSubmitted"
        :loading="submitting"
        @click="submitRefund"
      >{{ formSubmitted ? '已提交申请' : '确认提交退款' }}</van-button>
    </div>

    <!-- 8. 退款完成卡片 -->
    <div v-else-if="card.cardType === 'refund_detail'" class="ai-card-body">
      <div class="kv-row" v-if="d.orderNo">
        <span class="kv-k">订单号</span>
        <span class="kv-v">{{ d.orderNo }}</span>
      </div>
      <div class="kv-row" v-if="d.refundAmount != null">
        <span class="kv-k">退款金额</span>
        <span class="kv-v kv-price">¥{{ money(d.refundAmount) }}</span>
      </div>
      <div class="kv-row" v-if="d.reason">
        <span class="kv-k">原因</span>
        <span class="kv-v">{{ d.reason }}</span>
      </div>
    </div>

    <!-- 9. 地址列表卡片 -->
    <div v-else-if="card.cardType === 'address_list'" class="ai-card-body list-body">
      <div class="mini-row" v-for="a in (d.addresses || [])" :key="a.id">
        <div class="mini-main">
          <div class="mini-title">
            {{ a.contactName }} {{ a.phone }}
            <span v-if="a.isDefault" class="default-badge">默认</span>
          </div>
          <div class="mini-sub">{{ a.address }}</div>
        </div>
      </div>
      <div v-if="!d.addresses?.length" class="empty-tip">暂无收货地址</div>
    </div>

    <!-- 10. 地址编辑表单卡片 -->
    <div v-else-if="card.cardType === 'address_form'" class="ai-card-body">
      <van-field v-model="addrForm.contact" label="收货人" placeholder="请输入收货人姓名" />
      <van-field v-model="addrForm.phone" label="手机号" placeholder="请输入11位手机号" />
      <van-field v-model="addrForm.detail" label="详细地址" placeholder="请输入详细地址" />
      <van-button
        size="small"
        type="primary"
        color="var(--wm-primary)"
        block
        round
        class="form-submit"
        :loading="submitting"
        @click="submitAddress"
      >保存修改</van-button>
    </div>

    <!-- 底部操作按钮区 -->
    <div class="ai-card-actions" v-if="card.actions && card.actions.length">
      <van-button
        v-for="(act, idx) in card.actions"
        :key="idx"
        size="small"
        round
        :type="act.style === 'danger' ? 'danger' : act.style === 'primary' ? 'primary' : 'default'"
        :color="act.style === 'primary' ? 'var(--wm-primary)' : undefined"
        :plain="act.style !== 'primary' && act.style !== 'danger'"
        @click="handleAction(act)"
      >{{ act.label }}</van-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showConfirmDialog, showToast } from 'vant';
import type { AiCardAction, AiCardData } from '@/api';

const props = defineProps<{
  card: AiCardData;
}>();

const emit = defineEmits<{
  (e: 'tool-action', payload: {
    toolName: string;
    args: Record<string, any>;
    confirmed: boolean;
    onDone?: (ok: boolean) => void;
  }): void;
}>();

const router = useRouter();
const d = computed(() => props.card.data || {});
const submitting = ref(false);
const formSubmitted = ref(false);
const refundReason = ref('');
const addrForm = reactive({
  contact: String(props.card.data?.contact || ''),
  phone: String(props.card.data?.phone || ''),
  detail: String(props.card.data?.detail || props.card.data?.address || ''),
});

const TYPE_LABELS: Record<string, string> = {
  order_detail: '订单',
  order_list: '订单列表',
  merchant_list: '附近商家',
  dish_list: '菜单',
  rider_track_map: '配送追踪',
  payment_detail: '支付',
  payment_qr_code: '去支付',
  refund_form: '退款',
  refund_detail: '已退款',
  address_list: '地址',
  address_form: '编辑地址',
};

const typeLabel = computed(() => TYPE_LABELS[props.card.cardType] || '服务');

const addressText = computed(() => {
  const addr = d.value.address;
  if (!addr) return '';
  if (typeof addr === 'string') return addr;
  return addr.detail || `${addr.contact || ''} ${addr.phone || ''}`.trim();
});

function money(v: any) {
  return Number(v || 0).toFixed(2);
}

function openUrl(url: string) {
  if (!url) return;
  if (/^https?:\/\//i.test(url)) {
    // 局域网手机或公网 HTTPS 隧道访问时，将后端返回的 localhost 收银台地址替换为当前公网 origin
    let target = url;
    try {
      const parsed = new URL(url);
      if (['localhost', '127.0.0.1'].includes(parsed.hostname) && !['localhost', '127.0.0.1'].includes(window.location.hostname)) {
        target = `${window.location.origin}${parsed.pathname}${parsed.search}${parsed.hash}`;
      }
    } catch { /* ignore */ }
    window.open(target, '_blank');
  } else {
    router.push(url);
  }
}

async function handleAction(act: AiCardAction) {
  if (act.url) {
    openUrl(act.url);
    return;
  }
  if (!act.tool) return;
  let confirmed = false;
  if (act.confirmText) {
    try {
      await showConfirmDialog({ title: '操作确认', message: act.confirmText });
      confirmed = true;
    } catch {
      return;
    }
  }
  emit('tool-action', { toolName: act.tool, args: act.args || {}, confirmed });
}

function openDish(dish: any) {
  const mid = dish?.merchantId || d.value?.merchantId;
  if (mid && dish?.id) {
    router.push(`/merchant/${mid}/dish/${dish.id}`);
  } else if (mid) {
    router.push(`/merchant/${mid}`);
  }
}

function submitRefund() {
  if (!refundReason.value || formSubmitted.value || submitting.value) return;
  submitting.value = true;
  formSubmitted.value = true;
  emit('tool-action', {
    toolName: 'apply_refund',
    args: { orderId: d.value.orderId, reason: refundReason.value },
    confirmed: true,
    onDone: (ok: boolean) => {
      submitting.value = false;
      if (!ok) formSubmitted.value = false;
    },
  });
}

function submitAddress() {
  if (formSubmitted.value || submitting.value) return;
  const phone = addrForm.phone.trim();
  if (!addrForm.contact.trim() || !phone || !addrForm.detail.trim()) {
    showToast('请完整填写收货信息');
    return;
  }
  if (!/^1\d{10}$/.test(phone)) {
    showToast('请输入正确的 11 位手机号');
    return;
  }
  submitting.value = true;
  formSubmitted.value = true;
  emit('tool-action', {
    toolName: 'update_address',
    args: {
      addressId: d.value.addressId,
      address: {
        contact: addrForm.contact.trim(),
        phone,
        detail: addrForm.detail.trim(),
      },
    },
    confirmed: true,
    onDone: (ok: boolean) => {
      submitting.value = false;
      if (!ok) formSubmitted.value = false;
    },
  });
}
</script>

<style scoped>
.ai-card {
  width: 100%;
  max-width: 320px;
  background: var(--wm-bg-card);
  border: 0.5px solid var(--wm-border);
  border-radius: var(--wm-radius-xl);
  box-shadow: var(--wm-shadow-1);
  overflow: hidden;
}

.ai-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 12px;
  background: var(--wm-primary-50);
  border-bottom: 1px solid var(--wm-border);
}

.ai-card-titles {
  min-width: 0;
  flex: 1;
}

.ai-card-title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--wm-text-1);
}

.ai-card-sub {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--wm-text-3);
}

.ai-card-tag {
  flex-shrink: 0;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--wm-bg-card);
  border: 1px solid var(--wm-border);
  color: var(--wm-primary);
  font-size: 11px;
  font-weight: 500;
}

.ai-card-body {
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.kv-row {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  gap: 10px;
  font-size: 12px;
}

.kv-k {
  color: var(--wm-text-3);
  flex-shrink: 0;
}

.kv-v {
  color: var(--wm-text-1);
  text-align: right;
  word-break: break-all;
}

.kv-primary {
  color: var(--wm-primary);
  font-weight: 600;
}

.kv-price {
  color: var(--wm-primary-dark);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.item-list {
  padding: 6px 8px;
  background: var(--wm-bg-page);
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.item-row {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: var(--wm-text-2);
}

.list-body {
  gap: 8px;
}

.mini-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border-radius: var(--wm-radius-md);
  background: var(--wm-bg-page);
  transition: transform 0.16s var(--wm-spring), background-color 0.16s ease;
}

.mini-row.clickable {
  cursor: pointer;
}

.mini-row.clickable:active {
  transform: scale(0.985);
  background: var(--wm-bg-fill);
}

.mini-main {
  min-width: 0;
  flex: 1;
}

.mini-title {
  font-size: 13px;
  font-weight: 500;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mini-sub {
  margin-top: 2px;
  font-size: 11px;
  color: var(--wm-text-3);
}

.mini-right {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 12.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--wm-text-1);
}

.fee-text {
  font-size: 11px;
  color: var(--wm-text-3);
}

.default-badge {
  margin-left: 4px;
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--wm-primary);
  color: #fff;
  font-size: 10px;
}

.empty-tip {
  font-size: 12px;
  color: var(--wm-text-3);
  text-align: center;
  padding: 8px 0;
}

.form-tip {
  margin: 0;
  font-size: 12px;
  color: var(--wm-text-2);
}

.reason-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 6px;
}

.reason-chip {
  border: 1px solid var(--wm-border);
  background: var(--wm-bg-page);
  color: var(--wm-text-2);
  border-radius: 999px;
  padding: 4px 10px;
  font-size: 12px;
  cursor: pointer;
}

.reason-chip.active {
  border-color: var(--wm-primary);
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-weight: 500;
}

.form-submit {
  margin-top: 6px;
}

.ai-card-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding: 8px 12px 10px;
  border-top: 1px solid var(--wm-border);
  justify-content: flex-end;
}
</style>
