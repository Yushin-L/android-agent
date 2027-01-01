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
    private boolean pending, inChat;
    private Session.Frame shown;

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
            if (event.getAction()==MotionEvent.ACTION_UP && shown!=null && !pending) {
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
        LinearLayout row = new LinearLayout(this);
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
                    .setMessage("대화에서 ‘android.computer로 Chrome 화면을 확인해 줘’라고 요청하세요. 화면 전송과 각 입력은 직접 승인해야 해요. 인증·결제·전송은 거절하세요.")
                    .setPositiveButton("대화 열기",(d,w)-> {
                        inChat = lab.delegated = true;
                        startActivity(new Intent(this,LabChat.class).putExtra("task",true));
                    }).setNegativeButton("취소",null).show();
        });
        handoff.setEnabled(false);
        button(bottom,"화면 종료",v->{ lab.stop("가상 화면을 종료했어요."); finish(); });
        setContentView(root);
        try {
            target = new Session();
            lab.begin(target);
            run(() -> {
                target.start(getApplicationContext(),port);
                Evidence.add(this,Evidence.Event.CHROME_FRAME);
            });
        } catch (Exception failure) { lab.stop("전용 채널을 만들지 못했어요."); finish(); }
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
            run(() -> {
                target.send(name,params);
                if (!"observe".equals(name)) Evidence.add(this,Evidence.Event.MANUAL_INPUT);
            });
        } catch (Exception invalid) { status.setText("지원하지 않는 입력이에요. 영문과 숫자로 시험하세요."); }
    }

    private interface Action { void run() throws Exception; }
    private void run(Action task) {
        pending = true;
        handoff.setEnabled(false);
        new Thread(() -> {
            try { task.run(); ui.post(this::showFrame); }
            catch (Exception failure) {
                String code = String.valueOf(failure.getMessage());
                String reason = code.matches("OWNER|DISPLAY|LAUNCH|CHROME_CONFLICT|STALE_FRAME|FRAME|INPUT_UNCONFIRMED")
                        ? code : "CHANNEL";
                Evidence.add(this,Evidence.Event.valueOf(reason));
                ui.post(()-> {
                    if (lab.active()==target) lab.stop("시험 중단 · "+reason+" · 실제 결과 확인 전에는 반복하지 마세요.");
                    finish();
                });
            }
        },"M21 manual").start();
    }

    private void showFrame() {
        pending = false;
        if (target==null || lab.active()!=target || target.current==null) { finish(); return; }
        Evidence.frame(this);
        shown = target.current;
        image.setImageBitmap(shown.preview);
        status.setText("Chrome  ·  화면 "+shown.number+"  ·  눌러서 직접 조작\n정지 이미지예요. 바뀌면 새로고침하세요.");
        handoff.setEnabled(true);
    }

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            if (target==null || lab.active()!=target) finish();
            else ui.postDelayed(this,500);
        }
    };
    @Override protected void onResume() {
        super.onResume();
        if (inChat) {
            inChat = false;
            lab.manual();
            if (lab.active()==target && target!=null) run(()->target.send("observe",new JSONObject()));
        }
        watch.run();
    }
    @Override protected void onPause() {
        ui.removeCallbacks(watch);
        if (!inChat && target!=null && lab.active()==target) lab.stop("화면을 떠나서 중지했어요.");
        super.onPause();
    }
}
