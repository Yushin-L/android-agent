package dev.androidagent.probe;

import android.app.*;
import android.content.*;
import android.os.*;
import org.json.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** Owns one app-server for all GUI workspaces. Screen navigation never stops a turn. */
public final class AgentService extends Service implements AppServerConnection.Listener {
    public final class LocalBinder extends Binder {public AgentService service(){return AgentService.this;}}
    public interface Task {void run() throws Exception;}
    public interface Result {void done(Exception error);}
    public static final class Question {
        public final String key,thread;public final JSONObject params;
        public boolean approval,feedback;
        final CompletableFuture<JSONObject> answer=new CompletableFuture<>();
        Question(String key,String thread,JSONObject params){this.key=key;this.thread=thread;this.params=params;}
    }
    private final LocalBinder binder=new LocalBinder();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final List<Runnable> listeners=new CopyOnWriteArrayList<>();
    private final ConcurrentMap<String,Question> questions=new ConcurrentHashMap<>();
    private volatile AppServerConnection connection;
    private AndroidRuntime runtime;
    public String runtimeVersion(){return runtime==null?"unknown":runtime.version;}
    public WorkspaceStore store;
    public WorkspaceFiles files;
    public PermissionPolicy policy;
    public ExecutionRequests requests;
    private AndroidIntents androidIntents;
    private AndroidSdk androidSdk;
    private AndroidSdkPlatform sdkPlatform;
    private AndroidEvents androidEvents;
    private AndroidData androidData;
    public void runNativeSchedule(String id,java.util.function.Consumer<Boolean> done){if(androidEvents==null){done.accept(false);return;}try{JSONObject row=androidEvents.ledger.internal(id);if(row==null||!row.getString("workspace").equals(store.owner(row.getString("session")))){androidEvents.ledger.finish(id,"cancelled","SESSION_NOT_IN_WORKSPACE");done.accept(false);return;}}catch(Exception e){done.accept(false);return;}androidEvents.runScheduled(id,done);}
    public void stopNativeSchedule(String id){if(androidEvents!=null)androidEvents.stopScheduled(id);}
    public void visible(Activity activity,String workspace,String session,boolean visible){
        if(activity instanceof LabChat){
            ((DeviceCapabilities.ForegroundBackend)getApplication()).visible(activity,workspace,session,visible);
            return;
        }
        if(androidIntents!=null)androidIntents.visible(activity,workspace,session,visible);if(sdkPlatform!=null)sdkPlatform.visible(activity,workspace,session,visible);}
    public void permissionResult(Activity activity,int request){if(sdkPlatform!=null)sdkPlatform.permissionResult(activity,request);}
    public void activityResult(int request,int result,Intent data){if(sdkPlatform!=null)sdkPlatform.activityResult(request,result,data);}
    public void setPolicy(String owner,String mode)throws Exception{store.get(owner);policy.set(owner,mode);requests.invalidate();changed();}
    public void revokePolicy(String owner)throws Exception{store.get(owner);policy.revoke(owner);requests.invalidate();changed();}
    public JSONArray pending(String owner,String session){try{return requests==null?new JSONArray():requests.pending(owner,session);}catch(Exception e){return new JSONArray();}}
    public JSONObject requestAction(String owner,String session,String token,boolean allow,String remember)throws Exception{
        if(!owner.equals(store.owner(session)))throw new IOException("SESSION_NOT_IN_WORKSPACE");
        DeviceCapabilities.Call call=new DeviceCapabilities.Call(owner,session,"","user-action",()->destroyed||stopped);
        JSONObject result=allow?requests.run(call,token,true,remember):requests.cancel(call,token);changed();return result;
    }
    private JSONObject policyGuard(DeviceCapabilities.Call c,String cap,String op,JSONObject args)throws Exception{
        if(!c.workspace.equals(store.owner(c.session)))throw new IOException("SESSION_NOT_IN_WORKSPACE");
        String effect=PermissionPolicy.effect(cap,op,args),scope=PermissionPolicy.scope(cap,op,args),decision=policy.decision(c.workspace,effect,scope);
        if(decision.equals("policy_denied"))return new JSONObject().put("status","policy_denied").put("effect",effect);
        if(effect.equals("external_write")){JSONObject prepared=requests.prepare(c,cap,op,args,effect,scope);JSONObject result=requests.run(c,prepared.getString("requestId"),false,false);if(result.optString("status").equals("completed")&&result.optJSONObject("result")!=null)return result.getJSONObject("result");return result;}
        return null;
    }
    private AgentCode agentCode;
    private NetworkCapability network;
    CredentialVault legacyCredentials;
    private GeneratedImages generatedImages;
    private final DeviceCapabilities capabilities=new DeviceCapabilities();
    private final DeviceCapabilities chromeTools=new DeviceCapabilities();
    private final Set<String> stopRequests=ConcurrentHashMap.newKeySet();
    public void requestStop(String session,Result callback){stopRequests.add(session);submit(()->stopSession(session),callback);}
    public void stopSession(String session)throws Exception{stopRequests.add(session);if(requests!=null)requests.cancelSession(session);if(androidSdk!=null)androidSdk.cancelSession(session);if(androidEvents!=null)androidEvents.ledger.cancelSession(session);sessions.stop(session);}
    private JSONObject deviceTool(JSONObject params,String owner,String id,String turn)throws Exception{
        beginFiles(owner);
        final int expectedGeneration=generation;
        DeviceCapabilities.Call call=new DeviceCapabilities.Call(owner,id,turn,params.optString("callId"),
            ()->destroyed||stopped||generation!=expectedGeneration||stopRequests.contains(id)||sessions.toolCancelled(id,turn));
        try{
            checkRunning();
            DeviceCapabilities tools=store.chromeOnly(owner)?chromeTools:capabilities;
            JSONObject result=tools.invoke(call,params.getString("tool"),params.getJSONObject("arguments"));
            String state=result.optString("status");
            if(state.equals("unknown_outcome"))lifetime.notice(id,"기기 작업 결과 확인이 필요합니다","요청을 다시 보내기 전에 실제 처리 상태를 확인해 주세요.");
            return call.withActivity(toolResult(!state.equals("policy_denied")&&!state.equals("dispatch_failed"),result));
        }catch(Exception e){
            String code=e instanceof SecurityException?"DEVICE_PERMISSION_REQUIRED":e.getMessage();if(code==null||!code.matches("[A-Z_0-9]+"))code="DEVICE_REQUEST_FAILED";
            JSONObject result=new JSONObject().put("status",code.equals("CANCELLED")?"cancelled":code.equals("DEVICE_PERMISSION_REQUIRED")?"needs_permission":"unavailable").put("error",code).put("message","기기 작업을 완료하지 못했습니다: "+code);
            if(e instanceof ScriptRuntime.Failure){ScriptRuntime.Failure f=(ScriptRuntime.Failure)e;result.put("scriptLine",f.line).put("diagnostic",f.diagnostic);}
            if(requests!=null)result.put("operationReceipts",requests.history(owner,id));
            if(network!=null)result.put("httpReceipts",network.execute(new DeviceCapabilities.Call(owner,id,turn,"error-receipts",()->false),"receipts",new JSONObject()).getJSONArray("receipts"));
            return call.withActivity(toolResult(false,result));
        }finally{endFiles(owner);changed();}
    }
    public volatile String shellProbe="NOT_RUN";
    private final ConcurrentMap<String,Integer> fileJobs=new ConcurrentHashMap<>();
    private final ConcurrentMap<String,String> fileStatus=new ConcurrentHashMap<>();
    public String fileStatus(String id){return fileStatus.getOrDefault(id, "");}
    public SessionController sessions;
    public volatile String error="",loginUrl="",account="로그인 확인 중";
    private volatile String loginId="";
    private volatile boolean destroyed,stopped;
    private volatile int generation;
    private final ThreadLocal<Integer> taskGeneration=new ThreadLocal<>();
    private AgentLifetime lifetime;
    SharedPhone sharedPhone;
    final WebAccountLink webLink=new WebAccountLink(this);
    JSONObject linkRpc(String action,String request)throws Exception{
        return rpc().call("account/link/"+action,new JSONObject().put("request",request),15000);
    }
    RemoteDiagnostics remoteDiagnostics;
    boolean remoteWakeHeld(){return lifetime!=null&&lifetime.wakeHeld();}
    RemotePairStore remotePairs;
    private RemoteAgentHost remote;
    public boolean remoteRemembered(){return remote!=null&&remote.remembering();}
    public boolean remoteAwake(){return remote!=null&&remote.awake();}
    public void forgetRemote(){if(remote!=null)remote.forget();else if(remotePairs!=null)remotePairs.forget();closeRemote();}
    public boolean remoteActive(){return remote!=null&&remote.active();}
    public boolean remoteMatches(String owner,String id){return remote!=null&&remote.matches(owner,id);}
    RemoteAgentHost remoteHost(String owner,String id)throws Exception{
        checkRunning();if(!backgroundRunning())throw new IOException("SERVICE_STOPPED");
        if(remote!=null&&!remote.matches(owner,id)){if(remote.active())throw new IOException("REMOTE_ALREADY_CONNECTED");closeRemote();}
        if(remote==null)remote=new RemoteAgentHost(this,owner,id);return remote;
    }
    void releaseRemote(RemoteAgentHost expected){if(remote==expected)closeRemote();}
    public void closeRemote(){RemoteAgentHost previous=remote;remote=null;if(previous!=null)previous.destroy();changed();}
    FloatingEntry floating;
    private WidgetUpdates widgetUpdates;
    private ExecutionJournal journal;
    private final java.util.concurrent.atomic.AtomicInteger pendingWork=new java.util.concurrent.atomic.AtomicInteger();
    public int pendingWork(){return pendingWork.get()+fileJobs.size();}
    public boolean backgroundRunning(){return lifetime!=null&&lifetime.running();}
    public void dismissNotice(String id){lifetime.dismiss(id);}
    public void stopBackground(){
        ((dev.androidagent.lab.Lab)getApplication()).manual();
        AgentLifetime.enabled(this,false);stopped=true;generation++;closeRemote();
        if(connection!=null)connection.close();
        lifetime.stop();remoteDiagnostics.record("service_stopped");if(floating!=null)floating.refresh();stopSelf();changed();
    }
    @Override public void onTimeout(int startId,int type){stopBackground();}
    JSONArray sharedTools(String session,String turn)throws Exception{
        return journal==null?null:journal.sharedTools(session,turn);
    }
    public String recoveryStatus(String id){try{JSONObject r=journal==null?null:journal.get(id);return r==null?"":r.optString("phase");}catch(Exception e){return "unknown";}}
    private void uncertain(String id){try{if(journal!=null)journal.uncertain(id);}catch(Exception e){error="실행 상태 저장 실패 · 기록을 확인해 주세요";}}
    private void recoverRuns()throws Exception{
        if(journal==null)return;
        JSONArray records=journal.all();
        for(int i=0;i<records.length();i++){JSONObject record=records.getJSONObject(i);if(!record.optString("phase").equals("unknown"))continue;
            String id=record.getString("session");
            try{store.owner(id);}catch(Exception removed){journal.remove(id);continue;}
            try{JSONObject thread=rpc().call("thread/read",new JSONObject().put("threadId",id).put("includeTurns",true),20000).getJSONObject("thread");
                String phase=journal.reconcile(id,thread);sessions.recovered(id,phase);
                lifetime.notice(id,"이전 작업 상태 확인",phase.equals("completed")?"완료된 대화 기록을 복원했습니다":"중단된 작업의 기록을 확인해 주세요. 요청은 재전송하지 않았습니다");
            }catch(Exception unavailable){sessions.recovered(id,"unknown");}
        }
        changed();
    }
    @Override public void onCreate(){
        super.onCreate();remoteDiagnostics=new RemoteDiagnostics(this);remotePairs=new RemotePairStore(this);runtime=new AndroidRuntime(this);
        try {files=new WorkspaceFiles(new java.io.File(getFilesDir(),"workspaces").toPath(),new java.io.File(getCacheDir(),"file-jobs").toPath());store=new WorkspaceStore(new java.io.File(getFilesDir(),"workspaces.json").toPath());}
        catch(Exception e){error="쓰레드 목록을 읽지 못했습니다. 기존 데이터는 보존했습니다.";}
        generatedImages=new GeneratedImages(files,runtime.home.toPath());
        sessions=new SessionController((method,params)->rpc().call(method,params,45000),runtime.workspace.getAbsolutePath(),this::changed);
        try{journal=new ExecutionJournal(new java.io.File(getFilesDir(),"execution-journal.json").toPath());journal.recoverInterrupted();}
        catch(Exception e){journal=null;error="실행 기록을 읽지 못했습니다. 기존 기록을 보존했으며 새 실행은 중지됩니다.";}
        if(getApplication() instanceof DeviceCapabilities.ForegroundBackend){
            // Never replace the registry used by ordinary, remote or scheduled tasks.
            chromeTools.guard(this::policyGuard);
            try{chromeTools.register((DeviceCapabilities.ForegroundBackend)getApplication());}
            catch(IOException impossible){throw new IllegalStateException(impossible);}
        }
        try{
            policy=new PermissionPolicy(new java.io.File(getFilesDir(),"permission-policy.json").toPath(),store.list());
            androidIntents=new AndroidIntents(this);
            requests=new ExecutionRequests(new java.io.File(getFilesDir(),"operation-requests.json").toPath(),policy,(call,cap,op,args,userAction)->{
                if(!call.workspace.equals(store.owner(call.session)))throw new IOException("SESSION_NOT_IN_WORKSPACE");
                if(call.cancelled.getAsBoolean())throw new IOException("CANCELLED");
                return cap.equals("device.intents")?androidIntents.launch(call,args,userAction):capabilities.perform(call,cap,op,args);
            });
            capabilities.guard(this::policyGuard);capabilities.contextInfo(call->policy.describe(call.workspace));capabilities.register(requests);capabilities.register(new IntentCapability(requests,androidIntents));
            sessions.policy(path->policy.mode(new java.io.File(path).getName()));
            legacyCredentials=AndroidCredentials.open(this);
            SharedCredentials combined=new SharedCredentials(NetworkCapability::https,new SharedCredentials.Remote(){
                public boolean connected(){return sharedPhone!=null&&sharedPhone.config.read()!=null;}
                public JSONObject call(DeviceCapabilities.Call call,String action,JSONObject data)throws Exception{
                    return sharedPhone.credential(call,action,data);
                }
            });
            capabilities.register(combined);
            network=new NetworkCapability(new java.io.File(getFilesDir(),"http-receipts.json").toPath(),combined);capabilities.register(network);
            capabilities.register(new AppDiscovery(new AndroidAppDiscovery(this),skillAsset("android-discovery")));
            capabilities.register(new WebDocuments());
            sdkPlatform=new AndroidSdkPlatform(this,call->{
                final long revision=policy.revision();final int runtimeGeneration=generation;
                return new DeviceCapabilities.Call(call.workspace,call.session,call.turn,call.id,()->destroyed||stopped||generation!=runtimeGeneration||policy.revision()!=revision||stopRequests.contains(call.session));
            });
            try(java.io.InputStream input=new java.util.zip.GZIPInputStream(getAssets().open("android-sdk.index"))){
                androidSdk=new AndroidSdk(new SdkIndex(input),new NativeJobs(new java.io.File(getFilesDir(),"native-jobs.json").toPath()),sdkPlatform);capabilities.register(androidSdk);
            }
            androidData=new AndroidData(this,androidSdk.jobs,sdkPlatform,files);capabilities.register(androidData);
            androidEvents=new AndroidEvents(this,new NativeLedger(new java.io.File(getFilesDir(),"native-resources.json").toPath()),sdkPlatform,androidSdk,policy);capabilities.register(androidEvents);
            capabilities.register(new AndroidScreen(this,sdkPlatform,androidSdk.jobs,files));
            String guide=skillAsset("android-code");
            agentCode=new AgentCode(files,new java.io.File(getFilesDir(),"learned-skills").toPath(),capabilities,guide);capabilities.register(agentCode);
            agentCode.skills.builtin("android-code",guide);agentCode.skills.builtin("android-discovery",skillAsset("android-discovery"));agentCode.skills.builtin("android-skills",skillAsset("android-skills"));agentCode.skills.builtin("android-sdk",skillAsset("android-sdk"));
            capabilities.register(agentCode.skills);capabilities.register(new SkillsRepository(agentCode.skills,new SkillsClient(this)));
        }catch(Exception e){error="기기 기능 등록 실패";}
        lifetime=new AgentLifetime(this);sharedPhone=new SharedPhone(this);floating=new FloatingEntry(this);widgetUpdates=new WidgetUpdates(this);widgetUpdates.changed();
    }
    private String skillAsset(String name)throws IOException{
        try(java.io.InputStream in=getAssets().open("skills/"+name+"/SKILL.md");java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream()){byte[] buffer=new byte[4096];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);return new String(out.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);}
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration config){super.onConfigurationChanged(config);for(int id:ChatWidget.ids(this))ChatWidget.update(this,id,false);}
    @Override public IBinder onBind(Intent intent){return binder;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        String action=intent==null?"":intent.getAction();
        if(AgentLifetime.REMOTE_STOP.equals(action)){forgetRemote();return backgroundRunning()?START_STICKY:START_NOT_STICKY;}
        if(AgentLifetime.STOP.equals(action)){stopBackground();return START_NOT_STICKY;}
        if(AgentLifetime.START.equals(action))AgentLifetime.enabled(this,true);
        if(!AgentLifetime.enabled(this)){stopped=true;stopSelf();return START_NOT_STICKY;}
        boolean wasRunning=lifetime.running();stopped=false;lifetime.start();remoteDiagnostics.record("service_started");floating.refresh();
        if(!wasRunning)submit(this::recoverRuns,e->{if(e!=null)error="이전 실행 기록을 확인하지 못했습니다";});
        if(AgentLifetime.INTERRUPT.equals(action))for(String session:sessions.activeSessions())requestStop(session,e->{if(e!=null)error="중단 요청 실패 · 대화를 확인해 주세요";});
        return START_STICKY;
    }
    public void observe(Runnable listener){listeners.add(listener);}
    public void unobserve(Runnable listener){listeners.remove(listener);}
    JSONObject sharedCredential(String action,JSONObject fields)throws Exception{
        JSONObject cfg=sharedPhone==null?null:sharedPhone.config.read();
        if(cfg==null)throw new IOException("SHARED_LINK_REQUIRED");
        return SharedPhone.api(cfg,action,fields);
    }
    public void changed(){if(widgetUpdates!=null)widgetUpdates.changed();if(lifetime!=null)lifetime.changed();for(Runnable listener:listeners)ui.post(listener);}
    public void submit(Task task,Result callback){
        final int submittedGeneration=generation;pendingWork.incrementAndGet();changed();
        worker.execute(()->{Exception failure=null;try{taskGeneration.set(submittedGeneration);checkRunning();task.run();}catch(Exception e){failure=e;}finally{taskGeneration.remove();pendingWork.decrementAndGet();}
            final Exception result=failure;ui.post(()->{if(!destroyed){callback.done(result);changed();}});});
    }
    private void checkRunning()throws IOException{Integer expected=taskGeneration.get();if(destroyed||stopped||(expected!=null&&expected!=generation))throw new IOException("SERVICE_STOPPED");}
    private synchronized AppServerConnection rpc() throws Exception {
        checkRunning();
        if(connection!=null&&!connection.isClosed())return connection;
        connection=new AppServerConnection(runtime.start(),this);
        try {connection.call("initialize",new JSONObject().put("clientInfo",new JSONObject().put("name","android_agent").put("version","0.17.1"))
            .put("capabilities",new JSONObject().put("experimentalApi",true)),20000);
        connection.notify("initialized",new JSONObject());shellProbe="NOT_RUN";return connection;
        } catch(Exception e){connection.close();connection=null;throw e;}
    }
    private volatile String isolatedProbePath;
    private synchronized void probeShellOnce() throws Exception {
        AppServerConnection wire=rpc();
        if(!shellProbe.equals("NOT_RUN"))return;
        java.nio.file.Path directory=null;
        try{
            directory=java.nio.file.Files.createTempDirectory(getFilesDir().toPath(),"shell-check-");
            boolean isolated=AndroidRuntime.isolatedShell(this);
            if(isolated)isolatedProbePath=directory.toString();
            JSONObject policy=new JSONObject().put("type","workspaceWrite").put("writableRoots",new JSONArray().put(directory.toString())).put("networkAccess",false).put("excludeTmpdirEnvVar",true).put("excludeSlashTmp",true);
            JSONObject response=wire.call("command/exec",new JSONObject().put("command",new JSONArray().put("/system/bin/sh").put("-c").put("printf shell-ok > first && cp first second && mv second final && cat final"))
                .put("cwd",directory.toString()).put("sandboxPolicy",policy).put("timeoutMs",isolated?30000:5000),isolated?35000:10000);
            boolean passed=response.optInt("exitCode",-1)==0&&java.nio.file.Files.exists(directory.resolve("final"))&&
                    "shell-ok".equals(new String(java.nio.file.Files.readAllBytes(directory.resolve("final")),java.nio.charset.StandardCharsets.UTF_8));
            if(passed) shellProbe=isolated?"PASS_ISOLATED_UID_FILES_NETWORK":"PASS_CREATE_COPY_MOVE";
            else {
                String code=response.optString("stdout","").split(":",2)[0];
                shellProbe=isolated&&code.matches("ISOLATED_[A-Z_]{2,24}")?"FAILED_"+code:"FAILED_EXECUTION";
            }
        }catch(Exception e){shellProbe="FAILED_"+(e.getMessage()!=null&&e.getMessage().matches("RPC_ERROR_[-0-9]+")?e.getMessage():"STARTUP");}
        finally{isolatedProbePath=null;if(directory!=null)try(java.util.stream.Stream<java.nio.file.Path> paths=java.nio.file.Files.walk(directory)){for(java.nio.file.Path p:(Iterable<java.nio.file.Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)java.nio.file.Files.deleteIfExists(p);}catch(Exception ignored){}changed();}
    }
    private void retainImages(String id)throws Exception{
        String owner=store.owner(id);JSONArray items=sessions.items(id);
        for(int i=0;i<items.length();i++){JSONObject item=items.getJSONObject(i);if(!item.optString("type").equals("imageGeneration")||!item.optString("status").equals("completed")||item.has("workspaceFile"))continue;
            String destination=generatedImages.destination(owner,id,item);
            if(store.deletedPath(owner,destination)&&!java.nio.file.Files.exists(files.resolve(owner,destination))){sessions.imageFile(id,item.getString("id"),null,"사용자가 삭제한 파일입니다");continue;}
            beginFiles(owner);try{sessions.imageFile(id,item.getString("id"),generatedImages.retain(owner,id,item),"");}catch(Exception e){sessions.imageFile(id,item.getString("id"),null,"생성 이미지 저장 경로를 확인하지 못했습니다");}finally{endFiles(owner);}
        }
    }
    public void refreshAccount() throws Exception {
        JSONObject value=rpc().call("account/read",new JSONObject().put("refreshToken",false),15000).optJSONObject("account");
        account=value!=null&&"chatgpt".equals(value.optString("type"))?"ChatGPT 연결됨":"로그인이 필요합니다";changed();
    }
    public void login() throws Exception {
        if(!loginId.isEmpty())rpc().call("account/login/cancel",new JSONObject().put("loginId",loginId),15000);
        JSONObject value=rpc().call("account/login/start",new JSONObject().put("type","chatgpt"),45000);
        String candidate=value.getString("authUrl");android.net.Uri uri=android.net.Uri.parse(candidate);
        if(!"https".equals(uri.getScheme())||!("auth.openai.com".equals(uri.getHost())||"chatgpt.com".equals(uri.getHost())))throw new IOException("INVALID_LOGIN_URL");
        loginId=value.getString("loginId");loginUrl=candidate;changed();
    }
    public void logout() throws Exception {
        JSONArray all=store.allWorkspaces();
        for(int i=0;i<all.length();i++){JSONArray ids=all.getJSONObject(i).getJSONArray("sessions");for(int j=0;j<ids.length();j++)if(sessions.busy(ids.getJSONObject(j).getString("id")))throw new IOException("ACTIVE_TURNS");}
        webLink.clear();
        rpc().call("account/logout",new JSONObject(),15000);loginUrl="";loginId="";refreshAccount();
    }
    public JSONArray models() throws Exception {
        JSONArray result=new JSONArray();String cursor="";Set<String> seen=new HashSet<>();
        do {
            JSONObject params=new JSONObject().put("limit",100);if(!cursor.isEmpty())params.put("cursor",cursor);
            JSONObject page=rpc().call("model/list",params,30000);JSONArray entries=page.getJSONArray("data");
            for(int i=0;i<entries.length();i++)if(!entries.getJSONObject(i).optBoolean("hidden"))result.put(entries.getJSONObject(i));
            cursor=page.isNull("nextCursor")?"":page.optString("nextCursor");
            if(!cursor.isEmpty()&&!seen.add(cursor))throw new IOException("MODEL_CURSOR_LOOP");
        }while(!cursor.isEmpty());
        return result;
    }
    public void setModel(String workspace,String model,String effort) throws Exception {
        ModelSelection.resolve(models(),model,effort);store.setModel(workspace,model,effort);changed();
    }
    public void sendMessage(String workspace,String session,String text,JSONArray attachments) throws Exception {
        if(!workspace.equals(store.owner(session)))throw new IOException("SESSION_NOT_IN_WORKSPACE");
        if(sharedPhone!=null&&sharedPhone.enqueueMapped(session,text,attachments,null))return;
        throw new IOException("서버 쓰레드를 선택해 주세요");
    }
    void sendSharedMessage(String workspace,String session,String text,JSONArray refs,JSONArray history,String sharedId) throws Exception {
        JSONObject w=store.get(workspace);JSONArray entries=w.getJSONArray("sessions");boolean owned=false;
        for(int i=0;i<entries.length();i++)if(session.equals(entries.getJSONObject(i).getString("id")))owned=true;
        if(!owned)throw new IOException("SESSION_NOT_IN_WORKSPACE");
        JSONObject selection=text.trim().equals("/compact")?new JSONObject():ModelSelection.resolve(models(),w.optString("model"),w.optString("effort"));
        loadSession(session);
        probeShellOnce();
        if(journal==null)throw new IOException("EXECUTION_JOURNAL_UNAVAILABLE");
        if(sessions.busy(session))throw new IOException("SESSION_BUSY");
        checkRunning();journal.begin(workspace,session,sessions.turnId(session));lifetime.dismiss(session);
        stopRequests.remove(session);
        try{sessions.send(session,text,selection,refs,history,sharedId);
            journal.turn(session,new JSONObject().put("id",sessions.turnId(session)).put("status",sessions.status(session)));
        }catch(Exception e){uncertain(session);throw e;}
    }
    public String createWorkspace(String name) throws Exception {
        JSONObject cfg=sharedPhone.connected();
        String chat=java.util.UUID.randomUUID().toString();
        sharedPhone.createWorkspace(cfg,name,java.util.UUID.randomUUID().toString(),chat);
        return sharedPhone.selectChatById(cfg,chat);
    }
    public String newSession(String workspace) throws Exception {
        return sharedPhone.createSession(workspace);
    }
    String newChromeSession(String workspace) throws Exception {
        if(!store.chromeOnly(workspace))throw new IOException("CHROME_WORKSPACE_REQUIRED");
        String id=sessions.createChrome(files.root(workspace).toString());
        store.attach(workspace,id);
        return id;
    }
    String newLocalSession(String workspace) throws Exception {if(store.chromeOnly(workspace))throw new IOException("PRIVATE_CHROME_SESSION");String id=sessions.create(files.root(workspace).toString());store.attach(workspace,id);return id;}
    public synchronized int deleteFiles(String owner,java.util.List<String> paths)throws Exception{
        java.util.List<String> checked=files.deletionPaths(owner,paths);int deleted=0;
        for(String path:checked){try{deleteFile(owner,path);deleted++;}catch(Exception e){if(deleted==0)throw e;throw new IOException("PARTIAL_DELETE:"+deleted+"/"+checked.size(),e);}}return deleted;
    }
    public synchronized void deleteFile(String owner,String path)throws Exception{
        JSONArray entries=store.get(owner).getJSONArray("sessions");
        for(int i=0;i<entries.length();i++)if(sessions.busy(entries.getJSONObject(i).getString("id")))throw new IOException("WORKSPACE_BUSY");
        if(fileJobs.getOrDefault(owner,0)>0)throw new IOException("WORKSPACE_BUSY");
        String relative=files.root(owner).relativize(files.resolve(owner,path)).toString();if(relative.isEmpty())throw new IOException("WORKSPACE_ROOT_DELETE_DENIED");
        store.markDeletedPath(owner,relative);files.deleteEntry(owner,relative);store.removeAttachmentPath(owner,relative);
        for(int i=0;i<entries.length();i++){String id=entries.getJSONObject(i).getString("id");JSONArray items=sessions.items(id);
            for(int j=0;j<items.length();j++){JSONObject item=items.getJSONObject(j),file=item.optJSONObject("workspaceFile");if(file!=null&&(file.optString("path").equals(relative)||file.optString("path").startsWith(relative+"/")))sessions.imageFile(id,item.getString("id"),null,"사용자가 삭제한 파일입니다");}
        }changed();
    }
    public synchronized void deleteWorkspace(String id,JSONObject sharedConfig) throws Exception {
        JSONArray entries=store.get(id).getJSONArray("sessions");
        for(int i=0;i<entries.length();i++)if(sessions.busy(entries.getJSONObject(i).getString("id")))throw new IOException("WORKSPACE_BUSY");
        if(fileJobs.getOrDefault(id,0)>0)throw new IOException("WORKSPACE_BUSY");
        if(sharedConfig!=null)sharedPhone.removeSpace(sharedConfig,sharedPhone.sharedSpace(sharedConfig,id));
        if(agentCode!=null)agentCode.removeWorkspace(id);
        if(androidSdk!=null)androidSdk.removeWorkspace(id);
        if(androidEvents!=null)androidEvents.ledger.removeWorkspace(id);
        if(androidData!=null)androidData.removeWorkspace(id);
        if(network!=null)network.removeWorkspace(id);if(policy!=null)policy.remove(id);if(requests!=null)requests.remove(id);
        files.delete(id);store.delete(id);if(journal!=null)for(int i=0;i<entries.length();i++){String session=entries.getJSONObject(i).getString("id");journal.remove(session);lifetime.dismiss(session);}changed();
    }
    public void loadSession(String id)throws Exception{String owner=store.owner(id);sessions.directory(id,files.root(owner).toString());sessions.load(id);retainImages(id);
        if(journal!=null){JSONObject record=journal.get(id);if(record!=null&&record.optString("phase").equals("unknown")){
            try{JSONObject thread=rpc().call("thread/read",new JSONObject().put("threadId",id).put("includeTurns",true),20000).getJSONObject("thread");journal.reconcile(id,thread);}catch(Exception unavailable){}
            sessions.recovered(id,recoveryStatus(id));changed();
        }}}
    JSONObject sharedTurn(String session,String turn,String sharedId)throws Exception{
        JSONObject thread=rpc().call("thread/read",new JSONObject().put("threadId",session).put("includeTurns",true),20000).getJSONObject("thread");
        JSONArray turns=thread.getJSONArray("turns");
        for(int i=turns.length()-1;i>=0;i--){
            JSONObject entry=turns.getJSONObject(i);
            if(!turn.isEmpty()){if(turn.equals(entry.optString("id")))return entry;continue;}
            JSONArray items=entry.optJSONArray("items");
            for(int j=0;items!=null&&j<items.length();j++){
                JSONObject item=items.getJSONObject(j);
                JSONArray parts=item.optJSONArray("content");
                if(item.optString("type").equals("userMessage")&&parts!=null&&parts.length()>=2
                    &&("Shared turn ID: "+sharedId).equals(parts.getJSONObject(0).optString("text")))return entry;
            }
        }
        return null;
    }
    private synchronized void beginFiles(String owner)throws Exception{store.get(owner);fileJobs.put(owner,fileJobs.getOrDefault(owner,0)+1);}
    private synchronized void endFiles(String owner){int n=fileJobs.getOrDefault(owner,1)-1;if(n==0)fileJobs.remove(owner);else fileJobs.put(owner,n);}
    private JSONObject toolResult(boolean success,JSONObject result)throws Exception{return new JSONObject().put("success",success).put("contentItems",new JSONArray().put(new JSONObject().put("type","inputText").put("text",result.toString())));}
    void attachFolder(String owner,String session,android.net.Uri tree,String relative,java.util.function.BooleanSupplier cancelled)throws Exception{
        if(!owner.equals(store.owner(session)))throw new IOException("대화를 선택해 주세요.");
        if(store.attachments(owner,session).length()>=10)throw new IOException("한 번에 최대 10개를 첨부할 수 있습니다.");
        beginFiles(owner);
        try{
            java.io.File temp=java.io.File.createTempFile("folder-", ".zip",getCacheDir());
            try{
                String name;
                try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(new java.io.BufferedOutputStream(new java.io.FileOutputStream(temp)))){
                    FolderArchive archive=new FolderArchive(zip,cancelled);
                    name=tree!=null?archive.documents(getContentResolver(),tree):archive.workspace(files,owner,relative);
                }
                if(cancelled.getAsBoolean())throw new IOException("폴더 첨부를 취소했습니다.");
                try(java.io.InputStream input=new java.io.FileInputStream(temp)){
                    JSONObject item=files.copyAttachment(owner,WorkspaceFiles.safeName(name)+".zip",input,cancelled);
                    store.appendAttachment(owner,session,item.put("mime","application/zip"));
                }
            }finally{temp.delete();}
        }finally{endFiles(owner);}
    }
    public void importFiles(String owner,String id,java.util.List<android.net.Uri> uris,java.util.function.BooleanSupplier cancelled)throws Exception{
        if(!owner.equals(store.owner(id)))throw new IOException("SESSION_NOT_IN_WORKSPACE");beginFiles(owner);
        try {for(android.net.Uri uri:uris){
            if(cancelled.getAsBoolean())throw new IOException("CANCELLED");
            JSONArray current=store.attachments(owner,id);if(current.length()>=10)throw new IOException("ATTACHMENT_LIMIT");
            String name="file",mime=getContentResolver().getType(uri);
            try(android.database.Cursor c=getContentResolver().query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())name=c.getString(0);}
            try(java.io.InputStream in=getContentResolver().openInputStream(uri)){
                if(in==null)throw new IOException("FILE_UNAVAILABLE");JSONObject item=files.copyAttachment(owner,name,in,cancelled).put("mime",mime==null?WorkspaceProvider.mime(name):mime);
                store.appendAttachment(owner,id,item);
            }
        }}finally{endFiles(owner);}
    }
    public Map<String,String> attention(){
        Map<String,String> out=requests==null?new TreeMap<>():requests.attention();List<String> keys=new ArrayList<>(questions.keySet());Collections.sort(keys);
        for(String key:keys){Question q=questions.get(key);if(q!=null&&!q.answer.isDone())out.put(q.thread,out.getOrDefault(q.thread,"")+q.key+";");}return out;
    }
    public Question question(String session){for(Question q:questions.values())if(q.thread.equals(session)&&!q.answer.isDone())return q;return null;}
    public void answer(Question question,JSONObject response){question.answer.complete(response);changed();}
    @Override public void notification(String method,JSONObject params){
        try {
            if(method.equals("account/link/completed")){
                webLink.complete(params);
                return;
            }
            if(method.equals("account/login/completed")){
                if(loginId.equals(params.optString("loginId"))){loginUrl="";loginId="";
                    if(params.optBoolean("success"))submit(this::refreshAccount,e->{if(e!=null)account="계정 확인 실패";});
                    else {account="로그인 실패 · 다시 시도해 주세요";changed();}}
            } else {
                try{if(journal!=null){
                    String thread=params.optString("threadId");
                    if((method.equals("turn/started")||method.equals("turn/completed"))&&params.optJSONObject("turn")!=null){
                        JSONObject before=journal.get(thread);journal.turn(thread,params.getJSONObject("turn"));
                        JSONObject after=journal.get(thread);
                        if(method.equals("turn/completed")&&before!=null&&after!=null&&ExecutionJournal.active(before.optString("phase"))&&ExecutionJournal.terminal(after.optString("phase")))
                            lifetime.notice(thread,after.optString("phase").equals("completed")?"응답이 완료되었습니다":"작업이 중단되었습니다","대화를 열어 실행 결과를 확인하세요");
                    }
                    if(method.equals("item/started")||method.equals("item/completed")){
                        JSONObject item=params.optJSONObject("item");if(item!=null){String type=item.optString("type");
                            if(type.equals("commandExecution")||type.equals("fileChange")||type.equals("dynamicToolCall")||type.equals("mcpToolCall"))journal.tool(thread,params.optString("turnId"),item.optString("id"),type,method.equals("item/completed"));
                        }
                    }
                }
                }catch(Exception persistenceFailure){error="실행 상태 저장 실패 · FreeHand 기록을 확인해 주세요";}
                sessions.notification(method,params);
                if(method.equals("item/completed")&&params.optJSONObject("item")!=null&&params.getJSONObject("item").optString("type").equals("imageGeneration")){String thread=params.optString("threadId");submit(()->retainImages(thread),e->{});}
                if(method.equals("turn/completed")){String thread=params.optString("threadId");for(Question q:questions.values())if(q.thread.equals(thread))q.answer.complete(q.approval?new JSONObject().put("decision","cancel"):new JSONObject().put("answers",new JSONObject()));}
            }
        }catch(Exception e){error="응답 상태를 읽지 못했습니다. 대화를 다시 열어 주세요.";changed();}
    }
    @Override public JSONObject request(String method,JSONObject params) throws Exception {
        if(method.equals("android/isolatedProbe")){
            String checking=isolatedProbePath;
            if(checking==null||!checking.equals(params.getString("cwd"))||params.getBoolean("network")||
                    !params.getString("name").isEmpty())throw new IOException("INVALID_PROBE");
            return new ShellConnection().execute(this,params.getString("channel"),30,new JSONObject(),
                    ()->destroyed||!checking.equals(isolatedProbePath));
        }
        if(method.equals("android/isolatedShell")){
            if(!AndroidRuntime.isolatedShell(this))return new JSONObject().put("failure","DISABLED");
            if(!"PASS_ISOLATED_UID_FILES_NETWORK".equals(shellProbe)){
                String probe=shellProbe;
                return new JSONObject().put("failure",probe.startsWith("FAILED_ISOLATED_")?
                        probe.substring("FAILED_ISOLATED_".length()):"PROBE");
            }
            sessions.validateTool(params);
            String id=params.getString("threadId"),turn=params.getString("turnId"),owner=store.owner(id);
            if(!java.nio.file.Files.isSameFile(files.root(owner),java.nio.file.Paths.get(params.getString("cwd"))))
                throw new IOException("ISOLATED_WORKSPACE_MISMATCH");
            boolean network=params.getBoolean("network");
            String name=params.getString("name");
            java.util.function.BooleanSupplier stop=()->destroyed||sessions.toolCancelled(id,turn);
            JSONObject env=new JSONObject();
            if(!name.isEmpty()){
                if(!network||stop.getAsBoolean()||!name.matches("[a-z][a-z0-9._-]{0,63}"))
                    throw new IOException("ISOLATED_KEY_DISABLED");
                DeviceCapabilities.Call call=new DeviceCapabilities.Call(owner,id,turn,params.getString("callId"),stop);
                env=sharedPhone.credential(call,"credential_phone_environment",new JSONObject().put("name",name));
            }
            beginFiles(owner);
            try {
                return new ShellConnection().execute(this,params.getString("channel"),params.getInt("seconds"),env,stop);
            } finally {endFiles(owner);changed();}
        }
        if(method.equals("item/tool/call")){
            if("android_battery_status".equals(params.optString("tool")))throw new java.io.IOException("TOOL_RETIRED");
            sessions.validateTool(params);String id=params.getString("threadId"),turn=params.getString("turnId"),owner=store.owner(id);
            if(DeviceCapabilities.DISCOVER.equals(params.optString("tool"))||DeviceCapabilities.EXECUTE.equals(params.optString("tool")))return deviceTool(params,owner,id,turn);
            if(store.chromeOnly(owner))throw new IOException("CHROME_ONLY");
            if(params.optString("tool").endsWith("_app_feedback")){
                try{
                    String tool=params.getString("tool");JSONObject args=params.getJSONObject("arguments");FeedbackTool.validate(tool,args);FeedbackClient client=new FeedbackClient(this);
                    if(!client.connected())return toolResult(false,new JSONObject().put("error","FEEDBACK_NOT_CONNECTED_OPEN_SETTINGS"));
                    if(tool.equals("list_app_feedback")||tool.equals("read_app_feedback"))return toolResult(true,client.invoke(tool,args,""));
                    Question q=new Question(UUID.randomUUID().toString(),id,new JSONObject().put("reason",(tool.equals("submit_app_feedback")?args.getString("title"):"피드백 #"+args.getLong("feedbackId")+"에 답변")+"\n\n"+args.getString("body")));q.approval=true;q.feedback=true;questions.put(q.key,q);changed();
                    try{JSONObject answer=q.answer.get(10,TimeUnit.MINUTES);if(!"accept".equals(answer.optString("decision"))||sessions.toolCancelled(id,turn))return toolResult(false,new JSONObject().put("error","FEEDBACK_CANCELLED"));}
                    finally{questions.remove(q.key);changed();}
                    return toolResult(true,client.invoke(tool,args,UUID.randomUUID().toString()));
                }catch(Exception e){String code=e.getMessage();if(code==null||!code.matches("[A-Z_0-9]+"))code="FEEDBACK_DELIVERY_UNCONFIRMED_DO_NOT_RETRY";return toolResult(false,new JSONObject().put("error",code));}
            }
            if(journal==null)throw new IOException("EXECUTION_JOURNAL_UNAVAILABLE");
            journal.tool(id,turn,params.getString("callId"),params.getString("tool"),false);beginFiles(owner);
            try {
                fileStatus.put(id,params.optString("tool").equals("workspace_download")?"파일 다운로드 중… · 중단 버튼으로 취소":"파일 작업 중…");changed();
                JSONObject result=files.invoke(owner,params.getString("tool"),params.getJSONObject("arguments"),()->sessions.toolCancelled(id,turn));
                journal.tool(id,turn,params.getString("callId"),params.getString("tool"),true);return toolResult(true,result);
            }catch(Exception e){String code=e.getMessage();if(code==null||!code.matches("[A-Z_0-9]+"))code="FILE_OPERATION_FAILED";return toolResult(false,new JSONObject().put("error",code));}
            finally{fileStatus.remove(id);endFiles(owner);changed();}
        }
        String thread=params.optString("threadId");
        if(!sessions.busy(thread))throw new IOException("UNKNOWN_REQUEST_SESSION");
        if(method.equals("item/tool/requestUserInput")){
            Question q=new Question(UUID.randomUUID().toString(),thread,new JSONObject(params.toString()));questions.put(q.key,q);changed();
            try{return q.answer.get(10,TimeUnit.MINUTES);}finally{questions.remove(q.key);changed();}
        }
        if(method.equals("item/commandExecution/requestApproval")||method.equals("item/fileChange/requestApproval")){
            store.owner(thread);String turn=params.optString("turnId");if(!sessions.currentTurn(thread,turn))return new JSONObject().put("decision","cancel");
            JSONObject preview=new JSONObject(params.toString());JSONArray items=sessions.items(thread);for(int i=0;i<items.length();i++){JSONObject item=items.getJSONObject(i);if(item.optString("id").equals(params.optString("itemId"))){if(!preview.has("command")&&item.has("command"))preview.put("command",item.get("command"));if(item.has("changes"))preview.put("changesPreview",item.getJSONArray("changes").toString(2));}}
            Question q=new Question(UUID.randomUUID().toString(),thread,preview);q.approval=true;questions.put(q.key,q);changed();
            try{JSONObject decision=q.answer.get(10,TimeUnit.MINUTES);return sessions.currentTurn(thread,turn)?decision:new JSONObject().put("decision","cancel");}finally{questions.remove(q.key);changed();}
        }
        throw new IOException("UNSUPPORTED_SERVER_REQUEST");
    }
    @Override public void disconnected(){
        if(sessions!=null){for(String id:sessions.activeSessions()){uncertain(id);if(lifetime!=null)lifetime.notice(id,"연결이 끊겼습니다","대화를 열어 실행 결과를 확인하세요. 요청은 자동 재전송되지 않습니다");}sessions.disconnected();}
        for(Question q:questions.values())q.answer.completeExceptionally(new IOException("CONNECTION_CLOSED"));
        loginUrl="";loginId="";changed();
    }
    @Override public void onDestroy(){closeRemote();if(sharedPhone!=null)sharedPhone.close();if(widgetUpdates!=null)widgetUpdates.close();if(floating!=null)floating.close();destroyed=true;if(androidEvents!=null)androidEvents.close();if(androidSdk!=null)androidSdk.close();listeners.clear();if(connection!=null)connection.close();worker.shutdownNow();if(lifetime!=null)lifetime.stop();if(remoteDiagnostics!=null)remoteDiagnostics.close();super.onDestroy();}
}
