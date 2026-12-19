// Read aggregate state only. Never capture text, credentials, cookies or request headers.
import { appendFileSync } from 'node:fs';

const seconds = Math.min(180, Math.max(0, Number(process.argv[2] || 0)));
const report = process.argv[3];
if (!process.env.TAVERN_ORIGIN) throw new Error('Set TAVERN_ORIGIN to the HTTPS origin of your test site.');
const origin = new URL(process.env.TAVERN_ORIGIN);
if (origin.protocol !== 'https:' || origin.username || origin.password) throw new Error('Use an HTTPS origin without credentials.');
const targets = await (await fetch('http://127.0.0.1:9226/json')).json();
const target = targets.find(t => {
  try { return t.type === 'page' && new URL(t.url).origin === origin.origin; }
  catch { return false; }
});
if (!target) throw new Error('The SillyTavern page is not open in this app.');
const ws = new WebSocket(target.webSocketDebuggerUrl);
await new Promise((resolve, reject) => { ws.addEventListener('open', resolve, { once: true }); ws.addEventListener('error', reject, { once: true }); });
let seq = 0;
const pending = new Map();
ws.addEventListener('message', e => {
  const msg = JSON.parse(e.data);
  if (msg.id && pending.has(msg.id)) { const p = pending.get(msg.id); pending.delete(msg.id); clearTimeout(p.timer); msg.error ? p.reject(new Error(msg.error.message)) : p.resolve(msg.result); }
});
function call(method, params) {
  return new Promise((resolve, reject) => {
    const id = ++seq;
    const timer = setTimeout(() => { pending.delete(id); reject(new Error('Debug request timed out')); }, 8000);
    pending.set(id, { resolve, reject, timer });
    ws.send(JSON.stringify({ id, method, params }));
  });
}
const expression = `(() => {
  const visible = e => !!e && getComputedStyle(e).display !== 'none' && getComputedStyle(e).visibility !== 'hidden' && e.getBoundingClientRect().width > 0 && e.getBoundingClientRect().height > 0;
  const messages = Array.from(document.querySelectorAll('#chat .mes'));
  const last = messages.at(-1);
  const lastAssistant = messages.filter(m => m.getAttribute('is_user') === 'false').at(-1);
  return {
    ready: document.readyState,
    loginForm: !!document.querySelector('#userHandle'),
    visibility: document.visibilityState,
    focused: document.hasFocus(),
    height: innerHeight,
    width: innerWidth,
    timeOrigin: performance.timeOrigin,
    chatCount: messages.length,
    lastMessageChars: last?.querySelector('.mes_text')?.innerText?.length || 0,
    reasoningChars: last?.querySelector('.mes_reasoning')?.innerText?.length || 0,
    lastAssistantChars: lastAssistant?.querySelector('.mes_text')?.innerText?.length || 0,
    lastAssistantReasoningChars: lastAssistant?.querySelector('.mes_reasoning')?.innerText?.length || 0,
    stopVisible: Array.from(document.querySelectorAll('#mes_stop, .mes_stop')).some(visible),
    lastIsUser: last?.getAttribute('is_user') === 'true',
    assistantCount: messages.filter(m => m.getAttribute('is_user') === 'false').length,
    connectionKnownOffline: /no connection|not connected|disconnected|未连接|无连接|未连线/i.test(document.querySelector('#online_status, #online_status_text')?.textContent || ''),
    sendDisabled: !!document.querySelector('#send_but')?.disabled,
    generationRequests: performance.getEntriesByType('resource').filter(e => {
      try { return new URL(e.name).pathname.endsWith('/generate'); } catch { return false; }
    }).slice(-3).map(e => ({ status: e.responseStatus || 0, durationMs: Math.round(e.duration), started: Math.round(performance.timeOrigin + e.startTime) })),
    errorToastCount: document.querySelectorAll('.toast-error').length,
    errorCategories: Array.from(document.querySelectorAll('.toast-error')).map(e => {
      const t = e.textContent || '';
      if (/401|403|unauthori|api.key|认证|密钥/i.test(t)) return 'authentication';
      if (/429|rate.limit|频率|频繁/i.test(t)) return 'rate-limit';
      if (/connect|network|fetch|timeout|连接|网络|超时/i.test(t)) return 'connection';
      if (/500|502|503|server|服务器/i.test(t)) return 'server';
      return 'other';
    })
  };
})()`;
try {
  const until = Date.now() + seconds * 1000;
  do {
    const reply = await call('Runtime.evaluate', { expression, returnByValue: true });
    if (reply.exceptionDetails) throw new Error('Could not evaluate aggregate page state.');
    const sample = { at: new Date().toISOString(), targetId: target.id, ...reply.result.value };
    const line = JSON.stringify(sample);
    console.log(line);
    if (report) appendFileSync(report, line + '\n');
    if (Date.now() >= until) break;
    await new Promise(resolve => setTimeout(resolve, 5000));
  } while (true);
} finally { ws.close(); }
