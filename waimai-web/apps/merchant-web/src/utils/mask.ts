/**
 * 顾客/骑手隐私信息中间星号脱敏工具（用于外卖小票打印与订单详情防泄露）
 */

/**
 * 姓名中间星号脱敏：
 * - 1 字：*
 * - 2 字：首字 + *（如 张伟 -> 张*）
 * - 3 字及以上：首字 + 中间全部 * + 尾字（如 黄志明 -> 黄*明，欧阳娜娜 -> 欧**娜）
 */
export function maskPersonName(raw?: string | null): string {
  const s = String(raw || '').trim();
  if (!s) return '匿名顾客';
  const chars = Array.from(s);
  if (chars.length === 1) return '*';
  if (chars.length === 2) return `${chars[0]}*`;
  return `${chars[0]}${'*'.repeat(chars.length - 2)}${chars[chars.length - 1]}`;
}

/**
 * 手机号中间星号脱敏：
 * - 11 位标准手机号：138****0001
 * - 7~10 位号码：保留前 3 位与后 2 位，中间星号
 * - 3~6 位短号码：保留首尾，中间星号
 */
export function maskPhoneNumber(raw?: string | null): string {
  const s = String(raw || '').trim();
  if (!s) return '暂无电话';
  const digits = s.replace(/[\s-]+/g, '').replace(/^\+?86/, '');
  if (digits.length >= 11) {
    return `${digits.slice(0, 3)}****${digits.slice(-4)}`;
  }
  if (digits.length >= 7) {
    const mid = Math.max(2, digits.length - 5);
    return `${digits.slice(0, 3)}${'*'.repeat(mid)}${digits.slice(-2)}`;
  }
  if (digits.length >= 3) {
    return `${digits[0]}${'*'.repeat(digits.length - 2)}${digits[digits.length - 1]}`;
  }
  return '***';
}
