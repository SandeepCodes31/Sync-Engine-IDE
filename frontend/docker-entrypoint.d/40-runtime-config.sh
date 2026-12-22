#!/bin/sh
set -eu

# Writes strictly public API/WS endpoint overrides at container boot (never credentials or secrets).
escape_js() {
  printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g'
}

API_URL="$(escape_js "${SYNC_PUBLIC_API_BASE_URL:-}")"
WS_URL="$(escape_js "${SYNC_PUBLIC_WS_URL:-}")"

cat > /usr/share/nginx/html/runtime-config.js <<EOF
window.__SYNC_ENGINE_CONFIG__ = {
  API_BASE_URL: "${API_URL}",
  WS_URL: "${WS_URL}"
};
EOF
