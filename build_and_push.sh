#!/usr/bin/env bash
set -euo pipefail

REPO_NAME="${1:-SmartNowBar-Root}"

if [ ! -d .git ]; then
  git init -b main
fi

git add -A
git commit -m "Smart Now Bar Root v3.2: Auto-hide island when notification shade or Quick Settings opens" || echo "No new changes to commit."

if ! git remote get-url origin >/dev/null 2>&1; then
  gh repo create "$REPO_NAME" --public --source=. --remote=origin --push
else
  git branch -M main
  git push -u origin main
fi

sleep 8
RUN_ID=$(gh run list --limit 1 --json databaseId -q '.[0].databaseId' 2>/dev/null || true)
if [ -n "${RUN_ID:-}" ]; then
  gh run watch "$RUN_ID" || true
fi
