# Changelog

Only the current version is kept here: each `vX.Y.Z` tag publishes the TV and Android APKs, and this section becomes the release notes.

## Renamed

- **AnantPlay is now LetsPlay**, and its player is LetsPlayer. It installs over the app you have: history, settings, sources and sign-ins stay, and phones and TVs on either name still cast to each other.
- New downloads go to *Download/LetsPlay*, unless you picked a folder yourself. Finished ones stay where they are.

## 2.34.1

### 🐞 Fixed
- **Ads are blocked again on a new install**: the ad list's GitHub account was taken down, so 2.34.0 was built with an empty list and could not download one. The app now gets it from the author's GitLab copy, and a release is no longer built without it.

The new look is described under 2.34.0.

## 2.34.0

### ✨ New
- **New look on phone and TV**: one palette and one set of line icons, bigger text and touch targets, pages that run under the status bar, and a floating tab bar (a floating rail on TV) that the page slides under. The Windows app now looks the same.
- **Liquid glass**: the bars bend and blur the page behind them, drawn on the graphics chip (Android 13; plain blur on Android 12, solid panels before that). Settings, Liquid glass turns it off.
- **Home**: swipe between the featured titles, Watch and My list buttons on them, and room kept for them so the page no longer jumps when they load.
- **A series on the phone shows its episodes sooner**: the first 5 sites, then More.
- **Settings use switches** for everything that is on or off.
- **Back button on every inner page**, next to the title.
- **Player menus are floating panels** that leave the film in view.
- **Search**: recent searches are buttons under the box, no longer a list that covers the page.

## 2.33.0

### ✨ New
- **AnantPlayer is the default again**: turned back on once for everyone who had switched it off. "Use the site's player" in the player now keeps only that one site on its own player (Menu on that site's page turns AnantPlayer back on there); Settings still turns it off everywhere.
- **More videos reach AnantPlayer**: playlists a site serves under plain addresses as `audio/mpegurl` or `application/dash+xml`, playlists fetched as a Blob, streams fetched by a site's service worker, and films a page's `<video>` plays as a plain file (MP4, WebM, MKV, also with no extension, over 10 minutes so ads are left out).
- **A server that refused AnantPlayer gets another try after a day**, instead of staying on the site's player for the whole version.
- **Playback settings** (player, More): every choice in one list, also when the stream has a single option: quality (with its bitrate), Auto quality mode, highest quality, audio track (with its codec), default audio language, subtitles, speed, zoom, sound boost, servers.
- **Auto quality mode** (Settings and Playback settings): Adaptive, Always best, or Data saver.
- **The quality you pick is remembered**: the next videos start in it (or the nearest below), until you pick Auto.
- **Quality list shows the bitrate** of each choice.
- **Sites switch sooner**: a site that does not load (no connection to it, or an error page like 502 or 404) moves to the next best site at once, and so does a title whose stream AnantPlayer cannot play, instead of falling back to the site's own player.
- **TV: the remote drives site pages**: arrows move a highlight between the site's buttons and links, OK presses, and on a video OK pauses and left / right seek. Hold OK 5 s (or Settings, Cursor on sites) for the cursor.

## 2.32.0

### ✨ New
- **Sites switch by themselves**: when a site shows no video for a title within 30 s (45 s when it has to search), the title opens on the next best site, up to 5 sites. While you press things on the page (a server, Play) it waits 45 s after your last press, up to 3 minutes.
- **Next site**: Menu on a site page opens the title on the next best site right away.
- **Watch on learns**: sites are ordered by how well they worked for you lately: how often they started a video, how fast, and recent failures. Old results fade over a couple of weeks, and rarely tried sites still get a turn now and then. Your own order (hold a site, Move) still comes first.

## 2.31.0

### ✨ New
- **Watch on, by kind**: a title's sites sit under chips: *Best* (the sites that open this title's own page, and your favorites), then one per kind of site (all-in-one, one server, many servers, free with ads, archives...). Each site shows under one chip only, 10 at a time with **More** for the next 10, on compact cards.
- **Full addresses on site cards**: the site's own address instead of its list name, so a site and its new address tell apart; a long one shrinks to fit. A `*` after it means the site has mirrors: hold OK on it to open one. On a title page, a mirror opens the title there, not its front page.
- **One press plays**: OK (or a tap) on a site on a title page plays it, on a TV as on a phone, for series too; the site is remembered for Watch and the episodes.
- **New and Popular on All**: the Movies and TV tabs with the All chip have a New row and a Popular row (the most watched of every language), then the full list, like a language's page.
- **App links**: `anantplay://` links open any tab or page from other apps, launchers or a computer (for example `anantplay://movies?lang=Hindi`, `anantplay://title/movie/tt1375666`, `anantplay://search?q=batman`, `anantplay://sites/Movies`).

### 🔧 Changed
- **AnantPlayer off now means off**: the site works on its own, as in a browser: no AnantPlayer button on the page, and the app no longer types the title, presses Play or picks episodes for you.
- **Player on a phone**: the Quality button is back in the button row.

### 🐛 Fixed
- **The IPTV tab kept redrawing** (and lagged) when no channel list was added.
- **TV: the focused Watch button** lost its left edge.
- **A title opened by its link alone** had no name.
