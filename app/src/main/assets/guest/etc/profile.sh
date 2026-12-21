# Dither Launcher: the shell inside the launcher's Ubuntu.
[[ -f ~/.config/dither/env ]] && set -a && . ~/.config/dither/env && set +a
# The launcher's battery saver: GTK apps read their settings from here too, which turn animations off.
[[ -d /etc/dither/saver ]] && export XDG_CONFIG_DIRS=/etc/dither/saver:${XDG_CONFIG_DIRS:-/etc/xdg}
export DISPLAY=${DISPLAY:-:1}
case ":$PATH:" in *":/snap/bin:"*) ;; *) export PATH="$PATH:/snap/bin" ;; esac
case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *) export PATH="$HOME/.local/bin:$PATH" ;; esac
if [[ $- == *i* && -z ${DITHER_QUIET:-} && -z ${DITHER_GREETED:-} ]]; then
    export DITHER_GREETED=1
    printf '\e[2mUbuntu on Dither Launcher · `dither help` for the launcher · `dither agents` to install agents\e[0m\n'
fi
