package dev.androidagent.lab;

import java.io.IOException;

/** An unsafe or unreadable state ends the session, even if the user later unlocks. */
final class ScreenGate {
    enum State {
        ACTIVE(""),
        SCREEN_OFF("휴대전화 화면이 꺼져 있거나 절전 상태예요. 화면을 켠 뒤 새로 시작하세요."),
        DEVICE_LOCKED("Android가 기기가 잠겨 있다고 알려 왔어요. 잠금을 해제한 뒤 새로 시작하세요."),
        KEYGUARD("잠금 화면이 표시 중이에요. 잠금 화면을 닫은 뒤 새로 시작하세요."),
        POWER_UNKNOWN("휴대전화의 전원 상태를 확인하지 못했어요."),
        SCREEN_UNKNOWN("휴대전화의 기본 화면 상태를 확인하지 못했어요."),
        LOCK_UNKNOWN("Android에서 기기 잠금 상태를 확인하지 못했어요."),
        GATE_CLOSED("화면 상태 확인 연결이 종료됐어요.");

        final String message;
        State(String message) { this.message = message; }

        static State decode(String name) {
            for (State state : values()) if (state.name().equals(name)) return state;
            return GATE_CLOSED;
        }

        static State blocked(String name) {
            for (State state : values()) if (state!=ACTIVE && state.name().equals(name)) return state;
            return null;
        }

        void requireActive() throws IOException {
            if (this!=ACTIVE) throw new IOException(name());
        }
    }

    interface Device {
        boolean interactive();
        boolean displayOn();
        boolean locked();
        boolean keyguard();
    }

    private final Device device;
    private State state = State.ACTIVE;

    ScreenGate(Device device) { this.device = device; }

    synchronized State check() {
        if (state!=State.ACTIVE) return state;
        State unknown = State.POWER_UNKNOWN;
        try {
            if (!device.interactive()) return state = State.SCREEN_OFF;
            unknown = State.SCREEN_UNKNOWN;
            if (!device.displayOn()) return state = State.SCREEN_OFF;
            unknown = State.LOCK_UNKNOWN;
            if (device.locked()) return state = State.DEVICE_LOCKED;
            if (device.keyguard()) return state = State.KEYGUARD;
            return state;
        } catch (RuntimeException | LinkageError failed) {
            return state = unknown;
        }
    }

    synchronized void close() {
        if (state==State.ACTIVE) state = State.GATE_CLOSED;
    }
}
