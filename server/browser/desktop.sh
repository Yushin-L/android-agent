#!/bin/sh
set -eu
umask 077
export DISPLAY=:1 XDG_RUNTIME_DIR=/tmp/runtime
XAUTHORITY=$(mktemp /tmp/browser.Xauthority.XXXXXX)
export XAUTHORITY
mkdir -p "$XDG_RUNTIME_DIR" /tmp/.X11-unix
# This container owns the private /tmp volume. After an OOM its X server
# is gone, but the emptyDir and display lock survive the container restart.
rm -f /tmp/.X1-lock /tmp/.X11-unix/X1
xauth -f "$XAUTHORITY" add "$DISPLAY" . "$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')"
Xvfb "$DISPLAY" -screen 0 2560x2160x24 -nolisten tcp -auth "$XAUTHORITY" &
display_pid=$!
for i in $(seq 1 80); do xdpyinfo >/dev/null 2>&1 && break; sleep .1; done
xdpyinfo >/dev/null
openbox >/tmp/openbox.log 2>&1 &
/usr/bin/google-chrome-stable --user-data-dir=/profile/chrome --no-first-run --no-default-browser-check \
  --enable-blink-features=MiddleClickAutoscroll --disable-quic --force-webrtc-ip-handling-policy=disable_non_proxied_udp --ozone-platform=x11 \
  --remote-debugging-address=127.0.0.1 --remote-debugging-port=9222 --kiosk about:blank >/tmp/chrome.log 2>&1 &
chrome_pid=$!
node controller.cjs &
controller_pid=$!
stop() {
  kill "$controller_pid" "$chrome_pid" 2>/dev/null || true
  wait "$chrome_pid" 2>/dev/null || true
  kill "$display_pid" 2>/dev/null || true
}
trap 'stop; exit 0' TERM INT
wait "$controller_pid" || true
stop
exit 1
