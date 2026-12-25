package dev.androidagent.probe;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One fresh isolated UID per invocation. No session state or app credentials in this VM. */
public final class IsolatedShell extends Service {
    static final int RUN = IBinder.FIRST_CALL_TRANSACTION;
    static final int STOP = RUN + 1;
    private final AtomicBoolean used = new AtomicBoolean();
    private static native int start(String apk, String libraries, String privateDir, int fd);

    private void shutdown() {
        if (android.os.Process.myUid() != getApplicationInfo().uid)
            android.os.Process.killProcess(android.os.Process.myPid());
    }

    private final Binder endpoint = new Binder() {
        @Override protected boolean onTransact(int code, Parcel input, Parcel output, int flags)
                throws RemoteException {
            if (code != RUN && code != STOP) return super.onTransact(code, input, output, flags);
            if (!android.os.Process.isIsolated() || Binder.getCallingUid() != getApplicationInfo().uid ||
                    android.os.Process.myUid() == Binder.getCallingUid()) throw new SecurityException();
            if (code == STOP) {
                shutdown();
                return true;
            }
            if (!used.compareAndSet(false, true)) throw new SecurityException();
            ParcelFileDescriptor channel = input.readFileDescriptor();
            IBinder completion = input.readStrongBinder();
            int seconds = input.readInt();
            String privateDir = input.readString();
            if (privateDir == null || !privateDir.equals(getApplicationInfo().dataDir)) throw new SecurityException();
            if (channel == null || completion == null || seconds < 1 || seconds > 540)
                throw new SecurityException();
            completion.linkToDeath(IsolatedShell.this::shutdown, 0);
            new Handler(Looper.getMainLooper()).postDelayed(IsolatedShell.this::shutdown, seconds * 1000L);
            new Thread(() -> {
                Parcel status = Parcel.obtain();
                int result = -1;
                try {
                    System.loadLibrary("isolated");
                    result = start(getApplicationInfo().sourceDir,
                            getApplicationInfo().nativeLibraryDir, privateDir, channel.detachFd());
                } catch (Throwable ignored) {
                    // Never propagate a native exception message to the transcript.
                }
                try {
                    status.writeInt(result);
                    completion.transact(RUN, status, null, 0);
                } catch (RemoteException ignored) {
                    // The caller observes Binder death. Do not log user data or retry.
                } finally {
                    status.recycle();
                    shutdown();
                }
            }, "isolated-command").start();
            output.writeInt(android.os.Process.myUid());
            return true;
        }
    };
    @Override public IBinder onBind(Intent intent) { return endpoint; }
    @Override public boolean onUnbind(Intent intent) { shutdown(); return false; }
    @Override public void onDestroy() { shutdown(); super.onDestroy(); }
}
