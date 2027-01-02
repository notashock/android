// Let's Play for Windows: the screens (port of Home.java, TitleActivity, SearchActivity, IptvActivity, SourcesActivity,
// DownloadsActivity). One page, a sidebar like the TV app, and a router that redraws #main.
import { invoke, listen, loadPrefs, pref, setPref, h, $, toast, modal, closeModal, ask, ago, favicon, region, openExternal } from './api.js';
import { icon } from './icons.js';
import * as glass from './glass.js';
import * as cat from './catalog.js';
import * as find from './find.js';
import * as foryou from './foryou.js';
import * as watch from './watch.js';
import * as sync from './sync.js';
import * as stalker from './stalker.js';
import * as loading from './loading.js';
import * as update from './update.js';

const main = () => $('#main');
let route = { name: 'home', arg: null };
const stack = [];

// ---------------------------------------------------------------- router

// Every screen you open goes on a stack, with where it was scrolled to; Back (the ‹ in the title bar, Esc, Alt+←,
// the mouse's back button) returns to the one before, scrolled where you left it. `back: true` redraws in place
// (chips, refreshes) without adding a step.
const sameRoute = (a, b) => a.name === b.name && JSON.stringify(a.arg ?? null) === JSON.stringify(b.arg ?? null);
let drawing = 0;

export async function go(name, arg, { back = false, refreshOnly = false, scroll = 0, still = false } = {}) {
  if (refreshOnly) {
    if (['home', 'title', 'downloads'].includes(route.name)) return go(route.name, route.arg, { back: true, scroll: main().scrollTop, still: true });
    return;
  }
  const next = { name, arg };
  if (!back && !sameRoute(next, route)) {
    stack.push({ ...route, scroll: main().scrollTop });
    if (stack.length > 50) stack.shift();
  }
  route = next;
  document.querySelectorAll('.nav[data-route]').forEach(b => { const on = b.dataset.route === name; b.classList.toggle('on', on); on ? b.setAttribute('aria-current', 'page') : b.removeAttribute('aria-current'); });
  window.dispatchEvent(new CustomEvent('ap-nav', { detail: { canBack: stack.length > 0 } }));
  const m = main();
  const n = ++drawing;
  m.style.scrollBehavior = 'auto';
  if (!still) {   // the same page drawn again (a video closed, a chip picked) neither flashes empty nor slides in
    m.replaceChildren();
    m.scrollTop = 0;
    m.classList.remove('enter');
    void m.offsetWidth;
    m.classList.add('enter');
    setTimeout(() => m.classList.remove('enter'), 400);
  }
  // Each screen draws into its own fragment-like `page` and asks `page.live()` before it adds something late, so an answer that
  // arrives after you moved on cannot land on the next screen.
  const page = {
    live: () => n === drawing,
    clear: () => page.live() && m.replaceChildren(),
    add: (...kids) => page.live() && m.append(...kids.flat().filter(Boolean)),
  };
  try { await (VIEWS[name] || VIEWS.home)(page, arg); }
  catch (e) {
    console.error(e);
    page.clear();
    page.add(notice('wifi', 'This page did not load', String(e), h('button', { class: 'btn primary', onclick: () => go(name, arg, { back: true }) }, 'Try again')));
  }
  if (page.live() && scroll) m.scrollTop = scroll;
  m.style.scrollBehavior = '';
}
export function goBack() {
  if (loading.cancel()) return;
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
  const left = h('button', { class: 'nudge left', title: 'Scroll left', 'aria-label': 'Scroll left', tabindex: -1, onclick: () => el.scrollBy({ left: -el.clientWidth * 0.8, behavior: 'smooth' }) }, icon('left'));
  const right = h('button', { class: 'nudge right', title: 'Scroll right', 'aria-label': 'Scroll right', tabindex: -1, onclick: () => el.scrollBy({ left: el.clientWidth * 0.8, behavior: 'smooth' }) }, icon('right'));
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
  if (on && on.offsetLeft + on.offsetWidth > el.clientWidth - 90) {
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

/** Attributes of anything that is pressed: reached with Tab and the arrows, pressed with Enter or Space (see start), named for a screen reader. */
const press = (onclick, label) => ({ tabindex: 0, role: 'button', 'aria-label': label, onclick });

/** A picture that fades in once it is here; until then (or when it never comes) the first letter of `name` stands there. */
function pic(cls, url, name, ...kids) {
  return h('div', { class: 'pic ' + cls }, h('div', { class: 'letter' }, (name || '?')[0].toUpperCase()),
    url ? h('img', { src: url, alt: '', loading: 'lazy', decoding: 'async', draggable: 'false', onload: e => e.target.classList.add('in'), onerror: e => e.target.remove() }) : null, ...kids);
}
/** A small square with a site's icon or a channel's logo, or its initial. */
function badge(url, name) {
  const box = h('div', { class: 'ico' });
  const letter = (name || '?')[0].toUpperCase();
  box.append(url ? h('img', { src: url, alt: '', loading: 'lazy', onerror: () => box.replaceChildren(letter) }) : letter);
  return box;
}

function posterCard(t) {
  return h('div', { class: 'poster', ...press(() => go('title', t), [t.name, t.year].filter(Boolean).join(', ')) },
    pic('img', t.poster, t.name),
    h('div', { class: 'name', title: t.name }, t.name),
    h('div', { class: 'sub' }, t.year ? h('span', {}, t.year) : null, t.rating ? h('span', {}, '★ ' + t.rating) : null));
}
const waiting = n => Array.from({ length: n }, () => h('div', { class: 'poster wait', 'aria-hidden': 'true' }, h('div', { class: 'pic img' }), h('div', { class: 'line' })));

function siteCard(s, onclick = () => openSite(s), picked = false) {
  return h('div', { class: 'site' + (picked ? ' picked' : ''), ...press(onclick, s.name), oncontextmenu: e => { e.preventDefault(); siteMenu(s); } }, badge(favicon(s.url), s.name),
    h('div', { class: 'grow' }, h('b', {}, s.name), stat(s) || h('small', {}, s.linked ? 'Opens the title' : s.cloudflare ? 'Human check first' : s.tags?.length ? s.tags.join(' · ') : s.url.replace(/^https?:\/\/|\/$/g, ''))),
    h('button', { class: 'icon-btn', title: 'Options and mirrors', 'aria-label': `Options for ${s.name}`, onclick: e => { e.stopPropagation(); siteMenu(s); } }, icon('more')));
}

/** "92% worked · ~4 s" from what the app learned about the site (watch.scores). */
function stat(s) {
  const sc = watch.scores[s.key];
  if (!sc || sc.rate == null) return null;
  const secs = sc.avgMs ? ` · ~${Math.max(1, Math.round(sc.avgMs / 1000))} s` : '';
  return h('small', { class: 'stat ' + (sc.rate >= 70 ? 'good' : sc.rate >= 40 ? 'mid' : 'bad'), title: 'How often this site started a video lately, and how fast' }, `${sc.rate}% worked${secs}${watch.multiAudio(s) ? ' · Several languages' : ''}`);
}

/** Matches on now and coming up, from the events sources: what is on first, then your country's sports and the biggest games. */
async function events() {
  const files = await invoke('events');
  const now = Date.now() / 1000;
  const reg = region();
  const list = [];
  for (const f of files) for (const e of f.events || []) {
    if (!e.title || !e.start || e.end <= now || !(e.links || []).length) continue;
    let score = 1 + (e.popularity || 0);
    if ((e.countries || []).some(c => c.toUpperCase() === reg)) score *= 2;
    const mine = (f.favorites || {})[reg] || [];
    const j = mine.indexOf(e.sport);
    if (j >= 0) score += 1e9 * (10 - Math.min(j, 9));
    list.push({ ...e, score });
  }
  return list.sort((a, b) => (b.start <= now) - (a.start <= now) || b.score - a.score || a.start - b.start);
}

function eventLine(e) {
  const time = new Date(e.start * 1000).toLocaleString([], { weekday: 'short', hour: '2-digit', minute: '2-digit' });
  return h('div', { class: 'item', ...press(() => pickLink(e), e.title) }, badge(e.logos?.[0], e.sport || e.title),
    h('div', { class: 'grow' }, h('b', {}, e.title), h('small', {}, [e.sport, e.league, e.links.length > 1 ? `${e.links.length} sites` : ''].filter(Boolean).join(' · '))),
    e.start <= Date.now() / 1000 ? h('span', { class: 'live' }, 'LIVE') : h('span', { class: 'when' }, time));
}

const channelLine = (c, sub = c.groups.slice(0, 2).join(' · '), ...end) => h('div', { class: 'item', ...press(() => playChannel(c), c.name) }, badge(c.logo, c.name),
  h('div', { class: 'grow' }, h('b', {}, c.name), h('small', {}, sub)), ...end);

function openSite(s) {
  toast(`Opening ${s.name}…`);
  return watch.openSite(s).catch(e => toast(String(e)));
}

function siteMenu(s) {
  const line = (title, note, onclick) => h('div', { class: 'item', ...press(onclick, title) }, h('div', { class: 'grow' }, h('b', {}, title), note ? h('small', {}, note) : null));
  modal(s.name, h('div', { class: 'list' },
    line('Open', s.url, () => { closeModal(); openSite(s); }),
    (s.mirrors || []).map(m => line('Open mirror', m, () => { closeModal(); openSite({ ...s, url: m }); })),
    line('Remove', 'Only for a site you added yourself', async () => { await invoke('my_site_remove', { url: s.url }); closeModal(); go(route.name, route.arg, { back: true }); })),
    [{ label: 'Close' }]);
}

function cwCard(e) {
  const card = h('div', { class: 'cw', ...press(() => resume(e), 'Resume ' + e.title) },
    pic('img', e.image, e.title, h('div', { class: 'go' }, icon('play')),
      e.dur > 0 && !e.done ? h('div', { class: 'bar' }, h('i', { style: { width: `${Math.min(100, Math.round(100 * e.pos / e.dur))}%` } })) : null),
    h('b', { title: e.title }, e.title), h('small', {}, [e.episode, e.site, ago(e.time)].filter(Boolean).join(' · ')),
    h('button', { class: 'icon-btn x', title: 'Remove from Continue watching', 'aria-label': `Remove ${e.title}`, onclick: async ev => {
      ev.stopPropagation();
      await invoke('history_remove', { title: e.title });
      const row = card.parentElement, wrap = row.closest('.scroller');
      card.remove();
      if (!row.children.length) { wrap?.previousElementSibling?.remove(); wrap?.remove(); }   // the last one: its heading goes too
    } }, icon('close')));
  return card;
}

async function resume(e) {
  if (e.id) {
    const t = pref('titles', {})[e.id];
    if (t) return go('title', { ...t, poster: t.poster, name: t.name });
  }
  try {
    if (e.url) { return await watch.openPage(e.url, { site: e.site, siteUrl: e.siteUrl, title: e.title, image: e.image }); }
    if (e.stream) return await invoke('play_stream', { req: { url: e.stream, title: e.title, image: e.image, start: -1 } });
  } catch (err) { toast(String(err)); }
}

/** A heading and its row. `all`: what its "See all" opens. */
function rowOf(title, items, sub, all) {
  if (!items.length) return [];
  return [heading(title, sub, all), h('div', { class: 'row' }, items)];
}
const heading = (title, sub, all) => h('h2', {}, title, sub ? h('small', {}, sub) : null, all ? h('button', { class: 'all', onclick: all }, 'See all', icon('right')) : null);

/** A row that holds its place while its titles load, and goes away when there are none. */
function lateRow(page, title, sub, load, all) {
  const head = heading(title, sub, all), row = h('div', { class: 'row' }, waiting(10));
  page.add(head, row);
  return load.then(list => {
    if (!page.live()) return list;
    if (list.length) row.replaceChildren(...list.slice(0, 20).map(posterCard));
    else { (row.closest('.scroller') || row).remove(); head.remove(); }
    return list;
  });
}

/** "For you" and "Because you watched": each holds its place while it is worked out. None before something was watched or listed. */
function forYouRows(page, me, hist) {
  if (!hist.some(e => e.id || e.url) && !pref('favorites', []).length) return;
  for (const [kind, name] of [['movie', 'Movies'], ['series', 'TV shows'], ['anime', 'Anime']]) lateRow(page, name, 'For you', me.then(m => foryou.forYou(m, kind)).catch(failed));
  const row = h('div', { class: 'bleed' });   // its heading names the title, which is known once the history was looked through
  page.add(row);
  me.then(m => {
    const s = foryou.because(m);
    if (s) lateRow({ live: page.live, add: (...k) => row.append(...k) }, 'Because you watched', s.name, foryou.like(m, s).catch(failed));
  }).catch(failed);
}
const failed = e => { console.warn(e); return []; };

/** Films, series and anime in the language picked on the line above them. */
function languageRows(page, me) {
  const box = h('div', { class: 'bleed' }), rows = h('div', { class: 'bleed by-language' });
  page.add(box);
  me.catch(() => ({ seen: [], skip: new Set() })).then(m => {
    if (!page.live()) return;
    const { all, yours } = foryou.languagesFor(m), kept = pref('homeLang', '');
    let asked = 0;
    const draw = lang => {
      const n = ++asked, part = { live: () => page.live() && n === asked, add: (...k) => rows.append(...k) };
      rows.replaceChildren();
      const load = ['movie', 'series', 'anime'].map(kind => foryou.inLanguage(m, lang, kind).catch(failed));
      for (const [i, name] of ['Movies', 'TV shows', 'Anime'].entries()) lateRow(part, name, i === 2 && lang !== 'Japanese' ? `${lang} dub` : lang, load[i]);
      Promise.all(load).then(l => { if (part.live() && l.every(x => !x.length)) rows.replaceChildren(notice('globe', `No ${lang} titles right now`, 'Pick another language, or check your connection.')); });
    };
    const now = all.includes(kept) ? kept : yours[0];
    box.append(heading('By language'), filters('Language', all.map(l => [l, l]), now, l => { setPref('homeLang', l); draw(l); }), rows);
    draw(now);
  });
}

/** What a page says when it has nothing to show, and the way on. */
function notice(pic, title, text, ...buttons) {
  return h('div', { class: 'empty' }, icon(pic), h('b', {}, title), h('div', {}, text), buttons.length ? h('div', { class: 'btns' }, buttons) : null);
}
const offline = retry => notice('wifi', 'The catalog did not answer', 'Check your connection. If your network blocks it, turn on WARP in Settings, Network.',
  h('button', { class: 'btn primary', onclick: retry }, 'Try again'), h('button', { class: 'btn', onclick: () => go('settings', 'network') }, 'Network settings'));

function noSources() {
  return notice('tv', 'Add your first source', 'Let\'s Play ships with no sites or channels. The index brings streaming sites, free TV channels and title links.',
    h('button', { class: 'btn primary', onclick: addDefaultIndex }, 'Add the AnantPlay index'), h('button', { class: 'btn', onclick: () => go('settings', 'sources') }, 'Choose sources'));
}

function toggleMine(t) {
  const f = pref('favorites', []), i = f.findIndex(x => x.id === t.id);
  if (i >= 0) f.splice(i, 1);
  else f.unshift({ id: t.id, type: t.type, name: t.name, poster: t.poster, year: t.year, anime: t.anime });
  setPref('favorites', f);
  return i < 0;
}
/** "My list", with a tick once the title is on it. */
function mineButton(t) {
  const b = h('button', { class: 'btn' });
  const draw = on => { b.replaceChildren(icon(on ? 'check' : 'plus'), 'My list'); b.setAttribute('aria-pressed', on); b.title = on ? 'Remove from My list' : 'Add to My list'; };
  draw(pref('favorites', []).some(x => x.id === t.id));
  b.onclick = () => { const on = toggleMine(t); draw(on); toast(on ? 'Added to My list' : 'Removed from My list'); };
  return b;
}

async function addDefaultIndex() {
  const v = await invoke('sources_view');
  toast('Downloading the source lists…', 8000);
  try { await invoke('index_add', { url: v.default_index, addDefaults: true }); await watch.loadSites(); toast('Sources added'); go(route.name, route.arg, { back: true }); }
  catch (e) { toast(String(e)); }
}

// ---------------------------------------------------------------- views

const VIEWS = {
  async home(page) {
    // Everything is asked for at once and each row keeps its place, so nothing below moves when an answer arrives
    const top = cat.catalog('movie'), series = cat.catalog('series'), anime = cat.anime('trending');
    const [hist] = await Promise.all([invoke('history_list'), watch.loadSites()]);
    page.clear();
    const hero = h('div', { class: 'hero' });
    page.add(hero);
    page.add(rowOf('Continue watching', hist.filter(e => !e.done || e.id).slice(0, 20).map(cwCard)));
    page.add(rowOf('My list', pref('favorites', []).map(posterCard)));
    const me = foryou.watched(hist);
    forYouRows(page, me, hist);
    languageRows(page, me);
    if (!watch.siteData.rows.length) page.add(noSources());
    const rows = [lateRow(page, 'Movies', 'Popular', top, () => go('movies')), lateRow(page, 'TV shows', 'Popular', series, () => go('tv')),
      lateRow(page, 'Anime', 'Trending', anime, () => go('anime'))];
    for (const r of watch.siteData.rows) page.add(rowOf(r.cat + ' sites', r.sites.slice(0, 14).map(s => siteCard(s)), '', r.sites.length > 14 ? () => go('sites', r.cat) : null));
    Promise.all([top, series]).then(([a, b]) => {   // films and series take turns, as on Android
      if (!page.live()) return;
      const pick = [];
      for (let i = 0; pick.length < 5 && i < 20; i++) for (const l of [a, b]) if (l[i]?.background && pick.length < 5) pick.push(l[i]);
      if (pick.length) return drawHero(hero, pick);
      hero.remove();
      if (a.failed && b.failed) main().prepend(offline(() => go('home', null, { back: true })));
    });
    await Promise.race([Promise.all(rows), new Promise(r => setTimeout(r, 400))]);   // from disk: drawn before the scroll is put back
  },

  async movies(page, arg) { return tab(page, 'movie', 'Movies', arg); },
  async tv(page, arg) { return tab(page, 'series', 'TV shows', arg); },

  async sites(page, name) {
    await watch.loadSites();
    page.clear();
    page.add(h('h1', {}, name + ' sites'), h('div', { class: 'sites-grid' }, (watch.siteData.rows.find(r => r.cat === name)?.sites || []).map(s => siteCard(s))));
  },

  async anime(page, kind) {
    kind = kind || 'trending';
    await watch.loadSites();
    const sites = watch.siteData.rows.find(r => r.cat === 'Anime')?.sites || [];
    const kinds = { trending: 'Trending', popular: 'Popular', airing: 'Airing' };
    page.clear();
    page.add(headline('Anime', 'Anime', sites.length), chips(Object.entries(kinds), kind, k => go('anime', k, { back: true, still: true })));
    await pagedGrid(page, skip => cat.anime(kind, skip));
  },

  async sports(page) {
    await watch.loadSites();
    const sites = watch.siteData.rows.filter(r => r.cat === 'Sports' || r.cat === 'Live TV');
    const now = Date.now() / 1000;
    const list = await events();
    page.clear();
    page.add(h('h1', {}, 'Sports'));
    const on = list.filter(e => e.start <= now), later = list.filter(e => e.start > now);
    if (on.length) page.add(heading('On now', String(on.length)), h('div', { class: 'list' }, on.slice(0, 40).map(eventLine)));
    if (later.length) page.add(heading('Coming up'), h('div', { class: 'list' }, later.slice(0, 40).map(eventLine)));
    for (const r of sites) page.add(rowOf(r.cat + ' sites', r.sites.map(s => siteCard(s))));
    if (!list.length && !sites.length) page.add(noSources());
    else if (!list.length) page.add(notice('sports', 'Nothing on right now', 'Matches from your sources show here when they are about to start.'));
  },

  async iptv(page, arg) {
    arg = arg || {};
    const v = await invoke('iptv');
    page.clear();
    if (!v.channels.length) {
      page.add(h('h1', {}, 'Live TV'), notice('iptv', 'No channels yet', 'Add the AnantPlay index for free TV channels, or your own playlist, Xtream Codes or Stalker portal.',
        h('button', { class: 'btn primary', onclick: addDefaultIndex }, 'Add the AnantPlay index'), h('button', { class: 'btn', onclick: addPlaylistDialog }, 'Add a playlist')));
      return;
    }
    const FAV = '★ Favorites';
    const favs = new Set(pref('iptvFavs', []));
    const groups = new Map();
    const langs = new Map();
    for (const c of v.channels) {
      for (const g of c.groups) groups.set(g, (groups.get(g) || 0) + 1);
      for (const l of c.languages) langs.set(l, (langs.get(l) || 0) + 1);
    }
    let group = arg.group || (favs.size ? FAV : 'All');
    let lang = arg.lang || '';
    let q = '';
    const byCount = m => [...m.entries()].sort((a, b) => b[1] - a[1]).map(x => x[0]);
    const groupNames = [...(favs.size ? [[FAV, FAV, favs.size]] : []), ['All', 'All', v.channels.length], ...byCount(groups).map(g => [g, g, groups.get(g)])];
    const langNames = langs.size ? [['', 'Any language'], ...byCount(langs).map(l => [l, l, langs.get(l)])] : [];
    let timer;
    const box = searchBox(`Search ${v.channels.length.toLocaleString()} channels`, '', text => { clearTimeout(timer); timer = setTimeout(() => { q = text.toLowerCase(); draw(); }, 120); });
    const grid = h('div', { class: 'channels' }), end = h('div');
    let list = [], shown = 0;
    const channel = c => {
      const fav = h('button', { class: 'icon-btn fav' + (favs.has(c.url) ? ' on' : ''), title: 'Favorite', 'aria-label': `Favorite ${c.name}`, 'aria-pressed': favs.has(c.url), onclick: e => {
        e.stopPropagation();
        const on = !favs.delete(c.url);
        if (on) favs.add(c.url);
        setPref('iptvFavs', [...favs]);
        fav.classList.toggle('on', on);
        fav.setAttribute('aria-pressed', on);
      } }, icon('heart'));
      return channelLine(c, [c.country, ...c.groups.slice(0, 2), ...c.languages.slice(0, 1)].filter(Boolean).join(' · '), fav);
    };
    const more = () => { grid.append(...list.slice(shown, shown + 120).map(channel)); shown += 120; };
    const draw = () => {
      list = v.channels.filter(c => (group === 'All' || (group === FAV ? favs.has(c.url) : c.groups.includes(group))) && (!lang || c.languages.includes(lang)) && (!q || c.name.toLowerCase().includes(q)));
      grid.replaceChildren();
      shown = 0;
      more();
      end.replaceChildren(list.length ? '' : notice('iptv', 'No channel here', group === FAV ? 'Press the heart on a channel to keep it here.' : 'Try another group or language.'));
    };
    page.add(h('h1', {}, 'Live TV'), h('div', { class: 'search-box' }, box, h('button', { class: 'btn', onclick: addPlaylistDialog }, icon('plus'), 'Playlist')),
      filters('Category', groupNames, group, g => { group = g; draw(); }, langNames.length > 2 ? facet('Language', langNames, lang, l => { lang = l; draw(); }) : null), grid, end);
    draw();
    whenNear(page, end, () => { if (shown < list.length) more(); return shown < list.length; });
  },

  async search(page, arg) {
    let { q = '', kind = '' } = arg || {};
    page.clear();
    const out = h('div', { class: 'results' }), bar = h('div', { class: 'kinds' });
    const own = Promise.all([invoke('iptv'), events().catch(() => []), watch.loadSites()]);   // asked once a visit: a list can have thousands of channels
    let timer, asked = 0, groups = new Map(), titles = null, sorted = false, first = '';   // sorted: the documentaries among the titles are known
    const KIND = { movie: ['Movies', 'movies'], series: ['TV shows', 'tv'], anime: ['Anime', 'anime'], doc: ['Documentaries', 'doc'], sport: ['Sports', 'sports'], live: ['Live TV', 'iptv'], site: ['Sites', 'globe'] };
    const cards = { sport: x => h('div', { class: 'list' }, x.map(eventLine)), live: x => h('div', { class: 'channels' }, x.map(c => channelLine(c))), site: x => h('div', { class: 'sites-grid' }, x.map(s => siteCard(s))) };
    const posters = x => h('div', { class: 'grid' }, x.map(posterCard));
    const few = { sport: 4, live: 8, site: 8 };   // how many of a type show under All
    const count = k => groups.get(k)?.items.length || 0;
    const choose = k => { kind = k; route.arg = { q, kind }; draw(); main().scrollTop = 0; };

    // The types are always all there, so the row does not jump about while the answers come in; one that found nothing is dim
    const drawKinds = () => {
      const had = bar.contains(document.activeElement);
      const row = chips([['', 'All'], ...find.KINDS.map(k => [k, KIND[k][0], 0, KIND[k][1]])], kind, choose);
      for (const c of row.children) if (c.key && q.length > 1) {
        const n = count(c.key), wait = !n && !cards[c.key] && (c.key === 'doc' ? !sorted : !titles);
        if (n) c.append(h('small', {}, n > 99 ? '99+' : n));
        c.classList.toggle('none', !n && !wait);
      }
      const old = bar.querySelector('.chips');
      if (!old) return bar.append(row);
      old.replaceChildren(...row.children);   // the row itself stays: its place, its scroll
      if (had) old.querySelector('.on')?.focus({ preventScroll: true });
    };
    const draw = () => {
      drawKinds();
      if (q.length < 2) return recent();
      const kinds = find.order(groups, first), total = kinds.reduce((n, k) => n + count(k), 0);
      const waits = !cards[kind] && (kind === 'doc' ? !sorted : !titles);
      if (kind && count(kind)) return out.replaceChildren((cards[kind] || posters)(groups.get(kind).items.slice(0, 200)));
      if (waits && (kind || !total)) return out.replaceChildren(h('div', { class: 'grid' }, waiting(12)));
      if (titles?.failed && (!total || kind && !cards[kind])) return out.replaceChildren(offline(() => run(q)));
      if (kind && total) return out.replaceChildren(notice(KIND[kind][1], `No ${KIND[kind][0].toLowerCase().replace('tv', 'TV')} for “${q}”`, `Other types have ${total} result${total === 1 ? '' : 's'}.`, h('button', { class: 'btn primary', onclick: () => choose('') }, 'Show all')));
      if (!total) return out.replaceChildren(notice('search', `Nothing for “${q}”`, 'Check the spelling, or try the original title.'));
      // All: a section for each type, the one that fits best on top
      out.replaceChildren(...kinds.flatMap(k => {
        const items = groups.get(k).items, some = few[k] || 15;
        const head = h('h2', {}, KIND[k][0], h('small', {}, String(items.length)), items.length > some ? h('button', { class: 'all', onclick: () => choose(k) }, 'See all', icon('right')) : null);
        return [head, cards[k] ? cards[k](items.slice(0, some)) : h('div', { class: 'row' }, items.slice(0, some).map(posterCard))];
      }), ...(waits ? [h('div', { class: 'grid' }, waiting(6))] : []));
    };
    const run = async query => {
      const me = ++asked;   // only the newest search may draw: a slow answer to "ba" must not replace "batman"
      const mine = () => me === asked && page.live();
      q = query;
      route.arg = { q, kind };
      groups = new Map();
      titles = null;
      sorted = false;
      if (q.length < 2) return draw();
      const say = find.hint(q), forms = [q, ...(say.kind ? [say.text] : [])];
      first = say.kind;
      const pick = (list, name, more = () => '') => {   // your own lists: only what has every word, in its name first and then in the rest
        const by = find.rank(list, name, forms).filter(r => r.s < find.LOOSE), have = new Set(by.map(r => r.x));
        const rest = list.filter(x => !have.has(x) && forms.some(f => find.score(`${name(x)} ${more(x)}`, f) < find.LOOSE));
        return { items: [...by.map(r => r.x), ...rest], best: by.length ? by[0].s : 3 };
      };
      draw();
      const answer = cat.search(q, say);
      const [iptv, games] = await own;
      if (!mine()) return;
      const sites = watch.siteData.rows.flatMap(r => r.sites).filter((s, i, a) => a.findIndex(x => x.url === s.url) === i);
      const add = (k, g) => g.items.length && groups.set(k, g);
      add('sport', pick(games, e => e.title, e => `${e.league || ''} ${e.sport || ''}`));
      add('live', pick(iptv.channels, c => c.name, c => c.groups.join(' ')));
      add('site', pick(sites, s => s.name, s => (s.tags || []).join(' ')));
      draw();
      const got = await answer;
      if (!mine()) return;
      titles = got;
      const sort = () => {
        for (const k of find.KINDS) if (!cards[k]) groups.delete(k);
        for (const [k, g] of find.sortOut(got, forms)) groups.set(k, g);
      };
      sort();
      const ql = q.toLowerCase();
      if (groups.size) setPref('searches', [q, ...pref('searches', []).filter(x => !ql.startsWith(x.toLowerCase()) && x.toLowerCase() !== ql)].slice(0, 12));
      draw();
      const docs = await cat.addGenres(got);   // the titles are on screen already; the documentaries among them move to their own type
      if (!mine()) return;
      sorted = true;
      if (docs) sort();
      if (docs || kind === 'doc') draw(); else drawKinds();
    };
    const box = searchBox('Movies, shows, matches, channels and sites', q, text => { clearTimeout(timer); timer = setTimeout(() => run(text.trim()), 300); });
    const input = box.querySelector('input');
    const recent = () => {
      const list = pref('searches', []);
      out.replaceChildren(...(list.length ? [h('h2', {}, 'Recent', h('button', { class: 'all', onclick: () => { setPref('searches', []); recent(); input.focus(); } }, 'Clear')),
        h('div', { class: 'btns' }, list.map(x => h('button', { class: 'facet', onclick: () => { input.value = x; run(x); } }, x)))] : []));
    };
    page.add(h('div', { class: 'search-box' }, box), bar, out);
    if (q) run(q); else { draw(); setTimeout(() => page.live() && input.focus(), 30); }
  },

  async title(page, t0) {
    // What the card knew is on screen at once; the rest (episodes, cast, sites) joins it
    let t = t0;
    const back = h('div', { class: 'backdrop' }), info = h('div', { class: 'info' }), below = h('div', { class: 'below' });
    const showBack = url => { if (!url || back.dataset.url === url) return; back.dataset.url = url; const i = new Image(); i.onload = () => { back.style.backgroundImage = `url("${url}")`; back.classList.add('on'); }; i.src = url; };
    const words = () => [h('h1', {}, t.name),
      h('div', { class: 'meta' }, [t.year, t.rating && '★ ' + t.rating, t.runtime, t.genres].filter(Boolean).map(x => h('span', {}, x))),
      t.overview ? h('p', {}, t.overview) : null];
    page.clear();
    page.add(back, h('div', { class: 'title-page' }, pic('poster-big', t.poster, t.name), info));
    info.replaceChildren(...words().filter(Boolean));
    showBack(t.background);
    const [full, , history] = await Promise.all([cat.meta(t0), watch.loadSites(), invoke('history_list')]);
    if (!page.live()) return;
    t = full;
    watch.remember(t);
    showBack(t.background);
    const sites = watch.sitesFor(t);
    let season = null, ep = null;
    const hist = history.find(e => e.id === t.id);
    const last = hist?.episode?.match(/S(\d+) E(\d+)/);
    if (t.episodes.length) {
      ep = t.episodes.find(e => last && e.season === +last[1] && e.episode === +last[2]);
      const left = ep;
      if (ep && hist.done) ep = t.episodes[t.episodes.indexOf(ep) + 1] || ep;   // that one was finished: the next is what you came for
      season = (ep || left)?.season ?? t.episodes.find(e => e.season > 0)?.season ?? t.episodes[0].season;
      ep = ep || t.episodes.find(e => e.season === season);
    }
    const lastSite = pref('lastSite:' + t.id, '');
    // resume on the last site unless it has been failing lately; else the best-ranked site
    const lastOne = sites.find(s => s.url === lastSite);
    const best = lastOne && (watch.scores[lastOne.key]?.score ?? 0.5) >= 0.3 ? lastOne : sites[0];
    const play = (s, e) => watch.watchOn(t, s, e).catch(err => toast(String(err)));
    const going = hist && (last || hist.pos > 0);
    const epName = ep ? ` S${ep.season} E${ep.episode}` : '';
    const pick = () => modal('Watch on', h('div', { class: 'sites-grid' }, sites.slice(0, 40).map(s => siteCard(s, () => { closeModal(); play(s, ep); }, s === best))), [{ label: 'Close' }]);
    const facts = [['Cast', t.cast], ['Director', t.director], ['Country', t.country]].filter(x => x[1]);
    info.replaceChildren(...[...words(),
      facts.length ? h('div', { class: 'facts' }, facts.flatMap(([k, v]) => [h('span', {}, k), h('span', {}, v)])) : null,
      h('div', { class: 'btns' },
        best ? h('button', { class: 'btn primary', title: `On ${best.name}`, onclick: () => play(best, ep) }, icon('play'), `${going ? 'Resume' : 'Watch'}${epName} on ${best.name}`)
          : h('button', { class: 'btn primary', onclick: () => go('settings', 'sources') }, icon('plus'), 'Add sources to watch'),
        sites.length > 1 ? h('button', { class: 'btn', onclick: pick }, icon('swap'), 'Other sites') : null,
        mineButton(t),
        t.trailer ? h('button', { class: 'btn', onclick: () => openExternal('https://www.youtube.com/watch?v=' + t.trailer) }, icon('film'), 'Trailer') : null)].filter(Boolean));
    if (t.episodes.length) {
      const seasons = [...new Set(t.episodes.map(e => e.season))].sort((a, b) => (a === 0) - (b === 0) || a - b);
      const epsBox = h('div', { class: 'eps' });
      const drawEps = () => epsBox.replaceChildren(...t.episodes.filter(e => e.season === season).map(e => h('div', { class: 'ep', ...press(() => { ep = e; best ? play(best, e) : toast('Add sources first'); }, `Episode ${e.episode}, ${e.name}`) },
        pic('th', e.thumb, String(e.episode), e === ep ? h('span', { class: 'tag' }, going ? 'Up next' : 'Start here') : null),
        h('b', { title: e.name }, `${e.episode}. ${e.name || 'Episode ' + e.episode}`), h('small', {}, e.overview))));
      drawEps();
      page.add(heading('Episodes'), seasons.length > 1 ? chips(seasons.map(s => [s, s === 0 ? 'Specials' : `Season ${s}`]), season, s => { season = s; drawEps(); }) : null, epsBox);
    } else if (sites.length) {
      page.add(heading('Watch on'), h('div', { class: 'sites-grid' }, sites.slice(0, 24).map(s => siteCard(s, () => play(s, ep), s === best))));
    }
    if (t.genres) {   // something to go on to
      const g = t.genres.split(' · ').find(x => cat.GENRES.includes(x));
      if (g && !t.anime) lateRow(page, 'More like this', g, cat.catalog(t.type, g).then(l => l.filter(x => x.id !== t.id)), () => go(t.type === 'movie' ? 'movies' : 'tv', g));
    }
  },

  async downloads(page) {
    const [list, folder] = await Promise.all([invoke('downloads_list'), invoke('downloads_folder')]);
    page.clear();
    page.add(h('h1', {}, 'Downloads'));
    if (!list.length) return page.add(notice('download', 'Nothing downloaded yet', 'While a movie or episode plays in LetsPlayer, press D or its download button. It is saved here as an MP4.'));
    page.add(h('p', { class: 'muted' }, 'Saved as MP4 in ', h('a', { href: '#', onclick: e => { e.preventDefault(); window.__TAURI__.opener.revealItemInDir(folder); } }, folder)));
    const again = () => go('downloads', null, { back: true, still: true, scroll: main().scrollTop });
    const size = d => d.bytes > 1e9 ? (d.bytes / 1073741824).toFixed(1) + ' GB' : (d.bytes / 1048576).toFixed(0) + ' MB';
    page.add(h('div', { class: 'list' }, list.map(d => h('div', { class: 'item still' },
      pic('thumb', d.image, d.title),
      h('div', { class: 'grow' }, h('b', {}, [d.title, d.episode].filter(Boolean).join(' · ')),
        h('small', {}, d.status === 'running' ? `${Math.round(d.progress * 100)}% · ${size(d)}` : d.status === 'failed' ? 'Failed: ' + d.error : d.status === 'done' ? `Ready · ${size(d)}` : d.status),
        d.status === 'running' ? h('div', { class: 'progress' }, h('i', { style: { width: `${d.progress * 100}%` } })) : null),
      d.status === 'done' ? h('button', { class: 'btn small primary', onclick: () => invoke('download_play', { id: d.id }).catch(e => toast(String(e))) }, 'Play') : null,
      d.status === 'running' ? h('button', { class: 'btn small', onclick: () => invoke('download_cancel', { id: d.id }) }, 'Cancel')
        : h('button', { class: 'icon-btn', title: 'Remove', 'aria-label': `Remove ${d.title}`, onclick: () => {
          const drop = deleteFile => async () => { await invoke('download_remove', { id: d.id, deleteFile }); again(); };
          if (d.status !== 'done') return drop(false)();
          modal(`Remove ${d.title}?`, h('p', {}, 'Take it off this list and keep the video file, or delete the file from your PC too.'),
            [{ label: 'Cancel' }, { label: 'Keep the file', onclick: drop(false) }, { label: 'Delete the file', danger: true, onclick: drop(true) }]);
        } }, icon('close'))))));
  },

  async settings(page, want) {
    const names = { sources: 'Sources', player: 'Player', network: 'Sites and network', look: 'Appearance', trackers: 'Trackers', data: 'Your data' };
    section = names[want] ? want : section;
    const box = h('div', { class: 'settings' });
    const tabs = h('div', { class: 'tabs' }, Object.entries(names).map(([k, l]) => h('button', { class: k === section ? 'on' : '', onclick: () => go('settings', k, { back: true, still: true }) }, l)));
    let group;
    const part = title => { group = h('div', { class: 'group' }); box.append(h('h2', {}, title), group); };
    const put = el => group.append(el);
    const again = () => go('settings', section, { back: true, still: true, scroll: main().scrollTop });
    const words = (title, note) => h('div', { class: 'grow' }, h('b', {}, title), note ? h('small', {}, note) : null);
    const toggle = (key, def, title, note, after) => put(h('label', { class: 'set' }, words(title, note),
      h('input', { type: 'checkbox', class: 'toggle', role: 'switch', checked: pref(key, def), onchange: async e => { await setPref(key, e.target.checked); after?.(e.target.checked, e.target); } })));
    const row = (title, note, ...right) => put(h('div', { class: 'set' }, words(title, note), ...right));
    const small = (label, onclick, cls = '') => h('button', { class: 'btn small ' + cls, onclick }, label);
    const choose = (title, note, options, now, done) => {   // [[value, label]]
      if (!options.some(o => o[0] === now)) options = [[now, now], ...options];
      put(h('label', { class: 'set' }, words(title, note), h('select', { class: 'text', onchange: e => done(e.target.value) }, options.map(([v, l]) => h('option', { value: v, selected: v === now }, l)))));
    };

    if (section === 'sources') {
      const v = await invoke('sources_view');
      part('Sources');
      if (!v.indexes.includes(v.default_index)) row('AnantPlay index', 'Streaming sites by category and language, free TV channels, sports events and title links', small('Add', addDefaultIndex, 'primary'));
      for (const idx of v.indexes) {
        const name = idx === v.default_index ? 'AnantPlay index' : idx;
        row(name, name === idx ? null : idx, small('Remove', async () => { if (await ask('Remove this index?', `${name} and the lists it brought go away. Sites you added yourself stay.`, 'Remove')) { await invoke('index_remove', { url: idx }); again(); } }));
        for (const src of v.listed[idx] || []) {
          if (src.adult && !pref('adult', false)) continue;
          const usable = !!src.type && ['sites', 'playlist', 'deeplinks', 'events'].includes(src.type);
          put(h('label', { class: 'set sub' + (usable ? '' : ' off') }, words(src.name || src.url, src.description || src.type),
            h('input', { type: 'checkbox', class: 'toggle', role: 'switch', disabled: !usable, checked: v.added.some(a => a.url === src.url), onchange: async e => {
              const el = e.target, on = el.checked;
              el.disabled = true;
              toast(on ? `Downloading ${src.name || 'the list'}…` : 'Removed', on ? 15000 : 2500);
              try { on ? await invoke('source_add', { source: src }) : await invoke('source_remove', { url: src.url }); if (on) toast('Added'); }
              catch (err) { el.checked = !on; toast(String(err)); }
              el.disabled = false;
            } })));
        }
      }
      part('Your own');
      row('Index', 'A JSON list of sources, or the older "name|url" text list', small('Add', () => askUrl('Add an index', 'https://example.com/index.json', async url => { await invoke('index_add', { url, addDefaults: false }); again(); })));
      row('Site', 'Shown first in its row on Home', small('Add', addSiteDialog));
      row('Playlist or TV provider', 'M3U, Xtream Codes or a Stalker portal', small('Add', addPlaylistDialog));
      row('Refresh lists', 'They refresh by themselves every 12 hours', small('Refresh', async () => { toast('Refreshing…', 15000); try { await invoke('sources_refresh', { force: true }); toast('Up to date'); } catch (e) { toast(String(e)); } }));
    }

    if (section === 'player') {
      part('Player');
      toggle('anantPlayer', true, 'LetsPlayer', 'Plays what the sites find, and goes on from another site when one stops. Off: a site plays it in its own player, and P on the page hands it over');
      toggle('fullscreen', true, 'Start full screen');
      toggle('autoSkip', false, 'Skip intros and recaps', 'Off: the player offers it, press S');
      part('Languages');
      const lang = new Intl.DisplayNames(['en'], { type: 'language' });
      choose('Subtitles', 'Picked first when a stream has several', LANGS.map(([c, two]) => [c, lang.of(two)]).sort((a, b) => a[1].localeCompare(b[1])), pref('subLang', 'eng'), v => setPref('subLang', v));
      choose('Audio', 'Every film is looked for in it, on several sites at once. When none has it in time the film starts as it is, and the search goes on behind it', [['', 'The stream\'s own'], ...AUDIO.map(c => [c, lang.of(c)])], pref('audioLang', ''), async v => { await setPref('audioLang', v); window.dispatchEvent(new Event('language-set')); });
      choose('Anime audio', 'For sites whose anime pages say Sub or Dub', [['sub', 'Subtitled'], ['dub', 'Dubbed']], pref('animeAudio', 'sub'), v => setPref('animeAudio', v));
    }

    if (section === 'network') {
      part('Sites');
      toggle('autoSwitch', true, 'Switch sites automatically', 'When a site is slow or fails, the next best ones are tried too, up to 5, and the first that delivers video plays');
      toggle('adblock', true, 'Block ads, pop-ups and redirects', 'HaGeZi Pro mini and pop-up lists, refreshed weekly');
      row('Site ranking', 'Learned from which sites work and how fast', small('Reset', async () => { if (await ask('Reset the site ranking?', 'Let\'s Play forgets which sites worked and starts learning again.', 'Reset')) { await invoke('site_stats_reset'); await watch.loadSites(); toast('Site ranking reset'); } }));
      toggle('adult', false, '18+', 'Shows the Mature lists of the sources you added', () => watch.loadSites());
      part('Network');
      toggle('warp', false, 'Cloudflare WARP', 'For sites your network blocks. Only Let\'s Play goes through it, no VPN driver', async (on, el) => {
        toast(on ? 'Connecting WARP…' : 'WARP off', on ? 20000 : 2500);
        try { await invoke('warp_set', { on }); if (on) toast('WARP on'); }
        catch (e) { toast('WARP: ' + e); setPref('warp', false); el.checked = false; }
        updateWarpDot();
      });
      row('WARP DNS', 'DNS servers asked first, such as your router\'s, separated by commas', h('input', { class: 'text', value: pref('warpDns', ''), placeholder: 'Automatic', 'aria-label': 'WARP DNS', onchange: e => setPref('warpDns', e.target.value.trim()) }));
      choose('Country', 'For sports events and languages', [['', 'From Windows'], ...countries()], pref('region', ''), v => setPref('region', v));
      part('Live TV');
      toggle('hideDead', true, 'Hide channels that did not start');
      row('Hidden channels', 'Bring them all back', small('Show again', async () => { await setPref('iptvDead', []); toast('All channels show again'); }));
    }

    if (section === 'look') {
      part('Appearance');
      choose('Liquid glass', 'The side bar and dialogs bend and blur what is behind them, on the graphics card. Automatic turns it off when there is none',
        [['auto', 'Automatic'], ['on', 'On'], ['off', 'Off (solid)']], pref('glass', 'auto'), async v => { await setPref('glass', v); glass.apply(); });
      part('Keys');
      for (const [k, what] of [['Arrows, Enter', 'Move between cards and open one'], ['Ctrl+F or /', 'Search'], ['Esc, Alt+←, Backspace', 'Back'], ['Alt+→', 'On a site\'s page: try the next site']]) row(what, null, h('span', { class: 'muted' }, k));
    }

    if (section === 'trackers') {
      part('Trackers');
      for (const sv of sync.services) {
        const signed = sync.signedIn(sv.id);
        row(sv.name, signed ? 'Connected. Titles you watch to 80% are marked watched' : sv.note, small(signed ? 'Disconnect' : 'Connect', async () => {
          if (signed) { if (!await ask(`Disconnect ${sv.name}?`, 'What you watch is no longer marked there.', 'Disconnect')) return; sync.signOut(sv.id); }
          else try { await sync.connect(sv.id); } catch (e) { toast(`${sv.name}: ${e}`); }
          if (route.name === 'settings') again();
        }, signed ? '' : 'primary'));
      }
    }

    if (section === 'data') {
      const [info, folder] = await Promise.all([invoke('app_info'), invoke('downloads_folder')]);
      part('Your data');
      row('Downloads folder', folder, small('Change', async () => { const d = await window.__TAURI__.dialog.open({ directory: true }); if (d) { await setPref('downloadDir', d); again(); } }));
      row('Continue watching', 'What you watched and where you stopped', small('Clear', async () => { if (await ask('Clear Continue watching?', 'Every title loses the place where you stopped. This cannot be undone.', 'Clear')) { await invoke('history_clear'); toast('Cleared'); } }));
      row('Recent searches', null, small('Clear', async () => { await setPref('searches', []); toast('Cleared'); }));
      part('About');
      row('Updates', update.line(), small(update.state.version ? 'See what is new' : 'Check now', async () => { if (await update.ask()) again(); }));
      toggle('updateCheck', true, 'Look for updates automatically', 'When the app starts and every few hours. Nothing is downloaded until you say so');
      row(`Let\'s Play for Windows ${info.version}`, `${info.adblockHosts.toLocaleString()} blocked hosts · data in ${info.dataDir}`, small('Source code', () => openExternal('https://github.com/notashock/letsplay')));
    }
    page.clear();
    page.add(h('h1', {}, 'Settings'), h('div', { class: 'settings-page' }, tabs, box));
  },
};
let section = 'sources';   // the open section of Settings

// ISO 639-2 (what players and subtitle sources use) with the two letters Windows names it by
const AUDIO = 'en hi ta te ml kn bn mr gu pa ur es pt fr de it ru tr ar id ja ko zh'.split(' ');
const LANGS = 'ara:ar ben:bn bul:bg zho:zh hrv:hr ces:cs dan:da nld:nl eng:en est:et fin:fi fra:fr deu:de ell:el guj:gu heb:he hin:hi hun:hu ind:id ita:it jpn:ja kan:kn kor:ko lav:lv lit:lt msa:ms mal:ml mar:mr nor:no fas:fa pol:pl por:pt pan:pa ron:ro rus:ru srp:sr sin:si slk:sk slv:sl spa:es swe:sv tam:ta tel:te tha:th tur:tr ukr:uk urd:ur vie:vi'.split(' ').map(x => x.split(':'));
const COUNTRIES = 'AE AR AT AU BD BE BG BR CA CH CL CN CO CZ DE DK EE EG ES FI FR GB GR HK HR HU ID IE IL IN IQ IR IS IT JP KE KR KW LK LT LV MA MX MY NG NL NO NP NZ PE PH PK PL PT QA RO RS RU SA SE SG SI SK TH TN TR TW UA US VE VN ZA'.split(' ');
const countries = () => { const n = new Intl.DisplayNames(['en'], { type: 'region' }); return COUNTRIES.map(c => [c, n.of(c)]).sort((a, b) => a[1].localeCompare(b[1])); };

/** A row of chips, one picked: [key, label, count?, icon?]. It marks the pick itself (`set`), so the row keeps its place and its scroll. */
function chips(options, now, pick) {
  const row = h('div', { class: 'chips' }, options.map(([k, label, , ic]) => {
    const b = h('button', { class: 'chip', onclick: () => { row.set(k); pick(k); } }, ic ? icon(ic) : null, label);
    b.key = k;
    return b;
  }));
  row.set = k => { for (const c of row.children) { const on = c.key === k; c.classList.toggle('on', on); c.setAttribute('aria-pressed', on); } };
  row.set(now);
  return row;
}

const QUICK = 14;   // chips beside the button; the whole list is behind it

/**
 * One line of filters: buttons that open a whole list (`more`, then this list's own), and its first few choices as chips beside them.
 * A choice from further down the list takes a chip of its own after the first one.
 */
function filters(name, options, now, pick, ...more) {
  const bar = h('div', { class: 'filters' });
  const draw = k => {
    const quick = options.slice(0, QUICK), far = options.find(o => o[0] === k);
    if (far && !quick.includes(far)) quick.splice(1, 0, far);
    const all = h('button', { class: 'facet', 'aria-haspopup': 'dialog', onclick: () => pickFrom(name, options, k, choose) }, icon('grid'), name);
    bar.replaceChildren(...more.filter(Boolean), ...(options.length > 8 ? [all] : []), chips(quick, k, choose));
  };
  const choose = k => {
    const row = bar.querySelector('.chips');
    if ([...row.children].some(c => c.key === k)) row.set(k); else draw(k);
    now = k;
    pick(k);
  };
  draw(now);
  return bar;
}

/** A button that shows what is picked from a long list ("Hindi") and opens the list; the first choice means any. */
function facet(name, options, now, pick) {
  const label = h('span'), b = h('button', { class: 'facet', 'aria-haspopup': 'dialog', onclick: () => pickFrom(name, options, now, k => { now = k; draw(); pick(k); }) }, label, icon('down'));
  const draw = () => { label.textContent = now === options[0][0] ? name : options.find(o => o[0] === now)?.[1] || now; b.classList.toggle('on', now !== options[0][0]); };
  draw();
  return b;
}

/** The whole list of a filter in a dialog, with how many each choice has, and a box to narrow a very long one. */
function pickFrom(name, options, now, pick) {
  const list = h('div', { class: 'options' });
  const draw = q => list.replaceChildren(...options.filter(o => find.plain(o[1]).includes(find.plain(q))).slice(0, 300).map(([k, label, n]) =>
    h('button', { class: 'option' + (k === now ? ' on' : ''), 'aria-pressed': k === now, onclick: () => { closeModal(); pick(k); } }, h('span', {}, label), n ? h('small', {}, n.toLocaleString()) : null)));
  draw('');
  modal(name, [options.length > 40 ? h('input', { class: 'text', placeholder: `Find a ${name.toLowerCase()}`, 'aria-label': `Find a ${name.toLowerCase()}`, oninput: e => draw(e.target.value) }) : null, list].filter(Boolean), [{ label: 'Close' }]);
}

/** A search field with a way to empty it. */
function searchBox(placeholder, value, oninput) {
  const input = h('input', { type: 'search', placeholder, value, 'aria-label': placeholder, spellcheck: 'false', autocomplete: 'off', oninput: e => oninput(e.target.value) });
  return h('label', {}, icon('search'), input, h('button', { class: 'icon-btn', title: 'Clear', 'aria-label': 'Clear', onclick: e => { e.preventDefault(); input.value = ''; oninput(''); input.focus(); } }, icon('close')));
}

/** Home's opening picture. The next picture is loaded before it shows; the bar in the dot is the clock, so pointing at the picture (or leaving the window) stops both. */
function drawHero(hero, items) {
  let at = -1;
  const shots = [h('div', { class: 'shot' }), h('div', { class: 'shot' })], words = h('div', { class: 'words' });
  const dots = h('div', { class: 'dots' }, items.map((t, i) => h('button', { 'aria-label': `Show ${t.name}`, onclick: () => show(i) }, h('i'))));
  const show = i => {
    if (i === at) return;
    const t = items[i], img = new Image();
    const ready = () => {
      if (!hero.isConnected) return;
      const first = at < 0;
      at = i;
      shots.reverse();
      shots[0].style.backgroundImage = `url("${t.background}")`;
      shots[0].classList.add('on');
      shots[1].classList.remove('on');
      [...dots.children].forEach((d, j) => d.classList.toggle('on', j === i));
      const write = () => {
        words.replaceChildren(h('h1', {}, t.name), h('div', { class: 'meta' }, [t.year, t.rating && '★ ' + t.rating, t.genres].filter(Boolean).map(x => h('span', {}, x))), h('p', {}, t.overview),
          h('div', { class: 'btns' }, h('button', { class: 'btn primary', onclick: () => go('title', t) }, icon('play'), 'Watch'), mineButton(t)));
        hero.classList.remove('swap');
      };
      if (first) write(); else { hero.classList.add('swap'); setTimeout(write, 250); }
    };
    img.onload = img.onerror = ready;
    img.src = t.background;
  };
  if (!matchMedia('(prefers-reduced-motion: reduce)').matches) dots.addEventListener('animationend', () => show((at + 1) % items.length));
  hero.replaceChildren(...shots, words, dots);
  show(0);
}

async function tab(page, type, label, genre) {
  genre = genre || '';
  await watch.loadSites();
  const sites = watch.siteData.rows.find(r => r.cat === (type === 'movie' ? 'Movies' : 'TV'))?.sites || [];
  const name = type === 'movie' ? 'movies' : 'tv';
  page.clear();
  page.add(headline(label, type === 'movie' ? 'Movies' : 'TV', sites.length), filters('Genre', ['', 'New', ...cat.GENRES].map(g => [g, g || 'Popular']), genre, g => go(name, g, { back: true, still: true })));
  if (!sites.length) page.add(noSources());
  await pagedGrid(page, skip => cat.catalog(type, genre, skip));
}

/** A tab's name and, across from it, the way to its sites: the posters start right below instead of under a row of site cards. */
const headline = (label, cat, sites) => h('div', { class: 'headline' }, h('h1', {}, label),
  sites ? h('button', { class: 'btn small', onclick: () => go('sites', cat) }, `${sites} sites`, icon('right')) : null);

/** Runs `more` whenever `el` is within a screen of being seen, until it returns false. */
function whenNear(page, el, more) {
  let busy = false;
  const near = () => el.getBoundingClientRect().top < main().clientHeight * 2;
  const look = async () => {
    if (busy || !page.live()) return;
    busy = true;
    let on = true;
    while (on && page.live() && near()) on = await more();   // a tall window or a short page of titles: keep going until the screen is full
    busy = false;
  };
  const seen = new IntersectionObserver(look, { root: main(), rootMargin: '100%' });
  seen.observe(el);
  main().addEventListener('scroll', function f() { if (!page.live()) { seen.disconnect(); return main().removeEventListener('scroll', f); } look(); }, { passive: true });
}

/** Posters, a page at a time as you scroll. */
async function pagedGrid(page, load) {
  const grid = h('div', { class: 'grid' }, waiting(18)), end = h('div', { style: { minHeight: '1px' } });
  page.add(grid, end);
  let skip = 0;
  const seen = new Set();
  const more = async () => {
    const got = await load(skip);
    if (!page.live()) return false;
    if (!skip) grid.replaceChildren();
    if (got.failed) {   // not the end of the list: say so, and go on from here when asked
      end.replaceChildren(offline(async () => { end.replaceChildren(h('div', { class: 'spinner' })); if (await more()) whenNear(page, end, more); }));
      return false;
    }
    end.replaceChildren();
    const fresh = got.filter(t => !seen.has(t.id));
    fresh.forEach(t => seen.add(t.id));
    grid.append(...fresh.map(posterCard));
    skip += 20;
    return fresh.length > 0;
  };
  if (await more()) whenNear(page, end, more);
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
  modal(e.title, h('div', { class: 'list' }, e.links.map(l => h('div', { class: 'item', ...press(() => { closeModal(); invoke('open_site', { url: l.url, ctx: { site: l.name, siteUrl: l.url, title: e.title } }); }, l.name) },
    badge(favicon(l.url), l.name), h('div', { class: 'grow' }, h('b', {}, l.name), h('small', {}, l.url))))), [{ label: 'Close' }]);
}

function askUrl(title, placeholder, done) {
  const input = h('input', { class: 'text', placeholder, 'aria-label': title });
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
  invoke('warp_status').then(p => { const d = $('#warpdot'); d.classList.toggle('on', p > 0); d.title = p > 0 ? 'WARP is on' : 'WARP is off'; });
}

// ---------------------------------------------------------------- start

function sidebar() {
  const nav = (r, pic, label) => h('button', { class: 'nav', 'data-route': r, title: label, onclick: () => {
    if (route.name !== r) return go(r);
    main().scrollTo({ top: 0, behavior: 'smooth' });   // the open one again: back to its top
  } }, icon(pic), h('span', {}, label));
  $('#side').replaceChildren(
    nav('search', 'search', 'Search'), nav('home', 'home', 'Home'), nav('movies', 'movies', 'Movies'), nav('tv', 'tv', 'TV'), nav('sports', 'sports', 'Sports'), nav('anime', 'anime', 'Anime'), nav('iptv', 'iptv', 'Live TV'),
    nav('downloads', 'download', 'Downloads'),
    h('div', { class: 'grow' }),
    h('button', { class: 'nav', id: 'warpdot', onclick: () => go('settings', 'network') }, icon('shield'), h('span', {}, 'WARP')),
    nav('settings', 'settings', 'Settings'));
}

// ---- arrows ----
// From a focused card the arrows go to the nearest thing that way: its row or column first, then whatever is closest.
function step(key) {
  const from = document.activeElement;
  const root = $('#modal').classList.contains('on') ? $('#modal') : document;
  const a = from.getBoundingClientRect(), across = key === 'ArrowLeft' || key === 'ArrowRight', dir = key === 'ArrowRight' || key === 'ArrowDown' ? 1 : -1;
  let best = null, least = Infinity;
  for (const el of root.querySelectorAll('button:not(:disabled):not([tabindex="-1"]), input, select, a[href], [tabindex="0"]')) {
    if (el === from || from.contains(el) || (el.classList.contains('icon-btn') && el.closest('[role=button]'))) continue;
    const b = el.getBoundingClientRect();
    if (!b.width) continue;
    const ahead = across ? (dir > 0 ? b.left - a.right : a.left - b.right) : (dir > 0 ? b.top - a.bottom : a.top - b.bottom);
    if (ahead < -4) continue;
    const side = across ? Math.max(0, b.top - a.bottom, a.top - b.bottom) : Math.max(0, b.left - a.right, a.left - b.right);
    if (across && side > 0) continue;   // left and right stay on the line
    const off = across ? Math.abs(b.top + b.bottom - a.top - a.bottom) / 2 : Math.abs(b.left - a.left);
    const d = Math.max(0, ahead) * (across ? 1 : 2) + side * 3 + off * .3;
    if (d < least) { least = d; best = el; }
  }
  if (!best) return false;
  best.focus({ preventScroll: true });
  best.scrollIntoView({ block: best.closest('#main') ? 'center' : 'nearest', inline: 'nearest', behavior: 'smooth' });
  return true;
}

async function start() {
  await loadPrefs();
  sidebar();
  glass.init();
  watch.init(go);
  sync.init(() => route.name === 'settings' && go('settings', null, { back: true, still: true }));
  let last = 0;
  listen('downloads', () => {   // progress comes many times a second: the list is drawn again at most once a second
    if (route.name !== 'downloads' || last) return;
    last = setTimeout(() => { last = 0; if (route.name === 'downloads' && !$('#modal').classList.contains('on')) go('downloads', null, { back: true, still: true, scroll: main().scrollTop }); }, 700);
  });
  listen('warp', updateWarpDot);
  update.init();
  listen('site-closed', () => go(null, null, { refreshOnly: true }));
  window.addEventListener('ap-back', goBack);
  main().addEventListener('scroll', () => document.body.classList.toggle('scrolled', main().scrollTop > 24), { passive: true });
  document.addEventListener('keydown', e => {
    const typing = /INPUT|TEXTAREA|SELECT/.test(e.target.tagName) && e.target.type !== 'checkbox';
    if (e.key === 'Escape' || (e.altKey && e.key === 'ArrowLeft') || e.key === 'BrowserBack' || (e.key === 'Backspace' && !typing)) { e.preventDefault(); return goBack(); }
    if ((e.ctrlKey && e.key === 'f') || (e.key === '/' && !typing)) {
      e.preventDefault();
      const box = route.name === 'search' && $('.search-box input');
      return box ? box.focus() : go('search');
    }
    if ((e.key === 'Enter' || e.key === ' ') && e.target.matches('[role=button]')) { e.preventDefault(); return e.target.click(); }
    if (/^Arrow/.test(e.key) && !e.altKey && !e.ctrlKey && !e.shiftKey && e.target.tagName !== 'SELECT') {
      if (typing && e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;   // moving in the text
      if (e.target !== document.body && e.target.id !== 'main' && e.target.matches(':focus-visible, input') && step(e.key)) e.preventDefault();
    }
  });
  document.addEventListener('mouseup', e => { if (e.button === 3) goBack(); });
  updateWarpDot();
  go('home');
}
start();
