---
name: calendar-event-management
description: 개인 기본 Google 캘린더의 기간 조회, 중복 없는 일정 등록, 단건 변경과 재조회 결과를 처리한다.
---

웹에서는 `credential_request`, Android에서는 `network.http/request`에 `credential="google-calendar-personal"`, HTTP 메서드, URL과 필요한 JSON 문자열 본문을 전달한다. 기본 URL은 `https://www.googleapis.com/calendar/v3/calendars/primary`다. 현재 작업 공간에 연결된 계정이 있으면 바로 사용한다.

처음 연결하거나 재승인해야 하면 공유 웹 브라우저에서 진행한다. Android에서 HTTP 202와 `retryAfterConnection=true`를 받으면 설정 → 인증정보 → Google 캘린더 → 연결 관리에서 승인한 뒤 다시 요청하도록 안내한다. 웹에서 HTTP 202와 `status=authorization_required`를 받으면 반환된 `connectUrl`을 **Google 캘린더 연결** 링크로 보여준다. 사용자는 로그인한 브라우저의 비공개 연결 페이지에서 요청하는 데스크톱 클라이언트 정보를 입력한다. Google 승인 후 돌아온 전체 주소는 그 페이지에 붙여넣고 **인증정보 등록**을 누른다. 서버가 같은 대화에서 보관한 요청을 이어간다. OAuth 운영 설정 오류가 반환되면 링크를 발급할 수 없는 상태라고 알리고 쓰기 요청을 멈춘다.

- 기본 캘린더 ID와 시간대는 기본 경로에 GET을 보낸다. 지정한 기간은 `/events?timeMin=...&timeMax=...`로 조회한다. RFC 3339 오프셋을 포함하고 쿼리의 더하기 기호는 URL 인코딩한다. 브로커가 페이지를 넘겨 반복 일정의 개별 회차까지 조회한다.
- ‘내일’ 등의 날짜는 원래 요청 시점과 사용자의 시간대에서 확정한다. 기간·시간대·대상이 모호하면 확인한다. 서버에 보내는 시각 일정은 `{"dateTime":"2027-02-01T15:00:00+09:00"}` 형식이다. 종일 일정은 `date`를 쓰고 종료일은 포함하지 않는다.
- 등록은 `POST /events`에 제목(`summary`), `start`, `end`와 필요한 `location`만 보낸다. 변경은 조회로 식별한 정확한 ID의 `PATCH /events/{id}`에 요청 필드만 보낸다. 참석자 초대, 반복·특수 일정 수정, 삭제는 지원하지 않는다.
- 브로커는 중복 확인, 안정적인 생성 ID, 쓰기 후 재조회를 처리한다. `verified` 또는 `already_exists`의 일정 정보로 답한다. `written_unverified`는 저장 후 재조회 미확인, `write_unknown`은 쓰기 자체의 결과 미확인이다. 두 경우 모두 제공된 ID로 조회한 뒤 판단한다. 결과가 불확실한 쓰기를 다시 보내지 않는다.
