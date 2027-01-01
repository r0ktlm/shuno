use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, ExitCode};

use resvg::tiny_skia::{Pixmap, Transform};
use resvg::usvg::{Options, Tree};
use serde::Deserialize;
use sha2::{Digest, Sha256};

#[derive(Debug, Deserialize)]
struct BrandConfig {
    brand: BrandInfo,
    colors: BrandColors,
}

#[derive(Debug, Deserialize)]
#[allow(dead_code)]
struct BrandInfo {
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

#[derive(Debug, Deserialize)]
#[allow(dead_code)]
struct BrandColors {
    green: String,
    green_dark: String,
    red: String,
    red_dark: String,
    ink: String,
    bg_light: String,
    bg_dark: String,
}

fn main() -> ExitCode {
    let args: Vec<String> = env::args().skip(1).collect();
    if args.is_empty() {
        print_usage();
        return ExitCode::from(2);
    }

    let desktop_dir = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .expect("xtask must be inside desktop/")
        .to_path_buf();
    let repo_root = desktop_dir
        .parent()
        .expect("desktop/ must be inside repo root")
        .to_path_buf();

    let res = match args[0].as_str() {
        "brand" => {
            let check = args.iter().any(|a| a == "--check");
            cmd_brand(&repo_root, &desktop_dir, check)
        }
        "package" => {
            let bundled = args.iter().any(|a| a == "--bundled-models");
            cmd_package(&repo_root, &desktop_dir, bundled)
        }
        "check-i18n" => cmd_check_i18n(&desktop_dir),
        "check-network" => cmd_check_network(&desktop_dir),
        "help" | "--help" | "-h" => {
            print_usage();
            Ok(())
        }
        other => Err(format!("Unknown xtask command: {other}")),
    };

    match res {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("xtask error: {e}");
            ExitCode::FAILURE
        }
    }
}

fn print_usage() {
    println!(
        "Shuno desktop xtask\n\n\
         Usage:\n\
         \tcargo run -p xtask -- brand [--check]\n\
         \tcargo run -p xtask --release -- package [--bundled-models]\n\
         \tcargo run -p xtask -- check-i18n\n\
         \tcargo run -p xtask -- check-network"
    );
}

fn load_brand(desktop_dir: &Path) -> Result<BrandConfig, String> {
    let path = desktop_dir.join("brand.toml");
    let raw = fs::read_to_string(&path)
        .map_err(|e| format!("Failed to read {}: {e}", path.display()))?;
    toml::from_str(&raw).map_err(|e| format!("Invalid brand.toml: {e}"))
}

fn render_svg_png(svg_bytes: &[u8], width: u32, height: u32) -> Result<Vec<u8>, String> {
    let opt = Options::default();
    let tree = Tree::from_data(svg_bytes, &opt).map_err(|e| format!("SVG parse error: {e}"))?;
    let mut pixmap =
        Pixmap::new(width, height).ok_or_else(|| format!("Bad pixmap size {width}x{height}"))?;

    let tree_size = tree.size();
    let sx = width as f32 / tree_size.width();
    let sy = height as f32 / tree_size.height();
    let scale = sx.min(sy);
    let tx = (width as f32 - tree_size.width() * scale) * 0.5;
    let ty = (height as f32 - tree_size.height() * scale) * 0.5;
    let transform = Transform::from_translate(tx, ty).pre_scale(scale, scale);

    resvg::render(&tree, transform, &mut pixmap.as_mut());
    pixmap
        .encode_png()
        .map_err(|e| format!("PNG encode error: {e}"))
}

fn build_ico(frames: &[(u32, Vec<u8>)]) -> Vec<u8> {
    // Standard ICO header (6 bytes) + directory entries (16 bytes each) + PNG payloads.
    let count = frames.len() as u16;
    let mut out = Vec::new();
    out.extend_from_slice(&0u16.to_le_bytes()); // reserved
    out.extend_from_slice(&1u16.to_le_bytes()); // type = ICO
    out.extend_from_slice(&count.to_le_bytes());

    let mut offset = 6u32 + (frames.len() as u32) * 16u32;
    for (size, png) in frames {
        let dim = if *size >= 256 { 0u8 } else { *size as u8 };
        out.push(dim); // width
        out.push(dim); // height
        out.push(0); // color count
        out.push(0); // reserved
        out.extend_from_slice(&1u16.to_le_bytes()); // planes
        out.extend_from_slice(&32u16.to_le_bytes()); // bpp
        out.extend_from_slice(&(png.len() as u32).to_le_bytes());
        out.extend_from_slice(&offset.to_le_bytes());
        offset += png.len() as u32;
    }
    for (_, png) in frames {
        out.extend_from_slice(png);
    }
    out
}

fn build_icns(frames: &[([u8; 4], Vec<u8>)]) -> Vec<u8> {
    let mut body = Vec::new();
    for (tag, png) in frames {
        let chunk_len = 8u32 + png.len() as u32;
        body.extend_from_slice(tag);
        body.extend_from_slice(&chunk_len.to_be_bytes());
        body.extend_from_slice(png);
    }
    let total_len = 8u32 + body.len() as u32;
    let mut out = Vec::with_capacity(total_len as usize);
    out.extend_from_slice(b"icns");
    out.extend_from_slice(&total_len.to_be_bytes());
    out.extend_from_slice(&body);
    out
}

fn write_or_check(path: &Path, bytes: &[u8], check: bool) -> Result<(), String> {
    if check {
        let existing = fs::read(path).map_err(|_| {
            format!(
                "Generated asset missing: {} (run `cargo run -p xtask -- brand`)",
                path.display()
            )
        })?;
        if existing != bytes {
            return Err(format!(
                "Generated asset out of date: {} (run `cargo run -p xtask -- brand`)",
                path.display()
            ));
        }
        return Ok(());
    }
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("mkdir {}: {e}", parent.display()))?;
    }
    fs::write(path, bytes).map_err(|e| format!("write {}: {e}", path.display()))
}

fn cmd_brand(repo_root: &Path, desktop_dir: &Path, check: bool) -> Result<(), String> {
    let brand = load_brand(desktop_dir)?;
    let logo_dir = repo_root.join("design").join("logo");
    let out_dir = desktop_dir
        .join("app")
        .join("assets")
        .join("generated");

    let app_icon_svg = fs::read(logo_dir.join("app-icon.svg"))
        .map_err(|e| format!("Missing design/logo/app-icon.svg: {e}"))?;
    let mark_green_svg = fs::read(logo_dir.join("mark-green.svg"))
        .map_err(|e| format!("Missing design/logo/mark-green.svg: {e}"))?;
    let mark_white_svg = fs::read(logo_dir.join("mark-white.svg"))
        .map_err(|e| format!("Missing design/logo/mark-white.svg: {e}"))?;

    // Copy scalable SVGs for Linux desktop integration & Slint UI.
    write_or_check(&out_dir.join("app-icon.svg"), &app_icon_svg, check)?;
    write_or_check(&out_dir.join("mark-green.svg"), &mark_green_svg, check)?;
    write_or_check(&out_dir.join("mark-white.svg"), &mark_white_svg, check)?;

    // Linux & general PNG sizes.
    let png_sizes = [16u32, 20, 24, 32, 40, 48, 64, 128, 256, 512];
    let mut rendered: Vec<(u32, Vec<u8>)> = Vec::new();
    for &sz in &png_sizes {
        let png = render_svg_png(&app_icon_svg, sz, sz)?;
        write_or_check(&out_dir.join(format!("icon-{sz}.png")), &png, check)?;
        rendered.push((sz, png));
    }

    // Windows .ico: 16, 20, 24, 32, 40, 48, 64, 256.
    let ico_sizes = [16u32, 20, 24, 32, 40, 48, 64, 256];
    let ico_frames: Vec<(u32, Vec<u8>)> = ico_sizes
        .iter()
        .map(|&s| {
            let png = rendered
                .iter()
                .find(|(sz, _)| *sz == s)
                .unwrap()
                .1
                .clone();
            (s, png)
        })
        .collect();
    let ico_bytes = build_ico(&ico_frames);
    write_or_check(&out_dir.join("shuno.ico"), &ico_bytes, check)?;

    // macOS .icns: 16..1024.
    let png_1024 = render_svg_png(&app_icon_svg, 1024, 1024)?;
    let icns_frames: Vec<([u8; 4], Vec<u8>)> = vec![
        (*b"icp4", rendered.iter().find(|(s, _)| *s == 16).unwrap().1.clone()),
        (*b"icp5", rendered.iter().find(|(s, _)| *s == 32).unwrap().1.clone()),
        (*b"icp6", rendered.iter().find(|(s, _)| *s == 64).unwrap().1.clone()),
        (*b"ic07", rendered.iter().find(|(s, _)| *s == 128).unwrap().1.clone()),
        (*b"ic08", rendered.iter().find(|(s, _)| *s == 256).unwrap().1.clone()),
        (*b"ic09", rendered.iter().find(|(s, _)| *s == 512).unwrap().1.clone()),
        (*b"ic10", png_1024),
    ];
    let icns_bytes = build_icns(&icns_frames);
    write_or_check(&out_dir.join("Shuno.icns"), &icns_bytes, check)?;

    // Tray icons: idle/listening in light and dark + macOS black template.
    let mark_green_str = String::from_utf8_lossy(&mark_green_svg);
    let mark_red_svg = mark_green_str
        .replace("#0B6B52", &brand.colors.red)
        .into_bytes();
    let mark_red_dark_svg = mark_green_str
        .replace("#0B6B52", &brand.colors.red_dark)
        .into_bytes();
    let mark_black_svg = mark_green_str.replace("#0B6B52", "#000000").into_bytes();

    write_or_check(
        &out_dir.join("tray-idle-light.png"),
        &render_svg_png(&mark_green_svg, 64, 64)?,
        check,
    )?;
    write_or_check(
        &out_dir.join("tray-idle-dark.png"),
        &render_svg_png(&mark_white_svg, 64, 64)?,
        check,
    )?;
    write_or_check(
        &out_dir.join("tray-listening-light.png"),
        &render_svg_png(&mark_red_svg, 64, 64)?,
        check,
    )?;
    write_or_check(
        &out_dir.join("tray-listening-dark.png"),
        &render_svg_png(&mark_red_dark_svg, 64, 64)?,
        check,
    )?;
    write_or_check(
        &out_dir.join("tray-macos-template.png"),
        &render_svg_png(&mark_black_svg, 44, 44)?,
        check,
    )?;

    if check {
        println!("Brand assets are up to date.");
    } else {
        println!("Generated brand assets in {}", out_dir.display());
    }
    Ok(())
}

fn cmd_package(repo_root: &Path, desktop_dir: &Path, bundled_models: bool) -> Result<(), String> {
    let brand = load_brand(desktop_dir)?;
    let dist_dir = desktop_dir.join("dist");
    fs::create_dir_all(&dist_dir).map_err(|e| format!("mkdir dist: {e}"))?;

    let mut cmd = Command::new("cargo");
    cmd.current_dir(desktop_dir);
    cmd.args(["build", "--release", "--locked", "-p", "shuno-desktop"]);
    if bundled_models {
        cmd.args(["--features", "bundled-models"]);
    }

    // Static C runtime on Windows so the single .exe needs no VC++ redistributable.
    if cfg!(target_os = "windows") {
        let existing = env::var("RUSTFLAGS").unwrap_or_default();
        let flags = if existing.is_empty() {
            "-C target-feature=+crt-static".to_string()
        } else {
            format!("{existing} -C target-feature=+crt-static")
        };
        cmd.env("RUSTFLAGS", flags);
    }

    let status = cmd
        .status()
        .map_err(|e| format!("Failed to run cargo build: {e}"))?;
    if !status.success() {
        return Err("cargo build --release failed".into());
    }

    let version = env!("CARGO_PKG_VERSION");
    let arch = match env::consts::ARCH {
        "x86_64" => "x64",
        "aarch64" => "arm64",
        other => other,
    };

    if cfg!(target_os = "macos") {
        let app_dir = dist_dir.join(format!("{}.app", brand.brand.name_en));
        if app_dir.exists() {
            fs::remove_dir_all(&app_dir).map_err(|e| format!("clean .app: {e}"))?;
        }
        let macos_dir = app_dir.join("Contents").join("MacOS");
        let res_dir = app_dir.join("Contents").join("Resources");
        fs::create_dir_all(&macos_dir).map_err(|e| format!("mkdir MacOS: {e}"))?;
        fs::create_dir_all(&res_dir).map_err(|e| format!("mkdir Resources: {e}"))?;

        let bin_src = desktop_dir.join("target").join("release").join("shuno");
        let bin_dst = macos_dir.join("shuno");
        fs::copy(&bin_src, &bin_dst).map_err(|e| format!("copy binary: {e}"))?;

        let icns_src = desktop_dir
            .join("app")
            .join("assets")
            .join("generated")
            .join("Shuno.icns");
        fs::copy(&icns_src, res_dir.join("Shuno.icns"))
            .map_err(|e| format!("copy Shuno.icns: {e}"))?;

        // Copy unpacked models if available in repo models/unpacked.
        let unpacked_src = repo_root.join("models").join("unpacked");
        if unpacked_src.is_dir() {
            let models_dst = res_dir.join("models");
            fs::create_dir_all(&models_dst).map_err(|e| format!("mkdir models: {e}"))?;
            for entry in fs::read_dir(&unpacked_src).map_err(|e| format!("read models: {e}"))? {
                let entry = entry.map_err(|e| e.to_string())?;
                if entry.path().is_file() {
                    fs::copy(entry.path(), models_dst.join(entry.file_name()))
                        .map_err(|e| format!("copy model: {e}"))?;
                }
            }
        }

        let plist = format!(
            r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>bn</string>
    <key>CFBundleExecutable</key>
    <string>shuno</string>
    <key>CFBundleIconFile</key>
    <string>Shuno.icns</string>
    <key>CFBundleIdentifier</key>
    <string>{app_id}</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>{name_en}</string>
    <key>CFBundleDisplayName</key>
    <string>{name_en}</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>{version}</string>
    <key>CFBundleVersion</key>
    <string>{version}</string>
    <key>LSMinimumSystemVersion</key>
    <string>13.0</string>
    <key>NSHighResolutionCapable</key>
    <true/>
    <key>NSMicrophoneUsageDescription</key>
    <string>Shuno needs your microphone to turn your voice into text offline. শুনো তোমার কথা লিখে রাখার জন্য মাইক্রোফোন ব্যবহার করে।</string>
    <key>NSAudioCaptureUsageDescription</key>
    <string>Shuno records computer sound to transcribe the other side of calls offline. কলে ওপাশের মানুষের কথা লেখার জন্য শুনো কম্পিউটারের শব্দ রেকর্ড করে।</string>
</dict>
</plist>
"#,
            app_id = brand.brand.app_id,
            name_en = brand.brand.name_en,
            version = version,
        );
        fs::write(app_dir.join("Contents").join("Info.plist"), plist)
            .map_err(|e| format!("write Info.plist: {e}"))?;

        let identity = env::var("SHUNO_SIGN_IDENTITY").unwrap_or_else(|_| "-".to_string());
        let sign_status = Command::new("codesign")
            .args([
                "--force",
                "--deep",
                "--sign",
                &identity,
                app_dir.to_str().unwrap(),
            ])
            .status()
            .map_err(|e| format!("codesign failed to start: {e}"))?;
        if !sign_status.success() {
            return Err("codesign failed".into());
        }

        let verify_status = Command::new("codesign")
            .args(["--verify", "--verbose", app_dir.to_str().unwrap()])
            .status()
            .map_err(|e| format!("codesign verify failed to start: {e}"))?;
        if !verify_status.success() {
            return Err("codesign verification failed".into());
        }

        println!("\nBuilt and signed: {}", app_dir.display());
        println!("To install:\n  cp -R \"{}\" /Applications/\n  open /Applications/{}.app", app_dir.display(), brand.brand.name_en);
    } else if cfg!(target_os = "windows") {
        let bin_src = desktop_dir.join("target").join("release").join("shuno.exe");
        let out_name = format!("{}-{version}-windows-{arch}.exe", brand.brand.name_en);
        let out_path = dist_dir.join(&out_name);
        fs::copy(&bin_src, &out_path).map_err(|e| format!("copy exe: {e}"))?;
        print_sha256(&out_path)?;
    } else {
        let bin_src = desktop_dir.join("target").join("release").join("shuno");
        let out_name = format!("{}-{version}-linux-{arch}", brand.brand.name_en);
        let out_path = dist_dir.join(&out_name);
        fs::copy(&bin_src, &out_path).map_err(|e| format!("copy linux bin: {e}"))?;
        print_sha256(&out_path)?;
    }

    Ok(())
}

fn print_sha256(path: &Path) -> Result<(), String> {
    let bytes = fs::read(path).map_err(|e| format!("read {}: {e}", path.display()))?;
    let mut hasher = Sha256::new();
    hasher.update(&bytes);
    let hash = format!("{:x}", hasher.finalize());
    println!("Packaged: {} ({} bytes)", path.display(), bytes.len());
    println!("SHA-256:  {hash}");
    Ok(())
}

fn cmd_check_i18n(desktop_dir: &Path) -> Result<(), String> {
    let bn_path = desktop_dir.join("app").join("i18n").join("bn.toml");
    let en_path = desktop_dir.join("app").join("i18n").join("en.toml");
    let bn: toml::Table = toml::from_str(
        &fs::read_to_string(&bn_path).map_err(|e| format!("read bn.toml: {e}"))?,
    )
    .map_err(|e| format!("parse bn.toml: {e}"))?;
    let en: toml::Table = toml::from_str(
        &fs::read_to_string(&en_path).map_err(|e| format!("read en.toml: {e}"))?,
    )
    .map_err(|e| format!("parse en.toml: {e}"))?;

    let mut missing = Vec::new();
    for k in bn.keys() {
        if !en.contains_key(k) {
            missing.push(format!("Missing in en.toml: {k}"));
        }
    }
    for k in en.keys() {
        if !bn.contains_key(k) {
            missing.push(format!("Missing in bn.toml: {k}"));
        }
    }
    if !missing.is_empty() {
        return Err(missing.join("\n"));
    }
    println!("i18n check passed ({} keys in bn.toml and en.toml).", bn.len());
    Ok(())
}

fn cmd_check_network(desktop_dir: &Path) -> Result<(), String> {
    // Privacy rule: network code (ureq) is allowed ONLY in data/languages.rs and data/updates.rs.
    let src_dir = desktop_dir.join("app").join("src");
    let mut violations = Vec::new();
    scan_network(&src_dir, &src_dir, &mut violations)?;
    if !violations.is_empty() {
        return Err(format!(
            "Network usage found outside allowed files (data/languages.rs, data/updates.rs):\n{}",
            violations.join("\n")
        ));
    }
    println!("Privacy network check passed.");
    Ok(())
}

fn scan_network(root: &Path, dir: &Path, violations: &mut Vec<String>) -> Result<(), String> {
    for entry in fs::read_dir(dir).map_err(|e| e.to_string())? {
        let entry = entry.map_err(|e| e.to_string())?;
        let path = entry.path();
        if path.is_dir() {
            scan_network(root, &path, violations)?;
        } else if path.extension().and_then(|e| e.to_str()) == Some("rs") {
            let rel = path
                .strip_prefix(root)
                .unwrap_or(&path)
                .to_string_lossy()
                .replace('\\', "/");
            if rel == "data/languages.rs" || rel == "data/updates.rs" {
                continue;
            }
            let content = fs::read_to_string(&path).map_err(|e| e.to_string())?;
            for (idx, line) in content.lines().enumerate() {
                let trimmed = line.trim();
                if trimmed.starts_with("//") {
                    continue;
                }
                if trimmed.contains("ureq::") || trimmed.contains("TcpStream::connect") {
                    violations.push(format!("{rel}:{}", idx + 1));
                }
            }
        }
    }
    Ok(())
}
