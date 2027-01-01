// Thin wrappers around the Rust commands (src/*.rs). `invoke` sends a JSON message over Tauri's IPC and
// resolves with the command's return value; `listen` subscribes to events the Rust side emits.
import { icon } from './icons.js';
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

/** A dialog. `body` is a node; `buttons` = [{label, primary, danger, onclick (return false to keep open)}]. `onclose` runs
 * however it is closed (a button, Esc, a click outside). The focus stays inside while it is open and returns after. */
let opener = null, closed = null;
export function modal(title, body, buttons = [{ label: 'OK', primary: true }], onclose = null) {
  const m = $('#modal');
  if (m.classList.contains('on')) closeModal();
  opener = document.activeElement;
  closed = onclose;
  const box = h('div', { class: 'box glass', role: 'dialog', 'aria-modal': 'true', 'aria-label': title, tabindex: -1 }, h('div', { class: 'head' }, h('button', { class: 'icon back', 'aria-label': 'Back', title: 'Back (Esc)', onclick: () => closeModal() }, icon('back')), h('h3', {}, title)), h('div', { class: 'body' }, body),
    h('div', { class: 'actions' }, buttons.map(b => h('button', {
      class: 'btn' + (b.primary ? ' primary' : '') + (b.danger ? ' danger' : ''),
      onclick: async e => {
        e.currentTarget.disabled = true;   // a slow answer (adding a playlist) must not be asked for twice
        const btn = e.currentTarget;
        try { if ((await b.onclick?.()) !== false && box.isConnected) closeModal(); } finally { btn.disabled = false; }
      },
    }, b.label))));
  m.replaceChildren(box);
  m.classList.add('on');
  m.onmousedown = e => { if (e.target === m) closeModal(); };
  m.onkeydown = e => {
    if (e.key === 'Enter' && e.target.matches('input')) { e.preventDefault(); box.querySelector('.btn.primary')?.click(); }
    if (e.key !== 'Tab') return;
    const all = [...box.querySelectorAll('button, input, select, [tabindex="0"]')].filter(x => !x.disabled && x.offsetParent);
    if (!all.length) return;
    const edge = e.shiftKey ? all[0] : all[all.length - 1];
    if (document.activeElement === edge || !box.contains(document.activeElement)) { e.preventDefault(); (e.shiftKey ? all[all.length - 1] : all[0]).focus(); }
  };
  setTimeout(() => { if (box.isConnected && !box.contains(document.activeElement)) (box.querySelector('input') || box).focus(); }, 30);
  return box;
}
export function closeModal() {
  $('#modal').classList.remove('on');
  const f = closed, o = opener;
  closed = opener = null;
  if (o?.isConnected) o.focus({ preventScroll: true });
  f?.();
}

/** A yes/no question in the app's own dialog. Resolves true only for the button named `yes`. */
export function ask(title, text, yes, danger = true) {
  return new Promise(done => {
    let ok = false;
    modal(title, h('p', {}, text), [{ label: 'Cancel' }, { label: yes, primary: !danger, danger, onclick: () => { ok = true; } }], () => done(ok));
  });
}

export function ago(sec) {
  const d = Date.now() / 1000 - sec;
  const n = (v, unit) => `${v} ${unit}${v === 1 ? '' : 's'} ago`;
  if (d < 90) return 'just now';
  if (d < 3570) return n(Math.round(d / 60), 'minute');
  if (d < 84600) return n(Math.round(d / 3600), 'hour');
  return n(Math.round(d / 86400), 'day');
}

export const favicon = url => {
  try { return `https://www.google.com/s2/favicons?domain=${new URL(url).hostname}&sz=64`; } catch { return ''; }
};

/** The country the PC is set to ("IN"), for languages, events and catalog rows. */
export function region() {
  const r = pref('region', '') || (navigator.language.split('-')[1] || '');
  return r.toUpperCase();
}
