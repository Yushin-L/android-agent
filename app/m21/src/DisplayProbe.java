package dev.androidagent.lab;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Presentation;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.view.Display;
import android.view.View;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

/** An own-content-only surface, no projection, no external Activity start. Main thread only. */
final class DisplayProbe implements AutoCloseable {
    private final Handler main;
    private final Consumer<String> done;
    private final Runnable timeout = () -> finish("가상 화면에 시험 색상이 표시되지 않았어요.");
    private ImageReader frames;
    private VirtualDisplay virtual;
    private Presentation card;
    private boolean closed;
    private String chrome;

    DisplayProbe(Handler main, Consumer<String> done) {
        this.main = main;
        this.done = done;
    }

    void start(Activity activity) {
        try {
            frames = ImageReader.newInstance(480, 800, PixelFormat.RGBA_8888, 2);
            virtual = activity.getSystemService(DisplayManager.class).createVirtualDisplay(
                    "M21 test", 480, 800, 240, frames.getSurface(),
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION |
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY);
            Display display = virtual == null ? null : virtual.getDisplay();
            if (display == null || !display.isValid() || display.getDisplayId() <= Display.DEFAULT_DISPLAY) {
                finish("별도 가상 화면을 만들지 못했어요.");
                return;
            }
            // Check before adding our own window. A positive answer is not proof of a launch.
            chrome = checkChrome(activity, display.getDisplayId());
            frames.setOnImageAvailableListener(this::read, main);
            card = new Presentation(activity, display);
            View sample = new View(card.getContext());
            sample.setBackgroundColor(0xff217659);
            card.setContentView(sample);
            card.show();
            main.postDelayed(timeout, 4000);
        } catch (RuntimeException error) {
            finish("기기에서 가상 화면 검사를 완료하지 못했어요.");
        }
    }

    private static String checkChrome(Activity activity, int id) {
        try {
            Intent launch = activity.getPackageManager().getLaunchIntentForPackage("com.android.chrome");
            if (launch == null) return "앱을 찾지 못함";
            return activity.getSystemService(ActivityManager.class)
                    .isActivityStartAllowedOnDisplay(activity, id, launch)
                    ? "시스템 사전 검사 허용" : "시스템 사전 검사 거부";
        } catch (SecurityException unavailable) {
            return "조회 권한 없음";
        }
    }

    private void read(ImageReader source) {
        if (closed) return;
        boolean found;
        try (Image frame = source.acquireLatestImage()) {
            if (frame == null) return;
            Image.Plane plane = frame.getPlanes()[0];
            ByteBuffer pixels = plane.getBuffer();
            int p = frame.getHeight() / 2 * plane.getRowStride() + frame.getWidth() / 2 * plane.getPixelStride();
            found = Math.abs((pixels.get(p) & 255) - 33) < 5
                    && Math.abs((pixels.get(p + 1) & 255) - 118) < 5
                    && Math.abs((pixels.get(p + 2) & 255) - 89) < 5;
        } catch (RuntimeException error) {
            finish("시험 색상을 읽지 못했어요.");
            return;
        }
        if (found) finish("자체 가상 화면에서 시험 색상을 확인했어요.\nChrome 실행 가능 여부 · " + chrome
                + "\n일반 앱 권한으로만 검사했어요. Chrome은 실행하지 않았어요.");
    }

    private void finish(String message) {
        if (closed) return;
        close();
        done.accept(message);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(timeout);
        try {
            if (frames != null) frames.setOnImageAvailableListener(null, null);
            if (card != null && card.isShowing()) card.dismiss();
        } finally {
            try { if (virtual != null) virtual.release(); }
            finally { if (frames != null) frames.close(); }
        }
    }
}
