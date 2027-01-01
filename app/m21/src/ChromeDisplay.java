package dev.androidagent.lab;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.hardware.display.*;
import android.hardware.input.InputManager;
import android.media.*;
import android.os.*;
import android.view.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import org.json.JSONObject;

/** Short-lived, foreground-only Android 16 experiment. All commands arrive over one private fd. */
public final class ChromeDisplay {
    private static final String LAB = "dev.androidagent.lab", CHROME = "com.android.chrome";
    private static final int DESTROY_CONTENT = 1 << 8, TRUSTED = 1 << 10,
            OWN_FOCUS = 1 << 14, NO_FOCUS_STEAL = 1 << 16;
    private final Step.Lease lease = new Step.Lease();
    private final Context context;
    private int chromeUid;
    private VirtualDisplay display;
    private ImageReader reader;
    private int id;
    private Bitmap latest, previous, spare;
    private volatile long deadline;
    private ParcelFileDescriptor client;
    private String stage = "DISPLAY";

    private final IBinder screenStatus;

    private ChromeDisplay(Context ctx,IBinder screenStatus) {
        this.screenStatus = screenStatus;
        context = ctx;
    }

    public static void main(String[] args) {
        if (android.os.Process.myUid() != 2000 || Build.VERSION.SDK_INT < 36 || args.length != 1) return;
        String startup = "CONTEXT";
        try {
            Looper.prepareMainLooper();
            Class<?> type = Class.forName("android.app.ActivityThread");
            Object thread = type.getMethod("systemMain").invoke(null);
            Context system = (Context) type.getMethod("getSystemContext").invoke(thread);
            Context ctx = system.createPackageContext("com.android.shell", 0);
            startup = "IDENTITY";
            PackageManager pm = ctx.getPackageManager();
            if (!pm.getApplicationInfo(LAB, 0).sourceDir.equals(System.getenv("CLASSPATH"))) throw new SecurityException();
            byte[] pin = new byte[32];
            for (int i = 0; i < pin.length; i++)
                pin[i] = (byte)Integer.parseInt(Signer.SHA256.substring(i*2, i*2+2), 16);
            if (!pm.hasSigningCertificate(LAB, pin, PackageManager.CERT_INPUT_SHA256)) throw new SecurityException();
            startup = "BRIDGE";
            DisplayChannel channel = DisplayChannel.connect(args[0]);
            startup = "WORKER";
            ChromeDisplay worker = new ChromeDisplay(ctx,channel.screenStatus);
            new Thread(() -> {
                try { worker.serve(channel.fd); }
                catch (Exception ignored) {}
                finally {
                    if (worker.display != null) worker.display.release();
                    if (worker.reader != null) worker.reader.close();
                    System.exit(0);
                }
            }).start();
            Looper.loop();
        } catch (Exception | LinkageError refused) {
            // Only a bounded, fixed marker, never arguments, identifiers or exception text.
            try (FileOutputStream stdout = new FileOutputStream(FileDescriptor.out)) {
                stdout.write(("M21:" + startup + "\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            } catch (IOException ignored) {}
            System.exit(1);
        }
    }

    private void serve(ParcelFileDescriptor fd) throws Exception {
        client = fd;
        deadline = SystemClock.elapsedRealtime() + 15000;
        new Thread(() -> {
            while (SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(200);
            System.exit(1);
        }).start();
        try (DataInputStream in = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(fd));
             DataOutputStream out = new DataOutputStream(new FileOutputStream(fd.getFileDescriptor()))) {
            try {
                if (!"start".equals(in.readUTF())) return;
                stage = "CHROME_MISSING";
                chromeUid = context.getPackageManager().getApplicationInfo(CHROME,0).uid;
                start(in,out);
                // Startup reports its own diagnostic. Keep the expiry timer independent of Binder.
                new Thread(() -> {
                    while (ScreenStatus.read(screenStatus)==ScreenGate.State.ACTIVE) SystemClock.sleep(200);
                    System.exit(1);
                }, "M21 screen").start();
                final long limit = SystemClock.elapsedRealtime() + 600000;
                while (true) {
                    deadline = Math.min(limit,SystemClock.elapsedRealtime()+95000);
                    String name = in.readUTF();
                    Step step = new Step(name,new JSONObject(in.readUTF()));
                    if ("stop".equals(name)) return;
                    stage = "OWNER";
                    if (!owned()) throw new IOException();
                    Step.FrameResult result = Step.FrameResult.OK;
                    if (step.frame != 0) {
                        stage = "STALE_FRAME";
                        synchronized (this) {
                            result = lease.consume(step.frame,SystemClock.elapsedRealtime(),latest.sameAs(previous));
                        }
                        if (result==Step.FrameResult.OK) {
                            stage = "INPUT_UNCONFIRMED";
                            act(step);
                            SystemClock.sleep(600);
                        }
                    }
                    // Only known pre-input refusals can return a fresh frame. Never replay a step.
                    stage = "FRAME";
                    Bitmap image = snapshot();
                    if (!owned() || blank(image)) throw new IOException();
                    previous = image;
                    ByteArrayOutputStream data = new ByteArrayOutputStream();
                    if (!image.compress(Bitmap.CompressFormat.JPEG, 85, data)) throw new IOException();
                    requireActive();
                    out.writeUTF(result.name());
                    out.writeInt(lease.observed(SystemClock.elapsedRealtime()));
                    out.writeInt(data.size());
                    data.writeTo(out);
                    out.flush();
                }
            } catch (Exception refused) {
                String failure = DisplayProtocol.failure(refused.getMessage());
                out.writeUTF("CHANNEL".equals(failure) ? stage : failure);
                out.flush();
            }
        }
    }

    private void requireActive() throws IOException {
        ScreenStatus.read(screenStatus).requireActive();
    }

    private void start(DataInputStream in, DataOutputStream out) throws Exception {
        stage = "GATE_CLOSED";
        requireActive();
        stage = "DISPLAY";
        reader = ImageReader.newInstance(Step.W,Step.H,PixelFormat.RGBA_8888,3);
        reader.setOnImageAvailableListener(this::read,new Handler(Looper.getMainLooper()));
        display = context.getSystemService(DisplayManager.class).createVirtualDisplay(
                "M21 Chrome", Step.W, Step.H, 280, reader.getSurface(),
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                        | DESTROY_CONTENT | TRUSTED | OWN_FOCUS | NO_FOCUS_STEAL);
        id = display.getDisplay().getDisplayId();
        if (id <= Display.DEFAULT_DISPLAY) throw new IOException();
        stage = "TASKS";
        if (owned()) throw new IOException("CHROME_CONFLICT");
        stage = "LAUNCH";
        requireActive();
        DisplayProtocol.announce(out,id);
        if (!"LAUNCHED".equals(in.readUTF())) throw new IOException();
        for (int i=0; i<40; ++i) {
            SystemClock.sleep(200);
            stage = "TASKS";
            if (owned()) {
                if (ready()) return;
                stage = "NO_FRAME";
            } else stage = "NO_WINDOW";
        }
        throw new IOException();
    }

    private boolean owned() throws Exception {
        requireActive();
        if (id <= 0 || !display.getDisplay().isValid()) throw new IOException("DISPLAY_GONE");
        android.system.StructPollfd connection = new android.system.StructPollfd();
        connection.fd = client.getFileDescriptor();
        connection.events = (short)(android.system.OsConstants.POLLHUP | android.system.OsConstants.POLLERR);
        if (android.system.Os.poll(new android.system.StructPollfd[]{connection},0)!=0) throw new IOException();
        boolean found = false, foreground = false;
        for (ActivityManager.RunningTaskInfo task :
                context.getSystemService(ActivityManager.class).getRunningTasks(100)) {
            if (!task.getClass().getField("isVisible").getBoolean(task)) continue;
            int screen = task.getClass().getField("displayId").getInt(task);
            String pkg = task.topActivity == null ? "" : task.topActivity.getPackageName();
            if (screen == Display.DEFAULT_DISPLAY && LAB.equals(pkg)) foreground = true;
            if (screen == id) {
                if (!CHROME.equals(pkg) || found) throw new IOException("OWNER");
                found = true;
            } else if (CHROME.equals(pkg)) throw new IOException("CHROME_CONFLICT");
        }
        if (!foreground) throw new IOException("FOREGROUND");
        return found;
    }

    private Bitmap snapshot() throws Exception {
        Bitmap sample;
        synchronized (this) {
            sample = latest.copy(Bitmap.Config.ARGB_8888,false);
        }
        Step.Settle settle = new Step.Settle(SystemClock.elapsedRealtime());
        while (true) {
            SystemClock.sleep(100);
            requireActive();
            synchronized (this) {
                boolean same = latest.sameAs(sample);
                if (!same) sample = latest.copy(Bitmap.Config.ARGB_8888,false);
                if (settle.done(SystemClock.elapsedRealtime(),same)) return sample;
            }
        }
    }

    private synchronized boolean ready() { return latest!=null && !blank(latest); }

    private void read(ImageReader source) {
        try (Image image = source.acquireLatestImage()) {
            if (image == null) return;
            Image.Plane plane = image.getPlanes()[0];
            if (plane.getPixelStride()!=4 || image.getWidth()!=Step.W || image.getHeight()!=Step.H)
                throw new IllegalStateException();
            ByteBuffer bytes = plane.getBuffer();
            if (plane.getRowStride()!=Step.W*4) {
                ByteBuffer packed = ByteBuffer.allocateDirect(Step.W*Step.H*4);
                for (int y=0; y<Step.H; y++) {
                    int offset = y*plane.getRowStride();
                    bytes.limit(offset+Step.W*4).position(offset);
                    packed.put(bytes);
                }
                packed.flip();
                bytes = packed;
            }
            synchronized (this) {
                Bitmap frame = spare!=null ? spare : Bitmap.createBitmap(Step.W,Step.H,Bitmap.Config.ARGB_8888);
                frame.copyPixelsFromBuffer(bytes);
                spare = latest;
                latest = frame;
            }
        } catch (RuntimeException invalid) { System.exit(1); }
    }

    private static boolean blank(Bitmap image) {
        int color = image.getPixel(0,0);
        for (int y=16; y<Step.H; y+=16)
            for (int x=16; x<Step.W; x+=16)
                if (image.getPixel(x,y)!=color) return false;
        return true;
    }

    private void act(Step step) throws Exception {
        if ("enter".equals(step.op)) {
            long now = SystemClock.uptimeMillis();
            KeyEvent down = new KeyEvent(now,now,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER,0,0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD,0,0,InputDevice.SOURCE_KEYBOARD);
            inject(down);
            inject(KeyEvent.changeAction(down,KeyEvent.ACTION_UP));
            return;
        }
        if ("input".equals(step.op)) {
            KeyEvent[] keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(step.text.toCharArray());
            if (keys == null) throw new IOException();
            for (KeyEvent key : keys) inject(key);
            return;
        }
        long start = SystemClock.uptimeMillis();
        boolean scroll = "scroll".equals(step.op);
        int x = scroll ? Step.W/2 : step.x, dy = "down".equals(step.text) ? -40 : 40;
        int y = scroll ? Step.H/2-6*dy : step.y;
        touch(start, MotionEvent.ACTION_DOWN, x, y);
        if (scroll) for (int i=0; i<12; i++) {
            SystemClock.sleep(20);
            y += dy;
            touch(start, MotionEvent.ACTION_MOVE, x, y);
        }
        touch(start, MotionEvent.ACTION_UP, x, y);
    }

    private void touch(long start, int action, int x, int y) throws Exception {
        MotionEvent event = MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,x,y,0);
        try { event.setSource(InputDevice.SOURCE_TOUCHSCREEN); inject(event); }
        finally { event.recycle(); }
    }

    private void inject(InputEvent event) throws Exception {
        if (!owned()) throw new IOException();
        InputEvent.class.getMethod("setDisplayId",int.class).invoke(event,id);
        if ((int)InputEvent.class.getMethod("getDisplayId").invoke(event)!=id) throw new IOException();
        requireActive();
        // Require both display and receiving UID. No unscoped fallback or replay.
        if (!(boolean)InputManager.class.getMethod("injectInputEvent",InputEvent.class,int.class,int.class)
                .invoke(context.getSystemService(InputManager.class),event,2,chromeUid)) throw new IOException();
    }
}
