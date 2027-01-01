// The installed app on a real Windows updates itself: a made-up list of releases offers its own installer, made
// into version 99 (see the workflow). Broken download, good download, install, and the app open again. Needs playwright-core (it joins the app's
// own WebView2 over its debugging port; no browser is downloaded).
// Run: node desktop/tests/windows-update.js <LetsPlay.exe> <the .msi of version 99>
const { chromium } = require('playwright-core');
const { spawn, execFileSync } = require('child_process');
const http = require('http'), fs = require('fs'), path = require('path'), crypto = require('crypto');
const [exe, msi] = process.argv.slice(2);
const dir = path.join(process.env.LOCALAPPDATA, 'AnantPlay'), installLog = path.join(dir, 'update', 'install.log');
const wait = ms => new Promise(r => setTimeout(r, ms));
let bad = 0;
const ok = (good, name, more = '') => { bad += !good; console.log(good ? 'PASS' : 'FAIL', name, more); return good; };
const until = async (what, ms) => { for (const end = Date.now() + ms; Date.now() < end; await wait(300)) { const r = await Promise.resolve().then(what).catch(() => null); if (r) return r; } return null; };

const file = fs.readFileSync(msi);
let whole = false;
const srv = http.createServer((q, r) => {
  if (q.url === '/app.msi') { const b = whole ? file : Buffer.from(file); if (!whole) b[b.length >> 1] ^= 1; r.writeHead(200, { 'content-length': b.length }); return r.end(b); }
  r.end(JSON.stringify([{ tag_name: 'v99.1.0', assets: [] }, { tag_name: 'desktop-v99.0.0', body: '### New\n- Everything', assets: [
    { name: 'LetsPlay_99.0.0_x64_en-US.msi', browser_download_url: 'http://127.0.0.1:8792/app.msi', size: file.length, digest: 'sha256:' + crypto.createHash('sha256').update(file).digest('hex') }] }]));
}).listen(8792, '127.0.0.1');

const pids = () => execFileSync('tasklist', ['/FI', 'IMAGENAME eq LetsPlay.exe', '/FO', 'CSV', '/NH']).toString().split(/\r?\n/).filter(l => /^"LetsPlay/i.test(l)).map(l => l.split('","')[1]);
const join = async () => {
  const browser = await until(() => chromium.connectOverCDP('http://127.0.0.1:9333'), 60000);
  const ui = browser && await until(() => browser.contexts().flatMap(c => c.pages()).find(p => /tauri/.test(p.url())), 20000);
  await ui?.waitForSelector('.nav', { timeout: 20000 });
  return ui;
};

(async () => {
  try {
    spawn(exe, [], { env: { ...process.env, LETSPLAY_RELEASES: 'http://127.0.0.1:8792/releases', WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS: '--remote-debugging-port=9333' }, stdio: 'ignore', detached: true }).unref();
    let ui = await join();
    if (!ok(ui, 'the app started')) return;
    const button = () => ui.$eval('#tb-update', b => b.hidden ? '' : b.textContent);
    ok(await until(async () => await button() === 'Update to 99.0.0', 20000), 'the app found the update by itself', await button());
    await ui.click('#tb-update');
    await ui.click('#modal .btn.primary');
    ok(await until(async () => /not the file that was published/.test(await ui.$eval('#modal', m => m.textContent)), 60000), 'a changed installer is refused');
    ok(!fs.existsSync(path.join(dir, 'update', 'LetsPlay_99.0.0.msi')), 'and not kept');
    whole = true;
    await ui.click('#modal .btn.primary');
    ok(await until(async () => await button() === 'Install update', 60000), 'the real one is downloaded', await button());
    const old = pids();
    await ui.click('#modal .btn.primary').catch(() => {});
    ok(await until(() => !pids().some(p => old.includes(p)), 15000), 'the app closed for the installer');
    ok(await until(() => pids().length, 150000), 'the app opened again');
    const text = fs.readFileSync(installLog, 'utf16le');
    if (!ok(/success or error status: 0\./.test(text), 'Windows installed it', (text.match(/.*success or error status.*/) || [''])[0])) {
      const l = text.split(/\r?\n/), i = l.findIndex(x => /return value 3/i.test(x));
      console.log(l.slice(Math.max(0, i < 0 ? l.length - 60 : i - 40), i < 0 ? undefined : i + 5).join('\n'));
    }
    ui = await join();
    ok(ui, 'and works');
    // the program in it is still the old one, so to the app this is an update that did not happen
    await until(async () => await button(), 20000);
    await ui.click('#tb-update');
    ok(/99\.0\.0 was not installed/.test(await ui.$eval('#modal', m => m.textContent)), 'an update that did not happen is said');
    ok(pids().length === 1, 'the app is open once');
  } catch (e) { ok(false, 'the run', e.stack); } finally {
    const log = path.join(dir, 'anantplay.log');
    if (fs.existsSync(log)) console.log(fs.readFileSync(log, 'utf8').split('\n').filter(l => /starting|update|WARN|ERROR/.test(l)).join('\n'));
    for (const p of pids()) execFileSync('taskkill', ['/PID', p, '/T', '/F'], { stdio: 'ignore' });
    process.exit(bad ? 1 : 0);
  }
})();
