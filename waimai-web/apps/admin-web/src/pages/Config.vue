<template>
  <div>
    <!-- 对象存储（OSS 优先 + 本地双写兜底） -->
    <el-card style="margin-bottom: 16px">
      <template #header>
        <div style="display: flex; justify-content: space-between; align-items: center; gap: 12px">
          <div style="display: flex; align-items: center; gap: 8px">
            <span>对象存储（线上 OSS 优先 · 本地兜底）</span>
            <el-tag :type="storage.onlineReady ? 'success' : 'warning'" size="small">
              {{ storage.onlineReady ? `在线：${storage.configuredProvider}` : '本地兜底中' }}
            </el-tag>
          </div>
          <div style="display: flex; gap: 8px">
            <el-button size="small" @click="loadStorage">刷新状态</el-button>
            <el-button size="small" type="primary" :loading="syncing" @click="syncLocalToOss">
              同步本地素材到 OSS
            </el-button>
          </div>
        </div>
      </template>
      <el-descriptions :column="3" border size="small">
        <el-descriptions-item label="当前提供方">{{ storage.configuredProvider || 'local' }}</el-descriptions-item>
        <el-descriptions-item label="已注册插件">{{ (storage.availableProviders || []).join(', ') || '—' }}</el-descriptions-item>
        <el-descriptions-item label="优先线上 OSS">{{ storage.preferOnline ? '是（失败自动回退本地）' : '否（仅本地）' }}</el-descriptions-item>
        <el-descriptions-item label="OSS 公网基址" :span="2">{{ storage.domain || '未配置' }}</el-descriptions-item>
        <el-descriptions-item label="对象前缀">{{ storage.prefix || '—' }}</el-descriptions-item>
        <el-descriptions-item label="本地兜底文件数">{{ storage.localFileCount ?? 0 }} 个</el-descriptions-item>
        <el-descriptions-item label="熔断冷却剩余">{{ storage.cooldownRemainSec ? `${storage.cooldownRemainSec}s` : '正常' }}</el-descriptions-item>
        <el-descriptions-item label="最近错误">{{ storage.lastError || '无' }}</el-descriptions-item>
      </el-descriptions>
    </el-card>

    <!-- 账号安全与登录图形验证码开关（参考 RuoYi-Vue 规范，实时控制四端登录页） -->
    <el-card style="margin-bottom: 16px">
      <template #header>
        <div style="display: flex; justify-content: space-between; align-items: center; gap: 12px">
          <div style="display: flex; align-items: center; gap: 8px">
            <span>账号安全与登录验证码（四端实时联动）</span>
            <el-tag :type="captchaEnabled ? 'success' : 'info'" size="small">
              {{ captchaEnabled ? '已开启' : '已关闭' }}
            </el-tag>
          </div>
          <span style="font-size: 12px; color: #909399">
            对应 sys_config：sys.account.captchaEnabled / sys.account.captchaType
          </span>
        </div>
      </template>
      <div style="display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 20px">
        <div style="display: flex; flex-wrap: wrap; align-items: center; gap: 24px">
          <div style="display: flex; align-items: center; gap: 10px">
            <span style="font-size: 14px; font-weight: 500">登录图形验证码开关</span>
            <el-switch
              v-model="captchaEnabled"
              :loading="savingCaptcha"
              active-text="开启"
              inactive-text="关闭"
              @change="onToggleCaptcha"
            />
          </div>
          <div style="display: flex; align-items: center; gap: 10px">
            <span style="font-size: 14px; font-weight: 500">验证码模式</span>
            <el-radio-group v-model="captchaType" size="small" :disabled="savingCaptcha" @change="onChangeCaptchaType">
              <el-radio-button value="math">算术运算（如 7×3=?）</el-radio-button>
              <el-radio-button value="char">字符混合（4位防混淆）</el-radio-button>
            </el-radio-group>
          </div>
        </div>
        <div style="display: flex; align-items: center; gap: 10px">
          <span style="font-size: 12px; color: #909399">当前样式预览（点击刷新）：</span>
          <img
            v-if="captchaPreviewImg"
            :src="captchaPreviewImg"
            alt="验证码实时预览"
            title="点击刷新预览"
            style="height: 42px; border-radius: 6px; cursor: pointer; border: 1px solid #e4e7ed"
            @click="refreshCaptchaPreview"
          />
          <el-button v-else size="small" plain @click="refreshCaptchaPreview">加载预览</el-button>
        </div>
      </div>
    </el-card>

    <!-- 系统参数配置中心（支持搜索、分类筛选、未保存标亮与批量保存） -->
    <el-card>
      <template #header>
        <div style="display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px">
          <div style="display: flex; align-items: center; gap: 8px">
            <span style="font-weight: 600">系统参数配置中心</span>
            <el-tag type="info" size="small">共 {{ filteredConfigs.length }} / {{ visibleConfigs.length }} 项</el-tag>
            <el-tag v-if="dirtyCount > 0" type="warning" size="small">{{ dirtyCount }} 项待保存</el-tag>
          </div>
          <div style="display: flex; align-items: center; gap: 8px">
            <el-button
              v-if="dirtyCount > 0"
              size="small"
              type="primary"
              :loading="savingAll"
              @click="saveAllDirty"
            >
              一键保存全部修改 ({{ dirtyCount }})
            </el-button>
            <el-button size="small" @click="loadConfigs">刷新</el-button>
          </div>
        </div>
      </template>

      <el-alert
        type="info"
        :closable="false"
        style="margin-bottom: 14px"
        title="支持动态调整竞价点击出价/预算上下限（bid.*）、订单超时与售后时效（order.* / im.*）、配送计价（delivery.*）、平台抽成（commission.*）、推荐权重（rec.*）、支付模拟（pay.*）及地图 Key，保存后即时生效。AI 大模型配置位于「AI 模型」页。"
      />

      <!-- 搜索 + 分类筛选栏 -->
      <div class="filter-bar">
        <el-input
          v-model="searchKeyword"
          placeholder="搜索参数 Key、中文说明或当前值（如：bid、出价、配送、超时）"
          clearable
          style="width: 340px; max-width: 100%"
        />
        <div class="cat-pills">
          <button
            v-for="cat in categoryList"
            :key="cat.key"
            type="button"
            class="cat-pill"
            :class="{ active: activeCategory === cat.key }"
            @click="activeCategory = cat.key"
          >
            <span>{{ cat.label }}</span>
            <span class="cat-num">{{ categoryCount(cat.key) }}</span>
          </button>
        </div>
        <el-button v-if="searchKeyword || activeCategory !== 'all'" size="small" link type="primary" @click="resetFilters">
          重置筛选
        </el-button>
      </div>

      <el-table :data="filteredConfigs" v-loading="loadingConfigs" empty-text="没有匹配的系统参数，请尝试更换搜索词或分类">
        <el-table-column label="所属分类" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="categoryMeta(row.configKey).tagType" effect="light">
              {{ categoryMeta(row.configKey).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="配置项 Key" width="245">
          <template #default="{ row }">
            <div style="display: flex; align-items: center; gap: 6px">
              <code class="cfg-key">{{ row.configKey }}</code>
              <span v-if="isDirty(row)" class="dirty-dot" title="已修改，待保存"></span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="description" label="参数说明" min-width="240" />
        <el-table-column label="当前值" min-width="220">
          <template #default="{ row }">
            <el-select
              v-if="isBooleanKey(row.configKey)"
              v-model="row.configValue"
              style="width: 100%"
            >
              <el-option label="true（开启）" value="true" />
              <el-option label="false（关闭）" value="false" />
            </el-select>
            <el-input
              v-else
              v-model="row.configValue"
              :type="isSecretKey(row.configKey) ? 'password' : 'text'"
              :show-password="isSecretKey(row.configKey)"
              placeholder="请输入参数值"
            />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button
              size="small"
              :type="isDirty(row) ? 'warning' : 'primary'"
              :plain="!isDirty(row)"
              :loading="savingKey === row.configKey"
              @click="save(row)"
            >
              保存
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue';
import { ElMessage } from 'element-plus';
import { apiCaptcha } from '@waimai/shared';
import { apiConfigs, apiUpdateConfig, apiStorageStatus, apiStorageSyncLocal } from '@/api';

const configs = ref<any[]>([]);
const originalValues = ref<Record<string, string>>({});
const loadingConfigs = ref(false);
const savingKey = ref('');
const savingAll = ref(false);
const storage = ref<any>({});
const syncing = ref(false);
const captchaEnabled = ref(true);
const captchaType = ref<'math' | 'char'>('math');
const savingCaptcha = ref(false);
const captchaPreviewImg = ref('');

const searchKeyword = ref('');
const activeCategory = ref('all');

interface CategoryItem {
  key: string;
  label: string;
  tagType: any;
}

const categoryList: CategoryItem[] = [
  { key: 'all', label: '全部', tagType: 'info' },
  { key: 'bid', label: '竞价推广', tagType: 'warning' },
  { key: 'delivery', label: '配送定价', tagType: 'primary' },
  { key: 'commission', label: '平台抽成', tagType: 'success' },
  { key: 'order', label: '订单与售后', tagType: 'danger' },
  { key: 'rec', label: '推荐算法', tagType: '' },
  { key: 'pay', label: '支付模拟', tagType: 'info' },
  { key: 'wallet', label: '钱包与提现', tagType: 'success' },
  { key: 'security', label: '安全验证', tagType: 'success' },
  { key: 'map', label: '地图与基础', tagType: 'info' },
];

function classifyKey(key?: string): string {
  const k = String(key || '').toLowerCase();
  if (k.startsWith('bid.')) return 'bid';
  if (k.startsWith('delivery.')) return 'delivery';
  if (k.startsWith('commission.')) return 'commission';
  if (k.startsWith('order.') || k.startsWith('im.') || k.startsWith('shop.')) return 'order';
  if (k.startsWith('rec.') || k.startsWith('recommend.')) return 'rec';
  if (k.startsWith('pay.')) return 'pay';
  if (k.startsWith('wallet.')) return 'wallet';
  if (k.startsWith('sys.account.') || k.startsWith('auth.')) return 'security';
  return 'map';
}

function categoryMeta(key?: string): CategoryItem {
  const cat = classifyKey(key);
  return categoryList.find((c) => c.key === cat) || categoryList[categoryList.length - 1];
}

const visibleConfigs = computed(() =>
  configs.value.filter((c) => !/^(ai\.|llm\.)/i.test(String(c.configKey || ''))),
);

function categoryCount(catKey: string): number {
  if (catKey === 'all') return visibleConfigs.value.length;
  return visibleConfigs.value.filter((c) => classifyKey(c.configKey) === catKey).length;
}

const filteredConfigs = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase();
  return visibleConfigs.value.filter((c) => {
    if (activeCategory.value !== 'all' && classifyKey(c.configKey) !== activeCategory.value) {
      return false;
    }
    if (!kw) return true;
    const keyStr = String(c.configKey || '').toLowerCase();
    const descStr = String(c.description || '').toLowerCase();
    const valStr = isSecretKey(c.configKey) ? '' : String(c.configValue || '').toLowerCase();
    return keyStr.includes(kw) || descStr.includes(kw) || valStr.includes(kw);
  });
});

function isDirty(row: any): boolean {
  return String(row.configValue ?? '') !== String(originalValues.value[row.configKey] ?? '');
}

const dirtyRows = computed(() => visibleConfigs.value.filter((r) => isDirty(r)));
const dirtyCount = computed(() => dirtyRows.value.length);

function resetFilters() {
  searchKeyword.value = '';
  activeCategory.value = 'all';
}

function isSecretKey(key?: string) {
  return /api_key|secret|security_code|password/i.test(String(key || ''));
}

function isBooleanKey(key?: string) {
  return /enabled$/i.test(String(key || ''));
}

async function refreshCaptchaPreview() {
  try {
    const res = await apiCaptcha(true);
    captchaPreviewImg.value = res?.image || '';
  } catch {}
}

function syncCaptchaStateFromConfigs() {
  const enRow = configs.value.find((c) => c.configKey === 'sys.account.captchaEnabled');
  if (enRow) {
    const v = String(enRow.configValue || '').trim().toLowerCase();
    captchaEnabled.value = v === 'true' || v === '1';
  }
  const tpRow = configs.value.find((c) => c.configKey === 'sys.account.captchaType');
  if (tpRow) {
    captchaType.value = String(tpRow.configValue || '').trim().toLowerCase() === 'char' ? 'char' : 'math';
  }
}

async function onToggleCaptcha(val: string | number | boolean) {
  const enabled = Boolean(val);
  savingCaptcha.value = true;
  try {
    const strVal = enabled ? 'true' : 'false';
    await apiUpdateConfig('sys.account.captchaEnabled', strVal);
    const row = configs.value.find((c) => c.configKey === 'sys.account.captchaEnabled');
    if (row) row.configValue = strVal;
    originalValues.value['sys.account.captchaEnabled'] = strVal;
    ElMessage.success(enabled ? '已开启四端登录图形验证码' : '已关闭四端登录图形验证码');
    await refreshCaptchaPreview();
  } catch (e: any) {
    captchaEnabled.value = !enabled;
    ElMessage.error(e?.message || '切换失败');
  } finally {
    savingCaptcha.value = false;
  }
}

async function onChangeCaptchaType(val: string | number | boolean | undefined) {
  const prevType = originalValues.value['sys.account.captchaType'] === 'char' ? 'char' : 'math';
  const nextType = val === 'char' ? 'char' : 'math';
  savingCaptcha.value = true;
  try {
    await apiUpdateConfig('sys.account.captchaType', nextType);
    const row = configs.value.find((c) => c.configKey === 'sys.account.captchaType');
    if (row) row.configValue = nextType;
    originalValues.value['sys.account.captchaType'] = nextType;
    ElMessage.success(nextType === 'char' ? '已切换为 4 位字符验证码' : '已切换为算术运算验证码');
    await refreshCaptchaPreview();
  } catch (e: any) {
    captchaType.value = prevType;
    ElMessage.error(e?.message || '切换失败');
  } finally {
    savingCaptcha.value = false;
  }
}

async function loadStorage() {
  try {
    storage.value = (await apiStorageStatus()) || {};
  } catch {}
}

async function syncLocalToOss() {
  syncing.value = true;
  try {
    const res: any = await apiStorageSyncLocal(false);
    ElMessage.success(
      `同步完成：共 ${res?.total ?? 0} 个，新上传 ${res?.uploaded ?? 0}，跳过 ${res?.skipped ?? 0}，失败 ${res?.failed ?? 0}`,
    );
    await loadStorage();
  } catch (e: any) {
    ElMessage.error(e?.message || '同步失败，请检查 .env 中的 OSS 配置');
  } finally {
    syncing.value = false;
  }
}

async function save(row: any) {
  savingKey.value = row.configKey;
  try {
    const val = String(row.configValue ?? '');
    await apiUpdateConfig(row.configKey, val);
    originalValues.value[row.configKey] = val;
    syncCaptchaStateFromConfigs();
    if (row.configKey === 'sys.account.captchaEnabled' || row.configKey === 'sys.account.captchaType') {
      refreshCaptchaPreview();
    }
    ElMessage.success(`参数 ${row.configKey} 已保存生效`);
  } catch (e: any) {
    ElMessage.error(e?.message || '保存失败');
  } finally {
    savingKey.value = '';
  }
}

async function saveAllDirty() {
  if (!dirtyRows.value.length || savingAll.value) return;
  savingAll.value = true;
  let ok = 0;
  try {
    for (const row of dirtyRows.value) {
      const val = String(row.configValue ?? '');
      await apiUpdateConfig(row.configKey, val);
      originalValues.value[row.configKey] = val;
      ok++;
    }
    syncCaptchaStateFromConfigs();
    ElMessage.success(`已批量保存 ${ok} 项系统参数`);
  } catch (e: any) {
    if (ok > 0) {
      syncCaptchaStateFromConfigs();
    }
    ElMessage.error(e?.message || `已保存 ${ok} 项，后续保存失败`);
  } finally {
    savingAll.value = false;
  }
}

async function loadConfigs() {
  loadingConfigs.value = true;
  try {
    const list = ((await apiConfigs()) as any[]) || [];
    configs.value = list;
    const snap: Record<string, string> = {};
    for (const item of list) {
      snap[item.configKey] = String(item.configValue ?? '');
    }
    originalValues.value = snap;
    syncCaptchaStateFromConfigs();
  } catch (e: any) {
    ElMessage.error(e?.message || '加载系统参数失败');
  } finally {
    loadingConfigs.value = false;
  }
}

onMounted(async () => {
  loadStorage();
  await loadConfigs();
  refreshCaptchaPreview();
});
</script>

<style scoped>
.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
}

.cat-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.cat-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid var(--app-separator-strong);
  background: var(--app-bg-surface);
  color: var(--app-text-secondary);
  font-size: 12.5px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.cat-pill:hover {
  border-color: var(--app-accent);
  color: var(--app-accent);
}

.cat-pill.active {
  background: var(--app-accent-soft);
  border-color: var(--app-accent);
  color: var(--app-accent);
  font-weight: 600;
}

.cat-num {
  padding: 0 5px;
  border-radius: 999px;
  background: var(--app-bg-subtle);
  color: var(--app-text-secondary);
  font-size: 11px;
}

.cat-pill.active .cat-num {
  background: var(--app-accent-soft-hover);
  color: var(--app-accent);
}

.cfg-key {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12.5px;
  color: var(--app-text-primary);
  background: var(--app-bg-subtle);
  border: 1px solid var(--app-separator);
  padding: 2px 6px;
  border-radius: 5px;
}

.dirty-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #e6a23c;
  flex-shrink: 0;
}
</style>
