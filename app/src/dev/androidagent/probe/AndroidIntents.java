package dev.androidagent.probe;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.*;
import org.json.*;

final class AndroidIntents implements IntentCapability.Platform {
    private final Context context;private final Handler main=new Handler(Looper.getMainLooper());
    private volatile WeakReference<Activity> visible=new WeakReference<>(null);private volatile String owner="",session="";
    AndroidIntents(Context context){this.context=context;}
    void visible(Activity activity,String workspace,String session,boolean visible){if(visible){this.owner=workspace;this.session=session;this.visible=new WeakReference<>(activity);}else if(this.visible.get()==activity)this.visible.clear();}
    private Intent intent(JSONObject a)throws Exception{
        String pkg=a.optString("packageName");if(a.getString("kind").equals("launch_app")){Intent launch=context.getPackageManager().getLaunchIntentForPackage(pkg);if(launch==null)throw new IOException("handler_unavailable_or_not_visible");return launch;}
        Intent intent=new Intent(a.getString("action"));if(!pkg.isEmpty())intent.setPackage(pkg);
        Uri data=a.optString("data").isEmpty()?null:Uri.parse(a.getString("data"));String mime=a.optString("mimeType");intent.setDataAndType(data,mime.isEmpty()?null:mime);
        JSONArray cats=a.optJSONArray("categories");if(cats!=null)for(int i=0;i<cats.length();i++)intent.addCategory(cats.getString(i));
        JSONObject extras=a.optJSONObject("extras");if(extras!=null){java.util.Iterator<String> keys=extras.keys();while(keys.hasNext()){String key=keys.next();JSONObject e=extras.getJSONObject(key);switch(e.getString("type")){
            case "string":intent.putExtra(key,e.getString("value"));break;case "boolean":intent.putExtra(key,e.getBoolean("value"));break;case "int":intent.putExtra(key,e.getInt("value"));break;case "long":intent.putExtra(key,e.getLong("value"));break;case "double":intent.putExtra(key,e.getDouble("value"));break;case "string_array":JSONArray values=e.getJSONArray("value");String[] strings=new String[values.length()];for(int i=0;i<strings.length;i++)strings[i]=values.getString(i);intent.putExtra(key,strings);break;
        }}}
        return intent;
    }
    void dispatchActivity(Activity activity,JSONObject args)throws Exception{
        Intent target=intent(args);
        if(!args.has("packageName"))target=Intent.createChooser(target,"사용할 앱");
        activity.startActivity(target);
    }
    public JSONArray candidates(JSONObject args)throws Exception{JSONArray out=new JSONArray();try{for(ResolveInfo r:context.getPackageManager().queryIntentActivities(intent(args),PackageManager.MATCH_DEFAULT_ONLY)){if(r.activityInfo!=null&&r.activityInfo.exported){out.put(new JSONObject().put("packageName",r.activityInfo.packageName));if(out.length()>=20)break;}}}catch(IOException missing){}return out;}
    public JSONObject launch(DeviceCapabilities.Call call,JSONObject args,boolean userAction)throws Exception{
        CompletableFuture<JSONObject> result=new CompletableFuture<>();main.post(()->{try{Activity activity=visible.get();PowerManager power=context.getSystemService(PowerManager.class);KeyguardManager keyguard=context.getSystemService(KeyguardManager.class);
            if(result.isCancelled()||call.cancelled.getAsBoolean()){result.complete(new JSONObject().put("status","cancelled"));return;}
            if(activity==null||activity.isFinishing()||activity.isDestroyed()||!power.isInteractive()||keyguard.isKeyguardLocked()||!owner.equals(call.workspace)||!session.equals(call.session)||(!userAction&&!activity.hasWindowFocus())){result.complete(new JSONObject().put("status","user_action_required").put("error","background_launch_requires_user_action"));return;}
            try{dispatchActivity(activity,args);result.complete(new JSONObject().put("status","dispatched").put("outcome","dispatched").put("verification","dispatch_only"));}catch(ActivityNotFoundException missing){throw new IOException("handler_unavailable_or_not_visible");}
        }catch(Exception e){result.completeExceptionally(e);}});
        // Main-thread dispatch is short; never wait here for Android UI or a human approval.
        try{return result.get(3,TimeUnit.SECONDS);}catch(ExecutionException e){if(e.getCause() instanceof Exception)throw (Exception)e.getCause();throw new IOException("dispatch_failed");}catch(TimeoutException timeout){result.cancel(false);throw new IOException("outcome_unknown");}
    }
}
