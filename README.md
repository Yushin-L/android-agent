# Android Agent

Android 휴대폰을 에이전트의 실제 작업 환경으로 쓰는 개인용 앱이다. 웹에서 보낸 메시지는 Ubuntu의 **FreeHand**가, 폰에서 보낸 메시지는 Android 앱 안의 **FreeHand**가 처리한다. 모델 추론은 원격에서 수행한다.

[Android 앱 빌드](app/README.md) · [공유 서버와 휴대폰 연결](server/shared/README.md) · [FreeHand 실행기와 테스트](server/shared/freehand_host/README.md) · [작업 규칙](AGENTS.md)

## 구조와 경계

- 하나의 작업 공간에 여러 대화를 만든다. `/new`로 새 대화를 시작하거나 `/resume`으로 기존 대화를 열어도 같은 작업 폴더를 사용한다.
- 웹과 폰은 대화와 파일 버전을 공유한다. 공유 서버는 사용자 원문, 응답, 승인과 도구 실행 기록을 보관한다. 각 호스트는 공유 대화에 연결된 자체 세션과 편집 가능한 `transcript.json`을 관리한다.
- 기기를 바꾸면 다음 실행에 필요한 대화 기록을 이어받는다. 과거 도구 호출을 다시 실행하지 않는다. 도구의 실제 실행 결과와 모델의 설명을 구분한다.
- PC와 폰의 채팅·파일 목록은 [공용 웹 화면](server/shared/web/)을 사용한다. 폰의 페어링, 기기 설정과 네이티브 동작은 [Android 앱](app/)이 담당한다.

## FreeHand 전환과 후속 검증

`main`은 FreeHand 운영 소스다. [기본 실행기 전환 #101](https://github.com/Yushin-L/android-agent/pull/101)과 [Codex 실행 파일 제거 #108](https://github.com/Yushin-L/android-agent/pull/108) 이후 사용자는 수 주간 사용하면서 문제가 없었고 사용감도 좋았다고 평가했다. [M11](https://github.com/Yushin-L/android-agent/milestone/12)에서 FreeHand 채택을 확정했다. [Codex 기반 앱 0.42.2](https://github.com/Yushin-L/android-agent/issues/97)는 비교 기준으로 남긴다.

| 후속 마일스톤 | 남은 확인 |
|---|---|
| [M12 · Android 도구](https://github.com/Yushin-L/android-agent/milestone/13) | [실기기에서 작업 파일 재개와 도구 결과 대조 #160](https://github.com/Yushin-L/android-agent/issues/160) |
| [M13 · 실행 복구](https://github.com/Yushin-L/android-agent/milestone/14) | [웹 → 폰 → 웹 인계, 재시작과 버전 복귀 #161](https://github.com/Yushin-L/android-agent/issues/161) |
| [M14 · 계정과 운영](https://github.com/Yushin-L/android-agent/milestone/15) | [호스트별 계정 갱신과 모델 목록 #162](https://github.com/Yushin-L/android-agent/issues/162) · [Ubuntu 작업 품질과 비용 #163](https://github.com/Yushin-L/android-agent/issues/163) |

## 주요 작업

[M21 · Android 가상 디스플레이와 FreeHand Computer Use](https://github.com/Yushin-L/android-agent/milestone/22) · [메인 앱의 Chrome 가상 화면](app/m21/) · [적용 범위 #177](https://github.com/Yushin-L/android-agent/issues/177) · [갤럭시 사용성·보안 검증 #176](https://github.com/Yushin-L/android-agent/issues/176)

[M20 · FreeHand v0.2.2 업데이트와 실행 안정성](https://github.com/Yushin-L/android-agent/milestone/21) · [공용 실행기](server/shared/freehand_host/README.md) · [후보 검증 #168](https://github.com/Yushin-L/android-agent/issues/168) · [운영 전환과 실기기 확인 #169](https://github.com/Yushin-L/android-agent/issues/169)

[M19 · 공유 브라우저와 작업 공간 간 양방향 파일 처리](https://github.com/Yushin-L/android-agent/milestone/20) · [다운로드 선택과 외부 사이트 첨부](server/browser/README.md#작업-공간과-파일-주고받기) · [동기화와 문서 캐시](server/shared/README.md#파일-변경-감지와-문서-캐시)

[M18 · Android 격리 실행 환경 및 범용 셸 구축](https://github.com/Yushin-L/android-agent/milestone/19) · [단말 검증 #149](https://github.com/Yushin-L/android-agent/issues/149)

[M17 · 예약 작업 실행 권한 및 자동화 고도화](https://github.com/Yushin-L/android-agent/milestone/18) · [권한 설정과 실행 규칙](server/shared/README.md) · [M15 · 작업 공간별 FreeHand 예약 작업](https://github.com/Yushin-L/android-agent/milestone/16)

## 개발과 운영

- Android 10 이상 ARM64를 대상으로 빌드한다. [0.43.17-freehand 배포 기록 #151](https://github.com/Yushin-L/android-agent/pull/151)과 [기기별 확인 범위 #22](https://github.com/Yushin-L/android-agent/issues/22)를 구분한다. 업데이트 설치에는 기존 서명키가 필요하다.
- [공유 브라우저](server/browser/README.md)에서는 사용자와 FreeHand가 대화별로 조작권을 주고받는다. [M10](https://github.com/Yushin-L/android-agent/milestone/11)에서 사용 흐름을 추적한다.
- [비공개 스킬 서버](server/skills/README.md)와 [피드백 서버](server/feedback/README.md)는 공통 인증을 사용한다. 사용자 피드백 대화는 비공개 DB에서 관리한다.
- 요구사항, 설계 결정과 검증 결과는 [GitHub 마일스톤](https://github.com/Yushin-L/android-agent/milestones)과 연결된 이슈에 기록한다. 병합, 운영 배포와 실기기 검증은 각각 구분한다.

`deploy/`, `docs/`, `docx/`, `reference/`, `experiments/`, `experiemtns/`는 로컬 자료로 보존하고 Git에서 제외한다. 기존 docs 9개는 기록 이슈 #1–#9에 이관했다. 새 계획을 docs에 쌓지 않는다. 인증정보·장치 토큰·서명키·DB·APK는 커밋하지 않는다.

<details>
<summary>Codex 기반 앱 0.42.2까지의 배포 기록과 당시 검증 범위</summary>

아래는 이전 버전의 배포 기록이다. **0.42.2 / versionCode 89**에서는 같은 작업 공간의 대화를 독립적으로 실행하고 각각 중지할 수 있다. [0.42.2 배포 및 검증 #62](https://github.com/Yushin-L/android-agent/issues/62#issuecomment-7554726723).

0.41.3부터 응답 중 입력창에서 중지하거나 진행 중인 작업에 추가 메시지를 보낼 수 있다. 브라우저 탭과 공유 웹의 로고, Android 런처에 같은 제비 아이콘을 사용한다. 채팅의 실행 상태 표식이 최근 갱신 여부를 보여주고, 저장된 인증정보를 사용하는 API 호출은 작업 기록에 대상 서버·요청·응답 상태를 표시한다. [배포 및 검증 #78](https://github.com/Yushin-L/android-agent/issues/78). 이번 버전에서도 웹과 폰은 서버의 쓰레드 목록을 공유하고 입력한 기기에서 턴을 실행한다. Android 앱은 웹과 같은 작업 공간 목록·대화·파일·설정을 사용하고, 폰에서 보낸 요청은 폰의 Codex로 실행한다. [앱·웹 UI 통합 #95](https://github.com/Yushin-L/android-agent/issues/95). 각 쓰레드는 루트 `AGENTS.md`에 역할과 스킬 목록을 두고, 웹과 폰에서 같은 `skills/<이름>/SKILL.md`를 읽는다. 대화 화면에는 메시지와 요청에 첨부한 파일이 표시되고, 승인이 필요하면 현재 요청을 확인할 수 있다. [실행 기록과 웹 로그인 전환 #68](https://github.com/Yushin-L/android-agent/issues/68). [공유 대화 UI #67](https://github.com/Yushin-L/android-agent/issues/67) · [APK 다운로드](https://168.107.63.17/android-agent/) · [공유 대화 웹](https://168.107.63.17/shared/). [쓰레드 파일·미리보기 M8](https://github.com/Yushin-L/android-agent/milestone/9) · [공유 대화의 Android 앱 기능 M9](https://github.com/Yushin-L/android-agent/milestone/10).

0.28.0부터 공유 서버를 구성하면 웹·폰에서 같은 대화를 이어 쓰고 웹 입력은 Ubuntu, 폰 입력은 Android 네이티브 Codex에서 실행한다. [공유 서버 실행 및 앱 연결](server/shared/README.md) · [M7 작업과 검증](https://github.com/Yushin-L/android-agent/milestone/8).

이전 배포 **0.27.2 / versionCode59**: 앱 **설정 → 웹 연결**에 배터리 제한 상태·설정과 폰 연결 진단 복사를 모았다. 웹은 자동 복구 전의 중단 기록과 최근 연결 시도를 보존하고, 폰은 전원·네트워크·서비스·WebView 응답 상태를 제한된 크기로 저장한다. 대화·인증정보·IP 주소는 진단에 포함하지 않는다. [원격 웹](https://140.245.79.96/android-agent/remote/) · [진행·검증 #60](https://github.com/Yushin-L/android-agent/issues/60). Android 빌드·서명과 Linux Chromium/TURN 회귀를 검증했으며 실제 폰의 화면 꺼짐 원인 확인은 남아 있다.

이전 배포 **0.25.4 / versionCode54**: 기기 연결의 기본값을 TURN 중계로 바꿨다. 설정 없이 6자리 코드로 연결한다. [진행·검증 #58](https://github.com/Yushin-L/android-agent/issues/58).

이전 배포 **0.25.3 / versionCode53**: 고정 서버 설정을 자동으로 가져오고 TURN 임시 인증을 자동 발급한다. JSON 입력 없이 연결 방식과 6자리 코드만 사용한다. [시험 안내](server/connection/README.md) · [구현·검증 #58](https://github.com/Yushin-L/android-agent/issues/58). 실제 Android 연결 결과는 별도 확인 대상이다.

이전 배포 **0.25.2 / versionCode52**: 6자리 숫자 코드로 연결하고 응답을 자동 적용한다. 코드 교환 서버·웹·APK를 함께 배포했다. [시험 안내](server/connection/README.md) · [구현·검증 #58](https://github.com/Yushin-L/android-agent/issues/58). Android 실기기 연결 결과는 별도 확인 대상이다.

이전 배포 **0.25.1 / versionCode51**: 연결 전·실패·종료 후에도 진단 기록을 복사할 수 있다. 후보 유형·ICE 상태·경로별 검사 요청/응답·DTLS/SCTP 상태를 기록하며 주소·SDP·인증값은 제외한다. [변경·검증 #58](https://github.com/Yushin-L/android-agent/issues/58). 서버 자동 업로드는 없고 실기기 결과는 별도 확인 대상이다.

이전 배포 **0.25.0 / versionCode50**: 설정의 기기 연결 테스트와 PC 브라우저 간 직접·TURN 중계 시험. [진행 #58](https://github.com/Yushin-L/android-agent/issues/58) · [PC 연결 테스트 웹](http://140.245.79.96/android-agent/web-service/) · [시험 안내](server/connection/README.md). 서버 브라우저 검증과 Android 빌드를 마쳤으며, PC Wi-Fi ↔ 폰 LTE/5G 실기기 결과는 미확인이다.

이전 배포 0.24.1: [런타임 업데이트 #22](https://github.com/Yushin-L/android-agent/issues/22), [모델 목록 #27](https://github.com/Yushin-L/android-agent/issues/27), [위젯 실행 요청 #47](https://github.com/Yushin-L/android-agent/issues/47), [승인 후 화면 실행 #49](https://github.com/Yushin-L/android-agent/issues/49). Codex Android 런타임을 **0.160.0-termux.2**로 올렸다. 기본 카탈로그에 GPT-6.1 Sol이 포함되며 UI는 계속 `model/list` 응답을 사용한다. 위젯에 요청 종류·개수와 확인 버튼을 표시하고 키보드 없이 승인창을 연다. 실행 버튼은 승인창이 닫히고 화면 포커스가 돌아온 뒤 요청을 전달한다. 전체 회귀·Android 빌드·기존 서명·공개 APK/페이지 바이트 대조 PASS. 실제 폰의 새 런타임 기동·계정 모델 목록·One UI 실행은 미검증이다.

이전 배포 0.24.0: [Android 공통 실행 기반 #53](https://github.com/Yushin-L/android-agent/issues/53). [SDK·권한·비동기 #54](https://github.com/Yushin-L/android-agent/issues/54), [Provider·URI·Activity 결과 #55](https://github.com/Yushin-L/android-agent/issues/55), [이벤트·예약 #56](https://github.com/Yushin-L/android-agent/issues/56), [접근성·화면 캡처 #57](https://github.com/Yushin-L/android-agent/issues/57)의 구현 패치를 한 APK에 통합했다. 전체 회귀·Android 빌드·기존 서명·공개 APK/페이지 전체 바이트 대조 PASS. 실제 폰에서의 권한·센서·예약·화면 동작은 미검증이며 각 이슈의 실기기 항목은 열어 둔다.

이전 배포: **0.23.3 / versionCode47** · [위젯 표 전용 렌더링 #47](https://github.com/Yushin-L/android-agent/issues/47). 표에 헤더 배경과 행·열 구분선을 적용하고 긴 셀의 텍스트 목록 전환을 제거했다. 넓은 표는 첫 열을 반복하는 2~3열 표로 나누어 표시한다. 위젯 회귀·Android 빌드·기존 서명·공개 APK/페이지 전체 바이트 대조 PASS. One UI 실기기 렌더링 확인은 남아 있다.

0.23.2 기능: **0.23.2 / versionCode46** · [채팅으로 API 인증정보 등록 #24](https://github.com/Yushin-L/android-agent/issues/24). 사용자가 토큰만 주고 연결을 요청하면 스킬의 이름·서버·헤더를 채워 암호화 저장소에 등록한다. 응답은 메타데이터만 반환하며 기존 값 보호·동일 서버 토큰 교체를 지원한다. 채팅/도구 인자 기록에는 사용자가 준 토큰이 남는다. 회귀·빌드·기존 서명·공개 파일 대조 PASS, 실제 폰/Notion 인증은 별도 확인 대상이다.

0.23.1 기능: [위젯 표시 #47](https://github.com/Yushin-L/android-agent/issues/47) · [앱 단위 허용·승인 알림 #48](https://github.com/Yushin-L/android-agent/issues/48). 표·코드·체크박스 표시와 처리된 알림 정리를 유지한다.

0.23.0 기능: [스킬 기반 API 인증정보 #24](https://github.com/Yushin-L/android-agent/issues/24). 앱 내부 암호화 보관과 허용 HTTPS 서버에 대한 인증 헤더 주입, 플러그인·앱/커넥터 기본 비활성화를 유지한다.

이전 배포: [쓰레드별 스킬·서버 저장소 #51](https://github.com/Yushin-L/android-agent/issues/51). 로컬 등록·수정·삭제·복원·검색과 서버 업로드·다운로드를 제공한다. **기존 피드백 연결을 함께 사용하므로 별도 스킬 인증은 필요 없다.** 서버·앱 회귀, 운영 HTTPS와 공개 APK 전체 바이트 대조를 마쳤다. 실기기 확인과 외부 백업 운영은 남아 있다.

이전 패치: [설정 화면 정리 #50](https://github.com/Yushin-L/android-agent/issues/50). 설정을 계정·홈 화면과 대화창·백그라운드와 알림·피드백·앱 정보와 업데이트로 나누고, 현재 쓰레드의 승인 설정은 별도 영역으로 표시한다.

이전 패치: [위젯 코드·표 블록 #47](https://github.com/Yushin-L/android-agent/issues/47#issuecomment-5971623909), [앱 기본·쓰레드별 실행 정책 #48](https://github.com/Yushin-L/android-agent/issues/48), [공통 Intent 실행·스킬 재사용 #49](https://github.com/Yushin-L/android-agent/issues/49). 코드·표 블록 표시, 앱 기본/쓰레드별 실행 정책, 공통 Activity Intent와 실제 receipt에 연결된 스킬 저장을 구현했다. 서버 테스트와 실기기 검증 범위는 각 이슈에서 구분한다.

**0.21.2**는 앱 기본 승인 방식과 상속을 제거한다. 승인 방식은 GUI 쓰레드별로 `/permissions`에서 선택한다. 새 쓰레드는 자동 심사로 시작하고 기존 쓰레드의 적용값은 유지한다. 같은 쓰레드의 `/new`·`/resume`에서도 선택을 유지한다.
**0.21.1**은 조회 전용 모드와 0.21.0의 Codex 셸 차단을 제거한다. 각 쓰레드의 `/permissions`에서 **자동 심사 / 전체 허용 / 직접 확인**을 선택한다. 자동 심사는 Codex의 승인 요청을 별도 모델에 보내며, 전체 허용은 `danger-full-access` + `never`를 적용한다. 기존 설정은 자동 심사로 이전하고 기존 대화의 실행 환경도 복구한다. 앱의 HTTP·Intent 도구는 자동 심사/전체 허용에서 추가 확인 없이 실행하며, 네이티브 심사 모델의 별도 심사 대상은 아니다. Android 권한과 백그라운드 Activity 제한은 그대로 적용된다.
**0.21.0**의 위젯 코드·표 블록, 공통 Activity Intent 실행 기록 및 검증된 스킬 저장은 유지한다. Intent 전달은 실제 업무 완료 검증과 구분한다.
**0.20.3**은 위젯 하단을 입력창 모양과 별도 첨부 버튼으로 변경했다. **0.20.2**는 위젯 Markdown의 표·취소선 누락과 긴 메시지의 서식 단절을 수정했다. 표는 텍스트 행으로 표시한다. **0.20.1**은 위젯을 내부 채팅처럼 오른쪽 사용자 말풍선·답변 본문으로 맞추고 전체 대화 버튼을 제거했다. 쓰레드 변경 후 기록 로딩이 끝나면 마지막 메시지로 이동한다([#47](https://github.com/Yushin-L/android-agent/issues/47)).
**0.20.0**은 One UI의 큰 대화 위젯과 사진·파일 첨부를 지원하는 입력 전용 화면을 추가했다. 위젯에서 세로 스크롤·쓰레드 선택·새 대화·전체 대화 진입을 제공하고, 전송 수락 후 입력 화면을 닫는다. 설계와 검증은 [#47](https://github.com/Yushin-L/android-agent/issues/47)에서 관리한다.
**0.19.0**은 One UI 등 기존 홈을 유지하는 플로팅 대화 버튼과 작은 대화창을 제공한다. 설정에서 다른 앱 위 표시 권한을 허용하고 대화 버튼을 켠다. 대화창의 접기/끄기, 쓰레드 전환·새 대화를 제공한다. 사용자 의도에 맞지 않았던 0.18.0의 기본 홈 등록/선택 기능은 제거했다. 검증 범위는 [#21](https://github.com/Yushin-L/android-agent/issues/21)을 따른다.
**0.17.1**은 설정에 현재 버전과 업데이트 페이지 열기 버튼을 추가했다([#22](https://github.com/Yushin-L/android-agent/issues/22)).
**0.17.0**은 사용자 요청으로 캘린더·시계 전용 연결/도구/권한/설정/실행 카드와 기본 사용 지침을 제거했다([#46](https://github.com/Yushin-L/android-agent/issues/46)). 범용 앱 탐색·문서 조사·HTTPS·JavaScript·스킬 기능을 유지한다. 과거 대화/저장 스킬의 영향을 피하려면 새 GUI 작업 공간에서 테스트한다. 기존 일정/알람과 대화·스킬은 삭제하지 않는다. 모델 자체의 사전학습 지식을 제거하는 것은 아니다. 아래 버전별 설명은 과거 구현 기록이다.

2026-10-01 기준 현황과 다음 작업 순서는 [기준선 정리 #44](https://github.com/Yushin-L/android-agent/issues/44)에 기록했다.

공유 스킬 저장소에 `google-workspace`(개인 캘린더 연결)와 `calendar-event-management`(일정 조회·등록·변경) 첫 버전을 등록했다. 공유 웹용 검색·설치와 Google 승인 흐름의 배포 상태는 [작업 기록 #96](https://github.com/Yushin-L/android-agent/issues/96)에서 확인한다.

공유 스킬: [Notion PAT API 스킬](skills/notion-api/SKILL.md) · 비공개 서버에 `notion-api` revision 2 등록. 폰의 `notion.personal` 인증정보를 참조하며 앱 0.23.2 이상에서 채팅 등록 흐름으로 사용할 수 있다. 대역 실행 검증을 마쳤고 실제 PAT/폰 연결 확인은 남아 있다. [작업 기록 #24](https://github.com/Yushin-L/android-agent/issues/24).

## 0.11.1까지의 기반 기능

| 영역 | 구현 내용 | 기록 |
|---|---|---|
| 대화 | GUI 쓰레드 생성·선택·삭제, /new·/resume, 쓰레드별 /model, 스트리밍·중단·명령 자동완성 | [M2](https://github.com/Yushin-L/android-agent/milestone/3) |
| 채팅 UI | 민트 라이트/다크·Pretendard, 사용자 우측 말풍선, Markdown·표·코드 복사, 개별/연속 도구 접기 | [#35](https://github.com/Yushin-L/android-agent/issues/35), [#37](https://github.com/Yushin-L/android-agent/issues/37), [#40](https://github.com/Yushin-L/android-agent/issues/40), [#43](https://github.com/Yushin-L/android-agent/issues/43) |
| 파일 | 사진/파일 첨부, 쓰레드별 작업 폴더, 파일 도구·Android 셸, 다운로드·저장·공유·다중 삭제 | [#29](https://github.com/Yushin-L/android-agent/issues/29), [#30](https://github.com/Yushin-L/android-agent/issues/30), [#31](https://github.com/Yushin-L/android-agent/issues/31), [#38](https://github.com/Yushin-L/android-agent/issues/38) |
| 탐색·미리보기 | 폴더 이동·검색·정렬, Markdown/HTML 읽기, 채팅 로컬 파일 링크 | [#34](https://github.com/Yushin-L/android-agent/issues/34), [#39](https://github.com/Yushin-L/android-agent/issues/39) |
| 실행 유지 | foreground service, 작업 알림, 실행 저널·Codex 기록 기반 복원 | [#18–#20](https://github.com/Yushin-L/android-agent/milestone/5) |
| 피드백 | 비공개 DB에 접수·질문·답변·배포 안내. 일회용 등록 코드, GitHub 로그인 불필요 | [#41](https://github.com/Yushin-L/android-agent/issues/41) |

0.17.0에서 제거한 과거 알람·타이머 연결은 [#36](https://github.com/Yushin-L/android-agent/issues/36), 0.13.0의 캘린더 연결은 위 #45를 따른다. Notion OAuth/remote MCP, 홈 런처, 예약 작업, 자동 개발 실행·푸시 알림·자동 업데이트 설치는 아직 구현하지 않았다. Notion PAT 기반 REST API는 위 공유 스킬로 제공하며 실제 계정 검증은 별도다.

## Codex 기반 앱의 구조와 경계

- GUI 쓰레드는 `workspaces/<GUI UUID>/` 작업 폴더와 여러 Codex 대화 세션을 포함한다. GUI UUID와 Codex thread ID는 서로 다르다.
- Codex는 대화 원본·맥락·실행 이력을, 앱은 GUI 매핑·화면 상태·실행 상태를 관리한다.
- `/new`와 `/resume`은 같은 GUI 작업 폴더를 사용한다. 새로운 dynamic 도구는 `/new`로 생성한 대화에서 사용한다.
- 앱 파일 도구는 작업 폴더 경계를 검사한다. 네이티브 셸은 같은 Android 앱 UID로 실행되며 쓰레드 간 OS 격리를 보장하지 않는다.
- 서브에이전트는 자연어 요청으로 사용하며 별도 관리 UI는 두지 않는다. Android에서의 실제 서브에이전트 실행은 별도 검증 대상이다.
- 파일 삭제는 되돌릴 수 없고 쓰레드 삭제 시 내부 작업 폴더도 제거한다. 외부로 내보낸 사본은 유지한다.
- HTML은 읽기용 미리보기다. JavaScript 실행이나 임의 HTML 앱 실행 환경이 아니다.
- 피드백 내용은 공개 GitHub에 올리지 않는다. 앱에서 조회를 요청하면 서버 기록을 읽으며 개발 에이전트 자동 실행·실시간 알림은 없다.

## 0.11.1 기준 검증 상태

Samsung SM-S931N / Android 16에서 Codex 기동·ChatGPT 인증 재사용·모델 응답·배터리 도구 왕복·후속 대화를 확인했다([#8](https://github.com/Yushin-L/android-agent/issues/8)). 제품 UI는 후속 사용자 사용 결과를 거쳐 0.11.1 기준 수용되었다. 실제 사용자 피드백 접수도 확인했다.

서버에서는 파일/세션/모델/실행 저널/문서 경계 등 10개 테스트 묶음과 비공개 피드백 API 왕복을 검증했다. APK 컴파일·서명과 공개 다운로드 바이트 일치도 확인했다. 각 실행 시점과 범위는 이슈 기록을 따른다. 이번 기준선 정리에서 테스트를 다시 실행한 것은 아니다.

남은 확인: Android 화면 꺼짐·OS 종료·재부팅·삼성 전원 정책, 파일 picker/저장/삭제 실패 조합, WebView와 링크, 큰 글씨·TalkBack·회전, 타 기기 및 16KB 페이지 호환성. 일반적인 UI 수용이나 서버 테스트를 이 항목들의 검증 완료로 해석하지 않는다.

## 초기 마일스톤

| 마일스톤 | 0.11.1 기준 상태 |
|---|---|
| [M0 · 제품 방향과 참조 조사](https://github.com/Yushin-L/android-agent/milestone/1) | 완료된 조사 기준선 |
| [M1 · Android Codex 실행 경로 검증](https://github.com/Yushin-L/android-agent/milestone/2) | 기동·인증·모델·배터리·후속 대화 기준선 완료 |
| [M2 · 쓰레드·세션 관리와 대화 UI](https://github.com/Yushin-L/android-agent/milestone/3) | 기반 구현 완료 · 현재 UI 수용 · 접근성/기기별 확인 별도 |
| [M3 · Android 행동 도구 확장](https://github.com/Yushin-L/android-agent/milestone/4) | 파일·문서·피드백 구현 · 앱 행동/외부 서비스 연결 미구현 |
| [M4 · 실행 수명과 중단 복구](https://github.com/Yushin-L/android-agent/milestone/5) | 실행 유지·복원 구현 · Android 수명/장애 검증 남음 |
| [M5 · 홈 통합과 배포 범위](https://github.com/Yushin-L/android-agent/milestone/6) | 홈·지원 범위·배포/운영 정책 후속 |
| [M6 · PC·웹 연결과 폰 에이전트 원격 활용](https://github.com/Yushin-L/android-agent/milestone/7) | 실기기 TURN 연결 확인 (#58), 선택 대화 원격 실행 구현 (#59), 실기기 실행 확인 대기 |

당시 배포의 구현·검증은 [Android 실행 기반 #53](https://github.com/Yushin-L/android-agent/issues/53)과 하위 이슈에서 관리한다. 이전 기능은 [스킬 기반 인증정보 #24](https://github.com/Yushin-L/android-agent/issues/24)와 [스킬 저장소 #51](https://github.com/Yushin-L/android-agent/issues/51)에서 관리한다. [실행 안정성 M4](https://github.com/Yushin-L/android-agent/milestone/5)와 [배포·인증정보 운영 #22](https://github.com/Yushin-L/android-agent/issues/22)의 실기기·운영 확인은 남아 있다. [PC·웹 연결 조사 #52](https://github.com/Yushin-L/android-agent/issues/52)는 M6의 조사 기록이며, 연결 검증은 [#58](https://github.com/Yushin-L/android-agent/issues/58), 원격 대화 구현은 [#59](https://github.com/Yushin-L/android-agent/issues/59)에서 관리한다.

</details>
