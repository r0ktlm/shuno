//! Localization loader (`bn.toml`, `en.toml`) and Bangla digit formatting.

use std::collections::HashMap;
use std::sync::OnceLock;

const BN_TOML: &str = include_str!("../i18n/bn.toml");
const EN_TOML: &str = include_str!("../i18n/en.toml");

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum UiLang {
    Bn,
    En,
}

impl UiLang {
    pub fn from_code(code: &str) -> Self {
        if code.eq_ignore_ascii_case("en") {
            Self::En
        } else {
            Self::Bn
        }
    }

    pub fn code(self) -> &'static str {
        match self {
            Self::Bn => "bn",
            Self::En => "en",
        }
    }
}

fn parse_table(raw: &str) -> HashMap<String, String> {
    let table: toml::Table = toml::from_str(raw).expect("valid embedded i18n toml");
    table
        .into_iter()
        .filter_map(|(k, v)| v.as_str().map(|s| (k, s.to_string())))
        .collect()
}

fn bn_map() -> &'static HashMap<String, String> {
    static MAP: OnceLock<HashMap<String, String>> = OnceLock::new();
    MAP.get_or_init(|| parse_table(BN_TOML))
}

fn en_map() -> &'static HashMap<String, String> {
    static MAP: OnceLock<HashMap<String, String>> = OnceLock::new();
    MAP.get_or_init(|| parse_table(EN_TOML))
}

pub fn tr(lang: UiLang, key: &str) -> &'static str {
    let map = match lang {
        UiLang::Bn => bn_map(),
        UiLang::En => en_map(),
    };
    map.get(key)
        .map(String::as_str)
        .unwrap_or_else(|| en_map().get(key).map(String::as_str).unwrap_or(""))
}

/// Convert ASCII digits to Bangla digits when UI language is Bangla.
pub fn localize_digits(lang: UiLang, input: &str) -> String {
    if lang != UiLang::Bn {
        return input.to_string();
    }
    const BN_DIGITS: [char; 10] = ['০', '১', '২', '৩', '৪', '৫', '৬', '৭', '৮', '৯'];
    input
        .chars()
        .map(|c| {
            if c.is_ascii_digit() {
                BN_DIGITS[(c as u8 - b'0') as usize]
            } else {
                c
            }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bn_and_en_have_identical_keys() {
        let bn = bn_map();
        let en = en_map();
        for k in bn.keys() {
            assert!(en.contains_key(k), "Missing key in en.toml: {k}");
        }
        for k in en.keys() {
            assert!(bn.contains_key(k), "Missing key in bn.toml: {k}");
        }
        assert!(!bn.is_empty());
    }

    #[test]
    fn bangla_digits_conversion() {
        assert_eq!(localize_digits(UiLang::Bn, "12:48 · 43%"), "১২:৪৮ · ৪৩%");
        assert_eq!(localize_digits(UiLang::En, "12:48 · 43%"), "12:48 · 43%");
    }
}
