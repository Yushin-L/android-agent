package dev.androidagent.probe;

import java.io.IOException;
import java.net.URI;
import java.util.*;
import org.json.*;

/** Documented Activity contracts only; neither a broadcast/service bridge nor arbitrary Intent parsing. */
public final class IntentCapability implements DeviceCapabilities.Backend {
    public interface Platform {JSONArray candidates(JSONObject args)throws Exception;JSONObject launch(DeviceCapabilities.Call c,JSONObject args,boolean userAction)throws Exception;}
    private final ExecutionRequests requests;private final Platform platform;
    public IntentCapability(ExecutionRequests requests,Platform platform){this.requests=requests;this.platform=platform;}
    public String id(){return "device.intents";}
    private static JSONObject field(String type)throws Exception{return new JSONObject().put("type",type);}
    private static JSONObject op(String name,JSONObject props,String... required)throws Exception{return new JSONObject().put("name",name).put("inputSchema",new JSONObject().put("type","object").put("properties",props).put("required",new JSONArray(Arrays.asList(required))).put("additionalProperties",false));}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception{return new JSONObject().put("status","ready").put("version",1).put("instructions","Use official Activity documentation. prepare does not launch or prove permissions. execute is one-shot and may return approval_required/user_action_required: the user continues in the app, then read receipt; never rerun the whole script. dispatched only means startActivity returned, not task completion. No background-only data CRUD, arbitrary components, services, broadcasts, file/content URI grants, or raw intent:// parsing.")
        .put("operations",new JSONArray().put(op("prepare",new JSONObject().put("kind",field("string").put("enum",new JSONArray().put("launch_app").put("start_activity"))).put("packageName",field("string")).put("action",field("string")).put("data",field("string")).put("mimeType",field("string")).put("categories",field("array").put("items",field("string"))).put("extras",field("object").put("description","Up to 16 names mapped to {type: string|boolean|int|long|double|string_array, value: ...}; 16 KiB total. No URI permissions.")),"kind"))
        .put(op("execute",new JSONObject().put("requestId",field("string")),"requestId")).put(op("receipt",new JSONObject().put("requestId",field("string")),"requestId")));}
    public static JSONObject validate(JSONObject a)throws Exception{
        for(Iterator<String> i=a.keys();i.hasNext();)if(!Arrays.asList("kind","packageName","action","data","mimeType","categories","extras").contains(i.next()))throw new IOException("INVALID_INTENT_ARGUMENTS");
        if(a.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384)throw new IOException("INTENT_SIZE_LIMIT");
        for(String key:Arrays.asList("kind","packageName","action","data","mimeType"))if(a.has(key)&&!(a.opt(key) instanceof String))throw new IOException("INVALID_INTENT_ARGUMENTS");
        String kind=a.optString("kind"),pkg=a.optString("packageName"),action=a.optString("action"),data=a.optString("data");
        if(!pkg.isEmpty()&&(!pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")||pkg.length()>255))throw new IOException("INVALID_PACKAGE_NAME");
        if(kind.equals("launch_app")){if(pkg.isEmpty()||a.length()!=2)throw new IOException("INVALID_INTENT_ARGUMENTS");return new JSONObject(a.toString());}
        if(!kind.equals("start_activity"))throw new IOException("OPERATION_UNSUPPORTED");
        if(action.isEmpty()||action.length()>255||!action.matches("[A-Za-z0-9_.]+"))throw new IOException("INVALID_INTENT_ACTION");
        if(!data.isEmpty()){URI uri=new URI(data);String scheme=uri.getScheme();if(scheme==null||Arrays.asList("intent","file","content","javascript","data").contains(scheme.toLowerCase(Locale.ROOT))||uri.getUserInfo()!=null||data.length()>4096)throw new IOException("UNSUPPORTED_INTENT_URI");}
        String mime=a.optString("mimeType");if(!mime.isEmpty()&&!mime.matches("[A-Za-z0-9!#$&^_.+*-]+/[A-Za-z0-9!#$&^_.+*-]+"))throw new IOException("INVALID_MIME_TYPE");
        JSONArray categories=a.optJSONArray("categories");if(a.has("categories")&&categories==null||categories!=null&&categories.length()>8)throw new IOException("INVALID_INTENT_CATEGORIES");
        if(categories!=null)for(int i=0;i<categories.length();i++)if(!(categories.opt(i) instanceof String)||!categories.getString(i).matches("[A-Za-z0-9_.]{1,255}"))throw new IOException("INVALID_INTENT_CATEGORIES");
        JSONObject extras=a.optJSONObject("extras");if(a.has("extras")&&extras==null||extras!=null&&extras.length()>16)throw new IOException("INVALID_INTENT_EXTRAS");
        if(extras!=null)for(Iterator<String> keys=extras.keys();keys.hasNext();){String key=keys.next();if(key.length()>255||!key.matches("[A-Za-z0-9_.]+"))throw new IOException("INVALID_INTENT_EXTRAS");JSONObject e=extras.optJSONObject(key);if(e==null||e.length()!=2||!(e.opt("type") instanceof String)||!e.has("value"))throw new IOException("INVALID_INTENT_EXTRAS");String type=e.getString("type");Object value=e.get("value");boolean valid=false;
            if(type.equals("string"))valid=value instanceof String;
            else if(type.equals("boolean"))valid=value instanceof Boolean;
            else if(type.equals("int")||type.equals("long")){valid=value instanceof Integer||value instanceof Long;if(valid&&type.equals("int")){long n=((Number)value).longValue();valid=n>=Integer.MIN_VALUE&&n<=Integer.MAX_VALUE;}}
            else if(type.equals("double"))valid=value instanceof Number&&Double.isFinite(((Number)value).doubleValue());
            else if(type.equals("string_array")&&value instanceof JSONArray){JSONArray array=(JSONArray)value;valid=array.length()<=32;for(int i=0;i<array.length();i++)valid&=array.opt(i) instanceof String;}
            if(!valid)throw new IOException("INVALID_INTENT_EXTRA_TYPE");
        }return new JSONObject(a.toString());
    }
    public static String appScope(JSONObject a)throws Exception{
        JSONObject valid=validate(a);String pkg=valid.optString("packageName");
        return pkg.isEmpty()?"":"device.intents app "+pkg;
    }
    public static String scope(JSONObject a)throws Exception{
        URI uri=new URI(a.optString("data"));String route=uri.isOpaque()?uri.getRawSchemeSpecificPart():(uri.getHost()==null?"":uri.getHost())+(uri.getPort()<0?"":":"+uri.getPort())+(uri.getRawPath()==null?"":uri.getRawPath());
        return "device.intents "+a.optString("kind")+" "+a.optString("packageName","chooser")+" "+a.optString("action","launcher")+" "+(uri.getScheme()==null?"":uri.getScheme())+"://"+route+(a.optString("mimeType").isEmpty()?"":" mime="+a.getString("mimeType"))+(a.has("categories")?" categories="+a.getJSONArray("categories").toString():"");
    }

    public JSONObject execute(DeviceCapabilities.Call c,String op,JSONObject a)throws Exception{
        if(op.equals("prepare")){JSONObject request=validate(a);JSONArray candidates=platform.candidates(request);return requests.prepare(c,id(),"launch",request,"open_ui",scope(request)).put("candidates",candidates).put("candidateMeaning","visible handlers only; not permissions or proof of installation/dispatch").put("possibleExternalEffects",true);}
        if(a.length()!=1||!(a.opt("requestId") instanceof String))throw new IOException("INVALID_INTENT_ARGUMENTS");
        if(op.equals("execute"))return requests.run(c,a.getString("requestId"),false,false);
        if(op.equals("receipt"))return requests.execute(c,"receipt",a);
        throw new IOException("OPERATION_UNSUPPORTED");
    }
}
