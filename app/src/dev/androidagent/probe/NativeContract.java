package dev.androidagent.probe;
import java.io.IOException;
import java.util.*;
import org.json.*;
/** Shared strict schemas and bounded input for native hosts. */
public final class NativeContract {
    public static JSONObject operation(String name,String description,String... fields)throws Exception{
        JSONObject props=new JSONObject();JSONArray required=new JSONArray();for(String spec:fields){String[] p=spec.split(":");boolean optional=p[0].endsWith("?");String key=optional?p[0].substring(0,p[0].length()-1):p[0];props.put(key,new JSONObject().put("type",p[1]));if(!optional)required.put(key);}return new JSONObject().put("name",name).put("description",description).put("inputSchema",new JSONObject().put("type","object").put("properties",props).put("required",required).put("additionalProperties",false));
    }
    public static void check(JSONObject descriptor,String operation,JSONObject args)throws Exception{
        if(args.toString().length()>131072)throw new IOException("NATIVE_ARGUMENT_LIMIT");JSONArray ops=descriptor.getJSONArray("operations");for(int i=0;i<ops.length();i++){JSONObject op=ops.getJSONObject(i);if(!op.getString("name").equals(operation))continue;JSONObject schema=op.getJSONObject("inputSchema"),props=schema.getJSONObject("properties");JSONArray required=schema.getJSONArray("required");for(int j=0;j<required.length();j++)if(!args.has(required.getString(j)))throw new IOException("NATIVE_ARGUMENT_REQUIRED");for(Iterator<String> keys=args.keys();keys.hasNext();){String key=keys.next();if(!props.has(key))throw new IOException("NATIVE_ARGUMENT_UNKNOWN");Object v=args.get(key);String t=props.getJSONObject(key).getString("type");if(!(t.equals("string")&&v instanceof String||t.equals("object")&&v instanceof JSONObject||t.equals("array")&&v instanceof JSONArray||t.equals("boolean")&&v instanceof Boolean||t.equals("integer")&&v instanceof Number&&Double.isFinite(((Number)v).doubleValue())&&((Number)v).doubleValue()==((Number)v).longValue()))throw new IOException("NATIVE_ARGUMENT_TYPE");}return;}throw new IOException("NATIVE_OPERATION_UNSUPPORTED");
    }
    public static int integer(JSONObject a,String key,int fallback,int min,int max)throws Exception{long value=a.has(key)?a.getLong(key):fallback;if(value<min||value>max)throw new IOException("NATIVE_ARGUMENT_RANGE");return (int)value;}
    public static String[] strings(JSONArray a,int max)throws Exception{if(a==null)return null;if(a.length()>max)throw new IOException("NATIVE_ARGUMENT_LIMIT");String[] out=new String[a.length()];for(int i=0;i<out.length;i++){if(!(a.get(i) instanceof String))throw new IOException("NATIVE_ARGUMENT_TYPE");out[i]=a.getString(i);}return out;}
    public static JSONObject ready(String id)throws Exception{return new JSONObject().put("status","ready").put("jobId",id).put("verification","submitted_only");}
}
