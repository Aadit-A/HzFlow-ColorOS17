# HzFlow — App-Specific Refresh Rate Switcher for ColorOS 17

A lightweight (**~66–67 KB**), **100% offline**, rootless Android utility that brings back and extends Realme UI's **App-specific refresh rate** feature on **ColorOS 17** — letting you pick a separate display refresh rate (**60 Hz** up to your panel's hardware maximum: **60 / 90 / 120 / 144 / 165 / 185 Hz**) for **every installed app individually**.

Open a configured app and your refresh rate switches automatically — even if ColorOS normally caps that app at 60 Hz (such as **Clash Royale** or other non-whitelisted apps). Exit, press Home, or minimize to Recents and your phone instantly snaps back to its normal system refresh rate.

> **Tested Device & Firmware**
> - **Realme GT 6T (India)** — **ColorOS `17.0.1.200`**
> - Verified working seamlessly with Usage Access granted and unrestricted background activity enabled.
> - Other OPPO, OnePlus, and Realme devices running ColorOS 16 / 17 may also work, but have not been tested directly.

This single repository includes **two editions** of HzFlow (full source code in separate folders and both ready-to-install APKs on [GitHub Releases](https://github.com/Aadit-A/HzFlow-ColorOS17/releases)) so you can choose whichever fits your device and preferences best.

## Screenshots

| App List | Settings Page |
| :---: | :---: |
| <img src="screenshots/app-list.jpg" alt="HzFlow App List" width="280" /> | <img src="screenshots/settings-page.jpg" alt="HzFlow Settings Page" width="280" /> |

---

## Which Edition Should I Choose?

| Feature | **`v1.1.2` — Usage Access Edition** *(Recommended)* | **`v1.0.2` — Accessibility Edition** |
| --- | --- | --- |
| **APK file** | [`HzFlow-v1.1.2-UsageAccess.apk`](https://github.com/Aadit-A/HzFlow-ColorOS17/releases/download/v1.1.2/HzFlow-v1.1.2-UsageAccess.apk) (`~72 KB`) | [`HzFlow-v1.0.2-Accessibility.apk`](https://github.com/Aadit-A/HzFlow-ColorOS17/releases/download/v1.0.2/HzFlow-v1.0.2-Accessibility.apk) (`~70 KB`) |
| **Source folder** | `v1.1.0-usage-access/` | `v1.0.0-accessibility/` |
| **App detection method** | `UsageStatsManager` (`250 ms` check while screen is ON) | `AccessibilityService` (`TYPE_WINDOW_STATE_CHANGED`, event-driven) |
| **Google Play Protect** | **Installs cleanly with Play Protect ON** | Hard-blocked by Play Protect Enhanced Fraud Protection in India & other regions (requires ADB install or temporarily toggling Play Protect) |
| **Android 13–17 "Restricted settings"** | **Not required** | Required (`App Info → ⋮ → Allow restricted settings`) |
| **Banking / UPI / anti-cheat apps** | **Friendly** (no Accessibility flag) | Some apps warn or block if *any* third-party Accessibility service is enabled |
| **Ongoing notification** | Quiet minimized notification (can be muted/hidden) | **None** |
| **Switch latency** | Near-instant (`≤ 250 ms`, hidden in app animation) | Instant (`0 ms` event-driven) |
| **Screen-OFF battery drain** | **~0%** (timer fully canceled) | **~0%** (no polling) |
| **Network / Internet access** | **None** (zero `INTERNET` permission) | **None** (zero `INTERNET` permission) |

> **Why choose `v1.1.0` (Usage Access) over `v1.0.0` (Accessibility)?**
> - **No Play Protect block:** Installs directly without disabling Google Play Protect's Enhanced Fraud Protection.
> - **Simpler setup:** Skips Android 13–17's extra *"Allow restricted settings"* step in App Info.
> - **Stronger privacy boundary & fewer app warnings:** `PACKAGE_USAGE_STATS` only sees app launch/exit timestamps — unlike Accessibility, it never triggers warnings or blocks in Indian banking, UPI, or anti-cheat gaming apps.
> - **Virtually the same battery life & speed:** Both have ~0% drain when the screen is off; `v1.0.0` is only worth picking if you specifically want **zero ongoing notification** and pure event-driven switching.

> **Important:** Both editions share the **exact same package name (`com.hzflow.coloros`) and signing key**. Existing users can **update directly in-place** (install the newer APK over your current copy — your saved rules and permissions stay intact). `v1.1.2` uses `versionCode=6` and `v1.0.2` uses `versionCode=5` (uninstall first only if downgrading from Usage Access to Accessibility).

> **What's New in `v1.1.2` / `v1.0.2`**
> - **Restricted Settings Setup Fix:** On Android 13–17 / ColorOS 17, App Info hides `⋮ → Allow restricted settings` until you first try to toggle **Usage Access** or **Accessibility** and hit the *"Restricted setting"* popup. Both editions now guide Step 1 → Step 2 in the correct order, display live `android:access_restricted_settings` status (`AppOpsManager`), auto-refresh on return from Settings, launch App Info with `FLAG_ACTIVITY_NEW_TASK`, and include a copyable ADB unlock fallback (`adb shell appops set com.hzflow.coloros ACCESS_RESTRICTED_SETTINGS allow`).
> - **Floating Window (ZoomWindow) 60 Hz Reset Fix** *(from `v1.1.1` / `v1.0.1`)*: Keeps/restores your overridden app's refresh rate after closing any floating window (unconfigured, 60 Hz, or 120 Hz).

---

## How Exactly Both Apps Work

ColorOS 17 / Realme UI restricts non-whitelisted apps (including many games) to 60 Hz using an internal system whitelist (`/my_product/etc/refresh_rate_config.xml`) enforced by the **`oplusscreenmode`** system service.

Both editions share the **exact same ColorOS 17 switching engine**:

1. **Dynamic Native `oplusscreenmode` Bridge (`OplusScreenModeBridge.java`)**
   - Uses runtime reflection to look up Android's `oplusscreenmode` Binder service (`IOplusScreenMode$Stub`), method signatures, and `TRANSACTION_*` codes dynamically — avoiding hardcoded IDs that break across OTA updates.
   - Calls `requestRefreshRateWithToken(...)` to hold a temporary foreground vote tied to an `IBinder` token (automatically released by ColorOS on exit or even if the process stops) and `requestGameRefreshRate(package, rateId)` when **Force Bypass** is enabled.
   - Tracks every pinned package so overrides are cleared back to `0` (Auto/Default) whenever you exit, switch apps, delete a rule, or tap **Restore System Hz**.
2. **ColorOS 17 Settings Override & Max-Hz Bypass (`RefreshController.java`)**
   - Maps each target Hz to ColorOS 17's verified `OplusRefreshRateConfigs` `rateId` enum:
     `0` = Auto · `1` = 90 Hz · `2` = 60 Hz · `3` = 120 Hz · `4` = 144 Hz · `7` = 165 Hz · `8` = 185 Hz.
   - When **Force Bypass 60 Hz Lock** is ON at your panel's max rate, writes **`1.0`** to `peak_refresh_rate` and `min_refresh_rate` (ColorOS's special override value that breaks per-app 60 Hz caps) alongside `oplus_customize_screen_refresh_rate` (and `choice_mode_rate` if present).
   - For intermediate rates (e.g., `60 Hz` or `90 Hz`), writes the exact numeric Hz (`60.0` / `90.0`) to cap and floor the panel.
3. **Atomic Snapshot & Exact Restore (`SettingsSnapshotStore.java`)**
   - Synchronously snapshots `peak_refresh_rate`, `min_refresh_rate`, `oplus_customize_screen_refresh_rate`, and `choice_mode_rate` **before** applying any override.
   - Explicitly records originally **absent** keys and deletes them cleanly via `ContentResolver.delete()` when restoring so nothing on your phone is permanently altered.
   - `BootRestoreReceiver` restores any stale snapshot automatically after a reboot or app update (and on `v1.1.0`, restarts the monitor if enabled and permitted).

### The Only Difference: Foreground App Detection (`RefreshMonitorService.java`)
- **`v1.1.0` (Usage Access Edition):** Polls `UsageStatsManager.queryEvents()` looking strictly for `ACTIVITY_RESUMED` / `MOVE_TO_FOREGROUND` events every **`250 ms`** while the screen is **ON**. Runs as a quiet Android 14–17 `specialUse` foreground service so ColorOS doesn't kill it. **Stops polling completely** on `ACTION_SCREEN_OFF` or when Battery Saver turns ON.
- **`v1.0.0` (Accessibility Edition):** Uses an `AccessibilityService` with `android:canRetrieveWindowContent="false"` and `android:accessibilityEventTypes="typeWindowStateChanged"`. Runs **zero polling loops** — Android pushes an event only when a window changes. Ignores transient SystemUI overlays (volume slider, notification shade, toasts, quick peek) while immediately restoring on Home, Recents/Overview, Lockscreen/Keyguard, unconfigured apps, or Battery Saver.

Both editions ignore active keyboards (IMEs) and permission dialogs so refresh rate never flickers while typing.

---

## How to Install (Non-Technical Guide)

### Option A — Install `v1.1.2` Usage Access Edition *(Recommended)*
1. Download [**`HzFlow-v1.1.2-UsageAccess.apk`**](https://github.com/Aadit-A/HzFlow-ColorOS17/releases/download/v1.1.2/HzFlow-v1.1.2-UsageAccess.apk) from the [`v1.1.2` GitHub Release](https://github.com/Aadit-A/HzFlow-ColorOS17/releases/tag/v1.1.2).
2. Tap the APK to install — **no need to turn off Google Play Protect**.
   *(If Play Protect shows a standard "Unrecognized app" prompt because it is a self-signed indie APK, tap **More details → Install anyway**. It will not trigger the "sensitive data" hard block.)*
3. Open **HzFlow** → tap **Usage OFF** (or the gear icon).
4. Tap **Open Usage Access Settings** → toggle **HzFlow** **ON**.
5. Tap **Keep Alive (Battery)** and allow **unrestricted background activity** so ColorOS doesn't stop the monitor.
6. *(Optional)* Long-press the quiet **HzFlow Active** notification → minimize/mute its notification channel if you want a cleaner status bar.

### Option B — Install `v1.0.2` Accessibility Edition
1. Download [**`HzFlow-v1.0.2-Accessibility.apk`**](https://github.com/Aadit-A/HzFlow-ColorOS17/releases/download/v1.0.2/HzFlow-v1.0.2-Accessibility.apk) from the [`v1.0.2` GitHub Release](https://github.com/Aadit-A/HzFlow-ColorOS17/releases/tag/v1.0.2).
2. Because it uses `BIND_ACCESSIBILITY_SERVICE`, **Google Play Protect Enhanced Fraud Protection** (India & other regions) will block installing it directly from a browser or file manager. To install it safely:
   - **Method 1 (No PC — Play Protect toggle):**
     1. Open **Google Play Store** → tap your **profile icon** (top right) → **Play Protect** → **gear icon** (top right).
     2. Turn **OFF** **Scan apps with Play Protect**.
     3. Tap **`HzFlow-v1.0.2-Accessibility.apk`** to install it.
     4. Go back to **Play Protect** settings and immediately turn **Scan apps with Play Protect** back **ON** so your device stays protected.
   - **Method 2 (Using a PC via ADB):** Run `adb install -r HzFlow-v1.0.2-Accessibility.apk` (no need to toggle Play Protect).
3. Open **HzFlow** → tap **Service OFF** (or the gear icon).
4. Tap **Open HzFlow App Info** → tap **`⋮`** (top right corner) → **Allow restricted settings**.
5. Go back to HzFlow → tap **Open Accessibility Settings** → enable **HzFlow · Per-App Refresh Rate**.
6. Tap **Keep Alive (Battery)** so ColorOS keeps the service alive.

### Optional (Recommended for Both Editions) — Full Override Permission via ADB
For the most reliable ColorOS `1.0` max-Hz bypass and `oplus_customize_screen_refresh_rate` control, grant `WRITE_SECURE_SETTINGS` **once** via PC (ADB) or Wireless Debugging / Shizuku (persists across reboots):

```bash
adb shell pm grant com.hzflow.coloros android.permission.WRITE_SECURE_SETTINGS
```

*(Tap **Copy ADB Cmd** inside HzFlow's Setup screen to copy it directly.)*

---

## How to Use

1. Open **HzFlow** and verify the top status pills show green (`Monitor ON` / `Service ON`, plus `Secure OK` if you ran the ADB command).
2. Find any app using the **search bar** or **filter chips**.
3. Tap the app → pick your preferred refresh rate (**Default**, **60 Hz**, **90 Hz**, **120 Hz**, or up to your screen's hardware maximum).
4. Keep **Force Bypass 60 Hz Lock** **ON** for stubborn apps/games that ColorOS normally locks at 60 Hz (like Clash Royale).
5. Tap **Save Rule**.
6. Open the app — your screen switches automatically. Exit, press Home, or open Recents/minimize and it restores your normal system refresh rate instantly.

> **Tip for games (e.g., Clash Royale):** HzFlow unlocks the **display panel refresh rate (Hz)**. If a game also has its own internal frame rate toggle (such as *Settings → More Settings → High Frame Rate* in Clash Royale), turn that **ON** inside the game so the game actually renders above 60 FPS.

---

## Permissions Explained (Both Editions)

| Permission | `v1.1.0` | `v1.0.0` | Why It Is Needed |
| --- | :---: | :---: | --- |
| `QUERY_ALL_PACKAGES` | Yes | Yes | Lists all installed user, game, and launchable system apps so you can assign per-app rules. |
| `PACKAGE_USAGE_STATS` *(Usage Access)* | Yes | No | Detects which app opened/exited while the screen is ON. Cannot read screen content or take actions. |
| `BIND_ACCESSIBILITY_SERVICE` | No | Yes | Event-driven foreground app detection only (`canRetrieveWindowContent="false"`, zero screen reading). |
| `FOREGROUND_SERVICE` & `FOREGROUND_SERVICE_SPECIAL_USE` | Yes | No | Keeps the lightweight UsageStats monitor running during active screen-on use on Android 14–17. |
| `POST_NOTIFICATIONS` | Yes | No | Shows the quiet ongoing **HzFlow Active** indicator required for foreground services (Android 13–17). |
| `WRITE_SETTINGS` *(Modify system settings)* | Optional | Optional | Writes `peak_refresh_rate` / `min_refresh_rate` fallback keys if needed. |
| `WRITE_SECURE_SETTINGS` *(One-time ADB)* | Recommended | Recommended | Writes ColorOS's `oplus_customize_screen_refresh_rate` (and `choice_mode_rate`) + `1.0` max-Hz bypass reliably. |
| `RECEIVE_BOOT_COMPLETED` | Yes | Yes | Safely restores snapshotted defaults if the phone reboots mid-override (and restarts `v1.1.0` monitor if enabled). |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Optional | Optional | Prevents ColorOS from killing HzFlow in the background. |
| **`INTERNET`** | **No** | **No** | **Not requested — 100% offline.** |
| **`READ_SMS` / `RECEIVE_SMS` / Notification Listener / Contacts / Camera / Mic / Storage / Location** | **No** | **No** | **Never requested.** |

---

## All Available Settings & Controls

### Main Screen
- **Master Auto-Switch Toggle** (top right) — turns automatic per-app switching ON/OFF globally. Turning it OFF immediately restores your default system refresh rate.
- **Gear Icon** — opens the **Setup & Diagnostics** modal.
- **Live Dashboard Card:**
  - **Live Hz Readout** — displays your current real-time panel refresh rate via `DisplayManager.DisplayListener` with a color-coded status dot (`60 Hz` slate, `90 Hz` cyan, `120 Hz` emerald, `144 Hz` violet, `165+ Hz` amber).
  - **Panel Range** — shows your display's detected minimum and maximum refresh rates (e.g., `Panel 60–120 Hz`).
  - **Active Summary** — shows whether monitoring is active/paused and how many custom rules are saved.
  - **3 Interactive Status Pills** (tap any to open Setup & Diagnostics):
    - `Monitor ON` / `Usage OFF` (`v1.1.0`) or `Service ON` / `Service OFF` (`v1.0.0`)
    - `Oplus Native` / `Oplus Partial` / `Fallback Mode` (shows `oplusscreenmode` availability)
    - `Secure OK` / `Write Sys` / `ADB Setup` (shows write permission state)
- **Search Bar** — instant filtering by **app name** or **package name** (with clear `×` button).
- **Filter Chips:**
  - `All` — all installed launchable apps & user apps (apps with custom rules float to the top)
  - `Custom (N)` — only apps with a refresh rate rule assigned
  - `Games` — detected games (`CATEGORY_GAME` plus common game package patterns)
  - `User` — non-system installed apps
  - `System` — launchable system apps

### Per-App Rate Picker Modal (Tap Any App)
- **Refresh Rate Grid:** `Default` plus every real hardware mode reported by `Display.getSupportedModes()` (your screen's maximum Hz is marked with **`★`**). Choosing `Default` + **Save Rule** removes the rule and clears any native override.
- **Force Bypass 60 Hz Lock** switch — defaults **ON** for custom rules. Enables `IOplusScreenMode.requestGameRefreshRate(...)` + ColorOS's `peak_refresh_rate = 1.0` / `min_refresh_rate = 1.0` override at max Hz for locked apps like Clash Royale. Automatically disabled when `Default` is selected.
- **Game Tip Hint** — shown automatically for detected games reminding you to enable in-game High Frame Rate settings if offered.
- **Cancel** / **Save Rule** buttons.

### Setup & Diagnostics Modal (Tap Gear Icon)
- **`v1.1.0`:** **Open Usage Access Settings** button with live status (`ACTIVE` / `GRANTED` / `OFF`).
- **`v1.0.0`:** **Open HzFlow App Info** (for `Allow restricted settings`) and **Open Accessibility Settings** buttons with live status (`ACTIVE` / `OFF`).
- **Full Override Permissions:** live badge (`SECURE OK` / `SYSTEM ONLY` / `NEEDED`), copyable ADB command box, **Copy ADB Cmd** button, and **Allow Write Settings** button.
- **Keep Alive (Battery)** — requests battery optimization exemption so ColorOS doesn't terminate the service.
- **Display Settings** — opens ColorOS Display & Brightness settings directly.
- **ColorOS Native Probe & Switch Log** — monospace diagnostic box displaying:
  - Device manufacturer/model, Android version/API, Display build ID
  - Live Hz & all hardware `Display.Mode` entries (`*` marks active mode)
  - `Oplus Native Bridge` probe (`oplusscreenmode` presence, descriptor, stub class, proxy status, discovered token/game methods or transaction IDs, last status)
  - Current values of `peak_refresh_rate`, `min_refresh_rate`, `oplus_customize_screen_refresh_rate`, and `choice_mode_rate`
  - Last applied switching channel & last 40 timestamped switch events
- **Re-probe API** — re-runs dynamic `oplusscreenmode` discovery on demand.
- **Copy Report** — copies the full diagnostic report to clipboard for troubleshooting or GitHub issues.
- **Restore System Hz** *(emergency reset)* — immediately releases all native Binder votes, clears tracked per-app overrides, and restores your snapshotted default settings.
- **Clear All Rules** — restores system defaults and wipes all saved per-app rules.

### ColorOS Control Center Quick Settings Tile
- **`HzFlow Auto`** — add this tile from Control Center edit mode to pause or resume per-app automatic switching with a single tap (shows active rule count, `Paused`, `Grant Usage`, or `Setup needed`).

### Automatic Safety Behaviors
- Immediately restores defaults on **screen lock / AOD** (`ACTION_SCREEN_OFF`) so LTPO 1 Hz idle works untouched.
- Immediately restores defaults when **Battery Saver** is enabled (`ACTION_POWER_SAVE_MODE_CHANGED`).
- Immediately restores stale snapshots after a **reboot or app update** (`BootRestoreReceiver`).

---

## Battery Impact

| Scenario | `v1.1.0` (Usage Access) | `v1.0.0` (Accessibility) |
| --- | --- | --- |
| **Screen OFF (standby / overnight)** | **Effectively ~0%.** Polling is completely canceled; zero timers, zero wake locks, zero alarms. LTPO 1 Hz / AOD unaffected. | **Effectively ~0%.** Pure event-driven; zero wake locks, zero timers. LTPO 1 Hz / AOD unaffected. |
| **Screen ON (normal unconfigured apps)** | **Very low.** 4 tiny `queryEvents()` checks/sec (`250 ms`); zero disk/settings/Binder writes when the app hasn't changed. IME list refreshes at most once per 30 s on actual app switches. | **Virtually zero.** Zero timer wakeups while staying inside an app; only runs when a window switches. |
| **Screen ON (forced high-Hz app)** | Depends on the Hz you choose (120/144/165 Hz panel draw dominates power, not HzFlow). | Same. |
| **Battery Saver ON** | Automatically pauses polling and restores defaults. | Automatically restores defaults. |

In real-world daily battery percentage on modern ColorOS 17 hardware (like the Realme GT 6T), the difference between `v1.0.0` and `v1.1.0` is negligible — a tiny fraction of a percent per day.

---

## Privacy & Security

- **100% Local & Offline:** Neither APK requests the `INTERNET` permission. Zero data can ever leave your phone.
- **Zero Ads, Zero Analytics, Zero Trackers, Zero External Libraries:** Pure Java built strictly against the Android SDK (~66–67 KB each).
- **No Sensitive Content Access:**
  - `v1.1.0` uses only `PACKAGE_USAGE_STATS` (app launch/exit timestamps only) and avoids **all** Play Protect Enhanced Fraud Protection permissions.
  - `v1.0.0` sets `android:canRetrieveWindowContent="false"` and subscribes only to `typeWindowStateChanged` — it cannot read text on screen, OTPs, or passwords, or perform taps.
- **Important Notes for `v1.0.0` Users:**
  - If you temporarily disable Play Protect to install `v1.0.0`, **turn Play Protect back ON right after installing**.
  - Some **banking, UPI, and anti-cheat gaming apps** (especially in India) check whether *any* third-party Accessibility service is turned on and may display a warning or block launching. Use **`v1.1.0`** if you encounter this.

---

## How to Compile & Build Either APK From Source

No Gradle or Maven downloads required — both editions compile completely offline with standard Android SDK tools (`aapt2` → `javac` → `d8` → `zipalign` → `apksigner`).

### Prerequisites
- **JDK 17+** (tested with OpenJDK 21)
- **Android SDK Command-line Tools** with:
  - `build-tools;35.0.0` (or any newer 34/35/36 build-tools)
  - `platforms;android-36` (or android-34/35)
- `zip` CLI tool (standard on Linux/macOS/WSL)

### Build Steps (Linux / macOS / Windows WSL)
1. Install SDK packages (if not already installed):
   ```bash
   sdkmanager "platforms;android-36" "build-tools;35.0.0"
   ```
2. Export `ANDROID_HOME` and build whichever edition you want:
   ```bash
   export ANDROID_HOME=/path/to/android-sdk

   # Build v1.1.2 (Usage Access Edition - Recommended)
   cd v1.1.0-usage-access && chmod +x build.sh && ./build.sh

   # Build v1.0.2 (Accessibility Edition)
   cd v1.0.0-accessibility && chmod +x build.sh && ./build.sh
   ```
3. Outputs:
   - `v1.1.0-usage-access/build/HzFlow-v1.1.2-UsageAccess.apk`
   - `v1.0.0-accessibility/build/HzFlow-v1.0.2-Accessibility.apk`
   - Both scripts automatically verify the APK signature (`apksigner verify`) and run `tests/RateCatalogTest.java` (22 assertions).
4. **Custom Release Signing Key** *(recommended for your own GitHub releases — keep your keystore backed up safely and never commit it)*:
   ```bash
   KEYSTORE=/secure/path/release.jks KEY_ALIAS=myalias KEYSTORE_PASS='...' KEY_PASS='...' ./build.sh
   ```

---

## Repository Structure

```text
HzFlow-ColorOS17/
├── README.md                                  # Unified guide for both editions
├── LICENSE                                    # MIT License
├── .gitignore                                 # Ignores build/, releases/, and *.keystore
├── screenshots/
│   ├── app-list.jpg                           # Main dashboard & per-app list screenshot
│   └── settings-page.jpg                      # Setup & Diagnostics page screenshot
├── v1.1.0-usage-access/                       # Standalone source for v1.1.0
│   ├── AndroidManifest.xml
│   ├── build.sh
│   ├── res/
│   ├── src/com/hzflow/coloros/
│   └── tests/RateCatalogTest.java
└── v1.0.0-accessibility/                      # Standalone source for v1.0.0
    ├── AndroidManifest.xml
    ├── build.sh
    ├── res/
    ├── src/com/hzflow/coloros/
    └── tests/RateCatalogTest.java
```

---

## Notes & Disclaimer

- Future ColorOS OTA updates may modify or restrict undocumented `oplusscreenmode` Binder interfaces or Settings keys.
- Use at your own risk; forcing higher refresh rates increases panel power draw and warmth during active use.
- Licensed under the [MIT License](LICENSE).
