<template>
  <div class="login-wrap">
    <div class="login-card">
      <div class="login-brand">
        <div class="brand-icon brand-icon--svg" v-html="brandLogoSvg" aria-hidden="true"></div>
        <h2>小饿商户中心</h2>
        <p class="subtitle">使用商户账号登录管理店铺与订单</p>
      </div>

      <el-form @submit.prevent="submitLogin" class="login-form">
        <el-form-item>
          <el-input v-model="phone" size="large" placeholder="请输入商户手机号" clearable />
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

      <div class="reg-link">
        还没有商户账号？
        <el-link type="primary" :underline="false" @click="openRegister">立即入驻</el-link>
      </div>
    </div>

    <el-dialog v-model="showRegister" title="商户入驻注册" width="420px">
      <el-form label-width="72px">
        <el-form-item label="手机号"><el-input v-model="regPhone" placeholder="请输入 11 位手机号" maxlength="11" /></el-form-item>
        <el-form-item label="密码"><el-input v-model="regPassword" placeholder="至少 6 位密码" type="password" show-password /></el-form-item>
        <el-form-item label="店铺名"><el-input v-model="regNickname" placeholder="店铺名称（选填）" /></el-form-item>
      </el-form>
      <div class="tip">提交后需等待平台管理员审核，审核通过后方可登录商户端。</div>
      <template #footer>
        <el-button @click="showRegister = false">取消</el-button>
        <el-button type="primary" :loading="registering" @click="submitRegister('入驻申请已提交，请等待管理员审核')">提交注册</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { useRouter, useRoute } from 'vue-router';
import { ElMessage } from 'element-plus';
import { buildBrandLogoSvg, useAuthForm } from '@waimai/shared';
import { apiLogin, apiRegister } from '@/api';

const brandLogoSvg = buildBrandLogoSvg('merchant', 64);
const router = useRouter();
const route = useRoute();

const {
  phone, password, remember, captchaEnabled, captchaType, captchaCode, captchaImage, submitting,
  showRegister, registering, regPhone, regPassword, regNickname,
  refreshCaptcha, submitLogin, openRegister, submitRegister,
} = useAuthForm({
  expectedRole: 'MERCHANT',
  roleMismatchMessage: (roleName) => `该账号为${roleName}账号，请使用商户账号登录`,
  loginFn: apiLogin,
  registerFn: apiRegister,
  notify: ElMessage,
  getQueryRedirect: () => route.query.redirect as string,
  onSuccessRedirect: (target) => router.replace(target),
});
</script>

<style scoped>
.login-wrap {
  min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 24px;
  background: radial-gradient(640px circle at 18% 15%, rgba(255, 106, 0, 0.12), transparent 55%), radial-gradient(520px circle at 84% 82%, rgba(255, 149, 0, 0.1), transparent 55%), var(--app-bg-page);
}
.login-card {
  width: 100%; max-width: 400px; padding: 36px 32px 30px; border-radius: 22px; background: var(--glass-bg-strong);
  backdrop-filter: var(--glass-blur); -webkit-backdrop-filter: var(--glass-blur); border: var(--glass-border);
  box-shadow: var(--app-shadow-float);
}
.login-brand { text-align: center; margin-bottom: 26px; }
.brand-icon--svg {
  width: 64px; height: 64px; margin: 0 auto 14px; display: flex; align-items: center; justify-content: center;
  filter: drop-shadow(0 8px 18px rgba(234, 88, 12, 0.28));
}
h2 { margin: 0; font-size: 22px; font-weight: 700; color: var(--app-text-primary); letter-spacing: -0.02em; }
.subtitle { margin: 6px 0 0; font-size: 13px; color: var(--app-text-secondary); }
.captcha-row { display: flex; align-items: center; gap: 10px; width: 100%; }
.captcha-img { height: 40px; border-radius: 6px; cursor: pointer; flex-shrink: 0; }
.remember-row { display: flex; align-items: center; min-height: 36px; margin-bottom: 12px; }
.submit-btn { width: 100%; height: 44px; font-size: 15px; font-weight: 600 !important; box-shadow: 0 6px 16px rgba(255, 106, 0, 0.24); }
.reg-link { text-align: center; margin-top: 20px; font-size: 13px; color: var(--app-text-secondary); }
.tip {
  font-size: 12.5px; color: var(--app-text-secondary); background: var(--app-bg-subtle); padding: 10px 12px;
  border-radius: 10px; line-height: 1.5;
}
</style>
