//! `anant-core` holds everything in AnantPlay that does not touch a window, a WebView or a video decoder.
//!
//! Keeping this in its own crate (with no Tauri / Windows dependencies) means it builds and its unit tests
//! run on any OS with a plain `cargo test -p anant-core`. Each module is a port of one Java class of the
//! Android app (`src/me/champdev/weblock/*.java`); the doc comment of each module names it.

pub mod adblock;
pub mod engine;
pub mod history;
pub mod lang;
pub mod m3u;
pub mod ranking;
pub mod sites;
pub mod sniffer;
pub mod sources;
pub mod update;
pub mod util;
