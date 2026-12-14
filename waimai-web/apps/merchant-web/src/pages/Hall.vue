<template>
  <div>
    <el-card>
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; flex-wrap: wrap; gap: 8px">
        <span style="font-weight: 600; font-size: 16px">
          竞价大厅
          <el-tag size="small" style="margin-left: 8px">{{ weekKey }}</el-tag>
        </span>
        <span style="color: #909399; font-size: 13px">
          每周 {{ slots }} 个首页「本周星选」展示位 · 价高者得 · 同价先到先得 · 出价即时生效
        </span>
      </div>

      <!-- 我的出价 -->
      <el-card shadow="never" style="margin-bottom: 16px">
        <el-row :gutter="16" align="middle">
          <el-col :span="8">
            <div style="color: #909399; font-size: 13px">我的本周出价</div>
            <div style="font-size: 28px; font-weight: 700; color: #409eff; margin-top: 4px">
              {{ myAmount != null ? '¥' + myAmount : '未出价' }}
            </div>
          </el-col>
          <el-col :span="6">
            <div style="color: #909399; font-size: 13px">当前排名</div>
            <div style="margin-top: 6px">
              <el-tag v-if="myRank" :type="myRank <= slots ? 'success' : 'info'" size="large">
                第 {{ myRank }} 名 {{ myRank <= slots ? '· 已上榜' : '· 未上榜' }}
              </el-tag>
              <el-tag v-else type="info" size="large">尚未参与</el-tag>
            </div>
          </el-col>
          <el-col :span="10">
            <div style="display: flex; gap: 8px; align-items: center">
              <el-input-number v-model="offerAmount" :min="minAmount" :max="maxAmount" :precision="2" :step="10" style="flex: 1" />
              <el-button type="primary" :loading="submitting" @click="submitOffer">
                {{ myAmount != null ? '改价' : '出价' }}
              </el-button>
            </div>
            <div style="color: #909399; font-size: 12px; margin-top: 6px">
              允许出价 ¥{{ minAmount.toFixed(2) }} ~ ¥{{ maxAmount.toFixed(2) }}/周；改价不改变「先到先得」顺序
              <span v-if="slotThreshold != null" style="color: #ff6a00; margin-left: 6px">
                · 当前第 {{ slots }} 名门槛 ¥{{ slotThreshold }}
              </span>
            </div>
          </el-col>
        </el-row>
      </el-card>

      <!-- 实时榜单 -->
      <el-table :data="board" v-loading="loading" :row-class-name="rowClass" empty-text="本周暂无商户出价，抢占展示位正当时">
        <el-table-column prop="rank" label="排名" width="80" />
        <el-table-column label="商家" min-width="180">
          <template #default="{ row }">
            {{ row.shopName }}
            <el-tag v-if="row.isSelf" size="small" type="warning" style="margin-left: 6px">我的</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="周出价（元）" width="140">
          <template #default="{ row }">¥{{ row.amount }}</template>
        </el-table-column>
        <el-table-column label="首次出价时间" width="170">
          <template #default="{ row }">{{ fmtTime(row.offerTime) }}</template>
        </el-table-column>
        <el-table-column label="展示位" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.onSlot" type="success">本周星选</el-tag>
            <el-tag v-else type="info">未上榜</el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { apiBidHall, apiBidHallOffer } from '@/api';

const weekKey = ref('');
const slots = ref(3);
const minAmount = ref(50);
const maxAmount = ref(9999);
const board = ref<any[]>([]);
const loading = ref(false);
const myAmount = ref<number | null>(null);
const myRank = ref<number | null>(null);
const offerAmount = ref<number | null>(null);
const submitting = ref(false);

const slotThreshold = computed(() => {
  if (board.value.length < slots.value) return null;
  const edge = board.value[slots.value - 1];
  return edge?.amount != null ? Number(edge.amount).toFixed(2) : null;
});

function fmtTime(v: string) {
  return (v || '').replace('T', ' ').slice(0, 16);
}

function rowClass({ row }: { row: any }) {
  return row.isSelf ? 'hall-row-self' : '';
}

async function load() {
  loading.value = true;
  try {
    const data: any = await apiBidHall();
    weekKey.value = data.weekKey || '';
    if (data.slots != null) slots.value = Number(data.slots) || 3;
    if (data.minAmount != null) minAmount.value = Number(data.minAmount) || 50;
    if (data.maxAmount != null) maxAmount.value = Number(data.maxAmount) || 9999;
    board.value = data.board || [];
    myAmount.value = data.myAmount != null ? Number(data.myAmount) : null;
    myRank.value = data.myRank ?? null;
    if (offerAmount.value == null) {
      offerAmount.value = myAmount.value != null ? myAmount.value : minAmount.value;
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '加载竞价大厅失败');
  } finally {
    loading.value = false;
  }
}

async function submitOffer() {
  if (offerAmount.value == null || offerAmount.value <= 0) {
    ElMessage.warning('请输入大于 0 的出价金额');
    return;
  }
  const actionLabel = myAmount.value != null ? '修改本周出价' : '提交本周出价';
  try {
    await ElMessageBox.confirm(
      `确认以 ¥${Number(offerAmount.value).toFixed(2)}/周 ${actionLabel}吗？出价提交后将即时生效并按自然周结算。`,
      actionLabel,
      { type: 'warning', confirmButtonText: '确认提交', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  submitting.value = true;
  try {
    await apiBidHallOffer(offerAmount.value);
    ElMessage.success(myAmount.value != null ? '改价成功' : '出价成功');
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '提交失败');
  } finally {
    submitting.value = false;
  }
}

onMounted(load);
</script>

<style>
.el-table .hall-row-self {
  --el-table-tr-bg-color: var(--el-color-warning-light-9);
}
</style>
