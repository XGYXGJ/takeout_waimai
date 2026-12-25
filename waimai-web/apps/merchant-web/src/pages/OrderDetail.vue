<template>
  <div class="order-detail-page" v-loading="loading">
    <!-- 顶部操作条 -->
    <header class="detail-header liquid-glass">
      <div class="header-left">
        <el-button size="small" plain @click="goBack">
          <el-icon><ArrowLeft /></el-icon>
          <span>返回订单</span>
        </el-button>
        <div class="header-meta" v-if="order.id">
          <span class="pickup-pill tabular-nums">#{{ pickupNo }}</span>
          <span class="order-no tabular-nums">{{ order.orderNo }}</span>
          <el-tag size="small" :type="statusTagType(order.status)">{{ statusText(order.status) }}</el-tag>
        </div>
      </div>

      <div class="header-actions" v-if="order.id">
        <template v-if="order.status === 'PAID'">
          <el-button size="small" type="primary" :loading="acting" @click="accept">接单</el-button>
          <el-button size="small" type="danger" plain :disabled="acting" @click="reject">拒单并退款</el-button>
        </template>
        <template v-else-if="order.status === 'ACCEPTED'">
          <el-button size="small" type="success" :loading="acting" @click="ready">确认出餐</el-button>
        </template>
        <el-button size="small" plain :loading="loading" @click="loadOrder">刷新</el-button>
        <el-button size="small" type="primary" @click="handlePrint">
          <el-icon><Printer /></el-icon>
          <span>打印外卖单据</span>
        </el-button>
      </div>
    </header>

    <el-empty v-if="!loading && !order.id" description="未找到该订单或暂无访问权限">
      <el-button type="primary" @click="goBack">返回订单列表</el-button>
    </el-empty>

    <div v-else-if="order.id" class="detail-grid">
      <!-- 左主栏：订单全景与履约信息 -->
      <div class="detail-main">
        <!-- 1. 履约进度条 / 取消退款提示 -->
        <el-card class="section-card">
          <template #header>
            <div class="card-head">
              <span class="card-title">履约进度</span>
              <span class="card-sub tabular-nums">下单于 {{ formatDateTime(order.createdAt) }}</span>
            </div>
          </template>

          <el-alert
            v-if="order.status === 'CANCELLED' || order.status === 'REFUNDED'"
            :title="order.status === 'REFUNDED' ? '订单已退款' : '订单已取消'"
            :description="order.cancelReason ? `原因：${order.cancelReason}` : '该订单已终止履约'"
            type="error"
            show-icon
            :closable="false"
          />

          <el-steps v-else :active="activeStep" finish-status="success" align-center class="order-steps">
            <el-step title="下单支付" :description="shortTime(order.payTime || order.createdAt)" />
            <el-step title="商家接单" :description="shortTime(order.acceptTime)" />
            <el-step title="备餐出餐" :description="stepDesc('WAITING_PICKUP')" />
            <el-step title="骑手取餐" :description="shortTime(order.pickupTime)" />
            <el-step title="已送达" :description="shortTime(order.deliveredTime)" />
          </el-steps>
        </el-card>

        <!-- 2. 醒目顾客备注（有备注时高亮） -->
        <div v-if="order.remark" class="remark-callout">
          <div class="remark-badge">顾客备注</div>
          <div class="remark-body">{{ order.remark }}</div>
        </div>

        <!-- 3. 菜品明细 -->
        <el-card class="section-card">
          <template #header>
            <div class="card-head">
              <span class="card-title">订单内容</span>
              <span class="card-sub tabular-nums">共 {{ totalDishCount }} 件商品</span>
            </div>
          </template>

          <el-table :data="order.items || []" size="small" border>
            <el-table-column label="菜品" min-width="200">
              <template #default="{ row }">
                <div class="dish-cell">
                  <img
                    v-if="row.image"
                    :src="resolveAssetUrl(row.image)"
                    :alt="row.dishName || '菜品'"
                    class="dish-thumb"
                  />
                  <div v-else class="dish-thumb dish-thumb--fallback">{{ (row.dishName || '菜')[0] }}</div>
                  <div class="dish-info">
                    <div class="dish-name">{{ row.dishName || row.name }}</div>
                    <el-tag v-if="row.specText" size="small" type="warning" effect="plain" class="spec-tag">
                      {{ row.specText }}
                    </el-tag>
                  </div>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="单价" width="96" align="right">
              <template #default="{ row }">
                <span class="tabular-nums">¥{{ Number(row.price || 0).toFixed(2) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="数量" width="80" align="center">
              <template #default="{ row }">
                <span class="qty-badge tabular-nums" :class="{ 'qty-badge--multi': Number(row.quantity || 1) > 1 }">
                  ×{{ Number(row.quantity || 1) }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="小计" width="106" align="right">
              <template #default="{ row }">
                <span class="subtotal-text tabular-nums">
                  ¥{{ (Number(row.price || 0) * Number(row.quantity || 1)).toFixed(2) }}
                </span>
              </template>
            </el-table-column>
          </el-table>

          <!-- 费用与结算明细 -->
          <div class="fee-summary">
            <div class="fee-row">
              <span>商品总额</span>
              <span class="tabular-nums">¥{{ Number(order.dishAmount || 0).toFixed(2) }}</span>
            </div>
            <div class="fee-row">
              <span>餐盒打包费</span>
              <span class="tabular-nums">¥{{ Number(order.packageFee || 0).toFixed(2) }}</span>
            </div>
            <div class="fee-row">
              <span>配送费</span>
              <span class="tabular-nums">¥{{ Number(order.deliveryFee || 0).toFixed(2) }}</span>
            </div>
            <div class="fee-row" v-if="Number(order.discountAmount || 0) > 0">
              <span>优惠抵扣</span>
              <span class="tabular-nums fee-discount">-¥{{ Number(order.discountAmount || 0).toFixed(2) }}</span>
            </div>
            <div class="fee-divider"></div>
            <div class="fee-row fee-row--pay">
              <span>顾客实付</span>
              <span class="tabular-nums">¥{{ Number(order.payAmount || 0).toFixed(2) }}</span>
            </div>
            <div class="fee-row fee-row--income">
              <span>预计商家实得</span>
              <span class="tabular-nums">¥{{ Number(order.merchantIncome || 0).toFixed(2) }}</span>
            </div>
          </div>
        </el-card>

        <!-- 4. 收货与配送信息（默认星号脱敏防泄露，打印小票始终强制脱敏） -->
        <el-card class="section-card">
          <template #header>
            <div class="card-head">
              <div class="card-title-group">
                <span class="card-title">顾客与配送信息</span>
                <el-tag size="small" type="success" effect="plain">隐私号保护</el-tag>
              </div>
              <el-button link size="small" type="primary" @click="revealContact = !revealContact">
                {{ revealContact ? '隐藏原信息' : '核对完整联系' }}
              </el-button>
            </div>
          </template>

          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="收货人">
              <span class="strong-val">
                {{ revealContact ? (order.address?.contact || '匿名顾客') : maskPersonName(order.address?.contact) }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="联系电话">
              <span class="tabular-nums strong-val">
                {{ revealContact ? (order.address?.phone || '—') : maskPhoneNumber(order.address?.phone) }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="配送地址" :span="2">
              {{ order.address?.detail || order.addressText || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="配送距离">
              <span class="tabular-nums">
                {{ order.distanceKm != null ? `${Number(order.distanceKm).toFixed(1)} km` : '—' }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="配送骑手">
              <template v-if="order.rider">
                {{ revealContact ? (order.rider.realName || '骑手') : maskPersonName(order.rider.realName || '骑手') }}
                <span class="tabular-nums rider-phone">
                  （{{ revealContact ? (order.rider.phone || '暂无电话') : maskPhoneNumber(order.rider.phone) }}）
                </span>
              </template>
              <span v-else class="muted-val">待骑手抢单</span>
            </el-descriptions-item>
            <el-descriptions-item label="顾客备注" :span="2">
              <span :class="order.remark ? 'remark-inline' : 'muted-val'">{{ order.remark || '无' }}</span>
            </el-descriptions-item>
          </el-descriptions>
        </el-card>

        <!-- 5. 状态流转时间轴 -->
        <el-card class="section-card" v-if="(order.statusLogs || []).length">
          <template #header>
            <div class="card-head">
              <span class="card-title">状态流转时间轴</span>
            </div>
          </template>
          <el-timeline>
            <el-timeline-item
              v-for="l in order.statusLogs"
              :key="l.id"
              :timestamp="formatDateTime(l.createdAt)"
              placement="top"
            >
              {{ l.fromStatus ? `${statusText(l.fromStatus)} → ` : '' }}<b>{{ statusText(l.toStatus) }}</b>
            </el-timeline-item>
          </el-timeline>
        </el-card>
      </div>

      <!-- 右副栏：美团风外卖贴袋小票实时预览 + 打印控制台 -->
      <aside class="detail-receipt-col">
        <el-card class="receipt-panel">
          <template #header>
            <div class="card-head">
              <div class="card-title-group">
                <span class="card-title">外卖贴袋单据</span>
                <el-tag size="small" type="info" effect="plain">强制脱敏</el-tag>
              </div>
              <span class="card-sub">热敏纸预览</span>
            </div>
          </template>

          <div class="print-controls">
            <div class="control-row">
              <span class="control-label">纸张宽度</span>
              <el-radio-group v-model="paperWidth" size="small">
                <el-radio-button value="58mm">58mm 窄票</el-radio-button>
                <el-radio-button value="80mm">80mm 宽票</el-radio-button>
              </el-radio-group>
            </div>
            <div class="control-row">
              <span class="control-label">打印联次</span>
              <el-radio-group v-model="copyMode" size="small">
                <el-radio-button value="combined">合打一联</el-radio-button>
                <el-radio-button value="dual">出餐+取餐双联</el-radio-button>
                <el-radio-button value="rider">仅取餐联</el-radio-button>
              </el-radio-group>
            </div>
          </div>

          <DeliveryReceipt
            ref="receiptRef"
            :order="order"
            :paper-width="paperWidth"
            :copy-mode="copyMode"
          />

          <div class="print-cta-wrap">
            <el-button type="primary" size="large" class="print-cta-btn" @click="handlePrint">
              <el-icon><Printer /></el-icon>
              <span>立即打印贴袋单据</span>
            </el-button>
            <p class="print-tip">
              打印单据将自动对顾客姓名与手机号进行星号屏蔽（如 {{ maskPersonName(order.address?.contact) }} / {{ maskPhoneNumber(order.address?.phone) }}），支持热敏小票机直接出纸或另存为 PDF。
            </p>
          </div>
        </el-card>
      </aside>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch, nextTick, onMounted, onUnmounted } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ArrowLeft, Printer } from '@element-plus/icons-vue';
import { formatDateTime, resolveAssetUrl } from '@waimai/shared';
import { apiOrderDetail, apiAcceptOrder, apiRejectOrder, apiReadyOrder } from '@/api';
import DeliveryReceipt, { type ReceiptCopyMode, type ReceiptPaperWidth } from '@/components/DeliveryReceipt.vue';
import { maskPersonName, maskPhoneNumber } from '@/utils/mask';

const route = useRoute();
const router = useRouter();

const loading = ref(false);
const acting = ref(false);
const order = ref<Record<string, any>>({});
const revealContact = ref(false);
const paperWidth = ref<ReceiptPaperWidth>('58mm');
const copyMode = ref<ReceiptCopyMode>('combined');
const receiptRef = ref<InstanceType<typeof DeliveryReceipt> | null>(null);

let loadSeq = 0;
let unmounted = false;

const orderId = computed(() => Number(route.params.id));

const pickupNo = computed(() => {
  const no = String(order.value?.orderNo || '').replace(/\D/g, '');
  if (no.length >= 2) {
    const tail = Number(no.slice(-2));
    if (Number.isFinite(tail) && tail > 0) return String(tail).padStart(2, '0');
  }
  const id = Number(order.value?.id || 0);
  if (id > 0) return String((id % 99) + 1).padStart(2, '0');
  return '01';
});

const totalDishCount = computed(() =>
  (order.value?.items || []).reduce((sum: number, it: any) => sum + Math.max(0, Number(it?.quantity || 1)), 0)
);

const activeStep = computed(() => {
  const st = String(order.value?.status || '');
  if (st === 'PENDING_PAYMENT') return 0;
  if (st === 'PAID') return 1;
  if (st === 'ACCEPTED') return 2;
  if (st === 'WAITING_PICKUP') return 3;
  if (st === 'DELIVERING') return 4;
  if (st === 'DELIVERED') return 5;
  return 0;
});

function statusText(s?: string): string {
  return (
    {
      PENDING_PAYMENT: '待支付',
      PAID: '待接单',
      ACCEPTED: '备餐中',
      WAITING_PICKUP: '待取餐',
      DELIVERING: '配送中',
      DELIVERED: '已送达',
      CANCELLED: '已取消',
      REFUNDED: '已退款',
    }[s || ''] || s || ''
  );
}

function statusTagType(s?: string): any {
  return (
    {
      PAID: 'warning',
      ACCEPTED: 'primary',
      WAITING_PICKUP: 'primary',
      DELIVERING: 'primary',
      DELIVERED: 'success',
      CANCELLED: 'info',
      REFUNDED: 'info',
    }[s || ''] || 'info'
  );
}

function shortTime(v?: string): string {
  if (!v) return '';
  const full = formatDateTime(v);
  return full ? full.slice(5, 16) : '';
}

function stepDesc(targetStatus: string): string {
  const logs: any[] = Array.isArray(order.value?.statusLogs) ? order.value.statusLogs : [];
  const hit = logs.find((l) => l?.toStatus === targetStatus);
  return hit ? shortTime(hit.createdAt) : '';
}

function goBack() {
  router.push('/orders');
}

function handlePrint() {
  if (!order.value?.id) return;
  const ok = receiptRef.value?.triggerPrint();
  if (!ok) {
    ElMessage.warning('当前浏览器拦截了打印窗口，请允许打印弹窗后重试');
  }
}

async function loadOrder() {
  const id = orderId.value;
  if (!Number.isFinite(id) || id <= 0) {
    order.value = {};
    return;
  }
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const data: any = await apiOrderDetail(id);
    if (unmounted || seq !== loadSeq) return;
    order.value = data || {};
    if (route.query.print === '1' && order.value?.id) {
      await nextTick();
      if (!unmounted && seq === loadSeq) {
        router.replace({ path: route.path }).catch(() => {});
        handlePrint();
      }
    }
  } catch (e: any) {
    if (unmounted || seq !== loadSeq) return;
    order.value = {};
    ElMessage.error(e?.message || '加载订单详情失败');
  } finally {
    if (!unmounted && seq === loadSeq) {
      loading.value = false;
    }
  }
}

async function accept() {
  if (acting.value || !order.value?.id) return;
  acting.value = true;
  try {
    await apiAcceptOrder(order.value.id);
    ElMessage.success('已接单，可打印出餐单据');
    window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
    await loadOrder();
  } catch (e: any) {
    ElMessage.error(e?.message || '接单失败');
  } finally {
    acting.value = false;
  }
}

async function reject() {
  if (acting.value || !order.value?.id) return;
  let reason = '商家拒单';
  try {
    const res: any = await ElMessageBox.prompt('请输入拒单原因（将自动全额退款给顾客）', '确认拒单', {
      confirmButtonText: '确认拒单',
      cancelButtonText: '取消',
      inputValue: '菜品售罄或暂无法出餐',
    });
    if (res?.value && String(res.value).trim()) reason = String(res.value).trim();
  } catch {
    return;
  }
  acting.value = true;
  try {
    await apiRejectOrder(order.value.id, reason);
    ElMessage.success('已拒单并退款');
    window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
    await loadOrder();
  } catch (e: any) {
    ElMessage.error(e?.message || '拒单失败');
  } finally {
    acting.value = false;
  }
}

async function ready() {
  if (acting.value || !order.value?.id) return;
  acting.value = true;
  try {
    await apiReadyOrder(order.value.id);
    ElMessage.success('已确认出餐，等待骑手核对取餐');
    window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
    await loadOrder();
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    acting.value = false;
  }
}

function onMerchantWs(ev: Event) {
  const detail = (ev as CustomEvent)?.detail;
  if (!detail) return;
  if (
    detail.type === 'ORDER_STATUS' &&
    (!detail.orderId || Number(detail.orderId) === orderId.value)
  ) {
    loadOrder();
  }
}

watch(orderId, () => {
  revealContact.value = false;
  loadOrder();
});

onMounted(() => {
  loadOrder();
  window.addEventListener('waimai:merchant-ws', onMerchantWs);
});

onUnmounted(() => {
  unmounted = true;
  window.removeEventListener('waimai:merchant-ws', onMerchantWs);
});
</script>

<style scoped>
.order-detail-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.detail-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 16px;
  border-radius: 20px;
}

.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.header-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.pickup-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 2px 10px;
  border-radius: 999px;
  background: var(--app-accent);
  color: #ffffff;
  font-size: 14px;
  font-weight: 800;
  letter-spacing: -0.02em;
}

.order-no {
  font-size: 15px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.detail-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 396px;
  gap: 18px;
  align-items: start;
}

.detail-main {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}

.detail-receipt-col {
  position: sticky;
  top: 12px;
}

.section-card :deep(.el-card__header),
.receipt-panel :deep(.el-card__header) {
  padding: 13px 18px;
}

.section-card :deep(.el-card__body),
.receipt-panel :deep(.el-card__body) {
  padding: 16px 18px 18px;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.card-title-group {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.card-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.card-sub {
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.order-steps {
  padding: 4px 0;
}

.remark-callout {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 13px 16px;
  border-radius: 18px;
  background: var(--app-warning-soft, rgba(255, 149, 0, 0.14));
  border: 1px solid rgba(255, 149, 0, 0.34);
}

.remark-badge {
  flex-shrink: 0;
  padding: 2px 9px;
  border-radius: 999px;
  background: #ff9500;
  color: #ffffff;
  font-size: 12px;
  font-weight: 700;
}

.remark-body {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-primary);
  line-height: 1.5;
  word-break: break-word;
}

.dish-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}

.dish-thumb {
  width: 42px;
  height: 42px;
  border-radius: 10px;
  object-fit: cover;
  flex-shrink: 0;
  border: 1px solid var(--app-border);
}

.dish-thumb--fallback {
  display: grid;
  place-items: center;
  background: var(--app-accent-soft);
  color: var(--app-accent);
  font-weight: 700;
  font-size: 15px;
}

.dish-info {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.dish-name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.spec-tag {
  align-self: flex-start;
}

.qty-badge {
  font-weight: 600;
  color: var(--app-text-primary);
}

.qty-badge--multi {
  display: inline-block;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--app-accent-soft);
  color: var(--app-accent);
  font-weight: 800;
}

.subtotal-text {
  font-weight: 700;
  color: var(--app-text-primary);
}

.fee-summary {
  margin-top: 14px;
  padding: 12px 14px;
  border-radius: 14px;
  background: var(--app-bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.fee-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: var(--app-text-secondary);
}

.fee-discount {
  color: var(--el-color-danger);
}

.fee-divider {
  border-top: 1px dashed var(--app-border);
  margin: 4px 0;
}

.fee-row--pay {
  font-size: 14px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.fee-row--income {
  font-size: 14px;
  font-weight: 700;
  color: var(--el-color-success);
}

.strong-val {
  font-weight: 600;
  color: var(--app-text-primary);
}

.rider-phone {
  color: var(--app-text-secondary);
}

.muted-val {
  color: var(--app-text-tertiary);
}

.remark-inline {
  font-weight: 600;
  color: var(--el-color-warning);
}

.print-controls {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-bottom: 14px;
}

.control-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.control-label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text-secondary);
}

.print-cta-wrap {
  margin-top: 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.print-cta-btn {
  width: 100%;
  border-radius: 12px;
  font-weight: 700;
}

.print-tip {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--app-text-tertiary);
}

@media (max-width: 1120px) {
  .detail-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .detail-receipt-col {
    position: static;
  }
}
</style>
