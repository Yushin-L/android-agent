// This package deliberately exposes only fixed operations from the pinned libadb subset.
package io.github.muntashirakon.adb;

import dev.androidagent.lab.Signer;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.Arrays;
import javax.net.ssl.SSLSocket;

public final class LocalLink implements Closeable {
    private static final String LOOPBACK = "127.0.0.1";
    private static final ThreadLocal<LocalLink> PAIRING = new ThreadLocal<>();
    // Only these fixed identifiers may leave this layer. Never expose an exception message.
    public enum Stage { KEY, SETUP, PORT, HANDSHAKE, EXPORT, EXCHANGE, CONFIRM, PROTOCOL, TRUST }
    private volatile Stage stage = Stage.KEY;
    public Stage stage() { return stage; }
    static void pairingStage(Stage stage) {
        LocalLink owner = PAIRING.get();
        if (owner != null) owner.stage = stage;
    }

    public enum Startup { ENTRY, CONNECT, OPEN, WORKER, CONTEXT, IDENTITY, BRIDGE }
    private volatile Startup startup = Startup.ENTRY;
    public Startup startup() { return startup; }

    // Never forward arbitrary process output or accept instructions on this path.
    static Startup marker(byte[] payload) {
        if (payload==null || payload.length>24) return Startup.WORKER;
        switch (new String(payload,java.nio.charset.StandardCharsets.US_ASCII)) {
            case "M21:CONTEXT\n": return Startup.CONTEXT;
            case "M21:IDENTITY\n": return Startup.IDENTITY;
            case "M21:BRIDGE\n": return Startup.BRIDGE;
            default: return Startup.WORKER;
        }
    }

    private Socket active;
    private boolean closed;
    private String peer;
    public String peer() { return peer; }

    public static int parsePort(String text) {
        if (!text.matches("[1-9][0-9]{3,4}")) return -1;
        int port = Integer.parseInt(text);
        return port >= 1024 && port <= 65535 && port != 5555 ? port : -1;
    }

    private Socket connect(int port) throws IOException {
        if (parsePort(String.valueOf(port)) < 0) throw new IOException("Invalid port");
        stage = Stage.PORT;
        Socket socket;
        synchronized (this) {
            if (closed || active != null) throw new IOException("Expired request");
            active = socket = new Socket();
        }
        socket.connect(new InetSocketAddress(LOOPBACK, port), 3000);
        socket.setSoTimeout(6000);
        return socket;
    }

    // Called only during PairingConnectionCtx.start() on this worker.
    static Socket pairSocket(String host, int port) throws IOException {
        LocalLink owner = PAIRING.get();
        if (!LOOPBACK.equals(host) || owner == null) throw new IOException("Not a local pairing");
        Socket socket = owner.connect(port);
        owner.stage = Stage.HANDSHAKE;
        return socket;
    }

    public void pair(int port, byte[] code, PrivateKey key, Certificate certificate) throws Exception {
        PAIRING.set(this);
        try {
            if (code.length != 6) throw new IllegalArgumentException();
            for (byte b : code) if (b < '0' || b > '9') throw new IllegalArgumentException();
            stage = Stage.SETUP;
            try (PairingConnectionCtx ctx = new PairingConnectionCtx(
                    LOOPBACK, port, code, key, certificate, Signer.PEER)) {
                ctx.start();
            }
        } finally {
            Arrays.fill(code, (byte) 0);
            PAIRING.remove();
            close();
        }
    }

    // Confirm the TLS handshake and device banner, then disconnect. No OPEN or AUTH fallback.
    public void check(int port, PrivateKey key, Certificate certificate) throws Exception {
        exchange(port, key, certificate, null);
    }

    static String entry(String apk, String ticket) throws IOException {
        if (!apk.matches("/data/app/[a-zA-Z0-9_~=+-]+/" + java.util.regex.Pattern.quote(Signer.APPLICATION_ID)
                + "-[a-zA-Z0-9_~=+-]+/base[.]apk")
                || !ticket.matches("[a-f0-9]{32}")) throw new IOException("Invalid lab entry");
        return "exec:CLASSPATH=" + apk + " /system/bin/app_process / dev.androidagent.lab.ChromeDisplay " + ticket;
    }

    public void launch(int port, PrivateKey key, Certificate certificate, String apk, String ticket) throws Exception {
        String destination = entry(apk,ticket);
        startup = Startup.CONNECT;
        exchange(port,key,certificate,destination);
    }

    private void exchange(int port, PrivateKey key, Certificate certificate, String destination) throws Exception {
        try (Socket socket = connect(port)) {
            stage = Stage.PROTOCOL;
            socket.getOutputStream().write(AdbProtocol.generateConnect(35));
            AdbProtocol.Message request = AdbProtocol.Message.parse(
                    socket.getInputStream(), AdbProtocol.A_VERSION_SKIP_CHECKSUM, 0);
            if (request.command != AdbProtocol.A_STLS || request.dataLength != 0
                    || request.arg0 != AdbProtocol.A_STLS_VERSION) throw new IOException("TLS required");
            socket.getOutputStream().write(AdbProtocol.generateStls());
            stage = Stage.HANDSHAKE;
            try (SSLSocket tls = (SSLSocket) SslUtils.getSslContext(new KeyPair(key, certificate))
                    .getSocketFactory().createSocket(socket, LOOPBACK, port, true)) {
                tls.setSoTimeout(6000);
                tls.setEnabledProtocols(new String[]{"TLSv1.3"});
                tls.startHandshake();
                stage = Stage.TRUST;
                AdbProtocol.Message response = AdbProtocol.Message.parse(
                        tls.getInputStream(), AdbProtocol.A_VERSION_SKIP_CHECKSUM, 65536);
                if (response.command != AdbProtocol.A_CNXN || response.dataLength < 8
                        || !new String(response.payload, 0, 8, java.nio.charset.StandardCharsets.US_ASCII)
                                .equals("device::"))
                    throw new IOException("No connection confirmation");
                peer = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest
                        .getInstance("SHA-256").digest(tls.getSession().getPeerCertificates()[0].getPublicKey().getEncoded()));
                if (destination == null) return;
                startup = Startup.OPEN;
                tls.getOutputStream().write(AdbProtocol.generateOpen(1, destination));
                AdbProtocol.Message accepted = AdbProtocol.Message.parse(
                        tls.getInputStream(), AdbProtocol.A_VERSION_SKIP_CHECKSUM, 4096);
                if (accepted.command != AdbProtocol.A_OKAY || accepted.arg1 != 1 || accepted.arg0 == 0)
                    throw new IOException("Helper unavailable");
                startup = Startup.WORKER;
                // No stdin. The only data channel is a one-use Binder socket pair.
                tls.setSoTimeout(0);
                while (true) {
                    AdbProtocol.Message next = AdbProtocol.Message.parse(
                            tls.getInputStream(), AdbProtocol.A_VERSION_SKIP_CHECKSUM, 65536);
                    if (next.command != AdbProtocol.A_WRTE || next.arg0 != accepted.arg0 || next.arg1 != 1) return;
                    if (startup==Startup.WORKER) startup = marker(next.payload);
                    tls.getOutputStream().write(AdbProtocol.generateReady(1, accepted.arg0));
                }
            }
        } finally {
            close();
        }
    }

    @Override public synchronized void close() {
        closed = true;
        if (active != null) {
            try { active.close(); } catch (IOException ignored) {}
            active = null;
        }
    }
}
