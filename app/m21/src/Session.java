package dev.androidagent.lab;

import android.content.Context;
import android.graphics.*;
import android.os.ParcelFileDescriptor;
import android.system.*;
import io.github.muntashirakon.adb.LocalLink;
import java.io.*;
import java.util.UUID;
import org.json.JSONObject;

/** One foreground session. No history or retries. The worker exits on EOF or expiry. */
final class Session implements AutoCloseable {
    private final String ticket = UUID.randomUUID().toString().replace("-", "");
    private final LocalLink link = new LocalLink();
    private final ParcelFileDescriptor channel;
    private final DataInputStream input;
    private final DataOutputStream output;
    private volatile boolean closed, transportEnded;
    private final Context context;
    final ScreenGate gate;
    private volatile boolean starting = true;
    private volatile String failure;
    private final java.util.concurrent.CountDownLatch transportDone = new java.util.concurrent.CountDownLatch(1);
    private final long startLimit = android.os.SystemClock.elapsedRealtime()+28000;
    volatile Frame current;

    static final class Frame {
        final int number;
        final byte[] jpeg;
        final Bitmap preview;
        Frame(DataInputStream in) throws IOException {
            String status = in.readUTF();
            if (!"OK".equals(status)) throw new IOException(DisplayProtocol.failure(status));
            number = in.readInt();
            int size = in.readInt();
            if (size < 1 || size > 1500000) throw new IOException("FRAME");
            jpeg = new byte[size];
            in.readFully(jpeg);
            preview = BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
            if (preview == null || preview.getWidth()!=Step.W || preview.getHeight()!=Step.H)
                throw new IOException("FRAME");
        }
    }

    Session(Context app) throws Exception {
        context = app.getApplicationContext();
        gate = ScreenStatus.forApp(context);
        gate.check().requireActive();
        channel = Bridge.arm(ticket,gate);
        try {
            Os.setsockoptTimeval(channel.getFileDescriptor(),OsConstants.SOL_SOCKET,OsConstants.SO_RCVTIMEO,
                    StructTimeval.fromMillis(14000));
            input = new DataInputStream(new FileInputStream(channel.getFileDescriptor()));
            output = new DataOutputStream(new FileOutputStream(channel.getFileDescriptor()));
        } catch (Exception failure) { close(); throw failure; }
    }

    void start(int port, DisplayProtocol.Launch launch) throws Exception {
        gate.check().requireActive();
        new Thread(() -> {
            try {
                DeviceKey key = new DeviceKey();
                link.launch(port,key.key(),key.certificate(),context.getApplicationInfo().sourceDir,ticket);
            } catch (Exception | LinkageError failed) {
                if (link.startup()==LocalLink.Startup.CONNECT)
                    failure = new LinkFailure(false,link.stage(),failed).code();
            } finally {
                transportEnded = true;
                transportDone.countDown();
                Bridge.disarm(ticket);
            }
        }, "M21 launch").start();
        output.writeUTF("start");
        output.flush();
        DisplayProtocol.receive(input,output,launch);
        send("observe",new JSONObject());
        starting = false;
    }

    String reason(Exception error) {
        ScreenGate.State state = gate.check();
        if (state!=ScreenGate.State.ACTIVE) return state.name();
        String code = DisplayProtocol.failure(error.getMessage());
        if (!"CHANNEL".equals(code) || !starting) return code;
        if (error instanceof java.io.InterruptedIOException) return "START_TIMEOUT";
        try { transportDone.await(350,java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        if (failure!=null) return failure;
        return "START_"+link.startup().name();
    }

    synchronized Frame send(String name, JSONObject args) throws Exception {
        if (closed) throw new IOException("STOPPED");
        gate.check().requireActive();
        Step step = new Step(name,args);
        if (step.frame != 0 && (current==null || step.frame!=current.number)) throw new IOException("STALE_FRAME");
        current = null;
        output.writeUTF(name);
        output.writeUTF(args.toString());
        output.flush();
        Frame result = new Frame(input);
        if (closed) throw new IOException("STOPPED");
        gate.check().requireActive();
        return current = result;
    }

    boolean alive() {
        if (closed) return false;
        // Let the worker read any final diagnostic before the foreground watchdog closes the fd.
        if (starting) return android.os.SystemClock.elapsedRealtime()<startLimit;
        if (transportEnded && (context==null || Recovery.wifi(context)
                || Recovery.debugging(context)!=1)) return false;
        try {
            StructPollfd poll = new StructPollfd();
            poll.fd = channel.getFileDescriptor();
            poll.events = (short)(OsConstants.POLLERR | OsConstants.POLLHUP);
            return Os.poll(new StructPollfd[]{poll},0)==0;
        } catch (Exception failure) { return false; }
    }

    @Override public void close() {
        gate.close();
        closed = true;
        current = null;
        Bridge.disarm(ticket);
        try { Os.shutdown(channel.getFileDescriptor(),OsConstants.SHUT_RDWR); } catch (Exception ignored) {}
        try { channel.close(); } catch (IOException ignored) {}
        new Thread(link::close).start();
    }
}
