/**
 * 液态磨砂透镜导航指示器引擎（零框架依赖）
 *
 * 融合两套参考动效与视觉体系（MIT License · Copyright (c) 2026 夏夏的AI灵感）：
 * - 静态 UI 仿「37-nav-lens 磨砂透镜」：径向通透磨砂透镜体 + 45° 多段冷暖折射玻璃描边 + 上沿弯月镜面高光 + 接触微影，
 *   浅色/暗色双模均清晰锐利、严格贴合各端按钮轮廓与系统品牌色；
 * - 流动轨迹仿「37-nav-ink 墨滴相连」：前沿先冲（smoothstep 0→0.764）+ 后沿滞后脱离（smoothstep 0.304→1.0）
 *   + 对称三次贝塞尔动态收腰连续液桥（支持横向底栏 x 与 PC 纵向侧栏 y）+ 抵达阻尼回弹（wave(h, 13, 5.6)）
 *   + 重复点按微压反馈 + 飞行中随时丝滑接力。
 */

const DROPLET_STYLE_ID = 'wm-liquid-droplet-style';
const SVG_NS = 'http://www.w3.org/2000/svg';
const PULSE_T = 60 / 128;

let instanceCounter = 0;

export interface LiquidDropletOptions {
  /** 导航容器元素（若为 static 会自动设为 relative） */
  container: HTMLElement;
  /** 匹配当前激活导航项的 CSS 选择器 */
  activeSelector: string;
  /** 主轴方向：横向底栏/分段条传 'x'，纵向侧栏传 'y' */
  axis: 'x' | 'y';
  /** 品牌主色 CSS 变量或颜色值，默认自动读取当前端主色 */
  accent?: string;
  /** 静止态透镜圆角；不传时优先自动贴合激活按钮自身的 border-radius */
  radius?: string;
  /** 透镜内缩边距（px），默认 0 确保 1:1 紧密贴合按钮 */
  inset?: { x?: number; y?: number };
}

export interface LiquidDropletController {
  /** 重新测量激活项位置；animate=true 时触发液体流动聚合动画 */
  sync: (animate?: boolean) => void;
  /** 触发同项轻压弹性反馈 */
  pulse?: () => void;
  /** 卸载监听并清理 DOM */
  destroy: () => void;
}

interface Box {
  left: number;
  top: number;
  width: number;
  height: number;
}

const sat = (t: number) => Math.min(1, Math.max(0, t));
const mix = (a: number, b: number, t: number) => a + (b - a) * t;
const sm = (a: number, b: number, t: number) => {
  if (b <= a) return t >= b ? 1 : 0;
  const u = sat((t - a) / (b - a));
  return u * u * (3 - 2 * u);
};
const ease = (t: number) => sm(0, 1, t);
const wave = (t: number, w = 13, d = 5.6) => (t < 0 ? 0 : Math.sin(w * t) * Math.exp(-d * t));
const bump = (t: number, mid: number, lo: number, hi = lo) => {
  const denom = t < mid ? lo : hi;
  if (denom <= 0) return 0;
  const k = (t - mid) / denom;
  return Math.exp(-(k * k));
};

function lerpBox(a: Box, b: Box, t: number): Box {
  return {
    left: mix(a.left, b.left, t),
    top: mix(a.top, b.top, t),
    width: mix(a.width, b.width, t),
    height: mix(a.height, b.height, t),
  };
}

function parseRadiusPx(raw: string, width: number, height: number): number {
  const maxR = Math.max(2, Math.min(width, height) / 2);
  const str = String(raw || '').trim();
  if (!str) return Math.min(14, maxR);
  if (str.endsWith('%')) {
    const p = parseFloat(str);
    return Number.isFinite(p) ? Math.min(maxR, (Math.min(width, height) * p) / 100) : maxR;
  }
  const px = parseFloat(str);
  if (!Number.isFinite(px)) return Math.min(14, maxR);
  return Math.max(2, Math.min(maxR, px));
}

/**
 * 按 37-nav-ink 连续贝塞尔细颈逻辑生成横向或纵向液桥 SVG Path（局部坐标原点位于 env 盒左上角）。
 */
function buildLiquidPath(
  axis: 'x' | 'y',
  bTrail: Box,
  bNose: Box,
  envLeft: number,
  envTop: number,
  radiusPx: number,
  dir: number,
  z: number,
  ring: number,
  dist: number,
): { d: string; sheenD: string; envW: number; envH: number } {
  const f = (n: number) => n.toFixed(2);

  if (axis === 'x') {
    const tCx = bTrail.left + bTrail.width / 2;
    const nCx = bNose.left + bNose.width / 2;
    const leftBox = tCx <= nCx ? bTrail : bNose;
    const rightBox = tCx <= nCx ? bNose : bTrail;

    const xMin = leftBox.left - envLeft;
    const xMax = rightBox.left + rightBox.width - envLeft;
    const baseH = (leftBox.height + rightBox.height) / 2;
    const cy = (leftBox.top + leftBox.height / 2 + rightBox.top + rightBox.height / 2) / 2 - envTop;

    // 前进端略饱满、尾随端略收束，落点叠加阻尼微振
    const hL = Math.max(10, baseH * (1 - 0.10 * z + (dir < 0 ? 0.045 : -0.045) * z + 0.045 * ring));
    const hR = Math.max(10, baseH * (1 - 0.10 * z + (dir > 0 ? 0.045 : -0.045) * z + 0.045 * ring));
    const ryL = hL / 2;
    const ryR = hR / 2;

    const rL = Math.min(radiusPx, leftBox.width * 0.46, ryL);
    const rR = Math.min(radiusPx, rightBox.width * 0.46, ryR);
    const axL = xMin + rL;
    const axR = xMax - rR;
    const bridgeW = axR - axL;

    const envW = Math.max(xMax + 4, 8);
    const envH = Math.max(cy + Math.max(ryL, ryR) + 4, 8);

    if (bridgeW <= 3) {
      const topY = cy - Math.max(ryL, ryR);
      const h = Math.max(hL, hR);
      const w = Math.max(4, xMax - xMin);
      const rr = Math.min(radiusPx, w / 2, h / 2);
      const d = roundedRectPath(xMin, topY, w, h, rr);
      const sheenD = `M ${f(xMin + rr)} ${f(topY + 1.5)} H ${f(xMax - rr)}`;
      return { d, sheenD, envW, envH };
    }

    // 37-nav-ink 动态细颈收腰：拉得越长收腰越明显，收圆时平滑回填
    const neckSpan = Math.max(72, Math.min(260, dist * 0.85));
    const stretch = sm(6, neckSpan, bridgeW);
    const waistRatio = 1 - stretch * (0.46 * z);
    const waistRy = Math.max(5, Math.min(ryL, ryR) * waistRatio);

    const w1 = bridgeW * 0.232;
    const x37 = axL + bridgeW * 0.371;
    const xMid = axL + bridgeW * 0.5;
    const x63 = axL + bridgeW * 0.629;

    const straightR = Math.max(0, (ryR - rR) * 2);
    const straightL = Math.max(0, (ryL - rL) * 2);

    const parts: string[] = [
      `M ${f(axL)} ${f(cy - ryL)}`,
      `C ${f(axL + w1)} ${f(cy - ryL)} ${f(x37)} ${f(cy - waistRy)} ${f(xMid)} ${f(cy - waistRy)}`,
      `C ${f(x63)} ${f(cy - waistRy)} ${f(axR - w1)} ${f(cy - ryR)} ${f(axR)} ${f(cy - ryR)}`,
    ];

    if (straightR <= 0.6) {
      parts.push(`A ${f(rR)} ${f(ryR)} 0 0 1 ${f(axR)} ${f(cy + ryR)}`);
    } else {
      parts.push(`A ${f(rR)} ${f(rR)} 0 0 1 ${f(xMax)} ${f(cy - ryR + rR)}`);
      parts.push(`L ${f(xMax)} ${f(cy + ryR - rR)}`);
      parts.push(`A ${f(rR)} ${f(rR)} 0 0 1 ${f(axR)} ${f(cy + ryR)}`);
    }

    parts.push(
      `C ${f(axR - w1)} ${f(cy + ryR)} ${f(x63)} ${f(cy + waistRy)} ${f(xMid)} ${f(cy + waistRy)}`,
      `C ${f(x37)} ${f(cy + waistRy)} ${f(axL + w1)} ${f(cy + ryL)} ${f(axL)} ${f(cy + ryL)}`,
    );

    if (straightL <= 0.6) {
      parts.push(`A ${f(rL)} ${f(ryL)} 0 0 1 ${f(axL)} ${f(cy - ryL)}`);
    } else {
      parts.push(`A ${f(rL)} ${f(rL)} 0 0 1 ${f(xMin)} ${f(cy + ryL - rL)}`);
      parts.push(`L ${f(xMin)} ${f(cy - ryL + rL)}`);
      parts.push(`A ${f(rL)} ${f(rL)} 0 0 1 ${f(axL)} ${f(cy - ryL)}`);
    }
    parts.push('Z');

    const sheenD = `M ${f(axL)} ${f(cy - ryL + 1.8)} C ${f(axL + w1)} ${f(cy - ryL + 1.8)} ${f(x37)} ${f(cy - waistRy + 1.8)} ${f(xMid)} ${f(cy - waistRy + 1.8)} C ${f(x63)} ${f(cy - waistRy + 1.8)} ${f(axR - w1)} ${f(cy - ryR + 1.8)} ${f(axR)} ${f(cy - ryR + 1.8)}`;
    return { d: parts.join(' '), sheenD, envW, envH };
  }

  // 纵向侧栏（axis === 'y'）：90° 转置版 37-nav-ink 连续贝塞尔液桥
  const tCy = bTrail.top + bTrail.height / 2;
  const nCy = bNose.top + bNose.height / 2;
  const topBox = tCy <= nCy ? bTrail : bNose;
  const botBox = tCy <= nCy ? bNose : bTrail;

  const yMin = topBox.top - envTop;
  const yMax = botBox.top + botBox.height - envTop;
  const baseW = (topBox.width + botBox.width) / 2;
  const cx = (topBox.left + topBox.width / 2 + botBox.left + botBox.width / 2) / 2 - envLeft;

  const wT = Math.max(16, baseW * (1 - 0.065 * z + (dir < 0 ? 0.03 : -0.03) * z + 0.028 * ring));
  const wB = Math.max(16, baseW * (1 - 0.065 * z + (dir > 0 ? 0.03 : -0.03) * z + 0.028 * ring));
  const rxT = wT / 2;
  const rxB = wB / 2;

  const rT = Math.min(radiusPx, topBox.height * 0.46, rxT);
  const rB = Math.min(radiusPx, botBox.height * 0.46, rxB);
  const ayT = yMin + rT;
  const ayB = yMax - rB;
  const bridgeH = ayB - ayT;

  const envW = Math.max(cx + Math.max(rxT, rxB) + 4, 8);
  const envH = Math.max(yMax + 4, 8);

  if (bridgeH <= 3) {
    const leftX = cx - Math.max(rxT, rxB);
    const w = Math.max(wT, wB);
    const h = Math.max(4, yMax - yMin);
    const rr = Math.min(radiusPx, w / 2, h / 2);
    const d = roundedRectPath(leftX, yMin, w, h, rr);
    const sheenD = `M ${f(leftX + rr)} ${f(yMin + 1.5)} H ${f(leftX + w - rr)}`;
    return { d, sheenD, envW, envH };
  }

  // 纵向宽按钮收腰克制优美（最窄收至 ~64%），保持液态张力而不显尖锐
  const neckSpan = Math.max(54, Math.min(220, dist * 0.85));
  const stretch = sm(6, neckSpan, bridgeH);
  const waistRatio = 1 - stretch * (0.36 * z);
  const waistRx = Math.max(10, Math.min(rxT, rxB) * waistRatio);

  const h1 = bridgeH * 0.232;
  const y37 = ayT + bridgeH * 0.371;
  const yMid = ayT + bridgeH * 0.5;
  const y63 = ayT + bridgeH * 0.629;

  const straightT = Math.max(0, (rxT - rT) * 2);
  const straightB = Math.max(0, (rxB - rB) * 2);

  const parts: string[] = [];
  // 顶部圆角帽（左 → 右）
  if (straightT <= 0.6) {
    parts.push(`M ${f(cx - rxT)} ${f(ayT)} A ${f(rxT)} ${f(rT)} 0 0 1 ${f(cx + rxT)} ${f(ayT)}`);
  } else {
    parts.push(
      `M ${f(cx - rxT)} ${f(ayT)}`,
      `A ${f(rT)} ${f(rT)} 0 0 1 ${f(cx - rxT + rT)} ${f(yMin)}`,
      `L ${f(cx + rxT - rT)} ${f(yMin)}`,
      `A ${f(rT)} ${f(rT)} 0 0 1 ${f(cx + rxT)} ${f(ayT)}`,
    );
  }

  // 右侧液桥腰线（上 → 下）
  parts.push(
    `C ${f(cx + rxT)} ${f(ayT + h1)} ${f(cx + waistRx)} ${f(y37)} ${f(cx + waistRx)} ${f(yMid)}`,
    `C ${f(cx + waistRx)} ${f(y63)} ${f(cx + rxB)} ${f(ayB - h1)} ${f(cx + rxB)} ${f(ayB)}`,
  );

  // 底部圆角帽（右 → 左）
  if (straightB <= 0.6) {
    parts.push(`A ${f(rxB)} ${f(rB)} 0 0 1 ${f(cx - rxB)} ${f(ayB)}`);
  } else {
    parts.push(
      `A ${f(rB)} ${f(rB)} 0 0 1 ${f(cx + rxB - rB)} ${f(yMax)}`,
      `L ${f(cx - rxB + rB)} ${f(yMax)}`,
      `A ${f(rB)} ${f(rB)} 0 0 1 ${f(cx - rxB)} ${f(ayB)}`,
    );
  }

  // 左侧液桥腰线（下 → 上）
  parts.push(
    `C ${f(cx - rxB)} ${f(ayB - h1)} ${f(cx - waistRx)} ${f(y63)} ${f(cx - waistRx)} ${f(yMid)}`,
    `C ${f(cx - waistRx)} ${f(y37)} ${f(cx - rxT)} ${f(ayT + h1)} ${f(cx - rxT)} ${f(ayT)}`,
    'Z',
  );

  const sheenD = `M ${f(cx - rxT + rT)} ${f(yMin + 1.8)} H ${f(cx + rxT - rT)}`;
  return { d: parts.join(' '), sheenD, envW, envH };
}

function roundedRectPath(x: number, y: number, w: number, h: number, r: number): string {
  const f = (n: number) => n.toFixed(2);
  const rr = Math.max(0, Math.min(r, w / 2, h / 2));
  return [
    `M ${f(x + rr)} ${f(y)}`,
    `H ${f(x + w - rr)}`,
    `A ${f(rr)} ${f(rr)} 0 0 1 ${f(x + w)} ${f(y + rr)}`,
    `V ${f(y + h - rr)}`,
    `A ${f(rr)} ${f(rr)} 0 0 1 ${f(x + w - rr)} ${f(y + h)}`,
    `H ${f(x + rr)}`,
    `A ${f(rr)} ${f(rr)} 0 0 1 ${f(x)} ${f(y + h - rr)}`,
    `V ${f(y + rr)}`,
    `A ${f(rr)} ${f(rr)} 0 0 1 ${f(x + rr)} ${f(y)}`,
    'Z',
  ].join(' ');
}

function ensureDropletStyles() {
  if (typeof document === 'undefined') return;
  if (document.getElementById(DROPLET_STYLE_ID)) return;
  const style = document.createElement('style');
  style.id = DROPLET_STYLE_ID;
  style.textContent = `
    /* 0x0 锚点层：原点严格锁定容器滚动内容区左上角，绝不撑开滚动条也不裁剪长侧栏 */
    .wm-droplet-layer {
      position: absolute;
      left: 0;
      top: 0;
      width: 0;
      height: 0;
      pointer-events: none;
      z-index: 0;
      overflow: visible;

      /* 37-nav-lens 磨砂透镜双模语义变量（浅色模式默认） */
      --wm-dl-fill-core: rgba(255, 255, 255, 0.92);
      --wm-dl-fill-mid: rgba(244, 248, 255, 0.80);
      --wm-dl-fill-edge: rgba(255, 255, 255, 0.88);
      --wm-dl-rim-hi: rgba(255, 255, 255, 0.98);
      --wm-dl-rim-mid: rgba(15, 23, 42, 0.14);
      --wm-dl-rim-lo: rgba(255, 255, 255, 0.92);
      --wm-dl-sheen: rgba(255, 255, 255, 0.86);
    }

    html[data-theme="dark"] .wm-droplet-layer,
    html.dark .wm-droplet-layer {
      --wm-dl-fill-core: rgba(255, 255, 255, 0.20);
      --wm-dl-fill-mid: rgba(32, 38, 52, 0.54);
      --wm-dl-fill-edge: rgba(255, 255, 255, 0.14);
      --wm-dl-rim-hi: rgba(255, 255, 255, 0.62);
      --wm-dl-rim-mid: rgba(6, 9, 16, 0.45);
      --wm-dl-rim-lo: rgba(255, 255, 255, 0.46);
      --wm-dl-sheen: rgba(255, 255, 255, 0.52);
    }

    /* 静止态：37-nav-lens 磨砂透镜（贴合按钮轮廓 + 45° 多段折射描边 + 内弧微光 + 接触微影） */
    .wm-droplet-main {
      position: absolute;
      left: 0;
      top: 0;
      pointer-events: none;
      box-sizing: border-box;
      opacity: 0;
      transform-origin: center center;
      will-change: left, top, width, height, transform, opacity;
      overflow: hidden;

      background: radial-gradient(
        125% 135% at 22% 12%,
        rgba(255, 255, 255, 0.92) 0%,
        rgba(244, 248, 255, 0.78) 58%,
        rgba(255, 255, 255, 0.86) 100%
      );
      background: radial-gradient(
        125% 135% at 22% 12%,
        rgba(255, 255, 255, 0.94) 0%,
        color-mix(in srgb, var(--wm-droplet-accent, #007aff) 11%, rgba(246, 249, 255, 0.82)) 58%,
        color-mix(in srgb, var(--wm-droplet-accent, #007aff) 17%, rgba(255, 255, 255, 0.90)) 100%
      );
      backdrop-filter: blur(14px) saturate(185%) brightness(1.02);
      -webkit-backdrop-filter: blur(14px) saturate(185%) brightness(1.02);
      box-shadow:
        inset 0 1px 0.5px rgba(255, 255, 255, 0.96),
        inset 0 -1px 1px color-mix(in srgb, var(--wm-droplet-accent, #007aff) 14%, rgba(15, 23, 42, 0.08)),
        0 3px 11px color-mix(in srgb, var(--wm-droplet-accent, #007aff) 14%, rgba(15, 23, 42, 0.07)),
        0 1px 2px rgba(15, 23, 42, 0.06);
    }

    /* 37-nav-lens 标志性 45° 多段冷暖光学折射边（在浅色侧栏上依然清晰锐利、不发灰不隐身） */
    .wm-droplet-main::before {
      content: '';
      position: absolute;
      inset: 0;
      border-radius: inherit;
      padding: 1.15px;
      background: linear-gradient(
        135deg,
        rgba(255, 255, 255, 0.98) 0%,
        color-mix(in srgb, var(--wm-droplet-accent, #007aff) 30%, rgba(255, 255, 255, 0.72)) 26%,
        color-mix(in srgb, var(--wm-droplet-accent, #007aff) 18%, rgba(15, 23, 42, 0.16)) 52%,
        color-mix(in srgb, var(--wm-droplet-accent, #007aff) 36%, rgba(255, 255, 255, 0.85)) 78%,
        rgba(255, 255, 255, 0.94) 100%
      );
      -webkit-mask: linear-gradient(#fff 0 0) content-box, linear-gradient(#fff 0 0);
      -webkit-mask-composite: xor;
      mask: linear-gradient(#fff 0 0) content-box, linear-gradient(#fff 0 0);
      mask-composite: exclude;
      pointer-events: none;
    }

    /* 上沿左上弯月镜面高光 + 右下极淡反射光弧 */
    .wm-droplet-main::after {
      content: '';
      position: absolute;
      inset: 0;
      border-radius: inherit;
      background:
        radial-gradient(62% 46% at 24% 4%, rgba(255, 255, 255, 0.76) 0%, rgba(255, 255, 255, 0) 72%),
        radial-gradient(54% 42% at 84% 96%, color-mix(in srgb, var(--wm-droplet-accent, #007aff) 18%, rgba(255, 255, 255, 0.35)) 0%, transparent 74%);
      pointer-events: none;
    }

    /* 流动中：由同坐标 SVG 负责异形液桥描边与弯月高光，避免矩形伪元素穿帮 */
    .wm-droplet-main.is-flowing::before,
    .wm-droplet-main.is-flowing::after {
      opacity: 0;
    }
    .wm-droplet-main.is-flowing {
      box-shadow: none;
    }

    /* 暗色模式：37-nav-lens 深邃光学磨砂透镜 */
    html[data-theme="dark"] .wm-droplet-main,
    html.dark .wm-droplet-main {
      background: radial-gradient(
        125% 135% at 22% 14%,
        rgba(255, 255, 255, 0.20) 0%,
        rgba(34, 40, 54, 0.56) 58%,
        rgba(255, 255, 255, 0.12) 100%
      );
      background: radial-gradient(
        125% 135% at 22% 14%,
        color-mix(in srgb, var(--wm-droplet-accent, #0a84ff) 24%, rgba(255, 255, 255, 0.22)) 0%,
        color-mix(in srgb, var(--wm-droplet-accent, #0a84ff) 14%, rgba(28, 32, 42, 0.62)) 58%,
        color-mix(in srgb, var(--wm-droplet-accent, #0a84ff) 22%, rgba(255, 255, 255, 0.12)) 100%
      );
      backdrop-filter: blur(16px) saturate(185%) brightness(1.06);
      -webkit-backdrop-filter: blur(16px) saturate(185%) brightness(1.06);
      box-shadow:
        inset 0 1px 0.5px rgba(255, 255, 255, 0.34),
        inset 0 -1px 1px rgba(0, 0, 0, 0.42),
        0 4px 16px rgba(0, 0, 0, 0.38),
        0 0 14px color-mix(in srgb, var(--wm-droplet-accent, #0a84ff) 18%, transparent);
    }

    html[data-theme="dark"] .wm-droplet-main::before,
    html.dark .wm-droplet-main::before {
      background: linear-gradient(
        135deg,
        rgba(255, 255, 255, 0.64) 0%,
        color-mix(in srgb, var(--wm-droplet-accent, #0a84ff) 42%, rgba(255, 255, 255, 0.24)) 28%,
        rgba(8, 10, 18, 0.46) 52%,
        color-mix(in srgb, var(--wm-droplet-accent, #0a84ff) 52%, rgba(255, 255, 255, 0.38)) 80%,
        rgba(255, 255, 255, 0.52) 100%
      );
    }

    html[data-theme="dark"] .wm-droplet-main::after,
    html.dark .wm-droplet-main::after {
      background:
        radial-gradient(62% 46% at 24% 4%, rgba(255, 255, 255, 0.34) 0%, rgba(255, 255, 255, 0) 72%),
        radial-gradient(56% 44% at 84% 96%, color-mix(in srgb, var(--wm-droplet-accent, #0a84ff) 32%, transparent) 0%, transparent 74%);
    }

    /* 流动中叠加的精确液桥 SVG 透镜描边与高光层 */
    .wm-droplet-svg {
      position: absolute;
      left: 0;
      top: 0;
      overflow: visible;
      pointer-events: none;
      opacity: 0;
      will-change: left, top, opacity;
    }

    /* 落点柔和聚焦光环（参考 37-nav-ink / 37-nav-lens focus()） */
    .wm-droplet-focus {
      position: absolute;
      left: 0;
      top: 0;
      pointer-events: none;
      box-sizing: border-box;
      opacity: 0;
      border: 1.5px solid color-mix(in srgb, var(--wm-droplet-accent, #007aff) 42%, rgba(255, 255, 255, 0.65));
      background: color-mix(in srgb, var(--wm-droplet-accent, #007aff) 8%, transparent);
      transform-origin: center center;
      will-change: transform, opacity;
    }
  `;
  document.head.appendChild(style);
}

export function createLiquidDropletController(options: LiquidDropletOptions): LiquidDropletController {
  ensureDropletStyles();

  const { container, activeSelector, axis, accent, inset } = options;
  const insetX = inset?.x ?? 0;
  const insetY = inset?.y ?? 0;
  const uid = ++instanceCounter;
  const supportsClipPath =
    typeof CSS !== 'undefined' &&
    typeof CSS.supports === 'function' &&
    CSS.supports('clip-path', 'path("M 0 0 L 1 1")');

  if (typeof window !== 'undefined' && getComputedStyle(container).position === 'static') {
    container.style.position = 'relative';
  }

  const layer = document.createElement('div');
  layer.className = 'wm-droplet-layer';
  layer.setAttribute('aria-hidden', 'true');
  if (accent) {
    layer.style.setProperty('--wm-droplet-accent', accent);
  }

  const focusEl = document.createElement('div');
  focusEl.className = 'wm-droplet-focus';

  const main = document.createElement('div');
  main.className = 'wm-droplet-main';

  // 流动液桥 SVG 光学覆盖层（每实例独立 gradient ID，避免同页多导航冲突）
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('class', 'wm-droplet-svg');
  svg.setAttribute('aria-hidden', 'true');

  const fillGradId = `wm-dl-fill-${uid}`;
  const rimGradId = `wm-dl-rim-${uid}`;
  const defs = document.createElementNS(SVG_NS, 'defs');
  defs.innerHTML = `
    <linearGradient id="${fillGradId}" x1="15%" y1="0%" x2="85%" y2="100%">
      <stop offset="0%" stop-color="var(--wm-dl-fill-core)" stop-opacity="0.72" />
      <stop offset="55%" stop-color="var(--wm-droplet-accent, #007aff)" stop-opacity="0.14" />
      <stop offset="100%" stop-color="var(--wm-dl-fill-edge)" stop-opacity="0.62" />
    </linearGradient>
    <linearGradient id="${rimGradId}" x1="0%" y1="0%" x2="100%" y2="100%">
      <stop offset="0%" stop-color="var(--wm-dl-rim-hi)" />
      <stop offset="28%" stop-color="var(--wm-droplet-accent, #007aff)" stop-opacity="0.45" />
      <stop offset="52%" stop-color="var(--wm-dl-rim-mid)" />
      <stop offset="80%" stop-color="var(--wm-droplet-accent, #007aff)" stop-opacity="0.52" />
      <stop offset="100%" stop-color="var(--wm-dl-rim-lo)" />
    </linearGradient>
  `;

  const blobPath = document.createElementNS(SVG_NS, 'path');
  blobPath.setAttribute('fill', supportsClipPath ? 'transparent' : `url(#${fillGradId})`);
  blobPath.setAttribute('stroke', `url(#${rimGradId})`);
  blobPath.setAttribute('stroke-width', '1.35');
  blobPath.setAttribute('stroke-linejoin', 'round');
  blobPath.setAttribute('stroke-linecap', 'round');

  const sheenPath = document.createElementNS(SVG_NS, 'path');
  sheenPath.setAttribute('fill', 'none');
  sheenPath.setAttribute('stroke', 'var(--wm-dl-sheen)');
  sheenPath.setAttribute('stroke-width', '1.25');
  sheenPath.setAttribute('stroke-linecap', 'round');
  sheenPath.setAttribute('opacity', '0.78');

  svg.appendChild(defs);
  svg.appendChild(blobPath);
  svg.appendChild(sheenPath);

  layer.appendChild(focusEl);
  layer.appendChild(main);
  layer.appendChild(svg);
  container.insertBefore(layer, container.firstChild);

  let prevBox: Box | null = null;
  let currentVisualBox: Box | null = null;
  let activeRadiusCss = options.radius || (axis === 'x' ? '999px' : '12px');
  let observedActiveEl: HTMLElement | null = null;
  let rafId = 0;
  let finishTimer: number | null = null;
  let mutRafId = 0;
  let destroyed = false;

  interface MotionState {
    from: Box;
    to: Box;
    radiusPx: number;
    radiusCss: string;
    dir: number;
    dist: number;
    length: number;
    startMs: number;
    same: boolean;
  }

  let motion: MotionState | null = null;

  function resolveRadiusCss(active: HTMLElement, box: Box): string {
    if (options.radius) return options.radius;
    if (typeof window !== 'undefined') {
      const br = getComputedStyle(active).borderTopLeftRadius;
      if (br && parseFloat(br) > 0) return br;
    }
    return axis === 'x' ? `${Math.round(Math.min(box.width, box.height) / 2)}px` : '12px';
  }

  /**
   * 测量激活按钮相对于 container 滚动内容区的真实布局坐标（免疫 :active scale()、过渡变换与容器边框偏差）。
   */
  function measureActive(): { box: Box; el: HTMLElement; radiusCss: string } | null {
    if (container.offsetWidth === 0 || container.offsetHeight === 0) return null;
    const active = container.querySelector<HTMLElement>(activeSelector);
    if (!active || active.offsetWidth === 0 || active.offsetHeight === 0) return null;

    let left = 0;
    let top = 0;
    let node: HTMLElement | null = active;
    let reached = false;
    while (node) {
      if (node === container) {
        reached = true;
        break;
      }
      left += node.offsetLeft;
      top += node.offsetTop;
      const parent = node.offsetParent as HTMLElement | null;
      if (parent && parent !== container) {
        left += parent.clientLeft;
        top += parent.clientTop;
      }
      node = parent;
    }

    let box: Box;
    if (reached) {
      box = {
        left: left + insetX,
        top: top + insetY,
        width: Math.max(8, active.offsetWidth - insetX * 2),
        height: Math.max(8, active.offsetHeight - insetY * 2),
      };
    } else {
      const cRect = container.getBoundingClientRect();
      const aRect = active.getBoundingClientRect();
      if (cRect.width === 0 || cRect.height === 0 || aRect.width === 0 || aRect.height === 0) return null;
      box = {
        left: aRect.left - cRect.left - container.clientLeft + container.scrollLeft + insetX,
        top: aRect.top - cRect.top - container.clientTop + container.scrollTop + insetY,
        width: Math.max(8, active.offsetWidth - insetX * 2),
        height: Math.max(8, active.offsetHeight - insetY * 2),
      };
    }

    return { box, el: active, radiusCss: resolveRadiusCss(active, box) };
  }

  function applyStaticBox(box: Box, radiusCss: string) {
    main.classList.remove('is-flowing');
    main.style.left = `${box.left}px`;
    main.style.top = `${box.top}px`;
    main.style.width = `${box.width}px`;
    main.style.height = `${box.height}px`;
    main.style.borderRadius = radiusCss;
    main.style.clipPath = '';
    main.style.transform = 'scale(1, 1)';
    main.style.opacity = '1';

    svg.style.opacity = '0';
    focusEl.style.opacity = '0';
    currentVisualBox = { ...box };
  }

  function stopAnim() {
    if (rafId) {
      cancelAnimationFrame(rafId);
      rafId = 0;
    }
    if (finishTimer !== null) {
      clearTimeout(finishTimer);
      finishTimer = null;
    }
    motion = null;
  }

  function renderMotionAt(nowMs: number) {
    if (destroyed || !motion) return;

    const elapsed = Math.max(0, (nowMs - motion.startMs) / 1000);
    const a = sat(elapsed / motion.length);
    const u = ease(a);
    const h = (elapsed - motion.length) / PULSE_T;
    const z = motion.same ? 0 : Math.sin(Math.PI * a);
    const ring = wave(h, 13, 5.6);
    const hit = bump(h, 0, 0.12, 0.11);

    // 落点聚焦光环（参考 37-nav-ink / 37-nav-lens focus()）
    if (h >= -0.06 && h <= 0.56) {
      const fFade = sm(-0.06, 0.04, h) * (1 - sm(0.06, 0.52, h));
      const fExpand = 1 - Math.pow(1 - sat((h + 0.04) / 0.56), 3);
      const scaleX = 1 + fExpand * (axis === 'x' ? 0.12 : 0.06);
      const scaleY = 1 + fExpand * (axis === 'x' ? 0.16 : 0.16);
      focusEl.style.left = `${motion.to.left}px`;
      focusEl.style.top = `${motion.to.top}px`;
      focusEl.style.width = `${motion.to.width}px`;
      focusEl.style.height = `${motion.to.height}px`;
      focusEl.style.borderRadius = motion.radiusCss;
      focusEl.style.transform = `scale(${scaleX.toFixed(3)}, ${scaleY.toFixed(3)})`;
      focusEl.style.opacity = (fFade * 0.65).toFixed(3);
    } else {
      focusEl.style.opacity = '0';
    }

    if (motion.same) {
      // 同项轻压回弹反馈（无液桥拉扯，纯磨砂透镜微压弹性）
      const s = 1 - 0.045 * hit + 0.032 * ring;
      applyStaticBox(motion.to, motion.radiusCss);
      main.style.transform = `scale(${s.toFixed(4)})`;
    } else if (a < 1) {
      // 37-nav-ink 前沿先冲 + 后沿滞后连续贝塞尔液桥
      const trail = u <= 0 ? 0 : sm(0.304, 1.0, u);
      const nose = sm(0.0, 0.764, u);
      const bTrail = lerpBox(motion.from, motion.to, trail);
      const bNose = lerpBox(motion.from, motion.to, nose);

      // 记录当前重心盒，便于飞行中连点无缝接力
      currentVisualBox = lerpBox(motion.from, motion.to, u);

      const pad = 6;
      const envLeft = Math.min(bTrail.left, bNose.left) - pad;
      const envTop = Math.min(bTrail.top, bNose.top) - pad;
      const envRight = Math.max(bTrail.left + bTrail.width, bNose.left + bNose.width) + pad;
      const envBottom = Math.max(bTrail.top + bTrail.height, bNose.top + bNose.height) + pad;
      const envW = Math.max(8, envRight - envLeft);
      const envH = Math.max(8, envBottom - envTop);

      const { d, sheenD } = buildLiquidPath(
        axis,
        bTrail,
        bNose,
        envLeft,
        envTop,
        motion.radiusPx,
        motion.dir,
        z,
        ring,
        motion.dist,
      );

      main.classList.add('is-flowing');
      main.style.left = `${envLeft}px`;
      main.style.top = `${envTop}px`;
      main.style.width = `${envW}px`;
      main.style.height = `${envH}px`;
      main.style.borderRadius = '0px';
      main.style.transform = 'scale(1, 1)';
      main.style.opacity = '1';
      if (supportsClipPath) {
        main.style.clipPath = `path("${d}")`;
      } else {
        main.style.opacity = '0';
      }

      svg.style.left = `${envLeft}px`;
      svg.style.top = `${envTop}px`;
      svg.setAttribute('width', `${Math.ceil(envW)}`);
      svg.setAttribute('height', `${Math.ceil(envH)}`);
      svg.setAttribute('viewBox', `0 0 ${envW.toFixed(2)} ${envH.toFixed(2)}`);
      blobPath.setAttribute('d', d);
      sheenPath.setAttribute('d', sheenD);
      svg.style.opacity = '1';
    } else {
      // 抵达目标按钮：切换回锐利静止态磨砂透镜 + 阻尼余振收圆
      const sx = axis === 'x' ? 1 - 0.036 * hit + 0.032 * ring : 1 + 0.024 * hit - 0.022 * ring;
      const sy = axis === 'x' ? 1 + 0.042 * hit - 0.032 * ring : 1 - 0.036 * hit + 0.034 * ring;
      main.classList.remove('is-flowing');
      main.style.left = `${motion.to.left}px`;
      main.style.top = `${motion.to.top}px`;
      main.style.width = `${motion.to.width}px`;
      main.style.height = `${motion.to.height}px`;
      main.style.borderRadius = motion.radiusCss;
      main.style.clipPath = '';
      main.style.transform = `scale(${sx.toFixed(4)}, ${sy.toFixed(4)})`;
      main.style.opacity = '1';
      svg.style.opacity = '0';
      currentVisualBox = { ...motion.to };
    }

    if (h > 1.05) {
      const dest = motion.to;
      const destRadius = motion.radiusCss;
      stopAnim();
      applyStaticBox(dest, destRadius);
      return;
    }

    rafId = requestAnimationFrame(tick);
  }

  function tick() {
    rafId = 0;
    renderMotionAt(performance.now());
  }

  function startMotion(from: Box, to: Box, radiusCss: string, same: boolean) {
    stopAnim();
    const dx = to.left + to.width / 2 - (from.left + from.width / 2);
    const dy = to.top + to.height / 2 - (from.top + from.height / 2);
    const dist = Math.hypot(dx, dy);
    const axisDelta = axis === 'x' ? dx : dy;
    const stepUnit = Math.max(24, axis === 'x' ? to.width : to.height);
    const steps = Math.min(6, dist / stepUnit);
    // 复刻 37-nav-ink 时长公式：跨单格迅捷干脆，跨多格舒展流畅
    const length = same ? 0.065 : 0.215 + 0.036 * steps;
    const now = performance.now();

    motion = {
      from: { ...from },
      to: { ...to },
      radiusPx: parseRadiusPx(radiusCss, to.width, to.height),
      radiusCss,
      dir: Math.sign(axisDelta) || 1,
      dist,
      length,
      startMs: now,
      same,
    };

    // 兜底完成定时器：即使页面切路由掉帧或后台节流 rAF，也保证按时收敛回静止态磨砂透镜
    const totalMs = Math.ceil((length + PULSE_T * 1.08) * 1000) + 60;
    finishTimer = window.setTimeout(() => {
      finishTimer = null;
      if (destroyed || !motion) return;
      const latest = measureActive();
      const dest = latest ? latest.box : motion.to;
      const destRadius = latest ? latest.radiusCss : motion.radiusCss;
      stopAnim();
      applyStaticBox(dest, destRadius);
      prevBox = { ...dest };
    }, totalMs);

    // 立即绘制起步态并推入下一帧，避免首个 100ms 窗口空帧
    renderMotionAt(now + 16);
  }

  function rebindActiveObserver(activeEl: HTMLElement | null) {
    if (!ro || observedActiveEl === activeEl) return;
    if (observedActiveEl) ro.unobserve(observedActiveEl);
    observedActiveEl = activeEl;
    if (observedActiveEl) ro.observe(observedActiveEl);
  }

  function sync(animate = true) {
    if (destroyed) return;
    const measured = measureActive();
    if (!measured) {
      stopAnim();
      main.style.opacity = '0';
      svg.style.opacity = '0';
      focusEl.style.opacity = '0';
      prevBox = null;
      currentVisualBox = null;
      rebindActiveObserver(null);
      return;
    }

    const { box: next, el, radiusCss } = measured;
    activeRadiusCss = radiusCss;
    rebindActiveObserver(el);

    const reducedMotion =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;

    if (!animate || !prevBox || reducedMotion) {
      stopAnim();
      applyStaticBox(next, radiusCss);
      prevBox = { ...next };
      return;
    }

    // 已在飞往同一目标盒时直接续跑当前液桥动画，避免路由 watch 与 MutationObserver 双触发打断
    if (
      motion &&
      !motion.same &&
      Math.abs(next.left - motion.to.left) < 1.5 &&
      Math.abs(next.top - motion.to.top) < 1.5 &&
      Math.abs(next.width - motion.to.width) < 1.5 &&
      Math.abs(next.height - motion.to.height) < 1.5
    ) {
      prevBox = { ...next };
      return;
    }

    const startBox = currentVisualBox || prevBox;
    const dx = next.left + next.width / 2 - (startBox.left + startBox.width / 2);
    const dy = next.top + next.height / 2 - (startBox.top + startBox.height / 2);
    const dist = Math.hypot(dx, dy);

    if (
      dist < 1.5 &&
      Math.abs(next.width - startBox.width) < 1.5 &&
      Math.abs(next.height - startBox.height) < 1.5
    ) {
      if (!motion) {
        applyStaticBox(next, radiusCss);
      }
      prevBox = { ...next };
      return;
    }

    startMotion(startBox, next, radiusCss, false);
    prevBox = { ...next };
  }

  function pulse() {
    if (destroyed) return;
    const reducedMotion =
      typeof window !== 'undefined' &&
      window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    if (reducedMotion || motion) return;
    const measured = measureActive();
    if (!measured) return;
    startMotion(measured.box, measured.box, measured.radiusCss, true);
    prevBox = { ...measured.box };
  }

  // 同项重复点击自动给予轻微按压回弹反馈（参考 37-nav-ink / 37-nav-lens）
  const onPointerDown = (e: PointerEvent) => {
    if (destroyed || e.button !== 0) return;
    const target = e.target as HTMLElement | null;
    const active = container.querySelector<HTMLElement>(activeSelector);
    if (active && target && active.contains(target)) {
      pulse();
    }
  };
  container.addEventListener('pointerdown', onPointerDown, { passive: true });

  let ro: ResizeObserver | null = null;
  if (typeof ResizeObserver !== 'undefined') {
    ro = new ResizeObserver(() => {
      if (!destroyed && !motion) sync(false);
    });
    ro.observe(container);
  }

  // 自动感知容器内激活类切换（.active / .is-active），兜底同步任意懒加载或异步路由切换
  let mo: MutationObserver | null = null;
  if (typeof MutationObserver !== 'undefined') {
    mo = new MutationObserver((records) => {
      if (destroyed) return;
      for (const rec of records) {
        if (rec.target === layer || layer.contains(rec.target)) continue;
        if (!mutRafId) {
          mutRafId = requestAnimationFrame(() => {
            mutRafId = 0;
            if (!destroyed) sync(true);
          });
        }
        break;
      }
    });
    mo.observe(container, { subtree: true, attributes: true, attributeFilter: ['class'] });
  }

  const onResize = () => {
    if (destroyed) return;
    if (motion) {
      const latest = measureActive();
      if (latest) {
        motion.to = { ...latest.box };
        motion.radiusCss = latest.radiusCss;
        motion.radiusPx = parseRadiusPx(latest.radiusCss, latest.box.width, latest.box.height);
        prevBox = { ...latest.box };
      }
      return;
    }
    sync(false);
  };
  if (typeof window !== 'undefined') {
    window.addEventListener('resize', onResize);
  }
  if (typeof document !== 'undefined' && document.fonts?.ready) {
    document.fonts.ready
      .then(() => {
        if (!destroyed && !motion) sync(false);
      })
      .catch(() => {});
  }

  return {
    sync,
    pulse,
    destroy() {
      destroyed = true;
      stopAnim();
      if (mutRafId) {
        cancelAnimationFrame(mutRafId);
        mutRafId = 0;
      }
      ro?.disconnect();
      mo?.disconnect();
      observedActiveEl = null;
      container.removeEventListener('pointerdown', onPointerDown);
      if (typeof window !== 'undefined') {
        window.removeEventListener('resize', onResize);
      }
      layer.remove();
    },
  };
}
