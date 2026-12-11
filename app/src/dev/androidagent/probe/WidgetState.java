package dev.androidagent.probe;
import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** Disposable per-widget rendering cache; never the source of conversation history. */
final class WidgetState {
    private static File file(Context c,int id){return new File(c.getFilesDir(),"widget-"+id+".json");}
    static synchronized String selected(Context c,int id){return c.getSharedPreferences("widgets",0).getString("workspace-"+id,"");}
    static synchronized String session(Context c,int id,JSONObject workspace){
        android.content.SharedPreferences prefs=c.getSharedPreferences("widgets",0);
        if(!workspace.optString("id").equals(selected(c,id)))return "";
        String key="session-"+id;
        String pinned=prefs.getString(key,null);
        String target=WidgetSelection.session(pinned,pinned==null?read(c,id):null,workspace);
        if(pinned==null&&!target.isEmpty())prefs.edit().putString(key,target).apply();
        return target;
    }
    static synchronized void select(Context c,int id,String owner,String target){c.getSharedPreferences("widgets",0).edit().putString("workspace-"+id,owner).putString("session-"+id,target).apply();new AtomicFile(file(c,id)).delete();}
    static synchronized void restore(Context c,int oldId,int newId){
        if(oldId==newId)return;
        android.content.SharedPreferences prefs=c.getSharedPreferences("widgets",0);
        String target=prefs.getString("session-"+oldId,read(c,oldId).optString("session"));
        android.content.SharedPreferences.Editor edit=prefs.edit().putString("workspace-"+newId,selected(c,oldId));
        if(target.isEmpty())edit.remove("session-"+newId);else edit.putString("session-"+newId,target);
        edit.apply();remove(c,oldId);
    }
    static synchronized void remove(Context c,int id){c.getSharedPreferences("widgets",0).edit().remove("workspace-"+id).remove("session-"+id).apply();new AtomicFile(file(c,id)).delete();}
    static synchronized JSONObject read(Context c,int id){try{byte[] data=new AtomicFile(file(c,id)).readFully();if(data.length>1500000)return new JSONObject();return new JSONObject(new String(data,StandardCharsets.UTF_8));}catch(Exception e){return new JSONObject();}}
    static synchronized void publish(AgentService service,boolean running){
        if(service.store==null)return;
        for(int id:ChatWidget.ids(service))try{
            String owner=selected(service,id);JSONObject old=read(service,id),out=new JSONObject();
            if(owner.isEmpty())continue;
            JSONObject w;
            try{w=service.store.get(owner);}catch(Exception missing){remove(service,id);ChatWidget.update(service,id,false);continue;}
            String session=session(service,id,w);JSONArray rows=new JSONArray();
            if(service.sharedPhone==null||!service.sharedPhone.knownSelection(owner,session)){
                if(old.length()>0){new AtomicFile(file(service,id)).delete();ChatWidget.update(service,id,false);}
                continue;
            }
            boolean loaded=!session.isEmpty()&&service.sessions.loaded(session);
            JSONObject cfg=service.sharedPhone.connected();
            WidgetHistory.Snapshot shared=service.sharedPhone.widgetHistory.get(service.sharedPhone.catalogKey(cfg),service.sharedPhone.linkedChat(cfg,session));
            if(shared!=null)rows=shared.rows;
            else if(loaded)rows=WidgetMessages.project(new SharedTranscript().items(service.sessions.items(session)));
            else if(session.equals(old.optString("session"))&&owner.equals(old.optString("workspace")))rows=old.optJSONArray("rows")==null?rows:old.getJSONArray("rows");
            String state=!running?"마지막 표시 · 서비스 꺼짐":!loaded&&shared==null?"마지막 표시 · 메시지 작성에서 연결":service.question(session)!=null?"확인이 필요합니다 · 앱에서 대화 확인":service.sessions.busy(session)?"작업 중":service.sessions.status(session).matches("failed|error|unknown|disconnected|interrupted")?"결과 확인 필요 · 앱에서 대화 확인":"대기 중";
            JSONArray requests=WidgetRequests.project(service.pending(owner,session));
            if(requests.length()>0)state="실행 요청 대기 중";
            String label=w.getString("name");
            if(shared!=null&&!shared.title.isEmpty())label+=" · "+shared.title.substring(0,Math.min(120,shared.title.length()));
            out.put("rendererVersion",7).put("workspace",owner).put("session",session).put("name",label).put("status",state).put("rows",rows).put("requests",requests);
            boolean jump=WidgetScroll.jump(old,out,loaded||shared!=null);out.put("scrollPending",WidgetScroll.pending(old,out,loaded||shared!=null));
            String signature=JsonDigest.hash(out);if(signature.equals(old.optString("signature")))continue;
            out.put("signature",signature).put("time",System.currentTimeMillis());AtomicFile disk=new AtomicFile(file(service,id));FileOutputStream stream=null;
            try{stream=disk.startWrite();stream.write(out.toString().getBytes(StandardCharsets.UTF_8));disk.finishWrite(stream);}catch(Exception e){if(stream!=null)disk.failWrite(stream);throw e;}
            ChatWidget.update(service,id,jump);
        }catch(Exception ignored){}
    }
}
