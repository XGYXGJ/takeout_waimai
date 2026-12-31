import { ref, computed, nextTick, onUnmounted } from 'vue';

export interface AnnouncementCenterOptions {
  fetchList: () => Promise<any>;
  fetchPending?: () => Promise<any>;
  ackOne: (id: number, dontShowAgain: boolean) => Promise<any>;
  readAll: () => Promise<any>;
  canFetch?: () => boolean;
  onUnreadChange?: (count: number) => void;
  notify?: { success: (m: string) => void; error: (m: string) => void };
}

export function announcementLevelLabel(lv?: string): string {
  if (lv === 'URGENT') return '紧急预警';
  if (lv === 'IMPORTANT') return '重要通知';
  return '平台通知';
}

export function announcementTime(v?: string): string {
  return v ? String(v).replace('T', ' ').slice(0, 16) : '';
}

/** 三端共享公告收件箱 + 强提醒弹窗阅读状态机 */
export function useAnnouncementCenter(opts: AnnouncementCenterOptions) {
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
  let unmounted = false;
  let checkSeq = 0;
  let inboxSeq = 0;
  let initializedPopupId: number | null = null;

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

  function setUnread(val: number) {
    unreadCount.value = val;
    opts.onUnreadChange?.(val);
  }

  function clearCountdown() {
    if (countdownTimer !== null) {
      window.clearInterval(countdownTimer);
      countdownTimer = null;
    }
  }

  async function prepareReadCheck(fromOpened = false) {
    const curId = currentPopup.value?.id ?? null;
    if (
      fromOpened
      && curId !== null
      && initializedPopupId === curId
      && (hasReadToEnd.value || needScroll.value || countdownTimer !== null)
    ) {
      return;
    }
    const seq = ++checkSeq;
    initializedPopupId = null;
    clearCountdown();
    hasReadToEnd.value = false;
    dontShowAgain.value = false;
    scrollProgress.value = 0;
    readCountdown.value = 3;
    needScroll.value = false;

    await nextTick();
    if (unmounted || seq !== checkSeq || !popupVisible.value) return;
    const el = popupScrollRef.value;
    if (!el || el.clientHeight === 0) return;
    initializedPopupId = currentPopup.value?.id ?? null;
    el.scrollTop = 0;
    if (el.scrollHeight - el.clientHeight > 10) {
      needScroll.value = true;
    } else {
      clearCountdown();
      countdownTimer = window.setInterval(() => {
        if (unmounted) {
          clearCountdown();
          return;
        }
        readCountdown.value -= 1;
        if (readCountdown.value <= 0) {
          clearCountdown();
          hasReadToEnd.value = true;
        }
      }, 1000);
    }
  }

  function onPopupOpened() {
    prepareReadCheck(true);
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

  async function loadInbox(silent = false) {
    const seq = ++inboxSeq;
    if (opts.canFetch && !opts.canFetch()) {
      records.value = [];
      setUnread(0);
      return;
    }
    if (!silent) inboxLoading.value = true;
    try {
      const res: any = await opts.fetchList();
      if (unmounted || seq !== inboxSeq) return;
      records.value = Array.isArray(res?.records) ? res.records : [];
      setUnread(Number(res?.unreadCount ?? records.value.filter((x) => !x.isRead).length));
    } catch {
      /* 静默 */
    } finally {
      if (!silent && !unmounted && seq === inboxSeq) inboxLoading.value = false;
    }
  }

  async function checkPendingPopup() {
    if (!opts.fetchPending || (opts.canFetch && !opts.canFetch())) return;
    try {
      const list: any = await opts.fetchPending();
      if (unmounted) return;
      if (Array.isArray(list) && list.length > 0) {
        initializedPopupId = null;
        popupQueue.value = list;
        popupIndex.value = 0;
        popupVisible.value = true;
        await prepareReadCheck();
      }
    } catch {
      /* 静默 */
    }
  }

  async function confirmCurrentPopup() {
    if (acking.value) return;
    const cur = currentPopup.value;
    if (!cur) {
      popupVisible.value = false;
      return;
    }
    acking.value = true;
    try {
      await opts.ackOne(cur.id, hasReadToEnd.value && dontShowAgain.value);
    } catch {
      /* 避免锁死界面 */
    } finally {
      acking.value = false;
    }
    if (unmounted) return;
    initializedPopupId = null;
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

  async function openInbox() {
    filterMode.value = 'ALL';
    inboxVisible.value = true;
    await loadInbox(false);
  }

  async function openInboxFromPopup() {
    clearCountdown();
    popupVisible.value = false;
    await openInbox();
  }

  async function toggleExpand(item: any) {
    if (expandedId.value === item.id) {
      expandedId.value = null;
      return;
    }
    expandedId.value = item.id;
    if (!item.isRead) {
      item.isRead = true;
      setUnread(Math.max(0, unreadCount.value - 1));
      try {
        await opts.ackOne(item.id, false);
      } catch {
        /* 静默 */
      }
    }
  }

  async function markAllRead() {
    if (readingAll.value) return;
    readingAll.value = true;
    try {
      await opts.readAll();
      records.value.forEach((x) => { x.isRead = true; });
      setUnread(0);
      opts.notify?.success('全部公告已标为已读');
    } catch (e: any) {
      opts.notify?.error(e?.message || '操作失败');
    } finally {
      readingAll.value = false;
    }
  }

  onUnmounted(() => {
    unmounted = true;
    clearCountdown();
  });

  return {
    popupVisible, popupQueue, popupIndex, currentPopup, popupScrollRef,
    hasReadToEnd, needScroll, scrollProgress, readCountdown, dontShowAgain, acking,
    inboxVisible, inboxLoading, readingAll, filterMode, records, unreadCount, expandedId, filteredRecords,
    clearCountdown, prepareReadCheck, onPopupOpened, handlePopupScroll, confirmCurrentPopup,
    loadInbox, checkPendingPopup, openInbox, openInboxFromPopup, toggleExpand, markAllRead,
  };
}
