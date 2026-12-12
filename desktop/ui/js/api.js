// Thin wrappers around the Rust commands (src/*.rs). `invoke` sends a JSON message over Tauri's IPC and
// resolves with the command's return value; `listen` subscribes to events the Rust side emits.
const T = window.__TAURI__;
export const invoke = (cmd, args = {}) => T.core.invoke(cmd, args);
export const listen = (ev, fn) => T.event.listen(ev, e => fn(e.payload));
export const openExternal = url => T.opener.openUrl(url);

export let prefs = {};
export async function loadPrefs() { prefs = await invoke('prefs_get'); return prefs; }
export function pref(key, def) { return key in prefs ? prefs[key] : def; }
export async function setPref(key, value) { prefs[key] = value; await invoke('prefs_set', { key, value }); }

/** GET/POST through Rust (no CORS, cached on disk, through WARP when on). Returns text. */
export async function http(url, { method = 'GET', headers = {}, body = null, cache = 0 } = {}) {
  const r = await invoke('http', { req: { url, method, headers, body, cacheSecs: cache } });
  if (r.status >= 400) throw new Error(`HTTP ${r.status}`);
  return r.text;
}
export async function json(url, opts = {}) {
  return JSON.parse(await http(url, opts));
}

// ---- small DOM helpers ----
export const $ = (sel, root = document) => root.querySelector(sel);
export function h(tag, attrs = {}, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v == null || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k === 'style' && typeof v === 'object') Object.assign(el.style, v);
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (k === 'html') el.innerHTML = v;
    else el.setAttribute(k, v === true ? '' : v);
  }
  for (const k of kids.flat()) if (k != null && k !== false) el.append(k.nodeType ? k : document.createTextNode(k));
  return el;
}
export const esc = s => String(s ?? '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

let toastTimer;
export function toast(text, ms = 3500) {
  const t = $('#toast');
  t.textContent = text;
  t.classList.add('on');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => t.classList.remove('on'), ms);
}

/** A dialog. `body` is a node; `buttons` = [{label, primary, onclick (return false to keep open)}]. */
export function modal(title, body, buttons = [{ label: 'OK', primary: true }]) {
  const m = $('#modal');
  const box = h('div', { class: 'box' }, h('h3', {}, title), body,
    h('div', { class: 'actions' }, buttons.map(b => h('button', {
      class: 'btn' + (b.primary ? ' primary' : ''),
      onclick: async () => { if ((await b.onclick?.()) !== false) closeModal(); },
    }, b.label))));
  m.replaceChildren(box);
  m.classList.add('on');
  m.onclick = e => { if (e.target === m) closeModal(); };
  setTimeout(() => box.querySelector('input')?.focus(), 50);
  return box;
}
export function closeModal() { $('#modal').classList.remove('on'); }

export function ago(sec) {
  const d = Date.now() / 1000 - sec;
  if (d < 90) return 'just now';
  if (d < 3600) return `${Math.round(d / 60)} minutes ago`;
  if (d < 86400) return `${Math.round(d / 3600)} hours ago`;
  return `${Math.round(d / 86400)} days ago`;
}

export const favicon = url => {
  try { return `https://www.google.com/s2/favicons?domain=${new URL(url).hostname}&sz=64`; } catch { return ''; }
};

/** The country the PC is set to ("IN"), for languages, events and catalog rows. */
export function region() {
  const r = pref('region', '') || (navigator.language.split('-')[1] || '');
  return r.toUpperCase();
}
