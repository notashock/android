// Watch trackers (port of Simkl.java, AniList.java, Mal.java, PunchPlay.java): connect once, then a title watched
// to 80 % or more in AnantPlayer is marked watched there. Only titles opened from the catalog (they carry ids).
import { http, json, pref, setPref, modal, closeModal, h, toast, openExternal, invoke, listen } from './api.js';
import { animeIds } from './catalog.js';

const SIMKL_ID = 'fdc9c9da795fdb1d5fd717f714a8f793d88e86f3ee24a935b8c76d10c21bb36c'; // public client ids, as in the Android app
const ANILIST_ID = '57956';
const MAL_ID = '61cb89cdcecd5081238403a22779b624';
const PUNCH_ID = 'ppc_3776d09af94f4f1806dc2188';
const ANILIST_REDIRECT = 'https://anantplay.github.io/android/anilist';
const MAL_REDIRECT = 'https://anantplay.github.io/android/mal';

export const services = [
  { id: 'simkl', name: 'Simkl', note: 'Movies, series and anime' },
  { id: 'anilist', name: 'AniList', note: 'Anime' },
  { id: 'mal', name: 'MyAnimeList', note: 'Anime' },
  { id: 'punchplay', name: 'PunchPlay', note: 'Movies and series' },
];
export const signedIn = id => !!pref(id + 'Token', '');
export function signOut(id) { setPref(id + 'Token', null); setPref(id + 'Refresh', null); }

const form = o => Object.entries(o).map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join('&');
function deviceId() {
  let id = pref('deviceId', '');
  if (!id) { id = crypto.randomUUID(); setPref('deviceId', id); }
  return id;
}
const sleep = ms => new Promise(r => setTimeout(r, ms));

/** Device sign-in (Simkl, PunchPlay): show a code, poll until it is entered. */
async function deviceFlow(name, start, poll) {
  const c = await start();
  let open = true;
  modal(`Connect ${name}`, h('div', {},
    h('p', {}, `Open ${c.page} on any device and enter this code:`),
    h('div', { class: 'code' }, c.user),
    h('button', { class: 'btn', onclick: () => openExternal(c.page) }, 'Open the page')), [{ label: 'Cancel' }], () => { open = false; });   // Esc and a click outside stop the asking too
  const until = Date.now() + (c.expires || 900) * 1000;
  while (open && Date.now() < until) {
    await sleep((c.interval || 5) * 1000);
    const r = await poll(c).catch(() => null);
    if (r) { if (open) closeModal(); toast(`${name} connected`); return true; }
  }
  return false;
}

export async function connect(id) {
  if (id === 'simkl') {
    return deviceFlow('Simkl', async () => {
      const o = await json(`https://api.simkl.com/oauth/pin?client_id=${SIMKL_ID}&redirect=`, {});
      return { user: o.user_code, device: o.user_code, page: o.verification_url || 'https://simkl.com/pin', interval: o.interval || 5, expires: o.expires_in };
    }, async c => {
      const o = await json(`https://api.simkl.com/oauth/pin/${c.device}?client_id=${SIMKL_ID}`);
      if (o.access_token) { await setPref('simklToken', o.access_token); return true; }
      return false;
    });
  }
  if (id === 'punchplay') {
    return deviceFlow('PunchPlay', async () => {
      const o = await json('https://punchplay.tv/api/platform/v1/auth/device/code', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ client_id: PUNCH_ID, scope: 'profile:read playback:read playback:write history:read history:write' }) });
      return { user: o.user_code, device: o.device_code, page: o.verification_uri || 'https://punchplay.tv/link', interval: o.interval, expires: o.expires_in };
    }, async c => {
      const o = await json('https://punchplay.tv/api/platform/v1/auth/device/token', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ client_id: PUNCH_ID, device_code: c.device, device_id: deviceId(), device_name: 'AnantPlay (Windows)' }) });
      if (o.access_token) { await setPref('punchplayToken', o.access_token); await setPref('punchplayRefresh', o.refresh_token || ''); return true; }
      return false;
    });
  }
  // AniList and MAL sign in on their own page; the site window catches the redirect (browser.rs emits "oauth")
  if (id === 'anilist') {
    await invoke('open_site', { url: `https://anilist.co/api/v2/oauth/authorize?response_type=token&client_id=${ANILIST_ID}`, ctx: { site: 'AniList', siteUrl: 'https://anilist.co' } });
  }
  if (id === 'mal') {
    const verifier = Array.from(crypto.getRandomValues(new Uint8Array(48)), b => (b % 36).toString(36)).join('').padEnd(64, 'x').slice(0, 96);
    await setPref('malVerifier', verifier);
    await invoke('open_site', { url: `https://myanimelist.net/v1/oauth2/authorize?response_type=code&client_id=${MAL_ID}&code_challenge=${verifier}&code_challenge_method=plain&redirect_uri=${encodeURIComponent(MAL_REDIRECT)}`, ctx: { site: 'MyAnimeList', siteUrl: 'https://myanimelist.net' } });
  }
}

export function init(refresh) {
  listen('oauth', async url => {
    try {
      if (url.startsWith(ANILIST_REDIRECT)) {
        const token = new URLSearchParams(url.split('#')[1] || '').get('access_token');
        if (token) { await setPref('anilistToken', token); toast('AniList connected'); }
      } else if (url.startsWith(MAL_REDIRECT)) {
        const code = new URL(url).searchParams.get('code');
        const o = await json('https://myanimelist.net/v1/oauth2/token', { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
          body: form({ client_id: MAL_ID, grant_type: 'authorization_code', code, code_verifier: pref('malVerifier', ''), redirect_uri: MAL_REDIRECT }) });
        if (o.access_token) { await setPref('malToken', o.access_token); await setPref('malRefresh', o.refresh_token); toast('MyAnimeList connected'); }
      }
    } catch (e) { toast('Sign-in failed: ' + e); }
    refresh?.();
  });
}

/** The player closed at 80 % or more of a catalog title. */
export async function watched(req) {
  const imdb = req.id.startsWith('tt') ? req.id : '';
  const ep = req.episodeNumber || 0;
  const season = req.season || 1;
  const jobs = [];
  if (signedIn('simkl') && imdb) {
    const body = req.kind === 'series' && ep
      ? { shows: [{ ids: { imdb }, seasons: [{ number: season, episodes: [{ number: ep }] }] }] }
      : { movies: [{ ids: { imdb } }] };
    jobs.push(http('https://api.simkl.com/sync/history', { method: 'POST', headers: { 'Content-Type': 'application/json', 'simkl-api-key': SIMKL_ID, Authorization: 'Bearer ' + pref('simklToken') }, body: JSON.stringify(body) }));
  }
  if (signedIn('punchplay') && imdb) {
    const body = { event_id: crypto.randomUUID(), event_created_at: new Date().toISOString(), media_type: ep ? 'episode' : 'movie', title: req.title || imdb, imdb_id: imdb,
      progress: 1, position_seconds: 0, duration_seconds: 0, device_id: deviceId(), playback_session_id: crypto.randomUUID(), client_version: 'windows', watched_threshold: 0.8 };
    if (ep) Object.assign(body, { season, episode: ep });
    jobs.push(http('https://punchplay.tv/api/platform/v1/playback/stop', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + pref('punchplayToken') }, body: JSON.stringify(body) }));
  }
  if (req.id.startsWith('kitsu:') && ep && (signedIn('anilist') || signedIn('mal'))) {
    const ids = await animeIds(req.id);
    if (signedIn('anilist') && ids.anilist) {
      jobs.push(http('https://graphql.anilist.co', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + pref('anilistToken') },
        body: JSON.stringify({ query: 'mutation($m:Int,$p:Int){SaveMediaListEntry(mediaId:$m,progress:$p,status:CURRENT){id}}', variables: { m: ids.anilist, p: ep } }) }));
    }
    if (signedIn('mal') && ids.myanimelist) {
      jobs.push(http(`https://api.myanimelist.net/v2/anime/${ids.myanimelist}/my_list_status`, { method: 'PATCH', headers: { 'Content-Type': 'application/x-www-form-urlencoded', Authorization: 'Bearer ' + pref('malToken') },
        body: form({ num_watched_episodes: ep, status: 'watching' }) }));
    }
  }
  const r = await Promise.allSettled(jobs);
  if (jobs.length && r.every(x => x.status === 'fulfilled')) toast('Marked watched on your tracker');
}
