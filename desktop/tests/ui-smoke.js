// UI smoke test: serves desktop/ui with a fake Tauri backend and drives it in headless Chromium.
// Run: npm i -D playwright (once), then node desktop/tests/ui-smoke.js. Checks Back, hidden scroll bars and the chips.
const { chromium } = require('playwright');
const http = require('http'), fs = require('fs'), path = require('path');
const ROOT = path.join(__dirname, '..', 'ui');
const srv = http.createServer((q, r) => { const f = path.join(ROOT, decodeURIComponent(q.url.split('?')[0]) === '/' ? 'index.html' : decodeURIComponent(q.url.split('?')[0]));
  fs.readFile(f, (e, d) => { if (e) { r.writeHead(404); return r.end(); } r.writeHead(200, { 'content-type': f.endsWith('.js') ? 'text/javascript' : f.endsWith('.css') ? 'text/css' : 'text/html' }); r.end(d); }); }).listen(8765);
const MOCK = `(() => {
  const metas = n => ({ metas: Array.from({ length: n }, (_, i) => ({ id: 'tt' + i, type: 'movie', name: 'Movie ' + i, releaseInfo: '2020', poster: '', description: 'x' })) });
  const series = { meta: { id: 'tt1', type: 'series', name: 'Show', releaseInfo: '2019', videos: [1,2,3,4,5,6,7,8,9,10,11,12].flatMap(s => [1,2].map(e => ({ season: s, episode: e, name: 'Ep' + e }))) } };
  const sites = { rows: [{ cat: 'Movies', sites: Array.from({ length: 20 }, (_, i) => ({ key: 's' + i, name: 'Site ' + i, url: 'https://s' + i + '.test', links: [], tags: ['HD'], pick: 0 })) }] };
  const channels = Array.from({ length: 60 }, (_, i) => ({ name: 'Ch ' + i, url: 'u' + i, groups: ['Group ' + (i % 25)], languages: ['Lang ' + (i % 30)], country: 'IN' }));
  const R = { prefs_get: {}, warp_status: 0, sites, site_scores: {}, history_list: [], iptv: { channels }, sources_view: { indexes: [], default_index: 'x' }, downloads_list: [], downloads_folder: 'C:/x', app_info: { version: '0.2.0', dataDir: 'C:/d', adblockHosts: 1000 }, events: [] };
  window.__calls = [];
  window.__TAURI__ = {
    core: { invoke: async (c, a) => { __calls.push(c); if (c === 'http') { const u = a.req.url; return { status: 200, text: JSON.stringify(u.includes('/meta/') ? series : metas(30)) }; } return c in R ? R[c] : null; } },
    event: { listen: async () => () => {} }, opener: {}, dialog: {},
    window: { getCurrentWindow: () => ({ minimize(){}, toggleMaximize(){}, close(){}, isMaximized: async () => true, onResized: async () => {}, startDragging(){}, onFocusChanged: async () => {}, onResized: async () => {}, isFocused: async () => true, outerPosition: async()=>({}), innerSize: async()=>({}) }), PhysicalPosition: function(){} },
  };
})();`;
const ok = (c, m) => { console.log((c ? 'PASS ' : 'FAIL ') + m); if (!c) process.exitCode = 1; };
(async () => {
  const b = await chromium.launch(); const p = await b.newPage({ viewport: { width: 1280, height: 760 } });
  const errs = []; p.on('pageerror', e => errs.push(String(e))); p.on('console', m => m.type() === 'error' && !/Failed to load resource/.test(m.text()) && errs.push(m.text()));
  await p.route(u => !u.href.startsWith('http://localhost'), r => r.abort()); await p.addInitScript(MOCK); await p.goto('http://localhost:8765/'); await p.waitForSelector('.poster');
  const back = () => p.$eval('#tb-back', b => b.disabled);
  ok(await back(), 'Back disabled on first screen');
  // scrollbars hidden
  const sb = await p.$eval('#main', m => m.offsetWidth - m.clientWidth); ok(sb === 0, 'main has no scroll bar width (' + sb + ')');
  const rowSb = await p.$eval('.row', r => r.offsetHeight - r.clientHeight); ok(rowSb === 0, 'row has no scroll bar height (' + rowSb + ')');
  ok(await p.$$eval('.scroller', s => s.length) > 0, 'rows wrapped in scrollers');
  ok(await p.$eval('.scroller', s => s.classList.contains('more-right')), 'wide row shows right fade');
  await p.screenshot({ path: path.join(require('os').tmpdir(), 'anantplay-home.png') });
  // scroll home, open a title, go back -> scroll restored
  await p.$eval('#main', m => { m.style.scrollBehavior = 'auto'; m.scrollTop = 400; });
  const before = await p.$eval('#main', m => m.scrollTop);
  await p.locator('.poster').nth(3).evaluate(e => e.click()); await p.waitForSelector('.title-page');
  ok(!(await back()), 'Back enabled on title page');
  await p.screenshot({ path: path.join(require('os').tmpdir(), 'anantplay-title.png') });
  // season chips
  ok(await p.$$eval('.chips .chip', c => c.length) === 12, 'season chips present');
  await p.click('.chip >> text=Season 3'); ok(await p.$eval('.chip.on', c => c.textContent) === 'Season 3', 'season chip selects');
  await p.click('#tb-back'); await p.waitForSelector('.poster');
  await p.waitForTimeout(100);
  const after = await p.$eval('#main', m => m.scrollTop); ok(Math.abs(after - before) < 5, `scroll restored on back (${before} -> ${after})`);
  ok(await back(), 'Back disabled again at home');
  // movies genre chips: chip doesn't add history, nudge works, wheel scrolls sideways
  await p.click('.nav[data-route=movies]'); await p.waitForSelector('.chips .chip');
  await p.click('.chip >> text=Horror'); await p.waitForSelector('.chip.on >> text=Horror');
  await p.waitForTimeout(800); ok(await p.$eval('.chips', c => { const on = c.querySelector('.chip.on'); return on.offsetLeft >= c.scrollLeft && on.offsetLeft + on.offsetWidth <= c.scrollLeft + c.clientWidth; }), 'picked chip visible after redraw');
  await p.screenshot({ path: path.join(require('os').tmpdir(), 'anantplay-movies.png') });
  await p.click('#tb-back'); await p.waitForSelector('.hero, .poster'); ok(await p.$eval('.nav.on', n => n.dataset.route) === 'home', 'Back from Movies (after chip) returns Home in one step');
  await p.click('.nav[data-route=movies]'); await p.waitForSelector('.chips .chip');
  const chips = await p.$('.scroller.for-chips');
  await chips.hover(); await p.waitForTimeout(250);
  ok(await p.$eval('.for-chips .nudge.right', n => getComputedStyle(n).opacity) === '1', 'right ‹› button shows on hover');
  await p.click('.for-chips .nudge.right'); await p.waitForTimeout(700);
  ok(await p.$eval('.chips', c => c.scrollLeft) > 100, 'nudge scrolls chips');
  ok(await p.$eval('.scroller.for-chips', s => s.classList.contains('more-left')), 'left fade appears after scrolling');
  await p.$eval('.chips', c => { c.style.scrollBehavior = 'auto'; c.scrollLeft = 0; });
  await p.mouse.wheel(0, 200); await p.waitForTimeout(300);
  ok(await p.$eval('.chips', c => c.scrollLeft) > 0, 'mouse wheel scrolls chip row sideways');
  // keyboard back
  await p.keyboard.press('Alt+ArrowLeft'); await p.waitForTimeout(200); ok(await p.$eval('.nav.on', n => n.dataset.route) === 'home', 'Alt+Left goes back');
  // IPTV chips (two rows), Backspace in search input must not go back
  await p.click('.nav[data-route=iptv]'); await p.waitForSelector('.channels');
  ok(await p.$$eval('.scroller.for-chips', s => s.length) === 2, 'IPTV has 2 chip rows');
  await p.click('.chip >> text=Group 3'); ok(await p.$$eval('.channels .item', i => i.length) > 0, 'group chip filters');
  await p.click('.chip >> text=Lang 3'); ok(await p.$$eval('.chip.on', c => c.length) === 2, 'group + language picked');
  await p.screenshot({ path: path.join(require('os').tmpdir(), 'anantplay-iptv.png') });
  await p.fill('.search-box input', 'ch'); await p.press('.search-box input', 'Backspace');
  ok(await p.$eval('.nav.on', n => n.dataset.route) === 'iptv', 'Backspace in a text box does not go back');
  await p.click('h1'); await p.keyboard.press('Backspace'); await p.waitForTimeout(200);
  ok(await p.$eval('.nav.on', n => n.dataset.route) === 'home', 'Backspace outside text box goes back');
  // anime kinds chips
  await p.click('.nav[data-route=anime]'); await p.waitForSelector('.chips .chip'); ok(true, 'anime chips render');
  // mouse back button, Escape with modal
  await p.$eval('#main', m => m.dispatchEvent(new MouseEvent('mouseup', { button: 3, bubbles: true }))); await p.waitForTimeout(200);
  ok(await p.$eval('.nav.on', n => n.dataset.route) === 'home', 'mouse back button goes back');
  // rapid navigation
  for (const r of ['movies', 'tv', 'sports', 'anime', 'settings', 'downloads']) await p.click(`.nav[data-route=${r}]`);
  await p.waitForTimeout(500);
  for (let i = 0; i < 6; i++) { await p.click('#tb-back'); await p.waitForTimeout(150); }
  ok(await p.$eval('.nav.on', n => n.dataset.route) === 'home' && await back(), 'six Backs after six screens lands on Home, Back disabled');
  await p.keyboard.press('Escape'); await p.waitForTimeout(150); ok(await p.$eval('.nav.on', n => n.dataset.route) === 'home', 'extra Back (Esc) at home is harmless');
  // a dialog open: Back closes the dialog first, not the screen
  await p.click('.nav[data-route=movies]'); await p.waitForSelector('.chips .chip');
  await p.evaluate(() => { const m = document.getElementById('modal'); m.innerHTML = '<div class=box>x</div>'; m.classList.add('on'); });
  await p.keyboard.press('Escape'); await p.waitForTimeout(150);
  ok(!(await p.$eval('#modal', m => m.classList.contains('on'))) && await p.$eval('.nav.on', n => n.dataset.route) === 'movies', 'Esc with a dialog closes only the dialog');
  // narrow window
  await p.setViewportSize({ width: 900, height: 600 }); await p.click('.nav[data-route=movies]'); await p.waitForSelector('.chips .chip'); await p.screenshot({ path: path.join(require('os').tmpdir(), 'anantplay-narrow.png') });
  ok(errs.length === 0, 'no page errors ' + errs.join(' | '));
  await b.close(); srv.close();
})();
