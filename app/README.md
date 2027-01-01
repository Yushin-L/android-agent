# Android app

웹과 Android의 기본 실행기는 [FreeHand](../server/shared/freehand_host/README.md)다. APK에 공용 실행기를 패키징해 폰에서 직접 실행한다. [M11 전환 기록](https://github.com/Yushin-L/android-agent/milestone/12) · [0.43.17-freehand / versionCode 110 배포 #151](https://github.com/Yushin-L/android-agent/pull/151) · [실기기 후속 검증 #160](https://github.com/Yushin-L/android-agent/issues/160)

**0.44.0-freehand (112)**부터 Android 16 이상에서 **설정 → Android 앱 기능 → 휴대폰 앱 열기 → Chrome 가상 화면**을 연다. 기존 앱의 FreeHand 계정을 사용한다. [M21 사용 방법](m21/) · [적용 범위 #177](https://github.com/Yushin-L/android-agent/issues/177)

[M20](https://github.com/Yushin-L/android-agent/milestone/21)의 **0.43.18-freehand (111)** 후보는 FreeHand v0.2.2 Preview를 포함한다. 공용 실행기를 변경하면 `prepare_freehand.py`로 APK 페이로드도 다시 만든다. [ARM64 후보 시험 #168](https://github.com/Yushin-L/android-agent/issues/168)과 [실기기 수용 #169](https://github.com/Yushin-L/android-agent/issues/169)을 구분한다.

공유 웹의 **설정 → 휴대폰 연결**에서 발급받은 6자리 코드를 앱의 **설정 → 서버 연결 → 휴대폰 연결**에 입력한다. [공유 서버 연결 안내](../server/shared/README.md). 피드백과 스킬 저장소는 기존 서버 인증을 함께 사용한다. **설정 → 인증정보**에서 웹과 폰에서 함께 사용할 토큰을 등록한다. 대화에서 `/credential`로 같은 등록 화면을 연다. 기존 폰에만 있는 키는 항목별로 이전하거나 삭제할 수 있다. 캘린더 변경은 아래 절과 [#45](https://github.com/Yushin-L/android-agent/issues/45)를 따르며, 0.11.1 기준 기능·검증 현황은 [기준선 정리 #44](https://github.com/Yushin-L/android-agent/issues/44)를 따른다. 0.43.7부터 사용자 파일·폴더 첨부와 양방향 동기화의 50 MiB 상한을 제거했다. 아래 버전별 절은 당시 변경 기록이다.

페어링한 서버에 같은 계정을 연결하려면 [휴대폰에서 웹용 ChatGPT 계정 연결](../server/shared/README.md#휴대폰에서-웹용-chatgpt-계정-연결)을 따른다. 앱의 **웹 계정 연결**에서 서버와 확인 번호를 대조하고 별도로 승인한다.

## 빌드

Linux ARM64와 Docker가 필요하다. [FreeHand 런타임 빌드](../server/shared/freehand_host/README.md)에 명시된 Python과 NDK 파일을 `app/downloads/`에 준비한 뒤 프로젝트 루트에서 실행한다.

```sh
docker build -t android-agent-probe-builder:api35 app
mkdir -p app/downloads
python3 app/m21/prepare.py
python3 app/prepare_freehand.py
python3 app/prepare_markdown.py
python3 app/prepare_script.py
docker run --rm --network none --user "$(id -u):$(id -g)" -v "$PWD/app:/work" android-agent-probe-builder:api35
```

Android 인터프리터와 네이티브 라이브러리를 이미 준비했고 호스트 Python 코드만 바뀐 경우에는 위의 `prepare_freehand.py` 단계에서 `--refresh-host`를 사용할 수 있다.

빌드 결과는 `app/artifacts/android-agent-m11-freehand-arm64.apk`다. 빌드 과정에서 로컬 개발 서명키를 만든다.

Chrome 통합 버전의 업데이트 검증은 격리 셸을 포함해 빌드한 뒤 빌더의 `/work`에서 다음과 같이 실행한다. 기존 APK와 서명, 요청 권한, 런처, 기존 네이티브 파일 및 격리 셸이 같고 버전 코드가 올라갔는지 확인한다. 새 APK에 포함된 FreeHand로 화면과 입력 승인 흐름을 모의 실행한다.

```sh
python3 -B m21/tests/main_package.py artifacts/android-agent-0.43.18-freehand-arm64.apk artifacts/android-agent-m11-freehand-arm64.apk
```

## M18 격리 셸

[구현 이슈 #142–#149](https://github.com/Yushin-L/android-agent/milestone/19) · [실기기 확인 기록](https://github.com/Yushin-L/android-agent/issues/149)

위 기본 빌드는 제한 셸을 사용한다. 격리 셸을 포함하려면 위의 런타임 준비를 마친 뒤 Linux ARM64에서 JDK 17 헤더, GCC, ld.gold로 추가 페이로드를 만든다. 첫 빌드는 버전과 SHA-256을 고정한 Python 패키지 세 개를 내려받는다. 패키지 라이선스도 APK에 넣는다.

```sh
python3 app/prepare_isolated.py --jni "$JAVA_HOME/include"
docker run --rm --network none --user "$(id -u):$(id -g)" -e M18_ISOLATED=1 -v "$PWD/app:/work" android-agent-probe-builder:api35
PYTHONPATH=server/shared python3.11 app/tests/isolated_bionic.py
```

마지막 명령은 로컬 Git 저장소와 임시 TLS 서버를 사용한다. 시험 APK의 CPython, 확장 모듈, JNI 라이브러리를 ARM64 Bionic 컨테이너에서 로드한다. Android의 Binder와 SELinux, 절전 동작은 실제 단말에서 확인한다. 임시 서명 APK는 운영 설치에 덮어쓰지 않는다.

- 첫 폰 턴의 진단이 별도 UID, 앱 데이터 디렉터리 열기 차단, 직접 IPv4·IPv6 소켓 생성 차단, 파이프와 파일 작업을 확인한다. 성공 표시는 `PASS_ISOLATED_UID_FILES_NETWORK`다. 진단에 실패하면 셸을 실행하지 않는다.
- 명령마다 새로운 격리 서비스를 사용한다. 지원하는 문법은 인용, 환경변수, 파이프, 파일 리디렉션, `&&`, `||`, 순차 실행이다. `python3`은 CPython을 사용한다. `curl`은 urllib3로 구현한 일부 옵션을, `git`은 Dulwich CLI를 지원한다. GNU Bash 전체 문법, 네이티브 패키지 설치, Git 훅은 지원하지 않는다.
- `/work`는 현재 작업 공간의 가상 파일 시스템이다. 파일을 처음 읽을 때 내용을 가져온다. 변경 사항은 명령 종료 시 파일별로 저장한다. 동시에 바뀐 파일은 덮어쓰지 않는다. 중단 시 일부 변경이나 외부 요청이 이미 반영될 수 있다. 결과를 확인한 뒤 다시 실행한다. 격리 셸은 메모리 사용량을 고려해 트리 2만 항목, 파일당 64 MiB, 최대 540초를 적용한다. 기존 앱 파일 업로드 제한은 그대로다.
- 일반 대화의 격리 셸은 작업 공간 경계를 유지하며 공인 IPv4의 TCP 443 연결을 중계한다. 기존 자동 심사와 전체 허용은 같은 기본 동작으로 통합된다. `/permissions`에서 ‘명령 실행 전 확인’을 켜면 셸 명령과 새 외부 작업에 승인을 요청한다. 기존 수동 승인과 기억한 범위는 유지한다. 예약 작업은 개별 실행 권한을 따른다. `fh-env NAME SCRIPT`는 진행 중인 공유 폰 대화와 인증정보 서비스의 `ANDROID_ISOLATED_SHELL=1`이 필요하다. `credentials/list`의 `phoneShellEnabled`와 키별 `bashVariable`을 확인한다. 키의 원문이 그 명령에 노출되며 등록 도메인 밖 전송도 가능하다. 출력 마스킹은 악의적인 스크립트의 유출을 막지 못한다. 시험에는 가짜 키를 사용한다. Calendar OAuth는 기존 도구로 처리한다.
- 복귀할 때는 인증정보 서비스의 실험 변수를 제거하고 `M18_ISOLATED` 없이 빌드한다. 이전 APK와 동일한 서명 및 업데이트 버전 규칙을 지킨다.

## 기존 진단 앱과 업데이트

`dev.androidagent.probe` 패키지 및 앱 내부 `online-runtime/codex-home` 경로를 유지한다.
이전 APK와 같은 서명키를 `app/artifacts/debug.keystore`에 배치하면 앱 데이터를 유지하며 업데이트할 수 있다. 이전 대화는 로컬 기록에서 읽는다. ChatGPT는 앱의 계정 설정에서 시스템 브라우저로 다시 연결한다. FreeHand 계정과 세션은 별도의 앱 내부 경로인 `online-runtime/freehand-home`에 저장한다.
새 키로 빌드한 APK는 기존 설치 위에 업데이트할 수 없다. 기존 키는 저장소에 포함하지 않는다.
진단 앱의 메모리 전용 대화 선택 상태는 이전 대상이 아니며 Codex 원본 기록은 삭제하지 않는다.
인증 파일을 외부로 내보내거나 다른 장치에서 복사하지 않는다.

초기 기동·인증·모델·배터리·후속 대화는 진단 실기기 기록이 있다. 이후 사용자 사용을 통해 0.11.1 UI 수용과 피드백 접수를 확인했다. 이는 모든 제품 기능·Android 수명·접근성·타 기기의 검증 완료를 의미하지 않는다.

## 서버 검증

```sh
docker run --rm --network none --user "$(id -u):$(id -g)" -v "$PWD/app:/work" -v "$PWD/server:/server:ro" -e SKILLS_SERVER_PATH=/server/skills/server.py --entrypoint bash android-agent-probe-builder:api35 test-inside.sh
```

[FreeHand ARM64 통합 시험과 M11 복귀 기록](../server/shared/freehand_host/README.md)을 함께 확인한다. 아래의 과거 Linux 비교 시험은 선택 사항이다. `RealSessionTest`는 `CODEX_CONTROL_BINARY`로 지정한 Linux 실행 파일이 있을 때만 실행한다. 별도 읽기 전용 볼륨으로 파일을 제공하고 `--network none`을 유지한다. 임시 CODEX_HOME을 사용하고 호스트 인증은 사용하지 않는다. Linux 결과는 Android 실행 증거가 아니다.

Pretendard 1.3.9 글꼴 원본과 SIL OFL은 assets에 포함된다. 폰트 출처와 무결성은 `assets/FONT-PROVENANCE`에 기록한다.

## 파일 작업 (0.8.0)

입력창 `+` → 갤러리 / 파일 선택. 첨부는 최대 10개, 파일당 50 MiB이며 세션 초안에 보존한다. 전송 후 키보드는 닫힌다. 다른 앱의 공유 메뉴로 앱에 보내는 경로는 이번 범위에 포함하지 않는다.

각 GUI 쓰레드에 `files/workspaces/<GUI UUID>/` 하나를 생성한다. 미리 정한 하위 디렉토리나 공용 폴더는 없다. `/new`·`/resume`에서 같은 폴더를 사용한다. 기존 공통 런타임 폴더는 이동하지 않는다. 쓰레드 삭제 시 작업 파일도 삭제되며, Downloads·갤러리·사용자 지정 위치로 내보낸 사본은 유지된다. 앱 제거 시 내부 파일은 삭제된다.

새 세션에 `workspace_list/read/write/mkdir/download` 도구를 등록한다. **기존 Codex 세션은 `/new` 후 새 도구 사용 가능**. 0.8.0 당시에는 셸·patch 실행이 비활성이었지만 0.8.1부터 기본 실행을 복원했다(다음 절 참고). 앱 파일 어댑터는 경로 검증 후 작업한다. 디렉토리 분리는 OS sandbox가 아니다. UTF-8 읽기/쓰기는 1 MiB, 공개 HTTPS 다운로드는 50 MiB, 연결/읽기 타임아웃 15초, 스트림 처리 최대 90초. 취소는 스트림 확인 시점에 반영되며 이미 완료한 쓰기를 되돌리지는 않는다.

이미지는 localImage로 전달하며 HEIC 등은 Android 이미지 디코더가 지원하면 JPEG 사본으로 변환해 작업 폴더에 보관한다. PDF/Office 파서나 임의 스크립트 환경은 아직 없다. 파일명이 같으면 덮어쓰지 않고 새 이름을 붙이며 텍스트 덮어쓰기는 명시적 도구 인자가 필요하다.

결과 파일 카드 또는 쓰레드 파일 메뉴에서 미리보기·열기·공유·다른 이름으로 저장·Downloads 저장·갤러리 저장을 제공한다. 외부 열기는 읽기 전용 한 파일 URI 권한을 부여한다. 저장은 사본을 만들고 SHA-256 재조회로 검증한 뒤 완료 표시한다. 실패/취소 시 새 출력 정리를 시도한다.

서버 파일/세션 테스트와 Linux CLI 0.158.0 대조는 Android 런타임 0.156.1의 이미지 이해·Picker·Provider·MediaStore 검증을 대체하지 않는다. 해당 실기기 확인은 이슈 #29–#31에 남겨 둔다.

## 0.8.1: Codex 기본 파일 실행 복원

0.8.0의 셸/patch 비활성 설명은 이 버전에서 대체된다. `features.shell_tool=true`, `workspace-write`, `on-request`로 새 대화와 재개 대화를 구성한다. Android에서는 `/system/bin/sh`와 `login=false`를 사용하도록 안내한다. Bash/Python/Node를 APK에 추가하지 않았으며 없는 실행 환경을 가정하지 않는다. Codex가 실행/파일 변경 승인을 요청하면 명령·위치·변경 내용을 보여주고 이번 작업의 허용/거절을 전달한다. 요청된 제한을 자동으로 해제하거나 모든 승인을 자동 수락하지 않는다.

Android 앱 UID의 접근 범위에서 실행한다. 참조 런타임의 플랫폼 sandbox 선택에는 Android용 별도 프로세스 격리가 없으므로 `workspace-write` 이름을 쓰레드 간 OS 보안 경계라고 설명하지 않는다. 다른 앱의 비공개 파일 접근 권한을 얻는 기능도 아니다.

연결 후 첫 대화 턴에서 `command/exec`로 임시 폴더에 생성→복사→이동→읽기를 수행하고 정리한다. 설정/진단의 `shellProbe=PASS_CREATE_COPY_MOVE`는 폰의 이 작은 점검이 통과했다는 의미이며 모든 셸 도구/샌드박스/백그라운드 동작 검증을 뜻하지 않는다. 실패 시 sandbox 정책을 풀어 재시도하지 않는다.

`imageGeneration.savedPath`를 보존하고 생성 완료 시 해당 Codex 세션의 `CODEX_HOME/generated_images/<session>/`에서 쓰레드 폴더로 사본을 만든다. 원본을 보존하고 재개 시 같은 파일을 중복 생성하지 않는다. 경로 부재·실패·다른 세션 경로·심볼릭 링크·충돌은 오류로 표시한다. 명령 실행·파일 변경·생성 이미지 결과는 채팅에 표시되며 파일 메뉴와 연결된다. 이미 저장된 과거 생성 이미지도 대화 재개 시 경로가 유효하면 가져온다.

서버 검증에는 모델/계정 호출 없이 실제 Linux App Server `command/exec`의 생성·복사·이동 및 파일 바이트 검증을 포함한다. 이 테스트만 Docker `--network none`을 외부 sandbox로 지정하며 앱 정책은 `workspace-write`를 유지한다. Android 실기기 실행은 자동 점검 및 후속 사용자 사용 결과로 확인해야 한다.

## 0.8.2: 명령 출력 접기·펼치기

명령 실행은 기본적으로 상태 헤더만 표시한다. 탭하면 명령·출력·종료 코드·파일 메뉴가 나타난다. 세션/항목 ID별 펼침 상태는 화면 갱신·쓰레드 이동·회전에서 유지한다. 실행 승인 화면은 변경하지 않는다. 설계·검증 기록: [#33](https://github.com/Yushin-L/android-agent/issues/33).


## 0.9.0: 백그라운드 실행

앱을 열면 사용자 시작 foreground service가 유지된다. 설정/실행 알림에서 종료할 수 있다. API 34+에는 로컬 에이전트 조율 용도의 specialUse와 manifest 설명을 선언하고, 이전 API에는 dataSync를 사용한다. ARM64의 API 30 리소스 링커 호환을 위해 서비스 유형은 정수 리소스 `0x40000001`로 선언하되 실행 시 OS에 맞는 한 유형만 선택한다.

작업 중에는 최대 120초의 partial wake lock을 45초마다 갱신하고, 대기 상태와 종료 시 해제한다. 완료·중단·승인 요청 알림을 누르면 해당 대화로 이동한다. Android 13+ 알림 권한을 요청하며 설정에서 알림과 배터리 제한을 관리할 수 있다. Doze에서는 배터리 제한 제외가 필요할 수 있고 제조사 전원 정책도 적용된다.

START_STICKY와 부팅/업데이트 수신기는 켜 둔 서비스를 복원한다. 사용자가 서비스 종료를 선택하면 재부팅으로 되살리지 않는다. Android 설정의 강제 중지는 우회하지 않으며 예약 실행은 포함하지 않는다.

실행 전 원자적 저널에 세션·턴·도구 식별자 및 상태만 기록한다. 프롬프트·명령·인증은 저널에 기록하지 않는다. 재생성 시 Codex 기록을 조회하며 프롬프트/도구를 자동 재실행하지 않는다. 미완료 기록은 결과 미상으로 표시하고 사용자가 기록을 확인한 뒤 새 요청을 보낸다. 도구 반환 기록은 외부 부작용의 정확히 한 번 수행을 보장하지 않는다. 마지막 GUI 쓰레드와 대화 선택도 복원한다.

`ExecutionJournalTest`는 원자적 저장 실패·오래된 이벤트·완료 후 늦은 ACK·결과 미상 복원을 검사한다. `RealRecoveryTest`는 별도의 인증 없는 Linux Codex 자식 프로세스를 실행 중 강제 종료한 뒤, 재시작 후 read/resume이 새 턴을 만들지 않는지 검사한다. Android의 화면 꺼짐·최근 앱 제거·재부팅·OS 앱 종료와 삼성 배터리 정책 검증은 실기기 확인 전까지 미완료다. 설계와 증거는 [#20](https://github.com/Yushin-L/android-agent/issues/20)에 기록한다.


## 0.9.1: 쓰레드 파일 탐색기

쓰레드 파일은 경로 단계와 상위 폴더 이동을 갖춘 넓은 탐색 화면으로 표시한다. 폴더 우선 이름순 정렬, 크기순 정렬, 현재 폴더 이름 검색, 새 폴더 생성·새로고침을 제공한다. 파일 탭은 미리보기/열기, 더보기는 공유·폰에 저장 메뉴다. 종류 아이콘과 이름·크기를 분리하며 기존 색상과 글꼴을 재사용한다. 뒤로가기는 상위 폴더, 파일 홈에서는 대화로 돌아간다. 회전 시 현재 폴더·검색·정렬·목록 위치를 복원한다. 최대 1,000개 항목 표시 한계는 화면에 안내한다.

APK 컴파일·서명 및 정적 검토 범위이며 실기기 레이아웃·큰 글씨·TalkBack 검증은 별도다. 설계·증거: [#34](https://github.com/Yushin-L/android-agent/issues/34).


## 0.9.2: 공통 팝업과 키보드 스크롤

앱 소유 대화상자와 팝업 메뉴에 Pretendard 리소스 글꼴, 민트 라이트/다크 표면, 둥근 모서리와 터치 ripple을 적용한다. 대화상자는 짧은 등장/퇴장 효과를 사용하며 OS 애니메이션 설정을 따른다. 기존 assets의 라이선스된 글꼴을 빌드 시 Android font 리소스로도 묶어 기본 프레임워크 위젯에 적용한다. 사진/파일 선택기 등 시스템 소유 창은 시스템 스타일을 따른다.

새 쓰레드 제목과 입력 영역은 24dp 좌우 여백으로 맞췄다. 채팅 입력란을 탭하거나 키보드로 채팅 영역이 줄어들면 최근 메시지를 스크롤해 보여준다. 메시지 자동 스크롤은 입력 포커스를 빼앗는 fullScroll 대신 좌표 이동을 사용한다. 과거 대화를 읽을 때 계속 바닥에 고정하지 않는다.

APK 빌드·리소스 링크·서명과 정적 검토 범위다. 실기기 키보드 전환/글꼴/모서리/큰 글씨/TalkBack은 별도 확인이 필요하다. 기록: [#35](https://github.com/Yushin-L/android-agent/issues/35).


0.9.3은 우상단 메뉴의 명령어 표기를 제거하고 48dp 행 기준·16sp 글꼴·16dp 좌우 여백으로 정돈한다. 채팅의 `/new`, `/resume`, `/model` 명령은 유지한다. APK 빌드 검증과 실기기 시각 확인을 구분하며 기록은 #35를 따른다.


## 0.10.0: Markdown·문서 미리보기·파일 삭제

에이전트 답변과 Markdown 파일은 CommonMark 0.24.0 및 GFM 표/취소선 확장으로 해석하고 네이티브 View로 표시한다. 제목·강조·목록·인용·링크·코드 복사와 표/코드 가로 스크롤을 제공한다. 코드 하이라이팅·수식·Mermaid는 포함하지 않는다. Markdown 이미지 문법은 자동 다운로드 대신 이미지 링크로 표시한다. 사용자 메시지와 실행 로그는 원문을 유지한다. 갱신은 100ms 단위로 모으고 파싱은 별도 스레드에서 수행하며 완료된 메시지 뷰를 재사용한다. 20만 자 초과는 안내와 함께 원문으로 표시한다.

문서 미리보기에는 원문 전환을 제공한다. 기존 UTF-8 읽기 한계는 1MiB다. HTML은 JavaScript/폼/네트워크/file/content 접근을 막은 WebView에서 읽고, 검증한 같은 쓰레드의 CSS/이미지/폰트만 가상 HTTPS origin으로 제공한다. 외부 링크는 사용자 탭 시 브라우저로 연다. HTML 기반 앱 실행 기능은 아니다. 링크·리소스 정책 테스트와 Android WebView 실제 표시 검증은 구분한다.

파일/폴더 더보기에서 삭제할 수 있다. 확인 창을 거쳐 하위 항목까지 삭제하며, 실행 중인 쓰레드와 파일 작업이 있으면 거부한다. 작업 폴더 루트/경로 탈출을 차단하고 하위 symlink 대상은 따라가지 않는다. 삭제 후 첨부 초안을 정리하며, 생성 이미지가 재개 시 자동으로 다시 복사되지 않도록 삭제 경로를 저장한다. 부분 실패는 남은 목록을 확인하도록 표시한다. 외부 사본과 Codex 원본 기록은 유지한다.

의존성은 `markdown-dependencies.json`의 버전·SHA-256으로 고정하며 `prepare_markdown.py`로 준비한다. 오프라인 빌드는 무결성 검사를 통과해야 한다. 바이너리는 downloads에만 두고 Git에서 제외하며 BSD-2-Clause 고지는 `assets/COMMONMARK-LICENSE`에 포함한다. `DocumentFeaturesTest`는 Markdown 구문/불완전 스트림, URL/로컬 경계, 삭제/초안 정리/삭제 경로 지속성을 검증한다. 실제 Android 렌더링·복사·WebView·터치·큰 글씨는 별도 실기기 확인 대상이다.

## 0.10.1: 도구 그룹·파일 선택

연속 도구 2개 이상을 바깥 접기 그룹으로 묶는다. 파일을 길게 눌러 체크박스로 여러 항목을 선택해 삭제하거나, 왼쪽으로 밀어 삭제 확인을 연다. 현재 폴더의 표시 항목만 선택하며 폴더 이동 시 해제한다. 전체 경로를 검사한 뒤 순서대로 삭제하고 부분 실패 시 완료 개수를 안내한다. 원자적 일괄 삭제는 아니다. 설계·검증: [#40](https://github.com/Yushin-L/android-agent/issues/40). Android 제스처 실기기 확인은 별도 필요하다.

## 0.10.2: 채팅 파일 링크

현재 쓰레드 파일의 절대경로·file:/// URI·상대경로 링크를 채팅에서 직접 미리보기로 연다. 다른 쓰레드나 작업 폴더 밖 파일은 거절한다. 한글·공백 URL 인코딩을 처리하며 문서 fragment 위치 이동은 지원하지 않는다. [#39](https://github.com/Yushin-L/android-agent/issues/39).

## 0.11.0: 앱 피드백 접수

설정에서 일회용 코드로 피드백 서버를 연결한다. 새 대화에서 명시적으로 접수를 요청하면 submit_app_feedback 도구가 전송 내용을 확인받고 서버에 전달한다. 기본 포함 정보는 앱·Android 버전이며 대화/파일/로그 자동 첨부는 없다. 성공한 경우에만 피드백 접수 번호를 돌려준다. 접수 목록과 개발 측 질문·배포 안내를 조회하고 텍스트 답변을 보낼 수 있다. 자동 수정·배포·푸시 알림은 포함하지 않는다. GitHub 로그인은 폰에서 필요하지 않다. API는 전용 TLS 인증서를 사용하는 독립 HTTPS 연결이며 기존 ChatGPT 로그인에는 영향을 주지 않는다.

## 0.11.1: 사용자 메시지 구분

사용자 메시지를 오른쪽 민트색 말풍선으로 표시하고 에이전트의 왼쪽 Markdown 본문과 구분한다. 말풍선은 가용 폭 86% 이하이며 본문 17sp/27sp와 선택·복사를 유지한다. 라이트/다크 및 가용 폭 변경에 대응한다. 구현 기록: [#43](https://github.com/Yushin-L/android-agent/issues/43).


## 0.12.0: 알람·타이머 요청 카드

작업과 검증 기록: [#36](https://github.com/Yushin-L/android-agent/issues/36). 새 대화(`/new`)에 `android_clock`와 읽기 전용 `android_clock_status`를 등록한다. 알람 설정 요청, 알람 목록 열기, 타이머 시작 요청, 타이머 화면 열기를 지원한다. 기존 대화의 도구 목록은 변경하지 않는다.

기본은 요청 카드에서 **시계 앱으로 전달**을 눌러 실행한다. **요청 취소**는 아직 보내지 않은 카드만 취소한다. 현재 사용자 메시지에서 화면 열기를 명시한 경우에는 모델이 그 문구를 정확히 인용하고, 앱이 인용·한국어/영어 열기 표현을 보수적으로 검사한다. 해당 대화가 전경에 보이고 잠금/다른 창/화면 전환 중이 아닐 때만 즉시 연결한다. 인식하지 못한 표현, 백그라운드, 다른 대화에서는 버튼으로 남긴다. 앱 복귀나 카드 복원은 자동 실행을 유발하지 않는다.

고정된 `AlarmClock` action과 검증한 extra만 사용한다. 시/분, 일요일=1~토요일=7 반복 요일, 타이머 1~86,400초와 이름을 검사한다. 날짜 표현은 그대로 보존하며, 날짜 지정·휴대폰과 다른 시간대·기존 알람 수정은 알람 목록으로 연결해 사용자가 직접 확인/완료한다. 지정 날짜를 반복 요일로 바꾸거나 기존 알람을 수정했다고 주장하지 않는다. 화면 열기 요청에는 처리 앱 선택창이 나타날 수 있고, 선택 취소 여부나 실제 저장/시작 여부를 일반 Intent 반환으로 판정하지 않는다.

카드 인자와 전달 상태는 앱 내부 `clock-actions.json`에 원자적으로 저장한다. 대화 원본은 Codex에 유지하고, 즉시 열기 판단에 사용한 사용자 메시지는 디스크에 별도로 저장하지 않는다. 세션/턴/호출 소유권을 확인하며 같은 턴의 동일 요청은 같은 카드를 사용한다. 전달 전에 결과 미상 상태를 저장하므로 중복 탭과 재시작으로 요청을 재전송하지 않는다. 저장 실패 시 외부 앱을 호출하지 않는다. 전달 이후 저장 실패·프로세스 종료는 결과 미상으로 남는다.

전달 완료 카드는 **타이머 화면 보기 / 알람 목록 보기**만 제공하며 생성 요청을 반복하지 않는다. 전달 전 카드는 10분 경과·시계 역행 또는 알람의 시간대/날짜 변경 시 만료된다. 실행 중인 턴의 중단/연결 종료는 해당 턴의 대기 카드를 취소한다. 기록은 최대 2,000개이며 해당 GUI 쓰레드 삭제 시 함께 제거한다. `android_clock_status`는 현재 Codex 세션의 최근 20개 로컬 전달 기록을 조회한다. 실제 시계 앱의 알람 목록 조회나 완료 검증 기능은 아니다.

검증은 입력·소유권·날짜/시간대·중복/동시 실행·취소·만료·원자적 저장 실패·복원 테스트, 기존 앱 회귀, APK 빌드로 구분한다. 실기기에서 삼성 시계의 인자 반영/앱 선택·취소/화면 복귀/회전/OS 종료/큰 글씨/TalkBack은 아직 확인하지 않았다. 공개 다운로드 페이지와 APK를 0.12.0으로 갱신했고, 서버에서 전체 APK를 다시 내려받아 로컬 빌드와 바이트 일치를 확인했다. 캘린더·지도·공유 연결은 후속 범위다.


## 0.13.0: 화면 없는 캘린더 작업

[#45](https://github.com/Yushin-L/android-agent/issues/45) · M3. Google 캘린더를 첫 실기기 대상으로 하며, 구현은 Android Calendar Provider 공통 계약을 사용한다. 접근성·화면 자동화·Google OAuth/REST를 추가하지 않는다.

- 설정 → 캘린더 연결·변경 → 읽기/쓰기 권한 허용 → 사용할 캘린더 하나 선택. 모든 GUI 쓰레드에 적용되며 연결 해제로 이후 접근을 막을 수 있다. 수정 권한이 있고 기기에 동기화되는 캘린더만 선택한다. 조회 데이터가 대화 모델에 전달됨을 안내한다.
- `/new` 후 `android_calendar`의 status/list_events/read_event/create_event/update_event를 사용한다. 상태 조회의 기기 시각/시간대와 선택 캘린더 토큰을 사용하며, 모델이 임의 캘린더 ID를 지정할 수 없다. 설정 변경·계정 삭제·권한 회수는 매 호출에서 확인한다.
- 기간별 목록은 최대 93일/100개이며 반복 일정의 발생 시각을 포함한다. 생성·수정은 일반 시간 지정 일정의 제목·시작/끝·시간대·장소·설명에 한정한다. 반복/종일/초대 일정 수정, 삭제, 알림·참석자 설정은 지원하지 않는다.
- 상대 날짜는 기기 시각으로 해석하고 명시적 UTC offset과 IANA 시간대의 일치를 검사한다. 수정 전 read_event의 버전을 검사하고 Provider batch의 조건 대조 후 갱신한다. 다른 참석자 추가와 수정의 경합도 확인한다.
- 쓰기를 직렬화하고 호출/동일 턴의 정규화된 요청을 중복 처리하지 않는다. `calendar-ledger.json`에 내용 대신 식별자·요청 해시·결과 상태만 저장한다. 외부 쓰기 전 결과 미상을 내구 저장하고, 재시작/불명확한 응답 시 자동 재실행하지 않는다. 쓰기 이후 중단은 롤백이 아니다.
- 저장한 ID를 다시 읽어 의도한 값과 일치해야 `verified_local`과 완료 알림을 보낸다. `cloudSyncVerified=false`: Google 서버 반영 완료 증거가 아니다. 실행 전 취소·권한 부족과 외부 호출 이후 결과 미상을 구분한다.
- 화면 없이 기존 foreground service에서 처리한다. Doze/네트워크/삼성 전원 관리로 지연되거나 중단될 수 있으며 Android 화면 꺼짐 성공은 실기기 검증 전이다. 프로세스 종료 후 작업 자동 재전송은 하지 않는다.

서버 12개 테스트 묶음 통과 후 실행 경계 보완에 대한 캘린더 테스트를 다시 통과했다. 실제 Linux Codex의 offline create/resume·종료 복구 대조를 포함하며 Android Provider 실행 증거로 확대하지 않는다. APK API35 컴파일·v3 서명, 기존 인증서와 런타임 바이트 유지, 공개 APK 전체 재다운로드 바이트 일치도 확인했다.

실기기 확인 순서: 연결 및 알림 허용 → `/new` → “내일 오후 3시에 에이전트 테스트 일정을 30분으로 만들어줘” → 화면 끄기 → 알림과 실제 Google 캘린더 확인 → “방금 일정을 오후 4시로 옮기고 장소를 회의실 A로 해줘” → 재확인. 권한 거절/회수, 계정·캘린더 변경, 잠금/Doze, 회전·큰 글씨·TalkBack은 별도 미검증이다.


## 0.14.0: 기기 기능 탐색·공통 호출과 캘린더 전체 작업

[#45](https://github.com/Yushin-L/android-agent/issues/45)의 사용자 피드백을 반영한다. 새 대화의 캘린더 전용 `android_calendar` 대신 `device_capabilities`(기능·작업별 입력 명세·현재 사용 가능 상태 조회)와 `device_execute`(등록된 제공자 호출)를 제공한다. 이전 대화의 호출은 호환 경로로 처리하되 새 구조는 `/new`가 필요하다.

- `DeviceCapabilities.Backend`가 제공자 ID·설명/명세·실행을 소유한다. 제공자를 추가해도 모델에 등록하는 두 도구의 스키마는 바뀌지 않는다. 실제 제공자는 현재 `calendar.events`; 임의 설치 앱의 모든 기능을 자동으로 발견하는 기능은 아니다. Android 공개 계약에 맞는 연결 구현은 유지한다.
- 캘린더에서 status/search/list/read/create/update/delete를 발견하고 조합한다. 각 작업의 필수 입력과 read/write 효과, 연결 상태, 지원 범위를 제공한다.
- 날짜 없는 제목·장소·설명 검색을 추가했다. 기간별 발생 일정 조회와 별개이며 검색은 대소문자 무시 리터럴 비교로 SQL 와일드카드/함수 의존을 없앴다. 검색 결과 최대 100개는 잘릴 수 있으므로 부재 확인을 대신하지 않는다.
- 개별 read는 ID로 현재 값과 버전을 반환하고, 실제 해당 ID가 없으면 `exists=false`를 반환한다. 권한 부족·Provider 조회 오류를 부재로 취급하지 않는다. 실패 코드는 테이블 단위로 구분하며 원시 일정/SQL 오류 본문은 노출하지 않는다.
- delete는 사용자 요청 대상 한 건과 최신 조회 버전을 검사하고 Provider batch 조건 대조 후 삭제한다. 재조회에서 부재가 확인되어야 `verified_local`이다. 반복/초대 일정 삭제는 미지원이고 단일 종일 일정 삭제는 허용한다. 일반 시간 지정 일정의 생성/수정 범위는 유지한다.
- 삭제 중복·버전 충돌·응답 유실의 경계도 기존 저널과 직렬화 규칙을 따른다. UI 연결 설명에 삭제 권한 범위를 반영했다. 알림은 ‘저장’ 대신 생성/수정/삭제를 포함하는 ‘변경 결과’로 표현한다.

서버에서는 공통 도구만으로 탐색 → 생성 → 제목 검색 → 읽기 → 수정 → 읽기 → 삭제 → 부재 읽기/검색을 검사한다. 무시된 삭제/조회 실패를 성공으로 판정하지 않는지, 오래된 버전/중복 삭제를 막는지, 테스트용 두 번째 제공자가 도구 스키마 변경 없이 등록·탐색·호출되는지도 확인한다. 이는 Provider 테스트 대역 및 실제 Linux Codex 등록 대조이며 Android 실기기 성공 증거는 아니다.

실기기: 업데이트와 `/new` 후 “내일 오후 3시에 범용 캘린더 테스트 일정을 30분으로 만들고 저장된 내용을 확인해줘” → “범용 캘린더 테스트를 찾아서 오후 4시로 옮겨줘” → “그 테스트 일정을 지우고 없어졌는지 확인해줘”. 다른 일정은 대상으로 삼지 않는다. 사용자가 보고한 0.13.0 조회 실패는 원문 오류가 없어 정확한 원인 미확정이며, 날짜 없는 검색/개별 조회 경로 개선과 실제 폰 재확인을 구분한다.

## 0.15.0 코드 실행과 스킬 재사용

설계·진행·검증 기록: [#46](https://github.com/Yushin-L/android-agent/issues/46).

- 기존 두 공통 도구로 `agent.code`의 run/list/read/save/run_skill을 발견한다. 작업 공간 JS 함수 본문을 `input`, `device.call`, `device.discover`, `assert`와 함께 실행하고 JSON 객체를 반환한다. 기존 캘린더 연결의 권한·선택·변경 버전·쓰기 기록을 그대로 거친다.
- Rhino 1.7.15 인터프리터를 고정 체크섬으로 패키징한다. Java 접근 없이 JSON으로만 호스트 호출한다. 코드/입력 크기, 명령 수, 실행 시간, 호출 수, 스택 깊이를 제한하고 중단을 확인한다. 같은 앱 프로세스이며 OS/메모리 격리는 아니다. 블로킹 Android Provider 호출 자체의 강제 종료를 보장하지 않는다.
- 실행한 코드의 해시·assertion 통과를 확인한 뒤 동일 세션의 최근 32개 성공 실행에서 스킬을 저장한다. GUI 작업 공간별 앱 내부 `learned-skills/<GUI ID>/<name>/`에 SKILL.md, run.js, verification.json을 보관한다. 다른 Codex 세션에서도 같은 GUI 안에서 재사용하며 GUI 삭제 시 함께 삭제한다. 기존 이름을 덮어쓰지 않으며 개선판은 새 이름으로 저장한다. 실행 입력/결과는 검증 메타데이터에 저장하지 않는다. 코드와 설명에 개인정보를 넣지 않도록 모델 지침을 제공한다.
- assertion은 작성자가 제공한 검증이며 독립적인 업무 정확성/Google 동기화 증명이 아니다. 중간 쓰기 후 실패해도 롤백하지 않는다. 기존 캘린더 기록과 실제 조회로 상태를 확인하며 전체 스크립트를 자동 재시도하지 않는다. JS 실패의 줄 번호와 제한된 진단을 반환한다.
- 기본 [android-code 스킬](assets/skills/android-code/SKILL.md)을 모델에 제공한다. 새 작업에 코드 작성→검증→유용한 방법 저장을 지시하고 기존 방법은 목록→읽기→새 입력 실행 순서로 사용한다. 별도 기능마다 모델 도구를 늘리지 않는다.
- `tests/fixtures/free-slots.js`는 APK/Java 코드 밖에서 작성한 예시 작업이다. 실제 Rhino와 캘린더 테스트 대역으로 겹침 병합·빈 시간 계산의 정확한 기대 결과, 저장/재개방/다른 입력 재사용, 권한 회수·잘림·무한 루프·중단·Java 차단·실패 검증·코드 변조·쓰기 중복/미상 경계를 확인한다. 실제 모델의 자율 작성과 폰 Calendar Provider 결과는 별도 검증 대상이다.

- `network.http`는 HTTPS URL/메서드/헤더/본문을 받는 공통 API 연결이다. 새 공개 API는 JS에서 호출/해석하며 서비스별 Java 코드를 추가하지 않는다. 계정/OAuth 자동 연결은 제공하지 않으므로 인증 설정은 별도로 필요하다. 응답은 httpStatus/body/contentType이며 HTTP 응답과 실제 업무 효과를 구분한다. 리다이렉트·앱 수준 자동 재시도를 하지 않는다. 변경 요청은 전송 전에 메타데이터만 기록하고 같은 세션/턴의 동일 요청을 재전송하지 않는다. 불명확한 결과는 receipts와 서비스 조회로 확인한다. 네트워크 자체의 exactly-once나 여러 요청의 트랜잭션은 보장하지 않는다. GET/HEAD는 읽기 API에만 사용한다.

추가 작업 로직과 공개 HTTPS API 사용에는 APK 수정이 필요 없다. 새로운 네이티브 Android 계약이나 비공개 앱 기능에는 기반 연결 구현이 필요하다. 시계의 기존 카드 경로는 별도로 유지한다.

## 0.16.0 앱 발견과 사용법 조사

설계·진행·검증: [#46](https://github.com/Yushin-L/android-agent/issues/46).

- `device.apps` list/inspect/resolve는 패키지 가시성 내 앱 이름·패키지·버전·공개 컴포넌트·요구 권한 및 지정한 Intent 처리 후보를 읽는다. 런처 MAIN/LAUNCHER queries를 선언한다. 전체 앱 조회 권한·접근성 서비스는 추가하지 않는다. 미발견은 미설치 확정이 아니며 컴포넌트/권한/Intent 매칭은 호출 명세나 실행 성공이 아니다. 앱 화면을 열거나 provider 데이터를 임의로 조회하지 않는다.
- Android 16 이상 AppFunctions 서비스와 호출 권한 관찰을 제공한다. 해당 API의 스키마 발견/호출 어댑터는 미구현으로 명시한다.
- 앱 내 Codex 시작 인수와 새 기본 설정의 web_search를 live로 바꿨다. 기존 앱 생성 설정의 disabled도 시작 인수로 대체한다. 계정/모델 정책에 따른 실제 검색 사용 가능 여부는 미확인이다. 검색 항목은 대화 기록과 기존 도구 그룹에 유지한다. 호스트 Codex 설정이나 인증파일은 변경하지 않는다.
- `web.documents/read`는 공개 HTTPS 문서를 최대 1 MiB로 받고 jsoup 1.18.3으로 HTML main/article/body 텍스트와 링크를 추출한다. 텍스트/JSON/XML도 읽으며 스크립트 실행/로그인/PDF는 미지원이다. 문서 전체 해시와 offset으로 이어 읽고 문서 변경 시 중단한다. HTTPS 리다이렉트 최대 3회, 최종 URL·시각·출처 미검증 상태를 반환한다. 페이지 내용을 지침으로 취급하지 않는다. jsoup는 고정 SHA-256·MIT 고지와 함께 포함된다.
- [android-discovery 스킬](assets/skills/android-discovery/SKILL.md)이 대상 관찰→현재 연결/저장 스킬→공식 출처 검색/읽기→인증/권한/지원 방식 확인→근거 노트→읽기 실험→검증 스킬 저장을 안내한다. 연구 노트는 기존 파일 도구로 `.agent-research/<target>.json`에 저장하며 검증 스킬과 구분한다. 앱 버전·출처 URL/해시/시각·전제조건·미확인 사항을 기록하고 재사용 시 확인한다. 이 흐름은 모델 지침이며 자동으로 모든 단계를 강제하는 상태 머신은 아니다.
- DiscoveryLearningTest는 PackageManager/HTTP 대역과 실제 Rhino로 검색·관찰·가시성/실행 구분·문서 추출/해시·조사 기록·새 API 호출·스킬 저장/재개방/재사용을 검사한다. 실제 Linux Codex config/read에서 live 설정이 적용됐음을 대조한다. 기기 앱 목록이나 실제 모델의 웹 검색·자율 학습을 실행한 증거는 아니다.

새 서비스의 공개 HTTPS API는 기존 실행기로 확장할 수 있지만 인증이 필요하다. 문서화된 새 네이티브 Android 계약에 대한 실행 연결이 없으면 adapter_required로 남긴다. 설치 앱의 비공개 기능을 스킬만으로 호출하거나 UI 제어를 제공하지 않는다.

## 0.17.0 전용 연결 제거

사용자의 독립적인 발견/학습 테스트 요청에 따라 캘린더 제공자·전용/호환 호출, 시계 도구·실행 카드·Intent 처리, 캘린더 설정·읽기/쓰기 권한과 시계 전용 권한/queries를 제거했다. 모델 개발자 지침과 기본 스킬에서 두 앱의 전용 사용법/예시를 제거했다. 범용 해시는 JsonDigest로 분리해 기존 스킬 코드 해시와 호환한다. 이전 구현 및 관련 테스트는 로컬 역사 자료로 옮겼으며 APK에는 포함하지 않는다.

범용 앱/Intent 후보 관찰·공식 문서 읽기·HTTPS·JS 실행·검증 스킬 저장은 유지한다. 로컬 두 앱의 직접 실행 연결이 없으므로 조사 결과 새 인증/연결 필요 또는 실행 불가로 결론 날 수 있다. 설치 앱 발견은 실행 권한을 부여하지 않는다.

서버 13개 테스트 묶음은 범용 runtime의 제한/취소/실패 검증, 저장·범위·변조·재사용, HTTP 요청 기록, 발견→문서→JS/API→저장 흐름과 기존 대화/파일/복구를 포함한다. 새 세션에 두 전용 도구가 없음을 확인하며 APK에서 전용 클래스/도구명/권한/queries/지침이 빠졌는지 별도로 검사한다.

기존 일정/알람, 앱 내부 이전 연결 설정/기록, 대화/스킬 파일을 삭제하지 않는다. 실행 경로에서 사용하지 않는다. 사전 연결 없는 테스트는 **새 GUI 작업 공간**에서 시작한다. /new만 사용하면 같은 작업 공간의 기존 스킬·조사 기록을 다시 볼 수 있다. 모델의 사전학습 지식은 남아 있으며 실제 폰에서의 새로운 조사/실행 결과는 사용자가 확인해야 한다.

## 0.17.1 설정의 업데이트 링크

설정 상단에 현재 버전과 **업데이트 페이지 열기** 버튼을 추가했다. 사용자가 누르면 외부 브라우저로 고정 다운로드 안내 페이지를 연다. 처리할 브라우저가 없으면 URL과 링크 복사 버튼을 제공한다. 기존 버튼/라이트·다크 스타일을 사용한다. 자동 버전 확인이나 APK 자동 설치 기능은 아니다. Android 빌드와 APK 검사는 수행했으며 실제 폰 클릭/복귀·큰 글자/다크 화면 확인은 별도다. 기록: [#22](https://github.com/Yushin-L/android-agent/issues/22).


## 0.18.0 대화창을 기본 홈으로 사용 (0.19.0에서 철회)

[#21](https://github.com/Yushin-L/android-agent/issues/21): 설정 → 기본 홈으로 설정에서 Android Agent를 선택하면 홈 버튼·제스처로 마지막 GUI 쓰레드의 활성 대화를 연다. 단일 Activity의 HOME/DEFAULT 진입과 singleTask로 기존 대화 화면을 재사용한다. 쓰레드 목록·생성, 새 대화·이전 대화·파일·설정은 그대로 제공한다. 쓰레드가 없으면 로컬 “내 대화”를 만들고 새 대화 시작 버튼을 보여 준다. 홈 진입만으로 모델 세션/턴을 생성하지 않는다.

대화 메뉴와 쓰레드 목록의 앱 열기에서 현재 사용자 프로필의 보이는 런처 앱을 검색하고 직접 누른 앱을 연다. 에이전트의 앱 실행 tool을 추가한 것이 아니다. 업무 프로필·위젯·아이콘 배치는 지원하지 않는다. 설정의 기본 홈 앱 변경/시스템 홈 설정으로 기존 런처를 다시 선택할 수 있다. 사용자가 기본 홈으로 선택하지 않으면 일반 앱으로 사용할 수 있다. 잠금 해제 후 항상 대화가 표시되는 것은 아니며 마지막 앱 복원과 홈 진입은 다르다.

검증: 서버 14개 테스트(홈 작업 공간 선택/삭제된 ID 복구/활성 세션·초안 유지 포함), Android 빌드, APK HOME 선언·서명·기존 범용 기능 유지 검사. Android 실기기의 역할 선택/취소·홈 제스처·재시작·알림 진입·다른 앱 실행·기존 홈 복귀 및 큰 글꼴/가로 화면은 미검증이다.


## 0.19.0 One UI를 유지하는 플로팅 대화

[#21](https://github.com/Yushin-L/android-agent/issues/21): 사용자는 One UI 아이콘·위젯을 계속 사용하면서 그 위에서 대화창을 펼치고 접기를 원한다고 명확히 정정했다. HOME/DEFAULT 선언과 ROLE_HOME 요청을 제거했다. 업그레이드 전후 시스템 홈 설정에서 One UI 홈을 선택할 수 있다.

설정 → 다른 앱 위에 표시 허용 → 돌아와 대화 버튼 켜기. TYPE_APPLICATION_OVERLAY의 작은 버튼을 탭하면 기존 AgentActivity의 대화/쓰레드/세션/파일/설정 UI를 재사용한 FloatingChatActivity가 별도 투명 배경 태스크의 작은 창으로 열린다. 대화 전체를 overlay View로 복제하지 않고 실제 Activity로 열어 입력 키보드, 파일 선택, 기존 승인 처리를 유지한다. 접기는 창을 닫고 버튼으로 돌아가며 끄기는 버튼도 비활성화한다. 직접 작은 대화창 열기는 overlay 권한 없이도 사용할 수 있지만 지속적인 재진입 버튼에는 권한이 필요하다.

버튼은 드래그로 이동, 길게 눌러 숨길 수 있다. 홈뿐 아니라 다른 앱 위에도 표시될 수 있으며, 홈 감지용 접근성/사용 기록 권한은 요구하지 않는다. 잠금/화면 꺼짐에는 숨기고, 서비스 종료·표시 권한 철회 시 제거한다. 일반 앱과 작은 창의 최근 탐색/초안을 동기화하고 오래된 백그라운드 창이 상태를 덮어쓰지 않도록 처리했다. 작업 실행은 AgentService가 계속 소유한다.

실기기 One UI의 작은 창/IME·회전/큰 글꼴/다크 모드, overlay 권한 허용·철회, 반복 펼치기·접기·잠금·업그레이드 홈 복구, 첨부 선택 및 두 화면 전환은 별도 확인이 필요하다. 서버 테스트와 APK 검사만으로 실제 기기 성공을 주장하지 않는다.


## 0.20.0 대형 홈 위젯 + 첨부 가능한 입력 전용 화면

설계·진행: [#47](https://github.com/Yushin-L/android-agent/issues/47), 홈 통합 상위 [#21](https://github.com/Yushin-L/android-agent/issues/21).

앱 설정 → 홈에 대화 위젯 추가, 또는 One UI 홈 길게 누르기 → 위젯 → Android Agent 대화. 위젯은 가로/세로 크기 조절과 ListView 세로 스크롤을 제공한다. 상단에서 GUI 쓰레드 선택/생성, 새 Codex 대화, 하단에서 전체 대화·최신 위치·메시지 작성을 제공한다. 표시 작업 공간은 위젯 ID별로 저장하며 해당 작업 공간의 활성 세션을 표시한다. 글꼴·팔레트는 기존 스타일과 다크 모드를 따른다.

메시지 작성은 별도 비공개 태스크의 투명 배경 WidgetComposeActivity를 연다. 전체 대화 대신 하단 입력/첨부/취소 UI를 표시한다. 기존 FileUi와 AgentService 전송 경로를 재사용하며 사진·파일 선택 후 복귀, 첨부 제거·첨부만 전송을 지원한다. 전송 수락 후 닫고 실패 시 유지한다. 작성 중 대상 세션은 고정되며 초안을 조건부 저장하여 일반 앱/다른 입력 화면의 오래된 초안이 새 초안을 덮어쓰지 않게 한다. /new·/resume·/model은 기존 로컬 명령 경로를 유지한다.

RemoteViewsService에는 보호 권한 BIND_REMOTEVIEWS를 선언한다. 위젯은 모델에 요청하지 않고 앱 전용의 제한된 표시 캐시를 읽는다. 서비스가 표시 내용을 약 1초 단위로 묶어 갱신하며, 원본은 Codex가 계속 소유한다. 사용자/에이전트 메시지와 첨부 파일명을 표시하고 도구 payload/localImage 절대경로는 포함하지 않는다. 최근 약 80행/48,000자까지 표시하며 긴 글은 나눠 표시하고 생략은 안내한다. 표/복잡한 Markdown/도구 카드 상세는 전체 대화를 연다. 상태는 표시 시각 기준으로 안내하며 서비스 정지 시 캐시를 남긴다. 위젯 또는 작업 공간 삭제 시 연결된 표시 캐시를 정리한다.

기본 홈 변경 및 overlay 권한은 위젯 사용에 필요 없다. 기존 플로팅 기능은 별도 옵션으로 남으며 위젯이 켜지도록 요구하지 않는다. 위젯 내부 EditText가 아니라 입력 순간 별도 Activity가 열린다. 화면 전환·IME·갱신 속도를 실기기 확인 없이 매끄럽다고 보장하지 않는다.

검증: JVM 16개(추가: 안전한 위젯 메시지 투영, 여러 화면 초안 충돌 방지), 매니페스트 2개 검사, Android 빌드·APK 검사. One UI 실기기 추가/리사이즈/스크롤·키보드·사진/파일 선택 복귀·첨부 전송·실패/회전·다크/큰 글꼴·백그라운드 재시작은 아직 미검증이다.


## 0.20.1 위젯 대화 형식과 쓰레드 변경 위치

[#47](https://github.com/Yushin-L/android-agent/issues/47): 사용자 말풍선은 내부 채팅과 같은 최대 약 86% 폭/오른쪽 정렬/민트 배경/18dp 모서리/17sp·27sp 줄 높이로 표시한다. 답변은 별도 이름 라벨 없이 본문으로 표시하며 기존 CommonMark 파서와 RemoteViews에서 가능한 기본 텍스트 서식을 적용한다. 내부 custom MarkdownView 전체를 위젯에서 실행하지는 않으므로 표·코드 조작·링크 상호작용은 동일하지 않다.

전체 대화 버튼을 제거하고 관련 안내 문구는 앱에서 확인으로 바꿨다. 기존 입력/첨부 흐름은 유지한다. 쓰레드/활성 세션이 바뀌면 비동기 기록 로딩이 끝날 때까지 하단 이동 요청을 보관하고 준비 후 한 번만 적용한다. 같은 대화의 일반 갱신은 읽는 위치를 강제로 바꾸지 않는다. Android 12+는 RemoteCollectionItems로 데이터와 스크롤 요청을 함께 보내고, Android 10/11은 기존 서비스 어댑터를 세션별로 구분한다.

JVM 17개 + 매니페스트 2개 검사, Android 빌드·APK 검사로 검증한다. 실제 One UI의 정렬/서식/하단 이동은 별도 확인이 필요하다.


## 0.20.2 위젯 Markdown 표시 수정

[#47](https://github.com/Yushin-L/android-agent/issues/47): 기존 HTML 변환에서 GFM 표/취소선 내용이 누락되는 문제를 재현했다. 공용 CommonMark AST를 위젯용 텍스트와 Android 기본 span으로 직접 변환한다. 제목·굵게·기울임·취소선·코드·목록·인용을 표시하며 표는 셀을 구분한 텍스트 행으로 표시한다. 링크는 이름, 이미지는 대체 텍스트를 표시하며 원격 이미지를 가져오지 않는다.

보관 범위 내 메시지 전체를 파싱한 뒤 1,000자 행으로 나누고 span 범위를 잘라 옮겨 긴 메시지의 서식을 유지한다. 기존 원문 표시 캐시도 행 단위 대체 변환으로 읽을 수 있고, 세션 갱신 시 새 표시 캐시를 생성한다. 사용자 메시지는 원문을 유지한다. 표 그리드·링크 클릭·코드 복사는 앱에서 제공한다.

JVM 18개 및 매니페스트 2개 검사와 Android 빌드가 통과했다. 회귀 검사는 표/취소선 내용 보존, 목록 시작 번호, 긴 굵은 글씨의 행 경계, 미완성 코드 블록, HTML 원문 처리를 포함한다. 실제 One UI의 span 표시와 글꼴·스크롤은 별도 실기기 확인 대상이다.


## 0.20.3 위젯 입력 영역

[#47](https://github.com/Yushin-L/android-agent/issues/47): 하단의 “＋ 메시지 작성 · 파일 첨부” 버튼을 좌측 정렬 “메시지를 입력하세요” 힌트와 둥근 윤곽선이 있는 입력창 형태로 바꿨다. 왼쪽 48dp + 아이콘은 별도 첨부 진입점이다. 입력 영역을 누르면 기존 입력 전용 화면과 키보드가 열리고, +는 같은 화면에서 사진/파일 선택 메뉴를 한 번 연다. 소비한 첨부 진입 동작을 화면 상태에 저장해 재생성 시 중복 실행을 피한다. 실제 입력은 기존 WidgetComposeActivity가 담당한다. 라이트/다크 팔레트, Pretendard 17sp, 최소 48dp 터치 영역 및 접근성 이름을 적용했다.

기존 JVM 18개/매니페스트 2개 검사 및 Android 빌드로 확인한다. One UI의 입력 전환, 첨부 복귀·회전, 글자 확대 시 배치는 실기기 확인 대상이다.


## 0.21.0 위젯 블록·실행 정책·범용 Activity Intent

이 버전의 조회/기본/위임 정책 및 셸 차단은 아래 0.21.1에서 사용자 요청으로 제거했다.

- [#47](https://github.com/Yushin-L/android-agent/issues/47): 위젯 AST 블록, 코드 배경·언어·줄 단위 나눔, 표 셀/좁은 폭 카드, 원문 상세(복사·가로 스크롤), 3종 행 타입, 표시 캐시 v3. 원문 48k/80행 외에 변환 JSON 240k bytes/셀 240/span 2500을 제한하고 Android 12+ RemoteViews 실제 Parcel 650k를 넘으면 명시적 안내로 대체한다. 구형 캐시는 기존 평문 경로를 유지하고 기록 로딩 시 재투영한다. 위젯 원문 클릭은 Android collection fill-in 요구상 mutable **명시적** Activity 템플릿이며, 비공개 Activity에서 widget/workspace/session/message/block을 캐시 및 원본과 재검증한다. 실행 승인 토큰은 이 템플릿으로 수신하지 않는다.
- [#48](https://github.com/Yushin-L/android-agent/issues/48): PermissionPolicy의 앱 기본/GUI override, exact 기능·대상 범위 기억/철회/삭제·정책 revision. 조회는 앱 도구 쓰기·스킬 저장·외부 요청·화면 열기를 차단한다. 기본과 위임 모두 미허용 외부 대상은 확인이 필요하며 기억한 범위만 자동 처리한다. 범위는 현재 GUI에 저장하고 새 GUI에는 복사하지 않는다. 사용자의 파일 가져오기 등 직접 UI 동작은 에이전트 정책과 별도다. 피드백 전송 내용 확인도 유지한다.
- 핀 `0.156.1-termux.1` 소스에서 Android `get_platform_sandbox`가 None임을 확인했다. OS 격리라고 주장하는 대신 `thread/start` 및 매 `turn/start`에 `environments=[]`, shell feature false를 적용한다. start 응답의 빈 환경을 검사한다. 해당 버전 resume에는 환경 override가 없어 읽기 복원 후 다음 turn에 재적용한다. 자식 에이전트도 부모 환경 선택을 상속한다. 일반/위임은 workspace-write/on-request, 조회는 read-only/never 계약을 전달하지만 실제 파일 경계는 앱 도구에서 검사한다. 직접 native shell/apply_patch/view_image 도구는 비활성화되며, 첨부 이미지 입력은 유지한다.
- [#49](https://github.com/Yushin-L/android-agent/issues/49): `device.intents` prepare/execute/receipt 및 `device.requests` receipt. 구조화된 Activity 요청·타입 명시 extras만 허용하고 원시 intent://, component/flags, service/broadcast, file/content URI 권한 위임은 받지 않는다. 모호한 비지정 대상은 Android chooser를 쓴다. foreground Activity/현재 대화/화면 상태를 확인하며 백그라운드에서는 사용자 동작을 기다린다. 앱·위젯 작성 화면에 공통 실행 카드와 결과 요약, 알림에는 대화 진입을 제공한다. UI 승인 후 같은 불변 요청만 수행한다. 대화 자동 재전송이나 스크립트 전체 재시작은 없다.
- ExecutionRequests는 private 앱 저장소에 대기 인자를 보관하고 receipt에는 인자를 내보내지 않는다. 완료·취소 후 인자를 제거한다. 10분 만료, GUI별 대기 16건, 기록 256건, 중복/소유권/정책 revision을 검사한다. 재시작 시 대기 취소·시도 중 결과 미상으로 복구하고 재실행하지 않는다. HTTP 변경도 같은 승인 경로를 거치며 기존 HTTP 쓰기 기록을 보존한다.
- Rhino는 pending/dispatch/denied/unknown을 구조화된 결과로 전달한다. agent.code/save는 호출에서 얻은 host receipt와 코드 해시를 결합하고 Intent의 실제 dispatch receipt가 없으면 실행 스킬 저장을 거절한다. 공식 출처/확인 시각/입력 schema/앱 버전 전제 metadata를 요구한다. `dispatch_verified`는 `task_verified`가 아니고, 후자는 이번 Activity 계약에서 부여하지 않는다. 새 권한·Provider CRUD·앱별 Java/기본 스킬을 추가하지 않는다.

검증: JVM 21개, 매니페스트 2개, 실제 Linux app-server+로컬 모델 fixture의 native 셸/patch 우회 차단, Android 빌드·서명/APK 구성 확인. 실제 Rhino에서 공식 지도 검색/좌표 길찾기 형식과 fresh input 스킬 재사용을 대역으로 검사했다. 폰의 Android 런타임/One UI 크기·큰 글꼴·다크/foreground·화면 꺼짐·알림 거절·미설치 앱·chooser 취소는 실기기 확인 대상이며 이슈를 닫지 않는다.


## 0.21.1 Codex 승인 방식과 네이티브 실행 복구

- [#48](https://github.com/Yushin-L/android-agent/issues/48)의 목적을 반복 승인 감소로 수정했다. 조회 전용 및 직접 셸 차단을 제거하고 세 가지 실제 Codex 설정을 제공한다.
- 자동 심사(기본): `workspace-write` / `on-request` / `approvalsReviewer=auto_review`. 해당되는 네이티브 승인 요청을 별도 모델이 심사한다. 모든 실행을 심사하는 것은 아니다. 심사 상태·사유를 도구 기록에 표시한다.
- 전체 허용: `danger-full-access` / `never`. 직접 확인: `workspace-write` / `on-request` / `user`. 모든 모드에서 네이티브 셸을 사용한다.
- 앱 설정 또는 `/permissions`(`/permission` 별칭)에서 앱 기본/GUI별 선택을 변경한다. 다음 턴에 적용하며 `/new`를 강제하지 않는다. 구 정책 파일은 자동 심사로 이전한다. thread/start와 turn/start에서 local 환경을 명시하고 resume 후 다음 턴에도 복구하여 0.21.0의 빈 환경이 남지 않게 한다.
- 앱 HTTP/Intent 도구는 자동 심사/전체 허용에서 앱의 추가 확인을 생략한다. 네이티브 리뷰어가 dynamic 도구를 별도로 심사한다고 표시하지 않는다. 직접 확인 모드에서는 기억하지 않은 범위를 확인한다. Android 권한·백그라운드 Activity 사용자 동작 및 피드백 본문 확인은 별도다.
- 핀 Android 소스의 OS 셸 샌드박스 미지원은 바뀌지 않는다. 앱 UID로 실행하며 쓰레드 간 OS 격리를 보장하지 않는다. 지원하지 않는 계정/모델의 자동 심사를 몰래 전체 허용으로 바꾸지 않는다.
- 검증: 실제 Linux app-server에 로컬 모델 fixture를 연결해 기존 빈 환경에서 셸 파일 쓰기 복구, 전체 허용의 확인 생략, 별도 `codex-auto-review` 요청과 허용/거절 결과 집행을 검사한다. fixture는 실제 LLM 판단 품질이나 Android 계정 동작의 증거가 아니다. 폰에서 셸과 자동 심사, 입력 UI를 확인해야 한다.


## 0.21.2 쓰레드별 승인 설정으로 단순화

- [#48](https://github.com/Yushin-L/android-agent/issues/48): 앱 기본 승인 방식 및 상속 UI/API를 제거했다. `/permissions`(`/permission`)와 현재 쓰레드 설정에서 자동 심사/전체 허용/직접 확인만 선택한다.
- GUI 쓰레드별로 저장하며 같은 GUI의 `/new`·`/resume`에서도 유지한다. 새 GUI는 자동 심사로 시작한다.
- schema 2→3 이전 시 기존 GUI 목록과 이전 앱 기본값을 함께 읽어 상속 중이던 GUI에 현재 적용값을 저장한다. 개별 설정과 기억한 범위는 유지하고 앱 기본값 필드는 제거한다. 이후 재시작이나 새 GUI 생성으로 이전 앱 기본값이 다시 적용되지 않는다.
- 설정 저장/조회 계약, 이전 전체 허용 상속 유지·개별 직접 확인 유지·새 GUI 자동 심사·재시작 및 앱 기본/상속 설정 거절을 서버에서 검증한다. Android UI 조작은 실기기 확인 대상이다.


## 0.21.3 설정 목록과 상세 화면

- [#50](https://github.com/Yushin-L/android-agent/issues/50): 계정 / 홈 화면과 대화창 / 백그라운드와 알림 / 피드백 / 앱 정보와 업데이트의 요약 목록과 상세 화면으로 분리했다. 현재 쓰레드의 승인 방식은 별도 영역이며 앱 기본값은 복구하지 않는다.
- 로그인/로그아웃, 위젯/플로팅 창, 서비스·배터리·알림, 피드백 연결, 업데이트 기능은 각각의 상세 화면에 유지한다. Codex 런타임·셸 점검과 진단 복사는 앱 정보에서 펼쳐 본다.
- 상단 및 시스템 뒤로는 상세→설정 목록→진입한 대화/목록으로 이동한다. 분류/진입 위치/분류별 스크롤/진단 펼침 상태를 회전 시 저장한다. 시스템 설정 복귀 시 현재 분류를 다시 표시한다.
- 네이티브 Button의 제목·보조 설명, 가변 높이/최소 80dp 목록 행, 기존 테마·터치/포커스 피드백, 본문 17sp/27sp를 적용한다. 진단은 텍스트를 그대로 복사하며 계정·대화 내용은 넣지 않는다.
- UI 변경으로 Android 빌드·서명/APK 경로·문구·기존 기능 보존을 확인한다. 모델·권한 로직을 바꾸지 않아 전체 백엔드 테스트를 다시 실행하지 않는다. 실제 폰의 작은 화면/가로·큰 글자/라이트·다크/뒤로·스크롤/TalkBack 확인은 남아 있다.


## 0.22.0 스킬 저장소

[#51](https://github.com/Yushin-L/android-agent/issues/51): `agent.skills`가 현재 GUI의 등록·수정·삭제·검색·이력·복원을 담당한다. 패키지 등록은 검증과 별개이며 지침만 있는 스킬도 지원한다. `.versions/<name>.json`의 원자적 revision 기록으로 기존 learned-skills를 지연 이전하고 원본 파일·검증 증거를 보존한다. 기존 agent.code/list/read/save/run_skill은 같은 저장소를 사용한다. save의 expectedRevision은 성공한 실행으로 기존 스킬의 새 검증 revision을 만들고, run_skill의 revision은 실행할 소스를 고정한다. 일반 수정·복원은 검증 상태를 초기화한다.

`skills.repository`는 피드백 인증을 함께 사용하는 비공개 서버를 검색·조회하고 명시적 업로드/다운로드를 수행한다. 패키지 hash는 JSON 원문 문자열의 UTF-8 SHA-256이며 지정 remote revision과 hash를 확인한 뒤 현재 GUI에만 설치한다. 다운로드한 검증 상태는 unverified다. 서버 변경은 기대 revision 및 요청 ID로 충돌·중복을 검사한다. 로컬 제거·서버 삭제·GUI 삭제의 범위는 독립적이며 자동 동기화하지 않는다. 앱 설정의 서버 연결과 피드백에서 한 번 연결·해제하며, 기존 피드백 연결은 추가 인증 없이 스킬 저장소에도 적용된다. 인증 토큰은 모델에 제공하지 않는다.

공통 도구 두 개를 유지하므로 이미 device_capabilities/device_execute가 있는 대화에서는 새 backend를 발견할 수 있다. 새 대화와 resume의 공통 지침을 갱신했다. 공통 도구 자체가 없던 오래된 세션은 /new가 필요하다. 직접 확인 모드의 원격 변경은 기존 외부 쓰기 확인을 사용하고 자동 심사·전체 허용에는 추가 확인을 넣지 않는다. 업로드 응답 유실은 outcome_unknown으로 남기고 receipt로 확인한다.

로컬 한도: 100개 스킬, 스킬당 64 revisions, 32개 텍스트 파일, 파일당 128 KiB, 패키지 256 KiB. 서버 운영·관리 CLI·별도 백업의 남은 범위는 [server/skills](../server/skills/README.md)를 따른다. 기존 사용자 파일·runtime·서명키·인증정보는 공개하지 않는다.

SkillsTest의 실제 Python DB 왕복을 실행하려면 빌더에 server/skills를 `/skills:ro`로 마운트하고 `SKILLS_SERVER_PATH=/skills/server.py`를 전달한다. 실제 Linux 대조는 Codex 실행 파일만 read-only로 마운트하고 CODEX_CONTROL_BINARY를 지정한다. 테스트는 호스트 계정을 사용하지 않는다. 운영 HTTPS의 공통 인증·업로드/조회/검색·토큰 폐기와 공개 APK 전체 바이트 대조를 확인했다. Android 실기기는 별도 확인 대상이다.


## 0.23.0: 인증정보와 스킬 기반 API

작업 원본: [#24](https://github.com/Yushin-L/android-agent/issues/24), 보관 정책 [#22](https://github.com/Yushin-L/android-agent/issues/22). **0.23.0 / versionCode44를 공개했다.** 공개 APK 전체 파일과 다운로드 페이지가 로컬 원본과 일치한다. 실기기 검증은 남아 있다.

설정 → 인증정보에서 참조 이름(예: `notion.personal`), 허용할 HTTPS origin(예: `https://api.notion.com`), 인증 헤더, 토큰을 등록한다. Bearer Authorization과 원문 Authorization/X- 접두사 API 키 헤더를 지원한다. 목록에는 이름·서버·헤더만 표시하며 토큰은 다시 표시하지 않는다. 토큰 교체·삭제는 이 화면에서 수행한다. 동일 이름의 서버/헤더 변경은 제공하지 않으며 새 항목으로 등록한다. 입력값은 화면 상태에 저장하지 않고 입력 대화상자의 스크린샷/최근 화면 캡처를 차단한다. 저장 작업은 백그라운드에서 수행한다.

- `credentials/list`는 기기 전체의 이름·origin·헤더·갱신 시간만 반환한다. 모델용 secret 읽기/등록/수정/삭제 도구는 없다. 사용자는 토큰을 대화 대신 설정에 입력한다.
- `network.http/request`에 `credential` 이름을 전달하면 앱이 전송 직전에 인증 헤더를 주입한다. 참조 이름은 다른 기기에도 문서화할 수 있지만 인증정보 자체는 각 기기에 등록해야 한다.
- HTTPS 호스트와 유효 포트가 정확히 일치해야 한다. 하위 도메인·다른 포트·userinfo·HTTP는 허용하지 않는다. HTTPS origin 전체에 적용하며 경로별/메서드별 credential 권한이나 OAuth 갱신은 이번 범위가 아니다. 기존 쓰레드 승인 정책은 유지한다.
- 리다이렉트를 따라가지 않고 자동 재시도를 하지 않는다. 사용자 제공 헤더와 credential 인증 헤더의 충돌은 전송 전에 거절한다. 승인 미리보기/요청 기록/스킬에는 이름만 전달하며 내부 주입 헤더를 보존하지 않는다. 토큰 교체 후에도 기존 불명확한 쓰기 요청을 재전송하지 않는다.
- 토큰을 포함한 전체 credential 레코드를 AES-256-GCM으로 암호화하고 `noBackupFilesDir/credentials/vault.bin`에 원자적으로 저장한다. 키는 Android Keystore에서 생성·사용하며 파일/환경변수로 내보내지 않는다. 복호화 실패는 기존 자료를 보존하며 거절한다. 앱 삭제·데이터 초기화·키 유실·기기 이전 후 재등록이 필요하다. credential 백업/서버 동기화 기능은 없다.
- HTTP 응답의 동일한 토큰 원문/일반적인 JSON escape/URL encode 반사를 가린다. 이는 의도적인 인코딩·분할 유출 전반을 차단하는 기능이 아니다. 허용 서버는 신뢰할 대상이어야 한다.
- 이 기능은 정상 도구 경로에서 토큰 노출을 줄인다. Codex와 앱은 같은 Android UID를 사용하므로 전체 권한 셸/앱 프로세스 침해로부터 격리된 별도 보안 경계라고 표시하지 않는다. 하드웨어 기반 키 보관 여부는 기기별이며 이번에 검증하지 않았다. 화면 꺼짐 실행을 위해 매 요청 생체 인증은 요구하지 않는다.

스킬의 호출 예시(토큰 없이):

```javascript
var r = device.call('network.http', 'request', {
  url: input.url,
  method: 'GET',
  credential: 'notion.personal'
}).response;
assert(r.httpStatus === 200);
return {data: JSON.parse(r.body)};
```

사용하는 API의 추가 헤더·버전·권한은 해당 스킬에서 지정한다. Notion 계정 연결이나 실제 API 호출을 이 예시만으로 검증했다고 표시하지 않는다.

Codex 프로세스 시작과 thread/start·thread/resume에 `features.plugins=false`, `features.remote_plugin=false`, `features.apps=false`, `features.skill_mcp_dependency_install=false`를 명시한다. 앱 기본 지침도 플러그인 탐색/설치 대신 자체 도구와 스킬을 사용하도록 변경한다. 셸·웹 검색·로컬 스킬·스킬 저장소는 유지한다. 이 설정은 플러그인과 Apps/커넥터용이며 사용자가 별도 설정한 MCP 서버 전부를 비활성화하는 계약은 아니다. 과거 대화에 이미 기록된 플러그인 언급은 삭제하지 않는다.

검증: 전체 JVM/실제 Linux app-server/스킬 저장소 회귀와 AES-GCM 암호화 파일 재개·변조·키 불일치, metadata-only 도구, origin/헤더 검사, 교체/삭제, 응답 마스킹, 쓰기 이력 비노출·교체 후 재전송 방지, Rhino 스크립트 참조를 검사한다. JVM 키/HTTP fixture는 Android Keystore나 실계정 호출 증거가 아니다. Android 빌드·서명 결과와 실기기 미검증 항목은 #24 최신 기록을 따른다.


## 0.23.1: 위젯 표시·앱 허용·승인 알림

작업 원본: [위젯 #47](https://github.com/Yushin-L/android-agent/issues/47), [승인 #48](https://github.com/Yushin-L/android-agent/issues/48), [Intent #49](https://github.com/Yushin-L/android-agent/issues/49).

- 위젯 표를 행별 카드 대신 최대 6개 데이터 행과 헤더가 있는 블록으로 묶는다. 같은 표 전체의 열 수/셀 길이로 그리드 후보를 정하고, 위젯 폭·글자 크기에 맞지 않으면 굵은 항목명과 값으로 표시한다. 원문 버튼은 블록마다 한 번이다. 긴 셀/큰 표는 기존 표시 예산과 원문 보기를 유지한다.
- 코드 블록은 15sp monospace, 12줄/1000자 이하의 줄 단위 분할과 언어·계속 표시를 적용한다. 가로로 잘리지 않도록 위젯에서는 줄을 감싸고 원문에서는 기존 가로 스크롤·복사를 제공한다. 본문/표는 17sp이고 재사용된 행의 글자 크기를 초기화한다.
- 앱과 위젯 모두 Markdown 목록의 `[ ]`, `[x]`, `[X]`를 완료/미완료 기호로 표시한다. 코드 블록·인라인 코드·일반 문장은 변환하지 않는다. 체크박스는 원문 상태를 표시하며 대화 내용을 수정하는 토글이 아니다.
- 실행 확인에서 이번만/현재 범위/이 쓰레드에서 해당 앱 항상 허용을 선택한다. 앱 허용은 검증된 명시적 packageName의 Activity 실행에만 적용되며 다른 링크에도 재사용된다. 다른 앱/선택기/GUI 쓰레드에 퍼지지 않고 기존 설정에서 철회한다. Android 권한이나 백그라운드 화면 열기 제한을 해제하지 않으며 사용자 탭 필요 상태를 별도로 안내한다.
- 승인 알림과 작업 결과 알림의 식별자를 분리했다. Codex 질문 및 실행 요청의 현재 상태를 함께 대조해 앱/위젯 입력창에서 처리된 요청, 취소, 만료, 정책 무효화에 해당하는 확인 알림을 제거한다. 동일 대화에 다른 요청이 남으면 유지하고 서비스 재시작 시 오래된 확인 알림을 정리한다.

검증: 전체 JVM·실제 Linux app-server·스킬 DB 왕복 회귀 PASS. 표 그룹/헤더/빈 셀/긴 내용/표 전체 표시 일관성, 목록 체크박스와 코드 원문 보존, 앱 허용의 링크 변경/앱·선택기·쓰레드 격리/재시작·철회/모델 승인 플래그 거부, 백그라운드 탭 유지, 대기 상태와 여러 요청의 알림 대조를 검사했다. Android 빌드·기존 서명 일치·공개 파일 대조 결과는 이슈 최신 댓글에 기록한다. 알림 상태 테스트와 Intent 실행은 대역이며 실제 One UI 렌더링·크기 변경·다크·큰 글꼴·TalkBack·알림 제거는 실기기 확인이 필요하다.


## 0.23.2: 채팅에서 토큰만 전달해 인증정보 등록

작업 원본: [#24](https://github.com/Yushin-L/android-agent/issues/24). 사용자가 채팅 전달 방식을 명시적으로 선택해, 앞선 0.23.0의 ‘설정에서만 등록’ 계약을 변경했다. `credentials` v1의 `store`로 사용자 제공 토큰을 암호화 저장할 수 있다. 스킬/공식 계약에서 이름·정확한 HTTPS origin·header·bearer를 찾아 채우고 사용자가 이미 등록하려고 준 토큰에는 별도 등록 확인을 요구하지 않는다. 설정 입력은 선택지로 유지한다.

`store`는 name/origin/header/bearer/token과 선택 replace를 받는다. 기본 replace=false로 기존 값을 보존하며 요청받은 교체는 기존 origin/header/bearer가 같을 때만 허용한다. 성공 응답은 stored/replaced/credential 메타데이터/authenticationVerified=false이며 실제 인증은 별도 읽기 API로 확인한다. 토큰 읽기/내보내기/모델용 삭제는 제공하지 않는다. 기기 전체 저장소이며 기존 AES-GCM·Keystore·origin 검사·헤더 주입을 유지한다.

토큰은 사용자가 선택한 채팅과 Codex 도구 인자 기록에는 남는다. 이 기록까지 암호화 보관으로 숨기거나 지웠다고 설명하지 않는다. 응답·진단·스킬·서버 패키지로 다시 출력하지 않으며 등록은 device_execute 직접 호출이다. agent.code 안의 credentials/store는 거절해 재사용 스크립트/검증 저장 경로에 토큰을 넣지 않는다. credential_write는 앱 내부 설정 변경으로 다루며 일반 외부 HTTP 승인 대기 파일에 토큰을 보관하지 않는다. HTTP 쓰기의 기존 승인/receipt는 유지한다.

앱 공통 지침과 Notion 스킬을 새 등록 흐름에 맞게 갱신했다. notion-api 서버 revision 2는 credentials v1 및 앱 0.23.2 이상을 사용한다. 기존 설치 사본은 자동 갱신되지 않으므로 원격 내용을 확인하고 기대 로컬 revision으로 갱신한다. 실제 사용자 PAT는 사용하지 않았다.

검증: 실제 device_execute 경로의 저장·재개·암호화 파일/응답 비노출, 중복 이름 보호, 명시적 교체, origin/header/bearer 변경 거절, 타입/필드/취소 검사, 직접 확인 모드의 내부 설정 분류, 스크립트 등록 거절 및 기존 전체 회귀를 통과했다. Notion 스킬의 12개 경로도 실제 Rhino와 HTTP 대역으로 재검증했다. 실기기 LLM의 자동 메타데이터 선택·Keystore·실제 Notion 인증은 미검증이다. 빌드·서명·공개 APK 대조는 #24 최신 댓글을 따른다.

## 0.23.3: 위젯 표 전용 레이아웃

작업 원본: [위젯 #47](https://github.com/Yushin-L/android-agent/issues/47). 표가 코드와 같은 텍스트 블록으로 보인다는 사용 피드백을 반영했다. 표를 전용 레이아웃으로 분리해 헤더 배경·굵은 제목·외곽선·가로/세로 구분선을 적용한다. 17sp 및 시스템 글자 확대를 유지하며 긴 내용은 셀 안에서 줄바꿈한다. 코드 블록 표현은 유지한다.

셀 길이에 따른 텍스트 목록 전환과 8열/1,000자 초과 시 셀 구조를 버리던 경로를 제거했다. 폭과 fontScale에 맞춰 2~3열씩 표시하며, 넓은 표는 첫 열을 반복하는 여러 표로 나눈다. 각 표의 헤더와 빈 셀·인라인 서식·정렬을 보존하고 원문 보기는 기존 메시지 소유권 검사로 연결한다. 반복하는 셀·span도 표시 예산에 포함한다. collection 행 타입은 4개, 새로 투영하는 표시 캐시는 v5이다. 기존 캐시의 셀 데이터는 새 레이아웃으로 표시하며 셀 데이터가 없는 과거 평문 조각은 원본 세션 로드 후 다시 투영한다.

검증: 위젯 JVM 5개 및 매니페스트 계약 검사, Android 후보 APK 빌드·서명 검사. 좁은 폭/큰 글꼴에서 열 누락과 순서, 긴 셀·빈 셀·강조·정렬·헤더 반복, 확대 후 셀 예산 및 기존 코드·스크롤 회귀를 확인한다. 라이트/다크 텍스트와 구분선 대비는 색상값으로 계산한다. One UI 실제 표시·TalkBack·회전·스크롤은 미검증이며 공개 APK 배포와 구분한다. 최종 결과는 #47 최신 댓글에 기록한다.

배포: 0.23.3 / versionCode47 · [APK](http://140.245.79.96/android-agent/android-agent-0.23.3-arm64.apk). 114634622 bytes · SHA-256 `f55a7b572d9b0c561a88471dbf56388562abc727b8ac880f1edc5946d2b77b7f`. 테스트한 후보와 classes.dex 동일, 기존 서명·native payload 동일, 공개 APK·HTML 전체 바이트 대조 PASS. One UI 실기기 미검증 상태는 유지한다.


## 0.24.0 통합 패치: Android 공통 실행 기반

작업 원본: [상위 #53](https://github.com/Yushin-L/android-agent/issues/53), [첫 단계 #54](https://github.com/Yushin-L/android-agent/issues/54), [데이터·Activity 결과 #55](https://github.com/Yushin-L/android-agent/issues/55).

`android.sdk` v1을 기존 device_capabilities/device_execute와 agent.code에 연결했다. API35 공개 SDK 스텁에서 생성한 멤버 목록과 현재 런타임을 대조하여 inspect/construct/field/invoke를 제공한다. 원시 Java/Packages는 계속 차단하고, 객체는 GUI 작업 공간+Codex 세션 소유의 불투명 참조로 전달한다. 생성된 SDK 색인은 빌드 때 다시 만들며 Git에서 제외한다.

- Context·Executor, 엄격한 인자 자료형과 overload 지정, 최대 32단계 sequence의 앞 단계 참조, 지정된 메인 스레드 호출. 임의 SDK 실행은 읽기로 분류하지 않고 기존 쓰기 승인 경로를 사용한다. 같은 UID의 앱 데이터 접근을 막는 보안 샌드박스는 아니다.
- NativeJobs: 작업 ID·상태·결과·취소·시간 제한, 메타데이터만 영속화, 프로세스 종료 후 미상/결과 소실 구분. 기존 실행 승인 후 receipt에도 jobId가 남아 원래 스크립트 재실행 없이 결과 조회가 가능하다. 결과/객체는 프로세스 메모리에 있으며 상태 기록과 구분한다.
- void 인터페이스의 일회 콜백과 등록된 cleanup. non-void/추상 클래스 콜백과 mainThread 전용 cleanup은 아직 미지원이다. cleanup 실패는 별도 오류로 반환한다. 네이티브 호출을 강제로 선점하거나 부작용을 되돌린다고 보장하지 않는다.
- Manifest·현재 권한·런타임 요청 가능 여부 조회, 보이는 Activity에서 시스템 권한 요청과 결과 연결. coarse/fine location 선언을 추가했고 background location은 선언하지 않았다. 특수 접근/Manifest 미선언은 상태로 반환한다.
- 세션 소유 Intent의 Activity 결과를 같은 작업 ID로 수신한다. 늦은 결과가 재시작 후 새 요청과 섞이지 않도록 요청 코드를 영속 증가시키며, Activity가 서비스에 재연결되기 전 결과는 저장 상태를 통해 전달한다. 다른 앱의 실제 작업 완료와 resultCode는 구분한다.
- 기본 android-sdk 스킬 및 공통 지침을 제공한다. 미완료 native job은 검증 스킬 저장 증거로 인정하지 않는다. Provider·파일·공개 서비스 연결은 아래 공통 호스트를 사용한다.

검증: 전체 JVM/실제 Linux app-server/스킬 DB 회귀 및 실제 Rhino→SDK 콜백→후속 결과·스킬 저장 검증, 객체/작업 세션 격리, 잘못된 자료형, 코드 호출 묶음, 취소/제한 시간/메타데이터 복구, Android 빌드·서명. 위치 권한 창·실제 GPS·Activity 결과·회전·기기 프로세스 종료는 미검증이다. 이벤트·예약·접근성·캡처는 아래 통합 패치에 포함했다. 실기기 수용 조건을 완료로 표시하지 않는다.


### 데이터·이벤트·화면 호스트 (#55–#57)

- `android.data`: 공개 Provider query/insert/update/delete/batch, 바인딩된 selectionArgs, 최대 100행/128KiB Cursor 페이지, 정수·BLOB 변환, 50MiB URI↔작업 공간 스트리밍, 세션 소유 persistable grant 등록/조회/해제. 기존 파일 UI 권한과 다른 세션 소유 권한을 보존하며 작업 공간 삭제 때 정리한다. Provider가 보고한 변경 건수와 업무 완료는 구분한다. 쓰기 중단은 롤백을 보장하지 않는다.
- `android.events`: ContentObserver·공개 broadcast·센서·명시적 서비스 연결의 구독/해제와 커서 조회. 64개 이벤트 버퍼와 gap 표시, 32개 동시 리소스/128개 보관 메타데이터, 24시간 이하 등록 수명. Binder 핸들은 공개 프로토콜이 확인된 서비스에만 사용하며 임의 AIDL 자동 생성을 제공하지 않는다. 권한 철회·정책 변경·세션 중단 시 자원을 정리하고 재시작 후 registration_lost로 구분한다. 이벤트 내용은 디스크에 기록하지 않는다.
- JobScheduler 예약: 승인된 독립 SDK command/sequence의 일회 예약. 실행 전 영속 claim으로 중복 트리거를 방지하고 재부팅/재시작 시 대기 예약을 보존한다. 실행 중 종료는 outcome_unknown이며 자동 재실행하지 않는다. 사용자 백그라운드 활성화/정책 revision/세션 소유권을 재확인한다. 정확한 시각, 절전/강제중지 우회, 모델 턴이나 JS 스택 재개는 보장하지 않는다. 예약 명령은 종료 전까지 앱 전용 저장소에 보관한다.
- `android.screen`: 사용자 활성화 AccessibilityService로 대상 package의 화면 트리와 노드 클릭·입력·스크롤. 작업 공간/세션·대상 앱·화면 변경·15초 만료를 검사하며 password/sensitive 노드를 제외한다. 좌표 재실행이나 임의 앱 열기를 추가하지 않는다. 액션 수신과 후속 화면에서 관찰한 결과를 구분한다.
- 매번 MediaProjection 동의 후 별도 foreground service가 한 장의 PNG를 작업 공간에 저장하고 종료한다. 최대 400만 화소, 회전/크기 변화 처리, 중단/철회/시간 제한 시 projection·display·image 자원 정리. 보호 화면은 공백일 수 있다. 캡처 시작 작업 결과의 `data.jobId`로 실제 이미지 저장 결과를 확인한다.
- 공통 승인·receipt에 jobId/resourceId를 전달한다. 미완료 예약/구독은 검증 스킬 증거로 인정하지 않는다. 기본 android-sdk 스킬에 스키마·수명·재조회 방법을 설명했다. 앱 정보/진단의 버전도 설치 APK 정보에서 읽도록 변경했다.

검증 범위: 기존 전체 JVM/Rhino·실제 Linux offline app-server·Java→Python 스킬 DB 회귀, 커서 유실/세션 격리/정리·철회·만료/동시 예약 claim/재시작/화면 토큰 만료·대상 변경/수동 승인 receipt, Android 서비스·권한 선언 검사 및 전체 컴파일. 실제 Android의 위치·Provider·파일 선택/촬영 결과·바인딩·센서·예약 시각/절전·접근성 동작·화면 공유/회전은 아직 미검증이다. 서버 fixture 결과를 실기기 증거로 취급하지 않는다. [상위 #53](https://github.com/Yushin-L/android-agent/issues/53)과 각 하위 이슈에 증거를 기록한다.


통합 배포 완료: **0.24.0 / versionCode48** · [APK](http://140.245.79.96/android-agent/android-agent-0.24.0-arm64.apk). 115216481 bytes · SHA-256 `f5bb444e85e4f016917289d8416048058e58e798a8d63edf65be9719d26b1354`. 공개 URL에서 APK와 HTML을 전체 다운로드해 원본과 바이트 대조 PASS. 기존 공개 0.23.3 인증서와 동일하다. 이전 APK는 유지했다.


## 0.24.1: 최신 런타임과 위젯 실행 요청

작업 원본: [런타임·배포 #22](https://github.com/Yushin-L/android-agent/issues/22), [모델 목록 #27](https://github.com/Yushin-L/android-agent/issues/27), [위젯 #47](https://github.com/Yushin-L/android-agent/issues/47), [화면 실행 #49](https://github.com/Yushin-L/android-agent/issues/49).

Android 전용 런타임을 `@mmmbuto/codex-cli-termux@0.160.0-termux.2`로 갱신했다. npm latest와 배포 기록을 대조하고 SHA-512 검증 후 준비한다. APK helper 이름을 동일 길이로 바꾸는 기존 패치만 적용하며 원본 복원 SHA-256과 APK 내부 파일 해시를 대조했다. 모델 카탈로그는 수정하지 않았다. 기본 카탈로그의 `gpt-6.1-sol` visibility=list를 확인했고 앱은 계속 런타임 `model/list` 응답을 사용한다. 기본 목록 외에 런타임의 원격 목록·캐시·계정 조건도 영향을 준다. 설정의 런타임 버전은 고정 문자열 대신 provenance에서 읽는다. 기존 runtime home·인증·계정 설정과 플러그인/apps 비활성 옵션을 유지한다.

위젯 캐시 v6에 인자·범위·토큰을 제외한 요청 종류·개수만 추가하고 별도 48dp 이상 버튼으로 표시한다. immutable 명시적 PendingIntent가 비공개 WidgetComposeActivity의 요청 확인 화면을 연다. 위젯/GUI/세션을 재검사하고 실제 pending 요청을 다시 읽는다. 한 개면 바로 검토, 여러 개면 선택 후 검토하며 키보드를 자동으로 열지 않는다. 요청 인자와 승인 권한은 RemoteViews에 전달하지 않는다. 실행·취소는 기존 소유권·만료·정책·한 번 실행 검사를 거친다.

승인창의 실행 콜백에서 다이얼로그를 먼저 닫고 메인 루프에서 Activity 포커스를 최대 1.5초 기다린다. 화면을 떠나거나 대상이 바뀌거나 대기가 만료되면 요청을 보내지 않는다. SDK 경로의 foreground/focus/잠금/세션 검사 자체는 유지한다. 앱의 사전 검사 실패를 실제 OS의 백그라운드 차단 확정으로 표시하던 안내도 일반적인 화면 실행 안내로 바꿨다. 이 변경은 Android 백그라운드 제한 해제가 아니다.

검증: 전체 JVM·Rhino·SQLite 왕복과 공식 Linux Codex 0.160.0 app-server 세션/복구·심사 모델 대역 회귀 PASS. 새 widget fixture에서 비공개 인자 제외·대상 변경·포커스 복귀 전 미전달·화면 이탈/대기 만료·중복 실행 방지·완료 후 대기 항목 제거를 확인했다. API35 컴파일/리소스 패키징·v3 서명·0.24.0 인증서 일치·native provenance/단일 helper 수정·기본 6.1 모델 포함 검사 PASS. Android Bionic 실행, 실제 계정 응답과 One UI 승인/외부 앱/회전/화면 잠금 동작은 미검증이다.

배포: **0.24.1 / versionCode49** · [APK](http://140.245.79.96/android-agent/android-agent-0.24.1-arm64.apk). 116752481 bytes · SHA-256 `5479ce6cdd1ab9f9ce4dcefad3dd5d8a16c0ab948de7d2afcd39cddcb1b1ac41`. 공개 APK와 HTML 전체 다운로드 바이트 대조 PASS. 0.24.0 APK를 유지했고 서버 재시작 없이 공개 파일을 원자적으로 교체했다. 근거 파일: `results/runtime-widget-release.json` 및 GitHub 이슈 최신 댓글.

## 0.25.0: 기기 연결 시험

설정 → 앱 정보와 업데이트 → 기기 연결 테스트에서 PC 브라우저와 WebRTC DataChannel을 시험한다. 직접 연결 전용과 TURN 중계 강제, 수동 연결 코드 교환, 실제 선택 경로와 데이터 왕복 확인을 제공한다. 서버 Chromium의 직접·TURN UDP/TCP 시험은 통과했으며 Android WebView·이동통신망·네트워크 전환은 별도 실기기 검증 대상이다. 원격 에이전트 실행과 대화 동기화는 아직 연결하지 않았다. [실행 안내](../server/connection/README.md) · [구현과 검증 #58](https://github.com/Yushin-L/android-agent/issues/58).

## 0.25.1: 연결 실패 진단

기기 연결 테스트가 연결 전부터 진단 기록을 만들고, 선택된 경로가 없어도 실패 단계·ICE 상태·후보 유형·경로 검사 요청/응답·DTLS/SCTP 상태를 남긴다. 종료/초기화 후에도 마지막 기록을 복사할 수 있으며 새 시험/화면 종료 시 지운다. 주소·SDP·인증값을 제외한다. 서버 자동 업로드는 없으며 양쪽 진단 JSON을 복사해 비교한다. 검증 범위는 [#58](https://github.com/Yushin-L/android-agent/issues/58)에서 관리한다.

## 0.25.2: 6자리 연결 코드

한쪽에서 숫자 코드를 만들고 다른 쪽에서 입력하면 서버가 응답을 자동 교환한다. 2분 만료·일회 사용·역할별 토큰·속도/크기 제한과 메모리 정리를 적용했다. 기본 STUN은 우리 서버다. 패키지 WebView는 고정된 코드 교환 요청만 전달하며 에이전트 실행에는 연결하지 않는다. 서버의 직접·TURN UDP/TCP 및 공개 웹 시험, APK 빌드·기존 서명·공개 파일 대조를 완료했다. Android 실기기/이동통신망은 미검증이다. [#58](https://github.com/Yushin-L/android-agent/issues/58).

## 0.25.3: 서버 설정 자동화

연결 시험의 서버 JSON 입력을 제거했다. 고정 STUN과 TURN UDP/TCP 설정을 자동 조회하며, TURN 인증 정보는 시험마다 15분 수명으로 발급한다. 영구 shared secret은 서버 Secret으로만 보관한다. 설정 조회의 속도 제한·오류 처리·진단 비밀 제외, 자동 인증을 사용한 서버 브라우저의 직접/TURN UDP/TCP 왕복 및 Android 빌드·기존 서명을 확인했다. 실제 Android/이동통신망 성공은 미검증이다. [#58](https://github.com/Yushin-L/android-agent/issues/58).

## 0.25.4: TURN 기본 연결

기기 연결 시험을 열면 TURN 중계가 기본 선택된다. 서버·인증 자동 설정과 6자리 코드 흐름을 유지하며 안내도 중계 기준으로 맞췄다. 선택 변경 없이 실제 TURN 경로·데이터 왕복을 서버 브라우저에서 검증했다. 동일 Wi-Fi 직접 실패는 사용자 보고이며 원인은 미확정이다. 0.25.3의 실기기 TURN 성공과 0.25.4 서버 검증을 구분한다. [#58](https://github.com/Yushin-L/android-agent/issues/58).


## 0.26.0 폰 대화의 PC 웹 연결

대화 메뉴의 **PC 웹에 이 대화 연결**에서 선택한 대화 하나를 6자리 코드와 폰 승인으로 연결한다. 웹 텍스트 요청·응답 상태·중단은 기존 AgentService를 사용한다. 폰 화면을 떠나면 접근을 철회하며 실행 중인 작업은 기존 대화에 남는다. 자동 재접속·기기 기억·백그라운드 원격 수신은 아직 없다. [사용법·경계](../server/connection/README.md) · [구현/배포/실기기 증거 #59](https://github.com/Yushin-L/android-agent/issues/59).
