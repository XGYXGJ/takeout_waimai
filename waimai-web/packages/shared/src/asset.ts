import { get } from './request';

export interface StoragePublicConfig {
  provider: string;
  preferOnline: boolean;
  ossDomain: string;
  ossPrefix: string;
  localUrlPrefix: string;
}

let cachedConfig: StoragePublicConfig = {
  provider: 'local',
  preferOnline: true,
  ossDomain: '',
  ossPrefix: 'waimai/',
  localUrlPrefix: '/uploads',
};

let installed = false;

/**
 * 安装全局图片资源兜底监听：
 * 当线上 OSS 图片加载失败（断网、桶不可达、更换 OSS 过渡期等）时，
 * 自动将 <img src> 无缝切换为本地 /uploads/<relativeKey>?fallback=local 兜底副本，避免页面出现裂图。
 */
export function installAssetFallback(): void {
  if (installed || typeof window === 'undefined' || typeof document === 'undefined') {
    return;
  }
  installed = true;

  // 异步拉取公开存储域名与前缀（不含任何密钥）
  get<StoragePublicConfig>('/common/storage/public-config')
    .then((cfg) => {
      if (cfg && typeof cfg === 'object') {
        cachedConfig = {
          provider: cfg.provider || 'local',
          preferOnline: cfg.preferOnline !== false,
          ossDomain: (cfg.ossDomain || '').replace(/\/+$/, ''),
          ossPrefix: normalizePrefix(cfg.ossPrefix || 'waimai/'),
          localUrlPrefix: normalizeLocalPrefix(cfg.localUrlPrefix || '/uploads'),
        };
      }
    })
    .catch(() => {
      /* 未启动或无配置时保留默认前缀，仍可处理 /uploads/* 回退 */
    });

  document.addEventListener(
    'error',
    (ev) => {
      const target = ev.target;
      if (!(target instanceof HTMLImageElement)) return;
      if (target.dataset.assetFallbackDone === '1') return;

      const src = target.getAttribute('src') || target.src || '';
      if (!src) return;

      const fallbackUrl = buildLocalFallbackUrl(src);
      if (fallbackUrl && fallbackUrl !== src) {
        target.dataset.assetFallbackDone = '1';
        target.src = fallbackUrl;
      }
    },
    true, // capture 阶段拦截 img error（error 事件不冒泡）
  );
}

export function buildLocalFallbackUrl(src: string): string | null {
  const localPrefix = normalizeLocalPrefix(cachedConfig.localUrlPrefix || '/uploads');
  const ossPrefix = normalizePrefix(cachedConfig.ossPrefix || 'waimai/');

  // 情况 1：本身是 /uploads/xxx 但在 302 跳转线上 OSS 后失败 → 追加 ?fallback=local 强制走本地直出
  if (src.startsWith(`${localPrefix}/`) && !src.includes('fallback=local')) {
    const sep = src.includes('?') ? '&' : '?';
    return `${src}${sep}fallback=local`;
  }

  // 情况 2：显式配置的 OSS 域名直链（如 https://xhzb12er.oss-cn-beijing.aliyuncs.com/waimai/demo/dish-1.jpg）
  if (cachedConfig.ossDomain && src.startsWith(`${cachedConfig.ossDomain}/`)) {
    let rest = src.slice(cachedConfig.ossDomain.length + 1).split('?')[0];
    if (ossPrefix && rest.startsWith(ossPrefix)) {
      rest = rest.slice(ossPrefix.length);
    }
    return rest ? `${localPrefix}/${rest}?fallback=local` : null;
  }

  // 情况 3：通用阿里云 OSS 域名兜底匹配（便于历史数据换桶后依旧回退本地）
  const genericMatch = src.match(/^https?:\/\/[^/]*\.aliyuncs\.com\/([^?#]+)/i);
  if (genericMatch) {
    let rest = genericMatch[1];
    if (ossPrefix && rest.startsWith(ossPrefix)) {
      rest = rest.slice(ossPrefix.length);
    }
    return rest ? `${localPrefix}/${rest}?fallback=local` : null;
  }

  return null;
}

/**
 * 统一解析静态图片资源 URL：
 * - 完整 http(s)/data/blob URL 或以 "/" 开头的相对路径直接返回；
 * - 无前导斜杠的相对路径自动补齐本地前缀（默认 /uploads），兼容 OSS 与本地直出。
 */
export function resolveAssetUrl(url?: string | null): string {
  if (!url) return '';
  const trimmed = String(url).trim();
  if (!trimmed) return '';
  if (
    trimmed.startsWith('http://') ||
    trimmed.startsWith('https://') ||
    trimmed.startsWith('data:') ||
    trimmed.startsWith('blob:') ||
    trimmed.startsWith('/')
  ) {
    return trimmed;
  }
  if (trimmed.startsWith('uploads/')) {
    return '/' + trimmed;
  }
  const localPrefix = normalizeLocalPrefix(cachedConfig.localUrlPrefix || '/uploads');
  return `${localPrefix}/${trimmed.replace(/^\/+/, '')}`;
}

/**
 * 为 CSS background-image 提供带本地兜底的多层 url() 值：
 * 浏览器会按顺序绘制多层背景，当线上 OSS 主图加载失败时自动回退显示本地 /uploads 兜底图。
 */
export function bgImageCssValue(url?: string | null): string {
  const primary = resolveAssetUrl(url);
  if (!primary) return '';
  const fallback = buildLocalFallbackUrl(primary);
  const esc = (u: string) => u.replace(/\\/g, '\\\\').replace(/"/g, '\\"');
  if (fallback && fallback !== primary) {
    return `url("${esc(primary)}"), url("${esc(fallback)}")`;
  }
  return `url("${esc(primary)}")`;
}

/** 生成含本地兜底的 CSS 背景图内联样式对象 */
export function bgImageStyle(url?: string | null): Record<string, string> {
  const bg = bgImageCssValue(url);
  return bg ? { backgroundImage: bg } : {};
}

/**
 * 收银台二维码地址归一化：
 * 当用户通过局域网 IP / 公网隧道访问前端、而后端返回 localhost/127.0.0.1 地址时，
 * 自动重写为当前访问的 window.location.origin，保证另一台手机扫码可达。
 */
export function normalizeCashierUrl(rawUrl?: string | null): string {
  if (!rawUrl) return '';
  try {
    const parsed = new URL(String(rawUrl), window.location.origin);
    const curHost = window.location.hostname;
    const isLocalCur = curHost === 'localhost' || curHost === '127.0.0.1';
    const isLocalRaw = parsed.hostname === 'localhost' || parsed.hostname === '127.0.0.1';
    if (!isLocalCur && isLocalRaw) {
      return `${window.location.origin}${parsed.pathname}${parsed.search}${parsed.hash}`;
    }
    return parsed.toString();
  } catch {
    return String(rawUrl);
  }
}

function normalizePrefix(p: string): string {
  let out = p.trim().replace(/^\/+/, '');
  if (out && !out.endsWith('/')) out += '/';
  return out;
}

function normalizeLocalPrefix(p: string): string {
  let out = p.trim();
  if (!out.startsWith('/')) out = '/' + out;
  return out.replace(/\/+$/, '');
}
