package io.github.muntashirakon.adb;

import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

/** A fake adbd on loopback in the offline build container. No device or shipping credentials. */
public final class TlsTest {
    public static void main(String[] args) throws Exception {
        char[] password = "fixture".toCharArray();
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (FileInputStream file = new FileInputStream(args[0])) { keys.load(file, password); }
        KeyManagerFactory km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, password);
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keys);
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(km.getKeyManagers(), trust.getTrustManagers(), null);
        PrivateKey key = (PrivateKey) keys.getKey("test", password);
        String apk = "/data/app/~~abc==/dev.androidagent.lab-Test==/base.apk";
        String ticket = "12345678123456781234567812345678";
        for (int mode=0; mode<4; mode++) {
            boolean valid = (mode & 1)==0, launch = mode>=2;
            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                 LocalLink link = new LocalLink()) {
                server.setSoTimeout(4000);
                FutureTask<Boolean> result = new FutureTask<>(() -> {
                    try {
                        if (launch) link.launch(server.getLocalPort(),key,keys.getCertificate("test"),apk,ticket);
                        else link.check(server.getLocalPort(), key, keys.getCertificate("test"));
                        return true;
                    } catch (IOException failed) { return false; }
                });
                new Thread(result).start();
                try (Socket raw = server.accept()) {
                    raw.setSoTimeout(5000);
                    expect(raw, AdbProtocol.A_CNXN);
                    raw.getOutputStream().write(AdbProtocol.generateStls());
                    expect(raw, AdbProtocol.A_STLS);
                    try (SSLSocket tls = (SSLSocket) ctx.getSocketFactory()
                            .createSocket(raw, "127.0.0.1", raw.getPort(), true)) {
                        tls.setUseClientMode(false);
                        tls.setNeedClientAuth(true);
                        tls.startHandshake();
                        if (!"TLSv1.3".equals(tls.getSession().getProtocol())) throw new AssertionError();
                        tls.getOutputStream().write(AdbProtocol.generateMessage(AdbProtocol.A_CNXN,
                                AdbProtocol.A_VERSION_SKIP_CHECKSUM, 4096,
                                (valid ? "device::features=test" : "host::features=test").getBytes("US-ASCII")));
                        if (valid && launch) {
                            AdbProtocol.Message open = AdbProtocol.Message.parse(tls.getInputStream(),
                                    AdbProtocol.A_VERSION_SKIP_CHECKSUM,4096);
                            if (open.command!=AdbProtocol.A_OPEN || open.arg0!=1 ||
                                    !new String(open.payload,"US-ASCII").equals(LocalLink.entry(apk,ticket)+"\0"))
                                throw new AssertionError();
                            tls.getOutputStream().write(AdbProtocol.generateReady(2,1));
                            tls.getOutputStream().write(AdbProtocol.generateWrite(2,1,new byte[]{42},0,1));
                            expect(tls,AdbProtocol.A_OKAY);
                            tls.getOutputStream().write(AdbProtocol.generateClose(2,1));
                        }
                        if (tls.getInputStream().read() != -1 || result.get(4, TimeUnit.SECONDS) != valid)
                            throw new AssertionError("Unexpected TLS result or additional command");
                    }
                }
            }
        }
        System.out.println("PASS TLS 1.3 client authentication, device banner, invalid banner, check without command, fixed lab launch only");
    }
    private static void expect(Socket socket, int command) throws IOException {
        if (AdbProtocol.Message.parse(socket.getInputStream(), AdbProtocol.A_VERSION_SKIP_CHECKSUM,
                4096).command != command) throw new AssertionError();
    }
}
