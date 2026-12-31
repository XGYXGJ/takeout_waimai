<template>
  <van-popup v-model:show="popupVisible" round :close-on-click-overlay="false" :style="{ width: '88%', maxWidth: '420px', overflow: 'hidden' }" @opened="onPopupOpened">
    <div v-if="currentPopup" class="rann-popup">
      <div>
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

      <van-button round block type="primary" color="var(--rider-primary, #00b894)" :loading="acking" @click="confirmCurrentPopup">
        {{ popupIndex < popupQueue.length - 1 ? '我知道了，看下一条' : '我知道了' }}
      </van-button>
    </div>
  </van-popup>

  <van-popup v-model:show="inboxVisible" position="bottom" round :style="{ height: '82%', display: 'flex', flexDirection: 'column' }">
    <div class="rinbox-head">
      <div class="rinbox-title-group">
        <span class="rinbox-title">平台公告箱</span>
        <span v-if="unreadCount > 0" class="rinbox-badge">{{ unreadCount }} 条未读</span>
      </div>
      <div class="rinbox-head-actions">
        <van-button v-if="unreadCount > 0" size="mini" plain type="primary" :loading="readingAll" @click="markAllRead">全部已读</van-button>
        <van-icon name="cross" size="20" class="rinbox-close" @click="inboxVisible = false" />
      </div>
    </div>

    <div class="rinbox-tabs">
      <button type="button" class="rinbox-tab" :class="{ active: filterMode === 'ALL' }" @click="filterMode = 'ALL'">全部 ({{ records.length }})</button>
      <button type="button" class="rinbox-tab" :class="{ active: filterMode === 'UNREAD' }" @click="filterMode = 'UNREAD'">未读 ({{ unreadCount }})</button>
    </div>

    <div class="rinbox-list">
      <van-loading v-if="inboxLoading" size="24" style="padding: 36px 0; text-align: center;">加载公告中…</van-loading>
      <van-empty v-else-if="!filteredRecords.length" :description="filterMode === 'UNREAD' ? '暂无未读公告' : '暂无平台公告'" />
      <div v-for="item in filteredRecords" :key="item.id" class="rinbox-card" :class="{ 'rinbox-card--unread': !item.isRead }" @click="toggleExpand(item)">
        <div class="rinbox-card-top">
          <div class="rinbox-card-tags">
            <span v-if="!item.isRead" class="rinbox-dot"></span>
            <van-tag v-if="(item.pinned ?? item.isPinned) === 1" type="danger" size="small">置顶</van-tag>
            <van-tag :type="levelTagType(item.level)" size="small">{{ levelLabel(item.level) }}</van-tag>
          </div>
          <span class="rinbox-time">{{ formatTime(item.publishedAt || item.createdAt) }}</span>
        </div>
        <div class="rinbox-card-title">{{ item.title }}</div>
        <div class="rinbox-card-body" :class="{ 'rinbox-card-body--clamped': expandedId !== item.id }">{{ item.content }}</div>
        <div class="rinbox-card-foot">
          <span>{{ item.isRead ? '已读' : '未读 · 点击展开' }}</span>
          <span class="rinbox-expand">{{ expandedId === item.id ? '收起' : '展开全文' }}</span>
        </div>
      </div>
    </div>
  </van-popup>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted } from 'vue';
import { showToast } from 'vant';
import { hasValidSession, useAnnouncementCenter, announcementLevelLabel as levelLabel, announcementTime as formatTime } from '@waimai/shared';
import { apiAnnouncements, apiPendingAnnouncements, apiAckAnnouncement, apiReadAllAnnouncements } from '@/api';

const emit = defineEmits<{ (e: 'unread-change', count: number): void }>();

function levelTagType(lv?: string): 'danger' | 'warning' | 'primary' {
  return lv === 'URGENT' ? 'danger' : lv === 'IMPORTANT' ? 'warning' : 'primary';
}

const {
  popupVisible, popupQueue, popupIndex, currentPopup, popupScrollRef,
  hasReadToEnd, needScroll, scrollProgress, readCountdown, dontShowAgain, acking,
  inboxVisible, inboxLoading, readingAll, filterMode, records, unreadCount, expandedId, filteredRecords,
  handlePopupScroll, onPopupOpened, confirmCurrentPopup, loadInbox, checkPendingPopup, openInbox, toggleExpand, markAllRead,
} = useAnnouncementCenter({
  fetchList: apiAnnouncements,
  fetchPending: apiPendingAnnouncements,
  ackOne: apiAckAnnouncement,
  readAll: apiReadAllAnnouncements,
  canFetch: hasValidSession,
  onUnreadChange: (val) => {
    emit('unread-change', val);
    window.dispatchEvent(new CustomEvent('waimai:rider-ann-unread', { detail: val }));
  },
  notify: { success: showToast, error: showToast },
});

function onOpenEvent() { openInbox(); }

defineExpose({ openInbox, loadInbox, checkPendingPopup });
onMounted(() => {
  window.addEventListener('waimai:rider-open-announcements', onOpenEvent);
  loadInbox(true);
  checkPendingPopup();
});
onUnmounted(() => { window.removeEventListener('waimai:rider-open-announcements', onOpenEvent); });
</script>

<style scoped>
.rann-popup {
  display: flex; flex-direction: column; padding: 18px 16px 16px; gap: 12px; background: var(--rider-bg-card);
  color: var(--rider-text-1);
}
.rann-head-top, .rinbox-head, .rinbox-card-top, .rinbox-card-foot { display: flex; align-items: center; justify-content: space-between; }
.rann-head-top { margin-bottom: 8px; }
.rann-pill {
  font-size: 11px; font-weight: 700; color: var(--rider-primary); background: var(--rider-primary-50); padding: 2px 8px;
  border-radius: 999px;
}
.rann-time, .rinbox-time { font-size: 11px; color: var(--rider-text-3); }
.rann-title-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.rann-title { margin: 0; font-size: 16px; font-weight: 700; color: var(--rider-text-1); line-height: 1.4; }
.rann-body {
  max-height: 220px; overflow-y: auto; padding: 12px; border-radius: 10px; background: var(--rider-bg-fill);
  border: 1px solid var(--rider-border);
}
.rann-content { font-size: 13px; line-height: 1.75; color: var(--rider-text-2); white-space: pre-wrap; word-break: break-word; }
.rann-read-bar {
  display: flex; align-items: center; gap: 6px; padding: 7px 10px; border-radius: 8px; font-size: 12px;
  background: var(--rider-amber-50); color: var(--rider-amber-text);
}
.rann-read-bar--done { background: var(--rider-primary-50); color: var(--rider-primary); }
.rann-check-row { display: flex; flex-direction: column; gap: 3px; }
.rann-check-label { font-size: 13px; color: var(--rider-text-1); }
.rann-check-hint { font-size: 11px; color: var(--rider-text-3); padding-left: 24px; }
.rinbox-head { padding: 16px 16px 10px; border-bottom: 1px solid var(--rider-hairline); }
.rinbox-title-group, .rinbox-head-actions, .rinbox-card-tags { display: flex; align-items: center; gap: 8px; }
.rinbox-card-tags { gap: 6px; }
.rinbox-title { font-size: 17px; font-weight: 700; color: var(--rider-text-1); }
.rinbox-badge {
  font-size: 11px; font-weight: 600; color: var(--rider-danger); background: rgba(255, 59, 48, 0.14); padding: 2px 8px;
  border-radius: 999px;
}
.rinbox-close { color: var(--rider-text-3); cursor: pointer; }
.rinbox-tabs { display: flex; gap: 8px; padding: 10px 16px; background: var(--rider-bg-page); }
.rinbox-tab {
  border: 0.5px solid var(--rider-border); background: var(--rider-bg-card); color: var(--rider-text-2); font-size: 12px;
  font-weight: 600; padding: 6px 14px; border-radius: 999px; cursor: pointer;
}
.rinbox-tab.active { background: var(--rider-primary); border-color: transparent; color: #fff; }
.rinbox-list {
  flex: 1; overflow-y: auto; padding: 12px 14px 24px; display: flex; flex-direction: column; gap: 10px;
  background: var(--rider-bg-page);
}
.rinbox-card { background: var(--rider-bg-card); border-radius: 12px; padding: 12px 14px; border: 1px solid var(--rider-border); }
.rinbox-card--unread { background: color-mix(in srgb, var(--rider-bg-card) 88%, var(--rider-primary) 12%); border-color: rgba(36, 180, 90, 0.35); }
.rinbox-card-top { margin-bottom: 6px; }
.rinbox-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--rider-danger); }
.rinbox-card-title { font-size: 14px; font-weight: 700; color: var(--rider-text-1); margin-bottom: 6px; }
.rinbox-card-body { font-size: 13px; line-height: 1.65; color: var(--rider-text-2); white-space: pre-wrap; word-break: break-word; }
.rinbox-card-body--clamped { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.rinbox-card-foot { margin-top: 8px; font-size: 11px; color: var(--rider-text-3); }
.rinbox-expand { color: var(--rider-primary, #00b894); font-weight: 600; }
</style>
