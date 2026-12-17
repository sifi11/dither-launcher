#!/bin/bash
# Runs a GUI program on the launcher's display, and keeps its output in ~/.cache/dither/gui.log.
mkdir -p ~/.cache/dither
export DISPLAY=:1 NO_AT_BRIDGE=1
[[ -f ~/.config/dither/env ]] && set -a && . ~/.config/dither/env && set +a
echo "[$(date '+%F %T')] $*" >>~/.cache/dither/gui.log
exec "$@" >>~/.cache/dither/gui.log 2>&1
