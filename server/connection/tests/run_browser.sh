#!/usr/bin/env bash
# Local Linux integration fixture, not an Internet/NAT or Android device test.
set -euo pipefail
cd "$(dirname "$0")/../../.."
repo_dir="$PWD"
browser_image="${BROWSER_IMAGE:-anxious-hosting-browser-test:latest}"
turn_image="coturn/coturn:4.6.3@sha256:71c3c990283385567f11794ee692e3a47b66fd9b0bb39e42afbe776e331dd888"
for name in aa-connect-peer-a aa-connect-peer-b aa-connect-turn aa-connect-signal; do
  if docker inspect "$name" >/dev/null 2>&1; then
    echo "Existing fixture container: $name. Stop/remove it before this test." >&2; exit 1
  fi
done
if docker network inspect aa-connect-test >/dev/null 2>&1; then
  echo 'Existing aa-connect-test network. Remove it before this test.' >&2; exit 1
fi
mkdir -p deploy app/results
private_dir=$(mktemp -d "$repo_dir/deploy/connection-fixture.XXXXXX")
chmod 700 "$private_dir"
cleanup() {
  docker rm -f aa-connect-peer-a aa-connect-peer-b aa-connect-turn aa-connect-signal >/dev/null 2>&1 || true
  docker network rm aa-connect-test >/dev/null 2>&1 || true
  rm -rf "$private_dir"
}
trap cleanup EXIT
python3 - "$private_dir" <<'PY'
import os,secrets,sys
from pathlib import Path
p=Path(sys.argv[1]); secret=secrets.token_hex(32)
fd=os.open(p/'turn-secret',os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
with os.fdopen(fd,'w') as f: f.write(secret)
# Only this isolated fixture allows private peer addresses. No host ports exposed.
config='''listening-port=3478
fingerprint
use-auth-secret
realm=android-agent-local-test
min-port=54000
max-port=54030
no-cli
no-tls
no-dtls
no-tcp-relay
no-stdout-log
simple-log
log-file=/dev/null
'''
(p/'turnserver.conf').write_text(config+'static-auth-secret='+secret+'\n')
PY
python3 server/connection/turn_credentials.py --secret-file "$private_dir/turn-secret" --host aa-connect-turn --seconds 900 --output "$private_dir/turn-client.json"
docker network create --label android-agent.connection-test=true aa-connect-test >/dev/null
docker run -d --name aa-connect-turn --network aa-connect-test --read-only \
  --tmpfs /tmp:rw,noexec,nosuid,size=8m --cap-drop ALL --cap-add NET_BIND_SERVICE \
  --security-opt no-new-privileges -v "$private_dir/turnserver.conf:/etc/coturn/turnserver.conf:ro" \
  --entrypoint turnserver "$turn_image" -c /etc/coturn/turnserver.conf --pidfile=/tmp/turn.pid >/dev/null
docker run -d --name aa-connect-signal --network aa-connect-test --read-only --cap-drop ALL \
  --security-opt no-new-privileges --user "$(id -u):$(id -g)" -v "$repo_dir/server/connection:/app:ro" \
  -v "$private_dir/turn-secret:/run/turn-secret:ro" -e TURN_SECRET_FILE=/run/turn-secret -e TURN_HOST=aa-connect-turn \
  --entrypoint python3 python:3.13-slim-bookworm /app/signaling.py >/dev/null
for peer in a b; do
  rm -f "app/results/connection-peer-$peer.json"
  docker run -d --name "aa-connect-peer-$peer" --network aa-connect-test \
    --user "$(id -u):$(id -g)" --shm-size=256m -e "PEER=$peer" -v "$repo_dir:/work" \
    --entrypoint node "$browser_image" /work/server/connection/tests/browser_peer.cjs >/dev/null
done
for attempt in $(seq 1 30); do
  if [ -f app/results/connection-peer-a.json ] && [ -f app/results/connection-peer-b.json ]; then break; fi
  sleep 1
done
test -f app/results/connection-peer-a.json
test -f app/results/connection-peer-b.json
if [ "${REMOTE_ONLY:-0}" != 1 ]; then
docker run --rm --network none --user "$(id -u):$(id -g)" -v "$repo_dir:/work:ro" --entrypoint node "$browser_image" /work/server/connection/tests/diagnostics_test.cjs
docker run --rm --network aa-connect-test --user "$(id -u):$(id -g)" \
  -v "$repo_dir:/work" -v "$private_dir:/test-private:ro" \
  -e "TEST_PAGE_URL=${TEST_PAGE_URL:-http://127.0.0.1:8080/}" \
  -e "EVIDENCE_NAME=${EVIDENCE_NAME:-connection-browser-results.json}" \
  --entrypoint node "$browser_image" /work/server/connection/tests/browser_probe.cjs
fi

docker run --rm --network aa-connect-test --user "$(id -u):$(id -g)" -v "$repo_dir:/work" --entrypoint node "$browser_image" /work/server/connection/tests/remote_browser.cjs

docker run --rm --network aa-connect-test --user "$(id -u):$(id -g)" -v "$repo_dir:/work" --entrypoint node "$browser_image" /work/server/connection/tests/paired_browser.cjs
