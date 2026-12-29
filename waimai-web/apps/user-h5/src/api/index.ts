import { get, post, put, del, fetchWithAuth, type Merchant, type Dish, type Order, type RecommendItem, type Address, type CartItem, type Coupon } from '@waimai/shared';

// 认证
// remember=true 时后端签发 30 天有效期的 refresh token（「30 天免登录」）
export const apiLogin = (
  phone: string,
  password: string,
  remember = false,
  captchaId?: string,
  captchaCode?: string
) =>
  post<{ accessToken: string; refreshToken: string }>('/auth/login', {
    phone,
    password,
    remember,
    ...(captchaId ? { captchaId, captchaCode } : {}),
  });
export const apiRegister = (data: any) => post('/auth/register', data);
export const apiMe = () => get('/auth/me');
export const apiUpdateProfile = (data: {
  nickname?: string;
  avatar?: string;
  oldPassword?: string;
  newPassword?: string;
}) => put('/user/profile', data);

// 首页/商家
export const apiHome = (lng?: number, lat?: number) => get('/merchant/home', { lng, lat });
export const apiMerchantList = (params: any) => get('/merchant/list', params);
export const apiMerchantDetail = (id: number) => get(`/merchant/${id}`);
export const apiDishDetail = (dishId: number) => get(`/merchant/dish/${dishId}`);
export const apiSearchDishes = (keyword: string) => get('/merchant/search-dishes', { keyword });

// 推荐
export const apiDailyRecommend = (lng?: number, lat?: number) => get('/recommend/daily', { lng, lat });
export const apiRecommendPreference = (tags: string[]) => post('/recommend/preference', { tags });
export const apiRecommendFeedback = (logId: number, action: 'click' | 'order' = 'click') =>
  post('/recommend/feedback', { logId, action });

// 本周星选（按当前城市返回本周当选前 3 名，含店铺照片与招牌菜）
export const apiHallWinners = (lng?: number, lat?: number, city?: string) =>
  get<{ weekKey?: string; city?: string; slots?: number; winners?: any[] }>('/merchant/hall/winners', {
    lng,
    lat,
    ...(city ? { city } : {}),
  });
// 竞价广告点击回传（CPC 扣费，返回 logId 供后续在店停留时长上报）
export const apiAdClick = (campaignId: number, position?: number, visitorKey?: string) =>
  post<{ logId?: number }>('/common/ad-click', null, { params: { campaignId, position, visitorKey } });

// 购物车（支持按店铺隔离查询/清空；不传 merchantId 时返回全量与按店分组 groups）
export interface CartMerchantGroup {
  merchantId: number;
  merchantName: string;
  logo?: string | null;
  openStatus: number;
  minOrderAmount: number;
  deliveryFee: number;
  packageFee: number;
  totalQty: number;
  dishAmount: number;
  items: CartItem[];
}
export const apiCartList = (merchantId?: number) =>
  get<{
    records: CartItem[];
    groups?: CartMerchantGroup[];
    totalCount?: number;
    merchantId?: number;
    merchantName?: string;
    openStatus?: number;
    minOrderAmount?: number;
    deliveryFee?: number;
    packageFee?: number;
  }>('/cart', merchantId ? { merchantId } : {});
export const apiCartAdd = (dishId: number, quantity = 1, specText?: string) =>
  post('/cart/add', null, { params: specText ? { dishId, quantity, specText } : { dishId, quantity } });
export const apiCartUpdate = (dishId: number, quantity: number, specText?: string) =>
  post('/cart/update', null, { params: specText ? { dishId, quantity, specText } : { dishId, quantity } });
export const apiCartClear = (merchantId?: number) =>
  del('/cart/clear', merchantId ? { params: { merchantId } } : undefined);

// 订单
// 配送费按「商家 → 收货地址」的距离动态计算，所以传 addressId 才能拿到真实配送费
export const apiOrderPreview = (merchantId: number, addressId?: number) => get('/order/preview', { merchantId, addressId });
export const apiOrderCreate = (data: any) => post<Order>('/order', data);
// 支付：创建支付单，返回 { tradeNo, payAmount, payUrl }（payUrl 为扫码收银台地址），
// 订单状态由网关回调（/pay/mock/notify）驱动，不再由本接口直接迁移
export const apiOrderPay = (id: number) => post<{ tradeNo: string; payAmount: number; payUrl: string }>(`/order/${id}/pay`);
export const apiOrderCancel = (id: number) => post(`/order/${id}/cancel`);
export const apiMyOrders = (status?: string, page = 1, size = 10, keyword?: string) =>
  get('/order/my', { status, page, size, ...(keyword ? { keyword } : {}) });
export const apiOrderDetail = (id: number) => get(`/order/${id}`);

// 支付（模拟网关）
// 模拟网关异步通知：收银台页（任何人）访问后触发，后端幂等
export const apiPayNotify = (tradeNo: string) => post('/pay/mock/notify', { tradeNo });
// 按流水号查支付凭证（收银台匿名场景）
export const apiPayTrade = (tradeNo: string) => get<{ tradeNo: string; status: string; orderNo: string; amount: number; failReason?: string }>(`/pay/trade/${tradeNo}`);
// 按订单查支付凭证（支付页轮询，需登录）
export const apiPayStatus = (orderId: number) => get<{ tradeNo: string; status: string }>(`/pay/order/${orderId}`);

// 地址
export const apiAddresses = () => get<Address[]>('/user/addresses');
export const apiAddressSave = (data: any) => post('/user/address', data);
export const apiAddressDelete = (id: number) => del(`/user/address/${id}`);
export const apiAddressDefault = (id: number) => post(`/user/address/${id}/default`);

// 收藏（店铺 + 菜品）
export const apiFavorites = () => get('/user/favorites');
export const apiToggleFavorite = (merchantId: number) => post(`/user/favorite/${merchantId}`);
export const apiToggleDishFavorite = (dishId: number) => post(`/user/favorite/dish/${dishId}`);
export const apiFavoriteStatus = (merchantId: number) => get('/user/favorite/status', { merchantId });

// 优惠券
export const apiCouponHall = () => get('/coupon/hall');
export const apiReceiveCoupon = (id: number) => post(`/coupon/${id}/receive`);
export const apiMyCoupons = (status?: number) => get('/coupon/my', { status });
export const apiUsableCoupons = (merchantId: number, dishAmount: number) => get('/coupon/usable', { merchantId, dishAmount });

// 评价
export const apiSubmitReview = (orderId: number, data: any) => post(`/review/${orderId}`, data);
export const apiMerchantReviews = (merchantId: number) => get(`/review/merchant/${merchantId}`);

// AI 客服（支持 Function Calling 动态卡片与二次确认）
export interface AiCardAction {
  label: string;
  url?: string;
  tool?: string;
  args?: Record<string, any>;
  style?: 'primary' | 'danger' | 'default' | string;
  confirmText?: string;
}

export interface AiCardData {
  cardType: string;
  title?: string;
  subtitle?: string;
  data?: Record<string, any>;
  actions?: AiCardAction[];
  timestamp?: number;
}

export interface AiPendingConfirmation {
  toolName: string;
  label: string;
  args: Record<string, any>;
  confirmText: string;
}

export interface AiChatResponse {
  reply: string;
  intent: string;
  degraded: boolean;
  cards?: AiCardData[];
  pendingConfirmations?: AiPendingConfirmation[];
  toolCalls?: { toolName: string; success: boolean; errorCode?: string }[];
}

export interface AiToolExecuteResponse {
  success: boolean;
  data?: any;
  card?: AiCardData;
  message?: string;
  errorCode?: string;
}

export const apiChat = (content: string, location?: { lng?: number; lat?: number }) =>
  post<AiChatResponse>('/ai/chat', { content, lng: location?.lng, lat: location?.lat }, { timeout: 60000 });

export interface AiChatStreamHandlers {
  onStatus?: (text: string) => void;
  onTool?: (trace: { toolName: string; success: boolean; errorCode?: string }) => void;
  onCard?: (card: AiCardData) => void;
  onConfirm?: (confirm: AiPendingConfirmation) => void;
  onDelta?: (text: string) => void;
  onDone?: (payload: AiChatResponse) => void;
  onError?: (message: string) => void;
}

/**
 * 基于 fetch + ReadableStream 的 AI 混合 SSE 流式请求（携带 Authorization: Bearer，401 自动续期或跳登录）。
 */
export async function apiChatStream(
  content: string,
  location: { lng?: number; lat?: number } | undefined,
  handlers: AiChatStreamHandlers,
  signal?: AbortSignal,
): Promise<void> {
  const resp = await fetchWithAuth('/ai/chat/stream', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      'Cache-Control': 'no-cache',
    },
    body: JSON.stringify({ content, lng: location?.lng, lat: location?.lat }),
    signal,
  });

  if (!resp.ok) {
    let msg = `请求失败 (${resp.status})`;
    try {
      const txt = await resp.text();
      const parsed = JSON.parse(txt);
      if (parsed?.msg) msg = parsed.msg;
    } catch {
      /* 忽略非 JSON 错误体 */
    }
    throw new Error(msg);
  }

  if (!resp.body) {
    throw new Error('当前浏览器不支持流式响应');
  }

  const reader = resp.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';

  const dispatchFrame = (rawFrame: string) => {
    const lines = rawFrame.split('\n');
    let eventName = 'message';
    const dataLines: string[] = [];
    for (const rawLine of lines) {
      const line = rawLine.trimEnd();
      if (!line || line.startsWith(':')) continue;
      if (line.startsWith('event:')) {
        eventName = line.slice(6).trim();
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trimStart());
      }
    }
    if (!dataLines.length) return;
    const rawData = dataLines.join('\n');
    let parsed: any = rawData;
    try {
      parsed = JSON.parse(rawData);
    } catch {
      /* 纯文本 data 兜底 */
    }
    switch (eventName) {
      case 'status':
        handlers.onStatus?.(typeof parsed === 'string' ? parsed : parsed?.text || '');
        break;
      case 'tool':
        if (parsed && typeof parsed === 'object') handlers.onTool?.(parsed);
        break;
      case 'card':
        if (parsed && typeof parsed === 'object') handlers.onCard?.(parsed);
        break;
      case 'confirm':
        if (parsed && typeof parsed === 'object') handlers.onConfirm?.(parsed);
        break;
      case 'delta':
        handlers.onDelta?.(typeof parsed === 'string' ? parsed : parsed?.text || '');
        break;
      case 'done':
        if (parsed && typeof parsed === 'object') handlers.onDone?.(parsed);
        break;
      case 'error':
        handlers.onError?.(typeof parsed === 'string' ? parsed : parsed?.message || '流式输出异常');
        break;
      default:
        break;
    }
  };

  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n');
    let sepIdx: number;
    while ((sepIdx = buffer.indexOf('\n\n')) !== -1) {
      const frame = buffer.slice(0, sepIdx);
      buffer = buffer.slice(sepIdx + 2);
      if (frame.trim()) dispatchFrame(frame);
    }
  }
  const rest = (buffer + decoder.decode()).trim();
  if (rest) dispatchFrame(rest);
}

export interface AiHistoryItem {
  id: number;
  role: 'user' | 'assistant';
  content: string;
  cards?: AiCardData[];
  createdAt?: string;
}

export const apiAiHistory = (limit = 60) =>
  get<AiHistoryItem[]>('/ai/history', { limit });

export const apiAiClearHistory = () => del('/ai/history');

export const apiAiToolExecute = (toolName: string, args: Record<string, any> = {}, confirmed = false) =>
  post<AiToolExecuteResponse>('/ai/tool/execute', { toolName, args, confirmed });

// 图片上传（会话凭证、工单图片）
export const apiUpload = async (file: File): Promise<string> => {
  const fd = new FormData();
  fd.append('file', file);
  const res: any = await post('/common/upload', fd, {
    headers: { 'Content-Type': 'multipart/form-data' },
  });
  return res?.url || '';
};

// 订单会话（用户 ↔ 商家 ↔ 骑手）
export const apiImSessions = () => get('/im/sessions');
export const apiImMarkAllRead = () => post('/im/sessions/read-all');
export const apiImOpen = (orderId: number) => post('/im/session/open', { orderId });
export const apiImMessages = (sessionId: number, sinceId?: number) =>
  get(`/im/session/${sessionId}/messages`, sinceId ? { sinceId } : {});
export const apiImSend = (sessionId: number, data: any) => post(`/im/session/${sessionId}/send`, data);
export const apiImTicketCreate = (sessionId: number, data: any) =>
  post(`/im/session/${sessionId}/ticket`, data);
export const apiImTickets = () => get('/im/tickets');

// 通知
export const apiNotifications = (page = 1, size = 20) => get('/notification', { page, size });
export const apiReadAll = () => post('/notification/read-all');

// 搜索
export const apiSaveSearch = (keyword: string) => post('/user/search', null, { params: { keyword } });
export const apiSearchHistory = () => get('/user/search-history');

// 平台公告箱
export const apiAnnouncements = () => get('/announcements');
export const apiAckAnnouncement = (id: number, dismissPopup = false) =>
  post(`/announcements/${id}/ack`, { dismissPopup });
export const apiReadAllAnnouncements = () => post('/announcements/read-all');
