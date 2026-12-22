// 高德地图 JS API 2.0 统一加载器（三端复用）：
// 1. 从后端 /common/config/map 拉取 jsKey + securityCode（安全密钥）
// 2. JS API 2.0 必须在脚本加载前设置 window._AMapSecurityConfig，否则加载失败
// 3. 幂等：多次调用不会重复注入脚本
import { get } from './request';

let pending: Promise<boolean> | null = null;

/**
 * 加载高德 JS API。返回 true 表示 AMap 可用。
 * @param plugins 需要的插件列表，如 ['AMap.Scale']，加载时一次性挂载
 *
 * 幂等的同时**必须允许失败后重试**：如果把失败的 Promise 永久缓存住，
 * 「管理员还没配 map.js_key 就打开过地图页」会导致整个会话里地图彻底不可用 ——
 * 之后管理员把 Key 配好了，本会话内再调多少次都只拿到那个缓存的 false，
 * 必须硬刷新才能恢复。所以失败路径要把 pending 清掉。
 */
export function loadAmap(plugins: string[] = []): Promise<boolean> {
  const existing = (window as any).AMap;
  if (existing) {
    if (!plugins.length || typeof existing.plugin !== 'function') {
      return Promise.resolve(true);
    }
    // window.AMap 已存在时通过 AMap.plugin 补载新页面请求的额外插件
    return new Promise<boolean>((resolve) => {
      let done = false;
      const finish = (ok: boolean) => {
        if (done) return;
        done = true;
        clearTimeout(timer);
        resolve(ok);
      };
      const timer = window.setTimeout(() => finish(false), 8000);
      try {
        existing.plugin(plugins, () => finish(true));
      } catch {
        finish(false);
      }
    });
  }
  if (pending) {
    return plugins.length
      ? pending.then((ok) => (ok ? loadAmap(plugins) : false))
      : pending;
  }
  const task = (async () => {
    try {
      const cfg: any = await get('/common/config/map').catch(() => null);
      const jsKey: string = cfg?.jsKey || '';
      const securityCode: string = cfg?.securityCode || '';
      if (!jsKey) return false;
      if (securityCode) {
        (window as any)._AMapSecurityConfig = { securityJsCode: securityCode };
      }
      await new Promise<void>((resolve) => {
        let done = false;
        const finish = () => {
          if (done) return;
          done = true;
          clearTimeout(timer);
          resolve();
        };
        const timer = window.setTimeout(finish, 10000);
        const script = document.createElement('script');
        const ps = plugins.length ? `&plugin=${plugins.join(',')}` : '';
        script.src = `https://webapi.amap.com/maps?v=2.0&key=${jsKey}${ps}`;
        script.onload = finish;
        script.onerror = finish;
        document.head.appendChild(script);
      });
      return !!(window as any).AMap;
    } catch {
      return false;
    }
  })();
  pending = task;
  // 失败就释放，允许下一次调用重新尝试
  task.finally(() => {
    if (pending === task) pending = null;
  });
  return task;
}

export interface GeoPoint {
  lng: number;
  lat: number;
  address?: string;
}

/** 地址 → 经纬度（高德地理编码）。失败或超时返回 null */
export function geocodeAddress(keyword: string): Promise<GeoPoint | null> {
  return new Promise((resolve) => {
    const AMap = (window as any).AMap;
    if (!AMap || !keyword?.trim()) return resolve(null);
    let settled = false;
    const finish = (val: GeoPoint | null) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve(val);
    };
    const timer = window.setTimeout(() => finish(null), 8000);
    try {
      AMap.plugin('AMap.Geocoder', () => {
        try {
          const geocoder = new AMap.Geocoder();
          geocoder.getLocation(keyword.trim(), (status: string, result: any) => {
            const g = result?.geocodes?.[0];
            if (status === 'complete' && g?.location) {
              finish({ lng: g.location.lng, lat: g.location.lat, address: g.formattedAddress });
            } else {
              finish(null);
            }
          });
        } catch {
          finish(null);
        }
      });
    } catch {
      finish(null);
    }
  });
}

/** 经纬度 → 地址文字（逆地理编码）。失败或超时返回 null */
export function reverseGeocode(lng: number, lat: number): Promise<string | null> {
  return new Promise((resolve) => {
    const AMap = (window as any).AMap;
    if (!AMap) return resolve(null);
    let settled = false;
    const finish = (val: string | null) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve(val);
    };
    const timer = window.setTimeout(() => finish(null), 8000);
    try {
      AMap.plugin('AMap.Geocoder', () => {
        try {
          const geocoder = new AMap.Geocoder();
          geocoder.getAddress([lng, lat], (status: string, result: any) => {
            if (status === 'complete' && result?.regeocode) {
              finish(result.regeocode.formattedAddress || null);
            } else {
              finish(null);
            }
          });
        } catch {
          finish(null);
        }
      });
    } catch {
      finish(null);
    }
  });
}
