#!/bin/bash
# Starts display :1 for the launcher. The VNC side listens only on a unix socket in the app's
# private storage, so no other app on the phone can reach it.
set -uo pipefail
geometry=${1:-1080x1920}
dpi=${2:-160}
fps=${3:-60}
sock=/run/dither/vnc.sock

pkill -u "$(id -u)" -x Xvnc 2>/dev/null
rm -f /tmp/.X1-lock /tmp/.X11-unix/X1 "$sock"
mkdir -p /tmp/.X11-unix "$XDG_RUNTIME_DIR"
chmod 1777 /tmp/.X11-unix 2>/dev/null
chmod 700 "$XDG_RUNTIME_DIR"
touch ~/.Xauthority
xauth -f ~/.Xauthority remove :1 >/dev/null 2>&1
xauth -f ~/.Xauthority add :1 . "$(mcookie)"

# SendPrimary=0: only text that is copied leaves the display, not everything that gets selected.
Xvnc :1 -geometry "$geometry" -depth 24 -dpi "$dpi" -auth ~/.Xauthority \
    -rfbport -1 -rfbunixpath "$sock" -rfbunixmode 0600 -SecurityTypes None \
    -SendPrimary=0 -MaxCutText 4194304 -AlwaysShared -FrameRate "$fps" -AcceptSetDesktopSize=1 -nolisten tcp -desktop "Dither" &
server=$!
for _ in $(seq 100); do
    [[ -S $sock ]] && break
    kill -0 $server 2>/dev/null || { echo "Xvnc stopped" >&2; exit 1; }
    sleep 0.1
done
echo "::ready::"
xsetroot -solid "${DITHER_DESKTOP_COLOR:-#0B0E12}" 2>/dev/null
eval "$(dbus-launch --sh-syntax 2>/dev/null)" || true
openbox --config-file /etc/dither/openbox.xml &
wait $server
