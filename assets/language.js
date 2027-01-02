(() => {
  // In every frame of a site, on Android and on Windows: presses the page's own button for an audio language, wherever the
  // site keeps it. {ap: 'lang', names, short} from the top frame starts it. The app hears of it first (on: that language
  // plays already; several: the button only says that there are more), because the stream that comes next is the wanted one.
  // Without such a button it says so, and the app goes on to the next site.
  if (window.__apLang) return;
  window.__apLang = true;
  const LISTS = /\b(audio|languages?|lang|dub|servers?|sources?)\b/i, SUBS = /\b(soft|hard)?sub(s|bed|titles?)?\b|caption|\bcc\b/i;
  const SEVERAL = /\b(multi|dual)[ -]?(audio|lang(uage)?s?)\b/i;
  const OWN = /audio|server|source|player|dub/i;   // part of the player, also inside the page's header
  const wait = ms => new Promise(r => setTimeout(r, ms));
  const has = (e, re) => re.test([e.getAttribute('class'), e.id, e.getAttribute('aria-label'), e.title, e.dataset.testid].join(' ').replace(/[-_]|(?<=[a-z])(?=[A-Z])/g, ' '));
  // "Hindi (Eng Sub)" is Hindi audio, "Hindi sub" is not: the language right before the word goes with it
  const audio = t => t.replace(/[\p{L}\p{M}]+[\s-]*\b(soft|hard)?[\s-]?(e?sub(s|bed|titles?)?|captions?|cc)\b/giu, ' ');
  const word = e => ((e.innerText || e.textContent || '').trim() || e.getAttribute('aria-label') || e.title || e.alt || e.querySelector('img[alt]')?.alt || e.dataset.lang || e.dataset.audio || e.dataset.language || '').trim();
  const shown = e => { const r = e.getBoundingClientRect(); return r.width >= 12 && r.height >= 12 && r.bottom > 0 && getComputedStyle(e).visibility !== 'hidden'; };
  const click = e => {
    if (!e.matches('a[href]')) for (const t of ['pointerdown', 'mousedown', 'pointerup', 'mouseup'])
      e.dispatchEvent(new (t[0] === 'p' ? PointerEvent : MouseEvent)(t, { bubbles: true, cancelable: true, view: window }));
    e.click();
  };
  const report = (on, several) => {
    if (window.AnantPlay && AnantPlay.language) AnantPlay.language(!!on, !!several);
    else fetch('https://anantplay.invalid/lang?on=' + (on ? 1 : 0) + (several ? '&several=1' : ''), { mode: 'no-cors', cache: 'no-store' }).catch(() => {});
    return wait(250);
  };
  const none = () => {
    if (window !== top) return;
    if (window.AnantPlay && AnantPlay.noLanguage) AnantPlay.noLanguage();
    else fetch('https://anantplay.invalid/lang?none=1', { mode: 'no-cors', cache: 'no-store' }).catch(() => {});
  };
  // players built as web components keep their buttons in a tree of their own
  const find = css => {
    const out = [];
    const walk = root => { out.push(...root.querySelectorAll(css)); for (const e of root.querySelectorAll('*')) if (e.shadowRoot) walk(e.shadowRoot); };
    walk(document);
    return out;
  };
  const aside = e => !!e.closest('nav,header,footer') && !e.closest('[role=tablist],[role=dialog]') && !(() => { for (let p = e; p; p = p.parentElement) if (has(p, OWN)) return p !== document.body && p !== document.documentElement; return false; })();

  let run = 0;
  async function language(names, short, codes) {
    const mine = ++run, opened = new Set();
    const bare = names.includes('sub');   // anime: Sub itself is what is looked for
    const esc = n => n.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    const re = new RegExp('(^|[^\\p{L}\\p{M}])(' + names.map(esc).join('|') + ')(?![\\p{L}\\p{M}])', 'iu');
    const caps = short.length ? new RegExp('(^|[^\\p{L}])(' + short.map(esc).join('|') + ')(?![\\p{L}])', 'u') : null;   // "HIN"
    const named = t => re.test(t) || !!caps && caps.test(t);
    const says = t => t && t.length < 60 && named(t) && (bare || !SUBS.test(t) || /\b(dub|audio)/i.test(t) || named(audio(t)));
    // the same film on a page of its own for the language: /film-x and /film-x-hindi
    const words = path => decodeURIComponent(path).toLowerCase().split('/').filter(Boolean).pop()?.split(/[^\p{L}\p{M}\d]+/u).filter(w => w && !/^(watch|movie|film|online|free|html|php|\d+)$/.test(w)) || [];
    const sameFilm = a => {
      const here = words(location.pathname).filter(w => !/^(hindi|english|tamil|telugu|dubbed|dub|sub)$/.test(w)), there = new Set(words(a.pathname));
      return a.origin === location.origin && a.pathname !== location.pathname && here.join('').length > 3 && here.every(w => there.has(w)) && [...there].some(w => names.includes(w));
    };
    // any other link to another page is a genre, not a track; the same page with other words behind it (?lang=hi) is one
    const leaves = a => !/^(#|javascript:)/i.test(a.getAttribute('href')) && !(a.origin === location.origin && a.pathname === location.pathname && a.search !== location.search) && !sameFilm(a);
    const outside = e => (e.matches('a[href]') && leaves(e)) || [...e.querySelectorAll('a[href]')].some(leaves)
      || !!e.closest('[class*=subtitle i],[class*=caption i],[class*=genre i]') || aside(e);
    const coded = e => [e.dataset.lang, e.dataset.audio, e.dataset.language].some(v => v && codes.includes(v.toLowerCase())) && !has(e, SUBS);
    const inner = list => list.find(e => !list.some(x => x !== e && e.contains(x)));

    for (let look = 0; look < 3; look++) {
      if (mine !== run) return;
      for (const s of find('select')) {
        if (has(s, SUBS) || SUBS.test(s.name) || aside(s)) continue;
        const i = [...s.options].findIndex(o => says(o.text.trim()) || codes.includes((o.value || '').toLowerCase()));
        if (i < 0) continue;
        const on = s.selectedIndex === i;
        await report(on);
        if (on) return;
        s.selectedIndex = i;
        for (const t of ['input', 'change']) s.dispatchEvent(new Event(t, { bubbles: true }));
        return;
      }
      const buttons = find('button,a,li,label,[role=button],[role=tab],[role=option],[role=radio],[role=menuitem],[role=menuitemradio],[data-server],[data-lang],[data-audio],[data-language]');
      // many sites draw their buttons from plain boxes: what has the hand for a pointer is one
      const boxes = find('div,span,p,td,img').filter(e => (e.textContent || '').length < 120 && getComputedStyle(e).cursor === 'pointer');
      const all = [...buttons, ...boxes];
      const exact = inner(all.filter(e => (says(word(e)) || coded(e)) && !outside(e)));
      const hit = exact || look && inner(all.filter(e => word(e).length < 60 && SEVERAL.test(word(e)) && !outside(e)));
      if (hit) {
        const on = [hit, hit.parentElement].some(e => e && (/\b(active|selected|current)\b/i.test(e.getAttribute('class') || '') || ['aria-selected', 'aria-checked', 'aria-pressed', 'aria-current'].some(a => e.getAttribute(a) === 'true')));
        if (on && !exact) return none();
        await report(on, !exact);
        if (!on) click(hit);
        return;
      }
      if (look === 2) break;
      // a closed list: the one for the audio first, then the servers, then the player's settings, which may hold it
      const closed = all.filter(e => !opened.has(e) && !e.matches('li a,a[href]:not([href^="#"])') && shown(e) && !outside(e) && !SUBS.test(word(e)) && !/\b(server|source)\s*[#:-]?\s*\d/i.test(word(e)));
      const kind = (text, icon) => closed.filter(e => text.test(word(e).slice(0, 40)) || word(e).length < 2 && has(e, icon) || word(e) === (e.getAttribute('aria-label') || e.title) && has(e, icon));
      const menu = inner(kind(/\b(audio|languages?|dub)\b/i, /\b(audio|languages?|dub)\b/i)) || inner(kind(LISTS, LISTS)) || inner(closed.filter(e => e.closest('[class*=player i],[class*=controls i],[class*=plyr i],[class*=jw- i],[class*=vjs i]') && word(e).length < 20 && has(e, /\b(settings|gear|cog)\b/i)));
      if (menu) { opened.add(menu); click(menu); }
      await wait(menu ? 900 : look ? 600 : 1800);   // its list opens, or one that is drawn late
    }
    none();
  }

  addEventListener('message', e => {
    const m = e.data;
    if (!m || typeof m !== 'object' || m.ap !== 'lang' || !Array.isArray(m.names)) return;
    const short = Array.isArray(m.short) ? m.short : [], codes = Array.isArray(m.codes) ? m.codes : [];   // "hi", "hin": what a list may have as its values
    language(m.names.map(n => String(n).toLowerCase()), short, codes);
    for (let i = 0; i < frames.length; i++) try { frames[i].postMessage({ ap: 'lang', names: m.names, short, codes }, '*'); } catch (x) {}
  });
})();
