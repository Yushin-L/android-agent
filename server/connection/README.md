# 기기 연결 시험

요구사항·진행·실기기 결과: [M6](https://github.com/Yushin-L/android-agent/milestone/7), [구현 #58](https://github.com/Yushin-L/android-agent/issues/58), [이전 조사 #52](https://github.com/Yushin-L/android-agent/issues/52).

Android 앱에 묶은 WebView와 PC Chromium/Edge가 WebRTC DataChannel로 테스트 데이터를 주고받는다. 폰의 Codex 실행·대화·파일에는 아직 연결하지 않았다. 0.25.2부터 6자리 숫자 코드로 서버가 연결 정보를 교환하고 응답을 자동 적용한다. 기기 계정 등록·원격 실행은 후속 작업이다.

## PC Wi-Fi ↔ 폰 LTE/5G

1. APK **0.25.4**를 설치하고 **설정 → 앱 정보와 업데이트 → 기기 연결 테스트**를 연다. 폰 Wi-Fi를 끄고 LTE/5G를 사용한다.
2. PC Chrome/Edge에서 [기기 연결 테스트 웹](http://168.107.63.17/android-agent/web-service/)을 **Ctrl+F5**로 새로고침한다. PC는 Wi-Fi에 연결한다. 두 화면을 켜 둔다.
3. 양쪽의 기본값 **TURN 중계 연결 (기본)**을 사용한다. 서버와 임시 인증은 자동 설정되며 JSON 입력은 없다.
4. 한쪽에서 **6자리 코드 만들기**, 다른 기기에서 숫자를 입력하고 **연결하기**를 누른다. 응답은 자동 전송·적용된다. 코드는 2분 동안 한 번 사용할 수 있다.
5. 실제 경로·데이터 왕복 성공 및 양쪽 확인 번호 일치를 확인한다. **진단 기록 복사** 또는 PC의 **진단 JSON 파일 저장**으로 양쪽 기록을 남긴다. 진단에는 SDP·IP·TURN 인증값을 넣지 않는다.
6. 기본 연결의 실제 경로가 relay여야 성공이며 인증 실패 시 직접 경로로 우회하지 않는다. 직접 경로를 별도로 조사할 때만 양쪽을 초기화하고 **직접 연결 시험**을 선택한다. 이때 우리 STUN을 자동 사용한다.
7. TURN UDP/TCP 주소를 함께 제공하며 브라우저가 사용 가능한 경로를 선택한다. 서버 회귀 시험에서는 TCP 주소만 제공하는 대역으로 TCP 경로도 검증한다. TCP는 브라우저→TURN 구간이며 relay peer 구간은 UDP다.

직접 연결이 실패하고 TURN만 성공하는 것도 유효한 관측이다. 네트워크 변경 후에는 기존 결과를 저장하고 양쪽 초기화·새 코드로 다시 시험한다. 회전·화면 종료 시 시험은 끝나며, 백그라운드 상시 유지·자동 ICE 재시작은 구현하지 않았다. 실기기 결과에는 PC 브라우저, 폰 WebView 버전, 각 네트워크 종류, 시험 시각과 양쪽 검증 기록을 함께 남긴다.

## 웹 배포

`python3 server/connection/publish_web.py`로 APK의 연결 시험 HTML/CSS/JS, 글꼴과 라이선스 및 웹 전용 `web/export.js`를 기존 정적 웹 루트에 배포한다. 웹 HTML에는 내보내기 스크립트 참조만 추가하며 APK 자산은 바꾸지 않는다. 페이지는 `/android-agent/web-service/`, 글꼴은 상대 경로 `../fonts/`로 제공한다. 기존 nginx의 디렉터리 index/redirect를 사용한다. 코드 교환 API는 별도 단일 인스턴스 서비스로 제공한다. TURN 설정·인증값은 배포하지 않는다. HTTP에서도 사용자 클릭으로 동작하는 복사를 시도하고 성공/실패를 표시한다. 자동 복사가 실패하면 자동 갱신되지 않는 고정 복사본을 제공한다. **진단 JSON 파일 저장**은 클립보드를 거치지 않고 현재 화면의 비식별 진단을 내려받으며, 파일명과 화면에 기록 출처를 표시한다. 새로고침하면 이전 시험 기록은 사라진다.

## TURN 서버

`turnserver.conf.example`은 공인 시험 서버의 기본 구성이다. coturn `4.6.3` 이미지 digest `sha256:71c3c990283385567f11794ee692e3a47b66fd9b0bb39e42afbe776e331dd888`을 사용했다. 별도 비공개 파일에 최소 32자 난수 `static-auth-secret`을 넣고, NAT 뒤 서버는 `external-ip=PUBLIC_IP/PRIVATE_IP` 및 실제 `listening-ip`, `relay-ip`를 지정한다. 해당 파일과 secret은 Git·웹 다운로드에 넣지 않는다.

클라우드 보안 목록/NSG와 호스트 방화벽에 TCP·UDP 3478, UDP 49160–49200이 필요하다. stateful ingress와 반환 트래픽을 허용한다. private/loopback/metadata peer는 기본 구성에서 차단하며 대역폭·할당 수·수명을 제한한다. TURN TLS/443은 이 시험에 포함하지 않았다.

짧은 수명 설정 생성 예:

```sh
python3 server/connection/turn_credentials.py \
  --secret-file deploy/connection-public/turn-secret \
  --host 168.107.63.17 --seconds 900 \
  --output /tmp/turn-client-private.json
```

위 CLI 출력은 운영 점검용 0600 파일이다. 0.25.3 앱/웹은 JSON 입력 없이 설정 API에서 짧은 수명 인증을 받는다. 영구 shared secret은 서버에만 보관한다. 설정 요청은 분당 20회로 제한하며 기존 TURN 사용자/전체 할당과 대역폭 한도를 유지한다. 시험 TURN 서버의 기존 자동 종료 예약은 연장하지 않는다.

## 서버 검증 재현

```sh
python3 -m unittest discover -s server/connection/tests -v
python3 server/connection/tests/native_contract_test.py
bash server/connection/tests/run_browser.sh
```

Docker 및 로컬 `anxious-hosting-browser-test:latest` 이미지가 필요하다. 이 이미지의 Node/Playwright는 `/opt/driver/node_modules/playwright`에 있고 Chromium 실행 파일도 설치되어 있어야 한다. coturn 이미지는 위 digest로 고정했다. fixture는 `aa-connect-*` 컨테이너/네트워크가 있으면 덮어쓰지 않고 중단한다. 호스트 포트를 열지 않는 Docker bridge의 두 Chromium과 TURN을 만들고 종료 시 정리한다. 이 격리 fixture에서만 사설 peer 주소를 허용한다.

브라우저 검증은 실제 selected candidate pair와 양쪽 ping/pong, UDP/TCP TURN, 잘못된 TURN 인증의 실패, 초기화·종료·잘못된 응답, 360px 라이트/다크 화면을 확인한다. 결과는 무시되는 `app/results/connection-*.json`에 남긴다. Android 빌드·서명과 WebView 경계는 별도로 확인한다. 서버 Chromium 성공은 Android WebView·실제 이동통신 NAT·외부 TURN 도달 가능성의 증거가 아니다.

## 0.25.1 진단 기록

연결 시작부터 실패·종료까지 schema 2 기록을 제공한다. 초기화/10분 만료 후에도 마지막 진단을 유지하며 다음 시험을 시작하거나 화면을 닫으면 사라진다. 최신 앱 설치와 PC 웹 새로고침 후 동일 시험을 반복하고 양쪽 **진단 기록 복사** 내용을 공유한다. 서버로 자동 업로드하지 않는다.

기록: 공통 trialId, UTC 시작/갱신 시각, 상대 코드 적용 여부, ICE 수집/연결/signaling 상태, 후보 유형별 개수, ICE 서버 오류 코드, 경로별 검사 요청/응답 카운터, 선택 경로, DTLS/SCTP 상태, ping/pong, 화면 숨김·복귀, 종료 이유. 경로가 사라져도 마지막 경로 카운터와 상태 변화를 남긴다. STUN 서버 주소 수집과 피어 간 ICE 경로 검사는 서로 다른 관측이다. 요청 카운터만으로 방화벽/NAT 종류를 단정하지 않는다.

주소·포트·SDP·ICE 비밀번호·TURN 설정/인증값·브라우저 오류 원문·원본 stats ID를 직렬화하지 않고 필요한 필드만 복사한다. 경로 ID는 진단 내부 번호다. 오류 701은 일부 로컬 후보에서 서버에 도달하지 못했다는 관측이며 전체 시험 실패로 단정하지 않는다. 브라우저가 제공하지 않는 카운터는 0이 아니라 null로 표시한다. 타임라인은 최초 40개를 포함한 최대 160개, 경로 상세는 최대 24개이며 생략 수를 기록한다.

## 0.25.2 코드 교환 서비스

`signaling.py`는 메모리 한정 방(최대 200개), 6자리 난수 코드, 2분 만료, 역할별 256비트 토큰을 사용한다. 참여 선점/응답 일치/소유권을 검사하고 IP별 및 전체 요청 제한·본문 110KB·동시 HTTP 처리 32개를 제한한다. 프록시의 전달 IP를 신뢰하지 않으므로 동일 프록시 뒤 사용자는 한도를 공유한다. 설정 조회/코드 생성/참여는 각각 분당 20회다. 로그에는 작업 종류·상태·시각만 남기고 코드·토큰·SDP·본문을 출력하지 않는다. 응답 수령 후 삭제 요청으로 정리하고, 유휴 상태에서도 만료 자료를 제거한다. 서버 재시작 시 대기 코드는 사라진다.

`kubernetes.yaml`은 기존 80번 ingress에서 `/android-agent/connection-api`만 별도 서비스로 연결한다. 기존 TURN shared secret을 같은 네임스페이스의 `connection-turn-secret` Secret에 `turn-secret` 키로 등록하고, 소스 ConfigMap을 준비한다. Secret 원문은 Git/출력에 넣지 않는다:

```sh
sudo /usr/local/bin/k3s kubectl create configmap connection-signal-source \
  -n android-agent-download --from-file=signaling.py=server/connection/signaling.py \
  --from-file=turn_credentials.py=server/connection/turn_credentials.py \
  --dry-run=client -o yaml | sudo /usr/local/bin/k3s kubectl apply -f -
sudo /usr/local/bin/k3s kubectl apply -f server/connection/kubernetes.yaml
```

Android는 패키지 WebView의 동일 origin 요청만 고정 서버 POST로 전달한다. 임의 URL·JavaScript 실행 브리지·계정 접근은 없다. 현재 공개 시험 서비스가 HTTP이므로 지정 IP에만 Android cleartext 도메인 예외를 둔다. 이는 연결 시험용이며 계정 인증이나 원격 실행 권한으로 사용하지 않는다. 원격 실행 단계에는 HTTPS 및 기기 승인/인증이 필요하다. [Android 도메인별 네트워크 설정](https://developer.android.com/privacy-and-security/security-config).

검증: Python 수명/경쟁/권한/재사용/속도제한 테스트와 실제 Chromium 6자리 연결·응답 자동 적용·직접/TURN UDP/TCP 데이터 왕복. Android 빌드/서명/경계 정적 검사와 실제 폰 실행은 구분한다.

## 0.25.3 서버 설정 자동화

앱/웹의 서버 JSON 입력을 제거했다. 시험 시작 시 고정 STUN과 TURN UDP/TCP 주소 및 임시 인증을 자동 조회한다. 설정 조회 실패나 중계 인증 실패는 오류로 표시하며 직접 연결로 우회하지 않는다. 설정은 로컬 저장소나 진단에 남기지 않고 새 시험마다 다시 발급한다. 코드 교환 서비스는 기존 HTTP 시험 경로를 사용하며 원격 실행용 인증 서비스가 아니다.

## 0.25.4 TURN 기본 연결

같은 Wi-Fi 직접 연결도 실패했다는 사용자 보고 후 TURN을 기본 경로로 선택했다. 초기 선택과 안내를 TURN으로 맞췄다. 동일 Wi-Fi 실패의 상세 진단은 받지 않았으므로 AP 격리/단말 방화벽/구현 중 원인을 확정하지 않는다. 기본값 변경이며 연결 수명·서버 운영 예약·인증 발급 정책은 그대로다.


## 0.26.1 선택 대화 원격 실행

현재 작업/증거: [#59](https://github.com/Yushin-L/android-agent/issues/59). 웹 진입점은 `https://168.107.63.17/android-agent/remote/`, 폰은 대화 메뉴 → **PC 웹에 이 대화 연결**이다. PC에서 코드를 만들고 폰에서 입력한 다음 양쪽 연결 확인 번호가 같은지 확인하고 **연결 허용**을 누른다. 번호만으로는 실행 권한이 생기지 않는다.

`AgentService`가 소유한 `RemoteAgentHost`는 패키지 자산만 로드하며 정확한 main-frame origin으로 전달한 WebMessagePort를 기존 AgentService에 연결한다. 텍스트 보내기/현재 턴 중단과 최근 대화·상태 표시만 허용한다. 명령에 임의 workspace/session, 계정, credential, 모델·승인 정책, raw RPC를 지정할 수 없다. 대화 원본은 폰 Codex에 있다. 서버는 SDP 교환과 암호화된 TURN 패킷 중계만 담당하며 대화 DB를 만들지 않는다.

폰 승인 범위는 **선택한 Codex 대화 한 개, 연결 한 번, 최대 10분**이다. 0.26.1에서는 승인 후 연결 화면을 떠나도 기존 foreground service가 연결을 유지한다. 폰에서 대화로 돌아가 승인/질문/OS 권한을 처리할 수 있다. 연결 화면 또는 알림의 **PC 연결 종료**, 서비스 종료, 연결 만료·프로세스 종료 시 권한을 철회하며 실행 중인 작업은 별도로 남는다. 승인 전 화면 이탈은 연결을 폐기한다. 기기 기억·자동 재연결은 아직 제공하지 않는다. 실제 폰의 화면 전환·화면 꺼짐·절전 수용 검증은 #59에서 별도로 추적한다.

명령 ID·본문 해시를 연결별 메모리에 최대 128개 보관하여 중복 호출과 ID 내용 변경을 차단한다. 큐에서 실행 직전 권한·만료를 재검사하며 중단은 관측한 turn ID와 일치해야 한다. 재접속은 새 승인 범위이며 이전 요청을 재전송하지 않는다. 앱 재시작 후 기존 승인은 복원하지 않는다. 전달 결과가 불명확하면 unknown을 표시하고 폰의 기존 ExecutionJournal/Codex 기록으로 확인한다. 영속 기기별 명령 저널을 구현했다고 해석하지 않는다.

응답은 최대 40개 메시지·24,000자 투영을 200ms 간격으로 갱신하고 큰 JSON은 DataChannel 프레임으로 나눈다. 혼잡 시 진행 중 전송과 최신 교체본만 유지한다. 증가 sequence로 오래된 상태를 거절하고 10초간 상태 수신이 없으면 전송을 막고 초안 작성은 유지하며, 상태 수신이 돌아오면 전송을 다시 활성화한다. 메시지별 DOM 갱신으로 이전 메시지 선택·스크롤을 유지한다. 실행 중 다음 요청을 작성할 수 있고 초안은 현재 페이지 메모리에서 대화별로 최대 4개 분리한다. 페이지 새로고침 시 초안과 연결은 사라진다. 대화·명령·credential 원문은 연결 진단이나 서버 로그에 넣지 않는다. 코드와 표는 text node 기반으로 분리해 렌더링한다.

`tls.yaml`은 ACME HTTP challenge 경로, HTTPS ingress, 원격 페이지 HTTP→HTTPS 이동과 응답 헤더를 구성한다. 현재 IP 인증서는 Certbot 5.4 shortlived(6일)이며 공개키/개인키는 Git 제외 `deploy/connection-tls`에 둔다. `renew_tls.sh`를 root 소유 `/usr/local/sbin/android-agent-renew-ip-tls`로 설치하고 동봉 systemd service/timer로 하루 두 번 갱신 여부를 검사한다. 발급 후 Kubernetes Secret 갱신으로 Traefik에 반영한다. 서버·클라우드 TCP443 개방이 필요하다. TURN은 restart unless-stopped로 유지하며 기존 24시간 종료 예약을 해제했다.

검증 명령: 기존 `tests/run_browser.sh`에 원격 브라우저 fixture 포함, `tests/remote_native_test.py`, 앱 `RemoteSessionTest`. 실제 TURN을 사용한 Linux Chromium 두 개 + native service 대역 검증이며 실제 Android 에이전트 실행 증거는 별도다. 배포/실기기 상태는 #59를 따른다.


## 0.27.0 쓰레드 탐색·7일 기기 연결

현재 요구·검증: [#60](https://github.com/Yushin-L/android-agent/issues/60). 위 0.26.1의 단일 대화·10분 승인 제한을 확장한다. 최초 6자리 코드의 유효 기간은 여전히 2분이며 폰의 승인 창에 모든 GUI 쓰레드/대화의 조회·선택·새 쓰레드/대화 생성·전송·중단과 **7일** 권한을 표시한다. 계정·인증정보·Android 권한 설정과 도구 실행 승인은 폰에서 관리한다. 폰 화면을 강제로 전환하지 않는다.

PC의 연결 키는 해당 HTTPS origin의 localStorage에, 폰의 연결 키는 Android Keystore AES-GCM으로 암호화한 비백업 파일에 보관한다. Codex 작업 공간이나 대화 컨텍스트에는 키를 넣지 않는다. 서버 `links.py`는 SQLite에 연결 ID·역할별 토큰 SHA-256·절대 만료 시각만 저장한다. SDP mailbox는 메모리에 2분 보관하며 대화·명령을 서버 DB에 기록하지 않는다. `LINK_DB=/var/lib/connection/links.sqlite`를 `connection-links` PVC에 연결한다. `LINK_REQUIRE_TLS=1`은 운영 Traefik의 HTTPS 전달 요청만 기기 API에 허용한다. 직접 외부에 신호 서버 포트를 노출하지 않는다.

재접속마다 새 WebRTC 연결을 만들고, 연결 ID와 양쪽 DTLS 인증서의 전체 SHA-256 지문에 묶인 역할별 HMAC으로 기기를 상호 확인한다. 10분짜리 전송 권한을 8분 경과 시 새 연결로 교체하고, 15분짜리 TURN 인증도 새로 발급한다. 기기 권한 자체의 7일 만료는 연장하지 않는다. 같은 브라우저의 여러 탭은 Web Locks로 한 탭만 제어한다. 폰/웹의 **PC 연결 해제**는 기억한 권한도 폐기한다. 서비스 중단은 통신을 끊고, 정상 서비스 시작 시 아직 유효한 등록만 다시 사용한다. OS 강제 중지나 장기 절전을 우회해 앱을 깨우는 기능은 없다.

웹은 쓰레드 목록·선택·새 쓰레드·새 대화·이전 대화, 민트 라이트/다크·Pretendard 17px/27px·하단 입력창을 제공한다. GUI workspace ID와 Codex session ID를 함께 보내며 폰에서 소유 관계를 확인한다. 초안은 페이지 메모리에서 대화별로 분리하고 새로고침 시 사라진다. 최근 텍스트 메시지 최대 40개/총 24,000자만 표시하며 첨부·계정 설정·도구 상세는 폰에서 확인한다. 실행 요청은 재접속 때 자동 재전송하지 않는다.

검증: Python 역할·만료·철회·영속 해시 DB, `RemoteSessionTest`의 기기 범위와 작업 허용 목록, `tests/remote_native_test.py` 정적 경계, `tests/run_browser.sh`의 기존/신규 실제 TURN Linux Chromium + native 대역을 사용한다. `app/tests/remote/RemotePairProofTest.java`는 Android 전체 컴파일 결과와 json.jar로 실행하는 HMAC 고정 벡터 검증이다. 신규 브라우저 시험은 코드 승인→탐색/생성→웹 새로고침→상호 인증 재접속→명시적 연결 갱신 경로→해제를 검사한다. 8분 경과 자체와 실제 7일 장기 실행은 이 단기 시험에서 검증하지 않는다. Android Keystore의 실기기 저장/복구·절전·네트워크 전환은 별도 수용 검증이다.


0.27.1에서는 폰 진입점을 **설정 → 웹 연결**로 옮겼다. 대화 메뉴의 연결 항목은 제거하고 설정에서 연결 상태·등록 만료 시각·주소 복사·연결 시작/관리·기억한 권한 해제를 제공한다. 웹 자체와 7일 연결 프로토콜은 0.27.0과 동일하다.
