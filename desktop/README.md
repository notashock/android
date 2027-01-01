# Let's Play for Windows (Rust)

A native Windows port of the Let's Play Android TV app: it opens the streaming sites you add, spots the video a page
starts, and plays it in a real player. Built with **Rust + Tauri 2**, with **mpv** as the player.

## Why this stack

| Android piece | Windows piece | Why |
|---|---|---|
| `WebView` + `shouldInterceptRequest` | **WebView2** (Edge) via Tauri, with our own `WebResourceRequested` hook | WebView2 is already on every Windows 10/11 PC, and it is the only Windows web engine that lets a host app see *every* request a page makes, iframes included. That is what stream detection needs. |
| ExoPlayer ("LetsPlayer") | **mpv** in its own process, driven over JSON IPC, with our own controls (`player/anantplayer.lua`: laid out like YouTube's, with a lock and picture sizes) and the icon font of **uosc** | mpv decodes on the GPU (D3D11), plays HLS/DASH/every subtitle format, and a decoder crash can't take the app down. The IPC pipe gives Rust the position for *Continue watching* and lets it send commands. |
| Java app logic | **Rust** (`core/` and `app/src/`) | Fast start-up and low memory, and the compiler catches threading bugs (the sniffer is fed from WebView2's UI thread while the player runs on Tokio). |
| Android views | **HTML/CSS/JS** in `ui/` | Tauri renders the app's own screens in WebView2 too, so the TV look (sidebar, rows, posters) is plain CSS. |
| Own HLS/DASH downloader | **ffmpeg** (`-c copy`, `+faststart`) | Same result (seekable MP4, no re-encoding) in one process instead of 1,600 lines of muxer. |
| `warp/` Go helper | the same helper, built with `GOOS=windows` | It already supported Windows; the app passes its local proxy to WebView2, mpv, ffmpeg and its own HTTP client. |

## Layout

```
desktop/
  core/        anant-core: pure Rust, no Windows deps, unit-tested on any OS
    sources.rs   indexes and sources              (Sources.java)
    sites.rs     site rows, title links           (Sites.java, Cats.java)
    sniffer.rs   which request is the stream      (Sniffer.java)
    m3u.rs       IPTV playlists, Xtream            (Iptv.java)
    history.rs   Continue watching, resume        (History.java)
    adblock.rs   host blocklist                   (AdBlock.java)
  app/         the Tauri app
    src/browser.rs   site window, WebView2 hook, hand-off to the player   (WebActivity.java)
    src/race.rs      sites tried for a title, out of sight               (Race.java, Resolver.java)
    src/player.rs    mpv process + IPC, history, skip intro, buttons    (PlayerActivity.java)
    src/sources.rs   downloads/caches sources, sites, IPTV               (Sources/Sites/Iptv)
    src/downloads.rs ffmpeg downloads                                   (Downloads.java)
    src/cast.rs      DLNA + Chromecast with a header-adding relay       (Cast/Dlna/Chromecast)
    src/warp.rs      WARP helper as a local proxy                      (Warp.java)
    src/net.rs       the app's own HTTP, cached, through WARP          (Catalog.get)
    resources/       mpv, ffmpeg, warp.exe (filled by scripts/fetch-tools.ps1, not in git)
  ui/          the screens: Home, Movies, TV, Sports, Anime, IPTV, Search, title page, Downloads, Settings
  player/      anantplayer.lua (the player's bar), mpv.conf, input.conf shipped with the player
  scripts/     setup-dev.ps1 (one-time PC setup), fetch-tools.ps1 (mpv/uosc/ffmpeg/warp)
```

## Build on Windows

```powershell
# once: Git, Rust (MSVC), VS Build Tools (C++), WebView2, Node, Go, 7-Zip, then mpv/uosc/ffmpeg/warp
powershell -ExecutionPolicy Bypass -File desktop\scripts\setup-dev.ps1

cd desktop
cargo test                                  # core + app unit tests
cd app
npx --yes @tauri-apps/cli@2 dev             # run it
npx --yes @tauri-apps/cli@2 build           # installers in desktop\target\release\bundle\{nsis,msi}
```

GitHub Actions (`.github/workflows/windows-desktop.yml`) does the same on `windows-latest` and uploads
the `LetsPlay_x.y.z_x64_en-US.msi` installer as the run's artifact (the .msi itself, not a zip); pushing a
`desktop-vX.Y.Z` tag publishes it as a release.

## What works how (feature map)

- **Sites:** sources from Settings → Sources (the AnantPlay index or your own), rows per category and language, your own
  sites, mirrors (right-click a site). Ads, pop-ups and redirects are blocked (HaGeZi lists, weekly).
- **Stream detection:** every request of the page and its iframes goes through `Sniffer` (HLS before DASH, newest master
  playlist, whole-movie MP4s over 100 MB, subtitles, promo clips ignored, the old episode ignored after a switch). After
  700 ms the stream goes to LetsPlayer with the page's Referer/Origin/User-Agent.
- **Opening a title:** the app shows its own loading screen (`ui/js/loading.js`) with the sites being tried, Next site and
  Cancel. The sites work out of sight (`race.rs`, `finder.rs`): up to three at once, in windows Windows does not draw, and
  the first stream that passes the test plays. `page.js` reports a page that says it cannot play. When no site had it, the
  app offers Try again or the site's own page. A site's window opens only for browsing a site, or when you ask for it.
  LetsPlayer off in Settings: the page plays it, and the ▶ LetsPlayer button (or P) on the page hands it over.
- **Player:** resume where you stopped, intro/recap/credits skip (TheIntroDB, AniSkip; press S or automatic), quality,
  audio and subtitle tracks, subtitle search, speed, previous/next episode (catalog titles: the next episode's page on the
  same site; other sites: their Next button), Servers (back to the page), cast, download.
- **Catalog:** Home hero, Continue watching, My list, Movies/TV/Anime grids with genre chips and paging, title pages with
  episodes, cast, trailer, and Watch on (sites with a title link first, then the ones you use most).
- **Recommendations:** Home's For you, Because you watched and By language rows. `ui/js/taste.js` turns the history into a profile, trains a small model on it (`learn`) and
  ranks titles (the same rules as `Taste.java`, both tested against `tests/taste-cases.tsv`), `ui/js/foryou.js` fetches.
  `ui/dubs.json` says which anime have a dub in which language; `scripts/anime-dubs.py` makes it again.
- **IPTV:** playlist sources with language lists, your own M3U / single stream links, Xtream Codes, Stalker portals;
  groups, languages, favourites, search; channels that fail to start are hidden.
- **Sports:** live and coming-up events scored for your country, plus the sports and live TV sites.
- **Trackers:** Simkl and PunchPlay (device code), AniList and MyAnimeList (sign-in page); 80 % watched marks it.
- **Cast:** DLNA renderers (SSDP + AVTransport) and Chromecast (mDNS + Default Media Receiver); the PC relays the stream
  with the page's headers and rewrites HLS playlists so the TV can play it.
- **WARP:** Settings → Cloudflare WARP; no VPN driver, no admin rights.

## Site switching and the self-learning site order

Every time a catalog title opens on a site, the app times it (`app/src/ranking.rs`): the site *worked* when the
page starts a video (the sniffer sees a stream), *failed* when nothing plays within 30 s (45 s when it has to
search; while you click or type on the page the limit moves to 45 s after your last input, up to 3 min),
and was *abandoned* when you leave after 8 s or more without a video (half a failure). A failed site hands
the title to the next best site by itself, up to 5 sites (Settings → Switch sites by themselves). To switch by
hand, use the **⇄ Next site** button that shows at the top right of the page while the mouse moves, or **Alt+→**.

Each site keeps decayed successes and failures, an average time-to-video and its failures in a row, saved in
`%LOCALAPPDATA%\AnantPlay\site-stats.json`. The order of the Watch on list is (`core/src/ranking.rs`):

```text
score       = reliability × speed × penalty + exploration
reliability = (ok + 1) / (ok + fail + 2)        smoothed success rate, a new site starts at 0.5
speed       = 0.6 + 0.4 × e^(−avg_ms / 15000)
penalty     = 0.6^fails_in_a_row × (0.5 if it failed in the last 30 min)
exploration = 0.15 × √(ln(N + 1) / (n + 1))      UCB1: rarely tried sites still get tried
```

Results halve in weight every 14 days, so the order follows how sites behave now. The title page adds a small
bonus for sites that open the title directly, that you pick often, and that have no human check.

## Updates

The app asks GitHub for a newer `desktop-v*` release at start and every 6 hours (`app/src/update.rs`, `core/src/update.rs`).
The button in the title bar opens the notes; Download saves the MSI in `%LOCALAPPDATA%\AnantPlay\update` and checks it
against the SHA-256 GitHub gives for it; Install and restart closes the app, runs `msiexec /passive` (Windows asks for
an administrator) and opens the app again. The installer's log is `install.log` there. A debug build does not look by itself.

To release: raise the version (`Cargo.toml`, `Cargo.lock`, `app/tauri.conf.json`), name the section in `CHANGELOG.md`
`## Windows X.Y.Z`, and push the tag `desktop-vX.Y.Z`. `tests/windows-update.js` runs a whole update in the Windows build.

## Not the same as on Android (yet)

- English only (the Android app has 7 languages).
- The page's own server / quality / episode menus are not turned into player buttons (Android's `frame.js`);
  **Servers** returns to the page instead, where you pick and the new stream is handed over again.
- No TV-remote focus navigation (`spatnav.js`): this is a mouse-and-keyboard app. Keyboard: Esc/Alt+← back, Ctrl+F search.
- No AIOMetadata or Trakt (no client id in the Android app either).
- Not yet run on a real Windows machine at the time of the first PR: the WebView2 hook, mpv IPC and cast need testing there.
