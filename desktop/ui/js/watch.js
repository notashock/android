// Everything between "press Play" and the player: picking a site for a title, opening the title's page there,
// intro/credits times, subtitles, cast, downloads and the trackers (port of TitleActivity's Watch on, Skips.java,
// Subs.java, Cast.java and the sync classes). Rust does the windows and processes; this file decides what to ask.
import { invoke, listen, json, http, h, modal, toast, pref, setPref, closeModal, favicon } from './api.js';
import { animeIds } from './catalog.js';
import * as sync from './sync.js';
import * as loading from './loading.js';

export let siteData = { rows: [], languages: {} };
/** What the app learned about each site (src/ranking.rs): { key: { score, rate, avgMs, tries } }. */
export let scores = {};
export async function loadSites() {
  siteData = await invoke('sites');
  await loadScores();
  return siteData;
}
async function loadScores() {
  const keys = [...new Set(siteData.rows.flatMap(r => r.sites.map(s => s.key)))];
  scores = await invoke('site_scores', { sites: keys }).catch(() => ({}));
}

/** LetsPlayer plays the film, and the sites are only asked for it out of sight, where nobody can answer a human check. */
const ours = () => pref('anantPlayer', true);

/** The site has films in several audio languages: what its films showed (src/ranking.rs), else what its list says of it. */
export const multiAudio = s => scores[s.key]?.multi ?? (s.tags || []).some(t => /(dual|multi)[ -]?(audio|lang)/i.test(t));

/** How good a site looks for a title right now: the learned score, plus a nudge for sites that open the title
 * directly (no search step), that have several audio languages, that the user picks often, or that do not start with a human check. */
function rankValue(s, uses) {
  const score = scores[s.key]?.score ?? 0.5;
  return score * (scores[s.key]?.multi == null && multiAudio(s) ? 1.4 : 1) + (s.linked ? 0.2 : 0) + Math.min(uses[s.key] || 0, 20) * 0.005 - (s.cloudflare ? (ours() ? 0.4 : 0.1) : 0);
}

/** Sites to watch a title on, best first (see rankValue). */
export function sitesFor(t) {
  const want = t.anime ? ['Anime', 'TV', 'Movies'] : t.type === 'series' ? ['TV', 'Movies'] : ['Movies', 'TV'];
  const key = t.anime ? 'anime' : t.type === 'series' ? (t.episodes?.length ? 'episode' : 'tv') : 'movie';
  const seen = new Set();
  const out = [];
  for (const cat of want) for (const s of (siteData.rows.find(r => r.cat === cat)?.sites || [])) {
    if (seen.has(s.key)) continue;
    seen.add(s.key);
    out.push({ ...s, linked: s.links.includes(key) || (key === 'episode' && s.links.includes('tv')) });
  }
  const uses = pref('siteUses', {});
  return out.sort((a, b) => (rankValue(b, uses) - rankValue(a, uses)) || (b.pick - a.pick));
}

/** The title being opened and the sites it was tried on, for "Next site" and for switching without AnantPlayer. */
let chain = null;
const MAX_SITES = 8;

/** Title `t` (episode `ep` for a series) on site `s`: its own page when the title links know it, else the site's search. */
async function entry(t, s, ep) {
  const vars = { tmdb: t.tmdb || '', imdb: t.id.startsWith('tt') ? t.id : '', season: String(ep?.season ?? ''), episode: String(ep?.episode ?? '') };
  if (t.anime) {
    const ids = await animeIds(t.id);
    Object.assign(vars, { kitsu: t.id.replace('kitsu:', ''), mal: String(ids.myanimelist || ''), anilist: String(ids.anilist || ''), anidb: String(ids.anidb || ''), audio: pref('animeAudio', 'sub') });
  }
  const key = t.anime ? 'anime' : t.type === 'series' ? (ep ? 'episode' : 'tv') : 'movie';
  let url = await invoke('deeplink', { siteUrl: s.url, key, vars });
  let page = !!url;   // the very episode, not only its show
  if (!url && key === 'episode') { url = await invoke('deeplink', { siteUrl: s.url, key: 'tv', vars }); page = false; }
  const ctx = {
    site: s.name, siteUrl: s.url, title: t.name, id: t.id, kind: t.type, image: t.background || t.poster || '',
    season: ep?.season || 0, episode: ep?.episode || 0, search: url ? '' : t.name, year: String(t.year || ''), key: s.key,
  };
  return { url: url || s.url, ctx, page };
}

/** Opens title `t`, beginning with site `s`. The next best sites go along: when `s` is slow or fails, src/race.rs goes on to
 * them, and the player does when the film stops half-way. All of it happens behind the loading screen.
 * `auto` marks a hand-over from a site that did not work. */
export async function watchOn(t, s, ep = null, auto = false) {
  if (auto && chain) chain.tried.push(s.key);
  else chain = { t, ep, tried: [s.key] };
  const tried = chain.tried;
  if (ours()) loading.show({ title: t.name, season: ep?.season, episode: ep?.episode, image: t.background || t.poster || '' });
  else toast(`Opening ${s.name}…`);
  const turn = loading.turn();
  skips({ id: t.id, tmdb: t.tmdb, season: ep?.season || 0, episodeNumber: ep?.episode || 0 });   // kept by then
  try {
    await line(t, s, ep, tried, turn);
  } catch (e) {
    if (turn === loading.turn()) loading.hide();
    throw e;
  }
}

async function line(t, s, ep, tried, turn) {
  const uses = pref('siteUses', {});
  uses[s.key] = (uses[s.key] || 0) + 1;
  setPref('siteUses', uses);
  setPref('lastSite:' + t.id, s.url);
  const first = await entry(t, s, ep);
  const spares = [];
  for (const x of sitesFor(t)) {
    if (spares.length >= MAX_SITES - 1) break;
    // out of sight nobody can answer a human check or pick an episode: such a site is only good in front
    if (x.key === s.key || tried.includes(x.key) || x.cloudflare) continue;
    const e = await entry(t, x, ep);
    if (!ep || e.page) spares.push(e);
  }
  if (turn !== loading.turn()) return;   // cancelled meanwhile
  await invoke('open_title', { line: [first, ...spares].map(({ url, ctx }) => ({ url, ctx })) });
}

/** Opens a page again that is known from the history only, with no title behind it. */
export async function openPage(url, ctx) {
  if (ours()) loading.show(ctx);
  await invoke('open_title', { line: [{ url, ctx }] }).catch(e => { loading.hide(); throw e; });
}

/** Where title `t` may be found in another audio language, best first: the site it plays from (its other servers), the sites
 * listed under that language, then the usual ones. */
export async function languageLine(t, req, code) {
  const ep = req.episodeNumber ? { season: req.season, episode: req.episodeNumber } : null;
  const name = new Intl.DisplayNames(['en'], { type: 'language' }).of(code).toLowerCase();
  const own = Object.entries(siteData.languages || {}).filter(([l]) => l.toLowerCase().includes(name)).flatMap(([, list]) => list).filter(s => !s.adult)
    .sort((a, b) => b.links.length - a.links.length).slice(0, 4);
  const usual = sitesFor(t);
  const now = usual.find(s => s.key === req.key);
  const seen = new Set(), line = [];
  for (const [s, trusted] of [...(now ? [[now, false]] : []), ...own.map(s => [s, true]), ...usual.map(s => [s, false])]) {
    if (line.length >= 10) break;
    if (seen.has(s.key) || s.cloudflare) continue;   // out of sight nobody can answer a human check
    seen.add(s.key);
    const e = await entry(t, s, ep);
    if (!ep || e.page) line.push({ url: e.url, ctx: e.ctx, trusted });
  }
  return line;
}

export function openSite(s) {
  return invoke('open_site', { url: s.url, ctx: { site: s.name, siteUrl: s.url } });
}

// ---- intro / credits ----

/** TheIntroDB by TMDB id, AniSkip for anime by MAL id: [{kind, start, end}] in seconds. */
export async function skips(req) {
  const out = [];
  try {
    if (req.tmdb) {
      const ep = req.episodeNumber ? `&season=${Math.max(1, req.season)}&episode=${req.episodeNumber}` : '';
      const r = await json(`https://api.theintrodb.org/v2/media?tmdb_id=${req.tmdb}${ep}`, { cache: 7 * 86400 });
      for (const kind of ['intro', 'recap', 'credits', 'preview'])
        for (const p of r[kind] || []) out.push({ kind, start: (p.start_ms ?? 0) / 1000, end: (p.end_ms ?? 1e9) / 1000 });
    }
    if (!out.length && req.id.startsWith('kitsu:') && req.episodeNumber) {
      const ids = await animeIds(req.id);
      if (ids.myanimelist) {
        const r = await json(`https://api.aniskip.com/v2/skip-times/${ids.myanimelist}/${req.episodeNumber}?types=op&types=ed&types=recap&episodeLength=0`, { cache: 7 * 86400 });
        for (const s of r.results || []) out.push({ kind: { op: 'intro', ed: 'credits', recap: 'recap' }[s.skipType] || s.skipType, start: s.interval.startTime, end: s.interval.endTime });
      }
    }
  } catch (e) { console.warn('skips', e); }
  return out;
}

// ---- subtitles ----

export async function findSubtitles(req) {
  if (!req.id) return [];
  const type = req.kind === 'series' || req.episodeNumber ? 'series' : 'movie';
  const id = type === 'series' && req.episodeNumber ? `${req.id}:${req.season || 1}:${req.episodeNumber}` : req.id;
  try {
    const r = await json(`https://opensubtitles-v3.strem.io/subtitles/${type}/${encodeURIComponent(id)}.json`, { cache: 86400 });
    return (r.subtitles || []).map(s => ({ url: s.url, lang: s.lang }));
  } catch { return []; }
}

/** The player's subtitle list asks for what there is online: [{name, urls}], the language from the settings first. */
async function onlineSubtitles(req) {
  const names = new Intl.DisplayNames(['en'], { type: 'language', fallback: 'none' });
  // OpenSubtitles has a few codes of its own
  const own = { pob: 'Portuguese (Brazil)', pb: 'Portuguese (Brazil)', zht: 'Chinese (traditional)', zhe: 'Chinese and English', spl: 'Spanish (Latin America)', ea: 'Spanish (Latin America)', scc: 'Serbian', mne: 'Montenegrin' };
  const name = code => { try { return own[code] || names.of(code) || code.toUpperCase(); } catch { return code; } };
  const all = new Map();
  for (const s of await findSubtitles(req)) {
    if (!/^https?:/.test(s.url || '') || !s.lang) continue;
    const n = name(s.lang);
    if (!all.has(n)) all.set(n, []);
    if (all.get(n).length < 12 && !all.get(n).includes(s.url)) all.get(n).push(s.url);
  }
  const mine = name(pref('subLang', 'eng'));
  const list = [...all].map(([name, urls]) => ({ name, urls })).sort((a, b) => (b.name === mine) - (a.name === mine) || a.name.localeCompare(b.name));
  await invoke('player_command', { args: ['script-message', 'ap-online', JSON.stringify(list)] });
}

// ---- cast ----

export async function castPicker(req, pos = 0) {
  const box = h('div', {}, h('div', { class: 'spinner' }), h('p', { class: 'muted' }, 'Looking for TVs on your network…'));
  modal('Cast to a TV', box, [{ label: 'Close' }]);
  const devices = await invoke('cast_devices').catch(() => []);
  if (!devices.length) { box.replaceChildren(h('p', {}, 'No TV found. The TV must be on the same Wi-Fi as this PC (Chromecast, or a DLNA TV / Let\'s Play on Android TV).')); return; }
  box.replaceChildren(h('div', { class: 'list' }, devices.map(d => h('div', {
    class: 'item', onclick: async () => {
      closeModal();
      toast(`Casting to ${d.name}…`);
      try { await invoke('cast_play', { device: d, url: req.url, audio: req.audio || [], headers: req.headers || {}, title: req.title, start: pos }); toast(`Playing on ${d.name}`); }
      catch (e) { toast(`Could not cast: ${e}`); }
    },
  }, h('div', { class: 'ico' }, d.kind === 'dlna' ? 'TV' : 'CC'), h('div', { class: 'grow' }, h('b', {}, d.name), h('small', {}, d.kind === 'dlna' ? 'DLNA' : 'Chromecast'))))));
}

export async function download(req) {
  try {
    await invoke('download_start', { title: req.title, episode: req.episode || '', image: req.image || '', url: req.url, audio: req.audio || [], headers: req.headers || {} });
    toast('Downloading: see Downloads');
  } catch (e) { toast(String(e)); }
}

// ---- wiring to the Rust events ----

let playing = null;
export function init(go) {
  loading.init();
  // a stream was found for a catalog title: add intro times, then play
  listen('handoff', async req => {
    const turn = loading.turn();
    let tmdb = '';
    const t = pref('titles', {})[req.id];
    if (t) tmdb = t.tmdb;
    // the film does not wait for them: they were asked for when the title was opened
    req.skips = await Promise.race([skips({ ...req, tmdb }), new Promise(r => setTimeout(() => r([]), 1500))]);
    if (turn !== loading.turn()) return;   // cancelled meanwhile
    await invoke('play_stream', { req }).catch(e => { loading.hide(); toast(String(e)); });
  });
  listen('player', p => {
    if (p.state === 'open') { playing = p; loading.done(); return; }
    playing = null;
    if (p.state === 'closed') {
      if (!p.started && p.req.iptv) toast('That channel did not start; it is hidden now (Settings → IPTV shows it again)');
      if (p.progress >= 0.8 && p.req.id) sync.watched(p.req).catch(e => console.warn('sync', e));
      go(null, null, { refreshOnly: true });
    }
  });
  listen('player-episode', async ({ dir, req }) => {
    if (!req.id) return;
    const t = pref('titles', {})[req.id];
    if (!t?.episodes?.length) return;
    const i = t.episodes.findIndex(e => e.season === req.season && e.episode === req.episodeNumber);
    const ep = t.episodes[i + (dir === 'next' ? 1 : -1)];
    if (!ep) return toast(dir === 'next' ? 'That was the last episode' : 'That is the first episode');
    const site = sitesFor(t).find(s => s.url === req.siteUrl) || { name: req.site, url: req.siteUrl, key: req.site, links: [] };
    watchOn(t, site, ep);
  });
  // another audio language was picked in the player; `hunt`: this stream has not got it
  listen('player-language', async ({ code, hunt, req }) => {
    await setPref('audioLang', code);
    const t = pref('titles', {})[req.id];
    if (!hunt || !req.id) return;
    const line = t ? await languageLine(t, req, code) : [];
    await invoke('player_language', { code, name: new Intl.DisplayNames(['en'], { type: 'language' }).of(code), anime: !!t?.anime, line });
  });
  listen('player-cast', ({ req, pos }) => castPicker(req, pos));
  listen('player-download', ({ req }) => download(req));
  listen('player-subtitles', ({ req }) => onlineSubtitles(req));
  listen('error', e => { loading.hide(); toast(String(e)); });
  // without AnantPlayer there is no race (src/race.rs): the site showed no video in time, so the next best one opens
  listen('site-failed', ({ site }) => {
    const c = chain;
    const name = c && sitesFor(c.t).find(x => x.key === site)?.name || site;
    if (!c || !pref('autoSwitch', true)) return toast(`${name} did not show a video`);
    const next = c.tried.length < MAX_SITES && sitesFor(c.t).find(x => !c.tried.includes(x.key));
    if (!next) { chain = null; return toast(`No site worked for ${c.t.name} (tried ${c.tried.length})`); }
    toast(`${name} did not work, trying ${next.name} (${c.tried.length + 1}/${MAX_SITES})`);
    watchOn(c.t, next, c.ep, true).catch(e => toast(String(e)));
  });
  // no site could play it: the app says so, and the site's own page opens only when you ask for it
  listen('nothing-worked', ({ ctx, url, tried }) => {
    chain = null;
    loading.hide();
    const t = pref('titles', {})[ctx.id];
    const ep = ctx.episode ? { season: ctx.season, episode: ctx.episode } : null;
    const again = async () => {
      const s = t && (sitesFor(t).find(x => x.key === ctx.key) || sitesFor(t)[0]);
      await (s ? watchOn(t, s, ep) : openPage(url, ctx)).catch(e => toast(String(e)));
    };
    modal(`${ctx.title} did not start`, h('p', { class: 'muted' }, tried > 1 ? `None of ${tried} sites could play this right now.` : `${ctx.site} could not play this right now.`), [
      { label: `Open ${ctx.site}`, onclick: () => invoke('open_own', { url, ctx }).catch(e => toast(String(e))) },
      { label: 'Try again', primary: true, onclick: again },
    ]);
  });
  // the page's "Next site" button (or Alt+→): the next best site not tried yet for this title
  listen('site-switch', () => {
    const c = chain;
    if (!c) return;
    const next = sitesFor(c.t).find(x => !c.tried.includes(x.key));
    if (!next) return toast(`No other site for ${c.t.name}`);
    toast(`Trying ${next.name}`);
    watchOn(c.t, next, c.ep, true).catch(e => toast(String(e)));
  });
  listen('site-closed', () => { chain = null; loading.hide(); });
  listen('site-stats', () => loadScores());
}

/** Remembers a title opened from the catalog, so the player can find its episodes and ids later. */
export function remember(t) {
  const all = pref('titles', {});
  all[t.id] = { id: t.id, name: t.name, type: t.type, tmdb: t.tmdb, anime: t.anime, poster: t.poster, background: t.background, year: t.year,
    episodes: (t.episodes || []).map(e => ({ season: e.season, episode: e.episode })) };
  const keys = Object.keys(all);
  if (keys.length > 300) delete all[keys[0]];
  setPref('titles', all);
}

export { favicon, http };
