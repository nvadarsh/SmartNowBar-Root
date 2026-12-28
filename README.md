# Smart Now Bar Root v2.0 (Redmi Note 9 Pro / `curtana`)

A single unified Android 15 (API 35) **Dynamic Island & Smart Now Bar Root APK** (`dev.curtana.smartnowbar`) for **LineageOS 15** with Magisk `su` — zero LSPosed and zero `SystemUI.apk` modifications.

## What's New in v2.0
- **Zero X / Cancel / Close Buttons + Auto-Close**: The expanded panel closes automatically after a configurable timeout (3–15 s with a hairline top progress bar), on tapping outside (`FLAG_WATCH_OUTSIDE_TOUCH`), on launching an app, on unlock, or when the screen turns off.
- **Horizontally Scrollable Recent Apps & Activities Carousel**: Displays real app icons/logos, unread message counts, active media badge, relative timestamps, and optional live RAM usage (MB via root `ps -A -o RSS,NAME`). Includes Max Apps slider (`3–10`), `>2h` auto-clear filter, and an interactive **App Blacklist** dialog.
- **Real Media Controls & Live Waveform**: Album art with blurred backdrop (`RenderEffect`), overlaid player app logo, live ticking `SeekBar` + timestamps, **Previous / Play-Pause / Next (Skip)** transport controls, tap-to-open player, and a lightweight 4-bar `WaveformView`.
- **Current Opened App Logo**: Real-time foreground detection via `AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED` shows the currently opened app's icon/logo in the compact pill (plus optional icon-only mode when idle).
- **Dynamic Island Event Peeks & Utilities**: New notification peek popups (tap to open), Ringer/Vibrate/Silent/DND/Low-Battery/BT/Charging flashes, live active call/timer/download progress chips, and a **Flashlight/Torch** indicator & quick toggle.
- **Spring Pop & Morph Animations**: Crisp `OvershootInterpolator` transitions when switching compact pill slots or opening/closing the expanded card.

## Upgrade from v1 -> v2 in Termux
```sh
cd ~/SmartNowBar-Root
unzip -o ~/storage/downloads/SmartNowBar-Root-v3.zip
./build_and_push.sh
```
Once green, download the APK:
```sh
gh release download latest -p 'SmartNowBar-Root-release.apk' -D ~/storage/downloads --clobber
```
*(If Android shows a signature conflict because GitHub Actions generates a fresh debug keystore per build, uninstall the previous `Smart Now Bar` once before installing the new APK.)*
