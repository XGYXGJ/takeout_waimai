/**
 * Apple Liquid Glass（Apple Music · iOS 26 / macOS Tahoe 克制光学版）
 *
 * 设计原则（对标 Apple Music 底部悬浮导航条、迷你播放胶囊与 macOS 侧栏）：
 * 1. 丝滑柔和的色彩透射：blur(18px~20px) + saturate(165%)，让菜品/封面色彩化作柔和光晕，绝不杂乱抢文字；
 * 2. 克制细腻的弯液面边缘折射：Snell 折射位移仅作用于最外圈斜角（scale 4.5~6.5px，零彩虹色散），
 *    去掉夸张畸变与塑料白边，呈现安静通透的高级玻璃质感；
 * 3. 发丝级 45° 菲涅尔微光边：极低不透明度的细微镜面轮廓，浅/暗双模均自然融入画布。
 */

const SVG_CONTAINER_ID = 'wm-liquid-glass-svg-defs';
const STYLE_ID = 'wm-liquid-glass-runtime-style';

export interface LiquidGlassInitOptions {
  /** 是否在 Chromium 内核启用轻量 SVG 光学折射，默认 true */
  enableRefraction?: boolean;
}

/** 检测当前浏览器是否原生支持 backdrop-filter 引用 SVG filter（仅桌面 Chromium/Edge 与 Android Chromium WebView；排除 iOS WebKit 系 CriOS/FxiOS） */
function supportsBackdropSvgFilter(): boolean {
  if (typeof window === 'undefined' || typeof navigator === 'undefined') return false;
  const ua = navigator.userAgent || '';
  const isIosWebKit = /CriOS\/|FxiOS\/|EdgiOS\/|iPhone|iPad|iPod/i.test(ua);
  if (isIosWebKit) return false;
  const isChromium = /Chrome\/|Edg\/|Android.*AppleWebKit/.test(ua) && !/Firefox\//.test(ua);
  const isSafariOnly = /Safari\//.test(ua) && !/Chrome\/|Chromium\/|Edg\/|Android/.test(ua);
  if (!isChromium || isSafariOnly) return false;
  return typeof CSS !== 'undefined' && typeof CSS.supports === 'function'
    && (CSS.supports('backdrop-filter', 'blur(4px)') || CSS.supports('-webkit-backdrop-filter', 'blur(4px)'));
}

function roundedRectSdf(px: number, py: number, hw: number, hh: number, r: number): number {
  const qx = Math.abs(px) - (hw - r);
  const qy = Math.abs(py) - (hh - r);
  const ox = Math.max(qx, 0);
  const oy = Math.max(qy, 0);
  return Math.hypot(ox, oy) + Math.min(Math.max(qx, qy), 0) - r;
}

/**
 * 生成克制、平滑的光学折射位移图（Displacement Map）与极细菲涅尔镜面边贴图（Specular Rim Map）。
 * 仅在最外圈极窄斜角处轻微折射，中心 85%+ 区域完全平坦零畸变。
 */
function generateOpticalMaps(
  width: number,
  height: number,
  radius: number,
  bevelWidth: number,
  ior = 1.42,
): { displacementUrl: string; specularUrl: string } {
  const dispCanvas = document.createElement('canvas');
  dispCanvas.width = width;
  dispCanvas.height = height;
  const dispCtx = dispCanvas.getContext('2d');

  const specCanvas = document.createElement('canvas');
  specCanvas.width = width;
  specCanvas.height = height;
  const specCtx = specCanvas.getContext('2d');

  if (!dispCtx || !specCtx) {
    return { displacementUrl: '', specularUrl: '' };
  }

  const dispImg = dispCtx.createImageData(width, height);
  const specImg = specCtx.createImageData(width, height);
  const dData = dispImg.data;
  const sData = specImg.data;

  const hw = width / 2;
  const hh = height / 2;
  const r = Math.min(radius, hw, hh);
  const bevel = Math.max(4, Math.min(bevelWidth, Math.min(hw, hh) * 0.55));

  const rawDx = new Float32Array(width * height);
  const rawDy = new Float32Array(width * height);
  let maxMag = 1e-4;

  // 柔和顶光 + 轻微对角补光（Apple Music 标志性上沿细银光）
  const lx1 = -0.35;
  const ly1 = -0.94;
  const lx2 = 0.45;
  const ly2 = 0.89;

  for (let y = 0; y < height; y++) {
    const py = y + 0.5 - hh;
    for (let x = 0; x < width; x++) {
      const px = x + 0.5 - hw;
      const idx = y * width + x;
      const pIdx = idx * 4;

      const sdf = roundedRectSdf(px, py, hw, hh, r);
      const distInside = -sdf;

      if (distInside <= 0 || distInside >= bevel) {
        rawDx[idx] = 0;
        rawDy[idx] = 0;
        sData[pIdx] = 255;
        sData[pIdx + 1] = 255;
        sData[pIdx + 2] = 255;
        sData[pIdx + 3] = 0;
        continue;
      }

      const eps = 0.75;
      const gx = roundedRectSdf(px + eps, py, hw, hh, r) - roundedRectSdf(px - eps, py, hw, hh, r);
      const gy = roundedRectSdf(px, py + eps, hw, hh, r) - roundedRectSdf(px, py - eps, hw, hh, r);
      const gLen = Math.hypot(gx, gy) || 1;
      const nx = gx / gLen;
      const ny = gy / gLen;

      const t = Math.max(0.002, Math.min(0.998, distInside / bevel));
      // 平滑余弦衰减斜角，边缘过渡极顺滑无硬折痕
      const omt = 1 - t;
      const smoothSlope = omt * omt * Math.sqrt(Math.max(0, 1 - t * t));
      const thetaI = Math.atan(smoothSlope * 1.45);
      const thetaT = Math.asin(Math.min(0.95, Math.sin(thetaI) / ior));
      const refractMag = Math.tan(thetaI - thetaT);

      const dx = -nx * refractMag;
      const dy = -ny * refractMag;
      rawDx[idx] = dx;
      rawDy[idx] = dy;
      const mag = Math.hypot(dx, dy);
      if (mag > maxMag) maxMag = mag;

      // 发丝级 1px 菲涅尔上沿银光（极细腻，不抢眼）
      const rimFalloff = Math.exp(-Math.pow((distInside - 0.7) / 1.05, 2));
      const dot1 = Math.max(0, nx * lx1 + ny * ly1);
      const dot2 = Math.max(0, nx * lx2 + ny * ly2);
      const spec = Math.min(1, rimFalloff * (0.08 + 0.78 * Math.pow(dot1, 1.6) + 0.22 * Math.pow(dot2, 2.0)));

      sData[pIdx] = 255;
      sData[pIdx + 1] = 255;
      sData[pIdx + 2] = 255;
      sData[pIdx + 3] = Math.round(spec * 145);
    }
  }

  for (let i = 0; i < width * height; i++) {
    const pIdx = i * 4;
    const ndx = rawDx[i] / maxMag;
    const ndy = rawDy[i] / maxMag;
    dData[pIdx] = Math.max(0, Math.min(255, Math.round(128 + ndx * 127)));
    dData[pIdx + 1] = Math.max(0, Math.min(255, Math.round(128 + ndy * 127)));
    dData[pIdx + 2] = 128;
    dData[pIdx + 3] = 255;
  }

  dispCtx.putImageData(dispImg, 0, 0);
  specCtx.putImageData(specImg, 0, 0);

  return {
    displacementUrl: dispCanvas.toDataURL('image/png'),
    specularUrl: specCanvas.toDataURL('image/png'),
  };
}

/** 构造干净、零色散噪点的单通道光学折射 + 微镜面边滤镜（Apple Music 风格） */
function buildCleanFilterMarkup(
  id: string,
  dispUrl: string,
  specUrl: string,
  scale: number,
  specularOpacity: number,
): string {
  return `
    <filter id="${id}" x="0%" y="0%" width="100%" height="100%" color-interpolation-filters="sRGB">
      <feImage href="${dispUrl}" x="0%" y="0%" width="100%" height="100%" preserveAspectRatio="none" result="dispMap" />
      <feDisplacementMap in="SourceGraphic" in2="dispMap" scale="${scale.toFixed(1)}" xChannelSelector="R" yChannelSelector="G" result="refracted" />
      <feImage href="${specUrl}" x="0%" y="0%" width="100%" height="100%" preserveAspectRatio="none" result="specMap" />
      <feComponentTransfer in="specMap" result="specSoft">
        <feFuncA type="linear" slope="${specularOpacity.toFixed(2)}" />
      </feComponentTransfer>
      <feComposite in="specSoft" in2="refracted" operator="over" />
    </filter>
  `;
}

function injectRuntimeStyles() {
  if (document.getElementById(STYLE_ID)) return;
  const style = document.createElement('style');
  style.id = STYLE_ID;
  style.textContent = `
    /* =====================================================================
     * Apple Music 风格 Liquid Glass 光学材质增强层（克制、丝滑、耐看）
     * 不覆写 position，保证 fixed / sticky 浮层布局稳定
     * ===================================================================== */
    .liquid-glass,
    .liquid-glass-strong {
      isolation: isolate;
    }

    /* 通用面板（侧边栏 / 顶栏 / 筛选条 / 抽屉）：柔和丝滑模糊 + 极轻边缘弯液面 */
    html.wm-lg-svg .liquid-glass {
      backdrop-filter: blur(18px) url(#wm-lg-panel) saturate(165%) brightness(1.02) !important;
      -webkit-backdrop-filter: blur(18px) url(#wm-lg-panel) saturate(165%) brightness(1.02) !important;
    }

    html.wm-lg-svg .liquid-glass-strong {
      backdrop-filter: blur(20px) url(#wm-lg-panel) saturate(160%) brightness(1.01) !important;
      -webkit-backdrop-filter: blur(20px) url(#wm-lg-panel) saturate(160%) brightness(1.01) !important;
    }

    /* Apple Music 同款悬浮胶囊（底栏 TabBar、顶部搜索胶囊、悬浮购物车、结算条） */
    html.wm-lg-svg .liquid-glass.lg-pill,
    html.wm-lg-svg .floating-tabbar.liquid-glass,
    html.wm-lg-svg .rider-bottom-dock.liquid-glass-strong,
    html.wm-lg-svg .apple-nav.liquid-glass,
    html.wm-lg-svg .rider-nav.liquid-glass-strong,
    html.wm-lg-svg .wide-cart-fab.liquid-glass-strong,
    html.wm-lg-svg .cart-bar.liquid-glass-strong,
    html.wm-lg-svg .submit-bar.liquid-glass-strong,
    html.wm-lg-svg .detail-float-title.liquid-glass,
    html.wm-lg-svg .hero-city-pill.liquid-glass,
    html.wm-lg-svg .dispatch-hud.liquid-glass-strong,
    html.wm-lg-svg .dispatch-bottom-bar.liquid-glass-strong,
    html.wm-lg-svg .route-hud.liquid-glass-strong,
    html.wm-lg-svg .map-ops.liquid-glass-strong {
      backdrop-filter: blur(16px) url(#wm-lg-pill) saturate(175%) brightness(1.03) !important;
      -webkit-backdrop-filter: blur(16px) url(#wm-lg-pill) saturate(175%) brightness(1.03) !important;
    }

    /* 圆形悬浮玻璃按钮（返回 / 收藏 / 定位） */
    html.wm-lg-svg .liquid-glass.lg-circle,
    html.wm-lg-svg .glass-circle-btn.liquid-glass,
    html.wm-lg-svg .glass-icon-btn.liquid-glass,
    html.wm-lg-svg .circle-btn.liquid-glass,
    html.wm-lg-svg .theme-btn.liquid-glass {
      backdrop-filter: blur(14px) url(#wm-lg-circle) saturate(175%) brightness(1.04) !important;
      -webkit-backdrop-filter: blur(14px) url(#wm-lg-circle) saturate(175%) brightness(1.04) !important;
    }

    /* 暗色模式：Apple Music 深邃曜石玻璃（沉静通透，绝不发灰刺眼） */
    html.wm-lg-svg[data-theme="dark"] .liquid-glass,
    html.wm-lg-svg.dark .liquid-glass {
      backdrop-filter: blur(20px) url(#wm-lg-panel) saturate(165%) brightness(1.04) !important;
      -webkit-backdrop-filter: blur(20px) url(#wm-lg-panel) saturate(165%) brightness(1.04) !important;
    }

    html.wm-lg-svg[data-theme="dark"] .liquid-glass-strong,
    html.wm-lg-svg.dark .liquid-glass-strong {
      backdrop-filter: blur(22px) url(#wm-lg-panel) saturate(160%) brightness(1.02) !important;
      -webkit-backdrop-filter: blur(22px) url(#wm-lg-panel) saturate(160%) brightness(1.02) !important;
    }

    html.wm-lg-svg[data-theme="dark"] .liquid-glass.lg-pill,
    html.wm-lg-svg[data-theme="dark"] .floating-tabbar.liquid-glass,
    html.wm-lg-svg[data-theme="dark"] .rider-bottom-dock.liquid-glass-strong,
    html.wm-lg-svg[data-theme="dark"] .apple-nav.liquid-glass,
    html.wm-lg-svg[data-theme="dark"] .rider-nav.liquid-glass-strong,
    html.wm-lg-svg[data-theme="dark"] .wide-cart-fab.liquid-glass-strong,
    html.wm-lg-svg[data-theme="dark"] .cart-bar.liquid-glass-strong,
    html.wm-lg-svg[data-theme="dark"] .submit-bar.liquid-glass-strong,
    html.wm-lg-svg[data-theme="dark"] .detail-float-title.liquid-glass,
    html.wm-lg-svg[data-theme="dark"] .hero-city-pill.liquid-glass,
    html.wm-lg-svg[data-theme="dark"] .dispatch-hud.liquid-glass-strong,
    html.wm-lg-svg[data-theme="dark"] .dispatch-bottom-bar.liquid-glass-strong,
    html.wm-lg-svg[data-theme="dark"] .route-hud.liquid-glass-strong,
    html.wm-lg-svg[data-theme="dark"] .map-ops.liquid-glass-strong {
      backdrop-filter: blur(18px) url(#wm-lg-pill) saturate(175%) brightness(1.05) !important;
      -webkit-backdrop-filter: blur(18px) url(#wm-lg-pill) saturate(175%) brightness(1.05) !important;
    }

    html.wm-lg-svg[data-theme="dark"] .liquid-glass.lg-circle,
    html.wm-lg-svg[data-theme="dark"] .glass-circle-btn.liquid-glass,
    html.wm-lg-svg[data-theme="dark"] .glass-icon-btn.liquid-glass,
    html.wm-lg-svg[data-theme="dark"] .circle-btn.liquid-glass,
    html.wm-lg-svg[data-theme="dark"] .theme-btn.liquid-glass,
    html.wm-lg-svg.dark .liquid-glass.lg-circle,
    html.wm-lg-svg.dark .glass-circle-btn.liquid-glass,
    html.wm-lg-svg.dark .glass-icon-btn.liquid-glass,
    html.wm-lg-svg.dark .circle-btn.liquid-glass,
    html.wm-lg-svg.dark .theme-btn.liquid-glass {
      backdrop-filter: blur(16px) url(#wm-lg-circle) saturate(175%) brightness(1.06) !important;
      -webkit-backdrop-filter: blur(16px) url(#wm-lg-circle) saturate(175%) brightness(1.06) !important;
    }

    /* 导航选中磨砂透镜：由 droplet.ts 自行管理高透磨砂与 45° 多段折射描边，避免椭圆位移图拉伸变形 */
    html.wm-lg-svg .wm-droplet-main {
      backdrop-filter: blur(14px) saturate(185%) brightness(1.02);
      -webkit-backdrop-filter: blur(14px) saturate(185%) brightness(1.02);
    }
    html.wm-lg-svg[data-theme="dark"] .wm-droplet-main,
    html.wm-lg-svg.dark .wm-droplet-main {
      backdrop-filter: blur(16px) saturate(185%) brightness(1.06);
      -webkit-backdrop-filter: blur(16px) saturate(185%) brightness(1.06);
    }
  `;
  document.head.appendChild(style);
}

/**
 * 安装全局 Apple Music 风格 Liquid Glass 光学滤镜（幂等，只需在 main.ts 调用一次）。
 */
export function installLiquidGlass(options: LiquidGlassInitOptions = {}): void {
  if (typeof document === 'undefined') return;
  injectRuntimeStyles();

  const enableRefraction = options.enableRefraction ?? true;
  if (!enableRefraction || !supportsBackdropSvgFilter()) {
    return;
  }

  if (document.getElementById(SVG_CONTAINER_ID)) {
    document.documentElement.classList.add('wm-lg-svg');
    return;
  }

  const buildAndMount = () => {
    if (document.getElementById(SVG_CONTAINER_ID)) {
      document.documentElement.classList.add('wm-lg-svg');
      return;
    }
    try {
      // 3 种克制光学预设：极窄斜角 + 低位移幅值（4.5~6.0px），无彩虹畸变
      const pillMaps = generateOpticalMaps(260, 64, 32, 11, 1.42);
      const panelMaps = generateOpticalMaps(240, 240, 24, 12, 1.38);
      const circleMaps = generateOpticalMaps(96, 96, 48, 12, 1.44);

      if (!pillMaps.displacementUrl || !panelMaps.displacementUrl) {
        return;
      }

      const svgWrap = document.createElement('div');
      svgWrap.id = SVG_CONTAINER_ID;
      svgWrap.setAttribute('aria-hidden', 'true');
      svgWrap.style.cssText = 'position:fixed;width:0;height:0;overflow:hidden;pointer-events:none;z-index:-1;';
      svgWrap.innerHTML = `
        <svg xmlns="http://www.w3.org/2000/svg" width="0" height="0">
          <defs>
            ${buildCleanFilterMarkup('wm-lg-pill', pillMaps.displacementUrl, pillMaps.specularUrl, 6.0, 0.24)}
            ${buildCleanFilterMarkup('wm-lg-panel', panelMaps.displacementUrl, panelMaps.specularUrl, 4.5, 0.16)}
            ${buildCleanFilterMarkup('wm-lg-circle', circleMaps.displacementUrl, circleMaps.specularUrl, 5.5, 0.26)}
          </defs>
        </svg>
      `;

      const attach = () => {
        if (!document.getElementById(SVG_CONTAINER_ID) && document.body) {
          document.body.appendChild(svgWrap);
          document.documentElement.classList.add('wm-lg-svg');
        }
      };

      if (document.body) {
        attach();
      } else {
        window.addEventListener('DOMContentLoaded', attach, { once: true });
      }
    } catch {
      // Canvas 或 SVG 受限时静默回退到纯 CSS 光学玻璃
    }
  };

  // 将 Canvas 像素生成与 PNG 编码延后至浏览器空闲帧，避免阻塞首屏 Vue mount
  const ric = typeof window !== 'undefined' ? (window as any).requestIdleCallback : undefined;
  if (typeof ric === 'function') {
    ric(buildAndMount, { timeout: 600 });
  } else {
    window.setTimeout(buildAndMount, 0);
  }
}
