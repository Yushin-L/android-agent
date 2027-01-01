package dev.androidagent.probe;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.*;
import android.webkit.*;
import android.widget.*;
import android.view.ViewGroup;
import java.io.*;
import java.util.*;
import org.json.*;

/** Service-owned transport. Activity attachment never owns an approved connection. All methods run on the main thread. */
final class RemoteAgentHost {
    private static final String ORIGIN="https://appassets.androidplatform.net";
    private final Handler ui=new Handler(Looper.getMainLooper());
    private WebView web;
    private WebMessagePort port;
    private final AgentService service;
    private Activity screen;
    private JSONObject remembered;
    private long retryUntil,lastDiagnostic;
    private boolean foreground;
    private RemoteSession grant;
    private String workspace,session,connection="",lastSnapshot="";
    private long epoch,sequence;
    private boolean closed,inFlight,updatePending;
    private AlertDialog approval;

    private final Runnable changed=()->scheduleSnapshot();
    RemoteAgentHost(AgentService service,String workspace,String session)throws Exception{
        this.service=service;this.workspace=workspace;this.session=session;remembered=service.remotePairs.read();
        if(service.store.chromeOnly(workspace)||!workspace.equals(service.store.owner(session)))throw new IOException("SESSION_NOT_IN_WORKSPACE");
        boolean dark=(service.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        web=new WebView(service);WebSettings settings=web.getSettings();settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(false);settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);settings.setJavaScriptCanOpenWindowsAutomatically(false);settings.setSupportMultipleWindows(false);settings.setTextZoom(Math.round(service.getResources().getConfiguration().fontScale*100));settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){service.remoteDiagnostics.record(detail.didCrash()?"renderer_crashed":"renderer_killed");service.closeRemote();return true;}
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){return true;}
            @Override public void onPageFinished(WebView view,String url){
                if(closed||!url.startsWith(ORIGIN+"/remote-agent/index.html?host=1"))return;
                revoke();if(port!=null)port.close();WebMessagePort[] pair=web.createWebMessageChannel();port=pair[0];
                port.setWebMessageCallback(new WebMessagePort.WebMessageCallback(){@Override public void onMessage(WebMessagePort p,WebMessage m){if(p==port&&!closed)receive(m.getData());}});
                web.postWebMessage(new WebMessage("android-agent-remote-v1",new WebMessagePort[]{pair[1]}),Uri.parse(ORIGIN));
                try{if(remembered!=null)post(event("remembered").put("pair",remembered));}catch(Exception ignored){}
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
                Uri uri=request.getUrl();String path=uri.getPath(),asset=null,mime=null;
                if("GET".equals(request.getMethod())&&"https".equals(uri.getScheme())&&"appassets.androidplatform.net".equals(uri.getHost())&&uri.getPort()==-1){
                    if("/connection-probe/signal".equals(path))return ConnectionSignal.forwardSecure(uri.getQueryParameter("payload"));
                    if("/remote-agent/index.html".equals(path)){asset="remote-agent/index.html";mime="text/html";}
                    else if("/remote-agent/pairing.js".equals(path)){asset="remote-agent/pairing.js";mime="application/javascript";}
                    else if("/remote-agent/remote.js".equals(path)){asset="remote-agent/remote.js";mime="application/javascript";}
                    else if("/remote-agent/remote.css".equals(path)){asset="remote-agent/remote.css";mime="text/css";}
                    else if(Arrays.asList("/connection-probe/probe.js","/connection-probe/signaling.js","/connection-probe/diagnostics.js").contains(path)){asset=path.substring(1);mime="application/javascript";}
                    else if("/connection-probe/style.css".equals(path)){asset=path.substring(1);mime="text/css";}
                    else if("/fonts/Pretendard-Regular.otf".equals(path)){asset=path.substring(1);mime="font/otf";}
                }
                try{if(asset!=null){Map<String,String> headers=new HashMap<>();headers.put("Cache-Control","no-store");headers.put("X-Content-Type-Options","nosniff");headers.put("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-src 'none'");return new WebResourceResponse(mime,"UTF-8",200,"OK",headers,service.getAssets().open(asset));}}catch(IOException ignored){}
                return new WebResourceResponse("text/plain","UTF-8",403,"Forbidden",Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
            }
        });
        web.setWebChromeClient(new WebChromeClient(){@Override public void onPermissionRequest(PermissionRequest request){request.deny();}});
        // Keep the renderer important while this bounded, user-approved foreground service owns it.
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT,false);
        service.observe(changed);
        service.submit(()->service.loadSession(session),error->{if(error!=null)disconnect();else scheduleSnapshot();});
        web.loadUrl(ORIGIN+"/remote-agent/index.html?host=1&theme="+(dark?"dark":"light"));
        service.remoteDiagnostics.host(true);
        ui.postDelayed(heartbeat,2000);
    }
    boolean matches(String owner,String id){return remembered!=null||workspace.equals(owner)&&session.equals(id);}
    boolean remembering(){return remembered!=null&&remembered.optLong("expires")*1000>System.currentTimeMillis();}
    boolean awake(){return active()||remembering()&&SystemClock.elapsedRealtime()<retryUntil;}
    void forget(){remembered=null;service.remotePairs.forget();post(event("forgotten"));disconnect();}
    boolean active(){return !closed&&grant!=null&&grant.active(SystemClock.elapsedRealtime());}
    void attach(Activity activity,ViewGroup parent){screen=activity;if(web.getParent()!=null)((ViewGroup)web.getParent()).removeView(web);parent.addView(web,new ViewGroup.LayoutParams(-1,-1));service.remoteDiagnostics.screen(true,foreground);}
    void visible(Activity activity,boolean value){if(screen==activity){foreground=value;service.remoteDiagnostics.screen(true,value);if(!value&&approval!=null)revoke();}}
    void detach(Activity activity){if(screen!=activity)return;foreground=false;screen=null;service.remoteDiagnostics.screen(false,false);if(web.getParent()!=null)((ViewGroup)web.getParent()).removeView(web);if(!active()&&!remembering())service.closeRemote();}
    void disconnect(){revoke();if(!closed)web.evaluateJavascript("window.AgentRemote && window.AgentRemote.end()",null);}
    void destroy(){if(closed)return;revoke();service.remoteDiagnostics.host(false);closed=true;ui.removeCallbacksAndMessages(null);service.unobserve(changed);screen=null;if(port!=null)port.close();if(web.getParent()!=null)((ViewGroup)web.getParent()).removeView(web);web.stopLoading();web.destroy();}
    private void post(JSONObject value){if(port!=null&&!closed)try{port.postMessage(new WebMessage(value.toString()));}catch(Exception ignored){}}
    private JSONObject event(String type){try{return new JSONObject().put("type",type).put("connection",connection);}catch(Exception e){throw new IllegalStateException(e);}}
    private void revoke(){epoch++;if(grant!=null)grant.revoke();grant=null;lastSnapshot="";if(approval!=null){approval.dismiss();approval=null;}post(event("revoked"));connection="";retryUntil=SystemClock.elapsedRealtime()+90000;service.changed();if(screen==null)ui.post(()->{if(screen==null&&!active()&&!remembering())service.releaseRemote(this);});}
    private void receive(String raw){
        if(raw==null||raw.length()>24000||service==null)return;
        try{
            JSONObject message=new JSONObject(raw);String op=message.optString("type");
            if(op.equals("diagnostic_ack")){service.remoteDiagnostics.ack(message.optLong("sequence"));return;}
            if(op.equals("forget")){remembered=null;service.remotePairs.forget();disconnect();return;}
            if(op.equals("refresh")){if(active()){lastSnapshot="";scheduleSnapshot();}return;}
            if(op.equals("resume")){
                remembered=service.remotePairs.read();if(remembered==null||!service.backgroundRunning())return;
                String id=message.optString("connection"),verification=message.optString("binding");long expires=message.optLong("expires");
                if(!id.matches("[a-f0-9]{32}")||!verification.matches("[A-F0-9]{64} / [A-F0-9]{64}")||expires<=System.currentTimeMillis()||expires>System.currentTimeMillis()+600000)return;
                String expected=RemotePairStore.proof(remembered,"web",id,verification);
                if(!java.security.MessageDigest.isEqual(expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),message.optString("proof").getBytes(java.nio.charset.StandardCharsets.UTF_8)))return;
                if(active()&&id.equals(connection))return;
                revoke();connection=id;grant=new RemoteSession(id,workspace,session,SystemClock.elapsedRealtime()+Math.min(expires-System.currentTimeMillis(),remembered.getLong("expires")*1000-System.currentTimeMillis()),true);grant.approve(SystemClock.elapsedRealtime());
                post(event("authorized").put("backgroundHost",true).put("deviceWide",true).put("remembered",true).put("proof",RemotePairStore.proof(remembered,"phone",id,verification)));service.changed();scheduleSnapshot();return;
            }
            if(op.equals("connect")){
                if(!foreground||screen==null||grant!=null||approval!=null||!service.backgroundRunning())return;
                String id=message.optString("connection"),verification=message.optString("verification");long expires=message.optLong("expires");
                if(!id.matches("[a-f0-9]{32}")||!verification.matches("[A-F0-9]{12} / [A-F0-9]{12}")||expires<=System.currentTimeMillis()||expires>System.currentTimeMillis()+600000)return;
                connection=id;grant=new RemoteSession(id,workspace,session,SystemClock.elapsedRealtime()+Math.min(600000,expires-System.currentTimeMillis()),true);final RemoteSession expected=grant;
                approval=new AlertDialog.Builder(screen).setTitle("이 PC에 대화를 연결할까요?")
                    .setMessage("웹의 연결 확인 번호가 아래와 같은지 확인하세요.\n\n"+verification+"\n\n"+service.store.get(workspace).optString("name")+"에서 시작합니다. 이 PC는 7일 동안 폰의 쓰레드 목록과 대화를 보고, 대화 선택·새 쓰레드/대화 생성·요청 전송·응답 중단을 할 수 있습니다. 계정·인증정보·권한 설정은 폰에서만 관리합니다. 기존 쓰레드의 승인 방식이 적용됩니다.\n\n다른 화면이나 앱으로 이동해도 연결은 유지됩니다. 통신이 끊기면 승인한 PC와 다시 연결합니다. 알림의 PC 연결 해제로 기억한 권한도 폐기할 수 있습니다.")
                    .setPositiveButton("번호 일치 · 연결 허용",(d,n)->{approval=null;try{if(grant!=expected||!foreground||screen==null)return;expected.approve(SystemClock.elapsedRealtime());remembered=RemotePairStore.create(workspace,session);service.remotePairs.save(remembered);post(event("authorized").put("backgroundHost",true).put("deviceWide",true).put("pair",remembered));service.changed();scheduleSnapshot();}catch(Exception e){revoke();}})
                    .setNegativeButton("거절",(d,n)->{approval=null;revoke();}).setOnCancelListener(d->{approval=null;revoke();}).show();
            }else if(op.equals("disconnect")){revoke();}
            else if(op.equals("command"))command(message.getJSONObject("command"));
        }catch(Exception ignored){post(event("invalid_request"));}
    }
    private void command(JSONObject command)throws Exception{
        final RemoteSession expected=grant;final long generation=epoch;final AgentService agent=service;
        if(expected==null||!expected.active(SystemClock.elapsedRealtime())||!service.backgroundRunning()){post(event("rejected").put("id",command.optString("id")).put("reason","LINK_NOT_AUTHORIZED"));return;}
        String id=command.optString("id");JSONObject receipt;
        try{receipt=expected.accept(command,SystemClock.elapsedRealtime());}catch(Exception e){post(event("rejected").put("id",id).put("reason",safe(e)));return;}
        post(event("receipt").put("id",id).put("phase",receipt.getString("phase")));
        if(receipt.optBoolean("duplicate"))return;
        if(inFlight){post(event("receipt").put("id",id).put("phase",expected.finish(id,"rejected_busy").getString("phase")));return;}
        final String operation=command.getString("op"),owner=command.optString("workspace",workspace),target=command.optString("session",session);
        final String[] selected={owner,target};
        final boolean[] sharedRequest={false};
        inFlight=true;
        agent.submit(()->{
            if(!expected.start(command,SystemClock.elapsedRealtime()))return;
            if(!operation.equals("create")&&(agent.store.chromeOnly(owner)||!owner.equals(agent.store.owner(target))))throw new IOException("SESSION_NOT_IN_WORKSPACE");
            if(operation.equals("send")){
                sharedRequest[0]=agent.sharedPhone.enqueueMapped(target,command.getString("text"),new JSONArray(),connection+id);
                if(!sharedRequest[0])agent.sendMessage(owner,target,command.getString("text"),new JSONArray());
            }
            else if(operation.equals("stop")){
                if(!command.getString("turn").equals(agent.sessions.turnId(target)))throw new IOException("STALE_TURN");agent.stopSession(target);
            }else if(operation.equals("select")){agent.loadSession(target);}
            else if(operation.equals("new")){selected[1]=agent.newSession(owner);}
            else if(operation.equals("create")){selected[0]=agent.createWorkspace(command.getString("title").trim());selected[1]=agent.store.get(selected[0]).getString("activeSession");}

        },error->{
            inFlight=false;
            try{
                if(error==null&&generation==epoch&&grant==expected&&Arrays.asList("select","new","create").contains(operation)){workspace=selected[0];session=selected[1];lastSnapshot="";if(remembered!=null){remembered.put("workspace",workspace).put("session",session);try{service.remotePairs.save(remembered);}catch(Exception ignored){}}}
                String phase=error==null?(operation.equals("send")?(sharedRequest[0]?"phone_requested":"submitted"):operation.equals("stop")?"stop_requested":"selected"):(Arrays.asList("LINK_NOT_AUTHORIZED","REQUEST_EXPIRED","STALE_TURN","SESSION_BUSY","SESSION_NOT_IN_WORKSPACE").contains(safe(error))?"rejected":"unknown");
                expected.finish(id,phase);
                if(generation==epoch&&grant==expected)post(event("receipt").put("id",id).put("phase",phase).put("reason",RemoteSession.failureCode(error)));
            }catch(Exception ignored){}scheduleSnapshot();
        });
    }
    private static String safe(Exception e){String value=e.getMessage();return value!=null&&value.matches("[A-Z_0-9]+")?value:"REQUEST_FAILED";}
    private void scheduleSnapshot(){if(!updatePending&&!closed){updatePending=true;ui.postDelayed(()->{updatePending=false;snapshot();},200);}}
    private final Runnable heartbeat=new Runnable(){public void run(){if(closed)return;diagnosticPulse();if(grant!=null&&!grant.active(SystemClock.elapsedRealtime())&&approval==null){disconnect();if(screen==null&&!remembering()){service.closeRemote();return;}}snapshot();ui.postDelayed(this,2000);}};
    private void diagnosticPulse(){
        long now=SystemClock.elapsedRealtime();if(now-lastDiagnostic<10000)return;lastDiagnostic=now;
        try{post(event("phone_diagnostics").put("sequence",service.remoteDiagnostics.nextSequence()).put("diagnostics",service.remoteDiagnostics.report(8)));}catch(Exception ignored){}
    }
    private void snapshot(){
        if(service==null||grant==null||!grant.active(SystemClock.elapsedRealtime()))return;
        try{
            if(!workspace.equals(service.store.owner(session))){revoke();return;}
            JSONArray catalog=new JSONArray(),all=service.store.list();
            for(int i=0;i<Math.min(all.length(),100);i++){JSONObject w=all.getJSONObject(i);JSONArray ids=w.getJSONArray("sessions"),rows=new JSONArray();for(int n=0;n<Math.min(ids.length(),100);n++)rows.put(new JSONObject().put("id",ids.getJSONObject(n).getString("id")).put("label","대화 "+(n+1)));catalog.put(new JSONObject().put("id",w.getString("id")).put("name",w.getString("name")).put("activeSession",w.optString("activeSession")).put("sessions",rows));}
            JSONObject value=event("snapshot").put("catalog",catalog).put("model",service.store.get(workspace).optString("model")).put("effort",service.store.get(workspace).optString("effort")).put("workspace",workspace).put("session",session).put("title",service.store.get(workspace).optString("name"))
                .put("turn",service.sessions.turnId(session)).put("status",service.sessions.status(session)).put("busy",service.sessions.busy(session)).put("phoneAttention",service.question(session)!=null||service.pending(workspace,session).length()>0)
                .put("messages",RemoteSession.messages(service.sessions.items(session)));
            String stamp=value.toString();
            if(!stamp.equals(lastSnapshot)){lastSnapshot=stamp;post(value.put("sequence",++sequence));}
            else post(event("heartbeat"));
        }catch(Exception e){revoke();}
    }
}
