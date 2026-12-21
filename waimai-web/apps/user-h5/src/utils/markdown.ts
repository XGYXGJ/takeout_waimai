/**
 * 轻量级、零依赖且防 XSS 的客服消息 Markdown 渲染器。
 *
 * 特性：
 * 1. 先对全部原始文本做 HTML 实体转义，再做受控标签替换，杜绝 XSS 注入；
 * 2. 兼容大模型偶发把编号清单挤在同一行的输出（如 "1. **A** ... 2. **B** ..."），自动拆分为有序列表；
 * 3. 支持标题、加粗、斜体、删除线、行内代码、代码块、引用、分隔线、有序/无序列表、安全链接与金额高亮。
 */

function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

/**
 * 将挤在同一行的编号列表拆分成标准多行 Markdown 列表。
 * 例如：
 * "你最近有 5 笔订单： 1. **深海寿司**：... 2. **张记小厨**：... 需要我帮你查某笔订单吗？"
 */
function normalizeInlineNumberedList(text: string): string {
  return text
    .split('\n')
    .map((line) => {
      // 仅当同一行内至少出现 "1. " 与 "2. " 时触发拆分，避免误拆普通句子中的数字
      if (!/(?:^|[\s：:])1\.\s+/.test(line) || !/\s2\.\s+/.test(line)) {
        return line;
      }
      // 在 1. / 2. / 3. ... 前插入换行
      let out = line.replace(/([：:。！？!?\s])(\d{1,2}\.\s+)/g, (_m, sep, num) => {
        const cleanSep = sep === ' ' ? '' : sep;
        return `${cleanSep}\n${num}`;
      });
      // 若末尾紧跟一段收尾引导问句（常见于大模型在列表后追加的"需要我帮你..."），单独拆成尾段
      out = out.replace(
        /(\n\d{1,2}\.[^\n]+?)(?:\s+)(需要我|如需|请问|如果你|您是否|想了解|要我帮|还想)/g,
        '$1\n\n$2',
      );
      return out;
    })
    .join('\n');
}

function renderInline(escapedLine: string): string {
  const codeSlots: string[] = [];
  let s = escapedLine.replace(/`([^`\n]+)`/g, (_m, code) => {
    const idx = codeSlots.length;
    codeSlots.push(`<code class="md-code">${code}</code>`);
    return `\u0000CODE${idx}\u0000`;
  });

  // 安全链接：仅放行 http(s) 外链与单斜杠站内路径（明确拒绝 // 协议相对 URL 与 javascript: 等危险 scheme）
  s = s.replace(/\[([^\]]+)\]\(([^)\s]+(?:\([^)]*\))?)\)/g, (_m, label, url) => {
    const safeUrl = url.replace(/&amp;/g, '&').trim();
    if (/^https?:\/\//i.test(safeUrl)) {
      return `<a class="md-link" href="${escapeHtml(safeUrl)}" target="_blank" rel="noopener noreferrer">${label}</a>`;
    }
    if (/^\/(?!\/)/.test(safeUrl)) {
      return `<a class="md-link" href="${escapeHtml(safeUrl)}">${label}</a>`;
    }
    return label;
  });

  // 加粗、删除线、斜体
  s = s.replace(/\*\*([^*\n]+?)\*\*/g, '<strong>$1</strong>');
  s = s.replace(/__([^_\n]+?)__/g, '<strong>$1</strong>');
  s = s.replace(/~~([^~\n]+?)~~/g, '<del>$1</del>');
  s = s.replace(/(^|[^*])\*([^*\n]+?)\*(?!\*)/g, '$1<em>$2</em>');

  // 金额高亮（等宽数字，视觉更清晰）
  s = s.replace(/([¥￥]\s?\d+(?:\.\d{1,2})?)/g, '<span class="md-price">$1</span>');

  // 还原行内代码占位
  s = s.replace(/\u0000CODE(\d+)\u0000/g, (_m, idx) => codeSlots[Number(idx)] ?? '');
  return s;
}

export function renderMarkdown(raw: string): string {
  if (!raw) return '';

  // 1. 提取 fenced code blocks，避免内部内容被列表/段落解析
  const codeBlocks: string[] = [];
  const normalized = normalizeInlineNumberedList(raw.replace(/\r\n?/g, '\n').trim());
  const withPlaceholders = normalized.replace(/```([\w-]*)\n([\s\S]*?)```/g, (_m, _lang, code) => {
    const idx = codeBlocks.length;
    codeBlocks.push(`<pre class="md-pre"><code>${escapeHtml(code.replace(/\n$/, ''))}</code></pre>`);
    return `\n\u0000BLOCK${idx}\u0000\n`;
  });

  const lines = withPlaceholders.split('\n');
  const htmlParts: string[] = [];
  let inUl = false;
  let inOl = false;
  let paraLines: string[] = [];

  const flushPara = () => {
    if (!paraLines.length) return;
    htmlParts.push(`<p class="md-p">${paraLines.join('<br />')}</p>`);
    paraLines = [];
  };

  const closeLists = () => {
    if (inUl) {
      htmlParts.push('</ul>');
      inUl = false;
    }
    if (inOl) {
      htmlParts.push('</ol>');
      inOl = false;
    }
  };

  for (const rawLine of lines) {
    const trimmed = rawLine.trim();

    if (!trimmed) {
      flushPara();
      closeLists();
      continue;
    }

    const blockMatch = trimmed.match(/^\u0000BLOCK(\d+)\u0000$/);
    if (blockMatch) {
      flushPara();
      closeLists();
      htmlParts.push(codeBlocks[Number(blockMatch[1])] ?? '');
      continue;
    }

    if (/^([-*_]){3,}$/.test(trimmed)) {
      flushPara();
      closeLists();
      htmlParts.push('<hr class="md-hr" />');
      continue;
    }

    const headingMatch = trimmed.match(/^(#{1,4})\s+(.+)$/);
    if (headingMatch) {
      flushPara();
      closeLists();
      const level = Math.min(headingMatch[1].length + 2, 6);
      htmlParts.push(`<h${level} class="md-h">${renderInline(escapeHtml(headingMatch[2]))}</h${level}>`);
      continue;
    }

    const quoteMatch = trimmed.match(/^>\s?(.*)$/);
    if (quoteMatch) {
      flushPara();
      closeLists();
      htmlParts.push(`<blockquote class="md-quote">${renderInline(escapeHtml(quoteMatch[1]))}</blockquote>`);
      continue;
    }

    const olMatch = trimmed.match(/^(\d{1,2})\.\s+(.+)$/);
    if (olMatch) {
      flushPara();
      if (inUl) {
        htmlParts.push('</ul>');
        inUl = false;
      }
      if (!inOl) {
        htmlParts.push('<ol class="md-ol">');
        inOl = true;
      }
      htmlParts.push(
        `<li class="md-li"><span class="md-li-num">${olMatch[1]}</span><span class="md-li-body">${renderInline(escapeHtml(olMatch[2]))}</span></li>`,
      );
      continue;
    }

    const ulMatch = trimmed.match(/^[-*•]\s+(.+)$/);
    if (ulMatch) {
      flushPara();
      if (inOl) {
        htmlParts.push('</ol>');
        inOl = false;
      }
      if (!inUl) {
        htmlParts.push('<ul class="md-ul">');
        inUl = true;
      }
      htmlParts.push(`<li class="md-li-bullet">${renderInline(escapeHtml(ulMatch[1]))}</li>`);
      continue;
    }

    closeLists();
    paraLines.push(renderInline(escapeHtml(trimmed)));
  }

  flushPara();
  closeLists();

  return htmlParts.join('');
}
