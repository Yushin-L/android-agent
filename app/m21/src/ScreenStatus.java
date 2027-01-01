package dev.androidagent.lab;

import android.app.KeyguardManager;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.view.Display;

/** Read-only, per-session Binder. Only the same worker that claimed the socket can ask. */
final class ScreenStatus extends Binder {
    private static final String DESCRIPTOR = "dev.androidagent.lab.ScreenStatus";
    private static final int CHECK = IBinder.FIRST_CALL_TRANSACTION;
    private final ScreenGate gate;
    private final int workerPid;

    ScreenStatus(ScreenGate gate,int workerPid) {
        this.gate = gate;
        this.workerPid = workerPid;
    }

    static ScreenGate forApp(Context app) {
        return new ScreenGate(new ScreenGate.Device() {
            public boolean interactive() { return app.getSystemService(PowerManager.class).isInteractive(); }
            public boolean displayOn() {
                Display main = app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
                if (main==null || !main.isValid()) throw new IllegalStateException();
                int state = main.getState();
                if (state==Display.STATE_UNKNOWN) throw new IllegalStateException();
                return state==Display.STATE_ON;
            }
            public boolean locked() { return app.getSystemService(KeyguardManager.class).isDeviceLocked(); }
            public boolean keyguard() { return app.getSystemService(KeyguardManager.class).isKeyguardLocked(); }
        });
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code!=CHECK) return super.onTransact(code,data,reply,flags);
        data.enforceInterface(DESCRIPTOR);
        if (getCallingUid()!=2000 || workerPid<=0 || getCallingPid()!=workerPid
                || reply==null || data.dataAvail()!=0) throw new SecurityException();
        reply.writeNoException();
        reply.writeString(gate.check().name());
        return true;
    }

    static ScreenGate.State read(IBinder owner) {
        Parcel request = Parcel.obtain(), response = Parcel.obtain();
        try {
            request.writeInterfaceToken(DESCRIPTOR);
            if (owner==null || !owner.transact(CHECK,request,response,0)) return ScreenGate.State.GATE_CLOSED;
            response.readException();
            return ScreenGate.State.decode(response.readString());
        } catch (RemoteException | RuntimeException failed) {
            return ScreenGate.State.GATE_CLOSED;
        } finally {
            response.recycle();
            request.recycle();
        }
    }
}
