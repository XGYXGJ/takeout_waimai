<template>
  <div class="login-wrap">
    <div class="brand-head">
      <div class="brand-icon" v-html="brandLogoSvg" aria-hidden="true"></div>
      <h1 class="brand-title">小饿骑手</h1>
      <p class="brand-sub">智能派单 · 实时导航 · 即时结算</p>
    </div>
    <van-form @submit="submitLogin" class="login-form">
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
            <img v-if="captchaImage" :src="captchaImage" alt="点击刷新验证码" class="captcha-img" @click="refreshCaptcha" />
          </template>
        </van-field>
      </van-cell-group>
      <div class="remember-row">
        <van-checkbox v-model="remember" checked-color="var(--rider-primary)">30 天免登录</van-checkbox>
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
      <div class="reg-tip">提交后需等待管理员审核，审核通过后方可接单。</div>
    </van-dialog>
  </div>
</template>

<script setup lang="ts">
import { useRouter, useRoute } from 'vue-router';
import { showToast } from 'vant';
import { buildBrandLogoSvg, useAuthForm } from '@waimai/shared';
import { apiLogin, apiRegister } from '@/api';

const brandLogoSvg = buildBrandLogoSvg('rider', 68);
const router = useRouter();
const route = useRoute();

const {
  phone, password, remember, captchaEnabled, captchaType, captchaCode, captchaImage, submitting,
  showRegister, regPhone, regPassword, regNickname,
  refreshCaptcha, submitLogin, openRegister, submitRegister,
} = useAuthForm({
  expectedRole: 'RIDER',
  defaultRemember: true,
  roleMismatchMessage: (roleName) => `该账号为${roleName}账号，请使用骑手账号登录`,
  loginFn: apiLogin,
  registerFn: apiRegister,
  notify: { success: showToast, warning: showToast, error: showToast },
  getQueryRedirect: () => route.query.redirect as string,
  onSuccessRedirect: (target) => router.replace(target),
});

async function onRegisterBeforeClose(action: string): Promise<boolean> {
  if (action !== 'confirm') return true;
  return submitRegister('注册申请已提交，请等待审核');
}
</script>

<style scoped>
.login-wrap { min-height: 100vh; padding: 68px 0 32px; background: var(--rider-bg-page); }
.brand-head { display: flex; flex-direction: column; align-items: center; margin-bottom: 32px; }
.brand-icon {
  width: 68px; height: 68px; border-radius: 18px; display: grid; place-items: center;
  filter: drop-shadow(0 8px 18px rgba(37, 99, 235, 0.28)); margin-bottom: 14px;
}
.brand-title { font-size: 24px; font-weight: 700; letter-spacing: -0.02em; color: var(--rider-text-1); }
.brand-sub { margin-top: 6px; font-size: 13px; color: var(--rider-text-3); }
.login-form { max-width: 440px; margin: 0 auto; }
.captcha-img { height: 34px; border-radius: 6px; cursor: pointer; display: block; }
.submit-wrap { margin: 20px 16px 12px; }
.submit-btn { height: 46px; font-size: 16px; font-weight: 600; box-shadow: var(--rider-shadow-primary); }
.toggle { text-align: center; color: var(--rider-primary-dark); margin-top: 14px; font-size: 14px; font-weight: 500; cursor: pointer; }
.remember-row { display: flex; align-items: center; min-height: var(--rider-tap-min); padding: 0 24px; color: var(--rider-text-2); font-size: 14px; }
.remember-row :deep(.van-checkbox__label) { color: var(--rider-text-3); font-size: 13px; }
.reg-tip { padding: 0 16px 12px; font-size: 12px; color: var(--rider-text-3); }
</style>
