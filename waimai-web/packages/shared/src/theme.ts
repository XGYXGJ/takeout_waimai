/**
 * 四端共享双模主题工具（Apple Liquid Glass · 晴空晶透 Light / Dark 双模体系）
 *
 * - 支持三种用户偏好：'light' | 'dark' | 'system'（默认跟随系统）
 * - 持久化到 localStorage（键名 waimai_theme），跨页面/刷新自动恢复
 * - 同步设置 html[data-theme="light"|"dark"]、html.dark（Element Plus 暗色变量）
 *   与 html.van-theme-dark（Vant 4 暗色变量），并实时响应系统外观切换
 * - 内置「按钮同形同色水波扩散」全屏切换动效（基于 View Transitions API + 液态水波光环）
 */

export type ThemePreference = 'light' | 'dark' | 'system';
export type ResolvedTheme = 'light' | 'dark';
export type ThemeRippleTrigger = MouseEvent | HTMLElement | null | undefined;

const THEME_STORAGE_KEY = 'waimai_theme';
const THEME_EVENT = 'waimai:theme-change';
const RIPPLE_STYLE_ID = 'wm-theme-ripple-style';

let mediaQueryBound = false;

function getSystemTheme(): ResolvedTheme {
  if (typeof window === 'undefined' || !window.matchMedia) return 'light';
  return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
}

export function getThemePreference(): ThemePreference {
  if (typeof window === 'undefined') return 'system';
  try {
    const raw = localStorage.getItem(THEME_STORAGE_KEY);
    if (raw === 'light' || raw === 'dark' || raw === 'system') return raw;
  } catch {
    /* 忽略隐私模式下 localStorage 读取异常 */
  }
  return 'system';
}

export function resolveTheme(pref: ThemePreference = getThemePreference()): ResolvedTheme {
  return pref === 'system' ? getSystemTheme() : pref;
}

export function applyTheme(pref: ThemePreference = getThemePreference()): ResolvedTheme {
  const resolved = resolveTheme(pref);
  if (typeof document !== 'undefined') {
    const root = document.documentElement;
    root.setAttribute('data-theme', resolved);
    root.setAttribute('data-theme-pref', pref);
    root.classList.toggle('dark', resolved === 'dark');
    root.classList.toggle('van-theme-dark', resolved === 'dark');
    root.style.colorScheme = resolved;
  }
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent(THEME_EVENT, { detail: { pref, resolved } }));
  }
  return resolved;
}

function ensureThemeRippleStyles() {
  if (typeof document === 'undefined') return;
  if (document.getElementById(RIPPLE_STYLE_ID)) return;
  const style = document.createElement('style');
  style.id = RIPPLE_STYLE_ID;
  style.textContent = `
    ::view-transition-old(root),
    ::view-transition-new(root) {
      animation: none !important;
      mix-blend-mode: normal !important;
      display: block;
    }
    ::view-transition-old(root) {
      z-index: 1;
    }
    ::view-transition-new(root) {
      z-index: 9998;
    }
    .wm-theme-wave-layer {
      position: fixed;
      inset: 0;
      z-index: 99999;
      pointer-events: none;
      overflow: hidden;
    }
    .wm-theme-wave-ring {
      position: fixed;
      pointer-events: none;
      box-sizing: border-box;
      will-change: left, top, width, height, border-radius, opacity, transform;
    }
  `;
  document.head.appendChild(style);
}

function resolveTriggerElement(trigger: ThemeRippleTrigger): HTMLElement | null {
  if (!trigger || typeof HTMLElement === 'undefined') return null;
  if (trigger instanceof HTMLElement) return trigger;
  if ('currentTarget' in trigger && trigger.currentTarget instanceof HTMLElement) {
    return trigger.currentTarget;
  }
  if ('target' in trigger && trigger.target instanceof HTMLElement) {
    return trigger.target.closest('button, a, [role="button"]') || trigger.target;
  }
  return null;
}

function pickButtonWaveColor(el: HTMLElement | null, targetTheme: ResolvedTheme): {
  fill: string;
  rim: string;
  glow: string;
} {
  const fallbackAccent =
    typeof document !== 'undefined'
      ? getComputedStyle(document.documentElement).getPropertyValue('--wm-primary').trim() ||
        getComputedStyle(document.documentElement).getPropertyValue('--rider-primary').trim() ||
        getComputedStyle(document.documentElement).getPropertyValue('--app-accent').trim()
      : '';

  let rawBg = '';
  if (el && typeof window !== 'undefined') {
    const cs = getComputedStyle(el);
    rawBg = cs.backgroundColor || '';
  }

  const isTransparent = !rawBg || rawBg === 'transparent' || rawBg === 'rgba(0, 0, 0, 0)';
  const baseFill = !isTransparent
    ? rawBg
    : targetTheme === 'dark'
      ? 'rgba(28, 30, 38, 0.72)'
      : 'rgba(255, 255, 255, 0.85)';

  const accent = fallbackAccent || (targetTheme === 'dark' ? '#64d2ff' : '#ff9f0a');

  return {
    fill: baseFill,
    rim: targetTheme === 'dark'
      ? 'rgba(180, 215, 255, 0.55)'
      : 'rgba(255, 255, 255, 0.92)',
    glow: accent,
  };
}

function spawnWaterWaveOverlay(
  el: HTMLElement | null,
  trigger: ThemeRippleTrigger,
  targetTheme: ResolvedTheme
): { cx: number; cy: number; startR: number; maxRadius: number } {
  const vw = window.innerWidth;
  const vh = window.innerHeight;

  let left = vw - 56;
  let top = 24;
  let width = 36;
  let height = 36;
  let borderRadius = '999px';

  if (el) {
    const rect = el.getBoundingClientRect();
    if (rect.width > 0 && rect.height > 0) {
      left = rect.left;
      top = rect.top;
      width = rect.width;
      height = rect.height;
      borderRadius = getComputedStyle(el).borderRadius || '999px';
    }
  } else if (trigger && typeof trigger === 'object' && 'clientX' in trigger && typeof trigger.clientX === 'number') {
    left = trigger.clientX - 18;
    top = trigger.clientY - 18;
  }

  const cx = left + width / 2;
  const cy = top + height / 2;
  const startR = Math.max(Math.min(width, height) * 0.48, 12);
  const maxRadius = Math.hypot(Math.max(cx, vw - cx), Math.max(cy, vh - cy)) + 36;
  const finalSize = maxRadius * 2;

  const { fill, rim, glow } = pickButtonWaveColor(el, targetTheme);

  const layer = document.createElement('div');
  layer.className = 'wm-theme-wave-layer';

  // 主水波环：从按钮的精确外形与颜色起势，逐渐柔和化为液态水波铺满全屏
  const wave1 = document.createElement('div');
  wave1.className = 'wm-theme-wave-ring';
  wave1.style.background = `radial-gradient(circle, transparent 54%, ${fill} 88%, ${rim} 100%)`;
  wave1.style.border = `2px solid ${rim}`;
  wave1.style.boxShadow = `0 0 28px color-mix(in srgb, ${glow} 33%, transparent), inset 0 0 22px ${rim}`;

  // 次级涟漪：延迟 75ms 的轻盈内圈水纹，增强液态波纹层次感
  const wave2 = document.createElement('div');
  wave2.className = 'wm-theme-wave-ring';
  wave2.style.background = 'transparent';
  wave2.style.border = `1.5px solid ${rim}`;
  wave2.style.boxShadow = `0 0 18px color-mix(in srgb, ${glow} 25%, transparent)`;

  layer.appendChild(wave1);
  layer.appendChild(wave2);
  document.body.appendChild(layer);

  const midSize = Math.max(width, height) * 3.4;

  const anim1 = wave1.animate(
    [
      {
        left: `${left}px`,
        top: `${top}px`,
        width: `${width}px`,
        height: `${height}px`,
        borderRadius,
        opacity: 0.92,
      },
      {
        left: `${cx - midSize / 2}px`,
        top: `${cy - midSize / 2}px`,
        width: `${midSize}px`,
        height: `${midSize}px`,
        borderRadius: '50%',
        opacity: 0.68,
        offset: 0.24,
      },
      {
        left: `${cx - finalSize / 2}px`,
        top: `${cy - finalSize / 2}px`,
        width: `${finalSize}px`,
        height: `${finalSize}px`,
        borderRadius: '50%',
        opacity: 0,
      },
    ],
    {
      duration: 620,
      easing: 'cubic-bezier(0.22, 1, 0.36, 1)',
      fill: 'forwards',
    }
  );

  wave2.animate(
    [
      {
        left: `${left}px`,
        top: `${top}px`,
        width: `${width}px`,
        height: `${height}px`,
        borderRadius,
        opacity: 0.65,
      },
      {
        left: `${cx - finalSize * 0.42}px`,
        top: `${cy - finalSize * 0.42}px`,
        width: `${finalSize * 0.84}px`,
        height: `${finalSize * 0.84}px`,
        borderRadius: '50%',
        opacity: 0,
      },
    ],
    {
      duration: 560,
      delay: 75,
      easing: 'cubic-bezier(0.22, 1, 0.36, 1)',
      fill: 'forwards',
    }
  );

  anim1.finished
    .catch(() => {})
    .finally(() => {
      layer.remove();
    });

  return { cx, cy, startR, maxRadius };
}

function persistThemePreference(pref: ThemePreference) {
  if (typeof window === 'undefined') return;
  try {
    localStorage.setItem(THEME_STORAGE_KEY, pref);
  } catch {
    /* 忽略存储受限 */
  }
}

export function setThemePreference(
  pref: ThemePreference,
  trigger?: ThemeRippleTrigger
): ResolvedTheme {
  const prevResolved = resolveTheme();
  const nextResolved = resolveTheme(pref);
  persistThemePreference(pref);

  const reducedMotion =
    typeof window !== 'undefined' &&
    window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;

  // 若视觉主题未变化、无触发源或开启减少动态效果，直接静默应用
  if (
    typeof document === 'undefined' ||
    typeof window === 'undefined' ||
    !trigger ||
    reducedMotion ||
    prevResolved === nextResolved
  ) {
    return applyTheme(pref);
  }

  ensureThemeRippleStyles();
  const el = resolveTriggerElement(trigger);
  const { cx, cy, startR, maxRadius } = spawnWaterWaveOverlay(el, trigger, nextResolved);

  const startVT = (document as any).startViewTransition?.bind(document);
  if (typeof startVT === 'function') {
    try {
      const vt = startVT(() => {
        applyTheme(pref);
      });
      vt.ready
        .then(() => {
          document.documentElement.animate(
            {
              clipPath: [
                `circle(${startR}px at ${cx}px ${cy}px)`,
                `circle(${maxRadius}px at ${cx}px ${cy}px)`,
              ],
            },
            {
              duration: 560,
              easing: 'cubic-bezier(0.22, 1, 0.36, 1)',
              pseudoElement: '::view-transition-new(root)',
            }
          );
        })
        .catch(() => {});
      return nextResolved;
    } catch {
      /* 降级为常规切换 */
    }
  }

  // 不支持 View Transitions API 时的平滑兜底
  applyTheme(pref);
  return nextResolved;
}

/** 一键在浅色与暗色之间切换（传入点击事件即可触发从按钮扩散的水波动效） */
export function toggleTheme(trigger?: ThemeRippleTrigger): ResolvedTheme {
  const cur = resolveTheme();
  return setThemePreference(cur === 'dark' ? 'light' : 'dark', trigger);
}

/** 在各端 main.ts 最顶部调用，防首屏闪烁并监听系统外观与跨标签页同步 */
export function initTheme(): ResolvedTheme {
  ensureThemeRippleStyles();
  const resolved = applyTheme(getThemePreference());
  if (typeof window !== 'undefined' && !mediaQueryBound) {
    mediaQueryBound = true;
    const mq = window.matchMedia?.('(prefers-color-scheme: dark)');
    const onSystemChange = () => {
      if (getThemePreference() === 'system') {
        applyTheme('system');
      }
    };
    mq?.addEventListener?.('change', onSystemChange);
    window.addEventListener('storage', (e) => {
      if (e.key === THEME_STORAGE_KEY) {
        applyTheme(getThemePreference());
      }
    });
  }
  return resolved;
}

/** 订阅主题变更，返回取消订阅函数 */
export function subscribeTheme(
  cb: (state: { pref: ThemePreference; resolved: ResolvedTheme }) => void
): () => void {
  if (typeof window === 'undefined') return () => {};
  const handler = (e: Event) => {
    const d = (e as CustomEvent).detail;
    cb({
      pref: d?.pref || getThemePreference(),
      resolved: d?.resolved || resolveTheme(),
    });
  };
  window.addEventListener(THEME_EVENT, handler);
  return () => window.removeEventListener(THEME_EVENT, handler);
}
