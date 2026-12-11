package dev.androidagent.probe;

import java.util.HashMap;
import java.util.Map;
import org.json.*;

/** Bounded display rows from the shared conversation, including turns started on the web. */
final class WidgetHistory {
    static final class Snapshot {
        final String title;
        final long seq,rev;
        final JSONArray rows;
        Snapshot(JSONObject head,JSONArray rows){
            title=SharedCatalog.chatTitle(head);
            seq=head.optLong("lastSeq");rev=head.optLong("lastRev");this.rows=rows;
        }
        boolean current(JSONObject head){
            return seq==head.optLong("lastSeq")&&rev==head.optLong("lastRev")
                &&title.equals(SharedCatalog.chatTitle(head));
        }
    }
    private volatile Map<String,Snapshot> entries=new HashMap<>();
    Snapshot get(String scope,String chat){return entries.get(scope+"/"+chat);}

    // Called on the single workspace mirror worker. Publish only complete snapshots.
    void refresh(AgentService service,JSONObject cfg,String scope,SharedCatalog catalog)throws Exception{
        Map<String,Snapshot> next=new HashMap<>();
        for(int id:ChatWidget.ids(service)){
            try{
                String owner=WidgetState.selected(service,id);
                if(owner.isEmpty())continue;
                String session=WidgetState.session(service,id,service.store.get(owner));
                String chat=service.sharedPhone.linkedChat(cfg,session), key=scope+"/"+chat;
                SharedCatalog.Space space=catalog.spaces.get(service.sharedPhone.sharedSpace(cfg,owner));
                if(space==null||chat.isEmpty()||next.containsKey(key))continue;
                for(JSONObject head:space.chats){
                    if(!chat.equals(head.getString("id")))continue;
                    Snapshot old=entries.get(key);
                    if(old!=null)next.put(key,old);
                    if(old==null||!old.current(head)){
                        JSONArray items=readItems(cfg,chat,service.sessions.items(session));
                        next.put(key,new Snapshot(head,WidgetMessages.project(items)));
                    }
                    break;
                }
            }catch(Exception unavailable){/* Keep the last matching snapshot when the read fails. */}
        }
        if(!next.equals(entries)){entries=next;service.changed();}
    }
    static JSONArray readItems(JSONObject cfg,String chat,JSONArray local)throws Exception{
        JSONObject page=SharedPhone.api(cfg,"read",new JSONObject().put("chat",chat).put("view","conversation"));
        SharedTranscript history=new SharedTranscript();history.update(page.getJSONArray("turns"));
        return history.items(local);
    }
}
