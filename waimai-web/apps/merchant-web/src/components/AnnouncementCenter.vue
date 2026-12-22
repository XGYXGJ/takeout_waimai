<template>
  <!-- 登录必读公告弹窗：看完后才解锁「不再显示」 -->
  <el-dialog
    v-model="popupVisible"
    :title="currentPopup ? `平台公告 (${popupIndex + 1}/${popupQueue.length})` : '平台公告'"
    width="560px"
    :close-on-click-modal="false"
    :close-on-press-escape="false"
    :show-close="false"
    align-center
    destroy-on-close
  >
    <div v-if="currentPopup" class="ann-popup-wrap">
      <div class="ann-popup-meta">
        <el-tag v-if="(currentPopup.pinned ?? currentPopup.isPinned) === 1" type="danger" effect="dark" size="small">置顶</el-tag>
        <el-tag :type="levelTagType(currentPopup.level)" size="small">{{ levelLabel(currentPopup.level) }}</el-tag>
        <span class="ann-popup-time">{{ formatTime(currentPopup.publishedAt || currentPopup.createdAt) }}</span>
      </div>
      <h3 class="ann-popup-title">{{ currentPopup.title }}</h3>

      <div
        ref="popupScrollRef"
        class="ann-popup-body"
        @scroll="handlePopupScroll"
      >
        <div class="ann-popup-content">{{ currentPopup.content }}</div>
      </div>

      <div class="ann-read-status" :class="{ 'ann-read-status--done': hasReadToEnd }">
        <el-icon v-if="hasReadToEnd"><CircleCheckFilled /></el-icon>
        <el-icon v-else><InfoFilled /></el-icon>
        <span v-if="hasReadToEnd">您已完成本条公告阅读，现在可自由勾选「不再显示」</span>
        <span v-else-if="needScroll">请向下滑动阅读完整公告正文后，才可勾选「不再显示」（已阅 {{ scrollProgress }}%）</span>
        <span v-else>请仔细阅读公告正文，{{ readCountdown }} 秒后解锁「不再显示」选项</span>
      </div>

      <div class="ann-dismiss-row">
        <el-checkbox v-model="dontShowAgain" :disabled="!hasReadToEnd">
          我已完整阅读，下次登录不再弹出此公告
        </el-checkbox>
        <span class="ann-dismiss-tip">关闭后仍可在右上角「公告箱」随时查阅</span>
      </div>
    </div>

    <template #footer>
      <div class="ann-popup-footer">
        <el-button v-if="popupQueue.length > 1 && popupIndex < popupQueue.length - 1" text @click="openInboxFromPopup">
          去公告箱查看全部
        </el-button>
        <span v-else></span>
        <el-button type="primary" :loading="acking" @click="confirmCurrentPopup">
          {{ popupIndex < popupQueue.length - 1 ? '确认并看下一条' : '我知道了' }}
        </el-button>
      </div>
    </template>
  </el-dialog>

  <!-- 平台公告箱抽屉 -->
  <el-drawer v-model="inboxVisible" title="平台公告箱" size="500px" destroy-on-close>
    <div class="inbox-toolbar">
      <el-radio-group v-model="filterMode" size="small">
        <el-radio-button value="ALL">全部 ({{ records.length }})</el-radio-button>
        <el-radio-button value="UNREAD">未读 ({{ unreadCount }})</el-radio-button>
      </el-radio-group>
      <el-button size="small" plain :disabled="unreadCount <= 0" :loading="readingAll" @click="markAllRead">
        全部标为已读
      </el-button>
    </div>

    <div v-loading="inboxLoading" class="inbox-list">
      <el-empty v-if="!filteredRecords.length" :description="filterMode === 'UNREAD' ? '暂无未读公告' : '暂无平台公告'" />
      <div
        v-for="item in filteredRecords"
        :key="item.id"
        class="inbox-card"
        :class="{ 'inbox-card--unread': !item.isRead, 'inbox-card--active': expandedId === item.id }"
        @click="toggleExpand(item)"
      >
        <div class="inbox-card-head">
          <div class="inbox-card-title-row">
            <span v-if="!item.isRead" class="unread-dot"></span>
            <el-tag v-if="(item.pinned ?? item.isPinned) === 1" type="danger" effect="dark" size="small">置顶</el-tag>
            <el-tag :type="levelTagType(item.level)" size="small">{{ levelLabel(item.level) }}</el-tag>
            <span class="inbox-card-title">{{ item.title }}</span>
          </div>
          <span class="inbox-card-time">{{ formatTime(item.publishedAt || item.createdAt) }}</span>
        </div>
        <div class="inbox-card-body" :class="{ 'inbox-card-body--clamped': expandedId !== item.id }">
          {{ item.content }}
        </div>
        <div class="inbox-card-foot">
          <span class="inbox-read-tag">{{ item.isRead ? '已读' : '未读 · 点击展开标记已读' }}</span>
          <span class="inbox-toggle-link">{{ expandedId === item.id ? '收起' : '展开全文' }}</span>
        </div>
      </div>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue';
import { ElMessage } from 'element-plus';
import { CircleCheckFilled, InfoFilled } from '@element-plus/icons-vue';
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

function levelTagType(lv?: string): 'danger' | 'warning' | 'info' {
  if (lv === 'URGENT') return 'danger';
  if (lv === 'IMPORTANT') return 'warning';
  return 'info';
}

function formatTime(v?: string) {
  if (!v) return '';
  return String(v).replace('T', ' ').slice(0, 16);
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
    scrollProgress.value = 0;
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
    /* 即使网络抖动也允许继续关闭，避免锁死界面 */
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

async function openInboxFromPopup() {
  clearCountdown();
  popupVisible.value = false;
  await openInbox();
}

async function loadInbox(silent = false) {
  if (!silent) inboxLoading.value = true;
  try {
    const res: any = await apiAnnouncements();
    records.value = Array.isArray(res?.records) ? res.records : [];
    unreadCount.value = Number(res?.unreadCount ?? records.value.filter((x) => !x.isRead).length);
    emit('unread-change', unreadCount.value);
  } catch {
    /* 静默 */
  } finally {
    if (!silent) inboxLoading.value = false;
  }
}

async function checkPendingPopup() {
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
    ElMessage.success('全部公告已标为已读');
  } catch (e: any) {
    ElMessage.error(e?.message || '操作失败');
  } finally {
    readingAll.value = false;
  }
}

async function openInbox() {
  inboxVisible.value = true;
  await loadInbox(false);
}

defineExpose({ openInbox, loadInbox, checkPendingPopup });

onMounted(() => {
  loadInbox(true);
  checkPendingPopup();
});

onUnmounted(() => {
  clearCountdown();
});
</script>

<style scoped>
.ann-popup-wrap {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ann-popup-meta {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ann-popup-time {
  margin-left: auto;
  font-size: 12px;
  color: #86868b;
}

.ann-popup-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  color: var(--app-text-primary);
  line-height: 1.4;
}

.ann-popup-body {
  max-height: 250px;
  overflow-y: auto;
  padding: 14px 16px;
  border-radius: 12px;
  background: var(--app-bg-subtle);
  border: 1px solid var(--app-separator);
}

.ann-popup-content {
  font-size: 14px;
  line-height: 1.8;
  color: var(--app-text-primary);
  white-space: pre-wrap;
  word-break: break-word;
}

.ann-read-status {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 12px;
  border-radius: 8px;
  font-size: 12px;
  background: var(--app-accent-soft);
  color: var(--app-accent);
}

.ann-read-status--done {
  background: rgba(36, 180, 90, 0.14);
  color: var(--el-color-success);
}

.ann-dismiss-row {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-top: 4px;
}

.ann-dismiss-tip {
  font-size: 12px;
  color: var(--app-text-tertiary);
  padding-left: 24px;
}

.ann-popup-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
}

.inbox-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
}

.inbox-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 200px;
}

.inbox-card {
  padding: 14px 16px;
  border-radius: 12px;
  border: 1px solid var(--app-separator);
  background: var(--app-bg-surface);
  cursor: pointer;
  transition: border-color 0.2s, box-shadow 0.2s;
}

.inbox-card:hover {
  border-color: var(--app-accent);
  box-shadow: 0 4px 12px rgba(255, 106, 0, 0.12);
}

.inbox-card--unread {
  background: color-mix(in srgb, var(--app-bg-surface) 88%, var(--app-accent) 12%);
  border-color: rgba(255, 106, 0, 0.35);
}

.inbox-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 8px;
}

.inbox-card-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.unread-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--el-color-danger);
  flex-shrink: 0;
}

.inbox-card-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.inbox-card-time {
  font-size: 11px;
  color: var(--app-text-tertiary);
  white-space: nowrap;
}

.inbox-card-body {
  font-size: 13px;
  line-height: 1.7;
  color: var(--app-text-secondary);
  white-space: pre-wrap;
  word-break: break-word;
}

.inbox-card-body--clamped {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.inbox-card-foot {
  margin-top: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
}

.inbox-read-tag {
  color: var(--app-text-tertiary);
}

.inbox-toggle-link {
  color: var(--app-accent);
  font-weight: 500;
}
</style>
