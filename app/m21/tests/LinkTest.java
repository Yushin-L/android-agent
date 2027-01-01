package io.github.muntashirakon.adb;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class LinkTest {
    public static void main(String[] args) throws Exception {
        for (String untrusted : new String[]{"", "M21:BRIDGE extra", "M21:IDENTITY\nmore",
                "private data 192.0.2.1:12345", "M21:OK\n"}) {
            if (LocalLink.marker(untrusted.getBytes("US-ASCII"))!=LocalLink.Startup.WORKER)
                throw new AssertionError();
        }
        String apk = "/data/app/~~Ab09==/"+dev.androidagent.lab.Signer.APPLICATION_ID+"-Ab+-09==/base.apk";
        String token = "12345678123456781234567812345678";
        if (!LocalLink.entry(apk,token).endsWith("ChromeDisplay "+token)) throw new AssertionError();
        for (String path : new String[]{apk+";id", apk+"\n", apk.replace(dev.androidagent.lab.Signer.APPLICATION_ID,"dev.androidagent.other"), "/tmp/base.apk"}) {
            try { LocalLink.entry(path,token); throw new AssertionError(); } catch (IOException expected) {}
        }
        try { LocalLink.entry(apk,token+";id"); throw new AssertionError(); } catch (IOException expected) {}
        for (String input : new String[]{"", "999", "1023", "5555", "-1", "65536", "999999999999",
                "127.0.0.1:12345", " 12345", "01234", "1234\n", "１２３４５"}) {
            if (LocalLink.parsePort(input) >= 0) throw new AssertionError(input);
        }
        for (int n : new int[]{1024, 38217, 65535}) {
            if (LocalLink.parsePort("" + n) != n) throw new AssertionError();
        }
        for (int i : new int[]{AdbProtocol.A_CNXN, AdbProtocol.A_AUTH, AdbProtocol.A_STLS, -1}) {
            denied(i);
        }
        try (LocalLink link = new LocalLink()) {
            byte[] bad = "000x12".getBytes("US-ASCII");
            try { link.pair(38217, bad, null, null); throw new AssertionError(); }
            catch (IllegalArgumentException expected) {}
            if (!Arrays.equals(bad, new byte[6])) throw new AssertionError();
            try { link.check(38217, null, null); throw new AssertionError(); }
            catch (IOException expected) {}
        }
        System.out.println("PASS local port validation, no plaintext/auth fallback, malformed STLS, cancellation, code cleanup");
    }

    private static void denied(int reply) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             LocalLink link = new LocalLink()) {
            FutureTask<Boolean> client = new FutureTask<>(() -> {
                try { link.check(server.getLocalPort(), null, null); return false; }
                catch (IOException expected) { return true; }
            });
            server.setSoTimeout(3000);
            new Thread(client).start();
            try (Socket conn = server.accept()) {
                conn.setSoTimeout(3000);
                byte[] expected = AdbProtocol.generateConnect(35);
                byte[] actual = new byte[expected.length];
                new DataInputStream(conn.getInputStream()).readFully(actual);
                if (!Arrays.equals(expected, actual)) throw new AssertionError();
                if (reply == -1) link.close();
                else conn.getOutputStream().write(AdbProtocol.generateMessage(reply, 0, 0, null));
                if (!client.get(3, TimeUnit.SECONDS) || conn.getInputStream().read() != -1)
                    throw new AssertionError("Unexpected additional output");
            }
        }
    }
}
