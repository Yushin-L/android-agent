package dev.androidagent.lab;

import android.app.*;
import android.graphics.*;
import android.os.*;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import dev.androidagent.probe.DeviceCapabilities;
import dev.androidagent.probe.NativeContract;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

/** A visible owner and fresh approvals are mandatory. */
public final class Lab extends Application implements DeviceCapabilities.ForegroundBackend {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile Activity chat;
    private volatile String workspace, session, ownerTurn;
    private volatile Session active;
    private volatile int shared;
    private AlertDialog dialog;
    volatile boolean delegated;
    String last = "";

    @Override public void onCreate() {
        super.onCreate();
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            private int started;
            public void onActivityStarted(Activity a) { started++; }
            public void onActivityStopped(Activity a) {
                if (--started==0 && active!=null) stop("앱을 떠나서 중지했어요.");
            }
            public void onActivityCreated(Activity a,Bundle b) {}
            public void onActivityResumed(Activity a) {}
            public void onActivityPaused(Activity a) {}
            public void onActivityDestroyed(Activity a) {}
            public void onActivitySaveInstanceState(Activity a,Bundle b) {}
        });
    }

    Session active() { return active; }

    void begin(Session candidate) {
        stop("");
        active = candidate;
        Evidence.add(this,Evidence.Event.DISPLAY_START);
        ui.post(new Runnable() {
            @Override public void run() {
                if (active != candidate) return;
                if (stopIfBlocked(candidate)) return;
                if (Recovery.debugging(Lab.this)==0) {
                    Evidence.add(Lab.this,Evidence.Event.REVOKED);
                    stop("무선 디버깅이 꺼져서 중지했어요.");
                }
                else if (!candidate.alive()) stop("화면 연결이 종료됐어요. 자동 재실행하지 않아요.");
                else ui.postDelayed(this,500);
            }
        });
    }

    private boolean stopIfBlocked(Session candidate) {
        ScreenGate.State state = candidate.gate.check();
        if (state==ScreenGate.State.ACTIVE) return false;
        Evidence.displayFailure(this,state.name());
        stop("작업 중단 · " + state.name() + "\n" + state.message);
        return true;
    }

    void stop(String message) {
        Session was = active;
        active = null;
        if (was!=null) { was.close(); Evidence.add(this,Evidence.Event.STOP); }
        shared = 0;
        ownerTurn = null;
        delegated = false;
        last = message;
        if (dialog!=null) dialog.dismiss();
        dialog = null;
    }

    public void manual() {
        delegated = false;
        shared = 0;
        ownerTurn = null;
        if (dialog!=null) dialog.dismiss();
    }

    @Override public void visible(Object activity, String w, String s, boolean visible) {
        if (!(activity instanceof dev.androidagent.probe.LabChat)) return;
        if (visible) {
            if (ownerTurn!=null && (!w.equals(workspace) || !s.equals(session))) stop("대화가 바뀌어서 종료했어요.");
            chat = (Activity)activity;
            workspace = w;
            session = s;
        } else if (chat == activity) {
            chat = null;
            if (delegated) manual();
        }
    }

    @Override public String id() { return "android.computer"; }

    public boolean canHandoff() {
        Session target = active;
        return delegated && target!=null && target.gate.check()==ScreenGate.State.ACTIVE;
    }

    private boolean available(DeviceCapabilities.Call call) {
        return delegated && chat!=null && active!=null && !call.turn.isEmpty()
                && call.workspace.equals(workspace) && call.session.equals(session)
                && (ownerTurn==null || ownerTurn.equals(call.turn)) && !call.cancelled.getAsBoolean();
    }

    @Override public JSONObject describe(DeviceCapabilities.Call call) throws Exception {
        boolean ready = available(call);
        Evidence.add(this,ready ? Evidence.Event.MODEL_READY : Evidence.Event.MODEL_UNAVAILABLE);
        return new JSONObject().put("status",ready?"ready":"requires_visible_lab_session")
                .put("scope","Chrome only, 720x1280. Each image and action needs separate local approval. "
                        + "Observe after every input. Never request credentials, payments, authentication or final submission. "
                        + "Hand these to the user. Never replay an uncertain action.")
                .put("operations",new JSONArray()
                        .put(NativeContract.operation("observe","Ask to share a fresh frame with the model"))
                        .put(NativeContract.operation("tap","Tap once","frame:integer","x:integer","y:integer"))
                        .put(NativeContract.operation("enter","Press Enter once in the Chrome address bar","frame:integer"))
                        .put(NativeContract.operation("scroll","Scroll up or down","frame:integer","direction:string"))
                        .put(NativeContract.operation("input","Short non-sensitive ASCII only","frame:integer","text:string"))
                        .put(NativeContract.operation("stop","End this display")));
    }

    private void record(Session target,Evidence.Event success,Step.FrameResult result) {
        ui.post(() -> {
            if (active==target) Evidence.received(this,success,result);
        });
    }

    @Override public JSONObject execute(DeviceCapabilities.Call call,String name,JSONObject args) throws Exception {
        Step step = new Step(name,args);
        Session target = active;
        if (target==null || !available(call) || !busy.compareAndSet(false,true)) throw new IOException("NOT_VISIBLE_OR_BUSY");
        try {
            if (active!=target || !available(call)) throw new IOException("CANCELLED");
            if ("stop".equals(name)) {
                ui.post(() -> { if (active==target) stop("FreeHand가 종료했어요."); });
                return new JSONObject().put("status","stopping");
            }
            Session.Frame frame = target.current;
            if (step.frame==0) {
                Evidence.add(this,Evidence.Event.OBSERVE_REQUEST);
                frame = target.send(name,args);
            }
            else {
                Evidence.add(this,Evidence.Event.INPUT_REQUEST);
                if (frame==null || frame.number!=step.frame || shared!=step.frame) throw new IOException("STALE_FRAME");
            }
            shared = 0;
            target.gate.check().requireActive();
            confirm(target,call,step,frame);
            if (active!=target || !available(call)) throw new IOException("CANCELLED");
            if (step.frame==0) {
                String jpeg = Base64.encodeToString(frame.jpeg,Base64.NO_WRAP);
                target.gate.check().requireActive();
                call.attachApprovedJpeg(jpeg);
                record(target,Evidence.Event.MODEL_FRAME,frame.result);
                shared = frame.number;
                return new JSONObject().put("status","read").put("frame",shared);
            }
            Evidence.add(this,Evidence.Event.INPUT_APPROVED);
            Session.Frame after = target.send(name,args);
            record(target,Evidence.Event.MODEL_INPUT,after.result);
            if (after.result!=Step.FrameResult.OK) {
                // The old approval is spent. No attachment or new frame number until approved observe.
                return new JSONObject().put("status","input_not_sent").put("reason",after.result.name())
                        .put("verification","Do not replay. Request a new approved observe before deciding what to do.");
            }
            return new JSONObject().put("status","input_sent").put("verification","Call observe for the result. Do not retry.");
        } catch (Exception failure) {
            ui.post(() -> { if (active==target && delegated && !stopIfBlocked(target)) stop("작업이 거절되었거나 결과를 확인하지 못해 종료했어요."); });
            throw new IOException(step.frame==0 ? "SCREEN_NOT_SHARED" : "INPUT_NOT_CONFIRMED_DO_NOT_RETRY");
        } finally { busy.set(false); }
    }

    private void confirm(Session target,DeviceCapabilities.Call call,Step step,Session.Frame frame) throws Exception {
        CompletableFuture<Boolean> answer = new CompletableFuture<>();
        ui.post(() -> {
            Activity activity = chat;
            if (answer.isDone() || !available(call) || active!=target || activity==null
                    || target.gate.check()!=ScreenGate.State.ACTIVE || !activity.hasWindowFocus() || activity.isFinishing()) { answer.complete(false); return; }
            ownerTurn = call.turn;
            Bitmap preview = frame.preview;
            if ("tap".equals(step.op)) {
                preview = preview.copy(Bitmap.Config.ARGB_8888,true);
                Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
                marker.setStyle(Paint.Style.STROKE);
                marker.setColor(Color.RED);
                marker.setStrokeWidth(6);
                new Canvas(preview).drawCircle(step.x,step.y,24,marker);
            }
            LinearLayout pane = new LinearLayout(activity);
            pane.setOrientation(LinearLayout.VERTICAL);
            TextView warning = new TextView(activity);
            warning.setPadding(32,8,32,12);
            warning.setText(step.frame==0 ? "원격 모델과 대화 기록에 남을 수 있어요. 개인정보가 보이면 거절하세요."
                    : "enter".equals(step.op)
                    ? "주소창에 이동할 주소가 보일 때만 허용하세요. 양식 제출이나 메시지 전송은 거절하세요."
                    : "인증·결제·전송은 거절하고 직접 진행하세요. 다음 화면은 별도 승인 후 공유해요.");
            pane.addView(warning);
            ImageView image = new ImageView(activity);
            image.setImageBitmap(preview);
            pane.addView(image,-1,activity.getResources().getDisplayMetrics().heightPixels*42/100);
            AlertDialog ask = new AlertDialog.Builder(activity).setTitle(step.label()).setView(pane)
                    .setNegativeButton("거절하고 종료",null)
                    .setPositiveButton(step.frame==0?"한 장 보내기":"한 번 허용",(d,w)->answer.complete(true)).create();
            dialog = ask;
            ask.setOnDismissListener(d -> {
                if (answer.complete(false) && step.frame!=0 && active==target)
                    Evidence.add(this,Evidence.Event.INPUT_CANCELLED);
                if (dialog==ask) dialog=null;
            });
            ask.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            ask.show();
            Evidence.add(this,step.frame==0 ? Evidence.Event.SCREEN_PREVIEW : Evidence.Event.INPUT_PREVIEW);
            ask.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        });
        try {
            for (int i=0; i<180 && active==target && available(call); i++) {
                try { if (answer.get(250,TimeUnit.MILLISECONDS)) return; break; }
                catch (TimeoutException waiting) {}
            }
            throw new IOException("CANCELLED");
        } finally { answer.complete(false); }
    }
}
