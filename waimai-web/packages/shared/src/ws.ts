// WebSocket 客户端：Token 自动续期、指数退避重连、网络/切回恢复、心跳、类型化消息分发
import {
  ensureFreshToken,
  forceLogoutToLogin,
  getToken,
  isRefreshValid,
  isTokenExpired,
  isTokenExpiringSoon,
} from './request';

export type WsMessage = {
  type: string;
  [key: string]: any;
};

type Handler = (msg: WsMessage) => void;

const MAX_BACKOFF_MS = 30000;
const BASE_BACKOFF_MS = 1000;

export class WsClient {
  private ws: WebSocket | null = null;
  private handlers = new Map<string, Handler[]>();
  private heartbeatTimer: number | null = null;
  private reconnectTimer: number | null = null;
  private reconnectAttempts = 0;
  private customUrl?: string;
  private subscribedOrders = new Set<number>();
  private connecting = false;
  private connectSeq = 0;
  private listenersBound = false;
  /**
   * 是否由 close() 主动关闭。
   * 避免主动关闭后异步触发 onclose 造成自杀式复活重连与孤儿连接泄漏。
   */
  private closedByUser = false;

  private readonly onOnline = () => {
    if (this.closedByUser) return;
    if (this.ws && (this.ws.readyState === WebSocket.OPEN || this.ws.readyState === WebSocket.CONNECTING)) {
      return;
    }
    this.reconnectAttempts = 0;
    this.clearReconnect();
    void this.connect();
  };

  private readonly onVisibilityChange = () => {
    if (typeof document === 'undefined' || document.visibilityState !== 'visible') return;
    if (this.closedByUser) return;
    if (this.ws && (this.ws.readyState === WebSocket.OPEN || this.ws.readyState === WebSocket.CONNECTING)) {
      return;
    }
    this.reconnectAttempts = 0;
    this.clearReconnect();
    void this.connect();
  };

  constructor(url?: string) {
    this.customUrl = url;
  }

  private bindGlobalListeners() {
    if (this.listenersBound || typeof window === 'undefined') return;
    window.addEventListener('online', this.onOnline);
    if (typeof document !== 'undefined') {
      document.addEventListener('visibilitychange', this.onVisibilityChange);
    }
    this.listenersBound = true;
  }

  private unbindGlobalListeners() {
    if (!this.listenersBound || typeof window === 'undefined') return;
    window.removeEventListener('online', this.onOnline);
    if (typeof document !== 'undefined') {
      document.removeEventListener('visibilitychange', this.onVisibilityChange);
    }
    this.listenersBound = false;
  }

  /** 每次连接/重连动态拼最新 Token，避免 Access Token 刷新后重连仍携带旧过期凭证 */
  private buildWsUrl(tokenOverride?: string | null): string {
    const token = encodeURIComponent(tokenOverride ?? getToken() ?? '');
    if (this.customUrl) {
      if (this.customUrl.includes('token=')) return this.customUrl;
      const sep = this.customUrl.includes('?') ? '&' : '?';
      return `${this.customUrl}${sep}token=${token}`;
    }
    const base = (import.meta.env.VITE_WS_BASE as string) || '';
    const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const host = base || `${proto}//${window.location.host}`;
    return `${host}/ws?token=${token}`;
  }

  private scheduleReconnect() {
    if (this.closedByUser || this.reconnectTimer !== null) return;
    const exp = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS * Math.pow(2, this.reconnectAttempts));
    const jitter = Math.floor(Math.random() * 400);
    const delay = Math.min(MAX_BACKOFF_MS, exp + jitter);
    this.reconnectAttempts = Math.min(this.reconnectAttempts + 1, 10);
    this.reconnectTimer = window.setTimeout(() => {
      this.reconnectTimer = null;
      void this.connect();
    }, delay);
  }

  async connect() {
    if (this.closedByUser || this.connecting) return;
    if (this.ws && (this.ws.readyState === WebSocket.OPEN || this.ws.readyState === WebSocket.CONNECTING)) {
      return;
    }
    this.bindGlobalListeners();
    this.connecting = true;
    const seq = ++this.connectSeq;

    let token: string | null = null;
    try {
      token = getToken();
      const needsRefresh = (!token && isRefreshValid())
        || (!!token && (isTokenExpired(token) || isTokenExpiringSoon(token)));
      if (needsRefresh) {
        token = await ensureFreshToken(true, true);
      }
    } catch {
      token = getToken();
    } finally {
      if (seq === this.connectSeq) {
        this.connecting = false;
      }
    }

    if (this.closedByUser || seq !== this.connectSeq) return;
    // 无有效自定义 URL 且无可用 token 时不再盲目空连，等待切回/上线或 reopen()
    if (!this.customUrl && (!token || isTokenExpired(token))) {
      if (isRefreshValid()) {
        this.scheduleReconnect();
      }
      return;
    }

    const sock = new WebSocket(this.buildWsUrl(token));
    this.ws = sock;
    sock.onmessage = (e) => {
      let msg: WsMessage;
      try {
        msg = JSON.parse(e.data) as WsMessage;
      } catch {
        return;
      }
      if (msg.type === 'FORCE_LOGOUT') {
        this.close();
        forceLogoutToLogin(msg.reason || '账号已被管理员封禁，已强制退出登录');
        return;
      }
      const list = Array.from(this.handlers.get(msg.type) || []);
      for (const h of list) {
        try {
          h(msg);
        } catch (err) {
          console.error('[ws] handler error:', msg.type, err);
        }
      }
    };
    sock.onopen = () => {
      if (this.ws !== sock) return;
      this.reconnectAttempts = 0;
      this.startHeartbeat();
      // 连接就绪后自动重放已登记的订单订阅，避免 CONNECTING 期间订阅丢包及断线重连后丢失订阅
      this.subscribedOrders.forEach((oid) => {
        this.send({ type: 'SUBSCRIBE_ORDER', orderId: oid });
      });
    };
    sock.onclose = (ev) => {
      if (this.ws !== sock) return;
      this.ws = null;
      this.stopHeartbeat();
      if (this.closedByUser) return;
      // 服务端以 1008 POLICY_VIOLATION + account banned 强制断开时，立即停止重连并踢回登录页
      if (ev?.code === 1008 && (ev.reason === 'account banned' || ev.reason?.includes('封禁'))) {
        this.close();
        forceLogoutToLogin('账号已被管理员封禁，已强制退出登录');
        return;
      }
      this.scheduleReconnect();
    };
    sock.onerror = () => {
      try {
        sock.close();
      } catch {}
    };
  }

  /** 重新启用自动重连（同一个实例复用时需要） */
  reopen() {
    this.closedByUser = false;
    this.reconnectAttempts = 0;
    this.clearReconnect();
    void this.connect();
  }

  on(type: string, handler: Handler) {
    if (!this.handlers.has(type)) this.handlers.set(type, []);
    this.handlers.get(type)!.push(handler);
    return () => this.off(type, handler);
  }

  off(type: string, handler: Handler) {
    const list = this.handlers.get(type);
    if (list) this.handlers.set(type, list.filter((h) => h !== handler));
  }

  send(msg: WsMessage) {
    if (this.ws?.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify(msg));
    }
  }

  subscribeOrder(orderId: number) {
    if (!Number.isFinite(orderId) || orderId <= 0) return;
    this.subscribedOrders.add(orderId);
    this.send({ type: 'SUBSCRIBE_ORDER', orderId });
  }

  unsubscribeOrder(orderId: number) {
    this.subscribedOrders.delete(orderId);
    this.send({ type: 'UNSUBSCRIBE_ORDER', orderId });
  }

  reportLocation(lng: number, lat: number, orderId?: number) {
    this.send({ type: 'LOCATION_REPORT', lng, lat, orderId });
  }

  private startHeartbeat() {
    this.stopHeartbeat();
    this.heartbeatTimer = window.setInterval(() => {
      this.send({ type: 'PING' });
    }, 30000);
  }

  private stopHeartbeat() {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
  }

  private clearReconnect() {
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }

  /** 当前实例是否已被 close() 主动关闭 */
  isClosed(): boolean {
    return this.closedByUser;
  }

  /** 彻底关闭：停心跳、取消重连、解绑全局事件、断开连接（不会自动复活） */
  close() {
    this.connectSeq++;
    this.closedByUser = true;
    this.connecting = false;
    this.stopHeartbeat();
    this.clearReconnect();
    this.unbindGlobalListeners();
    const sock = this.ws;
    this.ws = null;
    // 先摘掉 onclose，避免 close() 触发的那次回调再排一次重连
    if (sock) {
      sock.onclose = null;
      sock.onerror = null;
      sock.onmessage = null;
      sock.onopen = null;
      try {
        sock.close();
      } catch {}
    }
  }
}

let sharedWs: WsClient | null = null;

/**
 * 获取当前标签页全局复用的唯一 WsClient 单例（避免 App.vue 与各子页面重复建连互踢）：
 * - 子页面只需调用 getSharedWs() 绑定事件与订阅，卸载时仅调用 off() 和 unsubscribeOrder()，禁止调用 close()；
 * - 登出或根组件卸载时统一调用 closeSharedWs() 销毁。
 */
export function getSharedWs(): WsClient {
  if (!sharedWs) {
    sharedWs = new WsClient();
  }
  if (sharedWs.isClosed()) {
    sharedWs.reopen();
  } else {
    void sharedWs.connect();
  }
  return sharedWs;
}

/** 统一关闭并销毁当前标签页的全局共享 WS 连接（仅用于登出 / 根组件卸载） */
export function closeSharedWs() {
  if (!sharedWs) return;
  sharedWs.close();
  sharedWs = null;
}
