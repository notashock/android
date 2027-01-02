// Home's own rows (ForYou.java on Android): what fits what you watched, and films, series and anime by language.
// This file fetches; taste.js decides. Everything is worked out on this PC: the history is not sent anywhere.
import { json, pref, region } from './api.js';
import * as cat from './catalog.js';
import * as taste from './taste.js';
import { plain } from './find.js';

const FILES = 'https://raw.githubusercontent.com/AnantPlay/scraper/main/languages/';   // new and popular titles of each language, built weekly
const TTL = 6 * 3600, DAY = 86400;
const kindOf = t => t.anime ? 'anime' : t.type === 'series' ? 'series' : 'movie';

// ---------------------------------------------------------------- a language's titles

const files = new Map();
/** A language's file: { movie: {popular, top, new}, series: {...} }, its titles marked with the language. Null when it cannot be read. */
function file(lang) {
  const hit = files.get(lang);
  if (hit && Date.now() - hit.at < 600e3) return hit.load;
  const load = json(FILES + encodeURIComponent(lang) + '.json', { cache: TTL }).then(r => {
    const out = {};
    for (const type of ['movie', 'series']) for (const part of ['popular', 'top', 'classic', 'new']) {
      (out[type] ||= {})[part] = (r[type]?.[part] || []).filter(x => /^tt\d+$/.test(x.id) && x.name).map(x => ({
        id: x.id, type, name: x.name, year: String(x.year || '').slice(0, 4), released: x.date || '', rating: x.rating || '', votes: x.votes || 0, pop: x.pop || 0, poster: x.poster || '', background: '',
        overview: '', genres: (x.genres || []).join(' · '), tmdb: String(x.tmdb || ''), anime: false, episodes: [], lang })).filter(t => !cat.unreleased(t));
    }
    return out;
  }).catch(e => { console.warn('language', lang, e); files.delete(lang); return null; });
  files.set(lang, { at: Date.now(), load });
  return load;
}
const has = (f, id) => f && ['movie', 'series'].some(t => Object.values(f[t]).some(l => l.some(x => x.id === id)));
const cartoon = t => t.lang === 'Japanese' && /animation/i.test(t.genres);   // shown as anime, not among the films

// ---------------------------------------------------------------- what you watched

/** The ISO country of a name as the catalog writes it ("South Korea"). */
let byName;
function country(name) {
  if (!byName) {
    const n = new Intl.DisplayNames(['en'], { type: 'region' });
    byName = new Map(Object.keys(taste.LOCAL).map(c => [n.of(c).toLowerCase(), c]));
    for (const [k, c] of [['usa', 'US'], ['uk', 'GB'], ['turkey', 'TR'], ['hong kong', 'HK'], ['czech republic', 'CZ']]) byName.set(k, c);
  }
  return byName.get(name.trim().toLowerCase()) || '';
}

/** The language a title was made in: its country's, or the one of them whose list it is on. '' when that does not say. */
export async function languageOf(t) {
  if (t.anime) return 'Japanese';
  const own = taste.languages(country((t.country || '').split(',')[0]));
  if (own.length < 2) return own[0] || '';
  const f = await Promise.all(own.map(file));
  return own.find((l, i) => has(f[i], t.id)) || '';
}

let last = { key: '', load: null };
/** Your titles as votes: { seen: [{ id, name, genres, lang, kind, w }], skip: ids not to recommend }. Newest first. */
export function watched(history) {
  const mine = pref('favorites', []), key = JSON.stringify([history.map(e => [e.id, e.title, e.episode, e.done, Math.round(10 * e.pos / (e.dur || 1))]), mine.map(t => t.id)]);
  if (last.key === key) return last.load;
  const load = (async () => {
    const gone = e => !e.done && e.dur > 0 && e.pos / e.dur < 0.1 && episode(e.episode) < 2;
    const votes = history.filter(e => e.id || e.url).slice(0, 60).map(e => ({
      left: gone(e), id: e.id, name: e.title, type: e.type, w: taste.weight({ days: (Date.now() / 1000 - e.time) / 86400, done: e.done, at: e.dur > 0 ? e.pos / e.dur : 0, episode: episode(e.episode) }) }));
    for (const t of mine.slice(0, 15)) if (!votes.some(v => v.id === t.id)) votes.push({ id: t.id, name: t.name, type: t.type, w: 0.4, list: true });
    let asked = 0;
    const seen = (await Promise.all(votes.map(async v => {
      let t = { id: v.id, type: v.type || 'movie', name: v.name, anime: v.id.startsWith('kitsu:'), genres: '' };
      if (!v.id) {   // played from a site's own page: looked up by its name, and only the same name counts
        if (asked++ >= 8) return null;
        t = (await cat.search(v.name)).find(x => plain(x.name) === plain(v.name));
        if (!t) return null;
      }
      const full = await cat.meta(t, 60 * DAY);   // genres and country do not change
      const lang = await languageOf(full);
      return { ...v, id: t.id, imdb: full.imdb, genres: full.genres, year: full.year, lang, kind: cartoon({ lang, genres: full.genres }) ? 'anime' : kindOf(t) };
    }))).filter(s => s && (s.genres || s.lang));
    return { seen, skip: new Set([...votes, ...seen].flatMap(s => [s.id, s.imdb]).filter(Boolean)) };
  })();
  last = { key, load };
  load.catch(() => { last = { key: '', load: null }; });
  return load;
}
const episode = text => { const m = /(?:S(\d+) ?)?E(\d+)/.exec(text || ''); return m ? (Number(m[1] || 1) > 1 ? 2 : Number(m[2])) : 0; };

/** The languages to offer, yours first: the audio you set, those you watch, your country's, English; then every other one we have lists for. */
export function languagesFor(me) {
  const p = taste.profile(me.seen, 'movie'), set = pref('audioLang', '');
  const audio = set && new Intl.DisplayNames(['en'], { type: 'language' }).of(set).replace('Chinese', 'Mandarin');
  const yours = [...new Set([audio, ...taste.top(p.lang, 0.15), ...taste.languages(region()), 'English'])].filter(l => taste.ALL.includes(l));
  return { yours, all: [...yours, ...taste.ALL.filter(l => !yours.includes(l))] };
}

// ---------------------------------------------------------------- rows

const known = t => t.pop >= 2 || t.votes >= 10;   // the new ones include films nobody has heard of
const part = (f, type) => f ? taste.turns(f[type].popular, f[type].new.filter(known).slice(0, 60), f[type].top).filter(t => !cartoon(t)) : [];
const KITSU = () => [cat.anime('trending'), cat.anime('airing'), ...[0, 40, 60, 80].map(s => cat.anime('popular', s))];   // Kitsu's skip=20 repeats page one
/** Kitsu has an entry for every season and for adverts: the first one of a show, and only what has a rating. */
async function animePool() {
  const shows = new Set();
  return taste.turns(...(await Promise.all(KITSU()))).filter(t => t.rating && !/\bCMs?\b/.test(t.name) && (!t.imdb || !shows.has(t.imdb) && shows.add(t.imdb)));
}

/** Titles worth a look for a profile: the lists of its languages, its genres' most popular and what is popular now. */
async function pool(type, p, langs) {
  const genres = taste.top(p.genre).map(g => cat.GENRES.find(x => x.toLowerCase() === g)).filter(Boolean).slice(0, 3);
  const [f, ...lists] = await Promise.all([Promise.all(langs.slice(0, 3).map(file)), cat.catalog(type), ...genres.map(g => cat.catalog(type, g))]);
  const all = new Map(f.flatMap(x => part(x, type)).map(t => [t.id, t]));
  // the catalog does not say the language: what is on none of your languages' lists counts as English, which most of it is
  for (const t of lists.flat()) if (!all.has(t.id)) all.set(t.id, { ...t, lang: 'English' });
  return [...all.values()];
}

/** "For you", one kind. Empty until something of that sort was watched. */
export async function forYou(me, kind) {
  if (!me.seen.some(s => (s.kind === 'anime') === (kind === 'anime'))) return [];
  const p = taste.profile(me.seen, kind);
  const list = kind === 'anime' ? (await animePool()).map(t => ({ ...t, lang: 'Japanese' })) : await pool(kind, p, taste.top(p.lang, 0.15));
  return taste.rank(notSeen(list, me), p, me.skip, undefined, taste.learn(me.seen, list, kind)).slice(0, 40);
}
const notSeen = (list, me) => list.filter(t => !me.skip.has(t.imdb));

/** The title "Because you watched" is about: the newest one you did not leave at once. */
export const because = me => me.seen.find(s => !s.list && s.genres && s.w >= 0.3);
export async function like(me, s) {
  const p = taste.profile([{ ...s, w: 1 }], s.kind);
  const list = s.kind === 'anime' ? await animePool() : await pool(s.kind, p, s.lang ? [s.lang] : []);
  return taste.rank(notSeen(list, me), p, me.skip).slice(0, 40);
}

/** A language's films, series or anime, what fits you first. */
export async function inLanguage(me, lang, kind) {
  const p = taste.profile(me.seen, kind), shown = new Set((await forYou(me, kind)).slice(0, 14).map(t => t.id));   // not what the row above shows
  const list = kind !== 'anime' ? part(await file(lang), kind) : lang === 'Japanese' ? await animePool() : await dubbed(lang);
  return taste.rank(notSeen(list, me), p, new Set([...me.skip, ...shown]), undefined, taste.learn(me.seen, list, kind)).slice(0, 60);
}

// ---------------------------------------------------------------- anime with a dub

const VOICE = { Mandarin: ['Chinese'], Malay: ['Malaysian'], Tagalog: ['Filipino', 'Tagalog'] };   // AniList's names
let dubs;
/** The anime of dubs.json (made by scripts/anime-dubs.py) that have a dub in the language. */
async function dubbed(lang) {
  const list = await (dubs ||= fetch('dubs.json').then(r => r.json()).catch(e => { console.warn('dubs', e); dubs = null; return []; }));
  return list.filter(t => t.dubs.some(l => (VOICE[lang] || [lang]).includes(l))).map(t => ({ ...t, id: 'kitsu:' + t.kitsu, imdb: t.id, anime: true, background: '', overview: '', genres: t.genres.join(' · '), episodes: [] }));
}
