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
        checkPairing(ctx,key,keys.getCertificate("test"));
        String apk = "/data/app/~~abc==/"+dev.androidagent.lab.Signer.APPLICATION_ID+"-Test==/base.apk";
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
                            byte[] marker = "M21:BRIDGE\n".getBytes("US-ASCII");
                            tls.getOutputStream().write(AdbProtocol.generateWrite(2,1,marker,0,marker.length));
                            expect(tls,AdbProtocol.A_OKAY);
                            if (link.startup()!=LocalLink.Startup.BRIDGE) throw new AssertionError();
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
    private static void checkPairing(SSLContext ctx,PrivateKey key,java.security.cert.Certificate cert)
            throws Exception {
        java.lang.reflect.Method getManager = SslUtils.class.getDeclaredMethod("getKeyManager",KeyPair.class);
        getManager.setAccessible(true);
        javax.net.ssl.X509ExtendedKeyManager manager = (javax.net.ssl.X509ExtendedKeyManager)
                getManager.invoke(null,new KeyPair(key,cert));
        String[] types = {"EC","RSA"};
        String engine = manager.chooseEngineClientAlias(types,null,ctx.createSSLEngine());
        if (engine==null || !engine.equals(manager.chooseClientAlias(types,null,null))
                || manager.getPrivateKey(engine)!=key
                || manager.chooseEngineClientAlias(new String[]{"EC"},null,ctx.createSSLEngine())!=null)
            throw new AssertionError("client identity selection");

        // Exercise the real pairing entry point, not the separate ADB connect probe.
        // JSSE lacks Android's export API. It must stop exactly there, before sending a code.
        try (ServerSocket server = new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
             LocalLink link = new LocalLink()) {
            server.setSoTimeout(5000);
            byte[] digits = "001234".getBytes("US-ASCII");
            FutureTask<LocalLink.Stage> worker = new FutureTask<>(()-> {
                try { link.pair(server.getLocalPort(),digits,key,cert); throw new AssertionError(); }
                catch (javax.net.ssl.SSLException expected) { return link.stage(); }
            });
            new Thread(worker).start();
            try (Socket raw = server.accept(); SSLSocket tls = (SSLSocket)ctx.getSocketFactory()
                    .createSocket(raw,"127.0.0.1",raw.getPort(),true)) {
                tls.setUseClientMode(false);
                tls.setNeedClientAuth(true);
                tls.setSoTimeout(5000);
                tls.startHandshake();
                if (!cert.equals(tls.getSession().getPeerCertificates()[0])
                        || worker.get(5,TimeUnit.SECONDS)!=LocalLink.Stage.EXPORT
                        || !java.util.Arrays.equals(digits,new byte[6])) throw new AssertionError();
            }
        }
        System.out.println("PASS RSA identity via engine and socket, pairing mutual TLS, stops at missing Android exporter");
    }

    private static void expect(Socket socket, int command) throws IOException {
        if (AdbProtocol.Message.parse(socket.getInputStream(), AdbProtocol.A_VERSION_SKIP_CHECKSUM,
                4096).command != command) throw new AssertionError();
    }
}
