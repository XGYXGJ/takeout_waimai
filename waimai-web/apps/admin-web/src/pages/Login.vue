<template>
  <div class="login-wrap">
    <div class="login-card">
      <div class="login-brand">
        <div class="brand-icon brand-icon--svg" v-html="brandLogoSvg" aria-hidden="true"></div>
        <h2>小饿平台管理后台</h2>
        <p class="subtitle">使用管理员账号登录运营控制台</p>
      </div>

      <el-form @submit.prevent="login">
        <el-form-item>
          <el-input v-model="phone" size="large" placeholder="请输入管理员账号 / 手机号" clearable />
        </el-form-item>
        <el-form-item>
          <el-input
            v-model="password"
            size="large"
            placeholder="请输入密码"
            type="password"
            show-password
            @keyup.enter="login"
          />
        </el-form-item>
        <el-form-item v-if="captchaEnabled">
          <div style="display: flex; align-items: center; gap: 10px; width: 100%">
            <el-input
              v-model="captchaCode"
              size="large"
              :placeholder="captchaType === 'char' ? '请输入右侧4位验证码' : '请输入右侧算式结果'"
              maxlength="6"
              style="flex: 1"
              @keyup.enter="login"
            />
            <img
              v-if="captchaImage"
              :src="captchaImage"
              alt="点击刷新验证码"
              title="点击刷新验证码"
              style="height: 40px; border-radius: 6px; cursor: pointer; flex-shrink: 0"
              @click="refreshCaptcha"
            />
          </div>
        </el-form-item>
        <div class="remember-row">
          <el-checkbox v-model="remember">30 天免登录</el-checkbox>
        </div>
        <el-button type="primary" size="large" class="submit-btn" :loading="submitting" @click="login">登录</el-button>
      </el-form>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { useRouter, useRoute } from 'vue-router';
import { ElMessage } from 'element-plus';
import { setAuth, clearAuth, apiCaptcha, buildBrandLogoSvg, consumeRedirect, sanitizeRedirect } from '@waimai/shared';
import { apiLogin } from '@/api';

const brandLogoSvg = buildBrandLogoSvg('admin', 64);

const router = useRouter();
const route = useRoute();
const phone = ref('');
const password = ref('');
const remember = ref(false);
const captchaEnabled = ref(false);
const captchaType = ref('math');
const captchaId = ref('');
const captchaCode = ref('');
const captchaImage = ref('');
const captchaLoading = ref(false);
const submitting = ref(false);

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
    ElMessage.warning('请输入管理员账号和密码');
    return;
  }
  if (captchaEnabled.value && !captchaCode.value.trim()) {
    ElMessage.warning('请输入图形验证码');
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
    if (role && role !== 'ADMIN') {
      clearAuth();
      const roleName = ({ USER: '普通用户', MERCHANT: '商户', RIDER: '骑手' } as Record<string, string>)[role] || role;
      ElMessage.warning(`该账号为${roleName}账号，仅限平台管理员登录`);
      await refreshCaptcha();
      return;
    }
    setAuth(res.accessToken, res.refreshToken);
    ElMessage.success('登录成功');
    router.replace(sanitizeRedirect((route.query.redirect as string) || consumeRedirect()));
  } catch (e: any) {
    ElMessage.error(e?.message || '登录失败');
    await refreshCaptcha();
  } finally {
    submitting.value = false;
  }
}
</script>

<style scoped>
.login-wrap {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background:
    radial-gradient(640px circle at 18% 15%, rgba(0, 122, 255, 0.13), transparent 55%),
    radial-gradient(520px circle at 84% 82%, rgba(88, 86, 214, 0.1), transparent 55%),
    var(--app-bg-page);
}

.login-card {
  width: 100%;
  max-width: 400px;
  padding: 36px 32px 32px;
  border-radius: 22px;
  background: var(--glass-bg-strong);
  backdrop-filter: var(--glass-blur);
  -webkit-backdrop-filter: var(--glass-blur);
  border: var(--glass-border);
  box-shadow: var(--app-shadow-float);
}

.login-brand {
  text-align: center;
  margin-bottom: 26px;
}

.brand-icon {
  width: 56px;
  height: 56px;
  margin: 0 auto 14px;
  border-radius: 16px;
  background: linear-gradient(145deg, #2c95ff, #007aff);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 8px 20px rgba(0, 122, 255, 0.28);
}

h2 {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
}

.subtitle {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--app-text-secondary);
}

.remember-row {
  min-height: 36px;
  display: flex;
  align-items: center;
  margin-bottom: 12px;
}

.submit-btn {
  width: 100%;
  height: 44px;
  font-size: 15px;
  font-weight: 600 !important;
  box-shadow: 0 6px 16px rgba(0, 122, 255, 0.24);
}
.brand-icon--svg {
  width: 64px !important;
  height: 64px !important;
  background: transparent !important;
  box-shadow: none !important;
  filter: drop-shadow(0 8px 18px rgba(79, 70, 229, 0.28));
}
</style>
