<template>
  <transition name="star-modal-fade">
    <div v-if="visible" class="star-notice-mask" @click="dismiss(false)">
      <div class="star-notice-card liquid-glass-strong" role="dialog" aria-modal="true" @click.stop>
        <!-- 顶部星耀装饰带 -->
        <div class="sn-hero">
          <div class="sn-kicker">
            <van-icon name="medal" size="13" />
            <span>系统公告 · 本周星选</span>
          </div>
          <h3 class="sn-title">本周星选餐厅已出炉！</h3>
          <p class="sn-sub">
            {{ city ? `【${city}】` : '' }}本周 {{ winners.length }} 家星选好店已上线，招牌美味一键直达
          </p>
        </div>

        <!-- 本周当选门店预览（无 TOP 标签） -->
        <div class="sn-shop-list">
          <div
            v-for="w in winners.slice(0, 3)"
            :key="w.merchantId"
            class="sn-shop-item"
            @click="goStarHall"
          >
            <div class="sn-avatar">
              <img
                v-if="w.logo || w.cover"
                :src="resolveAssetUrl(w.logo || w.cover)"
                :alt="w.shopName || '星选门店'"
                class="sn-avatar-img"
                loading="lazy"
              />
              <span v-else class="sn-letter">{{ (w.shopName || '店')[0] }}</span>
            </div>
            <div class="sn-shop-meta">
              <div class="sn-shop-name">{{ w.shopName }}</div>
              <div class="sn-shop-sub tabular-nums">
                评分 {{ Number(w.rating || 4.8).toFixed(1) }} · 月售 {{ w.monthlySales || 0 }}
              </div>
            </div>
            <van-icon name="arrow" size="13" class="sn-arrow" />
          </div>
        </div>

        <!-- 本周不再显示勾选 -->
        <label class="sn-checkbox-row">
          <input v-model="dontShowThisWeek" type="checkbox" class="sn-checkbox" />
          <span>本周不再显示此公告</span>
        </label>

        <!-- 操作按钮 -->
        <div class="sn-actions">
          <button type="button" class="sn-btn-ghost pressable" @click="dismiss(false)">稍后再看</button>
          <button type="button" class="sn-btn-primary pressable" @click="goStarHall">前往查看</button>
        </div>
      </div>
    </div>
  </transition>
</template>

<script setup lang="ts">
import { ref, watch, onMounted, onUnmounted } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { hasValidSession, getSavedLocation, resolveAssetUrl } from '@waimai/shared';
import { apiHallWinners } from '@/api';

const route = useRoute();
const router = useRouter();

const visible = ref(false);
const dontShowThisWeek = ref(false);
const weekKey = ref('');
const city = ref('');
const winners = ref<any[]>([]);

let checkedThisMount = false;

function extractCity(text?: string): string | undefined {
  if (!text) return undefined;
  const m = text.match(/(?:省|自治区)?([\u4e00-\u9fa5]{2,6}?市)/);
  if (m?.[1]) {
    const hit = m[1];
    const idx = hit.lastIndexOf('省');
    return idx >= 0 ? hit.slice(idx + 1) : hit;
  }
  return undefined;
}

function dismissKey() {
  return `waimai_star_notice_hide:${weekKey.value || 'cur'}:${city.value || 'default'}`;
}

function sessionShownKey() {
  return `waimai_star_notice_shown:${weekKey.value || 'cur'}:${city.value || 'default'}`;
}

function dismiss(navigate: boolean) {
  try {
    sessionStorage.setItem(sessionShownKey(), '1');
    if (dontShowThisWeek.value) {
      localStorage.setItem(dismissKey(), '1');
    }
  } catch { /* ignore */ }
  visible.value = false;
  if (navigate) {
    router.push('/star-hall');
  }
}

function goStarHall() {
  dismiss(true);
}

async function checkAndShow() {
  if (checkedThisMount) return;
  if (!hasValidSession()) return;
  if (route.path === '/login' || route.path === '/star-hall' || route.path.startsWith('/pay/cashier')) return;
  checkedThisMount = true;

  try {
    const loc = getSavedLocation();
    const res: any = await apiHallWinners(loc?.lng, loc?.lat, extractCity(loc?.text));
    const list = Array.isArray(res) ? res : (Array.isArray(res?.winners) ? res.winners : []);
    if (!list.length) return;
    weekKey.value = res?.weekKey || '';
    city.value = res?.city || '';
    winners.value = list;

    try {
      if (localStorage.getItem(dismissKey()) === '1') return;
      if (sessionStorage.getItem(sessionShownKey()) === '1') return;
    } catch { /* ignore */ }

    visible.value = true;
  } catch {
    /* 静默 */
  }
}

watch(
  () => route.path,
  () => {
    if (!checkedThisMount) checkAndShow();
  }
);

let showTimer: number | null = null;

onMounted(() => {
  showTimer = window.setTimeout(() => {
    showTimer = null;
    checkAndShow();
  }, 550);
});

onUnmounted(() => {
  if (showTimer !== null) {
    clearTimeout(showTimer);
    showTimer = null;
  }
});
</script>

<style scoped>
.star-notice-mask {
  position: fixed;
  inset: 0;
  z-index: 260;
  background: rgba(10, 12, 20, 0.52);
  backdrop-filter: blur(8px);
  -webkit-backdrop-filter: blur(8px);
  display: grid;
  place-items: center;
  padding: 20px;
}

.star-notice-card {
  width: min(360px, 100%);
  border-radius: 28px;
  overflow: hidden;
  padding: 0 0 18px;
}

.sn-hero {
  padding: 22px 20px 18px;
  background: linear-gradient(145deg, #161724 0%, #2b1a14 100%);
  color: #fff;
  text-align: center;
}

.sn-kicker {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 11px;
  border-radius: 999px;
  background: rgba(255, 204, 0, 0.18);
  border: 1px solid rgba(255, 214, 102, 0.36);
  color: #ffd666;
  font-size: 11px;
  font-weight: 700;
}

.sn-title {
  margin: 10px 0 5px;
  font-size: 20px;
  font-weight: 800;
  background: linear-gradient(120deg, #fff8e1 0%, #ffd666 55%, #ff9f43 100%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}

.sn-sub {
  margin: 0;
  font-size: 12.5px;
  color: rgba(255, 255, 255, 0.8);
  line-height: 1.45;
}

.sn-shop-list {
  padding: 14px 16px 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sn-shop-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 11px;
  border-radius: 16px;
  background: var(--wm-bg-card);
  border: 1px solid var(--wm-border);
  cursor: pointer;
}

.sn-avatar {
  width: 38px;
  height: 38px;
  border-radius: 11px;
  flex-shrink: 0;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #fff1eb 0%, #ffd8c2 100%);
  overflow: hidden;
}

.sn-avatar-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.sn-letter {
  font-size: 15px;
  font-weight: 700;
  color: rgba(28, 28, 30, 0.55);
}

.sn-shop-meta {
  flex: 1;
  min-width: 0;
}

.sn-shop-name {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--wm-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sn-shop-sub {
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--wm-text-3);
}

.sn-arrow {
  color: var(--wm-text-4);
  flex-shrink: 0;
}

.sn-checkbox-row {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 8px 16px 12px;
  font-size: 12.5px;
  color: var(--wm-text-3);
  cursor: pointer;
  user-select: none;
}

.sn-checkbox {
  width: 15px;
  height: 15px;
  accent-color: var(--wm-primary);
  cursor: pointer;
}

.sn-actions {
  display: grid;
  grid-template-columns: 1fr 1.35fr;
  gap: 10px;
  padding: 0 16px;
}

.sn-btn-ghost {
  height: 40px;
  border-radius: 999px;
  border: 1px solid var(--wm-border);
  background: var(--wm-bg-card);
  color: var(--wm-text-2);
  font-size: 13.5px;
  font-weight: 600;
  cursor: pointer;
}

.sn-btn-primary {
  height: 40px;
  border-radius: 999px;
  border: none;
  background: linear-gradient(135deg, #ff7a00 0%, var(--wm-primary) 100%);
  color: #fff;
  font-size: 13.5px;
  font-weight: 700;
  box-shadow: 0 6px 18px rgba(255, 59, 48, 0.34);
  cursor: pointer;
}

.star-modal-fade-enter-active,
.star-modal-fade-leave-active {
  transition: opacity 0.22s ease;
}

.star-modal-fade-enter-from,
.star-modal-fade-leave-to {
  opacity: 0;
}
</style>
