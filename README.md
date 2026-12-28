# Smart Now Bar — Root APK (Redmi Note 9 Pro / `curtana`)

A single, unified Android 15 (API 35) **Root APK** (`dev.curtana.smartnowbar`) for **LineageOS 15** with Magisk `su`. No LSPosed and no `SystemUI.apk` modifications.

## What's Inside
- **Single Data Engine (`SmartNowBarEngine`)**: Drives both display contexts from one `StateFlow<SmartNowBarState>` (zero duplicate collectors).
- **Compact Status-Bar Capsule**: Floats right of the clock via `TYPE_ACCESSIBILITY_OVERLAY`, dynamically bounded before `curtana`'s centered `DisplayCutout`. Tap it to toggle a peek panel.
- **Expanded Lock-Screen Card**: Media player, hardware-blurred album art backdrop (`RenderEffect`, never blurs text), live lyric bridge, Bluetooth battery pill, live charging telemetry (`W`, `mA`, `V`, `°C`, USB type), and ongoing progress/activity cards.
- **Strict X-Button Semantics (`CardActionDispatcher`)**: Keeps `CancelIntent`, `DismissNotification`, `StopMedia`, and `HideLocalCard` strictly separate—never invokes Quickstep `removeTask`.
- **Root Helpers (`root/`)**:
  - `RootAutoSetup` — auto-enables Notification Access and appends Accessibility Service (without overwriting others), plus reversible backup/restore for your verified LineageOS lock-screen media key.
  - `CurtanaSysfsReader` — single-call `/sys/class/power_supply/*` polling that automatically pauses when screen turns off or charger is unplugged.
  - `BluetoothDumpsysParser` — optional heuristic fallback for `dumpsys bluetooth_manager`.
- **R8-Shrunk Release Workflow**: `.github/workflows/build.yml` builds both `SmartNowBar-Root-debug.apk` and `SmartNowBar-Root-release.apk` with Gradle 8.11.1 + JDK 17 + Android SDK 35 and publishes them to artifacts and the `latest` GitHub Release.
- **No Unverified Evolution X Symbols**: No invented Evolution X `vic` class names or Settings keys are bundled. Run `scripts/phase1_audit.sh` anytime if you want to inspect the real `Evolution-X` `vic` source tree.

## Quick Build via Termux + GitHub Actions
```sh
termux-setup-storage
mkdir -p ~/SmartNowBar-Root && cd ~/SmartNowBar-Root
unzip -o ~/storage/downloads/SmartNowBar-Root-GitHub-Ready.zip
chmod +x build_and_push.sh scripts/*.sh
./build_and_push.sh SmartNowBar-Root
```
(If pushing to an existing repository, initialize a remote first with `git remote add origin <url>`.)

Download `SmartNowBar-Root-release.apk` from your GitHub repo's **Releases → latest** tab (or **Actions → Artifacts**).

## Note on Side-by-Side Install
Uses package ID `dev.curtana.smartnowbar` so it installs alongside any existing `NowBar-Root` build without signature conflict.

## Clean Uninstall / Recovery
1. If you hid LineageOS's native lock-screen media card, tap **Restore Native Lock-Screen Media** inside the app first.
2. Revoke Notification Access & disable Smart Now Bar Overlay in Android Settings.
3. Uninstall `Smart Now Bar`. Because `SystemUI.apk` is untouched, LineageOS remains completely stock.

## On-Device Verification Script
Run `sh scripts/curtana_check.sh` in Termux with your charger plugged in and Bluetooth earbuds connected to inspect your exact `curtana` kernel `current_now` scaling, `dumpsys bluetooth_manager` battery fields, and LineageOS lock-screen media setting key.
