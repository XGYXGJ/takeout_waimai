<template>
  <div class="hall-page">
    <!-- 1. 本周当选（同城生效中） -->
    <el-card style="margin-bottom: 16px">
      <div class="hall-header">
        <div class="hall-title-row">
          <span class="hall-title">本周当选</span>
          <el-tag type="warning" effect="plain" size="small">{{ city || '当前城市' }}</el-tag>
          <el-tag size="small">{{ currentWeekKey || '本周' }}</el-tag>
          <el-tag v-if="isCurrentWinner" type="success" size="small">本店本周已当选 · 第 {{ myCurrentRank }} 名</el-tag>
        </div>
        <span class="hall-sub">
          按城市独立评选前 {{ slots }} 名 · 同城用户进入即展示本周星选餐厅
        </span>
      </div>

      <div v-if="currentWinners.length" class="winner-grid">
        <div
          v-for="w in currentWinners"
          :key="w.merchantId"
          class="winner-tile"
          :class="{
            'winner-tile--self': w.isSelf,
            'winner-tile--expanded': expandedReviewMerchant?.merchantId === w.merchantId,
          }"
        >
          <div class="winner-avatar">
            <img v-if="w.logo" :src="resolveAssetUrl(w.logo)" :alt="w.shopName || '店铺'" class="thumb-cover-img" loading="lazy" />
            <span v-else class="winner-letter">{{ (w.shopName || '店')[0] }}</span>
          </div>
          <div class="winner-meta">
            <div class="winner-name">
              <span>{{ w.shopName }}</span>
              <el-tag v-if="w.isSelf" size="small" type="success" style="margin-left: 6px">本店</el-tag>
            </div>
            <div class="winner-sub tabular-nums">
              <button
                type="button"
                class="review-trigger-pill"
                :class="{ active: expandedReviewMerchant?.merchantId === w.merchantId }"
                @click="toggleReviewPanel(w)"
              >
                ★ {{ Number(w.rating || 4.6).toFixed(1) }} 评价
                <span class="review-trigger-caret">{{ expandedReviewMerchant?.merchantId === w.merchantId ? '▴' : '▾' }}</span>
              </button>
              <span>· 月售 {{ w.monthlySales || 0 }}</span>
              <template v-if="w.amount != null"> · 当选价 ¥{{ Number(w.amount).toFixed(2) }}</template>
            </div>
          </div>
          <span class="winner-rank-txt">第 {{ w.rankNo }} 名</span>
        </div>
      </div>
      <el-empty v-else :description="`${city || '当前城市'}本周暂无当选星选餐厅`" :image-size="60" />

      <!-- 点击评价后在页面内展开的「评价详情卡片」 -->
      <transition name="review-expand">
        <section v-if="expandedReviewMerchant" ref="reviewPanelRef" class="review-detail-card" v-loading="loadingReviews">
          <div class="rdc-head">
            <div class="rdc-shop">
              <div class="rdc-avatar">
                <img
                  v-if="expandedReviewMerchant.logo"
                  :src="resolveAssetUrl(expandedReviewMerchant.logo)"
                  :alt="expandedReviewMerchant.shopName"
                  class="thumb-cover-img"
                />
                <span v-else class="winner-letter">{{ (expandedReviewMerchant.shopName || '店')[0] }}</span>
              </div>
              <div>
                <div class="rdc-title-row">
                  <span class="rdc-title">{{ expandedReviewMerchant.shopName }} · 顾客评价详情</span>
                  <el-tag v-if="expandedReviewMerchant.isSelf" size="small" type="success">本店</el-tag>
                </div>
                <div class="rdc-stats tabular-nums">
                  <span class="rdc-score">★ {{ Number(reviewSummary.avgRating || expandedReviewMerchant.rating || 0).toFixed(1) }} 分</span>
                  <span>共 {{ reviewSummary.total ?? 0 }} 条评价</span>
                  <span>好评率 {{ Number(reviewSummary.goodRate || 0).toFixed(1) }}%</span>
                </div>
              </div>
            </div>
            <div class="rdc-controls">
              <el-radio-group v-model="reviewFilter" size="small">
                <el-radio-button value="ALL">全部 ({{ reviewRecords.length }})</el-radio-button>
                <el-radio-button value="GOOD">好评</el-radio-button>
                <el-radio-button value="BAD">差评</el-radio-button>
              </el-radio-group>
              <el-button size="small" plain @click="closeReviewPanel">收起</el-button>
            </div>
          </div>

          <div v-if="filteredReviews.length" class="rdc-list">
            <article v-for="rv in filteredReviews" :key="rv.id" class="rdc-item">
              <div class="rdc-item-head">
                <div class="rdc-user">
                  <div class="rdc-user-avatar">
                    <img v-if="rv.userAvatar" :src="resolveAssetUrl(rv.userAvatar)" alt="用户" class="thumb-cover-img" />
                    <span v-else>{{ (rv.userNickname || '客')[0] }}</span>
                  </div>
                  <div class="rdc-user-meta">
                    <div class="rdc-user-name-row">
                      <span class="rdc-user-name">{{ rv.userNickname || '匿名顾客' }}</span>
                      <span v-if="rv.userPhone" class="rdc-user-phone tabular-nums">{{ rv.userPhone }}</span>
                    </div>
                    <div class="rdc-rate-row">
                      <el-rate :model-value="Number(rv.rating || 5)" disabled size="small" />
                      <el-tag v-if="sentimentMeta(rv.sentiment)" size="small" :type="sentimentMeta(rv.sentiment)!.type" effect="plain">
                        {{ sentimentMeta(rv.sentiment)!.label }}
                      </el-tag>
                    </div>
                  </div>
                </div>
                <span class="rdc-time tabular-nums">{{ fmtTime(rv.createdAt) }}</span>
              </div>

              <p class="rdc-content">{{ rv.content || '该用户未填写文字评价' }}</p>

              <div v-if="parseReviewImages(rv.images).length" class="rdc-imgs">
                <el-image
                  v-for="(img, idx) in parseReviewImages(rv.images)"
                  :key="idx"
                  :src="resolveAssetUrl(img)"
                  :preview-src-list="parseReviewImages(rv.images).map(resolveAssetUrl)"
                  :initial-index="idx"
                  fit="cover"
                  class="rdc-img"
                />
              </div>

              <div v-if="rv.reply" class="rdc-reply">
                <span class="rdc-reply-label">商家回复：</span>
                <span>{{ rv.reply }}</span>
              </div>
            </article>
          </div>
          <el-empty v-else-if="!loadingReviews" description="该筛选条件下暂无顾客评价" :image-size="56" />
        </section>
      </transition>

      <!-- 本店星选渠道转化数据 -->
      <div class="star-stats-box">
        <div class="star-stats-head">
          <span class="star-stats-title">本店星选渠道转化数据</span>
          <el-radio-group v-model="statsDays" size="small" @change="loadAnalytics">
            <el-radio-button :value="7">近 7 天</el-radio-button>
            <el-radio-button :value="14">近 14 天</el-radio-button>
            <el-radio-button :value="30">近 30 天</el-radio-button>
          </el-radio-group>
        </div>
        <div class="kpi-grid" v-loading="loadingAnalytics">
          <div class="kpi-tile">
            <span class="kpi-label">星选曝光人数</span>
            <strong class="kpi-val tabular-nums">{{ starSummary.impressionUv ?? 0 }}</strong>
          </div>
          <div class="kpi-tile">
            <span class="kpi-label">星选点击进入人数</span>
            <strong class="kpi-val kpi-val--accent tabular-nums">{{ starSummary.enterUv ?? 0 }}</strong>
            <span class="kpi-sub tabular-nums">点击率 {{ starSummary.ctr ?? 0 }}%</span>
          </div>
          <div class="kpi-tile">
            <span class="kpi-label">星选加购人数</span>
            <strong class="kpi-val tabular-nums">{{ starSummary.cartAddUv ?? 0 }}</strong>
          </div>
          <div class="kpi-tile">
            <span class="kpi-label">星选成交单数</span>
            <strong class="kpi-val tabular-nums">{{ starSummary.orderCount ?? 0 }}</strong>
            <span class="kpi-sub tabular-nums">成交人数 {{ starSummary.orderUv ?? 0 }}</span>
          </div>
          <div class="kpi-tile">
            <span class="kpi-label">进店下单转化率</span>
            <strong class="kpi-val kpi-val--green tabular-nums">{{ starSummary.enterToOrderRate ?? 0 }}%</strong>
            <span class="kpi-sub tabular-nums">成交额 ¥{{ Number(starSummary.gmv || 0).toFixed(2) }}</span>
          </div>
        </div>
      </div>
    </el-card>

    <!-- 2. 本周当选 / 下周入围招牌菜展示配置 -->
    <el-card v-if="onSlot" style="margin-bottom: 16px">
      <div class="showcase-head">
        <div>
          <div class="showcase-title">
            星选招牌菜展示配置
            <el-tag size="small" :type="customShowcaseIds.length ? 'primary' : 'info'" style="margin-left: 6px">
              {{ customShowcaseIds.length ? `已自选 ${customShowcaseIds.length}/3 道` : '默认按月销量最高前 3' }}
            </el-tag>
          </div>
          <div class="showcase-sub">
            用户端「本周星选」首页与星选专场将展示本店照片及以下最多 3 道招牌菜；未选满时默认按月销量最高补足。
          </div>
        </div>
        <div class="showcase-actions">
          <el-button size="small" plain :disabled="!selectedIds.length || savingShowcase" @click="resetDefaultShowcase">
            恢复默认（销量最高）
          </el-button>
          <el-button size="small" type="primary" :loading="savingShowcase" @click="saveShowcase">
            保存招牌菜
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
          <div class="dish-pick-thumb">
            <img v-if="d.image" :src="resolveAssetUrl(d.image)" :alt="d.name || '菜品'" class="thumb-cover-img" loading="lazy" />
            <span v-else class="dish-pick-letter">{{ (d.name || '菜')[0] }}</span>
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

    <!-- 3. 下周公开竞选（实时展示同城商家出价与排名） -->
    <el-card>
      <div class="hall-header">
        <div class="hall-title-row">
          <span class="hall-title">下周竞选（公开实时竞价）</span>
          <el-tag type="primary" size="small">{{ nextWeekKey || '下周' }}</el-tag>
          <el-tag type="warning" effect="plain" size="small">{{ city || '本城' }}赛道</el-tag>
        </div>
        <span class="hall-sub">
          出价仅竞选下周展示位 · 公开实时公示同城各商家出价与排名 · 下周一凌晨自动结算公布
        </span>
      </div>

      <el-card shadow="never" style="margin-bottom: 16px">
        <el-row :gutter="16" align="middle">
          <el-col :span="8">
            <div class="meta-label">我的下周出价</div>
            <div class="bid-figure tabular-nums">
              {{ myNextAmount != null ? '¥' + myNextAmount : '未出价' }}
            </div>
          </el-col>
          <el-col :span="6">
            <div class="meta-label">下周本城实时排名</div>
            <div style="margin-top: 6px">
              <el-tag v-if="myNextRank" :type="myNextOnSlot ? 'success' : 'info'" size="large">
                第 {{ myNextRank }} 名 {{ myNextOnSlot ? '· 暂入围前 ' + slots : '· 暂未入围' }}
              </el-tag>
              <el-tag v-else type="info" size="large">尚未参与</el-tag>
            </div>
          </el-col>
          <el-col :span="10">
            <div style="display: flex; gap: 8px; align-items: center">
              <el-input-number v-model="offerAmount" :min="minAmount" :max="maxAmount" :precision="2" :step="10" style="flex: 1" />
              <el-button type="primary" :loading="submitting" @click="submitOffer">
                {{ myNextAmount != null ? '修改下周出价' : '出价竞选下周' }}
              </el-button>
            </div>
            <div class="meta-hint">
              允许出价 ¥{{ minAmount.toFixed(2) }} ~ ¥{{ maxAmount.toFixed(2) }}/周；改价不改变「同价先到先得」顺序
            </div>
          </el-col>
        </el-row>
      </el-card>

      <!-- 下周同城实时排名榜（公开展示同城参选商家出价） -->
      <el-table
        :data="nextBoard"
        v-loading="loading"
        :row-class-name="rowClass"
        empty-text="本城下周暂无商户参与竞选，抢占先机正当时"
      >
        <el-table-column prop="rank" label="实时排名" width="100">
          <template #default="{ row }">
            <span class="tabular-nums" style="font-weight: 700">第 {{ row.rank }} 名</span>
          </template>
        </el-table-column>
        <el-table-column label="参选商家" min-width="200">
          <template #default="{ row }">
            {{ row.shopName }}
            <el-tag v-if="row.isSelf" size="small" type="warning" style="margin-left: 6px">我的</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="当前出价" width="150">
          <template #default="{ row }">
            <span
              v-if="row.amount != null"
              class="tabular-nums"
              :style="{
                fontWeight: 700,
                color: row.isSelf ? 'var(--app-accent)' : 'var(--app-text-primary)',
              }"
            >
              ¥{{ Number(row.amount).toFixed(2) }}
            </span>
            <span v-else class="sealed-mask">—</span>
          </template>
        </el-table-column>
        <el-table-column label="首次出价时间" width="170">
          <template #default="{ row }">{{ fmtTime(row.offerTime) }}</template>
        </el-table-column>
        <el-table-column label="预计席位" width="110">
          <template #default="{ row }">
            <el-tag v-if="row.onSlot" type="success" size="small">预计入围</el-tag>
            <el-tag v-else type="info" size="small">暂未入围</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="口碑评价" width="108" align="right">
          <template #default="{ row }">
            <el-button
              size="small"
              type="primary"
              link
              @click="toggleReviewPanel(row, true)"
            >
              {{ expandedReviewMerchant?.merchantId === row.merchantId ? '收起评价' : '查看评价' }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, onMounted } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { resolveAssetUrl } from '@waimai/shared';
import {
  apiBidHall,
  apiBidHallOffer,
  apiBidHallShowcase,
  apiBidHallAnalytics,
  apiMerchantReviews,
} from '@/api';

const city = ref('');
const currentWeekKey = ref('');
const nextWeekKey = ref('');
const slots = ref(3);
const minAmount = ref(50);
const maxAmount = ref(9999);

const currentWinners = ref<any[]>([]);
const isCurrentWinner = ref(false);
const myCurrentRank = ref<number | null>(null);

const nextBoard = ref<any[]>([]);
const loading = ref(false);
const myNextAmount = ref<number | null>(null);
const myNextRank = ref<number | null>(null);
const myNextOnSlot = ref(false);
const onSlot = ref(false);
const offerAmount = ref<number | null>(null);
const submitting = ref(false);

const customShowcaseIds = ref<number[]>([]);
const selectedIds = ref<number[]>([]);
const availableDishes = ref<any[]>([]);
const savingShowcase = ref(false);

const statsDays = ref(7);
const loadingAnalytics = ref(false);
const starSummary = ref<any>({});

/* ---------- 点击评价展开的「评价详情卡片」 ---------- */
const expandedReviewMerchant = ref<any>(null);
const reviewPanelRef = ref<HTMLElement | null>(null);
const loadingReviews = ref(false);
const reviewSummary = ref<{ avgRating: number; total: number; goodRate: number }>({
  avgRating: 0,
  total: 0,
  goodRate: 0,
});
const reviewRecords = ref<any[]>([]);
const reviewFilter = ref<'ALL' | 'GOOD' | 'BAD'>('ALL');
let reviewReqSeq = 0;

const filteredReviews = computed(() => {
  if (reviewFilter.value === 'GOOD') {
    return reviewRecords.value.filter((r) => Number(r.rating || 0) >= 4);
  }
  if (reviewFilter.value === 'BAD') {
    return reviewRecords.value.filter((r) => Number(r.rating || 0) <= 2);
  }
  return reviewRecords.value;
});

function sentimentMeta(raw?: string): { label: string; type: any } | null {
  const s = String(raw || '').trim().toUpperCase();
  if (s === 'POS' || s === 'POSITIVE') return { label: '好评', type: 'success' };
  if (s === 'NEG' || s === 'NEGATIVE') return { label: '差评', type: 'danger' };
  if (s === 'NEU' || s === 'NEUTRAL') return { label: '中性', type: 'info' };
  return null;
}

function parseReviewImages(raw?: string | string[]): string[] {
  if (!raw) return [];
  if (Array.isArray(raw)) return raw.filter(Boolean);
  const str = String(raw).trim();
  if (!str) return [];
  try {
    const parsed = JSON.parse(str);
    if (Array.isArray(parsed)) return parsed.filter(Boolean);
  } catch {}
  return str.split(',').map((s) => s.trim()).filter(Boolean);
}

function closeReviewPanel() {
  expandedReviewMerchant.value = null;
}

async function toggleReviewPanel(target: any, scrollIntoView = false) {
  const mid = Number(target?.merchantId || 0);
  if (!mid) return;
  if (expandedReviewMerchant.value?.merchantId === mid) {
    expandedReviewMerchant.value = null;
    return;
  }
  expandedReviewMerchant.value = {
    merchantId: mid,
    shopName: target.shopName || `商家 #${mid}`,
    logo: target.logo || null,
    rating: target.rating,
    isSelf: !!target.isSelf,
  };
  reviewFilter.value = 'ALL';
  reviewRecords.value = [];
  reviewSummary.value = { avgRating: Number(target.rating || 0), total: 0, goodRate: 0 };

  if (scrollIntoView) {
    await nextTick();
    reviewPanelRef.value?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  }

  const seq = ++reviewReqSeq;
  loadingReviews.value = true;
  try {
    const res: any = await apiMerchantReviews(mid);
    if (seq !== reviewReqSeq) return;
    reviewSummary.value = {
      avgRating: Number(res?.avgRating ?? target.rating ?? 0),
      total: Number(res?.total ?? 0),
      goodRate: Number(res?.goodRate ?? 0),
    };
    reviewRecords.value = Array.isArray(res?.records) ? res.records : [];
  } catch (e: any) {
    if (seq === reviewReqSeq) ElMessage.error(e?.message || '加载评价详情失败');
  } finally {
    if (seq === reviewReqSeq) loadingReviews.value = false;
  }
}

function fmtTime(v: string) {
  return (v || '').replace('T', ' ').slice(0, 16);
}

function rowClass({ row }: { row: any }) {
  return row.isSelf ? 'hall-row-self' : '';
}

function dishThumbStyle(img?: string) {
  const url = resolveAssetUrl(img);
  if (url) {
    const safe = url.replace(/["\\]/g, '\\$&');
    return { backgroundImage: `url("${safe}")`, backgroundSize: 'cover', backgroundPosition: 'center' };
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

async function loadAnalytics() {
  loadingAnalytics.value = true;
  try {
    const res: any = await apiBidHallAnalytics(statsDays.value);
    starSummary.value = res?.summary || {};
  } catch {
    starSummary.value = {};
  } finally {
    loadingAnalytics.value = false;
  }
}

async function load() {
  loading.value = true;
  try {
    const data: any = await apiBidHall();
    city.value = data.city || '';
    currentWeekKey.value = data.currentWeekKey || '';
    nextWeekKey.value = data.nextWeekKey || '';
    if (data.slots != null) slots.value = Number(data.slots) || 3;
    if (data.minAmount != null) minAmount.value = Number(data.minAmount) || 50;
    if (data.maxAmount != null) maxAmount.value = Number(data.maxAmount) || 9999;

    currentWinners.value = Array.isArray(data.currentWinners) ? data.currentWinners : [];
    isCurrentWinner.value = !!data.isCurrentWinner;
    myCurrentRank.value = data.myCurrentRank ?? null;

    nextBoard.value = Array.isArray(data.nextBoard) ? data.nextBoard : [];
    myNextAmount.value = data.myNextAmount != null ? Number(data.myNextAmount) : null;
    myNextRank.value = data.myNextRank ?? null;
    myNextOnSlot.value = !!data.myNextOnSlot;
    onSlot.value = !!data.onSlot;

    customShowcaseIds.value = Array.isArray(data.myShowcaseDishIds) ? data.myShowcaseDishIds.map(Number) : [];
    selectedIds.value = [...customShowcaseIds.value];
    availableDishes.value = Array.isArray(data.myAvailableDishes) ? data.myAvailableDishes : [];
    if (offerAmount.value == null) {
      offerAmount.value = myNextAmount.value != null ? myNextAmount.value : minAmount.value;
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '加载本周当选信息失败');
  } finally {
    loading.value = false;
  }
}

async function submitOffer() {
  if (offerAmount.value == null || offerAmount.value <= 0) {
    ElMessage.warning('请输入大于 0 的出价金额');
    return;
  }
  const actionLabel = myNextAmount.value != null ? '修改下周出价' : '提交下周出价';
  try {
    await ElMessageBox.confirm(
      `确认以 ¥${Number(offerAmount.value).toFixed(2)}/周 ${actionLabel}，参与【${city.value}】${nextWeekKey.value} 的星选席位竞选吗？出价将公开参与同城实时排名，下周一凌晨结算公示。`,
      actionLabel,
      { type: 'warning', confirmButtonText: '确认提交', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  submitting.value = true;
  try {
    await apiBidHallOffer(offerAmount.value);
    ElMessage.success(myNextAmount.value != null ? '下周出价已更新' : '已参与下周竞选');
    await load();
  } catch (e: any) {
    ElMessage.error(e?.message || '提交失败');
  } finally {
    submitting.value = false;
  }
}

onMounted(() => {
  load();
  loadAnalytics();
});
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

.hall-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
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

.winner-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.winner-tile {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 16px;
  border: 1px solid var(--app-separator);
  background: var(--app-bg-subtle);
}

.winner-tile--self {
  border-color: var(--app-accent);
  background: var(--app-accent-soft);
}

.winner-avatar {
  width: 44px;
  height: 44px;
  border-radius: 12px;
  flex-shrink: 0;
  display: grid;
  place-items: center;
  border: 1px solid var(--app-separator);
  background: var(--app-bg-subtle);
  overflow: hidden;
}

.thumb-cover-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.winner-letter {
  font-size: 17px;
  font-weight: 700;
  color: var(--app-text-secondary);
}

.winner-meta {
  flex: 1;
  min-width: 0;
}

.winner-name {
  font-size: 14px;
  font-weight: 700;
  color: var(--app-text-primary);
  display: flex;
  align-items: center;
}

.winner-sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--app-text-secondary);
}

.winner-rank-txt {
  font-size: 12px;
  font-weight: 700;
  color: var(--app-accent);
  flex-shrink: 0;
}

.star-stats-box {
  margin-top: 12px;
  padding-top: 14px;
  border-top: 1px solid var(--app-separator);
}

.star-stats-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.star-stats-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 10px;
}

.kpi-tile {
  padding: 12px 14px;
  border-radius: 14px;
  background: var(--app-bg-subtle);
  border: 1px solid var(--app-separator);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.kpi-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.kpi-val {
  font-size: 22px;
  font-weight: 800;
  color: var(--app-text-primary);
}

.kpi-val--accent {
  color: var(--app-accent);
}

.kpi-val--green {
  color: var(--el-color-success);
}

.kpi-sub {
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

.sealed-mask {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--app-bg-subtle);
  color: var(--app-text-tertiary);
  font-size: 12px;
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
  transition: border-color 0.18s ease, background-color 0.18s ease;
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
  background: var(--app-bg-subtle);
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

/* ---------- 点击评价展开的「评价详情卡片」 ---------- */
.winner-tile--expanded {
  border-color: var(--app-accent) !important;
  box-shadow: 0 0 0 2px var(--app-accent-soft);
}

.review-trigger-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 8px;
  margin-right: 4px;
  border-radius: 999px;
  border: 1px solid rgba(255, 149, 0, 0.35);
  background: rgba(255, 149, 0, 0.12);
  color: #d97706;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.16s ease;
}

.review-trigger-pill:hover,
.review-trigger-pill.active {
  background: #ff9500;
  border-color: #ff9500;
  color: #fff;
}

.review-trigger-caret {
  font-size: 10px;
  line-height: 1;
}

.review-detail-card {
  margin-top: 14px;
  padding: 16px 18px;
  border-radius: 14px;
  background: var(--app-bg-subtle);
  border: 1px solid var(--app-separator);
}

.rdc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--app-separator);
}

.rdc-shop {
  display: flex;
  align-items: center;
  gap: 10px;
}

.rdc-avatar {
  width: 40px;
  height: 40px;
  border-radius: 10px;
  overflow: hidden;
  background: var(--app-bg-surface);
  display: grid;
  place-items: center;
  flex-shrink: 0;
  border: 1px solid var(--app-separator);
}

.rdc-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.rdc-title {
  font-size: 14.5px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.rdc-stats {
  margin-top: 3px;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 12px;
  color: var(--app-text-secondary);
}

.rdc-score {
  font-weight: 700;
  color: #ff9500;
}

.rdc-controls {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.rdc-list {
  margin-top: 12px;
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(340px, 1fr));
  gap: 12px;
  max-height: 420px;
  overflow-y: auto;
  padding-right: 2px;
}

.rdc-item {
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.rdc-item-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.rdc-user {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.rdc-user-avatar {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  overflow: hidden;
  background: var(--app-accent-soft);
  color: var(--app-accent);
  font-weight: 700;
  font-size: 13px;
  display: grid;
  place-items: center;
  flex-shrink: 0;
}

.rdc-user-meta {
  min-width: 0;
}

.rdc-user-name-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.rdc-user-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.rdc-user-phone {
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

.rdc-rate-row {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 2px;
}

.rdc-time {
  flex-shrink: 0;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

.rdc-content {
  margin: 0;
  font-size: 13px;
  line-height: 1.55;
  color: var(--app-text-primary);
  word-break: break-word;
}

.rdc-imgs {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.rdc-img {
  width: 58px;
  height: 58px;
  border-radius: 8px;
  border: 1px solid var(--app-separator);
}

.rdc-reply {
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--app-bg-subtle);
  font-size: 12px;
  line-height: 1.45;
  color: var(--app-text-secondary);
}

.rdc-reply-label {
  font-weight: 600;
  color: var(--app-accent);
}

.review-expand-enter-active,
.review-expand-leave-active {
  transition: opacity 0.2s ease, transform 0.2s ease;
}

.review-expand-enter-from,
.review-expand-leave-to {
  opacity: 0;
  transform: translateY(-6px);
}
</style>

<style>
.el-table .hall-row-self {
  --el-table-tr-bg-color: var(--app-accent-soft);
}
</style>
