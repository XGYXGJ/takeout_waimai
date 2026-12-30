// axios 封装：自动带 token、token 过期判断、refresh 自动续期、401 跳登录、统一解包 R 结构
import axios, { type AxiosRequestConfig } from 'axios';
import type { R } from './types';

/** 按子路径隔离四端本地存储命名空间：根路径保持 waimai_*，子路径 /rider/ /merchant/ /admin/ 各自隔离防同域互踢 */
export function storageKey(suffix: string): string {
  const raw = ((import.meta as any)?.env?.BASE_URL || '/') as string;
  const ns = raw.replace(/^\/+|\/+$/g, '').replace(/[^a-zA-Z0-9_-]/g, '_');
  return ns ? `waimai_${ns}_${suffix}` : `waimai_${suffix}`;
}

const TOKEN_KEY = storageKey('token');
const REFRESH_KEY = storageKey('refresh_token');
const REDIRECT_KEY = storageKey('redirect');

export const getToken = () => localStorage.getItem(TOKEN_KEY);
export const setToken = (t: string) => localStorage.setItem(TOKEN_KEY, t);
export const clearToken = () => localStorage.removeItem(TOKEN_KEY);

export const getRefreshToken = () => localStorage.getItem(REFRESH_KEY);
export const setRefreshToken = (t: string) => localStorage.setItem(REFRESH_KEY, t);
export const clearRefreshToken = () => localStorage.removeItem(REFRESH_KEY);

/** 登录成功后同时保存 access + refresh token */
export const setAuth = (accessToken: string, refreshToken?: string) => {
  setToken(accessToken);
  if (refreshToken) setRefreshToken(refreshToken);
};

export const clearAuth = () => {
  clearToken();
  clearRefreshToken();
};

export const getRedirect = () => localStorage.getItem(REDIRECT_KEY);
export const setRedirect = (path: string) => localStorage.setItem(REDIRECT_KEY, path);
export const clearRedirect = () => localStorage.removeItem(REDIRECT_KEY);

/** 读取并消费登录前记录的回跳路径，避免滞留影响下次登录 */
export function consumeRedirect(): string | null {
  const p = getRedirect();
  clearRedirect();
  if (!p || p.startsWith('/login')) return null;
  return p;
}

/** 解析 JWT payload，返回 { exp, role, sub, ... }；解析失败返回 null */
export function parseJwt(token: string | null): { exp?: number; role?: string; sub?: string } | null {
  if (!token) return null;
  try {
    const part = token.split('.')[1];
    if (!part) return null;
    const base64 = part.replace(/-/g, '+').replace(/_/g, '/');
    const json = decodeURIComponent(
      atob(base64)
        .split('')
        .map((c) => '%' + ('00' + c.charCodeAt(0).toString(16)).slice(-2))
        .join('')
    );
    return JSON.parse(json);
  } catch {
    return null;
  }
}

/** token 是否已过期（无 token 视为已过期） */
export function isTokenExpired(token: string | null): boolean {
  const payload = parseJwt(token);
  if (!payload || !payload.exp) return true;
  return payload.exp * 1000 <= Date.now();
}

/** access token 剩余有效期不足该值时提前续期，避免「用着用着突然 401」 */
const REFRESH_SKEW_MS = 5 * 60 * 1000;

/** token 是否即将过期（剩余不足 skewMs；无 token 视为即将过期） */
export function isTokenExpiringSoon(token: string | null, skewMs = REFRESH_SKEW_MS): boolean {
  const payload = parseJwt(token);
  if (!payload || !payload.exp) return true;
  return payload.exp * 1000 - Date.now() <= skewMs;
}

/** refresh token 是否仍在有效期内（决定还能不能静默续期） */
export function isRefreshValid(): boolean {
  const rt = getRefreshToken();
  if (!rt) return false;
  const payload = parseJwt(rt);
  return !!payload?.exp && payload.exp * 1000 > Date.now();
}

/**
 * 本地会话是否仍然可用：access token 未过期，或 refresh token 尚未过期（可由拦截器静默续期）。
 * 路由守卫必须用它 —— 只判断 access token 会在 2 小时后误杀 7/30 天的登录态，
 * 并且 clearAuth() 会把 refresh token 一起销毁，导致永远无法续期。
 */
export function hasValidSession(): boolean {
  const token = getToken();
  if (token && !isTokenExpired(token)) return true;
  return isRefreshValid();
}

/** 读取当前有效会话（access 或 refresh token）中的角色标识 */
export function getSessionRole(): string | null {
  const token = getToken();
  if (token && !isTokenExpired(token)) {
    return parseJwt(token)?.role || null;
  }
  const rt = getRefreshToken();
  if (rt && isRefreshValid()) {
    return parseJwt(rt)?.role || null;
  }
  return null;
}

/** 当前是否拥有有效会话且角色与当前端匹配 */
export function hasRoleSession(expectedRole: string): boolean {
  if (!hasValidSession()) return false;
  const role = getSessionRole();
  return !!role && role.toUpperCase() === expectedRole.toUpperCase();
}

export const BASE_URL = import.meta.env.VITE_API_BASE || '/api';

const instance = axios.create({ baseURL: BASE_URL, timeout: 15000 });

/** 刷新中的 Promise，避免并发重复刷新 */
let refreshing: Promise<string | null> | null = null;

/** 用 refresh token 换新的 access token；失败返回 null */
async function doRefresh(): Promise<string | null> {
  const rt = getRefreshToken();
  if (!rt) return null;
  try {
    const resp = await axios.post<{ accessToken: string; refreshToken?: string }>(
      `${BASE_URL}/auth/refresh`,
      { refreshToken: rt },
      { timeout: 10000 }
    );
    const data = resp.data?.data ?? resp.data;
    const newAt = (data as any)?.accessToken;
    if (newAt) {
      setToken(newAt);
      if ((data as any)?.refreshToken) setRefreshToken((data as any).refreshToken);
      return newAt;
    }
    return null;
  } catch {
    return null;
  }
}

/**
 * 确保拿到可用的 access token。
 * @param force true = 即使当前 token 还没过期也去换一个新的（提前续期 / 401 重试用）
 * @param allowStaleFallback 刷新失败时是否允许回退到尚未 exp 过期的旧 token（401 重试时必须为 false，防被吊销 token 无效重放）
 * @param failedToken 触发 401 的原请求所携带的旧 token；若当前存储中已存在不同的有效新 token，直接复用不二次刷新，防撞黑名单
 */
export async function ensureFreshToken(
  force = false,
  allowStaleFallback = true,
  failedToken?: string | null
): Promise<string | null> {
  const token = getToken();
  if (failedToken && token && token !== failedToken && !isTokenExpired(token)) {
    return token;
  }
  if (!force && token && !isTokenExpired(token)) return token;
  // 需要刷新 → 复用同一个 Promise，避免并发重复刷新
  if (!refreshing) {
    refreshing = doRefresh().finally(() => {
      refreshing = null;
    });
  }
  const fresh = await refreshing;
  if (fresh) return fresh;
  // 并发场景下兜底再读一次存储（可能其他标签页/请求刚刷新完）
  const latest = getToken();
  if (failedToken && latest && latest !== failedToken && !isTokenExpired(latest)) {
    return latest;
  }
  if (!allowStaleFallback) return null;
  // 提前续期失败：只要原 token 还没过期就先用着，避免把「其实还能用」的会话直接踢掉
  return token && !isTokenExpired(token) ? token : null;
}

function extractBearerToken(headers: any): string | null {
  if (!headers) return null;
  let raw: unknown = null;
  if (typeof headers.get === 'function') {
    raw = headers.get('Authorization') || headers.get('authorization');
  } else {
    raw = headers.Authorization || headers.authorization;
  }
  if (typeof raw !== 'string') return null;
  const trimmed = raw.trim();
  return trimmed.toLowerCase().startsWith('bearer ') ? trimmed.slice(7).trim() : null;
}

function isAnonymousPage(): boolean {
  const p = window.location.pathname || '';
  return (
    p.includes('/pay/cashier') ||
    p === '/login' ||
    p.endsWith('/login') ||
    p === '/coupon-hall' ||
    p.endsWith('/coupon-hall') ||
    p === '/star-hall' ||
    p.endsWith('/star-hall')
  );
}

instance.interceptors.request.use(async (config) => {
  const token = getToken();
  if (!token) {
    // 缺 accessToken 但仍持有有效 refreshToken（非匿名页）→ 自动静默续期
    if (!isAnonymousPage() && isRefreshValid()) {
      const fresh = await ensureFreshToken(true, false);
      if (fresh) {
        config.headers.Authorization = `Bearer ${fresh}`;
      }
    }
    return config;
  }
  // 匿名扫码收银台等公开页不携带已过期的旧 token，也不因旧 token 失效把用户踢去登录
  if (isAnonymousPage() && isTokenExpired(token)) {
    clearAuth();
    return config;
  }
  // 已过期、或即将过期（不足 5 分钟）→ 先静默续期，避免请求途中失效
  if (isTokenExpired(token) || isTokenExpiringSoon(token)) {
    const fresh = await ensureFreshToken(true, true);
    if (fresh) {
      config.headers.Authorization = `Bearer ${fresh}`;
    } else if (isTokenExpired(token)) {
      // 真的续不上了 → 清除登录态并跳登录页
      clearAuth();
      redirectToLogin();
      return Promise.reject(new Error('登录已过期，请重新登录'));
    } else {
      // 续期失败但原 token 还没过期：先用着，不掉线
      config.headers.Authorization = `Bearer ${token}`;
    }
  } else {
    config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
});

function getAppBasePath(): string {
  const raw = (import.meta as any)?.env?.BASE_URL || '/';
  return raw.endsWith('/') ? raw : `${raw}/`;
}

/**
 * 校验并净化登录回跳路径，防止开放重定向与 /login 死循环：
 * - 必须以单斜杠 "/" 开头，拒绝 "//" 协议相对 URL、"/\"、外部协议与控制字符；
 * - 拒绝跳回 /login 本身（含带 query/hash 变体）。
 */
export function sanitizeRedirect(raw?: string | null, fallback = '/'): string {
  if (!raw || typeof raw !== 'string') return fallback;
  const trimmed = raw.trim();
  if (!trimmed.startsWith('/') || trimmed.startsWith('//') || trimmed.startsWith('/\\')) {
    return fallback;
  }
  if (/[\r\n\t\0]/.test(trimmed)) return fallback;
  const pathOnly = trimmed.split(/[?#]/)[0].replace(/\/+$/, '') || '/';
  if (pathOnly === '/login' || pathOnly.endsWith('/login')) {
    return fallback;
  }
  return trimmed;
}

function redirectToLogin() {
  const base = getAppBasePath();
  const loginPath = `${base}login`;
  if (
    window.location.pathname === loginPath ||
    window.location.pathname === '/login' ||
    window.location.pathname.includes('/pay/cashier')
  ) {
    return;
  }
  let relPath = window.location.pathname;
  if (base !== '/' && relPath.startsWith(base)) {
    relPath = '/' + relPath.slice(base.length);
  }
  setRedirect(relPath + window.location.search);
  window.location.href = loginPath;
}

let forceLogoutPending = false;

/**
 * 被管理员封禁或强制下线时立即清空本地凭证、弹出轻量提示并跳转登录页（四端通用）。
 */
export function forceLogoutToLogin(reason = '账号已被管理员封禁，已强制退出登录') {
  clearAuth();
  if (typeof window === 'undefined' || forceLogoutPending) return;
  forceLogoutPending = true;
  try {
    window.dispatchEvent(new CustomEvent('waimai:force-logout', { detail: { reason } }));
  } catch {}
  let toastEl: HTMLDivElement | null = null;
  try {
    if (typeof document !== 'undefined' && document.body) {
      const toast = document.createElement('div');
      toast.textContent = reason;
      Object.assign(toast.style, {
        position: 'fixed',
        top: '24px',
        left: '50%',
        transform: 'translateX(-50%)',
        zIndex: '99999',
        padding: '10px 18px',
        borderRadius: '999px',
        background: 'rgba(220, 38, 38, 0.94)',
        color: '#ffffff',
        fontSize: '14px',
        fontWeight: '600',
        boxShadow: '0 8px 24px rgba(0, 0, 0, 0.22)',
        backdropFilter: 'blur(12px)',
        pointerEvents: 'none',
        maxWidth: '90vw',
        textAlign: 'center',
      });
      document.body.appendChild(toast);
      toastEl = toast;
    }
  } catch {}
  window.setTimeout(() => {
    forceLogoutPending = false;
    try {
      toastEl?.remove();
    } catch {}
    redirectToLogin();
  }, 650);
}

/** 业务错误：把后端 R.code 带出来，前端才能按错误类型分流处理（而不只是弹一句 msg） */
export class ApiError extends Error {
  code: number;
  constructor(message: string, code: number) {
    super(message);
    this.name = 'ApiError';
    this.code = code;
  }
}

instance.interceptors.response.use(
  (resp) => {
    const r = resp.data as R;
    if (r.code !== 200) {
      return Promise.reject(new ApiError(r.msg || '请求失败', r.code));
    }
    return r.data;
  },
  async (err) => {
    const status = err?.response?.status;
    const cfg = err?.config;
    if (status === 401) {
      // 401 多半是「access token 刚过期」：先比对原请求携带的旧 token 是否已被并发请求刷新，
      // 已更新则直接复用新 token 重试，避免重复轮换 refreshToken 命中黑名单被误踢登出
      if (cfg && !cfg.__retried) {
        cfg.__retried = true;
        const sentToken = extractBearerToken(cfg.headers);
        const fresh = await ensureFreshToken(true, false, sentToken);
        if (fresh) {
          if (cfg.headers && typeof (cfg.headers as any).set === 'function') {
            (cfg.headers as any).set('Authorization', `Bearer ${fresh}`);
          } else {
            cfg.headers = { ...(cfg.headers || {}), Authorization: `Bearer ${fresh}` } as any;
          }
          return instance.request(cfg);
        }
      }
      clearAuth();
      redirectToLogin();
    }
    const msg = err?.response?.data?.msg || err.message || '网络错误';
    // 网络层错误也带上 code（HTTP 状态码，无响应时为 0），方便上层区分「连不上」和「业务失败」
    return Promise.reject(new ApiError(msg, status || 0));
  }
);

export function get<T = any>(url: string, params?: any, config?: AxiosRequestConfig): Promise<T> {
  return instance.get(url, { params, ...config }) as unknown as Promise<T>;
}

export function post<T = any>(url: string, data?: any, config?: AxiosRequestConfig): Promise<T> {
  return instance.post(url, data, config) as unknown as Promise<T>;
}

/** 获取若依风格图形验证码（含管理端开关状态 captchaEnabled 与类型 math/char） */
export function apiCaptcha(preview = false): Promise<{
  captchaEnabled: boolean;
  captchaType: 'math' | 'char' | string;
  captchaId?: string;
  image?: string;
  expireSeconds?: number;
}> {
  return get('/auth/captcha', preview ? { preview: true } : undefined);
}

/** 登录态安全修改密码（后端同步吊销历史全部 Token） */
export function apiChangePassword(oldPassword: string, newPassword: string): Promise<void> {
  return post('/auth/change-password', { oldPassword, newPassword });
}

/**
 * 主动向服务端注销并拉黑当前 Access/Refresh Token：
 * 先快照旧凭证并立即同步清空本地登录态（避免慢网下覆盖新登录或后退绕过守卫），
 * 再通过不走拦截器的裸 axios（带 5s 超时）通知服务端吊销，避免触发反向续期或匿名页漏传 Authorization。
 */
export async function logoutServer(): Promise<void> {
  const at = getToken();
  const rt = getRefreshToken();
  clearAuth();
  if (!at && !rt) return;
  try {
    await axios.post(
      `${BASE_URL}/auth/logout`,
      { refreshToken: rt || undefined },
      {
        headers: at ? { Authorization: `Bearer ${at}` } : undefined,
        timeout: 5000,
      }
    );
  } catch {
    // 即使网络异常或凭证已过期，本地登录态已清空
  }
}

export function put<T = any>(url: string, data?: any, config?: AxiosRequestConfig): Promise<T> {
  return instance.put(url, data, config) as unknown as Promise<T>;
}

export function del<T = any>(url: string, config?: AxiosRequestConfig): Promise<T> {
  return instance.delete(url, config) as unknown as Promise<T>;
}

/**
 * 带 Bearer Token、过期提前续期与 401 自动刷新重试的原生 fetch 封装（供 SSE ReadableStream 等流式接口使用）。
 * 与 axios 拦截器共用同一份 refreshing Promise 与 redirectToLogin 逻辑，避免并发重复刷新。
 */
export async function fetchWithAuth(path: string, init: RequestInit = {}): Promise<Response> {
  const url = path.startsWith('http://') || path.startsWith('https://')
    ? path
    : `${BASE_URL}${path.startsWith('/') ? path : `/${path}`}`;

  const resolveAuthHeader = async (forceRefresh = false, failedToken?: string | null): Promise<string | null> => {
    const token = getToken();
    if (!token) {
      if (!isAnonymousPage() && isRefreshValid()) {
        const fresh = await ensureFreshToken(true, false, failedToken);
        return fresh ? `Bearer ${fresh}` : null;
      }
      return null;
    }
    if (forceRefresh) {
      const fresh = await ensureFreshToken(true, false, failedToken);
      return fresh ? `Bearer ${fresh}` : null;
    }
    if (isTokenExpired(token) || isTokenExpiringSoon(token)) {
      const fresh = await ensureFreshToken(true, true);
      if (fresh) return `Bearer ${fresh}`;
      if (isTokenExpired(token)) {
        clearAuth();
        redirectToLogin();
        throw new ApiError('登录已过期，请重新登录', 401);
      }
    }
    return `Bearer ${token}`;
  };

  const buildHeaders = (authHeader: string | null): Headers => {
    const h = new Headers(init.headers || {});
    if (authHeader) h.set('Authorization', authHeader);
    return h;
  };

  const authHeader = await resolveAuthHeader(false);
  let resp = await fetch(url, { ...init, headers: buildHeaders(authHeader) });

  if (resp.status === 401) {
    const sentToken = authHeader && authHeader.startsWith('Bearer ') ? authHeader.slice(7).trim() : null;
    const refreshed = await resolveAuthHeader(true, sentToken);
    if (refreshed) {
      resp = await fetch(url, { ...init, headers: buildHeaders(refreshed) });
    }
    if (resp.status === 401) {
      clearAuth();
      redirectToLogin();
      throw new ApiError('登录已过期，请重新登录', 401);
    }
  }
  return resp;
}

export default instance;
export { instance as http };
