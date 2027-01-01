package dev.androidagent.lab;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** One startup per socket. Neither side accepts a command, package name or URL from the peer. */
final class DisplayProtocol {
    interface Launch { void open(int id) throws Exception; }

    static void announce(DataOutputStream out,int id) throws IOException {
        if (id<=0) throw new IOException("DISPLAY");
        out.writeUTF("DISPLAY_READY");
        out.writeInt(id);
        out.flush();
    }

    static void receive(DataInputStream in,DataOutputStream out,Launch launch) throws Exception {
        String status = in.readUTF();
        if (!"DISPLAY_READY".equals(status)) throw new IOException(failure(status));
        int id = in.readInt();
        if (id<=0) throw new IOException("DISPLAY");
        launch.open(id);
        out.writeUTF("LAUNCHED");
        out.flush();
    }

    static String failure(String status) {
        if (ScreenGate.State.blocked(status)!=null) return status;
        if (status!=null) switch (status) {
            case "DISPLAY": case "CHROME_CONFLICT": case "OWNER": case "LAUNCH":
            case "LAUNCH_DENIED": case "NO_FRAME": case "NO_WINDOW": case "FRAME":
            case "STALE_FRAME": case "INPUT_UNCONFIRMED": case "LOCKED": case "TASKS":
            case "DISPLAY_GONE": case "FOREGROUND": case "CHROME_MISSING":
            case "APP_PAUSED": case "START_TIMEOUT": return status;
        }
        return "CHANNEL";
    }
}
