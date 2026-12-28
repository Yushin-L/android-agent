package dev.androidagent.probe;

import android.app.*;
import android.content.*;
import android.net.Uri;
import java.io.*;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.*;
import org.json.*;

/** Pull only while the user-started service runs. No prompt is replayed after disconnect. */
final class SharedPhone {
    final AgentService service;
    final SharedFiles sharedFiles;
    final RemotePairStore config;
    final SharedPreferences journal;
    private final ScheduledExecutorService poller=Executors.newSingleThreadScheduledExecutor();
    SharedPhone(AgentService service){
        this.service=service;
        config=new RemotePairStore(service,"shared-device.bin");
        journal=service.getSharedPreferences("shared-turns",0);
        sharedFiles=new SharedFiles(this);
        mirrorWorker.scheduleWithFixedDelay(this::syncWorkspaces,2,12,TimeUnit.SECONDS);
        poller.scheduleWithFixedDelay(this::poll,1,3,TimeUnit.SECONDS);
    }
    private final ScheduledExecutorService mirrorWorker=Executors.newSingleThreadScheduledExecutor();
    final WidgetHistory widgetHistory=new WidgetHistory();
    private long nextMirror,nextWidget;
    private int idleRounds;
    void refreshWidgetHistory(){
        mirrorWorker.execute(()->{
            try{JSONObject cfg=connected();widgetHistory.refresh(service,cfg,catalogKey(cfg),visibleCatalog(cfg));}
            catch(Exception unavailable){/* The periodic refresh will retry. */}
        });
    }
    private void syncWorkspaces(){
        try{
            android.app.ActivityManager.RunningAppProcessInfo proc=new android.app.ActivityManager.RunningAppProcessInfo();
            android.app.ActivityManager.getMyMemoryState(proc);
            boolean foreground=proc.importance<=android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
            if(!service.backgroundRunning()&&!foreground)return;
            long now=android.os.SystemClock.elapsedRealtime();
            boolean mirror=foreground||now>=nextMirror;
            if(!mirror&&(now<nextWidget||ChatWidget.ids(service).length==0))return;
            JSONObject cfg=config.read();if(cfg==null||service.store==null)return;
            SharedCatalog catalog=visibleCatalog(cfg);
            widgetHistory.refresh(service,cfg,catalogKey(cfg),catalog);
            nextWidget=now+30000;
            if(!mirror)return;
            boolean changed=false;
            for(SharedCatalog.Space space:catalog.spaces.values()){
                String owner=findWorkspace(cfg,space.id);
                if(!owner.isEmpty())try{
                    synchronized(sharedFiles){
                        if(!workspaceBusy(owner))changed|=sharedFiles.sync(cfg,owner);
                    }
                }catch(Exception retry){/* Retry the workspace independently when reachable. */}
            }
            // Explicit edits and turn boundaries still synchronize immediately.
            idleRounds=changed||foreground?0:Math.min(3,idleRounds+1);
            nextMirror=now+Math.min(300000L,60000L<<idleRounds);
        }catch(Exception unavailable){/* The next pass resumes from the durable base. */}
    }
    private boolean workspaceBusy(String owner)throws Exception{
        JSONArray local=service.store.get(owner).getJSONArray("sessions");
        for(int i=0;i<local.length();i++)if(service.sessions.busy(local.getJSONObject(i).getString("id")))return true;
        return false;
    }
    boolean syncIdle(JSONObject cfg,String owner)throws Exception{
        synchronized(sharedFiles){
            if(workspaceBusy(owner))return false;
            sharedFiles.sync(cfg,owner);return true;
        }
    }
    boolean syncAfterEdit(String owner){
        try{JSONObject cfg=config.read();return cfg!=null&&syncIdle(cfg,owner);}
        catch(Exception unavailable){return false;}
    }
    private long nextCatalog;

    synchronized String sharedSpace(JSONObject cfg,String workspace){
        String prefix="space:"+cfg.optString("origin")+":";
        for(java.util.Map.Entry<String,?> entry:journal.getAll().entrySet()){
            if(entry.getKey().startsWith(prefix)&&workspace.equals(entry.getValue()))return entry.getKey().substring(prefix.length());
        }
        return workspace;
    }
    private String findWorkspace(JSONObject cfg,String space)throws Exception{
        String mapped=journal.getString("space:"+cfg.getString("origin")+":"+space,"");

        JSONArray existing=service.store.list();
        for(int i=0;i<existing.length();i++){
            String id=existing.getJSONObject(i).getString("id");
            if(id.equals(mapped)||id.equals(space))return id;
        }
        return "";
    }
    private synchronized String createMapping(JSONObject cfg,String space,String title)throws Exception{
        String existing=findWorkspace(cfg,space);
        if(!existing.isEmpty())return existing;
        String workspace=service.store.create(title);
        if(!journal.edit().putString("space:"+cfg.getString("origin")+":"+space,workspace).commit())throw new IOException("쓰레드 매핑 저장 실패");
        return workspace;
    }
    String workspaceForSettings(String origin,String space)throws Exception{
        JSONObject cfg=config.read();
        if(cfg==null||!origin.equals(cfg.getString("origin")))throw new IOException("공유 연결 필요");
        SharedCatalog.Space row=visibleCatalog(cfg).spaces.get(space);
        if(row==null)throw new IOException("공유 쓰레드 없음");
        return createMapping(cfg,space,row.record.getString("title"));
    }
    String linkedChat(String session){return linkedChat(config.read(),session);}
    String linkedChat(JSONObject cfg,String session){
        if(cfg==null)return "";
        String prefix=cfg.optString("origin")+"/",link=journal.getString("chat:"+session,"");
        return link.startsWith(prefix)?link.substring(prefix.length()):"";
    }
    private String sessionForChat(JSONObject cfg,String chat)throws Exception{
        String origin=cfg.getString("origin");
        for(java.util.Map.Entry<String,?> e:journal.getAll().entrySet()){
            if(e.getKey().startsWith("chat:")&&(origin+"/"+chat).equals(e.getValue())&&service.store.hasSession(e.getKey().substring(5)))return e.getKey().substring(5);
            if(e.getKey().startsWith("register:")){
                JSONObject row=new JSONObject((String)e.getValue());
                if(origin.equals(row.optString("origin"))&&chat.equals(row.optString("id"))&&service.store.hasSession(row.getString("session"))){register(cfg,row);return row.getString("session");}
            }
        }
        return "";
    }
    private final Object catalogLock=new Object();
    private String cachedScope="",catalogVersion="";
    private SharedCatalog cachedCatalog;
    SharedCatalog visibleCatalog(JSONObject cfg)throws Exception{
        synchronized(catalogLock){return fetchCatalog(cfg);}
    }
    private SharedCatalog fetchCatalog(JSONObject cfg)throws Exception{
        String key=catalogKey(cfg);
        String previous=key.equals(cachedScope)?catalogVersion:"";
        JSONObject result=api(cfg,"list",new JSONObject().put("catalogVersion",previous));
        if(result.optBoolean("unchanged")){
            if(cachedCatalog==null||previous.isEmpty()||!previous.equals(result.getString("catalogVersion")))
                throw new IOException("작업 공간 목록 버전 불일치");
            return cachedCatalog;
        }
        SharedCatalog catalog=new SharedCatalog(result);
        JSONObject members=new JSONObject();
        for(SharedCatalog.Space space:catalog.spaces.values()){
            for(JSONObject chat:space.chats)members.put(chat.getString("id"),space.id);
        }
        String value=members.toString();
        if(!value.equals(journal.getString(key,""))){
            journal.edit().putString(key,value).apply();
            service.changed();
        }
        cachedScope=key;catalogVersion=result.optString("catalogVersion","");cachedCatalog=catalog;
        return catalog;
    }
    String catalogKey(JSONObject cfg)throws Exception{
        return "catalog:"+UUID.nameUUIDFromBytes((cfg.getString("origin")+"/"+cfg.getString("token")).getBytes(StandardCharsets.UTF_8));
    }
    boolean knownSelection(String owner,String session){
        try{
            JSONObject cfg=connected();
            String chat=linkedChat(cfg,session);
            return !chat.isEmpty()&&sharedSpace(cfg,owner).equals(new JSONObject(journal.getString(catalogKey(cfg),"{}")).optString(chat));
        }catch(Exception unavailable){return false;}
    }
    JSONObject preferredChat(JSONObject cfg,SharedCatalog.Space space)throws Exception{
        String owner=findWorkspace(cfg,space.id);
        if(!owner.isEmpty()){
            String active=linkedChat(cfg,service.store.get(owner).optString("activeSession"));
            for(JSONObject chat:space.chats)if(active.equals(chat.getString("id")))return chat;
        }
        return space.chats.isEmpty()?null:space.chats.get(0);
    }
    void requireCurrentLink(JSONObject cfg)throws Exception{
        JSONObject current=config.read();
        if(current==null||!current.getString("token").equals(cfg.getString("token"))||!current.getString("origin").equals(cfg.getString("origin")))
            throw new IOException("SHARED_LINK_REQUIRED");
    }
    void deleteChat(JSONObject cfg,String chat)throws Exception{
        requireCurrentLink(cfg);
        synchronized(catalogLock){
            api(cfg,"delete",new JSONObject().put("chat",chat));
            String key=catalogKey(cfg);
            JSONObject members=new JSONObject(journal.getString(key,"{}"));
            members.remove(chat);
            journal.edit().putString(key,members.toString()).apply();
        }
        service.changed();
    }
    void removeSpace(JSONObject cfg,String id)throws Exception{
        requireCurrentLink(cfg);
        synchronized(catalogLock){
            api(cfg,"remove_space",new JSONObject().put("space",id));
            String key=catalogKey(cfg);
            JSONObject members=new JSONObject(journal.getString(key,"{}"));
            java.util.Iterator<String> chats=members.keys();
            while(chats.hasNext())if(id.equals(members.optString(chats.next())))chats.remove();
            journal.edit().putString(key,members.toString()).apply();
        }
        service.changed();
    }
    String selectChatById(JSONObject cfg,String id)throws Exception{
        for(SharedCatalog.Space space:visibleCatalog(cfg).spaces.values()){
            for(JSONObject chat:space.chats)if(id.equals(chat.getString("id")))return selectChat(cfg,space.record,chat);
        }
        throw new IOException("공유 대화 없음");
    }
    String selectChat(JSONObject cfg,JSONObject space,JSONObject chat)throws Exception{
        String owner=createMapping(cfg,space.getString("id"),space.getString("title"));
        String found=sessionForChat(cfg,chat.getString("id"));
        if(!found.isEmpty()){service.store.select(owner,found);return owner;}
        String previous=chat.optString("phoneSession","");
        boolean reuse=service.store.hasSession(previous);
        if(reuse&&!owner.equals(service.store.owner(previous)))throw new IOException("SESSION_ALREADY_OWNED");
        String session=reuse?previous:service.newLocalSession(owner);
        JSONObject row=new JSONObject().put("origin",cfg.getString("origin")).put("id",chat.getString("id")).put("space",space.getString("id"))
            .put("workspaceTitle",space.getString("title")).put("title",chat.getString("title")).put("session",session);
        if(!previous.isEmpty()&&!reuse)row.put("previousSession",previous);
        persist("register:"+session,row);
        register(cfg,row);
        service.store.select(owner,session);return owner;
    }
    String fetchFile(JSONObject cfg,String owner,JSONObject file)throws Exception{
        String space=sharedSpace(cfg,owner),id=file.getString("id"),path=file.getString("path");
        JSONArray versions=api(cfg,"file_versions",new JSONObject().put("space",space).put("id",id).put("path",path)).getJSONArray("versions");
        for(int i=0;i<versions.length();i++){
            JSONObject v=versions.getJSONObject(i);if(!id.equals(v.getString("id")))continue;
            String target=".shared-inputs/"+id+"/"+new File(path).getName();
            SharedFiles.inputs(cfg,owner,service.files,new JSONArray().put(v.put("space",space).put("path",target)));
            return target;
        }
        throw new IOException("파일 버전을 찾을 수 없습니다");
    }
    JSONObject connected()throws IOException{
        JSONObject cfg=config.read();
        if(cfg==null)throw new IOException("공유 서버 연결이 필요합니다");
        return cfg;
    }
    void createWorkspace(JSONObject cfg,String title,String space,String chat)throws Exception{
        api(cfg,"create_workspace",new JSONObject().put("id",space).put("title",title).put("chat",chat));
    }
    String createSession(String owner)throws Exception{
        JSONObject cfg=connected();
        String space=sharedSpace(cfg,owner);
        String key="new-chat:"+cfg.getString("origin")+":"+space;
        String chat=journal.getString(key,"");
        if(chat.isEmpty()){
            chat=UUID.randomUUID().toString();
            if(!journal.edit().putString(key,chat).commit())throw new IOException("새 대화 요청 저장 실패");
        }
        try{api(cfg,"chat",new JSONObject().put("space",space).put("id",chat).put("title","새 대화"));}
        catch(IOException error){
            if("공유 서버 응답 410".equals(error.getMessage()))journal.edit().remove(key).apply();
            throw error;
        }
        selectChatById(cfg,chat);
        journal.edit().remove(key).apply();
        return service.store.get(owner).getString("activeSession");
    }
    private void register(JSONObject cfg,JSONObject row)throws Exception{
        if(!cfg.getString("origin").equals(row.getString("origin")))throw new IOException("SHARED_LINK_REQUIRED");
        try{api(cfg,"register_phone_chat",new JSONObject(row.toString()));}
        catch(IOException conflict){
            if(!"공유 서버 응답 409".equals(conflict.getMessage())||row.has("previousSession"))throw conflict;
            // Interrupted opens from older clients can already have a local replacement waiting to bind.
            JSONArray chats=api(cfg,"list",new JSONObject()).getJSONArray("chats");
            String previous="";
            for(int i=0;i<chats.length();i++){
                JSONObject chat=chats.getJSONObject(i);
                if(row.getString("id").equals(chat.getString("id"))&&row.getString("space").equals(chat.getString("space")))
                    previous=chat.optString("phoneSession","");
            }
            if(previous.isEmpty()||service.store.hasSession(previous))throw conflict;
            api(cfg,"register_phone_chat",new JSONObject(row.toString()).put("previousSession",previous));
        }
        String session=row.getString("session");
        if(!journal.edit().putString("chat:"+session,cfg.getString("origin")+"/"+row.getString("id"))
            .remove("register:"+session).commit())throw new IOException("대화 매핑 저장 실패");
    }
    private void syncCatalog(JSONObject cfg)throws Exception{
        for(java.util.Map.Entry<String,?> entry:journal.getAll().entrySet()){
            if(!entry.getKey().startsWith("register:"))continue;
            JSONObject row=new JSONObject((String)entry.getValue());
            if(!service.store.hasSession(row.getString("session")))continue;
            if(row.optString("origin").equals(cfg.optString("origin"))){
                try{register(cfg,row);}catch(IOException unavailable){
                    if("공유 서버 응답 404".equals(unavailable.getMessage())||"공유 서버 응답 410".equals(unavailable.getMessage()))
                        journal.edit().remove(entry.getKey()).apply();
                }
            }
        }
    }
    boolean enqueueMapped(String session,String text,JSONArray attachments,String remoteId)throws Exception{
        String mapping=journal.getString("chat:"+session,"");
        if(mapping.isEmpty()){
            String pending=journal.getString("register:"+session,"");
            if(pending.isEmpty())return false;
            JSONObject cfg=config.read();
            if(cfg==null)throw new IOException("SHARED_LINK_REQUIRED");
            register(cfg,new JSONObject(pending));
            mapping=journal.getString("chat:"+session,"");
        }
        JSONObject cfg=config.read();
        if(cfg==null||!mapping.startsWith(cfg.getString("origin")+"/"))throw new IOException("SHARED_LINK_REQUIRED");
        if(attachments.length()!=0){
            if(remoteId!=null)throw new IOException("공유 첨부는 폰에서 직접 선택하세요");
            String workspace=service.store.owner(session);
            StringBuilder prompt=new StringBuilder(text);
            for(int i=0;i<attachments.length();i++){
                String path=attachments.getJSONObject(i).getString("path");
                JSONObject ref=sharedFiles.manual(workspace,path);
                prompt.append("\n[").append(path).append(" v").append(ref.getInt("version")).append("](shared-file:").append(ref.getString("id")).append(")");
            }
            text=prompt.toString();
        }
        String pendingKey="pending:"+session;
        String fingerprint=JsonDigest.hash(new JSONObject().put("text",text));
        String id;
        if(remoteId!=null)id=UUID.nameUUIDFromBytes(("remote:"+remoteId).getBytes(StandardCharsets.UTF_8)).toString();
        else{
            JSONObject previous=new JSONObject(journal.getString(pendingKey,"{}"));
            id=fingerprint.equals(previous.optString("digest"))?previous.getString("id"):UUID.randomUUID().toString();
            persist(pendingKey,new JSONObject().put("id",id).put("digest",fingerprint));
        }
        api(cfg,remoteId==null?"send":"relay",new JSONObject().put("chat",mapping.substring(mapping.lastIndexOf('/')+1))
            .put("id",id).put("host","phone").put("prompt",text));
        if(remoteId==null){
            if(attachments.length()>0)service.store.consumeAttachments(service.store.owner(session),session,attachments);
            journal.edit().remove(pendingKey).commit();
        }
        return true;
    }
    void close(){mirrorWorker.shutdownNow();poller.shutdownNow();}
    JSONObject credential(DeviceCapabilities.Call call,String action,JSONObject fields)throws Exception{
        JSONObject cfg=config.read();
        if(cfg==null)throw new IOException("SHARED_LINK_REQUIRED");
        boolean shell=action.equals("credential_phone_environment");
        if(call!=null&&(shell||action.equals("credential_list")||fields.optString("credential").equals("shared:google-calendar-personal"))){
            fields.put("space",sharedSpace(cfg,call.workspace));
            if(shell||action.equals("credential_request")){
                // The shared turn and runner are private service state, never model arguments.
                String mapping=journal.getString("chat:"+call.session,"");
                for(java.util.Map.Entry<String,?> entry:journal.getAll().entrySet()){
                    if(!entry.getKey().matches("[a-f0-9-]{36}"))continue;
                    JSONObject marker=new JSONObject((String)entry.getValue());
                    if(!call.session.equals(marker.optString("session"))||call.turn.isEmpty()||
                        !call.turn.equals(marker.optString("native"))||
                        !mapping.equals(cfg.getString("origin")+"/"+marker.optString("chat")))continue;
                    if(fields.has("turn"))throw new IOException("AMBIGUOUS_PHONE_TURN");
                    fields.put("turn",entry.getKey()).put("runner",marker.getString("runner"));
                }
                if(!fields.has("turn"))throw new IOException("ACTIVE_PHONE_TURN_REQUIRED");
            }
        }
        return api(cfg,action,fields);
    }
    static JSONObject api(JSONObject config,String action,JSONObject fields)throws Exception{
        HttpsURLConnection c=(HttpsURLConnection)new URL(config.getString("origin")+(action.startsWith("credential_")?"/shared/credentials":"/shared/api")).openConnection();
        try{
            c.setConnectTimeout(6000);c.setReadTimeout(action.equals("credential_request")?60000:15000);c.setInstanceFollowRedirects(false);
            c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");
            c.setRequestProperty("Authorization","Bearer "+config.getString("token"));
            if(action.equals("file_manifest")||action.equals("sync_bases")||action.equals("list"))
                c.setRequestProperty("Accept-Encoding","gzip");
            byte[] bytes=fields.put("action",action).put("harness","freehand").toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(bytes.length);
            try(OutputStream out=c.getOutputStream()){out.write(bytes);}
            if(c.getResponseCode()!=200)throw new IOException("공유 서버 응답 "+c.getResponseCode());
            try(InputStream in="gzip".equalsIgnoreCase(c.getContentEncoding())?
                    new java.util.zip.GZIPInputStream(c.getInputStream()):c.getInputStream();
                    ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];int n;
                while((n=in.read(buffer))!=-1){out.write(buffer,0,n);if(out.size()>16000000)throw new IOException("공유 기록 크기 초과");}
                return new JSONObject(out.toString("UTF-8"));
            }
        }finally{c.disconnect();}
    }
    private static JSONObject scope(JSONObject t)throws Exception{
        return new JSONObject().put("chat",t.getString("chat")).put("id",t.getString("id"));
    }
    private void persist(String id,JSONObject marker)throws Exception{
        if(!journal.edit().putString(id,marker.toString()).commit())throw new IOException("실행 기록 저장 실패");
    }
    private void poll(){
        try{
            if(!service.backgroundRunning())return;
            JSONObject cfg=config.read();if(cfg==null)return;
            long now=android.os.SystemClock.elapsedRealtime();
            if(now>=nextCatalog){
                nextCatalog=now+30000;
                sharedFiles.flush(cfg);
                try{syncCatalog(cfg);}catch(Exception ignored){/* Inbox remains available while metadata is retried. */}
            }
            JSONObject inbox=api(cfg,"inbox",new JSONObject().put("intents",true).put("schedules",true));
            JSONArray turns=inbox.getJSONArray("turns");
            try{scheduleNotices(cfg,inbox);}catch(Exception ignored){/* Unacknowledged results remain in the inbox. */}
            java.util.HashSet<String> waiting=new java.util.HashSet<>();
            for(int i=0;i<turns.length();i++){
                JSONObject row=turns.getJSONObject(i);
                if(row.optString("intentState").equals("requested")||row.optString("intentState").equals("notified")||row.optString("state").equals("phone_request")||row.optString("state").equals("notified"))waiting.add("shared:"+row.getString("id"));
            }
            NotificationManager manager=service.getSystemService(NotificationManager.class);
            for(android.service.notification.StatusBarNotification item:manager.getActiveNotifications()){
                String tag=item.getTag();
                if(tag!=null&&tag.startsWith("shared:")&&!waiting.contains(tag))manager.cancel(tag,item.getId());
            }
            for(int i=0;i<turns.length();i++){
                JSONObject t=turns.getJSONObject(i);
                try{handle(cfg,t);}catch(Exception ignored){/* Reconcile from the durable marker on the next poll. */}
            }
        }catch(Exception ignored){/* No independent retry of a FreeHand invocation. */}
    }
    private void scheduleNotices(JSONObject cfg,JSONObject inbox)throws Exception{
        JSONArray notices=inbox.optJSONArray("notices"),unread=inbox.optJSONArray("activeNotices");
        if(notices==null||unread==null)return;
        NotificationManager manager=service.getSystemService(NotificationManager.class);
        java.util.Set<String> active=new java.util.HashSet<>();
        for(int i=0;i<unread.length();i++)active.add("schedule:"+unread.getString(i));
        for(android.service.notification.StatusBarNotification item:manager.getActiveNotifications()){
            String tag=item.getTag();
            if(tag!=null&&tag.startsWith("schedule:")&&!active.contains(tag))manager.cancel(tag,item.getId());
        }
        NotificationChannel channel=manager.getNotificationChannel("agent-results");
        if(!manager.areNotificationsEnabled()||channel==null||channel.getImportance()==NotificationManager.IMPORTANCE_NONE)return;
        JSONArray delivered=new JSONArray();
        for(int i=0;i<notices.length();i++){
            JSONObject notice=notices.getJSONObject(i);
            String turn=notice.getString("turn");
            Uri target=new Uri.Builder().scheme("android-agent").authority("scheduled")
                .appendQueryParameter("scheduleId",notice.getString("schedule")).appendQueryParameter("scheduleRun",turn).build();
            Intent intent=new Intent(service,SharedChatActivity.class).setData(target).putExtra("origin",cfg.getString("origin"));
            PendingIntent open=PendingIntent.getActivity(service,0,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            String state=notice.getString("state");
            String message=state.equals("completed")?"실행 완료 · 결과 보기":state.equals("cancelled")?"실행 취소됨":
                state.equals("failed")?"실행 실패 · 상세 보기":"실행 결과 확인 필요";
            manager.notify("schedule:"+turn,6,new Notification.Builder(service,"agent-results")
                .setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle(notice.getString("name"))
                .setContentText(message).setContentIntent(open).setOnlyAlertOnce(true).setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE).build());
            delivered.put(turn);
        }
        if(delivered.length()>0)api(cfg,"schedule_delivered",new JSONObject().put("turns",delivered));
    }
    private void handle(JSONObject cfg,JSONObject t)throws Exception{
        String id=t.getString("id"),state=t.getString("state");
        String intentState=t.optString("intentState");
        if(intentState.equals("notified"))return;
        if(state.equals("phone_request")||intentState.equals("requested")){
            NotificationManager manager=service.getSystemService(NotificationManager.class);
            NotificationChannel channel=manager.getNotificationChannel("agent-results");
            if(manager.areNotificationsEnabled()&&channel!=null&&channel.getImportance()!=NotificationManager.IMPORTANCE_NONE){
                Uri notification=new Uri.Builder().scheme("android-agent").authority("shared").appendPath(t.getString("chat")).appendQueryParameter("request",id).build();
                Intent intent=intentState.equals("requested")
                    ?new Intent(service,SharedChatActivity.class).putExtra("intentReview",t.getString("intentRequest"))
                    :new Intent(service,SharedChatActivity.class);
                intent.setData(notification).putExtra("origin",cfg.getString("origin"));
                PendingIntent open=PendingIntent.getActivity(service,0,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
                manager.notify("shared:"+id,5,new Notification.Builder(service,"agent-results").setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle(intentState.equals("requested")?"Android 앱 실행 요청":"휴대폰 작업 요청").setContentText("공유 대화에서 요청을 확인해 주세요").setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentIntent(open).setOnlyAlertOnce(true).setAutoCancel(true).build());
                if(intentState.equals("requested"))api(cfg,"intent_notice",scope(t).put("request",t.getString("intentRequest")));
                else api(cfg,"notified",scope(t));
            }
            return;
        }
        if(state.equals("notified"))return;
        JSONObject marker=new JSONObject(journal.getString(id,"{}"));
        if(state.equals("queued")){
            String owner="";
            for(SharedCatalog.Space space:visibleCatalog(cfg).spaces.values())
                for(JSONObject chat:space.chats)if(chat.getString("id").equals(t.getString("chat")))owner=createMapping(cfg,space.id,space.record.getString("title"));
            if(owner.isEmpty())return;
            // A sibling turn may use this worktree. Defer only the full mirror.
            if(!t.optBoolean("deferWorkspaceSync"))syncIdle(cfg,owner);
            marker=scope(t).put("runner",UUID.randomUUID().toString());
            persist(id,marker);
            JSONObject claim=api(cfg,"claim",new JSONObject(marker.toString()));
            final JSONObject current=marker;
            CompletableFuture<Void> done=new CompletableFuture<>();
            service.submit(()->start(cfg,t,current,claim),error->{if(error==null)done.complete(null);else done.completeExceptionally(error);});
            done.get();return;
        }
        if(!marker.has("runner"))return;
        if(marker.has("followupReceipt")){
            api(cfg,"finish_followup",marker.getJSONObject("followupReceipt"));
            marker.remove("followupReceipt");persist(id,marker);
        }
        String session=marker.optString("session"),nativeId=marker.optString("native");
        String phase="unknown",answer=t.optString("answer");
        JSONArray facts=t.optJSONArray("facts"),activity=null;
        if(nativeId.isEmpty()&&!session.isEmpty()){
            JSONObject found=service.sharedTurn(session,"",id);
            if(found!=null){
                nativeId=found.getString("id");marker.put("native",nativeId);persist(id,marker);
            }
        }
        if(!nativeId.isEmpty()){
            SessionController sessions=service.sessions;
            if(nativeId.equals(sessions.turnId(session))&&sessions.busy(session)){
                if(t.optBoolean("stop")&&!marker.optBoolean("stopSent")){
                    marker.put("stopSent",true);persist(id,marker);
                    final String expected=nativeId;
                    service.submit(()->{if(service.sessions.busy(session)&&expected.equals(service.sessions.turnId(session)))service.stopSession(session);},error->{});
                }
                phase=service.attention().containsKey(session)?"approval":"running";
                if(phase.equals("running")&&!t.optBoolean("stop")&&t.optBoolean("hasFollowup")){
                    steerFollowup(cfg,t,marker,session,nativeId);
                }
                JSONArray observed=sessions.items(session);
                answer=answerAfter(observed,marker.getJSONArray("baseline"));
                facts=factsAfter(observed,marker.getJSONArray("baseline"));
                activity=SharedTranscript.steps(observed,marker.getJSONArray("baseline"));
            }else{
                JSONObject record=service.sharedTurn(session,nativeId,id);
                if(record!=null){
                    String nativeState=record.optString("status");
                    if(nativeState.equals("completed")||nativeState.equals("failed"))phase=nativeState;
                    if(nativeState.equals("interrupted"))phase="cancelled";
                    answer=answerAfter(record.getJSONArray("items"),new JSONArray());
                    facts=factsAfter(record.getJSONArray("items"),new JSONArray());
                    activity=SharedTranscript.steps(record.getJSONArray("items"),new JSONArray());
                    if(phase.equals("completed")||phase.equals("failed")||phase.equals("cancelled")){
                        if(t.getString("prompt").trim().equals("/compact")){
                            answer=phase.equals("completed")?"대화 문맥을 압축했습니다.":"문맥 압축을 완료하지 못했습니다.";
                        }else answer+=sharedFiles.stage(cfg,service.store.owner(session),marker,record.getJSONArray("items"),sessions.items(session));
                        if(!t.optBoolean("deferWorkspaceSync"))syncIdle(cfg,service.store.owner(session));
                    }
                }
            }
        }
        JSONArray tools=service.sharedTools(session,nativeId);
        boolean toolsChanged=tools!=null&&!tools.toString().equals(String.valueOf(t.optJSONArray("tools")));
        String activityHash=activity==null?"":JsonDigest.hash(new JSONObject().put("steps",activity));
        boolean activityChanged=activity!=null&&!activityHash.equals(marker.optString("activityHash"));
        boolean compacting=phase.equals("running")&&service.sessions.compacting(session,nativeId);
        if(compacting==t.optBoolean("compacting")&&!activityChanged&&!toolsChanged&&phase.equals(state)&&answer.equals(t.optString("answer"))&&String.valueOf(facts).equals(String.valueOf(t.optJSONArray("facts")))&&t.optLong("runnerAge",System.currentTimeMillis()/1000-t.optLong("stamp"))<20)return;
        api(cfg,"update",scope(t).put("runner",marker.getString("runner")).put("native",nativeId).put("state",phase).put("answer",answer).put("facts",facts).put("tools",tools).put("activity",activityChanged?activity:null).put("compacting",compacting));
        if(activityChanged){marker.put("activityHash",activityHash);persist(id,marker);}
        if(phase.equals("completed")||phase.equals("failed")||phase.equals("cancelled")){journal.edit().remove(id).apply();sharedFiles.flush(cfg);}
    }
    private static String answerAfter(JSONArray items,JSONArray baseline)throws Exception{
        java.util.HashSet<String> previous=new java.util.HashSet<>();
        for(int i=0;i<baseline.length();i++)previous.add(baseline.getString(i));
        StringBuilder answer=new StringBuilder();
        for(int i=0;i<items.length();i++){
            JSONObject item=items.getJSONObject(i);
            if(item.optString("type").equals("agentMessage")&&!previous.contains(item.optString("id"))){
                if(answer.length()>0)answer.append("\n\n");
                answer.append(item.optString("text"));
            }
        }
        return answer.toString();
    }
    static JSONArray factsAfter(JSONArray items,JSONArray baseline)throws Exception{
        java.util.HashSet<String> seen=new java.util.HashSet<>();
        for(int i=0;i<baseline.length();i++)seen.add(baseline.getString(i));
        JSONArray facts=new JSONArray();
        for(int i=0;i<items.length()&&facts.length()<128;i++){
            JSONObject item=items.getJSONObject(i);if(seen.contains(item.optString("id")))continue;
            if(item.optString("type").equals("commandExecution")&&item.opt("exitCode") instanceof Number)
                facts.put(new JSONObject().put("exitCode",item.getInt("exitCode")));
            if(item.optString("type").equals("dynamicToolCall")&&item.optString("tool").equals("android_battery_status")&&item.optBoolean("success")){
                JSONArray parts=item.optJSONArray("contentItems");
                if(parts!=null&&parts.length()>0)try{
                    JSONObject value=new JSONObject(parts.getJSONObject(0).optString("text"));
                    int percent=value.getInt("batteryPercent");
                    if(percent>=0&&percent<=100)facts.put(new JSONObject().put("batteryPercent",percent).put("charging",value.getBoolean("charging")));
                }catch(JSONException ignored){}
            }
            JSONObject file=item.optJSONObject("workspaceFile");
            if(file!=null&&!file.optString("path").isEmpty()){
                String name=new File(file.getString("path")).getName();
                if(!name.isEmpty()&&name.length()<=255)facts.put(new JSONObject().put("file",name));
            }
        }
        return facts;
    }
    private void steerFollowup(JSONObject cfg,JSONObject turn,JSONObject marker,String session,String nativeId)throws Exception{
        JSONObject scope=scope(turn).put("runner",marker.getString("runner"));
        JSONObject message=api(cfg,"take_followup",scope);
        if(!message.has("id"))return;
        String messageId=message.getString("id"),delivery="next";
        try{
            JSONArray refs=message.getJSONArray("files");
            String attached=SharedFiles.inputs(cfg,service.store.owner(session),service.files,refs);
            String prompt=message.getString("prompt")+attached;
            delivery="uncertain";
            CompletableFuture<Boolean> result=new CompletableFuture<>();
            service.submit(()->result.complete(service.sessions.steer(session,nativeId,messageId,prompt,refs)),
                    error->{if(error!=null)result.completeExceptionally(error);});
            try{
                delivery=result.get()?"delivered":"next";
            }catch(ExecutionException failure){
                Throwable cause=failure;
                while(cause.getCause()!=null)cause=cause.getCause();
                if(cause instanceof IOException&&String.valueOf(cause.getMessage()).startsWith("RPC_ERROR_"))delivery="next";
                else throw failure;
            }
        }finally{
            JSONObject receipt=scope.put("message",messageId).put("delivery",delivery);
            marker.put("followupReceipt",receipt);persist(turn.getString("id"),marker);
            api(cfg,"finish_followup",receipt);
            marker.remove("followupReceipt");persist(turn.getString("id"),marker);
        }
    }
    private void start(JSONObject cfg,JSONObject t,JSONObject marker,JSONObject claim)throws Exception{
        String session=claim.optString("session");
        if(session.isEmpty())session=sessionForChat(cfg,t.getString("chat"));
        String workspace;
        if(session.isEmpty()){
            JSONObject list=api(cfg,"list",new JSONObject());
            String space="",title="";
            JSONArray chats=list.getJSONArray("chats"),spaces=list.getJSONArray("spaces");
            for(int i=0;i<chats.length();i++)if(chats.getJSONObject(i).getString("id").equals(t.getString("chat")))space=chats.getJSONObject(i).getString("space");
            for(int i=0;i<spaces.length();i++)if(spaces.getJSONObject(i).getString("id").equals(space))title=spaces.getJSONObject(i).getString("title");
            if(title.isEmpty())throw new IOException("공유 쓰레드 없음");
            workspace=findWorkspace(cfg,space);
            if(workspace.isEmpty())workspace=createMapping(cfg,space,title);
            session=service.newLocalSession(workspace);
        }else workspace=service.store.owner(session);
        service.loadSession(session);
        JSONArray items=service.sessions.items(session),baseline=new JSONArray();
        for(int i=0;i<items.length();i++)baseline.put(items.getJSONObject(i).getString("id"));
        marker.put("session",session).put("baseline",baseline).put("startedAt",System.currentTimeMillis());
        persist(t.getString("id"),marker);
        JSONArray history=new JSONArray(),source=claim.getJSONArray("history");
        for(int i=0;i<source.length();i++){
            JSONObject row=source.getJSONObject(i),record=new JSONObject();
            for(String k:new String[]{"host","prompt","answer","state","facts"})record.put(k,row.get(k));
            history.put(record);
        }
        api(cfg,"bind",scope(t).put("runner",marker.getString("runner")).put("session",session));
        if(!journal.edit().putString("chat:"+session,cfg.getString("origin")+"/"+t.getString("chat")).commit())throw new IOException("대화 매핑 저장 실패");
        if(t.getString("prompt").trim().equals("/compact")){
            if(items.length()==0){
                api(cfg,"update",scope(t).put("runner",marker.getString("runner")).put("state","completed").put("answer","이 기기에서 압축할 대화 문맥이 없습니다."));
                journal.edit().remove(t.getString("id")).apply();return;
            }
            service.sendSharedMessage(workspace,session,"/compact",new JSONArray(),new JSONArray(),t.getString("id"));
            marker.put("native",service.sessions.turnId(session));persist(t.getString("id"),marker);return;
        }
        JSONArray refs=claim.getJSONArray("files");
        String attached=SharedFiles.inputs(cfg,workspace,service.files,refs);
        JSONArray prior=claim.optJSONArray("previousImages");
        if(prior!=null&&prior.length()>0){
            try{
                SharedFiles.inputs(cfg,workspace,service.files,prior);
                JSONArray paths=new JSONArray();
                for(int i=0;i<prior.length();i++)paths.put(prior.getJSONObject(i).getString("path"));
                attached+="\nEarlier image paths (use fh-image only if relevant): "+paths;
            }catch(IOException unavailable){/* Old revisions must not block a new request. */}
        }
        String instruction="\nUse credentials/list for shared credentials, including google-calendar-personal via network.http/request. Never request tokens in chat or use credentials/store. Direct registration to /credential. If Calendar requires authorization ask the user to connect in Settings and retry. When editing a shared file use its workspace-relative workingPath. .shared-inputs contains historical attachment copies. Keep AGENTS.md and skills/ in the workspace root. Create files and directories directly at the requested workspace-relative path, defaulting to the workspace root. Never create per-turn folders or symlink aliases. Link each delivered file as [filename](relative/path).";
        synchronized(sharedFiles){service.sendSharedMessage(workspace,session,t.getString("prompt")+attached+instruction+claim.optString("scheduleGuide"),refs,history,t.getString("id"));}
        marker.put("native",service.sessions.turnId(session));
        persist(t.getString("id"),marker);
    }
}
