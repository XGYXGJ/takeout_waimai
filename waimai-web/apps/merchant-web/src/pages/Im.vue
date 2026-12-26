<template>
  <div class="im-wrap">
    <el-tabs v-model="tab">
      <!-- ========== 顾客会话 ========== -->
      <el-tab-pane name="chat">
        <template #label>
          顾客会话<el-badge v-if="totalUnread" :value="totalUnread" class="tab-badge" />
        </template>

        <div class="chat-layout">
          <!-- 左：会话列表（支持搜索、状态筛选、一键已读） -->
          <div class="session-list">
            <div class="sl-toolbar">
              <div class="sl-head-row">
                <span class="sl-title">消息列表（{{ filteredSessions.length }}）</span>
                <el-button
                  v-if="totalUnread > 0"
                  size="small"
                  link
                  type="primary"
                  @click="markAllRead"
                >
                  全部已读
                </el-button>
              </div>
              <el-input
                v-model="keyword"
                size="small"
                clearable
                placeholder="搜顾客 / 订单号 / 骑手 / 内容"
                class="sl-search"
              />
              <div class="sl-filters">
                <button
                  v-for="f in filterOptions"
                  :key="f.value"
                  type="button"
                  :class="['filter-pill', sessionFilter === f.value ? 'active' : '']"
                  @click="sessionFilter = f.value"
                >
                  {{ f.label }}
                  <span v-if="f.count > 0" class="fp-num">{{ f.count }}</span>
                </button>
              </div>
            </div>

            <div class="sl-scroll">
              <div
                v-for="s in filteredSessions"
                :key="s.id"
                :class="['sl-item', currentId === s.id ? 'active' : '', s.chatOpen === false ? 'closed' : '']"
                @click="select(s)"
              >
                <div class="sl-avatar" :class="{ muted: s.chatOpen === false }">
                  {{ (s.customerName || '顾').slice(0, 1) }}
                </div>
                <div class="sl-main">
                  <div class="sl-line">
                    <span class="sl-name">{{ s.customerName || `顾客 #${s.userId}` }}</span>
                    <span class="sl-time">{{ formatShortTime(s.lastMsgAt) }}</span>
                  </div>
                  <div class="sl-tags">
                    <span class="sl-tag">{{ orderStatusText(s.orderStatus) || '订单' }}</span>
                    <span v-if="s.riderName" class="sl-tag sl-tag--rider">骑手 {{ s.riderName }}</span>
                    <span v-if="s.chatOpen === false" class="sl-tag sl-tag--closed">已结束</span>
                  </div>
                  <div class="sl-bottom">
                    <span class="sl-msg">{{ s.lastMsg || `订单 ${s.orderNo || s.orderId}` }}</span>
                    <el-badge :value="s.unread" :hidden="!s.unread" class="sl-badge" />
                  </div>
                </div>
              </div>
              <el-empty v-if="!filteredSessions.length" description="暂无符合条件的会话" :image-size="60" />
            </div>
          </div>

          <!-- 右：聊天区 -->
          <div class="chat-box">
            <template v-if="currentId">
              <div class="cb-head">
                <div class="cb-head-left">
                  <span class="cb-customer">{{ currentSession?.customerName || `顾客 #${currentSession?.userId}` }}</span>
                  <el-tag size="small" type="info">单号 {{ currentSession?.orderNo || currentSession?.orderId }}</el-tag>
                  <el-tag v-if="currentSession?.orderStatus" size="small" effect="plain">
                    {{ orderStatusText(currentSession.orderStatus) }}
                  </el-tag>
                  <el-tag v-if="currentSession?.riderName" size="small" type="warning" effect="plain">
                    骑手 {{ currentSession.riderName }}
                  </el-tag>
                </div>
                <div class="cb-head-right">
                  <span v-if="currentSession?.payAmount != null" class="cb-amount price-num">
                    ¥{{ Number(currentSession.payAmount).toFixed(2) }}
                  </span>
                  <el-tag
                    size="small"
                    :type="currentSession?.chatOpen === false ? 'info' : 'success'"
                  >
                    {{
                      currentSession?.chatOpen === false
                        ? '已结束（只读）'
                        : currentSession?.chatDeadline
                          ? `可沟通至 ${formatDateTime(currentSession.chatDeadline)}`
                          : '沟通进行中'
                    }}
                  </el-tag>
                </div>
              </div>

              <!-- 会话关闭态精准原因提醒 -->
              <el-alert
                v-if="currentSession?.chatOpen === false"
                type="warning"
                :closable="false"
                show-icon
                class="cb-closed-alert"
                :title="currentSession?.chatCloseReason || '沟通已关闭（送达超过 15 天或订单已结束），历史聊天记录永久保留'"
              />

              <div class="cb-body" ref="bodyRef">
                <div
                  v-for="m in messages"
                  :key="m.id"
                  :class="[
                    'msg',
                    m.senderRole === 'MERCHANT'
                      ? 'mine'
                      : m.senderRole === 'SYSTEM' && m.msgType !== 'ORDER' && m.msgType !== 'TICKET'
                        ? 'sys'
                        : 'other',
                  ]"
                >
                  <!-- 纯系统提示 -->
                  <div
                    v-if="m.senderRole === 'SYSTEM' && m.msgType !== 'ORDER' && m.msgType !== 'TICKET'"
                    class="sys-pill"
                  >
                    {{ m.content }}
                  </div>

                  <div v-else class="msg-col">
                    <div class="msg-meta">
                      <span
                        class="role-chip"
                        :class="(m.senderRole || '').toLowerCase()"
                      >
                        {{
                          m.senderRole === 'MERCHANT'
                            ? '我（商家）'
                            : m.senderRole === 'USER'
                              ? (currentSession?.customerName || '顾客')
                              : m.senderRole === 'RIDER'
                                ? (currentSession?.riderName ? `骑手 ${currentSession.riderName}` : '骑手')
                                : '系统'
                        }}
                      </span>
                      <span v-if="m.createdAt" class="msg-time">{{ formatDateTime(m.createdAt) }}</span>
                    </div>

                    <!-- 订单卡片 -->
                    <div v-if="m.msgType === 'ORDER'" class="order-card">
                      <div class="oc-head">
                        <b>订单信息</b>
                        <span class="oc-st">{{ orderStatusText(currentSession?.orderStatus || m.payload?.status) }}</span>
                      </div>
                      <div v-for="(it, i) in m.payload?.items || []" :key="i" class="oc-item">
                        <span>{{ it.dishName }}</span><span>x{{ it.quantity }}</span>
                      </div>
                      <div class="oc-foot">
                        <span>{{ m.payload?.orderNo }}</span>
                        <b class="price-num">¥{{ m.payload?.payAmount }}</b>
                      </div>
                    </div>

                    <!-- 工单卡片 -->
                    <div v-else-if="m.msgType === 'TICKET'" class="ticket-card">
                      <div class="tc-head">
                        <el-tag size="small" type="warning">{{ ticketTypeText(m.payload) }}</el-tag>
                        <b class="price-num">¥{{ m.payload?.amount ?? 0 }}</b>
                        <el-tag size="small" :type="tagType(liveTicketStatus(m.payload))">{{ liveTicketStatusText(m.payload) }}</el-tag>
                      </div>
                      <div class="tc-reason">{{ m.payload?.reason }}</div>
                      <div class="tc-images" v-if="(m.payload?.images || []).length">
                        <el-image
                          v-for="(img, i) in m.payload.images" :key="i" :src="img"
                          :preview-src-list="m.payload.images" :initial-index="i"
                          style="width: 64px; height: 64px; margin-right: 6px; border-radius: 6px" fit="cover" />
                      </div>
                      <div class="tc-reply" v-if="liveTicketReply(m.payload)">处理意见：{{ liveTicketReply(m.payload) }}</div>
                      <div class="tc-actions" v-if="canHandleTicket(m.payload)">
                        <el-button size="small" type="success" @click="openHandle(m.payload, 'APPROVED')">同意</el-button>
                        <el-button size="small" type="danger" @click="openHandle(m.payload, 'REJECTED')">驳回</el-button>
                        <el-button v-if="liveTicketStatus(m.payload) === 'PENDING'" size="small" @click="openHandle(m.payload, 'PROCESSING')">标记处理中</el-button>
                      </div>
                    </div>

                    <!-- 图片 -->
                    <div v-else-if="m.msgType === 'IMAGE'" class="img-wrap">
                      <el-image
                        v-for="(img, i) in m.payload?.images || []" :key="i" :src="img"
                        :preview-src-list="m.payload.images" :initial-index="i"
                        style="width: 112px; height: 112px; margin-right: 6px; border-radius: 8px" fit="cover" />
                    </div>

                    <!-- 文本 -->
                    <div v-else class="bubble">{{ m.content }}</div>
                  </div>
                </div>
              </div>

              <!-- 商家快捷回复短语 -->
              <div class="quick-replies" v-if="currentSession?.chatOpen !== false">
                <button
                  v-for="q in quickReplies"
                  :key="q"
                  type="button"
                  class="qr-chip"
                  @click="sendQuick(q)"
                >
                  {{ q }}
                </button>
              </div>

              <!-- 输入区（关闭态切换为只读栏） -->
              <div class="cb-input" v-if="currentSession?.chatOpen !== false">
                <el-input v-model="text" placeholder="回复顾客/骑手，按 Enter 发送..." @keyup.enter="sendText" />
                <el-upload :show-file-list="false" :http-request="uploadImage" accept="image/*">
                  <el-button>图片</el-button>
                </el-upload>
                <el-button
                  :disabled="!hasTicket"
                  title="把最近一张工单卡片发到频道里"
                  @click="sendTicketCard"
                >
                  答复工单
                </el-button>
                <el-button type="primary" @click="sendText" :loading="sending">发送</el-button>
              </div>
              <div v-else class="cb-input cb-input--closed">
                <span>{{ currentSession?.chatCloseReason || '沟通已关闭，历史记录已永久保存' }}</span>
              </div>

              <div class="cb-hint">
                本频道由顾客、商家、骑手共用；送达后 15 天内可沟通，聊天记录永久保存
              </div>
            </template>
            <el-empty v-else description="选择左侧会话开始沟通" />
          </div>
        </div>
      </el-tab-pane>

      <!-- ========== 售后工单 ========== -->
      <el-tab-pane name="ticket">
        <template #label>
          售后工单<el-badge v-if="pendingCount" :value="pendingCount" class="tab-badge" />
        </template>
        <el-select v-model="ticketStatus" size="small" style="width: 150px; margin-bottom: 12px"
          @change="loadTickets">
          <el-option label="全部" value="" />
          <el-option label="待处理" value="PENDING" />
          <el-option label="处理中" value="PROCESSING" />
          <el-option label="已同意" value="APPROVED" />
          <el-option label="已驳回" value="REJECTED" />
        </el-select>

        <el-table :data="tickets" border size="small" v-loading="loadingTickets" empty-text="该状态下暂无工单">
          <el-table-column prop="id" label="工单号" width="68" />
          <el-table-column label="类型" width="84">
            <template #default="{ row }">{{ ticketTypeText(row) }}</template>
          </el-table-column>
          <el-table-column label="金额" width="78" align="right">
            <template #default="{ row }"><span class="price-num">¥{{ row.amount }}</span></template>
          </el-table-column>
          <el-table-column prop="reason" label="原因" min-width="150" show-overflow-tooltip />
          <el-table-column label="凭证" width="70" align="center">
            <template #default="{ row }">
              <el-image
                v-if="(row.images || []).length" :src="row.images[0]" :preview-src-list="row.images"
                style="width: 36px; height: 36px; border-radius: 4px" fit="cover" />
              <span v-else>—</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="80">
            <template #default="{ row }">
              <el-tag size="small" :type="tagType(row.status)">{{ row.statusText }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="merchantReply" label="处理意见" min-width="120" show-overflow-tooltip />
          <el-table-column label="申请时间" width="142" show-overflow-tooltip>
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="182" fixed="right">
            <template #default="{ row }">
              <el-button
                size="small"
                type="success"
                :disabled="['APPROVED', 'REJECTED', 'CLOSED'].includes(row.status)"
                @click="openHandle(row, 'APPROVED')"
              >同意</el-button>
              <el-button
                size="small"
                type="danger"
                :disabled="['APPROVED', 'REJECTED', 'CLOSED'].includes(row.status)"
                @click="openHandle(row, 'REJECTED')"
              >驳回</el-button>
              <el-button size="small" link @click="gotoSession(row)">查看会话</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <!-- 工单处理弹窗 -->
    <el-dialog v-model="showHandle" :title="handleTitle" width="420px">
      <el-input v-model="handleReply" type="textarea" :rows="3" placeholder="填写处理意见（同意 / 驳回必填）" />
      <template #footer>
        <el-button @click="showHandle = false">取消</el-button>
        <el-button type="primary" :loading="handling" @click="submitHandle">提交</el-button>
      </template>
    </el-dialog>

    <!-- 售后退款钱包余额不足时的扫码补缴收银台 -->
    <WalletQrCashierDialog
      v-model:visible="makeupCashierVisible"
      :trade="makeupTrade"
      @success="onMakeupSuccess"
    />
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, nextTick } from 'vue';
import { ElMessage } from 'element-plus';
import { formatDateTime } from '@waimai/shared';
import {
  apiImSessions,
  apiImMarkAllRead,
  apiImMessages,
  apiImSend,
  apiImTickets,
  apiImHandleTicket,
  apiUpload,
} from '@/api';
import WalletQrCashierDialog from '@/components/WalletQrCashierDialog.vue';

const tab = ref('chat');
const sessions = ref<any[]>([]);
const messages = ref<any[]>([]);
const currentId = ref<number | null>(null);
const current = ref<any>(null);
const text = ref('');
const lastId = ref(0);
const sending = ref(false);
const bodyRef = ref<HTMLElement>();

const keyword = ref('');
const sessionFilter = ref<'all' | 'active' | 'unread' | 'closed'>('all');

const quickReplies = [
  '已接单，正在加急制作中~',
  '餐品已打包好，请骑手尽快取餐',
  '非常抱歉给您带来不便，马上为您核实处理',
  '感谢您的支持与理解，祝用餐愉快！',
];

let msgInFlight = false;
let loadToken = 0;

const tickets = ref<any[]>([]);
const allTickets = ref<any[]>([]);
const allTicketsLoaded = ref(false);
const loadingTickets = ref(false);
const ticketStatus = ref('');
const showHandle = ref(false);
const handleReply = ref('');
const handling = ref(false);
const handleAction = ref('APPROVED');
const handleTicketId = ref<number | null>(null);

const totalUnread = computed(() =>
  sessions.value.reduce((sum, s) => sum + Number(s.unread || 0), 0),
);

const filterOptions = computed(() => {
  const active = sessions.value.filter((s) => s.chatOpen !== false).length;
  const unread = sessions.value.filter((s) => Number(s.unread || 0) > 0).length;
  const closed = sessions.value.filter((s) => s.chatOpen === false).length;
  return [
    { label: '全部', value: 'all' as const, count: sessions.value.length },
    { label: '进行中', value: 'active' as const, count: active },
    { label: '未读', value: 'unread' as const, count: unread },
    { label: '已结束', value: 'closed' as const, count: closed },
  ];
});

const filteredSessions = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return sessions.value.filter((s) => {
    if (sessionFilter.value === 'active' && s.chatOpen === false) return false;
    if (sessionFilter.value === 'unread' && !Number(s.unread || 0)) return false;
    if (sessionFilter.value === 'closed' && s.chatOpen !== false) return false;
    if (!kw) return true;
    const hay = [s.customerName, s.orderNo, String(s.orderId || ''), s.riderName, s.lastMsg]
      .filter(Boolean)
      .join(' ')
      .toLowerCase();
    return hay.includes(kw);
  });
});

const pendingCount = computed(() => {
  const source = allTicketsLoaded.value ? allTickets.value : tickets.value;
  return source.filter((t) => t.status === 'PENDING').length;
});

const hasTicket = computed(() =>
  messages.value.some((m) => m.msgType === 'TICKET'),
);
const currentSession = computed(() => current.value);
const handleTitle = computed(() =>
  ({ APPROVED: '同意工单', REJECTED: '驳回工单', PROCESSING: '标记处理中', CLOSED: '关闭工单' } as any)[handleAction.value],
);

const TICKET_TYPE_CN: Record<string, string> = {
  REFUND: '退款',
  COMPENSATE: '餐损补偿',
  COMPENSATION: '餐损补偿',
  REISSUE: '补发',
  OTHER: '其他',
};

const TICKET_STATUS_CN: Record<string, string> = {
  PENDING: '待处理',
  PROCESSING: '处理中',
  APPROVED: '已同意',
  REJECTED: '已驳回',
  CLOSED: '已关闭',
};

function ticketTypeText(row: any): string {
  const raw = String(row?.type || row?.typeText || '').toUpperCase();
  if (TICKET_TYPE_CN[raw]) return TICKET_TYPE_CN[raw];
  return row?.typeText || raw || '售后工单';
}

function findLiveTicket(payload: any): any {
  const tid = payload?.ticketId ?? payload?.id;
  if (!tid) return null;
  return allTickets.value.find((t) => String(t.id) === String(tid))
    || tickets.value.find((t) => String(t.id) === String(tid))
    || null;
}

function liveTicketStatus(payload: any): string {
  return findLiveTicket(payload)?.status || payload?.status || '';
}

function liveTicketStatusText(payload: any): string {
  const live = findLiveTicket(payload);
  if (live?.statusText) return live.statusText;
  const st = liveTicketStatus(payload);
  return TICKET_STATUS_CN[st] || payload?.statusText || st;
}

function liveTicketReply(payload: any): string {
  return findLiveTicket(payload)?.merchantReply || payload?.merchantReply || '';
}

function canHandleTicket(payload: any): boolean {
  if (!allTicketsLoaded.value) return false;
  if (currentSession.value?.chatOpen === false) return false;
  const st = liveTicketStatus(payload);
  return st === 'PENDING' || st === 'PROCESSING';
}

const orderStatusMap: Record<string, string> = {
  PENDING_PAYMENT: '待支付', PAID: '待接单', ACCEPTED: '备餐中', WAITING_PICKUP: '待取餐',
  DELIVERING: '配送中', DELIVERED: '已送达', CANCELLED: '已取消', REFUNDED: '已退款',
};
const orderStatusText = (s?: string) => orderStatusMap[s || ''] || s || '';
const tagType = (s?: string) =>
  s === 'APPROVED' ? 'success' : s === 'REJECTED' || s === 'CLOSED' ? 'danger' : 'warning';

function formatShortTime(raw?: string) {
  if (!raw) return '';
  const dt = new Date(raw.replace(' ', 'T'));
  if (Number.isNaN(dt.getTime())) return raw.slice(5, 16);
  const now = new Date();
  if (
    dt.getFullYear() === now.getFullYear() &&
    dt.getMonth() === now.getMonth() &&
    dt.getDate() === now.getDate()
  ) {
    return `${String(dt.getHours()).padStart(2, '0')}:${String(dt.getMinutes()).padStart(2, '0')}`;
  }
  const diffDays = Math.floor((now.setHours(0, 0, 0, 0) - new Date(dt).setHours(0, 0, 0, 0)) / 86400000);
  if (diffDays === 1) return '昨天';
  return `${String(dt.getMonth() + 1).padStart(2, '0')}/${String(dt.getDate()).padStart(2, '0')}`;
}

async function scrollBottom() {
  await nextTick();
  if (bodyRef.value) bodyRef.value.scrollTop = bodyRef.value.scrollHeight;
}

async function loadSessions() {
  try {
    sessions.value = (await apiImSessions()) || [];
    if (!currentId.value && sessions.value.length) {
      select(sessions.value[0]);
    }
  } catch (e: any) {
    ElMessage.error(e.message || '加载会话失败');
  }
}

async function markAllRead() {
  try {
    await apiImMarkAllRead();
    sessions.value = sessions.value.map((s) => ({ ...s, unread: 0 }));
    window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
    ElMessage.success('已全部标为已读');
  } catch (e: any) {
    ElMessage.error(e.message || '操作失败');
  }
}

async function loadMessages(initial = false) {
  if (!currentId.value) return;
  // 切换会话(initial=true)必须抢占执行，不能被上一会话的后台轮询锁吞掉
  if (!initial && msgInFlight) return;
  const requestedId = currentId.value;
  const token = ++loadToken;
  msgInFlight = true;
  try {
    const data: any = await apiImMessages(requestedId, initial ? 0 : lastId.value);
    if (token !== loadToken || currentId.value !== requestedId) return;
    current.value = data?.session || current.value;
    const records: any[] = data?.records || [];
    if (initial) {
      messages.value = records;
      lastId.value = data?.lastId || 0;
      scrollBottom();
      return;
    }
    if (records.length) {
      const seen = new Set(messages.value.map((m: any) => m.id));
      const fresh = records.filter((m: any) => !seen.has(m.id));
      if (fresh.length) {
        messages.value.push(...fresh);
        lastId.value = data?.lastId || fresh[fresh.length - 1].id;
        scrollBottom();
      }
    }
  } catch {
    /* 轮询失败静默 */
  } finally {
    if (token === loadToken) msgInFlight = false;
  }
}

async function select(s: any) {
  currentId.value = s.id;
  current.value = s;
  lastId.value = 0;
  await loadMessages(true);
  await loadSessions();
  window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
}

async function sendQuick(q: string) {
  if (!currentId.value || sending.value) return;
  if (currentSession.value?.chatOpen === false) {
    ElMessage.warning(currentSession.value?.chatCloseReason || '沟通已关闭');
    return;
  }
  sending.value = true;
  try {
    await apiImSend(currentId.value, { msgType: 'TEXT', content: q });
    await loadMessages();
    loadSessions();
  } catch (e: any) {
    ElMessage.error(e.message || '发送失败');
  } finally {
    sending.value = false;
  }
}

async function sendText() {
  const content = text.value.trim();
  if (!content || !currentId.value || sending.value) return;
  if (currentSession.value?.chatOpen === false) {
    ElMessage.warning(currentSession.value?.chatCloseReason || '沟通已关闭');
    return;
  }
  sending.value = true;
  try {
    await apiImSend(currentId.value, { msgType: 'TEXT', content });
    text.value = '';
    await loadMessages();
    loadSessions();
  } catch (e: any) {
    ElMessage.error(e.message || '发送失败');
  } finally {
    sending.value = false;
  }
}

let sendingCard = false;
async function sendTicketCard() {
  if (!currentId.value || sendingCard) return;
  sendingCard = true;
  try {
    await apiImSend(currentId.value, { msgType: 'TICKET' });
    await loadMessages();
    loadSessions();
    ElMessage.success('工单卡片已发送到频道');
  } catch (e: any) {
    ElMessage.error(e.message || '发送失败');
  } finally {
    sendingCard = false;
  }
}

async function uploadImage(opts: any) {
  const targetSessionId = currentId.value;
  if (!targetSessionId) return;
  try {
    const res: any = await apiUpload(opts.file);
    if (!res?.url) throw new Error('上传失败');
    await apiImSend(targetSessionId, { msgType: 'IMAGE', images: [res.url] });
    if (currentId.value === targetSessionId) {
      await loadMessages();
    }
    loadSessions();
    ElMessage.success('已发送');
  } catch (e: any) {
    ElMessage.error(e.message || '上传失败');
  }
}

async function loadAllTickets() {
  try {
    allTickets.value = (await apiImTickets()) || [];
  } catch {
    /* 失败时保持原缓存，避免已结案旧工单误露操作按钮 */
  } finally {
    allTicketsLoaded.value = true;
  }
}

async function loadTickets() {
  loadingTickets.value = true;
  try {
    const list = (await apiImTickets(ticketStatus.value || undefined)) || [];
    tickets.value = list;
    if (!ticketStatus.value) {
      allTickets.value = list;
      allTicketsLoaded.value = true;
    }
  } catch (e: any) {
    ElMessage.error(e.message || '加载工单失败');
  } finally {
    loadingTickets.value = false;
  }
}

function openHandle(row: any, action: string) {
  handleTicketId.value = row.ticketId || row.id;
  handleAction.value = action;
  handleReply.value = row.merchantReply || '';
  showHandle.value = true;
}

const makeupCashierVisible = ref(false);
const makeupTrade = ref<any>(null);

async function onMakeupSuccess() {
  showHandle.value = false;
  await Promise.all([loadTickets(), loadAllTickets()]);
  // 全量刷新当前会话消息，确保原工单气泡状态同步更新为已同意/已退款
  if (currentId.value) await loadMessages(true);
  window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
}

async function submitHandle() {
  const reply = handleReply.value.trim();
  if ((handleAction.value === 'APPROVED' || handleAction.value === 'REJECTED') && !reply) {
    return ElMessage.warning('请填写处理意见');
  }
  handling.value = true;
  try {
    const tid = handleTicketId.value as number;
    const act = handleAction.value;
    const res: any = await apiImHandleTicket(tid, act, reply);
    if (res?.needMakeup && res?.trade) {
      showHandle.value = false;
      ElMessage.warning(
        `商家钱包余额不足（当前 ¥${Number(res.walletBalance || 0).toFixed(2)}，需扣 ¥${Number(res.deductAmount || 0).toFixed(2)}），请扫码补缴差额 ¥${Number(res.trade.amount || 0).toFixed(2)} 后自动完成退款`
      );
      makeupTrade.value = res.trade;
      makeupCashierVisible.value = true;
      return;
    }
    const statusTextMap: Record<string, string> = {
      PROCESSING: '处理中',
      APPROVED: '已同意',
      REJECTED: '已驳回',
    };
    messages.value.forEach((m: any) => {
      if (m.msgType === 'TICKET' && m.payload && (m.payload.ticketId === tid || m.payload.id === tid)) {
        m.payload.status = act;
        m.payload.statusText = statusTextMap[act] || act;
        if (reply) m.payload.merchantReply = reply;
      }
    });
    ElMessage.success('已处理');
    showHandle.value = false;
    await Promise.all([loadTickets(), loadAllTickets()]);
    if (currentId.value) await loadMessages();
    window.dispatchEvent(new CustomEvent('waimai:merchant-badges'));
  } catch (e: any) {
    ElMessage.error(e.message || '处理失败');
  } finally {
    handling.value = false;
  }
}

function gotoSession(row: any) {
  tab.value = 'chat';
  const s = sessions.value.find((x) => x.id === row.sessionId);
  if (s) select(s);
}

let timer: any = null;
function onMerchantWs(ev: Event) {
  const detail = (ev as CustomEvent).detail;
  if (detail?.type === 'IM_MESSAGE') {
    if (currentId.value) loadMessages();
    loadSessions();
  } else if (detail?.type === 'TICKET_UPDATE') {
    loadTickets();
    loadAllTickets();
  }
}
let unmounted = false;
onMounted(async () => {
  window.addEventListener('waimai:merchant-ws', onMerchantWs);
  await Promise.all([loadSessions(), loadAllTickets(), loadTickets()]);
  if (unmounted) return;
  timer = setInterval(() => {
    if (unmounted) return;
    if (currentId.value) loadMessages();
    if (tab.value === 'ticket') loadTickets();
  }, 4000);
});
onUnmounted(() => {
  unmounted = true;
  if (timer) {
    clearInterval(timer);
    timer = null;
  }
  window.removeEventListener('waimai:merchant-ws', onMerchantWs);
});
</script>

<style scoped>
.im-wrap {
  height: calc(100vh - 118px);
  display: flex;
  flex-direction: column;
}

.tab-badge {
  margin-left: 6px;
}

.chat-layout {
  display: flex;
  gap: 14px;
  height: calc(100vh - 190px);
  min-height: 460px;
}

/* 左侧会话栏 */
.session-list {
  width: 312px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-card);
  overflow: hidden;
}

.sl-toolbar {
  padding: 12px 12px 8px;
  border-bottom: 1px solid var(--app-separator);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sl-head-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.sl-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.sl-filters {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.filter-pill {
  border: 1px solid var(--app-separator);
  background: var(--app-bg-subtle);
  color: var(--app-text-secondary);
  border-radius: 999px;
  padding: 3px 9px;
  font-size: 11.5px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  transition: all 0.14s ease;
}

.filter-pill.active {
  background: var(--app-accent-soft, #fff1eb);
  border-color: var(--app-accent, #ff6b2c);
  color: var(--app-accent, #ff6b2c);
  font-weight: 600;
}

.fp-num {
  font-variant-numeric: tabular-nums;
  opacity: 0.85;
}

.sl-scroll {
  flex: 1;
  overflow-y: auto;
  padding: 8px;
}

.sl-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px;
  border-radius: 12px;
  cursor: pointer;
  margin-bottom: 4px;
  transition: background-color 0.14s ease;
}

.sl-item:hover {
  background: var(--app-bg-subtle);
}

.sl-item.active {
  background: var(--app-accent-soft, #fff3ec);
}

.sl-item.closed {
  opacity: 0.78;
}

.sl-avatar {
  flex: 0 0 40px;
  width: 40px;
  height: 40px;
  border-radius: 11px;
  background: linear-gradient(145deg, #ff8a4c, #ff5e2b);
  color: #fff;
  font-size: 15px;
  font-weight: 700;
  display: grid;
  place-items: center;
}

.sl-avatar.muted {
  background: #c7c7cc;
}

.sl-main {
  flex: 1;
  min-width: 0;
}

.sl-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.sl-name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--app-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sl-time {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--app-text-tertiary);
  font-variant-numeric: tabular-nums;
}

.sl-tags {
  display: flex;
  gap: 4px;
  margin-top: 3px;
  flex-wrap: wrap;
}

.sl-tag {
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--app-bg-subtle);
  color: var(--app-text-secondary);
  font-size: 10.5px;
}

.sl-tag--rider {
  background: rgba(36, 180, 90, 0.14);
  color: #1f8a4c;
}

.sl-tag--closed {
  background: var(--app-bg-subtle);
  color: var(--app-text-tertiary);
}

.sl-bottom {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  margin-top: 4px;
}

.sl-msg {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  color: var(--app-text-tertiary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 右侧聊天框 */
.chat-box {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  background: var(--app-bg-surface);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-card);
  overflow: hidden;
}

.cb-head {
  padding: 12px 16px;
  border-bottom: 1px solid var(--app-separator);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.cb-head-left,
.cb-head-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.cb-customer {
  font-size: 15px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.cb-amount {
  font-size: 14px;
  font-weight: 700;
  color: #ff4d2e;
}

.cb-closed-alert {
  border-radius: 0;
}

.cb-body {
  flex: 1;
  overflow-y: auto;
  padding: 16px;
  background: var(--app-bg-page);
}

.msg {
  display: flex;
  margin-bottom: 14px;
}

.msg.mine {
  justify-content: flex-end;
}

.msg.other {
  justify-content: flex-start;
}

.msg.sys {
  justify-content: center;
}

.sys-pill {
  padding: 4px 12px;
  border-radius: 999px;
  background: rgba(60, 60, 67, 0.08);
  color: var(--app-text-tertiary);
  font-size: 12px;
}

.msg-col {
  display: flex;
  flex-direction: column;
  max-width: 72%;
  min-width: 0;
}

.msg.mine .msg-col {
  align-items: flex-end;
}

.msg.other .msg-col {
  align-items: flex-start;
}

.msg-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 4px;
}

.role-chip {
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  background: rgba(59, 91, 219, 0.14);
  color: #4c6ef5;
}

.role-chip.merchant {
  background: var(--app-accent-soft);
  color: var(--app-accent);
}

.role-chip.rider {
  background: rgba(36, 180, 90, 0.14);
  color: #24b45a;
}

.role-chip.system {
  background: var(--app-bg-subtle);
  color: var(--app-text-tertiary);
}

.msg-time {
  font-size: 11px;
  color: var(--app-text-tertiary);
  font-variant-numeric: tabular-nums;
}

.bubble {
  padding: 10px 14px;
  border-radius: 14px;
  font-size: 14px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
  background: var(--app-bg-surface);
  color: var(--app-text-primary);
  border: 1px solid var(--app-separator);
}

.msg.mine .bubble {
  background: var(--app-accent);
  color: #fff;
  border-color: transparent;
}

.order-card,
.ticket-card {
  width: 300px;
  max-width: 100%;
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--app-bg-surface);
  color: var(--app-text-primary);
  border: 1px solid var(--app-separator);
  box-shadow: var(--app-shadow-card);
  font-size: 13px;
}

.oc-head,
.oc-item,
.oc-foot,
.tc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.oc-head {
  margin-bottom: 8px;
}

.oc-st {
  color: #ff6b2c;
  font-weight: 600;
}

.oc-item {
  color: var(--app-text-secondary);
  margin-bottom: 4px;
}

.oc-foot {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--app-separator);
  color: var(--app-text-tertiary);
}

.tc-head :deep(.el-tag--warning) {
  background: rgba(230, 126, 34, 0.14);
  border-color: rgba(230, 126, 34, 0.36);
  color: #b45309;
  font-weight: 600;
}

.tc-head :deep(.el-tag--danger) {
  background: rgba(220, 38, 38, 0.12);
  border-color: rgba(220, 38, 38, 0.32);
  color: #c81e1e;
  font-weight: 600;
}

.tc-head :deep(.el-tag--info) {
  background: var(--app-bg-subtle);
  border-color: var(--app-separator-strong, var(--app-separator));
  color: var(--app-text-secondary);
  font-weight: 600;
}

.tc-reason {
  margin: 8px 0;
  color: var(--app-text-primary);
}

.tc-reply {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed var(--app-separator);
  color: var(--app-text-secondary);
  font-size: 12px;
}

.tc-actions {
  margin-top: 10px;
  display: flex;
  gap: 6px;
}

.img-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

/* 快捷回复栏 */
.quick-replies {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  padding: 8px 14px 4px;
  background: var(--app-bg-surface);
  border-top: 1px solid var(--app-separator);
}

.qr-chip {
  border: 1px solid var(--app-separator);
  background: var(--app-bg-subtle);
  color: var(--app-text-secondary);
  border-radius: 999px;
  padding: 4px 10px;
  font-size: 12px;
  cursor: pointer;
  transition: all 0.14s ease;
}

.qr-chip:hover {
  border-color: var(--app-accent);
  color: var(--app-accent);
  background: var(--app-accent-soft);
}

.cb-input {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px 6px;
  background: var(--app-bg-surface);
}

.cb-input--closed {
  justify-content: center;
  padding: 12px 14px;
  border-top: 1px solid var(--app-separator);
  color: var(--app-text-tertiary);
  font-size: 13px;
}

.cb-hint {
  padding: 2px 14px 10px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  background: var(--app-bg-surface);
}

.price-num {
  font-variant-numeric: tabular-nums;
}
</style>
