<template>
  <div class="login-wrap">
    <div class="brand-head">
      <div class="brand-icon" v-html="brandLogoSvg" aria-hidden="true"></div>
      <h1 class="brand-title">小饿骑手</h1>
      <p class="brand-sub">智能派单 · 实时导航 · 即时结算</p>
    </div>
    <van-form @submit="login" class="login-form">
      <van-cell-group inset>
        <van-field v-model="phone" label="手机号" placeholder="请输入手机号" type="tel" />
        <van-field v-model="password" label="密码" placeholder="请输入密码" type="password" />
        <van-field
          v-if="captchaEnabled"
          v-model="captchaCode"
          label="验证码"
          :placeholder="captchaType === 'char' ? '请输入右侧4位字符' : '请输入右侧算式结果'"
          maxlength="6"
        >
          <template #button>
            <img
              v-if="captchaImage"
              :src="captchaImage"
              alt="点击刷新验证码"
              style="height: 34px; border-radius: 6px; cursor: pointer; display: block"
              @click="refreshCaptcha"
            />
          </template>
        </van-field>
      </van-cell-group>
      <div class="remember-row">
        <van-checkbox v-model="remember" checked-color="var(--rider-primary)">
          30 天免登录
        </van-checkbox>
      </div>
      <div class="submit-wrap">
        <van-button round block type="primary" native-type="submit" :loading="submitting" :disabled="submitting" color="var(--rider-primary)" class="submit-btn">登录</van-button>
      </div>
    </van-form>
    <div class="toggle" @click="openRegister">还没有骑手账号？去注册</div>

    <van-dialog v-model:show="showRegister" title="骑手注册" show-cancel-button :before-close="onRegisterBeforeClose">
      <van-form style="padding: 16px">
        <van-field v-model="regPhone" label="手机号" placeholder="手机号" type="tel" maxlength="11" />
        <van-field v-model="regPassword" label="密码" placeholder="密码（至少6位）" type="password" />
        <van-field v-model="regNickname" label="姓名" placeholder="真实姓名（选填）" />
      </van-form>
      <div style="padding: 0 16px 12px; font-size: 12px; color: #999">提交后需等待管理员审核，审核通过后方可接单。</div>
    </van-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { useRouter, useRoute } from 'vue-router';
import { showToast } from 'vant';
import { setAuth, clearAuth, apiCaptcha, buildBrandLogoSvg, consumeRedirect, sanitizeRedirect } from '@waimai/shared';
import { apiLogin, apiRegister } from '@/api';

const brandLogoSvg = buildBrandLogoSvg('rider', 68);

const router = useRouter();
const route = useRoute();
const phone = ref('');
const password = ref('');
const remember = ref(true);
const captchaEnabled = ref(false);
const captchaType = ref('math');
const captchaId = ref('');
const captchaCode = ref('');
const captchaImage = ref('');
const captchaLoading = ref(false);
const submitting = ref(false);
const showRegister = ref(false);

const regPhone = ref('');
const regPassword = ref('');
const regNickname = ref('');

async function refreshCaptcha() {
  if (captchaLoading.value) return;
  captchaLoading.value = true;
  try {
    const res = await apiCaptcha();
    captchaEnabled.value = !!res?.captchaEnabled;
    captchaType.value = res?.captchaType || 'math';
    captchaId.value = res?.captchaId || '';
    captchaImage.value = res?.image || '';
    captchaCode.value = '';
  } catch {
  } finally {
    captchaLoading.value = false;
  }
}

onMounted(refreshCaptcha);

async function login() {
  if (submitting.value) return;
  if (!phone.value.trim() || !password.value) {
    showToast('请输入手机号和密码');
    return;
  }
  if (captchaEnabled.value && !captchaCode.value.trim()) {
    showToast('请输入图形验证码');
    return;
  }
  submitting.value = true;
  try {
    const res = await apiLogin(
      phone.value.trim(),
      password.value,
      remember.value,
      captchaEnabled.value ? captchaId.value : undefined,
      captchaEnabled.value ? captchaCode.value.trim() : undefined
    );
    const role = (res as any)?.profile?.role;
    if (role && role !== 'RIDER') {
      clearAuth();
      const roleName = ({ USER: '普通用户', MERCHANT: '商户', ADMIN: '管理员' } as Record<string, string>)[role] || role;
      showToast(`该账号为${roleName}账号，请使用骑手账号登录`);
      await refreshCaptcha();
      return;
    }
    setAuth(res.accessToken, res.refreshToken);
    showToast('登录成功');
    router.replace(sanitizeRedirect((route.query.redirect as string) || consumeRedirect()));
  } catch (e: any) {
    showToast(e?.message || '登录失败');
    await refreshCaptcha();
  } finally {
    submitting.value = false;
  }
}

function openRegister() {
  regPhone.value = phone.value;
  regPassword.value = '';
  regNickname.value = '';
  showRegister.value = true;
}

async function onRegisterBeforeClose(action: string): Promise<boolean> {
  if (action !== 'confirm') return true;
  const p = regPhone.value.trim();
  if (!/^1\d{10}$/.test(p)) {
    showToast('请输入正确的 11 位手机号');
    return false;
  }
  if (!regPassword.value || regPassword.value.length < 6) {
    showToast('密码至少 6 位');
    return false;
  }
  try {
    await apiRegister({ phone: p, password: regPassword.value, nickname: regNickname.value.trim(), role: 'RIDER' });
    showToast('注册申请已提交，请等待审核');
    phone.value = p;
    password.value = regPassword.value;
    return true;
  } catch (e: any) {
    showToast(e?.message || '注册失败');
    return false;
  }
}
</script>

<style scoped>
.login-wrap {
  min-height: 100vh;
  padding: 68px 0 32px;
  background: var(--rider-bg-page);
}

.brand-head {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin-bottom: 32px;
}

.brand-icon {
  width: 68px;
  height: 68px;
  border-radius: 18px;
  background: transparent;
  display: grid;
  place-items: center;
  filter: drop-shadow(0 8px 18px rgba(37, 99, 235, 0.28));
  margin-bottom: 14px;
}

.brand-title {
  font-size: 24px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--rider-text-1);
}

.brand-sub {
  margin-top: 6px;
  font-size: 13px;
  color: var(--rider-text-3);
}

.login-form {
  max-width: 440px;
  margin: 0 auto;
}

.submit-wrap {
  margin: 20px 16px 12px;
}

.submit-btn {
  height: 46px;
  font-size: 16px;
  font-weight: 600;
  box-shadow: var(--rider-shadow-primary);
}

.toggle {
  text-align: center;
  color: var(--rider-primary-dark);
  margin-top: 14px;
  font-size: 14px;
  font-weight: 500;
  cursor: pointer;
}

.remember-row {
  display: flex;
  align-items: center;
  min-height: var(--rider-tap-min);
  padding: 0 24px;
  color: var(--rider-text-2);
  font-size: 14px;
}

.remember-row :deep(.van-checkbox__label) {
  color: var(--rider-text-3);
  font-size: 13px;
}
</style>
