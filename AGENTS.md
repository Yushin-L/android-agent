# Android Agent 작업 규칙

## M11 실험 브랜치

- `/home/opc/android-agent` 한 클론에서 작업한다. `main`은 Codex 운영 소스의 기준이고, Ubuntu·Android FreeHand 구현과 비교 시험은 `feature/m11-freehand-harness`에서 진행한다. [M11](https://github.com/Yushin-L/android-agent/milestone/12) · [검증 기준 #97](https://github.com/Yushin-L/android-agent/issues/97)
- 후보 이미지는 커밋별 고유 태그로 빌드하고 임시 컨테이너와 테스트 DB로 확인한다. 운영 배포 시 검증한 이미지 참조를 명시적으로 선택한다.
- 실사용 결과를 본 뒤 사용자가 채택하면 병합과 배포를 진행한다. 보류하거나 실험을 끝내면 결과를 이슈에 남기고 운영은 Codex로 계속한다.

## 작업 원본

- GitHub 저장소: https://github.com/Yushin-L/android-agent
- 요구사항·설계 결정·진행 상황은 GitHub 마일스톤과 연결된 이슈에서 관리한다.
- 작업 시작 전에 해당 마일스톤과 이슈의 최신 본문·논의를 확인한다. 변경 이유와 완료 증거는 해당 이슈에 기록한다.
- 로컬 `docs/`는 이전 조사 기록이다. 새 계획을 `docs/`에 축적하지 않는다. README에는 프로젝트 진입점과 GitHub 작업 링크를 유지한다.
- `deploy/`, `docs/`, `docx/`, `reference/`, `experiments/`, `experiemtns/`는 Git 추적에서 제외한다. 로컬 자료는 유지하고 강제 추가하지 않는다.
- 앱 소스가 현재 `experiments/`에 있다는 사실을 제품 소스가 이미 공개 저장소에 존재하는 것으로 설명하지 않는다. 제품 소스 구조는 별도 이슈에서 구현한다.

## 제품 구조

- 폰 자체가 에이전트의 실제 행동 환경이다. 모델 추론은 원격이어도 된다.
- GUI 쓰레드는 작업 공간이고 여러 Codex 대화 세션을 포함할 수 있다. GUI ID와 Codex thread ID를 구분한다.
- GUI에서 쓰레드 생성·목록·선택, 쓰레드 안에서 `/new`·`/resume`을 제공한다.
- Codex가 대화 원본·맥락·실행 이력을 관리한다. 앱은 GUI 매핑과 화면 상태를 관리한다.
- 서브에이전트는 사용자의 자연어 요청으로 활용한다. 기본 화면에 하위 작업 트리나 별도 에이전트 관리 화면을 만들지 않는다.
- 사용자 화면을 임의로 바꾸지 않는 요구를 유지하고, 실제 도구 실행과 모델의 설명을 구분한다.

## Android UI·UX 작업 흐름

- Codex와 FreeHand가 함께 쓰는 UI·UX는 `main`에서 `feature/android-ui-ux`를 분기해 개선한다. Codex 기준으로 화면과 동작을 검증한 뒤 `main`에 병합한다.
- M11 시험에 반영할 때는 `feature/m11-freehand-harness`에서 `git merge main`을 실행한다. 배포 기록이 참조하는 커밋 ID를 유지하고, 같은 UI 흐름을 FreeHand에서도 검증한 뒤 시험 배포한다.
- 폰 WebView가 표시하는 채팅·파일 목록·입력창은 `server/shared/web/`에서 수정하고 서버 배포로 반영한다. 페어링·기기 설정·네이티브 뒤로 가기는 `app/`에서 수정하고 APK 업데이트로 반영한다. 승인 방식처럼 하네스에 따라 동작이 다른 안내는 각 브랜치의 실제 동작에 맞춘다. [앱·웹 UI 통합 #95](https://github.com/Yushin-L/android-agent/issues/95)

## 디자인 기준

- Linear의 차분한 정보 계층과 여백, Material 3의 Android 상호작용을 참고한다.
- 민트 회색·녹색 팔레트(#32, 기존 따뜻한 회색을 대체), Pretendard, 본문 17sp/줄 높이 27sp를 기준으로 한다.
- 라이트·다크 및 시스템 글자 크기 설정을 반영한다. 정확한 색상과 합의 내용은 GitHub 디자인 이슈를 따른다.

## 검증과 배포

- 실기기 결과, 서버 대조 결과, 정적 소스 분석을 구분한다. 기록 이슈가 닫혔다고 본문의 모든 기능이 구현된 것은 아니다.
- 사용자 인증정보·서명키·계정 설정·빌드 산출물을 커밋하지 않는다.
- 실제 확인 범위에 맞게 결과를 기록하고, 미검증 내용을 완료로 처리하지 않는다.
