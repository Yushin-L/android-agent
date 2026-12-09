package dev.androidagent.probe;

import org.json.*;
import java.io.IOException;
import java.util.*;

/** Read-only observations; package visibility and exported components are not execution contracts. */
public final class AppDiscovery implements DeviceCapabilities.Backend {
    public interface Gateway {
        JSONArray apps()throws Exception;
        JSONObject inspect(String name)throws Exception;
        JSONArray resolve(JSONObject intent)throws Exception;
        JSONObject platform()throws Exception;
    }
    private final Gateway gateway;private final String guide;
    public AppDiscovery(Gateway gateway,String guide){this.gateway=gateway;this.guide=guide;}
    public String id(){return "device.apps";}
    static JSONObject field(String type)throws Exception{return new JSONObject().put("type",type);}
    static JSONObject op(String name,String detail,JSONObject props,String...required)throws Exception{return new JSONObject().put("name",name).put("description",detail).put("effect","read").put("inputSchema",new JSONObject().put("type","object").put("properties",props).put("required",new JSONArray(Arrays.asList(required))).put("additionalProperties",false));}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception{return new JSONObject().put("status","ready").put("instructions",guide).put("platform",gateway.platform()).put("operations",new JSONArray()
        .put(op("list","Find visible apps by label/package substring, sorted by package. An empty result does not prove an app is uninstalled. offset>=0, limit 1..50 (default 25). Query only the user's target; never upload the installed-app inventory to web search.",new JSONObject().put("query",field("string")).put("offset",field("integer")).put("limit",field("integer"))))
        .put(op("inspect","Observe a visible package's version, exported components and required permissions. Does not infer accepted extras, provider URI paths or callable schemas.",new JSONObject().put("packageName",field("string")),"packageName"))
        .put(op("resolve","Read handlers for a documented Intent; no activity is started or data sent. Matching is not proof that execution is permitted or completes. Optional category/data/mimeType/packageName; HTTPS/custom URI is matched only, never opened.",new JSONObject().put("action",field("string")).put("category",field("string")).put("data",field("string")).put("mimeType",field("string")).put("packageName",field("string")),"action")));
    }
    private static void keys(JSONObject args,String...allowed)throws Exception{Iterator<String> keys=args.keys();while(keys.hasNext())if(!Arrays.asList(allowed).contains(keys.next()))throw new IOException("INVALID_DISCOVERY_ARGUMENTS");}
    static int number(JSONObject a,String name,int fallback,int min,int max)throws Exception{if(!a.has(name))return fallback;Object v=a.get(name);if(!(v instanceof Integer)&&!(v instanceof Long))throw new IOException("INVALID_DISCOVERY_ARGUMENTS");long n=((Number)v).longValue();if(n<min||n>max)throw new IOException("INVALID_DISCOVERY_ARGUMENTS");return(int)n;}
    private static String string(JSONObject a,String name,boolean required,int limit)throws Exception{if(!a.has(name)&&!required)return "";Object value=a.opt(name);if(!(value instanceof String)||((String)value).length()>limit||required&&((String)value).isEmpty())throw new IOException("INVALID_DISCOVERY_ARGUMENTS");return(String)value;}
    public JSONObject execute(DeviceCapabilities.Call c,String operation,JSONObject a)throws Exception{
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");JSONObject result=new JSONObject().put("status","read").put("observedAt",java.time.Instant.now().toString()).put("scope","android_package_visibility").put("executionProven",false);
        switch(operation){
        case "list":{
            keys(a,"query","offset","limit");String query=string(a,"query",false,200).toLowerCase(Locale.ROOT);int offset=number(a,"offset",0,0,100000),limit=number(a,"limit",25,1,50);
            JSONArray all=gateway.apps();List<JSONObject> matches=new ArrayList<>();for(int i=0;i<all.length();i++){JSONObject item=all.getJSONObject(i);if((item.optString("label")+" "+item.getString("packageName")).toLowerCase(Locale.ROOT).contains(query))matches.add(item);}
            Collections.sort(matches,Comparator.comparing(o->o.optString("packageName")));JSONArray page=new JSONArray();for(int i=offset;i<Math.min(matches.size(),offset+limit);i++)page.put(matches.get(i));
            result.put("apps",page).put("visibleMatches",matches.size()).put("nextOffset",offset+page.length()<matches.size()?offset+page.length():JSONObject.NULL).put("completeInstalledInventory",false);break;
        }
        case "inspect":keys(a,"packageName");result.put("app",gateway.inspect(packageName(string(a,"packageName",true,255))));break;
        case "resolve":{
            keys(a,"action","category","data","mimeType","packageName");string(a,"action",true,255);for(String field:new String[]{"category","data","mimeType","packageName"})string(a,field,false,2048);if(a.has("packageName"))packageName(a.getString("packageName"));
            JSONArray handlers=gateway.resolve(a),page=new JSONArray();for(int i=0;i<Math.min(100,handlers.length());i++)page.put(handlers.get(i));result.put("handlers",page).put("mayBeTruncated",handlers.length()>100).put("contractKnown",false);break;
        }
        default:throw new IOException("DISCOVERY_OPERATION_UNAVAILABLE");
        }
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");return result;
    }
    private static String packageName(String name)throws IOException{if(!name.matches("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)*"))throw new IOException("INVALID_PACKAGE_NAME");return name;}
}
