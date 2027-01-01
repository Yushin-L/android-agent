package dev.androidagent.lab;

import java.io.IOException;
import static dev.androidagent.lab.ScreenGate.State.*;

public final class ScreenGateTest {
    private static final class Phone implements ScreenGate.Device {
        int block, fail;
        private boolean check(int index) {
            if (fail==index) throw new SecurityException("private detail");
            return block==index;
        }
        public boolean interactive() { return !check(1); }
        public boolean displayOn() { return !check(2); }
        public boolean locked() { return check(3); }
        public boolean keyguard() { return check(4); }
    }

    private static void expect(ScreenGate gate,ScreenGate.State reason) throws IOException {
        if (gate.check()!=reason) throw new AssertionError(reason);
        try {
            gate.check().requireActive();
            throw new AssertionError("unsafe");
        } catch (IOException refused) {
            if (!reason.name().equals(DisplayProtocol.failure(refused.getMessage()))
                    || ScreenGate.State.blocked(refused.getMessage())!=reason
                    || reason.message.isEmpty()) throw new AssertionError(reason);
        }
    }

    public static void main(String[] args) throws Exception {
        ScreenGate.State[] blocked = {SCREEN_OFF,SCREEN_OFF,DEVICE_LOCKED,KEYGUARD};
        ScreenGate.State[] errors = {POWER_UNKNOWN,SCREEN_UNKNOWN,LOCK_UNKNOWN,LOCK_UNKNOWN};
        for (int i=0;i<4;i++) {
            Phone phone = new Phone();
            ScreenGate gate = new ScreenGate(phone);
            gate.check().requireActive();
            phone.block = i+1;
            expect(gate,blocked[i]);
            phone.block = 0;
            expect(gate,blocked[i]);
            gate.close();
            expect(gate,blocked[i]);

            gate = new ScreenGate(phone);
            phone.fail = i+1;
            expect(gate,errors[i]);
            phone.fail = 0;
            expect(gate,errors[i]);
        }
        ScreenGate gate = new ScreenGate(new Phone());
        gate.check().requireActive();
        gate.close();
        expect(gate,GATE_CLOSED);
        for (String name : new String[]{null,"","private detail","active","ACTIVE "}) {
            if (ScreenGate.State.decode(name)!=GATE_CLOSED || !"CHANNEL".equals(DisplayProtocol.failure(name)))
                throw new AssertionError("invalid response");
        }
        if (ScreenGate.State.decode("ACTIVE")!=ACTIVE || !"CHANNEL".equals(DisplayProtocol.failure("ACTIVE")))
            throw new AssertionError("active");
        System.out.println("PASS screen and keyguard checks, query errors, revocation and diagnostic filtering");
    }
}
