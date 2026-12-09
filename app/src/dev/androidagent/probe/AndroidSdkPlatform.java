package dev.androidagent.probe;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.*;
import android.os.*;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.json.*;

/** Android lifetimes/permissions; called by the shared SDK bridge, not app-specific tools. */
final class AndroidSdkPlatform implements AndroidSdk.Platform {
    private final Context context;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Function<DeviceCapabilities.Call,DeviceCapabilities.Call> retain;
    private WeakReference<Activity> visible=new WeakReference<>(null);
    private String owner="",session="";
    private final Map<Integer,PermissionRequest> permissions=new HashMap<>();
    private final Map<Integer,ActivityRequest> activities=new HashMap<>();
    private static final class ActivityRequest {
        final String id;final NativeJobs jobs;final AndroidSdk.Encoder encoder;final boolean consent;
        ActivityRequest(String id,NativeJobs jobs,AndroidSdk.Encoder encoder,boolean consent){this.id=id;this.jobs=jobs;this.encoder=encoder;this.consent=consent;}
    }
    private static final class PermissionRequest {
        final String id;final JSONArray names;final NativeJobs jobs;
        PermissionRequest(String id,JSONArray names,NativeJobs jobs){this.id=id;this.names=names;this.jobs=jobs;}
    }
    AndroidSdkPlatform(Context context,Function<DeviceCapabilities.Call,DeviceCapabilities.Call> retain){this.context=context.getApplicationContext();this.retain=retain;}
    private synchronized int nextUiCode()throws IOException{
        android.content.SharedPreferences prefs=context.getSharedPreferences("native-ui-requests",0);int code=prefs.getInt("next",20000);
        if(code>=65535)throw new IOException("ANDROID_UI_REQUEST_CODE_LIMIT");
        if(!prefs.edit().putInt("next",code+1).commit())throw new IOException("ANDROID_UI_REQUEST_STORE_FAILED");
        return code; // Never reuse a code after process death: a late OS result cannot reach a new job.
    }
    public Object context(){return context;}
    public Executor executor(){return task->main.post(task);}
    public DeviceCapabilities.Call retain(DeviceCapabilities.Call call){return retain.apply(call);}
    public JSONObject environment()throws Exception{return new JSONObject().put("androidApi",Build.VERSION.SDK_INT).put("targetSdk",context.getApplicationInfo().targetSdkVersion).put("packageName",context.getPackageName()).put("callbackInterfacesOnly",true).put("objectsSurviveProcessRestart",false);}
    synchronized void visible(Activity activity,String owner,String session,boolean show){if(show){visible=new WeakReference<>(activity);this.owner=owner;this.session=session;}else if(visible.get()==activity)visible.clear();}
    private synchronized Activity activity(DeviceCapabilities.Call c){Activity a=visible.get();PowerManager power=context.getSystemService(PowerManager.class);KeyguardManager keyguard=context.getSystemService(KeyguardManager.class);return a!=null&&!a.isFinishing()&&!a.isDestroyed()&&a.hasWindowFocus()&&power.isInteractive()&&!keyguard.isKeyguardLocked()&&owner.equals(c.workspace)&&session.equals(c.session)?a:null;}
    public Object onMain(NativeJobs jobs,String id,NativeJobs.Work work)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper()){if(!jobs.active(id))throw new IOException("CANCELLED");return work.run(id);}
        CompletableFuture<Object> future=new CompletableFuture<>();Runnable action=()->{if(future.isCancelled()||!jobs.active(id)){future.cancel(false);return;}try{future.complete(work.run(id));}catch(Throwable e){future.completeExceptionally(e);}};
        jobs.onCleanup(id,()->{future.cancel(false);main.removeCallbacks(action);});main.post(action);
        try{return future.get(30,TimeUnit.SECONDS);}catch(ExecutionException e){Throwable cause=e.getCause();if(cause instanceof Exception)throw (Exception)cause;throw new IOException("ANDROID_MAIN_CALL_FAILED");}catch(TimeoutException e){future.cancel(false);main.removeCallbacks(action);throw new IOException("ANDROID_MAIN_TIMEOUT");}
    }
    public JSONObject permissions(JSONArray names)throws Exception{
        PackageInfo info=context.getPackageManager().getPackageInfo(context.getPackageName(),PackageManager.GET_PERMISSIONS);
        Set<String> declared=new HashSet<>(Arrays.asList(info.requestedPermissions==null?new String[0]:info.requestedPermissions));JSONArray rows=new JSONArray();
        for(int i=0;i<names.length();i++){
            String name=names.getString(i);boolean exists=true,dangerous=false;
            try{PermissionInfo permission=context.getPackageManager().getPermissionInfo(name,0);dangerous=(permission.protectionLevel&PermissionInfo.PROTECTION_MASK_BASE)==PermissionInfo.PROTECTION_DANGEROUS;}
            catch(PackageManager.NameNotFoundException e){exists=false;}
            rows.put(new JSONObject().put("permission",name).put("declared",declared.contains(name)).put("available",exists).put("granted",exists&&context.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED).put("runtimeRequestable",exists&&declared.contains(name)&&dangerous));
        }
        return new JSONObject().put("status","read").put("permissions",rows).put("note","Runtime grant is not a guarantee of background access, enabled hardware, a system role, or special access.");
    }
    public JSONObject requestPermissions(DeviceCapabilities.Call c,JSONArray names,NativeJobs jobs)throws Exception{
        JSONObject snapshot=permissions(names);JSONArray rows=snapshot.getJSONArray("permissions");ArrayList<String> missing=new ArrayList<>();
        for(int i=0;i<rows.length();i++){
            JSONObject r=rows.getJSONObject(i);if(r.getBoolean("granted"))continue;
            if(!r.getBoolean("declared"))return new JSONObject().put("status","ready").put("permissionState","not_declared").put("permissions",rows);
            if(!r.getBoolean("runtimeRequestable"))return new JSONObject().put("status","ready").put("permissionState","special_access_or_unavailable").put("permissions",rows);
            missing.add(r.getString("permission"));
        }
        if(missing.isEmpty())return snapshot.put("permissionState","granted");
        if(activity(c)==null)return new JSONObject().put("status","user_action_required").put("error","permission_request_needs_visible_activity");
        synchronized(permissions){if(!permissions.isEmpty())return new JSONObject().put("status","ready").put("permissionState","request_in_progress");}
        String id=jobs.create(c,"permissions",120000);int request;
        try{request=nextUiCode();}catch(Exception e){jobs.fail(id,NativeJobs.error(e));throw e;}
        synchronized(permissions){permissions.put(request,new PermissionRequest(id,names,jobs));}
        final int code=request;jobs.onCleanup(id,()->{synchronized(permissions){permissions.remove(code);}});
        main.post(()->{try{if(!jobs.active(id))return;Activity a=activity(c);if(a==null){jobs.fail(id,"ANDROID_VISIBLE_ACTIVITY_REQUIRED");return;}a.requestPermissions(missing.toArray(new String[0]),code);}catch(Exception e){jobs.fail(id,NativeJobs.error(e));}});
        return new JSONObject().put("status","ready").put("jobId",id).put("verification","permission_prompt_requested");
    }
    void permissionResult(Activity activity,int request){
        PermissionRequest r;synchronized(permissions){r=permissions.remove(request);}if(r==null)return;
        try{JSONObject outcome=permissions(r.names);JSONArray rows=outcome.getJSONArray("permissions");boolean all=true;
            for(int i=0;i<rows.length();i++){JSONObject p=rows.getJSONObject(i);boolean granted=p.getBoolean("granted");all&=granted;p.put("canExplainAndRequestAgain",!granted&&activity.shouldShowRequestPermissionRationale(p.getString("permission")));}
            r.jobs.complete(r.id,outcome.put("permissionState",all?"granted":"denied"));
        }catch(Exception e){r.jobs.fail(r.id,NativeJobs.error(e));}
    }
    public JSONObject startActivity(DeviceCapabilities.Call c,Object value,long timeoutMs,NativeJobs jobs,AndroidSdk.Encoder encoder)throws Exception{
        return startActivity(c,value,timeoutMs,jobs,encoder,false);
    }
    JSONObject startConsent(DeviceCapabilities.Call c,Object value,long timeoutMs,NativeJobs jobs,AndroidSdk.Encoder encoder)throws Exception{
        return startActivity(c,value,timeoutMs,jobs,encoder,true);
    }
    private JSONObject startActivity(DeviceCapabilities.Call c,Object value,long timeoutMs,NativeJobs jobs,AndroidSdk.Encoder encoder,boolean consent)throws Exception{
        if(!(value instanceof Intent))throw new IOException("ANDROID_INTENT_REQUIRED");
        if(activity(c)==null)return new JSONObject().put("status","user_action_required").put("error","activity_result_needs_visible_activity");
        Intent intent=new Intent((Intent)value);
        if((intent.getFlags()&Intent.FLAG_ACTIVITY_NEW_TASK)!=0)throw new IOException("ANDROID_RESULT_NEW_TASK_UNSUPPORTED");
        String id=jobs.create(c,"activity_result",timeoutMs);int request;
        try{request=nextUiCode();}catch(Exception e){jobs.fail(id,NativeJobs.error(e));throw e;}
        synchronized(activities){if(activities.size()>=8){jobs.fail(id,"ANDROID_ACTIVITY_REQUEST_LIMIT");return new JSONObject().put("status","ready").put("jobId",id);}activities.put(request,new ActivityRequest(id,jobs,encoder,consent));}
        final int code=request;jobs.onCleanup(id,()->{synchronized(activities){activities.remove(code);}});
        main.post(()->{try{if(!jobs.active(id))return;Activity a=activity(c);if(a==null){jobs.fail(id,"ANDROID_VISIBLE_ACTIVITY_REQUIRED");return;}a.startActivityForResult(intent,code);}catch(Exception e){jobs.fail(id,NativeJobs.error(e));}});
        return new JSONObject().put("status","ready").put("jobId",id).put("verification","activity_result_pending");
    }
    void activityResult(int request,int result,Intent data){
        ActivityRequest r;synchronized(activities){r=activities.remove(request);}if(r==null||!r.jobs.active(r.id))return;
        try{r.jobs.complete(r.id,new JSONObject().put("resultCode",result).put("cancelled",result==Activity.RESULT_CANCELED).put("data",r.encoder.encode(r.id,r.consent&&result!=Activity.RESULT_OK?null:data)));}catch(Exception e){r.jobs.fail(r.id,NativeJobs.error(e));}
    }
}
