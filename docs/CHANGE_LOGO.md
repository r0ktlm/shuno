# লোগো বা নাম বদলানোর নিয়ম / How to Change the Logo or Name

## বাংলায় (সহজ ধাপ)
১. শুধু এই তিনটি SVG ফাইল বদলাও:
   - `design/logo/app-icon.svg` (বর্গাকার অ্যাপ আইকন, 1024×1024)
   - `design/logo/mark-green.svg` (সাদা ব্যাকগ্রাউন্ডের জন্য মার্ক)
   - `design/logo/mark-white.svg` (কালো ব্যাকগ্রাউন্ডের জন্য মার্ক)
২. নাম বা রং বদলাতে চাইলে `desktop/brand.toml` এডিট করো। *(সতর্কতা: `app_id = "app.shuno.Shuno"` প্রথম রিলিজের পর কখনো বদলাবে না।)*
৩. টার্মিনালে নিচের কমান্ড চালাও:
   ```bash
   cd desktop
   cargo run -p xtask -- brand
   ```
   এতে Windows `.ico`, macOS `.icns`, Linux PNG এবং ট্রে আইকন সব একসাথে তৈরি হয়ে যাবে।
৪. অ্যান্ড্রয়েডের জন্য `android/app/src/main/res/drawable/ic_launcher_foreground.xml` এবং `ic_launcher_monochrome.xml` আপডেট করো।

---

## English
1. Replace only these three source SVG files:
   - `design/logo/app-icon.svg` (1024×1024 square app icon)
   - `design/logo/mark-green.svg` (mark for light surfaces)
   - `design/logo/mark-white.svg` (mark for dark surfaces)
2. Optionally edit `desktop/brand.toml` (`name_bn`, `name_en`, `colors`, or `intro = "fade"` if the new logo is not built on the matra line). **Never change `app_id` after the first release.**
3. Regenerate all desktop icons automatically:
   ```bash
   cd desktop
   cargo run -p xtask -- brand
   ```
   CI runs `cargo run --locked -p xtask -- brand --check` and will fail if generated assets are out of sync.
4. For Android, also update `android/app/src/main/res/drawable/ic_launcher_foreground.xml` and `ic_launcher_monochrome.xml`.
