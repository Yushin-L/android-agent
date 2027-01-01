package dev.androidagent.lab;

import io.github.muntashirakon.adb.LocalLink;

public final class LinkFailureTest {
    public static void main(String[] args) throws Exception {
        String sensitive = "192.0.2.42:34769 123456";
        Throwable[] errors = {new java.net.SocketTimeoutException(sensitive),
                new java.net.ConnectException(sensitive),new UnsatisfiedLinkError(sensitive),
                new javax.net.ssl.SSLHandshakeException(sensitive), new java.io.EOFException(sensitive),
                new java.io.IOException(sensitive), new java.security.InvalidKeyException(sensitive)};
        for (LocalLink.Stage stage : LocalLink.Stage.values()) {
            for (Throwable error : errors) {
                for (boolean pairing : new boolean[]{true,false}) {
                    LinkFailure failure = new LinkFailure(pairing,stage,error);
                    if (!failure.code().matches((pairing?"PAIR_":"LINK_")+stage.name()+"_[A-Z]+")
                            || !failure.message().contains(failure.code())
                            || failure.message().matches("(?s).*[0-9]{4}.*")) throw new AssertionError();
                }
            }
        }
        Throwable cause = new javax.net.ssl.SSLHandshakeException(sensitive)
                .initCause(new java.security.InvalidKeyException(sensitive));
        if (!"PAIR_HANDSHAKE_KEYSTORE".equals(new LinkFailure(true,LocalLink.Stage.HANDSHAKE,cause).code()))
            throw new AssertionError();
        System.out.println("PASS link error stages, nested key errors, no addresses, ports or codes in messages");
    }
}
