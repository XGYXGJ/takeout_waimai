import { ref, onMounted } from 'vue';
import { setAuth, clearAuth, apiCaptcha, consumeRedirect, sanitizeRedirect } from './request';

export interface AuthFormOptions {
  expectedRole: 'USER' | 'MERCHANT' | 'RIDER' | 'ADMIN';
  defaultRemember?: boolean;
  roleMismatchMessage?: (actualRole: string) => string;
  emptyFieldMessage?: string;
  loginFn: (phone: string, password: string, remember: boolean, captchaId?: string, captchaCode?: string) => Promise<any>;
  registerFn?: (payload: { phone: string; password: string; nickname: string; role: string }) => Promise<any>;
  notify: {
    success: (msg: string) => void;
    warning: (msg: string) => void;
    error: (msg: string) => void;
  };
  onSuccessRedirect: (target: string) => void;
  getQueryRedirect?: () => string | undefined;
}

const ROLE_NAMES: Record<string, string> = {
  USER: '普通用户',
  MERCHANT: '商户',
  RIDER: '骑手',
  ADMIN: '管理员',
};

/** 四端登录/注册表单统一状态机（含图形验证码防连点、角色门禁、30天免登与安全回跳） */
export function useAuthForm(opts: AuthFormOptions) {
  const phone = ref('');
  const password = ref('');
  const remember = ref(opts.defaultRemember ?? false);
  const captchaEnabled = ref(false);
  const captchaType = ref('math');
  const captchaId = ref('');
  const captchaCode = ref('');
  const captchaImage = ref('');
  const captchaLoading = ref(false);
  const submitting = ref(false);

  const showRegister = ref(false);
  const registering = ref(false);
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
      /* 静默降级 */
    } finally {
      captchaLoading.value = false;
    }
  }

  async function submitLogin() {
    if (submitting.value) return;
    if (!phone.value.trim() || !password.value) {
      opts.notify.warning(opts.emptyFieldMessage || '请输入手机号和密码');
      return;
    }
    if (captchaEnabled.value && !captchaCode.value.trim()) {
      opts.notify.warning('请输入图形验证码');
      return;
    }
    submitting.value = true;
    try {
      const res = await opts.loginFn(
        phone.value.trim(),
        password.value,
        remember.value,
        captchaEnabled.value ? captchaId.value : undefined,
        captchaEnabled.value ? captchaCode.value.trim() : undefined,
      );
      const role = String((res as any)?.profile?.role || '').toUpperCase();
      if (role && role !== opts.expectedRole) {
        clearAuth();
        const roleName = ROLE_NAMES[role] || role;
        const msg = opts.roleMismatchMessage
          ? opts.roleMismatchMessage(roleName)
          : `该账号为${roleName}账号，请使用对应的工作端登录`;
        opts.notify.warning(msg);
        await refreshCaptcha();
        return;
      }
      setAuth(res.accessToken, res.refreshToken);
      opts.notify.success('登录成功');
      const storedRedirect = consumeRedirect();
      const target = sanitizeRedirect(opts.getQueryRedirect?.() || storedRedirect);
      opts.onSuccessRedirect(target);
    } catch (e: any) {
      opts.notify.error(e?.message || '登录失败');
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

  async function submitRegister(successMsg: string): Promise<boolean> {
    if (!opts.registerFn || registering.value) return false;
    const p = regPhone.value.trim();
    if (!/^1\d{10}$/.test(p)) {
      opts.notify.warning('请输入正确的 11 位手机号');
      return false;
    }
    if (!regPassword.value || regPassword.value.length < 6) {
      opts.notify.warning('密码至少 6 位');
      return false;
    }
    registering.value = true;
    try {
      await opts.registerFn({
        phone: p,
        password: regPassword.value,
        nickname: regNickname.value.trim(),
        role: opts.expectedRole,
      });
      opts.notify.success(successMsg);
      phone.value = p;
      password.value = regPassword.value;
      showRegister.value = false;
      return true;
    } catch (e: any) {
      opts.notify.error(e?.message || '注册失败');
      return false;
    } finally {
      registering.value = false;
    }
  }

  onMounted(refreshCaptcha);

  return {
    phone, password, remember,
    captchaEnabled, captchaType, captchaId, captchaCode, captchaImage, submitting,
    showRegister, registering, regPhone, regPassword, regNickname,
    refreshCaptcha, submitLogin, openRegister, submitRegister,
  };
}
