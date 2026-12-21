# Dither Launcher: flags for Chromium, read by /usr/bin/chromium however Chromium was installed.
# proot has no user namespaces for Chromium's sandbox, so it can't start without --no-sandbox. The
# first-run window is wider than a phone held upright, so it goes too.
case " $CHROMIUM_FLAGS " in
    *" --no-sandbox "*) ;;
    *) export CHROMIUM_FLAGS="$CHROMIUM_FLAGS --no-sandbox --no-first-run" ;;
esac
# The launcher's battery saver asks pages not to animate.
if [ -d /etc/dither/saver ]; then
    export CHROMIUM_FLAGS="$CHROMIUM_FLAGS --force-prefers-reduced-motion"
fi
