#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WEB_DIR="$ROOT_DIR/web-remote"
ASSETS_DIR="$ROOT_DIR/core-webserver/src/main/assets/web"

echo "[AuraMusic] Building mobile Web/PWA remote..."
cd "$WEB_DIR"
npm install --no-audit --no-fund
npm run build

echo "[AuraMusic] Copying dist -> $ASSETS_DIR"
mkdir -p "$ASSETS_DIR/assets"
for file in "$WEB_DIR"/dist/*; do
  name="$(basename "$file")"
  if [[ "$name" == icon-*.png && -f "$ASSETS_DIR/$name" ]]; then continue; fi
  cp -R "$file" "$ASSETS_DIR/"
done
for file in "$ASSETS_DIR"/assets/index-*.{js,css}; do
  if [[ -f "$file" && ! -f "$WEB_DIR/dist/assets/$(basename "$file")" ]]; then rm "$file"; fi
done

echo "[AuraMusic] Done. Bundle size:"
du -sh "$ASSETS_DIR"
