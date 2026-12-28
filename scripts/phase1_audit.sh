#!/usr/bin/env bash
set -euo pipefail

# Optional Evolution X Android 15 (vic) source audit script for Phase 1 & Phase 2.
OUT="evo_vic_audit"
mkdir -p "$OUT"

echo "=== 1. Check manifest & repo layout (branch: vic) ==="
if [ ! -d evo-manifest ]; then
  git clone --depth 1 -b vic https://github.com/Evolution-X/manifest.git evo-manifest
fi
grep -iE "Evolver|frameworks_base|SystemUI|Launcher3|vendor_evolution|frameworks_ex" evo-manifest/*.xml   > "$OUT/01_manifest_repos.txt" || true

clone_repo() {
  local name="$1"
  local url="https://github.com/Evolution-X/${name}.git"
  if git ls-remote --exit-code --heads "$url" vic >/dev/null 2>&1; then
    if [ ! -d "$name" ]; then
      git clone --filter=blob:none --no-checkout -b vic "$url" "$name"
    fi
    git -C "$name" sparse-checkout init --cone
    shift
    if [ "$#" -gt 0 ]; then
      git -C "$name" sparse-checkout set "$@"
    fi
    git -C "$name" checkout vic
    echo "CLONED $name ($(git -C "$name" rev-parse --short HEAD))" >> "$OUT/00_repo_heads.txt"
  else
    echo "MISSING_OR_NO_VIC_BRANCH: $name" >> "$OUT/00_repo_heads.txt"
  fi
}

echo "=== 2. Fetch targeted sparse trees ==="
clone_repo "packages_apps_Evolver"
clone_repo "frameworks_base" packages/SystemUI core/java/android/provider
clone_repo "frameworks_ex"
clone_repo "packages_apps_SystemUI"
clone_repo "packages_apps_Launcher3" quickstep src

echo "=== 3. Phase 1 feature-to-source grep ==="
PATTERN='now.?bar|lyric|ongoing.*progress|progress.*chip|ongoing.*chip|bluetooth.*batt|charging.*stat|charging.*info|charging.*watt|cover.?art|album.?art|media.*art'

if [ -d packages_apps_Evolver ]; then
  git -C packages_apps_Evolver grep -inE "$PATTERN" > "$OUT/02_evolver_hits.txt" || true
  git -C packages_apps_Evolver log --oneline --grep="now\|lyric\|ongoing\|progress\|bluetooth\|charging\|cover\|media" -n 80     > "$OUT/03_evolver_commits.txt" || true
fi

if [ -d frameworks_base ]; then
  git -C frameworks_base grep -inE "$PATTERN" packages/SystemUI core/java/android/provider/Settings.java     > "$OUT/04_frameworks_base_hits.txt" || true
  git -C frameworks_base log --oneline --grep="now bar\|nowbar\|lyric\|ongoing\|progress chip\|charging\|bluetooth batt\|cover art" -n 80     > "$OUT/05_frameworks_base_commits.txt" || true

  echo "=== 4. Phase 2 X-button & dismissal trace ==="
  git -C frameworks_base grep -inE "dismiss|cancelNotification|onNotificationClear|ic_close|removeTask|deleteIntent|actionIntent"     packages/SystemUI/src/com/android/systemui/statusbar     packages/SystemUI/src/com/android/systemui/media     > "$OUT/06_systemui_dismiss_hits.txt" || true
fi

if [ -d packages_apps_Launcher3 ]; then
  git -C packages_apps_Launcher3 grep -inE "removeTask|dismiss" quickstep/src     > "$OUT/07_launcher3_dismiss_hits.txt" || true
fi

echo "Done. Inspect files inside: $OUT/"
ls -lh "$OUT"
