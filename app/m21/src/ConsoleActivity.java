package dev.androidagent.lab;

import android.app.*;
import android.content.*;
import android.graphics.Matrix;
import android.os.*;
import android.view.*;
import android.widget.*;
import dev.androidagent.probe.LabChat;
import io.github.muntashirakon.adb.LocalLink;
import org.json.JSONObject;

/** Manual operation and handoff stay in the same app. This activity cannot be started externally. */
public final class ConsoleActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Lab lab;
    private Session target;
    private ImageView image;
    private TextView status;
    private Button handoff;
    private boolean pending, inChat, ended, resumed;
    private LinearLayout actions;
    private Button exit;
    private Session.Frame shown, pressed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        lab = (Lab)getApplication();
        if (state!=null || !Recovery.wifi(this) || Recovery.debugging(this)==0) { finish(); return; }
        int port = getIntent().getIntExtra("port",-1);
        if (LocalLink.parsePort(""+port)<0) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24,24,24,24);
        root.setOnApplyWindowInsetsListener((view,bars)-> {
            android.graphics.Insets area = bars.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(area.left+16,area.top+16,area.right+16,area.bottom+16);
            return bars;
        });
        status = new TextView(this);
        status.setTextSize(17);
        status.setText("전용 화면에서 Chrome을 여는 중이에요.");
        root.addView(status);
        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setFilterTouchesWhenObscured(true);
        image.setOnTouchListener((v,event) -> {
            int action = event.getActionMasked();
            if (action==MotionEvent.ACTION_DOWN) pressed = pending ? null : shown;
            if (action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_POINTER_DOWN) pressed = null;
            if (action==MotionEvent.ACTION_UP && shown!=null && pressed==shown && !pending) {
                pressed = null;
                float[] point = {event.getX(),event.getY()};
                Matrix inverse = new Matrix();
                if (image.getImageMatrix().invert(inverse)) {
                    inverse.mapPoints(point);
                    if (point[0]>=0 && point[0]<Step.W && point[1]>=0 && point[1]<Step.H)
                        act("tap",(int)point[0],(int)point[1],"");
                }
            }
            return true;
        });
        root.addView(image,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout row = actions = new LinearLayout(this);
        root.addView(row);
        button(row,"새로고침",v->act("observe",0,0,""));
        button(row,"위로",v->act("scroll",0,0,"up"));
        button(row,"아래로",v->act("scroll",0,0,"down"));
        button(row,"입력",v->{
            if (pending || shown==null) return;
            EditText text = new EditText(this);
            text.setSaveEnabled(false);
            text.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            text.setHint("영문·숫자 등 96자 이내");
            AlertDialog ask = new AlertDialog.Builder(this).setTitle("인증 정보는 입력하지 마세요").setView(text)
                    .setNegativeButton("취소",null).setPositiveButton("입력",(d,w)->act("input",0,0,text.getText().toString())).create();
            ask.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            ask.show();
        });
        LinearLayout bottom = new LinearLayout(this);
        root.addView(bottom);
        handoff = button(bottom,"FreeHand에 맡기기",v -> {
            if (pending || shown==null) return;
            new AlertDialog.Builder(this).setTitle("한 대화의 한 요청에만 허용")
                    .setMessage("현재 화면에 대해 물어보거나 원하는 작업을 적어 주세요. 첫 화면 전송과 이후 화면 공유·입력은 각각 직접 승인해야 해요. 인증·결제·전송은 거절하세요.")
                    .setPositiveButton("대화 열기",(d,w)-> {
                        inChat = lab.delegated = true;
                        startActivity(new Intent(this,LabChat.class).putExtra("task",true));
                    }).setNegativeButton("취소",null).show();
        });
        handoff.setEnabled(false);
        exit = button(bottom,"화면 종료",v->{
            if (!ended && target!=null && lab.active()==target) lab.stop("가상 화면을 종료했어요.");
            finish();
        });
        setContentView(root);
        try {
            target = new Session(getApplicationContext());
            lab.begin(target);
            run(Evidence.Event.CHROME_FRAME,()->target.start(port,this::launchChrome));
        } catch (Exception failure) { failed(DisplayProtocol.failure(failure.getMessage())); }
    }

    private void launchChrome(int id) throws Exception {
        // Starting an Activity requires the registered, visible app process. Never use the
        // unregistered display worker as an Activity caller or fall back to display zero.
        java.util.concurrent.FutureTask<String> open = new java.util.concurrent.FutureTask<>(()-> {
            if (!resumed || isFinishing() || isDestroyed() || ended || lab.active()!=target) return "APP_PAUSED";
            ScreenGate.State state = target.gate.check();
            if (state!=ScreenGate.State.ACTIVE) return state.name();
            if (id<=Display.DEFAULT_DISPLAY || Recovery.debugging(this)==0) return "DISPLAY_GONE";
            Display display = getSystemService(android.hardware.display.DisplayManager.class).getDisplay(id);
            if (display==null || !display.isValid() || !"M21 Chrome".equals(display.getName())) return "DISPLAY_GONE";
            Intent intent = new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://example.org/"))
                    .setPackage("com.android.chrome")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            try {
                if (!getSystemService(ActivityManager.class).isActivityStartAllowedOnDisplay(this,id,intent))
                    return "LAUNCH_DENIED";
                status.setText("전용 화면을 만들었어요. Chrome의 첫 화면을 기다리는 중이에요.");
                state = target.gate.check();
                if (state!=ScreenGate.State.ACTIVE) return state.name();
                startActivity(intent,ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle());
                return null;
            } catch (ActivityNotFoundException absent) { return "CHROME_MISSING"; }
            catch (SecurityException denied) { return "LAUNCH_DENIED"; }
            catch (RuntimeException failed) { return "LAUNCH"; }
        });
        ui.post(open);
        String error;
        try { error = open.get(4,java.util.concurrent.TimeUnit.SECONDS); }
        catch (Exception stopped) { open.cancel(false); throw new java.io.IOException("START_TIMEOUT"); }
        if (error!=null) throw new java.io.IOException(error);
    }

    private String message(String code) {
        ScreenGate.State blocked = ScreenGate.State.blocked(code);
        if (blocked!=null) return blocked.message;
        if (code.startsWith("LINK_")) return "무선 디버깅의 현재 연결 포트로 3단계 TLS 연결을 확인하세요.";
        if (code.startsWith("START_")) return "전용 화면을 여는 중에 연결이 중단됐어요. 위 오류 이름만 알려 주세요.";
        switch (code) {
            case "CHROME_CONFLICT": return "다른 화면에서 Chrome이 보입니다. 분할 화면을 끝내고 Chrome을 닫아 주세요.";
            case "FOREGROUND": case "APP_PAUSED": return "Android Agent가 앞에 보이지 않아 중지했어요.";
            case "CHROME_MISSING": return "설치된 Chrome을 찾을 수 없어요.";
            case "LAUNCH_DENIED": return "Android가 전용 화면에서 Chrome 실행을 허용하지 않았어요.";
            case "NO_WINDOW": return "전용 화면에서 Chrome 창을 확인하지 못했어요.";
            case "NO_FRAME": case "FRAME": return "Chrome 화면을 읽을 수 없었어요.";
            case "STALE_FRAME": return "화면이 바뀌었거나 시간이 지나 입력하지 않았어요.";
            default: return "안전을 위해 중지했어요. 결과를 확인하기 전에는 입력을 반복하지 마세요.";
        }
    }

    private void failed(String code) {
        if (ended || isFinishing() || isDestroyed()) return;
        Evidence.displayFailure(this,code);
        String detail = "작업 중단 · " + code + "\n" + message(code);
        if (target!=null && lab.active()==target) lab.stop(detail);
        endScreen(detail);
    }

    private void endScreen(String detail) {
        ended = true;
        ui.removeCallbacks(watch);
        pressed = shown = null;
        image.setImageDrawable(null);
        actions.setVisibility(View.GONE);
        handoff.setVisibility(View.GONE);
        exit.setText("설정으로 돌아가기");
        status.setText(detail);
    }

    private Button button(LinearLayout row,String label,View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(14);
        b.setFilterTouchesWhenObscured(true);
        b.setOnClickListener(action);
        row.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        return b;
    }

    private void act(String name,int x,int y,String text) {
        if (pending || shown==null) return;
        try {
            JSONObject params = new JSONObject();
            if (!"observe".equals(name)) params.put("frame",shown.number);
            if ("tap".equals(name)) params.put("x",x).put("y",y);
            if ("scroll".equals(name)) params.put("direction",text);
            if ("input".equals(name)) params.put("text",text);
            new Step(name,params);
            run("observe".equals(name) ? null : Evidence.Event.MANUAL_INPUT,()->target.send(name,params));
        } catch (Exception invalid) { status.setText("지원하지 않는 입력이에요. 영문과 숫자를 사용하세요."); }
    }

    private interface Action { void run() throws Exception; }
    private void run(Evidence.Event success,Action task) {
        pressed = null;
        pending = true;
        handoff.setEnabled(false);
        new Thread(() -> {
            try { task.run(); ui.post(()->showFrame(success)); }
            catch (Exception failure) {
                String reason = target.reason(failure);
                ui.post(()-> {
                    if (lab.active()==target) failed(reason);
                });
            }
        },"M21 manual").start();
    }

    private void showFrame(Evidence.Event success) {
        pending = false;
        if (ended || target==null || lab.active()!=target || target.current==null) return;
        ScreenGate.State state = target.gate.check();
        if (state!=ScreenGate.State.ACTIVE) { failed(state.name()); return; }
        shown = target.current;
        Evidence.received(this,success,shown.result);
        image.setImageBitmap(shown.preview);
        String hint = "정지 이미지예요. 눌러서 직접 조작하세요.";
        if (shown.result==Step.FrameResult.FRAME_CHANGED)
            hint = "화면이 바뀌어 입력하지 않았어요. 새 화면을 확인하세요.";
        else if (shown.result==Step.FrameResult.FRAME_EXPIRED)
            hint = "60초가 지나 입력하지 않았어요. 새 화면을 확인하세요.";
        status.setText("Chrome 가상 화면  ·  "+shown.number+"\n"+hint);
        handoff.setEnabled(true);
    }

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (ended) return;
            if (target==null || lab.active()!=target)
                endScreen(lab.last.isEmpty() ? "가상 화면이 종료됐어요." : lab.last);
            else ui.postDelayed(this,500);
        }
    };
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (inChat) {
            inChat = false;
            lab.manual();
            if (lab.active()==target && target!=null) run(null,()->target.send("observe",new JSONObject()));
        }
        watch.run();
    }
    @Override protected void onPause() {
        resumed = false;
        ui.removeCallbacks(watch);
        if (!inChat && target!=null && lab.active()==target) {
            if (isFinishing()) lab.stop("화면을 닫았어요.");
            else {
                ScreenGate.State state = target.gate.check();
                failed(state==ScreenGate.State.ACTIVE ? "APP_PAUSED" : state.name());
            }
        }
        super.onPause();
    }
}
