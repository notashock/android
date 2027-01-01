// Titles, posters and episodes (port of Catalog.java). Movies and series come from Cinemeta (the catalog Stremio
// uses, no key needed); anime from the Kitsu addon. Everything goes through Rust's http command and is cached.
import { json } from './api.js';

export const BASE = 'https://v3-cinemeta.strem.io';
export const KITSU = 'https://anime-kitsu.strem.fun';
export const GENRES = ['Action', 'Adventure', 'Animation', 'Biography', 'Comedy', 'Crime', 'Documentary', 'Drama', 'Family',
  'Fantasy', 'History', 'Horror', 'Mystery', 'Romance', 'Sci-Fi', 'Sport', 'Thriller', 'War', 'Western'];
const TTL = 6 * 3600;

/** One title, the shape every view uses. */
export function title(m, anime = false) {
  return {
    id: m.id, type: m.type === 'anime' ? 'series' : (m.type || 'movie'), name: m.name || '', year: String(m.releaseInfo || m.year || '').slice(0, 4),
    rating: m.imdbRating || '', poster: m.poster || '', background: m.background || '', overview: m.description || '',
    genres: (m.genres || m.genre || []).join(' · '), runtime: m.runtime || '', tmdb: String(m.moviedb_id || ''), anime: anime || String(m.id).startsWith('kitsu:'),
    imdb: String(m.imdb_id || ''),
    cast: (m.cast || []).slice(0, 8).join(', '), director: (m.director || []).join(', '), country: m.country || '', released: m.released || '',
    trailer: (m.trailers || []).find(t => t.type === 'Trailer')?.source || '', logo: m.logo || '',
    episodes: (m.videos || []).filter(v => v.episode != null).map(v => ({ season: v.season ?? 1, episode: v.episode, name: v.name || v.title || '', thumb: v.thumbnail || '', overview: v.overview || v.description || '', released: v.released || '' })),
  };
}

/** Not out yet: left out of every list, as on Android. */
export function unreleased(t) {
  if (t.released) return new Date(t.released) > new Date();
  return t.year && Number(t.year) > new Date().getFullYear();
}

// Lists already seen this session, so Back and the tabs draw at once instead of asking Rust (and the disk) again
const seen = new Map();

/** Titles of a catalog address. When it cannot be reached the list is empty and marked `failed`, so a screen can say so. */
async function list(url) {
  const hit = seen.get(url);
  if (hit && Date.now() - hit.at < 600e3) return hit.items;
  try {
    const r = await json(url, { cache: TTL });
    const items = (r.metas || []).map(m => title(m, url.startsWith(KITSU))).filter(t => t.name && !unreleased(t));
    if (seen.size > 200) seen.clear();
    seen.set(url, { at: Date.now(), items });
    return items;
  } catch (e) {
    console.warn(url, e);
    return Object.assign([], { failed: true });
  }
}

/** A catalog row: type movie/series, genre ('' = popular, 'New' = this year), skip for paging. */
export function catalog(type, genre = '', skip = 0) {
  const extra = [];
  if (genre === 'New') return list(`${BASE}/catalog/${type}/year/genre=${new Date().getFullYear()}${skip ? '&skip=' + skip : ''}.json`);
  if (genre) extra.push('genre=' + encodeURIComponent(genre));
  if (skip) extra.push('skip=' + skip);
  return list(`${BASE}/catalog/${type}/top${extra.length ? '/' + extra.join('&') : ''}.json`);
}

export function anime(kind = 'trending', skip = 0) {
  return list(`${KITSU}/catalog/anime/kitsu-anime-${kind}${skip ? '/skip=' + skip : ''}.json`);
}

/** Movies, series and anime for a search. `say` (find.hint): a type said in it is searched for without that word too ("batman movie" also as "batman", among movies). */
export async function search(q, say = { kind: '' }) {
  const at = {
    movie: x => list(`${BASE}/catalog/movie/top/search=${encodeURIComponent(x)}.json`),
    series: x => list(`${BASE}/catalog/series/top/search=${encodeURIComponent(x)}.json`),
    anime: x => list(`${KITSU}/catalog/anime/kitsu-anime-list/search=${encodeURIComponent(x)}.json`),
  };
  const also = say.kind === 'doc' ? ['movie', 'series'] : at[say.kind] ? [say.kind] : [];
  const got = await Promise.all([...also.map(k => at[k](say.text)), at.movie(q), at.series(q), at.anime(q)]);
  return Object.assign(got.flat(), { failed: got.every(x => x.failed) });
}

/** Search answers come without genres, so nothing in them says "documentary": asks for those of all the titles at once, one request
 *  each for movies and series. True when a documentary is among them. An obscure series can be missing from the answer; it stays a series. */
export async function addGenres(titles) {
  const got = await Promise.all(['movie', 'series'].map(async type => {
    const want = titles.filter(t => t.type === type && !t.anime && !t.genres && /^tt\d+$/.test(t.id));
    if (!want.length) return false;
    try {
      const r = await json(`${BASE}/catalog/${type}/last-videos/lastVideosIds=${[...new Set(want.map(t => t.id))].join(',')}.json`, { cache: TTL });
      const by = new Map((r.metasDetailed || []).filter(Boolean).map(m => [m.id, (m.genres || m.genre || []).join(' · ')]));
      for (const t of want) t.genres = by.get(t.id) || '';
      return want.some(t => t.genres.includes('Documentary'));
    } catch (e) { console.warn('genres', e); return false; }
  }));
  return got.some(Boolean);
}

export async function meta(t, keep = TTL) {
  const url = t.anime ? `${KITSU}/meta/anime/${t.id}.json` : `${BASE}/meta/${t.type}/${t.id}.json`;
  try {
    const r = await json(url, { cache: keep });
    return r.meta ? { ...t, ...title(r.meta, t.anime), id: t.id } : t;
  } catch { return t; }
}

/** Other ids of an anime (MAL, AniList, AniDB) from its Kitsu id: sites, AniSkip and the trackers need them. */
export async function animeIds(kitsuId) {
  try {
    const id = String(kitsuId).replace('kitsu:', '');
    return await json(`https://arm.haglund.dev/api/v2/ids?source=kitsu&id=${id}`, { cache: 7 * 86400 });
  } catch { return {}; }
}
