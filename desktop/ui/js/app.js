// AnantPlay for Windows: the screens (port of Home.java, TitleActivity, SearchActivity, IptvActivity, SourcesActivity,
// DownloadsActivity). One page, a sidebar like the TV app, and a router that redraws #main.
import { invoke, listen, loadPrefs, pref, setPref, h, $, toast, modal, closeModal, ago, favicon, region, openExternal } from './api.js';
import * as cat from './catalog.js';
import * as watch from './watch.js';
import * as sync from './sync.js';
import * as stalker from './stalker.js';

const ICON = {
  search: 'M15.5 14h-.79l-.28-.27A6.47 6.47 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14',
  home: 'M10 20v-6h4v6h5v-8h3L12 3 2 12h3v8z',
  movies: 'M18 4l2 4h-3l-2-4h-2l2 4h-3l-2-4H8l2 4H7L5 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V4z',
  tv: 'M21 3H3c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h5v2h8v-2h5c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2m0 14H3V5h18z',
  sports: 'M19 5h-2V3H7v2H5c-1.1 0-2 .9-2 2v1c0 2.55 1.92 4.63 4.39 4.94A5.01 5.01 0 0 0 11 15.9V19H7v2h10v-2h-4v-3.1a5.01 5.01 0 0 0 3.61-2.96C19.08 12.63 21 10.55 21 8V7c0-1.1-.9-2-2-2M5 8V7h2v3.82C5.84 10.4 5 9.3 5 8m14 0c0 1.3-.84 2.4-2 2.82V7h2z',
  anime: 'M19 9l1.25-2.75L23 5l-2.75-1.25L19 1l-1.25 2.75L15 5l2.75 1.25zm-7.5.5L9 4 6.5 9.5 1 12l5.5 2.5L9 20l2.5-5.5L17 12zM19 15l-1.25 2.75L15 19l2.75 1.25L19 23l1.25-2.75L23 19l-2.75-1.25z',
  iptv: 'M7.76 16.24C6.67 15.16 6 13.66 6 12s.67-3.16 1.76-4.24l1.42 1.42C8.45 9.9 8 10.9 8 12s.45 2.1 1.17 2.83zm8.48 0C17.33 15.16 18 13.66 18 12s-.67-3.16-1.76-4.24l-1.42 1.42C15.55 9.9 16 10.9 16 12s-.45 2.1-1.17 2.83zM12 10c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2m8 2c0 2.21-.9 4.21-2.35 5.65l1.42 1.42C20.88 17.26 22 14.76 22 12s-1.12-5.26-2.93-7.07l-1.42 1.42A7.94 7.94 0 0 1 20 12M6.35 6.35 4.93 4.93C3.12 6.74 2 9.24 2 12s1.12 5.26 2.93 7.07l1.42-1.42C4.9 16.21 4 14.21 4 12s.9-4.21 2.35-5.65',
  shield: 'M12 1 3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5zm-2 16-4-4 1.41-1.41L10 14.17l6.59-6.59L18 9z',
  settings: 'M19.14 12.94c.04-.3.06-.61.06-.94s-.02-.64-.07-.94l2.03-1.58a.49.49 0 0 0 .12-.61l-1.92-3.32a.49.49 0 0 0-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54a.48.48 0 0 0-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96a.48.48 0 0 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58a.49.49 0 0 0-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6',
  download: 'M5 20h14v-2H5zM19 9h-4V3H9v6H5l7 7z',
  play: 'M8 5v14l11-7z',
  heart: 'M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54z',
};
const svg = (name, cls = '') => { const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg'); s.setAttribute('viewBox', '0 0 24 24'); if (cls) s.setAttribute('class', cls); s.innerHTML = `<path d="${ICON[name]}"/>`; return s; };

const main = () => $('#main');
let route = { name: 'home', arg: null };
const stack = [];

// ---------------------------------------------------------------- router

// Every screen you open goes on a stack, with where it was scrolled to; Back (the ‹ in the title bar, Esc, Alt+←,
// the mouse's back button) returns to the one before, scrolled where you left it. `back: true` redraws in place
// (chips, refreshes) without adding a step.
const sameRoute = (a, b) => a.name === b.name && JSON.stringify(a.arg ?? null) === JSON.stringify(b.arg ?? null);
let drawing = 0;

export async function go(name, arg, { back = false, refreshOnly = false, scroll = 0 } = {}) {
  if (refreshOnly) {
    if (['home', 'title', 'downloads'].includes(route.name)) return go(route.name, route.arg, { back: true, scroll: main().scrollTop });
    return;
  }
  const next = { name, arg };
  if (!back && !sameRoute(next, route)) {
    stack.push({ ...route, scroll: main().scrollTop });
    if (stack.length > 50) stack.shift();
  }
  route = next;
  document.querySelectorAll('.nav[data-route]').forEach(b => b.classList.toggle('on', b.dataset.route === name));
  window.dispatchEvent(new CustomEvent('ap-nav', { detail: { canBack: stack.length > 0 } }));
  const m = main();
  const n = ++drawing;
  m.replaceChildren(h('div', { class: 'spinner' }));
  m.style.scrollBehavior = 'auto';
  m.scrollTop = 0;
  try { await (VIEWS[name] || VIEWS.home)(arg); }
  catch (e) { console.error(e); m.replaceChildren(h('div', { class: 'empty' }, 'Something went wrong: ' + e)); }
  if (n === drawing && scroll) m.scrollTop = scroll;
  m.style.scrollBehavior = '';
}
export function goBack() {
  if ($('#modal').classList.contains('on')) return closeModal();
  const r = stack.pop();
  if (r) go(r.name, r.arg, { back: true, scroll: r.scroll || 0 });
  else window.dispatchEvent(new CustomEvent('ap-nav', { detail: { canBack: false } }));
}

// ---------------------------------------------------------------- scrollers
// Scroll bars are hidden everywhere, so a row of posters or chips that is wider than the window gets fades at its
// cut-off edges, ‹ › buttons on hover, and the mouse wheel scrolls it sideways.
function scroller(el) {
  if (el.__scroller) return;
  el.__scroller = true;
  const wrap = h('div', { class: 'scroller' + (el.classList.contains('chips') ? ' for-chips' : '') });
  el.replaceWith(wrap);
  const left = h('button', { class: 'nudge left', title: 'Scroll left', tabindex: -1, onclick: () => el.scrollBy({ left: -el.clientWidth * 0.8, behavior: 'smooth' }) }, '‹');
  const right = h('button', { class: 'nudge right', title: 'Scroll right', tabindex: -1, onclick: () => el.scrollBy({ left: el.clientWidth * 0.8, behavior: 'smooth' }) }, '›');
  wrap.append(el, left, right);
  const update = () => {
    const max = el.scrollWidth - el.clientWidth;
    wrap.classList.toggle('more-left', el.scrollLeft > 4);
    wrap.classList.toggle('more-right', el.scrollLeft < max - 4);
  };
  el.addEventListener('scroll', update, { passive: true });
  wrap.addEventListener('wheel', e => {   // on the wrapper, so it works over the ‹ › buttons too
    if (Math.abs(e.deltaY) <= Math.abs(e.deltaX) || el.scrollWidth <= el.clientWidth) return;
    const max = el.scrollWidth - el.clientWidth;
    if ((e.deltaY < 0 && el.scrollLeft <= 0) || (e.deltaY > 0 && el.scrollLeft >= max)) return;   // at the end: the page scrolls on
    e.preventDefault();
    el.scrollLeft += e.deltaY;
  }, { passive: false });
  const on = el.querySelector('.chip.on');   // a redrawn chip row opens on the picked chip, not at the start
  if (on && on.offsetLeft + on.offsetWidth > el.clientWidth) {
    el.style.scrollBehavior = 'auto';
    el.scrollLeft = on.offsetLeft - (el.clientWidth - on.offsetWidth) / 2;
    el.style.scrollBehavior = '';
  }
  new ResizeObserver(update).observe(el);
  new MutationObserver(update).observe(el, { childList: true });
  update();
}
new MutationObserver(() => document.querySelectorAll('#main .row, #main .chips').forEach(scroller))
  .observe(document.getElementById('main'), { childList: true, subtree: true });

// ---------------------------------------------------------------- cards

function posterCard(t) {
  return h('div', { class: 'poster', tabindex: 0, onclick: () => go('title', t), onkeydown: e => e.key === 'Enter' && go('title', t) },
    h('div', { class: 'img', style: { backgroundImage: t.poster ? `url("${t.poster}")` : '' } }, t.poster ? null : h('div', { class: 'letter' }, t.name)),
    h('div', { class: 'name' }, t.name),
    h('div', { class: 'sub' }, h('span', {}, t.year), t.rating ? h('span', {}, '★ ' + t.rating) : null));
}

function siteCard(s, onclick = () => watch.openSite(s)) {
  const letter = h('div', { class: 'ico' }, (s.name || '?')[0].toUpperCase());
  const img = h('img', { src: favicon(s.url), onerror: e => e.target.replaceWith(letter) });
  return h('div', { class: 'site', tabindex: 0, onclick, oncontextmenu: e => { e.preventDefault(); siteMenu(s); } }, img,
    h('div', {}, h('b', {}, s.name), h('small', {}, s.tags?.length ? s.tags.join(' · ') : s.url.replace(/^https?:\/\//, '')),
      s.linked ? h('span', { class: 'badge' }, 'Opens the title') : s.cloudflare ? h('span', { class: 'badge muted' }, 'Human check first') : null,
      stat(s)));
}

/** "Worked 9 of 10 · ~4 s" from what the app learned about the site (watch.scores). */
function stat(s) {
  const sc = watch.scores[s.key];
  if (!sc || sc.rate == null) return null;
  const secs = sc.avgMs ? ` · ~${Math.max(1, Math.round(sc.avgMs / 1000))} s` : '';
  return h('span', { class: 'stat ' + (sc.rate >= 70 ? 'good' : sc.rate >= 40 ? 'mid' : 'bad'), title: 'How often this site started a video lately, and how fast' }, `${sc.rate}% worked${secs}`);
}

function siteMenu(s) {
  const mirrors = s.mirrors || [];
  modal(s.name, h('div', { class: 'list' },
    h('div', { class: 'item', onclick: () => { closeModal(); watch.openSite(s); } }, h('div', { class: 'grow' }, h('b', {}, 'Open'), h('small', {}, s.url))),
    mirrors.map(m => h('div', { class: 'item', onclick: () => { closeModal(); watch.openSite({ ...s, url: m }); } }, h('div', { class: 'grow' }, h('b', {}, 'Open mirror'), h('small', {}, m)))),
    h('div', { class: 'item', onclick: async () => { await invoke('my_site_remove', { url: s.url }); closeModal(); go(route.name, route.arg, { back: true }); } }, h('div', { class: 'grow' }, h('b', {}, 'Remove (if you added it)')))),
    [{ label: 'Close' }]);
}

function cwCard(e) {
  const card = h('div', { class: 'cw', tabindex: 0, style: { backgroundImage: e.image ? `url("${e.image}")` : '' }, onclick: () => resume(e) },
    h('button', { class: 'x', title: 'Remove', onclick: async ev => { ev.stopPropagation(); await invoke('history_remove', { title: e.title }); card.remove(); } }, '✕'),
    h('div', {}, h('b', {}, e.title), h('small', {}, [e.episode, e.site, ago(e.time)].filter(Boolean).join(' · ')),
      e.dur > 0 && !e.done ? h('div', { class: 'bar' }, h('i', { style: { width: `${Math.round(100 * e.pos / e.dur)}%` } })) : null));
  return card;
}

async function resume(e) {
  if (e.id) {
    const t = pref('titles', {})[e.id];
    if (t) return go('title', { ...t, poster: t.poster, name: t.name });
  }
  if (e.url) return invoke('open_site', { url: e.url, ctx: { site: e.site, siteUrl: e.siteUrl, title: e.title, image: e.image } });
  if (e.stream) return invoke('play_stream', { req: { url: e.stream, title: e.title, image: e.image, start: -1 } });
}

function rowOf(title, items, sub) {
  if (!items.length) return null;
  return [h('h2', {}, title, sub ? h('small', {}, sub) : null), h('div', { class: 'row' }, items)];
}

function noSources() {
  return h('div', { class: 'empty' },
    h('div', {}, 'AnantPlay ships with no sites or channels. Add a source to get streaming sites, TV channels and title links.'),
    h('button', { class: 'btn primary', onclick: addDefaultIndex }, 'Add the AnantPlay index'),
    ' ', h('button', { class: 'btn', onclick: () => go('settings', 'sources') }, 'Settings → Sources'));
}

async function addDefaultIndex() {
  const v = await invoke('sources_view');
  toast('Downloading the source lists…', 8000);
  try { await invoke('index_add', { url: v.default_index, addDefaults: true }); await watch.loadSites(); toast('Sources added'); go(route.name, route.arg, { back: true }); }
  catch (e) { toast(String(e)); }
}

// ---------------------------------------------------------------- views

const VIEWS = {
  async home() {
    const [hist, top] = await Promise.all([invoke('history_list'), cat.catalog('movie')]);
    await watch.loadSites();
    const m = main();
    m.replaceChildren();
    // the row on top: newest popular titles, five of them, changing every 8 s
    const heroes = top.filter(t => t.background).slice(0, 5);
    if (heroes.length) {
      const hero = h('div', { class: 'hero' });
      let i = 0;
      const show = () => {
        const t = heroes[i];
        hero.style.backgroundImage = `url("${t.background}")`;
        hero.replaceChildren(h('h1', {}, t.name), h('div', { class: 'meta' }, h('span', {}, t.year), t.rating ? h('span', {}, '★ ' + t.rating) : null, h('span', {}, t.genres)),
          h('p', {}, t.overview), h('div', {}, h('button', { class: 'play', title: 'Watch', onclick: () => go('title', t) }, svg('play'))),
          h('div', { class: 'dots' }, heroes.map((_, j) => h('i', { class: j === i ? 'on' : '', onclick: () => { i = j; show(); } }))));
      };
      show();
      const timer = setInterval(() => { if (!document.body.contains(hero)) return clearInterval(timer); i = (i + 1) % heroes.length; show(); }, 8000);
      m.append(hero);
    }
    const cw = hist.filter(e => !e.done || e.id).slice(0, 20);
    m.append(...(rowOf('Continue watching', cw.map(cwCard)) || []));
    const favs = pref('favorites', []);
    m.append(...(rowOf('My list', favs.map(posterCard)) || []));
    if (!watch.siteData.rows.length) m.append(noSources());
    m.append(...(rowOf('Movies', top.slice(0, 20).map(posterCard), 'Popular') || []));
    const series = await cat.catalog('series');
    m.append(...(rowOf('TV shows', series.slice(0, 20).map(posterCard), 'Popular') || []));
    const anime = await cat.anime('trending');
    m.append(...(rowOf('Anime', anime.slice(0, 20).map(posterCard), 'Trending') || []));
    for (const r of watch.siteData.rows) m.append(...(rowOf(r.cat + ' sites', r.sites.slice(0, 14).map(s => siteCard(s))) || []));
  },

  async movies(arg) { return tab('movie', 'Movies', arg); },
  async tv(arg) { return tab('series', 'TV', arg); },

  async anime(kind = 'trending') {
    await watch.loadSites();
    const m = main();
    m.replaceChildren();
    const sites = watch.siteData.rows.find(r => r.cat === 'Anime')?.sites || [];
    if (sites.length) m.append(h('div', { class: 'row' }, sites.slice(0, 14).map(s => siteCard(s))));
    const kinds = { trending: 'Trending', popular: 'Popular', airing: 'Airing' };
    m.append(h('div', { class: 'chips' }, Object.entries(kinds).map(([k, l]) => h('button', { class: 'chip' + (k === kind ? ' on' : ''), onclick: () => go('anime', k, { back: true }) }, l))));
    const grid = h('div', { class: 'grid' });
    m.append(grid);
    await pagedGrid(grid, skip => cat.anime(kind, skip));
  },

  async sports() {
    await watch.loadSites();
    const m = main();
    m.replaceChildren();
    const sites = watch.siteData.rows.filter(r => r.cat === 'Sports' || r.cat === 'Live TV');
    const events = await invoke('events');
    const now = Date.now() / 1000;
    const reg = region();
    const list = [];
    for (const f of events) for (const e of f.events || []) {
      if (!e.title || !e.start || e.end <= now || !(e.links || []).length) continue;
      let score = 1 + (e.popularity || 0);
      if ((e.countries || []).some(c => c.toUpperCase() === reg)) score *= 2;
      const mine = (f.favorites || {})[reg] || [];
      const j = mine.indexOf(e.sport);
      if (j >= 0) score += 1e9 * (10 - Math.min(j, 9));
      list.push({ ...e, score });
    }
    list.sort((a, b) => (b.start <= now) - (a.start <= now) || b.score - a.score || a.start - b.start);
    if (list.length) {
      m.append(h('h2', {}, 'Live and coming up'));
      m.append(h('div', { class: 'list' }, list.slice(0, 60).map(e => h('div', { class: 'item', onclick: () => pickLink(e) },
        e.logos?.[0] ? h('img', { src: e.logos[0] }) : h('div', { class: 'ico' }, (e.sport || '?')[0]),
        h('div', { class: 'grow event' }, h('div', { class: 'grow' }, h('b', {}, e.title), h('small', {}, [e.sport, e.league, new Date(e.start * 1000).toLocaleString([], { weekday: 'short', hour: '2-digit', minute: '2-digit' })].filter(Boolean).join(' · ')))),
        e.start <= now ? h('span', { class: 'live' }, 'LIVE') : null))));
    }
    for (const r of sites) m.append(...(rowOf(r.cat, r.sites.map(s => siteCard(s))) || []));
    if (!list.length && !sites.length) m.append(noSources());
  },

  async iptv(arg = {}) {
    const m = main();
    const v = await invoke('iptv');
    m.replaceChildren();
    if (!v.channels.length) {
      m.append(h('h1', {}, 'IPTV'), h('div', { class: 'empty' }, 'No channels yet. Add the AnantPlay index (free TV channels from iptv-org) or your own playlist, Xtream Codes or Stalker portal.'),
        h('button', { class: 'btn primary', onclick: addDefaultIndex }, 'Add the AnantPlay index'), ' ', h('button', { class: 'btn', onclick: addPlaylistDialog }, 'Add a playlist'));
      return;
    }
    const favs = new Set(pref('iptvFavs', []));
    const groups = new Map();
    const langs = new Map();
    for (const c of v.channels) {
      for (const g of c.groups) groups.set(g, (groups.get(g) || 0) + 1);
      for (const l of c.languages) langs.set(l, (langs.get(l) || 0) + 1);
    }
    let group = arg.group || (favs.size ? '★ Favorites' : 'All');
    let lang = arg.lang || '';
    let q = '';
    const box = h('div', { class: 'search-box' }, h('input', { placeholder: `Search ${v.channels.length} channels`, oninput: e => { q = e.target.value.toLowerCase(); draw(); } }),
      h('button', { class: 'btn', onclick: addPlaylistDialog }, '+ Playlist'));
    const chipRow = h('div', { class: 'chips' });
    const langRow = h('div', { class: 'chips', style: { marginTop: 0 } });
    const grid = h('div', { class: 'channels' });
    m.append(h('h1', {}, 'IPTV'), box, chipRow, langRow, grid);
    const chips = () => {
      const top = ['★ Favorites', 'All', ...[...groups.entries()].sort((a, b) => b[1] - a[1]).map(x => x[0])];
      chipRow.replaceChildren(...top.map(g => h('button', { class: 'chip' + (g === group ? ' on' : ''), onclick: () => { group = g; chips(); draw(); } }, g)));
      const ls = [...langs.entries()].sort((a, b) => b[1] - a[1]).slice(0, 40).map(x => x[0]);
      langRow.replaceChildren(...(ls.length ? ['', ...ls] : []).map(l => h('button', { class: 'chip' + (l === lang ? ' on' : ''), onclick: () => { lang = l; chips(); draw(); } }, l || 'Any language')));
    };
    const draw = () => {
      let list = v.channels.filter(c => (group === 'All' || (group === '★ Favorites' ? favs.has(c.url) : c.groups.includes(group))) && (!lang || c.languages.includes(lang)) && (!q || c.name.toLowerCase().includes(q)));
      grid.replaceChildren(...list.slice(0, 400).map(c => h('div', { class: 'item', onclick: () => playChannel(c) },
        c.logo ? h('img', { src: c.logo, loading: 'lazy', onerror: e => { e.target.style.visibility = 'hidden'; } }) : h('div', { class: 'ico' }, c.name[0]),
        h('div', { class: 'grow' }, h('b', {}, c.name), h('small', {}, [c.country, ...c.groups.slice(0, 2), ...c.languages.slice(0, 1)].filter(Boolean).join(' · '))),
        h('button', { class: 'fav' + (favs.has(c.url) ? ' on' : ''), title: 'Favorite', onclick: e => { e.stopPropagation(); favs.has(c.url) ? favs.delete(c.url) : favs.add(c.url); setPref('iptvFavs', [...favs]); e.target.classList.toggle('on'); } }, '♥'))));
      if (!list.length) grid.append(h('div', { class: 'empty' }, 'No channel here.'));
    };
    chips();
    draw();
  },

  async search(q = '') {
    const m = main();
    m.replaceChildren();
    const input = h('input', { placeholder: 'Titles, sites and channels', value: q });
    const out = h('div');
    let timer;
    input.oninput = () => { clearTimeout(timer); timer = setTimeout(() => run(input.value.trim()), 350); };
    m.append(h('div', { class: 'search-box' }, input), out);
    setTimeout(() => input.focus(), 30);
    const run = async query => {
      route.arg = query;
      if (query.length < 2) return out.replaceChildren();
      out.replaceChildren(h('div', { class: 'spinner' }));
      const [titles, iptv] = await Promise.all([cat.search(query), invoke('iptv')]);
      await watch.loadSites();
      const ql = query.toLowerCase();
      const sites = watch.siteData.rows.flatMap(r => r.sites).filter((s, i, a) => s.name.toLowerCase().includes(ql) && a.findIndex(x => x.url === s.url) === i);
      const chans = iptv.channels.filter(c => c.name.toLowerCase().includes(ql)).slice(0, 30);
      out.replaceChildren(
        ...(titles.length ? [h('div', { class: 'grid' }, titles.slice(0, 60).map(posterCard))] : []),
        ...(rowOf('Sites', sites.map(s => siteCard(s))) || []),
        ...(chans.length ? [h('h2', {}, 'Channels'), h('div', { class: 'channels' }, chans.map(c => h('div', { class: 'item', onclick: () => playChannel(c) }, c.logo ? h('img', { src: c.logo }) : h('div', { class: 'ico' }, c.name[0]), h('div', { class: 'grow' }, h('b', {}, c.name)))))] : []),
        titles.length || sites.length || chans.length ? '' : h('div', { class: 'empty' }, 'Nothing found.'));
    };
    if (q) run(q);
  },

  async title(t0) {
    const t = await cat.meta(t0);
    watch.remember(t);
    await watch.loadSites();
    const m = main();
    m.replaceChildren();
    const favs = pref('favorites', []);
    const isFav = favs.some(f => f.id === t.id);
    const sites = watch.sitesFor(t);
    let season = null, ep = null;
    const hist = (await invoke('history_list')).find(e => e.id === t.id);
    if (t.episodes.length) {
      const last = hist?.episode?.match(/S(\d+) E(\d+)/);
      season = last ? +last[1] : t.episodes.find(e => e.season > 0)?.season ?? t.episodes[0].season;
      ep = t.episodes.find(e => last && e.season === +last[1] && e.episode === +last[2]) || t.episodes.find(e => e.season === season);
    }
    const lastSite = pref('lastSite:' + t.id, '');
    // resume on the last site unless it has been failing lately; else the best-ranked site
    const last = sites.find(s => s.url === lastSite);
    const best = last && (watch.scores[last.key]?.score ?? 0.5) >= 0.3 ? last : sites[0];
    const watchBtn = h('button', { class: 'btn primary', onclick: () => best ? watch.watchOn(t, best, ep) : go('settings', 'sources') }, svg('play'), best ? `${hist ? 'Resume' : 'Watch'} on ${best.name}` : 'Add sources to watch');
    m.append(h('div', { class: 'hero', style: { backgroundImage: t.background ? `url("${t.background}")` : '', minHeight: '220px' } }),
      h('div', { class: 'title-page', style: { marginTop: '-160px', position: 'relative' } },
        h('div', { class: 'poster-big', style: { backgroundImage: t.poster ? `url("${t.poster}")` : '' } }),
        h('div', { class: 'info' },
          h('h1', {}, t.name),
          h('div', { class: 'meta' }, h('span', {}, t.year), t.rating ? h('span', {}, '★ ' + t.rating) : null, t.runtime ? h('span', {}, t.runtime) : null, h('span', {}, t.genres)),
          h('p', {}, t.overview),
          h('div', { class: 'facts' }, ...[['Cast', t.cast], ['Director', t.director], ['Country', t.country]].filter(x => x[1]).flatMap(([k, v]) => [h('span', {}, k), h('span', {}, v)])),
          h('div', { style: { display: 'flex', gap: '10px', flexWrap: 'wrap' } }, watchBtn,
            h('button', { class: 'btn', onclick: e => { const f = pref('favorites', []); const i = f.findIndex(x => x.id === t.id); i >= 0 ? f.splice(i, 1) : f.unshift({ id: t.id, type: t.type, name: t.name, poster: t.poster, year: t.year, anime: t.anime }); setPref('favorites', f); e.target.textContent = i >= 0 ? '+ My list' : '✓ In my list'; } }, isFav ? '✓ In my list' : '+ My list'),
            t.trailer ? h('button', { class: 'btn', onclick: () => openExternal('https://www.youtube.com/watch?v=' + t.trailer) }, 'Trailer') : null))));
    if (t.episodes.length) {
      const seasons = [...new Set(t.episodes.map(e => e.season))].sort((a, b) => (a === 0) - (b === 0) || a - b);
      const epsBox = h('div', { class: 'eps' });
      const seasonChips = h('div', { class: 'chips' });
      const drawEps = () => {
        seasonChips.replaceChildren(...seasons.map(s => h('button', { class: 'chip' + (s === season ? ' on' : ''), onclick: () => { season = s; drawEps(); } }, s === 0 ? 'Specials' : `Season ${s}`)));
        epsBox.replaceChildren(...t.episodes.filter(e => e.season === season).map(e => h('div', { class: 'ep' + (e === ep ? ' on' : ''), onclick: () => { ep = e; best ? watch.watchOn(t, best, e) : toast('Add sources first'); drawEps(); } },
          h('div', { class: 'th', style: { backgroundImage: e.thumb ? `url("${e.thumb}")` : '' } }),
          h('div', {}, h('b', {}, `${e.episode}. ${e.name || 'Episode ' + e.episode}`), h('small', {}, e.overview)))));
      };
      drawEps();
      m.append(h('h2', {}, 'Episodes'), seasonChips, epsBox);
    }
    if (sites.length) {
      m.append(h('h2', {}, 'Watch on', h('small', {}, 'right-click a site for its mirrors')));
      m.append(h('div', { class: 'sites-grid' }, sites.slice(0, 40).map(s => siteCard(s, () => watch.watchOn(t, s, ep)))));
    }
  },

  async downloads() {
    const m = main();
    const list = await invoke('downloads_list');
    const folder = await invoke('downloads_folder');
    m.replaceChildren(h('h1', {}, 'Downloads'), h('p', { class: 'muted' }, 'Saved as MP4 in ', h('a', { href: '#', onclick: e => { e.preventDefault(); window.__TAURI__.opener.revealItemInDir(folder); } }, folder)));
    if (!list.length) return m.append(h('div', { class: 'empty' }, 'Nothing downloaded yet. In AnantPlayer, press the download button while a movie or episode plays.'));
    m.append(h('div', { class: 'list' }, list.map(d => h('div', { class: 'item' },
      d.image ? h('img', { src: d.image }) : h('div', { class: 'ico' }, '↓'),
      h('div', { class: 'grow' }, h('b', {}, [d.title, d.episode].filter(Boolean).join(' · ')),
        h('small', {}, d.status === 'running' ? `${Math.round(d.progress * 100)} % · ${(d.bytes / 1048576).toFixed(0)} MB` : d.status === 'failed' ? 'Failed: ' + d.error : d.status),
        d.status === 'running' ? h('div', { class: 'progress' }, h('i', { style: { width: `${d.progress * 100}%` } })) : null),
      d.status === 'done' ? h('button', { class: 'btn small primary', onclick: () => invoke('download_play', { id: d.id }) }, 'Play') : null,
      d.status === 'running' ? h('button', { class: 'btn small', onclick: () => invoke('download_cancel', { id: d.id }) }, 'Cancel')
        : h('button', { class: 'btn small', onclick: async () => { await invoke('download_remove', { id: d.id, deleteFile: d.status === 'done' && confirm('Delete the file too?') }); go('downloads', null, { back: true }); } }, 'Remove')))));
  },

  async settings(section) {
    const m = main();
    m.replaceChildren(h('h1', {}, 'Settings'));
    const s = h('div', { class: 'settings' });
    m.append(s);
    const toggle = (key, def, title, note, after) => h('label', { class: 'set' }, h('div', { class: 'grow' }, h('b', {}, title), note ? h('small', {}, note) : null),
      h('input', { type: 'checkbox', class: 'toggle', checked: pref(key, def), onchange: async e => { await setPref(key, e.target.checked); after?.(e.target.checked); } }));
    const row = (title, note, ...right) => h('div', { class: 'set' }, h('div', { class: 'grow' }, h('b', {}, title), note ? h('small', {}, note) : null), ...right);

    // Sources
    const v = await invoke('sources_view');
    s.append(h('h2', { id: 'sources' }, 'Sources'));
    if (!v.indexes.includes(v.default_index)) s.append(row('AnantPlay index', 'Streaming sites by category and language, free TV channels, sports events and title links', h('button', { class: 'btn primary small', onclick: addDefaultIndex }, 'Add')));
    for (const idx of v.indexes) {
      s.append(row(idx === v.default_index ? 'AnantPlay index' : idx, idx, h('button', { class: 'btn small', onclick: async () => { await invoke('index_remove', { url: idx }); go('settings', 'sources', { back: true }); } }, 'Remove')));
      for (const src of v.listed[idx] || []) {
        if (src.adult && !pref('adult', false)) continue;
        const on = v.added.some(a => a.url === src.url);
        s.append(h('label', { class: 'set', style: { marginLeft: '28px', opacity: src.type && ['sites', 'playlist', 'deeplinks', 'events'].includes(src.type) ? 1 : .5 } },
          h('div', { class: 'grow' }, h('b', {}, src.name || src.url), h('small', {}, src.description || src.type)),
          h('input', { type: 'checkbox', class: 'toggle', checked: on, onchange: async e => { toast(e.target.checked ? 'Downloading…' : 'Removed'); e.target.checked ? await invoke('source_add', { source: src }) : await invoke('source_remove', { url: src.url }); } })));
      }
    }
    s.append(row('Your own index', 'A JSON list of sources (or the older "name|url" text list)', h('button', { class: 'btn small', onclick: () => ask('Add an index', 'https://example.com/index.json', async url => { await invoke('index_add', { url, addDefaults: false }); go('settings', 'sources', { back: true }); }) }, 'Add')));
    s.append(row('Your own site', 'Shown first in its row on Home', h('button', { class: 'btn small', onclick: addSiteDialog }, 'Add')));
    s.append(row('Refresh now', 'Lists refresh by themselves every 12 hours', h('button', { class: 'btn small', onclick: async () => { toast('Refreshing…'); await invoke('sources_refresh', { force: true }); toast('Up to date'); } }, 'Refresh')));

    // Player
    s.append(h('h2', {}, 'Player'));
    s.append(toggle('anantPlayer', false, 'AnantPlayer', 'Hand the video a site starts to the native player. Off: the site plays it in its own player (press P on the page to hand it over anyway)'));
    s.append(toggle('fullscreen', true, 'Start full screen'));
    s.append(toggle('autoSkip', false, 'Skip intros and recaps by themselves', 'Off: the player offers it (press S)'));
    s.append(row('Subtitle language', 'Picked first when a stream has several (ISO 639-2: eng, hin, spa…)', h('input', { class: 'text', value: pref('subLang', 'eng'), onchange: e => setPref('subLang', e.target.value.trim()) })));
    s.append(row('Anime audio', 'For sites whose anime pages say Sub or Dub', h('select', { class: 'text', onchange: e => setPref('animeAudio', e.target.value) }, ['sub', 'dub'].map(x => h('option', { value: x, selected: pref('animeAudio', 'sub') === x }, x === 'sub' ? 'Subtitled' : 'Dubbed')))));

    // Sites and network
    s.append(h('h2', {}, 'Sites and network'));
    s.append(toggle('autoSwitch', true, 'Switch sites by themselves', 'When a site shows no video within 30 s (45 s if it has to search), the title opens on the next best site, up to 5 sites'));
    s.append(row('Site ranking', 'The Watch on list learns which sites work and how fast. Forget it and start over', h('button', { class: 'btn small', onclick: async () => { await invoke('site_stats_reset'); await watch.loadSites(); toast('Site ranking reset'); } }, 'Reset')));
    s.append(toggle('adblock', true, 'Block ads, pop-ups and redirects', 'HaGeZi Pro mini + pop-up ads lists, refreshed weekly'));
    s.append(toggle('warp', false, 'Cloudflare WARP', 'For sites your network blocks: only AnantPlay goes through it, no VPN driver', async on => { toast(on ? 'Connecting WARP…' : 'WARP off'); try { await invoke('warp_set', { on }); if (on) toast('WARP on'); } catch (e) { toast('WARP: ' + e); setPref('warp', false); } updateWarpDot(); }));
    s.append(row('WARP DNS', 'Optional DNS servers asked first (your router\'s), comma-separated', h('input', { class: 'text', value: pref('warpDns', ''), onchange: e => setPref('warpDns', e.target.value.trim()) })));
    s.append(toggle('adult', false, '18+', 'Shows the Mature lists of the sources you added', () => watch.loadSites()));
    s.append(toggle('hideDead', true, 'Hide channels that did not start', null));
    s.append(row('Show hidden channels again', null, h('button', { class: 'btn small', onclick: async () => { await setPref('iptvDead', []); toast('Done'); } }, 'Reset')));
    s.append(row('Country', 'For sports events and languages (two letters, empty = from Windows)', h('input', { class: 'text', value: pref('region', ''), placeholder: region(), onchange: e => setPref('region', e.target.value.trim().toUpperCase()) })));

    // Trackers
    s.append(h('h2', {}, 'Trackers'));
    for (const sv of sync.services) {
      const signed = sync.signedIn(sv.id);
      s.append(row(sv.name, signed ? 'Connected: titles you watch to 80 % are marked watched' : sv.note,
        h('button', { class: 'btn small' + (signed ? '' : ' primary'), onclick: async () => { signed ? sync.signOut(sv.id) : await sync.connect(sv.id); go('settings', null, { back: true }); } }, signed ? 'Disconnect' : 'Connect')));
    }

    // Data
    s.append(h('h2', {}, 'Your data'));
    const info = await invoke('app_info');
    s.append(row('Downloads folder', await invoke('downloads_folder'), h('button', { class: 'btn small', onclick: async () => { const d = await window.__TAURI__.dialog.open({ directory: true }); if (d) { await setPref('downloadDir', d); go('settings', null, { back: true }); } } }, 'Change')));
    s.append(row('Clear Continue watching', null, h('button', { class: 'btn small', onclick: async () => { await invoke('history_clear'); toast('Cleared'); } }, 'Clear')));
    s.append(row('About', `AnantPlay for Windows ${info.version} · data in ${info.dataDir} · ${info.adblockHosts.toLocaleString()} blocked hosts`,
      h('button', { class: 'btn small', onclick: () => openExternal('https://github.com/notashock/android') }, 'Source')));
    if (section) setTimeout(() => document.getElementById(section)?.scrollIntoView(), 50);
  },
};

async function tab(type, label, genre = '') {
  await watch.loadSites();
  const m = main();
  m.replaceChildren();
  const sites = watch.siteData.rows.find(r => r.cat === (type === 'movie' ? 'Movies' : 'TV'))?.sites || [];
  if (sites.length) m.append(h('div', { class: 'row' }, sites.slice(0, 14).map(s => siteCard(s))));
  else m.append(noSources());
  const name = type === 'movie' ? 'movies' : 'tv';
  m.append(h('div', { class: 'chips' }, ['', 'New', ...cat.GENRES].map(g => h('button', { class: 'chip' + (g === genre ? ' on' : ''), onclick: () => go(name, g, { back: true }) }, g || 'Popular'))));
  const grid = h('div', { class: 'grid' });
  m.append(grid);
  await pagedGrid(grid, skip => cat.catalog(type, genre, skip));
}

/** A grid that loads the next page when its end scrolls into view. */
async function pagedGrid(grid, load) {
  let skip = 0, busy = false, done = false;
  const seen = new Set();
  const more = async () => {
    if (busy || done) return;
    busy = true;
    const page = (await load(skip)).filter(t => !seen.has(t.id));
    page.forEach(t => seen.add(t.id));
    if (!page.length) done = true;
    grid.append(...page.map(posterCard));
    skip += 20;
    busy = false;
  };
  await more();
  const sentinel = h('div', { style: { height: '1px' } });
  grid.after(sentinel);
  new IntersectionObserver(es => es.some(e => e.isIntersecting) && more(), { root: main(), rootMargin: '600px' }).observe(sentinel);
}

// ---------------------------------------------------------------- actions

async function playChannel(c) {
  let url = c.url;
  if (stalker.isStalker(url)) {
    toast('Asking the portal for the stream…');
    url = await stalker.link(c.url);
    if (!url) return toast('The portal gave no stream for that channel');
  }
  const headers = {};
  if (c.referrer) headers.Referer = c.referrer;
  if (c.user_agent) headers['User-Agent'] = c.user_agent;
  invoke('play_stream', { req: { url, headers, title: c.name, image: c.logo, live: true, iptv: !stalker.isStalker(c.url), start: 0 } }).catch(e => toast(String(e)));
}

function pickLink(e) {
  if (e.links.length === 1) return invoke('open_site', { url: e.links[0].url, ctx: { site: e.links[0].name, siteUrl: e.links[0].url, title: e.title } });
  modal(e.title, h('div', { class: 'list' }, e.links.map(l => h('div', { class: 'item', onclick: () => { closeModal(); invoke('open_site', { url: l.url, ctx: { site: l.name, siteUrl: l.url, title: e.title } }); } },
    h('img', { src: favicon(l.url) }), h('div', { class: 'grow' }, h('b', {}, l.name), h('small', {}, l.url))))), [{ label: 'Close' }]);
}

function ask(title, placeholder, done) {
  const input = h('input', { class: 'text', placeholder });
  modal(title, h('div', {}, input), [{ label: 'Cancel' }, { label: 'Add', primary: true, onclick: async () => { try { await done(input.value.trim()); } catch (e) { toast(String(e)); return false; } } }]);
}

function addSiteDialog() {
  const name = h('input', { class: 'text', placeholder: 'Name (optional)' });
  const url = h('input', { class: 'text', placeholder: 'https://example.com' });
  const catSel = h('select', { class: 'text' }, ['Movies', 'TV', 'Sports', 'Anime', 'Live TV', 'More'].map(c => h('option', {}, c)));
  modal('Add a site', h('div', {}, h('label', {}, 'Address'), url, h('label', {}, 'Name'), name, h('label', {}, 'Row'), catSel),
    [{ label: 'Cancel' }, { label: 'Add', primary: true, onclick: async () => { try { await invoke('my_site_add', { site: { name: name.value, url: url.value.trim(), cat: catSel.value } }); toast('Added'); } catch (e) { toast(String(e)); return false; } } }]);
}

function addPlaylistDialog() {
  const kind = h('select', { class: 'text' }, h('option', { value: 'm3u' }, 'M3U playlist or stream link'), h('option', { value: 'xtream' }, 'Xtream Codes'), h('option', { value: 'stalker' }, 'Stalker portal (MAC)'));
  const a = h('input', { class: 'text', placeholder: 'https://example.com/playlist.m3u' });
  const b = h('input', { class: 'text', placeholder: 'User name' });
  const c = h('input', { class: 'text', placeholder: 'Password', type: 'password' });
  const name = h('input', { class: 'text', placeholder: 'Name (optional)' });
  const extra = h('div', {}, h('label', {}, 'User name'), b, h('label', {}, 'Password'), c);
  const sync = () => { extra.style.display = kind.value === 'xtream' ? '' : 'none'; a.placeholder = kind.value === 'm3u' ? 'https://example.com/playlist.m3u' : kind.value === 'xtream' ? 'http://server:port' : 'http://portal:port/c/'; b.placeholder = 'User name'; if (kind.value === 'stalker') { extra.style.display = ''; b.placeholder = 'MAC address 00:1A:79:…'; c.style.display = 'none'; } else c.style.display = ''; };
  kind.onchange = sync;
  sync();
  modal('Add a playlist', h('div', {}, h('label', {}, 'Kind'), kind, h('label', {}, 'Address'), a, extra, h('label', {}, 'Name'), name), [{ label: 'Cancel' }, {
    label: 'Add', primary: true, onclick: async () => {
      toast('Adding…', 10000);
      try {
        let n;
        if (kind.value === 'm3u') n = await invoke('playlist_add', { url: a.value.trim(), name: name.value.trim() });
        else if (kind.value === 'xtream') {
          let base = a.value.trim().replace(/\/+(player_api\.php.*|get\.php.*)?$/, '');
          if (!/^https?:\/\//i.test(base)) base = 'http://' + base;
          n = await invoke('playlist_add', { url: `${base}/player_api.php?username=${encodeURIComponent(b.value.trim())}&password=${encodeURIComponent(c.value.trim())}`, name: name.value.trim() || 'Xtream' });
        } else {
          const acc = stalker.account(a.value, b.value);
          if (!acc) { toast('That MAC address is not six pairs like 00:1A:79:12:34:56'); return false; }
          const text = await stalker.playlist(acc);
          if (!text) { toast('The portal did not let this MAC in'); return false; }
          n = await invoke('playlist_add_text', { url: acc, name: name.value.trim() || 'Stalker', text });
        }
        toast(`${n} channels added`);
        go('iptv', null, { back: true });
      } catch (e) { toast(String(e)); return false; }
    },
  }]);
}

function updateWarpDot() {
  invoke('warp_status').then(p => $('#warpdot')?.classList.toggle('on', p > 0));
}

// ---------------------------------------------------------------- start

function sidebar() {
  const nav = (r, icon, label, cls = '') => h('button', { class: 'nav ' + cls, 'data-route': r, title: label, onclick: () => go(r) }, svg(icon), h('span', {}, label));
  $('#side').replaceChildren(
    h('div', { id: 'logo', onclick: () => go('home') }, h('div', { html: '<svg viewBox="0 0 48 48"><circle cx="24" cy="24" r="21" fill="none" stroke="#FF3B5C" stroke-width="3"/><path d="M19 14v20l16-10z" fill="#FF3B5C"/></svg>' }), h('div', {}, 'Anant', h('b', {}, 'Play'))),
    nav('search', 'search', 'Search', 'round'),
    nav('home', 'home', 'Home'), nav('movies', 'movies', 'Movies'), nav('tv', 'tv', 'TV'), nav('sports', 'sports', 'Sports'), nav('anime', 'anime', 'Anime'), nav('iptv', 'iptv', 'IPTV'),
    nav('downloads', 'download', 'Downloads'),
    h('div', { class: 'grow' }),
    h('button', { class: 'nav round', id: 'warpdot', title: 'WARP', onclick: () => go('settings') }, svg('shield')),
    nav('settings', 'settings', 'Settings', 'round'));
}

async function start() {
  await loadPrefs();
  sidebar();
  watch.init(go);
  sync.init(() => route.name === 'settings' && go('settings', null, { back: true }));
  listen('downloads', () => route.name === 'downloads' && go('downloads', null, { back: true }));
  listen('warp', updateWarpDot);
  listen('site-closed', () => go(null, null, { refreshOnly: true }));
  window.addEventListener('ap-back', goBack);
  document.addEventListener('keydown', e => {
    const typing = /INPUT|TEXTAREA|SELECT/.test(e.target.tagName);
    if (e.key === 'Escape' || (e.altKey && e.key === 'ArrowLeft') || e.key === 'BrowserBack' || (e.key === 'Backspace' && !typing)) { e.preventDefault(); goBack(); }
    if (e.ctrlKey && e.key === 'f') { e.preventDefault(); go('search'); }
  });
  document.addEventListener('mouseup', e => { if (e.button === 3) goBack(); });
  updateWarpDot();
  go('home');
}
start();
