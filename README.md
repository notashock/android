<p align="center">
  <img src="docs/banner.png" alt="Let's Play" width="560">
</p>

<p align="center">
  <b>Any streaming site, a real player.</b><br>
  A TV-first Android app that opens the sites you choose, finds the video they play, and plays it in a native player.
</p>

<p align="center">
  <a href="https://github.com/notashock/letsplay/releases/latest"><img alt="Release" src="https://img.shields.io/github/v/release/notashock/letsplay?color=ff3b5c"></a>
  <a href="https://github.com/notashock/letsplay/actions/workflows/build.yml"><img alt="Build" src="https://img.shields.io/github/actions/workflow/status/notashock/letsplay/build.yml?branch=main"></a>
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3ddc84">
  <img alt="License" src="https://img.shields.io/badge/license-MIT-blue">
</p>

<p align="center">
  <a href="https://github.com/notashock/letsplay/releases/latest">Download</a> ·
  <a href="https://anantplay.github.io/android/">Documentation</a> ·
  <a href="https://anantplay.github.io/android/guide.html">User guide</a> ·
  <a href="https://ko-fi.com/champdev">Support</a>
</p>

<p align="center">
  <img src="docs/screenshots/player.jpg" alt="LetsPlayer" width="760">
</p>

## What it does

**Watch**
- Opens the sites you add, finds the video a page starts and plays it in **LetsPlayer**, a hardware-accelerated player. Prefer the site's own player? Turn LetsPlayer off in Settings or from the player
- The site's servers, qualities, episodes and languages (Sub / Dub on anime) become player buttons; Previous / Next episode, skip intro, speed, zoom, volume and dialog boost, picture in picture
- Resumes where you stopped, on any site; Continue watching opens the title with Resume and Restart

**Find**
- Home, Movies, TV, Anime and Sports tabs: new and popular titles in your country's languages, streaming services, studios and a kids section; only titles that are already out
- Recommendations from what you watched, worked out on the device, and movies, series and dubbed anime by language
- Language and genre chips that work together; one search for titles, channels and sites, by typing or by voice
- Title pages with ratings, cast, age rating, trailer and similar titles; pick the site to watch on, your most used first
- Live sports: what is on now and what is coming up
- Favorites and My list

**Subtitles, downloads, cast**
- Subtitles in any language: the stream's own, search across several sources, your own addon, automatic sync to the speech, size / color / position
- Downloads movies and episodes (HLS and DASH) as seekable MP4 files
- Casts from the phone to a TV (Let's Play, Chromecast or DLNA); the phone becomes the remote

**IPTV**
- Playlists, single streams, Xtream Codes and Stalker portals you add; categories, countries, language chips, pins and favorites
- Offline channels are checked and hidden; an optional Mature category, off by default

**Sites and network**
- Works with a TV remote (focus or pointer) and with touch
- Blocks ads, pop-ups and redirects; **Light pages** skips GIFs, background clips and page animation so sites open faster on weak TVs
- Optional in-app Cloudflare WARP for blocked sites: no VPN permission, no root

**Yours**
- Ships with no sites or channels: you add sources in *Settings, Sources*, or your own site or index
- Sync with Simkl, PunchPlay, MyAnimeList and AniList; your own AIOMetadata setup for titles and lists
- In English, Hindi, Spanish, Portuguese, German, Arabic and Indonesian. No account, no analytics. Updates itself
- Also for [Mac](https://github.com/AnantPlay/mac/releases/latest) and [Windows](https://github.com/notashock/letsplay/releases)

How each of these works is in the [user guide](https://anantplay.github.io/android/guide.html).

## Install

From [Releases](https://github.com/notashock/letsplay/releases/latest): `LetsPlay-TV-vX.Y.Z.apk` for Android TV, Google TV, Fire TV and boxes, `LetsPlay-Android-vX.Y.Z.apk` for phones and tablets. Android 8.0 or newer. The app updates itself.

**Fire TV:** turn on developer options (*Settings → My Fire TV → About*, press the device name 7 times), install **Downloader**, allow it under *Developer options → Install unknown apps*, then enter `https://github.com/notashock/letsplay/releases/latest/download/LetsPlay-TV.apk`.

Every APK is built from this repository by GitHub Actions; check yours against `SHA256SUMS.txt` in the release.

## Build

```sh
warp-rs/build.sh   # WARP helper (Rust, Android NDK)
./build.sh      # Android SDK 34, JDK 17+
```

Details in the [build guide](https://anantplay.github.io/android/build.html).

## Support

Let's Play is a fork of [AnantPlay](https://github.com/AnantPlay/android), which is free and made in spare time. If it is useful to you: [support its author on Ko-fi](https://ko-fi.com/champdev).

## Legal

Let's Play is a browser and a media player. It hosts no video and ships no list of streams; the sources you add and what they serve belong to third parties, and what you watch is your responsibility. Components and data sources are listed in [THIRD_PARTY.md](THIRD_PARTY.md).

## License

[MIT](LICENSE)
