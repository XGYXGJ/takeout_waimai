<template>
  <div class="login-page">
    <section class="card brand">
      <div class="brand-logo" v-html="brandLogoSvg" aria-hidden="true"></div>
      <h1 class="brand-name">小饿外卖</h1>
      <p class="brand-desc">AI 智选 · 多端智能外卖点餐平台</p>
    </section>

    <van-form class="card login-form" @submit="submitLogin">
      <van-cell-group inset>
        <van-field v-model="phone" name="phone" label="手机号" placeholder="请输入手机号" type="tel" maxlength="11" :rules="[{ required: true, message: '请输入手机号' }]" />
        <van-field v-model="password" name="password" label="密码" placeholder="请输入密码" type="password" :rules="[{ required: true, message: '请输入密码' }]" />
        <van-field
          v-if="captchaEnabled"
          v-model="captchaCode"
          name="captchaCode"
          label="验证码"
          :placeholder="captchaType === 'char' ? '请输入右侧4位字符' : '请输入右侧算式结果'"
          maxlength="6"
          :rules="[{ required: true, message: '请输入验证码' }]"
        >
          <template #button>
            <img v-if="captchaImage" :src="captchaImage" alt="点击刷新验证码" class="captcha-img" @click="refreshCaptcha" />
          </template>
        </van-field>
      </van-cell-group>
      <div class="remember-row">
        <van-checkbox v-model="remember" shape="square" checked-color="var(--wm-primary)" icon-size="16px">
          <span class="remember-text">30 天免登录</span>
        </van-checkbox>
      </div>
      <van-button class="submit-btn" round block type="primary" native-type="submit" :loading="submitting" :disabled="submitting" color="var(--wm-primary)">登录</van-button>
      <div class="toggle" @click="openRegister">没有账号？去注册</div>
    </van-form>

    <van-dialog v-model:show="showRegister" title="注册账号" show-cancel-button :before-close="onRegisterBeforeClose">
      <van-form class="reg-form">
        <van-field v-model="regPhone" label="手机号" placeholder="手机号" type="tel" maxlength="11" :rules="[{ required: true, message: '请输入手机号' }]" />
        <van-field v-model="regPassword" label="密码" placeholder="密码（至少6位）" type="password" :rules="[{ required: true, message: '请输入密码' }]" />
        <van-field v-model="regNickname" label="昵称" placeholder="昵称（选填）" />
      </van-form>
    </van-dialog>
  </div>
</template>

<script setup lang="ts">
import { useRouter, useRoute } from 'vue-router';
import { showToast } from 'vant';
import { buildBrandLogoSvg, useAuthForm } from '@waimai/shared';
import { apiLogin, apiRegister } from '@/api';

const brandLogoSvg = buildBrandLogoSvg('user', 72);
const router = useRouter();
const route = useRoute();

const {
  phone, password, remember, captchaEnabled, captchaType, captchaCode, captchaImage, submitting,
  showRegister, regPhone, regPassword, regNickname,
  refreshCaptcha, submitLogin, openRegister, submitRegister,
} = useAuthForm({
  expectedRole: 'USER',
  defaultRemember: true,
  roleMismatchMessage: () => '该账号不是顾客端账号，请使用对应的工作端登录',
  loginFn: apiLogin,
  registerFn: apiRegister,
  notify: { success: showToast, warning: showToast, error: showToast },
  getQueryRedirect: () => route.query.redirect as string,
  onSuccessRedirect: (target) => router.replace(target),
});

async function onRegisterBeforeClose(action: string): Promise<boolean> {
  if (action !== 'confirm') return true;
  return submitRegister('注册成功，请登录');
}
</script>

<style scoped>
.login-page { min-height: 100vh; background: var(--wm-bg-page); padding-bottom: calc(var(--wm-space-6) + env(safe-area-inset-bottom)); }
.card {
  margin: var(--wm-space-3); padding: var(--wm-space-4); background: var(--wm-bg-card); border-radius: var(--wm-radius-lg);
  box-shadow: var(--wm-shadow-1);
}
.brand { padding: var(--wm-space-8) var(--wm-space-4); text-align: center; }
.brand-logo {
  width: 72px; height: 72px; display: grid; place-items: center; margin: 0 auto var(--wm-space-3); border-radius: 18px;
  filter: drop-shadow(0 8px 18px rgba(255, 59, 68, 0.28));
}
.brand-name { font-size: var(--wm-font-2xl); font-weight: 600; line-height: var(--wm-leading-tight); color: var(--wm-text-1); }
.brand-desc { margin-top: var(--wm-space-2); font-size: var(--wm-font-md); color: var(--wm-text-3); }
.captcha-img { height: 34px; border-radius: 6px; cursor: pointer; display: block; }
.login-form :deep(.van-cell-group--inset) { margin: 0; border-radius: 0; overflow: visible; }
.login-form :deep(.van-field), .reg-form :deep(.van-field) { min-height: var(--wm-tap-min); padding: var(--wm-space-3) 0; background: transparent; }
.login-form :deep(.van-field__label), .reg-form :deep(.van-field__label) { color: var(--wm-text-3); font-size: var(--wm-font-md); }
.login-form :deep(.van-field__control), .reg-form :deep(.van-field__control) { color: var(--wm-text-1); font-size: var(--wm-font-md); }
.login-form :deep(.van-field__control)::placeholder, .reg-form :deep(.van-field__control)::placeholder { color: var(--wm-text-4); }
.login-form :deep(.van-field__error-message), .reg-form :deep(.van-field__error-message) { color: var(--wm-danger); font-size: var(--wm-font-sm); }
.login-form :deep(.van-field::after), .reg-form :deep(.van-field::after) { left: 0; right: 0; border-bottom-color: var(--wm-border); }
.login-form :deep(.van-field:last-child::after), .reg-form :deep(.van-field:last-child::after) { display: none; }
.submit-btn { min-height: var(--wm-tap-min); margin-top: var(--wm-space-4); font-size: var(--wm-font-lg); font-weight: 600; }
.toggle {
  display: flex; align-items: center; justify-content: center; min-height: var(--wm-tap-min); margin-top: var(--wm-space-3);
  color: var(--wm-primary); font-size: var(--wm-font-md); cursor: pointer;
}
.reg-form { padding: var(--wm-space-4); }
.remember-row { display: flex; align-items: center; min-height: var(--wm-tap-min); padding-left: var(--wm-space-1); }
.remember-text { color: var(--wm-text-2); font-size: var(--wm-font-md); }
</style>
