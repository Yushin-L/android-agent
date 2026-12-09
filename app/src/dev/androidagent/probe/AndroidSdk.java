package dev.androidagent.probe;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.Executor;
import org.json.*;

/** JSON/opaque-handle SDK bridge. Arbitrary SDK effects use the common approval path. */
public final class AndroidSdk implements DeviceCapabilities.Backend,AutoCloseable {
    public interface Encoder {Object encode(String jobId,Object value)throws Exception;}
    public interface Platform {
        JSONObject environment()throws Exception;
        Object context();
        Executor executor();
        DeviceCapabilities.Call retain(DeviceCapabilities.Call c);
        Object onMain(NativeJobs jobs,String jobId,NativeJobs.Work work)throws Exception;
        JSONObject permissions(JSONArray permissions)throws Exception;
        JSONObject requestPermissions(DeviceCapabilities.Call c,JSONArray permissions,NativeJobs jobs)throws Exception;
        default JSONObject startActivity(DeviceCapabilities.Call c,Object intent,long timeoutMs,NativeJobs jobs,Encoder encoder)throws Exception{throw new IOException("ANDROID_ACTIVITY_RESULT_UNAVAILABLE");}
    }
    private static final class Handle {
        final String owner,session;final Object value;
        Handle(DeviceCapabilities.Call c,Object value){owner=c.workspace;session=c.session;this.value=value;}
    }
    private final Map<String,Handle> handles=new LinkedHashMap<>();
    private final Map<String,String> submissions=new LinkedHashMap<>();
    public final NativeJobs jobs;
    private final SdkIndex index;private final Platform platform;
    public AndroidSdk(SdkIndex index,NativeJobs jobs,Platform platform){this.index=index;this.jobs=jobs;this.platform=platform;}
    public String id(){return "android.sdk";}
    private static JSONObject field(String type)throws Exception{return new JSONObject().put("type",type);}
    private static JSONObject operation(String name,String description,JSONObject properties,String... required)throws Exception{return new JSONObject().put("name",name).put("description",description).put("inputSchema",new JSONObject().put("type","object").put("properties",properties).put("required",new JSONArray(Arrays.asList(required))).put("additionalProperties",false));}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception{
        return new JSONObject().put("status","ready").put("version",1).put("scope","current_gui_workspace_and_codex_session").put("sdkIndexApi",index.api).put("environment",platform.environment()).put("security","App UID permissions; SDK work can access app data. Not an OS sandbox. Public SDK membership does not imply read-only. No raw Java bindings.")
            .put("operations",new JSONArray()
                .put(operation("inspect","Inspect runtime-available public SDK constructors, methods and fields. Exact parameterTypes select overloads.",new JSONObject().put("class",field("string")).put("offset",field("integer")),"class"))
                .put(operation("permissions","Read manifest declaration and current grants. Does not request permission.",new JSONObject().put("permissions",field("array")),"permissions"))
                .put(operation("request_permissions","Request declared dangerous permissions through a visible app Activity. Returns a jobId or user_action_required. OS approval is separate from execution approval.",new JSONObject().put("permissions",field("array")),"permissions"))
                .put(operation("start_activity","Launch a session-owned Intent from a visible agent Activity and collect its result as a native job. User cancellation is a result; dispatch does not prove task completion.",new JSONObject().put("intent",field("object")).put("timeoutMs",field("integer")),"intent"))
                .put(operation("submit","Start one native SDK action. Returns jobId; use result in a later call. Never rerun a submitted action to obtain its result. action: context/executor/construct/field/invoke/callback. command is detailed by android-sdk skill.",new JSONObject().put("command",field("object")),"command"))
                .put(operation("result","Read native job state and an available result. Completed metadata with resultAvailable=false means process-local result was lost; do not replay uncertain writes.",new JSONObject().put("jobId",field("string")),"jobId"))
                .put(operation("jobs","List retained job metadata in this session, including interrupted operations after restart.",new JSONObject()))
                .put(operation("cancel","Cancel a pending job and run its registered cleanup. Cancellation does not roll back completed effects.",new JSONObject().put("jobId",field("string")),"jobId"))
                .put(operation("release","Release one session-owned object. Close streams/cursors or unregister listeners before releasing; release is not a native close.",new JSONObject().put("handle",field("string")),"handle")));
    }
    public JSONObject execute(DeviceCapabilities.Call c,String op,JSONObject args)throws Exception{
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        switch(op){
        case "inspect":SkillStore.keys(args,"class","offset");return inspect(args.getString("class"),args.optInt("offset"));
        case "permissions":SkillStore.keys(args,"permissions");return platform.permissions(permissionNames(args));
        case "request_permissions":SkillStore.keys(args,"permissions");return platform.requestPermissions(platform.retain(c),permissionNames(args),jobs);
        case "start_activity":{SkillStore.keys(args,"intent","timeoutMs");validateTimeout(args);Object intent=decode(c,args.get("intent"),type("android.content.Intent"),0);return platform.startActivity(platform.retain(c),intent,args.optLong("timeoutMs",120000),jobs,(id,value)->encode(c,value,id,0));}
        case "submit":{
            SkillStore.keys(args,"command");JSONObject command=new JSONObject(args.getJSONObject("command").toString());validate(command);
            // Executed requests are durable; this key also protects direct callers within a process.
            String key=JsonDigest.hash(new JSONObject().put("workspace",c.workspace).put("session",c.session).put("turn",c.turn).put("call",c.id).put("command",command));
            synchronized(submissions){if(submissions.containsKey(key))return ready(submissions.get(key));if(submissions.size()>=256)submissions.remove(submissions.keySet().iterator().next());
                DeviceCapabilities.Call retained=platform.retain(c);String job;
                if(command.getString("action").equals("callback"))job=callback(retained,command);
                else job=jobs.submit(retained,"sdk",command.optLong("timeoutMs",30000),id->{
                    if(command.getString("action").equals("sequence"))return sequence(retained,command,id);
                    NativeJobs.Work action=ignored->encode(retained,perform(retained,command),id,0);return command.optBoolean("mainThread")?platform.onMain(jobs,id,action):action.run(id);
                });
                submissions.put(key,job);return ready(job);
            }
        }
        case "result":{SkillStore.keys(args,"jobId");String id=args.getString("jobId");JSONObject state=callbackReference(c,id);if(state.optBoolean("resultAvailable"))state.put("result",jobs.result(c,id));return state;}
        case "cancel":SkillStore.keys(args,"jobId");return jobs.cancel(c,args.getString("jobId"));
        case "release":{SkillStore.keys(args,"handle");String id=args.getString("handle");handle(c,id);synchronized(handles){handles.remove(id);}synchronized(callbackRefs){callbackRefs.entrySet().removeIf(e->((JSONObject)e.getValue()).optString("$ref").equals(id));}return new JSONObject().put("status","ready");}
        case "jobs":SkillStore.keys(args);return new JSONObject().put("status","read").put("jobs",jobs.list(c));
        default:throw new IOException("ANDROID_OPERATION_UNSUPPORTED");
        }
    }
    private static JSONArray permissionNames(JSONObject args)throws Exception{JSONArray p=args.getJSONArray("permissions");if(p.length()==0||p.length()>16)throw new IOException("ANDROID_PERMISSIONS_LIMIT");for(int i=0;i<p.length();i++)if(!(p.get(i) instanceof String)||!p.getString(i).matches("android\\.permission\\.[A-Z_0-9]+"))throw new IOException("ANDROID_PERMISSION_NAME");return p;}
    private static JSONObject ready(String id)throws Exception{return new JSONObject().put("status","ready").put("jobId",id).put("verification","submitted_only");}
    private void validate(JSONObject c)throws Exception{
        String action=c.getString("action");
        switch(action){
        case "context":case "executor":SkillStore.keys(c,"action","timeoutMs","mainThread");break;
        case "construct":SkillStore.keys(c,"action","class","parameterTypes","arguments","timeoutMs","mainThread");break;
        case "invoke":SkillStore.keys(c,"action","class","target","method","parameterTypes","arguments","timeoutMs","mainThread");break;
        case "field":SkillStore.keys(c,"action","class","target","field","timeoutMs","mainThread");break;
        case "callback":SkillStore.keys(c,"action","interface","method","cleanup","timeoutMs");break;
        case "sequence":SkillStore.keys(c,"action","steps","timeoutMs");break;
        default:throw new IOException("ANDROID_ACTION_UNSUPPORTED");
        }
        for(String key:new String[]{"action","class","method","field","interface"})if(c.has(key)&&!(c.get(key) instanceof String))throw new IOException("ANDROID_ARGUMENT_TYPE");
        for(String key:new String[]{"parameterTypes","arguments","steps"})if(c.has(key)&&!(c.get(key) instanceof JSONArray))throw new IOException("ANDROID_ARGUMENT_TYPE");
        for(String key:new String[]{"target","cleanup"})if(c.has(key)&&!(c.get(key) instanceof JSONObject))throw new IOException("ANDROID_ARGUMENT_TYPE");
        if(c.toString().length()>65536)throw new IOException("ANDROID_ARGUMENT_SIZE");
        if(c.has("mainThread")&&!(c.get("mainThread") instanceof Boolean))throw new IOException("ANDROID_ARGUMENT_TYPE");
        validateTimeout(c);
    }
    private static void validateTimeout(JSONObject c)throws Exception{
        if(c.has("timeoutMs")&&(!(c.get("timeoutMs") instanceof Number)||c.getDouble("timeoutMs")!=c.getLong("timeoutMs")||c.getLong("timeoutMs")<100||c.getLong("timeoutMs")>300000))throw new IOException("ANDROID_JOB_TIMEOUT_RANGE");
    }
    private JSONObject sequence(DeviceCapabilities.Call c,JSONObject command,String job)throws Exception{
        JSONArray steps=command.getJSONArray("steps");if(steps.length()==0||steps.length()>32)throw new IOException("ANDROID_SEQUENCE_LIMIT");
        JSONObject values=new JSONObject();List<String> callbacks=new ArrayList<>();
        try{for(int i=0;i<steps.length();i++){
            if(!jobs.active(job))throw new IOException("CANCELLED");JSONObject step=steps.getJSONObject(i);SkillStore.keys(step,"name","command");String name=step.getString("name");
            if(!name.matches("[a-zA-Z][a-zA-Z0-9_]{0,40}")||values.has(name))throw new IOException("ANDROID_STEP_NAME");
            JSONObject action=(JSONObject)resolve(step.getJSONObject("command"),values,0);validate(action);
            if(action.getString("action").equals("sequence"))throw new IOException("ANDROID_SEQUENCE_NESTING");
            Object value;
            if(action.getString("action").equals("callback")){String id=callback(c,action);callbacks.add(id);value=callbackReference(c,id);}
            else{NativeJobs.Work work=ignored->encode(c,perform(c,action),job,0);value=action.optBoolean("mainThread")?platform.onMain(jobs,job,work):work.run(job);}
            values.put(name,value);
            if(values.toString().length()>131072)throw new IOException("ANDROID_RESULT_SIZE");
        }return values;}catch(Exception error){for(String id:callbacks)jobs.cancel(c,id);throw error;}
    }
    private static Object resolve(Object input,JSONObject values,int depth)throws Exception{
        if(depth>12)throw new IOException("ANDROID_ARGUMENT_DEPTH");
        if(input instanceof JSONObject){JSONObject source=(JSONObject)input;if(source.has("$step")){
            SkillStore.keys(source,"$step","path");String name=source.getString("$step");if(!values.has(name))throw new IOException("ANDROID_STEP_NOT_READY");Object value=values.get(name);JSONArray path=source.optJSONArray("path");
            if(path!=null){if(path.length()>4)throw new IOException("ANDROID_STEP_PATH");for(int i=0;i<path.length();i++){if(!(value instanceof JSONObject))throw new IOException("ANDROID_STEP_PATH");value=((JSONObject)value).get(path.getString(i));}}return value;
        }JSONObject out=new JSONObject();for(Iterator<String> keys=source.keys();keys.hasNext();){String key=keys.next();out.put(key,resolve(source.get(key),values,depth+1));}return out;}
        if(input instanceof JSONArray){JSONArray source=(JSONArray)input,out=new JSONArray();for(int i=0;i<source.length();i++)out.put(resolve(source.get(i),values,depth+1));return out;}return input;
    }
    private Class<?> type(String name)throws Exception{
        switch(name){case "boolean":return boolean.class;case "byte":return byte.class;case "short":return short.class;case "int":return int.class;case "long":return long.class;case "float":return float.class;case "double":return double.class;case "char":return char.class;}
        if(name.endsWith("[]"))return Array.newInstance(type(name.substring(0,name.length()-2)),0).getClass();
        if(!index.contains(name))throw new IOException("ANDROID_PUBLIC_CLASS_REQUIRED");Class<?> t=Class.forName(name,false,AndroidSdk.class.getClassLoader());index.require(t);return t;
    }
    private Object perform(DeviceCapabilities.Call c,JSONObject command)throws Exception{
        String action=command.getString("action");if(action.equals("context"))return platform.context();if(action.equals("executor"))return platform.executor();
        Class<?> t=type(command.getString("class"));Object target=command.has("target")?decode(c,command.get("target"),t,0):null;
        if(action.equals("field")){Field f=t.getField(command.getString("field"));require(f);if(!Modifier.isStatic(f.getModifiers())&&target==null)throw new IOException("ANDROID_TARGET_REQUIRED");return f.get(target);}
        JSONArray params=command.optJSONArray("parameterTypes"),values=command.optJSONArray("arguments");if(params==null)params=new JSONArray();if(values==null)values=new JSONArray();if(params.length()!=values.length()||params.length()>16)throw new IOException("ANDROID_ARGUMENT_COUNT");
        Class<?>[] types=new Class<?>[params.length()];Object[] args=new Object[types.length];for(int i=0;i<types.length;i++){types[i]=type(params.getString(i));args[i]=decode(c,values.get(i),types[i],0);}
        if(action.equals("construct")){Constructor<?> constructor=t.getConstructor(types);require(constructor);return constructor.newInstance(args);}
        Method method=t.getMethod(command.getString("method"),types);require(method);if(!Modifier.isStatic(method.getModifiers())&&target==null)throw new IOException("ANDROID_TARGET_REQUIRED");return method.invoke(target,args);
    }
    private void require(Member m)throws IOException{if(!index.permits(m))throw new IOException("ANDROID_PUBLIC_MEMBER_REQUIRED");}
    private Object decode(DeviceCapabilities.Call c,Object v,Class<?> type,int depth)throws Exception{
        if(depth>8)throw new IOException("ANDROID_ARGUMENT_DEPTH");
        if(v==JSONObject.NULL){if(type.isPrimitive())throw new IOException("ANDROID_NULL_PRIMITIVE");return null;}
        if(v instanceof JSONObject){JSONObject o=(JSONObject)v;if(o.has("$ref")&&(o.length()==1||o.length()==2&&o.has("class"))){Object value=handle(c,o.getString("$ref"));if(!type.isInstance(value))throw new IOException("ANDROID_HANDLE_TYPE");return value;}if(o.length()==1&&o.has("long")&&(type==long.class||type==Long.class))return Long.parseLong(o.getString("long"));throw new IOException("ANDROID_OBJECT_REQUIRES_HANDLE");}
        if(type.isArray()&&v instanceof JSONArray){JSONArray a=(JSONArray)v;if(a.length()>256)throw new IOException("ANDROID_ARRAY_LIMIT");Object array=Array.newInstance(type.getComponentType(),a.length());for(int i=0;i<a.length();i++)Array.set(array,i,decode(c,a.get(i),type.getComponentType(),depth+1));return array;}
        if((type==String.class||type==CharSequence.class)&&v instanceof String)return v;
        if((type==boolean.class||type==Boolean.class)&&v instanceof Boolean)return v;
        if((type==char.class||type==Character.class)&&v instanceof String&&((String)v).length()==1)return ((String)v).charAt(0);
        if(type.isEnum()&&v instanceof String)return Enum.valueOf((Class)type,(String)v);
        if(v instanceof Number){Number n=(Number)v;double d=n.doubleValue();if(!Double.isFinite(d))throw new IOException("ANDROID_NUMBER_RANGE");if(type==double.class||type==Double.class)return d;if(type==float.class||type==Float.class){float f=n.floatValue();if(!Float.isFinite(f))throw new IOException("ANDROID_NUMBER_RANGE");return f;}
            if(d!=Math.rint(d))throw new IOException("ANDROID_INTEGER_REQUIRED");
            if(type==int.class||type==Integer.class){if(d<Integer.MIN_VALUE||d>Integer.MAX_VALUE)throw new IOException("ANDROID_NUMBER_RANGE");return n.intValue();}
            if(type==long.class||type==Long.class){if(Math.abs(d)>9007199254740991d)throw new IOException("ANDROID_LONG_STRING_REQUIRED");return n.longValue();}
            if(type==byte.class||type==Byte.class){if(d<-128||d>127)throw new IOException("ANDROID_NUMBER_RANGE");return n.byteValue();}
            if(type==short.class||type==Short.class){if(d<-32768||d>32767)throw new IOException("ANDROID_NUMBER_RANGE");return n.shortValue();}
        }
        if(type==Object.class&&(v instanceof String||v instanceof Number||v instanceof Boolean))return v;
        throw new IOException("ANDROID_ARGUMENT_TYPE");
    }
    private Object handle(DeviceCapabilities.Call c,String id)throws Exception{synchronized(handles){Handle h=handles.get(id);if(h==null||!h.owner.equals(c.workspace)||!h.session.equals(c.session))throw new IOException("ANDROID_HANDLE_NOT_FOUND");return h.value;}}
    Object reference(DeviceCapabilities.Call c,Object value)throws Exception{return encode(c,value,"",0);}
    void forget(DeviceCapabilities.Call c,Object value){synchronized(handles){handles.entrySet().removeIf(e->e.getValue().owner.equals(c.workspace)&&e.getValue().session.equals(c.session)&&e.getValue().value==value);}}
    private Object encode(DeviceCapabilities.Call c,Object value,String job,int depth)throws Exception{
        if(depth>8)throw new IOException("ANDROID_RESULT_DEPTH");if(value==null||value==JSONObject.NULL)return JSONObject.NULL;
        if(value instanceof Boolean||value instanceof Integer||value instanceof Short||value instanceof Byte)return value;
        if(value instanceof Long)return new JSONObject().put("long",value.toString());
        if(value instanceof Float||value instanceof Double){double d=((Number)value).doubleValue();if(!Double.isFinite(d))throw new IOException("ANDROID_RESULT_NONFINITE");return value;}
        if(value instanceof String||value instanceof Character||value instanceof Enum){String s=value.toString();if(s.length()>65536)throw new IOException("ANDROID_RESULT_SIZE");return s;}
        if(value.getClass().isArray()){int size=Array.getLength(value);if(size>256)throw new IOException("ANDROID_ARRAY_LIMIT");JSONArray out=new JSONArray();for(int i=0;i<size;i++)out.put(encode(c,Array.get(value,i),job,depth+1));if(out.toString().length()>131072)throw new IOException("ANDROID_RESULT_SIZE");return out;}
        synchronized(handles){for(Map.Entry<String,Handle> e:handles.entrySet()){Handle h=e.getValue();if(h.owner.equals(c.workspace)&&h.session.equals(c.session)&&h.value==value)return new JSONObject().put("$ref",e.getKey()).put("class",value.getClass().getName());}
            if(handles.size()>=128)throw new IOException("ANDROID_HANDLE_LIMIT");String id=UUID.randomUUID().toString();handles.put(id,new Handle(c,value));return new JSONObject().put("$ref",id).put("class",value.getClass().getName());}
    }
    private String callback(DeviceCapabilities.Call c,JSONObject command)throws Exception{
        Class<?> iface=type(command.getString("interface"));if(!iface.isInterface())throw new IOException("ANDROID_CALLBACK_INTERFACE_REQUIRED");
        String name=command.getString("method");boolean found=false;
        for(Method m:iface.getMethods())if(Modifier.isAbstract(m.getModifiers())){require(m);if(m.getReturnType()!=void.class)throw new IOException("ANDROID_CALLBACK_VOID_REQUIRED");if(m.getName().equals(name))found=true;}
        if(!found)throw new IOException("ANDROID_CALLBACK_METHOD_REQUIRED");
        JSONObject cleanup=command.optJSONObject("cleanup");if(cleanup!=null){validate(cleanup);if(!cleanup.optString("action").equals("invoke"))throw new IOException("ANDROID_CALLBACK_CLEANUP_REQUIRED");if(cleanup.optBoolean("mainThread"))throw new IOException("ANDROID_CALLBACK_CLEANUP_THREAD_UNSUPPORTED");}
        String id=jobs.create(c,"callback",command.optLong("timeoutMs",60000));
        Object proxy=Proxy.newProxyInstance(iface.getClassLoader(),new Class<?>[]{iface},(self,method,args)->{
            if(method.getDeclaringClass()==Object.class){if(method.getName().equals("hashCode"))return System.identityHashCode(self);if(method.getName().equals("equals"))return self==args[0];return "Android Agent callback";}
            if(method.getName().equals(name)&&jobs.active(id))try{jobs.complete(id,encode(c,args==null?new Object[0]:args,id,0));}catch(Exception e){jobs.fail(id,NativeJobs.error(e));}return null;
        });
        Object encoded=encode(c,proxy,id,0);
        synchronized(callbackRefs){if(callbackRefs.size()>=128)callbackRefs.remove(callbackRefs.keySet().iterator().next());callbackRefs.put(id,encoded);}
        if(cleanup!=null)jobs.onCleanup(id,()->{try{perform(c,cleanup);}catch(Exception e){throw new RuntimeException("ANDROID_CLEANUP_FAILED");}});
        return id;
    }
    private final Map<String,Object> callbackRefs=new HashMap<>();
    public JSONObject callbackReference(DeviceCapabilities.Call c,String id)throws Exception{JSONObject state=jobs.status(c,id);synchronized(callbackRefs){if(callbackRefs.containsKey(id))state.put("callback",callbackRefs.get(id));}return state;}
    private JSONObject inspect(String name,int offset)throws Exception{
        if(offset<0)throw new IOException("ANDROID_INVALID_OFFSET");Class<?> t=type(name);List<JSONObject> all=new ArrayList<>();
        for(Constructor<?> m:t.getConstructors())if(index.permits(m))all.add(member("constructor","<init>",m.getParameterTypes(),name,false));
        for(Method m:t.getMethods())if(index.permits(m))all.add(member("method",m.getName(),m.getParameterTypes(),m.getReturnType().getTypeName(),Modifier.isStatic(m.getModifiers())));
        for(Field f:t.getFields())if(index.permits(f))all.add(member("field",f.getName(),new Class<?>[0],f.getType().getTypeName(),Modifier.isStatic(f.getModifiers())));
        all.sort(Comparator.comparing(JSONObject::toString));JSONArray page=new JSONArray();for(int i=offset;i<Math.min(offset+40,all.size());i++)page.put(all.get(i));return new JSONObject().put("status","read").put("class",name).put("members",page).put("nextOffset",offset+40<all.size()?offset+40:JSONObject.NULL);
    }
    private static JSONObject member(String kind,String name,Class<?>[] params,String result,boolean isStatic)throws Exception{JSONArray p=new JSONArray();for(Class<?> t:params)p.put(t.getTypeName());return new JSONObject().put("kind",kind).put("name",name).put("parameterTypes",p).put("returns",result).put("static",isStatic);}
    public void cancelSession(String session){jobs.cancelSession(session);synchronized(handles){handles.entrySet().removeIf(e->e.getValue().session.equals(session));}}
    public void removeWorkspace(String owner)throws Exception{jobs.removeWorkspace(owner);synchronized(handles){handles.entrySet().removeIf(e->e.getValue().owner.equals(owner));}}
    public void close(){jobs.close();synchronized(handles){handles.clear();}synchronized(callbackRefs){callbackRefs.clear();}}
}
