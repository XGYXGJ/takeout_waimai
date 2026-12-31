<template>
  <div class="reviews-page">
    <!-- 星级评分分布细线柱图（系统主题暖橙，点击星级即时筛选） -->
    <NordicRatingDistribution
      title="本店星级评分分布"
      :avg-rating="avgRating"
      :total="totalReviews"
      :distribution="ratingDist"
      :good-rate="goodRate"
      :extra-metrics="unrepliedCount > 0 ? [{ label: '待回复', value: `${unrepliedCount} 条` }] : [{ label: '回复率', value: '100%' }]"
      :model-value="selectedRating"
      @update:model-value="onRatingFilter"
    />

    <el-card>
    <template #header>
      <div class="rv-head">
        <div class="rv-head-left">
          <span class="rv-title">评价管理</span>
          <el-tag size="small" type="warning" effect="plain">均分 {{ avgRating }}</el-tag>
          <el-tag size="small" type="success" effect="plain">好评率 {{ goodRate }}%</el-tag>
          <el-tag size="small" type="info" effect="plain">共 {{ totalReviews }} 条</el-tag>
          <el-tag v-if="unrepliedCount > 0" size="small" type="danger" effect="plain">待回复 {{ unrepliedCount }} 条</el-tag>
          <el-tag v-if="selectedRating != null" size="small" type="primary" closable @close="onRatingFilter(null)">
            筛选：{{ selectedRating }} 星
          </el-tag>
          <span class="rv-hint">点击任意评价行可展开完整详情卡片</span>
        </div>
        <div class="rv-head-right">
          <el-radio-group v-model="filterMode" size="small" @change="onFilterChange">
            <el-radio-button value="all">全部</el-radio-button>
            <el-radio-button value="unreplied">待回复</el-radio-button>
            <el-radio-button value="neg">差评</el-radio-button>
          </el-radio-group>
          <el-button size="small" :loading="loading" @click="load">刷新</el-button>
        </div>
      </div>
    </template>

    <el-table
      :data="reviews"
      row-key="id"
      :expand-row-keys="expandedRowKeys"
      row-class-name="rv-clickable-row"
      v-loading="loading"
      empty-text="暂无符合条件的评价"
      @row-click="onRowClick"
      @expand-change="onExpandChange"
    >
      <!-- 行内展开：评价详情卡片（用户信息 + 完整评价信息 + 晒图 + 订单跳转 + 回复） -->
      <el-table-column type="expand" width="42">
        <template #default="{ row }">
          <div class="rv-detail-card" @click.stop>
            <div class="rdc-top">
              <div class="rdc-user">
                <div class="rdc-avatar">
                  <img
                    v-if="row.userAvatar"
                    :src="resolveAssetUrl(row.userAvatar)"
                    alt="用户头像"
                    class="rdc-avatar-img"
                  />
                  <span v-else>{{ (row.userNickname || '客')[0] }}</span>
                </div>
                <div class="rdc-user-info">
                  <div class="rdc-user-row">
                    <span class="rdc-name">{{ row.userNickname || '匿名顾客' }}</span>
                    <span v-if="row.userPhone" class="rdc-phone tabular-nums">{{ row.userPhone }}</span>
                    <el-tag v-if="row.sentiment" size="small" :type="sentimentTagType(row.sentiment)" effect="plain">
                      {{ sentimentText(row.sentiment) }}
                    </el-tag>
                  </div>
                  <div class="rdc-meta-row tabular-nums">
                    <el-rate :model-value="Number(row.rating || 5)" disabled size="small" />
                    <span class="rdc-score">{{ Number(row.rating || 5).toFixed(1) }} 分</span>
                    <span class="rdc-dot">·</span>
                    <span>评价于 {{ formatDateTime(row.createdAt) }}</span>
                    <template v-if="row.orderId">
                      <span class="rdc-dot">·</span>
                      <el-button
                        size="small"
                        type="primary"
                        link
                        @click="goOrderDetail(row.orderId)"
                      >
                        关联订单 {{ row.orderNo || `#${row.orderId}` }}
                        <template v-if="row.orderPayAmount != null">（¥{{ Number(row.orderPayAmount).toFixed(2) }}）</template>
                        →
                      </el-button>
                    </template>
                  </div>
                </div>
              </div>

              <div class="rdc-actions">
                <el-button
                  v-if="!row.reply"
                  size="small"
                  type="primary"
                  :loading="replyingId === row.id"
                  @click="reply(row)"
                >
                  回复此评价
                </el-button>
                <el-tag v-else size="small" type="success" effect="plain">已回复</el-tag>
              </div>
            </div>

            <div class="rdc-body">
              <div class="rdc-section-label">评价内容</div>
              <p class="rdc-content">{{ row.content || '该用户未填写文字评价' }}</p>

              <div v-if="parseImages(row.images).length" class="rdc-gallery">
                <el-image
                  v-for="(img, idx) in parseImages(row.images)"
                  :key="idx"
                  :src="resolveAssetUrl(img)"
                  :preview-src-list="parseImages(row.images).map(resolveAssetUrl)"
                  :initial-index="idx"
                  preview-teleported
                  class="rdc-img"
                  fit="cover"
                />
              </div>

              <div v-if="row.reply" class="rdc-reply-box">
                <span class="rdc-reply-label">商家回复：</span>
                <span class="rdc-reply-text">{{ row.reply }}</span>
              </div>
            </div>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="评价人" width="148">
        <template #default="{ row }">
          <div class="rv-user-cell">
            <span class="rv-user-name">{{ row.userNickname || '匿名顾客' }}</span>
            <span v-if="row.userPhone" class="rv-user-phone tabular-nums">{{ row.userPhone }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column prop="rating" label="评分" width="82">
        <template #default="{ row }"><span class="tabular-nums rv-star">★ {{ row.rating }}</span></template>
      </el-table-column>
      <el-table-column prop="content" label="评价内容" min-width="200" show-overflow-tooltip />
      <el-table-column label="晒图" width="118">
        <template #default="{ row }">
          <div v-if="parseImages(row.images).length" class="rv-imgs" @click.stop>
            <el-image
              v-for="(img, idx) in parseImages(row.images).slice(0, 3)"
              :key="idx"
              :src="resolveAssetUrl(img)"
              :preview-src-list="parseImages(row.images).map(resolveAssetUrl)"
              :initial-index="idx"
              preview-teleported
              class="rv-thumb"
              fit="cover"
            />
          </div>
          <span v-else class="rv-muted">—</span>
        </template>
      </el-table-column>
      <el-table-column label="情感" width="82">
        <template #default="{ row }">
          <el-tag v-if="row.sentiment" size="small" :type="sentimentTagType(row.sentiment)">
            {{ sentimentText(row.sentiment) }}
          </el-tag>
          <span v-else class="rv-muted">—</span>
        </template>
      </el-table-column>
      <el-table-column prop="reply" label="商家回复" min-width="140" show-overflow-tooltip>
        <template #default="{ row }">{{ row.reply || '—' }}</template>
      </el-table-column>
      <el-table-column label="评价时间" width="148">
        <template #default="{ row }"><span class="tabular-nums rv-muted">{{ formatDateTime(row.createdAt) }}</span></template>
      </el-table-column>
      <el-table-column label="操作" width="144" fixed="right" align="right">
        <template #default="{ row }">
          <div class="rv-row-ops" @click.stop>
            <el-button size="small" link type="primary" @click="toggleExpand(row)">
              {{ isExpanded(row.id) ? '收起' : '详情' }}
            </el-button>
            <el-button
              v-if="!row.reply"
              size="small"
              type="primary"
              plain
              :loading="replyingId === row.id"
              @click="reply(row)"
            >
              回复
            </el-button>
            <el-tag v-else size="small" type="info" effect="plain">已回复</el-tag>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <div v-if="filteredTotal > size" style="display: flex; justify-content: flex-end; margin-top: 16px;">
      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="filteredTotal"
        layout="total, prev, pager, next"
        @current-change="load"
      />
    </div>
  </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { formatDateTime, resolveAssetUrl } from '@waimai/shared';
import NordicRatingDistribution from '@waimai/shared/src/components/NordicRatingDistribution.vue';
import { apiMerchantManageReviews, apiReplyReview } from '@/api';

const router = useRouter();
const reviews = ref<any[]>([]);
const loading = ref(false);
const filterMode = ref<'all' | 'unreplied' | 'neg'>('all');
const selectedRating = ref<number | null>(null);
const page = ref(1);
const size = ref(20);
const filteredTotal = ref(0);
const totalReviews = ref(0);
const avgRating = ref('5.0');
const goodRate = ref(100);
const unrepliedCount = ref(0);
const ratingDist = ref<Record<string, number>>({ '5': 0, '4': 0, '3': 0, '2': 0, '1': 0 });
const replyingId = ref<number | null>(null);
const expandedRowKeys = ref<Array<number | string>>([]);
let loadSeq = 0;

function onFilterChange() {
  page.value = 1;
  load();
}

function onRatingFilter(star: number | null) {
  selectedRating.value = star;
  page.value = 1;
  load();
}

function isExpanded(id: number | string) {
  return expandedRowKeys.value.includes(id);
}

function toggleExpand(row: any) {
  const id = row?.id;
  if (id == null) return;
  if (isExpanded(id)) {
    expandedRowKeys.value = expandedRowKeys.value.filter((k) => k !== id);
  } else {
    expandedRowKeys.value = [...expandedRowKeys.value, id];
  }
}

function onRowClick(row: any) {
  toggleExpand(row);
}

function onExpandChange(_row: any, expandedRows: any[]) {
  expandedRowKeys.value = (expandedRows || []).map((r) => r.id).filter((id) => id != null);
}

function goOrderDetail(orderId: number) {
  router.push(`/orders/${orderId}`);
}

function parseImages(raw: any): string[] {
  if (!raw) return [];
  if (Array.isArray(raw)) return raw.filter(Boolean);
  try {
    const arr = JSON.parse(String(raw));
    if (Array.isArray(arr)) return arr.filter(Boolean);
  } catch {}
  return String(raw).split(',').map((s) => s.trim()).filter(Boolean);
}

function sentimentText(s: string) {
  return ({ POS: '好评', POSITIVE: '好评', NEU: '中性', NEUTRAL: '中性', NEG: '差评', NEGATIVE: '差评' } as Record<string, string>)[String(s || '').toUpperCase()] || s;
}

function sentimentTagType(s: string): any {
  const u = String(s || '').toUpperCase();
  if (u === 'NEG' || u === 'NEGATIVE') return 'danger';
  if (u === 'POS' || u === 'POSITIVE') return 'success';
  return 'info';
}

async function reply(row: any) {
  let value = '';
  try {
    const res = await ElMessageBox.prompt('请输入回复内容，将展示在用户端商品评价区', '回复评价', {
      inputPlaceholder: '如：感谢您的好评与支持，欢迎下次光临！',
      inputValidator: (v) => (v && v.trim() ? true : '回复内容不能为空'),
    });
    value = (res.value || '').trim();
  } catch {
    return;
  }
  if (!value) return;
  replyingId.value = row.id;
  try {
    await apiReplyReview(row.id, value);
    ElMessage.success('回复成功');
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '回复失败');
  } finally {
    replyingId.value = null;
  }
}

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const data: any = await apiMerchantManageReviews({
      filter: filterMode.value,
      rating: selectedRating.value ?? undefined,
      page: page.value,
      size: size.value,
    });
    if (seq !== loadSeq) return;
    const rows = data?.records || [];
    reviews.value = rows;
    totalReviews.value = Number(data?.total ?? rows.length);
    filteredTotal.value = Number(data?.filteredTotal ?? rows.length);
    avgRating.value = totalReviews.value > 0 ? Number(data?.avgRating ?? 5).toFixed(1) : '5.0';
    goodRate.value = totalReviews.value > 0 ? Math.round(Number(data?.goodRate ?? 100)) : 100;
    unrepliedCount.value = Number(data?.unrepliedCount ?? 0);
    if (data?.ratingDist) {
      ratingDist.value = {
        '5': Number(data.ratingDist['5'] || 0),
        '4': Number(data.ratingDist['4'] || 0),
        '3': Number(data.ratingDist['3'] || 0),
        '2': Number(data.ratingDist['2'] || 0),
        '1': Number(data.ratingDist['1'] || 0),
      };
    } else if (filterMode.value === 'all' && selectedRating.value == null && rows.length) {
      const fb: Record<string, number> = { '5': 0, '4': 0, '3': 0, '2': 0, '1': 0 };
      for (const r of rows) {
        const k = String(Math.max(1, Math.min(5, Number(r?.rating || 5))));
        fb[k] = (fb[k] || 0) + 1;
      }
      ratingDist.value = fb;
    }
    // 清理当前页已不存在的展开行 key，避免翻页/筛选后残留无效展开状态
    const validIds = new Set(rows.map((r: any) => r.id));
    expandedRowKeys.value = expandedRowKeys.value.filter((id) => validIds.has(id));
  } catch (e: any) {
    if (seq === loadSeq) {
      ElMessage.error(e?.message || '加载评价失败');
    }
  } finally {
    if (seq === loadSeq) {
      loading.value = false;
    }
  }
}

onMounted(load);
</script>

<style scoped>
.reviews-page { display: flex; flex-direction: column; gap: 16px; }
.rv-head { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
.rv-head-left, .rv-head-right { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.rv-title { font-weight: 600; margin-right: 4px; }
.rv-hint { font-size: 12px; color: var(--app-text-tertiary); }
.rv-user-cell { display: flex; flex-direction: column; gap: 2px; }
.rv-user-name { font-size: 13px; font-weight: 600; color: var(--app-text-primary); }
.rv-user-phone { font-size: 11.5px; color: var(--app-text-tertiary); }
.rv-star { font-weight: 600; color: #ff9500; }
.rv-imgs { display: flex; gap: 4px; }
.rv-thumb { width: 34px; height: 34px; border-radius: 6px; }
.rv-muted { color: var(--app-text-tertiary); font-size: 12px; }
.rv-row-ops { display: inline-flex; align-items: center; gap: 6px; }
.rv-detail-card {
  margin: 6px 14px 10px 44px; padding: 16px 18px; border-radius: 12px; background: var(--app-bg-subtle);
  border: 1px solid var(--app-separator); display: flex; flex-direction: column; gap: 12px;
}
.rdc-top {
  display: flex; align-items: flex-start; justify-content: space-between; gap: 14px; flex-wrap: wrap; padding-bottom: 12px;
  border-bottom: 1px solid var(--app-separator);
}
.rdc-user { display: flex; align-items: center; gap: 12px; min-width: 0; }
.rdc-avatar {
  width: 42px; height: 42px; border-radius: 50%; overflow: hidden; background: var(--app-accent-soft);
  color: var(--app-accent); font-size: 15px; font-weight: 700; display: grid; place-items: center; flex-shrink: 0;
  border: 1px solid var(--app-separator);
}
.rdc-avatar-img { width: 100%; height: 100%; object-fit: cover; }
.rdc-user-info { display: flex; flex-direction: column; gap: 4px; min-width: 0; }
.rdc-user-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.rdc-name { font-size: 14px; font-weight: 700; color: var(--app-text-primary); }
.rdc-phone { font-size: 12.5px; color: var(--app-text-secondary); }
.rdc-meta-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; font-size: 12px; color: var(--app-text-tertiary); }
.rdc-score { font-weight: 700; color: #ff9500; }
.rdc-dot { opacity: 0.6; }
.rdc-actions { flex-shrink: 0; }
.rdc-body { display: flex; flex-direction: column; gap: 10px; }
.rdc-section-label { font-size: 12px; font-weight: 600; color: var(--app-text-tertiary); }
.rdc-content { margin: 0; font-size: 13.5px; line-height: 1.65; color: var(--app-text-primary); white-space: pre-wrap; word-break: break-word; }
.rdc-gallery { display: flex; flex-wrap: wrap; gap: 8px; }
.rdc-img { width: 78px; height: 78px; border-radius: 8px; border: 1px solid var(--app-separator); }
.rdc-reply-box {
  padding: 10px 12px; border-radius: 10px; background: var(--app-bg-surface); border: 1px solid var(--app-separator);
  font-size: 13px; line-height: 1.55; color: var(--app-text-secondary);
}
.rdc-reply-label { font-weight: 600; color: var(--app-accent); }
</style>

<style>
.el-table .rv-clickable-row { cursor: pointer; }
</style>
