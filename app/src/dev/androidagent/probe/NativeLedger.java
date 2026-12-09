package dev.androidagent.probe;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.json.*;

/** Bounded native subscriptions and durable, at-most-once schedule claims. Payloads stay in memory. */
public final class NativeLedger implements AutoCloseable {
    private final Path path;
    private final LinkedHashMap<String,JSONObject> rows=new LinkedHashMap<>();
    private final Map<String,ArrayDeque<JSONObject>> events=new HashMap<>();
    private final Map<String,Runnable> cleanup=new HashMap<>();
    private final Map<String,BooleanSupplier> guards=new HashMap<>();
    private boolean closed;
    public NativeLedger(Path path)throws Exception{
        this.path=path;Files.createDirectories(path.getParent());
        if(Files.exists(path)){if(Files.size(path)>1048576)throw new IOException("NATIVE_STORE_LIMIT");JSONArray saved=new JSONArray(new String(Files.readAllBytes(path),StandardCharsets.UTF_8));
            for(int i=0;i<saved.length();i++){JSONObject r=saved.getJSONObject(i);String state=r.optString("state");
                if(state.equals("active")){r.put("state","registration_lost");r.remove("configuration");}if(state.equals("attempting")){r.put("state","outcome_unknown");r.remove("configuration");}rows.put(r.getString("id"),r);}}
        persist();
    }
    public synchronized String create(DeviceCapabilities.Call c,String kind,long expiresAt,JSONObject configuration)throws Exception{
        if(closed||c.cancelled.getAsBoolean())throw new IOException("CANCELLED");sweep();int running=0;for(JSONObject row:rows.values())if(Arrays.asList("active","scheduled","attempting").contains(row.optString("state")))running++;if(running>=32)throw new IOException("NATIVE_RESOURCE_LIMIT");
        if(rows.size()>=128){String old=null;for(String key:rows.keySet())if(!Arrays.asList("active","scheduled","attempting").contains(rows.get(key).optString("state"))){old=key;break;}if(old==null)throw new IOException("NATIVE_RESOURCE_LIMIT");rows.remove(old);events.remove(old);}
        String id=UUID.randomUUID().toString();JSONObject r=new JSONObject().put("id",id).put("workspace",c.workspace).put("session",c.session).put("kind",kind).put("state",kind.equals("schedule")?"scheduled":"active").put("expiresAt",expiresAt).put("cursor",0).put("createdAt",System.currentTimeMillis()).put("configuration",new JSONObject(configuration.toString()));
        rows.put(id,r);guards.put(id,c.cancelled);events.put(id,new ArrayDeque<>());try{persist();}catch(Exception e){rows.remove(id);guards.remove(id);events.remove(id);throw e;}return id;
    }
    public synchronized void attach(String id,Runnable action){JSONObject r=rows.get(id);if(closed||r==null||!Arrays.asList("active","scheduled","attempting").contains(r.optString("state"))){action.run();return;}Runnable old=cleanup.get(id);cleanup.put(id,()->{try{if(old!=null)old.run();}finally{action.run();}});}
    public synchronized void emit(String id,JSONObject value){try{sweep();JSONObject r=rows.get(id);if(r==null||!r.optString("state").equals("active"))return;if(value.toString().length()>8192){finish(id,"failed","EVENT_TOO_LARGE");return;}long seq=r.optLong("cursor")+1;r.put("cursor",seq);ArrayDeque<JSONObject> q=events.get(id);if(q.size()==64)q.removeFirst();q.addLast(new JSONObject().put("cursor",seq).put("time",System.currentTimeMillis()).put("value",new JSONObject(value.toString())));}catch(Exception e){try{finish(id,"failed","EVENT_STORE_FAILED");}catch(Exception ignored){}}}
    public synchronized JSONObject poll(DeviceCapabilities.Call c,String id,long after)throws Exception{
        owned(c,id);sweep();JSONObject r=rows.get(id);long newest=r.optLong("cursor");if(after<0||after>newest&&r.optString("state").equals("active"))throw new IOException("EVENT_CURSOR_INVALID");ArrayDeque<JSONObject> q=events.get(id);JSONArray out=new JSONArray();long oldest=q==null||q.isEmpty()?newest+1:q.peekFirst().getLong("cursor");if(q!=null)for(JSONObject item:q)if(item.getLong("cursor")>after)out.put(new JSONObject(item.toString()));return summary(r).put("events",out).put("cursor",newest).put("gap",after<oldest-1||after>newest||r.optString("state").equals("registration_lost")).put("payloadsSurviveRestart",false);
    }
    public synchronized JSONObject owned(DeviceCapabilities.Call c,String id)throws Exception{JSONObject r=rows.get(id);if(r==null||!c.workspace.equals(r.optString("workspace"))||!c.session.equals(r.optString("session")))throw new IOException("NATIVE_RESOURCE_NOT_FOUND");return new JSONObject(r.toString());}
    public synchronized JSONObject internal(String id)throws Exception{JSONObject r=rows.get(id);return r==null?null:new JSONObject(r.toString());}
    public synchronized JSONArray all()throws Exception{JSONArray out=new JSONArray();for(JSONObject r:rows.values())out.put(new JSONObject(r.toString()));return out;}
    public synchronized JSONArray list(DeviceCapabilities.Call c)throws Exception{sweep();JSONArray a=new JSONArray();for(JSONObject r:rows.values())if(c.workspace.equals(r.optString("workspace"))&&c.session.equals(r.optString("session")))a.put(summary(r));return a;}
    private JSONObject summary(JSONObject r)throws Exception{JSONObject out=new JSONObject().put("status","read");for(String k:new String[]{"id","kind","state","createdAt","expiresAt","error","jobId","cleanupError"})if(r.has(k))out.put(k,r.get(k));return out;}
    public synchronized boolean claim(String id,long now)throws Exception{JSONObject r=rows.get(id);if(closed||r==null||!r.optString("state").equals("scheduled"))return false;if(r.optLong("expiresAt")<=now){finish(id,"expired",null);return false;}if(r.getJSONObject("configuration").getLong("at")>now)return false;r.put("state","attempting");persist();return true;}
    public synchronized void job(String id,String job)throws Exception{JSONObject r=rows.get(id);if(r!=null&&r.optString("state").equals("attempting")){r.put("jobId",job);persist();}}
    public synchronized void finish(String id,String state,String error)throws Exception{JSONObject r=rows.get(id);if(r==null||!Arrays.asList("active","scheduled","attempting").contains(r.optString("state")))return;r.put("state",state);if(error!=null)r.put("error",error);r.remove("configuration");guards.remove(id);events.remove(id);Runnable action=cleanup.remove(id);try{persist();}finally{if(action!=null)try{action.run();}catch(Exception e){r.put("cleanupError",NativeJobs.error(e));persist();}}}
    public synchronized JSONObject cancel(DeviceCapabilities.Call c,String id)throws Exception{JSONObject r=owned(c,id);if(Arrays.asList("active","scheduled","attempting").contains(r.optString("state")))finish(id,"cancelled",null);return summary(rows.get(id));}
    public synchronized void cancelAll(String reason)throws Exception{for(JSONObject r:new ArrayList<>(rows.values()))if(Arrays.asList("active","scheduled","attempting").contains(r.optString("state")))finish(r.getString("id"),"cancelled",reason);}
    public synchronized void cancelSession(String session)throws Exception{for(JSONObject r:new ArrayList<>(rows.values()))if(r.optString("session").equals(session)&&Arrays.asList("active","scheduled","attempting").contains(r.optString("state")))finish(r.getString("id"),"cancelled",null);}
    public synchronized void removeWorkspace(String workspace)throws Exception{for(JSONObject r:new ArrayList<>(rows.values()))if(r.optString("workspace").equals(workspace)){String id=r.getString("id");finish(id,"cancelled",null);rows.remove(id);events.remove(id);}persist();}
    public synchronized void sweep()throws Exception{long now=System.currentTimeMillis();for(JSONObject r:new ArrayList<>(rows.values())){String id=r.getString("id"),s=r.optString("state");if(!Arrays.asList("active","scheduled","attempting").contains(s))continue;if(guards.containsKey(id)&&guards.get(id).getAsBoolean())finish(id,"cancelled",null);else if(r.optLong("expiresAt")<=now)finish(id,s.equals("attempting")?"outcome_unknown":"expired",null);}}
    public synchronized void close(){if(closed)return;try{sweep();}catch(Exception ignored){}closed=true;for(JSONObject r:new ArrayList<>(rows.values()))try{String s=r.optString("state");if(s.equals("active"))finish(r.getString("id"),"registration_lost",null);else if(s.equals("attempting"))finish(r.getString("id"),"outcome_unknown",null);}catch(Exception ignored){}events.clear();guards.clear();}
    private void persist()throws Exception{JSONArray all=new JSONArray();for(JSONObject r:rows.values())all.put(r);byte[] data=all.toString().getBytes(StandardCharsets.UTF_8);if(data.length>1048576)throw new IOException("NATIVE_STORE_LIMIT");Path tmp=Files.createTempFile(path.getParent(),"native-resources-",".part");try{try(FileOutputStream out=new FileOutputStream(tmp.toFile())){out.write(data);out.getFD().sync();}Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(tmp);}}
}
