(() => {
  // In every frame of a site, before its own scripts. The app talks to it with postMessage from the top frame, which
  // passes the word down to the player's frame: {ap: 'play'} presses the page's Play button, {ap: 'pause'} keeps its
  // player quiet while AnantPlayer has the film, {ap: 'release'} gives it back. (The Android app's frame.js does the same.)
  if (window.__apPage) return;
  window.__apPage = true;
  let hold = false;
  const down = m => { for (let i = 0; i < frames.length; i++) try { frames[i].postMessage(m, '*'); } catch (e) {} };
  document.addEventListener('play', e => { if (hold && e.target instanceof HTMLMediaElement) e.target.pause(); }, true);

  const area = e => { const r = e.getBoundingClientRect(); return r.width * r.height; };
  const shown = (e, w, h) => {
    const r = e.getBoundingClientRect();
    if (r.width < w || r.height < h || r.bottom < 0 || r.top > innerHeight * 1.5) return false;
    const x = r.left + r.width / 2, y = r.top + r.height / 2;
    if (y > innerHeight) return true;
    const t = document.elementsFromPoint(x, y).find(i => i.id !== '__apcover');   // not the app's own cover (cover.js)
    return !t || e.contains(t) || t.contains(e);
  };
  const biggest = list => list.sort((a, b) => area(b) - area(a))[0];
  const click = e => {
    if (!e.matches('a[href]')) for (const t of ['pointerdown', 'mousedown', 'pointerup', 'mouseup'])
      e.dispatchEvent(new (t[0] === 'p' ? PointerEvent : MouseEvent)(t, { bubbles: true, cancelable: true, view: window }));
    e.click();
  };
  const PLAYER = /\b(vjs-big-play-button|jw-icon-display|plyr__control--overlaid|play-?(btn|button)|big-?play)\b/i;
  const WORDS = /^(\u25B6\s*)?(play|play now|watch|watch now|watch movie|start watching|resume|continue( s\d+\s*:?\s*e\d+)?|from start)$/i;
  const press = () => {
    if ([...document.querySelectorAll('video')].some(v => !v.paused && v.currentTime > 0)) return;
    try { if (window.jwplayer && jwplayer().getState && jwplayer().getState() !== 'playing') { jwplayer().play(); return; } } catch (e) {}
    const any = [...document.querySelectorAll('button,a,div,span,[role=button]')];
    const button = biggest(any.filter(e => shown(e, 24, 24)
      && (/^play( video)?$/i.test((e.getAttribute('aria-label') || e.title || '').trim()) || PLAYER.test(typeof e.className === 'string' ? e.className : ''))));
    if (button) return click(button);
    // a title's page with its own Play / Watch now button, which leads to the player
    if (window === top && !/\/(watch|play|player)\b/i.test(location.pathname + location.hash)) {
      const watch = biggest(any.filter(e => e.matches('button,a,[role=button]') && !e.matches('[role=tab]') && shown(e, 40, 24) && WORDS.test((e.innerText || '').trim())));
      if (watch) return click(watch);
    }
    const v = [...document.querySelectorAll('video')].find(x => x.paused && (x.currentSrc || x.src) && area(x) > 20000);
    if (v) v.play().catch(() => {});
  };

  // {ap: 'lang', names}: an entry of a list, a button or a tab that names this audio language is pressed. The app hears of it
  // first (on=1: it is the one that plays), because the stream that comes next is the wanted one.
  const LISTS = /\b(audio|language|dub|servers?|sources?)\b/i, SUBS = /\b(soft|hard)?sub(s|bed|titles?)?\b|caption|\bcc\b/i;
  const word = e => ((e.innerText || e.textContent || '').trim() || e.getAttribute('aria-label') || e.title || '').trim();
  const language = async (names, again) => {
    const bare = names.includes('sub');   // anime: Sub itself is what is looked for
    const re = new RegExp('(^|[^\\p{L}\\p{M}])(' + names.map(n => n.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('|') + ')(?![\\p{L}\\p{M}])', 'iu');
    const says = t => t && t.length < 60 && re.test(t) && (bare || !SUBS.test(t) || /\b(dub|audio)/i.test(t));
    const tell = async on => {
      fetch('https://anantplay.invalid/lang?on=' + (on ? 1 : 0), { mode: 'no-cors', cache: 'no-store' }).catch(() => {});
      await new Promise(r => setTimeout(r, 250));
    };
    for (const s of document.querySelectorAll('select')) {
      if (SUBS.test([s.name, s.id, s.className, s.getAttribute('aria-label')].join(' '))) continue;
      const i = [...s.options].findIndex(o => says(o.text.trim()));
      if (i < 0) continue;
      await tell(s.selectedIndex === i);
      if (s.selectedIndex === i) return;
      s.selectedIndex = i;
      for (const t of ['input', 'change']) s.dispatchEvent(new Event(t, { bubbles: true }));
      return;
    }
    const leaves = e => e.matches('a[href]') && !/^(#|javascript:)/i.test(e.getAttribute('href'));   // a link to another page is a genre, not a track
    const hits = [...document.querySelectorAll('button,a,li,[role=button],[role=tab],[role=option],[role=radio],[role=menuitem],[role=menuitemradio],[data-server],[data-lang],[data-audio]')].filter(e =>
      says(word(e)) && !leaves(e) && !e.querySelector('a[href]:not([href^="#"]):not([href^="javascript:"])')
      && !e.closest('nav,header,footer,[class*=subtitle i],[class*=caption i],[class*=genre i]'));
    const hit = hits.find(e => !hits.some(x => x !== e && e.contains(x)));
    if (hit) {
      const on = [hit, hit.parentElement].some(e => e && (/\b(active|selected|current)\b/i.test(e.getAttribute('class') || '') || ['aria-selected', 'aria-checked', 'aria-pressed', 'aria-current'].some(a => e.getAttribute(a) === 'true')));
      await tell(on);
      if (!on) click(hit);
      return;
    }
    if (again) return;
    const menu = [...document.querySelectorAll('button,[role=button],[role=combobox]')].filter(e => shown(e, 16, 16) && LISTS.test(word(e).slice(0, 40)) && !SUBS.test(word(e)))[0];
    if (menu) click(menu);
    setTimeout(() => language(names, true), menu ? 900 : 2500);   // its menu opens, or a list that is drawn late
  };

  addEventListener('message', e => {
    const m = e.data;
    if (!m || typeof m !== 'object' || !m.ap) return;
    if (m.ap === 'play') { hold = false; press(); }
    else if (m.ap === 'pause') { hold = true; document.querySelectorAll('video,audio').forEach(x => x.pause()); }
    else if (m.ap === 'release') hold = false;
    else if (m.ap === 'lang' && Array.isArray(m.names)) { language(m.names); return down({ ap: 'lang', names: m.names }); }
    else return;
    down({ ap: m.ap });
  });

  // The site's own player has really played for 30 s: that is what counts for the site's score (src/ranking.rs)
  let played = 0, last = 0, told = false;
  document.addEventListener('timeupdate', e => {
    const v = e.target;
    if (told || !(v instanceof HTMLVideoElement) || !(v.duration > 120)) return;   // shorter: an ad or a trailer
    const now = performance.now();
    if (last && now - last < 1500) played += now - last;
    last = now;
    if (played < 30000) return;
    told = true;
    fetch('https://anantplay.invalid/playing', { mode: 'no-cors', cache: 'no-store' }).catch(() => {});
  }, true);

  // A page that cannot play says so, and the app listens: its player's error, or a line such as "video not found" where
  // the film should be. The next site starts at once then (src/browser.rs, `page_trouble`).
  const SAYS = /\b(video|file|source|stream|media|movie|film|episode|content|title|page)s?\b[^.!?]{0,40}\b(not (be )?(found|available|exist|loaded|played)|(is |are |currently )*unavailable|(been |was )?(removed|deleted)|no longer (available|exists?)|(can('|no)?t|could ?n.t|could not|failed to) (be )?(found|load(ed)?|play(ed)?))\b|\b(no|0) (video |working |available )?(sources?|streams?|servers?|links?)\b( (were |was )?(found|available|left))?|\bfailed to (load|fetch|play) (the )?(video|source|stream|media|movie|episode)|^\s*(error )?(404|410|5\d\d)\b|\b(bad gateway|service unavailable|web server is down|media (could not|error)|playback error)\b/i;
  const said = {};
  const tell = what => { if (said[what]) return; said[what] = 1; fetch('https://anantplay.invalid/trouble?' + encodeURIComponent(what.slice(0, 160)), { mode: 'no-cors', cache: 'no-store' }).catch(() => {}); };
  const playing = () => [...document.querySelectorAll('video')].some(v => !v.paused && v.readyState > 2);
  const big = () => innerWidth >= 280 && innerHeight >= 150;   // not a small ad frame
  document.addEventListener('error', e => {
    const v = e.target instanceof HTMLMediaElement ? e.target : e.target instanceof HTMLSourceElement && e.target.parentElement instanceof HTMLMediaElement ? e.target.parentElement : null;
    if (!v || !big()) return;
    // a player tries its next source by itself: only an error that is still there counts
    setTimeout(() => { if (v.isConnected && v.error && (v.currentSrc || v.src) && !playing()) tell('player error ' + v.error.code); }, 1500);
  }, true);
  const line = () => {
    if (!document.body || !big() || playing()) return '';
    const all = (document.body.innerText || '').trim();
    if (all.length < 400) { const m = SAYS.exec(all); return m ? m[0] : ''; }   // a page that says little else
    // a full page: only words that stand over its player count, a comment or a list further down does not
    for (const p of document.querySelectorAll('video,[class*=player i],[id*=player i],[class*=error i]')) {
      const r = p.getBoundingClientRect();
      if (r.width < 200 || r.height < 20 || r.top > innerHeight) continue;
      const text = (p.innerText || '').trim();
      const m = text.length < 200 && SAYS.exec(text);
      if (m) return m[0];
    }
    return '';
  };
  // its error came before this script did
  const dead = () => { const v = big() && !playing() && [...document.querySelectorAll('video')].find(x => x.error && (x.currentSrc || x.src) && x.getBoundingClientRect().width > 200); return v ? 'player error ' + v.error.code : ''; };
  // twice the same, 1.5 s apart: a player that is loading may flash such a line
  let before = '', looks = 0;
  const t = setInterval(() => {
    let now = '';
    try { now = dead() || line(); } catch (e) { }
    if (now && now === before) tell(now.replace(/\s+/g, ' '));
    before = now;
    if (++looks > 40) clearInterval(t);
  }, 1500);
})();
