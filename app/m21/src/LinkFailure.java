package dev.androidagent.lab;

import io.github.muntashirakon.adb.LocalLink;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;

/** Safe for display and local evidence. Never retain a Throwable or include its message. */
final class LinkFailure {
    private enum Kind { TIMEOUT, REFUSED, NATIVE, KEYSTORE, TLS, CLOSED, ERROR }
    private final LocalLink.Stage stage;
    private final Kind kind;
    private final boolean pairing;

    LinkFailure(boolean pairing, LocalLink.Stage stage, Throwable error) {
        this.pairing = pairing;
        this.stage = stage;
        this.kind = category(error);
    }

    private static Kind category(Throwable error) {
        Kind result = Kind.ERROR;
        for (int i=0; i<8 && error!=null; i++, error=error.getCause()) {
            if (error instanceof SocketTimeoutException) return Kind.TIMEOUT;
            if (error instanceof java.net.ConnectException) return Kind.REFUSED;
            if (error instanceof LinkageError) return Kind.NATIVE;
            if (error instanceof GeneralSecurityException) return Kind.KEYSTORE;
            if (error instanceof javax.net.ssl.SSLException) result = Kind.TLS;
            if (error instanceof java.io.EOFException || error instanceof java.net.SocketException)
                result = Kind.CLOSED;
        }
        return result;
    }

    String code() {
        return (pairing ? "PAIR_" : "LINK_") + stage.name() + "_" + kind.name();
    }

    String message() {
        return (pairing ? "페어링 실패" : "연결 실패") + " · " + code() + "\n" + advice();
    }

    private String advice() {
        if (kind==Kind.NATIVE) return "인증 라이브러리를 불러오지 못했어요. 위 오류 코드만 알려 주세요.";
        switch (stage) {
            case KEY: return "기기 키를 만들거나 읽지 못했어요. 화면 잠금을 해제하고 앱을 다시 열어 주세요.";
            case SETUP: return "인증 준비 중에 중단됐어요. 아직 포트에 연결하지 않았어요.";
            case PORT: return pairing
                    ? "설정의 6자리 팝업을 열어 둔 채 같은 팝업에 나온 포트를 입력하세요."
                    : "무선 디버깅 첫 화면에서 현재 연결 포트를 확인하세요.";
            case HANDSHAKE: return pairing
                    ? "기기와 TLS 연결을 맺지 못했어요. 팝업 포트가 맞다면 위 오류 코드만 알려 주세요."
                    : "TLS 인증을 완료하지 못했어요. 등록된 키와 무선 디버깅 상태를 확인하세요.";
            case EXPORT: return "보안 연결을 페어링에 사용할 수 없어요. 위 오류 코드만 알려 주세요.";
            case EXCHANGE: return "기기와 인증 정보를 교환하지 못했어요. 위 오류 코드만 알려 주세요.";
            case CONFIRM: return "등록 확인에 실패했어요. 새 팝업에 함께 표시되는 포트와 6자리 코드를 사용하세요.";
            case PROTOCOL: return "연결용 포트가 맞는지 확인하세요. 6자리 팝업의 포트와 달라요.";
            case TRUST: return "연결을 확인하지 못했어요. 설정의 페어링된 기기 목록을 확인하세요.";
            default: throw new AssertionError();
        }
    }
}
