<template>
  <van-popup
    v-model:show="visible"
    position="bottom"
    round
    :style="{ height: '80%', display: 'flex', flexDirection: 'column' }"
  >
    <div class="uann-head">
      <div class="uann-title-group">
        <span class="uann-title">平台公告箱</span>
        <span v-if="unreadCount > 0" class="uann-badge">{{ unreadCount }} 条未读</span>
      </div>
      <div class="uann-actions">
        <van-button v-if="unreadCount > 0" size="mini" plain type="primary" :loading="readingAll" @click="markAllRead">
          全部已读
        </van-button>
        <van-icon name="cross" size="20" class="uann-close" @click="visible = false" />
      </div>
    </div>

    <div class="uann-tabs">
      <button type="button" class="uann-tab" :class="{ active: filterMode === 'ALL' }" @click="filterMode = 'ALL'">
        全部 ({{ records.length }})
      </button>
      <button type="button" class="uann-tab" :class="{ active: filterMode === 'UNREAD' }" @click="filterMode = 'UNREAD'">
        未读 ({{ unreadCount }})
      </button>
    </div>

    <div class="uann-list">
      <van-loading v-if="loading" size="24" style="padding: 36px 0; text-align: center;">加载公告中…</van-loading>
      <van-empty
        v-else-if="!filteredRecords.length"
        :description="filterMode === 'UNREAD' ? '暂无未读公告' : '暂无平台公告'"
      />
      <div
        v-for="item in filteredRecords"
        :key="item.id"
        class="uann-card"
        :class="{ 'uann-card--unread': !item.isRead }"
        @click="toggleExpand(item)"
      >
        <div class="uann-card-top">
          <div class="uann-card-tags">
            <span v-if="!item.isRead" class="uann-dot"></span>
            <van-tag v-if="(item.pinned ?? item.isPinned) === 1" type="danger" size="small">置顶</van-tag>
            <van-tag :type="levelTagType(item.level)" size="small">{{ levelLabel(item.level) }}</van-tag>
          </div>
          <span class="uann-time">{{ formatTime(item.publishedAt || item.createdAt) }}</span>
        </div>
        <div class="uann-card-title">{{ item.title }}</div>
        <div class="uann-card-body" :class="{ 'uann-card-body--clamped': expandedId !== item.id }">
          {{ item.content }}
        </div>
        <div class="uann-card-foot">
          <span>{{ item.isRead ? '已读' : '未读 · 点击展开' }}</span>
          <span class="uann-expand">{{ expandedId === item.id ? '收起' : '展开全文' }}</span>
        </div>
      </div>
    </div>
  </van-popup>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue';
import { showToast } from 'vant';
import { apiAnnouncements, apiAckAnnouncement, apiReadAllAnnouncements } from '@/api';

const emit = defineEmits<{ (e: 'unread-change', count: number): void }>();

const visible = ref(false);
const loading = ref(false);
const readingAll = ref(false);
const filterMode = ref<'ALL' | 'UNREAD'>('ALL');
const records = ref<any[]>([]);
const unreadCount = ref(0);
const expandedId = ref<number | null>(null);

const filteredRecords = computed(() =>
  filterMode.value === 'UNREAD' ? records.value.filter((x) => !x.isRead) : records.value
);

function levelLabel(lv?: string) {
  if (lv === 'URGENT') return '紧急预警';
  if (lv === 'IMPORTANT') return '重要通知';
  return '平台通知';
}

function levelTagType(lv?: string): 'danger' | 'warning' | 'primary' {
  if (lv === 'URGENT') return 'danger';
  if (lv === 'IMPORTANT') return 'warning';
  return 'primary';
}

function formatTime(v?: string) {
  if (!v) return '';
  return String(v).replace('T', ' ').slice(0, 16);
}

async function load(silent = false) {
  if (!silent) loading.value = true;
  try {
    const res: any = await apiAnnouncements();
    records.value = Array.isArray(res?.records) ? res.records : [];
    unreadCount.value = Number(res?.unreadCount ?? records.value.filter((x) => !x.isRead).length);
    emit('unread-change', unreadCount.value);
  } catch {
    /* 静默 */
  } finally {
    if (!silent) loading.value = false;
  }
}

async function open() {
  visible.value = true;
  await load(false);
}

async function toggleExpand(item: any) {
  if (expandedId.value === item.id) {
    expandedId.value = null;
    return;
  }
  expandedId.value = item.id;
  if (!item.isRead) {
    item.isRead = true;
    unreadCount.value = Math.max(0, unreadCount.value - 1);
    emit('unread-change', unreadCount.value);
    try {
      await apiAckAnnouncement(item.id, false);
    } catch {
      /* 静默 */
    }
  }
}

async function markAllRead() {
  readingAll.value = true;
  try {
    await apiReadAllAnnouncements();
    records.value.forEach((x) => {
      x.isRead = true;
    });
    unreadCount.value = 0;
    emit('unread-change', 0);
    showToast('全部公告已标为已读');
  } catch (e: any) {
    showToast(e?.message || '操作失败');
  } finally {
    readingAll.value = false;
  }
}

defineExpose({ open, load });

onMounted(() => {
  load(true);
});
</script>

<style scoped>
.uann-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 16px 10px;
  border-bottom: 1px solid var(--wm-hairline);
}

.uann-title-group {
  display: flex;
  align-items: center;
  gap: 8px;
}

.uann-title {
  font-size: 17px;
  font-weight: 700;
  color: var(--wm-text-1);
}

.uann-badge {
  font-size: 11px;
  font-weight: 600;
  color: var(--wm-primary);
  background: var(--wm-primary-50);
  padding: 2px 8px;
  border-radius: 999px;
}

.uann-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.uann-close {
  color: var(--wm-text-3);
  cursor: pointer;
}

.uann-tabs {
  display: flex;
  gap: 8px;
  padding: 10px 16px;
  background: var(--wm-bg-page);
}

.uann-tab {
  border: 0.5px solid var(--wm-border);
  background: var(--wm-bg-card);
  color: var(--wm-text-2);
  font-size: 12px;
  font-weight: 600;
  padding: 6px 14px;
  border-radius: 999px;
  cursor: pointer;
}

.uann-tab.active {
  background: var(--wm-primary);
  border-color: transparent;
  color: #fff;
}

.uann-list {
  flex: 1;
  overflow-y: auto;
  padding: 12px 14px 24px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  background: var(--wm-bg-page);
}

.uann-card {
  background: var(--wm-bg-card);
  border-radius: 12px;
  padding: 12px 14px;
  border: 1px solid var(--wm-border);
}

.uann-card--unread {
  background: color-mix(in srgb, var(--wm-bg-card) 88%, var(--wm-amber) 12%);
  border-color: rgba(255, 149, 0, 0.35);
}

.uann-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}

.uann-card-tags {
  display: flex;
  align-items: center;
  gap: 6px;
}

.uann-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--wm-primary);
}

.uann-time {
  font-size: 11px;
  color: var(--wm-text-3);
}

.uann-card-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--wm-text-1);
  margin-bottom: 6px;
}

.uann-card-body {
  font-size: 13px;
  line-height: 1.65;
  color: var(--wm-text-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.uann-card-body--clamped {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.uann-card-foot {
  margin-top: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  color: var(--wm-text-3);
}

.uann-expand {
  color: var(--wm-primary);
  font-weight: 600;
}
</style>
