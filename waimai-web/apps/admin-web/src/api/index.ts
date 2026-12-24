import { get, put, del, post } from '@waimai/shared';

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

export const apiDashboard = () => get('/admin/dashboard');

export const apiMerchants = (params: {
  auditStatus?: number;
  openStatus?: number;
  keyword?: string;
  sort?: string;
  page?: number;
  size?: number;
} = {}) => get('/admin/merchants', params);
export const apiAuditMerchant = (id: number, pass: boolean, remark?: string) => put(`/admin/merchants/${id}/audit`, { pass, remark });
export const apiMerchantDetail = (id: number) => get(`/admin/merchants/${id}/detail`);

export const apiUsers = (params: {
  role?: string;
  keyword?: string;
  status?: number;
  orderFilter?: string;
  sort?: string;
  page?: number;
  size?: number;
} = {}) => get('/admin/users', params);
export const apiUserDetail = (id: number) => get(`/admin/users/${id}/detail`);
export const apiUserStatus = (id: number, status: number) => put(`/admin/users/${id}/status`, null, { params: { status } });

export const apiRiders = (params: {
  auditStatus?: number;
  workStatus?: number;
  city?: string;
  keyword?: string;
  page?: number;
  size?: number;
} = {}) => get('/admin/riders', params);
export const apiRiderDetail = (id: number) => get(`/admin/riders/${id}/detail`);
export const apiAuditRider = (id: number, pass: boolean, remark?: string) =>
  put(`/admin/riders/${id}/audit`, { pass, ...(remark ? { remark } : {}) });

export const apiOrders = (params: {
  keyword?: string;
  status?: string;
  merchantId?: number;
  startDate?: string;
  endDate?: string;
  page?: number;
  size?: number;
} = {}) => get('/admin/orders', params);
export const apiOrderDetail = (id: number) => get(`/admin/orders/${id}/detail`);
export const apiRefund = (id: number) => put(`/admin/orders/${id}/refund`);

export const apiReviews = (params: {
  merchantId?: number;
  sentiment?: string;
  keyword?: string;
  rating?: number;
  page?: number;
  size?: number;
} = {}) => get('/admin/reviews', params);
export const apiDeleteReview = (id: number) => del(`/admin/reviews/${id}`);

export const apiBidCampaigns = (params: { status?: number; keyword?: string } = {}) =>
  get('/admin/bid-campaigns', params);
export const apiAuditCampaign = (id: number, pass: boolean) => put(`/admin/bid-campaigns/${id}/audit`, { pass });

// ---- 本周当选与下周竞选（按城市每城前 3 名） ----
export const apiBidHall = (city?: string) => get('/admin/hall', city ? { city } : {});
export const apiBidHallHistory = (city?: string) => get('/admin/hall/history', city ? { city } : {});
export const apiBidHallAnalytics = (days = 7, city?: string) =>
  get('/admin/hall/analytics', { days, ...(city ? { city } : {}) });

export const apiConfigs = () => get('/admin/config');
export const apiUpdateConfig = (key: string, configValue: string) => put(`/admin/config/${key}`, { configValue });

// ---- 收入结算 ----
export const apiIncomeOverview = () => get('/admin/income/overview');
export const apiIncomeMerchants = (page = 1, size = 10) => get('/admin/income/merchants', { page, size });

// ---- AI 模型池 ----
export const apiAiModels = () => get('/admin/ai-models');
export const apiSaveAiModel = (data: any) => post('/admin/ai-models', data);
export const apiDeleteAiModel = (id: number) => del(`/admin/ai-models/${id}`);
export const apiToggleAiModel = (id: number, enabled: number) =>
  put(`/admin/ai-models/${id}/enabled`, null, { params: { enabled } });
export const apiMoveAiModel = (id: number, direction: string) =>
  post(`/admin/ai-models/${id}/move`, null, { params: { direction } });
export const apiTestAiModel = (data: any) => post('/admin/ai-models/test', data);
export const apiTestAiModelById = (id: number) => post(`/admin/ai-models/${id}/test`);
/** 拉取该服务商当前可用的模型名列表 */
export const apiAiModelCatalog = (data: any) => post('/admin/ai-models/catalog', data);
/** 模型池运行状态：当前生效模型、各模型最近结果与冷却剩余 */
export const apiAiModelStatus = () => get('/admin/ai-models/status');

// ---- 店铺流量与转化分析 ----
export const apiTrafficOverview = (days = 7, merchantId?: number) =>
  get('/admin/traffic/overview', merchantId ? { days, merchantId } : { days });

// ---- 推荐引擎手动重算 ----
export const apiRecomputeRecommend = () => post<Record<string, any>>('/admin/recommend/recompute');

// ---- 对象存储（OSS 优先 + 本地兜底） ----
export const apiStorageStatus = () => get<Record<string, any>>('/admin/storage/status');
export const apiStorageSyncLocal = (overwrite = false) =>
  post<Record<string, any>>('/admin/storage/sync-local', null, { params: { overwrite } });

// ---- 平台日志、审计操作日志 & 推荐监控 ----
export const apiOperationLogs = (params: {
  action?: string;
  keyword?: string;
  startDate?: string;
  endDate?: string;
  page?: number;
  size?: number;
}) => get<Record<string, any>>('/admin/operation-logs', params);
export const apiPlatformLogs = (params: {
  keyword?: string;
  role?: string;
  module?: string;
  action?: string;
  result?: string;
  startDate?: string;
  endDate?: string;
  page?: number;
  size?: number;
}) => get<Record<string, any>>('/admin/platform-logs', params);
export const apiRecommendSourceStats = () => get<any[]>('/admin/recommend/source-stats');
export const apiRecommendFunnel = () => get<Record<string, any>>('/admin/recommend/funnel');

// ---- 平台公告管理 ----
export const apiAnnouncements = (params: {
  targetRole?: string;
  level?: string;
  status?: number;
  keyword?: string;
  page?: number;
  size?: number;
} = {}) => get('/admin/announcements', params);
export const apiCreateAnnouncement = (data: {
  title: string;
  content: string;
  targetRoles: string;
  level?: string;
  pinned?: number;
  status?: number;
}) => post('/admin/announcements', data);
export const apiUpdateAnnouncement = (id: number, data: {
  title?: string;
  content?: string;
  targetRoles?: string;
  level?: string;
  pinned?: number;
  status?: number;
}) => put(`/admin/announcements/${id}`, data);
export const apiAnnouncementStatus = (id: number, status: number) =>
  put(`/admin/announcements/${id}/status`, { status });
export const apiDeleteAnnouncement = (id: number) => del(`/admin/announcements/${id}`);
