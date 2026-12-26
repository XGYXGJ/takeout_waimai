<template>
  <div class="chat-page">
    <van-nav-bar title="AI 智能客服" left-arrow @click-left="$router.back()">
      <template #right>
        <div class="chat-nav-right">
          <button
            type="button"
            class="nav-ann-btn"
            aria-label="平台公告箱"
            title="平台公告箱"
            @click="openAnnouncements"
          >
            <van-icon name="volume-o" size="16" />
            <span>公告箱</span>
            <span v-if="annUnread > 0" class="nav-ann-badge">{{ annUnread > 99 ? '99+' : annUnread }}</span>
          </button>
          <button
            v-if="messages.length"
            type="button"
            class="nav-clear-btn"
            @click="clearHistory"
          >清空</button>
        </div>
      </template>
    </van-nav-bar>

    <!-- 会话区：卡片化消息流 + 动态业务工具卡片 + 二次确认 -->
    <div class="chat-body" ref="chatBodyRef">
      <div class="chat-hero">
        <span class="chat-hero-icon">
          <van-icon name="service-o" size="18" />
        </span>
        <div class="chat-hero-text">
          <h2 class="chat-hero-title">小饿智能助手</h2>
          <p class="chat-hero-sub">支持直接查询订单、追踪骑手、搜索商家与快捷售后</p>
        </div>
      </div>

      <!-- 快捷提问引导：方便一键体验 AI 业务工具卡片 -->
      <div class="quick-prompts" v-if="!messages.length">
        <button
          v-for="q in quickPrompts"
          :key="q"
          type="button"
          class="quick-chip"
          @click="sendQuick(q)"
        >{{ q }}</button>
      </div>

      <div class="msg-list" v-if="messages.length">
        <div
          class="message"
          v-for="(m, i) in messages"
          :key="i"
          :class="m.role === 'user' ? 'user' : 'assistant'"
        >
          <span class="bubble-avatar" v-if="m.role !== 'user'">
            <van-icon name="service-o" size="14" />
          </span>

          <div class="msg-stack">
            <div v-if="m.role === 'user'" class="bubble user-bubble">{{ m.content }}</div>
            <div v-else class="bubble assistant-bubble">
              <div v-if="m.streaming && !m.content" class="typing">
                <span class="typing-dots" aria-hidden="true"><i></i><i></i><i></i></span>
                <span>{{ m.statusText || '小饿正在思考处理中…' }}</span>
              </div>
              <template v-else>
                <div class="markdown-body" v-html="renderMarkdown(m.content)" />
                <span v-if="m.streaming" class="stream-cursor" aria-hidden="true"></span>
                <div v-if="m.streaming && m.statusText" class="stream-status-foot">{{ m.statusText }}</div>
              </template>
            </div>

            <!-- 工具调用徽标（中文友好展示） -->
            <div class="tool-trace" v-if="m.toolCalls && m.toolCalls.length">
              <span
                class="tool-pill"
                :class="{ fail: !tc.success }"
                v-for="(tc, idx) in m.toolCalls"
                :key="idx"
              >
                <van-icon :name="tc.success ? 'passed' : 'warning-o'" size="11" />
                {{ toolLabel(tc.toolName) }}
              </span>
            </div>

            <!-- 动态业务卡片 -->
            <CardRenderer
              v-for="(card, cIdx) in (m.cards || [])"
              :key="cIdx"
              :card="card"
              @tool-action="onToolAction"
            />

            <!-- 高风险操作二次确认卡片 -->
            <div
              class="confirm-card"
              v-for="(pc, pIdx) in (m.pendingConfirmations || [])"
              :key="pIdx"
            >
              <div class="confirm-title">
                <van-icon name="shield-o" size="14" />
                <span>需要确认：{{ pc.label }}</span>
              </div>
              <p class="confirm-text">{{ pc.confirmText }}</p>
              <div class="confirm-actions" v-if="!pc.resolved">
                <van-button size="small" round plain @click="cancelConfirmation(pc)">取消</van-button>
                <van-button
                  size="small"
                  round
                  type="danger"
                  :loading="pc.loading"
                  @click="approveConfirmation(pc)"
                >确认{{ pc.label }}</van-button>
              </div>
              <div class="confirm-done" v-else>{{ pc.resolvedText }}</div>
            </div>
          </div>
        </div>

        <div class="message assistant" v-if="sending && !hasStreamingMessage">
          <span class="bubble-avatar">
            <van-icon name="service-o" size="14" />
          </span>
          <div class="bubble assistant-bubble typing">
            <span class="typing-dots" aria-hidden="true"><i></i><i></i><i></i></span>
            <span>小饿正在查询处理中</span>
          </div>
        </div>
      </div>

      <van-empty v-else description="试试点击上方快捷提问，或直接输入你的需求" />
    </div>

    <!-- 输入区 -->
    <div class="chat-input">
      <van-field
        v-model="input"
        class="chat-field"
        placeholder="输入你的问题，如：查一下我的订单..."
        @keyup.enter="send"
      />
      <van-button
        type="primary"
        color="var(--wm-primary)"
        round
        size="small"
        :disabled="sending"
        @click="send"
      >
        <van-icon name="guide-o" size="16" />
        <span class="send-text">发送</span>
      </van-button>
    </div>

    <UserAnnouncementDrawer ref="annDrawerRef" @unread-change="onAnnUnreadChange" />
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue';
import { showConfirmDialog, showToast } from 'vant';
import { getSavedLocation } from '@waimai/shared';
import {
  apiAiClearHistory,
  apiAiHistory,
  apiAiToolExecute,
  apiChatStream,
  type AiCardData,
  type AiPendingConfirmation,
} from '@/api';
import CardRenderer from '@/components/CardRenderer.vue';
import UserAnnouncementDrawer from '@/components/UserAnnouncementDrawer.vue';
import { renderMarkdown } from '@/utils/markdown';

const annUnread = ref(0);
const annDrawerRef = ref<InstanceType<typeof UserAnnouncementDrawer> | null>(null);

function openAnnouncements() {
  annDrawerRef.value?.open();
}

function onAnnUnreadChange(count: number) {
  annUnread.value = count;
}

const TOOL_LABELS: Record<string, string> = {
  list_my_orders: '已查询订单列表',
  query_order: '已查询订单详情',
  search_merchants: '已搜索附近商家',
  get_menu: '已查看商家菜单',
  track_rider: '已追踪骑手位置',
  notify_rider: '已发送催单提醒',
  list_addresses: '已查询收货地址',
  update_address: '已更新收货地址',
  query_payment: '已查询支付状态',
  retry_payment: '已发起重新支付',
  cancel_order: '取消订单',
  apply_refund: '申请退款',
};

function toolLabel(name: string) {
  return TOOL_LABELS[name] || name;
}

interface ConfirmationItem extends AiPendingConfirmation {
  loading?: boolean;
  resolved?: boolean;
  resolvedText?: string;
}

interface ChatItem {
  role: 'user' | 'assistant';
  content: string;
  cards?: AiCardData[];
  pendingConfirmations?: ConfirmationItem[];
  toolCalls?: { toolName: string; success: boolean; errorCode?: string }[];
  streaming?: boolean;
  statusText?: string;
}

const quickPrompts = [
  '查一下我最近的订单',
  '附近有什么好吃的商家？',
  '查看我的收货地址',
  '帮我看看骑手到哪了',
];

const messages = ref<ChatItem[]>([]);
const input = ref('');
const sending = ref(false);
const chatBodyRef = ref<HTMLElement | null>(null);
const hasStreamingMessage = computed(() => messages.value.some((m) => m.streaming));
let activeAbortController: AbortController | null = null;

async function scrollToBottom() {
  await nextTick();
  const scroll = () => {
    if (chatBodyRef.value) {
      chatBodyRef.value.scrollTop = chatBodyRef.value.scrollHeight;
    }
  };
  scroll();
  requestAnimationFrame(scroll);
}

function sendQuick(text: string) {
  input.value = text;
  send();
}

async function send() {
  const text = input.value.trim();
  if (!text || sending.value) return;
  messages.value.push({ role: 'user', content: text });
  input.value = '';
  sending.value = true;

  const assistantMsg: ChatItem = {
    role: 'assistant',
    content: '',
    cards: [],
    pendingConfirmations: [],
    toolCalls: [],
    streaming: true,
    statusText: '正在连接小饿助手…',
  };
  messages.value.push(assistantMsg);
  const reactiveMsg = messages.value[messages.value.length - 1];
  await scrollToBottom();

  activeAbortController?.abort();
  const controller = new AbortController();
  activeAbortController = controller;
  let receivedError = false;

  try {
    const loc = getSavedLocation();
    await apiChatStream(
      text,
      loc ? { lng: loc.lng, lat: loc.lat } : undefined,
      {
        onStatus: (status) => {
          reactiveMsg.statusText = status;
          scrollToBottom();
        },
        onTool: (trace) => {
          if (!reactiveMsg.toolCalls) reactiveMsg.toolCalls = [];
          reactiveMsg.toolCalls.push(trace);
          scrollToBottom();
        },
        onCard: (card) => {
          if (!reactiveMsg.cards) reactiveMsg.cards = [];
          reactiveMsg.cards.push(card);
          scrollToBottom();
        },
        onConfirm: (confirm) => {
          if (!reactiveMsg.pendingConfirmations) reactiveMsg.pendingConfirmations = [];
          reactiveMsg.pendingConfirmations.push({ ...confirm });
          scrollToBottom();
        },
        onDelta: (piece) => {
          reactiveMsg.statusText = '';
          reactiveMsg.content += piece;
          scrollToBottom();
        },
        onDone: (payload) => {
          if (!reactiveMsg.content && payload.reply) {
            reactiveMsg.content = payload.reply;
          }
          if ((!reactiveMsg.cards || !reactiveMsg.cards.length) && payload.cards?.length) {
            reactiveMsg.cards = payload.cards;
          }
          if (
            (!reactiveMsg.pendingConfirmations || !reactiveMsg.pendingConfirmations.length) &&
            payload.pendingConfirmations?.length
          ) {
            reactiveMsg.pendingConfirmations = payload.pendingConfirmations.map((p) => ({ ...p }));
          }
          if ((!reactiveMsg.toolCalls || !reactiveMsg.toolCalls.length) && payload.toolCalls?.length) {
            reactiveMsg.toolCalls = payload.toolCalls;
          }
          reactiveMsg.streaming = false;
          reactiveMsg.statusText = '';
          scrollToBottom();
        },
        onError: (msg) => {
          receivedError = true;
          reactiveMsg.streaming = false;
          reactiveMsg.statusText = '';
          if (!reactiveMsg.content) {
            reactiveMsg.content = msg || '网络异常，请稍后再试';
          } else {
            showToast(msg || '流式输出中断');
          }
        },
      },
      controller.signal,
    );
    if (reactiveMsg.streaming && !receivedError) {
      reactiveMsg.streaming = false;
      reactiveMsg.statusText = '';
      if (!reactiveMsg.content) {
        reactiveMsg.content = '这个问题我转人工客服为您处理啦~';
      }
    }
  } catch (e: any) {
    if (e?.name === 'AbortError') return;
    reactiveMsg.streaming = false;
    reactiveMsg.statusText = '';
    if (!reactiveMsg.content) {
      reactiveMsg.content = e?.message || '网络异常，请稍后再试';
    } else {
      showToast(e?.message || '网络异常，回复中断');
    }
  } finally {
    if (activeAbortController === controller) activeAbortController = null;
    sending.value = false;
    await scrollToBottom();
  }
}

async function onToolAction(payload: {
  toolName: string;
  args: Record<string, any>;
  confirmed: boolean;
  onDone?: (ok: boolean) => void;
}) {
  if (sending.value) {
    payload.onDone?.(false);
    return;
  }
  sending.value = true;
  let succeeded = false;
  try {
    const res = await apiAiToolExecute(payload.toolName, payload.args, payload.confirmed);
    if (res.errorCode === 'REQUIRES_CONFIRMATION') {
      succeeded = true;
      messages.value.push({
        role: 'assistant',
        content: '该操作需要您的二次确认：',
        pendingConfirmations: [
          {
            toolName: payload.toolName,
            label: toolLabel(payload.toolName),
            args: payload.args,
            confirmText: res.data?.confirmText || res.message || '确定继续执行该操作吗？',
          },
        ],
      });
    } else if (res.success) {
      succeeded = true;
      messages.value.push({
        role: 'assistant',
        content: res.message || '操作已完成',
        cards: res.card ? [res.card] : [],
        toolCalls: [{ toolName: payload.toolName, success: true }],
      });
    } else {
      showToast(res.message || '操作失败');
      messages.value.push({
        role: 'assistant',
        content: res.message || '操作未能完成，请稍后重试',
      });
    }
  } catch (e: any) {
    showToast(e?.message || '操作失败');
  } finally {
    payload.onDone?.(succeeded);
    sending.value = false;
    await scrollToBottom();
  }
}

async function approveConfirmation(pc: ConfirmationItem) {
  if (pc.loading || pc.resolved) return;
  pc.loading = true;
  try {
    const res = await apiAiToolExecute(pc.toolName, pc.args, true);
    pc.resolved = true;
    pc.resolvedText = res.success ? `已确认执行「${pc.label}」` : `执行失败：${res.message || '请稍后重试'}`;
    messages.value.push({
      role: 'assistant',
      content: res.success ? (res.message || `已为您完成「${pc.label}」`) : (res.message || '执行失败'),
      cards: res.card ? [res.card] : [],
      toolCalls: [{ toolName: pc.toolName, success: res.success, errorCode: res.errorCode }],
    });
  } catch (e: any) {
    showToast(e?.message || '执行失败');
  } finally {
    pc.loading = false;
    await scrollToBottom();
  }
}

function cancelConfirmation(pc: ConfirmationItem) {
  pc.resolved = true;
  pc.resolvedText = '已取消该操作';
}

async function clearHistory() {
  try {
    await showConfirmDialog({
      title: '清空聊天记录',
      message: '确定清空与小饿 AI 客服的历史对话吗？',
    });
  } catch {
    return;
  }
  try {
    await apiAiClearHistory();
    activeAbortController?.abort();
    activeAbortController = null;
    sending.value = false;
    messages.value = [];
    showToast('已清空');
  } catch (e: any) {
    showToast(e?.message || '清空失败，请稍后重试');
  }
}

onMounted(async () => {
  try {
    const history = await apiAiHistory(60);
    if (Array.isArray(history) && history.length) {
      messages.value = history.map((h) => ({
        role: h.role === 'user' ? 'user' : 'assistant',
        content: h.content || '',
        cards: Array.isArray(h.cards) ? h.cards : [],
      }));
      await scrollToBottom();
    }
  } catch {
    // 静默忽略，首次无历史记录时保持空态
  }
});

onUnmounted(() => {
  activeAbortController?.abort();
  activeAbortController = null;
});
</script>

<style scoped>
.chat-page {
  display: flex;
  flex-direction: column;
  height: 100vh;
  background: var(--wm-bg-page);
}

.stream-cursor {
  display: inline-block;
  width: 2px;
  height: 14px;
  margin-left: 2px;
  vertical-align: -2px;
  background: var(--wm-primary, #ff6a00);
  animation: stream-blink 0.9s steps(1) infinite;
}

@keyframes stream-blink {
  0%, 49% { opacity: 1; }
  50%, 100% { opacity: 0; }
}

.stream-status-foot {
  margin-top: 6px;
  font-size: 11px;
  color: var(--wm-text-3);
}

.chat-nav-right {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.nav-ann-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  border: none;
  background: rgba(255, 106, 0, 0.1);
  color: #c2410c;
  font-size: 12px;
  font-weight: 600;
  padding: 4px 8px;
  border-radius: 999px;
  cursor: pointer;
}

.nav-ann-badge {
  position: absolute;
  top: -5px;
  right: -5px;
  min-width: 15px;
  height: 15px;
  padding: 0 4px;
  border-radius: 999px;
  background: #ff3b30;
  color: #fff;
  font-size: 10px;
  font-weight: 700;
  line-height: 15px;
  text-align: center;
}

.nav-clear-btn {
  border: none;
  background: transparent;
  color: var(--wm-text-3);
  font-size: 13px;
  cursor: pointer;
  padding: 4px 6px;
}

.chat-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: var(--wm-space-3);
}

.chat-hero {
  display: flex;
  align-items: center;
  gap: var(--wm-space-3);
  margin-bottom: var(--wm-space-3);
  padding: var(--wm-space-4);
  background: var(--wm-bg-card);
  border-radius: var(--wm-radius-lg);
  box-shadow: var(--wm-shadow-1);
}

.chat-hero-icon {
  flex: 0 0 40px;
  width: 40px;
  height: 40px;
  display: grid;
  place-items: center;
  border-radius: var(--wm-radius-full);
  background: var(--wm-primary-50);
  color: var(--wm-primary);
}

.chat-hero-text {
  flex: 1;
  min-width: 0;
}

.chat-hero-title {
  font-size: var(--wm-font-lg);
  font-weight: 600;
  line-height: var(--wm-leading-tight);
  color: var(--wm-text-1);
}

.chat-hero-sub {
  margin-top: var(--wm-space-1);
  font-size: var(--wm-font-sm);
  color: var(--wm-text-3);
}

.quick-prompts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: var(--wm-space-3);
}

.quick-chip {
  border: 1px solid var(--wm-border);
  background: var(--wm-bg-card);
  color: var(--wm-text-2);
  border-radius: 999px;
  padding: 6px 12px;
  font-size: 12px;
  cursor: pointer;
  box-shadow: var(--wm-shadow-1);
}

.msg-list {
  display: flex;
  flex-direction: column;
  gap: var(--wm-space-3);
}

.message {
  display: flex;
  align-items: flex-start;
  gap: var(--wm-space-2);
  min-width: 0;
}

.message.user {
  justify-content: flex-end;
}

.message.assistant {
  justify-content: flex-start;
}

.msg-stack {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-width: 86%;
  min-width: 0;
}

.message.user .msg-stack {
  align-items: flex-end;
}

.message.assistant .msg-stack {
  align-items: flex-start;
}

.bubble-avatar {
  flex: 0 0 28px;
  width: 28px;
  height: 28px;
  margin-top: 2px;
  display: grid;
  place-items: center;
  border-radius: var(--wm-radius-full);
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  box-shadow: 0 1px 3px rgba(255, 59, 48, 0.12);
}

.bubble {
  padding: 11px 14px;
  border-radius: 18px;
  font-size: 14px;
  line-height: 1.62;
  word-break: break-word;
}

.user-bubble {
  background: var(--wm-primary);
  color: #fff;
  white-space: pre-wrap;
  border-bottom-right-radius: 6px;
  box-shadow: var(--wm-shadow-primary);
}

.assistant-bubble {
  background: var(--wm-bg-card);
  color: var(--wm-text-2);
  border: 0.5px solid var(--wm-border);
  border-bottom-left-radius: 6px;
  box-shadow: var(--wm-shadow-1);
}

/* Markdown 富文本气泡排版 */
.markdown-body :deep(.md-p) {
  margin: 0;
}

.markdown-body :deep(.md-p + .md-p),
.markdown-body :deep(.md-p + .md-ol),
.markdown-body :deep(.md-p + .md-ul),
.markdown-body :deep(.md-ol + .md-p),
.markdown-body :deep(.md-ul + .md-p),
.markdown-body :deep(.md-h + .md-p),
.markdown-body :deep(.md-h + .md-ol),
.markdown-body :deep(.md-h + .md-ul) {
  margin-top: 8px;
}

.markdown-body :deep(.md-h) {
  margin: 4px 0 0;
  font-size: 14.5px;
  font-weight: 600;
  color: var(--wm-text-1);
  line-height: 1.4;
}

.markdown-body :deep(strong) {
  font-weight: 600;
  color: var(--wm-text-1);
}

.markdown-body :deep(.md-price) {
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  color: var(--wm-primary-dark);
}

.markdown-body :deep(.md-ol) {
  list-style: none;
  margin: 0;
  padding: 2px 0;
  display: flex;
  flex-direction: column;
}

.markdown-body :deep(.md-li) {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 7px 0;
  border-bottom: 0.5px solid var(--wm-hairline);
}

.markdown-body :deep(.md-li:first-child) {
  padding-top: 2px;
}

.markdown-body :deep(.md-li:last-child) {
  padding-bottom: 2px;
  border-bottom: none;
}

.markdown-body :deep(.md-li-num) {
  flex: 0 0 18px;
  width: 18px;
  height: 18px;
  margin-top: 2px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 999px;
  background: var(--wm-primary-50);
  color: var(--wm-primary);
  font-size: 11px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.markdown-body :deep(.md-li-body) {
  flex: 1;
  min-width: 0;
}

.markdown-body :deep(.md-ul) {
  list-style: none;
  margin: 0;
  padding: 2px 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.markdown-body :deep(.md-li-bullet) {
  position: relative;
  padding-left: 14px;
}

.markdown-body :deep(.md-li-bullet::before) {
  content: '';
  position: absolute;
  left: 2px;
  top: 9px;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--wm-primary-light);
}

.markdown-body :deep(.md-code) {
  padding: 1px 5px;
  border-radius: 5px;
  background: var(--wm-bg-fill);
  color: var(--wm-text-1);
  font-size: 12.5px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}

.markdown-body :deep(.md-pre) {
  margin: 8px 0;
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--wm-bg-page);
  overflow-x: auto;
  font-size: 12px;
  line-height: 1.5;
}

.markdown-body :deep(.md-quote) {
  margin: 6px 0;
  padding: 6px 10px;
  border-left: 3px solid var(--wm-primary-200);
  background: var(--wm-primary-50);
  border-radius: 0 8px 8px 0;
  font-size: 13px;
  color: var(--wm-text-2);
}

.markdown-body :deep(.md-hr) {
  border: none;
  border-top: 0.5px solid var(--wm-border);
  margin: 8px 0;
}

.markdown-body :deep(.md-link) {
  color: var(--wm-primary);
  text-decoration: underline;
  text-underline-offset: 2px;
}

.bubble.typing {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: var(--wm-text-3);
  font-size: 13px;
}

.typing-dots {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}

.typing-dots i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--wm-primary);
  opacity: 0.35;
  animation: dotPulse 1.2s infinite ease-in-out;
}

.typing-dots i:nth-child(2) {
  animation-delay: 0.2s;
}

.typing-dots i:nth-child(3) {
  animation-delay: 0.4s;
}

@keyframes dotPulse {
  0%, 80%, 100% {
    opacity: 0.3;
    transform: scale(0.85);
  }
  40% {
    opacity: 1;
    transform: scale(1.1);
  }
}

.tool-trace {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.tool-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 3px 9px;
  border-radius: 999px;
  background: var(--wm-mint-bg);
  color: var(--wm-mint-text);
  font-size: 11px;
  font-weight: 500;
}

.tool-pill.fail {
  background: var(--wm-amber-bg);
  color: var(--wm-amber-text);
}

.confirm-card {
  width: 100%;
  max-width: 310px;
  padding: 12px 14px;
  background: var(--wm-amber-bg);
  border: 1px solid var(--wm-border);
  border-radius: var(--wm-radius-lg);
}

.confirm-title {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 13px;
  font-weight: 700;
  color: var(--wm-amber-text);
}

.confirm-text {
  margin: 6px 0 10px;
  font-size: 12px;
  color: var(--wm-text-2);
}

.confirm-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.confirm-done {
  font-size: 12px;
  color: var(--wm-text-3);
}

.chat-input {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: var(--wm-space-2);
  margin: 0 12px calc(12px + env(safe-area-inset-bottom));
  padding: 8px 10px;
  border-radius: 999px;
  background: var(--wm-glass-bg-strong);
  backdrop-filter: var(--wm-glass-blur);
  -webkit-backdrop-filter: var(--wm-glass-blur);
  border: var(--wm-glass-border);
  box-shadow: var(--wm-glass-highlight), var(--wm-glass-shadow);
}

.chat-field {
  flex: 1;
  min-width: 0;
  min-height: 38px;
  padding: 4px 12px;
  border-radius: var(--wm-radius-full);
  background: var(--wm-bg-fill) !important;
  font-size: var(--wm-font-md);
}

.chat-hero,
.assistant-bubble {
  border-radius: var(--wm-radius-lg) !important;
  border: 1px solid var(--wm-border);
}

@media (min-width: 768px) {
  .chat-body,
  .chat-input {
    width: min(860px, calc(100% - 32px));
    margin-left: auto;
    margin-right: auto;
  }
}

.send-text {
  margin-left: var(--wm-space-1);
  font-size: var(--wm-font-sm);
}

.chat-input :deep(.van-button) {
  min-height: var(--wm-tap-min);
}
</style>
