# 웹 공유 브라우저 실행 환경

ARM64 k3s에서 n.eko와 데스크톱 Chromium을 실행한다. 이 구성은 전용 시험 프로필과 로컬 웹 페이지로 화면 전송, 입력, 프로필 복원을 점검하는 첫 단계다. 제품 웹 패널과 대화별 조작권은 [M10](https://github.com/Yushin-L/android-agent/milestone/11)에서 추적한다.

## 실행

클러스터에 기본 StorageClass와 NetworkPolicy를 집행하는 CNI가 필요하다. 이 매니페스트의 기본 차단 정책은 전용 네임스페이스 전체에 적용된다. 서비스 계정 토큰을 마운트하지 않으며 브라우저 프로필만 전용 PVC에 저장한다.

```sh
kubectl create namespace android-agent-browser
# 새 설치에서 한 번 실행한다. 두 비밀번호를 독립적으로 생성한다.
python3 -c 'import json,secrets; print(json.dumps({"apiVersion":"v1","kind":"Secret","metadata":{"name":"neko-members"},"stringData":{k:secrets.token_urlsafe(32) for k in ("user","admin")}}))' |
  kubectl -n android-agent-browser create -f -
kubectl apply -f server/browser/kubernetes.yaml
kubectl -n android-agent-browser rollout status deployment/shared-browser
```

UDP 미디어와 뷰어는 Pod 안에서 검증한다. 브라우저의 네트워크 정책은 외부 사이트 접근을 차단한다. 고정한 n.eko 이미지의 기본 Chromium 실행 인자에는 `--no-sandbox`가 있다. 외부 사이트를 여는 단계에서 렌더러 격리와 네트워크 경계를 검증한다. [실행 환경 #80](https://github.com/Yushin-L/android-agent/issues/80) · [웹 소유자 전용 접속 #82](https://github.com/Yushin-L/android-agent/issues/82).

## 화면·입력·프로필 시험

`smoke.sh`는 이 시험용 Deployment를 재시작한다. 서버 Chromium으로 Pod 로컬 시험 페이지를 열고 일회성 Playwright 뷰어로 n.eko에 접속한다. 익명 캡처 거부, 1280×720 프레임 디코딩, 뷰어에서 보낸 클릭과 키 입력에 따른 서버 창 제목 변경을 확인한다. Pod 교체 후 같은 페이지가 새 난수가 들어 있는 쿠키와 localStorage를 모두 복구해야 성공한다. 시험 뷰어와 페이지 서버는 Pod 안에서만 실행된다.

기존 웹 회귀 시험 이미지 `android-agent-browser-test:1.56.1`에는 ARM64 Chromium과 `/opt/driver/node_modules/playwright`가 들어 있다. k3s 노드에 이 이미지를 가져온 후 실행한다. 같은 구성을 갖춘 레지스트리 이미지가 있으면 `VIEWER_IMAGE`로 지정할 수 있다. `KUBECTL`은 기본값이 `kubectl`이며 실행 파일 경로를 받는다.

```sh
# 로컬에 시험 이미지가 없을 때
docker build --platform linux/arm64 -f server/browser/Dockerfile.smoke -t android-agent-browser-test:1.56.1 server/browser
docker save android-agent-browser-test:1.56.1 | sudo /usr/local/bin/k3s ctr images import -
server/browser/smoke.sh
```
