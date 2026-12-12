// Stalker (MAG) portals: sign in with a MAC address and list the live channels (port of Stalker.java).
// Channels are stored as "http://portal/c/?mac=XX#<cmd>"; the playable link is asked for at each play,
// because the portal's links carry a token that runs out.
import { http } from './api.js';

const UA = 'Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3';
const sessions = {};

export function account(portal, mac) {
  const m = mac.trim().replace(/-/g, ':').toUpperCase();
  if (!/^([0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(m)) return null;
  let base = portal.trim().replace(/[?#].*$/, '').replace(/(\/c(\/[^/]*)?|\/portal\.php|\/server\/load\.php)?\/*$/i, '');
  if (!/^https?:\/\//i.test(base)) base = 'http://' + base;
  return `${base}/c/?mac=${m}`;
}
export const isStalker = url => /\/c\/\?mac=([0-9A-F]{2}:){5}[0-9A-F]{2}(#|$)/i.test(url);
const macOf = acc => acc.slice(acc.indexOf('/c/?mac=') + 8).split('#')[0];

async function call(api, mac, token, query) {
  const headers = { 'User-Agent': UA, 'X-User-Agent': 'Model: MAG250; Link: WiFi', Referer: api.replace(/(server\/load|portal)\.php$/, 'c/'), Cookie: `mac=${mac}; stb_lang=en; timezone=UTC` };
  if (token) headers.Authorization = 'Bearer ' + token;
  try { return JSON.parse(await http(`${api}?${query}&JsHttpRequest=1-xml`, { headers })).js; } catch { return null; }
}

async function login(acc) {
  const base = acc.slice(0, acc.indexOf('/c/?mac=')), mac = macOf(acc);
  for (const api of [base + '/portal.php', base + '/server/load.php', base + '/stalker_portal/server/load.php']) {
    const js = await call(api, mac, null, 'type=stb&action=handshake&token=&prehash=0');
    if (!js?.token) continue;
    await call(api, mac, js.token, 'type=stb&action=get_profile&hd=1&stb_type=MAG250&image_version=218&num_banks=2&auth_second_step=1&not_valid_token=0');
    return (sessions[acc] = [api, js.token]);
  }
  return null;
}

/** The account's live channels as M3U text (group = genre), or null when it cannot sign in. */
export async function playlist(acc) {
  const s = await login(acc);
  if (!s) return null;
  const [api, token] = s, mac = macOf(acc);
  const genres = {};
  for (const g of (await call(api, mac, token, 'type=itv&action=get_genres')) || []) genres[g.id] = g.title;
  const chans = new Map();
  const add = js => { for (const c of (js?.data || (Array.isArray(js) ? js : []))) if (c?.cmd?.trim() && !chans.has(c.cmd.trim())) chans.set(c.cmd.trim(), c); };
  add(await call(api, mac, token, 'type=itv&action=get_all_channels'));
  for (let p = 1; !chans.size || p > 1; p++) {
    if (p > 1000) break;
    const before = chans.size;
    const js = await call(api, mac, token, `type=itv&action=get_ordered_list&genre=*&force_ch_link_check=&fav=0&sortby=number&hd=0&p=${p}`);
    add(js);
    if (chans.size === before || chans.size >= (js?.total_items ?? Infinity)) break;
  }
  if (!chans.size) return null;
  let m3u = '#EXTM3U\n';
  for (const [cmd, ch] of chans) {
    let logo = (ch.logo || '').trim();
    if (logo && !logo.startsWith('http')) logo = api.replace(/(server\/load|portal)\.php$/, 'misc/logos/320/') + logo;
    m3u += `#EXTINF:-1 tvg-logo="${logo.replace(/"/g, '')}" group-title="${(genres[ch.tv_genre_id] || 'Live').replace(/"/g, "'")}",${String(ch.name || '').replace(/\n/g, ' ').trim()}\n${acc}#${encodeURIComponent(cmd)}\n`;
  }
  return m3u;
}

const strip = cmd => cmd.trim().replace(/^\S+\s+(?=[a-zA-Z][\w+.-]*:\/\/)/, '');

/** A channel's playable link, made by the portal for this play. */
export async function link(channel) {
  const hash = channel.indexOf('#');
  const acc = channel.slice(0, hash), cmd = decodeURIComponent(channel.slice(hash + 1)), mac = macOf(acc);
  let s = sessions[acc], fresh = !s;
  if (fresh) s = await login(acc);
  while (s) {
    let js = await call(s[0], mac, s[1], `type=itv&action=create_link&cmd=${encodeURIComponent(cmd)}&series=&forced_storage=undefined&disable_ad=0&download=0`);
    if (Array.isArray(js)) js = js[0];
    const url = js ? strip(js.cmd || '') : '';
    if (/^https?:\/\//i.test(url)) return url;
    if (fresh) break;
    s = await login(acc);
    fresh = true;
  }
  const own = strip(cmd);
  return /^https?:\/\//i.test(own) && !/^https?:\/\/(localhost|127\.0\.0\.1)[:/]/i.test(own) ? own : null;
}
