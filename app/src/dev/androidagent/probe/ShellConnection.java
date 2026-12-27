package dev.androidagent.probe;

import android.content.*;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** The trusted host owns the listening socket. Only the one connected endpoint crosses Binder. */
final class ShellConnection implements ServiceConnection {
    private String stage = "BIND";
    private final CompletableFuture<IBinder> bound = new CompletableFuture<>();
    private final CompletableFuture<Integer> finished = new CompletableFuture<>();
    private final Binder callback = new Binder() {
        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
            if (code != IsolatedShell.RUN) return false;
            finished.complete(in.readInt());
            return true;
        }
    };

    public void onServiceConnected(ComponentName name, IBinder binder) { bound.complete(binder); }
    public void onServiceDisconnected(ComponentName name) {
        bound.completeExceptionally(new IOException("ISOLATED_BIND_FAILED"));
        finished.completeExceptionally(new IOException("ISOLATED_PROCESS_DIED"));
    }
    public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }
    public void onNullBinding(ComponentName name) { onServiceDisconnected(name); }

    private static <T> T waitFor(CompletableFuture<T> future, long end, BooleanSupplier cancel)
            throws Exception {
        while (!cancel.getAsBoolean() && SystemClock.elapsedRealtime() < end) {
            try { return future.get(100, TimeUnit.MILLISECONDS); }
            catch (TimeoutException pending) { /* check turn state */ }
        }
        throw new InterruptedIOException("ISOLATED_COMMAND_STOPPED");
    }

    JSONObject execute(Context context, String channel, int seconds, JSONObject env, BooleanSupplier cancel)
            throws Exception {
        try {
            return invoke(context, channel, seconds, env, cancel);
        } catch (Exception error) {
            String reason = error instanceof InterruptedIOException ? "STOPPED" : stage;
            return new JSONObject().put("failure",reason);
        }
    }

    private JSONObject invoke(Context context, String channel, int seconds, JSONObject env, BooleanSupplier cancel)
            throws Exception {
        if (!channel.matches("fh-[a-f0-9]{48}") || seconds < 1 || seconds > 540)
            throw new IOException("INVALID_ISOLATED_REQUEST");
        File privateDir = context.getDataDir();
        if (!privateDir.isDirectory() || !privateDir.isAbsolute())
            return new JSONObject().put("failure", "APP_DATA");
        long end = SystemClock.elapsedRealtime() + seconds * 1000L;
        Intent intent = new Intent(context, IsolatedShell.class);
        String instance = "shell" + UUID.randomUUID().toString().replace("-", "");
        if (!context.bindIsolatedService(intent, Context.BIND_AUTO_CREATE, instance, Runnable::run, this))
            throw new IOException("ISOLATED_SERVICE_UNAVAILABLE");
        IBinder worker = null;
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try (LocalSocket client = new LocalSocket()) {
            worker = waitFor(bound, end, cancel);
            stage = "CONNECT";
            client.connect(new LocalSocketAddress(channel));
            int uid = android.os.Process.myUid();
            if (client.getPeerCredentials().getUid() != uid || cancel.getAsBoolean())
                throw new SecurityException();
            byte[] header = env.toString().getBytes(StandardCharsets.UTF_8);
            DataOutputStream stream = new DataOutputStream(client.getOutputStream());
            stream.writeInt(header.length);
            stream.write(header);
            stream.flush();
            stage = "BINDER";
            data.writeFileDescriptor(client.getFileDescriptor());
            data.writeStrongBinder(callback);
            data.writeInt(seconds);
            data.writeString(privateDir.getAbsolutePath());
            if (!worker.transact(IsolatedShell.RUN, data, reply, 0) || reply.dataAvail() != 4)
                throw new IOException("ISOLATED_START_FAILED");
            int isolated = reply.readInt();
            if (isolated <= 0 || isolated == uid) throw new SecurityException();
            stage = "PROCESS";
            int result = waitFor(finished, end, cancel);
            if (result != 0) return new JSONObject().put("failure",result == -1 ? "LIBRARY" : "PYTHON");
            return new JSONObject().put("started", true).put("isolatedUid", isolated).put("result", result);
        } finally {
            if (worker != null && !finished.isDone()) {
                Parcel stop = Parcel.obtain();
                try { worker.transact(IsolatedShell.STOP, stop, null, IBinder.FLAG_ONEWAY); }
                catch (RemoteException ignored) {} finally { stop.recycle(); }
            }
            context.unbindService(this);
            data.recycle();
            reply.recycle();
        }
    }
}
