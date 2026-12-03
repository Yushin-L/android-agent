#!/bin/sh
set -eu
umask 077
export XDG_RUNTIME_DIR=/tmp/runtime XAUTHORITY=/tmp/manual.Xauthority
mkdir -p "$XDG_RUNTIME_DIR" /tmp/.X11-unix
touch "$XAUTHORITY"
xauth -f "$XAUTHORITY" add "$DISPLAY" . "$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')"
# RFB is accepted only from the owner gateway by NetworkPolicy. X11 is local.
Xtigervnc "$DISPLAY" -geometry 1280x800 -depth 24 -auth "$XAUTHORITY" -nolisten tcp \
  -localhost no -rfbport 5901 -SecurityTypes None -NeverShared -DisconnectClients=1 \
  -AcceptCutText=0 -SendCutText=0 -desktop 'Chrome' &
xpid=$!
trap 'kill "$xpid" 2>/dev/null || true' EXIT
for i in $(seq 1 80); do xdpyinfo >/dev/null 2>&1 && break; sleep .1; done
xdpyinfo >/dev/null
openbox >/tmp/openbox.log 2>&1 &
exec /usr/bin/google-chrome-stable --user-data-dir=/profile/chrome --no-first-run \
  --no-default-browser-check --disable-quic --force-webrtc-ip-handling-policy=disable_non_proxied_udp \
  --ozone-platform=x11 --start-maximized https://accounts.google.com/
