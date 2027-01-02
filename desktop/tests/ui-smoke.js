// UI smoke test: serves desktop/ui with a fake Tauri backend and drives it in headless Chromium.
// Run: npm i -D playwright (once), then node desktop/tests/ui-smoke.js. Checks Back, hidden scroll bars and the chips.
const { chromium } = require('playwright');
const http = require('http'), fs = require('fs'), path = require('path');
const ROOT = path.join(__dirname, '..', 'ui');
const srv = http.createServer((q, r) => { const f = path.join(ROOT, decodeURIComponent(q.url.split('?')[0]) === '/' ? 'index.html' : decodeURIComponent(q.url.split('?')[0]));
  fs.readFile(f, (e, d) => { if (e) { r.writeHead(404); return r.end(); } r.writeHead(200, { 'content-type': f.endsWith('.js') ? 'text/javascript' : f.endsWith('.css') ? 'text/css' : 'text/html' }); r.end(d); }); }).listen(8765);
const MOCK = `(() => {
  const metas = n => ({ metas: Array.from({ length: n }, (_, i) => ({ id: 'tt' + i, type: 'movie', name: 'Movie ' + i, releaseInfo: '2020', poster: '', background: '/none.jpg', description: 'x' })) });
  const series = { meta: { id: 'tt1', type: 'series', name: 'Show', releaseInfo: '2019', videos: [1,2,3,4,5,6,7,8,9,10,11,12].flatMap(s => [1,2].map(e => ({ season: s, episode: e, name: 'Ep' + e }))) } };
  const sites = { rows: [{ cat: 'Movies', sites: Array.from({ length: 20 }, (_, i) => ({ key: 's' + i, name: 'Site ' + i, url: 'https://s' + i + '.test', links: [], tags: ['HD'], pick: 0 })) }], languages: { Hindi: [{ key: 'h1', name: 'H', url: 'https://h1.test', links: ['movie'], tags: [] }] } };
  const channels = Array.from({ length: 60 }, (_, i) => ({ name: 'Ch ' + i, url: 'u' + i, groups: ['Group ' + (i % 25)], languages: ['Lang ' + (i % 30)], country: 'IN' }));
  const R = { prefs_get: {}, warp_status: 0, sites, site_scores: {}, history_list: [], iptv: { channels }, sources_view: { indexes: [], default_index: 'x' }, downloads_list: [], downloads_folder: 'C:/x', app_info: { version: '0.2.0', dataDir: 'C:/d', adblockHosts: 1000 }, events: [] };
  window.__calls = [];
  window.__TAURI__ = {
    core: { invoke: async (c, a) => { __calls.push(c); (window.__args ||= {})[c] = a; if (c === 'http') { const u = a.req.url; if (window.__fail) throw 'offline'; const q = (u.match(/search=(\\w+)/) || [])[1]; if (window.__titles && q) { const k = u.includes('kitsu') ? 'anime' : u.includes('/movie/') ? 'movie' : 'series'; return { status: 200, text: JSON.stringify({ metas: (window.__titles[k] || []).map(x => ({ ...x, genres: undefined })) }) }; }
      if (window.__titles && u.includes('lastVideosIds=')) return { status: 200, text: JSON.stringify({ metasDetailed: [null, ...(window.__titles[u.includes('/movie/') ? 'movie' : 'series'] || []).filter(x => u.includes(x.id))] }) };   /* as the real one: genres only here */ if (window.__slow) await new Promise(r => setTimeout(r, 1200)); const m = metas(30); if (q) m.metas.forEach((x, i) => { x.name = 'Movie ' + q + ' ' + i; }); return { status: 200, text: JSON.stringify(u.includes('/meta/') ? series : m) }; } return c in R ? R[c] : null; } },
    event: { listen: async (name, f) => { (window.__on ||= {})[name] = f; return () => {}; } }, opener: {}, dialog: {},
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
  await p.waitForTimeout(300);
  const after = await p.$eval('#main', m => m.scrollTop); ok(Math.abs(after - before) < 5, `scroll restored on back (${before} -> ${after})`);
  ok(await back(), 'Back disabled again at home');
  // movies genre chips: chip doesn't add history, nudge works, wheel scrolls sideways
  await p.click('.nav[data-route=movies]'); await p.waitForSelector('.chips .chip');
  await p.click('.chip >> text=Horror'); await p.waitForSelector('.chip.on >> text=Horror');
  await p.waitForTimeout(800); ok(await p.$eval('.chips', c => { const on = c.querySelector('.chip.on'); return on.offsetLeft >= c.scrollLeft && on.offsetLeft + on.offsetWidth <= c.scrollLeft + c.clientWidth; }), 'picked chip visible after redraw');
  await p.screenshot({ path: path.join(require('os').tmpdir(), 'anantplay-movies.png') });
  await p.click('#tb-back'); await p.waitForSelector('.hero'); ok(await p.$eval('.nav.on', n => n.dataset.route) === 'home', 'Back from Movies (after chip) returns Home in one step');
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
  ok(await p.$$eval('.filters', s => s.length) === 1 && await p.$$eval('.facet', s => s.map(x => x.textContent).join()) === 'Language,Category', 'IPTV has one filter line with both lists on buttons');
  await p.click('.chip >> text=Group 3'); ok(await p.$$eval('.channels .item', i => i.length) > 0, 'group chip filters');
  await p.click('.facet >> text=Language'); await p.click('.option >> text="Lang 3"');
  ok(await p.$eval('.facet.on', f => f.textContent) === 'Lang 3' && await p.$eval('.chip.on', c => c.textContent) === 'Group 3', 'group + language picked');
  await p.click('.facet >> text=Category'); await p.click('.option >> text="Group 24"');
  ok(await p.$$eval('.chips .chip', c => c[1].textContent + c[1].classList.contains('on')) === 'Group 24true', 'a category from far down the list gets its own chip');
  await p.click('.chip >> text="All"');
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
  // a card is a button: Enter opens it, the arrows go to its neighbours, and a dialog keeps the focus and gives it back
  await p.locator('.poster').first().focus(); await p.keyboard.press('ArrowRight'); await p.waitForTimeout(100);
  ok(await p.evaluate(() => document.activeElement === document.querySelectorAll('.poster')[1]), 'Right moves to the next poster');
  await p.keyboard.press('Enter'); await p.waitForSelector('.title-page .btn.primary'); ok(true, 'Enter opens the focused poster');
  await p.click('.btn >> text=Other sites'); await p.waitForTimeout(150);
  for (let i = 0; i < 60; i++) await p.keyboard.press('Tab');
  ok(await p.evaluate(() => document.querySelector('#modal').contains(document.activeElement)), 'Tab stays inside an open dialog');
  await p.keyboard.press('Escape'); ok(await p.evaluate(() => /Other sites/.test(document.activeElement.textContent)), 'closing a dialog returns the focus');
  await p.click('.btn >> text=Other sites'); await p.waitForTimeout(250); await p.screenshot({ path: path.join(require('os').tmpdir(), 'anantplay-dialog.png') });
  await p.click('#modal .back'); await p.waitForTimeout(100);
  ok(!(await p.$eval('#modal', m => m.classList.contains('on'))) && await p.$('.title-page') !== null, 'a dialog has a Back button, which closes only the dialog');
  // no site could play a title: the app says so and leaves the next step to you
  await p.evaluate(() => window.__on['nothing-worked']({ payload: { ctx: { id: 'tt1', title: 'Show', site: 'Site One', key: 's3' }, url: 'https://s3.test/x', tried: 4 } })); await p.waitForTimeout(150);
  ok(await p.$eval('#modal', m => m.classList.contains('on') && /None of 4 sites/.test(m.textContent) && /Open Site One/.test(m.textContent) && /Try again/.test(m.textContent)), 'nothing worked: Try again, or the site itself');
  await p.click('#modal .back'); await p.waitForTimeout(100);
  // the loading screen: in the app itself from the press of Play until the player opens, with the sites being tried
  const say = (ev, x) => p.evaluate(([e, d]) => window.__on[e]({ payload: d }), [ev, x]);
  const calls = c => p.evaluate(n => __calls.filter(x => x === n).length, c);
  const shows = () => p.evaluate(() => !!document.querySelector('#loading'));
  await p.click('.title-page .btn.primary'); await p.waitForSelector('#loading'); await p.waitForTimeout(200);
  ok(await calls('open_title') === 1 && await calls('open_site') === 0, 'Play hands the title over and shows the loading screen');
  await say('loading', { title: 'Show', season: 1, episode: 1, image: '', open: [{ site: 'Site 0', stage: 'opening' }], out: [], left: 7 });
  ok(await p.$eval('#loading .tried', x => x.textContent) === 'Site 0 Opening its page' && await p.$eval('#loading .next', b => !b.disabled), 'it names the site being tried, and Next site is ready');
  ok(await p.evaluate(() => { const r = document.elementFromPoint(40, 400); return !!r.closest('#loading'); }), 'it covers the screen behind it');
  await p.click('#loading .next'); ok(await calls('next_site') === 1 && await p.$eval('#loading .next', b => b.disabled), 'Next site asks for the next one, once');
  await say('loading', { title: 'Show', season: 1, episode: 1, image: '', open: [{ site: 'Site 1', stage: 'waiting' }, { site: 'Site 2', stage: 'testing' }], out: ['Site 0'], left: 5 });
  ok(/Site 1 Looking for the video.*Site 2 Video found/.test(await p.$eval('#loading .tried', x => x.textContent)) && /Site 0/.test(await p.$eval('#loading .out', x => x.textContent)), 'two at a time, and the one that is out');
  await p.screenshot({ path: path.join(require('os').tmpdir(), 'letsplay-loading.png') });
  await p.keyboard.press('Alt+ArrowRight'); ok(await calls('next_site') === 2, 'Alt+Right is Next site');
  await say('loading', { title: 'Show', season: 1, episode: 1, image: '', open: [{ site: 'Site 7', stage: 'waiting' }], out: ['Site 0'], left: 0 });
  ok(await p.$eval('#loading .next', b => b.disabled), 'no Next site on the last one');
  await p.keyboard.press('Escape'); await p.waitForTimeout(100);
  ok(!(await shows()) && await calls('close_site') === 1 && await p.$('.title-page') !== null, 'Esc cancels and stays on the title');
  // an audio language is set: what happens for it, in a pill, and a way not to wait for it
  const pill = () => p.$eval('#loading .pill', x => x.hidden ? '' : x.textContent);
  await p.click('.title-page .btn.primary'); await p.waitForSelector('#loading');
  await say('loading', { title: 'Show', open: [{ site: 'Site 1', stage: 'waiting' }], out: [], left: 5 }); ok(await pill() === '', 'no language set: no pill');
  await say('loading', { title: 'Show', open: [{ site: 'Site 1', stage: 'language' }, { site: 'Site 2', stage: 'opening' }], out: [], left: 5, language: 'Hindi' });
  ok(await pill() === 'Asking Site 1 for Hindi audio', 'the pill says which site is asked for the language');
  await say('loading', { title: 'Show', open: [{ site: 'Site 2', stage: 'testing' }], out: [], left: 4, language: 'Hindi', other: 'Site 1' });
  ok(/Site 1 has it in another language.*Play it now/.test(await pill()), 'a film in another language waits a moment'); await p.screenshot({ path: path.join(require('os').tmpdir(), 'letsplay-pill.png') });
  await p.click('#loading .play-other'); ok(await calls('play_other') === 1, 'and can be played at once'); await p.click('#loading .cancel');
  // a stream found just before Cancel must not open the player any more
  await p.click('.title-page .btn.primary'); await p.waitForSelector('#loading');
  await p.evaluate(() => { window.__slow = true; }); await say('loading', { found: 'Site 1' });
  await p.evaluate(() => { window.__on.handoff({ payload: { id: 'kitsu:9', season: 1, episodeNumber: 1 } }); }); await p.click('#loading .cancel'); await p.waitForTimeout(1700);
  await p.evaluate(() => { window.__slow = false; }); ok(await calls('play_stream') === 0 && !(await shows()), 'Cancel also stops a film that was about to start');
  await p.click('.title-page .btn.primary'); await p.waitForSelector('#loading'); await say('handoff', { id: 'tt1', season: 1, episodeNumber: 1 }); await p.waitForTimeout(1700);
  await say('player', { state: 'open', title: 'Show' }); await p.waitForTimeout(900);
  ok(await calls('play_stream') === 1 && !(await shows()), 'it goes when the player is there');
  await p.click('.title-page .btn.primary'); await p.waitForSelector('#loading'); await say('nothing-worked', { ctx: { id: 'tt1', title: 'Show', site: 'Site 0', key: 's0' }, url: 'x', tried: 8 }); await p.waitForTimeout(100);
  ok(!(await shows()) && await p.$eval('#modal', m => m.classList.contains('on')), 'no site had it: the question comes instead'); await p.click('#modal .back'); await p.waitForTimeout(100);
  // another audio language, asked for in the player: the sites to look on, the one it plays from first
  const line = await p.evaluate(async () => { const w = await import('./js/watch.js'); return w.languageLine({ id: 'tt1', name: 'Show', type: 'movie', year: '2019' }, { key: 's3' }, 'hi'); });
  ok(line[0].ctx.key === 's3' && !line[0].trusted && line[1].ctx.key === 'h1' && line[1].trusted && line.length > 10 && line.length <= 24, 'language search: this site, then sites in Hindi, then all the others');
  // search: a slow answer to an older text must not replace the newer one; what was found is remembered
  await p.keyboard.press('Control+f'); await p.waitForSelector('.search-box input');
  await p.evaluate(() => { window.__slow = true; }); await p.fill('.search-box input', 'slow'); await p.waitForTimeout(400);
  await p.evaluate(() => { window.__slow = false; }); await p.fill('.search-box input', 'fast'); await p.waitForTimeout(1500);
  ok(await p.$eval('.results .name', n => n.textContent) === 'Movie fast 0', 'the newest search wins');
  await p.fill('.search-box input', ''); await p.waitForTimeout(400); ok(await p.$$eval('.results .facet', c => c[0]?.textContent) === 'fast', 'recent searches are kept');
  // search by type of content: sections, the types with their counts, and what no type hides
  const M = (id, type, name, more = {}) => ({ id, type, name, releaseInfo: '2019', ...more });
  await p.evaluate(t => { window.__titles = t; }, { movie: [M('tt1', 'movie', 'Ch 1 Story'), M('tt2', 'movie', 'Deep Ch 1', { genres: ['Documentary'] })], series: [M('tt3', 'series', 'Ch 1')], anime: [M('kitsu:3', 'anime', 'Ch 1', { imdb_id: 'tt3' })] });
  await p.fill('.search-box input', 'ch 1'); await p.waitForFunction(() => document.querySelectorAll('.results h2').length === 4);
  ok(await p.$$eval('.results h2', x => x.map(e => e.firstChild.textContent).join()) === 'Anime,Live TV,Movies,Documentaries', 'the type that fits best comes first, the anime copy replaces the series');
  await p.click('.kinds .chip >> text=Documentaries'); ok(await p.$$eval('.results .poster', x => x.length) === 1, 'a type shows only its own');
  await p.click('.results .poster'); await p.waitForSelector('.title-page'); await p.click('#tb-back'); await p.waitForSelector('.results .poster');
  ok(await p.$eval('.kinds .chip.on', c => c.firstChild.nextSibling.textContent) === 'Documentaries', 'Back returns to the picked type');
  await p.click('.kinds .chip >> text=Sports'); ok(/No sports/.test(await p.$eval('.results', e => e.textContent)), 'an empty type says so');
  await p.click('.results .btn.primary'); ok(await p.$$eval('.results h2', x => x.length) === 4, 'Show all goes back to every type');
  await p.evaluate(() => { window.__titles = null; });
  // the catalog is down: the page says so and Try again brings it back
  await p.evaluate(() => { window.__fail = true; }); await p.click('.nav[data-route=tv]'); await p.waitForSelector('.chips .chip');
  await p.click('.facet >> text=Genre'); await p.click('.option >> text=War'); await p.waitForSelector('.empty'); ok(await p.$$eval('.poster', x => x.length) === 0, 'offline: a message, no endless placeholders');
  await p.evaluate(() => { window.__fail = false; }); await p.click('.empty .btn.primary'); await p.waitForSelector('.poster:not(.wait)'); ok(true, 'Try again loads the list');
  // Home after something was watched: rows that fit it, without it, and the language line
  await p.evaluate(() => { const old = window.__TAURI__.core.invoke, L = { movie: { popular: [['tt900', 'Seen', 'Crime'], ['tt901', 'Love', 'Romance'], ['tt902', 'Heist', 'Crime'], ['tt903', 'War', 'War']].map(([id, name, g]) => ({ id, name, genres: [g], year: '2020', rating: '7', votes: 500, pop: 5 })) }, series: {} };
    window.__TAURI__.core.invoke = async (c, a) => c === 'history_list' ? [{ id: 'tt900', type: 'movie', title: 'Seen', url: 'x', site: 'S', siteUrl: 'y', image: '', episode: '', time: Date.now() / 1000, pos: 0, dur: 0, done: true }]
      : c === 'http' && a.req.url.includes('/languages/') ? { status: 200, text: JSON.stringify(a.req.url.includes('/Korean') ? L : { movie: {}, series: {} }) }
      : c === 'http' && a.req.url.includes('/meta/movie/tt900') ? { status: 200, text: JSON.stringify({ meta: { id: 'tt900', type: 'movie', name: 'Seen', genres: ['Crime'], country: 'South Korea' } }) } : old(c, a); });
  const row = name => p.evaluate(n => { const h = [...document.querySelectorAll('#main h2')].find(x => x.textContent === n); return h ? [...h.nextElementSibling.querySelectorAll('.poster:not(.wait) .name')].map(x => x.textContent) : null; }, name);
  await p.click('.nav[data-route=home]'); await p.waitForFunction(() => document.querySelector('.by-language .poster:not(.wait)') && !document.querySelector('.poster.wait'));
  const you = await row('MoviesFor you'); ok(you?.[0] === 'Heist' && !you.includes('Seen'), 'For you: the genre and language watched first, the watched one left out');
  ok((await row('Because you watchedSeen'))?.[0] === 'Heist' && await row('AnimeFor you') === null, 'Because you watched has a row, anime nobody watched has none');
  ok(await p.$eval('.bleed > .filters .chip', c => c.textContent) === 'Korean', 'the language watched is offered first');
  await p.click('.bleed .chip >> text="English"'); await p.waitForFunction(() => /English dub/.test(document.querySelector('.by-language').textContent) && !document.querySelector('.by-language .wait'));
  ok((await row('AnimeEnglish dub')).length > 5, 'another language: its dubbed anime');
  // settings: one section at a time, switches save, glass can be turned off
  await p.click('.nav[data-route=settings]'); await p.click('.tabs >> text=Appearance');
  await p.selectOption('.settings select', 'on'); await p.waitForTimeout(100);
  ok(await p.evaluate(() => document.documentElement.classList.contains('liquid') && /url/.test(getComputedStyle(document.querySelector('#side')).backdropFilter)), 'Liquid glass On bends the backdrop');
  await p.selectOption('.settings select', 'off'); await p.waitForTimeout(100);
  ok(await p.evaluate(() => getComputedStyle(document.querySelector('#side')).backdropFilter) === 'none', 'Liquid glass Off is a plain panel');
  // updates: a button in the title bar once a newer version is out, its dialog through every step, and skipping it
  const upd = (more = {}) => p.evaluate(x => window.__on.update({ payload: x }), { current: '0.4.0', version: '0.5.0', notes: '## 0.5.0\n### New\n- **Bold** <b id=evil>thing</b>', size: 127e6, done: 0, phase: 'idle', error: '', skipped: false, downloads: 0, ...more });
  ok(await p.$eval('#tb-update', b => getComputedStyle(b).display) === 'none', 'no update: no button');
  await p.click('.tabs >> text=Your data'); await p.waitForSelector('text=Look for updates automatically'); await p.click('.btn >> text=Check now'); await p.waitForTimeout(150);
  ok(/newest version/.test(await p.$eval('#toast', t => t.textContent)), 'Check now says this is the newest version');
  await upd(); ok(await p.$eval('#tb-update', b => b.textContent) === 'Update to 0.5.0', 'an update shows in the title bar');
  await p.click('#tb-update'); ok(await p.$eval('#modal .notes', n => n.querySelector('li').textContent === 'Bold <b id=evil>thing</b>' && !n.querySelector('#evil')), 'the notes are text, not HTML');
  await p.waitForTimeout(250); await p.screenshot({ path: path.join(require('os').tmpdir(), 'letsplay-update.png') });
  await p.click('#modal .btn.primary'); ok(await p.evaluate(() => __calls.at(-1)) === 'update_download', 'Download asks for the download');
  await upd({ phase: 'downloading', done: 50.8e6 }); ok(await p.$eval('#modal .progress i', i => i.style.width) === '40%' && await p.$eval('#tb-update', b => b.textContent) === 'Downloading 40%', 'the progress shows in the dialog and the title bar');
  await upd({ phase: 'downloading', done: 63.5e6 }); ok(await p.$eval('#modal .progress i', i => i.style.width) === '50%', 'the progress moves');
  await p.click('#modal .back'); await upd({ phase: 'ready', downloads: 2 }); ok(!(await p.$eval('#modal', m => m.classList.contains('on'))) && /ready to install/.test(await p.$eval('#toast', t => t.textContent)), 'a closed dialog stays closed when the download is done');
  await p.click('#tb-update'); ok(/2 downloads that are running stop/.test(await p.$eval('#modal', m => m.textContent)), 'installing warns about running downloads');
  await p.click('#modal .btn.primary'); ok(await p.evaluate(() => __calls.at(-1)) === 'update_install', 'Install and restart asks for the installer');
  await upd({ error: 'The download broke off' }); ok(/broke off/.test(await p.$eval('#modal .wrong', m => m.textContent)), 'an error shows in the open dialog');
  await p.click('#modal .btn >> text=Skip this version'); ok(await p.evaluate(() => __calls.at(-1)) === 'update_skip', 'Skip is remembered');
  await upd({ skipped: true }); ok(await p.$eval('#tb-update', b => b.hidden), 'a skipped version has no button');
  // the check can end at any moment while the page starts: before it listens, and between asking for the status and the answer
  ok(await p.evaluate(async () => {
    const T = window.__TAURI__, { listen } = T.event, { invoke } = T.core, out = { current: '0.4.0', version: '0.6.0', phase: 'idle', error: '' }, none = { ...out, version: '' }, b = document.querySelector('#tb-update'), seen = [];
    const wait = ms => new Promise(r => setTimeout(r, ms)), { init } = await import('/js/update.js');
    for (const early of [true, false]) {
      let now = none, on = null; window.__on.update({ payload: none });
      T.event.listen = async (n, f) => { await wait(30); on = f; return () => {}; };
      T.core.invoke = async c => { const r = now; if (!early) { now = out; on?.({ payload: out }); } await wait(5); return r; };
      const done = init(); await wait(15); if (early) now = out;   // told while nobody listens
      await done; await wait(40); seen.push(b.textContent);
    }
    T.event.listen = listen; T.core.invoke = invoke; return seen.join();
  }) === 'Update to 0.6.0,Update to 0.6.0', 'an update found while the page starts is not missed');
  // narrow window
  await p.setViewportSize({ width: 900, height: 600 }); await p.click('.nav[data-route=movies]'); await p.waitForSelector('.chips .chip'); await p.screenshot({ path: path.join(require('os').tmpdir(), 'anantplay-narrow.png') });
  ok(errs.length === 0, 'no page errors ' + errs.join(' | '));
  await b.close(); srv.close();
})();
