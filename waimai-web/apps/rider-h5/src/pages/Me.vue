<template>
  <div class="me-page">
    <van-nav-bar title="我的" />

    <!-- 身份卡：Apple Wallet 风格骑手名片 -->
    <div class="id-card">
      <div class="avatar">{{ (info?.realName || '骑').charAt(0) }}</div>
      <div class="id-main">
        <div class="name">{{ info?.realName || '加载中…' }}</div>
        <div class="phone">{{ info?.phone || fallbackId }}</div>
      </div>
      <span class="work-pill" :class="`work-pill--${info?.workStatus ?? 0}`">{{ statusText }}</span>
    </div>

    <!-- 今日数据双联卡片 -->
    <div class="stats-row">
      <div class="stat-tile">
        <span class="stat-num">{{ info?.todayOrders ?? 0 }}</span>
        <span class="stat-label">今日配送（单）</span>
      </div>
      <div class="stat-tile">
        <span class="stat-num stat-num--active">{{ info?.inFlightOrders ?? 0 }}</span>
        <span class="stat-label">当前在途（单）</span>
      </div>
    </div>

    <van-cell-group inset class="grp">
      <!-- 上下班：不开这个开关，work_status 永远停在默认值 0（休息），
           管理端「骑手上线」那个数就永远是死的 -->
      <van-cell
        title="上线接单"
        :label="online ? '已上线，可正常抢单配送' : '休息中，打开开关后可上线接单'"
        center
      >
        <template #right-icon>
          <van-switch
            :model-value="online"
            :loading="toggling"
            size="20"
            active-color="var(--rider-primary)"
            @update:model-value="toggleOnline"
          />
        </template>
      </van-cell>
      <van-cell title="我的钱包" is-link @click="router.push('/wallet')">
        <template #value>
          <span style="color: var(--rider-primary, #00b894); font-weight: 700;">¥{{ walletBalanceText }}</span>
        </template>
      </van-cell>
      <van-cell title="骑手编号" :value="String(info?.id ?? '—')" />
      <van-cell title="平台公告箱" is-link @click="openAnnouncements">
        <template #value>
          <van-tag v-if="annUnread > 0" type="danger" round>{{ annUnread }} 条未读</van-tag>
          <span v-else style="color: #969799; font-size: 12px;">查看公告</span>
        </template>
      </van-cell>
      <van-cell title="售后工单（只读）" is-link @click="openTickets" />
      <van-cell title="历史配送记录" is-link @click="router.push('/history')" />
      <van-cell title="订单沟通" is-link @click="router.push('/messages')" />
      <van-cell title="修改密码" is-link @click="openPwdSheet" />
    </van-cell-group>

    <!-- 外观主题切换（浅色 / 暗色 / 跟随系统） -->
    <div class="theme-card liquid-card">
      <div class="theme-head">
        <span class="theme-title">外观模式</span>
        <span class="theme-sub">晴空晶透 · 浅暗双模</span>
      </div>
      <div class="theme-seg">
        <button
          v-for="opt in themeOptions"
          :key="opt.value"
          type="button"
          class="theme-opt pressable"
          :class="{ active: themePref === opt.value }"
          @click="(e) => chooseTheme(opt.value, e)"
        >
          <span>{{ opt.icon }}</span>
          <span>{{ opt.label }}</span>
        </button>
      </div>
    </div>

    <div class="logout-wrap">
      <van-button round block plain type="danger" @click="doLogout">退出登录</van-button>
    </div>

    <van-popup v-model:show="showPwd" position="bottom" round closeable :style="{ padding: '18px 16px 24px' }">
      <div style="font-size:16px;font-weight:700;text-align:center;margin-bottom:12px;">修改登录密码</div>
      <van-cell-group inset>
        <van-field v-model="pwdForm.oldPassword" type="password" label="原密码" placeholder="请输入原密码" />
        <van-field v-model="pwdForm.newPassword" type="password" label="新密码" placeholder="至少 6 位新密码" />
        <van-field v-model="pwdForm.confirmPassword" type="password" label="确认密码" placeholder="再次输入新密码" />
      </van-cell-group>
      <div style="margin:16px 12px 0;display:flex;gap:10px;">
        <van-button round block plain @click="showPwd = false">取消</van-button>
        <van-button round block type="primary" color="var(--rider-primary)" :loading="savingPwd" @click="submitChangePassword">
          确认修改
        </van-button>
      </div>
    </van-popup>

    <van-action-sheet v-model:show="tickets" title="与我相关的售后工单" cancel-text="关闭">
      <div class="ticket-sheet">
        <div v-if="!list.length" class="t-empty">暂无工单</div>
        <div v-for="t in list" :key="t.id" class="t-item" style="cursor:pointer;" @click="tickets = false; router.push(`/chat/${t.orderId}`)">
          <div class="t-head">
            <span>{{ t.typeText === 'COMPENSATION' ? '餐损补偿' : t.typeText }}</span>
            <span class="t-amt">¥{{ t.amount }}</span>
            <van-tag :type="t.status === 'APPROVED' ? 'success' : t.status === 'REJECTED' || t.status === 'CLOSED' ? 'danger' : 'primary'" size="small">
              {{ t.statusText }}
            </van-tag>
          </div>
          <div class="t-reason">{{ t.reason }}</div>
          <div v-if="t.merchantReply" class="t-reply">商家回复：{{ t.merchantReply }}</div>
        </div>
      </div>
    </van-action-sheet>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue';
import { useRouter } from 'vue-router';
import { showToast, showConfirmDialog } from 'vant';
import {
  clearAuth,
  logoutServer,
  apiChangePassword,
  getToken,
  parseJwt,
  getThemePreference,
  setThemePreference,
  subscribeTheme,
  type ThemePreference,
} from '@waimai/shared';
import { apiRiderInfo, apiImTickets, apiSetOnline, apiAnnouncements, apiRiderWallet } from '@/api';

const router = useRouter();
const info = ref<any>(null);
const themePref = ref<ThemePreference>(getThemePreference());
const themeOptions: { value: ThemePreference; icon: string; label: string }[] = [
  { value: 'light', icon: '☀️', label: '浅色' },
  { value: 'dark', icon: '🌙', label: '暗色' },
  { value: 'system', icon: '🖥️', label: '跟随系统' },
];
function chooseTheme(pref: ThemePreference, e?: MouseEvent) {
  setThemePreference(pref, e);
  themePref.value = pref;
}
let unsubTheme: (() => void) | null = null;
const annUnread = ref(0);
const walletBalance = ref(0);
const walletBalanceText = computed(() => Number(walletBalance.value || 0).toFixed(2));

function openAnnouncements() {
  window.dispatchEvent(new CustomEvent('waimai:rider-open-announcements'));
}

function onAnnUnreadEvent(e: Event) {
  annUnread.value = Number((e as CustomEvent).detail || 0);
}

async function loadAnnUnread() {
  try {
    const [aRes, wRes]: any = await Promise.allSettled([apiAnnouncements(), apiRiderWallet()]);
    if (aRes.status === 'fulfilled' && aRes.value) {
      annUnread.value = Number(aRes.value?.unreadCount || 0);
    }
    if (wRes.status === 'fulfilled' && wRes.value) {
      walletBalance.value = Number(wRes.value?.balance || 0);
    }
  } catch {
    /* 静默 */
  }
}
const toggling = ref(false);
const tickets = ref(false);
const list = ref<any[]>([]);

const WORK_TEXT: Record<number, string> = { 0: '休息中', 1: '空闲', 2: '配送中' };

const statusText = computed(() => WORK_TEXT[info.value?.workStatus ?? 0] || '未知');
/** 开关严格绑定真实接单状态 workStatus（1=空闲 / 2=配送中），避免被 WebSocket 在线状态锁死 */
const online = computed(() => Number(info.value?.workStatus ?? 0) >= 1);

/** 打开工单面板并拉数据：原来只有 tickets = true，loadTickets 从没被调用过 */
async function openTickets() {
  tickets.value = true;
  list.value = [];
  await loadTickets();
}

async function toggleOnline(v: boolean) {
  if (toggling.value) return;
  toggling.value = true;
  try {
    await apiSetOnline(v);
    showToast(v ? '已上线接单' : '已切换为休息中');
  } catch (e: any) {
    showToast(e?.message || '切换失败');
  } finally {
    await load();
    toggling.value = false;
  }
}

/**
 * 兜底身份：/rider/info 还没回来时，先用 JWT 里的 userId 顶一下。
 * 注意 JWT 只带 sub(=userId) 和 role，**没有 phone**，别指望从 token 里取手机号。
 */
const fallbackId = computed(() => {
  const sub = (parseJwt(getToken()) as any)?.sub;
  return sub ? `用户 #${sub}` : '';
});

function goBack() {
  if (window.history.length > 1) router.back();
  else router.replace('/');
}

async function load() {
  try {
    info.value = await apiRiderInfo();
  } catch (e: any) {
    showToast(e.message || '加载失败');
  }
}

async function loadTickets() {
  try {
    list.value = (await apiImTickets()) as any[];
  } catch (e: any) {
    showToast(e.message || '加载失败');
  }
}

const showPwd = ref(false);
const savingPwd = ref(false);
const pwdForm = ref({ oldPassword: '', newPassword: '', confirmPassword: '' });

function openPwdSheet() {
  pwdForm.value = { oldPassword: '', newPassword: '', confirmPassword: '' };
  showPwd.value = true;
}

async function submitChangePassword() {
  if (!pwdForm.value.oldPassword || pwdForm.value.newPassword.length < 6) {
    showToast('请输入原密码，且新密码至少 6 位');
    return;
  }
  if (pwdForm.value.newPassword !== pwdForm.value.confirmPassword) {
    showToast('两次输入的新密码不一致');
    return;
  }
  savingPwd.value = true;
  try {
    await apiChangePassword(pwdForm.value.oldPassword, pwdForm.value.newPassword);
    showPwd.value = false;
    clearAuth();
    showToast('密码已修改，请重新登录');
    router.replace('/login');
  } catch (e: any) {
    showToast(e?.message || '修改失败');
  } finally {
    savingPwd.value = false;
  }
}

async function doLogout() {
  try {
    await showConfirmDialog({ title: '退出登录', message: '确定要退出当前骑手账号吗？' });
  } catch {
    return; // 用户取消
  }
  await logoutServer();
  showToast('已安全退出');
  router.replace('/login');
}

onMounted(() => {
  load();
  loadAnnUnread();
  window.addEventListener('waimai:rider-ann-unread', onAnnUnreadEvent);
  unsubTheme = subscribeTheme(({ pref }) => {
    themePref.value = pref;
  });
});

onUnmounted(() => {
  window.removeEventListener('waimai:rider-ann-unread', onAnnUnreadEvent);
  unsubTheme?.();
});
</script>

<style scoped>
.me-page {
  min-height: 100vh;
  padding-bottom: calc(132px + env(safe-area-inset-bottom));
  background: var(--rider-bg-page);
}

@media (min-width: 768px) {
  .me-page {
    max-width: 680px;
    margin: 0 auto;
    padding-bottom: 32px;
  }
}

.theme-card {
  margin: 0 12px 12px;
  padding: 14px 16px;
}

.theme-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.theme-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.theme-sub {
  font-size: 11.5px;
  color: var(--rider-text-3);
}

.theme-seg {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  padding: 4px;
  border-radius: 14px;
  background: var(--rider-bg-fill);
}

.theme-opt {
  height: 36px;
  border: 0;
  border-radius: 11px;
  background: transparent;
  color: var(--rider-text-2);
  font-size: 12.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  cursor: pointer;
  transition: background-color 0.2s ease, color 0.18s ease, box-shadow 0.2s ease;
}

.theme-opt.active {
  background: var(--rider-bg-card);
  color: var(--rider-primary);
  box-shadow: var(--rider-shadow-1);
}

.id-card {
  display: flex;
  align-items: center;
  gap: 14px;
  margin: 12px;
  padding: 18px 16px;
  background: var(--rider-bg-card);
  border-radius: var(--rider-radius-lg);
  border: 0.5px solid var(--rider-hairline);
  box-shadow: var(--rider-shadow-1);
}

.avatar {
  width: 56px;
  height: 56px;
  flex-shrink: 0;
  border-radius: 50%;
  background: linear-gradient(145deg, var(--rider-primary-light) 0%, var(--rider-primary) 100%);
  color: #fff;
  font-size: 22px;
  font-weight: 700;
  display: grid;
  place-items: center;
  box-shadow: var(--rider-shadow-primary);
}

.id-main {
  flex: 1;
  min-width: 0;
}

.name {
  font-size: 18px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--rider-text-1);
}

.phone {
  margin-top: 3px;
  font-size: 13px;
  color: var(--rider-text-3);
  font-variant-numeric: tabular-nums;
}

.work-pill {
  flex-shrink: 0;
  padding: 4px 10px;
  border-radius: var(--rider-radius-full);
  background: var(--rider-bg-fill);
  color: var(--rider-text-3);
  font-size: 12px;
  font-weight: 600;
}

.work-pill--1 {
  background: var(--rider-primary-50);
  color: var(--rider-primary-dark);
}

.work-pill--2 {
  background: var(--rider-amber-50);
  color: var(--rider-amber-text);
}

.stats-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin: 0 12px 12px;
}

.stat-tile {
  background: var(--rider-bg-card);
  border-radius: 16px;
  padding: 14px 16px;
  border: 0.5px solid var(--rider-hairline);
  box-shadow: var(--rider-shadow-1);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.stat-num {
  font-size: 24px;
  font-weight: 700;
  color: var(--rider-text-1);
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
}

.stat-num--active {
  color: var(--rider-primary);
}

.stat-label {
  font-size: 12px;
  color: var(--rider-text-3);
}

.grp {
  margin-bottom: 12px;
}

.logout-wrap {
  padding: 16px 12px 8px;
}

.logout-wrap :deep(.van-button) {
  min-height: var(--rider-tap-min);
  font-weight: 600;
  background: var(--rider-bg-card);
  border-color: rgba(255, 59, 48, 0.25);
}

.ticket-sheet {
  max-height: 60vh;
  overflow-y: auto;
  padding: 4px 16px 20px;
}

.t-empty {
  padding: 30px 0;
  text-align: center;
  color: var(--rider-text-4);
  font-size: 13px;
}

.t-item {
  padding: 12px 0;
  border-bottom: 0.5px solid var(--rider-hairline);
}

.t-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
}

.t-amt {
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.t-reason {
  margin-top: 4px;
  font-size: 13px;
  color: var(--rider-text-2);
}

.t-reply {
  margin-top: 4px;
  font-size: 12px;
  color: var(--rider-primary-dark);
}
</style>
