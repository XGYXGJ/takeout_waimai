<template>
  <div class="login-wrap">
    <div class="login-card">
      <div class="login-brand">
        <div class="brand-icon brand-icon--svg" v-html="brandLogoSvg" aria-hidden="true"></div>
        <h2>小饿平台管理后台</h2>
        <p class="subtitle">使用管理员账号登录运营控制台</p>
      </div>

      <el-form @submit.prevent="submitLogin">
        <el-form-item>
          <el-input v-model="phone" size="large" placeholder="请输入管理员账号 / 手机号" clearable />
        </el-form-item>
        <el-form-item>
          <el-input v-model="password" size="large" placeholder="请输入密码" type="password" show-password @keyup.enter="submitLogin" />
        </el-form-item>
        <el-form-item v-if="captchaEnabled">
          <div class="captcha-row">
            <el-input
              v-model="captchaCode"
              size="large"
              :placeholder="captchaType === 'char' ? '请输入右侧4位验证码' : '请输入右侧算式结果'"
              maxlength="6"
              style="flex: 1"
              @keyup.enter="submitLogin"
            />
            <img v-if="captchaImage" :src="captchaImage" alt="点击刷新验证码" title="点击刷新验证码" class="captcha-img" @click="refreshCaptcha" />
          </div>
        </el-form-item>
        <div class="remember-row"><el-checkbox v-model="remember">30 天免登录</el-checkbox></div>
        <el-button type="primary" size="large" class="submit-btn" :loading="submitting" @click="submitLogin">登录</el-button>
      </el-form>
    </div>
  </div>
</template>

<script setup lang="ts">
import { useRouter, useRoute } from 'vue-router';
import { ElMessage } from 'element-plus';
import { buildBrandLogoSvg, useAuthForm } from '@waimai/shared';
import { apiLogin } from '@/api';

const brandLogoSvg = buildBrandLogoSvg('admin', 64);
const router = useRouter();
const route = useRoute();

const {
  phone, password, remember, captchaEnabled, captchaType, captchaCode, captchaImage, submitting,
  refreshCaptcha, submitLogin,
} = useAuthForm({
  expectedRole: 'ADMIN',
  emptyFieldMessage: '请输入管理员账号和密码',
  roleMismatchMessage: (roleName) => `该账号为${roleName}账号，仅限平台管理员登录`,
  loginFn: apiLogin,
  notify: ElMessage,
  getQueryRedirect: () => route.query.redirect as string,
  onSuccessRedirect: (target) => router.replace(target),
});
</script>

<style scoped>
.login-wrap {
  min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 24px;
  background: radial-gradient(640px circle at 18% 15%, rgba(0, 122, 255, 0.13), transparent 55%), radial-gradient(520px circle at 84% 82%, rgba(88, 86, 214, 0.1), transparent 55%), var(--app-bg-page);
}
.login-card {
  width: 100%; max-width: 400px; padding: 36px 32px 32px; border-radius: 22px; background: var(--glass-bg-strong);
  backdrop-filter: var(--glass-blur); -webkit-backdrop-filter: var(--glass-blur); border: var(--glass-border);
  box-shadow: var(--app-shadow-float);
}
.login-brand { text-align: center; margin-bottom: 26px; }
.brand-icon--svg {
  width: 64px; height: 64px; margin: 0 auto 14px; display: flex; align-items: center; justify-content: center;
  filter: drop-shadow(0 8px 18px rgba(79, 70, 229, 0.28));
}
h2 { margin: 0; font-size: 22px; font-weight: 700; color: var(--app-text-primary); letter-spacing: -0.02em; }
.subtitle { margin: 6px 0 0; font-size: 13px; color: var(--app-text-secondary); }
.captcha-row { display: flex; align-items: center; gap: 10px; width: 100%; }
.captcha-img { height: 40px; border-radius: 6px; cursor: pointer; flex-shrink: 0; }
.remember-row { min-height: 36px; display: flex; align-items: center; margin-bottom: 12px; }
.submit-btn { width: 100%; height: 44px; font-size: 15px; font-weight: 600 !important; box-shadow: 0 6px 16px rgba(0, 122, 255, 0.24); }
</style>
