package dev.androidagent.probe;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import dev.androidagent.lab.Lab;
import org.json.*;

/** Local single-turn UI. Does not require a shared server mapping and cannot resume old actions. */
public final class LabChat extends Activity implements ServiceConnection {
    private AgentService service;
    private TextView account,output;
    private Button login,send;
    private EditText prompt;
    private boolean connected, visible, task, submitted;
    private volatile boolean cancelled;
    private volatile String workspace="",session="";
    private final Runnable changed = this::render;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        task = getIntent().getBooleanExtra("task",false);
        if (task && state!=null) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setOnApplyWindowInsetsListener((view,bars)-> {
            android.graphics.Insets area = bars.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            view.setPadding(area.left+36,area.top+40,area.right+36,area.bottom+24);
            return bars;
        });
        label(root,task?"Chrome  /  FreeHand":"FreeHand 시험 계정",24);
        account = label(root,"연결 확인 중",17);
        if (!task) {
            label(root,"운영 앱과 별도로 로그인해 주세요. 로그인 후 여기로 돌아와 뒤로 가기를 누르세요.",17);
            login = button(root,"ChatGPT 로그인",v-> {
                login.setEnabled(false);
                service.submit(service::login,error-> {
                    if (!visible || isFinishing()) return;
                    login.setEnabled(true);
                    try {
                        if (error!=null || service.loginUrl.isEmpty()) throw new IllegalStateException();
                        startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(service.loginUrl)));
                    } catch (Exception failed) { output.setText("로그인 창을 열지 못했어요."); }
                });
            });
            login.setEnabled(false);
        } else {
            label(root,"요청을 보내면 Chrome 미리보기가 열려요. 승인한 한 장을 질문과 함께 모델에 보내요.",16);
            prompt = new EditText(this);
            prompt.setSaveEnabled(false);
            prompt.setMaxLines(4);
            prompt.setText("지금 Chrome에 보이는 페이지 제목과 내용을 알려 줘.");
            root.addView(prompt);
            send = button(root,"화면 확인 후 요청하기",v->submit());
            send.setEnabled(false);
        }
        ScrollView scroll = new ScrollView(this);
        output = new TextView(this);
        output.setTextSize(17);
        output.setLineSpacing(0,1.25f);
        scroll.addView(output);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        button(root,task?"중지하고 직접 조작":"돌아가기",v->finish());
        setContentView(root);
        Intent intent = new Intent(this,AgentService.class).setAction(AgentLifetime.START);
        startForegroundService(intent);
        connected = bindService(intent,this,BIND_AUTO_CREATE);
    }

    private TextView label(LinearLayout root,String text,int size) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(size);
        v.setPadding(0,12,0,20);
        root.addView(v);
        return v;
    }

    private Button button(LinearLayout root,String text,View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(listener);
        b.setFilterTouchesWhenObscured(true);
        root.addView(b);
        return b;
    }

    @Override public void onServiceConnected(ComponentName name,IBinder binder) {
        service = ((AgentService.LocalBinder)binder).service();
        service.observe(changed);
        service.submit(service::refreshAccount,error-> {
            if (error!=null) output.setText("계정 확인 실패 · 네트워크와 실행기 상태를 확인하세요.");
            render();
        });
        render();
    }
    @Override public void onServiceDisconnected(ComponentName name) { service=null; finish(); }

    private void submit() {
        String text = prompt.getText().toString().trim();
        if (text.isEmpty() || submitted || service==null) return;
        if (!visible || cancelled || !((Lab)getApplication()).canHandoff()) {
            output.setText("Chrome 가상 화면이 종료됐어요. 직접 조작으로 돌아가 새 화면을 열어 주세요.");
            return;
        }
        submitted = true;
        prompt.clearFocus();
        getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(prompt.getWindowToken(),0);
        send.setEnabled(false);
        prompt.setEnabled(false);
        output.setText("새 대화를 준비하고 있어요.");
        AgentService agent = service;
        agent.submit(()-> {
            workspace = agent.store.create("M21 Chrome");
            agent.setPolicy(workspace,"manual");
            session = agent.newLocalSession(workspace);
        },error-> {
            if (error!=null || !visible || cancelled) { output.setText("대화를 시작하지 못했어요."); return; }
            agent.visible(this,workspace,session,true);
            agent.submit(()-> {
                if (cancelled) return;
                agent.sendSharedMessage(workspace,session,"Chrome 가상 화면 요청\n"+text,new JSONArray(),new JSONArray(),"");
            },err-> { if (err!=null) output.setText("요청 결과를 확인할 수 없어요. 직접 화면을 확인하세요."); });
        });
    }

    private void render() {
        if (service==null || !visible) return;
        account.setText(service.account+(service.error.isEmpty()?"":" · "+service.error));
        if (!task) { login.setEnabled(!service.account.contains("연결됨")); return; }
        send.setEnabled(!submitted && service.account.contains("연결됨"));
        if (session.isEmpty()) return;
        try {
            String state = service.sessions.status(session);
            StringBuilder result = new StringBuilder();
            boolean approved = false;
            JSONArray items = service.sessions.items(session);
            for (int i=0; i<items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                if ("agentMessage".equals(item.optString("type"))) result.append("\n\n").append(item.optString("text"));
                if (!"dynamicToolCall".equals(item.optString("type"))) continue;
                JSONObject args = item.optJSONObject("arguments");
                if (args==null || !"device_execute".equals(item.optString("tool"))) continue;
                boolean observe = "observe".equals(args.optString("operation"));
                boolean ok = "completed".equals(item.optString("status")) && item.optBoolean("success");
                if (observe && ok) {
                    approved = true;
                    result.append("\n승인한 화면을 모델 입력에 첨부했어요.");
                } else if ("inProgress".equals(item.optString("status"))) {
                    result.append(observe ? "\n공유할 화면을 확인하고 있어요." : "\n입력 승인을 기다리고 있어요.");
                }
            }
            if ("failed".equals(state) || "interrupted".equals(state) || "disconnected".equals(state)) {
                result.append(approved ? "\n요청이 중단됐어요. 조작 결과를 직접 확인하세요."
                        : "\n화면 공유를 확인하지 못해 요청을 중단했어요. 시험 결과 요약을 확인하세요.");
            }
            output.setText(result.length()==0 ? "Chrome 가상 화면과 연결하고 있어요." : result.toString().trim());
        } catch (Exception ignored) { output.setText("응답을 읽지 못했어요."); }
    }

    @Override protected void onResume() { super.onResume(); visible=true; render(); }
    @Override protected void onPause() {
        visible=false;
        if (task) {
            cancelled=true;
            ((Lab)getApplication()).manual();
            if (service!=null) {
                service.visible(this,workspace,session,false);
                if (!session.isEmpty() && service.sessions.busy(session)) service.requestStop(session,ignored->{});
            }
            if (!isFinishing()) finish();
        }
        super.onPause();
    }
    @Override protected void onDestroy() {
        if (service!=null) {
            service.unobserve(changed);
            if (isFinishing()) service.stopBackground();
        }
        if (connected) unbindService(this);
        super.onDestroy();
    }
}
