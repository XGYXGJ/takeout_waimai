import { get, post, put, http, type Order, type Dish } from '@waimai/shared';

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

export const apiRegister = (data: { phone: string; password: string; nickname?: string; role: string }) =>
  post('/auth/register', data);

/** 图片上传（FormData），返回 { url } */
export const apiUpload = (file: File): Promise<{ url: string }> => {
  const fd = new FormData();
  fd.append('file', file);
  return http.post('/common/upload', fd, {
    headers: { 'Content-Type': 'multipart/form-data' },
  }) as unknown as Promise<{ url: string }>;
};

/** 商户经营分类选项 */
export const apiCategoryOptions = () => get('/merchant/category-options');

export const apiShopInfo = () => get('/merchant/shop/info');
export const apiUpdateShop = (data: any) => put('/merchant/shop', data);
export const apiDashboard = () => get('/merchant/dashboard');

export const apiCategories = () => get('/merchant/categories');
export const apiSaveCategory = (data: any) => post('/merchant/category', null, { params: data });
export const apiDeleteCategory = (id: number) => import('@waimai/shared').then((m) => m.del(`/merchant/category/${id}`));

export const apiDishes = (categoryId?: number) => get('/merchant/dishes', { categoryId });
export const apiSaveDish = (data: any) => post('/merchant/dish', data);
export const apiDishStatus = (id: number, status: number) => post(`/merchant/dish/${id}/status`, null, { params: { status } });

export const apiMerchantOrders = (status?: string, page = 1, size = 10, keyword?: string) =>
  get('/order/merchant', { status, page, size, ...(keyword ? { keyword } : {}) });
export const apiOrderDetail = (id: number) => get(`/order/${id}`);
export const apiAcceptOrder = (id: number) => post(`/order/${id}/accept`);
export const apiRejectOrder = (id: number, reason?: string) => post(`/order/${id}/reject`, null, { params: { reason } });
export const apiReadyOrder = (id: number) => post(`/order/${id}/ready`);

export const apiMerchantCoupons = () => get('/merchant/coupons');
export const apiCreateCoupon = (data: any) => post('/merchant/coupon', data);
export const apiOffCoupon = (id: number) => post(`/merchant/coupon/${id}/off`);

export const apiBidRules = () => get('/merchant/bid/rules');
export const apiBidWallet = () => get('/merchant/bid/wallet');
export const apiBidRecharge = (amount: number, remark?: string) => post('/merchant/bid/recharge', { amount, remark });
export const apiCampaigns = () => get('/merchant/campaigns');
export const apiCreateCampaign = (data: any) => post('/merchant/campaign', data);
export const apiUpdateCampaign = (id: number, data: any) => put(`/merchant/campaign/${id}`, data);
export const apiCampaignStatus = (id: number, status: number) => post(`/merchant/campaign/${id}/status`, null, { params: { status } });
export const apiCampaignLogs = (
  id: number,
  params: { days?: number; purchased?: string; page?: number; size?: number } = {},
) => get(`/merchant/campaign/${id}/logs`, params);

/* ---------- 平台公告与登录必读弹窗 ---------- */
export const apiAnnouncements = () => get('/announcements');
export const apiPendingAnnouncements = () => get('/announcements/pending-popup');
export const apiAckAnnouncement = (id: number, dismissPopup: boolean) => post(`/announcements/${id}/ack`, { dismissPopup });
export const apiReadAllAnnouncements = () => post('/announcements/read-all');

/* ---------- 竞价大厅（每周 3 个首页星选位，价高者得） ---------- */
export const apiBidHall = () => get('/merchant/hall');
export const apiBidHallOffer = (amount: number) => post('/merchant/hall/offer', { amount });
export const apiBidHallShowcase = (dishIds: number[]) => post('/merchant/hall/showcase', { dishIds });
export const apiBidHallAnalytics = (days = 7) => get('/merchant/hall/analytics', { days });

export const apiForecast = () => get('/merchant/forecast');
export const apiTrafficOverview = (days = 7) => get('/merchant/traffic/overview', { days });

export const apiReviews = () => get('/review/my');
export const apiMerchantReviews = (merchantId: number) => get(`/review/merchant/${merchantId}`);
export const apiMerchantManageReviews = (params: { filter?: string; rating?: number; page?: number; size?: number } = {}) =>
  get('/merchant/reviews', params);
export const apiReplyReview = (reviewId: number, reply: string) => post(`/review/${reviewId}/reply`, null, { params: { reply } });

/* ---------- 顾客会话 / 售后工单 ---------- */
export const apiImSessions = () => get('/merchant/im/sessions');
export const apiImMarkAllRead = () => post('/merchant/im/sessions/read-all');
export const apiImMessages = (sessionId: number, sinceId?: number) =>
  get(`/merchant/im/session/${sessionId}/messages`, sinceId ? { sinceId } : {});
export const apiImSend = (sessionId: number, data: any) => post(`/merchant/im/session/${sessionId}/send`, data);
export const apiImTickets = (status?: string) => get('/merchant/im/tickets', status ? { status } : {});
export const apiImHandleTicket = (id: number, action: string, reply: string) =>
  post(`/merchant/im/ticket/${id}/handle`, { action, reply });

/* ---------- 商家统一钱包与扫码收银台 ---------- */
export const apiMerchantWallet = () => get('/merchant/wallet');
export const apiMerchantWalletLedgers = (params: {
  bizType?: string;
  direction?: string;
  page?: number;
  size?: number;
} = {}) => get('/merchant/wallet/ledgers', params);
export const apiMerchantWalletTrades = (limit = 20) => get('/merchant/wallet/trades', { limit });
export const apiMerchantWalletRecharge = (data: { amount: number; bizType?: string; remark?: string }) =>
  post('/merchant/wallet/recharge', data);
export const apiMerchantWalletWithdraw = (data: { amount: number }) =>
  post('/merchant/wallet/withdraw', data);
export const apiMerchantWalletCancelTrade = (tradeNo: string) =>
  post(`/merchant/wallet/trade/${tradeNo}/cancel`);
export const apiPayTradeStatus = (tradeNo: string) => get(`/pay/trade/${tradeNo}`);
export const apiPayMockNotify = (tradeNo: string) => post('/pay/mock/notify', { tradeNo });
