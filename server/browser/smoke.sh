#!/usr/bin/env bash
# Run only against the isolated test profile. This restarts its deployment.
set -euo pipefail
cd "$(dirname "$0")"
k=("${KUBECTL:-kubectl}" -n android-agent-browser)
deployment=deployment/shared-browser
marker=$(python3 -c 'import secrets; print(secrets.token_hex(8))')
fixture_port=$(python3 -c 'import secrets; print(18000 + secrets.randbelow(10000))')
pids=()
finish() {
  for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
}
trap finish EXIT
open_fixture() {
  "${k[@]}" exec -i "$deployment" -c browser -- sh -c '
    dir=$(mktemp -d)
    trap '\''rm -f "$dir/index.html"; rmdir "$dir"'\'' EXIT
    cat > "$dir/index.html"
    timeout 120 python3 -m http.server "$1" --bind 127.0.0.1 --directory "$dir"
  ' sh "$fixture_port" < smoke.html >/dev/null 2>&1 &
  pids+=("$!")
  "${k[@]}" exec "$deployment" -c browser -- sh -ec '
    url="http://127.0.0.1:$1/?$2"
    for i in $(seq 1 30); do curl -sf "$url" >/dev/null && break; sleep 1; done
    curl -sf "$url" >/dev/null
    window=$(timeout 30 xdotool search --sync --onlyvisible --class chromium | head -1)
    for i in $(seq 1 20); do
      xprop -root _NET_SUPPORTING_WM_CHECK | grep -q "window id" && break
      sleep .5
    done
    timeout 10 xdotool windowactivate --sync "$window"
    xdotool key ctrl+l
    xdotool type "$url"
    xdotool key Return
  ' sh "$fixture_port" "$marker"
}
check_title() {
  "${k[@]}" exec "$deployment" -c browser -- sh -ec '
    for i in $(seq 1 20); do
      case "$(xdotool getactivewindow getwindowname)" in "$1 - Chromium") exit 0;; esac
      sleep .5
    done
    echo "Remote Chromium title did not match the fixture" >&2
    exit 1
  ' sh "$1"
}
"${k[@]}" rollout status "$deployment" --timeout=180s
open_fixture
check_title browser-smoke-ready
pod=$("${k[@]}" get pods -l app=shared-browser -o jsonpath='{.items[0].metadata.name}')
viewer="viewer-$marker"
"${k[@]}" debug "pod/$pod" --container="$viewer" --profile=general --attach=false \
  --image="${VIEWER_IMAGE:-docker.io/library/android-agent-browser-test:1.56.1}" -- sleep 120
for i in {1..40}; do
  if "${k[@]}" exec "$pod" -c "$viewer" -- true 2>/dev/null; then break; fi
  sleep 1
done
"${k[@]}" exec -i "$pod" -c "$viewer" -- sh -c 'cat > /tmp/viewer.cjs' < viewer-smoke.cjs
"${k[@]}" exec "$pod" -c browser -- printenv NEKO_MEMBER_MULTIUSER_USER_PASSWORD |
  "${k[@]}" exec -i "$pod" -c "$viewer" -- env NODE_PATH=/opt/driver/node_modules node /tmp/viewer.cjs "$marker"
check_title "browser-smoke-$marker"
echo 'Remote Chromium received the click and keystrokes.'
"${k[@]}" rollout restart "$deployment"
"${k[@]}" rollout status "$deployment" --timeout=180s
open_fixture
check_title "browser-smoke-$marker"
echo 'A replacement pod recovered the test cookie and localStorage from the Chromium profile.'
