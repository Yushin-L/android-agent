# 비공개 스킬 저장소

요구사항·진행·검증 원본: [#51](https://github.com/Yushin-L/android-agent/issues/51). 피드백 서버와 별도 DB를 사용하며, 인증은 기존 피드백 서버 연결을 함께 사용한다. 개인 저장소이며 공개 마켓이 아니다.

## 계약

HTTPS JSON POST `/android-agent-skills/{operation}`. Android 요청은 기존 피드백 Bearer 장치 토큰으로 인증한다. 스킬 서버는 매 요청마다 피드백 `/identity`를 전용 인증서·hostname 확인을 거친 HTTPS로 조회한다. 피드백 서버의 안정적인 ownerId를 repositoryId로 사용하고 `skills` scope를 확인한다. 토큰을 복제·캐시하지 않아 폐기 이후 요청은 거절된다. 인증 서비스 장애 시에도 거절한다. 앱의 추가 연결 코드/인증 화면은 없다.

- 공유 웹의 `SkillReader` 인증은 지정한 한 소유자의 활성 스킬 검색과 버전 조회에만 접근한다. 별도 `SkillPublisher` 인증은 같은 소유자의 `upload`만 허용하며 신규 게시 시 기존 활성 이름과의 중복을 검사한다. 연결 설정은 [공유 웹 운영 안내](../shared/README.md)를 따른다.
- `status`, `search(query,cursor,limit,includeDeleted)`, `inspect(skillId,revision)`, `versions(skillId)`.
- `upload(repositoryId,requestId,expectedRevision,content,packageHash,skillId?)`: 새 항목은 expectedRevision=0, 기존 항목은 현재 revision 필요.
- `remove(repositoryId,requestId,skillId,expectedRevision)`, `restore(...,revision)`.
- `receipt(requestId)`: 응답 유실 후 기존 변경의 결과 조회. 동일 ID·payload는 같은 결과, 다른 payload는 오류. 충돌 응답도 저장한다.
- 별도 `pair`/`revoke` API는 운영 모드에서 거절한다. 기존 피드백 연결/해제가 양쪽에 적용되며 로컬 파일과 원격 패키지는 보존한다.

`content`는 UTF-8 JSON 원문 문자열이며 packageHash는 **그 원문 바이트의 SHA-256**이다. 해시 계산 전에 JSON을 다시 직렬화하지 않는다. 내부 필드는 schemaVersion=1/name/description/tags/files 및 선택 runtime/entrypoint/inputSchema/requiredCapabilities/sources/appVersionAssumptions. 파일은 경로→텍스트 값이며 SKILL.md 필수다. 압축파일 추출과 바이너리·심볼릭 링크를 지원하지 않는다. 32개 파일, 파일당 128 KiB, 패키지 256 KiB, HTTP 입력 600,000 bytes. 이름은 64자 이하 영문 소문자 slug. 상대 ASCII 경로만 허용한다.

SQLite 트랜잭션에 원본 패키지·불변 revision·검색 인덱스·중복 요청 결과를 함께 저장한다. 별도 파일과 DB의 불일치가 없다. 저장소당 1,000개 항목, 항목당 256 revisions, 원문 합계 256 MiB, 일 1,000번 변경 한도를 둔다. 삭제는 tombstone이며 일반 검색에서 제외된다. 영구 삭제와 자동 이력 정리는 제공하지 않으며 모든 버전을 유지한다. 운영자가 quota를 확인하고 확장/보존 정책을 별도 합의해야 한다.

검색은 저장 시 만든 NFC·소문자 본문과 Unicode 단일 문자/두 문자 인덱스를 사용한다. 질의 단어를 AND 부분 일치로 검사해 한글·영문 혼합 질의를 지원한다. 결과는 skillId 오름차순, cursor는 마지막 skillId, 페이지 1~50개. 변경되지 않은 집합에서 순서가 안정적이다. 패키지 전문은 inspect에서만 반환한다.

## 운영

`STATE_DIR`에 skills.sqlite를 저장한다. TLS 인증서/키는 `/secrets/tls.crt`, `/secrets/tls.key`. 배포 명세는 [kubernetes.yaml](kubernetes.yaml), 전용 HTTPS 주소는 `https://skills.android-agent.140.245.79.96.sslip.io:80/android-agent-skills/`이다. 앱은 별도 공개 인증서로 TLS와 hostname을 확인한다. private key/DB/연결 코드는 Git과 정적 APK 공개 폴더에 두지 않는다.

프로젝트 루트에서 관리자 CLI:

```sh
python3 server/skills/admin.py --state deploy/skills/state list
python3 server/skills/admin.py --state deploy/skills/state backup /private/backup/skills.sqlite
python3 server/skills/admin.py --state /new/empty/recovery restore /private/backup/skills.sqlite --sha256 EXPECTED_HASH
python3 server/skills/admin.py --state /new/empty/recovery verify
```

등록 코드는 기존 `server/feedback/admin.py pair`에서 발급하며 24시간·1회용이다. 이미 피드백이 연결된 앱은 재등록하지 않는다. 재연결은 `pair --recover-feedback ID` 또는 `pair --recover-owner OWNER_ID`로 기존 소유자를 복구한다. `owners`는 토큰 없이 소유자 ID 목록을 보여준다. 복구 시 기존 토큰은 폐기하고 ownerId와 두 서비스의 데이터 소유권을 유지한다. 새 일반 pair는 새 소유자이며 기존 저장소로 자동 연결하지 않는다. 이번 통합은 기존 단일 장치 복구 방식을 유지하며 다중 기기 계정 관리를 구현했다고 표시하지 않는다.

운영 환경변수 `FEEDBACK_IDENTITY_URL`, `FEEDBACK_CA`, 선택 `FEEDBACK_CONNECT_HOST`로 인증 서버의 HTTPS endpoint·전용 CA·클러스터 서비스 주소를 지정한다. 인증 URL은 필수이며 미설정 시 서버가 시작하지 않는다. 패키지 DB에 인증 토큰이나 피드백 본문을 저장하지 않는다. Backend의 독립 인증 경로는 격리 테스트용이고 운영 HTTP 서버에서는 사용하지 않는다.

백업은 SQLite online backup으로 repositoryId·모든 패키지·이력·삭제 상태·인덱스·receipt를 함께 보존한다. restore는 새 디렉토리만 허용하고 파일 hash와 DB 무결성·패키지 hash를 검사한다. **같은 서버의 복원 테스트는 서버 장애 대비 증거가 아니다. 별도 보관 위치·자동 주기·보존 기간은 아직 설정되지 않았다.** 업로드하지 않은 폰 스킬·대화는 이 백업에 포함하지 않는다. 통합 인증의 ownerId/credential 매핑은 피드백 DB 백업으로 별도 보존해야 하며 스킬 DB만으로 인증 복구가 끝난다고 표시하지 않는다.

## 검증

```sh
python3 -m unittest discover -s server/skills -p 'test_*.py'
python3 -m unittest discover -s server/feedback -p 'test_*.py'
```

앱 SkillsTest는 SKILLS_SERVER_PATH가 제공되면 실제 Python SQLite backend와 Java capability를 subprocess로 연결해 두 GUI 왕복을 검사한다. 이는 HTTPS나 Android 실기기 결과와 별개다. 앱 JVM 회귀, Android 빌드, 공개 서버 대조 및 실기기 확인 결과는 #51에 구분해 기록한다.
