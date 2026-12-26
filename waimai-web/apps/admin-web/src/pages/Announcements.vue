<template>
  <div class="ann-page">
    <el-card>
      <div class="top-head">
        <div>
          <span class="title">平台公告管理</span>
          <span class="sub">
            新发布的公告将在商家端与骑手端登录时强制弹窗提醒（看完正文后才可勾选不再显示），同时沉淀到三端公告箱
          </span>
        </div>
        <el-button type="primary" @click="openCreate">+ 发布新公告</el-button>
      </div>

      <div class="filter-bar">
        <el-input
          v-model="keyword"
          placeholder="搜索公告标题或正文关键词"
          clearable
          style="width: 260px"
          @keyup.enter="onSearch"
          @clear="onSearch"
        />
        <el-select v-model="targetRole" placeholder="受众范围" clearable style="width: 135px" @change="onSearch">
          <el-option label="全平台" value="ALL" />
          <el-option label="用户端" value="USER" />
          <el-option label="商家端" value="MERCHANT" />
          <el-option label="骑手端" value="RIDER" />
        </el-select>
        <el-select v-model="level" placeholder="重要级别" clearable style="width: 120px" @change="onSearch">
          <el-option label="普通" value="INFO" />
          <el-option label="重要" value="IMPORTANT" />
          <el-option label="紧急" value="URGENT" />
        </el-select>
        <el-select v-model="status" placeholder="发布状态" clearable style="width: 120px" @change="onSearch">
          <el-option label="已发布" :value="1" />
          <el-option label="已下架" :value="0" />
        </el-select>
        <el-button type="primary" @click="onSearch">查询</el-button>
        <el-button plain @click="resetFilters">重置</el-button>
      </div>

      <el-table :data="records" v-loading="loading" empty-text="暂无平台公告">
        <el-table-column label="公告标题" min-width="230">
          <template #default="{ row }">
            <div style="display: flex; align-items: center; gap: 6px">
              <el-tag v-if="row.pinned === 1" size="small" type="danger" effect="dark">置顶</el-tag>
              <el-tag size="small" :type="levelMeta(row.level).tagType">{{ levelMeta(row.level).label }}</el-tag>
              <span style="font-weight: 600; color: var(--app-text-primary)">{{ row.title }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="目标受众" width="165">
          <template #default="{ row }">
            <el-tag
              v-for="r in roleLabels(row.targetRoles)"
              :key="r"
              size="small"
              effect="plain"
              style="margin-right: 4px"
            >
              {{ r }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="已读 / 确认不再弹" width="145">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.readCount ?? 0 }} 人 / {{ row.dismissCount ?? 0 }} 人</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 1 ? 'success' : 'info'">
              {{ row.status === 1 ? '已发布' : '已下架' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="发布时间" width="150">
          <template #default="{ row }">
            <span class="tabular-nums" style="color: #909399; font-size: 12.5px">{{ fmtTime(row.publishedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="215" fixed="right">
          <template #default="{ row }">
            <el-button size="small" plain @click="openEdit(row)">编辑</el-button>
            <el-button
              size="small"
              :type="row.status === 1 ? 'warning' : 'success'"
              plain
              @click="toggleStatus(row)"
            >
              {{ row.status === 1 ? '下架' : '发布' }}
            </el-button>
            <el-button size="small" type="danger" plain @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        v-if="total > size"
        style="margin-top: 16px; justify-content: flex-end"
        layout="total, prev, pager, next"
        :total="total"
        :page-size="size"
        :current-page="page"
        @current-change="onPage"
      />
    </el-card>

    <!-- 发布 / 编辑公告弹窗 -->
    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑公告' : '发布新公告'" width="620px">
      <el-form label-width="92px">
        <el-form-item label="公告标题" required>
          <el-input v-model="form.title" placeholder="请输入简洁明了的公告标题" maxlength="100" show-word-limit />
        </el-form-item>
        <el-form-item label="推送受众" required>
          <el-checkbox-group v-model="selectedRoles" @change="onRolesChange">
            <el-checkbox value="ALL">全平台（用户 + 商家 + 骑手）</el-checkbox>
            <el-checkbox value="USER" :disabled="selectedRoles.includes('ALL')">用户端</el-checkbox>
            <el-checkbox value="MERCHANT" :disabled="selectedRoles.includes('ALL')">商家端（登录弹窗 + 公告箱）</el-checkbox>
            <el-checkbox value="RIDER" :disabled="selectedRoles.includes('ALL')">骑手端（登录弹窗 + 公告箱）</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="重要级别">
          <el-radio-group v-model="form.level">
            <el-radio-button value="INFO">普通通知</el-radio-button>
            <el-radio-button value="IMPORTANT">重要公告</el-radio-button>
            <el-radio-button value="URGENT">紧急公告</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="是否置顶">
          <el-switch v-model="form.pinned" active-text="置顶优先展示" inactive-text="常规排序" />
        </el-form-item>
        <el-form-item label="公告正文" required>
          <el-input
            v-model="form.content"
            type="textarea"
            :rows="7"
            placeholder="请输入公告详细内容（支持换行分段，商家和骑手登录弹窗需完整浏览正文后才可勾选不再显示）"
            maxlength="3000"
            show-word-limit
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">
          {{ editingId ? '保存修改' : '立即发布' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  apiAnnouncements,
  apiCreateAnnouncement,
  apiUpdateAnnouncement,
  apiAnnouncementStatus,
  apiDeleteAnnouncement,
} from '@/api';

const records = ref<any[]>([]);
const total = ref(0);
const page = ref(1);
const size = ref(15);
const loading = ref(false);

const keyword = ref('');
const targetRole = ref<string | undefined>(undefined);
const level = ref<string | undefined>(undefined);
const status = ref<number | undefined>(undefined);

const dialogVisible = ref(false);
const editingId = ref<number | null>(null);
const submitting = ref(false);
const selectedRoles = ref<string[]>(['MERCHANT', 'RIDER']);
const form = ref({
  title: '',
  content: '',
  level: 'IMPORTANT',
  pinned: false,
});

function fmtTime(t?: string) {
  if (!t) return '—';
  return String(t).replace('T', ' ').slice(0, 16);
}

function levelMeta(lv?: string) {
  if (lv === 'URGENT') return { label: '紧急', tagType: 'danger' as const };
  if (lv === 'IMPORTANT') return { label: '重要', tagType: 'warning' as const };
  return { label: '普通', tagType: 'info' as const };
}

function roleLabels(raw?: string): string[] {
  const s = String(raw || 'ALL').toUpperCase();
  if (s === 'ALL') return ['全平台'];
  const map: Record<string, string> = { USER: '用户端', MERCHANT: '商家端', RIDER: '骑手端' };
  return s.split(',').map((k) => map[k.trim()] || k.trim()).filter(Boolean);
}

function onRolesChange(vals: any[]) {
  if (vals.includes('ALL') && vals.length > 1) {
    selectedRoles.value = ['ALL'];
  }
}

function openCreate() {
  editingId.value = null;
  form.value = { title: '', content: '', level: 'IMPORTANT', pinned: false };
  selectedRoles.value = ['MERCHANT', 'RIDER'];
  dialogVisible.value = true;
}

function openEdit(row: any) {
  editingId.value = row.id;
  form.value = {
    title: row.title || '',
    content: row.content || '',
    level: row.level || 'INFO',
    pinned: row.pinned === 1,
  };
  const roles = String(row.targetRoles || 'ALL').toUpperCase().split(',').map((s) => s.trim()).filter(Boolean);
  selectedRoles.value = roles.includes('ALL') ? ['ALL'] : roles;
  dialogVisible.value = true;
}

async function submit() {
  if (!form.value.title.trim()) return ElMessage.warning('请填写公告标题');
  if (!form.value.content.trim()) return ElMessage.warning('请填写公告正文');
  if (!selectedRoles.value.length) return ElMessage.warning('请至少选择一个推送受众');

  const payload = {
    title: form.value.title.trim(),
    content: form.value.content.trim(),
    targetRoles: selectedRoles.value.includes('ALL') ? 'ALL' : selectedRoles.value.join(','),
    level: form.value.level,
    pinned: form.value.pinned ? 1 : 0,
  };
  submitting.value = true;
  try {
    if (editingId.value) {
      await apiUpdateAnnouncement(editingId.value, payload);
      ElMessage.success('公告已更新');
    } else {
      await apiCreateAnnouncement(payload);
      ElMessage.success('新公告已发布生效');
    }
    dialogVisible.value = false;
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    submitting.value = false;
  }
}

const actingId = ref<number | null>(null);
let loadSeq = 0;

async function toggleStatus(row: any) {
  if (actingId.value !== null) return;
  actingId.value = row.id;
  const next = row.status === 1 ? 0 : 1;
  try {
    await apiAnnouncementStatus(row.id, next);
    ElMessage.success(next === 1 ? '已重新发布' : '已下架');
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    actingId.value = null;
  }
}

async function remove(row: any) {
  if (actingId.value !== null) return;
  try {
    await ElMessageBox.confirm(`确定删除公告「${row.title}」吗？删除后三端将不再展示。`, '删除确认', {
      type: 'warning',
    });
  } catch {
    return;
  }
  actingId.value = row.id;
  try {
    await apiDeleteAnnouncement(row.id);
    ElMessage.success('已删除');
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '删除失败');
  } finally {
    actingId.value = null;
  }
}

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const data: any = await apiAnnouncements({
      keyword: keyword.value.trim() || undefined,
      targetRole: targetRole.value || undefined,
      level: level.value || undefined,
      status: status.value,
      page: page.value,
      size: size.value,
    });
    if (seq !== loadSeq) return;
    records.value = data?.records || [];
    total.value = Number(data?.total || 0);
  } catch (e: any) {
    if (seq === loadSeq) ElMessage.error(e?.message || '加载公告列表失败');
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function onSearch() {
  page.value = 1;
  load();
}

function resetFilters() {
  keyword.value = '';
  targetRole.value = undefined;
  level.value = undefined;
  status.value = undefined;
  page.value = 1;
  load();
}

function onPage(p: number) {
  page.value = p;
  load();
}

onMounted(load);
</script>

<style scoped>
.top-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 14px;
}

.title {
  font-size: 15.5px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.sub {
  margin-left: 10px;
  font-size: 12.5px;
  color: var(--app-text-tertiary);
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  margin-bottom: 14px;
}
</style>
