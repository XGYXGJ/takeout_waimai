<template>
  <div class="reviews-page">
    <!-- 星级评分分布细线柱图（系统主题蓝，支持点击星级联动筛选） -->
    <NordicRatingDistribution
      title="全平台星级评分分布"
      :avg-rating="avgRating"
      :total="stats.all"
      :distribution="ratingDist"
      :good-rate="goodRate"
      :extra-metrics="extraMetrics"
      :model-value="rating ?? null"
      @update:model-value="onSelectStar"
    />

    <!-- AI 情感分布概览卡 -->
    <div class="stat-row">
      <div
        v-for="card in statCards"
        :key="card.value"
        :class="['stat-card', sentiment === card.value ? 'active' : '']"
        @click="selectSentiment(card.value)"
      >
        <div class="stat-label">{{ card.label }}</div>
        <div class="stat-value tabular-nums" :style="card.color ? `color:${card.color}` : ''">{{ card.count }}</div>
        <div class="stat-hint">{{ card.hint }}</div>
      </div>
    </div>

    <el-card>
      <template #header>
        <div class="toolbar">
          <div class="toolbar-left">
            <el-input
              v-model="keyword"
              clearable
              placeholder="搜索店铺名称 / 评价内容"
              style="width: 240px"
              @keyup.enter="search"
              @clear="search"
            />
            <el-select
              v-model="sentiment"
              clearable
              placeholder="AI 情感倾向"
              style="width: 140px"
              @change="search"
            >
              <el-option label="差评 (NEG)" value="NEG" />
              <el-option label="中性 (NEU)" value="NEU" />
              <el-option label="好评 (POS)" value="POS" />
            </el-select>
            <el-select
              v-model="rating"
              clearable
              placeholder="星级筛选"
              style="width: 120px"
              @change="search"
            >
              <el-option v-for="n in [1, 2, 3, 4, 5]" :key="n" :label="`${n} 星`" :value="n" />
            </el-select>
            <el-button type="primary" @click="search">查询</el-button>
            <el-button @click="reset">重置</el-button>
          </div>
          <span class="total-hint">共 {{ total }} 条评价</span>
        </div>
      </template>

      <el-table
        v-loading="loading"
        :data="records"
        @row-click="openDetail"
        row-class-name="clickable-row"
      >
        <el-table-column prop="shopName" label="店铺" width="150" show-overflow-tooltip />
        <el-table-column prop="rating" label="评分" width="82">
          <template #default="{ row }">⭐ {{ row.rating }}</template>
        </el-table-column>
        <el-table-column prop="content" label="内容" min-width="220" show-overflow-tooltip />
        <el-table-column label="配图" width="130">
          <template #default="{ row }">
            <template v-if="row.images">
              <el-image
                v-for="url in parseImages(row.images)"
                :key="url"
                :src="url"
                style="width:40px;height:40px;margin-right:4px;border-radius:4px;cursor:pointer;"
                :preview-src-list="parseImages(row.images)"
                fit="cover"
                @click.stop
              />
            </template>
            <span v-else style="color:#ccc">无</span>
          </template>
        </el-table-column>
        <el-table-column label="AI 情感分析" width="140">
          <template #default="{ row }">
            <el-tag :type="isNeg(row.sentiment) ? 'danger' : isPos(row.sentiment) ? 'success' : 'info'">
              {{ sentimentText(row.sentiment) }}
              <span v-if="row.sentimentScore != null"> {{ Number(row.sentimentScore).toFixed(2) }}</span>
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="评价时间" width="160">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="90" fixed="right">
          <template #default="{ row }">
            <el-button size="small" type="danger" @click.stop="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="pager" v-if="total > size">
        <el-pagination
          background
          layout="prev, pager, next, total"
          :total="total"
          :page-size="size"
          v-model:current-page="page"
          @current-change="load"
        />
      </div>
    </el-card>

    <!-- 详情抽屉 -->
    <el-drawer v-model="drawerVisible" title="评价详情" size="440px">
      <template v-if="current">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="店铺">{{ current.shopName }}</el-descriptions-item>
          <el-descriptions-item label="评分">⭐ {{ current.rating }}</el-descriptions-item>
          <el-descriptions-item label="AI 情感">
            <el-tag :type="isNeg(current.sentiment) ? 'danger' : isPos(current.sentiment) ? 'success' : 'info'">
              {{ sentimentText(current.sentiment) }}（置信度 {{ current.sentimentScore ?? '—' }}）
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="内容">{{ current.content }}</el-descriptions-item>
          <el-descriptions-item label="商家回复">{{ current.reply || '—' }}</el-descriptions-item>
          <el-descriptions-item label="时间">{{ formatDateTime(current.createdAt) }}</el-descriptions-item>
        </el-descriptions>
        <div v-if="current.images" style="margin-top:16px;">
          <div style="font-weight:600;margin-bottom:8px;">配图</div>
          <el-image
            v-for="url in parseImages(current.images)"
            :key="url"
            :src="url"
            style="width:80px;height:80px;margin:4px;border-radius:6px;"
            :preview-src-list="parseImages(current.images)"
            fit="cover"
          />
        </div>
        <div style="margin-top:20px;text-align:right;">
          <el-button type="danger" @click="remove(current)">删除此评价</el-button>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { formatDateTime } from '@waimai/shared';
import NordicRatingDistribution from '@waimai/shared/src/components/NordicRatingDistribution.vue';
import { apiReviews, apiDeleteReview } from '@/api';

const loading = ref(false);
const records = ref<any[]>([]);
const total = ref(0);
const page = ref(1);
const size = ref(12);
const keyword = ref('');
const sentiment = ref('');
const rating = ref<number | undefined>(undefined);
const stats = ref({ all: 0, neg: 0, neu: 0, pos: 0, unanalyzed: 0 });
const avgRating = ref<number>(5);
const ratingDist = ref<Record<string, number>>({ '5': 0, '4': 0, '3': 0, '2': 0, '1': 0 });

const drawerVisible = ref(false);
const current = ref<any>(null);

const goodRate = computed(() => {
  const totalCnt = Number(stats.value.all || 0);
  if (totalCnt <= 0) return 100;
  const high = Number(ratingDist.value['5'] || 0) + Number(ratingDist.value['4'] || 0);
  const distSum = ['5', '4', '3', '2', '1'].reduce((s, k) => s + Number(ratingDist.value[k] || 0), 0);
  if (distSum > 0) return Math.round((high * 100) / distSum);
  return Math.round((Number(stats.value.pos || 0) * 100) / totalCnt);
});

const extraMetrics = computed(() => {
  const list = [
    { label: '好评', value: `${stats.value.pos} 条` },
    { label: '中性', value: `${stats.value.neu} 条` },
    { label: '差评', value: `${stats.value.neg} 条` },
  ];
  if (Number(stats.value.unanalyzed || 0) > 0) {
    list.push({ label: '待分析', value: `${stats.value.unanalyzed} 条` });
  }
  return list;
});

const statCards = computed(() => [
  {
    label: '全部评价',
    value: '',
    count: stats.value.all,
    hint: stats.value.unanalyzed > 0 ? `含 ${stats.value.unanalyzed} 条待补全情感` : '点击查看全量评价',
    color: '',
  },
  { label: 'AI 识别差评', value: 'NEG', count: stats.value.neg, hint: '优先治理与客诉排查', color: '#ff3b30' },
  { label: '中性评价', value: 'NEU', count: stats.value.neu, hint: '常规反馈与改进建议', color: '#ff9500' },
  { label: 'AI 识别好评', value: 'POS', count: stats.value.pos, hint: '正向口碑评价', color: '#28a745' },
]);

function isNeg(s?: string) {
  const u = String(s || '').toUpperCase();
  return u === 'NEG' || u === 'NEGATIVE';
}

function isPos(s?: string) {
  const u = String(s || '').toUpperCase();
  return u === 'POS' || u === 'POSITIVE';
}

function sentimentText(s?: string) {
  const u = String(s || '').toUpperCase();
  return ({ POS: '好评', POSITIVE: '好评', NEU: '中性', NEUTRAL: '中性', NEG: '差评', NEGATIVE: '差评' } as Record<string, string>)[u] || s || '未分析';
}

function parseImages(images: string): string[] {
  if (!images) return [];
  try {
    const parsed = JSON.parse(images);
    return Array.isArray(parsed) ? parsed.filter(Boolean) : [images];
  } catch {
    return images.split(',').map((s) => s.trim()).filter(Boolean);
  }
}

function selectSentiment(val: string) {
  sentiment.value = val;
  page.value = 1;
  load();
}

function onSelectStar(star: number | null) {
  rating.value = star ?? undefined;
  page.value = 1;
  load();
}

function search() {
  page.value = 1;
  load();
}

function reset() {
  keyword.value = '';
  sentiment.value = '';
  rating.value = undefined;
  page.value = 1;
  load();
}

function openDetail(row: any) {
  current.value = row;
  drawerVisible.value = true;
}

async function remove(row: any) {
  try {
    await ElMessageBox.confirm('确认删除该评价？', '提示', { type: 'warning' });
  } catch {
    return;
  }
  try {
    await apiDeleteReview(row.id);
    ElMessage.success('已删除');
    drawerVisible.value = false;
    load();
  } catch (e: any) {
    ElMessage.error(e?.message || '删除失败');
  }
}

let loadSeq = 0;

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const data: any = await apiReviews({
      sentiment: sentiment.value || undefined,
      keyword: keyword.value.trim() || undefined,
      rating: rating.value,
      page: page.value,
      size: size.value,
    });
    if (seq !== loadSeq) return;
    records.value = data?.records || [];
    total.value = Number(data?.total || 0);
    if (data?.stats) {
      stats.value = {
        all: Number(data.stats.all || 0),
        neg: Number(data.stats.neg || 0),
        neu: Number(data.stats.neu || 0),
        pos: Number(data.stats.pos || 0),
        unanalyzed: Number(data.stats.unanalyzed || 0),
      };
    }
    if (data?.ratingDist) {
      ratingDist.value = {
        '5': Number(data.ratingDist['5'] || 0),
        '4': Number(data.ratingDist['4'] || 0),
        '3': Number(data.ratingDist['3'] || 0),
        '2': Number(data.ratingDist['2'] || 0),
        '1': Number(data.ratingDist['1'] || 0),
      };
    } else if (!sentiment.value && !keyword.value.trim() && rating.value == null && records.value.length) {
      const fb: Record<string, number> = { '5': 0, '4': 0, '3': 0, '2': 0, '1': 0 };
      for (const r of records.value) {
        const k = String(Math.max(1, Math.min(5, Number(r?.rating || 5))));
        fb[k] = (fb[k] || 0) + 1;
      }
      ratingDist.value = fb;
    }
    if (data?.avgRating != null) {
      avgRating.value = Number(data.avgRating);
    } else if (records.value.length) {
      const sum = records.value.reduce((acc: number, r: any) => acc + Number(r?.rating || 5), 0);
      avgRating.value = Number((sum / records.value.length).toFixed(1));
    }
  } catch (e: any) {
    if (seq === loadSeq) ElMessage.error(e?.message || '评价列表加载失败');
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

onMounted(load);
</script>

<style scoped>
.reviews-page { display: flex; flex-direction: column; gap: 16px; }
.stat-row { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 14px; }
.stat-card {
  background: var(--app-bg-surface); border: 1px solid var(--app-separator); border-radius: var(--app-radius-lg);
  padding: 15px 18px; box-shadow: var(--app-shadow-card); cursor: pointer;
  transition: border-color 0.16s ease, transform 0.16s ease;
}
.stat-card:hover { transform: translateY(-1px); }
.stat-card.active { border-color: var(--app-accent); box-shadow: 0 0 0 2px var(--app-accent-soft); }
.stat-label { font-size: 13px; color: var(--app-text-secondary); }
.stat-value { margin: 6px 0 3px; font-size: 26px; font-weight: 700; color: var(--app-text-primary); }
.stat-hint { font-size: 11.5px; color: var(--app-text-tertiary); }
.toolbar { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.toolbar-left { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.total-hint { font-size: 13px; color: var(--app-text-tertiary); }
.pager { margin-top: 14px; display: flex; justify-content: flex-end; }
.tabular-nums { font-variant-numeric: tabular-nums; }
:deep(.clickable-row) { cursor: pointer; }
:deep(.clickable-row:hover td) { background: var(--app-bg-subtle) !important; }
</style>
