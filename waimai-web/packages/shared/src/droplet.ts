/**
 * Apple Liquid Glass 液态水滴流动聚合导航指示器引擎（零框架依赖）
 *
 * - 选中态：当前导航项背后呈现晶透立体水滴胶囊（顶部弯月高光 + 底部品牌色折射微光）
 * - 切换态：主水滴沿移动方向拉长流淌，尾随小水珠延迟追赶并在落点处汇合回弹，
 *           真实还原液态玻璃水滴「流动 → 聚合」的张力质感。
 */

const DROPLET_STYLE_ID = 'wm-liquid-droplet-style';

export interface LiquidDropletOptions {
  /** 导航容器元素（会自动设置 position: relative（若为 static）） */
  container: HTMLElement;
  /** 匹配当前激活导航项的 CSS 选择器 */
  activeSelector: string;
  /** 主轴方向：横向底栏传 'x'，纵向侧栏传 'y' */
  axis: 'x' | 'y';
  /** 品牌主色 CSS 变量或颜色值，默认自动读取当前端主色 */
  accent?: string;
  /** 静止态水滴圆角（默认横向 999px，纵向 14px） */
  radius?: string;
  /** 水滴内缩边距（px），让水滴比导航项略精致 */
  inset?: { x?: number; y?: number };
}

export interface LiquidDropletController {
  /** 重新测量激活项位置；animate=true 时触发水滴流动聚合动画 */
  sync: (animate?: boolean) => void;
  /** 卸载监听并清理 DOM */
  destroy: () => void;
}

interface Box {
  left: number;
  top: number;
  width: number;
  height: number;
}

function ensureDropletStyles() {
  if (typeof document === 'undefined') return;
  if (document.getElementById(DROPLET_STYLE_ID)) return;
  const style = document.createElement('style');
  style.id = DROPLET_STYLE_ID;
  style.textContent = `
    .wm-droplet-layer {
      position: absolute;
      inset: 0;
      pointer-events: none;
      z-index: 0;
      overflow: visible;
    }
    .wm-droplet-main,
    .wm-droplet-trail {
      position: absolute;
      left: 0;
      top: 0;
      pointer-events: none;
      box-sizing: border-box;
      will-change: left, top, width, height, transform, opacity, border-radius;
      opacity: 0;
    }
    .wm-droplet-main {
      /* Apple Music 悬浮底栏选中胶囊：极轻盈的低对比晶透微凸层（含旧版 WebView 纯色回退） */
      background: linear-gradient(180deg, rgba(255, 255, 255, 0.68) 0%, rgba(255, 255, 255, 0.48) 100%);
      background: linear-gradient(
        180deg,
        rgba(255, 255, 255, 0.68) 0%,
        color-mix(in srgb, var(--wm-droplet-accent, #ff3b30) 8%, rgba(255, 255, 255, 0.44)) 100%
      );
      border: 0.5px solid rgba(255, 255, 255, 0.72);
      box-shadow:
        inset 0 1px 0 rgba(255, 255, 255, 0.85),
        inset 0 -0.5px 0 rgba(15, 23, 42, 0.05),
        0 2px 10px rgba(15, 23, 42, 0.06),
        0 1px 2px rgba(15, 23, 42, 0.04);
      backdrop-filter: blur(12px) saturate(165%);
      -webkit-backdrop-filter: blur(12px) saturate(165%);
      overflow: hidden;
    }
    /* 顶部极淡丝滑高光（不再出现夸张白块） */
    .wm-droplet-main::before {
      content: '';
      position: absolute;
      top: 0;
      left: 14%;
      right: 14%;
      height: 36%;
      border-radius: 999px;
      background: linear-gradient(180deg, rgba(255, 255, 255, 0.42) 0%, rgba(255, 255, 255, 0) 100%);
      pointer-events: none;
    }
    /* 底部极微弱品牌色调光 */
    .wm-droplet-main::after {
      content: '';
      position: absolute;
      bottom: 0;
      left: 20%;
      right: 20%;
      height: 24%;
      border-radius: 999px;
      background: radial-gradient(ellipse at center, rgba(255, 59, 48, 0.14) 0%, transparent 75%);
      background: radial-gradient(
        ellipse at center,
        color-mix(in srgb, var(--wm-droplet-accent, #ff3b30) 16%, transparent) 0%,
        transparent 75%
      );
      pointer-events: none;
    }
    .wm-droplet-trail {
      background: radial-gradient(circle at 35% 30%, rgba(255, 255, 255, 0.65) 0%, rgba(255, 255, 255, 0.28) 68%, transparent 100%);
      background: radial-gradient(
        circle at 35% 30%,
        rgba(255, 255, 255, 0.65) 0%,
        color-mix(in srgb, var(--wm-droplet-accent, #ff3b30) 14%, rgba(255, 255, 255, 0.25)) 68%,
        transparent 100%
      );
      border: 0.5px solid rgba(255, 255, 255, 0.55);
      box-shadow: 0 2px 8px rgba(15, 23, 42, 0.06);
    }

    /* 暗色模式下的 Apple Music 选中胶囊 */
    html[data-theme="dark"] .wm-droplet-main,
    html.dark .wm-droplet-main {
      background: linear-gradient(180deg, rgba(255, 255, 255, 0.16) 0%, rgba(255, 255, 255, 0.10) 100%);
      background: linear-gradient(
        180deg,
        rgba(255, 255, 255, 0.16) 0%,
        color-mix(in srgb, var(--wm-droplet-accent, #ff453a) 12%, rgba(255, 255, 255, 0.09)) 100%
      );
      border: 0.5px solid rgba(255, 255, 255, 0.18);
      box-shadow:
        inset 0 1px 0 rgba(255, 255, 255, 0.24),
        inset 0 -0.5px 0 rgba(0, 0, 0, 0.35),
        0 4px 14px rgba(0, 0, 0, 0.32);
    }
    html[data-theme="dark"] .wm-droplet-main::before,
    html.dark .wm-droplet-main::before {
      background: linear-gradient(180deg, rgba(255, 255, 255, 0.42) 0%, rgba(255, 255, 255, 0) 100%);
    }
    html[data-theme="dark"] .wm-droplet-trail,
    html.dark .wm-droplet-trail {
      background: radial-gradient(circle at 35% 30%, rgba(255, 255, 255, 0.55) 0%, rgba(255, 69, 58, 0.32) 65%, transparent 100%);
      background: radial-gradient(
        circle at 35% 30%,
        rgba(255, 255, 255, 0.55) 0%,
        color-mix(in srgb, var(--wm-droplet-accent, #ff453a) 42%, rgba(255, 255, 255, 0.12)) 65%,
        transparent 100%
      );
      border: 1px solid rgba(255, 255, 255, 0.38);
    }
  `;
  document.head.appendChild(style);
}

export function createLiquidDropletController(options: LiquidDropletOptions): LiquidDropletController {
  ensureDropletStyles();

  const { container, activeSelector, axis, accent, inset } = options;
  const radius = options.radius || (axis === 'x' ? '999px' : '14px');
  const insetX = inset?.x ?? 0;
  const insetY = inset?.y ?? 0;

  if (typeof window !== 'undefined' && getComputedStyle(container).position === 'static') {
    container.style.position = 'relative';
  }

  const layer = document.createElement('div');
  layer.className = 'wm-droplet-layer';
  layer.setAttribute('aria-hidden', 'true');
  if (accent) {
    layer.style.setProperty('--wm-droplet-accent', accent);
  }

  const trail = document.createElement('div');
  trail.className = 'wm-droplet-trail';
  trail.style.borderRadius = '999px';

  const main = document.createElement('div');
  main.className = 'wm-droplet-main';
  main.style.borderRadius = radius;

  layer.appendChild(trail);
  layer.appendChild(main);
  container.insertBefore(layer, container.firstChild);

  let prevBox: Box | null = null;
  let mainAnim: Animation | null = null;
  let trailAnim: Animation | null = null;

  function applyBox(el: HTMLElement, box: Box) {
    el.style.left = `${box.left}px`;
    el.style.top = `${box.top}px`;
    el.style.width = `${box.width}px`;
    el.style.height = `${box.height}px`;
    el.style.opacity = '1';
    el.style.transform = 'scale(1, 1)';
  }

  function measureActive(): Box | null {
    const cRect = container.getBoundingClientRect();
    if (cRect.width === 0 || cRect.height === 0) return null;
    const active = container.querySelector<HTMLElement>(activeSelector);
    if (!active) return null;
    const aRect = active.getBoundingClientRect();
    if (aRect.width === 0 || aRect.height === 0) return null;

    return {
      left: aRect.left - cRect.left + container.scrollLeft + insetX,
      top: aRect.top - cRect.top + container.scrollTop + insetY,
      width: Math.max(8, aRect.width - insetX * 2),
      height: Math.max(8, aRect.height - insetY * 2),
    };
  }

  function sync(animate = true) {
    const next = measureActive();
    if (!next) {
      main.style.opacity = '0';
      trail.style.opacity = '0';
      prevBox = null;
      return;
    }

    const reducedMotion =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;

    if (!animate || !prevBox || reducedMotion) {
      mainAnim?.cancel();
      trailAnim?.cancel();
      applyBox(main, next);
      trail.style.opacity = '0';
      prevBox = next;
      return;
    }

    const dx = next.left + next.width / 2 - (prevBox.left + prevBox.width / 2);
    const dy = next.top + next.height / 2 - (prevBox.top + prevBox.height / 2);
    const dist = Math.hypot(dx, dy);

    if (dist < 2 && Math.abs(next.width - prevBox.width) < 2 && Math.abs(next.height - prevBox.height) < 2) {
      applyBox(main, next);
      prevBox = next;
      return;
    }

    mainAnim?.cancel();
    trailAnim?.cancel();

    const from = prevBox;
    // 拉伸程度随跨距自适应，水滴跨越多格时流淌拉伸更饱满
    const ratio = Math.min(1, dist / 240);
    const stretch = 1.18 + ratio * 0.20;
    const squeeze = 0.86 - ratio * 0.08;

    const midLeft = from.left + (next.left - from.left) * 0.46;
    const midTop = from.top + (next.top - from.top) * 0.46;
    const midWidth = (from.width + next.width) / 2;
    const midHeight = (from.height + next.height) / 2;

    const midTransform =
      axis === 'x'
        ? `scale(${stretch.toFixed(3)}, ${squeeze.toFixed(3)})`
        : `scale(${squeeze.toFixed(3)}, ${stretch.toFixed(3)})`;

    const settleTransform =
      axis === 'x' ? 'scale(0.92, 1.09)' : 'scale(1.06, 0.93)';

    // 主水滴：离位拉伸流淌 → 抵达轻压聚合 → 表面张力回弹定型
    const curMain = main.animate(
      [
        {
          left: `${from.left}px`,
          top: `${from.top}px`,
          width: `${from.width}px`,
          height: `${from.height}px`,
          borderRadius: radius,
          transform: 'scale(1, 1)',
          opacity: 1,
        },
        {
          left: `${midLeft}px`,
          top: `${midTop}px`,
          width: `${midWidth}px`,
          height: `${midHeight}px`,
          borderRadius: '999px',
          transform: midTransform,
          opacity: 0.96,
          offset: 0.34,
        },
        {
          left: `${next.left}px`,
          top: `${next.top}px`,
          width: `${next.width}px`,
          height: `${next.height}px`,
          borderRadius: radius,
          transform: settleTransform,
          opacity: 1,
          offset: 0.74,
        },
        {
          left: `${next.left}px`,
          top: `${next.top}px`,
          width: `${next.width}px`,
          height: `${next.height}px`,
          borderRadius: radius,
          transform: 'scale(1, 1)',
          opacity: 1,
        },
      ],
      {
        duration: 460,
        easing: 'cubic-bezier(0.22, 1, 0.36, 1)',
      }
    );
    mainAnim = curMain;

    curMain.finished
      .catch(() => {})
      .finally(() => {
        if (mainAnim === curMain) {
          applyBox(main, next);
        }
      });

    // 尾随小水珠：略微滞后从原位脱离，顺着轨迹加速追上并在落点与主水滴汇合消失
    const pearlW = Math.max(14, Math.min(from.width, from.height) * 0.56);
    const pearlH = pearlW;
    const fromCx = from.left + from.width / 2;
    const fromCy = from.top + from.height / 2;
    const toCx = next.left + next.width / 2;
    const toCy = next.top + next.height / 2;
    const trailMidCx = fromCx + (toCx - fromCx) * 0.58;
    const trailMidCy = fromCy + (toCy - fromCy) * 0.58;

    const trailStretch =
      axis === 'x' ? 'scale(1.45, 0.72)' : 'scale(0.72, 1.45)';

    const curTrail = trail.animate(
      [
        {
          left: `${fromCx - pearlW / 2}px`,
          top: `${fromCy - pearlH / 2}px`,
          width: `${pearlW}px`,
          height: `${pearlH}px`,
          transform: 'scale(0.85)',
          opacity: 0.75,
        },
        {
          left: `${trailMidCx - pearlW / 2}px`,
          top: `${trailMidCy - pearlH / 2}px`,
          width: `${pearlW}px`,
          height: `${pearlH}px`,
          transform: trailStretch,
          opacity: 0.88,
          offset: 0.45,
        },
        {
          left: `${toCx - pearlW / 2}px`,
          top: `${toCy - pearlH / 2}px`,
          width: `${pearlW}px`,
          height: `${pearlH}px`,
          transform: 'scale(0.55)',
          opacity: 0,
        },
      ],
      {
        duration: 390,
        delay: 45,
        easing: 'cubic-bezier(0.25, 1, 0.5, 1)',
      }
    );
    trailAnim = curTrail;

    curTrail.finished
      .catch(() => {})
      .finally(() => {
        if (trailAnim === curTrail) {
          trail.style.opacity = '0';
        }
      });

    prevBox = next;
  }

  let destroyed = false;
  let ro: ResizeObserver | null = null;
  if (typeof ResizeObserver !== 'undefined') {
    ro = new ResizeObserver(() => {
      if (!destroyed) sync(false);
    });
    ro.observe(container);
  }

  const onResize = () => {
    if (!destroyed) sync(false);
  };
  if (typeof window !== 'undefined') {
    window.addEventListener('resize', onResize);
  }
  if (typeof document !== 'undefined' && document.fonts?.ready) {
    document.fonts.ready.then(() => {
      if (!destroyed) sync(false);
    }).catch(() => {});
  }

  return {
    sync,
    destroy() {
      destroyed = true;
      mainAnim?.cancel();
      trailAnim?.cancel();
      ro?.disconnect();
      if (typeof window !== 'undefined') {
        window.removeEventListener('resize', onResize);
      }
      layer.remove();
    },
  };
}
