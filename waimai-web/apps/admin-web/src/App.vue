<template>
  <el-container v-if="showShell" class="apple-shell">
    <el-aside width="232px" class="apple-aside">
      <div class="brand">
        <div class="brand-badge brand-badge--svg" v-html="brandLogoSvg" aria-hidden="true"></div>
        <div class="brand-text">
          <div class="brand-title">小饿智控</div>
          <div class="brand-sub">Admin Console</div>
        </div>
      </div>

      <div class="nav-scroll">
        <div class="nav-group-label">运营概览</div>
        <el-menu :default-active="route.path" class="apple-menu" router>
          <el-menu-item index="/"><el-icon><Odometer /></el-icon><span>数据大屏</span></el-menu-item>
          <el-menu-item index="/traffic"><el-icon><PieChart /></el-icon><span>店铺流量</span></el-menu-item>
          <el-menu-item index="/orders"><el-icon><List /></el-icon><span>订单管理</span></el-menu-item>
          <el-menu-item index="/income"><el-icon><Money /></el-icon><span>收入结算</span></el-menu-item>
        </el-menu>

        <div class="nav-group-label">生态治理</div>
        <el-menu :default-active="activeMenu" class="apple-menu" router>
          <el-menu-item index="/merchants"><el-icon><Shop /></el-icon><span>商户管理</span></el-menu-item>
          <el-menu-item index="/users"><el-icon><User /></el-icon><span>用户管理</span></el-menu-item>
          <el-menu-item index="/riders"><el-icon><Van /></el-icon><span>骑手管理</span></el-menu-item>
          <el-menu-item index="/reviews"><el-icon><ChatDotRound /></el-icon><span>评价治理</span></el-menu-item>
          <el-menu-item index="/bid"><el-icon><TrendCharts /></el-icon><span>竞价大厅</span></el-menu-item>
          <el-menu-item index="/announcements"><el-icon><Bell /></el-icon><span>公告管理</span></el-menu-item>
        </el-menu>

        <div class="nav-group-label">智能与系统</div>
        <el-menu :default-active="route.path" class="apple-menu" router>
          <el-menu-item index="/ai-models"><el-icon><Cpu /></el-icon><span>AI 模型</span></el-menu-item>
          <el-menu-item index="/recommend-monitor"><el-icon><DataAnalysis /></el-icon><span>推荐监控</span></el-menu-item>
          <el-menu-item index="/operation-logs"><el-icon><Document /></el-icon><span>操作日志</span></el-menu-item>
          <el-menu-item index="/config"><el-icon><Setting /></el-icon><span>系统参数</span></el-menu-item>
        </el-menu>
      </div>
    </el-aside>

    <el-container class="apple-content-wrap">
      <el-header class="apple-header">
        <div class="header-left">
          <h1 class="page-heading">{{ currentTitle }}</h1>
        </div>
        <el-dropdown @command="handleCommand" trigger="click">
          <div class="account-pill">
            <span class="account-avatar">管</span>
            <span class="account-name">管理员</span>
            <el-icon class="account-chevron"><ArrowDown /></el-icon>
          </div>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="password">修改密码</el-dropdown-item>
              <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </el-header>

      <el-main class="apple-main">
        <div class="main-inner">
          <router-view />
        </div>
      </el-main>
    </el-container>
  </el-container>
  <router-view v-else />

  <el-dialog v-model="pwdDialogVisible" title="修改管理员密码" width="420px" destroy-on-close>
    <el-form label-width="84px">
      <el-form-item label="原密码">
        <el-input v-model="pwdForm.oldPassword" type="password" show-password placeholder="请输入原密码" />
      </el-form-item>
      <el-form-item label="新密码">
        <el-input v-model="pwdForm.newPassword" type="password" show-password placeholder="至少 6 位新密码" />
      </el-form-item>
      <el-form-item label="确认密码">
        <el-input v-model="pwdForm.confirmPassword" type="password" show-password placeholder="请再次输入新密码" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="pwdDialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="pwdSubmitting" @click="submitChangePassword">确认修改</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted, onUnmounted } from 'vue';
import {
  Odometer, Shop, User, Van, List, Money, ChatDotRound,
  TrendCharts, Setting, Cpu, DataAnalysis, ArrowDown, PieChart, Document, Bell,
} from '@element-plus/icons-vue';
import { useRouter, useRoute } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { hasRoleSession, logoutServer, apiChangePassword, clearAuth, buildBrandLogoSvg } from '@waimai/shared';

const brandLogoSvg = buildBrandLogoSvg('admin', 38);

const router = useRouter();
const route = useRoute();

const TITLE_MAP: Record<string, string> = {
  '/': '数据大屏',
  '/merchants': '商户管理',
  '/users': '用户管理',
  '/riders': '骑手管理',
  '/orders': '订单管理',
  '/income': '收入结算',
  '/traffic': '店铺流量分析',
  '/reviews': '评价治理',
  '/bid': '竞价大厅',
  '/announcements': '公告管理',
  '/config': '系统参数',
  '/ai-models': 'AI 模型管理',
  '/recommend-monitor': '推荐系统监控',
  '/operation-logs': '审计操作日志',
  '/screen': '全屏指挥大屏',
};

const activeMenu = computed(() => (route.path.startsWith('/riders/') ? '/riders' : route.path));
const currentTitle = computed(() => {
  if (route.path.startsWith('/riders/')) return '骑手详情';
  return TITLE_MAP[route.path] || '平台管理';
});

// 响应式同步登录态：hasValidSession() 读取非响应式的 localStorage，
// 必须在路由切换与 storage 变更时主动刷新，否则首次登录后侧边栏不会出现。
const loggedIn = ref(hasRoleSession('ADMIN'));
function syncAuth() {
  loggedIn.value = hasRoleSession('ADMIN');
}

watch(() => route.fullPath, syncAuth, { immediate: true });

const showShell = computed(() => route.path !== '/login' && route.path !== '/screen' && loggedIn.value);

const pwdDialogVisible = ref(false);
const pwdSubmitting = ref(false);
const pwdForm = ref({ oldPassword: '', newPassword: '', confirmPassword: '' });

async function submitChangePassword() {
  if (!pwdForm.value.oldPassword || pwdForm.value.newPassword.length < 6) {
    ElMessage.warning('请输入原密码，且新密码至少 6 位');
    return;
  }
  if (pwdForm.value.newPassword !== pwdForm.value.confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致');
    return;
  }
  pwdSubmitting.value = true;
  try {
    await apiChangePassword(pwdForm.value.oldPassword, pwdForm.value.newPassword);
    pwdDialogVisible.value = false;
    clearAuth();
    syncAuth();
    ElMessage.success('密码修改成功，请使用新密码重新登录');
    router.replace('/login');
  } catch (e: any) {
    ElMessage.error(e?.message || '修改失败');
  } finally {
    pwdSubmitting.value = false;
  }
}

async function handleCommand(cmd: string) {
  if (cmd === 'password') {
    pwdForm.value = { oldPassword: '', newPassword: '', confirmPassword: '' };
    pwdDialogVisible.value = true;
    return;
  }
  if (cmd === 'logout') {
    try {
      await ElMessageBox.confirm('确认退出管理员控制台吗？', '退出登录', {
        type: 'warning',
        confirmButtonText: '确认退出',
        cancelButtonText: '取消',
      });
    } catch {
      return;
    }
    await logoutServer();
    syncAuth();
    router.replace('/login');
  }
}

onMounted(() => {
  window.addEventListener('storage', syncAuth);
});

onUnmounted(() => {
  window.removeEventListener('storage', syncAuth);
});
</script>

<style scoped>
.apple-shell {
  height: 100vh;
  background: var(--app-bg-page);
  overflow: hidden;
}

.apple-aside {
  background: var(--app-material-bg);
  backdrop-filter: saturate(180%) blur(24px);
  -webkit-backdrop-filter: saturate(180%) blur(24px);
  border-right: 1px solid var(--app-separator);
  display: flex;
  flex-direction: column;
  user-select: none;
}

.brand {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 18px 18px 14px;
}

.brand-badge {
  width: 36px;
  height: 36px;
  border-radius: 10px;
  background: linear-gradient(145deg, #2c95ff, #007aff);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 4px 12px rgba(0, 122, 255, 0.28);
  flex-shrink: 0;
}

.brand-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.brand-sub {
  font-size: 11px;
  color: var(--app-text-tertiary);
  margin-top: 2px;
  letter-spacing: 0.01em;
}

.nav-scroll {
  flex: 1;
  overflow-y: auto;
  padding: 4px 10px 18px;
}

.nav-group-label {
  font-size: 11px;
  font-weight: 600;
  color: var(--app-text-tertiary);
  padding: 12px 12px 5px;
  letter-spacing: 0.02em;
}

.apple-menu {
  border-right: none !important;
  background: transparent !important;
}

.apple-menu :deep(.el-menu-item) {
  height: 38px;
  line-height: 38px;
  border-radius: 10px;
  margin-bottom: 2px;
  padding: 0 12px !important;
  color: var(--app-text-secondary);
  font-size: 13.5px;
  font-weight: 500;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.apple-menu :deep(.el-menu-item .el-icon) {
  font-size: 16px;
  margin-right: 10px;
  color: var(--app-text-tertiary);
  transition: color 0.16s ease;
}

.apple-menu :deep(.el-menu-item:hover) {
  background: rgba(60, 60, 67, 0.055) !important;
  color: var(--app-text-primary);
}

.apple-menu :deep(.el-menu-item:hover .el-icon) {
  color: var(--app-text-primary);
}

.apple-menu :deep(.el-menu-item.is-active) {
  background: var(--app-accent-soft) !important;
  color: var(--app-accent) !important;
  font-weight: 600;
}

.apple-menu :deep(.el-menu-item.is-active .el-icon) {
  color: var(--app-accent);
}

.apple-content-wrap {
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.apple-header {
  height: 58px !important;
  background: var(--app-material-bg);
  backdrop-filter: saturate(180%) blur(20px);
  -webkit-backdrop-filter: saturate(180%) blur(20px);
  border-bottom: 1px solid var(--app-separator);
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 0 24px !important;
  z-index: 10;
}

.page-heading {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--app-text-primary);
  letter-spacing: -0.02em;
}

.account-pill {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 4px 12px 4px 5px;
  border-radius: 999px;
  background: rgba(60, 60, 67, 0.05);
  border: 1px solid var(--app-separator);
  cursor: pointer;
  transition: background-color 0.16s ease;
}

.account-pill:hover {
  background: rgba(60, 60, 67, 0.09);
}

.account-avatar {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  background: linear-gradient(145deg, #2c95ff, #007aff);
  color: #fff;
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.account-name {
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text-primary);
}

.account-chevron {
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.apple-main {
  flex: 1;
  overflow-y: auto;
  padding: 22px 24px 32px !important;
  background: var(--app-bg-page);
}

.main-inner {
  max-width: 1440px;
  margin: 0 auto;
}
.brand-badge--svg {
  background: transparent !important;
  box-shadow: none !important;
  width: 38px !important;
  height: 38px !important;
  filter: drop-shadow(0 4px 10px rgba(79, 70, 229, 0.26));
}
</style>
