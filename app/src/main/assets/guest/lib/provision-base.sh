#!/bin/bash
# Runs once as root, after the Ubuntu base image is unpacked, and again from Settings > Repair.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
step() { echo "::step:: $*"; }

step "Updating package lists"
apt-get update

step "Installing the base system"
apt-get install -y --no-install-recommends \
    ca-certificates curl wget git openssh-client gnupg sudo bash-completion locales tzdata \
    xz-utils zstd unzip zip file jq ripgrep fd-find procps psmisc less nano vim-tiny tmux htop \
    python3 python3-venv python3-pip make man-db
ln -sf /usr/bin/fdfind /usr/local/bin/fd

if [[ -n ${DITHER_TZ:-} && -e /usr/share/zoneinfo/$DITHER_TZ ]]; then
    ln -sf "/usr/share/zoneinfo/$DITHER_TZ" /etc/localtime
    echo "$DITHER_TZ" >/etc/timezone
fi

step "Installing Node.js 24"
/usr/local/lib/dither/install-node.sh

step "Setting up the dither user"
chown -R dither:dither /home/dither 2>/dev/null || true
echo "::done::"
