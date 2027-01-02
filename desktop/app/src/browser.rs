//! The site window: opens a streaming site in WebView2, blocks ads and pop-ups, spots the video the page starts and
//! hands it to AnantPlayer (port of `WebActivity.java`).
//!
//! On Android, `WebViewClient.shouldInterceptRequest` sees every request a page makes. The WebView2 equivalent is the
//! `WebResourceRequested` event, which Tauri does not expose, so on Windows we reach the raw `ICoreWebView2` through
//! `with_webview` and register our own handler (see [`hooks`]). Every request goes to the [`Sniffer`]; ad hosts get
//! an empty 403 instead of the real answer.
//!
//! Site pages never get Tauri IPC (the window is not in any capability), so they cannot call the app. The keyboard
//! shortcuts (Esc, P) talk to Rust by navigating to `https://anantplay.invalid/<action>`, which
//! [`on_navigation`] catches and cancels.

use crate::player::{self, PlayRequest, Sub};
use crate::state::{AppState, SiteContext};
use anant_core::sniffer::{Hit, Seen, HANDOFF_DELAY_MS, WHOLE_MOVIE_BYTES};
use std::collections::BTreeMap;
use tauri::webview::{NewWindowResponse, PageLoadEvent};
use tauri::{AppHandle, Emitter, Manager, State, WebviewUrl, WebviewWindowBuilder};

pub const LABEL: &str = "site";
const CONTROL_HOST: &str = "anantplay.invalid";
const AUTOSEARCH: &str = include_str!("autosearch.js");
const PAGE_JS: &str = concat!(include_str!("page.js"), "\n", include_str!("../../../assets/language.js"));
/// Pages out of sight never go full screen: Tauri would move their window over the whole screen (see [`open_unseen`]).
const UNSEEN_JS: &str = r#"(() => { const no = function () { return Promise.reject(new TypeError('not here')); };
  for (const [o, n] of [[Element, 'requestFullscreen'], [Element, 'webkitRequestFullscreen'], [Element, 'webkitRequestFullScreen'], [HTMLVideoElement, 'webkitEnterFullscreen'], [HTMLVideoElement, 'webkitEnterFullScreen'], [HTMLVideoElement, 'requestPictureInPicture']])
    try { Object.defineProperty(o.prototype, n, { value: no, writable: false, configurable: false }); } catch (e) {} })();"#;
/// What every site window's browser runs with (windows that share a profile must agree on it): wry's own switches,
/// videos that may start without a click, and no "nobody can see this window" for the ones out of sight.
#[cfg(windows)]
const BROWSER_ARGS: &str = "--disable-features=msWebOOUI,msPdfOOUI,msSmartScreenProtection,CalculateNativeWinOcclusion --autoplay-policy=no-user-gesture-required --disable-backgrounding-occluded-windows";

/// Runs in every frame before the page's own scripts: the in-page half of the pop-up blocker.
/// - `window.open` does nothing (pop-ups and pop-unders); new windows are refused in Rust too.
/// - no "are you sure you want to leave" traps.
/// - invisible click layers: ad scripts lay a see-through box with a huge z-index over the page or player, so the
///   first click opens an ad. A click that lands on such a box removes it and is swallowed; the next click reaches
///   the player. Player's own click layers are left alone (they sit next to a <video>, or hold one).
/// - links to another website that open a new tab or cover the page are swallowed.
const ALL_FRAMES_JS: &str = r#"
(() => {
  if (window.__apGuard) return;
  window.__apGuard = true;
  try {
    window.open = function () { return null; };
    window.onbeforeunload = null;
    Object.defineProperty(window, 'onbeforeunload', { set() {}, get() { return null; } });
  } catch (e) {}
  const base = h => { const p = (h || '').toLowerCase().split('.'); const n = p.length;
    if (n <= 2) return p.join('.');
    const two = p[n - 1].length === 2 && /^(co|com|net|org|gov|edu|ac|or|ne|go)$/.test(p[n - 2]);
    return p.slice(two ? -3 : -2).join('.'); };
  const here = base(location.hostname);
  const media = 'video,iframe,canvas,object,embed';
  const covers = el => { const r = el.getBoundingClientRect(); return r.width * r.height >= innerWidth * innerHeight * 0.4; };
  const see = el => {
    const cs = getComputedStyle(el);
    if (parseFloat(cs.opacity) < 0.1) return false;
    const bg = cs.backgroundColor.match(/[\d.]+/g);
    const clearBg = cs.backgroundImage === 'none' && (!bg || (bg.length > 3 && parseFloat(bg[3]) < 0.1));
    return !(clearBg && !el.innerText.trim() && !el.querySelector('img,svg,picture'));
  };
  const zOf = el => { for (let e = el; e && e !== document.body; e = e.parentElement) { const z = parseInt(getComputedStyle(e).zIndex, 10); if (z > 0) return z; } return 0; };
  const trap = start => {
    for (let el = start; el && el !== document.body && el !== document.documentElement; el = el.parentElement) {
      const pos = getComputedStyle(el).position;
      if (pos !== 'fixed' && pos !== 'absolute') continue;
      if (!covers(el) || el.querySelector(media) || see(el)) continue;
      const parent = el.parentElement;
      if (parent && parent !== document.body && parent.querySelector('video')) continue; // the player's own layer
      if (zOf(el) < 1000 && parent !== document.body) continue;
      return el;
    }
    return null;
  };
  const offsite = a => { try { return base(new URL(a.href, location.href).hostname) !== here; } catch (e) { return false; } };
  const guard = e => {
    if (!e.isTrusted) return;
    const t = e.target instanceof Element ? e.target : null;
    if (!t) return;
    const a = t.closest('a[href]');
    const layer = trap(t);
    const badLink = a && offsite(a) && (a.target === '_blank' || covers(a) || (getComputedStyle(a).position === 'fixed'));
    if (!layer && !badLink) return;
    e.preventDefault(); e.stopImmediatePropagation();
    if (e.type === 'click') { if (layer) layer.remove(); else if (covers(a)) a.remove(); console.info('[AnantPlay] blocked a pop-up click'); }
  };
  for (const ev of ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click', 'auxclick']) window.addEventListener(ev, guard, true);
  // tell the app the user is busy on the page (picking a server, pressing play), at most every 5 s, so the site
  // is not failed and switched away from under their clicks (src/ranking.rs)
  let pinged = 0;
  const busy = e => { if (!e.isTrusted || Date.now() - pinged < 5000) return; pinged = Date.now();
    try { fetch('https://anantplay.invalid/interact', { mode: 'no-cors', cache: 'no-store' }).catch(() => {}); } catch (err) {} };
  window.addEventListener('pointerdown', busy, true);
  window.addEventListener('keydown', busy, true);
  // Alt+→: this site isn't it, open the title on the next best site (works inside the player frame too)
  window.addEventListener('keydown', e => {
    if (!e.isTrusted || !e.altKey || e.key !== 'ArrowRight') return;
    e.preventDefault(); e.stopImmediatePropagation();
    try { fetch('https://anantplay.invalid/switch', { mode: 'no-cors', cache: 'no-store' }).catch(() => {}); } catch (err) {}
  }, true);
})();
"#;

/// Runs in the top frame: keyboard shortcuts of the Android site screen, with nothing drawn over the page.
/// The site is only for playing, not browsing: any way of going back (Esc, Alt+Left, Backspace, the mouse's back
/// button, or the site's own back arrow calling `history.back()`) closes the window and returns to AnantPlay.
/// P hands the video to AnantPlayer.
const TOP_FRAME_JS: &str = r#"
(() => {
  if (window.top !== window || window.__ap) return;
  window.__ap = true;
  let leaving = false;
  const go = a => { if (a === 'close') { if (leaving) return; leaving = true; } location.href = 'https://anantplay.invalid/' + a; };
  const typing = t => /INPUT|TEXTAREA|SELECT/.test((t || {}).tagName || '') || (t || {}).isContentEditable;
  document.addEventListener('keydown', e => {
    const back = (e.key === 'Escape' && !document.fullscreenElement) || e.key === 'BrowserBack'
      || (e.altKey && e.key === 'ArrowLeft') || (e.key === 'Backspace' && !typing(e.target));
    if (back) { e.preventDefault(); e.stopPropagation(); go('close'); return; }
    if (!typing(e.target) && (e.key === 'p' || e.key === 'P')) go('play');
  }, true);
  const mouseBack = e => { if (e.button === 3) { e.preventDefault(); e.stopPropagation(); if (e.type === 'mouseup') go('close'); } };
  window.addEventListener('mousedown', mouseBack, true);
  window.addEventListener('mouseup', mouseBack, true);
  // "Next site" button for catalog titles (window.__apSwitch(true) from page_loaded): a small pill at the top centre
  // (sites keep their own controls in the corners) that shows while the mouse moves over the page and fades out
  // after 2.5 s, never over a full-screen video
  let pill = null, hide = 0;
  window.__apSwitch = on => {
    if (!on || pill || !document.body) return;
    const st = document.createElement('style');
    st.textContent = `#__apnext{position:fixed;top:14px;left:50%;transform:translate(-50%,-8px);z-index:2147483647;display:flex;align-items:center;gap:10px;
      height:40px;padding:0 18px;border:0;border-radius:20px;background:linear-gradient(160deg,#ffffff2e,#ffffff0f),#0b0b0e8c;color:#F5F5F7;font:600 13px "Segoe UI",system-ui,sans-serif;
      backdrop-filter:blur(14px) saturate(1.7);box-shadow:inset 0 0 0 1px #ffffff1f,inset 1px 1px 1px -.5px #ffffff80,0 8px 26px #0007;
      cursor:pointer;opacity:0;visibility:hidden;pointer-events:none;transition:opacity .2s,transform .25s cubic-bezier(.2,.8,.2,1),visibility 0s .2s}
      #__apnext.on{opacity:1;visibility:visible;transform:translate(-50%,0);pointer-events:auto;transition:opacity .2s,transform .25s cubic-bezier(.2,.8,.2,1)}
      #__apnext:hover{background:linear-gradient(160deg,#ffffff47,#ffffff24),#0b0b0e8c}#__apnext:active{transform:translate(-50%,0) scale(.97)}
      #__apnext small{font-weight:400;font-size:12px;opacity:.7}`;
    document.documentElement.appendChild(st);
    pill = document.createElement('button');
    pill.id = '__apnext';
    pill.title = 'This site is not working: open the title on the next best site';
    pill.innerHTML = 'Next site <small>Alt+→</small>';
    pill.onclick = e => { e.stopPropagation(); if (!e.isTrusted) return; // a real click only: page scripts that click around must not switch sites
    fetch('https://anantplay.invalid/switch', { mode: 'no-cors', cache: 'no-store' }).catch(() => {}); };
    document.body.appendChild(pill);
    const show = () => {
      if (document.fullscreenElement) return;
      pill.classList.add('on');
      clearTimeout(hide);
      hide = setTimeout(() => { if (!pill.matches(':hover')) pill.classList.remove('on'); }, 2500);
    };
    // only a real move: Chromium also fires mousemove under a still cursor whenever the page under it changes
    let lx = -1, ly = -1;
    window.addEventListener('mousemove', e => {
      if (e.screenX === lx && e.screenY === ly) return;
      lx = e.screenX; ly = e.screenY;
      show();
    }, { passive: true });
    pill.addEventListener('mouseleave', show);
    show();
  };
  // history.back() from the page (a player's back arrow), or any other step back through history
  try {
    navigation.addEventListener('navigate', e => {
      if (e.navigationType !== 'traverse') return;
      const cur = navigation.currentEntry ? navigation.currentEntry.index : 0;
      if (e.destination.index < cur) { if (e.cancelable) e.preventDefault(); go('close'); }
    });
  } catch (err) {}
})();
"#;

/// Clicks the page's Next (or Previous) episode button, for the player's ⏭ button on sites without title links.
const EPISODE_JS: &str = r#"
((next) => {
  const want = next ? /^\s*(next( episode| ep\.?)?|›|»|⏭|>>)\s*$/i : /^\s*(prev(ious)?( episode| ep\.?)?|‹|«|⏮|<<)\s*$/i;
  const hint = next ? /next/i : /prev/i;
  const els = [...document.querySelectorAll('a,button,[role=button]')];
  const el = els.find(e => want.test(e.innerText || '')) || els.find(e => hint.test((e.getAttribute('aria-label') || '') + ' ' + (e.title || '') + ' ' + (typeof e.className == 'string' ? e.className : '')));
  if (el) el.click();
})
"#;

/// Opens a site (or a title's page on it). The window is reused: one site at a time, like the Android site screen.
pub fn open(app: &AppHandle, url: &str, ctx: SiteContext) -> Result<(), String> {
    log::info!("open site {url} (title {:?})", ctx.title);
    let state = app.state::<AppState>();
    {
        let mut c = state.site.lock();
        *c = ctx;
        c.page_url = url.to_string();
    }
    // a catalog title: time this site, so the site order learns from it and a dead site hands over to the next
    let (title_id, site_key, searching) = {
        let c = state.site.lock();
        let key = if c.key.is_empty() { anant_core::util::site_name(&anant_core::util::host_of(&c.site_url)) } else { c.key.clone() };
        (c.id.clone(), key, !c.search.is_empty())
    };
    if title_id.is_empty() || state.site.lock().own_player {
        crate::ranking::end_early(app);
        crate::race::stop(app);
    } else {
        crate::ranking::begin(app, site_key, searching);
    }
    *state.sniffer.lock() = anant_core::sniffer::Sniffer::new();
    state.searches.store(0, std::sync::atomic::Ordering::Relaxed);
    let parsed: url::Url = url.parse().map_err(|_| "Not a web address".to_string())?;
    let warp = state.warp();
    // WebView2 fixes its proxy when the window is made: a window made before WARP changed is made again
    if let Some(w) = app.get_webview_window(LABEL) {
        let made_with = state.site_warp.load(std::sync::atomic::Ordering::Relaxed);
        if made_with == warp {
            w.navigate(parsed).map_err(|e| e.to_string())?;
            mute(app, false);
            show(&w);
            return Ok(());
        }
        let _ = w.destroy();
    }
    state.site_warp.store(warp, std::sync::atomic::Ordering::Relaxed);
    let nav_app = app.clone();
    let load_app = app.clone();
    let title_app = app.clone();
    let b = window(app, LABEL, parsed)
        .maximized(true)
        .initialization_script(TOP_FRAME_JS)
        .on_navigation(move |u| on_navigation(&nav_app, u))
        .on_document_title_changed(move |_, t| {
            let s = title_app.state::<AppState>();
            s.site.lock().page_title = t.clone();
            if let Some(w) = title_app.get_webview_window(LABEL) {
                let _ = w.set_title(&format!("{t} · Let's Play"));
            }
        })
        .on_page_load(move |w, p| {
            if p.event() == PageLoadEvent::Started {
                let s = load_app.state::<AppState>();
                s.site.lock().page_url = p.url().to_string();
                s.sniffer.lock().page(p.url().as_str());
            } else {
                page_loaded(&load_app, &w);
            }
        });
    let w = b.build().map_err(|e| {
        log::error!("site window: {e}");
        e.to_string()
    })?;
    #[cfg(windows)]
    {
        let hook_app = app.clone();
        let _ = w.with_webview(move |pw| hooks::install(hook_app, pw, None));
    }
    #[cfg(not(windows))]
    let _ = &w;
    Ok(())
}

/// What the site window and the one out of sight have in common.
fn window<'a>(app: &'a AppHandle, label: &str, url: url::Url) -> WebviewWindowBuilder<'a, tauri::Wry, AppHandle> {
    let state = app.state::<AppState>();
    let warp = state.warp();
    let b = WebviewWindowBuilder::new(app, label, WebviewUrl::External(url))
        .title("Let's Play")
        .inner_size(1280.0, 800.0)
        .background_color(tauri::window::Color(11, 11, 14, 255))
        .initialization_script_for_all_frames(ALL_FRAMES_JS)
        .initialization_script_for_all_frames(PAGE_JS)
        // a separate profile per proxy setting: WebView2 refuses two windows with different proxies on one profile
        .data_directory(state.store.dir.join(if warp > 0 { "web-warp" } else { "web" }))
        .on_new_window(|_, _| NewWindowResponse::Deny); // pop-ups and pop-unders
    #[cfg(windows)]
    {
        // our own switches replace wry's, the proxy among them
        let proxy = if warp > 0 { format!(" --proxy-server=http://127.0.0.1:{warp}") } else { String::new() };
        b.additional_browser_args(&format!("{BROWSER_ARGS}{proxy}"))
    }
    #[cfg(not(windows))]
    if warp > 0 {
        b.proxy_url(format!("http://127.0.0.1:{warp}").parse().unwrap())
    } else {
        b
    }
}

/// Opens a page for `finder.rs` that is never seen: muted, and in a window Windows does not draw (*cloaked*, which is
/// how it hides the windows of another virtual desktop). Such a window counts as open, so its page loads and plays like
/// any other; the page in a closed or minimized window would not.
///
/// It must not be built at its place outside the screen: tao ignores a position that is on no monitor and lets Windows
/// pick one, which put a window without a title bar or a close button in the middle of the screen (0.4.0). So it is
/// built hidden, then cloaked, moved away, and only then opened.
pub fn open_unseen(app: &AppHandle, id: u64, url: &str) -> Result<(), String> {
    let parsed: url::Url = url.parse().map_err(|_| "Not a web address".to_string())?;
    let (nav_app, load_app, title_app) = (app.clone(), app.clone(), app.clone());
    let label = crate::finder::label(id);
    let b = window(app, &label, parsed)
        .visible(false)
        .decorations(false)
        .shadow(false)
        .skip_taskbar(true)
        .focused(false)
        .focusable(false)
        .initialization_script_for_all_frames(UNSEEN_JS)
        .on_navigation(move |u| {
            let state = nav_app.state::<AppState>();
            if u.host_str() == Some(CONTROL_HOST) || u.host_str().is_some_and(|h| state.blocked(h)) {
                return false;
            }
            crate::finder::with(&state, id, |p| {
                if p.ctx.loaded && is_redirect_ad(&p.ctx.page_url, &p.ctx.site_url, u) {
                    return false;
                }
                p.ctx.loaded = false;
                true
            })
            .unwrap_or(false)
        })
        .on_document_title_changed(move |_, t| {
            crate::finder::with(&title_app.state::<AppState>(), id, |p| p.ctx.page_title = t);
        })
        .on_page_load(move |w, p| {
            let state = load_app.state::<AppState>();
            if p.event() == PageLoadEvent::Started {
                crate::finder::with(&state, id, |page| {
                    page.ctx.page_url = p.url().to_string();
                    page.sniffer.page(p.url().as_str());
                });
                return;
            }
            let search = crate::finder::with(&state, id, |page| {
                page.ctx.loaded = true;
                page.loads += 1;
                page.loaded = Some(std::time::Instant::now());
                page.tell(crate::finder::Event::Loaded);
                (page.ctx.search.clone(), page.ctx.year.clone(), page.loads)
            });
            if let Some((q, year, n)) = search.filter(|(q, _, n)| !q.is_empty() && *n <= 6) {
                let _ = w.eval(search_script(&q, &year, n > 1));
            }
        });
    // owned by the main window: not in the taskbar, not in Alt+Tab
    #[cfg(windows)]
    let b = match app.get_webview_window("main") {
        Some(main) => b.owner(&main).map_err(|e| e.to_string())?,
        None => b,
    };
    let w = b.build().map_err(|e| e.to_string())?;
    #[cfg(windows)]
    {
        let app = app.clone();
        let _ = w.with_webview(move |pw| {
            hooks::mute(&pw, true);
            hooks::install(app, pw, Some(id));
        });
        // a window that can be neither cloaked nor moved away stays hidden: better no film than a window in the way
        let cloaked = hooks::cloak(&w);
        let away = w.set_position(AWAY);
        if let Err(e) = &cloaked {
            log::warn!("cloak: {e}");
        }
        if cloaked.is_err() && away.is_err() {
            return Err("no window out of sight".into());
        }
    }
    w.show().map_err(|e| e.to_string())
}

/// Left of and above every screen there is.
const AWAY: tauri::PhysicalPosition<i32> = tauri::PhysicalPosition::new(-32000, -32000);

/// A window out of sight was moved: back where it belongs (a page that goes full screen takes its window along).
pub fn keep_away(w: &tauri::Window, to: tauri::PhysicalPosition<i32>) {
    if to.x > AWAY.x + 2000 && to.y > AWAY.y + 2000 {
        log::warn!("{} came to {},{}: sent back", w.label(), to.x, to.y);
        let _ = w.set_fullscreen(false);
        let _ = w.set_position(AWAY);
    }
}

/// Presses the page's Play button a few times while no stream has shown up. On a page that is still looking for the
/// title only after a result was opened: the home page has Play buttons of other titles.
pub fn press_play_soon(app: &AppHandle, label: &str, search: &str) {
    let (app, label) = (app.clone(), label.to_string());
    let when = if search.is_empty() { "true".to_string() } else { format!("sessionStorage.getItem('__apPicked') === {}", serde_json::json!(search)) };
    tauri::async_runtime::spawn(async move {
        for wait in [1500, 3500, 5000] {
            tokio::time::sleep(std::time::Duration::from_millis(wait)).await;
            let Some(w) = app.get_webview_window(&label) else { return };
            let state = app.state::<AppState>();
            if label == LABEL && state.sniffer.lock().has() {
                return;
            }
            let _ = w.eval(format!("if ({when}) postMessage({{ap: 'play'}}, '*')"));
        }
    });
}

/// Asks the page for a button, tab or list entry that names this audio language, and to press it (assets/language.js, `lang`).
pub fn ask_language(app: &AppHandle, label: &str, want: &crate::finder::Want) {
    let mut names = anant_core::lang::names(&want.code);
    // Sub and Dub alone mean Japanese and English, on anime only
    match want.code.as_str() {
        "en" if want.anime => names.extend(["dub", "dubbed"]),
        "ja" if want.anime => names.extend(["sub", "subbed"]),
        _ => {}
    }
    if let Some(w) = app.get_webview_window(label) {
        let _ = w.eval(format!("postMessage({{ap: 'lang', names: {}, short: {}, codes: {}}}, '*')", serde_json::json!(names), serde_json::json!(anant_core::lang::short(&want.code)), serde_json::json!(anant_core::lang::tags(&want.code))));
    }
}

fn search_script(q: &str, year: &str, pick_only: bool) -> String {
    format!("({AUTOSEARCH})({},{},{pick_only})", serde_json::json!(q), serde_json::json!(year))
}

/// Cloudflare's "are you human" page and its block page: nothing the app should get around.
pub fn asks_for_a_person(title: &str) -> bool {
    title.starts_with("Just a moment") || title.starts_with("Attention Required")
}

/// The site window's page cannot play, by its own word or because it did not load.
#[cfg_attr(not(windows), allow(dead_code))]
fn page_trouble(app: &AppHandle, what: &str) {
    log::info!("trouble on the page: {what}");
    crate::ranking::trouble(app);
}

/// No site could play the title: back in the app, which offers to try again or to open the site's page (`watch.js`).
/// `ctx`: the site it began with, or the one that played last.
pub fn nothing_worked(app: &AppHandle, ctx: SiteContext) {
    let tried = crate::race::tried(&app.state::<AppState>());
    log::info!("none of {tried} sites could play {:?}", ctx.title);
    close(app);
    let _ = app.emit("nothing-worked", serde_json::json!({"ctx": ctx, "url": ctx.page_url, "tried": tried}));
}

fn show(w: &tauri::WebviewWindow) {
    let _ = w.show();
    let _ = w.unminimize();
    let _ = w.set_focus();
}

/// Back to the site page after the player closed.
pub fn restore(app: &AppHandle) {
    if let Some(w) = app.get_webview_window(LABEL) {
        mute(app, false);
        let _ = w.eval("postMessage({ap: 'release'}, '*')");
        show(&w);
    } else {
        player::focus_main(app);
    }
}

/// AnantPlayer could not play the title anywhere: the page it came from plays it itself, as the last resort.
pub fn own_player(app: &AppHandle, req: &PlayRequest) {
    let state = app.state::<AppState>();
    if app.get_webview_window(LABEL).is_some() {
        state.site.lock().own_player = true;
        restore(app);
        eval(app, "postMessage({ap: 'play'}, '*')");
    } else if let Err(e) = open_page(app, req, true) {
        log::warn!("the page of {}: {e}", req.url);
        player::focus_main(app);
    }
}

/// The page a stream came from, in the site window.
pub fn open_page(app: &AppHandle, req: &PlayRequest, own_player: bool) -> Result<(), String> {
    if req.page_url.is_empty() {
        return Err("no page".into());
    }
    let ctx = SiteContext { own_player, ..req.context() };
    open(app, &req.page_url, ctx)
}

/// The site's page, asked for in the player (Servers).
pub fn show_page(app: &AppHandle, req: &PlayRequest) {
    if app.get_webview_window(LABEL).is_some() {
        restore(app);
    } else if let Err(e) = open_page(app, req, true) {
        log::warn!("the page of {}: {e}", req.url);
        player::focus_main(app);
    }
}

pub fn click_episode(app: &AppHandle, next: bool) {
    if let Some(w) = app.get_webview_window(LABEL) {
        let _ = w.eval(format!("({EPISODE_JS})({next})"));
    }
}

fn mute(app: &AppHandle, on: bool) {
    #[cfg(windows)]
    if let Some(w) = app.get_webview_window(LABEL) {
        let _ = w.with_webview(move |pw| hooks::mute(&pw, on));
    }
    #[cfg(not(windows))]
    let _ = (app, on);
}

fn on_navigation(app: &AppHandle, u: &url::Url) -> bool {
    // AniList / MyAnimeList sign-in came back: hand the address (with its token or code) to sync.js
    if u.host_str() == Some("anantplay.github.io") && (u.path().starts_with("/android/anilist") || u.path().starts_with("/android/mal")) {
        let _ = app.emit("oauth", u.to_string());
        let app = app.clone();
        tauri::async_runtime::spawn(async move { close(&app) });
        return false;
    }
    if u.host_str() != Some(CONTROL_HOST) {
        // a whole page from an ad host (a redirect) is refused too
        let state = app.state::<AppState>();
        if u.host_str().is_some_and(|h| state.blocked(h)) {
            log::info!("pop-up guard: blocked ad page {u}");
            return false;
        }
        // once the page has loaded, a jump to another website is a pop-up redirect (a click hijack, or an ad frame
        // taking over the page). Loading itself may cross sites (the site's own redirects), and the site's home
        // address is always fine.
        {
            let mut c = state.site.lock();
            if c.loaded && is_redirect_ad(&c.page_url, &c.site_url, u) {
                log::info!("pop-up guard: blocked redirect from {} to {u}", c.page_url);
                return false;
            }
            c.loaded = false;
        }
        // once a video has played, a site's back link up to its home or a parent page means "done watching"
        let current = state.site.lock().page_url.clone();
        if state.sniffer.lock().has() && goes_up(&current, u) {
            log::info!("leaving the video page for {u}: closing the site");
            let app = app.clone();
            tauri::async_runtime::spawn(async move { close(&app) });
            return false;
        }
        return true;
    }
    let app = app.clone();
    let action = u.path().trim_matches('/').to_string();
    tauri::async_runtime::spawn(async move {
        match action.as_str() {
            "play" => {
                let hit = app.state::<AppState>().sniffer.lock().last_seen();
                match hit {
                    Some(h) => handoff(&app, h),
                    None => eval(&app, "alert('No video on this page yet: start it in the page first.')"),
                }
            }
            "close" => close(&app),
            _ => {}
        }
    });
    false
}

/// True when `to` is the same site's home page or a parent folder of `from` (`/tv/show/s1/e2` → `/tv/show`).
fn goes_up(from: &str, to: &url::Url) -> bool {
    let Ok(from) = url::Url::parse(from) else { return false };
    if from.host_str() != to.host_str() {
        return false;
    }
    let (a, b) = (from.path().trim_end_matches('/'), to.path().trim_end_matches('/'));
    a != b && (b.is_empty() || a.starts_with(&format!("{b}/")))
}

/// A navigation to a different website than both the current page and the site the user opened.
fn is_redirect_ad(page: &str, site: &str, to: &url::Url) -> bool {
    use anant_core::util::base_domain;
    let Some(dest) = to.host_str().map(base_domain) else { return false };
    if !matches!(to.scheme(), "http" | "https") {
        return false;
    }
    let same = |u: &str| url::Url::parse(u).ok().and_then(|u| u.host_str().map(base_domain)).is_some_and(|h| h == dest);
    !same(page) && !same(site)
}

#[cfg(test)]
mod tests {
    use super::{goes_up, is_redirect_ad};
    #[test]
    fn redirects() {
        let ad = |p: &str, s: &str, t: &str| is_redirect_ad(p, s, &t.parse().unwrap());
        assert!(ad("https://bingr.to/movie/1", "https://bingr.to", "https://win-prize.example/x"));
        assert!(!ad("https://bingr.to/movie/1", "https://bingr.to", "https://bingr.to/movie/2"));
        assert!(!ad("https://bingr.to/movie/1", "https://bingr.to", "https://cdn.bingr.to/x"));
        assert!(!ad("https://mirror.cc/movie/1", "https://bingr.to", "https://bingr.to/"));
        assert!(!ad("https://bingr.to/movie/1", "https://bingr.to", "about:blank"));
    }
    fn up(a: &str, b: &str) -> bool {
        goes_up(a, &b.parse().unwrap())
    }
    #[test]
    fn back_links() {
        assert!(up("https://s.to/tv/show/s1/e2", "https://s.to/"));
        assert!(up("https://s.to/tv/show/s1/e2", "https://s.to/tv/show"));
        assert!(!up("https://s.to/tv/show/s1/e2", "https://s.to/tv/show/s1/e3"));
        assert!(!up("https://s.to/tv/show", "https://s.to/tv/show?server=2"));
        assert!(!up("https://s.to/tv/show", "https://other.to/"));
        assert!(!up("https://s.to/movie/abc", "https://s.to/movie/abcd"));
    }
}

fn eval(app: &AppHandle, js: &str) {
    if let Some(w) = app.get_webview_window(LABEL) {
        let _ = w.eval(js);
    }
}

fn page_loaded(app: &AppHandle, w: &tauri::WebviewWindow) {
    let state = app.state::<AppState>();
    crate::ranking::loaded(app);
    let (titled, search, page_title) = {
        let mut c = state.site.lock();
        c.loaded = true;
        (!c.id.is_empty(), c.search.clone(), c.page_title.clone())
    };
    if titled && crate::race::on(&state) && !asks_for_a_person(&page_title) {
        press_play_soon(app, LABEL, &search);
    }
    if titled {
        let _ = w.eval("window.__apSwitch && window.__apSwitch(true)");
    }
    // a title with no link on this site: type its name into the site's search, then pick the result
    let (q, year) = {
        let c = state.site.lock();
        (c.search.clone(), c.year.clone())
    };
    if !q.is_empty() {
        let n = state.searches.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        if n < 6 {
            let _ = w.eval(search_script(&q, &year, n > 0));
        }
    }
}

/// "Next site" (the page's button or Alt+→): this site counts as given up on, and the UI opens the next best one.
#[cfg_attr(not(windows), allow(dead_code))]
fn switch_site(app: &AppHandle) {
    if app.state::<AppState>().site.lock().id.is_empty() {
        return;
    }
    log::info!("next site asked for");
    crate::ranking::end_early(app);
    let _ = app.emit("site-switch", ());
}

pub fn close(app: &AppHandle) {
    crate::ranking::end_early(app);
    crate::race::stop(app);
    if let Some(w) = app.get_webview_window(LABEL) {
        let _ = w.destroy();
    }
    player::focus_main(app);
    let _ = app.emit("site-closed", ());
}

/// A request the page made (WebView2's UI thread, so it must be quick).
/// `unseen` is the finder's page the request came from, None for the site window.
#[cfg_attr(not(windows), allow(dead_code))]
pub fn on_request(app: &AppHandle, url: &str, headers: BTreeMap<String, String>, unseen: Option<u64>) {
    let state = app.state::<AppState>();
    let seen = with_sniffer(&state, unseen, |s| s.request(url, &headers, |h| state.blocked(h)));
    match seen.unwrap_or(Seen::Nothing) {
        Seen::Armed => armed(app, unseen),
        Seen::ProbeMp4 => {
            let app = app.clone();
            let url = url.to_string();
            tauri::async_runtime::spawn(async move {
                let state = app.state::<AppState>();
                if crate::net::content_length(&state, &url, &headers).await.unwrap_or(0) > WHOLE_MOVIE_BYTES {
                    let seen = with_sniffer(&state, unseen, |s| s.manifest(&url, false, headers, |_| false));
                    if seen == Some(Seen::Armed) {
                        armed(&app, unseen);
                    }
                }
            });
        }
        _ => {}
    }
}

/// An answer that is a playlist by its type. One whose address says so too was seen when it was asked for.
#[cfg_attr(not(windows), allow(dead_code))]
fn on_playlist(app: &AppHandle, url: &str, dash: bool, headers: BTreeMap<String, String>, unseen: Option<u64>) {
    let state = app.state::<AppState>();
    let path = anant_core::sniffer::path(url);
    if path.ends_with(".m3u8") || path.ends_with(".mpd") || !url.starts_with("http") {
        return;
    }
    if with_sniffer(&state, unseen, |s| s.manifest(url, dash, headers, |h| state.blocked(h))) == Some(Seen::Armed) {
        armed(app, unseen);
    }
}

fn with_sniffer<T>(state: &AppState, unseen: Option<u64>, f: impl FnOnce(&mut anant_core::sniffer::Sniffer) -> T) -> Option<T> {
    match unseen {
        Some(id) => crate::finder::with(state, id, |p| f(&mut p.sniffer)),
        None => Some(f(&mut state.sniffer.lock())),
    }
}

fn armed(app: &AppHandle, unseen: Option<u64>) {
    match unseen {
        Some(id) => {
            crate::finder::with(&app.state::<AppState>(), id, |p| p.tell(crate::finder::Event::Stream));
        }
        None => schedule_handoff(app),
    }
}

/// The site window's page asked for a stream: LetsPlayer takes it. With LetsPlayer off, or when the page was asked for
/// (Servers, Open the site), the page plays it itself; P still hands it over.
fn schedule_handoff(app: &AppHandle) {
    let app = app.clone();
    tauri::async_runtime::spawn(async move {
        tokio::time::sleep(std::time::Duration::from_millis(HANDOFF_DELAY_MS)).await;
        let state = app.state::<AppState>();
        let Some(mut hit) = ({ let h = state.sniffer.lock().found(); h }) else { return };
        if !crate::race::on(&state) || state.site.lock().own_player {
            crate::ranking::found(&app);
            return;
        }
        // what the user browses to plays also when it is silent
        let seen = hit.url.clone();
        crate::probe::whole(&state, &mut hit, || state.sniffer.lock().others(&seen)).await;
        if app.get_webview_window(LABEL).is_some() {
            handoff(&app, hit);
        }
    });
}

/// Gives the site window's stream to AnantPlayer and hides the page meanwhile.
pub fn handoff(app: &AppHandle, hit: Hit) {
    log::info!("hand-off {} ({} headers)", hit.url, hit.headers.len());
    let state = app.state::<AppState>();
    crate::race::stop(app);
    let subs = {
        let mut s = state.sniffer.lock();
        s.handed_off(&hit);
        crate::finder::subs_of(&s)
    };
    let c = state.site.lock().clone();
    let found_ms = crate::ranking::found(app);
    let req = PlayRequest { found_ms, ..request(&state, &c, &hit, subs) };
    if let Some(w) = app.get_webview_window(LABEL) {
        mute(app, true);
        let _ = w.eval("postMessage({ap: 'pause'}, '*')");
        let _ = w.hide();
    }
    send(app, req);
}

/// Plays a stream found out of sight.
pub fn play_found(app: &AppHandle, f: crate::finder::Found) {
    let state = app.state::<AppState>();
    let req = PlayRequest { found_ms: f.took.as_millis() as u64, spoken: f.speaks.clone(), ..request(&state, &f.ctx, &f.hit, f.subs) };
    *state.site.lock() = f.ctx;
    send(app, req);
}

/// What the player needs to know about a stream, named from the catalog title or else the page.
pub fn request(state: &AppState, c: &SiteContext, hit: &Hit, subs: Vec<Sub>) -> PlayRequest {
    let title = if c.title.is_empty() { anant_core::history::clean_title(&c.page_title) } else { c.title.clone() };
    let (season, number) = if c.episode > 0 {
        (c.season, c.episode)
    } else {
        anant_core::history::episode_of(&format!("{} {}", c.page_title, c.page_url)).unwrap_or((0, 0))
    };
    PlayRequest {
        url: hit.url.clone(),
        dash: hit.dash,
        audio: hit.audio.clone(),
        headers: hit.headers.clone(),
        title,
        episode: if number > 0 { format!("S{season} E{number}") } else { String::new() },
        season,
        episode_number: number,
        site: c.site.clone(),
        site_url: c.site_url.clone(),
        key: c.key.clone(),
        page_url: c.page_url.clone(),
        image: c.image.clone(),
        id: c.id.clone(),
        kind: c.kind.clone(),
        subs,
        start: -1.0,
        live: crate::sources::site_lists(state).live(&c.site_url),
        ..Default::default()
    }
}

/// The UI adds intro and credits times for a catalog title and then starts the player (`handoff` in watch.js).
fn send(app: &AppHandle, req: PlayRequest) {
    if !req.id.is_empty() {
        let _ = app.emit("handoff", &req);
        return;
    }
    if let Err(e) = player::play(app, req) {
        let _ = app.emit("error", e);
        restore(app);
    }
}

// ---- commands ----

#[tauri::command]
pub async fn open_site(app: AppHandle, url: String, ctx: Option<SiteContext>) -> Result<(), String> {
    let mut ctx = ctx.unwrap_or_default();
    if ctx.site_url.is_empty() {
        ctx.site_url = url.clone();
    }
    if ctx.site.is_empty() {
        ctx.site = anant_core::util::host_of(&url);
    }
    open(&app, &url, ctx)
}

/// A catalog title, on every site worth trying for it, best first (see `race.rs`).
#[tauri::command]
/// `want`: the audio language set, when there is one.
pub async fn open_title(app: AppHandle, line: Vec<crate::finder::Entry>, want: Option<crate::finder::Want>) -> Result<(), String> {
    crate::race::start(&app, line, want.filter(|w| !w.code.is_empty()))
}

/// The site's own page for a title AnantPlayer could not play, as the site shows it.
#[tauri::command]
pub async fn open_own(app: AppHandle, url: String, ctx: SiteContext) -> Result<(), String> {
    open(&app, &url, SiteContext { own_player: true, search: String::new(), ..ctx })
}

#[tauri::command]
pub async fn close_site(app: AppHandle) {
    close(&app);
}

// Window commands are async on purpose: on Windows a window made (or destroyed) inside a synchronous command
// deadlocks WebView2 and shows a blank window (Tauri docs, "Create windows in async commands").

#[tauri::command]
pub fn site_context(state: State<'_, AppState>) -> SiteContext {
    state.site.lock().clone()
}

#[cfg(windows)]
mod hooks {
    //! The raw WebView2 side. COM calls are `unsafe` because the compiler cannot check what the C++ side does;
    //! each one here only reads strings WebView2 gives us or hands it a response object it made itself.
    use super::*;
    use webview2_com::Microsoft::Web::WebView2::Win32::*;
    use webview2_com::{take_pwstr, NavigationCompletedEventHandler, WebResourceRequestedEventHandler, WebResourceResponseReceivedEventHandler};
    use windows::core::{Interface, HSTRING, PWSTR};

    pub fn install(app: AppHandle, pw: tauri::webview::PlatformWebview, unseen: Option<u64>) {
        unsafe {
            match install_inner(app, pw, unseen) {
                Ok(()) => log::info!("WebView2 request hook installed"),
                Err(e) => log::error!("WebView2 hooks: {e}"),
            }
        }
    }

    /// Windows keeps the window open and draws nothing of it, nor does it take clicks.
    pub fn cloak(w: &tauri::WebviewWindow) -> Result<(), String> {
        use windows::Win32::Graphics::Dwm::{DwmSetWindowAttribute, DWMWA_CLOAK};
        let hwnd = w.hwnd().map_err(|e| e.to_string())?;
        let on = windows::core::BOOL::from(true);
        unsafe { DwmSetWindowAttribute(windows::Win32::Foundation::HWND(hwnd.0), DWMWA_CLOAK, (&raw const on).cast(), size_of_val(&on) as u32) }.map_err(|e| e.to_string())
    }

    pub fn mute(pw: &tauri::webview::PlatformWebview, on: bool) {
        unsafe {
            if let Ok(core) = pw.controller().CoreWebView2() {
                if let Ok(c8) = core.cast::<ICoreWebView2_8>() {
                    let _ = c8.SetIsMuted(on);
                }
            }
        }
    }

    unsafe fn header(h: &ICoreWebView2HttpRequestHeaders, name: &str) -> Option<String> {
        let mut v = PWSTR::null();
        unsafe { h.GetHeader(&HSTRING::from(name), &mut v).ok()? };
        let s = take_pwstr(v);
        if s.is_empty() {
            None
        } else {
            Some(s)
        }
    }

    /// What the video's server wants to see again from the player.
    unsafe fn page_headers(req: &ICoreWebView2WebResourceRequest) -> BTreeMap<String, String> {
        let Ok(h) = (unsafe { req.Headers() }) else { return BTreeMap::new() };
        ["Referer", "Origin", "User-Agent", "Cookie"].into_iter().filter_map(|name| Some((name.to_string(), unsafe { header(&h, name) }?))).collect()
    }

    unsafe fn install_inner(app: AppHandle, pw: tauri::webview::PlatformWebview, unseen: Option<u64>) -> windows::core::Result<()> {
        unsafe {
            let core: ICoreWebView2 = pw.controller().CoreWebView2()?;
            let env = pw.environment();
            let filter = HSTRING::from("*");
            // requests from iframes and workers too: video players almost always live in an iframe
            match core.cast::<ICoreWebView2_22>() {
                Ok(c22) => c22.AddWebResourceRequestedFilterWithRequestSourceKinds(
                    &filter,
                    COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL,
                    COREWEBVIEW2_WEB_RESOURCE_REQUEST_SOURCE_KINDS_ALL,
                )?,
                Err(_) => core.AddWebResourceRequestedFilter(&filter, COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL)?,
            }
            let mut token = 0i64;
            // a page that does not load at all, or answers with an error page
            let fail_app = app.clone();
            core.add_NavigationCompleted(
                &NavigationCompletedEventHandler::create(Box::new(move |_, args| {
                    let Some(args) = args else { return Ok(()) };
                    let mut error = COREWEBVIEW2_WEB_ERROR_STATUS::default();
                    args.WebErrorStatus(&mut error)?;
                    let mut status = 0i32;
                    if let Ok(a2) = args.cast::<ICoreWebView2NavigationCompletedEventArgs2>() {
                        a2.HttpStatusCode(&mut status)?;
                    }
                    // 503 and 403 are also what a human check answers with
                    let broken = matches!(status, 404 | 410 | 500..=502 | 504..);
                    // ours were refused or replaced by another page, those say nothing
                    let stopped = [COREWEBVIEW2_WEB_ERROR_STATUS_UNKNOWN, COREWEBVIEW2_WEB_ERROR_STATUS_OPERATION_CANCELED, COREWEBVIEW2_WEB_ERROR_STATUS_CONNECTION_ABORTED].contains(&error);
                    if !broken && (status != 0 || stopped) {
                        return Ok(());
                    }
                    match unseen {
                        Some(id) => {
                            crate::finder::with(&fail_app.state::<AppState>(), id, |p| p.tell(crate::finder::Event::Trouble));
                        }
                        None => page_trouble(&fail_app, &format!("HTTP {status}, error {}", error.0)),
                    }
                    Ok(())
                })),
                &mut token,
            )?;
            // a playlist whose address does not look like one is known by what its answer says it is
            if let Ok(c2) = core.cast::<ICoreWebView2_2>() {
                let app = app.clone();
                c2.add_WebResourceResponseReceived(
                    &WebResourceResponseReceivedEventHandler::create(Box::new(move |_, args| {
                        let Some(args) = args else { return Ok(()) };
                        let mut value = PWSTR::null();
                        if args.Response()?.Headers()?.GetHeader(&HSTRING::from("Content-Type"), &mut value).is_err() {
                            return Ok(());
                        }
                        let kind = take_pwstr(value).to_ascii_lowercase();
                        let dash = kind.contains("dash+xml");
                        if !dash && !kind.contains("mpegurl") {
                            return Ok(());
                        }
                        let req = args.Request()?;
                        let mut uri = PWSTR::null();
                        req.Uri(&mut uri)?;
                        on_playlist(&app, &take_pwstr(uri), dash, page_headers(&req), unseen);
                        Ok(())
                    })),
                    &mut token,
                )?;
            }
            core.add_WebResourceRequested(
                &WebResourceRequestedEventHandler::create(Box::new(move |_, args| {
                    let Some(args) = args else { return Ok(()) };
                    let req = args.Request()?;
                    let mut uri = PWSTR::null();
                    req.Uri(&mut uri)?;
                    let uri = take_pwstr(uri);
                    if !uri.starts_with("http") {
                        return Ok(());
                    }
                    let state = app.state::<AppState>();
                    let host = anant_core::util::host_of(&uri);
                    // the page's "the user is clicking here" ping (ALL_FRAMES_JS): answered locally, never sent out
                    if host == CONTROL_HOST {
                        if let Some(id) = unseen {
                            // nobody clicks or watches there; the page only answers about a language, or says it cannot play
                            if uri.contains("/trouble") {
                                crate::finder::with(&state, id, |p| p.tell(crate::finder::Event::Trouble));
                            }
                            if uri.contains("/lang") {
                                crate::finder::with(&state, id, |p| p.tell(if uri.contains("none=1") { crate::finder::Event::NoLanguage } else { crate::finder::Event::Language { on: uri.contains("on=1"), sure: !uri.contains("several=1") } }));
                            }
                        } else if uri.contains("/playing") {
                            crate::ranking::proved(&app);
                        } else if uri.contains("/trouble") {
                            page_trouble(&app, uri.split_once('?').map_or("", |(_, what)| what));
                        } else if uri.contains("/switch") {
                            let app = app.clone();
                            tauri::async_runtime::spawn(async move { switch_site(&app) });
                        } else {
                            crate::ranking::interacted(&app);
                        }
                        let resp = env.CreateWebResourceResponse(None, 204, &HSTRING::from("No Content"), &HSTRING::new())?;
                        args.SetResponse(&resp)?;
                        return Ok(());
                    }
                    if state.blocked(&host) {
                        let resp = env.CreateWebResourceResponse(None, 403, &HSTRING::from("Blocked"), &HSTRING::new())?;
                        args.SetResponse(&resp)?;
                        return Ok(());
                    }
                    on_request(&app, &uri, page_headers(&req), unseen);
                    Ok(())
                })),
                &mut token,
            )?;
        }
        Ok(())
    }
}
