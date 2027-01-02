//! Manual "Check for updates" via GitHub Releases Atom feed (zero API rate limit!).
//!
//! PRIVACY RULE: Only called when the user explicitly clicks "Check for updates".

use crate::brand;

#[derive(Clone, Debug)]
pub struct UpdateInfo {
    pub latest_tag: String,
    pub release_name: String,
    pub html_url: String,
    pub is_newer: bool,
    pub is_prerelease: bool,
}

#[derive(Clone, Debug)]
struct AtomRelease {
    tag_name: String,
    title: String,
    html_url: String,
}

fn releases_atom_url() -> String {
    format!("{}.atom", brand::RELEASES_PAGE.trim_end_matches('/'))
}

fn extract_tag_between<'a>(src: &'a str, open: &str, close: &str) -> Option<&'a str> {
    let start = src.find(open)? + open.len();
    let end = src[start..].find(close)? + start;
    Some(src[start..end].trim())
}

fn parse_releases_atom(xml: &str) -> Vec<AtomRelease> {
    let mut out = Vec::new();
    let mut rest = xml;
    while let Some(entry_start) = rest.find("<entry>") {
        let after = &rest[entry_start + "<entry>".len()..];
        let Some(entry_end) = after.find("</entry>") else {
            break;
        };
        let entry = &after[..entry_end];
        rest = &after[entry_end + "</entry>".len()..];

        let title = extract_tag_between(entry, "<title>", "</title>")
            .unwrap_or("")
            .to_string();

        // Extract href="https://github.com/.../releases/tag/<tag>"
        let href = entry
            .find("/releases/tag/")
            .and_then(|pos| {
                let before = &entry[..pos];
                let q = before.rfind("href=\"")?;
                let url_start = q + "href=\"".len();
                let url_end = entry[url_start..].find('"')? + url_start;
                Some(&entry[url_start..url_end])
            })
            .unwrap_or("");

        if let Some(tag) = href.rsplit("/releases/tag/").next()
            && !tag.is_empty()
        {
            out.push(AtomRelease {
                tag_name: tag.to_string(),
                title: if title.is_empty() {
                    tag.to_string()
                } else {
                    title
                },
                html_url: href.to_string(),
            });
        }
    }
    out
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
                cpre && !rpre
            }
        }
        _ => false,
    }
}

/// Check GitHub Releases via public `releases.atom` feed (no 60/hr REST API rate limit!).
pub fn check_for_updates() -> Result<UpdateInfo, String> {
    let url = releases_atom_url();
    let mut resp = ureq::get(&url)
        .header(
            "User-Agent",
            &format!("{}-Desktop/{}", brand::NAME_EN, env!("CARGO_PKG_VERSION")),
        )
        .call()
        .map_err(|e| format!("network_error:{e}"))?;

    let body = resp
        .body_mut()
        .read_to_string()
        .map_err(|e| format!("read_error:{e}"))?;

    let releases = parse_releases_atom(&body);
    let current = env!("CARGO_PKG_VERSION");

    // Pick newest unified/desktop semver release (`v*` or `desktop-v*`), or fall back to `desktop-qa-latest`.
    let chosen = releases
        .iter()
        .find(|r| {
            (r.tag_name.starts_with("desktop-v") || r.tag_name.starts_with('v'))
                && parse_semver_tuple(&r.tag_name).is_some()
        })
        .or_else(|| releases.iter().find(|r| r.tag_name == "desktop-qa-latest"));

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
        release_name: rel.title.clone(),
        html_url: rel.html_url.clone(),
        is_newer,
        is_prerelease: rel.tag_name.contains('-') || rel.tag_name.contains("qa"),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn semver_comparison_works() {
        assert!(is_version_newer("desktop-v0.1.0", "0.1.0-beta.1"));
        assert!(is_version_newer("v0.2.0", "0.1.0-beta.1"));
        assert!(!is_version_newer("v0.1.0-beta.1", "0.1.0-beta.1"));
        assert!(!is_version_newer("desktop-v0.0.9", "0.1.0-beta.1"));
    }

    #[test]
    fn parses_github_releases_atom() {
        let sample = r#"<feed>
            <entry>
                <title>Shuno v0.2.0</title>
                <link rel="alternate" type="text/html" href="https://github.com/r0ktlm/shuno/releases/tag/v0.2.0"/>
            </entry>
            <entry>
                <title>Shuno Desktop QA (Latest)</title>
                <link rel="alternate" type="text/html" href="https://github.com/r0ktlm/shuno/releases/tag/desktop-qa-latest"/>
            </entry>
        </feed>"#;
        let parsed = parse_releases_atom(sample);
        assert_eq!(parsed.len(), 2);
        assert_eq!(parsed[0].tag_name, "v0.2.0");
        assert_eq!(parsed[1].tag_name, "desktop-qa-latest");
    }
}
