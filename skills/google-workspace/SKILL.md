---
name: google-workspace
description: 공유 웹 브라우저에서 모든 작업 공간에서 공유하는 개인 Google 캘린더를 처음 연결하거나 재연결한다.
---

웹과 폰의 모든 작업 공간은 소유자의 연결 하나를 함께 쓴다. 연결 해제는 모든 공간에 적용된다. Android에서는 `credentials/list`로 상태를 확인하고 `network.http/request`로 아래 API를 호출한다. HTTP 202와 `retryAfterConnection=true`를 받으면 설정 → 인증정보 → Google 캘린더 → 연결 관리에서 브라우저로 승인한 뒤 다시 요청하도록 안내한다.

공유 웹 대화에서 연결을 요청받으면 `credential_list`로 `google-calendar-personal` 상태를 확인한다. 연결 여부만 확인하거나 연결 링크가 필요하면 `credential_request`로 `https://www.googleapis.com/calendar/v3/calendars/primary`에 GET을 보낸다. 성공하면 반환된 캘린더와 시간대를 알려준다. 일정 작업도 요청받았으면 원래 작업에 맞는 메서드·URL·JSON 문자열 본문을 사용한다. 현재 작업 공간에 `calendar-event-management`가 있으면 일정 형식과 결과 해석을 참고한다.

웹 요청 결과가 HTTP 202이고 JSON 본문의 `status`가 `authorization_required`이면 서버가 반환한 `connectUrl`을 **Google 캘린더 연결** 링크로 전달한다. 사용자는 15분 안에 공유 웹에 로그인한 브라우저에서 링크를 연다. 데스크톱 클라이언트 ID·시크릿 입력란이 보이면 Google Cloud 데스크톱 앱 정보를 그 비공개 페이지에 입력한다. 새 탭에서 Google 승인을 마치고 주소창의 전체 로컬 주소를 원래 페이지에 붙여넣어 **인증정보 등록**을 누른다. 이 주소나 시크릿은 대화에 올리지 않는다. 서버가 등록을 마치면 같은 대화로 돌아온다. 승인 후 서버가 소유자별로 인증정보를 암호화해 저장한다. 에이전트는 토큰이나 승인 코드를 채팅으로 받지 않는다. 연결 성공은 승인 후 기본 캘린더 조회 결과로 확인한다. 승인 대기 중에는 같은 요청을 반복하지 않는다.

이미 연결된 계정은 다른 작업 공간에서도 기존 승인을 사용한다. 재승인이 필요한 경우에도 웹에서 연결한다. 서버가 “Google 캘린더 OAuth 운영 설정이 필요합니다”라고 응답하면 링크 발급이 보류된 이유와 운영자가 확인할 항목(캘린더 서비스 활성화와 공유 웹 주소 설정)을 알려준다. 설정이 적용된 뒤 새 링크를 요청한다.
