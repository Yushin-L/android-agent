package dev.androidagent.lab;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.muntashirakon.adb.LocalLink;

public final class LabActivity extends Activity {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> stop("시간이 초과됐어요. 설정을 확인한 뒤 다시 시도하세요.");
    private LinearLayout column;
    private EditText pairPort, code, connectPort;
    private Button pair, check, forget, stop, display;
    private TextView status, keyStatus;
    private LocalLink link;
    private DisplayProbe probe;
    private boolean hasKey, ready;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xfff2f7f4);
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(20), dp(18), dp(20), dp(32));
        column.setFocusableInTouchMode(true);
        scroll.addView(column);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(scroll);
        label("Android Agent   /   M21", 15);
        label("기기 연결 진단", 26);
        label("운영 앱과 별개로 실행돼요. 이 시험은 명령을 실행하거나 다른 앱을 조작하지 않아요.", 17);
        keyStatus = label("", 16);
        status = label("검사할 항목을 선택하세요.", 17);
        status.setBackgroundColor(0xffdcefe5);
        status.setPadding(dp(12), dp(12), dp(12), dp(12));
        stop = button("검사 중지", v -> stop("검사를 중지했어요."));
        label("1   가상 화면", 20);
        label("디버깅 없이 시험 색상을 표시하고 Chrome 실행 가능 여부만 조회해요.", 16);
        display = button("가상 화면 검사", v -> display());
        label("2   이 폰과 페어링", 20);
        label("신뢰하는 Wi-Fi에서만 진행하세요. 설정과 이 앱을 분할 화면으로 열고 개발자 옵션 → 무선 디버깅 → 페어링 코드로 기기 페어링을 선택하세요.", 16);
        button("개발자 옵션 열기", v -> {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
            catch (RuntimeException e) { report("설정에서 개발자 옵션을 직접 열어 주세요."); }
        });
        label("팝업의 IP 주소 끝에 있는 포트와 6자리 코드를 입력하세요. 페어링하면 이 앱의 키로 ADB 시스템 명령을 실행할 권한이 생겨요. 이 버전은 연결만 확인해요.", 16);
        pairPort = number("페어링 포트", 5, false);
        code = number("6자리 코드", 6, true);
        pair = button("이 기기와 페어링", v -> new AlertDialog.Builder(this)
                .setTitle("진단 앱의 키를 이 폰에 등록할까요?")
                .setMessage("이 기기의 무선 디버깅에만 연결하세요. 검사를 마친 뒤 키와 시스템 페어링을 모두 삭제할 수 있어요.")
                .setNegativeButton("취소", (d, w) -> code.getText().clear())
                .setPositiveButton("등록", (d, w) -> start(true)).show());
        label("3   저장된 키로 연결 확인", 20);
        label("무선 디버깅 첫 화면의 ‘IP 주소 및 포트’에서 포트만 입력하세요. 페어링 포트와 달라요. 확인 후 즉시 연결을 닫아요.", 16);
        connectPort = number("연결 포트", 5, false);
        check = button("TLS 연결 확인", v -> start(false));
        label("4   연결 해제", 20);
        label("앱에서 키를 지우고 무선 디버깅의 페어링된 기기에서 AndroidAgent-M21도 삭제하세요.", 16);
        forget = button("저장된 키 삭제", v -> new AlertDialog.Builder(this)
                .setTitle("이 기기의 진단 키를 삭제할까요?")
                .setMessage("다시 연결하려면 새 페어링 코드가 필요해요.")
                .setNegativeButton("취소", null)
                .setPositiveButton("삭제", (d, w) -> keys(true)).show());
        keys(false);
    }

    private void keys(boolean erase) {
        ready = false;
        update();
        WORK.execute(() -> {
            try {
                DeviceKey key = new DeviceKey();
                if (erase) key.erase();
                boolean exists = key.exists();
                ui.post(() -> {
                    if (isDestroyed()) return;
                    hasKey = exists;
                    ready = true;
                    update();
                    if (erase) report("진단 키를 삭제했어요. 설정에서 AndroidAgent-M21도 삭제하세요.");
                });
            } catch (Exception e) {
                ui.post(() -> report("기기 키 저장소를 확인하지 못했어요."));
            }
        });
    }

    private void display() {
        report("가상 화면을 검사하고 있어요.");
        probe = new DisplayProbe(ui, message -> {
            probe = null;
            update();
            report(message);
        });
        update();
        probe.start(this);
    }

    private void start(boolean pairing) {
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        NetworkCapabilities network = connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
        if (network == null || !network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            report("이 검사는 Wi-Fi 연결이 필요해요.");
            return;
        }
        int port = LocalLink.parsePort((pairing ? pairPort : connectPort).getText().toString());
        if (port == -1) { report("설정에 표시된 포트를 확인해 주세요."); return; }
        if (pairing && code.length() != 6) { report("6자리 코드를 입력해 주세요."); return; }
        byte[] digits = new byte[pairing ? 6 : 0];
        for (int i = 0; i < digits.length; ++i) digits[i] = (byte) code.getText().charAt(i);
        code.getText().clear();
        LocalLink request = link = new LocalLink();
        report(pairing ? "기기와 페어링 중이에요." : "TLS 응답을 확인하고 있어요.");
        update();
        ui.postDelayed(timeout, 15000);
        WORK.execute(() -> runProbe(request, pairing, port, digits));
    }

    private void runProbe(LocalLink request, boolean pairing, int port, byte[] digits) {
        DeviceKey key = null;
        boolean created = false;
        boolean success = false;
        try (LocalLink ignored = request) {
            key = new DeviceKey();
            if (pairing) {
                key.create();
                created = true;
                request.pair(port, digits, key.key(), key.certificate());
            } else if (key.exists()) {
                request.check(port, key.key(), key.certificate());
            } else {
                throw new IllegalStateException();
            }
            success = true;
        } catch (Exception | LinkageError failed) {
            if (created) {
                try { key.erase(); } catch (Exception ignored) { /* refresh actual key state */ }
            }
        } finally {
            Arrays.fill(digits, (byte) 0);
        }
        final boolean ok = success;
        ui.post(() -> {
            if (link != request) return;
            ui.removeCallbacks(timeout);
            link = null;
            keys(false);
            if (pairing) report(ok ? "페어링을 마쳤어요. 3단계에서 연결을 확인하세요."
                    : "페어링 실패. 설정에서 새 코드와 페어링 포트를 확인하세요.");
            else report(ok ? "로컬 ADB의 TLS 연결 응답을 확인하고 연결을 닫았어요."
                    : "연결 실패. Wi-Fi와 무선 디버깅, 연결 포트와 페어링 유효 여부를 확인하세요.");
        });
    }

    private void stop(String message) {
        ui.removeCallbacks(timeout);
        if (probe != null) {
            probe.close();
            probe = null;
        }
        if (link != null) {
            link.close();
            link = null;
            keys(false);
        }
        update();
        report(message);
    }

    @Override protected void onStop() {
        code.getText().clear();
        if (link != null || probe != null) stop("화면을 떠나서 검사를 중지했어요.");
        super.onStop();
    }

    private void update() {
        boolean busy = link != null || probe != null;
        keyStatus.setText(!ready ? "키 확인 중" : hasKey ? "기기에 진단 키가 있어요." : "저장된 진단 키 없음");
        pair.setEnabled(ready && !busy && !hasKey);
        check.setEnabled(ready && !busy && hasKey);
        forget.setEnabled(check.isEnabled());
        display.setEnabled(!busy);
        stop.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void report(String message) {
        status.setText(message);
        status.post(() -> status.requestRectangleOnScreen(
                new android.graphics.Rect(0, 0, status.getWidth(), status.getHeight())));
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(0xff163c31);
        view.setLineSpacing(0, 1.22f);
        if (size >= 20) view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(0, dp(size >= 20 ? 18 : 6), 0, dp(8));
        column.addView(view);
        return view;
    }

    private Button button(String name, View.OnClickListener action) {
        Button view = new Button(this);
        view.setText(name);
        view.setTextColor(0xffffffff);
        view.setBackgroundTintList(new android.content.res.ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}}, new int[]{0xff66736f, 0xff196447}));
        view.setFilterTouchesWhenObscured(true);
        view.setOnClickListener(action);
        column.addView(view);
        return view;
    }

    private EditText number(String hint, int length, boolean password) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setInputType(InputType.TYPE_CLASS_NUMBER |
                (password ? InputType.TYPE_NUMBER_VARIATION_PASSWORD : 0));
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(length)});
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        field.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        column.addView(field);
        return field;
    }
}
