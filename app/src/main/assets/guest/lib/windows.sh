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

declare -A kinds parents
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
    while read -r id desk pid class host title; do
        [[ $id == 0x* ]] || continue
        id=$(hex "$id")
        [[ -n ${kinds[$id]:-} ]] || describe "$id" || continue
        title=${title//$'\t'/ }
        out+="$id"$'\t'"$pid"$'\t'"$class"$'\t'"${kinds[$id]}"$'\t'"${parents[$id]}"$'\t'"$title"$'\n'
    done < <(wmctrl -lpx 2>/dev/null)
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

# The window manager updates _NET_CLIENT_LIST as windows come and go; titles are polled.
{
    xprop -root -spy _NET_CLIENT_LIST 2>/dev/null &
    while sleep 2; do echo tick; done
} | while read -r _; do snapshot; done
