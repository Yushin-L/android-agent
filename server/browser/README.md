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

## 웹 대화에서 사용

[공유 웹](https://168.107.63.17/shared/)에서 대화를 선택하고 파일 옆 지구본을 누른다. 주소창에 주소나 검색어를 입력하고 페이지 안에서 클릭·한글 입력·드래그한다. 같은 대화의 새 웹 턴이 브라우저 도구를 호출하면 Codex가 조작한다. 사용자가 화면을 클릭하면 해당 턴은 입력을 멈춘다. 다른 브라우저 탭으로 이동하는 동안 화면 전송은 쉬고 돌아오면 이전 탭을 복원한다. 다른 창이 이미 사용 중이면 ‘이 창에서 계속’으로 돌아올 수 있다.

운영 경로는 위의 n.eko 방 시험과 별도로 `live.yaml`이 관리한다. 같은 n.eko Chromium 이미지에서 샌드박스를 켜고 단일 영속 프로필과 대화별 탭을 사용한다. 웹 패널은 활성 탭의 Chromium screencast에서 새로 그린 프레임을 받는다. 변화가 없으면 다음 프레임을 기다리는 동안 입력을 별도로 처리한다. 조작권과 예전 탭에서 지연된 요청을 검사한 뒤 그 탭에만 입력을 전달한다. 전용 릴레이가 공개 HTTPS 목적지로 연결한다. 외부에서 접근하는 주소는 기존 GitHub 소유자 로그인이 적용되는 공유 웹이다.

배포에는 #80의 전용 네임스페이스·기본 차단 정책, 노드의 userns seccomp 프로필, 두 네임스페이스에 같은 값으로 생성한 `browser-control` Secret의 `token` 키가 필요하다. 노드의 기존 ARM64 Playwright 시험 이미지로 `server/browser/Dockerfile`을 빌드한다. 웹은 기존 배포 이미지 위에 `server/browser/Dockerfile.shared`를 프로젝트 루트 컨텍스트로 빌드한다. 두 이미지를 k3s에 가져온 후 `live.yaml`과 공유 웹 Deployment의 브라우저 Secret 마운트를 적용한다.

통합 시험은 기존 공유 서버 소스가 있는 체크아웃에서 다음 명령으로 실행한다. 시험이 임시 DB와 프로필을 생성하고, 두 브라우저 클라이언트와 실제 stdio MCP를 거쳐 화면·탭 복원·권한 회수·한글 입력·드래그·다운로드를 확인한다.

```sh
docker run --rm --network none -e NODE_PATH=/opt/driver/node_modules -v "$PWD/server:/suite:ro" --entrypoint node android-agent-browser-test:1.56.1 /suite/browser/tests/live.cjs
```

실제 창의 백그라운드 탭 전환까지 시험하려면 같은 이미지에서 다음 명령을 실행한다. Xvfb에서 실행한 별도의 Chromium이 탭을 전환하여 실제 문서 가시성 이벤트를 발생시킨다.

```sh
docker run --rm --network none -e PANEL_HEADED=1 -e NODE_PATH=/opt/driver/node_modules -v "$PWD/server:/suite:ro" --entrypoint timeout android-agent-browser-test:1.56.1 70 xvfb-run -a node /suite/browser/tests/live.cjs
```

## 수동 Google 로그인 비교 시험

[시험 패널](https://168.107.63.17/shared/manual-chrome/)은 공유 웹의 GitHub 소유자 세션으로 연다. 기존 패널에서 Google 계정 페이지를 열면 **직접 로그인용 Chrome 열기**로 같은 화면에 진입할 수 있다. **기존 탭으로**를 누르면 원래 대화 브라우저로 돌아간다. 시험 프로필은 단일 사용자용이고 대화별로 나뉘지 않는다.

전용 Pod가 n.eko의 ARM64 Google Chrome 이미지에서 정식 Chrome을 일반 데스크톱 프로세스로 실행한다. 화면과 입력은 TigerVNC와 noVNC를 통해 같은 HTTPS 주소로 전달한다. 기존 공개 HTTPS 릴레이와 전용 프로필 PVC를 사용한다. Codex 브라우저 도구는 기존 대화 브라우저에만 연결된다. 사용자 세션을 확인하는 웹, 뷰어, 데스크톱 배포와 네트워크 정책은 [시험 이슈 #88](https://github.com/Yushin-L/android-agent/issues/88)에서 추적한다.

프로젝트 루트에서 두 이미지를 빌드해 k3s에 가져온 뒤 매니페스트를 적용한다. 같은 릴리스의 공유 웹에 소유자 확인 경로가 있어야 뷰어가 연결된다.

```sh
docker build --target desktop -t android-agent/manual-chrome:trial1 server/browser/manual
docker build --target viewer -t android-agent/manual-viewer:trial1 server/browser/manual
docker save android-agent/manual-chrome:trial1 android-agent/manual-viewer:trial1 | sudo k3s ctr images import -
kubectl apply -f server/browser/manual/kubernetes.yaml
```
