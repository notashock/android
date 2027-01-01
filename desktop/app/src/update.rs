//! In-app updates (port of `Update.java`): looks for a newer release on GitHub, downloads its installer and runs it.
//!
//! Looked for at start and every [`EVERY`] while the app runs (Settings → Your data → About turns that off). Nothing is
//! downloaded before the user asks, and nothing is installed before they say so a second time: that closes the app.
//! The MSI is for the whole PC, so Windows asks for an administrator; a small `cmd` waits for the installer and starts
//! the app again afterwards, also when the user says no to that question.

use crate::state::AppState;
use crate::{downloads, player, warp};
use anant_core::update::{newer, pick, Release, RELEASES};
use serde::Serialize;
use sha2::{Digest, Sha256};
use std::path::{Path, PathBuf};
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager};
use tokio::io::{AsyncReadExt, AsyncWriteExt};

const EVERY: Duration = Duration::from_secs(6 * 3600);

#[derive(Default, Clone, Copy, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum Phase {
    #[default]
    Idle,
    Downloading,
    /// The installer is on disk.
    Ready,
    Installing,
}

#[derive(Default)]
pub struct Update {
    release: Option<Release>,
    phase: Phase,
    done: u64,
    error: String,
}

/// What the UI shows; sent with every `update` event too.
#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Status {
    current: String,
    /// "" when this is the newest version.
    version: String,
    notes: String,
    size: u64,
    done: u64,
    phase: Phase,
    error: String,
    /// The user does not want to hear about this version.
    skipped: bool,
    /// Film downloads that installing would stop.
    downloads: usize,
}

fn current(app: &AppHandle) -> String {
    app.package_info().version.to_string()
}

/// Another list of releases, for the test on a real Windows (desktop/tests/windows-update.js).
fn test_list() -> Option<String> {
    std::env::var("LETSPLAY_RELEASES").ok().filter(|s| !s.is_empty())
}

fn folder(state: &AppState) -> PathBuf {
    state.store.dir.join("update")
}

fn installer(state: &AppState, version: &str) -> PathBuf {
    folder(state).join(format!("LetsPlay_{version}.msi"))
}

fn status(app: &AppHandle) -> Status {
    let state = app.state::<AppState>();
    let downloads = state.downloads.lock().iter().filter(|d| d.status == "running").count();
    let u = state.update.lock();
    let r = u.release.clone().unwrap_or_default();
    Status {
        current: current(app),
        skipped: !r.version.is_empty() && state.store.str("updateSkip") == r.version,
        version: r.version,
        notes: r.notes,
        size: r.size,
        done: u.done,
        phase: u.phase,
        error: u.error.clone(),
        downloads,
    }
}

fn change(app: &AppHandle, f: impl FnOnce(&mut Update)) {
    f(&mut app.state::<AppState>().update.lock());
    let _ = app.emit("update", status(app));
}

async fn check(app: &AppHandle) -> Result<(), String> {
    let state = app.state::<AppState>();
    let text = crate::net::get_text(&state, &test_list().unwrap_or_else(|| RELEASES.into())).await.map_err(|e| {
        log::warn!("update check: {e}");
        "GitHub could not be reached".to_string()
    })?;
    let found = pick(&text, &current(app))?;
    if let Some(r) = &found {
        log::info!("update: {} is out", r.version);
    }
    // complete already, from before the app was closed: a download gets this name only when it is whole
    let ready = found.as_ref().is_some_and(|r| std::fs::metadata(installer(&state, &r.version)).is_ok_and(|m| m.len() == r.size));
    change(app, |u| {
        if matches!(u.phase, Phase::Idle | Phase::Ready) {
            u.phase = if ready { Phase::Ready } else { Phase::Idle };
            u.release = found;
        }
    });
    Ok(())
}

/// Runs as long as the app does.
pub async fn watch(app: AppHandle) {
    let state = app.state::<AppState>();
    let tried = state.store.str("updateTried");
    if !tried.is_empty() {
        state.store.set("updateTried", serde_json::Value::Null);
        if newer(&tried, &current(&app)) {
            log::warn!("update: {tried} was not installed, see {}", folder(&state).join("install.log").display());
            change(&app, |u| u.error = format!("{tried} was not installed"));
        }
    }
    clean(&folder(&state), &current(&app));
    loop {
        // a build made here to try something is not replaced by a release
        if state.store.bool("updateCheck", true) && (!cfg!(debug_assertions) || test_list().is_some()) {
            let _ = check(&app).await;
        }
        tokio::time::sleep(EVERY).await;
    }
}

/// Takes away installers that are of no use any more, and downloads that broke off.
fn clean(dir: &Path, current: &str) {
    for f in std::fs::read_dir(dir).into_iter().flatten().flatten() {
        let name = f.file_name().to_string_lossy().into_owned();
        let wanted = name.strip_prefix("LetsPlay_").and_then(|n| n.strip_suffix(".msi")).map(|v| newer(v, current));
        if !wanted.unwrap_or(name == "install.log") {
            let _ = std::fs::remove_file(f.path());
        }
    }
}

async fn download(app: &AppHandle, r: &Release) -> Result<(), String> {
    let state = app.state::<AppState>();
    if !r.url.starts_with("https://github.com/") && test_list().is_none() {
        return Err("The installer is not on GitHub".into());
    }
    let file = installer(&state, &r.version);
    let part = file.with_extension("part");
    let disk = |e: std::io::Error| format!("The installer could not be saved: {e}");
    tokio::fs::create_dir_all(folder(&state)).await.map_err(disk)?;
    let lost = |_| "The download broke off. Check the connection and try again".to_string();
    // the client's 40 seconds are for small answers: here only a server that goes quiet ends it
    let mut answer = state.http().get(&r.url).timeout(Duration::from_secs(6 * 3600)).send().await.and_then(|a| a.error_for_status()).map_err(lost)?;
    let mut out = tokio::fs::File::create(&part).await.map_err(disk)?;
    let (mut hash, mut done, mut shown) = (Sha256::new(), 0u64, 0u64);
    while let Some(bytes) = tokio::time::timeout(Duration::from_secs(45), answer.chunk()).await.map_err(|_| "The download stopped moving. Try again".to_string())?.map_err(lost)? {
        out.write_all(&bytes).await.map_err(disk)?;
        hash.update(&bytes);
        done += bytes.len() as u64;
        if done > r.size {
            break;
        }
        if done * 100 / r.size.max(1) != shown {
            shown = done * 100 / r.size.max(1);
            change(app, |u| u.done = done);
        }
    }
    out.sync_all().await.map_err(disk)?;
    drop(out);
    if done != r.size || hex(hash) != r.sha256 {
        let _ = tokio::fs::remove_file(&part).await;
        return Err("The download is not the file that was published. Try again".into());
    }
    tokio::fs::rename(&part, &file).await.map_err(disk)
}

fn hex(hash: Sha256) -> String {
    hash.finalize().iter().map(|b| format!("{b:02x}")).collect()
}

async fn sha256(file: &Path) -> std::io::Result<String> {
    let (mut f, mut hash, mut buf) = (tokio::fs::File::open(file).await?, Sha256::new(), vec![0; 1 << 20]);
    loop {
        match f.read(&mut buf).await? {
            0 => return Ok(hex(hash)),
            n => hash.update(&buf[..n]),
        }
    }
}

/// Starts the installer, which waits until this app is gone, and the app again after it. The paths go in as variables,
/// expanded after the line is read (`/v:on`), so no character in them means anything to `cmd`.
#[cfg(windows)]
fn run_installer(msi: &Path, log: &Path) -> std::io::Result<()> {
    use std::os::windows::process::CommandExt;
    use windows::Win32::UI::WindowsAndMessaging::{AllowSetForegroundWindow, ASFW_ANY};
    // Windows' question comes to the front instead of blinking in the task bar
    let _ = unsafe { AllowSetForegroundWindow(ASFW_ANY) };
    // full paths, and the system's folder as the current one: `cmd` looks there first for a program's name
    let system = PathBuf::from(std::env::var_os("SystemRoot").unwrap_or_else(|| r"C:\Windows".into())).join("System32");
    std::process::Command::new(system.join("cmd.exe"))
        .raw_arg(r#"/d /v:on /c "ping -n 3 127.0.0.1 >nul & start "" /wait msiexec.exe /i "!LP_MSI!" /passive /norestart /l* "!LP_LOG!" & start "" "!LP_EXE!"""#)
        .env("LP_MSI", msi)
        .env("LP_LOG", log)
        .env("LP_EXE", std::env::current_exe()?)
        .current_dir(system)
        .creation_flags(0x0800_0000)
        .spawn()
        .map(|_| ())
}

#[cfg(not(windows))]
fn run_installer(_: &Path, _: &Path) -> std::io::Result<()> {
    Err(std::io::ErrorKind::Unsupported.into())
}

#[tauri::command]
pub fn update_status(app: AppHandle) -> Status {
    status(&app)
}

#[tauri::command]
pub async fn update_check(app: AppHandle) -> Result<Status, String> {
    check(&app).await?;
    Ok(status(&app))
}

#[tauri::command]
pub fn update_skip(app: AppHandle, version: String) {
    app.state::<AppState>().store.set("updateSkip", version.into());
    change(&app, |_| ());
}

/// Downloads the installer; the events tell how far it is.
#[tauri::command]
pub async fn update_download(app: AppHandle) {
    let state = app.state::<AppState>();
    let release = {
        let mut u = state.update.lock();
        if u.phase != Phase::Idle {
            return;
        }
        let Some(r) = u.release.clone() else { return };
        *u = Update { release: Some(r.clone()), phase: Phase::Downloading, ..Default::default() };
        r
    };
    change(&app, |_| ());
    let result = download(&app, &release).await;
    change(&app, |u| match result {
        Ok(()) => u.phase = Phase::Ready,
        Err(e) => {
            log::warn!("update: {e}");
            u.phase = Phase::Idle;
            u.error = e;
        }
    });
}

/// Hands the installer to Windows and closes the app.
#[tauri::command]
pub async fn update_install(app: AppHandle) {
    let state = app.state::<AppState>();
    let release = {
        let mut u = state.update.lock();
        if u.phase != Phase::Ready {
            return;
        }
        let Some(r) = u.release.clone() else { return };
        u.phase = Phase::Installing;
        u.error.clear();
        r
    };
    change(&app, |_| ());
    let msi = installer(&state, &release.version);
    // once more: it may have been lying there for days
    if sha256(&msi).await.ok().as_deref() != Some(release.sha256.as_str()) {
        let _ = std::fs::remove_file(&msi);
        return change(&app, |u| {
            u.phase = Phase::Idle;
            u.error = "The downloaded installer is damaged. Download it again".into();
        });
    }
    state.store.set("updateTried", release.version.clone().into());
    if let Err(e) = run_installer(&msi, &folder(&state).join("install.log")) {
        state.store.set("updateTried", serde_json::Value::Null);
        return change(&app, |u| {
            u.phase = Phase::Ready;
            u.error = format!("The installer did not start: {e}");
        });
    }
    log::info!("update: installing {}", release.version);
    // these run from the folder the installer writes to
    player::stop(&state);
    downloads::stop_all(&state);
    warp::stop(&state);
    tokio::time::sleep(Duration::from_millis(700)).await;   // the player saves its place
    app.exit(0);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_newer_installers_and_the_log_are_kept() {
        let dir = std::env::temp_dir().join(format!("letsplay-update-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        for f in ["LetsPlay_0.4.0.msi", "LetsPlay_0.5.0.msi", "LetsPlay_0.5.1.part", "install.log"] {
            std::fs::write(dir.join(f), "x").unwrap();
        }
        clean(&dir, "0.4.0");
        let mut left: Vec<_> = std::fs::read_dir(&dir).unwrap().flatten().map(|f| f.file_name().into_string().unwrap()).collect();
        left.sort();
        std::fs::remove_dir_all(&dir).unwrap();
        assert_eq!(left, ["LetsPlay_0.5.0.msi", "install.log"]);
    }

    #[tokio::test]
    async fn a_file_hashes_like_the_digest_github_gives() {
        let f = std::env::temp_dir().join(format!("letsplay-hash-{}", std::process::id()));
        std::fs::write(&f, "abc").unwrap();
        let h = sha256(&f).await.unwrap();
        std::fs::remove_file(&f).unwrap();
        assert_eq!(h, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
