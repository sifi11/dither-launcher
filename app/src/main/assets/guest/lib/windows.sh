#!/bin/bash
# Tells the launcher which windows are open on display :1, so it can give each Linux app its own
# Android task, and focuses or closes windows when the launcher asks on stdin.
#
# Output, whenever the list changes:
#   ::windows::
#   <id> TAB <pid> TAB <wm class> TAB <kind> TAB <transient for, or -> TAB <title>
#   ::end::
# kind is normal, dialog, splash or other (docks, toolbars, utility windows).
# Input lines: "focus <id>" or "close <id>".
export DISPLAY=:1
exec 3<&0

declare -A kinds parents titles
last=""

hex() { printf '0x%08x' "$(($1))" 2>/dev/null; }

describe() {
    local id=$1 props kind parent
    props=$(xprop -id "$id" _NET_WM_WINDOW_TYPE WM_TRANSIENT_FOR 2>/dev/null) || return 1
    parent=-
    if [[ $props =~ WM_TRANSIENT_FOR\(WINDOW\):\ window\ id\ \#\ (0x[0-9a-fA-F]+) ]]; then
        parent=$(hex "${BASH_REMATCH[1]}")
        [[ $parent == 0x00000000 ]] && parent=-
    fi
    case $props in
        *_NET_WM_WINDOW_TYPE_DIALOG*) kind=dialog ;;
        *_NET_WM_WINDOW_TYPE_SPLASH*) kind=splash ;;
        *_NET_WM_WINDOW_TYPE_NORMAL*) kind=normal ;;
        *"_NET_WM_WINDOW_TYPE(ATOM)"*) kind=other ;;
        *) [[ $parent == - ]] && kind=normal || kind=dialog ;;
    esac
    kinds[$id]=$kind
    parents[$id]=$parent
}

snapshot() {
    local out="" id desk pid class host title
    local -A open=()
    while read -r id desk pid class host title; do
        [[ $id == 0x* ]] || continue
        id=$(hex "$id")
        [[ -n ${kinds[$id]:-} ]] || describe "$id" || continue
        open[$id]=1
        # Says when the title changes, and ends with the window.
        if [[ -z ${titles[$id]:-} ]]; then
            xprop -spy -id "$id" _NET_WM_NAME WM_NAME >&4 2>/dev/null 3<&- &
            titles[$id]=$!
        fi
        title=${title//$'\t'/ }
        out+="$id"$'\t'"$pid"$'\t'"$class"$'\t'"${kinds[$id]}"$'\t'"${parents[$id]}"$'\t'"$title"$'\n'
    done < <(wmctrl -lpx 2>/dev/null)
    for id in "${!titles[@]}"; do
        [[ -n ${open[$id]:-} ]] || unset "titles[$id]" "kinds[$id]" "parents[$id]"
    done
    if [[ $out != "$last" ]]; then
        last=$out
        printf '::windows::\n%s::end::\n' "$out"
    fi
}

# Requests from the launcher, which stops this script with the display.
while read -r command id <&3; do
    [[ $id =~ ^0x[0-9a-fA-F]+$ ]] || continue
    case $command in
        focus) wmctrl -i -a "$id" 2>/dev/null ;;
        close) wmctrl -i -c "$id" 2>/dev/null ;;
    esac
done &

# Everything below waits for X to say something changed; nothing runs while nothing does.
events=$(mktemp -u "${TMPDIR:-/tmp}/dither-windows.XXXXXX")
mkfifo -m 600 "$events" && exec 4<>"$events" || exit 1
rm -f "$events"

# xprop can't follow a property no program has named yet, and the window manager may still be starting.
for _ in $(seq 60); do
    [[ $(xprop -root _NET_CLIENT_LIST 2>/dev/null) == *"(WINDOW)"* ]] && break
    sleep 0.5
done

# The window manager updates _NET_CLIENT_LIST as windows come and go.
{ xprop -root -spy _NET_CLIENT_LIST 2>/dev/null; echo gone; } >&4 &
snapshot
while read -r event <&4; do
    case $event in
        gone) exit ;; # the display stopped
        _NET_CLIENT_LIST*) ;;
        *)
            # A title. Some change many times a second (a spinner, a clock), so they're read at
            # most every 2 seconds, unless a window comes or goes meanwhile.
            until=$((SECONDS + 2))
            while ((SECONDS < until)) && read -r -t $((until - SECONDS)) event <&4; do
                [[ $event == _NET_CLIENT_LIST* ]] && break
                [[ $event == gone ]] && exit
            done
            ;;
    esac
    snapshot
done
