// 展示层格式化与四端通用辅助函数

/**
 * 后端 LocalDateTime 序列化为 ISO-8601（如 2026-10-05T22:36:41），这里统一格式化为紧凑可读时间。
 */
export function formatDateTime(input?: string | number | Date | null): string {
  if (input === null || input === undefined || input === '') return '';
  const normalized = typeof input === 'string' && /^\d{4}-\d{2}-\d{2} /.test(input.trim())
    ? input.trim().replace(' ', 'T')
    : input;
  const d = normalized instanceof Date ? normalized : new Date(normalized);
  if (Number.isNaN(d.getTime())) return String(input);
  const p = (n: number) => String(n).padStart(2, '0');
  const nowYear = new Date().getFullYear();
  const md = `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
  return d.getFullYear() === nowYear ? md : `${d.getFullYear()}-${md}`;
}

/** 金额带 ¥ 符号：¥12.30；空值统一显示 ¥0.00 */
export function formatMoney(v?: number | string | null): string {
  const n = typeof v === 'string' ? Number(v) : v;
  if (n === null || n === undefined || Number.isNaN(n)) return '¥0.00';
  return `¥${n.toFixed(2)}`;
}

/** 纯两位小数金额（不含 ¥）：12.30 */
export function fixedMoney(v?: number | string | null): string {
  const n = Number(v || 0);
  return Number.isFinite(n) ? n.toFixed(2) : '0.00';
}

/** 去末尾多余 0 的紧凑金额：15.00 -> "15"，12.50 -> "12.5" */
export function trimMoney(v?: number | string | null): string {
  const n = Number(v ?? 0);
  if (!Number.isFinite(n)) return '0';
  return Number.isInteger(n) ? String(n) : n.toFixed(2).replace(/\.?0+$/, '');
}

/** 解析逗号分隔或数组形式的图片 URL 列表 */
export function parseImageList(raw?: string | string[] | null): string[] {
  if (!raw) return [];
  if (Array.isArray(raw)) return raw.map((x) => String(x || '').trim()).filter(Boolean);
  return String(raw).split(',').map((s) => s.trim()).filter(Boolean);
}

/** 判断当前文档是否处于暗色模式 */
export function isDarkDocument(): boolean {
  return typeof document !== 'undefined' && (
    document.documentElement.getAttribute('data-theme') === 'dark'
    || document.documentElement.classList.contains('dark')
  );
}

/** 四端统一订单状态中文映射 */
export const ORDER_STATUS_LABELS: Record<string, string> = {
  PENDING_PAYMENT: '待支付',
  PAID: '待接单',
  ACCEPTED: '商家备餐中',
  WAITING_PICKUP: '待取餐',
  DELIVERING: '配送中',
  DELIVERED: '已送达',
  CANCELLED: '已取消',
  REFUNDED: '已退款',
};

export function orderStatusLabel(status?: string | null): string {
  if (!status) return '-';
  return ORDER_STATUS_LABELS[status] || status;
}

/** 通用 CSV 报表导出（带 UTF-8 BOM + CSV 公式注入防护，Windows Excel 直接双击打开无中文乱码） */
export function exportCsv(filename: string, headers: string[], rows: Array<Array<unknown>>): void {
  const escapeCell = (val: unknown): string => {
    let s = val === null || val === undefined ? '' : String(val);
    const trimmed = s.trimStart();
    if (
      /^[\t\r\n]/.test(s)
      || /^[=+@]/.test(trimmed)
      || (/^-/.test(trimmed) && !/^-\d+(\.\d+)?$/.test(trimmed.trim()))
    ) {
      s = `'${s}`;
    }
    if (/[",\r\n]/.test(s)) {
      return '"' + s.replace(/"/g, '""') + '"';
    }
    return s;
  };
  const lines = [headers.map(escapeCell).join(',')];
  for (const row of rows) {
    lines.push(row.map(escapeCell).join(','));
  }
  const blob = new Blob(['\uFEFF' + lines.join('\r\n')], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename.endsWith('.csv') ? filename : `${filename}.csv`;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  URL.revokeObjectURL(url);
}
