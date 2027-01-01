(() => {
  // In the top frame of the site window: a cover in the app's own look over the page of a title opened from the app.
  // The page works under it, AnantPlayer plays what it brings. Rust says whether it is there and what it says
  // (browser.rs, `cover`): window.__apCover({title, line}), or null to show the page itself.
  if (window.top !== window || window.__apCover) return;
  let host = null, title, line, want = window.__apFilm || null;
  const el = (tag, css, parent) => { const e = document.createElement(tag); e.style.cssText = css; if (parent) parent.appendChild(e); return e; };
  const make = () => {
    host = el('div', 'all:initial;position:fixed;inset:0;z-index:2147483647;display:block;background:#0B0B0E;cursor:default');
    host.id = '__apcover';
    const root = host.attachShadow({ mode: 'closed' });
    const box = el('div', 'position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px;padding:40px;text-align:center;color:#F5F5F7;font:500 14px "Segoe UI",system-ui,sans-serif', root);
    const ring = el('div', 'width:34px;height:34px;box-sizing:border-box;border-radius:50%;border:3px solid #ffffff24;border-top-color:#FF3B5C;margin-bottom:10px', box);
    ring.animate([{ transform: 'rotate(0)' }, { transform: 'rotate(360deg)' }], { duration: 900, iterations: Infinity });
    title = el('div', 'font-size:24px;font-weight:600;max-width:80vw', box);
    line = el('div', 'color:#A1A1AB;max-width:70vw;min-height:20px', box);
    const stop = el('button', 'margin-top:14px;height:38px;padding:0 20px;border:0;border-radius:19px;background:#26262D;color:#F5F5F7;font:600 13px "Segoe UI",system-ui,sans-serif;cursor:pointer', box);
    stop.textContent = 'Cancel';
    stop.onclick = e => { if (e.isTrusted) location.href = 'https://anantplay.invalid/close'; };
  };
  const draw = () => {
    if (!want) { if (host) host.remove(); return; }
    if (!document.documentElement) return;
    if (!host) make();
    title.textContent = want.title;
    line.textContent = want.line;
    // last of all, so that nothing of the same height lies over it; some pages write themselves anew
    if (!host.isConnected || document.documentElement.lastElementChild !== host) document.documentElement.appendChild(host);
  };
  window.__apCover = c => { want = c; draw(); };
  draw();
  new MutationObserver(draw).observe(document, { childList: true });
  addEventListener('DOMContentLoaded', draw);
  setInterval(draw, 700);
})();
