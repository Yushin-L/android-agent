# Android Agent 작업 규칙

## 운영 기준

- `/home/opc/android-agent` 한 클론에서 작업한다. `main`은 웹과 Android에서 FreeHand를 기본 실행기로 쓰는 운영 소스다. 새 작업은 최신 `main`에서 분기한다.
- [M11](https://github.com/Yushin-L/android-agent/milestone/12)에서 FreeHand를 채택하고 [Codex 실행 파일 의존성을 제거했다](https://github.com/Yushin-L/android-agent/pull/108). Codex 기반 앱 0.42.2는 [과거 비교 기준 #97](https://github.com/Yushin-L/android-agent/issues/97)이다.
- 후보 이미지는 커밋별 고유 태그로 빌드하고 임시 컨테이너와 테스트 DB로 확인한다. 운영 배포 시 검증한 이미지 참조를 명시적으로 선택한다. 배포 기록이 참조하는 커밋 ID를 유지한다.

## 작업 원본

- GitHub 저장소: https://github.com/Yushin-L/android-agent
- 요구사항·설계 결정·진행 상황은 GitHub 마일스톤과 연결된 이슈에서 관리한다.
- 작업 시작 전에 해당 마일스톤과 이슈의 최신 본문·논의를 확인한다. 변경 이유와 완료 증거는 해당 이슈에 기록한다.
- 로컬 `docs/`는 이전 조사 기록이다. 새 계획을 `docs/`에 축적하지 않는다. README에는 프로젝트 진입점과 GitHub 작업 링크를 유지한다.
- `deploy/`, `docs/`, `docx/`, `reference/`, `experiments/`, `experiemtns/`는 Git 추적에서 제외한다. 로컬 자료는 유지하고 강제 추가하지 않는다.
- 제품 소스는 `app/`과 `server/`에서 확인한다. 웹과 Android가 공유하는 FreeHand 실행기는 `server/shared/freehand_host/`에 있다.

## 제품 구조

- 웹 입력은 Ubuntu에서, 폰 입력은 Android 앱 안에서 FreeHand가 실행한다. 폰 자체가 실제 작업 환경이며 모델 추론은 원격에서 수행할 수 있다.
- GUI 쓰레드는 여러 대화를 담는 작업 공간이다. 작업 공간 ID, 공유 대화 ID, 턴 ID와 호스트별 FreeHand 세션 ID를 구분한다.
- GUI에서 쓰레드 생성·목록·선택, 쓰레드 안에서 `/new`·`/resume`을 제공한다.
- 공유 서버는 사용자 원문·응답·승인·실행 기록과 파일 버전을 보관한다. 각 호스트는 자체 세션과 편집 가능한 `transcript.json`을 관리하고, 앱은 GUI 매핑과 화면 상태를 관리한다. 다른 호스트의 기록을 인계할 때 도구를 다시 실행하지 않는다.
- 서브에이전트는 사용자의 자연어 요청으로 활용한다. 기본 화면에 하위 작업 트리나 별도 에이전트 관리 화면을 만들지 않는다.
- 사용자 화면을 임의로 바꾸지 않는 요구를 유지하고, 실제 도구 실행과 모델의 설명을 구분한다.

## Android UI·UX 작업 흐름

- 공용 UI·UX는 최신 `main`에서 `feature/android-ui-ux`를 분기하고 FreeHand 기준으로 웹과 Android의 화면·동작을 검증해 `main`에 병합한다.
- 폰 WebView가 표시하는 채팅·파일 목록·입력창은 `server/shared/web/`에서 수정하고 서버 배포로 반영한다. 페어링·기기 설정·네이티브 뒤로 가기는 `app/`에서 수정하고 APK 업데이트로 반영한다. 승인 안내는 각 실행 환경의 실제 동작에 맞춘다. [앱·웹 UI 통합 #95](https://github.com/Yushin-L/android-agent/issues/95)

## 디자인 기준

- Linear의 차분한 정보 계층과 여백, Material 3의 Android 상호작용을 참고한다.
- 민트 회색·녹색 팔레트(#32, 기존 따뜻한 회색을 대체), Pretendard, 본문 17sp/줄 높이 27sp를 기준으로 한다.
- 라이트·다크 및 시스템 글자 크기 설정을 반영한다. 정확한 색상과 합의 내용은 GitHub 디자인 이슈를 따른다.

## 검증과 배포

- 실기기 결과, 서버 대조 결과, 정적 소스 분석을 구분한다. 기록 이슈가 닫혔다고 본문의 모든 기능이 구현된 것은 아니다.
- 사용자 인증정보·서명키·계정 설정·빌드 산출물을 커밋하지 않는다.
- 실제 확인 범위에 맞게 결과를 기록하고, 미검증 내용을 완료로 처리하지 않는다.
