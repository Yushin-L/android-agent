package dev.androidagent.probe;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Native work outlives a JS cell. Durable metadata only; results and objects remain in memory. */
public final class NativeJobs implements AutoCloseable {
    public interface Work {Object run(String jobId)throws Exception;}
    private final Path path;
    private final LinkedHashMap<String,JSONObject> records=new LinkedHashMap<>();
    private final Map<String,Object> results=new HashMap<>();
    private final Map<String,Runnable> cleanup=new HashMap<>();
    private final Map<String,BooleanSupplier> guards=new HashMap<>();
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(16));
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
    private boolean closed;
    public NativeJobs(Path path)throws Exception{
        this.path=path;Files.createDirectories(path.getParent());
        if(Files.exists(path)){
            if(Files.size(path)>262144)throw new IOException("ANDROID_JOB_STORE_LIMIT");
            JSONArray saved=new JSONArray(new String(Files.readAllBytes(path),StandardCharsets.UTF_8));
            for(int i=0;i<saved.length();i++){
                JSONObject r=saved.getJSONObject(i);r.put("state",r.optString("state").equals("pending")?"outcome_unknown":r.optString("state"));r.put("resultAvailable",false);records.put(r.getString("jobId"),r);
            }
        }
        persist();timer.scheduleWithFixedDelay(this::sweep,1,1,TimeUnit.SECONDS);
    }
    public synchronized String create(DeviceCapabilities.Call c,String kind,long timeoutMs)throws Exception{
        if(closed||c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        if(timeoutMs<100||timeoutMs>300000)throw new IOException("ANDROID_JOB_TIMEOUT_RANGE");
        trim();if(records.size()>=64)throw new IOException("ANDROID_JOB_LIMIT");
        String id=UUID.randomUUID().toString();JSONObject r=new JSONObject().put("jobId",id).put("workspace",c.workspace).put("session",c.session).put("kind",kind).put("state","pending").put("createdAt",System.currentTimeMillis()).put("expiresAt",System.currentTimeMillis()+timeoutMs).put("resultAvailable",false);
        records.put(id,r);guards.put(id,c.cancelled);
        try{persist();}catch(Exception e){records.remove(id);guards.remove(id);throw e;}return id;
    }
    public String submit(DeviceCapabilities.Call c,String kind,long timeoutMs,Work work)throws Exception{
        String id=create(c,kind,timeoutMs);
        try{Future<?> f=workers.submit(()->{if(!active(id))return;try{complete(id,work.run(id));}catch(Throwable e){fail(id,error(e));}});onCleanup(id,()->f.cancel(true));}
        catch(RejectedExecutionException e){fail(id,"ANDROID_WORK_QUEUE_FULL");}return id;
    }
    public static String error(Throwable e){
        while(e instanceof java.lang.reflect.InvocationTargetException&&e.getCause()!=null)e=e.getCause();
        if(e instanceof SecurityException)return "ANDROID_PERMISSION_DENIED";
        if(e instanceof NoSuchMethodException||e instanceof NoSuchFieldException||e instanceof ClassNotFoundException||e instanceof NoClassDefFoundError)return "ANDROID_API_UNAVAILABLE";
        String msg=e.getMessage();return msg!=null&&msg.matches("[A-Z][A-Z_0-9]{0,100}")?msg:"ANDROID_CALL_FAILED";
    }
    public synchronized boolean active(String id){JSONObject r=records.get(id);return !closed&&r!=null&&r.optString("state").equals("pending")&&r.optLong("expiresAt")>System.currentTimeMillis()&&(!guards.containsKey(id)||!guards.get(id).getAsBoolean());}
    public synchronized void onCleanup(String id,Runnable action){
        if(!active(id)){try{action.run();}catch(Exception ignored){}return;}
        Runnable old=cleanup.get(id);cleanup.put(id,()->{try{if(old!=null)old.run();}finally{action.run();}});
    }
    public synchronized void complete(String id,Object result){if(!active(id))return;results.put(id,result==null?JSONObject.NULL:result);finish(id,"completed",null);}
    public synchronized void fail(String id,String error){JSONObject r=records.get(id);if(r==null||!r.optString("state").equals("pending"))return;finish(id,"failed",error);}
    private void finish(String id,String state,String error){
        try{JSONObject r=records.get(id);r.put("state",state).put("resultAvailable",results.containsKey(id));if(error!=null)r.put("error",error);persist();}
        catch(Exception e){results.remove(id);try{records.get(id).put("state","outcome_unknown").put("error","ANDROID_JOB_PERSIST_FAILED").put("resultAvailable",false);}catch(Exception ignored){}}
        guards.remove(id);Runnable action=cleanup.remove(id);if(action!=null)try{action.run();}catch(Exception e){try{records.get(id).put("cleanupError",error(e));persist();}catch(Exception ignored){}}
    }
    private JSONObject owned(DeviceCapabilities.Call c,String id)throws Exception{JSONObject r=records.get(id);if(r==null||!r.optString("workspace").equals(c.workspace)||!r.optString("session").equals(c.session))throw new IOException("ANDROID_JOB_NOT_FOUND");return r;}
    public synchronized JSONObject status(DeviceCapabilities.Call c,String id)throws Exception{
        JSONObject r=owned(c,id);sweep();JSONObject out=new JSONObject().put("status","read");for(String k:new String[]{"jobId","kind","state","expiresAt","resultAvailable","error","cleanupError"})if(r.has(k))out.put(k,r.get(k));return out;
    }
    public synchronized JSONArray list(DeviceCapabilities.Call c)throws Exception{JSONArray out=new JSONArray();for(JSONObject r:new ArrayList<>(records.values()))if(r.optString("workspace").equals(c.workspace)&&r.optString("session").equals(c.session))out.put(status(c,r.getString("jobId")));return out;}
    public synchronized Object result(DeviceCapabilities.Call c,String id)throws Exception{owned(c,id);if(!results.containsKey(id))throw new IOException("ANDROID_RESULT_UNAVAILABLE");return results.get(id);}
    public synchronized JSONObject cancel(DeviceCapabilities.Call c,String id)throws Exception{JSONObject r=owned(c,id);if(r.optString("state").equals("pending"))finish(id,"cancelled",null);return status(c,id);}
    public synchronized void cancelAll(String reason){for(JSONObject r:new ArrayList<>(records.values()))if(r.optString("state").equals("pending"))finish(r.optString("jobId"),"cancelled",reason);}
    public synchronized void cancelSession(String session){for(JSONObject r:new ArrayList<>(records.values()))if(r.optString("session").equals(session)&&r.optString("state").equals("pending"))finish(r.optString("jobId"),"cancelled",null);}
    public synchronized void removeWorkspace(String owner)throws Exception{for(String id:new ArrayList<>(records.keySet()))if(records.get(id).optString("workspace").equals(owner)){if(records.get(id).optString("state").equals("pending"))finish(id,"cancelled",null);records.remove(id);results.remove(id);}persist();}
    private synchronized void sweep(){for(JSONObject r:new ArrayList<>(records.values())){String id=r.optString("jobId");if(!r.optString("state").equals("pending"))continue;if(guards.containsKey(id)&&guards.get(id).getAsBoolean())finish(id,"cancelled",null);else if(r.optLong("expiresAt")<=System.currentTimeMillis())finish(id,"outcome_unknown","ANDROID_JOB_TIMEOUT");}}
    private void trim(){if(records.size()<64)return;for(String id:new ArrayList<>(records.keySet()))if(!records.get(id).optString("state").equals("pending")){records.remove(id);results.remove(id);return;}}
    private void persist()throws Exception{JSONArray all=new JSONArray();for(JSONObject r:records.values())all.put(r);Path tmp=Files.createTempFile(path.getParent(),"native-jobs-",".part");try{try(FileOutputStream out=new FileOutputStream(tmp.toFile())){out.write(all.toString().getBytes(StandardCharsets.UTF_8));out.getFD().sync();}Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(tmp);}}
    public synchronized void close(){if(closed)return;for(JSONObject r:new ArrayList<>(records.values()))if(r.optString("state").equals("pending"))finish(r.optString("jobId"),"outcome_unknown","ANDROID_RUNTIME_STOPPED");closed=true;results.clear();timer.shutdownNow();workers.shutdownNow();}
}
