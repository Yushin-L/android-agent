# Android Agent · M21 Chrome 통합 시험

[M21](https://github.com/Yushin-L/android-agent/milestone/22) · [변경 내용 #178](https://github.com/Yushin-L/android-agent/pull/178) · [갤럭시 시험 기준 #176](https://github.com/Yushin-L/android-agent/issues/176)

Android 16 ARM64 개인 기기용 실험이다. 두 APK의 패키지는 `dev.androidagent.lab`이다. 운영 Android Agent와 서명, 저장소, 계정이 분리되어 있다. 시험 앱의 FreeHand는 폰에서 실행되고 모델 호출은 원격으로 이뤄진다. 운영 공유 서버 연결은 필요 없다. **설치된 Chrome은 기존 프로필과 탭을 사용할 수 있다.** 로그인·결제·예약·개인정보가 없는 페이지에서 시험한다.

## 한 번에 확인하는 순서

1. **기본판 0.8**을 설치한다. 기존 0.2–0.7 위에 덮어 설치할 수 있다. ‘FreeHand 계정 준비’에서 로그인하고 앱으로 돌아와 연결 상태를 확인한다. ‘가상 화면 검사’로 자체 화면에 시험 색상이 나타나는지 확인한다.
2. **최초 연결**은 신뢰하는 Wi-Fi에서 시작한다. 설정과 시험 앱을 분할 화면으로 연다. 개발자 옵션의 무선 디버깅에서 ‘페어링 코드로 기기 페어링’을 선택하고 팝업의 포트와 6자리 코드를 입력한다. 페어링된 앱은 강한 ADB 권한을 갖는다. 시스템에 표시된 이 폰의 포트만 사용한다.
3. **재연결**은 무선 디버깅 첫 화면의 ‘IP 주소 및 포트’에 나온 연결 포트를 쓴다. 팝업의 페어링 포트와 다르다. 자동 확인 시험을 원하면 체크한 다음 ‘TLS 연결 확인’을 누른다. 앱을 다시 열고 같은 키로 연결되는지 본다. 포트가 바뀌면 설정의 최신 값을 입력한다.
4. **Chrome**을 주 화면에서 닫고 분할 화면을 끝낸 뒤 ‘가상 화면에서 Chrome 열기’를 누른다. 예시 페이지가 시험 앱 안에 표시되는지 확인한다. 정지 이미지에서 새로고침, 직접 누르기, 스크롤을 시험한다. 짧은 영문·숫자와 일부 기호만 입력할 수 있다. Chrome이 주 화면을 차지하거나 탭·키보드에 간섭하면 중지한다.
5. **FreeHand에 맡기기**를 누르고 기본 예시 요청을 한 번 보낸다. 화면 한 장의 모델 전송, 빨간 원으로 표시한 터치나 스크롤·입력, 결과 화면의 전송을 각각 직접 승인한다. 승인한 이미지는 모델 입력과 로컬 대화 기록에 남을 수 있다. 별도 도구 이벤트에서는 이미지 본문을 제외한다. 취소나 거절, ‘중지하고 직접 조작’도 확인한다. 실패하거나 결과가 불분명한 입력은 반복하지 않는다.
6. **네트워크 전환**은 새로고침으로 화면이 보이는 동안 Wi-Fi를 끄고 이동통신으로 바뀐 다음 다시 새로고침해 본다. 연결 종료와 화면 유지 여부를 기록한다. Wi-Fi를 복원하고 무선 디버깅을 직접 끈 경우 제어가 재시작되지 않는지 확인한다. 디버깅 설정을 읽을 수 없는 기기도 있다.
7. **업데이트**는 기본판 0.8을 지우지 않고 0.9를 덮어 설치한다. 두 파일은 같은 코드와 서명에 버전만 다르다. 자동 확인을 켠 기기에서 업데이트 후, 재부팅 후 각각 Wi-Fi 연결과 잠금 해제 뒤 ‘시험 결과 요약’을 확인한다. 자동 확인은 시스템이 이미 무선 디버깅을 켜 둔 경우에만 기존 TLS 응답과 대조한다. 제어 서비스와 Chrome은 사용자가 다시 시작해야 한다.
8. **정리**할 때는 ‘화면 종료’로 전용 화면을 닫고 저장된 키를 삭제한다. 시스템의 페어링된 기기에서 AndroidAgent-M21을 삭제하고 무선 디버깅을 끈다. 필요하면 시험 앱 데이터도 지운다. 운영 앱은 유지한다.

## 페어링이 실패한다면

0.4부터 TLS 인증서 선택 경로와 새로 만드는 Android Keystore 키의 서명 설정을 수정했다. 기존 등록을 자동 삭제하지 않는다. 이전 버전에서 페어링에 실패했다면 설정에서 새 팝업을 열고 그 팝업에 함께 나오는 포트와 코드를 한 번 입력한다. 연결 확인 단계에는 무선 디버깅 첫 화면의 포트를 사용한다.

상단 안내와 ‘시험 결과 요약’에 표시되는 `PAIR_…` 또는 `LINK_…` 오류 이름만 전달한다. 코드를 잘못 입력했다고 단정할 수 없으므로 같은 시도를 반복할 필요가 없다.

| 오류 단계 | 확인할 내용 |
| --- | --- |
| KEY / SETUP | 기기 키 생성·조회 또는 TLS 준비 중 중단 |
| PORT | 이 기기에서 지정한 포트로 연결하지 못함 |
| HANDSHAKE / EXPORT | TLS 인증 또는 페어링에 필요한 TLS 정보 준비 중 중단 |
| EXCHANGE / CONFIRM | 인증 정보 교환 또는 최종 등록 확인 실패 |
| PROTOCOL / TRUST | 페어링 이후의 연결 응답을 확인하지 못함 |

마지막 항목은 오류 종류다. 예를 들어 `PAIR_PORT_REFUSED`는 페어링 포트 연결 거부, `PAIR_HANDSHAKE_TIMEOUT`은 TLS 연결 시간 초과를 뜻한다. 원본 예외 메시지와 입력값은 시험 요약에 포함하지 않는다.

## Chrome을 열면 바로 돌아오는 경우

기존 시험판에서 `CHANNEL · STOP`이 남았다면 첫 화면을 받기 전에 연결이 끊겼을 수 있다. 이 기록만으로 Chrome이 실행됐는지 또는 비정상 종료했는지는 판단할 수 없다.

기존 시험 앱 위에 0.8을 설치한다. 저장된 키는 유지한다. 무선 디버깅 첫 화면의 현재 연결 포트로 3단계 TLS 응답을 확인하고, 분할 화면을 끝낸 뒤 Chrome을 주 화면에서 닫고 4단계를 시도한다. 실패하면 화면에 남은 오류 이름만 기록하고 ‘설정으로 돌아가기’를 누른다.

0.6부터 보조 프로세스는 Android 16의 [시스템 content 명령](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/cmds/content/src/com/android/commands/content/Content.java)과 같은 방식으로 M21의 전용 제공자를 요청한다. 앱은 제공자 권한, 셸 UID와 일회용 요청을 확인한다. 보조 프로세스의 서명·경로 확인도 유지한다. Chrome 시작 요청은 전용 화면의 준비 응답을 받은 후 현재 보이는 앱에서만 보낸다. Android가 거절하면 종료하고 재시도하지 않는다.

0.6과 0.7에서 `LOCKED · STOP`이 남으면 전용 채널을 통해 중단 사유를 받은 것이다. 화면 꺼짐, 기기 잠금, 시작 시 상태 조회 오류를 구별할 수 없고 Chrome 실행 여부도 알 수 없다.

0.8부터 M21 앱에서 기본 화면, 전원, 기기 잠금과 잠금 화면 표시 여부를 확인한다. 전용 화면을 담당하는 프로세스는 같은 세션에서만 읽기 전용 Binder로 상태를 확인한다. 화면이 꺼져 있거나 잠겼을 때, 또는 상태 확인에 실패하면 중단한다. 잠금 설정을 변경할 필요는 없다. 화면을 켜고 잠금을 해제한 뒤 사용자가 직접 새로 시작한다.

## 결과 읽기

최근 32단계의 고정된 상태 이름만 시험 요약에 남긴다. 화면 캡처, 코드, 포트, 주소, 계정, 대화 내용은 공유하지 않는다. 기종과 One UI 버전, 각 단계의 조작 횟수, 주 화면 간섭 여부를 함께 기록한다.

| 상태 | 의미 |
| --- | --- |
| PAIR / TLS | 페어링 또는 로컬 TLS 응답 확인 |
| CHROME_FRAME / MANUAL_INPUT | 전용 화면 수신 또는 직접 입력 후 화면 수신 |
| MODEL_FRAME / MODEL_INPUT | 승인한 모델용 이미지 준비 또는 입력 후 화면 수신. 과제 성공 여부는 실제 결과를 확인한다. |
| WIFI_FRAME / CELL_FRAME | 화면 수신 시점의 전송망. 같은 세션에서 이어졌는지 STOP 기록을 대조한다. |
| UPDATE / BOOT / AUTO_TLS / AUTO_STOP | 자동 확인 예약과 로컬 응답 대조 결과. 서비스 복구와 구분한다. |
| START_ENTRY / START_CONNECT / START_OPEN | 시작 요청 준비, 로컬 연결 또는 전용 프로그램 시작 요청에서 중단 |
| START_CONTEXT / START_IDENTITY / START_BRIDGE | Android 초기화, 앱 설치 경로·서명 확인 또는 통신 채널 전달 실패 |
| START_WORKER / START_TIMEOUT / CHANNEL | 시작 응답 없음, 대기 시간 초과 또는 통신 종료 |
| SCREEN_OFF / DEVICE_LOCKED / KEYGUARD | 화면이 꺼졌거나 절전 상태, 기기 잠금, 잠금 화면 표시 |
| POWER_UNKNOWN / SCREEN_UNKNOWN / LOCK_UNKNOWN | 전원, 기본 화면 또는 잠금 상태 조회 실패 |
| GATE_CLOSED | 화면 상태 확인 연결을 사용할 수 없음 |
| DISPLAY / DISPLAY_GONE / TASKS / FOREGROUND | 화면 생성·유효성, 실행 앱 확인 또는 M21 표시 상태 확인 실패 |
| CHROME_MISSING / CHROME_CONFLICT | Chrome을 찾지 못했거나 다른 화면에 Chrome이 표시됨 |
| LAUNCH_DENIED / LAUNCH / APP_PAUSED | Android 실행 거부, 시작 중단 또는 시험 화면이 뒤로 밀림 |
| NO_WINDOW / NO_FRAME | 전용 화면에서 Chrome 창 또는 읽을 수 있는 첫 화면을 확인하지 못함 |
| OWNER / FRAME / STALE_FRAME / INPUT_UNCONFIRMED | 대상 불명확, 화면 읽기 실패, 화면 변경·만료 또는 입력 결과 불명확 |
| REVOKED / STOP | 무선 디버깅 해제 감지 또는 화면 종료 |

## 구현 경계

- [페어링 #172](https://github.com/Yushin-L/android-agent/issues/172)에서 Android Keystore와 루프백 TLS를 쓴다. 최초 TLS 응답 자체는 상대의 신원을 증명하지 않는다. 선택한 자동 검사에서만 기기 공개키 지문과 포트를 앱 전용 저장소에 보관한다. 지문 변경, 검색 실패, 설정 확인 불가 시 사용자가 확인해야 한다.
- [전용 통신 #173](https://github.com/Yushin-L/android-agent/issues/173)은 이 앱에 포함된 고정 프로그램만 시작한다. 서명과 설치 경로를 대조하고 셸 UID 및 한 번만 쓸 수 있는 요청을 확인한 뒤 Binder로 전용 통신 채널을 넘긴다. 임의 명령, 외부 리스너, 설정 자동 변경, 부팅 시 화면 열기, 입력 재생을 제공하지 않는다.
- [화면 #174](https://github.com/Yushin-L/android-agent/issues/174)는 720×1280 전용 화면만 사용한다. 입력 대상은 화면 ID와 Chrome UID로 제한한다. 비공개 Android API와 제조사 정책에 의존한다. 권한이나 소유권 확인에 실패해도 주 화면으로 전환하지 않는다. 잠금, 화면 꺼짐, 앱 이탈, 약 95초 무조작 또는 최장 10분에 중단하도록 구현했다. 한글 직접 입력과 다운로드 인계는 남아 있다.
- [FreeHand #175](https://github.com/Yushin-L/android-agent/issues/175)는 보이는 대화의 한 요청에서만 전용 기기 도구를 쓴다. 한 화면 번호는 한 번만 입력에 쓸 수 있고 60초 뒤 만료된다. 입력 전 원본 화면이 변하면 중단한다. 동영상과 커서 깜빡임도 변경으로 판정될 수 있다. 앱이 모든 민감 화면을 식별하지는 못하므로 승인 전에 직접 검토한다.
- [사용성·보안 #176](https://github.com/Yushin-L/android-agent/issues/176)의 U1–U4와 S1–S2는 실기기 판정 전이다. U3·U4에서 검사하는 TLS 응답만으로 자동 서비스 복구 기준은 충족되지 않는다. [채택 판단 #177](https://github.com/Yushin-L/android-agent/issues/177)은 실사용 결과 이후 진행한다.

## 빌드

기존 [ARM64 빌더](../README.md#빌드)와 Markdown·Script 의존 파일, 이전에 검증한 `app/artifacts/android-agent-0.43.18-freehand-arm64.apk`가 필요하다. 빌드에서 SHA-256을 확인한 뒤 기존 런타임과 격리 실행 파일을 재사용하고, 현재 FreeHand 호스트의 이미지 처리 코드를 반영한다. 운영 서명키는 필요 없다.

```sh
python3 app/m21/prepare.py
PYTHONPATH=server/shared/freehand_host python3 app/m21/tests/host.py
docker run --rm --network none --user "$(id -u):$(id -g)" \
  -v "$PWD/app:/work" -v "$PWD/server/shared/freehand_host:/host:ro" \
  --entrypoint bash android-agent-probe-builder:api35 m21/build.sh
```

JVM 모의 서버, 입력·승인 경계, APK 패키지와 서명을 검사한다. 결과는 `app/artifacts/`에 저장한다. 로컬 시험 서명키 `m21-lab.keystore`를 보존해야 기존 시험 앱을 업데이트할 수 있다. APK와 키는 Git에 넣지 않는다.
