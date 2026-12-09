#!/usr/bin/env bash
# Installed root-owned by deployment. Private state stays outside Git.
set -euo pipefail
exec 9>/run/android-agent-ip-tls.lock
flock -n 9 || exit 0
base=/home/opc/android-agent/deploy
/usr/bin/docker run --rm --user "$(id -u opc):$(id -g opc)" \
 -v "$base/connection-tls/config:/etc/letsencrypt" \
 -v "$base/connection-tls/work:/var/lib/letsencrypt" \
 -v "$base/connection-tls/logs:/var/log/letsencrypt" \
 -v "$base/apk-download/public:/var/www" \
 certbot/certbot:v5.4.0@sha256:c23159d30afdd9c97960578aa4654f5901de6cae394958f894074dedd55e599d \
 renew --non-interactive --cert-name android-agent-ip --no-random-sleep-on-renew
/usr/local/bin/k3s kubectl create secret tls connection-ip-tls -n android-agent-download \
 --cert="$base/connection-tls/config/live/android-agent-ip/fullchain.pem" \
 --key="$base/connection-tls/config/live/android-agent-ip/privkey.pem" \
 --dry-run=client -o yaml | /usr/local/bin/k3s kubectl apply -f -
