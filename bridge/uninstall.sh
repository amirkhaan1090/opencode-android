#!/usr/bin/env bash
# Removes the OpenCode Remote bridge. --purge also deletes the opencode user, its home and the workspace.
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "run as root" >&2; exit 1; }
WORKSPACE=/srv/opencode
# shellcheck disable=SC1091
[ -f /etc/opencode-bridge/bridge.conf ] && . /etc/opencode-bridge/bridge.conf
systemctl disable --now opencode-bridge 2>/dev/null || true
rm -f /etc/systemd/system/opencode-bridge.service && systemctl daemon-reload
if [ -f /etc/caddy/Caddyfile.bak-opencode ]; then
  mv /etc/caddy/Caddyfile.bak-opencode /etc/caddy/Caddyfile
  systemctl restart caddy 2>/dev/null || true
fi
rm -rf /opt/opencode-bridge /etc/opencode-bridge
if [ "${1:-}" = --purge ]; then
  userdel -r opencode 2>/dev/null || true
  rm -rf "$WORKSPACE"
fi
echo "OpenCode bridge removed (Caddy package left installed: apt-get remove caddy)."
