//! Manual "Check for updates" via GitHub Releases API.
//!
//! PRIVACY RULE: Only called when the user explicitly clicks "Check for updates".

use serde::Deserialize;

use crate::brand;

#[derive(Clone, Debug)]
pub struct UpdateInfo {
    pub latest_tag: String,
    pub release_name: String,
    pub html_url: String,
    pub is_newer: bool,
    pub is_prerelease: bool,
}

#[derive(Deserialize)]
struct GhRelease {
    tag_name: String,
    #[serde(default)]
    name: String,
    html_url: String,
    #[serde(default)]
    draft: bool,
    #[serde(default)]
    prerelease: bool,
}

fn releases_list_url() -> String {
    // Convert ".../releases/latest" -> ".../releases?per_page=10" so repos with
    // only pre-releases (e.g. `desktop-qa-latest`) return HTTP 200 instead of 404.
    if let Some(base) = brand::RELEASES_API.strip_suffix("/latest") {
        format!("{base}?per_page=10")
    } else {
        brand::RELEASES_API.to_string()
    }
}

fn parse_semver_tuple(raw: &str) -> Option<(u32, u32, u32, bool)> {
    let s = raw
        .trim()
        .trim_start_matches("desktop-v")
        .trim_start_matches('v');
    let (core, is_pre) = match s.split_once('-') {
        Some((c, _)) => (c, true),
        None => (s, false),
    };
    let mut parts = core.split('.');
    let major = parts.next()?.parse::<u32>().ok()?;
    let minor = parts.next().and_then(|p| p.parse::<u32>().ok()).unwrap_or(0);
    let patch = parts.next().and_then(|p| p.parse::<u32>().ok()).unwrap_or(0);
    Some((major, minor, patch, is_pre))
}

fn is_version_newer(remote_tag: &str, current_version: &str) -> bool {
    match (
        parse_semver_tuple(remote_tag),
        parse_semver_tuple(current_version),
    ) {
        (Some((rmaj, rmin, rpat, rpre)), Some((cmaj, cmin, cpat, cpre))) => {
            if (rmaj, rmin, rpat) != (cmaj, cmin, cpat) {
                (rmaj, rmin, rpat) > (cmaj, cmin, cpat)
            } else {
                // Same numeric version: stable release is newer than beta/pre-release.
                cpre && !rpre
            }
        }
        _ => false,
    }
}

pub fn check_for_updates() -> Result<UpdateInfo, String> {
    let url = releases_list_url();
    let mut resp = ureq::get(&url)
        .header(
            "User-Agent",
            &format!("{}-Desktop/{}", brand::NAME_EN, env!("CARGO_PKG_VERSION")),
        )
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .call()
        .map_err(|e| {
            let s = e.to_string();
            if s.contains("403") || s.contains("429") {
                "rate_limited".to_string()
            } else if s.contains("404") {
                "no_releases".to_string()
            } else {
                format!("network_error:{s}")
            }
        })?;

    let body = resp
        .body_mut()
        .read_to_string()
        .map_err(|e| format!("read_error:{e}"))?;
    let releases: Vec<GhRelease> =
        serde_json::from_str(&body).map_err(|e| format!("parse_error:{e}"))?;

    let current = env!("CARGO_PKG_VERSION");

    // Prefer the newest non-draft `desktop-v*` release; fall back to `desktop-qa-latest`.
    let chosen = releases
        .iter()
        .find(|r| !r.draft && r.tag_name.starts_with("desktop-v"))
        .or_else(|| {
            releases
                .iter()
                .find(|r| !r.draft && r.tag_name == "desktop-qa-latest")
        });

    let Some(rel) = chosen else {
        return Ok(UpdateInfo {
            latest_tag: format!("v{current}"),
            release_name: format!("v{current}"),
            html_url: brand::RELEASES_PAGE.to_string(),
            is_newer: false,
            is_prerelease: current.contains('-'),
        });
    };

    let is_newer = if rel.tag_name == "desktop-qa-latest" {
        false
    } else {
        is_version_newer(&rel.tag_name, current)
    };

    Ok(UpdateInfo {
        latest_tag: rel.tag_name.clone(),
        release_name: if rel.name.is_empty() {
            rel.tag_name.clone()
        } else {
            rel.name.clone()
        },
        html_url: rel.html_url.clone(),
        is_newer,
        is_prerelease: rel.prerelease,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn semver_comparison_works() {
        assert!(is_version_newer("desktop-v0.1.0", "0.1.0-beta.1"));
        assert!(is_version_newer("desktop-v0.2.0", "0.1.0-beta.1"));
        assert!(!is_version_newer("desktop-v0.1.0-beta.1", "0.1.0-beta.1"));
        assert!(!is_version_newer("desktop-v0.0.9", "0.1.0-beta.1"));
    }
}
