// In-app updates: the button in the title bar that shows when a newer version is out, and its dialog. The looking,
// downloading and installing is src/update.rs; it tells every change with an `update` event.
import { invoke, listen, h, $, toast, modal, closeModal } from './api.js';

export let state = { current: '', version: '', notes: '', size: 0, done: 0, phase: 'idle', error: '', skipped: false, downloads: 0 };
let shown = '';   // what the open dialog was drawn for, '' when it is closed

const percent = () => state.size ? Math.floor(state.done * 100 / state.size) : 0;
const mb = n => `${Math.round(n / 1e6)} MB`;
const face = () => [state.version, state.phase, state.error].join('|');

export async function init() {
  $('#tb-update').onclick = open;
  // listening has to be in place before the status is asked for, and an event is newer than the answer
  let told = false;
  await listen('update', s => { told = true; take(s); });
  const s = await invoke('update_status');
  if (!told) take(s);
}

function take(s) {
  if (!s) return;
  const before = state;
  state = s;
  const b = $('#tb-update');
  b.hidden = !s.version || (s.skipped && s.phase === 'idle');
  b.textContent = { idle: `Update to ${s.version}`, downloading: `Downloading ${percent()}%`, ready: 'Install update', installing: 'Installing…' }[s.phase];
  if (!shown) {
    if (before.phase === 'downloading' && s.phase === 'ready') toast(`Let's Play ${s.version} is ready to install`);
    if (before.phase === 'downloading' && s.phase === 'idle') toast(s.error);
  } else if (!s.version) closeModal();
  else if (shown !== face()) open();
  else progress();
}

function progress() {
  const bar = $('#modal .progress i');
  if (!bar) return;
  bar.style.width = percent() + '%';
  $('#modal .far').textContent = `${mb(state.done)} of ${mb(state.size)}`;
}

/** For Settings: what is known now. */
export const line = () => state.version ? `Version ${state.version} is out` : 'You are told here and at the top of the window when a new version is out';

/** The button in Settings: looks now, and opens the dialog when there is something. True when that changed what is known. */
export async function ask() {
  if (!state.version) {
    toast('Looking for updates…', 15000);
    try { take(await invoke('update_check')); } catch (e) { toast(String(e)); return false; }
    if (!state.version) { toast(`${state.current} is the newest version`); return false; }
    toast(`Version ${state.version} is out`);
    open();
    return true;
  }
  open();
  return false;
}

/** The release notes' Markdown as headings and bullets; anything else in it stays plain text. */
function notes(md) {
  const out = h('div', { class: 'notes' });
  for (const raw of md.split(/\r?\n/)) {
    const text = raw.replace(/^\s*(#{1,6}|[-*])\s+/, '').replace(/\*\*|`/g, '').replace(/\[([^\]]+)\]\([^)]*\)/g, '$1').trim();
    if (!text) continue;
    if (/^\s*#/.test(raw)) out.append(h('h4', {}, text));
    else if (/^\s*[-*]\s/.test(raw)) { if (out.lastChild?.tagName !== 'UL') out.append(h('ul')); out.lastChild.append(h('li', {}, text)); }
    else out.append(h('p', {}, text));
  }
  return out;
}

function open() {
  const s = state, stops = s.downloads ? ` ${s.downloads === 1 ? 'The download that is running stops' : `The ${s.downloads} downloads that are running stop`}.` : '';
  const say = {
    idle: `You have ${s.current}. The download is ${mb(s.size)}.`,
    downloading: 'You can close this and go on watching.',
    ready: `Let's Play closes, Windows asks for your permission, and the new version opens.${stops}`,
    installing: 'Let\'s Play closes now and opens again when it is done.',
  }[s.phase];
  const buttons = {
    idle: [
      { label: 'Skip this version', onclick: async () => { await invoke('update_skip', { version: s.version }); toast('You can still install it from Settings, Your data'); } },
      { label: 'Download', primary: true, onclick: () => { invoke('update_download'); return false; } }],
    downloading: [{ label: 'Close' }],
    ready: [{ label: 'Later' }, { label: 'Install and restart', primary: true, onclick: () => { invoke('update_install'); return false; } }],
    installing: [],
  }[s.phase];
  modal(`Let's Play ${s.version}`, h('div', {},
    s.error ? h('p', { class: 'wrong' }, s.error) : null,
    h('p', {}, say),
    s.phase === 'downloading' ? [h('div', { class: 'progress' }, h('i')), h('p', { class: 'far muted' })] : null,
    s.notes ? notes(s.notes) : null), buttons, () => { shown = ''; });
  shown = face();
  progress();
}
