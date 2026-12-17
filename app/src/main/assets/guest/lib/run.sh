#!/bin/bash
# Every agent command goes through here: it picks up the user's keys and the agent's settings.
[[ -f ~/.config/dither/env ]] && set -a && . ~/.config/dither/env && set +a
exec "$@"
