/**
 * Spring AI RAG Embeddable Chat Widget (WP7)
 * Zero-dependency Shadow DOM widget. Mounts cleanly on any website via:
 * <script src="https://your-rag-host/webui/widget.js" data-widget-key="wgt_xxx" data-api-base="https://your-rag-host"></script>
 */
(function () {
  if (typeof window === 'undefined' || typeof document === 'undefined') return;
  const currentScript = document.currentScript;
  if (!currentScript) return;

  const widgetKey = currentScript.getAttribute('data-widget-key') || '';
  const apiBase = (currentScript.getAttribute('data-api-base') || window.location.origin).replace(/\/+$/, '');
  if (!widgetKey) return;

  const host = document.createElement('div');
  host.setAttribute('data-spring-ai-rag-widget', widgetKey);
  document.body.appendChild(host);

  const shadow = host.attachShadow({ mode: 'open' });
  shadow.innerHTML = `
    <style>
      :host { all: initial; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; }
      .fab { position: fixed; right: 20px; bottom: 20px; z-index: 2147483000; border: 0; border-radius: 999px;
             padding: 12px 18px; background: #1d4ed8; color: #fff; font-size: 14px; font-weight: 600; cursor: pointer;
             box-shadow: 0 8px 24px rgba(15, 23, 42, 0.25); }
      .panel { position: fixed; right: 20px; bottom: 76px; z-index: 2147483000; width: 360px; max-width: calc(100vw - 32px);
               height: 520px; max-height: calc(100vh - 100px); background: #fff; color: #0f172a; border-radius: 14px;
               border: 1px solid #e2e8f0; box-shadow: 0 16px 40px rgba(15, 23, 42, 0.2); display: none; flex-direction: column; overflow: hidden; }
      .panel.open { display: flex; }
      .header { padding: 12px 14px; background: #0f172a; color: #fff; display: flex; justify-content: space-between; align-items: center; }
      .disclaimer { padding: 6px 12px; font-size: 11px; background: #f8fafc; color: #475569; border-bottom: 1px solid #e2e8f0; }
      .messages { flex: 1; overflow-y: auto; padding: 12px; display: flex; flex-direction: column; gap: 10px; }
      .msg { padding: 8px 11px; border-radius: 10px; font-size: 13px; line-height: 1.5; white-space: pre-wrap; max-width: 88%; }
      .msg.user { align-self: flex-end; background: #1d4ed8; color: #fff; }
      .msg.bot { align-self: flex-start; background: #f1f5f9; color: #0f172a; }
      .form { display: flex; gap: 8px; padding: 10px; border-top: 1px solid #e2e8f0; }
      .input { flex: 1; border: 1px solid #cbd5e1; border-radius: 8px; padding: 8px 10px; font-size: 13px; }
      .send { border: 0; border-radius: 8px; padding: 8px 14px; background: #1d4ed8; color: #fff; font-size: 13px; cursor: pointer; }
      .send:disabled { opacity: 0.5; cursor: not-allowed; }
    </style>
    <button class="fab" type="button" aria-label="Open AI Digital Twin Chat">AI 智囊</button>
    <section class="panel" role="dialog" aria-label="Digital Twin Chat">
      <header class="header"><strong class="title">AI Digital Twin</strong><button class="close" type="button" aria-label="Close" style="background:none;border:0;color:#fff;cursor:pointer;font-size:16px;">×</button></header>
      <div class="disclaimer">AI 数字分身回复，仅供参考，不代表本人实时意见。</div>
      <div class="messages" role="log" aria-live="polite"></div>
      <form class="form"><input class="input" type="text" placeholder="输入你的问题..." required /><button class="send" type="submit">发送</button></form>
    </section>
  `;

  const fab = shadow.querySelector('.fab');
  const panel = shadow.querySelector('.panel');
  const closeBtn = shadow.querySelector('.close');
  const titleEl = shadow.querySelector('.title');
  const disclaimerEl = shadow.querySelector('.disclaimer');
  const messagesEl = shadow.querySelector('.messages');
  const form = shadow.querySelector('.form');
  const input = shadow.querySelector('.input');
  const sendBtn = shadow.querySelector('.send');
  let sessionId = '';
  let configLoaded = false;

  function appendMsg(role, text) {
    const div = document.createElement('div');
    div.className = 'msg ' + role;
    div.textContent = text;
    messagesEl.appendChild(div);
    messagesEl.scrollTop = messagesEl.scrollHeight;
  }

  async function ensureConfig() {
    if (configLoaded) return;
    configLoaded = true;
    try {
      const res = await fetch(`${apiBase}/public/widgets/${encodeURIComponent(widgetKey)}/config`);
      if (!res.ok) return;
      const cfg = await res.json();
      if (cfg.displayName) titleEl.textContent = cfg.displayName;
      if (cfg.disclaimerText) disclaimerEl.textContent = cfg.disclaimerText;
      if (cfg.welcomeMessage) appendMsg('bot', cfg.welcomeMessage);
    } catch (_) {
      // Keep default fallback copy
    }
  }

  fab.addEventListener('click', () => {
    panel.classList.toggle('open');
    if (panel.classList.contains('open')) ensureConfig();
  });
  closeBtn.addEventListener('click', () => panel.classList.remove('open'));

  form.addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const message = input.value.trim();
    if (!message) return;
    input.value = '';
    appendMsg('user', message);
    sendBtn.disabled = true;
    try {
      const res = await fetch(`${apiBase}/public/widgets/${encodeURIComponent(widgetKey)}/chat`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ message, sessionId: sessionId || undefined }),
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        appendMsg('bot', `请求受限 (${res.status}): ${data.error || '请稍后再试'}`);
      } else {
        if (data.sessionId) sessionId = data.sessionId;
        appendMsg('bot', data.answer || '');
      }
    } catch (_) {
      appendMsg('bot', '网络异常，请稍后再试。');
    } finally {
      sendBtn.disabled = false;
    }
  });
})();
