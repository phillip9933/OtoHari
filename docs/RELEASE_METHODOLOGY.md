# OtoHari Release Methodology

This document defines how OtoHari releases progress from development to production across **Android (Direct APK & Google Play)**, **Android TV**, **iOS / iPadOS (App Store / TestFlight)**, and **tvOS**.

---

## 1. Release Tracks & Promotion Flow

Every minor or major release (`X.Y.0`) moves sequentially through four stages. Skipping a stage is only permitted for critical security or data-loss hotfixes (Section 4).

| Stage | Audience | Channels | Minimum Soak | Exit Criteria |
| :--- | :--- | :--- | :--- | :--- |
| **1. Internal Beta (Alpha / Self-Test)** | Maintainer only | • Android: Direct signed APK / Play Internal track<br>• Apple: TestFlight Internal group<br>• TV: Local signed sideload / Internal TestFlight | **2–3 days** of real daily listening (Wi-Fi + cellular + offline) | • All automated CI checks green (`native-android.yml`, `native-apple.yml`, `check-design.mjs`)<br>• Smoke-test checklist passes on physical Android & iPhone<br>• Zero P0/P1 crashes, audio dropouts, or offline regressions |
| **2. External Beta** | Opt-in beta testers | • Android: GitHub Prerelease (in-app Beta updater channel) + Google Play Closed/Open Testing<br>• Apple: Public TestFlight External group | **7 days** minimum (reset to **3 days** after any code-changing RC) | • Crash-free session rate ≥ 99.5%<br>• Zero unresolved blocker/regression reports from testers<br>• Verified against the latest released DroppedNeedle (DN) server **and** the previous supported DN release<br>• CarPlay, Android Auto, Widgets, and TV smoke-tested |
| **3. Release Candidate (RC) Freeze** | External beta testers | Same external beta tracks tagged `vX.Y.0-rc.N` | **72 hours** with zero code changes | • Final signed artifacts pass `verify-android-release.py` / `verify-play-bundle.py` / `verify-signed.py`<br>• Release notes finalized (English + supported locales where applicable)<br>• Store metadata / privacy / Data Safety verified |
| **4. Production** | All users | • Android: GitHub Stable Release (in-app Stable updater) + Google Play Production (staged rollout: 20% → 50% → 100% over 72h)<br>• Apple: App Store (phased release over 7 days, pausable)<br>• TV: App Store tvOS / GitHub Android TV release | Monitor **72 hours** post-rollout before increasing Play/App Store rollout to 100% | • Explicit maintainer sign-off before tagging, signing, uploading, or promoting<br>• Stable tag pushed and GitHub Release published |

---

## 2. Versioning & Tagging Convention

- **Semantic versions:** `MAJOR.MINOR.PATCH` (e.g., `2.1.0`).
  - Prereleases: `2.1.0-alpha.N` (Internal Beta), `2.1.0-beta.N` (External Beta), `2.1.0-rc.N` (Release Candidate).
- **Monotonic build numbers:**
  - Android `versionCode` and Apple `OH_HOST_BUILD` / TV build numbers increment monotonically and are never reused across uploaded builds.
- **Git tags:**
  - `android-v2.1.0-beta.1`, `android-v2.1.0`, `android-tv-v2.1.0`
  - `ios-v2.1.0-build.NN`, `tvos-v2.1.0-build.NN`

---

## 3. Pre-Promotion Smoke Checklist

Run on physical devices before promoting from **Internal → External** and again at **RC Freeze**:

- [ ] **Auth & Connection:** Fresh sign-in, remembered session restore after force-quit, LAN/WAN switch, and older-DN-server fallback.
- [ ] **Playback & Audio:** Direct + transcoded streaming, background playback, Bluetooth/AirPlay/Cast output switching, ReplayGain, Smart Fades, Signal Path, and Waveform rendering across automatic track transitions.
- [ ] **Offline & Cache:** Airplane-mode search, local queue building, playback of downloaded + cached tracks, and listen-journal replay upon reconnect.
- [ ] **UI & Themes:** Dark, Light, and one non-green theme; docked & floating bars; Search keyboard overlay; Now Playing editor & custom layouts; portrait, landscape, tablet, and TV focus order.
- [ ] **Ecosystem:** Android Auto / CarPlay Now Playing & browsing, Home/Lock Screen widgets, Share Sheet / shortcuts.

---

## 4. Patch & Hotfix Policy

- **Patch releases (`2.1.1`):** Targeted bug fixes cherry-picked onto the `2.1` release line. Require **24h** internal self-test + **48h** external beta soak before production.
- **Emergency hotfixes (crash-on-launch, playback broken, security/privacy issue):** May fast-track to External Beta after automated CI + maintainer physical-device verification and promote to Production after **24h** clean telemetry.

---

## 5. Signing & Authorization Guardrails

- Keep all signing keystores, certificates, provisioning profiles, and store API keys strictly **outside Git**.
- Release tags, signed archives, GitHub release publishing, Google Play uploads, and TestFlight/App Store submissions always require explicit maintainer authorization.
