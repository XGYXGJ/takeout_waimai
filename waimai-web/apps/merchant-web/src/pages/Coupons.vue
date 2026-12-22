<template>
  <div>
    <el-card>
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px">
        <span style="font-weight: 600">优惠券列表</span>
        <el-button type="primary" @click="openCreate">新建优惠券</el-button>
      </div>
      <el-table :data="coupons" v-loading="loading" empty-text="暂无优惠券，点击右上角新建">
        <el-table-column prop="name" label="名称" min-width="150" />
        <el-table-column label="优惠" width="120">
          <template #default="{ row }">
            <span style="font-weight:600;color:#ff6a00;">
              {{ Number(row.type) === 2 ? `${(Number(row.discountRate || 0) * 10).toFixed(1)}折` : `减¥${Number(row.discountAmount || 0).toFixed(2)}` }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="门槛" width="110">
          <template #default="{ row }">{{ Number(row.thresholdAmount || 0) > 0 ? `满¥${row.thresholdAmount}可用` : '无门槛' }}</template>
        </el-table-column>
        <el-table-column label="领取进度" width="110">
          <template #default="{ row }">
            <span class="tabular-nums">{{ row.receivedCount || 0 }} / {{ row.totalCount || '不限' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="95">
          <template #default="{ row }">
            <el-tag size="small" :type="couponState(row).type">{{ couponState(row).text }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="有效期至" width="165">
          <template #default="{ row }">{{ formatDateTime(row.endTime) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100">
          <template #default="{ row }">
            <el-button v-if="row.status === 1 && couponState(row).text !== '已过期'" size="small" type="danger" plain @click="off(row)">下架</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog v-model="showCreate" title="新建优惠券" width="520px">
      <el-form label-width="96px">
        <el-form-item label="券名称" required>
          <el-input v-model="form.name" placeholder="如：满30减5专享券 / 8.5折惊喜券" maxlength="40" />
        </el-form-item>
        <el-form-item label="类型">
          <el-radio-group v-model="form.type" @change="onTypeChange">
            <el-radio :value="1">满减券</el-radio>
            <el-radio :value="2">折扣券</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="使用门槛">
          <el-input-number v-model="form.thresholdAmount" :min="0" :precision="2" />
          <span style="margin-left:8px;font-size:12px;color:#888;">元（0 表示无门槛）</span>
        </el-form-item>
        <el-form-item v-if="form.type === 1" label="立减金额" required>
          <el-input-number v-model="form.discountAmount" :min="0.5" :precision="2" />
        </el-form-item>
        <el-form-item v-if="form.type === 2" label="折扣率" required>
          <el-input-number v-model="form.discountRate" :min="0.1" :max="0.99" :precision="2" :step="0.05" />
          <span style="margin-left:8px;font-size:12px;color:#888;">如 0.85 表示 8.5 折</span>
        </el-form-item>
        <el-form-item label="发行总量">
          <el-input-number v-model="form.totalCount" :min="1" :max="100000" />
        </el-form-item>
        <el-form-item label="每人限领">
          <el-input-number v-model="form.perUserLimit" :min="1" :max="20" />
        </el-form-item>
        <el-form-item label="有效时间" required>
          <el-date-picker
            v-model="dateRange"
            type="datetimerange"
            range-separator="至"
            start-placeholder="开始时间"
            end-placeholder="结束时间"
            value-format="YYYY-MM-DD HH:mm:ss"
            style="width:100%;"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showCreate = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="create">确认创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { formatDateTime } from '@waimai/shared';
import { apiMerchantCoupons, apiCreateCoupon, apiOffCoupon } from '@/api';

const coupons = ref<any[]>([]);
const loading = ref(false);
const showCreate = ref(false);
const creating = ref(false);
const dateRange = ref<string[]>([]);
const form = ref<any>({
  name: '',
  type: 1,
  thresholdAmount: 20,
  discountAmount: 5,
  discountRate: 0.85,
  totalCount: 100,
  perUserLimit: 1,
});

function couponState(row: any): { text: string; type: any } {
  if (row.status !== 1) return { text: '已下架', type: 'info' };
  const now = Date.now();
  if (row.endTime && new Date(String(row.endTime).replace(' ', 'T')).getTime() < now) {
    return { text: '已过期', type: 'warning' };
  }
  if (row.startTime && new Date(String(row.startTime).replace(' ', 'T')).getTime() > now) {
    return { text: '未开始', type: 'info' };
  }
  if (row.totalCount > 0 && Number(row.receivedCount || 0) >= Number(row.totalCount)) {
    return { text: '已抢完', type: 'warning' };
  }
  return { text: '进行中', type: 'success' };
}

function defaultRange(): string[] {
  const now = new Date();
  const end = new Date(now.getTime() + 30 * 86400_000);
  const fmt = (d: Date) => {
    const p = (n: number) => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:00`;
  };
  return [fmt(now), fmt(end)];
}

function onTypeChange() {
  if (form.value.type === 1) {
    form.value.discountRate = null;
    if (!form.value.discountAmount) form.value.discountAmount = 5;
  } else {
    form.value.discountAmount = null;
    if (!form.value.discountRate) form.value.discountRate = 0.85;
  }
}

function openCreate() {
  form.value = {
    name: '',
    type: 1,
    thresholdAmount: 20,
    discountAmount: 5,
    discountRate: null,
    totalCount: 100,
    perUserLimit: 1,
  };
  dateRange.value = defaultRange();
  showCreate.value = true;
}

async function create() {
  if (!form.value.name?.trim()) {
    ElMessage.warning('请输入优惠券名称');
    return;
  }
  if (form.value.type === 1) {
    if (!form.value.discountAmount || Number(form.value.discountAmount) <= 0) {
      ElMessage.warning('立减金额必须大于 0');
      return;
    }
    if (Number(form.value.thresholdAmount || 0) > 0 && Number(form.value.discountAmount) >= Number(form.value.thresholdAmount)) {
      ElMessage.warning('立减金额必须小于使用门槛');
      return;
    }
  } else {
    const r = Number(form.value.discountRate || 0);
    if (r <= 0 || r >= 1) {
      ElMessage.warning('折扣率需在 0.10 ~ 0.99 之间');
      return;
    }
  }
  if (!dateRange.value || dateRange.value.length < 2) {
    ElMessage.warning('请选择有效的起止时间');
    return;
  }
  creating.value = true;
  try {
    await apiCreateCoupon({
      name: form.value.name.trim(),
      type: form.value.type,
      thresholdAmount: Number(form.value.thresholdAmount || 0),
      discountAmount: form.value.type === 1 ? Number(form.value.discountAmount) : null,
      discountRate: form.value.type === 2 ? Number(form.value.discountRate) : null,
      totalCount: Number(form.value.totalCount || 100),
      perUserLimit: Number(form.value.perUserLimit || 1),
      startTime: dateRange.value[0],
      endTime: dateRange.value[1],
    });
    ElMessage.success('优惠券已创建并生效');
    showCreate.value = false;
    load();
  } catch (e: any) {
    ElMessage.error(e?.message || '创建失败');
  } finally {
    creating.value = false;
  }
}

let offingId: number | null = null;
async function off(row: any) {
  if (!row?.id || offingId !== null) return;
  offingId = row.id;
  try {
    try {
      await ElMessageBox.confirm(`确定要下架优惠券「${row.name}」吗？下架后顾客不可再领取。`, '确认下架', { type: 'warning' });
    } catch {
      return;
    }
    await apiOffCoupon(row.id);
    ElMessage.success('已下架');
    load();
  } catch (e: any) {
    ElMessage.error(e?.message || '下架失败');
  } finally {
    offingId = null;
  }
}

async function load() {
  loading.value = true;
  try {
    const data: any = await apiMerchantCoupons();
    coupons.value = data.records || [];
  } catch (e: any) {
    ElMessage.error(e?.message || '加载失败');
  } finally {
    loading.value = false;
  }
}

onMounted(load);
</script>
