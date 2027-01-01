// This package deliberately exposes only two operations from the pinned libadb subset.
package io.github.muntashirakon.adb;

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
    private Socket active;
    private boolean closed;

    public static int parsePort(String text) {
        if (!text.matches("[1-9][0-9]{3,4}")) return -1;
        int port = Integer.parseInt(text);
        return port >= 1024 && port <= 65535 && port != 5555 ? port : -1;
    }

    private Socket connect(int port) throws IOException {
        if (parsePort(String.valueOf(port)) < 0) throw new IOException("Invalid port");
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
        return owner.connect(port);
    }

    public void pair(int port, byte[] code, PrivateKey key, Certificate certificate) throws Exception {
        PAIRING.set(this);
        try {
            if (code.length != 6) throw new IllegalArgumentException();
            for (byte b : code) if (b < '0' || b > '9') throw new IllegalArgumentException();
            try (PairingConnectionCtx ctx = new PairingConnectionCtx(
                    LOOPBACK, port, code, key, certificate, "AndroidAgent-M21")) {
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
        try (Socket socket = connect(port)) {
            socket.getOutputStream().write(AdbProtocol.generateConnect(35));
            AdbProtocol.Message request = AdbProtocol.Message.parse(
                    socket.getInputStream(), AdbProtocol.A_VERSION_SKIP_CHECKSUM, 0);
            if (request.command != AdbProtocol.A_STLS || request.dataLength != 0
                    || request.arg0 != AdbProtocol.A_STLS_VERSION) throw new IOException("TLS required");
            socket.getOutputStream().write(AdbProtocol.generateStls());
            try (SSLSocket tls = (SSLSocket) SslUtils.getSslContext(new KeyPair(key, certificate))
                    .getSocketFactory().createSocket(socket, LOOPBACK, port, true)) {
                tls.setSoTimeout(6000);
                tls.setEnabledProtocols(new String[]{"TLSv1.3"});
                tls.startHandshake();
                AdbProtocol.Message response = AdbProtocol.Message.parse(
                        tls.getInputStream(), AdbProtocol.A_VERSION_SKIP_CHECKSUM, 65536);
                if (response.command != AdbProtocol.A_CNXN || response.dataLength < 8
                        || !new String(response.payload, 0, 8, java.nio.charset.StandardCharsets.US_ASCII)
                                .equals("device::"))
                    throw new IOException("No connection confirmation");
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
