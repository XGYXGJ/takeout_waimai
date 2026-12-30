<template>
  <div class="profile-page">
    <van-nav-bar title="我的" />

    <!-- 用户信息（点击进入个人资料编辑） -->
    <section class="card user-card pressable" @click="openEditProfile">
      <div class="avatar" :style="avatarStyle" aria-hidden="true">
        <span v-if="!user?.avatar">{{ (user?.nickname || '用')[0] }}</span>
      </div>
      <div class="user-info">
        <h2 class="user-name">{{ user?.nickname || '未登录' }}</h2>
        <p class="user-phone">
          <van-icon name="phone-o" size="12" />
          <span>{{ user?.phone || '未绑定手机号' }}</span>
        </p>
      </div>
      <span class="edit-pill">
        <span>编辑资料</span>
        <van-icon name="arrow" size="12" />
      </span>
    </section>

    <!-- 外观主题切换（浅色 / 暗色 / 跟随系统） -->
    <section class="card theme-card">
      <div class="theme-card-head">
        <div>
          <div class="theme-card-title">外观模式</div>
          <div class="theme-card-sub">Apple Liquid Glass · 晴空晶透双模</div>
        </div>
        <span class="theme-current-emoji">{{ resolvedTheme === 'dark' ? '🌙' : '☀️' }}</span>
      </div>
      <div class="theme-seg">
        <button
          type="button"
          class="theme-seg-btn pressable"
          :class="{ active: themePref === 'light' }"
          @click="(e) => chooseTheme('light', e)"
        >☀️ 浅色</button>
        <button
          type="button"
          class="theme-seg-btn pressable"
          :class="{ active: themePref === 'dark' }"
          @click="(e) => chooseTheme('dark', e)"
        >🌙 暗色</button>
        <button
          type="button"
          class="theme-seg-btn pressable"
          :class="{ active: themePref === 'system' }"
          @click="(e) => chooseTheme('system', e)"
        >跟随系统</button>
      </div>
    </section>

    <!-- 常用功能 -->
    <van-cell-group inset class="card menu-card">
      <van-cell title="领券大厅" icon="coupon-o" is-link to="/coupon-hall" />
      <van-cell title="我的订单" icon="orders-o" is-link to="/orders" />
      <van-cell title="我的优惠券" icon="coupon" is-link to="/coupons" />
      <van-cell title="收货地址" icon="location-o" is-link to="/address" />
      <van-cell
        title="我的收藏"
        icon="star-o"
        :value="favSummaryText"
        is-link
        @click="openFav"
      />
    </van-cell-group>

    <!-- 服务与支持 -->
    <van-cell-group inset class="card menu-card">
      <van-cell title="我的消息" icon="chat-o" is-link to="/im" />
      <van-cell title="我的售后工单" icon="service-o" is-link to="/tickets" />
      <van-cell title="修改密码" icon="shield-o" is-link @click="openPwdSheet" />
    </van-cell-group>

    <!-- 退出登录 -->
    <section class="logout-wrap">
      <van-button class="logout-btn" round block plain type="danger" @click="logout">退出登录</van-button>
    </section>

    <!-- 个人资料编辑 Apple Sheet -->
    <van-popup v-model:show="showEdit" position="bottom" round class="sheet-popup">
      <div class="sheet-handle"></div>
      <div class="popup-title">个人资料维护</div>
      <div class="edit-body">
        <div class="avatar-upload-row">
          <div class="avatar avatar-sm" :style="editAvatarStyle">
            <span v-if="!editForm.avatar">{{ (editForm.nickname || '用')[0] }}</span>
          </div>
          <van-uploader :after-read="onAvatarUpload" :max-count="1" accept="image/*">
            <van-button size="small" round plain type="primary" color="var(--wm-primary)">
              {{ uploadingAvatar ? '上传中...' : '更换头像' }}
            </van-button>
          </van-uploader>
        </div>

        <van-cell-group inset class="edit-group">
          <van-field
            v-model="editForm.nickname"
            label="昵称"
            placeholder="请输入昵称（最多32字）"
            maxlength="32"
            clearable
          />
        </van-cell-group>

        <van-button
          block
          round
          type="primary"
          color="var(--wm-primary)"
          class="save-profile-btn"
          :loading="savingProfile"
          @click="saveProfile"
        >
          保存修改
        </van-button>
      </div>
    </van-popup>

    <!-- 独立安全改密 Apple Sheet（同步吊销历史 Token） -->
    <van-popup v-model:show="showPwd" position="bottom" round class="sheet-popup">
      <div class="sheet-handle"></div>
      <div class="popup-title">修改登录密码</div>
      <div class="edit-body">
        <van-cell-group inset class="edit-group">
          <van-field
            v-model="pwdForm.oldPassword"
            label="原密码"
            type="password"
            placeholder="请输入原密码"
          />
          <van-field
            v-model="pwdForm.newPassword"
            label="新密码"
            type="password"
            placeholder="至少 6 位新密码"
          />
          <van-field
            v-model="pwdForm.confirmPassword"
            label="确认密码"
            type="password"
            placeholder="请再次输入新密码"
          />
        </van-cell-group>

        <van-button
          block
          round
          type="primary"
          color="var(--wm-primary)"
          class="save-profile-btn"
          :loading="savingPwd"
          @click="submitChangePassword"
        >
          确认修改
        </van-button>
      </div>
    </van-popup>

    <!-- 店铺 + 菜品双收藏 Apple Sheet -->
    <van-popup v-model:show="showFav" position="bottom" round class="sheet-popup fav-popup">
      <div class="sheet-handle"></div>
      <div class="popup-title">我的收藏</div>
      <van-tabs v-model:active="favTab" color="var(--wm-primary)" shrink>
        <van-tab :title="`收藏店铺 (${favorites.length})`" name="shop">
          <div class="fav-list">
            <van-cell
              v-for="f in favorites"
              :key="f.id"
              :title="f.shopName || `商家 #${f.merchantId}`"
              :label="f.rating ? `评分 ${Number(f.rating).toFixed(1)} · 月售 ${f.monthlySales || 0}` : ''"
              is-link
              @click="goMerchant(f.merchantId)"
            />
            <van-empty v-if="!favorites.length" description="暂无收藏店铺" />
          </div>
        </van-tab>
        <van-tab :title="`收藏菜品 (${dishFavorites.length})`" name="dish">
          <div class="fav-list">
            <van-cell
              v-for="d in dishFavorites"
              :key="d.id"
              :title="d.dishName"
              :label="d.shopName || '进入店铺查看'"
              :value="`¥${Number(d.price || 0).toFixed(2)}`"
              is-link
              @click="goDish(d.merchantId, d.dishId)"
            />
            <van-empty v-if="!dishFavorites.length" description="暂无收藏菜品" />
          </div>
        </van-tab>
      </van-tabs>
    </van-popup>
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
  getThemePreference,
  resolveTheme,
  setThemePreference,
  subscribeTheme,
  type ThemePreference,
  type ResolvedTheme,
} from '@waimai/shared';
import { useUserStore } from '@/stores/user';
import { apiFavorites, apiUpdateProfile, apiUpload } from '@/api';
import { clearAttributionCache } from '@/utils/traffic';

const router = useRouter();
const userStore = useUserStore();
const user = ref<any>(null);

const themePref = ref<ThemePreference>(getThemePreference());
const resolvedTheme = ref<ResolvedTheme>(resolveTheme());
let unsubTheme: (() => void) | null = null;
function chooseTheme(pref: ThemePreference, e?: MouseEvent) {
  themePref.value = pref;
  resolvedTheme.value = setThemePreference(pref, e);
}

const showFav = ref(false);
const favTab = ref('shop');
const favorites = ref<any[]>([]);
const dishFavorites = ref<any[]>([]);

const showEdit = ref(false);
const savingProfile = ref(false);
const uploadingAvatar = ref(false);
const editForm = ref({
  nickname: '',
  avatar: '',
});

const showPwd = ref(false);
const savingPwd = ref(false);
const pwdForm = ref({
  oldPassword: '',
  newPassword: '',
  confirmPassword: '',
});

const avatarStyle = computed(() =>
  user.value?.avatar
    ? { backgroundImage: `url(${user.value.avatar})`, backgroundSize: 'cover', backgroundPosition: 'center' }
    : {}
);

const editAvatarStyle = computed(() =>
  editForm.value.avatar
    ? { backgroundImage: `url(${editForm.value.avatar})`, backgroundSize: 'cover', backgroundPosition: 'center' }
    : {}
);

const favSummaryText = computed(() => {
  const total = favorites.value.length + dishFavorites.value.length;
  return total > 0 ? `${total} 项` : '';
});

function openEditProfile() {
  editForm.value = {
    nickname: user.value?.nickname || '',
    avatar: user.value?.avatar || '',
  };
  showEdit.value = true;
}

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
    userStore.info = null;
    user.value = null;
    clearAttributionCache();
    clearAuth();
    showToast('密码已修改，请重新登录');
    router.replace('/login');
  } catch (e: any) {
    showToast(e?.message || '修改失败');
  } finally {
    savingPwd.value = false;
  }
}

async function onAvatarUpload(item: any) {
  const file = Array.isArray(item) ? item[0]?.file : item?.file;
  if (!file) return;
  uploadingAvatar.value = true;
  try {
    const url = await apiUpload(file);
    if (url) {
      editForm.value.avatar = url;
      showToast('头像已上传');
    }
  } catch (e: any) {
    showToast(e?.message || '上传失败');
  } finally {
    uploadingAvatar.value = false;
  }
}

async function saveProfile() {
  if (!editForm.value.nickname.trim()) {
    showToast('昵称不能为空');
    return;
  }
  savingProfile.value = true;
  try {
    const updated: any = await apiUpdateProfile({
      nickname: editForm.value.nickname.trim(),
      avatar: editForm.value.avatar || undefined,
    });
    user.value = { ...(user.value || {}), ...(updated || {}) };
    userStore.info = user.value;
    showEdit.value = false;
    showToast('资料已更新');
  } catch (e: any) {
    showToast(e?.message || '保存失败');
  } finally {
    savingProfile.value = false;
  }
}

function openFav() {
  loadFav();
  showFav.value = true;
}

function goMerchant(merchantId: number) {
  showFav.value = false;
  router.push({ path: `/merchant/${merchantId}`, query: { source: 'DIRECT' } });
}

function goDish(merchantId: number, dishId?: number) {
  showFav.value = false;
  if (dishId) {
    router.push(`/merchant/${merchantId}/dish/${dishId}`);
  } else {
    router.push({ path: `/merchant/${merchantId}`, query: { source: 'DIRECT' } });
  }
}

async function logout() {
  try {
    await showConfirmDialog({ title: '退出登录', message: '确定要退出当前账号吗？' });
  } catch {
    return;
  }
  await logoutServer();
  clearAttributionCache();
  userStore.info = null;
  user.value = null;
  showToast('已安全退出');
  router.replace('/login');
}

async function loadFav() {
  try {
    const data: any = await apiFavorites();
    favorites.value = data?.records || [];
    dishFavorites.value = data?.dishes || [];
  } catch {}
}

onMounted(async () => {
  unsubTheme = subscribeTheme(({ pref, resolved }) => {
    themePref.value = pref;
    resolvedTheme.value = resolved;
  });
  await userStore.fetch();
  user.value = userStore.info;
  loadFav();
});

onUnmounted(() => {
  unsubTheme?.();
});
</script>

<style scoped>
.profile-page {
  min-height: 100vh;
  background: var(--wm-bg-page);
  padding-bottom: calc(136px + env(safe-area-inset-bottom));
}

@media (min-width: 768px) {
  .profile-page {
    max-width: 820px;
    margin: 0 auto;
    padding-bottom: 48px;
  }
}

.card {
  margin: 12px;
  padding: 14px 16px;
  background: var(--wm-bg-card);
  border-radius: var(--wm-radius-lg);
  border: 1px solid var(--wm-border);
  box-shadow: var(--wm-shadow-1);
}

.theme-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.theme-card-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.theme-card-sub {
  font-size: 12px;
  color: var(--wm-text-3);
  margin-top: 2px;
}

.theme-current-emoji {
  font-size: 20px;
}

.theme-seg {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
  padding: 4px;
  border-radius: 999px;
  background: var(--wm-bg-fill);
}

.theme-seg-btn {
  border: none;
  background: transparent;
  color: var(--wm-text-2);
  font-size: 13px;
  font-weight: 600;
  padding: 8px 6px;
  border-radius: 999px;
  cursor: pointer;
}

.theme-seg-btn.active {
  background: var(--wm-bg-card);
  color: var(--wm-primary);
  box-shadow: var(--wm-shadow-1);
}

.user-card {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 18px 16px;
  cursor: pointer;
}

.avatar {
  flex-shrink: 0;
  width: 60px;
  height: 60px;
  display: grid;
  place-items: center;
  border-radius: var(--wm-radius-full);
  background: linear-gradient(145deg, #ff6961 0%, var(--wm-primary) 100%);
  color: #fff;
  font-size: 24px;
  font-weight: 700;
  box-shadow: var(--wm-shadow-primary);
  overflow: hidden;
}

.avatar-sm {
  width: 54px;
  height: 54px;
  font-size: 20px;
}

.user-info {
  flex: 1;
  min-width: 0;
}

.user-name {
  margin: 0;
  font-size: var(--wm-font-xl);
  font-weight: 600;
  line-height: var(--wm-leading-tight);
  color: var(--wm-text-1);
}

.user-phone {
  display: flex;
  align-items: center;
  gap: var(--wm-space-1);
  margin: var(--wm-space-1) 0 0;
  font-size: var(--wm-font-sm);
  color: var(--wm-text-3);
}

.edit-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 5px 10px;
  border-radius: 999px;
  background: var(--wm-bg-page);
  color: var(--wm-text-2);
  font-size: 12px;
  font-weight: 500;
}

.menu-card :deep(.van-cell) {
  min-height: var(--wm-tap-min);
  padding: var(--wm-space-3) 0;
  align-items: center;
  background: transparent;
  color: var(--wm-text-2);
  font-size: var(--wm-font-md);
}

.menu-card :deep(.van-cell__left-icon) {
  margin-right: var(--wm-space-3);
  color: var(--wm-primary);
}

.menu-card :deep(.van-cell__right-icon) {
  color: var(--wm-text-4);
}

.menu-card :deep(.van-cell::after) {
  left: 0;
  right: 0;
  border-bottom-color: var(--wm-border);
}

.menu-card :deep(.van-cell:last-child::after) {
  display: none;
}

.logout-wrap {
  margin: 16px 12px 0;
}

.logout-btn {
  min-height: var(--wm-tap-min);
  font-size: 15px;
  font-weight: 600;
  background: var(--wm-bg-card);
  border-color: rgba(255, 59, 48, 0.25);
}

.sheet-popup {
  padding-top: 8px;
  background: var(--wm-bg-page);
}

.fav-popup {
  max-height: 70%;
  background: var(--wm-bg-card);
}

.sheet-handle {
  width: 36px;
  height: 5px;
  border-radius: 999px;
  background: rgba(60, 60, 67, 0.22);
  margin: 0 auto 4px;
}

.popup-title {
  padding: 10px 16px 12px;
  text-align: center;
  font-size: 16px;
  font-weight: 600;
  color: var(--wm-text-1);
  border-bottom: 0.5px solid var(--wm-hairline);
}

.edit-body {
  padding: 16px 0 24px;
}

.avatar-upload-row {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 0 20px 16px;
}

.edit-group {
  margin: 0 16px;
}

.save-profile-btn {
  margin: 18px 16px 0;
  width: calc(100% - 32px);
  height: 44px;
  font-weight: 600;
}

.fav-list {
  max-height: 46vh;
  overflow-y: auto;
  padding-bottom: 16px;
}
</style>
