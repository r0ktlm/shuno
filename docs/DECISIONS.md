# Shuno — Engineering Decisions Log

Every deviation from or concrete clarification of `SHUNO_PLAN.md` is recorded here with its date and reason.

---

## 2027-01-01 — Step 1: Repository, Line Endings, and Pinned CI Actions

1. **Preserved existing remote `README.md` history:** Initialized git in `d:\Projects\Shuno`, connected to `https://github.com/r0ktlm/shuno`, and pulled `origin/main` (`ca15e09`) without force pushing so the owner's initial commit stays intact.
2. **Added `.gitattributes` enforcing LF for text/shell files:** The owner's Windows environment has `core.autocrlf=true`. Enforcing `eol=lf` on `*.sh` and source files prevents CRLF interpreter errors on Ubuntu GitHub Actions runners while keeping `.ps1` scripts on CRLF.
3. **Pinned GitHub Actions to commit SHAs (verified 1 Jan 2027):**
   - `actions/checkout` v7.0.1 (`3d3c42e5aac5ba805825da76410c181273ba90b1`)
   - `actions/cache` v6.1.0 (`55cc8345863c7cc4c66a329aec7e433d2d1c52a9`)
   - `actions/upload-artifact` v7.0.2 (`cf430e030ddbb5b0abf93d22962f4752f3646cd9`)
   - `actions/setup-java` v6.3.0 (`d1374f8ac74474200d16ef8ecee22c7ae7a51880`)
   - `gradle/actions/setup-gradle` v6.5.0 (`e8fca55a592a1b6a1217db26eec54c8faaf5aceb`)
   - `dtolnay/rust-toolchain` v1 (`d915a31d3cb64096b97269d1c7dd6373c82e7d31`)
   - `android-actions/setup-android` v4.0.4 (`be39fa834029ff78f1a44aa3bb0819b8fc2bd8fd`)
   - `reactivecircus/android-emulator-runner` v2.38.0 (`a421e43855164a8197daf9d8d40fe71c6996bb0d`)
   - `softprops/action-gh-release` v3.1.1 (`4b16ca36ffa01f3b44351ceb81325d21f48602d5`)
4. **License:** Added official GNU GPL v3.0 text (`GPL-3.0-or-later` per section 17).
