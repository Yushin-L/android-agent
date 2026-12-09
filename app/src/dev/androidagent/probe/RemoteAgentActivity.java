package dev.androidagent.probe;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.os.*;
import android.widget.*;

/** User-facing pairing and approval screen; AgentService owns the approved transport. */
public final class RemoteAgentActivity extends Activity {
    private AgentService service;
    private RemoteAgentHost host;
    private String workspace,session;
    private boolean bound,resumed;
    private FrameLayout content;
    private TextView scope;
    private final ServiceConnection binding=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder binder){
            service=((AgentService.LocalBinder)binder).service();
            if(service.remoteActive()&&!service.remoteMatches(workspace,session)){
                new AlertDialog.Builder(RemoteAgentActivity.this).setTitle("다른 대화를 연결할까요?")
                    .setMessage("기존 PC 연결을 종료하고 이 대화의 연결을 준비합니다.")
                    .setPositiveButton("새 대화 연결",(d,n)->{service.closeRemote();prepare();})
                    .setNegativeButton("취소",(d,n)->finish()).setOnCancelListener(d->finish()).show();
            }else prepare();
        }
        public void onServiceDisconnected(ComponentName name){service=null;host=null;scope.setText("서비스가 종료되었습니다. 설정에서 에이전트를 다시 시작해 주세요.");}
    };
    private void prepare(){
        if(service==null||isFinishing())return;
        try{host=service.remoteHost(workspace,session);host.attach(this,content);host.visible(this,resumed);scope.setText("웹 연결 · 이 폰의 쓰레드");}
        catch(Exception e){scope.setText("연결을 준비하지 못했습니다. 설정에서 에이전트 실행 상태를 확인해 주세요.");}
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);workspace=getIntent().getStringExtra("workspace");session=getIntent().getStringExtra("session");
        if(workspace==null||session==null||workspace.isEmpty()||session.isEmpty()){finish();return;}
        boolean dark=(getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(dark?0xff151c18:0xfff8faf9);
        root.setOnApplyWindowInsetsListener((v,insets)->{v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());return insets;});
        scope=new TextView(this);scope.setText("웹 연결 준비 중");scope.setTextSize(17);scope.setTextColor(dark?0xffe9f2ec:0xff18221d);scope.setPadding(24,12,24,12);root.addView(scope);
        Button back=new Button(this);back.setText("연결 유지 · 설정으로 돌아가기");back.setOnClickListener(v->finish());root.addView(back);
        Button stop=new Button(this);stop.setText("PC 연결 해제");stop.setOnClickListener(v->{if(service!=null)service.forgetRemote();host=null;finish();});root.addView(stop);
        content=new FrameLayout(this);root.addView(content,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        bound=bindService(new Intent(this,AgentService.class),binding,BIND_AUTO_CREATE);
    }
    @Override protected void onResume(){super.onResume();resumed=true;if(service!=null)prepare();}
    @Override protected void onPause(){resumed=false;if(host!=null)host.visible(this,false);super.onPause();}
    @Override protected void onStop(){if(host!=null)host.detach(this);host=null;super.onStop();}
    @Override protected void onDestroy(){if(host!=null)host.detach(this);if(bound)unbindService(binding);super.onDestroy();}
}
