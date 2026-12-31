// What Search does with an answer: which type of content each title is, how well it fits what was typed, and in which
// order the types are shown. Same rules as Find.java on Android; tests/search-cases.tsv is run against both.

/** The types, in the order they are shown when they fit equally well. */
export const KINDS = ['movie', 'series', 'anime', 'doc', 'sport', 'live', 'site'];
export const LOOSE = 4;   // score of a title that does not have the typed words in its name (the catalog knew another name for it)
const KEEP_LOOSE = 3;     // how many of those stay in a type when something else fits by name

/** Lower case, no accents, "&" as "and", punctuation as spaces: "Spider-Man" and "spider man" are the same. */
export const plain = s => String(s || '').normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().replace(/['’]/g, '').replace(/&/g, ' and ').replace(/[^\p{L}\p{N}]+/gu, ' ').trim();

export const kindOf = t => t.anime ? 'anime' : /\bdocumentary\b/i.test(t.genres || '') ? 'doc' : t.type === 'series' ? 'series' : 'movie';

const WORDS = [
  ['doc', /^(?:documentary|documentaries) | (?:documentary|documentaries)$/], ['anime', /^anime | anime$/], ['live', / (?:tv channel|channel|channels|live tv)$/],
  ['series', / (?:tv series|tv shows?|web series|series|shows?)$/], ['movie', / (?:movies?|films?)$/], ['sport', / (?:live match|match)$/], ['site', / (?:sites?|websites?)$/],
];
/** A type said in the search: "batman movie" is { text: 'batman', kind: 'movie' }; no type: kind ''. The type never hides anything ("Scary Movie" is a name). */
export function hint(query) {
  const q = plain(query);
  for (const [kind, re] of WORDS) {
    const text = q.replace(re, '').trim();
    if (text !== q && text.length > 1) return { text, kind };
  }
  return { text: q, kind: '' };
}

/** How well a name fits: 0 the same (a leading "The" aside), 1 starts with it, 2 has every word (or its start), 3 has the letters somewhere, 4 none of it. */
export function score(name, query) {
  const n = plain(name), q = plain(query), bare = n.replace(/^(?:the|a|an) /, ''), tight = q.replace(/ /g, '');
  if (!q) return LOOSE;
  if (n === q || bare === q || n.replace(/ /g, '') === tight) return 0;
  if (n.startsWith(q) || bare.startsWith(q)) return 1;
  const have = n.split(' '), want = q.split(' ');
  if (want.every(w => have.some(x => x.startsWith(w)))) return 2;
  return want.every(w => n.includes(w)) || n.replace(/ /g, '').includes(tight) ? 3 : LOOSE;
}

/** Best fit first; the catalog's own order (its most popular first) among equals. `asked`: every form of the search, the best one counts. */
export function rank(list, name, asked) {
  return list.map((x, i) => ({ x, i, s: Math.min(...asked.map(q => score(name(x), q))) })).sort((a, b) => a.s - b.s || a.i - b.i);
}

/** Titles by type, best fit first: Map(kind -> { items, best }). A title found twice (the catalog's and the anime list's copy) is kept once, as anime. */
export function sortOut(titles, asked) {
  const anime = new Set(titles.filter(t => t.anime && t.imdb).map(t => t.imdb)), seen = new Set(), out = new Map();
  const ranked = rank(titles.filter(t => (t.anime || !anime.has(t.id)) && !seen.has(t.id) && seen.add(t.id)), t => t.name, asked);
  const named = ranked.some(r => r.s < LOOSE);
  for (const r of ranked) {
    const kind = kindOf(r.x), g = out.get(kind) || { items: [], best: r.s, loose: 0 };
    if (r.s === LOOSE && named && g.loose++ >= KEEP_LOOSE) continue;
    g.items.push(r.x);
    out.set(kind, g);
  }
  return out;
}

/** The types that found something, in the order to show them: the one asked for, then by their best fit. */
export function order(groups, asked) {
  const at = k => k === asked ? -1 : groups.get(k).best;
  return KINDS.filter(k => groups.get(k)?.items.length).sort((a, b) => at(a) - at(b) || KINDS.indexOf(a) - KINDS.indexOf(b));
}
