# 웹 공유 브라우저 실행 환경

ARM64 k3s에서 n.eko와 데스크톱 Chromium을 실행한다. 이 구성은 전용 시험 프로필과 로컬 웹 페이지로 화면 전송, 입력, 프로필 복원을 점검하는 첫 단계다. 제품 웹 패널과 대화별 조작권은 [M10](https://github.com/Yushin-L/android-agent/milestone/11)에서 추적한다.

## 작업 공간과 파일 주고받기

[M19](https://github.com/Yushin-L/android-agent/milestone/20)에서 공유 Chrome과 공유 서버를 함께 업데이트한다. 일반 파일 패널의 PC 업로드와 원격 Chrome의 다운로드는 별개다.

- 사이트에서 다운로드를 시작하면 브라우저 도구 모음의 아래쪽 화살표를 누른다. 탭별 목록에서 받는 중·실패·완료를 구분하고 완료된 파일을 눌러 작업 공간에 저장한다. 저장 경로는 `브라우저 다운로드/<내용 해시 앞 16자>/<파일명>`이다. 같은 내용은 재사용하고 작업 사본이 바뀌었으면 덮어쓰지 않는다.
- 탭별 임시 목록은 최대 32건이다. 한도를 넘으면 가장 오래된 완료·실패 항목부터 지우고 32건 모두 진행 중이면 추가 다운로드를 취소한다. 탭을 닫거나 브라우저 서비스를 재시작하기 전에 필요한 파일을 저장한다. 8 MiB 제한을 제거했으며 Chrome 임시 볼륨과 서버의 실제 여유 공간이 필요하다.
- 외부 HTTPS 사이트의 파일 입력란을 준비한 다음 같은 대화의 파일 패널에서 파일 메뉴 → **브라우저에 파일 첨부**를 누른다. 주소·파일 경로·버전·크기·입력란 번호를 검토한다. **확인 후 첨부**를 누르면 사이트에서 즉시 파일을 읽거나 전송할 수 있다. 사이트의 제출 결과는 별도로 확인한다.
- 확인 요청은 5분간 유효하다. 페이지를 이동하거나 입력란이 교체되면 다시 요청한다. 최상위 문서의 일반 파일 입력란을 지원한다. 폴더·iframe·Google 계정 로그인 페이지·내부 미리보기 페이지는 제외한다. 예약 실행에서는 첨부 요청과 작업 공간 문서 열기를 사용할 수 없다.

### FreeHand 브라우저 도구

`browser`의 `op` 값으로 아래 작업을 요청한다. 브라우저는 파일 내용을 모델에 반환하지 않는다.

| 작업 | 인자와 결과 |
|---|---|
| `downloads` | 활성 탭의 `id`, `name`, `state`와 완료 시 `size`를 반환한다 |
| `download` | `downloadId`로 ready 항목을 저장하고 `path`와 `fileId`를 받는다. 한 건일 때만 ID 생략 가능 |
| `openFile` | 작업 공간의 상대 `path` 또는 파일 버전 `id`로 문서 탭을 연다 |
| `upload` | `path` 또는 `id`, `expectedOrigin`과 선택 인자 `field`(1부터 시작)로 첨부 검토를 요청한다. 결과 `awaiting_owner_confirmation`은 확인 대기 상태다 |

전송 검증은 저장소 루트에서 아래 명령으로 실행한다. 외부 사이트와 실제 사용자 데이터는 사용하지 않는다.

```sh
docker run --rm --network none -e NODE_PATH=/opt/driver/node_modules -v "$PWD/server:/suite:ro" --entrypoint node android-agent-browser-test:1.56.1 /suite/browser/tests/transfers.cjs
```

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

[공유 웹](https://168.107.63.17/shared/)에서 대화를 선택하고 파일 옆 지구본을 누른다. 주소창에 주소나 검색어를 입력하고 페이지 안에서 클릭·한글 입력·드래그한다. FreeHand가 브라우저 도구를 호출하면 해당 대화의 탭을 조작한다. 사용자가 페이지를 클릭하거나 입력하면 그 대화에서 실행 중인 에이전트의 브라우저 조작만 중단한다. 다른 브라우저 탭으로 이동하는 동안 화면 전송은 쉬고 돌아오면 이전 탭을 복원한다. 다른 창이 이미 사용 중이면 ‘이 창에서 계속’으로 돌아올 수 있다.

운영 경로는 위의 n.eko 방 시험과 별도로 `live.yaml`이 관리한다. n.eko 정식 Google Chrome 기반 이미지에서 샌드박스를 켜고 단일 영속 프로필과 대화별 탭을 사용한다. 웹 패널은 활성 탭의 Chromium screencast에서 새로 그린 프레임을 받는다. 변화가 없으면 다음 프레임을 기다리는 동안 입력을 별도로 처리한다. 조작권과 예전 탭에서 지연된 요청을 검사한 뒤 그 탭에만 입력을 전달한다. 전용 릴레이가 공개 HTTPS 목적지로 연결한다. 외부에서 접근하는 주소는 기존 GitHub 소유자 로그인이 적용되는 공유 웹이다.

패널을 닫거나 다른 대화·작업 공간으로 이동해도 진행 중인 브라우저 작업은 계속된다. 여러 대화의 에이전트가 각자 페이지를 읽고 입력할 수 있다. 로그인 쿠키와 프로필은 공유하므로 한 대화에서 로그아웃하면 다른 대화에도 영향을 줄 수 있다. 사용자에게 표시하는 화면과 실제 마우스 입력은 한 번에 한 연결만 사용한다.

일반 웹 대화에서 에이전트 실행이 시작되면 그 대화의 모든 탭을 자동 정리 대상에서 제외한다. 첫 브라우저 호출 전이나 모델 응답과 다른 도구의 결과를 기다리는 동안에도 보호한다. 사용자가 조작권을 가져가면 에이전트 입력은 중단되지만 탭 보호는 실행이 끝날 때까지 유지한다. 브라우저를 사용하지 않는 실행 때문에 새 탭을 열거나 화면을 전환하지 않는다. 예약 작업과 휴대폰 자체 실행에는 적용하지 않는다.

실행이 끝나면 해당 대화의 조작권을 해제하고 유휴 시간을 새로 센다. 공유 서버는 30초마다 실행 상태를 대조해 누락된 시작·종료 통지를 보완한다. 패널을 떠나고 작업도 끝난 뒤 5분이 지나면 이전 대화의 탭을 메모리에서 해제한다. 현재 대화의 배경 탭은 미사용 15분이 기준이다. Chrome 컨테이너 메모리 사용량이 한도의 75% 이상이면 5초마다 오래된 탭부터 하나씩 추가로 정리한다. 이때도 실행 중인 대화의 모든 탭과 현재 화면, HTTP 업로드나 Chrome 다운로드가 진행 중인 탭은 보호한다. Chrome 자체의 충돌이나 운영체제의 메모리 부족에 따른 강제 종료까지 막을 수는 없다.

탭을 다시 선택하면 같은 프로필에서 마지막 주소를 연다. 탭 목록과 선택 상태는 유지되지만 작성 중이던 내용과 페이지 내 상태는 사라질 수 있다. 화면을 보고 있는 중 탭이 충돌하면 다음 화면 요청에서 복구한다. 1분 안에 다시 충돌하면 자동 재시도를 멈춘다. [탭 복원 및 검증 #71](https://github.com/Yushin-L/android-agent/issues/71)

배포에는 #80의 전용 네임스페이스·기본 차단 정책, 노드의 userns seccomp 프로필, 두 네임스페이스에 같은 값으로 생성한 `browser-control` Secret의 `token` 키가 필요하다. 노드의 기존 ARM64 Playwright 시험 이미지로 `server/browser/Dockerfile`을 빌드한다. 웹 서버는 `server/shared`에서 `Dockerfile`을 빌드해 브라우저 조작권 정리 코드도 포함한다. 두 이미지를 k3s에 가져온 후 `live.yaml`과 공유 웹 Deployment의 브라우저 Secret 마운트를 적용한다.

통합 시험은 기존 공유 서버 소스가 있는 체크아웃에서 다음 명령으로 실행한다. 시험이 임시 DB와 프로필을 생성하고, 두 브라우저 클라이언트와 실제 stdio MCP를 거쳐 화면·탭 복원·권한 회수·한글 입력·드래그·다운로드를 확인한다.

```sh
docker run --rm --network none -e NODE_PATH=/opt/driver/node_modules -v "$PWD/server:/suite:ro" --entrypoint node android-agent-browser-test:1.56.1 /suite/browser/tests/lifecycle.cjs
docker run --rm --network none -e NODE_PATH=/opt/driver/node_modules -v "$PWD/server:/suite:ro" --entrypoint node android-agent-browser-test:1.56.1 /suite/browser/tests/concurrent.cjs
docker run --rm --network none -e NODE_PATH=/opt/driver/node_modules -v "$PWD/server:/suite:ro" --entrypoint node android-agent-browser-test:1.56.1 /suite/browser/tests/live.cjs
```

웹 턴의 `shared_browser` MCP에서 `browser(op="read_page")`는 활성 페이지의 접근성 역할·이름·상태를 텍스트로 반환한다. `find`는 텍스트 또는 역할로 요소를 찾아 클릭할 수 있는 참조를 반환한다. `batch`는 한 호출에 최대 8개 동작을 순서대로 실행한다. 예를 들어 아래 묶음은 ‘검색’ 입력란이 하나일 때만 클릭하고 결과가 나타날 때까지 최대 3초간 기다린다.

```json
{"op":"batch","actions":[
  {"op":"find","query":"검색","role":"textbox"},
  {"op":"click","ref":"$match"},
  {"op":"text","text":"테스트"},
  {"op":"key","key":"Enter"},
  {"op":"find","query":"검색 결과","wait_ms":3000}
]}
```

요소가 교체되면 다시 찾아야 한다. 묶음 도중 오류나 사용자 조작권 인계가 발생하면 완료한 단계와 실패 위치를 반환한다. 재시도할 때는 앞에서 성공한 입력을 확인한다.

실제 창의 백그라운드 탭 전환까지 시험하려면 같은 이미지에서 다음 명령을 실행한다. Xvfb에서 실행한 별도의 Chromium이 탭을 전환하여 실제 문서 가시성 이벤트를 발생시킨다.

```sh
docker run --rm --network none -e PANEL_HEADED=1 -e NODE_PATH=/opt/driver/node_modules -v "$PWD/server:/suite:ro" --entrypoint timeout android-agent-browser-test:1.56.1 70 xvfb-run -a node /suite/browser/tests/live.cjs
```

## 우측 패널의 데스크톱 Chrome

웹 대화에서 지구본을 누르면 해당 대화의 실제 Google Chrome 탭을 연다. 사용자는 같은 패널에서 로그인하며, 기본 프로필은 수동 시험에 사용한 `manual-chrome` PVC의 `/profile/chrome`이다. `web-profile` PVC에는 기존 대화별 탭 매핑을 유지한다. 소유자가 대화에서 브라우저 작업을 요청하면 그 턴은 현재 대화의 모든 탭을 나열하고 선택할 수 있다. 팝업은 연 탭의 대화에 귀속된다. 이전 시험 주소는 일반 공유 웹의 브라우저 패널로 이동한다.

Chrome은 X11 데스크톱에서 직접 실행한다. 서버 컨트롤러가 같은 Pod의 루프백에서 Chrome에 연결한다. 우측 패널은 선택한 탭의 화면을 표시하며 사용자의 클릭과 키 입력은 해당 탭에 전달된다. 한글 조합과 붙여넣기는 텍스트 편집 한 번으로 전달한다. 별도 데스크톱 뷰어는 필요하지 않다. 네임스페이스, 인증 토큰 및 빌드 전제 조건은 위와 같다.

기존 수동 시험 배포에서 옮길 때는 시험 Chrome과 뷰어를 먼저 0개로 축소하고 Chrome Pod 종료를 기다린다. 같은 프로필 디렉터리를 동시에 열면 안 된다. 운영용 이미지를 빌드하고 가져온 후 `live.yaml`과 이전 주소용 `manual/kubernetes.yaml`, 공유 웹 Deployment를 적용한다. [기본 패널 연결 #89](https://github.com/Yushin-L/android-agent/issues/89)
