<template>
  <div class="hall-page">
    <el-card>
      <div class="hall-header">
        <span class="hall-title">
          竞价大厅
          <el-tag size="small" style="margin-left: 8px">{{ weekKey }}</el-tag>
        </span>
        <span class="hall-sub">
          每周 {{ slots }} 个首页「本周星选」展示位 · 价高者得 · 同价先到先得 · 出价即时生效
        </span>
      </div>

      <!-- 我的出价 -->
      <el-card shadow="never" style="margin-bottom: 16px">
        <el-row :gutter="16" align="middle">
          <el-col :span="8">
            <div class="meta-label">我的本周出价</div>
            <div class="bid-figure tabular-nums">
              {{ myAmount != null ? '¥' + myAmount : '未出价' }}
            </div>
          </el-col>
          <el-col :span="6">
            <div class="meta-label">当前排名</div>
            <div style="margin-top: 6px">
              <el-tag v-if="myRank" :type="onSlot ? 'success' : 'info'" size="large">
                第 {{ myRank }} 名 {{ onSlot ? '· 已上榜' : '· 未上榜' }}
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
            <div class="meta-hint">
              允许出价 ¥{{ minAmount.toFixed(2) }} ~ ¥{{ maxAmount.toFixed(2) }}/周；改价不改变「先到先得」顺序
              <span v-if="slotThreshold != null" style="color: var(--app-accent); margin-left: 6px">
                · 当前第 {{ slots }} 名门槛 ¥{{ slotThreshold }}
              </span>
            </div>
          </el-col>
        </el-row>
      </el-card>

      <!-- 竞价上榜招牌菜展示配置（最多自选 3 道，未选默认按月销量最高前 3 展示） -->
      <el-card v-if="onSlot" shadow="never" class="showcase-card" style="margin-bottom: 16px">
        <div class="showcase-head">
          <div>
            <div class="showcase-title">
              本周星选 · 招牌菜展示位
              <el-tag size="small" :type="customShowcaseIds.length ? 'primary' : 'info'" style="margin-left: 6px">
                {{ customShowcaseIds.length ? `已自选 ${customShowcaseIds.length}/3 道` : '默认按月销量最高前 3' }}
              </el-tag>
            </div>
            <div class="showcase-sub">
              用户端首页「本周星选」将展示您的店铺照片及以下最多 3 道招牌菜；未选满时自动以月销最高菜品补足。
            </div>
          </div>
          <div class="showcase-actions">
            <el-button size="small" plain :disabled="!selectedIds.length || savingShowcase" @click="resetDefaultShowcase">
              恢复默认（销量最高）
            </el-button>
            <el-button size="small" type="primary" :loading="savingShowcase" @click="saveShowcase">
              保存展示招牌菜
            </el-button>
          </div>
        </div>

        <div v-if="!availableDishes.length" class="showcase-empty">
          当前暂无在售菜品，请先到「菜品管理」上架菜品
        </div>
        <div v-else class="dish-picker-grid">
          <div
            v-for="d in availableDishes"
            :key="d.id"
            class="dish-pick-card"
            :class="{ selected: isSelected(d.id), disabled: !isSelected(d.id) && selectedIds.length >= 3 }"
            @click="toggleDish(d.id)"
          >
            <div class="dish-pick-thumb" :style="dishThumbStyle(d.image)">
              <span v-if="!d.image" class="dish-pick-letter">{{ (d.name || '菜')[0] }}</span>
              <span v-if="isSelected(d.id)" class="dish-pick-order">{{ selectedIds.indexOf(d.id) + 1 }}</span>
            </div>
            <div class="dish-pick-meta">
              <div class="dish-pick-name" :title="d.name">{{ d.name }}</div>
              <div class="dish-pick-sub tabular-nums">
                <span class="dish-pick-price">¥{{ Number(d.price || 0).toFixed(2) }}</span>
                <span>月售 {{ d.monthlySales || 0 }}</span>
              </div>
            </div>
          </div>
        </div>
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
import { apiBidHall, apiBidHallOffer, apiBidHallShowcase } from '@/api';

const weekKey = ref('');
const slots = ref(3);
const minAmount = ref(50);
const maxAmount = ref(9999);
const board = ref<any[]>([]);
const loading = ref(false);
const myAmount = ref<number | null>(null);
const myRank = ref<number | null>(null);
const onSlot = ref(false);
const offerAmount = ref<number | null>(null);
const submitting = ref(false);

const customShowcaseIds = ref<number[]>([]);
const selectedIds = ref<number[]>([]);
const availableDishes = ref<any[]>([]);
const savingShowcase = ref(false);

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

function dishThumbStyle(img?: string) {
  if (img) {
    return { backgroundImage: `url(${img})`, backgroundSize: 'cover', backgroundPosition: 'center' };
  }
  return { background: 'var(--app-bg-subtle)' };
}

function isSelected(id: number) {
  return selectedIds.value.includes(id);
}

function toggleDish(id: number) {
  const idx = selectedIds.value.indexOf(id);
  if (idx >= 0) {
    selectedIds.value = selectedIds.value.filter((x) => x !== id);
    return;
  }
  if (selectedIds.value.length >= 3) {
    ElMessage.warning('最多只能选择 3 道招牌菜展示');
    return;
  }
  selectedIds.value = [...selectedIds.value, id];
}

async function saveShowcase() {
  savingShowcase.value = true;
  try {
    await apiBidHallShowcase(selectedIds.value);
    ElMessage.success(selectedIds.value.length ? '展示招牌菜已保存并立即生效' : '已恢复默认按月销量最高前 3 展示');
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '保存失败');
  } finally {
    savingShowcase.value = false;
  }
}

async function resetDefaultShowcase() {
  selectedIds.value = [];
  await saveShowcase();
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
    onSlot.value = !!data.onSlot;
    customShowcaseIds.value = Array.isArray(data.myShowcaseDishIds) ? data.myShowcaseDishIds.map(Number) : [];
    selectedIds.value = [...customShowcaseIds.value];
    availableDishes.value = Array.isArray(data.myAvailableDishes) ? data.myAvailableDishes : [];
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

<style scoped>
.hall-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
  flex-wrap: wrap;
  gap: 8px;
}

.hall-title {
  font-weight: 700;
  font-size: 16px;
  color: var(--app-text-primary);
}

.hall-sub,
.meta-label,
.meta-hint {
  color: var(--app-text-secondary);
  font-size: 12.5px;
}

.meta-hint {
  margin-top: 6px;
  font-size: 12px;
}

.bid-figure {
  font-size: 28px;
  font-weight: 700;
  color: var(--app-accent);
  margin-top: 4px;
}

.showcase-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.showcase-title {
  font-size: 14.5px;
  font-weight: 700;
  color: var(--app-text-primary);
  display: flex;
  align-items: center;
}

.showcase-sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--app-text-secondary);
}

.showcase-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.showcase-empty {
  padding: 20px 0;
  text-align: center;
  color: var(--app-text-tertiary);
  font-size: 13px;
}

.dish-picker-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 10px;
}

.dish-pick-card {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 10px;
  border-radius: 14px;
  border: 1.5px solid var(--app-separator);
  background: var(--app-bg-surface);
  cursor: pointer;
  transition: border-color 0.18s ease, background-color 0.18s ease, transform 0.14s ease;
}

.dish-pick-card:hover {
  border-color: var(--app-accent);
}

.dish-pick-card.selected {
  border-color: var(--app-accent);
  background: var(--app-accent-soft);
}

.dish-pick-card.disabled {
  opacity: 0.52;
}

.dish-pick-thumb {
  position: relative;
  width: 48px;
  height: 48px;
  border-radius: 10px;
  flex-shrink: 0;
  display: grid;
  place-items: center;
  overflow: hidden;
}

.dish-pick-letter {
  font-size: 16px;
  font-weight: 700;
  color: var(--app-text-tertiary);
}

.dish-pick-order {
  position: absolute;
  top: 3px;
  left: 3px;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: var(--app-accent);
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  display: grid;
  place-items: center;
  box-shadow: 0 2px 6px rgba(0, 0, 0, 0.22);
}

.dish-pick-meta {
  flex: 1;
  min-width: 0;
}

.dish-pick-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dish-pick-sub {
  margin-top: 4px;
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11.5px;
  color: var(--app-text-secondary);
}

.dish-pick-price {
  font-weight: 700;
  color: var(--app-accent);
}
</style>

<style>
.el-table .hall-row-self {
  --el-table-tr-bg-color: var(--app-accent-soft);
}
</style>
