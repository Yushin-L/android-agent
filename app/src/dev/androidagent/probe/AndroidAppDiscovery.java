package dev.androidagent.probe;

import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.Build;
import org.json.*;

/** Observes PackageManager only. Does not bind services, query provider data or launch screens. */
public final class AndroidAppDiscovery implements AppDiscovery.Gateway {
    private final Context context;private final PackageManager pm;
    public AndroidAppDiscovery(Context context){this.context=context;pm=context.getPackageManager();}
    private String label(ApplicationInfo a){String value=String.valueOf(pm.getApplicationLabel(a));return value.substring(0,Math.min(value.length(),200));}
    private JSONObject app(ApplicationInfo a)throws Exception{return new JSONObject().put("packageName",a.packageName).put("label",label(a)).put("enabled",a.enabled).put("systemApp",(a.flags&ApplicationInfo.FLAG_SYSTEM)!=0);}
    public JSONArray apps()throws Exception{JSONArray result=new JSONArray();for(ApplicationInfo a:pm.getInstalledApplications(0))result.put(app(a));return result;}
    private JSONObject permission(String name)throws Exception{return new JSONObject().put("name",name==null?JSONObject.NULL:name).put("heldByAgent",name==null||context.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED);}
    private JSONObject component(ComponentInfo item,String type,String perm)throws Exception{return new JSONObject().put("name",item.name).put("type",type).put("exported",item.exported).put("enabled",item.enabled&&item.applicationInfo.enabled).put("permission",permission(perm)).put("contractKnown",false);}
    public JSONObject inspect(String name)throws Exception{
        PackageInfo p;try{p=pm.getPackageInfo(name,PackageManager.GET_ACTIVITIES|PackageManager.GET_SERVICES|PackageManager.GET_RECEIVERS|PackageManager.GET_PROVIDERS);}catch(PackageManager.NameNotFoundException absent){return new JSONObject().put("packageName",name).put("visibility","not_visible_or_not_installed");}
        JSONObject result=app(p.applicationInfo).put("visibility","observed").put("versionName",p.versionName==null?JSONObject.NULL:p.versionName).put("versionCode",p.getLongVersionCode());
        JSONArray components=new JSONArray();int total=0;
        for(ActivityInfo[] group:new ActivityInfo[][]{p.activities,p.receivers})if(group!=null)for(ActivityInfo a:group)if(a.exported){total++;if(components.length()<100)components.put(component(a,group==p.activities?"activity":"receiver",a.permission));}
        if(p.services!=null)for(ServiceInfo s:p.services)if(s.exported){total++;if(components.length()<100)components.put(component(s,"service",s.permission));}
        if(p.providers!=null)for(ProviderInfo provider:p.providers)if(provider.exported){total++;if(components.length()<100)components.put(component(provider,"provider",null).put("authority",provider.authority).put("readPermission",permission(provider.readPermission)).put("writePermission",permission(provider.writePermission)).put("pathPermissionsMayApply",provider.pathPermissions!=null&&provider.pathPermissions.length>0).put("uriSchemaKnown",false));}
        return result.put("exportedComponents",components).put("mayBeTruncated",total>100).put("manifestIntentFiltersEnumerated",false);
    }
    public JSONArray resolve(JSONObject a)throws Exception{
        Intent intent=new Intent(a.getString("action"));if(a.has("category"))intent.addCategory(a.getString("category"));if(a.has("packageName"))intent.setPackage(a.getString("packageName"));
        Uri data=a.has("data")?Uri.parse(a.getString("data")):null;String type=a.optString("mimeType",null);if(data!=null||type!=null)intent.setDataAndType(data,type);
        JSONArray out=new JSONArray();for(ResolveInfo r:pm.queryIntentActivities(intent,0))if(r.activityInfo!=null&&r.activityInfo.exported)out.put(component(r.activityInfo,"activity",r.activityInfo.permission).put("packageName",r.activityInfo.packageName));
        for(ResolveInfo r:pm.queryIntentServices(intent,0))if(r.serviceInfo!=null&&r.serviceInfo.exported)out.put(component(r.serviceInfo,"service",r.serviceInfo.permission).put("packageName",r.serviceInfo.packageName));
        for(ResolveInfo r:pm.queryBroadcastReceivers(intent,0))if(r.activityInfo!=null&&r.activityInfo.exported)out.put(component(r.activityInfo,"receiver",r.activityInfo.permission).put("packageName",r.activityInfo.packageName));return out;
    }
    public JSONObject platform()throws Exception{
        boolean service=false;try{service=Build.VERSION.SDK_INT>=36&&context.getSystemService("app_function")!=null;}catch(RuntimeException ignored){}
        boolean permission=context.checkSelfPermission("android.permission.EXECUTE_APP_FUNCTIONS")==PackageManager.PERMISSION_GRANTED;
        return new JSONObject().put("androidApi",Build.VERSION.SDK_INT).put("appFunctions",new JSONObject().put("serviceObserved",service).put("executePermissionHeld",permission).put("schemaDiscoveryImplemented",false).put("executionImplemented",false).put("status",Build.VERSION.SDK_INT<36?"os_not_supported":!service?"service_not_observed":!permission?"permission_not_granted":"adapter_not_implemented"));
    }
}
