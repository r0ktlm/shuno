//! Manual "Check for updates" via GitHub Releases API.
//!
//! PRIVACY RULE: Only called when the user explicitly clicks "Check for updates".

use serde::Deserialize;

use crate::brand;

#[derive(Clone, Debug)]
pub struct UpdateInfo {
    pub latest_tag: String,
    pub html_url: String,
    pub is_newer: bool,
}

#[derive(Deserialize)]
struct GhRelease {
    tag_name: String,
    html_url: String,
}

pub fn check_for_updates() -> Result<UpdateInfo, String> {
    let mut resp = ureq::get(brand::RELEASES_API)
        .header("User-Agent", &format!("{}/{}", brand::NAME_EN, env!("CARGO_PKG_VERSION")))
        .call()
        .map_err(|e| format!("Update check failed: {e}"))?;
    let body = resp
        .body_mut()
        .read_to_string()
        .map_err(|e| format!("Read release JSON: {e}"))?;
    let rel: GhRelease = serde_json::from_str(&body).map_err(|e| format!("Parse release JSON: {e}"))?;
    let current = env!("CARGO_PKG_VERSION");
    let normalized = rel
        .tag_name
        .trim_start_matches("desktop-v")
        .trim_start_matches('v');
    let is_newer = normalized != current;
    Ok(UpdateInfo {
        latest_tag: rel.tag_name,
        html_url: rel.html_url,
        is_newer,
    })
}
