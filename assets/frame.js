// The common clickable-entry list every scan below works through (kept on window: blocks below are separate scopes, and a re-run must not redeclare it)
if (!window.__fpEntry) window.__fpEntry = 'button,a,[role=button],[role=tab],[role=option],[role=menuitem],[role=menuitemradio],[role=radio],[role=combobox],li,summary';
if (!window.__fpDeep) window.__fpDeep = (sel, root) => {
  let out = [...(root || document).querySelectorAll(sel)];
  for (const e of (root || document).querySelectorAll('*')) if (e.shadowRoot) out = out.concat(window.__fpDeep(sel, e.shadowRoot));
  return out;
};
// Runs in every frame; frames pass messages to each other, so cross-origin embeds work too.
//   pause   = stop the page's own players
//   servers = list the page's server / source choices (buttons on screen, or the menu behind a "Servers" button)
//   click   = press one of the choices that were listed
//   episode = press an episode (and its season) in the page's own episode list
//   play    = start the page's player
// Autoplay off: a muted or looping video that starts by itself (a hero trailer, a card preview, a background clip) is stopped
// before it plays, so the page keeps its Play button and the TV does not spend its decoder on video nobody watches.
// It plays when the user just pressed OK or clicked, when the app starts the page's player (__apAllowPlay), and always on a
// watch / play page. Only the page itself and trailer hosts' frames: embedded players are left alone.
// Light pages (Settings, Sites; the app also turns GIFs into one clear pixel and asks big film pictures smaller): motion ends at
// once, and the page is told the user wants less of it, so carousels and preview players that respect that stay still.
(() => {
  if (window.__apLight === undefined) try { window.__apLight = !!(window.AnantPlay && AnantPlay.lightPages && AnantPlay.lightPages()); } catch (e) { window.__apLight = false; }
  if (/(^|\.)challenges\.cloudflare\.com$/i.test(location.hostname)) window.__apLight = false;   // the "are you human" check runs as the site wrote it
  if (!window.__apLight || window.__apLit) return;
  window.__apLit = 1;
  const put = () => {
    const st = document.createElement('style');
    st.textContent = '*,*::before,*::after{animation-duration:1ms!important;animation-delay:0s!important;animation-iteration-count:1!important;transition-duration:1ms!important;transition-delay:0s!important;scroll-behavior:auto!important}';
    document.documentElement.appendChild(st);
  };
  if (document.documentElement) put();
  else new MutationObserver((_, o) => { if (document.documentElement) { o.disconnect(); put(); } }).observe(document, { childList: true });
  const mm = window.matchMedia;
  window.matchMedia = function (q) {
    const m = mm.apply(this, arguments);
    if (/prefers-reduced-motion/i.test(q)) try { Object.defineProperty(m, 'matches', { get: () => /reduce/i.test(q) }); } catch (e) { }
    return m;
  };
  // Animation made by script. Frame callbacks (what canvas, WebGL and tween libraries draw on) run about 12 times a second
  // instead of 60: a moving background costs a fifth of the GPU, and a player's own controls still update. The times handed
  // to them are real, so nothing runs slow, it only moves in bigger steps. A <video> does not draw through these
  const raf = window.requestAnimationFrame.bind(window);
  let waiting = new Map(), ids = 0, ran = 0, pumping = false;
  const pump = t => {
    if (t - ran >= 80) {
      ran = t;
      const now = waiting;
      waiting = new Map();
      for (const cb of now.values()) try { cb(t); } catch (e) { setTimeout(() => { throw e; }); }
    }
    if (waiting.size) raf(pump); else pumping = false;
  };
  window.requestAnimationFrame = cb => { waiting.set(++ids, cb); if (!pumping) { pumping = true; raf(pump); } return ids; };
  window.cancelAnimationFrame = id => { waiting.delete(id); };
  // element.animate(): at its end state at once (one that never ends is dropped)
  const animate = Element.prototype.animate;
  if (animate) Element.prototype.animate = function () {
    const a = animate.apply(this, arguments);
    try { a.finish(); } catch (e) { try { a.cancel(); } catch (x) { } }
    return a;
  };
  // jQuery's effects (slides, fades): their end state at once
  const quiet = () => { try { if (window.jQuery && jQuery.fx) jQuery.fx.off = true; } catch (e) { } };
  document.addEventListener('DOMContentLoaded', quiet);
  addEventListener('load', quiet);
})();

(() => {
  if (window.__apAuto) return;
  window.__apAuto = 1;
  if (window !== top && !/(^|\.)(youtube(-nocookie)?\.com|vimeo\.com|imdb\.com|dailymotion\.com)$/i.test(location.hostname)) return;
  let okAt = 0;
  const stopped = new Set();   // in a frame: videos held back before the page said whether the user's press made this frame
  const ok = () => { okAt = Date.now(); };
  window.__apAllowPlay = ok;
  // A frame made by a press on the page (its Trailer button) starts with no press of its own: it asks the page how long ago one was
  addEventListener('message', e => {
    const d = e.data;
    if (!d || typeof d !== 'object') return;
    if (d.fp === 'askedq' && e.source) e.source.postMessage({ fp: 'asked', age: Date.now() - okAt }, '*');
    else if (d.fp === 'asked' && e.source === parent && d.age < 5000) {   // this frame is what the press asked for: start what was held
      ok();
      for (const v of stopped) if (v.isConnected) { unpark(v); v.play().catch(() => { }); }
      stopped.clear();
    }
  });
  if (window !== top) parent.postMessage({ fp: 'askedq' }, '*');
  addEventListener('keydown', e => { if (e.isTrusted && /^(Enter| |MediaPlayPause|MediaPlay)$/.test(e.key)) ok(); }, true);
  for (const t of ['pointerdown', 'click', 'touchstart']) addEventListener(t, e => { if (e.isTrusted) ok(); }, true);
  const watching = () => /\/(watch|play|player|embed|stream)\b|[?&](play|autoplay)=(1|true)\b/i.test(location.pathname + location.search) && window === top;
  const unasked = v => (v.muted || v.defaultMuted || v.loop) && Date.now() - okAt > 2000 && !watching();
  // Light pages: a stopped video also lets go of its file, so it stops downloading; it gets it back when it is allowed to play
  // (a player fed by script, a blob: address, cannot be given back: it is only paused).
  // Only a short clip (a trailer, a card preview, under 10 minutes): a film, an episode or a live stream always keeps its file,
  // whatever started it. A length not known yet is waited for
  const parked = new Map();
  const park = v => {
    if (!window.__apLight || parked.has(v) || String(v.currentSrc || v.src).startsWith('blob:')) return;
    if (!(v.duration > 0)) { v.addEventListener('loadedmetadata', () => { if (v.paused) park(v); }, { once: true }); return; }
    if (v.duration > 600) return;
    const kept = [[v, v.getAttribute('src')], ...[...v.querySelectorAll('source')].map(x => [x, x.getAttribute('src')])].filter(x => x[1]);
    if (!kept.length) return;
    parked.set(v, kept);
    for (const [el] of kept) el.removeAttribute('src');
    v.preload = 'none';
    v.load();
  };
  const unpark = v => { const kept = parked.get(v); if (!kept) return; parked.delete(v); for (const [el, src] of kept) el.setAttribute('src', src); v.load(); };
  const stop = v => { v.autoplay = false; v.removeAttribute('autoplay'); v.pause(); park(v); if (window !== top) stopped.add(v); };
  document.addEventListener('play', e => { if (e.target instanceof HTMLMediaElement && unasked(e.target)) stop(e.target); }, true);
  const play = HTMLMediaElement.prototype.play;
  HTMLMediaElement.prototype.play = function () {
    if (!unasked(this)) { unpark(this); return play.apply(this, arguments); }
    stop(this);
    return Promise.reject(new DOMException('Autoplay is off', 'NotAllowedError'));   // what a browser says when it blocks autoplay: sites show their Play button
  };
})();

(() => {
  if (window.__fpf) return;
  window.__fpf = 1;
  const fid = Math.random().toString(36).slice(2, 7);
  let items = [];                                     // {label, on, el | opener}
  const wait = ms => new Promise(r => setTimeout(r, ms));
  const label = e => (e.innerText || '').trim().replace(/\s+/g, ' ');
  const junk = /reorder|drag|close|cancel|dismiss|^back\b|search all|again|favou?rite|change (server|source)|^up to \d|^[x×✕]$/i;
  const onTok = /^(is[-_])?(active|selected|current|checked|playing|sel)$|[-_](active|selected|current)$/i;
  const ENTRY = window.__fpEntry;
  const optSel = 'button,[role=option],[role=menuitem],[role=radio],li,a';
  // an entry has no entries inside it, and is never the app's own AnantPlayer button: every list scan goes through here
  // (#fp-native only: a site's own player may use fp- ids too)
  const leaf = e => !e.querySelector(optSel) && !e.closest('#fp-native');

  const isOn = e => {
    if ([...e.querySelectorAll('*')].some(c => !c.children.length && /^(playing|now playing|current|active|selected)$/i.test((c.textContent || '').trim()))) return true;
    for (let n = e, i = 0; n && i < 4; n = n.parentElement, i++) {
      if (i > 0 && n.querySelectorAll(optSel).length > 1) break;
      if ([...n.classList].some(t => onTok.test(t))) return true;
      const cur = n.getAttribute('aria-current');
      if (n.getAttribute('aria-selected') === 'true' || n.getAttribute('aria-checked') === 'true' || n.getAttribute('aria-pressed') === 'true' || (cur && cur !== 'false')) return true;
    }
    return false;
  };
  const click = e => {
    if (window.__apAllowPlay) window.__apAllowPlay();   // the app pressing an episode, a server or Play: what starts next was asked for
    if (e.matches && e.matches('a[href]')) { e.click(); return; }   // a link: its own click only (a page cancelled the synthetic mouseup, and the link went nowhere)
    for (const t of ['pointerdown', 'mousedown', 'pointerup', 'mouseup'])
      e.dispatchEvent(new (t[0] === 'p' ? PointerEvent : MouseEvent)(t, { bubbles: true, cancelable: true, view: window }));
    e.click();
  };
  // Players hide their controls (and the Servers button with them) after a few seconds without a pointer
  const wake = async () => {
    const v = [...document.querySelectorAll('video')].sort((a, b) => b.clientWidth - a.clientWidth)[0];
    for (const t of [document, document.body, v, v && v.parentElement])
      if (t) for (const n of ['pointermove', 'mousemove']) t.dispatchEvent(new MouseEvent(n, { bubbles: true, clientX: 200, clientY: 200 }));
    await wait(450);
  };

  // a player's settings rows (Quality Auto, Playback speed Normal, Subtitles Off...): never a server or a language
  const settingRow = /^(quality|audio|subtitles?|subtitles\/cc|captions?|cc|speed|playback( speed| settings)?|ambient( mode)?|more|settings|aspect ratio|loop|autoplay|sleep timer|subtitle settings|download|watch party|connection|source connection)\b/i;
  // 1) choices already on screen: a group of 2+ siblings that say server / source / mirror
  const named = /\b(servers?|sources?|mirrors?|providers?)\b/i;
  const meta = e => String(e.className && e.className.baseVal === undefined ? e.className : '') + ' ' + e.id + ' ' + [...e.attributes].filter(a => /^data-/.test(a.name)).map(a => a.name + a.value).join(' ');
  const onScreen = () => {
    const all = [...document.querySelectorAll(ENTRY + ',span,div')].filter(e => {
      const t = label(e);
      // not a menu's own row that only says what it opens (a player's "Server" and "Provider" rows)
      if (t.length < 2 || t.length > 28 || /^(servers?|sources?|mirrors?|providers?|episodes?|seasons?)$/i.test(t) || settingRow.test(t)) return false;
      const r = e.getBoundingClientRect();
      if (r.width < 10 || r.height < 10 || r.width > 420 || !leaf(e)) return false;
      return /^(server|source|mirror|provider|player|embed)\b/i.test(t) || /\bserver$|^backup\b/i.test(t) || named.test(meta(e));
    });
    const g = new Map();
    for (const e of all) { const p = e.parentElement; if (!g.has(p)) g.set(p, []); g.get(p).push(e); }
    let out = [];
    for (const v of g.values()) if (v.length >= 2) out = out.concat(v);
    return out.slice(0, 12).map(e => ({ label: label(e), on: isOn(e), el: e }));
  };

  // The current entry often just has a different class from the rest (Tailwind sites): mark the odd one out
  const markOdd = list => {
    const cls = list.map(x => String(x.el.className)), n = new Map();
    cls.forEach(c => n.set(c, (n.get(c) || 0) + 1));
    const odd = list.filter((x, i) => n.get(cls[i]) === 1);
    if (list.length >= 3 && odd.length === 1 && !list.some(x => x.on)) odd[0].on = true;
    return list;
  };

  // 1b) a "Server(s)" or "Quality" heading with entries under it, even inside a popup that is hidden right now
  //     (hidden entries can still be pressed from script)
  const headRe = /^(servers?|sources?|mirrors?|providers?)(\s*[·:(-]?\s*\d+\)?)?$/i, qualRe = /^(quality|qualities|resolution)$/i;
  // AUDIO (a language list: English, Hindi...) is its own group; SUBTITLES only marks where the audio list ends
  // (not a plain "Language" heading: that is often the site's own language switcher, whose links leave the page)
  const audioHeadRe = /^(audio|audio languages?|audio tracks?|dubs?)$/i, subsHeadRe = /^(subtitles?|captions?|cc|languages?)$/i;
  // Text of an entry from its leaf pieces, so "1080p" + "Full HD" reads "1080p Full HD" (works while hidden)
  const textOf = e => [...e.querySelectorAll('*')].filter(c => !c.children.length).map(c => (c.textContent || '').trim()).filter(Boolean).join(' ') || (e.textContent || '').trim();
  // Just the name of an entry ("Lavender" of "Lavender No stream found")
  const firstText = e => [...e.querySelectorAll('*')].filter(c => !c.children.length).map(c => (c.textContent || '').trim()).find(Boolean) || (e.textContent || '').trim();
  // A server's or language's name: its first piece that is not a badge, a number or a ping ("Theia" of "4K Theia", "Spectrum" of
  // "01 Spectrum", "Eren" of "Eren Main 4K 404 ms")
  const badge = /^(4k|uhd|fhd|hd|sd|hq|cam|new|hot|beta|main|backup|stable|multilang|multi-?(lang|audio)|available|unavailable|connecting…?|not checked|up to 4k|didn't play|no details|no data|measuring speed|\d+(\.\d+)?\s*mbps|waiting|found|ready|switch|playing|\d{1,3}|\d+\s*ms|\d{3,4}p|…|\.\.\.)$/i;
  const nameOf = e => {
    const p = [...e.querySelectorAll('*')].filter(c => !c.children.length && !c.closest('[aria-hidden=true]')).map(c => (c.textContent || '').trim()).filter(t => t && /[\p{L}\p{N}]/u.test(t));
    // without a flag or an icon in front ("🇺🇸Miami")
    return (p.find(t => !badge.test(t)) || p[0] || (e.textContent || '').trim()).replace(/^[\p{Extended_Pictographic}\p{Regional_Indicator}\uFE0F\u200d\s]+|[\p{Extended_Pictographic}\p{Regional_Indicator}\uFE0F\u200d\s]+$/gu, '');
  };
  // Elements that are on screen now: a menu that only becomes visible (already in the page) shows up as "new" against this
  const shownSet = () => new Set([...document.getElementsByTagName('*')].filter(e => e.getClientRects().length));
  const fresh = before => [...document.getElementsByTagName('*')].filter(e => !before.has(e) && e.getClientRects().length);
  // A player's own button, not the site's: not in its navigation or a link, and in a box that holds a video about its size
  // (a site's sidebar "Settings" opened the site's settings page and left the player)
  const playerish = b => {
    if (b.closest('nav,aside,header,footer,[role=navigation],a[href]')) return false;
    const v = [...document.querySelectorAll('video')].sort((a, c) => c.clientWidth - a.clientWidth)[0];
    if (!v) return false;
    const q = v.getBoundingClientRect();
    for (let n = b.parentElement; n && n !== document.body && n !== document.documentElement; n = n.parentElement)
      if (n.contains(v)) { const r = n.getBoundingClientRect(); return r.width * r.height <= Math.max(q.width * q.height * 3, 1); }
    return false;
  };
  const headed = () => {
    const out = { s: [], q: [], a: [] };
    const heads = [...document.querySelectorAll('*')].filter(h => {
      if (h.children.length > 1 || h.closest(optSel)) return false;
      const t = (h.textContent || '').trim();
      return headRe.test(t) || qualRe.test(t) || audioHeadRe.test(t) || subsHeadRe.test(t);
    });
    for (const h of heads) {
      const t = (h.textContent || '').trim();
      const kind = headRe.test(t) ? 's' : qualRe.test(t) ? 'q' : audioHeadRe.test(t) ? 'a' : '';
      if (!kind || out[kind].length) continue;
      // the other lists' headings (not this heading's own wrapper or inner element, which match the same word)
      const others = heads.filter(o => o !== h && !o.contains(h) && !h.contains(o));
      const after = (a, b) => !!(a.compareDocumentPosition(b) & 4);   // b comes after a
      for (let c = h.parentElement, i = 0; c && i < 3; c = c.parentElement, i++) {
        // A box that also holds another list's heading (Quality and Server side by side, or one under the other): only what
        // sits between this heading and the next one. With just "Auto" under Quality (an adaptive stream) the whole box used
        // to be read, Auto plus every server, as qualities
        const shared = others.filter(o => c.contains(o)), next = shared.find(o => after(h, o));
        const mine = e => !shared.length || (after(h, e) && (!next || after(e, next)));
        // an audio box can hold its subtitle buttons too ("External subtitles", "Upload", "Subtitle style"): languages only, no links
        // (not the icon buttons beside each entry: a Favorite star, a pin)
        const opts = [...c.querySelectorAll(optSel)].filter(e => leaf(e) && !e.contains(h) && mine(e) && !(kind === 'a' && (e.matches('a[href]') || /subtitle|caption|upload|style|sync|appearance|customi[sz]e|search|^off$|^none$/i.test(textOf(e))))
          && nameOf(e) && !junk.test(e.getAttribute('aria-label') || ''));
        // a quality reads whole ("1080p Full HD"); a server or language by its name only ("Vexon" of "Vexon Ready", "Hindi" of "Hindi BigBang")
        const names = opts.map(kind === 'q' ? textOf : nameOf);
        if (opts.length >= 2 && names.every(n => n.length >= 1 && n.length <= 30 && !junk.test(n)) && new Set(names).size > 1) {
          const seen = {};
          out[kind] = markOdd(opts.slice(0, 24).map((e, j) => { const c = seen[names[j]] = (seen[names[j]] || 0) + 1; return { label: c > 1 ? names[j] + ' #' + c : names[j], on: isOn(e), el: e }; }));
          break;
        }
      }
    }
    return out;
  };

  // 1c) native <select> dropdowns: custom-styled players (anime sites especially) keep their real choices in <select>s behind the pretty ones.
  //     AUDIO / LANGUAGE (sub, dub) is its own group ('a'): the language is picked first, then the server (whose list changes with it)
  const capRe = /^(audio|languages?|lang|servers?|sources?|mirrors?|providers?|quality|qualities|resolution)\b/i;
  const audioWords = /^(sub(bed|s)?|dub(bed|s)?|raw|soft-?sub|hard-?sub|multi(-audio)?|original)$/i;
  const caps = root => [...root.querySelectorAll('*')].filter(e => e.children.length <= 1 && !e.closest('select,option') && (e.textContent || '').trim().length < 24 && capRe.test((e.textContent || '').trim()));
  const kindOf = hint => /audio|lang|dub/i.test(hint) ? 'a' : /server|source|mirror|provider/i.test(hint) ? 's' : /quality|resolution/i.test(hint) ? 'q' : '';
  const inPlayer = sel => {
    const v = [...document.querySelectorAll('video')].sort((a, b) => b.clientWidth - a.clientWidth)[0];
    if (!v) return false;
    const q = v.getBoundingClientRect();
    for (let n = sel.parentElement; n && n !== document.body && n !== document.documentElement; n = n.parentElement)
      if (n.contains(v)) { const r = n.getBoundingClientRect(); return r.width * r.height <= Math.max(q.width * q.height * 3, 1); }
    return false;
  };
  const selects = () => {
    const out = { s: [], a: [], q: [] };
    const all = [...document.querySelectorAll('select')].filter(x => x.options.length >= 2 && x.options.length <= 40);
    for (const sel of all) {
      const names = [...sel.options].map(o => (o.textContent || '').trim());
      if (names.some(n => !n || n.length > 40)) continue;
      // episode ranges, page numbers, years: not a server or language. (The dash is escaped: ",-–" was a range that matched
      // nearly every letter, so dropdowns like Sub / Dub or Vidstream / Mp4upload were skipped as "numbers")
      if (names.every(n => /^[\d\s.,\-–]+$/.test(n))) continue;
      // nor the seasons ("Season 1" .. "Season 5"), whatever caption sits near it
      if (names.every(n => /^(season|s)\s*\d+/i.test(n)) || /season/i.test(sel.getAttribute('aria-label') || sel.name || '')) continue;
      let hint = [sel.getAttribute('aria-label'), sel.name, sel.id].join(' ');
      let kind = kindOf(hint);
      const lab = !kind && sel.id && document.querySelector('label[for="' + CSS.escape(sel.id) + '"]');
      if (lab) { hint += ' ' + (lab.textContent || ''); kind = kindOf(lab.textContent || ''); }
      // captions in a row above the dropdowns (AUDIO, SERVER (6)): the n-th caption names the n-th dropdown
      for (let a = sel.parentElement, i = 0; !kind && a && i < 6; a = a.parentElement, i++) {
        const sels = [...a.querySelectorAll('select')].filter(x => x.options.length >= 2), cs = caps(a);
        if (sels.length >= 2 && cs.length === sels.length) { hint = (cs[sels.indexOf(sel)].textContent || '').trim(); kind = kindOf(hint); }
        else if (sels.length === 1 && cs.length && i < 3) { hint = ((cs.filter(c => c.compareDocumentPosition(sel) & 4).pop() || cs[0]).textContent || '').trim(); kind = kindOf(hint); }
      }
      if (!kind && names.every(n => audioWords.test(n))) kind = 'a';
      // a site's own language switcher is not the video's audio list: in the site's header/nav, or named only
      // "language" outside the player, it changes the site's pages, not this stream's audio
      if (!inPlayer(sel) && sel.closest('header,nav,[role=navigation]')) continue;
      if (kind === 'a' && !inPlayer(sel) && !/audio|dub/i.test(hint) && /lang/i.test(hint)) continue;
      if (kind) out[kind] = out[kind].concat(names.map((n, i) => ({ label: n, on: sel.selectedIndex === i, sel, idx: i })));
    }
    return out;
  };

  // 1d) ARIA comboboxes (the phone layout of the same players): a button that says what it picks (aria-label "Language", "Server")
  //     and opens a listbox only when pressed: open it, read the options, close it again
  const shown = e => { const r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; };
  const visibleOptions = () => [...document.querySelectorAll('[role=option],[role=menuitem],[role=menuitemradio]')].filter(shown);
  const picked = e => e.getAttribute('aria-selected') === 'true' || e.getAttribute('aria-checked') === 'true' || e.getAttribute('data-state') === 'checked' || e.hasAttribute('data-selected') || /\b(selected|active|current)\b/i.test(String(e.className));
  const comboBtn = kind => [...document.querySelectorAll('[role=combobox],button[aria-haspopup=listbox],button[aria-haspopup=menu],button[aria-haspopup=true]')].find(b => {
    if (!shown(b) || kindOf(b.getAttribute('aria-label') || '') !== kind) return false;
    // a "Language" combobox outside the player is the site's own switcher, not the video's audio list
    return kind !== 'a' || /audio|dub/i.test(b.getAttribute('aria-label') || '') || playerish(b);
  });
  const closeList = async b => {
    for (const t of [document.activeElement, document, document.body]) if (t) t.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true }));
    await wait(120);
    if (visibleOptions().length) { click(b); await wait(150); }
  };
  const combos = async () => {
    const out = { s: [], a: [], q: [] };
    for (const kind of ['a', 's']) {   // not quality: AnantPlayer picks it, and opening that menu shows on screen
      let b = comboBtn(kind);
      if (!b && document.querySelector('video')) { await wake(); b = comboBtn(kind); }   // the player's controls hide after a few seconds
      if (!b) continue;
      const before = new Set(visibleOptions());
      click(b);
      await wait(350);
      const opts = visibleOptions().filter(o => !before.has(o));
      const names = opts.map(textOf);
      const now = firstText(b);
      if (opts.length >= 2 && names.every(n => n.length >= 1 && n.length <= 40)) out[kind] = opts.map((o, i) => ({ label: nameOf(o), on: picked(o) || names[i] === now, combo: b }));
      await closeList(b);
    }
    return out;
  };

  // 1e) Sub / Dub as buttons or tabs side by side (SUB | DUB)
  const audioToggles = () => {
    const all = [...document.querySelectorAll(ENTRY)].filter(e => leaf(e) && shown(e) && audioWords.test(label(e).replace(/\s*\(.*\)$/, '')));
    const g = new Map();
    for (const e of all) { const p = e.parentElement; if (!g.has(p)) g.set(p, []); g.get(p).push(e); }
    for (const v of g.values()) if (v.length >= 2) return v.map(e => ({ label: label(e), on: isOn(e) || e.getAttribute('aria-pressed') === 'true', el: e }));
    return [];
  };

  // 1f) <details> dropdowns: the summary says the current pick, the buttons inside are the choices (7Movies: Direct / Embed, then
  //     BigBang, Vexon...). Pressed from script while closed. A mode list (Direct / Embed) is not a server list
  const detailsList = () => {
    const lists = [];
    for (const d of document.querySelectorAll('details')) {
      const opts = [...d.querySelectorAll(optSel)].filter(e => leaf(e) && !e.closest('summary')), names = opts.map(textOf);
      const now = ((d.querySelector('summary') || {}).textContent || '').trim();
      if (opts.length < 2 || !names.includes(now) || names.some(n => !n || n.length > 30 || junk.test(n)) || names.every(n => /^(direct|embed|iframe|auto)$/i.test(n))) continue;
      lists.push(names.map((n, i) => ({ label: n, on: n === now, el: opts[i] })));
    }
    return lists.sort((a, b) => b.length - a.length)[0] || [];
  };

  // A real list names its entries apart: a pair of "10"s (the player's skip buttons, drawn again) is not a server list
  const distinct = l => l.length >= 2 && new Set(l.map(x => x.label)).size === l.length && !l.every(x => /^([+-]\d+|\d+\s*s(ec)?)$/i.test(x.label))
    && !l.some(x => /^(home|movies|tv( shows)?|series|search|skip intro|watch options|log ?in|sign (in|up)|my list|discord|telegram)$/i.test(x.label));

  // 2) a button called Servers / Sources that opens a menu: open it, read the entries, close it again
  const openers = () => [...document.querySelectorAll(ENTRY)].filter(b => {
    const say = [b.getAttribute('aria-label'), b.title, label(b)].map(x => (x || '').trim());
    // "Servers", "Select Direct Server", or a pill that names the current one ("Server: Jett, 1080p. Change server")
    return say.some(t => /^(servers?|sources?|mirrors?|(change|select)( \w+)? (server|source))$/i.test(t)) || /^(server|source):/i.test(say[0])
      || /^(server|source)\b.*\bchange (server|source)$/i.test(say[0]) || /^(server|source) ·/i.test(say[1]);
  });
  const entries = added => added.filter(e => e.matches(optSel) && leaf(e)).filter(e => {
    const t = nameOf(e);
    // not the menu's own header or back row ("Servers", "Audio"), nor a guided tour's buttons
    return t.length >= 1 && t.length <= 30 && !junk.test(t) && !junk.test(e.getAttribute('aria-label') || '') && !/^(servers?|sources?|audio|languages?|episodes?|seasons?|skip tour|next|previous)$/i.test(t) && !/^(more|show|load) (servers?|sources?)\b/i.test(textOf(e)) && !e.matches('[role=tab]') && !settingRow.test(textOf(e)) && !/tour/i.test(String(e.className));
  });
  const closeMenu = (added, op) => {
    const x = added.find(e => /close|dismiss|cancel/i.test(e.getAttribute('aria-label') || e.title || ''));
    click(x || op);
  };
  const viaMenu = async () => {
    let ops = openers();
    if (!ops.length) { await wake(); ops = openers(); }
    for (const op of ops) {
      const before = shownSet();
      click(op);
      // the panel may slide in after the player redraws its own controls: look again a moment later
      let added = [], list = [];
      for (let i = 0; i < 3 && !distinct(list); i++) {
        await wait(i ? 500 : 700);
        added = fresh(before);
        // a first-run guide in place of the menu (Lightflix): skip it, then open the menu again
        const tour = added.find(e => e.matches('button,[role=button]') && /^skip( the)? (tour|guide|tutorial)$/i.test(label(e) || e.textContent.trim()));
        if (tour) { click(tour); await wait(400); click(op); await wait(700); added = fresh(before); }
        list = entries(added).slice(0, 24).map(e => ({ label: nameOf(e), on: isOn(e), menu: true }));
        const hs = headed().s;
        if (distinct(hs)) list = hs.map(x => ({ label: x.label, on: x.on, menu: true }));
        const seen = {};
        list.forEach(x => { const n = seen[x.label] = (seen[x.label] || 0) + 1; if (n > 1) x.label += ' #' + n; });
      }
      closeMenu(added, op);
      if (distinct(list)) return list;
    }
    return [];
  };
  // 2c) languages a player draws only once its "Audio" / "Audio & Subtitles" button is pressed (vidrift): open, read, close with Escape
  //     (the entries stay in the page, so a pick presses them like any other)
  const viaAudio = async () => {
    const op = [...document.querySelectorAll(ENTRY)].find(b => ([b.getAttribute('aria-label'), b.title, b.textContent].some(t => /^audio( (&|and) subtitles| languages?| tracks?)?$/i.test((t || '').trim()))
      || /^audio$/i.test(firstText(b))) && playerish(b));
    if (!op) return [];
    const before = shownSet();
    click(op);
    await wait(600);
    let a = headed().a;
    // a settings row ("Audio  English") that swaps the panel to the languages: the entries that came on screen
    if (a.length < 2) { const l = entries(fresh(before)).map(e => ({ label: nameOf(e), on: isOn(e), el: e })); if (distinct(l) && l.length <= 24) a = l; }
    for (const t of [document.activeElement, document, document.body]) if (t) t.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true }));
    return a;
  };
  // 2b) Servers hide one level deeper: a Settings button opens a menu with a "Source" / "Server" row, which opens the list
  const settingsBtns = () => [...document.querySelectorAll(ENTRY)].filter(b => /^(settings?|options?|more options|menu|playback settings|player settings)$/i.test((b.getAttribute('aria-label') || b.title || label(b)).trim()) && playerish(b));
  const ownText = e => { const w = document.createTreeWalker(e, NodeFilter.SHOW_TEXT); for (let n; (n = w.nextNode());) { const t = n.textContent.trim(); if (t) return t; } return ''; };
  const sourceRow = added => added.find(e => e.matches(optSel) && (/^(servers?|sources?)$/i.test(firstText(e)) || /^(servers?|sources?)$/i.test(ownText(e)) || /^(servers?|sources?)\b/i.test(textOf(e)) || /^(server|source)\b/i.test(e.getAttribute('aria-label') || '')));
  // The site may already have the Settings menu open (some keep it open after a pick): then use it instead of clicking again
  const openRow = () => [...document.querySelectorAll(optSel)].find(e => /^(servers?|sources?)$/i.test(firstText(e)) && e.closest('[role=dialog],[role=menu]'));
  const sourceList = before => {
    const dlg = [...document.querySelectorAll('[role=dialog],[role=menu],[role=listbox],[role=group],[aria-label]')].reverse().find(d => !d.matches(optSel) && /server|source/i.test(d.getAttribute('aria-label') || '') && d.getClientRects().length);
    // no labelled dialog: what came on screen once the row was pressed (the whole page held Skip Intro, Next and the like)
    return entries(dlg ? [...dlg.querySelectorAll('*')] : before ? fresh(before) : []);
  };
  const viaSettings = async () => {
    let ops = settingsBtns();
    if (!ops.length) { await wake(); ops = settingsBtns(); }
    for (const op of ops) {
      const before = shownSet();
      let row = openRow(), added = [];
      if (!row) {
        click(op);
        await wait(700);
        added = fresh(before);
        row = sourceRow(added);
      }
      let list = [];
      if (row) { const b2 = shownSet(); click(row); await wait(700); list = sourceList(b2); }
      const names = list.map(nameOf), marks = list.map(isOn);
      closeMenu(added, op);
      if (list.length >= 2) return names.slice(0, 24).map((n, i) => ({ label: n, on: marks[i], settings: true }));
    }
    return [];
  };
  // Press a listed choice (a menu has to be opened again first, then the entry with that label is pressed)
  const choose = (sel, idx) => {
    // the way a user's pick reaches React and friends: set through the native setter, then fire input and change
    const set = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value').set;
    set.call(sel, sel.options[idx].value);
    sel.dispatchEvent(new Event('input', { bubbles: true }));
    sel.dispatchEvent(new Event('change', { bubbles: true }));
  };
  const press = async it => {
    if (it.combo) {
      const b = document.contains(it.combo) ? it.combo : comboBtn(it.kind);
      if (!b) return;
      click(b);
      await wait(450);
      const t = visibleOptions().find(o => nameOf(o) === it.label || textOf(o) === it.label);
      if (t) click(t); else await closeList(b);
      return;
    }
    if (it.sel) {
      if (!document.contains(it.sel)) { const fresh = selects()[it.kind].find(x => x.label === it.label); if (fresh) choose(fresh.sel, fresh.idx); }
      else choose(it.sel, it.idx);
      return;
    }
    if (it.el && document.contains(it.el)) { click(it.el); return; }
    // The page re-drew its list while it was paused: find the entry again by its name
    if (it.el) {
      const fresh = (it.kind === 'a' ? headed().a.concat(audioToggles()) : headed()[it.kind === 'q' ? 'q' : 's'].concat(it.kind === 's' ? detailsList() : [])).find(x => x.label === it.label);
      if (fresh) { click(fresh.el); return; }
    }
    if (it.settings) {
      let op = settingsBtns()[0];
      if (!op) { await wake(); op = settingsBtns()[0]; }
      if (!op) return;
      const before = new Set(document.getElementsByTagName('*'));
      let row = openRow();
      if (!row) {
        click(op);
        await wait(700);
        row = sourceRow([...document.getElementsByTagName('*')].filter(e => !before.has(e)));
      }
      if (!row) return;
      const b2 = shownSet();
      click(row);
      await wait(700);
      const t = sourceList(b2).find(e => nameOf(e) === it.label);
      if (t) click(t);
      return;
    }
    if (!it.menu) return;
    let op = openers()[0];
    if (!op) { await wake(); op = openers()[0]; }
    if (!op) return;
    click(op);
    await wait(700);
    const m = /^(.*) #(\d+)$/.exec(it.label), base = m ? m[1] : it.label;
    const t = [...document.querySelectorAll(optSel)].filter(e => leaf(e) && nameOf(e) === base)[m ? +m[2] - 1 : 0];
    if (t) click(t);
  };

  // Some sites hide their stream behind URLs with no .m3u8 in them: watch what the page downloads and
  // recognise a playlist by its first bytes, then tell the app
  const report = (url, dash) => {
    try {
      const u = new URL(url, location.href);
      window.AnantPlay && AnantPlay.stream(u.href, !!dash, location.href, u.origin !== location.origin ? location.origin : '');
    } catch (e) { }
  };
  const sniff = (url, head) => {
    if (/^\s*#EXTM3U/.test(head)) report(url, false);
    else if (/^\s*(<\?xml[^>]*>\s*)?<MPD[\s>]/.test(head)) report(url, true);
  };
  // The watch goes in before the page's scripts run: players often keep their own copy of fetch from the start.
  // A few sites check, as they start, that fetch and friends are the browser's own and refuse to run otherwise
  // (checked from a fresh frame): there it goes in once the start-up scripts have run. Which sites: the title-links source's
  // "@late" list (host names without the ending), which the app puts in window.__apLate before this script.
  const strict = (window.__apLate || []).some(h => (location.hostname.toLowerCase() + '.').includes('.' + h + '.') || location.hostname.toLowerCase().startsWith(h + '.'));
  const hook = () => {
  try {
    const xo = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function open() {
      this.addEventListener('load', () => {
        try {
          const t = this.responseType;
          if (t === '' || t === 'text') sniff(this.responseURL, String(this.responseText).slice(0, 64));
          else if (t === 'arraybuffer' && this.response && this.response.byteLength < 4e6) sniff(this.responseURL, new TextDecoder().decode(new Uint8Array(this.response, 0, 32)));
          // a player that asks for its playlist as a Blob (then reads it itself)
          else if (t === 'blob' && this.response && this.response.size < 4e6 && this.response.slice) { const u = this.responseURL; this.response.slice(0, 32).text().then(h => sniff(u, h)).catch(() => { }); }
        } catch (e) { }
      });
      return xo.apply(this, arguments);
    };
    const fo = window.fetch;
    window.fetch = function fetch() {
      const p = fo.apply(this, arguments);
      p.then(r => {
        const ct = r.headers.get('content-type') || '', len = +(r.headers.get('content-length') || 0);
        // the server says what it is ("audio/mpegurl", "application/vnd.apple.mpegurl", "application/dash+xml"): no need to read it.
        // Before, the "audio" in audio/mpegurl hid those playlists, and a site that served one under a plain address stayed in its own player
        if (/mpegurl/i.test(ct)) { report(r.url, false); return; }
        if (/dash\+xml/i.test(ct)) { report(r.url, true); return; }
        if (/video|audio|image|font|css|javascript/i.test(ct) || len > 4e6 || !r.body) return;
        const rd = r.clone().body.getReader();
        rd.read().then(c => { rd.cancel(); if (c.value) sniff(r.url, new TextDecoder().decode(c.value.slice(0, 32))); }).catch(() => { });
      }).catch(() => { });
      return p;
    };
  } catch (e) { }
  };
  if (strict && document.readyState === 'loading') addEventListener('DOMContentLoaded', hook, { once: true }); else hook();

  // A page whose <video> plays a plain file (MP4, WebM, MKV: no playlist goes by, and its address may have no extension at all):
  // once it has played a few seconds and is long enough to be the film (over 10 minutes, or live), the app takes that address.
  // A video fed by the page's script (blob:, MediaSource) says nothing here: its playlist was caught above
  const filesTold = new Set();
  addEventListener('timeupdate', e => {
    try {
      const v = e.target;
      if (!(v instanceof HTMLVideoElement) || v.currentTime < 2) return;
      const src = v.currentSrc || v.src || '';
      if (!/^https?:/i.test(src) || filesTold.has(src) || /\.(m3u8|mpd)(\?|#|$)/i.test(src)) return;
      if (!(v.duration > 600 || v.duration === Infinity)) return;
      filesTold.add(src);
      window.AnantPlay && AnantPlay.file && AnantPlay.file(src, location.href, new URL(src).origin !== location.origin ? location.origin : '');
    } catch (err) { }
  }, true);

  // An episode in the page's own list: the season first (a <select>, tab or button that says "Season 2" / "S2"), then the entry
  // that says 3 / "Ep 3" / "Episode 3 - Name" (or carries data-episode / data-number 3) among 3+ such entries under one parent
  const seasonRe = n => new RegExp('^(season|s)\\s*0*' + n + '(?![0-9])', 'i');
  // also "Season 1 · Episode 3" under the episode's name
  const epAny = /^((play|reveal)\s+)?(season\s*\d+\s*[·•|,-]\s*)?(e|ep|eps|episode)?\.?\s*\d{1,4}(?![0-9])/i;
  const epRe = n => new RegExp('^((play|reveal)\\s+)?(season\\s*\\d+\\s*[·•|,-]\\s*)?(e|ep|eps|episode)?\\.?\\s*0*' + n + '(?![0-9])(?!\\s*(min|mins|h|sec|views?|st|nd|rd|th)\\b)', 'i');
  const epNum = e => e.getAttribute('data-episode') || e.getAttribute('data-number') || e.getAttribute('data-ep');
  // A list that sits behind a button (a player's own Episodes menu, P-Stream): press "Episodes", and when the season shown is not
  // the one wanted, press the season's own button too (it opens the list of seasons)
  const shownBtn = re => [...document.querySelectorAll(ENTRY)].find(b => {
    const r = b.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && re.test((label(b) || b.getAttribute('aria-label') || b.title || '').trim());
  });
  // a "Choose a season" dropdown (its label says the season shown: "Season 2 3 / 9")
  const seasonMenu = () => [...document.querySelectorAll('button[aria-haspopup],[role=combobox],button[aria-label]')].find(b => {
    const r = b.getBoundingClientRect();
    return r.width > 0 && (b.matches('[aria-haspopup],[role=combobox]') ? /season/i.test((b.getAttribute('aria-label') || '') + ' ' + label(b)) : /^(choose|select|change) season$/i.test(b.getAttribute('aria-label')));
  });
  const epSig = () => [...document.querySelectorAll('a,button,li,[role=button],[role=option],[data-episode]')].filter(x => x.getClientRects().length && epAny.test(label(x))).slice(0, 8).map(x => label(x).slice(0, 40)).join('|');
  const settle = async before => {
    let last = before, still = 0;
    for (let i = 0; i < 24; i++) {
      await wait(300);
      const now = epSig();
      if (now !== before && now === last) { if (++still >= 3) return; } else still = 0;
      last = now;
    }
  };
  // a season control says "Season 2" in its own text or in its first piece ("Season 2" + "13" episodes read "Season 213")
  const saysSeason = (x, s) => seasonRe(s).test(label(x)) || seasonRe(s).test(firstText(x));
  const seasonPick = async s => {
    // a visible dropdown first: a hidden one may drive nothing on screen (a site kept an unused copy of its season list)
    const sels = [...document.querySelectorAll('select')].filter(x => [...x.options].some(o => seasonRe(s).test(o.text.trim())));
    const sel = sels.find(x => x.getClientRects().length && !x.closest('[hidden]')) || sels[0];
    // buttons, tabs, and the plain clickable boxes some sites draw (cheap text test first: this looks at every div)
    const pills = [...document.querySelectorAll(ENTRY + ',div,span')].filter(x => {
      const t = x.textContent || '';
      return t.length < 40 && /\bs(eason)?\s*\d/i.test(t) && x.getClientRects().length && leaf(x) && !x.matches('[aria-haspopup],[role=combobox]')
        && label(x).length < 40 && saysSeason(x, s) && (x.matches('button,a,li,[role]') || (x.childElementCount <= 3 && getComputedStyle(x).cursor === 'pointer'));
    });
    if (sel && (sel.getClientRects().length || !pills.length)) {
      const i = [...sel.options].findIndex(o => seasonRe(s).test(o.text.trim()));
      if (sel.selectedIndex !== i) { const b = epSig(); choose(sel, i); await settle(b); }
      return true;
    }
    const m = seasonMenu();
    if (m && saysSeason(m, s)) return true;   // already showing that season
    const b = pills.sort((x, y) => x.childElementCount - y.childElementCount)[0];
    if (b) { if (!isOn(b)) { const before = epSig(); click(b); await settle(before); } return true; }
    return false;
  };
  const episodeHit = n => {
    // its own text, or a piece of it: "E3 · 53 min" under the episode's name
    const pieces = x => [label(x), x.getAttribute('aria-label') || ''].concat([...x.querySelectorAll('*')].filter(c => !c.children.length).map(c => (c.textContent || '').trim()).filter(t => t && t.length < 40));
    let all = [...document.querySelectorAll(ENTRY + ',article,[data-episode],[data-number],[data-ep]')].filter(x => {
      if (x.matches('[data-season]') || x.closest('[aria-label=Seasons i],[aria-label="Choose season" i]') || (/\bseason\b/i.test(label(x)) && !/\bepisode\b|\bep?\s*\d/i.test(label(x)))) return false;
      const t = label(x) || x.getAttribute('aria-label');
      return epNum(x) !== null || (t && t.length < 400 && pieces(x).some(p => epAny.test(p)));
    });
    const seen = all.filter(x => x.getClientRects().length);
    if (seen.length >= 3) all = seen;
    // 3+ entries under one parent; a row that wraps each entry with its own icons (P-Stream) puts them a level or two further apart
    for (let depth = 1; depth <= 6; depth++) {   // the closest grouping wins
      const g = new Map();
      for (const x of all) {
        let p = x;
        for (let i = 0; i < depth && p; i++) p = p.parentElement;
        if (!g.has(p)) g.set(p, []);
        g.get(p).push(x);
      }
      for (const v of g.values()) {
        if (v.length < 3) continue;
        const hit = v.find(x => +epNum(x) === n) || v.find(x => pieces(x).some(p => epRe(n).test(p)));
        if (hit) {
          // a row that only expands its description, or a wrapper: its link (or button) is what goes to the episode
          if (hit.matches('button[aria-expanded][aria-controls]')) { const a = hit.parentElement && hit.parentElement.querySelector('a[href]'); if (a) return a; }
          if (!hit.matches('a,button,[role=button],[role=option]')) return hit.querySelector('a[href]') || hit.querySelector('button,[role=button]') || hit;
          return hit;
        }
      }
    }
    return null;
  };
  const pickEpisode = async (s, n) => {
    let opened = false, seasonDone = s <= 0;   // the season is chosen once; after that only its episodes are waited for
    // a player draws its Episodes button once it has found a source, and its menu a moment after that: keep looking (~15 s)
    for (let misses = 0, tries = 0; misses < 36 && tries < 45; tries++) {
      let seasonOk = seasonDone || await seasonPick(s);
      if (!seasonOk) {
        // the season dropdown: its options may be bare numbers (1, 2, 3) once it is open
        const menu = seasonMenu() || shownBtn(/^season\s*\d+/i) || [...document.querySelectorAll('div,span')].find(x => x.childElementCount <= 3 && (x.textContent || '').length < 24
          && /^season\s*\d+$/i.test((x.textContent || '').trim()) && x.getClientRects().length && getComputedStyle(x).cursor === 'pointer');
        if (menu) {
          const before = epSig();
          click(menu);
          await wait(900);
          const o = visibleOptions().find(x => { const t = textOf(x).trim(); return t === String(s) || seasonRe(s).test(t) || seasonRe(s).test(firstText(x)); });
          if (o) {
            click(o);
            await wait(500);
            const m2 = seasonMenu();
            if (m2 && !saysSeason(m2, s) && visibleOptions().includes(o)) { o.focus(); for (const t of ['keydown', 'keyup']) o.dispatchEvent(new KeyboardEvent(t, { key: 'Enter', code: 'Enter', keyCode: 13, bubbles: true })); }
            await settle(before);
            const m3 = seasonMenu();
            seasonOk = !m3 || saysSeason(m3, s);
          } else seasonOk = await seasonPick(s);
        }
      }
      if (seasonOk) seasonDone = true;
      const hit = seasonOk ? episodeHit(n) : null;
      if (hit) {
        hit.scrollIntoView({ block: 'center' });
        click(hit);
        if (/^reveal episode/i.test(hit.getAttribute('aria-label') || '')) {
          await wait(500);
          const row = hit.closest('li,article') || hit.parentElement, p = row && [...row.querySelectorAll('button,a')].find(x => /^play episode/i.test(x.getAttribute('aria-label') || ''));
          if (p) click(p);
        }
        return true;
      }
      if (opened) { await wait(700); continue; }
      let menu = shownBtn(/^(episodes?|episode list|all episodes|seasons?)$/i);
      if (menu && menu.matches('a[href]') && new URL(menu.href, location.href).pathname !== location.pathname) menu = null;
      if (!menu) { misses++; await wake(); await wait(250); continue; }   // the player may not have drawn its controls yet, or hid them
      click(menu);
      opened = true;
      await wait(1000);
    }
    return false;
  };

  // Start the page's player, as a tap on its Play would (after an episode or Sub / Dub was opened from the app)
  const playRe = /\b(vjs-big-play-button|jw-icon-display|plyr__control--overlaid|play-?(btn|button)|big-?play)\b/i;
  const startPlayer = () => {
    try { if (window.jwplayer && jwplayer().getState && jwplayer().getState() !== 'playing') { jwplayer().play(); return true; } } catch (x) { }
    const area = e => { const r = e.getBoundingClientRect(); return r.width * r.height; };
    const onTop = e => { const r = e.getBoundingClientRect(), x = r.left + r.width / 2, y = r.top + r.height / 2; if (y < 0 || y > innerHeight) return true; const t = document.elementFromPoint(x, y); return !t || e === t || e.contains(t) || t.contains(e); };
    const b = [...document.querySelectorAll(ENTRY + ',div,span')].filter(e => {
      const r = e.getBoundingClientRect();
      if (r.width < 24 || r.height < 24 || r.bottom < 0 || r.top > innerHeight || !onTop(e)) return false;
      return /^play( video)?$/i.test((e.getAttribute('aria-label') || e.title || '').trim()) || playRe.test(String(e.className && e.className.baseVal === undefined ? e.className : ''));
    }).sort((x, y) => area(y) - area(x))[0];
    if (b) { click(b); return true; }
    // a title's page with its own Play / Watch now button (it leads to the player)
    const onWatch = window === top && /\/(watch|play|player)\b/i.test(location.pathname + location.hash);
    const w = onWatch ? null : [...document.querySelectorAll(ENTRY)].filter(e => {
      const r = e.getBoundingClientRect();
      return r.width >= 40 && r.height >= 24 && r.bottom > 0 && r.top < innerHeight * 1.5 && !e.matches('[role=tab]') && onTop(e)
        && /^(\u25B6\s*)?(play|play now|watch|watch now|watch movie|start watching|resume|continue( s\d+\s*:?\s*e\d+)?|from start)$/i.test(nameOf(e) || (e.innerText || '').trim());
    }).sort((x, y) => area(y) - area(x))[0];
    if (w) { click(w); return true; }
    const v = [...document.querySelectorAll('video')].find(x => x.paused && (x.currentSrc || x.src) && area(x) > 20000);
    if (v) { v.play().catch(() => { }); return true; }
    return false;
  };

  // While the stream plays in the app's player the page's own player stays stopped ({fp:'pause', hold}): playing underneath it
  // kept downloading, and back on the page it started again and was handed over again, in a loop. A press on the page (OK, a
  // tap) frees it, and so does the app when it switches a server or episode there (release, play).
  let hold = false;
  document.addEventListener('play', e => { if (hold && e.target instanceof HTMLMediaElement) e.target.pause(); }, true);
  const held = HTMLMediaElement.prototype.play;
  HTMLMediaElement.prototype.play = function () {
    if (!hold) return held.apply(this, arguments);
    this.pause();
    return Promise.reject(new DOMException('Playing in AnantPlayer', 'NotAllowedError'));
  };
  const free = () => { if (!hold) return; hold = false; if (window === top) down({ fp: 'release' }); };
  addEventListener('keydown', e => { if (e.isTrusted && /^(Enter| |MediaPlayPause|MediaPlay)$/.test(e.key)) free(); }, true);
  for (const t of ['pointerdown', 'touchstart']) addEventListener(t, e => { if (e.isTrusted) free(); }, true);

  const up = m => window === top ? (window.AnantPlay && AnantPlay.servers(JSON.stringify(m.items), m.gen | 0)) : parent.postMessage(m, '*');
  const down = m => { for (let i = 0; i < frames.length; i++) try { frames[i].postMessage(m, '*'); } catch (x) { } };
  addEventListener('message', async e => {
    const d = e.data;
    if (!d || typeof d !== 'object' || !d.fp) return;
    if (d.fp === 'pause') { if (d.hold) hold = true; document.querySelectorAll('video,audio').forEach(m => m.pause()); down(d); }
    else if (d.fp === 'release') { hold = false; down(d); }
    else if (d.fp === 'servers') {
      // the top frame looks first, then tells its frames whether to open menus (it found no server list itself) or not
      if (window !== top) down(d);
      const deep = window === top || d.deep !== false;
      const h = headed();
      let ns = selects();
      if (ns.a.length < 2 && ns.s.length < 2 && !(h.a.length >= 2 && h.s.length >= 2) && deep) {   // no <select>s: the phone layout's comboboxes
        const c = await combos();
        ns = { s: ns.s.length >= 2 ? ns.s : c.s, a: ns.a.length >= 2 ? ns.a : c.a, q: ns.q.length ? ns.q : c.q };
      }
      // an AUDIO heading's own list (English, Hindi...) beats a guess from a menu that also holds the subtitle languages
      if (h.a.length >= 2) ns.a = h.a;
      else if (ns.a.length < 2) ns.a = audioToggles();
      if (ns.a.length < 2) ns.a = await viaAudio();
      // a dropdown that is labelled Server / Source is the most reliable list; guessing from the look of buttons comes after it
      let sv = ns.s.length >= 2 ? ns.s : markOdd(onScreen());
      if (!distinct(sv)) sv = h.s;
      if (!distinct(sv)) sv = detailsList();
      if (!distinct(sv) && deep) sv = await viaMenu();
      if (!distinct(sv) && deep) sv = await viaSettings();
      if (!distinct(sv) || (window !== top && d.deep === false)) sv = [];   // the top page already has the server list
      const qs = h.q.length ? h.q : ns.q;
      items = sv.map(x => Object.assign(x, { kind: 's' })).concat(qs.map(x => Object.assign(x, { kind: 'q' })))
        .concat(ns.a.length >= 2 ? ns.a.map(x => Object.assign(x, { kind: 'a' })) : []);
      const tries = d.tries || 0;
      if (window === top && !tries) down({ fp: 'servers', gen: d.gen, deep: sv.length < 2 });   // the frames look once, right away
      // Nothing yet, and the player is in the page itself: one that builds its menus a moment after its stream starts (Bingr) is
      // looked at again, twice, before the app is told the scan is done and hands the stream over (it waits up to 3 s for this).
      // A page whose player is in a frame has nothing to wait for here
      if (window === top && !items.length && tries < 2 && document.querySelector('video')) { await wait(800); postMessage({ fp: 'servers', gen: d.gen, tries: tries + 1 }, '*'); return; }
      // the page always answers, also with nothing: the lists of an earlier scan must not outlive it (their entries are gone)
      if (items.length || window === top) up({ fp: 'reply', gen: d.gen, items: items.map((it, i) => ({ k: fid + ':' + i, label: it.label, on: it.on, kind: it.kind })) });
      if (window === top && window.AnantPlay) AnantPlay.scanDone();
    } else if (d.fp === 'episode') {
      down(d);
      if (await pickEpisode(d.s, d.e) && window.AnantPlay) AnantPlay.episodeFound();
    } else if (d.fp === 'play') {
      hold = false;
      down(d);
      if (window.__apAllowPlay) window.__apAllowPlay();
      startPlayer();
      // back from AnantPlayer turned off: on from where it stopped, once the film itself is loaded (an ad before it is shorter)
      if (d.at > 0) { let n = 0; const t = setInterval(() => { const v = [...document.querySelectorAll('video')].find(x => x.duration > d.at + 5); if (v) v.currentTime = d.at; if (v || ++n > 30) clearInterval(t); }, 1000); }
    } else if (d.fp === 'reply') up(d);
    else if (d.fp === 'click') {
      let it = items.find((_, j) => fid + ':' + j === d.k);
      // a Sub / Dub kept from an earlier look at this page: the list was read again since, so find it by its name
      if (String(d.k).startsWith(fid + ':') && d.kind === 'a' && (!it || it.label !== d.label)) {
        const b = comboBtn('a');
        it = selects().a.find(x => x.label === d.label) || headed().a.find(x => x.label === d.label) || audioToggles().find(x => x.label === d.label) || (b ? { combo: b, kind: 'a', label: d.label } : null);
      }
      if (it) press(it);
      down(d);
    }
  });
})();

// Taps, like Brave's pop-up and overlay layers (top frame only, so ad frames can't report themselves):
//   - the link that was tapped goes to the app, which then knows a pop-up to anywhere else is an ad, and opens this link instead
//   - an invisible layer stretched over most of the page (a click-jack for pop-unders) is made click-through before the tap lands
(() => {
  if (window !== top || window.__fpTaps) return;
  window.__fpTaps = 1;
  const invisible = el => {
    const s = getComputedStyle(el);
    if (+s.opacity < 0.1 || s.visibility === 'hidden') return true;
    const clear = c => /rgba\(.*,\s*0\)$|transparent/.test(c);
    return clear(s.backgroundColor) && s.backgroundImage === 'none' && !(el.innerText || '').trim() && !el.querySelector('img,svg,picture,canvas,video,iframe');
  };
  const layer = el => {
    for (let n = el, i = 0; n && n !== document.body && i < 4; n = n.parentElement, i++) {
      const s = getComputedStyle(n);
      if (s.position !== 'fixed' && s.position !== 'absolute') continue;
      const r = n.getBoundingClientRect();
      if (r.width * r.height < innerWidth * innerHeight * 0.6 || !invisible(n)) continue;
      // A player's own click-catcher sits next to its video: leave those alone
      if (n.parentElement && n.parentElement.querySelector('video,iframe')) return null;
      return n;
    }
    return null;
  };
  const down = e => {
    const l = e.target instanceof Element && layer(e.target);
    if (!l) return;
    l.style.setProperty('pointer-events', 'none', 'important');
    e.stopImmediatePropagation();
  };
  addEventListener('pointerdown', down, true);
  addEventListener('touchstart', down, true);
  addEventListener('click', e => {
    const a = e.target instanceof Element && e.target.closest('a[href]');
    if (a && window.AnantPlay && /^https?:/.test(a.href)) AnantPlay.clicked(a.href);
  }, true);
})();

// Nag pop-ups (top frame): "Join our Discord", "What's new in v1.5", donate, "disable your ad blocker", new domain notices.
// A dialog that says one of those is closed with its own Close / Got it / Later button, or taken away when it has none.
// Only for the first half minute of a page: a dialog the user opens later is theirs.
(() => {
  if (window !== top || window.__fpNag) return;
  window.__fpNag = 1;
  const nag = /discord|telegram|reddit|join (us|our)|what'?s new|good news|issues (are|have been) (fixed|resolved)|is back\b|changelog|release notes|announcement|new update|v\d+\.\d+|donat|support us|patreon|ko-?fi|ad ?block|new domain|bookmark|official (site|domain)|mirror/i;
  const closeWord = /^(got it!?|ok(ay)?|close|dismiss|(maybe )?later|no,? thanks|not now|skip|continue( to site)?|i understand|understood|x|×|✕|✖)$/i;
  const visible = e => { const r = e.getBoundingClientRect(), s = getComputedStyle(e); return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none' && +s.opacity > 0.05; };
  const dialogs = () => [...document.querySelectorAll('[role=dialog],[role=alertdialog],[aria-modal=true],dialog[open],[class*=modal i],[class*=popup i],[class*=dialog i],[class*=announce i],[class*=changelog i]')].filter(d => {
    // never the page itself: <body class="modal-open"> (Bootstrap, while any pop-up is open) matched "modal", and with no
    // Close button to press the whole page was taken away
    if (d === document.body || d === document.documentElement || d.querySelectorAll('*').length > 400) return false;
    if (!visible(d) || d.closest('video') || d.querySelector('video,iframe')) return false;
    const r = d.getBoundingClientRect();
    return r.width * r.height > innerWidth * innerHeight * 0.12 && nag.test((d.innerText || '').slice(0, 2000));
  });
  const sweep = () => {
    // a first-visit picker that only wants a confirmation (a language choice): "Continue to <site>"
    const go = [...document.querySelectorAll('button')].find(b => /^continue to \S+$/i.test((b.innerText || '').trim()) && visible(b));
    if (go) go.click();
    for (const d of dialogs()) {
      const b = [...d.querySelectorAll(window.__fpEntry)].find(x => closeWord.test(((x.innerText || '').trim() || x.getAttribute('aria-label') || x.title || '').trim()) && !/discord|telegram|reddit/i.test(x.href || ''));
      if (b) { b.click(); continue; }
      const box = d.closest('[role=dialog],[aria-modal=true],dialog') || d;
      // nothing to press: hide it, with the dimmed layer behind it, and let the page scroll again (hidden, not removed: a React page
      // whose node was taken from under it threw its whole tree away and went blank)
      const back = box.parentElement && getComputedStyle(box.parentElement).position === 'fixed' ? box.parentElement : box;
      back.style.setProperty('display', 'none', 'important');
      for (const el of [document.documentElement, document.body]) if (el && getComputedStyle(el).overflow === 'hidden') el.style.setProperty('overflow', 'auto', 'important');
    }
  };
  let n = 0;
  const t = setInterval(() => { try { sweep(); } catch (e) { } if (++n > 30) clearInterval(t); }, 1000);
  // Subtitles a page's player has but has not downloaded (most load a file only once captions are turned on in them): its <track>
  // elements and the .vtt / .srt addresses in its settings, with their labels, go to the app so its own player offers them (issue #37)
  const subsSeen = new Set();
  const harvest = () => {
    if (!window.AnantPlay || !AnantPlay.subtitle) return;
    const add = (u, label) => {
      try { u = new URL(u.replace(/\\\//g, '/'), location.href).href; } catch (e) { return; }
      // seek-bar pictures and chapter lists are .vtt files too: never subtitles
      if (!/^https?:/.test(u) || /thumb|sprite|preview|storyboard|chapter|tiles?\b/i.test(u.split('?')[0]) || subsSeen.has(u) || subsSeen.size >= 12) return;
      subsSeen.add(u);
      AnantPlay.subtitle(u, (label || '').trim(), location.href);
    };
    document.querySelectorAll('track[src]').forEach(t => { if (!t.kind || /subtitles|captions/i.test(t.kind)) add(t.getAttribute('src'), t.label || t.srclang); });
    const html = document.documentElement ? document.documentElement.innerHTML : '';
    if (!/\.(vtt|srt)\b/i.test(html)) return;
    // a player's track list: {"file": ".../en.vtt", "label": "English"} (either order, JSON slashes escaped or not)
    for (const m of html.matchAll(/\{[^{}]{0,400}?\.(?:vtt|srt)\b[^{}]{0,400}?\}/gi)) {
      if (/["']?kind["']?\s*:\s*["'](thumbnails|chapters|metadata|descriptions)["']/i.test(m[0])) continue;
      const u = m[0].match(/["']?(?:file|src|url|path)["']?\s*:\s*["']([^"']+?\.(?:vtt|srt)(?:\?[^"']*)?)["']/i);
      const l = m[0].match(/["']?(?:label|lang|language|srclang|name)["']?\s*:\s*["']([^"']{1,40})["']/i);
      if (u) add(u[1], l && l[1]);
    }
    for (const m of html.matchAll(/https?:(?:\\?\/){2}[^"'\s<>()]+?\.(?:vtt|srt)(?:\?[^"'\s<>()]*)?(?=["'\s<>()])/gi)) add(m[0], '');
  };
  let h = 0;
  const ht = setInterval(() => { try { harvest(); } catch (e) { } if (++h > 20) clearInterval(ht); }, 1500);
  document.addEventListener('play', () => { try { harvest(); } catch (e) { } }, true);
  document.addEventListener('DOMContentLoaded', () => { try { harvest(); } catch (e) { } });   // before the stream is handed over (0.7 s after it shows)
})();

// Overlay ads (top frame): an ad script puts its picture in a frame, inside a box fixed over everything at the highest
// z-index there is, added straight to <body> or <html>: fake dialogs ("install this browser to unlock", "I'm not a robot"),
// in-page "notifications". Their hosts change every few days, so no blocklist has them: the box gives them away.
// It is hidden and its frames emptied (their scripts stop) as soon as it shows up, and again whenever the script brings it
// back. Only a box whose frames the script wrote itself (srcdoc, or no address): a consent dialog sits the same way, but
// its frame loads from its provider, and hiding it would leave the page locked behind it. A site's own dialog is part of
// its page and carries no frame, a player is never fixed on top of everything, and the app's own button (#fp-native) is
// left alone.
(() => {
  if (window !== top || window.__fpAds) return;
  window.__fpAds = 1;
  const frames = el => [...el.querySelectorAll('iframe'), ...(el.shadowRoot ? el.shadowRoot.querySelectorAll('iframe') : [])];
  const written = f => f.hasAttribute('srcdoc') || !/^https?:/i.test(f.getAttribute('src') || '');
  const isAd = el => {
    if (!(el instanceof HTMLElement) || el.id.startsWith('fp-')) return false;
    const s = getComputedStyle(el);
    if (s.position !== 'fixed' || !(+s.zIndex >= 2147483000) || s.display === 'none') return false;
    const fs = frames(el);
    return fs.length > 0 && fs.every(written) && !el.querySelector('video');
  };
  const look = el => {
    try {
      if (!isAd(el)) return;
      el.style.setProperty('display', 'none', 'important');
      for (const f of frames(el)) { f.removeAttribute('srcdoc'); f.src = 'about:blank'; }
    } catch (e) { }
  };
  // every 2 s for a box restyled after it was added
  setInterval(() => { for (const p of [document.documentElement, document.body]) if (p) for (const el of p.children) look(el); }, 2000);
  // and at once when added (its style may be set a moment later: look again then). This runs before the page has an
  // <html>, so the document is watched for it, and <html> for <body>, as each one comes.
  const watch = () => { for (const p of [document, document.documentElement, document.body]) if (p) added.observe(p, { childList: true }); };
  const added = new MutationObserver(ms => {
    for (const m of ms) for (const n of m.addedNodes) {
      if (n === document.documentElement || n === document.body) { watch(); continue; }
      look(n);
      setTimeout(() => look(n), 250);
    }
  });
  watch();
})();

// 18+ sites only: confirm the age gate and cookie box, skip the site's ads, start its video, go on to the next one
(() => {
  if (window.__fpPlay) return;
  window.__fpPlay = 1;
  try { if (!(window.AnantPlay && AnantPlay.adultSite && AnantPlay.adultSite())) return; } catch (e) { return; }
  const cls = e => { const c = e.className; return String((c && c.baseVal !== undefined ? c.baseVal : c) || ''); };
  const shown = e => { const r = e.getBoundingClientRect(), s = getComputedStyle(e); return r.width > 0 && r.height > 0 && s.display !== 'none' && s.visibility !== 'hidden' && +s.opacity > 0.05; };
  const deep = window.__fpDeep;
  const allow = () => { try { if (window.__apAllowPlay) window.__apAllowPlay(); } catch (e) { } };
  const adSince = new Map();
  const press = el => {
    for (const t of ['pointerdown', 'mousedown', 'pointerup', 'mouseup'])
      el.dispatchEvent(new (t[0] === 'p' ? PointerEvent : MouseEvent)(t, { bubbles: true, cancelable: true, view: window }));
    if (el.click) el.click();
  };
  const age = () => {
    const cands = deep(window.__fpEntry).filter(e => {
      if (!shown(e)) return false;
      const t = (((e.innerText || e.textContent || '') + ' ' + (e.getAttribute('aria-label') || '')).trim().toLowerCase().replace(/\s+/g, ' '));
      if (!t || t.length > 80 || !/\b18\b/.test(t)) return false;
      if (/under 18|below 18|not 18|minor|exit|leave/.test(t)) return false;
      return /^(i am|i'm|im|ich bin|je suis|soy|ho|tenho)\b[^.]{0,24}\b18\b/.test(t)
        || (/\b18\s*(or older|and older|over|\+|years? old(er)?)\b/.test(t) && /\b(enter|access|continue|confirm|agree)\b/.test(t))
        || /\b(enter|access)\b[^.]{0,30}\b18\b/.test(t);
    });
    const inGate = e => !!e.closest('[role=dialog],[aria-modal=true],dialog,[class*=modal i],[class*=age i],[id*=age i]');
    cands.sort((a, b) => (inGate(a) ? 0 : 1) - (inGate(b) ? 0 : 1));
    if (cands[0]) press(cands[0]);
    return !!cands[0];
  };
  const cookie = () => {
    const boxes = deep('[role=dialog],[role=region],[role=banner],dialog,div,section,aside').filter(e => {
      if (!shown(e)) return false;
      const t = (e.innerText || '');
      return /cookies?/.test(t.toLowerCase()) && t.length < 1200;
    }).sort((a, b) => (a.innerText || '').length - (b.innerText || '').length);
    const box = boxes[0];
    if (!box) return false;
    const hit = deep(window.__fpEntry, box).find(e => {
      if (!shown(e) || e === box) return false;
      const t = (((e.innerText || e.textContent || '') + ' ' + (e.getAttribute('aria-label') || '')).trim().toLowerCase().replace(/\s+/g, ' '));
      if (/custom|manage|preference|setting|decline|reject|more/.test(t)) return false;
      return /^(accept( all| cookies)?|allow( all| cookies)?|i agree|agree( to (all|cookies))?|got it!?|ok(ay)?|understood|i understand|continue|accept & continue|accept and continue)$/.test(t) || /\baccept all\b/.test(t);
    });
    if (hit) press(hit);
    return !!hit;
  };
  const skip = () => {
    for (const v of document.querySelectorAll('video')) {
      const src = v.currentSrc || v.src || '';
      if (!/adtng|vcmdiawe|pre_videos|etahub|adroll|doubleclick|googlesyndication|amazon-adsystem|\/ads?([/?]|$)/i.test(src)) { adSince.delete(v); continue; }
      if (v.duration > 0 && v.currentTime < v.duration - 1) v.currentTime = v.duration - 0.5;
      else if (v.readyState < 3 && !v.paused) {
        if (!adSince.has(v)) adSince.set(v, Date.now());
        else if (Date.now() - adSince.get(v) > 6000) { adSince.delete(v); v.removeAttribute('src'); v.querySelectorAll('source').forEach(s => s.removeAttribute('src')); v.load(); }
      } else adSince.delete(v);
    }
    const hits = deep(window.__fpEntry + ',div,span').filter(e => {
      if (e.disabled || e.getAttribute('aria-disabled') === 'true' || !shown(e)) return false;
      const t = (((e.innerText || e.textContent || '') + ' ' + (e.getAttribute('aria-label') || '')).trim().toLowerCase().replace(/\d+/g, '').replace(/[^a-z ]/g, ' ').replace(/\s+/g, ' ').trim());
      if (t.startsWith('skip to')) return false;
      return /^skip (ad|ads|intro|this ad|this video)$/.test(t) || t === 'skip' || /skip/.test(cls(e).toLowerCase()) && /skip/.test(t);
    });
    if (!hits.length) return false;
    hits.sort((a, b) => { const ra = a.getBoundingClientRect(), rb = b.getBoundingClientRect(); return ra.width * ra.height - rb.width * rb.height; });
    hits[0].click(); return true;
  };
  const go = () => {
    const vs = [...document.querySelectorAll('video')].filter(v => v.clientWidth >= 200 && v.clientHeight >= 100);
    if (!vs.length) return;
    const v = vs.sort((a, b) => b.clientWidth * b.clientHeight - a.clientWidth * a.clientHeight)[0];
    if (v.paused && !v.muted && v.readyState >= 2 && !v.ended) { allow(); v.play().catch(() => { }); return; }
    if (v.paused && v.readyState < 2 && !v.ended) {
      allow();
      const r = v.getBoundingClientRect();
      const el = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2) || v;
      for (const t of ['pointerdown', 'mousedown', 'pointerup', 'mouseup'])
        el.dispatchEvent(new (t[0] === 'p' ? PointerEvent : MouseEvent)(t, { bubbles: true, cancelable: true, view: window }));
      if (el.click) el.click(); else v.click();
    }
  };
  let n = 0;
  const t = setInterval(() => { try { age(); cookie(); skip(); go(); } catch (e) { } if (++n > 30) clearInterval(t); }, 1000);
  document.addEventListener('play', () => { for (const d of [1000, 6000, 11000, 16000]) setTimeout(() => { try { age(); cookie(); skip(); go(); } catch (e) { } }, d); }, true);
  document.addEventListener('ended', e => {
    if (!(e.target instanceof HTMLVideoElement)) return;
    const next = [...document.querySelectorAll(window.__fpEntry)].find(x => shown(x) && /^(▶\s*)?(next|next video|next episode|play next|autoplay next)$/i.test(((x.innerText || '') + ' ' + (x.getAttribute('aria-label') || '')).trim()));
    if (next) next.click();
  }, true);
})();

// A page that cannot play says so, and the app listens: its player's error, or a line such as "video not found" where the film
// should be. The next site starts at once then, instead of after the time a site gets (WebActivity.pageTrouble, Resolver).
(() => {
  if (window.__fpTrouble || !(window.AnantPlay && AnantPlay.trouble)) return;
  window.__fpTrouble = 1;
  const SAYS = /\b(video|file|source|stream|media|movie|film|episode|content|title|page)s?\b[^.!?]{0,40}\b(not (be )?(found|available|exist|loaded|played)|(is |are |currently )*unavailable|(been |was )?(removed|deleted)|no longer (available|exists?)|(can('|no)?t|could ?n.t|could not|failed to) (be )?(found|load(ed)?|play(ed)?))\b|\b(no|0) (video |working |available )?(sources?|streams?|servers?|links?)\b( (were |was )?(found|available|left))?|\bfailed to (load|fetch|play) (the )?(video|source|stream|media|movie|episode)|^\s*(error )?(404|410|5\d\d)\b|\b(bad gateway|service unavailable|web server is down|media (could not|error)|playback error)\b/i;
  const told = {};
  const tell = what => { if (told[what]) return; told[what] = 1; AnantPlay.trouble(what.slice(0, 160)); };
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
