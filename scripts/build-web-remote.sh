#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WEB_DIR="$ROOT_DIR/web-remote"
ASSETS_DIR="$ROOT_DIR/core-webserver/src/main/assets/web"

echo "[AuraMusic] Building mobile Web/PWA remote..."
cd "$WEB_DIR"
npm install
npm run build

echo "[AuraMusic] Copying dist -> $ASSETS_DIR"
rm -rf "$ASSETS_DIR"
mkdir -p "$ASSETS_DIR"
cp -R "$WEB_DIR/dist/." "$ASSETS_DIR/"

echo "[AuraMusic] Done. Bundle size:"
du -sh "$ASSETS_DIR"
