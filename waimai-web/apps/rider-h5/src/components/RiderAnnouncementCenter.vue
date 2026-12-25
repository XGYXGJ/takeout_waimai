<template>
  <!-- 骑手端登录必读公告弹窗：看完后才可勾选「不再显示」 -->
  <van-popup
    v-model:show="popupVisible"
    round
    :close-on-click-overlay="false"
    :style="{ width: '88%', maxWidth: '420px', overflow: 'hidden' }"
  >
    <div v-if="currentPopup" class="rann-popup">
      <div class="rann-head">
        <div class="rann-head-top">
          <span class="rann-pill">平台公告 {{ popupIndex + 1 }}/{{ popupQueue.length }}</span>
          <span class="rann-time">{{ formatTime(currentPopup.publishedAt || currentPopup.createdAt) }}</span>
        </div>
        <div class="rann-title-row">
          <van-tag v-if="(currentPopup.pinned ?? currentPopup.isPinned) === 1" type="danger" size="small">置顶</van-tag>
          <van-tag :type="levelTagType(currentPopup.level)" size="small">{{ levelLabel(currentPopup.level) }}</van-tag>
          <h3 class="rann-title">{{ currentPopup.title }}</h3>
        </div>
      </div>

      <div ref="popupScrollRef" class="rann-body" @scroll="handlePopupScroll">
        <div class="rann-content">{{ currentPopup.content }}</div>
      </div>

      <div class="rann-read-bar" :class="{ 'rann-read-bar--done': hasReadToEnd }">
        <van-icon :name="hasReadToEnd ? 'passed' : 'info-o'" size="14" />
        <span v-if="hasReadToEnd">已完整阅读，可自由选择「不再显示」</span>
        <span v-else-if="needScroll">请下滑阅读完整内容后解锁（已阅 {{ scrollProgress }}%）</span>
        <span v-else>请仔细阅读公告，{{ readCountdown }}s 后解锁「不再显示」</span>
      </div>

      <div class="rann-check-row">
        <van-checkbox v-model="dontShowAgain" :disabled="!hasReadToEnd" icon-size="17px" checked-color="var(--rider-primary, #00b894)">
          <span class="rann-check-label">我已看完，下次登录不再显示</span>
        </van-checkbox>
        <div class="rann-check-hint">关闭后仍可在「消息 / 我的 · 平台公告箱」查看</div>
      </div>

      <div class="rann-actions">
        <van-button
          round
          block
          type="primary"
          color="var(--rider-primary, #00b894)"
          :loading="acking"
          @click="confirmCurrentPopup"
        >
          {{ popupIndex < popupQueue.length - 1 ? '我知道了，看下一条' : '我知道了' }}
        </van-button>
      </div>
    </div>
  </van-popup>

  <!-- 骑手端平台公告箱 -->
  <van-popup
    v-model:show="inboxVisible"
    position="bottom"
    round
    :style="{ height: '82%', display: 'flex', flexDirection: 'column' }"
  >
    <div class="rinbox-head">
      <div class="rinbox-title-group">
        <span class="rinbox-title">平台公告箱</span>
        <span v-if="unreadCount > 0" class="rinbox-badge">{{ unreadCount }} 条未读</span>
      </div>
      <div class="rinbox-head-actions">
        <van-button v-if="unreadCount > 0" size="mini" plain type="primary" :loading="readingAll" @click="markAllRead">
          全部已读
        </van-button>
        <van-icon name="cross" size="20" class="rinbox-close" @click="inboxVisible = false" />
      </div>
    </div>

    <div class="rinbox-tabs">
      <button type="button" class="rinbox-tab" :class="{ active: filterMode === 'ALL' }" @click="filterMode = 'ALL'">
        全部 ({{ records.length }})
      </button>
      <button type="button" class="rinbox-tab" :class="{ active: filterMode === 'UNREAD' }" @click="filterMode = 'UNREAD'">
        未读 ({{ unreadCount }})
      </button>
    </div>

    <div class="rinbox-list">
      <van-loading v-if="inboxLoading" size="24" style="padding: 36px 0; text-align: center;">加载公告中…</van-loading>
      <van-empty
        v-else-if="!filteredRecords.length"
        :description="filterMode === 'UNREAD' ? '暂无未读公告' : '暂无平台公告'"
      />
      <div
        v-for="item in filteredRecords"
        :key="item.id"
        class="rinbox-card"
        :class="{ 'rinbox-card--unread': !item.isRead }"
        @click="toggleExpand(item)"
      >
        <div class="rinbox-card-top">
          <div class="rinbox-card-tags">
            <span v-if="!item.isRead" class="rinbox-dot"></span>
            <van-tag v-if="(item.pinned ?? item.isPinned) === 1" type="danger" size="small">置顶</van-tag>
            <van-tag :type="levelTagType(item.level)" size="small">{{ levelLabel(item.level) }}</van-tag>
          </div>
          <span class="rinbox-time">{{ formatTime(item.publishedAt || item.createdAt) }}</span>
        </div>
        <div class="rinbox-card-title">{{ item.title }}</div>
        <div class="rinbox-card-body" :class="{ 'rinbox-card-body--clamped': expandedId !== item.id }">
          {{ item.content }}
        </div>
        <div class="rinbox-card-foot">
          <span>{{ item.isRead ? '已读' : '未读 · 点击展开' }}</span>
          <span class="rinbox-expand">{{ expandedId === item.id ? '收起' : '展开全文' }}</span>
        </div>
      </div>
    </div>
  </van-popup>
</template>

<script setup lang="ts">
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue';
import { showToast } from 'vant';
import { hasValidSession } from '@waimai/shared';
import {
  apiAnnouncements,
  apiPendingAnnouncements,
  apiAckAnnouncement,
  apiReadAllAnnouncements,
} from '@/api';

const emit = defineEmits<{ (e: 'unread-change', count: number): void }>();

const popupVisible = ref(false);
const popupQueue = ref<any[]>([]);
const popupIndex = ref(0);
const currentPopup = computed(() => popupQueue.value[popupIndex.value] || null);
const popupScrollRef = ref<HTMLElement | null>(null);

const hasReadToEnd = ref(false);
const needScroll = ref(false);
const scrollProgress = ref(0);
const readCountdown = ref(3);
const dontShowAgain = ref(false);
const acking = ref(false);
let countdownTimer: number | null = null;

const inboxVisible = ref(false);
const inboxLoading = ref(false);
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

function syncUnread(val: number) {
  unreadCount.value = val;
  emit('unread-change', val);
  window.dispatchEvent(new CustomEvent('waimai:rider-ann-unread', { detail: val }));
}

function clearCountdown() {
  if (countdownTimer !== null) {
    window.clearInterval(countdownTimer);
    countdownTimer = null;
  }
}

async function prepareReadCheck() {
  clearCountdown();
  hasReadToEnd.value = false;
  dontShowAgain.value = false;
  scrollProgress.value = 0;
  readCountdown.value = 3;
  needScroll.value = false;

  await nextTick();
  const el = popupScrollRef.value;
  if (!el) return;
  el.scrollTop = 0;
  const overflow = el.scrollHeight - el.clientHeight;
  if (overflow > 10) {
    needScroll.value = true;
  } else {
    needScroll.value = false;
    countdownTimer = window.setInterval(() => {
      readCountdown.value -= 1;
      if (readCountdown.value <= 0) {
        clearCountdown();
        hasReadToEnd.value = true;
      }
    }, 1000);
  }
}

function handlePopupScroll() {
  const el = popupScrollRef.value;
  if (!el) return;
  const overflow = el.scrollHeight - el.clientHeight;
  if (overflow <= 0) {
    hasReadToEnd.value = true;
    scrollProgress.value = 100;
    return;
  }
  const ratio = Math.min(100, Math.max(0, Math.round((el.scrollTop / overflow) * 100)));
  scrollProgress.value = Math.max(scrollProgress.value, ratio);
  if (el.scrollTop + el.clientHeight >= el.scrollHeight - 12) {
    hasReadToEnd.value = true;
    scrollProgress.value = 100;
    clearCountdown();
  }
}

async function confirmCurrentPopup() {
  const cur = currentPopup.value;
  if (!cur) {
    popupVisible.value = false;
    return;
  }
  acking.value = true;
  try {
    await apiAckAnnouncement(cur.id, hasReadToEnd.value && dontShowAgain.value);
  } catch {
    /* 静默 */
  } finally {
    acking.value = false;
  }
  if (popupIndex.value < popupQueue.value.length - 1) {
    popupIndex.value += 1;
    await prepareReadCheck();
  } else {
    clearCountdown();
    popupVisible.value = false;
    popupQueue.value = [];
  }
  loadInbox(true);
}

async function loadInbox(silent = false) {
  if (!hasValidSession()) {
    records.value = [];
    syncUnread(0);
    return;
  }
  if (!silent) inboxLoading.value = true;
  try {
    const res: any = await apiAnnouncements();
    records.value = Array.isArray(res?.records) ? res.records : [];
    syncUnread(Number(res?.unreadCount ?? records.value.filter((x) => !x.isRead).length));
  } catch {
    /* 静默 */
  } finally {
    if (!silent) inboxLoading.value = false;
  }
}

async function checkPendingPopup() {
  if (!hasValidSession()) return;
  try {
    const list: any = await apiPendingAnnouncements();
    if (Array.isArray(list) && list.length > 0) {
      popupQueue.value = list;
      popupIndex.value = 0;
      popupVisible.value = true;
      await prepareReadCheck();
    }
  } catch {
    /* 静默 */
  }
}

async function openInbox() {
  filterMode.value = 'ALL';
  inboxVisible.value = true;
  await loadInbox(false);
}

async function toggleExpand(item: any) {
  if (expandedId.value === item.id) {
    expandedId.value = null;
    return;
  }
  expandedId.value = item.id;
  if (!item.isRead) {
    item.isRead = true;
    syncUnread(Math.max(0, unreadCount.value - 1));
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
    syncUnread(0);
    showToast('全部公告已标为已读');
  } catch (e: any) {
    showToast(e?.message || '操作失败');
  } finally {
    readingAll.value = false;
  }
}

function onOpenEvent() {
  openInbox();
}

defineExpose({ openInbox, loadInbox, checkPendingPopup });

onMounted(() => {
  window.addEventListener('waimai:rider-open-announcements', onOpenEvent);
  loadInbox(true);
  checkPendingPopup();
});

onUnmounted(() => {
  window.removeEventListener('waimai:rider-open-announcements', onOpenEvent);
  clearCountdown();
});
</script>

<style scoped>
.rann-popup {
  display: flex;
  flex-direction: column;
  padding: 18px 16px 16px;
  gap: 12px;
  background: var(--rider-bg-card);
  color: var(--rider-text-1);
}

.rann-head-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.rann-pill {
  font-size: 11px;
  font-weight: 700;
  color: var(--rider-primary);
  background: var(--rider-primary-50);
  padding: 2px 8px;
  border-radius: 999px;
}

.rann-time {
  font-size: 11px;
  color: var(--rider-text-3);
}

.rann-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.rann-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--rider-text-1);
  line-height: 1.4;
}

.rann-body {
  max-height: 220px;
  overflow-y: auto;
  padding: 12px;
  border-radius: 10px;
  background: var(--rider-bg-fill);
  border: 1px solid var(--rider-border);
}

.rann-content {
  font-size: 13px;
  line-height: 1.75;
  color: var(--rider-text-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.rann-read-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 10px;
  border-radius: 8px;
  font-size: 12px;
  background: var(--rider-amber-50);
  color: var(--rider-amber-text);
}

.rann-read-bar--done {
  background: var(--rider-primary-50);
  color: var(--rider-primary);
}

.rann-check-row {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.rann-check-label {
  font-size: 13px;
  color: var(--rider-text-1);
}

.rann-check-hint {
  font-size: 11px;
  color: var(--rider-text-3);
  padding-left: 24px;
}

.rinbox-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 16px 10px;
  border-bottom: 1px solid var(--rider-hairline);
}

.rinbox-title-group {
  display: flex;
  align-items: center;
  gap: 8px;
}

.rinbox-title {
  font-size: 17px;
  font-weight: 700;
  color: var(--rider-text-1);
}

.rinbox-badge {
  font-size: 11px;
  font-weight: 600;
  color: var(--rider-danger);
  background: rgba(255, 59, 48, 0.14);
  padding: 2px 8px;
  border-radius: 999px;
}

.rinbox-head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.rinbox-close {
  color: var(--rider-text-3);
  cursor: pointer;
}

.rinbox-tabs {
  display: flex;
  gap: 8px;
  padding: 10px 16px;
  background: var(--rider-bg-page);
}

.rinbox-tab {
  border: 0.5px solid var(--rider-border);
  background: var(--rider-bg-card);
  color: var(--rider-text-2);
  font-size: 12px;
  font-weight: 600;
  padding: 6px 14px;
  border-radius: 999px;
  cursor: pointer;
}

.rinbox-tab.active {
  background: var(--rider-primary);
  border-color: transparent;
  color: #fff;
}

.rinbox-list {
  flex: 1;
  overflow-y: auto;
  padding: 12px 14px 24px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  background: var(--rider-bg-page);
}

.rinbox-card {
  background: var(--rider-bg-card);
  border-radius: 12px;
  padding: 12px 14px;
  border: 1px solid var(--rider-border);
}

.rinbox-card--unread {
  background: color-mix(in srgb, var(--rider-bg-card) 88%, var(--rider-primary) 12%);
  border-color: rgba(36, 180, 90, 0.35);
}

.rinbox-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}

.rinbox-card-tags {
  display: flex;
  align-items: center;
  gap: 6px;
}

.rinbox-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--rider-danger);
}

.rinbox-time {
  font-size: 11px;
  color: var(--rider-text-3);
}

.rinbox-card-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--rider-text-1);
  margin-bottom: 6px;
}

.rinbox-card-body {
  font-size: 13px;
  line-height: 1.65;
  color: var(--rider-text-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.rinbox-card-body--clamped {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.rinbox-card-foot {
  margin-top: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  color: #969799;
}

.rinbox-expand {
  color: var(--rider-primary, #00b894);
  font-weight: 600;
}
</style>
