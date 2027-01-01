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
    private LinearLayout column, pairingFields;
    private EditText pairPort, code, connectPort;
    private Button pair, check, forget, stop, display, chrome;
    private android.widget.CheckBox auto;
    private TextView status, keyStatus;
    private LocalLink link;
    private DisplayProbe probe;
    private boolean hasKey, ready, pairingNow;

    private final Runnable timeout = () -> {
        if (link==null) return;
        LinkFailure failure = new LinkFailure(pairingNow,link.stage(),new java.net.SocketTimeoutException());
        Evidence.add(this,failure);
        stop(failure.message());
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll = new ScrollView(this);
        boolean dark = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        scroll.setBackgroundColor(dark ? 0xff111a16 : 0xfff2f7f4);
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
        if (!Signer.STANDALONE && android.os.Build.VERSION.SDK_INT<36) { finish(); return; }
        if (Signer.STANDALONE) label("Android Agent   /   M21", 15);
        label("Chrome 가상 화면", 26);
        label("설치된 Chrome을 별도 화면에서 직접 조작하거나 FreeHand에 맡길 수 있어요. 기존 프로필이 열릴 수 있으니 민감한 화면은 공유하지 마세요.",17);
        keyStatus = label("", 16);
        status = label("신뢰하는 Wi-Fi에서만 무선 디버깅을 사용하세요.", 17);
        status.setBackgroundColor(dark ? 0xff203c30 : 0xffdcefe5);
        status.setPadding(dp(12), dp(12), dp(12), dp(12));
        stop = button("검사 중지", v -> stop("검사를 중지했어요."));
        button("작업 기록",v->new AlertDialog.Builder(this).setTitle("이 기기의 최근 32단계")
                .setMessage(Evidence.summary(this)).setPositiveButton("닫기",null)
                .setNegativeButton("기록 지우기",(d,w)->getSharedPreferences("evidence",0).edit().clear().apply()).show());
        if (Signer.STANDALONE) button("FreeHand 계정 준비",v -> startActivity(new Intent(this,dev.androidagent.probe.LabChat.class)));
        button("개발자 옵션 열기", v -> {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
            catch (RuntimeException e) { report("설정에서 개발자 옵션을 직접 열어 주세요."); }
        });
        LinearLayout root = column;
        pairingFields = column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column);
        label("가상 화면 확인",20);
        label("디버깅 없이 시험 색상을 표시하고 Chrome 실행 가능 여부만 조회해요.", 16);
        display = button("가상 화면 검사", v -> display());
        label("이 폰과 처음 연결하기", 20);
        if (!Signer.STANDALONE) label("M21 시험판과 키가 달라 처음 한 번은 이 앱에서 페어링해야 해요.",16);
        label("신뢰하는 Wi-Fi에서만 진행하세요. 설정과 Android Agent를 분할 화면으로 열고 개발자 옵션 → 무선 디버깅 → 페어링 코드로 기기 페어링을 선택하세요.", 16);
        label("팝업의 IP 주소 끝에 있는 포트와 6자리 코드를 입력하세요. 페어링하면 이 앱의 키로 ADB 시스템 명령을 실행할 권한이 생겨요. 이 앱은 Chrome 가상 화면용 프로그램만 시작해요.", 16);
        pairPort = number("페어링 포트", 5, false);
        code = number("6자리 코드", 6, true);
        pair = button("이 기기와 페어링", v -> new AlertDialog.Builder(this)
                .setTitle("Android Agent의 키를 이 폰에 등록할까요?")
                .setMessage("이 기기의 무선 디버깅에만 연결하세요. 검사를 마친 뒤 키와 시스템 페어링을 모두 삭제할 수 있어요.")
                .setNegativeButton("취소", (d, w) -> code.getText().clear())
                .setPositiveButton("등록", (d, w) -> start(true)).show());
        column = root;
        label("연결 포트 확인",20);
        label("무선 디버깅 첫 화면의 ‘IP 주소 및 포트’에서 포트만 입력하세요. 페어링 포트와 달라요. 확인 후 즉시 연결을 닫아요.", 16);
        connectPort = number("연결 포트", 5, false);
        check = button("TLS 연결 확인", v -> start(false));
        auto = new android.widget.CheckBox(this);
        auto.setText("업데이트·재부팅 뒤 Wi-Fi에서 로컬 연결만 자동 확인");
        auto.setChecked(Recovery.prefs(this).getBoolean("auto",false));
        auto.setOnCheckedChangeListener((b,enabled) -> {
            if (!enabled) Recovery.disable(this);
            else {
                Recovery.prefs(this).edit().putBoolean("auto",true).apply();
                report("TLS 연결 확인을 눌러 기기 응답을 등록하세요.");
            }
        });
        column.addView(auto);
        label("Chrome 시작",20);
        label("분할 화면을 끝내고 주 화면에서 Chrome을 닫은 뒤 시작하세요. 주 화면에 Chrome이 나타나면 즉시 중지하세요. 화면을 떠나거나 95초 동안 조작하지 않으면 종료돼요.",16);
        chrome = button("가상 화면에서 Chrome 열기",v -> {
            int port = LocalLink.parsePort(connectPort.getText().toString());
            if (port<0 || !Recovery.wifi(this) || Recovery.debugging(this)==0 || android.os.Build.VERSION.SDK_INT<36) {
                report("Android 16 이상, Wi-Fi와 무선 디버깅, 연결 포트를 확인하세요.");
                return;
            }
            new AlertDialog.Builder(this).setTitle("이 폰의 Chrome을 열까요?")
                    .setMessage("ADB 권한으로 10분 이내의 전용 화면을 열고 example.org에 접속해요. 기존 탭에 영향이 있을 수 있어요. 화면을 모델에 보내기 전에는 별도 확인을 받아요.")
                    .setNegativeButton("취소",null).setPositiveButton("시작",(d,w)->
                        startActivity(new Intent(this,ConsoleActivity.class).putExtra("port",port))).show();
        });
        label("연결 해제",20);
        label("앱에서 키를 지우고 무선 디버깅의 페어링된 기기에서 "+Signer.PEER+"도 삭제하세요.", 16);
        forget = button("저장된 키 삭제", v -> new AlertDialog.Builder(this)
                .setTitle("이 기기의 페어링 키를 삭제할까요?")
                .setMessage("다시 연결하려면 새 페어링 코드가 필요해요.")
                .setNegativeButton("취소", null)
                .setPositiveButton("삭제", (d, w) -> keys(true)).show());
        int port = Recovery.prefs(this).getInt("port",-1);
        if (port>0) connectPort.setText(""+port);
        keys(false);
    }

    @Override protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        Lab app = (Lab)getApplication();
        String last = app.last.isEmpty()?Recovery.prefs(this).getString("report",""):app.last;
        if (!last.isEmpty()) report(last);
        app.last = "";
    }

    private void keys(boolean erase) {
        if (erase) {
            Recovery.disable(this);
            auto.setChecked(false);
            connectPort.getText().clear();
        }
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
                    if (erase) report("페어링 키를 삭제했어요. 설정에서 "+Signer.PEER+"도 삭제하세요.");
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
        pairingNow = pairing;
        LocalLink request = link = new LocalLink();
        report(pairing ? "기기와 페어링 중이에요." : "TLS 응답을 확인하고 있어요.");
        update();
        ui.postDelayed(timeout, 15000);
        WORK.execute(() -> runProbe(request, pairing, port, digits));
    }

    private void runProbe(LocalLink request, boolean pairing, int port, byte[] digits) {
        DeviceKey key = null;
        boolean created = false;
        LinkFailure problem = null;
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
        } catch (Exception | LinkageError failed) {
            problem = new LinkFailure(pairing,request.stage(),failed);
            if (created) {
                try { key.erase(); } catch (Exception ignored) { /* refresh actual key state */ }
            }
        } finally {
            Arrays.fill(digits, (byte) 0);
        }
        final LinkFailure failure = problem;
        ui.post(() -> {
            if (link != request) return;
            ui.removeCallbacks(timeout);
            link = null;
            keys(false);
            if (failure!=null) {
                Evidence.add(this,failure);
                report(failure.message());
                return;
            }
            Evidence.add(this,pairing?Evidence.Event.PAIR:Evidence.Event.TLS);
            if (!pairing && auto.isChecked()) Recovery.prefs(this).edit()
                    .putString("peer",request.peer()).putInt("port",port).apply();
            report(pairing ? "페어링을 마쳤어요. 연결 포트를 입력하고 TLS 연결을 확인하세요."
                    : "로컬 ADB의 TLS 연결 응답을 확인하고 연결을 닫았어요.");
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
        keyStatus.setText(!ready ? "키 확인 중" : hasKey ? "기기에 페어링 키가 있어요." : "저장된 페어링 키 없음");
        pairingFields.setVisibility(hasKey && !Signer.STANDALONE ? View.GONE : View.VISIBLE);
        pair.setEnabled(ready && !busy && !hasKey);
        check.setEnabled(ready && !busy && hasKey);
        forget.setEnabled(check.isEnabled());
        chrome.setEnabled(check.isEnabled());
        auto.setEnabled(check.isEnabled());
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
