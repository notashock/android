//! Which release on GitHub is newer than this app (the reading half of `Update.java`).
//!
//! The repository publishes two apps: tags `v2.x` are the Android one, `desktop-v0.x` this one. A release counts only
//! when its installer is there, with the SHA-256 GitHub worked out for it: the download is checked against that.

use serde::{Deserialize, Serialize};

pub const RELEASES: &str = "https://api.github.com/repos/notashock/letsplay/releases?per_page=100";

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Release {
    pub version: String,
    /// The installer's address, its size in bytes and its SHA-256 in lower-case hex.
    pub url: String,
    pub size: u64,
    pub sha256: String,
    /// What changed in every release after the installed one, newest first, in Markdown.
    pub notes: String,
}

#[derive(Deserialize)]
struct RawRelease {
    tag_name: String,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    prerelease: bool,
    body: Option<String>,
    #[serde(default)]
    assets: Vec<RawAsset>,
}

#[derive(Deserialize)]
struct RawAsset {
    name: String,
    browser_download_url: String,
    #[serde(default)]
    size: u64,
    digest: Option<String>,
}

/// `1.2.3` as numbers; `None` for anything else, so a version is always safe in a file name.
pub fn parse(version: &str) -> Option<[u32; 3]> {
    let mut parts = version.split('.');
    let mut n = [0; 3];
    for x in &mut n {
        let p = parts.next()?;
        if p.is_empty() || !p.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        *x = p.parse().ok()?;
    }
    parts.next().is_none().then_some(n)
}

pub fn newer(a: &str, b: &str) -> bool {
    matches!((parse(a), parse(b)), (Some(a), Some(b)) if a > b)
}

/// The newest Windows release after `installed` in GitHub's answer, `None` when there is none.
pub fn pick(json: &str, installed: &str) -> Result<Option<Release>, String> {
    let all: Vec<RawRelease> = serde_json::from_str(json).map_err(|e| format!("GitHub's answer could not be read: {e}"))?;
    let mut found: Vec<Release> = all.into_iter().filter(|r| !r.draft && !r.prerelease).filter_map(|r| usable(r, installed)).collect();
    found.sort_by_key(|r| std::cmp::Reverse(parse(&r.version)));
    let notes = found.iter().filter(|r| !r.notes.is_empty()).map(|r| format!("## {}\n{}", r.version, r.notes)).collect::<Vec<_>>().join("\n\n");
    Ok(found.into_iter().next().map(|r| Release { notes, ..r }))
}

fn usable(r: RawRelease, installed: &str) -> Option<Release> {
    let version = r.tag_name.strip_prefix("desktop-v")?;
    if !newer(version, installed) {
        return None;
    }
    let (a, sha256) = r.assets.iter().filter(|a| a.name.to_lowercase().ends_with(".msi")).find_map(|a| {
        let sha = a.digest.as_deref()?.strip_prefix("sha256:")?.to_lowercase();
        (sha.len() == 64 && sha.bytes().all(|b| b.is_ascii_hexdigit())).then_some((a, sha))
    })?;
    Some(Release { version: version.into(), url: a.browser_download_url.clone(), size: a.size, sha256, notes: r.body.unwrap_or_default().trim().into() })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn release(tag: &str, body: Value) -> Value {
        json!({"tag_name": tag, "draft": false, "prerelease": false, "body": body, "assets": [
            {"name": "LetsPlay_x64_en-US.msi", "browser_download_url": format!("https://github.com/x/{tag}.msi"), "size": 127, "digest": format!("sha256:{}", "aB".repeat(32))}]})
    }

    fn picked(list: Vec<Value>, installed: &str) -> Option<Release> {
        pick(&Value::from(list).to_string(), installed).unwrap()
    }

    #[test]
    fn versions_compare_as_numbers() {
        assert!(newer("0.10.0", "0.9.9") && newer("1.0.0", "0.99.0"));
        assert!(!newer("0.4.0", "0.4.0") && !newer("0.3.9", "0.4.0"));
        for odd in ["0.5", "0.5.0.1", "0.5.0-beta", "", "0.5.x", "../1.2.3", "+1.2.3", "1.2.99999999999"] {
            assert!(!newer(odd, "0.0.1"), "{odd}");
        }
    }

    #[test]
    fn newest_windows_release_wins_over_the_android_ones() {
        let r = picked(vec![release("v2.36.0", json!("Android")), release("desktop-v0.5.0", Value::Null), release("desktop-v0.10.0", json!("- Ten\n")), release("desktop-v0.6.0", json!("- Six")), release("desktop-v0.4.0", json!("- Four"))], "0.4.0").unwrap();
        assert_eq!((r.version.as_str(), r.url.as_str(), r.size), ("0.10.0", "https://github.com/x/desktop-v0.10.0.msi", 127));
        assert_eq!(r.sha256, "ab".repeat(32));
        assert_eq!(r.notes, "## 0.10.0\n- Ten\n\n## 0.6.0\n- Six");
    }

    #[test]
    fn up_to_date_and_unfinished_releases_give_nothing() {
        assert_eq!(picked(vec![release("desktop-v0.4.0", Value::Null), release("v2.35.0", Value::Null)], "0.4.0"), None);
        let (mut draft, mut pre, mut bare, mut unsigned) = (release("desktop-v0.5.0", Value::Null), release("desktop-v0.5.1", Value::Null), release("desktop-v0.5.2", Value::Null), release("desktop-v0.5.3", Value::Null));
        draft["draft"] = true.into();
        pre["prerelease"] = true.into();
        bare["assets"] = json!([]);   // the tag is out, its installer is still being uploaded
        unsigned["assets"][0]["digest"] = Value::Null;
        assert_eq!(picked(vec![draft, pre, bare, unsigned], "0.4.0"), None);
        assert!(pick("{\"message\": \"rate limit\"}", "0.4.0").is_err());
    }
}
