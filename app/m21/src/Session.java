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
    private Context context;
    volatile Frame current;

    static final class Frame {
        final int number;
        final byte[] jpeg;
        final Bitmap preview;
        Frame(DataInputStream in) throws IOException {
            String status = in.readUTF();
            if (!"OK".equals(status)) throw new IOException(status);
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

    Session() throws Exception {
        channel = Bridge.arm(ticket);
        try {
            Os.setsockoptTimeval(channel.getFileDescriptor(),OsConstants.SOL_SOCKET,OsConstants.SO_RCVTIMEO,
                    StructTimeval.fromMillis(14000));
            input = new DataInputStream(new FileInputStream(channel.getFileDescriptor()));
            output = new DataOutputStream(new FileOutputStream(channel.getFileDescriptor()));
        } catch (Exception failure) { close(); throw failure; }
    }

    void start(Context app, int port) throws Exception {
        context = app;
        new Thread(() -> {
            try {
                DeviceKey key = new DeviceKey();
                link.launch(port,key.key(),key.certificate(),app.getApplicationInfo().sourceDir,ticket);
            } catch (Exception | LinkageError failed) {
                // A lost transport cannot authorize a new session. The channel determines liveness.
            } finally { transportEnded = true; Bridge.disarm(ticket); }
        }, "M21 launch").start();
        output.writeUTF("start");
        send("observe",new JSONObject());
    }

    synchronized Frame send(String name, JSONObject args) throws Exception {
        if (closed) throw new IOException("STOPPED");
        Step step = new Step(name,args);
        if (step.frame != 0 && (current==null || step.frame!=current.number)) throw new IOException("STALE_FRAME");
        current = null;
        output.writeUTF(name);
        output.writeUTF(args.toString());
        output.flush();
        Frame result = new Frame(input);
        if (closed) throw new IOException("STOPPED");
        return current = result;
    }

    boolean alive() {
        if (closed || (transportEnded && (context==null || Recovery.wifi(context)
                || Recovery.debugging(context)!=1))) return false;
        try {
            StructPollfd poll = new StructPollfd();
            poll.fd = channel.getFileDescriptor();
            poll.events = (short)(OsConstants.POLLERR | OsConstants.POLLHUP);
            return Os.poll(new StructPollfd[]{poll},0)==0;
        } catch (Exception failure) { return false; }
    }

    @Override public void close() {
        closed = true;
        current = null;
        Bridge.disarm(ticket);
        try { Os.shutdown(channel.getFileDescriptor(),OsConstants.SHUT_RDWR); } catch (Exception ignored) {}
        try { channel.close(); } catch (IOException ignored) {}
        new Thread(link::close).start();
    }
}
