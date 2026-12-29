#!/usr/bin/env bash
# OpenCode Remote bridge: runs a pinned `opencode serve` as a systemd service and (optionally) Caddy in front for TLS.
# Debian/Ubuntu (x86_64, arm64), run as root. Alpine/non-systemd hosts are not supported by this script.
#
#   install.sh [--mode domain|selfsigned|tunnel] [--domain example.com] [--public-port 8443] [--host 1.2.3.4]
#              [--port 4096] [--workspace /srv/opencode] [--yes]
#   install.sh --rotate-password      new random password, restart, print the new link
#   install.sh --show-link            print the connection link again
#
# Modes: domain     Caddy + your domain, automatic Let's Encrypt certificate (ports 80+443 must be open)
#        selfsigned Caddy + a 10-year self-signed certificate on --public-port (pin its SHA-256 in the app)
#        tunnel     no proxy: opencode on 127.0.0.1:<port> only; reach it through an SSH tunnel or WireGuard
set -euo pipefail

OC_VERSION=1.19.6
SHA_X64="sha512-SUQS023u46+2+wMUej1Cm8VSFpHUd2c6cO4m2r7suRaCgrdIjR1iXr7ebl31xb/gHzaYS65xnj1fxRqHpzhU1A=="
SHA_ARM64="sha512-WnlZe6BgxKMeauniWrfiKNSq2tkz4FGwAdsBMeN5WPwsxURVu6Qm2eQuv1SvmJYGEmNKxyVfX3m1worvcP+c9Q=="
ETC=/etc/opencode-bridge
OPT=/opt/opencode-bridge
SVC_USER=opencode
UNIT=/etc/systemd/system/opencode-bridge.service

MODE="" DOMAIN="" PUBLIC_PORT=8443 HOST="" PORT=4096 WORKSPACE=/srv/opencode YES=0 ACTION=install

die() { echo "خطا / error: $*" >&2; exit 1; }
say() { printf '\033[1;36m==>\033[0m %s\n' "$*"; }

while [ $# -gt 0 ]; do
  case "$1" in
    --mode) MODE="$2"; shift 2 ;;
    --domain) DOMAIN="$2"; shift 2 ;;
    --public-port) PUBLIC_PORT="$2"; shift 2 ;;
    --host) HOST="$2"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    --workspace) WORKSPACE="$2"; shift 2 ;;
    --yes|-y) YES=1; shift ;;
    --rotate-password) ACTION=rotate; shift ;;
    --show-link) ACTION=link; shift ;;
    -h|--help) sed -n '2,15p' "$0"; exit 0 ;;
    *) die "unknown option $1" ;;
  esac
done

[ "$(id -u)" -eq 0 ] || die "run as root (sudo bash install.sh ...)"
command -v systemctl >/dev/null || die "systemd is required"

ask() { # ask VAR "question" default  (reads /dev/tty so `curl | bash` still works)
  local v=""
  if [ "$YES" -eq 0 ] && [ -r /dev/tty ]; then read -r -p "$2 [$3]: " v </dev/tty || true; fi
  printf -v "$1" '%s' "${v:-$3}"
}

enc() { local s="$1" o="" c i; for ((i = 0; i < ${#s}; i++)); do c="${s:i:1}"
  case "$c" in [a-zA-Z0-9.~_-]) o+="$c" ;; *) o+=$(printf '%%%02X' "'$c") ;; esac; done; printf '%s' "$o"; }

print_link() {
  # shellcheck disable=SC1091
  . "$ETC/bridge.conf"
  local pass; pass=$(sed -n 's/^OPENCODE_SERVER_PASSWORD=//p' "$ETC/env")
  local link="opencode-remote://connect?url=$(enc "$URL")&user=opencode&pass=$(enc "$pass")&name=$(enc "$(hostname)")&dir=$(enc "$WORKSPACE")"
  [ -n "${FP:-}" ] && link+="&fp=$(enc "$FP")"
  echo
  say "OpenCode Remote connection"
  echo "  URL:      $URL"
  echo "  user:     opencode"
  echo "  password: $pass"
  [ -n "${FP:-}" ] && echo "  cert SHA-256: $FP"
  [ "$MODE" = tunnel ] && echo "  on your PC/phone: ssh -N -L $PORT:127.0.0.1:$PORT $(whoami)@<this-server>   (or use the WireGuard IP)"
  echo
  echo "  $link"
  echo
  if command -v qrencode >/dev/null; then qrencode -t ANSIUTF8 "$link"; fi
  echo "این لینک شامل رمز عبور است؛ آن را جایی منتشر نکن. / This link contains the password; keep it private."
}

new_password() {
  umask 077
  printf 'OPENCODE_SERVER_PASSWORD=%s\nOPENCODE_DISABLE_AUTOUPDATE=1\nOPENCODE_DISABLE_LSP_DOWNLOAD=true\n' "$(openssl rand -hex 24)" > "$ETC/env"
  chmod 600 "$ETC/env"
}

if [ "$ACTION" = link ]; then print_link; exit 0; fi
if [ "$ACTION" = rotate ]; then
  [ -f "$ETC/bridge.conf" ] || die "bridge is not installed"
  new_password; systemctl restart opencode-bridge; say "password rotated"; print_link; exit 0
fi

# ---------------------------------------------------------------- install
[ -f /etc/debian_version ] || die "only Debian/Ubuntu are supported (Alpine: run opencode manually, see README)"
case "$(uname -m)" in
  x86_64|amd64) ARCH=x64; SHA="$SHA_X64" ;;
  aarch64|arm64) ARCH=arm64; SHA="$SHA_ARM64" ;;
  *) die "unsupported CPU $(uname -m)" ;;
esac

if [ -z "$MODE" ]; then
  echo "1) domain     - Caddy + your domain + Let's Encrypt (recommended)"
  echo "2) selfsigned - Caddy + self-signed certificate on a public port"
  echo "3) tunnel     - no proxy, 127.0.0.1 only (SSH tunnel / WireGuard)"
  ask m "mode 1/2/3" 1
  case "$m" in 1|domain) MODE=domain ;; 2|selfsigned) MODE=selfsigned ;; 3|tunnel) MODE=tunnel ;; *) die "bad mode" ;; esac
fi
case "$MODE" in domain|selfsigned|tunnel) ;; *) die "--mode must be domain, selfsigned or tunnel" ;; esac
if [ "$MODE" = domain ] && [ -z "$DOMAIN" ]; then ask DOMAIN "domain pointing to this server (A/AAAA record)" ""; fi
[ "$MODE" != domain ] || [ -n "$DOMAIN" ] || die "--domain is required for mode domain"
[[ "$PORT" =~ ^[0-9]+$ && "$PUBLIC_PORT" =~ ^[0-9]+$ ]] || die "ports must be numbers"

say "packages"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq curl ca-certificates openssl git tar >/dev/null
apt-get install -y -qq qrencode ripgrep >/dev/null 2>&1 || true

say "opencode $OC_VERSION ($ARCH)"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
curl -fsSL -o "$TMP/oc.tgz" "https://registry.npmjs.org/opencode-linux-$ARCH/-/opencode-linux-$ARCH-$OC_VERSION.tgz"
GOT="sha512-$(openssl dgst -sha512 -binary "$TMP/oc.tgz" | base64 -w0)"
[ "$GOT" = "$SHA" ] || die "SHA-512 mismatch for the opencode tarball (expected $SHA, got $GOT)"
tar -xzf "$TMP/oc.tgz" -C "$TMP" package/bin/opencode
install -d -m 755 "$OPT"
install -m 755 "$TMP/package/bin/opencode" "$OPT/opencode"
"$OPT/opencode" --version >/dev/null || die "the opencode binary does not run on this system"

say "user $SVC_USER, workspace $WORKSPACE"
id "$SVC_USER" >/dev/null 2>&1 || useradd --system --create-home --home-dir /var/lib/opencode --shell /usr/sbin/nologin "$SVC_USER"
install -d -o "$SVC_USER" -g "$SVC_USER" -m 750 "$WORKSPACE"
install -d -m 755 "$ETC"
[ -f "$ETC/env" ] || new_password

cat > "$UNIT" <<UNITEOF
[Unit]
Description=OpenCode server for OpenCode Remote
After=network-online.target
Wants=network-online.target

[Service]
User=$SVC_USER
Group=$SVC_USER
EnvironmentFile=$ETC/env
WorkingDirectory=$WORKSPACE
ExecStart=$OPT/opencode serve --hostname 127.0.0.1 --port $PORT
Restart=on-failure
RestartSec=3
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=full

[Install]
WantedBy=multi-user.target
UNITEOF
systemctl daemon-reload
systemctl enable --now opencode-bridge >/dev/null
systemctl restart opencode-bridge

FP=""
if [ "$MODE" = tunnel ]; then
  URL="http://127.0.0.1:$PORT"
else
  say "caddy"
  if ! apt-get install -y -qq caddy >/dev/null 2>&1; then
    apt-get install -y -qq debian-keyring debian-archive-keyring apt-transport-https gnupg >/dev/null
    curl -fsSL https://dl.cloudsmith.io/public/caddy/stable/gpg.key | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
    curl -fsSL https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt > /etc/apt/sources.list.d/caddy-stable.list
    apt-get update -qq && apt-get install -y -qq caddy >/dev/null
  fi
  [ -f /etc/caddy/Caddyfile ] && [ ! -f /etc/caddy/Caddyfile.bak-opencode ] && cp /etc/caddy/Caddyfile /etc/caddy/Caddyfile.bak-opencode
  if [ "$MODE" = domain ]; then
    URL="https://$DOMAIN"
    cat > /etc/caddy/Caddyfile <<CADDYEOF
$DOMAIN {
	reverse_proxy 127.0.0.1:$PORT {
		flush_interval -1
	}
}
CADDYEOF
  else
    [ -n "$HOST" ] || HOST=$(curl -fsS -4 --max-time 5 https://api.ipify.org 2>/dev/null || hostname -I | awk '{print $1}')
    [ -n "$HOST" ] || die "could not detect the public IP; pass --host"
    if [[ "$HOST" =~ ^[0-9.]+$ || "$HOST" == *:* ]]; then SAN="IP:$HOST"; else SAN="DNS:$HOST"; fi
    if [ ! -f "$ETC/cert.pem" ] || ! openssl x509 -in "$ETC/cert.pem" -noout -ext subjectAltName 2>/dev/null | grep -q "${HOST}"; then
      openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 -nodes -days 3650 -subj "/CN=opencode-bridge" \
        -addext "subjectAltName=$SAN" -keyout "$ETC/key.pem" -out "$ETC/cert.pem" 2>/dev/null
    fi
    chgrp caddy "$ETC/key.pem" "$ETC/cert.pem"; chmod 640 "$ETC/key.pem"; chmod 644 "$ETC/cert.pem"
    FP=$(openssl x509 -in "$ETC/cert.pem" -noout -fingerprint -sha256 | cut -d= -f2)
    if [[ "$HOST" == *:* ]]; then URL="https://[$HOST]:$PUBLIC_PORT"; else URL="https://$HOST:$PUBLIC_PORT"; fi
    cat > /etc/caddy/Caddyfile <<CADDYEOF
{
	auto_https disable_redirects
	default_sni $HOST
}
https://:$PUBLIC_PORT {
	tls $ETC/cert.pem $ETC/key.pem
	reverse_proxy 127.0.0.1:$PORT {
		flush_interval -1
	}
}
CADDYEOF
  fi
  caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile >/dev/null 2>&1 || die "Caddyfile is invalid (caddy validate)"
  systemctl enable caddy >/dev/null 2>&1 || true
  systemctl restart caddy
  if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then
    if [ "$MODE" = domain ]; then ufw allow 80/tcp >/dev/null; ufw allow 443/tcp >/dev/null; else ufw allow "$PUBLIC_PORT/tcp" >/dev/null; fi
    say "ufw: port opened"
  fi
fi

cat > "$ETC/bridge.conf" <<CONFEOF
MODE=$MODE
URL=$URL
PORT=$PORT
WORKSPACE=$WORKSPACE
FP=$FP
CONFEOF

say "waiting for opencode"
PASS=$(sed -n 's/^OPENCODE_SERVER_PASSWORD=//p' "$ETC/env")
for _ in $(seq 1 30); do
  if curl -fsS -u "opencode:$PASS" "http://127.0.0.1:$PORT/global/health" >/dev/null 2>&1; then OK=1; break; fi; sleep 1
done
[ "${OK:-0}" = 1 ] || { journalctl -u opencode-bridge -n 30 --no-pager || true; die "opencode did not start"; }
say "opencode is running ($("$OPT/opencode" --version 2>/dev/null))"
print_link
