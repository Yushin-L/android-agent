package dev.androidagent.probe;

import android.app.*;
import android.content.*;
import android.os.*;
import android.widget.*;
import org.json.*;

/** Resolve identifiers against the widget cache and FreeHand source; never accept source text in an Intent. */
public final class WidgetDetailActivity extends Activity {
    private AgentService service;private boolean bound;private MarkdownView markdown;
    private final ServiceConnection binding=new ServiceConnection(){
        public void onServiceDisconnected(ComponentName n){service=null;}
        public void onServiceConnected(ComponentName n,IBinder b){service=((AgentService.LocalBinder)b).service();open();}
    };
    public void onCreate(Bundle state){super.onCreate(state);TextView wait=new TextView(this);wait.setText("원문을 불러오는 중…");wait.setTextSize(17);setContentView(wait);bound=bindService(new Intent(this,AgentService.class),binding,BIND_AUTO_CREATE);}
    private void open(){try{
        int widget=getIntent().getIntExtra("widgetId",-1),block=getIntent().getIntExtra("block",-1);String owner=getIntent().getStringExtra("workspace"),session=getIntent().getStringExtra("session"),message=getIntent().getStringExtra("message");
        JSONObject cache=WidgetState.read(this,widget);if(!ChatWidget.valid(this,widget)||owner==null||session==null||message==null||!owner.equals(WidgetState.selected(this,widget))||!owner.equals(cache.optString("workspace"))||!session.equals(WidgetState.session(this,widget,service.store.get(owner)))||!session.equals(cache.optString("session"))||!owner.equals(service.store.owner(session)))throw new Exception();
        JSONArray rows=cache.optJSONArray("rows");boolean found=false;if(rows!=null)for(int i=0;i<rows.length();i++){JSONObject row=rows.getJSONObject(i);if(message.equals(row.optString("message"))&&block==row.optInt("block",-2))found=true;}if(!found)throw new Exception();
        final JSONArray[] detail={null};
        service.submit(()->detail[0]=detailItems(session,message),error->{if(isFinishing()||isDestroyed())return;try{if(error!=null)throw error;JSONArray items=detail[0];String source=null;for(int i=0;i<items.length();i++){JSONObject item=items.getJSONObject(i);if(message.equals(item.optString("id"))&&item.optString("type").equals("agentMessage"))source=item.getString("text");}if(source==null||block<0)throw new Exception();
            LinearLayout content=new LinearLayout(this);content.setOrientation(1);int padding=(int)(16*getResources().getDisplayMetrics().density);content.setPadding(padding,padding,padding,padding);Button close=new Button(this);close.setText("원문 · 닫기");close.setOnClickListener(v->finish());content.addView(close);ScrollView scroll=new ScrollView(this);markdown=new MarkdownView(this,url->Toast.makeText(this,"대화에서 링크를 열어 주세요",Toast.LENGTH_SHORT).show(),()->false,()->{});scroll.addView(markdown);content.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(content);markdown.setMarkdown(source);
        }catch(Exception e){missing();}});
    }catch(Exception e){missing();}}
    private JSONArray detailItems(String session,String message)throws Exception{
        if(message.matches("[a-f0-9-]{36}-(agent|block-[0-9]+)")){
            JSONObject cfg=service.sharedPhone.connected();
            return WidgetHistory.readItems(cfg,service.sharedPhone.linkedChat(cfg,session),service.sessions.items(session));
        }
        service.loadSession(session);return service.sessions.items(session);
    }
    private void missing(){new AlertDialog.Builder(this).setMessage("원문을 확인할 수 없습니다. 해당 대화를 다시 열어 주세요.").setPositiveButton("닫기",(d,n)->finish()).setOnCancelListener(d->finish()).show();}
    protected void onDestroy(){if(markdown!=null)markdown.release();if(bound)unbindService(binding);super.onDestroy();}
}
