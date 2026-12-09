"""Provision the production OAuth secret from a terminal, then deploy the staged k3s image."""
import base64
import getpass
import json
import subprocess
import sys
from pathlib import Path

KUBE = ["sudo", "/usr/local/bin/k3s", "kubectl", "-n", "android-agent-download"]
NAME = "shared-github-login"
IMAGE = "docker.io/android-agent/shared:0.32.0-models.1"


def main():
    images = subprocess.check_output(["sudo", "/usr/local/bin/k3s", "ctr", "images", "ls", "-q"],text=True)
    if IMAGE not in images.splitlines():
        sys.exit("GitHub 로그인 이미지가 운영 노드에 없습니다.")
    existing = subprocess.check_output(KUBE+["get", "secret", NAME, "--ignore-not-found", "-o", "name"],text=True)
    if not existing.strip():
        if not sys.stdin.isatty():
            sys.exit("서버 터미널에서 실행하세요.")
        client_id = input("GitHub OAuth Client ID: ").strip()
        secret = getpass.getpass("GitHub OAuth Client Secret: ").strip()
        if not client_id or not secret:
            sys.exit("Client ID와 Secret이 필요합니다.")
        fields = {"client-id":client_id, "client-secret":secret, "owner-id":"98385516"}
        resource = {"apiVersion":"v1", "kind":"Secret", "metadata":{"name":NAME}, "type":"Opaque",
                    "data":{key:base64.b64encode(value.encode()).decode() for key,value in fields.items()}}
        subprocess.run(KUBE+["create", "-f", "-"], input=json.dumps(resource), text=True, check=True,
                       stderr=subprocess.DEVNULL)
    active = subprocess.check_output(KUBE+["exec", "deploy/shared-codex", "--", "python3", "-c",
        """import sqlite3
db=sqlite3.connect("file:/state/data/shared.sqlite?mode=ro",uri=True)
print(db.execute("SELECT count(*) FROM turns WHERE state IN ('queued','running','approval','phone_request','notified')").fetchone()[0])"""],text=True)
    if int(active.strip()):
        sys.exit("진행 중인 턴이 끝난 뒤 다시 실행하세요.")
    subprocess.run(KUBE+["apply", "-f", str(Path(__file__).with_name("kubernetes.yaml"))], check=True)
    subprocess.run(KUBE+["rollout", "status", "deployment/shared-codex", "--timeout=90s"], check=True)


if __name__ == "__main__":
    main()
