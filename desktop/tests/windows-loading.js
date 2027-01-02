// The installed app on a real Windows: opens a title on made-up sites and watches every window of the app meanwhile.
// No site may be seen, the page out of sight must still play, and the player must open. Needs playwright-core (it joins
// the app's own WebView2 over its debugging port; no browser is downloaded).
// Run: node desktop/tests/windows-loading.js <LetsPlay.exe> <ffmpeg.exe> <folder for pictures>
const { chromium } = require('playwright-core');
const { spawn, execFileSync } = require('child_process');
const http = require('http'), fs = require('fs'), os = require('os'), path = require('path');
const [exe, ffmpeg, out] = process.argv.slice(2);
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'film-'));
fs.mkdirSync(out, { recursive: true });
const wait = ms => new Promise(r => setTimeout(r, ms));
let bad = 0;
const ok = (good, name, more = '') => { bad += !good; console.log(good ? 'PASS' : 'FAIL', name, more); };
const until = async (what, ms) => { for (const end = Date.now() + ms; Date.now() < end; await wait(200)) { const r = await what().catch(() => null); if (r) return r; } return null; };

// ---- the sites ----
execFileSync(ffmpeg, ['-v', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=640x360:r=10', '-f', 'lavfi', '-i', 'sine=440', '-t', '60', '-c:a', 'aac', '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-g', '20', '-hls_time', '4', '-hls_list_size', '0', path.join(dir, 'film.m3u8')]);
execFileSync(ffmpeg, ['-v', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=10', '-t', '20', '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-movflags', '+faststart', path.join(dir, 'clip.mp4')]);
// picture and sound apart, as some sites send them
const TEST = t => ['-f', 'lavfi', '-t', '60', '-i', t], HLS = ['-hls_time', '4', '-hls_list_size', '0'];
execFileSync(ffmpeg, ['-v', 'error', ...TEST('testsrc2=s=640x360:r=10'), ...TEST('sine=440'), '-map', '0', '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-g', '20', ...HLS, path.join(dir, 'picture.m3u8'), '-map', '1', '-c:a', 'aac', ...HLS, path.join(dir, 'sound.m3u8')]);
// the playlist that names both, under an address that does not look like one
fs.writeFileSync(path.join(dir, 'names'), '#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Hindi",LANGUAGE="hi",DEFAULT=YES,URI="sound.m3u8"\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",LANGUAGE="en",URI="sound.m3u8?en"\n#EXT-X-STREAM-INF:BANDWIDTH=300000,AUDIO="a"\npicture.m3u8\n');
// one film in English and one in Hindi, by what their playlists say; the Hindi one is named on the last site, but does not come
const TWO = l => `#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="x",LANGUAGE="${l}",DEFAULT=YES,URI="${l === 'ta' ? 'gone' : 'sound'}.m3u8?${l}"\n#EXT-X-STREAM-INF:BANDWIDTH=300000,AUDIO="a"\npicture.m3u8\n`;
for (const l of ['en', 'hi', 'ta']) fs.writeFileSync(path.join(dir, l + '.m3u8'), TWO(l));
const PAGES = {
  english: `<h1>SITE PAGE</h1><script>fetch('/en.m3u8')</script>`,
  broken: `<h1>SITE PAGE</h1><script>fetch('/ta.m3u8')</script>`,
  // the language is two steps away: an icon, then a row of its menu
  hidden: `<h1>SITE PAGE</h1><div class="player-controls"><button class="audio-menu" style="width:40px;height:40px"></button><div id=m></div></div><script>fetch('/en.m3u8');
    document.querySelector('button').onclick = () => { m.innerHTML = '<div style="cursor:pointer">English</div><div id=h style="cursor:pointer">Hindi</div>'; h.onclick = () => { fetch('/say?pressed'); fetch('/hi.m3u8'); }; }</script>`,
  silent: `<h1>SITE PAGE</h1><script>fetch('/picture.m3u8?silent')</script>`,
  apart: `<h1>SITE PAGE</h1><script>fetch('/picture.m3u8'); setTimeout(() => fetch('/sound.m3u8'), 1500)</script>`,
  named: `<h1>SITE PAGE</h1><script>fetch('/picture.m3u8'); setTimeout(() => fetch('/names'), 1500)</script>`,
  dead: '<h1>Sorry, this video is not available</h1>',
  slow: '<h1>SITE PAGE</h1><p>It loads and loads</p>',
  // brings its film only when it is really seen as open: visible, drawn, and its own video runs. It asks for full screen first
  good: `<h1>SITE PAGE</h1><video id=v muted playsinline width=640 height=360 src=/clip.mp4></video>
    <button class="play-btn" aria-label="Play" style="width:90px;height:50px">Play</button><script>
    let frames = 0; (function f() { frames++; requestAnimationFrame(f); })();
    const say = t => fetch('/say?' + encodeURIComponent(t));
    document.querySelector('button').onclick = async () => {
      await document.documentElement.requestFullscreen().then(() => say('FULL SCREEN'), () => say('no full screen'));
      await v.play(); const f = frames;
      setTimeout(() => { say(document.visibilityState + ' frames=' + (frames - f) + ' video=' + v.currentTime.toFixed(1));
        if (document.visibilityState === 'visible' && frames - f > 5 && v.currentTime > .3) fetch('/film.m3u8'); }, 1500);
    }; </script>`,
};
const said = [];
const srv = http.createServer((q, r) => {
  const p = q.url.slice(1);
  if (p.startsWith('say?')) { said.push(decodeURIComponent(p.slice(4))); r.writeHead(204); return r.end(); }
  const page = PAGES[p.replace(/\d+$/, '')];
  if (page) { r.writeHead(200, { 'content-type': 'text/html' }); return r.end('<!doctype html><title>' + p + '</title><body style="background:#fd0">' + page); }
  const f = path.join(dir, path.basename(p.split('?')[0]));
  if (!fs.existsSync(f)) { r.writeHead(404); return r.end(); }
  const all = fs.readFileSync(f), m = /bytes=(\d+)-(\d*)/.exec(q.headers.range || '');
  const from = m ? +m[1] : 0, to = m && m[2] ? Math.min(+m[2], all.length - 1) : all.length - 1;
  r.writeHead(m ? 206 : 200, { 'content-type': f.endsWith('.m3u8') || f.endsWith('names') ? 'application/vnd.apple.mpegurl' : f.endsWith('.ts') ? 'video/mp2t' : 'video/mp4', 'accept-ranges': 'bytes', ...(m ? { 'content-range': `bytes ${from}-${to}/${all.length}` } : {}) });
  r.end(all.subarray(from, to + 1));
}).listen(8791, '127.0.0.1');
const site = n => ({ url: 'http://127.0.0.1:8791/' + n, ctx: { site: 'Site ' + n, siteUrl: 'http://127.0.0.1:8791', key: n, title: 'Test Film', id: 'tt0000001', kind: 'movie' } });

// ---- the windows: every 60 ms, each top-level window of the app that is open ----
const WATCH = `
Add-Type -TypeDefinition @'
using System; using System.Collections.Generic; using System.Runtime.InteropServices; using System.Text;
public static class W {
  delegate bool P(IntPtr h, IntPtr l); [StructLayout(LayoutKind.Sequential)] public struct R { public int l, t, r, b; }
  [DllImport("user32.dll")] static extern bool EnumWindows(P p, IntPtr l); [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out R r); [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint p);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr h, int a, out int v, int n);
  public static void Run(int w, int h) { var seen = new HashSet<string>(); while (true) {
    EnumWindows((x, _) => { if (!IsWindowVisible(x)) return true; uint p; GetWindowThreadProcessId(x, out p); string n; try { n = System.Diagnostics.Process.GetProcessById((int)p).ProcessName; } catch { return true; }
      if (n != "LetsPlay" && n != "mpv" && n != "msedgewebview2") return true; R r; GetWindowRect(x, out r); int c; DwmGetWindowAttribute(x, 14, out c, 4);
      var t = new StringBuilder(200); GetWindowText(x, t, 200); var k = new StringBuilder(200); GetClassName(x, k, 200); if (k.ToString() == "Tao Thread Event Target") return true; /* tao's own message window, which draws nothing */
      bool on = r.r > 0 && r.b > 0 && r.l < w && r.t < h && r.r - r.l > 1 && r.b - r.t > 1;
      var s = string.Join("|", x, n, k, c != 0 ? "cloaked" : "drawn", on ? "onscreen" : "away", r.l + "," + r.t + "," + (r.r - r.l) + "x" + (r.b - r.t), t);
      if (seen.Add(s)) Console.WriteLine(s); return true; }, IntPtr.Zero); System.Threading.Thread.Sleep(60); } }
}
'@
Add-Type -AssemblyName System.Windows.Forms; $b = [System.Windows.Forms.SystemInformation]::VirtualScreen; [Console]::WriteLine('ready'); [W]::Run($b.Width, $b.Height)`;
const ps = s => ['-NoProfile', '-EncodedCommand', Buffer.from(s, 'utf16le').toString('base64')];
const picture = name => execFileSync('powershell', ps(`Add-Type -AssemblyName System.Windows.Forms, System.Drawing; $b = [System.Windows.Forms.SystemInformation]::VirtualScreen; $i = New-Object Drawing.Bitmap $b.Width, $b.Height; [Drawing.Graphics]::FromImage($i).CopyFromScreen(0, 0, 0, 0, $i.Size); $i.Save('${path.join(out, name)}.png'); $s = New-Object Drawing.Bitmap $i, 700, ([int](700 * $b.Height / $b.Width)); $s.Save('${path.join(out, name)}.jpg', [Drawing.Imaging.ImageFormat]::Jpeg)`), { stdio: 'ignore' });

(async () => {
  const lines = [];
  const watch = spawn('powershell', ps(WATCH)); watch.stdout.on('data', d => lines.push(...String(d).split(/\r?\n/).filter(Boolean))); watch.stderr.on('data', d => process.stderr.write(d));
  await until(async () => lines.includes('ready'), 30000);
  const app = spawn(exe, [], { env: { ...process.env, WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS: '--remote-debugging-port=9333' }, stdio: 'ignore' });
  let browser;
  try {
    browser = await until(() => chromium.connectOverCDP('http://127.0.0.1:9333'), 40000);
    ok(browser, 'the app started');
    if (!browser) {
      picture('failed');
      console.log(await fetch('http://127.0.0.1:9333/json/version').then(r => r.text(), e => String(e.cause || e)));
      return console.log(execFileSync('powershell', ps("Get-CimInstance Win32_Process -Filter \"Name='msedgewebview2.exe'\" | Select-Object -First 2 | ForEach-Object { $_.CommandLine }"), { stdio: ['ignore', 'pipe', 'ignore'] }).toString());
    }
    const ui = await until(async () => browser.contexts().flatMap(c => c.pages()).find(p => /tauri/.test(p.url())), 20000);
    await ui.waitForSelector('.nav', { timeout: 20000 });
    const open = (l, want = null) => ui.evaluate(x => window.__TAURI__.core.invoke('open_title', x), { line: l.map(site), want });
    const text = s => ui.$eval(s, e => e.textContent).catch(() => '');

    // slow sites: the screen, Next site, Cancel
    await open(['slow1', 'slow2', 'slow3', 'slow4']);
    ok(await until(async () => /Site slow1 Looking/.test(await text('#loading .tried')), 15000), 'the app says which site is being tried', await text('#loading .tried'));
    picture('1-loading');
    await ui.click('#loading .next');
    ok(await until(async () => { const t = await text('#loading .tried'); return /slow2/.test(t) && !/slow1/.test(t); }, 3000), 'Next site goes on at once', await text('#loading .tried'));
    await wait(1500); picture('2-next-site');
    await ui.click('#loading .cancel'); await wait(1500);
    const open_ = () => execFileSync('powershell', ps('(Get-Process msedgewebview2 -ErrorAction Ignore | Measure-Object).Count')).toString().trim();
    ok(!(await ui.$('#loading')), 'Cancel closes the loading screen', open_() + ' WebView2 processes left');

    // a site that cannot play, a slow one, and one that plays only for somebody who looks
    const began = Date.now();
    await open(['dead', 'slow5', 'good']);
    const mpv = await until(async () => lines.find(l => l.split('|')[1] === 'mpv'), 45000);
    ok(mpv, 'the player opened', ((Date.now() - began) / 1000).toFixed(1) + ' s, ' + mpv);
    ok(said.includes('no full screen') && !said.includes('FULL SCREEN'), 'a page out of sight does not get full screen');
    ok(said.some(s => s.startsWith('visible')), 'the page out of sight plays as if it was seen', said.join('; '));
    await wait(2500); picture('3-player');
    ok(!(await ui.$('#loading')), 'the loading screen is gone');

    // picture and sound apart: both play, and a site that only has the picture is passed over
    const mpvLog = path.join(process.env.LOCALAPPDATA, 'AnantPlay', 'mpv.log');
    for (const [line, opens, name] of [[['silent', 'apart'], 'joined.m3u8', 'the sound that comes apart is played'], [['named'], '8791/names', 'the playlist that names both is found']]) {
      await ui.evaluate(() => window.__TAURI__.core.invoke('player_stop')); await wait(1500);
      fs.rmSync(mpvLog, { force: true });
      await open(line);
      const log = await until(async () => { const t = fs.readFileSync(mpvLog, 'utf8'); return /Audio +--aid=1/.test(t) && /restart complete/.test(t) && t; }, 40000);
      ok(log && log.includes(opens), name, log ? log.split('\n').filter(l => /--aid=|restart complete/.test(l)).slice(0, 3).join(' ') + ' ' + (log.split('\n').find(l => /audio (device|output)|no sound|\[ao/i.test(l)) || '') : fs.existsSync(mpvLog) ? fs.readFileSync(mpvLog, 'utf8').split('\n').filter(l => /error|Opening|--vid|Exiting/i.test(l)).slice(-15).join('\n') : 'no player');
    }
    // an audio language is set: the first site has the film in English only, the second has Hindi behind a menu
    const playing = async opens => await until(async () => { const t = fs.readFileSync(mpvLog, 'utf8'); return /restart complete/.test(t) && t.includes(opens); }, 45000);
    const want = (code, name) => ({ code, name, anime: false, native: false });
    await ui.evaluate(() => window.__TAURI__.core.invoke('player_stop')); await wait(1500); fs.rmSync(mpvLog, { force: true });
    let t0 = Date.now(); await open(['english', 'hidden'], want('hi', 'Hindi'));
    const pill = await until(async () => { const t = await text('#loading .pill'); return /Hindi/.test(t) && t; }, 15000); ok(pill, 'the pill says what happens for the language', pill || ''); picture('language');
    ok(await playing('8791/hi.m3u8') && said.includes('pressed'), 'the film starts in the language, found behind a menu', ((Date.now() - t0) / 1000).toFixed(1) + ' s');
    // named, but its sound does not come: the film starts as it is, and soon
    await ui.evaluate(() => window.__TAURI__.core.invoke('player_stop')); await wait(1500); fs.rmSync(mpvLog, { force: true });
    t0 = Date.now(); await open(['broken', 'english2'], want('ta', 'Tamil'));
    ok(await playing('.m3u8'), 'without the language the film starts all the same', ((Date.now() - t0) / 1000).toFixed(1) + ' s');
    // while it plays, the other sites are asked, several at once, and the film moves
    await ui.evaluate(x => window.__TAURI__.core.invoke('player_language', x), { want: want('hi', 'Hindi'), line: ['english3', 'slow6', 'hidden2'].map(site) });
    await wait(1500); picture('searching');
    ok(await playing('8791/hi.m3u8'), 'the playing film moves to the site with the language'); await wait(2500); picture('moved');
    const learned = await ui.evaluate(() => window.__TAURI__.core.invoke('site_scores', { sites: ['apart', 'named'] }));
    ok(learned.named?.multi === true && learned.apart?.multi === false, 'the app learns which site has several languages', JSON.stringify(learned));
    // the subtitle list, with what the app found online
    const say = (...args) => ui.evaluate(a => window.__TAURI__.core.invoke('player_command', { args: a }), args);
    await say('keypress', 't'); await wait(700);
    await say('script-message', 'ap-online', JSON.stringify([{ name: 'English', urls: ['http://127.0.0.1:8791/a.vtt', 'http://127.0.0.1:8791/b.vtt'] }, { name: 'Hindi', urls: ['http://127.0.0.1:8791/c.vtt'] }]));
    await wait(1000); picture('subtitles');
    const errors = fs.readFileSync(mpvLog, 'utf8').split('\n').filter(l => /anantplayer/.test(l) && /error|traceback/i.test(l));
    ok(!errors.length, 'the player controls run without an error', errors.slice(0, 4).join(' '));
  } catch (e) { ok(false, 'the run', e.stack); picture('failed'); } finally {
    const main = l => /^\d+\|LetsPlay\|[^|]*\|[^|]*\|[^|]*\|[^|]*\|Let's Play$/.test(l);
    const all = lines.filter(l => l.includes('|'));
    console.log('windows seen:\n  ' + all.join('\n  '));
    // a page's window has the app's name too: only the first window of the app is the real one
    const first = (all.find(main) || '').split('|')[0];
    const seen = all.filter(l => { const f = l.split('|'); return f[1] !== 'mpv' && f[0] !== first && f[3] === 'drawn' && f[4] === 'onscreen'; });
    ok(!seen.length, 'no other window was ever seen', seen.join('\n  '));
    ok(all.some(l => l.split('|')[3] === 'cloaked'), 'the sites were there, unseen');
    const log = path.join(process.env.LOCALAPPDATA, 'AnantPlay', 'anantplay.log');
    if (fs.existsSync(log)) { fs.copyFileSync(log, path.join(out, 'log.txt')); console.log(fs.readFileSync(log, 'utf8').split('\n').filter(l => /race|finder|only the|without|open title|next site|play |cloak|sent back|WARN|ERROR/.test(l)).join('\n')); }
    await browser?.close().catch(() => {});
    app.kill(); watch.kill(); srv.close();
    process.exit(bad ? 1 : 0);
  }
})();
