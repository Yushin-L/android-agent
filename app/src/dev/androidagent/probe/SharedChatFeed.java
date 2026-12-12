package dev.androidagent.probe;

import android.os.Handler;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.*;

/** Read only the foreground conversation; network waits never occupy the FreeHand worker. */
final class SharedChatFeed {
    private final Handler ui;
    private final Runnable changed,missing;
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private final Runnable poll=this::read;
    private int generation;
    private String session="",identity="";
    private SharedPhone phone;
    SharedTranscript transcript=new SharedTranscript();
    boolean offline;
    private boolean watching;

    SharedChatFeed(Handler ui,Runnable changed,Runnable missing){this.ui=ui;this.changed=changed;this.missing=missing;}
    void watch(SharedPhone owner,String selected){
        if(owner==null||selected.isEmpty()){pause();return;}
        if(owner!=phone||!selected.equals(session)){
            pause();phone=owner;session=selected;identity="";
            transcript=new SharedTranscript();offline=false;
        }
        if(!watching){watching=true;ui.post(poll);}
    }
    private void pause(){
        if(watching){watching=false;generation++;ui.removeCallbacks(poll);}
    }
    private void read(){
        final int ticket=generation;final String target=session,prior=identity;
        final SharedPhone source=phone;final long boundary=transcript.boundary;
        final int revision=transcript.latest==null?-1:transcript.latest.optInt("rev");
        reader.execute(()->{
            String link="";JSONArray result=null;boolean failed=false;
            try{
                JSONObject cfg=source.config.read();
                String chat=source.linkedChat(cfg,target);
                if(!chat.isEmpty()){
                    link=cfg.getString("origin")+"/"+chat;
                    result=SharedPhone.api(cfg,"read",new JSONObject().put("chat",chat).put("view","conversation").put("afterRev",revision).put("after",link.equals(prior)?boundary:0)).getJSONArray("turns");
                }
            }catch(Exception error){
                if("공유 서버 응답 404".equals(error.getMessage())||"공유 서버 응답 410".equals(error.getMessage())){
                    ui.post(()->{if(generation==ticket)missing.run();});return;
                }
                failed=true;
            }
            final String received=link;final JSONArray page=result;final boolean unavailable=failed;
            ui.post(()->{
                if(generation!=ticket)return;
                boolean redraw=offline!=unavailable||!identity.equals(received);
                if(!identity.equals(received)){identity=received;transcript=new SharedTranscript();}
                offline=unavailable;
                try{if(page!=null)redraw|=transcript.update(page);}catch(JSONException invalid){offline=true;redraw=true;}
                if(redraw)changed.run();
                if(generation==ticket)ui.postDelayed(poll,unavailable?5000:2000);
            });
        });
    }
    void close(){pause();reader.shutdownNow();}
}
