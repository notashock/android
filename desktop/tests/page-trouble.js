// What a site's page reports when it cannot play (app/src/page.js), on made-up pages.
// Run: node desktop/tests/page-trouble.js (needs Playwright).
const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const src = f => fs.readFileSync(path.join(__dirname, '..', 'app', 'src', f), 'utf8');
const long = '<p>' + 'Some other words on the page. '.repeat(20) + '</p>';
const box = (c, t, h = 340) => `<div class="${c}" style="width:600px;height:${h}px">${t}</div>${long}`;
const cases = { // the page, is it in trouble?
  'player says not available': [box('player', '<p>Sorry, this video is not available</p>'), true],
  'short 404 page': ['<h1>404</h1><p>Page not found</p>', true],
  'no sources': [box('error-box', 'No sources found', 60), true],
  'broken video file': ['<video src="http://x.test/none.mp4" width=600 height=340></video>' + long, true],
  'a comment says so': [box('player', '') + '<ul class=comments><li>the video is not available for me</li></ul>', false],
  'plain page': [box('player', 'Loading'), false],
};
(async () => {
  const b = await chromium.launch(); let bad = 0;
  const ok = (good, name, more = '') => { bad += !good; console.log(good ? 'PASS' : 'FAIL', name, more); };
  const open = async html => {
    const p = await b.newPage({ viewport: { width: 1000, height: 700 } }); p.asked = [];
    await p.route('**/*', r => {
      const u = r.request().url();
      if (u.includes('anantplay.invalid')) { p.asked.push(decodeURIComponent(u.split('invalid/')[1])); return r.fulfill({ status: 204 }); }
      return u.endsWith('/') ? r.fulfill({ contentType: 'text/html', body: '<!doctype html><title>t</title><body>' + html }) : r.fulfill({ status: 404, body: '' });
    });
    await p.addInitScript(src('page.js'));
    await p.goto('http://x.test/'); return p;
  };
  await Promise.all(Object.entries(cases).map(async ([name, [html, want]]) => {
    const p = await open(html); await p.waitForTimeout(4300);
    ok(p.asked.some(a => a.startsWith('trouble')) === want, name, p.asked.join()); await p.close();
  }));
  const p = await open('<button class="play-btn" aria-label="Play" style="height:40px" onclick="window.hit = 1">Play this film now</button>');
  await p.evaluate(() => postMessage({ ap: 'play' }, '*')); await p.waitForTimeout(100);
  ok(await p.evaluate(() => window.hit) === 1, 'Play is pressed');
  await b.close(); process.exit(bad ? 1 : 0);
})();
