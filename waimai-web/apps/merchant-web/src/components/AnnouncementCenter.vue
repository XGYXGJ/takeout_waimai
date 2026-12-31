<template>
  <el-dialog
    v-model="popupVisible"
    :title="currentPopup ? `平台公告 (${popupIndex + 1}/${popupQueue.length})` : '平台公告'"
    width="560px"
    :close-on-click-modal="false"
    :close-on-press-escape="false"
    :show-close="false"
    align-center
    destroy-on-close
    @opened="onPopupOpened"
  >
    <div v-if="currentPopup" class="ann-popup-wrap">
      <div class="ann-popup-meta">
        <el-tag v-if="(currentPopup.pinned ?? currentPopup.isPinned) === 1" type="danger" effect="dark" size="small">置顶</el-tag>
        <el-tag :type="levelTagType(currentPopup.level)" size="small">{{ levelLabel(currentPopup.level) }}</el-tag>
        <span class="ann-popup-time">{{ formatTime(currentPopup.publishedAt || currentPopup.createdAt) }}</span>
      </div>
      <h3 class="ann-popup-title">{{ currentPopup.title }}</h3>
      <div ref="popupScrollRef" class="ann-popup-body" @scroll="handlePopupScroll">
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
        <el-checkbox v-model="dontShowAgain" :disabled="!hasReadToEnd">我已完整阅读，下次登录不再弹出此公告</el-checkbox>
        <span class="ann-dismiss-tip">关闭后仍可在右上角「公告箱」随时查阅</span>
      </div>
    </div>

    <template #footer>
      <div class="ann-popup-footer">
        <el-button v-if="popupQueue.length > 1 && popupIndex < popupQueue.length - 1" text @click="openInboxFromPopup">去公告箱查看全部</el-button>
        <span v-else></span>
        <el-button type="primary" :loading="acking" @click="confirmCurrentPopup">
          {{ popupIndex < popupQueue.length - 1 ? '确认并看下一条' : '我知道了' }}
        </el-button>
      </div>
    </template>
  </el-dialog>

  <el-drawer v-model="inboxVisible" title="平台公告箱" size="min(460px, 92vw)" append-to-body destroy-on-close>
    <div class="inbox-toolbar">
      <el-radio-group v-model="filterMode" size="small">
        <el-radio-button value="ALL">全部 ({{ records.length }})</el-radio-button>
        <el-radio-button value="UNREAD">未读 ({{ unreadCount }})</el-radio-button>
      </el-radio-group>
      <el-button size="small" plain :disabled="unreadCount <= 0" :loading="readingAll" @click="markAllRead">全部标为已读</el-button>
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
        <div class="inbox-card-body" :class="{ 'inbox-card-body--clamped': expandedId !== item.id }">{{ item.content }}</div>
        <div class="inbox-card-foot">
          <span class="inbox-read-tag">{{ item.isRead ? '已读' : '未读 · 点击展开标记已读' }}</span>
          <span class="inbox-toggle-link">{{ expandedId === item.id ? '收起' : '展开全文' }}</span>
        </div>
      </div>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
import { onMounted } from 'vue';
import { ElMessage } from 'element-plus';
import { CircleCheckFilled, InfoFilled } from '@element-plus/icons-vue';
import { useAnnouncementCenter, announcementLevelLabel as levelLabel, announcementTime as formatTime } from '@waimai/shared';
import { apiAnnouncements, apiPendingAnnouncements, apiAckAnnouncement, apiReadAllAnnouncements } from '@/api';

const emit = defineEmits<{ (e: 'unread-change', count: number): void }>();

function levelTagType(lv?: string): 'danger' | 'warning' | 'info' {
  return lv === 'URGENT' ? 'danger' : lv === 'IMPORTANT' ? 'warning' : 'info';
}

const {
  popupVisible, popupQueue, popupIndex, currentPopup, popupScrollRef,
  hasReadToEnd, needScroll, scrollProgress, readCountdown, dontShowAgain, acking,
  inboxVisible, inboxLoading, readingAll, filterMode, records, unreadCount, expandedId, filteredRecords,
  handlePopupScroll, onPopupOpened, confirmCurrentPopup, loadInbox, checkPendingPopup, openInbox, openInboxFromPopup, toggleExpand, markAllRead,
} = useAnnouncementCenter({
  fetchList: apiAnnouncements,
  fetchPending: apiPendingAnnouncements,
  ackOne: apiAckAnnouncement,
  readAll: apiReadAllAnnouncements,
  onUnreadChange: (n) => emit('unread-change', n),
  notify: ElMessage,
});

defineExpose({ openInbox, loadInbox, checkPendingPopup });
onMounted(() => { loadInbox(true); checkPendingPopup(); });
</script>

<style scoped>
.ann-popup-wrap { display: flex; flex-direction: column; gap: 12px; }
.ann-popup-meta { display: flex; align-items: center; gap: 8px; }
.ann-popup-time { margin-left: auto; font-size: 12px; color: #86868b; }
.ann-popup-title { margin: 0; font-size: 18px; font-weight: 700; color: var(--app-text-primary); line-height: 1.4; }
.ann-popup-body {
  max-height: 250px; overflow-y: auto; padding: 14px 16px; border-radius: 12px; background: var(--app-bg-subtle);
  border: 1px solid var(--app-separator);
}
.ann-popup-content { font-size: 14px; line-height: 1.8; color: var(--app-text-primary); white-space: pre-wrap; word-break: break-word; }
.ann-read-status {
  display: flex; align-items: center; gap: 6px; padding: 8px 12px; border-radius: 8px; font-size: 12px;
  background: var(--app-accent-soft); color: var(--app-accent);
}
.ann-read-status--done { background: rgba(36, 180, 90, 0.14); color: var(--el-color-success); }
.ann-dismiss-row { display: flex; flex-direction: column; gap: 2px; padding-top: 4px; }
.ann-dismiss-tip { font-size: 12px; color: var(--app-text-tertiary); padding-left: 24px; }
.ann-popup-footer, .inbox-toolbar, .inbox-card-foot { display: flex; align-items: center; justify-content: space-between; }
.ann-popup-footer { width: 100%; }
.inbox-toolbar { margin-bottom: 14px; }
.inbox-list { display: flex; flex-direction: column; gap: 12px; min-height: 200px; }
.inbox-card {
  padding: 14px 16px; border-radius: 12px; border: 1px solid var(--app-separator); background: var(--app-bg-surface);
  cursor: pointer; transition: border-color 0.2s, box-shadow 0.2s;
}
.inbox-card:hover { border-color: var(--app-accent); box-shadow: 0 4px 12px rgba(255, 106, 0, 0.12); }
.inbox-card--unread { background: color-mix(in srgb, var(--app-bg-surface) 88%, var(--app-accent) 12%); border-color: rgba(255, 106, 0, 0.35); }
.inbox-card-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; margin-bottom: 8px; }
.inbox-card-title-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.unread-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--el-color-danger); flex-shrink: 0; }
.inbox-card-title { font-size: 14px; font-weight: 700; color: var(--app-text-primary); }
.inbox-card-time { font-size: 11px; color: var(--app-text-tertiary); white-space: nowrap; }
.inbox-card-body { font-size: 13px; line-height: 1.7; color: var(--app-text-secondary); white-space: pre-wrap; word-break: break-word; }
.inbox-card-body--clamped { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.inbox-card-foot { margin-top: 8px; font-size: 12px; }
.inbox-read-tag { color: var(--app-text-tertiary); }
.inbox-toggle-link { color: var(--app-accent); font-weight: 500; }
</style>
