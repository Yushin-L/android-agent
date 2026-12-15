# 웹·폰 공유 대화

웹과 Android에서 같은 GUI 쓰레드와 대화를 연다. 웹 입력은 Ubuntu의 FreeHand가, 폰 입력은 Android 앱 내부의 FreeHand가 처리한다. 호스트별 세션은 각 기기에 있고, 쓰레드에 저장한 파일 버전은 서버가 보관한다. [M7](https://github.com/Yushin-L/android-agent/milestone/8)

## 예약 작업 서버 API

[M15 예약 작업](https://github.com/Yushin-L/android-agent/milestone/16)은 웹과 앱의 사이드바에서 관리한다. 공간별 메뉴로 열면 해당 공간의 예약만 보인다. 새 예약에서 **IT 뉴스 예시 채우기**를 누르면 공개 사이트 두 곳을 조사하는 지시가 입력된다. 출처와 시각을 검토하고 **예약 등록**을 눌러야 저장된다. 채팅으로 요청한 예약도 제안 카드를 열어 확인해야 적용된다. 실행할 때마다 새로운 세션을 만들며, 실행 결과에서 **이어서 대화하기**를 선택하면 해당 회차의 내용과 파일 버전이 있는 일반 대화가 생긴다.

등록과 변경은 로그인한 소유자가 같은 출처의 `POST /shared/api`로 요청하거나 연결된 Android 앱(0.43.8 이상)의 네이티브 설정 연결을 통해 요청한다. 폰의 WebView 쿠키로는 예약 정의를 변경할 수 없다.

| 작업 | 요청 필드 |
|---|---|
| `schedule_preview` | 등록 필드로 다음 시각을 계산한다. 저장하지 않는다 |
| `schedule_create` | 새 UUID `id`, 작업 공간 UUID `space`, `name`, `prompt`, `zone`(기본 Asia/Seoul), `clock`(HH:MM), `repeat`, 필요 시 `day` |
| `schedule_list` | 선택 필터 `space` |
| `schedule_edit` | `id`, 최신 `rev`, 등록 시와 동일한 전체 설정. 작업 공간은 고정 |
| `schedule_pause`, `schedule_resume`, `schedule_delete` | `id`, 최신 `rev` |
| `schedule_run` | `id`, 최신 `rev`, 수동 실행 요청 UUID `request`. 같은 실행을 재조회할 때는 같은 UUID를 사용 |
| `schedule_history` | `id`, 이전 30건을 조회하려면 마지막 `seq`를 `before`로 전달. |
| `schedule_result`, `schedule_continue` | 예약 `id`, 회차 `turn`. 새 대화로 이어갈 때는 재전송을 구분하는 UUID `request`도 전달 |
| `schedule_seen`, `schedule_delivered` | 읽은 회차 `turn` 또는 Android가 알림을 게시한 회차 목록 `turns` |

`repeat`는 `daily`, `weekdays`, `weekly`(월요일 "1"부터 일요일 "7"까지), `once`(YYYY-MM-DD)를 지원한다. 요일과 날짜는 `day`에 넣는다. 현지 시각이 사라지는 날은 건너뛰고 중복 시각에는 처음 한 번만 실행한다. 응답의 `next_at`, `due`, `created`는 Unix 초 단위다.

서버가 다시 시작되면 밀린 회차 중 가장 최근 예약만 접수한다. 이미 접수된 회차는 일시 정지해도 유지된다. 결과 미상인 회차는 사용자가 확인하기 전까지 다음 실행을 막는다. 진행 중인 회차는 실행 결과에서 중지할 수 있다.

- 무인 실행은 서버의 Ubuntu FreeHand 모델 계정과 해당 공간의 모델 설정을 사용한다. 최대 2개를 동시에 실행한다. 회차당 실행 시간은 10분, 모델 호출은 16회로 제한한다. 금액 기준의 과금 상한은 아니다.
- 공개 페이지는 호스팅된 웹 검색으로 조사한다. 셸 네트워크, 등록한 인증정보 주입, 폰·브라우저 제어, 위임과 외부 게시 도구는 제공하지 않는다. 셸은 공간의 일반 파일과 첨부 사본을 읽고, 작업 공간 안에서는 `shared-results/<회차 UUID>/`에만 쓴다. 최상위 숨김 경로는 `.shared-inputs` 외에 노출하지 않는다. 모델에 전달하면 안 되는 자료는 같은 작업 공간에 두지 않는다.
- `notify`는 모든 결과(`all`, 기본값), 실패·결과 미상(`attention`), 여기에 모델이 근거와 함께 `[중요]`로 표시한 결과를 포함하는 `important`, 끄기(`off`) 중 선택한다. 정책과 관계없이 이력은 남는다. 웹과 앱의 읽음 상태를 공유한다. Android 시스템 알림은 연결 서비스가 서버 수신함을 조회할 때 게시한다. 서비스가 멈추면 재연결까지 지연되며 FCM은 사용하지 않는다.
- 로컬 검증은 임시 DB, Responses 대역과 실제 FreeHand·bubblewrap을 사용한다. `test_schedules.py`, `test_freehand.py`, `browser_schedule_test.cjs`에서 일정, 오류 처리, 보고서 보관과 화면을 확인한다. 실시간 뉴스의 품질과 절전 중 알림 도착은 별도로 확인해야 한다.

## 웹 터미널과 작업공간 도구

소유자 웹 대화의 오른쪽 위에서 터미널을 열면 현재 쓰레드의 Ubuntu 작업 공간에서 Bash를 사용할 수 있다. 브라우저나 파일 패널로 전환하면 세션이 유지된다. 터미널을 닫거나 대화를 바꾸면 셸이 종료된다. `.local/bin` 도구와 `.config/gh` 로그인은 같은 작업 공간에서만 공유한다.

FreeHand 셸과 터미널은 bubblewrap으로 실행한다. 사용자 네임스페이스가 필요하다. 기본 셸에는 외부 통신이 없으며 `SHARED_PERMISSION_PROFILE=shared`이면 HTTPS 프록시를 통해 공개 IPv4 주소의 TCP 443에 연결할 수 있다. 터미널도 이 설정이 필요하다.

## 서버 시작

운영 웹은 소유자 GitHub 로그인을 사용한다. 새 설치 시에는 전용 OAuth 앱과 운영 노드에 준비된 이미지를 아래 명령으로 연결한다. [작업 및 배포 상태 #68](https://github.com/Yushin-L/android-agent/issues/68)

1. GitHub Settings → Developer settings → OAuth Apps에서 이 서비스 전용 앱을 등록한다. Homepage URL은 `https://168.107.63.17/shared/`, Authorization callback URL은 `https://168.107.63.17/shared/auth/github/callback`이다.
2. Ubuntu 운영 노드에서 아래 명령을 실행한다. Client ID와 Client Secret을 터미널에 입력하면 Kubernetes Secret을 생성하고 준비된 이미지를 배포한다. 재실행 시 기존 Secret을 사용한다.

```sh
python3 /home/opc/android-agent/server/shared/enable-github-login.py
```

전환한 웹에서 **GitHub로 로그인**을 누른다. 허용 계정은 Yushin-L의 숫자 ID 98385516이다. 서버는 브라우저에 8시간 세션을 발급한다. 전환 시 이전 웹 키와 초대 링크는 만료된다. **설정 → 웹 로그아웃**은 해당 브라우저 세션을 종료한다. 연결된 폰은 계속 사용할 수 있다. **설정 → 휴대폰 연결**에서 해제하거나 5분간 유효한 6자리 코드로 폰을 교체할 수 있다.

### 휴대폰에서 웹용 ChatGPT 계정 연결

Android 0.43.1-freehand(94)와 이 기능을 지원하는 서버가 필요하다. 소유자가 직접 관리하는 Ubuntu 서버에서만 사용한다.

1. 앱에서 ChatGPT에 로그인하고 공유 웹의 **설정 → 휴대폰 연결**에서 해당 앱을 페어링한다.
2. 웹에서 **설정 → 에이전트 계정 → 휴대폰으로 로그인**을 누른다.
3. 앱에서 **설정 → 에이전트 계정 → 계정 관리 → 웹 계정 연결**을 연다. 기기 설정 화면에서는 **계정 → 웹 계정 연결**을 사용한다.
4. 직접 요청한 서버 주소와 두 화면의 확인 번호가 일치할 때만 **브라우저에서 승인**을 누른다. 10분 안에 휴대폰 브라우저에서 동일한 계정으로 승인하고 웹에 **연결됨**이 표시되는지 확인한다. 번호는 비교만 하면 된다. 계정이 다르거나 시간이 만료되면 웹에서 취소하고 다시 요청한다.

[같은 사용자와 워크스페이스의 여러 호스트](https://developers.openai.com/siwc/token-sharing-open-source)가 발급된 클라이언트 ID를 공유한다. Ubuntu는 자신의 호스트 ID와 PKCE로 새 인증을 시작한다. 앱은 휴대폰 브라우저의 일회용 응답만 전달하며 앱의 액세스·갱신 토큰은 기기에 남는다. Ubuntu에서 서명·계정·등록·사용 권한을 검증한 뒤 별도 세션을 저장한다.

연결 후 휴대폰이 꺼져 있어도 서버가 ChatGPT 요금제로 요청할 수 있다. 웹 브라우저 로그아웃, 앱 자체 로그아웃이나 페어링 해제 후에도 이미 승인한 서버 세션은 유지된다. 서버 사용을 중단하려면 웹에서 **계정 연결 해제**를 누르거나 페어링을 해제하기 전에 같은 앱에서 **웹 계정 연결 → 웹 연결 해제**를 누른다. ChatGPT 설정에서 앱 전체의 권한을 해제하면 양쪽 모두 영향을 받을 수 있다.

### PC에서 웹용 ChatGPT 계정 연결

웹 소유자 로그인과 Ubuntu의 ChatGPT 연결은 별개다. Android 앱이나 휴대폰 연결은 필요 없다.

1. PC의 기본 브라우저로 공유 웹에 로그인한다. **설정 → 에이전트 계정 → PC 로그인 도우미 다운로드**를 누른다.
2. 파일을 받은 폴더의 터미널에서 Windows는 `py -I freehand_login.py`, macOS와 Linux는 `python3 -I freehand_login.py`를 실행한다. Python 3 표준 라이브러리만 사용한다.
3. 직접 실행한 도우미가 연 탭에서 서버 주소를 확인하고 **ChatGPT에서 승인**을 누른다. 기본 브라우저가 다르면 도우미에 표시된 시작 주소를 이 PC에서 공유 웹에 로그인한 브라우저로 연다. 승인 중에는 터미널을 열어 둔다.
4. 10분 안에 같은 탭에서 승인을 마친다. 연결 결과는 브라우저에 표시되고 PC 도우미는 응답을 받은 후 종료된다. 시간 초과 또는 잘못된 브라우저에서 시작한 경우 웹의 **연결 취소**를 누르고 도우미를 다시 실행한다. 콜백 주소를 복사하거나 채팅에 올리지 않는다.

[OpenAI 오픈소스 로그인](https://developers.openai.com/siwc/token-sharing-open-source/sign-in)은 브라우저가 실행 중인 PC의 루프백 주소로 돌아온다. 도우미는 이 PC의 임시 포트 한 개를 사용한다. 웹 탭에서 승인 응답을 원래의 로그인 세션으로 전달하며 Ubuntu에서 코드 교환, ID 토큰 서명·발급자·대상·만료·nonce 검증, 토큰 저장과 갱신을 처리한다. 계정 토큰은 도우미에 저장되지 않는다.

### 포트 전달을 사용하는 경우

도우미 대신 **SSH 포트 전달로 연결**을 선택했다면 브라우저가 실행되는 PC의 루프백 포트를 컨테이너의 같은 포트로 전달하고 **ChatGPT에서 승인**을 누른다. 예를 들어 클러스터 접근 권한이 있는 컴퓨터에서 화면에 표시된 포트가 1455라면 `kubectl -n android-agent-download port-forward --address 127.0.0.1 deployment/shared-codex 1455:1455`를 사용한다. 연결을 확인한 후 전달을 종료한다. Android에서는 기기에서 따로 승인한다.

운영 주소는 https://168.107.63.17/shared/ 이다. k3s의 `android-agent-download/shared-codex` Deployment가 Ubuntu 컨테이너 한 개를 관리한다. Traefik은 Kubernetes Service를 거쳐 Pod의 HTTP 서버로 요청을 보낸다. 이 브랜치의 서버는 각 웹 턴을 FreeHand 프로세스에 전달한다.

[후보 이미지 빌드와 이전 버전 복귀](freehand_host/README.md)를 따른다. 웹 파일만 갱신할 때는 저장소 루트에서 `docker build -f server/browser/Dockerfile.shared --build-arg SHARED_IMAGE="$tag" -t "$tag-web" .`로 같은 후보 이미지를 지정한다. 배포 매니페스트의 기존 이미지 참조는 자동으로 바뀌지 않는다.

운영 노드에는 컨테이너 이미지, kubelet의 `profiles/anxious-runner-userns-v1.json` seccomp 프로필, UID/GID 987의 전용 상태 디렉터리가 필요하다. `/var/lib/android-agent-shared/{home,data}`에 SELinux `container_file_t:s0:c717,c963` 라벨을 적용한다. 단일 노드에 고정한 Deployment는 Pod 교체 후에도 같은 로그인·DB·작업 파일을 사용한다. 

- Android Agent에서 **설정 → 서버 연결 → 휴대폰 연결**을 열어 HTTPS 원점(경로 제외)과 6자리 코드를 입력한다. 휴대폰 작업을 받으려면 앱의 에이전트 실행을 켠다. 서비스는 실행 중에 요청을 조회한다. 화면 꺼짐·절전·서비스 종료 중에는 알림이 지연될 수 있다.
- 쓰레드 안의 대화 선택기로 이전 대화를 열거나 `/new`로 새 대화를 시작한다. 실행 중인 대화를 다른 기기에서 열면 현재 본문과 상태가 표시된다. 연결한 폰과 웹은 서버의 동일한 쓰레드 목록을 조회한다. 그 쓰레드에서 새로 만든 대화는 웹과 폰에서 바로 이어 쓸 수 있다. Android 도구 자체의 권한이나 승인 요청은 네이티브 대화와 기존 알림에서 처리한다.
- 앱 0.36.0부터 새 쓰레드와 첫 대화는 서버에 한 번에 생성된다. 폰은 선택한 대화를 Android FreeHand 세션에 연결한다. **쓰레드 삭제**는 양쪽 목록에 반영되고, 예전 폰의 자동 등록 요청으로 복구되지 않는다. 파일과 실행 기록은 보관하며 진행 중인 공유 작업이 있으면 제거를 거절한다.
- 개별 대화는 앱 0.36.1의 **대화 메뉴 → 현재 대화 삭제**, 웹의 **설정 → 대화 관리 → 현재 대화 삭제**에서 제거한다. 해당 공유 기록과 매핑이 삭제되고 마지막 대화를 지우면 쓰레드는 빈 상태로 남는다. 기존 로컬 Codex 기록 및 작업 파일은 기기에 남는다. 폰 연결 해제와 `revoke phone`은 폰 자격 증명과 해당 폰의 대기 요청을 철회한다. `revoke web`은 모든 브라우저 세션을 종료한다. 한 사용자 인스턴스 내에서 두 기기가 같은 공유 기록을 읽는다.

웹에서 앱 열기나 지도 검색 등을 요청하면 Ubuntu FreeHand는 `android_intent`로 Android Activity 실행을 요청한다. 앱 0.30.0 이상에서 알림을 열어 **요청 내용 확인 및 앱 실행**을 누르고 대상·동작·주소·추가 데이터를 확인한 뒤 승인한다. 요청은 3분간 유효하고, 성공 기록은 Android에 인텐트를 전달한 시점을 뜻한다.

## 저장과 복구

공유 DB에는 사용자가 공유한 메시지·답변, 부분 응답, 실행 위치, 진행 상태와 제한된 실행 결과가 저장된다. 실행 결과에는 명령 종료 코드, 확인된 배터리 값, 생성 파일의 이름 같은 정보가 포함될 수 있다. Android 실행 승인을 위해 요청한 인텐트 인자를 저장한다. 연결 후 시작한 대화의 메시지와 답변은 서버에도 저장된다.

0.31.1부터 서버는 공유 턴의 접수·실행·승인·종료 및 Android 인텐트 상태가 변할 때 서버 관측 시각을 기록한다. 대화에서 **휴대폰 실행 기록** 또는 **Ubuntu 실행 기록**을 펼쳐 확인한다. 0.31.1 APK는 일치하는 네이티브 턴의 로컬 실행 영수증에서 최대 128개 도구의 이름과 호출 상태를 보낸다. ‘호출 반환’은 도구가 응답한 시점이며, 작업 성공 여부는 종료 코드나 확인된 결과에서 확인한다. 오프라인 동안의 모든 중간 상태를 복원할 수는 없다. 이전 대화의 관측 시각을 소급 생성하지 않는다. 로컬 저널의 원본, 셸 출력, 파일 본문과 도구 호출 인자는 이 동기화에서 제외한다.

0.40.0부터 대화는 설명과 답변 사이에 연속 도구 호출을 접어 표시한다. 공유 DB에는 관측한 도구 이름, 상태, 종료 코드와 결과 발췌를 저장한다(호출당 최대 2,048자, 턴당 최대 512개). 인증정보 도구의 본문과 호출 인자는 제외한다. 기존 Ubuntu 턴은 저장된 Codex 응답과 대화 본문이 일치하면 실행 순서를 복원한다. 이전 폰 클라이언트의 기록은 저장된 영수증 범위에서 표시한다.

실행 호스트는 요청을 한 번 접수하고, 결과를 받지 못했을 때는 기존 실행 기록과 대조한다. 대조할 기록이 없으면 결과 미상으로 두고 새 요청을 자동 실행하지 않는다. 공유 DB와 호스트의 FreeHand 기록은 별개이므로 서버 운영 시 데이터 디렉터리 접근 권한과 백업 범위를 함께 관리한다.

## 작업 공간 파일과 미리보기

웹 작성창은 사진·파일 선택, 채팅 영역에 파일 놓기, 클립보드 이미지 붙여넣기를 지원한다. 첨부는 선택한 쓰레드에 원본 바이트로 저장되며, 메시지를 보내면 해당 버전이 대화에 연결된다. 데스크톱에서는 Enter로 보내고 Shift+Enter로 줄을 바꾼다.

Android 0.37.0부터 연결된 쓰레드의 일반 작업 파일과 폴더는 Ubuntu와 폰에서 같은 상대 경로를 사용한다. 앱 사용 중이나 에이전트 실행 중에 열린 적 있는 쓰레드를 주기적으로 대조하고, 폰 턴을 시작하기 전과 끝낼 때 변경을 반영한다. 오프라인 중 양쪽에서 수정한 파일은 서버 버전과 별도의 기기 충돌 사본으로 보관한다. 숨김 경로와 심볼릭 링크는 공유 대상에서 제외한다. Android 0.43.7부터 50 MiB를 넘는 파일도 동기화한다. 작업 파일을 삭제해도 이전 대화에 첨부한 버전은 열 수 있다. 파일 트리의 우클릭, ⋯, Shift+F10으로 상대 경로 복사, 채팅에 경로 넣기, 첨부, 다운로드, 이름 변경 및 삭제를 사용할 수 있다. [방법과 검증 #79](https://github.com/Yushin-L/android-agent/issues/79)

웹과 앱의 공유 대화에서 **파일**을 누르면 현재 작업 공간의 폴더 트리가 열린다. 여러 폴더를 펼쳐 탐색하고, 선택한 폴더에 파일을 올릴 수 있다. 넓은 화면에서는 대화와 파일 사이의 경계선을 드래그하거나 경계선에 초점을 두고 좌우 방향키로 너비를 조절한다. 업로드에 고정된 파일 크기 상한은 없다. 서버에는 불변 버전과 작업 사본을 저장할 여유 공간이 필요하다. 미리보기 한도는 별도로 적용된다. 대화에 첨부하면 선택한 불변 버전과 페이지·시트·셀 범위 또는 선택한 문구가 참조된다. 쓰레드 작업 파일이나 대화를 삭제해도 저장된 버전은 서버에 남는다. 서버 백업 범위는 SQLite, `workspaces/`, `file-objects/`이다.

Android 0.32.0에서 일반 로컬 파일은 파일 메뉴의 **쓰레드에 저장** 또는 첨부로 선택한다. 공유 턴의 파일 쓰기·다운로드 결과, 패치 결과, 생성 이미지, 해당 턴의 결과 폴더에 저장된 파일은 서버에 보관한다. 웹 턴도 쓰레드 폴더를 사용한다. 셸에서 만든 일반 파일은 파일 목록에서 직접 열 수 있다. .으로 시작하는 내부 경로는 파일 탐색에서 제외한다.

Markdown·텍스트·코드·JSON, PNG/JPEG/WebP, PDF, CSV/TSV, XLSX, DOCX, PPTX, HWP/HWPX를 지원한다. XLSX는 시트별 저장된 셀 값을 보여 준다. 표는 시트당 처음 500행·100열, 텍스트는 처음 2 MiB를 미리 본다. 문서 페이지는 네트워크와 사용자 데이터 디렉터리가 차단된 변환 프로세스에서 그린다. 한글 문서는 rhwp 0.9.1, Office 문서는 LibreOffice와 openpyxl을 사용한다. HTML은 다운로드할 수 있으며 브라우저 미리보기는 #71에서 다룬다. [파일 저장소 #69](https://github.com/Yushin-L/android-agent/issues/69) · [문서 미리보기 #70](https://github.com/Yushin-L/android-agent/issues/70)

## 공유 인증정보

웹과 연결된 Android 앱에서 **설정 → 인증정보**로 키를 관리한다. 대화에서 `/credential`로 등록 폼을 열 수 있다. 토큰을 대화에 보내지 않는다. 앱 0.43.6부터 `notion`과 `shared:notion`은 같은 공유 키를 사용한다. 기존 폰 키가 있으면 **기존 키 이전**에서 하나씩 이전 또는 삭제할 수 있다. 같은 이름이 있으면 덮어쓰지 않으며 서버 등록 버전을 다시 조회한 뒤 기기의 기존 키를 지운다. Google 캘린더는 작업 공간별 연결을 공유한다. 폰에서 연결이 필요하면 브라우저에서 소유자 승인을 마치고 원래 요청을 다시 보낸다. HTTPS 기본 포트(443)와 등록된 공개 서버만 허용하며 리디렉션은 따라가지 않는다. 교체와 삭제는 이미 전송한 요청 이후의 호출부터 적용된다.

### 웹 에이전트에서 Bash로 키 사용

웹이나 Android에서 **설정 → 인증정보**에 한 번 등록한 API 키는 모든 작업 공간의 웹 에이전트가 바로 쓸 수 있다. 기존 키도 재등록할 필요가 없다. 변수 이름은 참조 이름을 대문자로 바꾸고 점과 하이픈을 밑줄로 치환한 뒤 `_PAT`를 붙인다. 예를 들어 `github.personal`은 `GITHUB_PERSONAL_PAT`가 된다.

Ubuntu FreeHand는 `credential_list`의 `bashVariable`을 확인하고 Bash 도구에서 `fh-env demo python3 upload.py`처럼 호출한다. 키는 정확한 참조 이름으로 선택하므로 `demo.api`와 `demo-api`처럼 환경변수 이름이 같아도 각 명령에는 선택한 키 하나만 전달된다. 토큰 교체·삭제는 다음 명령부터 적용된다. 일반 셸 명령, 수동 터미널과 Android 실행에는 자동 주입하지 않는다. Google 캘린더 OAuth는 기존 인증 요청 도구로 처리한다.

Bash 명령과 하위 프로그램은 키 원문을 읽고 다른 서버로 보내거나 파일에 쓸 수 있다. 최소 권한의 키를 등록하고 신뢰하는 코드만 실행한다. 명령 출력의 키 원문과 일부 인코딩은 가리지만 변형한 값이나 생성 파일까지 보호하지 않는다. 등록 서버 제한은 `credential_request`를 거치는 호출에 적용된다.

배포에는 `Dockerfile.vault`로 빌드한 컨테이너, 키 파일 `key`(임의의 32바이트)를 가진 k3s Secret `shared-credential-key`, UID 987 전용 디렉터리 `/var/lib/android-agent-shared/credentials`(모드 0700, 위와 같은 SELinux 라벨)가 필요하다. 키는 최초 한 번 생성한다. 일반 업그레이드는 기존 키를 사용한다. 복구에는 `credentials.sqlite`와 같은 버전의 키가 모두 필요하므로 접근 권한을 분리해 백업한다. 두 볼륨은 credentials 컨테이너에만 마운트한다.

## 모델과 앱 설정

웹에서 쓰레드를 선택한 뒤 **설정 → 모델·추론 강도** 또는 `/model`을 열면 Ubuntu FreeHand가 제공하는 모델과 추론 강도를 선택할 수 있다. 설정은 작업 공간에 저장되고, 웹 턴을 접수할 때 해당 턴에 복사한다. Android 0.33.0의 공유 대화에서는 `/model`로 같은 쓰레드의 네이티브 선택기를 연다. **설정 → Android 앱 기능**에서 해당 쓰레드의 승인 방식, 앱 목록, Android 설정으로 이동할 수 있다. [앱 기능 대조 M9](https://github.com/Yushin-L/android-agent/milestone/10)

공유 대화 작성창의 **＋**로 사진이나 파일을 올리면 작업 공간의 `첨부/`에 저장된다. 전송 전 파일 이름 옆 ×를 누르면 초안에서 참조를 제거한다. 전송한 대화는 첨부 시점의 파일 버전을 가리킨다.

## 검증

```sh
python3 -m unittest discover -s server/shared -v
docker run --rm --network none -v "$PWD/server/shared:/suite:ro" --entrypoint node android-agent-browser-test:1.56.1 /suite/browser_test.cjs
docker run --rm --network none -v "$PWD/server/shared:/suite:ro" --entrypoint node android-agent-browser-test:1.56.1 /suite/browser_scroll_test.cjs
```

첫 명령은 임시 데이터와 로컬 Responses 대역으로 FreeHand의 대화 생성·재개·인계와 셸 격리를 검사한다. Chromium 시험은 브라우저 컨텍스트와 폰 실행 대역을 사용한다. 실기기 확인은 [#107](https://github.com/Yushin-L/android-agent/issues/107)에서 구분한다.

## 워크스페이스 스킬 게시 및 설치

공유 웹에서 “스킬 저장소에서 구글 캘린더 일정 관리 스킬 찾아서 받아줘”라고 요청하면 에이전트가 `search_skills`로 후보를 찾고 `install_skill`로 선택한 버전의 파일을 현재 작업 공간의 `skills/<이름>/`에 복사한다. 검색만 요청하면 후보를 보여준다. 같은 작업 공간에서 새 대화를 열면 설치된 사본을 읽을 수 있다. 다른 작업 공간에서는 같은 요청으로 독립 사본을 받는다. 같은 내용의 재설치는 기존 경로를 반환하고, 로컬 내용이 다르면 일반 설치는 충돌을 보고한다. 명시적으로 다시 받거나 업데이트하는 경우 기존 디렉터리를 같은 작업 공간의 `skill-backups/`에 보관하고 새 버전으로 교체한다.

공유 웹에서 “이 워크스페이스의 주간보고 스킬을 내 저장소에 올려줘”라고 하면 `publish_skill`이 해당 폴더의 `SKILL.md`와 선택한 보조 파일을 게시한다. 새 스킬에는 저장소 이름과 설명을 지정할 수 있다. 설치한 사본을 수정해 게시하면 같은 항목의 다음 버전이 된다. 기준 버전이 오래됐으면 변경 내용을 먼저 확인한다. 기존 설치본에 연결 기록이 없으면 검색으로 대상 ID와 버전을 확인해 지정한다.

공유 웹 한 인스턴스는 한 소유자의 저장소에 연결된다. 운영 시 `android-agent-download` 네임스페이스에 아래 두 Secret을 준비하고 스킬 서버와 공유 웹의 매니페스트를 함께 적용한다. `repository-id`는 두 Secret 모두 같은 소유자의 저장소 UUID다.

| Secret | 키 | 용도 |
| --- | --- | --- |
| `shared-skill-repository` | `repository-id`, `token`, `publish-token`, `ca.crt` | 웹 MCP가 스킬 서버에 HTTPS로 접속한다. 토큰은 무작위 32바이트의 소문자 hex 문자열이다. CA는 스킬 서버 TLS 인증서를 검증하는 공개 인증서다. |
| `skill-repository-reader` | `repository-id`, `token-sha256`, `publish-token-sha256` | 스킬 서버가 지정 저장소에서 읽기 토큰은 검색·조회에, 별도로 생성한 게시 토큰은 업로드에만 허용한다. 해시는 줄바꿈을 제외한 토큰 문자열의 SHA-256을 소문자 hex로 표현한다. |

## 개인 Google 캘린더 OAuth

공유 웹의 Ubuntu 에이전트는 기존 `credential_list`와 `credential_request`를 사용한다. 클라이언트 표시 이름은 `google-calendar-personal`이다. 처음 요청하면 대화에 15분짜리 연결 링크가 표시된다. 로그인한 소유자가 Google에서 승인하면 보관된 절대 날짜·시간으로 해당 작업을 실행한다. 쓰기 결과는 같은 대화에 남고, 중간 조회가 필요했던 요청은 조회 결과로 웹 턴을 재개한다. 연결 해제는 작업 공간 설정의 **인증정보 → Google 캘린더 연결 관리**에서 한다. [작업 이슈 #96](https://github.com/Yushin-L/android-agent/issues/96)

**개인 데스크톱 클라이언트 연결**은 기존 공유 웹의 HTTPS IP에서도 동작한다. `shared-google-calendar` Secret에 `mode=desktop-manual`, 공유 웹의 `origin`, 서버 생성 `control-key`를 구성한다. 사용자가 채팅에서 개인 캘린더 연결을 요청하면 비공개 입력 페이지가 열린다. 이 페이지에 Calendar API가 활성화된 Google Cloud 데스크톱 앱의 ID와 시크릿을 입력한다. 승인 후 브라우저 주소창의 `http://127.0.0.1:1/` 주소 전체를 같은 페이지에 제출하면, 자격 증명 서비스가 일회용 state와 PKCE를 검증하고 토큰을 교환한다. 연결은 현재 작업 공간에 암호화해 저장된다. Google 계정 승인이 필요한 실제 시험은 소유자가 진행한다.

**웹 클라이언트의 자동 콜백**을 구성하는 절차는 다음과 같다.

1. 운영 DNS·TLS를 준비하고 공유 웹의 `--origin` 및 기존 GitHub OAuth의 로그인 콜백을 동일한 HTTPS 도메인으로 맞춘다. Google Cloud에서 Calendar API와 동의 화면을 설정하고 웹 애플리케이션용 OAuth 클라이언트를 만든다. 승인된 리디렉션 URI는 `https://<공유 웹 도메인>/shared/calendar/callback`이다.
2. `android-agent-download` 네임스페이스의 `shared-google-calendar` Secret에 `origin`(경로와 끝 슬래시가 없는 공유 웹 HTTPS origin), `client-id`, `client-secret`, `control-key`(무작위 32바이트 이상을 hex 등 ASCII로 인코딩)를 준비한다. Google 시크릿은 자격 증명 컨테이너만 마운트한다. 웹 서버에는 내부 서비스 인증 키 하나만 마운트한다. 토큰 암호화에는 기존 vault 키를 사용한다. 인그레스 접근 기록에서도 OAuth 콜백 쿼리와 쿠키를 제외한다. 동일한 이름의 기존 정적 자격 증명이 있다면 먼저 별도 이름으로 옮긴다.
3. 두 컨테이너의 패치 이미지와 `kubernetes.yaml`의 마운트·Ingress 경로를 함께 적용한다. Secret 신규 설치나 교체 후 자격 증명 서비스를 재시작한다. 필요한 Google 권한은 `openid`, `calendar.events.owned`, `calendar.calendars.readonly`다. 개인 Google 계정을 테스트 사용자로 등록한다. External/Testing 상태에서 캘린더 권한을 받은 리프레시 토큰은 7일 뒤 만료된다. [Google OAuth 안내](https://developers.google.com/identity/protocols/oauth2#expiration)
4. 첫 실제 연결 검증은 소유자 승인을 받아 테스트 일정 하나를 등록하고, 기본 캘린더에서 재조회·시간 변경·중복 방지·재연결을 확인한다. 모의 검증은 `cd server/shared && python3 -m unittest test_calendar test_credentials test_shared`로 실행한다.
