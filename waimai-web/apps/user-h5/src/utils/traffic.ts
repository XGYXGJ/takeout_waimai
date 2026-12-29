import { BASE_URL, getToken, post } from '@waimai/shared';

export type TrafficSource =
  | 'HOME_HALL'
  | 'STAR_HALL'
  | 'SEARCH'
  | 'SEARCH_AD'
  | 'RECOMMEND'
  | 'AI_CHAT'
  | 'DIRECT';

const VISITOR_KEY = 'wm_visitor_id';
const SOURCE_PREFIX = 'wm_shop_source_';
const AD_LOG_PREFIX = 'wm_ad_log_';
const AD_LOG_TTL_MS = 2 * 60 * 60 * 1000;

/** 记住从搜索推广点进该店铺的 bid_log.id（2 小时内有效，用于累加在店停留时长） */
export function rememberAdClickLog(merchantId: number, logId?: number | null) {
  if (!merchantId || !logId || logId <= 0) return;
  try {
    sessionStorage.setItem(
      AD_LOG_PREFIX + merchantId,
      JSON.stringify({ logId: Number(logId), ts: Date.now() }),
    );
  } catch {
    /* ignore */
  }
}

export function getActiveAdClickLogId(merchantId: number): number | null {
  if (!merchantId) return null;
  try {
    const raw = sessionStorage.getItem(AD_LOG_PREFIX + merchantId);
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    if (!parsed?.logId || !parsed?.ts) return null;
    if (Date.now() - Number(parsed.ts) > AD_LOG_TTL_MS) {
      sessionStorage.removeItem(AD_LOG_PREFIX + merchantId);
      return null;
    }
    return Number(parsed.logId);
  } catch {
    return null;
  }
}

/** 静默上报本次广告点击进店的页面停留秒数（采用 keepalive 防离开/切后台丢包） */
export function reportAdStay(merchantId: number, staySeconds: number) {
  const secs = Math.floor(Number(staySeconds || 0));
  if (!merchantId || secs < 1) return;
  const logId = getActiveAdClickLogId(merchantId);
  if (!logId) return;
  const payload = JSON.stringify({
    logId,
    staySeconds: Math.min(secs, 1800),
    visitorKey: getVisitorKey(),
  });
  const headers: Record<string, string> = { 'Content-Type': 'application/json' };
  const token = getToken();
  if (token) headers.Authorization = `Bearer ${token}`;
  try {
    fetch(`${BASE_URL}/common/ad-stay`, {
      method: 'POST',
      headers,
      body: payload,
      keepalive: true,
    }).catch(() => {});
  } catch {
    /* ignore */
  }
}

/** 持久化匿名访客标识（用于未登录时统计曝光/进店 UV） */
export function getVisitorKey(): string {
  try {
    let id = localStorage.getItem(VISITOR_KEY);
    if (!id) {
      id = 'v_' + Date.now().toString(36) + '_' + Math.random().toString(36).slice(2, 10);
      localStorage.setItem(VISITOR_KEY, id);
    }
    return id;
  } catch {
    return 'v_anon';
  }
}

export function normalizeSource(raw?: unknown): TrafficSource {
  const s = String(raw || '').trim().toUpperCase();
  const valid: TrafficSource[] = [
    'HOME_HALL', 'STAR_HALL', 'SEARCH', 'SEARCH_AD', 'RECOMMEND', 'AI_CHAT', 'DIRECT',
  ];
  return (valid.includes(s as TrafficSource) ? s : 'DIRECT') as TrafficSource;
}

/** 记住某店铺最近一次进店渠道（用于跳转购物车下单时归因） */
export function rememberShopSource(merchantId: number, source: TrafficSource) {
  if (!merchantId) return;
  try {
    sessionStorage.setItem(SOURCE_PREFIX + merchantId, source);
  } catch {
    /* ignore */
  }
}

export function getShopSource(merchantId: number): TrafficSource {
  if (!merchantId) return 'DIRECT';
  try {
    return normalizeSource(sessionStorage.getItem(SOURCE_PREFIX + merchantId));
  } catch {
    return 'DIRECT';
  }
}

/** 静默上报单条流量事件（失败不影响主流程） */
export function trackTrafficEvent(payload: {
  merchantId: number;
  eventType: 'IMPRESSION' | 'ENTER' | 'CART_ADD';
  source?: TrafficSource;
  dishId?: number;
}) {
  if (!payload.merchantId || payload.merchantId <= 0) return;
  post('/traffic/track', {
    visitorKey: getVisitorKey(),
    merchantId: payload.merchantId,
    eventType: payload.eventType,
    source: payload.source || 'DIRECT',
    dishId: payload.dishId,
  }).catch(() => {});
}

/** 批量上报店外曝光事件（按 merchantId+source 去重） */
export function trackImpressions(items: { merchantId: number; source: TrafficSource }[]) {
  if (!items || !items.length) return;
  const seen = new Set<string>();
  const events: { merchantId: number; eventType: 'IMPRESSION'; source: TrafficSource }[] = [];
  for (const it of items) {
    const mid = Number(it.merchantId);
    if (!mid || mid <= 0) continue;
    const key = `${mid}:${it.source}`;
    if (seen.has(key)) continue;
    seen.add(key);
    events.push({ merchantId: mid, eventType: 'IMPRESSION', source: it.source });
  }
  if (!events.length) return;
  post('/traffic/track', {
    visitorKey: getVisitorKey(),
    events,
  }).catch(() => {});
}
