#!/bin/bash
# The Linux display: a TigerVNC X server, a window manager that keeps every window full screen,
# and the bits GUI apps expect. Runs as root.
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
echo "::step:: Installing the Linux display"
apt-get install -y --no-install-recommends \
    tigervnc-standalone-server tigervnc-tools xauth x11-xserver-utils x11-utils openbox \
    wmctrl xdotool xclip dbus-x11 x11-apps fonts-dejavu-core fonts-noto-core adwaita-icon-theme \
    hicolor-icon-theme librsvg2-common desktop-file-utils shared-mime-info
echo "::done::"
