#!/bin/bash
# Provisions the Debian rootfs for OpenCode. Idempotent and resumable: finished stages leave a marker in $DONE.
set -e
set -o pipefail
export DEBIAN_FRONTEND=noninteractive
trap 'rc=$?; echo "::error exit $rc at line $LINENO: $BASH_COMMAND"' ERR
mkdir -p /etc/apt/apt.conf.d /tmp /var/tmp /root/projects
chmod 1777 /tmp /var/tmp 2>/dev/null || true
echo 'APT::Sandbox::User "root";' > /etc/apt/apt.conf.d/01-proot
[ -s /etc/resolv.conf ] || printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' > /etc/resolv.conf
APT="-o APT::Status-Fd=1 -o Dpkg::Use-Pty=0 -o Dpkg::Progress-Fancy=0 -o Acquire::Retries=3"
DONE=/var/lib/opencode-bootstrap; mkdir -p "$DONE"
stage() { echo "::stage $1/4 $2"; if [ -f "$DONE/$1" ]; then echo "قبلاً انجام شده"; return 1; fi; return 0; }
dpkg --configure -a || true
echo "::stage 1/4 به‌روزرسانی فهرست بسته‌ها"
apt-get update -y $APT
if stage 2 "ابزارهای پایه (git، ripgrep، curl)"; then
  apt-get install -y $APT --no-install-recommends ca-certificates curl git ripgrep bash coreutils less procps unzip xz-utils nano openssh-client
  touch "$DONE/2"
fi
if stage 3 "Python 3"; then
  apt-get install -y $APT --no-install-recommends python3 python3-pip python3-venv || echo "::warn python3 نصب نشد"
  touch "$DONE/3"
fi
if stage 4 "Node.js (برای سرورهای MCP)"; then
  apt-get install -y $APT --no-install-recommends nodejs npm || echo "::warn nodejs نصب نشد"
  touch "$DONE/4"
fi
git config --global init.defaultBranch main 2>/dev/null || true
git config --global user.email "opencode@android.local" 2>/dev/null || true
git config --global user.name "OpenCode Android" 2>/dev/null || true
echo "✔ done"
