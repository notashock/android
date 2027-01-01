# Third-party software and data

Let's Play is a fork of [AnantPlay](https://github.com/AnantPlay/android) and MIT licensed (see `LICENSE`). It includes, or downloads at build or run time, the following.

## Libraries in the app

| Component | License | Used for |
| --- | --- | --- |
| [AndroidX Media3](https://github.com/androidx/media) (ExoPlayer) 1.11.1 | Apache-2.0 | the native player (`libs/media3-*.jar`) |
| [OkHttp](https://github.com/square/okhttp) 4.12.0 and [Okio](https://github.com/square/okio) 3.6.0 | Apache-2.0 | HTTP/2 connections for the native player (`libs/okhttp-*.jar`, `libs/okio-*.jar`) |
| [Kotlin standard library](https://github.com/JetBrains/kotlin) 1.9.25 | Apache-2.0 | required by OkHttp |
| [AndroidX WebKit](https://developer.android.com/jetpack/androidx/releases/webkit) 1.12.1 | Apache-2.0 | WebView features (`libs/androidx-webkit-*.jar`) |
| [Guava](https://github.com/google/guava) (Android flavor) | Apache-2.0 | required by Media3 |
| [boringtun](https://github.com/cloudflare/boringtun) | BSD-3-Clause | WireGuard, for the in-app WARP tunnel (`warp-rs/`, built into `libwarp.so`) |
| [smoltcp](https://github.com/smoltcp-rs/smoltcp) | 0BSD | userspace networking for the tunnel |
| [rustls](https://github.com/rustls/rustls), [ring](https://github.com/briansmith/ring) | Apache-2.0 / ISC / MIT, Apache-2.0 AND ISC | the tunnel's HTTPS and cryptography |
| [webpki-roots](https://github.com/rustls/webpki-roots) (Mozilla's certificate list) | CDLA-Permissive-2.0 | the tunnel's HTTPS |
| [polling](https://github.com/smol-rs/polling), [socket2](https://github.com/rust-lang/socket2), [serde_json](https://github.com/serde-rs/json) | MIT / Apache-2.0 | the tunnel |

The Windows app's tunnel (`warp/`) uses [wireguard-go](https://git.zx2c4.com/wireguard-go) (MIT), [gVisor](https://github.com/google/gvisor) netstack (Apache-2.0) and [golang.org/x](https://pkg.go.dev/golang.org/x) (BSD-3-Clause) instead.

## Data fetched at build or run time (not stored in this repository)

| Source | What for |
| --- | --- |
| [HaGeZi DNS blocklists](https://gitlab.com/hagezi/mirror) (GPL-3.0) | the ad and pop-up domain list (refreshed weekly) |
| [Cinemeta](https://v3-cinemeta.strem.io) | posters, titles and episode lists |
| OpenSubtitles through the [Stremio addon](https://opensubtitles-v3.strem.io) | subtitles in the native player |
| [TMDB](https://www.themoviedb.org) | your country's rows (through the [TMDB Stremio addon](https://tmdb.elfhosted.com)), and the language New / Popular rows and brand pages, built daily and weekly by [AnantPlay/scraper](https://github.com/AnantPlay/scraper) |
| [Kitsu](https://kitsu.io) | anime lists (through the [Kitsu Stremio addon](https://anime-kitsu.strem.fun)) |
| [Tenor](https://tenor.com)'s CDN (`media.tenor.com`) | three cat GIFs on the loading screen, only when you turn the cats on in Settings: fetched once and kept on the device (not bundled; they belong to their creators) |
| Cloudflare WARP | the optional tunnel; registered through Cloudflare's own endpoint at first start |

Sites, channel playlists and title links come only from the sources a user adds in *Settings, Sources*; the app carries none. The list Let's Play offers by default is [AnantPlay/index](https://github.com/AnantPlay/index).

This product uses the TMDB API but is not endorsed or certified by TMDB. Let's Play is not affiliated with or endorsed by Cloudflare, Tenor, Stremio, OpenSubtitles, TMDB, Kitsu, the maintainers of any source, or any streaming site.

## Icons

| Component | License | Used for |
| --- | --- | --- |
| [Material Symbols](https://github.com/google/material-design-icons) by Google (Rounded, filled) | Apache-2.0 | the player icons (`res/drawable/ic_p_*.xml`, `ic_pb_*.xml`) |

## Fonts

[Noto Sans Sinhala](https://github.com/notofonts/sinhala), © The Noto Project Authors, is distributed under the SIL Open Font License 1.1. The [license and copyright notice](assets/NotoSansSinhala-OFL.txt) are included alongside the font in both APKs. The file is the unmodified `fonts/NotoSansSinhala/hinted/ttf/NotoSansSinhala-Regular.ttf` from that repository (SHA-256 `9e32612d47004552f3125e78648a9e2e7899a216ccd3cefbb93a9b5f4c809feb`); it draws Sinhala subtitles on devices that lack a Sinhala font.
