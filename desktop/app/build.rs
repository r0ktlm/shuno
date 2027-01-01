use std::env;
use std::fs;
use std::path::PathBuf;

use serde::Deserialize;

#[derive(Deserialize)]
struct BrandFile {
    brand: BrandSection,
}

#[derive(Deserialize)]
struct BrandSection {
    name_bn: String,
    name_en: String,
    app_id: String,
    website: String,
    repository: String,
    releases_api: String,
    releases_page: String,
    issues_page: String,
    license: String,
    intro: String,
}

fn main() {
    let manifest_dir = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
    let desktop_dir = manifest_dir.parent().expect("app inside desktop/");
    let repo_root = desktop_dir.parent().expect("desktop inside repo root");

    // 1. Read brand.toml so brand strings never live as hardcoded literals in Rust code.
    let brand_path = desktop_dir.join("brand.toml");
    println!("cargo:rerun-if-changed={}", brand_path.display());
    let brand_raw = fs::read_to_string(&brand_path).expect("failed to read desktop/brand.toml");
    let parsed: BrandFile = toml::from_str(&brand_raw).expect("invalid desktop/brand.toml");
    let b = parsed.brand;

    let out_dir = PathBuf::from(env::var("OUT_DIR").unwrap());
    let brand_rs = format!(
        "pub const NAME_BN: &str = {:?};\n\
         pub const NAME_EN: &str = {:?};\n\
         pub const APP_ID: &str = {:?};\n\
         pub const WEBSITE: &str = {:?};\n\
         pub const REPOSITORY: &str = {:?};\n\
         pub const RELEASES_API: &str = {:?};\n\
         pub const RELEASES_PAGE: &str = {:?};\n\
         pub const ISSUES_PAGE: &str = {:?};\n\
         pub const LICENSE: &str = {:?};\n\
         pub const INTRO_STYLE: &str = {:?};\n",
        b.name_bn,
        b.name_en,
        b.app_id,
        b.website,
        b.repository,
        b.releases_api,
        b.releases_page,
        b.issues_page,
        b.license,
        b.intro,
    );
    fs::write(out_dir.join("brand_gen.rs"), brand_rs).expect("write brand_gen.rs");

    // 2. Expose repo models/cache path for bundled-core / bundled-models features.
    let cache_dir = env::var("SHUNO_MODELS_CACHE")
        .map(PathBuf::from)
        .unwrap_or_else(|_| repo_root.join("models").join("cache"));
    println!(
        "cargo:rustc-env=SHUNO_MODELS_CACHE_DIR={}",
        cache_dir.display()
    );
    println!("cargo:rerun-if-env-changed=SHUNO_MODELS_CACHE");

    // 3. Compile Slint UI files.
    let ui_main = manifest_dir.join("ui").join("app.slint");
    println!("cargo:rerun-if-changed={}", manifest_dir.join("ui").display());
    slint_build::compile(&ui_main).expect("Slint compilation failed");

    // 4. Windows icon + DPI-aware manifest.
    #[cfg(target_os = "windows")]
    {
        let ico = manifest_dir
            .join("assets")
            .join("generated")
            .join("shuno.ico");
        let mut res = winresource::WindowsResource::new();
        if ico.is_file() {
            res.set_icon(ico.to_str().unwrap());
        }
        res.set_manifest(
            r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
  <trustInfo xmlns="urn:schemas-microsoft-com:asm.v3">
    <security>
      <requestedPrivileges>
        <requestedExecutionLevel level="asInvoker" uiAccess="false"/>
      </requestedPrivileges>
    </security>
  </trustInfo>
  <application xmlns="urn:schemas-microsoft-com:asm.v3">
    <windowsSettings>
      <dpiAwareness xmlns="http://schemas.microsoft.com/SMI/2016/WindowsSettings">PerMonitorV2</dpiAwareness>
      <activeCodePage xmlns="http://schemas.microsoft.com/SMI/2019/WindowsSettings">UTF-8</activeCodePage>
      <longPathAware xmlns="http://schemas.microsoft.com/SMI/2016/WindowsSettings">true</longPathAware>
    </windowsSettings>
  </application>
</assembly>"#,
        );
        let _ = res.compile();
    }
}
