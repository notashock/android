# Changelog

Only the current version is kept here: each `vX.Y.Z` tag publishes the TV and Android APKs, and this section becomes the release notes. The Windows app's releases (`desktop-vX.Y.Z` tags) take theirs from a section named `## Windows X.Y.Z`.

## Windows 0.5.2

### ✨ New
- **Your audio language, from the start**: with an audio language set, several sites are searched for it at once. A film found in another language waits a few seconds for yours (Play it now skips that), then it starts as it is and the search goes on behind it.
- **Nothing is missed**: the app now also finds languages behind an icon or a settings menu, in lists that open in two steps, in buttons drawn as plain boxes, in labels such as "HIN" or "Hindi (Eng Sub)", on a page of their own, and the ones only the video itself names.
- **Skipped sites are checked too**: those you skipped, those that were slow or failed (they get a second try), and those that first check if you are a person, which often passes by itself. The app remembers which sites have your language and asks those first.
- **It has to stream**: a site only counts when the sound in your language really comes. Should the new stream break off soon after, the film goes back to where it played and the search goes on.
- **See what happens**: a pill at the top says which sites are being asked and how far each one is, and can stop the search.
- **A circle turns until the picture is there**, not only until the player opens.
- Gujarati, Punjabi and Urdu are in the list of audio languages.
- Lighter: fewer sites are opened at once when memory is short, and none while the film itself is waiting for data.
- The button for a new version no longer stays away when the app finds the update while it is still starting.

## 2.36.3

### 🛠 Fixed
- **Films without sound** (Ghostflix, for one): some sites send the picture and the sound as two streams, and the app took only the picture. Now it finds the sound that belongs to it, for playing, downloading and casting.
- Sound that a playlist forgets to mention is played too.
- When a film still has no sound, or none that the device can decode, the app goes on to the next site.

## 2.36.2

### ✨ New
- **Your audio language, from the start**: with an audio language set, every film and episode that starts without it is looked for on other sites behind the picture, and it moves over at the same second. On mobile data only the six likeliest sites are asked.
- **Nothing is missed**: the app now also finds languages behind an icon or a settings menu, in lists that open in two steps, in buttons drawn as plain boxes, in labels such as "HIN" or "Hindi (Eng Sub)", on a page of their own, and the ones only the video itself names.
- **Skipped sites are checked too**: those you skipped, those that were slow or failed (they get a second try), and those that first check if you are a person, which often passes by itself. The app remembers which sites have your language and asks those first.
- **It has to stream**: a site only counts when the sound in your language really comes. Should the new stream break off soon after, the film goes back to where it played and the search goes on.
- **See what happens**: a pill at the top says which sites are being asked and how far each one is, and can stop the search.
- **A circle turns until the picture is there**, not only until the player opens.
- Gujarati, Punjabi and Urdu are in the list of audio languages.
- Lighter: fewer sites are opened at once when memory is short, and none while the film itself is waiting for data.

## Windows 0.5.1

### ✨ New
- **For you**: Home has rows of movies, TV shows and anime that fit what you watched. It goes by genre, language, rating and how recent a title is. What you finished counts most, what you left after a few minutes hardly, and older titles count less and less. What you already watched or have on My list is left out.
- **A model that learns by itself**: after five titles of a kind, a small model trains on your history and finds habits of its own, such as only new films or only well-known ones. It trains again each time you watch something.
- **Because you watched**: a row that starts from the last title you watched.
- **By language**: pick a language on Home for its movies, TV shows and anime, the ones that fit you first. Languages you watch and those of your country come first. The anime row has shows with a dub in that language, Hindi, Tamil and Telugu included.
- All of this is worked out on your device. Your history is not sent anywhere.

## 2.36.1

### ✨ New
- **For you**: Home has rows of movies, TV shows and anime that fit what you watched. It goes by genre, language, rating and how recent a title is. What you finished counts most, what you left after a few minutes hardly, and older titles count less and less. What you already watched or have on My list is left out.
- **A model that learns by itself**: after five titles of a kind, a small model trains on your history and finds habits of its own, such as only new films or only well-known ones. It trains again each time you watch something.
- **Because you watched**: a row that starts from the last title you watched.
- **By language**: pick a language on Home for its movies, TV shows and anime, the ones that fit you first. Languages you watch and those of your country come first. The anime row has shows with a dub in that language, Hindi, Tamil and Telugu included.
- All of this is worked out on your device. Your history is not sent anywhere.

## Windows 0.5.0

### ✨ New
- **Updates in the app**: when a newer version is out, a button shows at the top of the window. It tells what changed, downloads the installer and checks it, then installs it and opens the new version. Settings, Your data has Check now and a switch for looking automatically.
- **No site is shown while a title loads.** In 0.4.0 the sites tried in the background could open in a window without a title bar or a close button, in the middle of the screen. They now work in windows that Windows does not draw at all, and cannot go full screen.
- **A loading screen in the app itself**: which site is being tried and how far it is, **Next site** (Alt+→) and **Cancel** (Esc).
- **Faster loading**: up to three sites are tried at once instead of two. A site that fails, says it cannot play or asks whether you are a person is replaced at once, and the film no longer waits for its intro times.
- **Films without sound**: some sites send picture and sound as two streams, and the app took only the picture. It now finds the playlist that names both, or plays the two together, also in downloads and on a TV. A site whose film has no sound at all is passed over.
- **New subtitle list in the player.** "Find subtitles" used to open in the main window, behind the film. Now everything is in one list over the film: the film's own subtitles, the site's files by name, and what OpenSubtitles has, your language first. **Try another** takes the next file when the text or timing is wrong. Size, height and timing have − and + buttons, and size and height stay for the next film.
- What you picked stays on when the film goes on from another site, and a site's file in a language that is not yours no longer comes on by itself.
- Without an internet connection the app says so, and no longer counts it against the sites.
- **Sites with several audio languages go first.** The app remembers which sites' films really had more than one, and until it has seen one it goes by the site list's "Dual Audio" tag. A site that often fails still goes below one that works.

## 2.36.0

### ✨ New
- **Sites with several audio languages go first.** The app remembers which sites' films really had more than one, and until it has seen one it goes by the site list's "Dual Audio" tag. A site that often fails still goes below one that works.

## 2.35.0

### 🏷️ Renamed
- **AnantPlay is now Let's Play**, and its player is LetsPlayer. It installs over the app you have: history, settings, sources and sign-ins stay, and phones and TVs on either name still cast to each other.
- New downloads go to *Download/LetsPlay*, unless you picked a folder yourself. Finished ones stay where they are.

### ✨ New
- **New streaming engine**: Watch opens your best site, and a second one joins unseen when the first is slower than usual. The first stream that really plays wins. This replaces waiting up to 30 seconds on each site in turn.
- **Streams are tested before the player opens**: the playlist is read and the first piece of video fetched, so a dead link moves on without an error screen.
- **A film that breaks off goes on by itself**, at the same second: first the same address again, then a fresh link from the site's page, then another site.
- **Video is kept on disk while it plays**, so seeking back does not download it again, and the player keeps its connections open (HTTP/2).
- **Sites are ranked by what really played**: a site gets its point after 30 seconds of film, not when a stream is found.
- **Back in the player returns to the app**, to the screen you came from, and no longer to the site. The same goes for a site's own player. Servers in the player still opens another server.
- **The player does it all**: a film opened from the app no longer hands you over to the site's page. A plain opening screen stays until a stream plays. When no site has one, it says so and offers Try again and Open the site.
- **Errors are noticed sooner**: a page that says it cannot play, an error page or a player that stands still makes the next site start at once. Up to 8 sites are tried, and the next one joins after 2.5 to 8 seconds.
- **New player look**, like YouTube's: play in the middle, the title and settings at the top, the time and a thin seek bar at the bottom. Double-tap a side for 10 seconds.
- **Lock**: hides the controls and ignores touches until you tap the unlock button.
- **Picture size button**: Fit to screen, Fill, 16:9, 4:3, 18:9, 21:9 and Stretch. A pinch stops at fixed stages: Fit, Fill, 150%, 200% and the most there is.
- **Swipes keep clear of Android's own**: a swipe that starts at the screen's edge is the system's, and one the system takes over is undone.
- **Less memory and battery**: a smaller buffer in memory, and nothing is drawn for controls that are hidden.
- **A Back arrow on every pop-up**, in the player and in the rest of the app. A list opened from another list goes back to that one.

### 📦 Smaller
- **The app is about a third of its size**: about 4.5 MB instead of 12.6 MB. The WARP helper is rewritten in Rust (1.4 MB instead of 7.8 MB, both processor types together), and the build leaves out library code the app never uses.
- Your WARP account and settings are kept.

### 🐞 Fixed
- **The audio language setting does something**: a pick in the player used to change only streams with several marked tracks, and said it had worked when nothing changed. It now also takes tracks that are only named, then the site's own language buttons and servers, then looks for the title in that language on other sites while the film plays on. It moves over at the same second, or says that no site has it. The Audio list has a way back to the stream before. The Windows app has the setting now too.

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
