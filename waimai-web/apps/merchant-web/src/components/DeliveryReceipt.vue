<template>
  <div class="receipt-stage" :class="[`receipt-stage--${paperWidth}`]">
    <div
      v-for="(sheet, sIdx) in sheets"
      :key="sheet.key"
      class="ticket-paper"
      :class="[`ticket-paper--${paperWidth}`, { 'ticket-paper--second': sIdx > 0 }]"
    >
      <!-- 顶部锯齿撕纸边 -->
      <div class="ticket-edge ticket-edge--top" aria-hidden="true"></div>

      <div class="ticket-body">
        <!-- 1. 头部：平台角标 + 超大取餐号（美团外卖贴袋小票经典样式） -->
        <div class="tk-top">
          <div class="tk-brand-row">
            <span class="tk-brand-badge">小饿外卖</span>
            <span class="tk-copy-tag">{{ sheet.label }}</span>
          </div>
          <div class="tk-pickup-hero">
            <span class="tk-pickup-hash">#{{ pickupNo }}</span>
            <span class="tk-pickup-sub">取餐核对号</span>
          </div>
        </div>

        <div class="tk-shop-name">{{ shopDisplayName }}</div>
        <div class="tk-pay-banner">【{{ payStatusBanner }}】</div>

        <div class="tk-dash"></div>

        <!-- 2. 订单基础信息 -->
        <div class="tk-meta">
          <div class="tk-meta-row">
            <span class="tk-meta-label">下单时间：</span>
            <span class="tk-meta-val tabular-nums">{{ formatTime(order.createdAt) }}</span>
          </div>
          <div class="tk-meta-row">
            <span class="tk-meta-label">订单编号：</span>
            <span class="tk-meta-val tk-mono">{{ order.orderNo || '—' }}</span>
          </div>
          <div class="tk-meta-row" v-if="order.distanceKm != null">
            <span class="tk-meta-label">配送距离：</span>
            <span class="tk-meta-val tabular-nums">约 {{ Number(order.distanceKm).toFixed(1) }} km</span>
          </div>
          <div class="tk-meta-row">
            <span class="tk-meta-label">配送骑手：</span>
            <span class="tk-meta-val">{{ riderMaskedText }}</span>
          </div>
        </div>

        <!-- 3. 醒目备注框（美团贴袋最显眼位置，防厨房/骑手漏看） -->
        <div class="tk-remark-box" :class="{ 'tk-remark-box--empty': !remarkText }">
          <div class="tk-remark-title">备注</div>
          <div class="tk-remark-content">{{ remarkText || '无特殊备注' }}</div>
        </div>

        <div class="tk-dash"></div>

        <!-- 4. 餐品明细 -->
        <div class="tk-section-head">
          <span>菜品名称</span>
          <span class="tk-col-qty">数量</span>
          <span class="tk-col-amt" v-if="sheet.showPrice">金额</span>
        </div>
        <div class="tk-solid-thin"></div>

        <div class="tk-items">
          <div v-for="(it, idx) in items" :key="idx" class="tk-item">
            <div class="tk-item-main">
              <div class="tk-item-name">
                {{ it.dishName || it.name || '菜品' }}
                <span v-if="it.specText" class="tk-item-spec">（{{ it.specText }}）</span>
              </div>
              <span class="tk-col-qty tk-item-qty" :class="{ 'tk-item-qty--multi': Number(it.quantity ?? 1) > 1 }">
                ×{{ Number(it.quantity ?? 1) }}
              </span>
              <span class="tk-col-amt tk-item-amt tabular-nums" v-if="sheet.showPrice">
                {{ (Number(it.price || 0) * Number(it.quantity ?? 1)).toFixed(2) }}
              </span>
            </div>
          </div>
          <div v-if="!items.length" class="tk-empty-items">暂无菜品明细</div>
        </div>

        <div class="tk-dash"></div>

        <!-- 5. 件数与费用汇总 -->
        <div class="tk-summary">
          <div class="tk-sum-row">
            <span>餐品总数</span>
            <span class="tk-sum-strong">共 {{ totalDishCount }} 件</span>
          </div>
          <template v-if="sheet.showPrice">
            <div class="tk-sum-row" v-if="Number(order.packageFee || 0) > 0">
              <span>餐盒打包费</span>
              <span class="tabular-nums">¥{{ Number(order.packageFee || 0).toFixed(2) }}</span>
            </div>
            <div class="tk-sum-row">
              <span>配送费</span>
              <span class="tabular-nums">¥{{ Number(order.deliveryFee || 0).toFixed(2) }}</span>
            </div>
            <div class="tk-sum-row" v-if="Number(order.discountAmount || 0) > 0">
              <span>平台/店铺优惠</span>
              <span class="tabular-nums">-¥{{ Number(order.discountAmount || 0).toFixed(2) }}</span>
            </div>
            <div class="tk-sum-total">
              <span>顾客实付</span>
              <span class="tk-total-num tabular-nums">¥{{ Number(order.payAmount || 0).toFixed(2) }}</span>
            </div>
          </template>
        </div>

        <div class="tk-dash-heavy"></div>

        <!-- 6. 顾客与配送信息（姓名与手机号强制星号屏蔽，防隐私泄露） -->
        <div class="tk-customer">
          <div class="tk-cust-addr">{{ displayAddress }}</div>
          <div class="tk-cust-person">
            <span class="tk-cust-name">{{ maskedCustomerName }}</span>
            <span class="tk-cust-phone tabular-nums">{{ maskedCustomerPhone }}</span>
          </div>
          <div class="tk-privacy-note">* 姓名及手机号已按隐私保护规范脱敏处理</div>
        </div>

        <!-- 7. 纯 SVG 核对条形码 + 底部提示 -->
        <div class="tk-barcode-wrap" v-if="barcodeBars.length">
          <svg
            class="tk-barcode-svg"
            :viewBox="`0 0 ${barcodeWidth} 36`"
            preserveAspectRatio="none"
            role="img"
            :aria-label="`订单条码 ${order.orderNo || ''}`"
          >
            <rect
              v-for="(bar, bIdx) in barcodeBars"
              :key="bIdx"
              :x="bar.x"
              y="0"
              :width="bar.w"
              height="36"
              fill="#111111"
            />
          </svg>
          <div class="tk-barcode-text tk-mono">{{ order.orderNo || '' }}</div>
        </div>

        <div class="tk-foot">
          <div>骑手取餐请核对取餐号 #{{ pickupNo }} 及共 {{ totalDishCount }} 件</div>
          <div class="tk-foot-time">打印时间：{{ printNowText }}</div>
        </div>
      </div>

      <!-- 底部锯齿撕纸边 -->
      <div class="ticket-edge ticket-edge--bottom" aria-hidden="true"></div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { formatDateTime } from '@waimai/shared';
import { maskPersonName, maskPhoneNumber } from '@/utils/mask';

export type ReceiptPaperWidth = '58mm' | '80mm';
export type ReceiptCopyMode = 'combined' | 'dual' | 'rider';

const props = withDefaults(
  defineProps<{
    order: Record<string, any>;
    paperWidth?: ReceiptPaperWidth;
    copyMode?: ReceiptCopyMode;
  }>(),
  {
    paperWidth: '58mm',
    copyMode: 'combined',
  }
);

/** 稳定取餐序号（优先取订单号末 2 位非零数字，兜底用订单 ID 取模，便于骑手与出餐口秒核对） */
const pickupNo = computed(() => {
  const no = String(props.order?.orderNo || '').replace(/\D/g, '');
  if (no.length >= 2) {
    const tail = Number(no.slice(-2));
    if (Number.isFinite(tail) && tail > 0) return String(tail).padStart(2, '0');
  }
  const id = Number(props.order?.id || 0);
  if (id > 0) return String((id % 99) + 1).padStart(2, '0');
  return '01';
});

const shopDisplayName = computed(
  () => props.order?.merchant?.shopName || props.order?.merchantName || '小饿合作门店'
);

const payStatusBanner = computed(() => {
  const st = String(props.order?.status || '');
  if (st === 'PENDING_PAYMENT') return '待支付订单';
  if (st === 'CANCELLED') return '订单已取消';
  if (st === 'REFUNDED') return '订单已退款';
  return '已在线支付 · 请及时出餐';
});

const items = computed<any[]>(() => (Array.isArray(props.order?.items) ? props.order.items : []));

const totalDishCount = computed(() =>
  items.value.reduce((sum, it) => sum + Math.max(0, Number(it?.quantity ?? 1)), 0)
);

const remarkText = computed(() => String(props.order?.remark || '').trim());

const maskedCustomerName = computed(() => maskPersonName(props.order?.address?.contact));
const maskedCustomerPhone = computed(() => maskPhoneNumber(props.order?.address?.phone));

const displayAddress = computed(
  () => props.order?.address?.detail || props.order?.addressText || '—'
);

const riderMaskedText = computed(() => {
  const r = props.order?.rider;
  if (!r) return '待骑手接单';
  const name = maskPersonName(r.realName || '骑手');
  const phone = r.phone ? `（${maskPhoneNumber(r.phone)}）` : '';
  return `${name}${phone}`;
});

const sheets = computed(() => {
  if (props.copyMode === 'dual') {
    return [
      { key: 'merchant', label: '商家出餐联（第 1 联）', showPrice: false },
      { key: 'rider', label: '骑手取餐贴袋联（第 2 联）', showPrice: true },
    ];
  }
  if (props.copyMode === 'rider') {
    return [{ key: 'rider', label: '骑手取餐贴袋联', showPrice: true }];
  }
  return [{ key: 'combined', label: '出餐 / 取餐联', showPrice: true }];
});

function formatTime(v?: string) {
  if (!v) return '—';
  return formatDateTime(v);
}

function formatNowTimestamp(): string {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
}

const printNowText = ref(formatNowTimestamp());

watch(() => props.order?.id, () => {
  printNowText.value = formatNowTimestamp();
});

/** 根据订单号生成确定性伪 Code128 条形码（纯本地 SVG，零外链依赖，打印清晰锐利） */
const barcodeData = computed(() => {
  const raw = String(props.order?.orderNo || props.order?.id || '').trim();
  if (!raw) return { bars: [] as Array<{ x: number; w: number }>, width: 0 };
  const bars: Array<{ x: number; w: number }> = [];
  let x = 2;
  // 起始护栏
  bars.push({ x, w: 2 }); x += 4;
  bars.push({ x, w: 1 }); x += 3;
  for (let i = 0; i < raw.length; i++) {
    const code = raw.charCodeAt(i);
    const pattern = [
      (code % 3) + 1,
      ((code >> 1) % 2) + 1,
      ((code >> 2) % 3) + 1,
      ((code >> 3) % 2) + 1,
    ];
    bars.push({ x, w: pattern[0] }); x += pattern[0] + pattern[1];
    bars.push({ x, w: pattern[2] }); x += pattern[2] + pattern[3];
  }
  // 结束护栏
  bars.push({ x, w: 1 }); x += 2;
  bars.push({ x, w: 2 }); x += 4;
  return { bars, width: x };
});

const barcodeBars = computed(() => barcodeData.value.bars);
const barcodeWidth = computed(() => barcodeData.value.width || 120);

function escapeHtml(s: string): string {
  return String(s)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

/**
 * 构建独立纯净 HTML 并通过隐藏 iframe 拉起系统打印对话框：
 * - 不受主界面暗色主题、Element Plus 侧栏或玻璃顶栏干扰；
 * - 按当前选择的 58mm / 80mm 自动声明 @page 纸宽；
 * - 双联模式自动插入分页符（page-break-after: always），热敏机自动裁纸两联。
 */
function buildPrintHtml(): string {
  const mm = props.paperWidth === '80mm' ? 80 : 58;
  const contentMm = mm - 6;
  const baseFont = mm === 80 ? '12.5px' : '11.5px';
  const heroFont = mm === 80 ? '34px' : '30px';

  const svgBars = barcodeBars.value
    .map((b) => `<rect x="${b.x}" y="0" width="${b.w}" height="34" fill="#000"/>`)
    .join('');

  const sheetBlocks = sheets.value
    .map((sheet, idx) => {
      const itemRows = items.value.length
        ? items.value
            .map((it) => {
              const qty = Number(it.quantity ?? 1);
              const amt = (Number(it.price || 0) * qty).toFixed(2);
              const spec = it.specText ? `<span class="spec">（${escapeHtml(it.specText)}）</span>` : '';
              return `
                <div class="item-row">
                  <div class="item-name">${escapeHtml(it.dishName || it.name || '菜品')}${spec}</div>
                  <div class="item-qty ${qty > 1 ? 'qty-multi' : ''}">×${qty}</div>
                  ${sheet.showPrice ? `<div class="item-amt">${amt}</div>` : ''}
                </div>`;
            })
            .join('')
        : `<div class="empty-items">暂无菜品明细</div>`;

      const feeBlock = sheet.showPrice
        ? `
          ${Number(props.order?.packageFee || 0) > 0 ? `<div class="sum-row"><span>餐盒打包费</span><span>¥${Number(props.order.packageFee).toFixed(2)}</span></div>` : ''}
          <div class="sum-row"><span>配送费</span><span>¥${Number(props.order?.deliveryFee || 0).toFixed(2)}</span></div>
          ${Number(props.order?.discountAmount || 0) > 0 ? `<div class="sum-row"><span>平台/店铺优惠</span><span>-¥${Number(props.order.discountAmount).toFixed(2)}</span></div>` : ''}
          <div class="sum-total"><span>顾客实付</span><span class="total-num">¥${Number(props.order?.payAmount || 0).toFixed(2)}</span></div>`
        : '';

      const pageBreak = idx < sheets.value.length - 1 ? ' page-break' : '';
      return `
        <section class="sheet${pageBreak}">
          <div class="top">
            <div class="brand-row">
              <span class="brand-badge">小饿外卖</span>
              <span class="copy-tag">${escapeHtml(sheet.label)}</span>
            </div>
            <div class="pickup-hero">
              <span class="pickup-hash">#${escapeHtml(pickupNo.value)}</span>
              <span class="pickup-sub">取餐核对号</span>
            </div>
          </div>

          <div class="shop-name">${escapeHtml(shopDisplayName.value)}</div>
          <div class="pay-banner">【${escapeHtml(payStatusBanner.value)}】</div>
          <div class="dash"></div>

          <div class="meta">
            <div class="meta-row"><span>下单时间：</span><span>${escapeHtml(formatTime(props.order?.createdAt))}</span></div>
            <div class="meta-row"><span>订单编号：</span><span class="mono">${escapeHtml(String(props.order?.orderNo || '—'))}</span></div>
            ${props.order?.distanceKm != null ? `<div class="meta-row"><span>配送距离：</span><span>约 ${Number(props.order.distanceKm).toFixed(1)} km</span></div>` : ''}
            <div class="meta-row"><span>配送骑手：</span><span>${escapeHtml(riderMaskedText.value)}</span></div>
          </div>

          <div class="remark-box${remarkText.value ? '' : ' remark-empty'}">
            <div class="remark-title">备注</div>
            <div class="remark-content">${escapeHtml(remarkText.value || '无特殊备注')}</div>
          </div>

          <div class="dash"></div>

          <div class="sec-head">
            <span class="col-name">菜品名称</span>
            <span class="col-qty">数量</span>
            ${sheet.showPrice ? '<span class="col-amt">金额</span>' : ''}
          </div>
          <div class="solid-thin"></div>
          <div class="items">${itemRows}</div>
          <div class="dash"></div>

          <div class="summary">
            <div class="sum-row"><span>餐品总数</span><span class="sum-strong">共 ${totalDishCount.value} 件</span></div>
            ${feeBlock}
          </div>

          <div class="dash-heavy"></div>

          <div class="customer">
            <div class="cust-addr">${escapeHtml(displayAddress.value)}</div>
            <div class="cust-person">
              <span class="cust-name">${escapeHtml(maskedCustomerName.value)}</span>
              <span class="cust-phone">${escapeHtml(maskedCustomerPhone.value)}</span>
            </div>
            <div class="privacy-note">* 姓名及手机号已按隐私保护规范脱敏处理</div>
          </div>

          ${
            barcodeBars.value.length
              ? `<div class="barcode">
                  <svg viewBox="0 0 ${barcodeWidth.value} 34" preserveAspectRatio="none">${svgBars}</svg>
                  <div class="barcode-txt mono">${escapeHtml(String(props.order?.orderNo || ''))}</div>
                </div>`
              : ''
          }

          <div class="foot">
            <div>骑手取餐请核对取餐号 #${escapeHtml(pickupNo.value)} 及共 ${totalDishCount.value} 件</div>
            <div class="foot-time">打印时间：${escapeHtml(printNowText.value)}</div>
          </div>
        </section>`;
    })
    .join('');

  return `<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <title>小饿外卖小票 - #${escapeHtml(pickupNo.value)} ${escapeHtml(String(props.order?.orderNo || ''))}</title>
  <style>
    @page { size: ${mm}mm auto; margin: 2mm 3mm; }
    * { box-sizing: border-box; margin: 0; padding: 0; }
    html, body {
      background: #ffffff;
      color: #000000;
      font-family: -apple-system, BlinkMacSystemFont, "PingFang SC", "Microsoft YaHei", "Noto Sans SC", sans-serif;
      font-size: ${baseFont};
      line-height: 1.42;
      -webkit-print-color-adjust: exact;
      print-color-adjust: exact;
    }
    .sheet {
      width: ${contentMm}mm;
      margin: 0 auto;
      padding: 2mm 0 4mm;
      color: #000000;
    }
    .page-break {
      page-break-after: always;
      break-after: page;
    }
    .top {
      display: flex;
      align-items: flex-end;
      justify-content: space-between;
      gap: 6px;
      margin-bottom: 6px;
    }
    .brand-row {
      display: flex;
      flex-direction: column;
      align-items: flex-start;
      gap: 3px;
    }
    .brand-badge {
      display: inline-block;
      background: #000000;
      color: #ffffff;
      font-weight: 800;
      font-size: 12px;
      padding: 2px 7px;
      border-radius: 3px;
      letter-spacing: 0.5px;
    }
    .copy-tag {
      font-size: 10px;
      font-weight: 700;
      color: #222222;
    }
    .pickup-hero {
      text-align: right;
      line-height: 1;
    }
    .pickup-hash {
      display: block;
      font-size: ${heroFont};
      font-weight: 900;
      letter-spacing: -1px;
    }
    .pickup-sub {
      display: block;
      margin-top: 2px;
      font-size: 9.5px;
      font-weight: 600;
    }
    .shop-name {
      text-align: center;
      font-size: 14px;
      font-weight: 800;
      padding: 4px 0 2px;
      border-top: 1.5px solid #000000;
    }
    .pay-banner {
      text-align: center;
      font-size: 11px;
      font-weight: 700;
      margin-bottom: 4px;
    }
    .dash { border-top: 1px dashed #000000; margin: 6px 0; }
    .dash-heavy { border-top: 2px dashed #000000; margin: 7px 0; }
    .solid-thin { border-top: 1px solid #000000; margin: 3px 0 5px; }
    .meta-row {
      display: flex;
      justify-content: space-between;
      gap: 6px;
      font-size: 10.5px;
      margin-bottom: 2px;
    }
    .meta-row span:first-child { flex-shrink: 0; }
    .meta-row span:last-child { text-align: right; word-break: break-all; }
    .mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
    .remark-box {
      margin-top: 6px;
      border: 1.8px solid #000000;
      border-radius: 3px;
      padding: 5px 6px;
    }
    .remark-empty {
      border-style: dashed;
      border-width: 1px;
    }
    .remark-title {
      font-size: 10px;
      font-weight: 800;
      margin-bottom: 2px;
    }
    .remark-content {
      font-size: 13.5px;
      font-weight: 800;
      line-height: 1.35;
      word-break: break-word;
    }
    .remark-empty .remark-content {
      font-size: 11px;
      font-weight: 500;
    }
    .sec-head {
      display: flex;
      align-items: center;
      font-size: 10.5px;
      font-weight: 700;
    }
    .col-name { flex: 1; }
    .col-qty, .item-qty { width: 34px; text-align: center; flex-shrink: 0; }
    .col-amt, .item-amt { width: 48px; text-align: right; flex-shrink: 0; }
    .item-row {
      display: flex;
      align-items: flex-start;
      gap: 4px;
      margin-bottom: 5px;
    }
    .item-name {
      flex: 1;
      font-weight: 700;
      font-size: 12px;
      word-break: break-word;
    }
    .spec {
      font-weight: 500;
      font-size: 10.5px;
    }
    .item-qty { font-weight: 700; font-size: 12px; }
    .qty-multi {
      font-size: 14px;
      font-weight: 900;
      text-decoration: underline;
    }
    .item-amt { font-weight: 600; font-size: 11.5px; }
    .empty-items { text-align: center; padding: 6px 0; font-size: 11px; }
    .sum-row {
      display: flex;
      justify-content: space-between;
      font-size: 11px;
      margin-bottom: 2px;
    }
    .sum-strong { font-weight: 800; }
    .sum-total {
      display: flex;
      justify-content: space-between;
      align-items: baseline;
      margin-top: 4px;
      padding-top: 4px;
      border-top: 1px solid #000000;
      font-size: 12.5px;
      font-weight: 800;
    }
    .total-num { font-size: 16px; font-weight: 900; }
    .cust-addr {
      font-size: 13px;
      font-weight: 800;
      line-height: 1.38;
      margin-bottom: 4px;
      word-break: break-word;
    }
    .cust-person {
      display: flex;
      justify-content: space-between;
      align-items: center;
      font-size: 12.5px;
      font-weight: 800;
      margin-bottom: 3px;
    }
    .privacy-note {
      font-size: 9.5px;
      color: #333333;
    }
    .barcode {
      margin-top: 8px;
      text-align: center;
    }
    .barcode svg {
      width: 92%;
      height: 30px;
      display: block;
      margin: 0 auto;
    }
    .barcode-txt {
      font-size: 10px;
      letter-spacing: 0.8px;
      margin-top: 2px;
    }
    .foot {
      margin-top: 8px;
      padding-top: 6px;
      border-top: 1px dashed #000000;
      text-align: center;
      font-size: 10px;
      line-height: 1.45;
    }
    .foot-time { margin-top: 2px; font-size: 9.5px; }
  </style>
</head>
<body>${sheetBlocks}</body>
</html>`;
}

let printCooldownUntil = 0;
let activePrintIframe: HTMLIFrameElement | null = null;
let printStartTimer: number | null = null;
let printCleanupTimer: number | null = null;
let printFallbackTimer: number | null = null;

function disposePrintResources() {
  if (printStartTimer !== null) { clearTimeout(printStartTimer); printStartTimer = null; }
  if (printCleanupTimer !== null) { clearTimeout(printCleanupTimer); printCleanupTimer = null; }
  if (printFallbackTimer !== null) { clearTimeout(printFallbackTimer); printFallbackTimer = null; }
  if (activePrintIframe && activePrintIframe.parentNode) {
    activePrintIframe.parentNode.removeChild(activePrintIframe);
  }
  activePrintIframe = null;
}

onUnmounted(disposePrintResources);

function triggerPrint(onError?: (err: unknown) => void): boolean {
  if (typeof document === 'undefined') return false;
  const now = Date.now();
  if (now < printCooldownUntil) return false;
  printCooldownUntil = now + 900;
  printNowText.value = formatNowTimestamp();

  disposePrintResources();
  const html = buildPrintHtml();
  const iframe = document.createElement('iframe');
  iframe.setAttribute('aria-hidden', 'true');
  iframe.style.position = 'fixed';
  iframe.style.right = '0';
  iframe.style.bottom = '0';
  iframe.style.width = '0';
  iframe.style.height = '0';
  iframe.style.border = '0';
  iframe.style.visibility = 'hidden';
  document.body.appendChild(iframe);
  activePrintIframe = iframe;

  const scheduleCleanup = (delayMs = 800) => {
    if (printFallbackTimer !== null) { clearTimeout(printFallbackTimer); printFallbackTimer = null; }
    if (printCleanupTimer !== null) { clearTimeout(printCleanupTimer); printCleanupTimer = null; }
    printCleanupTimer = window.setTimeout(() => {
      printCleanupTimer = null;
      if (activePrintIframe === iframe) {
        disposePrintResources();
      } else if (iframe.parentNode) {
        iframe.parentNode.removeChild(iframe);
      }
    }, delayMs);
  };

  try {
    const win = iframe.contentWindow;
    const doc = iframe.contentDocument || win?.document;
    if (!win || !doc) {
      disposePrintResources();
      return false;
    }
    doc.open();
    doc.write(html);
    doc.close();
    win.onafterprint = () => scheduleCleanup(300);
    // 等待 SVG 与字体排版完成后唤起打印
    printStartTimer = window.setTimeout(() => {
      printStartTimer = null;
      if (activePrintIframe !== iframe) return;
      try {
        win.focus();
        win.print();
      } catch (err) {
        onError?.(err);
        scheduleCleanup(100);
        return;
      }
      // 兜底清理（部分浏览器取消打印不触发 onafterprint）
      printFallbackTimer = window.setTimeout(() => {
        printFallbackTimer = null;
        if (activePrintIframe === iframe) disposePrintResources();
      }, 60_000);
    }, 120);
    return true;
  } catch (err) {
    disposePrintResources();
    onError?.(err);
    return false;
  }
}

defineExpose({
  triggerPrint,
  pickupNo,
  maskedCustomerName,
  maskedCustomerPhone,
});
</script>

<style scoped>
.receipt-stage {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 18px;
  padding: 14px 10px 18px;
  border-radius: 16px;
  background: var(--app-bg-subtle);
  border: 1px dashed var(--app-separator-strong);
}

/* 真实热敏纸：无论商户后台处于浅色还是暗色模式，小票本体永远保持白纸黑字高保真预览 */
.ticket-paper {
  position: relative;
  background: #ffffff;
  color: #111111;
  border-radius: 2px;
  box-shadow: 0 10px 28px rgba(15, 23, 42, 0.14), 0 1px 4px rgba(15, 23, 42, 0.08);
  transition: width 0.22s ease;
  font-family: -apple-system, BlinkMacSystemFont, 'PingFang SC', 'Microsoft YaHei', sans-serif;
}

.ticket-paper--58mm {
  width: 268px;
}

.ticket-paper--80mm {
  width: 340px;
}

.ticket-edge {
  height: 7px;
  width: 100%;
  background-size: 14px 7px;
  background-repeat: repeat-x;
}

.ticket-edge--top {
  background-image: linear-gradient(135deg, transparent 50%, #ffffff 50%),
    linear-gradient(225deg, transparent 50%, #ffffff 50%);
  margin-top: -7px;
}

.ticket-edge--bottom {
  background-image: linear-gradient(315deg, transparent 50%, #ffffff 50%),
    linear-gradient(45deg, transparent 50%, #ffffff 50%);
  margin-bottom: -7px;
}

.ticket-body {
  padding: 14px 15px 16px;
  font-size: 12px;
  line-height: 1.45;
  color: #111111;
}

.tk-top {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}

.tk-brand-row {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
}

.tk-brand-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 4px;
  background: #111111;
  color: #ffffff;
  font-size: 12px;
  font-weight: 800;
  letter-spacing: 0.04em;
}

.tk-copy-tag {
  font-size: 10.5px;
  font-weight: 700;
  color: #333333;
}

.tk-pickup-hero {
  text-align: right;
  line-height: 1;
}

.tk-pickup-hash {
  display: block;
  font-size: 32px;
  font-weight: 900;
  letter-spacing: -0.04em;
  color: #111111;
}

.tk-pickup-sub {
  display: block;
  margin-top: 2px;
  font-size: 10px;
  font-weight: 600;
  color: #444444;
}

.tk-shop-name {
  text-align: center;
  font-size: 14.5px;
  font-weight: 800;
  color: #111111;
  padding: 6px 0 2px;
  border-top: 2px solid #111111;
}

.tk-pay-banner {
  text-align: center;
  font-size: 11.5px;
  font-weight: 700;
  color: #111111;
  margin-bottom: 2px;
}

.tk-dash {
  border-top: 1px dashed #222222;
  margin: 8px 0;
}

.tk-dash-heavy {
  border-top: 2px dashed #111111;
  margin: 9px 0;
}

.tk-solid-thin {
  border-top: 1px solid #111111;
  margin: 4px 0 6px;
}

.tk-meta {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 11px;
}

.tk-meta-row {
  display: flex;
  justify-content: space-between;
  gap: 6px;
}

.tk-meta-label {
  color: #444444;
  flex-shrink: 0;
}

.tk-meta-val {
  color: #111111;
  text-align: right;
  word-break: break-all;
}

.tk-mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.tk-remark-box {
  margin-top: 8px;
  padding: 7px 8px;
  border: 2px solid #111111;
  border-radius: 4px;
  background: #fffbe6;
}

.tk-remark-box--empty {
  border-width: 1px;
  border-style: dashed;
  border-color: #666666;
  background: #fafafa;
}

.tk-remark-title {
  font-size: 10.5px;
  font-weight: 800;
  color: #111111;
  margin-bottom: 2px;
}

.tk-remark-content {
  font-size: 13.5px;
  font-weight: 800;
  color: #111111;
  line-height: 1.38;
  word-break: break-word;
}

.tk-remark-box--empty .tk-remark-content {
  font-size: 11.5px;
  font-weight: 500;
  color: #555555;
}

.tk-section-head {
  display: flex;
  align-items: center;
  font-size: 11px;
  font-weight: 700;
  color: #222222;
}

.tk-section-head > span:first-child {
  flex: 1;
}

.tk-col-qty {
  width: 38px;
  text-align: center;
  flex-shrink: 0;
}

.tk-col-amt {
  width: 52px;
  text-align: right;
  flex-shrink: 0;
}

.tk-items {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.tk-item-main {
  display: flex;
  align-items: flex-start;
  gap: 4px;
}

.tk-item-name {
  flex: 1;
  font-size: 12.5px;
  font-weight: 700;
  color: #111111;
  word-break: break-word;
}

.tk-item-spec {
  font-size: 11px;
  font-weight: 500;
  color: #333333;
}

.tk-item-qty {
  font-size: 12.5px;
  font-weight: 700;
  color: #111111;
}

.tk-item-qty--multi {
  font-size: 14.5px;
  font-weight: 900;
  text-decoration: underline;
}

.tk-item-amt {
  font-size: 12px;
  font-weight: 600;
  color: #111111;
}

.tk-empty-items {
  text-align: center;
  color: #666666;
  padding: 6px 0;
}

.tk-summary {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.tk-sum-row {
  display: flex;
  justify-content: space-between;
  font-size: 11.5px;
  color: #222222;
}

.tk-sum-strong {
  font-weight: 800;
  color: #111111;
}

.tk-sum-total {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  margin-top: 4px;
  padding-top: 5px;
  border-top: 1px solid #111111;
  font-size: 13px;
  font-weight: 800;
  color: #111111;
}

.tk-total-num {
  font-size: 16.5px;
  font-weight: 900;
}

.tk-customer {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.tk-cust-addr {
  font-size: 13.5px;
  font-weight: 800;
  color: #111111;
  line-height: 1.4;
  word-break: break-word;
}

.tk-cust-person {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 13px;
  font-weight: 800;
  color: #111111;
}

.tk-privacy-note {
  font-size: 10px;
  color: #555555;
}

.tk-barcode-wrap {
  margin-top: 10px;
  text-align: center;
}

.tk-barcode-svg {
  width: 92%;
  height: 32px;
  display: block;
  margin: 0 auto;
}

.tk-barcode-text {
  margin-top: 2px;
  font-size: 10.5px;
  letter-spacing: 0.08em;
  color: #222222;
}

.tk-foot {
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed #333333;
  text-align: center;
  font-size: 10.5px;
  color: #333333;
}

.tk-foot-time {
  margin-top: 2px;
  font-size: 10px;
  color: #555555;
}
</style>
