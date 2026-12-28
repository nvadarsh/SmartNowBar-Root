#!/usr/bin/env bash
set -euo pipefail

# Termux helper to initialize Git, push to main, and watch the GitHub Actions APK build.
# Usage: ./build_and_push.sh <repo-name>   (default: SmartNowBar-Root)

REPO_NAME="${1:-SmartNowBar-Root}"

if ! git config user.name >/dev/null 2>&1; then
  echo "Git user.name is not set. Run:"
  echo "  git config --global user.name 'nvadarsh'"
  echo "  git config --global user.email 'your-email@users.noreply.github.com'"
  exit 1
fi

if [ ! -d .git ]; then
  git init -b main
fi

git add .
git commit -m "Smart Now Bar Root APK (LineageOS 15 / curtana)" || echo "No new changes to commit."

if ! git remote get-url origin >/dev/null 2>&1; then
  echo "Creating/linking GitHub repo: ${REPO_NAME}"
  gh repo create "$REPO_NAME" --public --source=. --remote=origin --push
else
  git branch -M main
  git push -u origin main
fi

echo "Triggering/watching build log (Ctrl+C only exits viewer; build keeps running in cloud)..."
sleep 3
gh run watch || true
