package dev.androidagent.lab;

import java.io.IOException;
import org.json.JSONObject;

/** Shared by the visible client and the display worker. No display, package or command arguments. */
final class Step {
    static final int W = 720, H = 1280;
    final String op, text;
    final int x, y, frame;

    Step(String operation, JSONObject args) throws IOException {
        op = operation;
        int count = 0;
        if ("tap".equals(op) || "scroll".equals(op) || "input".equals(op)) {
            frame = number(args, "frame", 1, Integer.MAX_VALUE);
            count++;
        } else if ("observe".equals(op) || "stop".equals(op)) frame = 0;
        else throw new IOException("UNSUPPORTED_ACTION");
        if ("tap".equals(op)) {
            x = number(args, "x", 0, W - 1);
            y = number(args, "y", 0, H - 1);
            count += 2;
        } else x = y = 0;
        if ("input".equals(op) || "scroll".equals(op)) {
            Object value = args.opt("input".equals(op) ? "text" : "direction");
            if (!(value instanceof String)) throw new IOException("INVALID_VALUE");
            text = (String)value;
            if (!text.matches("input".equals(op) ? "[a-zA-Z0-9 .,:/?@_+&=~-]{1,96}" : "up|down"))
                throw new IOException("USE_ON_SCREEN_KEYBOARD");
            count++;
        } else text = "";
        if (args.length() != count) throw new IOException("UNEXPECTED_ARGUMENTS");
    }

    private static int number(JSONObject args, String name, int min, int max) throws IOException {
        Object v = args.opt(name);
        if (!(v instanceof Integer) || (int)v < min || (int)v > max) throw new IOException("INVALID_NUMBER");
        return (int)v;
    }

    String label() {
        switch (op) {
            case "tap": return "표시한 위치 누르기 (" + x + ", " + y + ")";
            case "scroll": return "down".equals(text) ? "아래로 스크롤" : "위로 스크롤";
            case "input": return "입력할 글자  “" + text + "”";
            default: return "화면 한 장을 모델에 보내기";
        }
    }

    static final class Lease {
        private int version;
        private boolean consumed = true;
        private long expires;
        int observed(long now) {
            consumed = false;
            expires = now + 60000;
            return ++version;
        }
        void consume(int frame, long now, boolean unchanged) throws IOException {
            if (consumed || frame != version || now >= expires || !unchanged) {
                consumed = true;
                throw new IOException("STALE_FRAME");
            }
            consumed = true;
        }
    }
}
