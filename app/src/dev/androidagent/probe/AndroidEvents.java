package dev.androidagent.probe;
import android.app.job.*;
import android.content.*;
import android.database.ContentObserver;
import android.hardware.*;
import android.net.Uri;
import android.os.*;
import java.io.IOException;
import java.util.*;
import org.json.*;

/** Explicit registrations, bounded in-memory event delivery, and persisted one-shot SDK schedules. */
final class AndroidEvents implements DeviceCapabilities.Backend,AutoCloseable {
    private final Context context;final NativeLedger ledger;private final AndroidSdkPlatform platform;private final AndroidSdk sdk;private final PermissionPolicy policy;
    private final Handler main=new Handler(Looper.getMainLooper());private boolean closed;
    private final java.util.Set<String> granted=new java.util.HashSet<>();
    private void checkPermissions()throws Exception{java.util.Set<String> next=grantedPermissions();if(!next.containsAll(granted)){ledger.cancelAll("ANDROID_PERMISSION_REVOKED");sdk.jobs.cancelAll("ANDROID_PERMISSION_REVOKED");}granted.clear();granted.addAll(next);}
    private java.util.Set<String> grantedPermissions()throws Exception{java.util.Set<String> values=new java.util.HashSet<>();android.content.pm.PackageInfo info=context.getPackageManager().getPackageInfo(context.getPackageName(),android.content.pm.PackageManager.GET_PERMISSIONS);if(info.requestedPermissions!=null)for(String name:info.requestedPermissions)if(context.checkSelfPermission(name)==android.content.pm.PackageManager.PERMISSION_GRANTED)values.add(name);return values;}
    private final Runnable sweep=new Runnable(){public void run(){if(closed)return;try{checkPermissions();ledger.sweep();}catch(Exception ignored){}main.postDelayed(this,1000);}};
    AndroidEvents(Context context,NativeLedger ledger,AndroidSdkPlatform platform,AndroidSdk sdk,PermissionPolicy policy)throws Exception{this.context=context;this.ledger=ledger;this.platform=platform;this.sdk=sdk;this.policy=policy;
        JSONArray saved=ledger.all();for(int i=0;i<saved.length();i++){JSONObject row=saved.getJSONObject(i);if(row.optString("state").equals("scheduled")){int code=row.getJSONObject("configuration").getInt("schedulerId");ledger.attach(row.getString("id"),()->context.getSystemService(JobScheduler.class).cancel(code));}}
        granted.addAll(grantedPermissions());main.post(sweep);}
    public String id(){return "android.events";}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception{return new JSONObject().put("version",1).put("status","ready").put("operations",new JSONArray()
        .put(NativeContract.operation("subscribe","kind=content/broadcast/sensor/service. configuration: service {package,class,action?} binds an explicit public service and emits connection/binder handles; use only documented protocols. content {uri,descendants?}; broadcast {actions:[publicAction],senderPermission?}; sensor {type,samplingUs?}. Explicit lifetime 1 second to 24 hours; payloads capped at 64 events.","kind:string","configuration:object","lifetimeMs:integer"))
        .put(NativeContract.operation("poll","Read cursor events. gap=true means buffer overflow; registration_lost requires explicit new subscription after restart.","id:string","after:integer"))
        .put(NativeContract.operation("list","List this session's subscriptions and schedules."))
        .put(NativeContract.operation("cancel","Unregister or cancel a subscription/schedule; native effects are not rolled back.","id:string"))
        .put(NativeContract.operation("schedule","Schedule one self-contained android.sdk command via JobScheduler. at is UTC epoch millis, expiresAt bounds late execution. No object refs, callbacks or UI. Requires agent background mode. OS may delay/drop execution; no exact alarms.","at:integer","expiresAt:integer","command:object")))
        .put("background",new JSONObject().put("agentEnabled",AgentLifetime.enabled(context)).put("exactTiming",false).put("wakeGuarantee",false).put("sensorBackgroundPermission",false).put("registrationAutoRestore",false).put("scheduleAutoRetry",false));}
    public JSONObject execute(DeviceCapabilities.Call call,String op,JSONObject a)throws Exception{
        NativeContract.check(describe(call),op,a);
        if(op.equals("list"))return new JSONObject().put("status","read").put("resources",ledger.list(call));
        if(op.equals("poll"))return ledger.poll(call,a.getString("id"),a.getLong("after"));
        if(op.equals("cancel"))return ledger.cancel(call,a.getString("id"));
        DeviceCapabilities.Call c=platform.retain(call);
        if(op.equals("schedule")){
            long now=System.currentTimeMillis(),at=a.getLong("at"),expires=a.getLong("expiresAt");if(at<now+1000||at>now+30L*86400000||expires<=at||expires>at+86400000)throw new IOException("SCHEDULE_TIME_RANGE");if(!AgentLifetime.enabled(context))throw new IOException("AGENT_BACKGROUND_DISABLED");
            JSONObject command=a.getJSONObject("command");validateSchedule(command,0);final long revision=policy.revision();int code=nextCode();JSONObject config=new JSONObject(a.toString()).put("revision",revision).put("schedulerId",code);
            DeviceCapabilities.Call durable=new DeviceCapabilities.Call(c.workspace,c.session,c.turn,c.id,()->!AgentLifetime.enabled(context)||policy.revision()!=revision);
            String id=ledger.create(durable,"schedule",expires,config);
            try{ // ID is retained in JobScheduler extras; ledger identity is a UUID.
                PersistableBundle extras=new PersistableBundle();extras.putString("resource",id);JobInfo info=new JobInfo.Builder(code,new ComponentName(context,NativeScheduleService.class)).setMinimumLatency(at-now).setPersisted(true).setExtras(extras).build();
                if(context.getSystemService(JobScheduler.class).schedule(info)!=JobScheduler.RESULT_SUCCESS)throw new IOException("SCHEDULE_REJECTED");ledger.attach(id,()->context.getSystemService(JobScheduler.class).cancel(code));
            }catch(Exception e){ledger.finish(id,"failed",NativeJobs.error(e));throw e;}return new JSONObject().put("status","ready").put("resourceId",id).put("verification","scheduled_not_executed");
        }
        String kind=a.getString("kind");JSONObject config=a.getJSONObject("configuration");long ttl=a.getLong("lifetimeMs");if(ttl<1000||ttl>86400000)throw new IOException("SUBSCRIPTION_LIFETIME_RANGE");String id=ledger.create(c,kind,System.currentTimeMillis()+ttl,config);
        try{register(c,id,kind,config);}catch(Exception e){ledger.finish(id,"failed",NativeJobs.error(e));throw e;}
        return new JSONObject().put("status","ready").put("resourceId",id).put("verification","registered_not_observed");
    }
    static void validateSchedule(Object value,int depth)throws Exception{
        if(depth>16)throw new IOException("SCHEDULE_COMMAND_DEPTH");if(value instanceof JSONObject){JSONObject o=(JSONObject)value;if(o.has("$ref")||o.optString("action").equals("callback")||o.optBoolean("mainThread"))throw new IOException("SCHEDULE_REQUIRES_SELF_CONTAINED_COMMAND");for(Iterator<String> i=o.keys();i.hasNext();)validateSchedule(o.get(i.next()),depth+1);}else if(value instanceof JSONArray){JSONArray a=(JSONArray)value;for(int i=0;i<a.length();i++)validateSchedule(a.get(i),depth+1);}
    }
    private synchronized int nextCode()throws IOException{SharedPreferences p=context.getSharedPreferences("native-scheduler",0);int code=p.getInt("next",1000);if(code==Integer.MAX_VALUE||!p.edit().putInt("next",code+1).commit())throw new IOException("SCHEDULE_ID_STORE_FAILED");return code;}
    private void register(DeviceCapabilities.Call c,String id,String kind,JSONObject a)throws Exception{
        if(kind.equals("content")){SkillStore.keys(a,"uri","descendants");Uri uri=AndroidData.uri(a.getString("uri"));ContentObserver observer=new ContentObserver(main){public void onChange(boolean self,Uri changed){try{ledger.emit(id,new JSONObject().put("selfChange",self).put("uri",changed==null?JSONObject.NULL:changed.toString()));}catch(Exception ignored){}}};context.getContentResolver().registerContentObserver(uri,a.optBoolean("descendants"),observer);ledger.attach(id,()->context.getContentResolver().unregisterContentObserver(observer));return;}
        if(kind.equals("broadcast")){SkillStore.keys(a,"actions","senderPermission");String[] actions=NativeContract.strings(a.getJSONArray("actions"),16);if(actions.length==0)throw new IOException("BROADCAST_ACTION_REQUIRED");IntentFilter filter=new IntentFilter();for(String action:actions){if(action.isEmpty())throw new IOException("BROADCAST_ACTION_REQUIRED");filter.addAction(action);}BroadcastReceiver receiver=new BroadcastReceiver(){public void onReceive(Context c,Intent intent){try{ledger.emit(id,new JSONObject().put("action",intent.getAction()).put("data",intent.getDataString()==null?JSONObject.NULL:intent.getDataString()).put("extras",extras(intent.getExtras())).put("verification","untrusted_broadcast_not_task_completion"));}catch(Exception e){try{ledger.finish(id,"failed",NativeJobs.error(e));}catch(Exception ignored){}}}};if(Build.VERSION.SDK_INT>=33)context.registerReceiver(receiver,filter,a.optString("senderPermission",null),main,Context.RECEIVER_EXPORTED);else context.registerReceiver(receiver,filter,a.optString("senderPermission",null),main);ledger.attach(id,()->context.unregisterReceiver(receiver));return;}
        if(kind.equals("sensor")){SkillStore.keys(a,"type","samplingUs");int type=NativeContract.integer(a,"type",-1,1,100000),rate=NativeContract.integer(a,"samplingUs",200000,20000,10000000);SensorManager manager=context.getSystemService(SensorManager.class);Sensor sensor=manager.getDefaultSensor(type);if(sensor==null)throw new IOException("SENSOR_UNAVAILABLE");SensorEventListener listener=new SensorEventListener(){public void onAccuracyChanged(Sensor s,int accuracy){}public void onSensorChanged(SensorEvent e){try{JSONArray values=new JSONArray();for(int i=0;i<Math.min(e.values.length,32);i++)values.put(Float.isFinite(e.values[i])?e.values[i]:JSONObject.NULL);ledger.emit(id,new JSONObject().put("sensorType",e.sensor.getType()).put("timestampNanos",Long.toString(e.timestamp)).put("accuracy",e.accuracy).put("values",values));}catch(Exception ignored){}}};if(!manager.registerListener(listener,sensor,rate,main))throw new IOException("SENSOR_REGISTRATION_FAILED");ledger.attach(id,()->manager.unregisterListener(listener));return;}
        if(kind.equals("service")){
            SkillStore.keys(a,"package","class","action");Intent intent=new Intent().setComponent(new ComponentName(a.getString("package"),a.getString("class")));if(a.has("action"))intent.setAction(a.getString("action"));
            ServiceConnection connection=new ServiceConnection(){
                private IBinder binder;
                public void onServiceConnected(ComponentName name,IBinder value){try{JSONObject row=ledger.internal(id);if(row==null||!row.optString("state").equals("active"))return;binder=value;Object reference=sdk.reference(c,value);ledger.attach(id,()->sdk.forget(c,value));ledger.emit(id,new JSONObject().put("connection","connected").put("component",name.flattenToString()).put("binder",reference).put("verification","bound_only_protocol_not_inferred"));}catch(Exception error){try{ledger.finish(id,"failed",NativeJobs.error(error));}catch(Exception ignored){}}}
                public void onServiceDisconnected(ComponentName name){if(binder!=null)sdk.forget(c,binder);try{ledger.emit(id,new JSONObject().put("connection","disconnected"));}catch(Exception ignored){}}
                public void onBindingDied(ComponentName name){try{ledger.finish(id,"failed","SERVICE_BINDING_DIED");}catch(Exception ignored){}}
                public void onNullBinding(ComponentName name){try{ledger.finish(id,"failed","SERVICE_NULL_BINDING");}catch(Exception ignored){}}
            };
            if(!context.bindService(intent,connection,Context.BIND_AUTO_CREATE))throw new IOException("PUBLIC_SERVICE_UNAVAILABLE");ledger.attach(id,()->context.unbindService(connection));return;
        }
        throw new IOException("SUBSCRIPTION_KIND_UNSUPPORTED");
    }
    private static JSONObject extras(Bundle b)throws Exception{JSONObject out=new JSONObject();if(b==null)return out;int count=0;for(String key:b.keySet()){if(count++>=32)break;Object v=b.get(key);if(v instanceof String||v instanceof Number||v instanceof Boolean){String s=String.valueOf(v);if(s.length()<=1024)out.put(key,v);} }return out;}
    void runScheduled(String id,java.util.function.Consumer<Boolean> done){
        try{JSONObject r=ledger.internal(id);if(r==null||!r.optString("state").equals("scheduled")){done.accept(false);return;}JSONObject config=r.getJSONObject("configuration");if(!AgentLifetime.enabled(context)||config.getLong("revision")!=policy.revision()){ledger.finish(id,"cancelled","SCHEDULE_POLICY_CHANGED");done.accept(false);return;}
            if(!ledger.claim(id,System.currentTimeMillis())){done.accept(r.getLong("expiresAt")>System.currentTimeMillis());return;}
            DeviceCapabilities.Call c=platform.retain(new DeviceCapabilities.Call(r.getString("workspace"),r.getString("session"),"schedule-"+id,id,()->closed));
            JSONObject result=sdk.execute(c,"submit",new JSONObject().put("command",config.getJSONObject("command")));String job=result.getString("jobId");ledger.job(id,job);ledger.attach(id,()->{try{sdk.jobs.cancel(c,job);}catch(Exception ignored){}});
            Runnable poll=new Runnable(){public void run(){try{JSONObject current=ledger.internal(id);if(closed||current==null||!current.optString("state").equals("attempting")){done.accept(false);return;}JSONObject status=sdk.jobs.status(c,job);if(status.optString("state").equals("pending")){main.postDelayed(this,500);return;}ledger.finish(id,status.getString("state"),status.optString("error",null));done.accept(false);}catch(Exception e){try{ledger.finish(id,"outcome_unknown",NativeJobs.error(e));}catch(Exception ignored){}done.accept(false);}}};main.post(poll);
        }catch(Exception e){try{ledger.finish(id,"outcome_unknown",NativeJobs.error(e));}catch(Exception ignored){}done.accept(false);}
    }
    void stopScheduled(String id){try{JSONObject r=ledger.internal(id);if(r!=null&&r.optString("state").equals("attempting"))ledger.finish(id,"outcome_unknown","OS_STOPPED_JOB");}catch(Exception ignored){}}
    public void close(){closed=true;main.removeCallbacks(sweep);ledger.close();}
}
