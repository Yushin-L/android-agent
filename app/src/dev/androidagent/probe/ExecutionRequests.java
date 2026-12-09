package dev.androidagent.probe;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Durable one-shot operations. Private arguments stay in app storage; receipts omit them. */
public final class ExecutionRequests implements DeviceCapabilities.Backend {
    public interface Executor {JSONObject execute(DeviceCapabilities.Call call,String cap,String op,JSONObject args,boolean userAction)throws Exception;}
    private final Path path;private final PermissionPolicy policy;private final Executor executor;private JSONObject records;
    public ExecutionRequests(Path path,PermissionPolicy policy,Executor executor)throws Exception{this.path=path;this.policy=policy;this.executor=executor;Files.createDirectories(path.getParent());if(Files.exists(path)){if(Files.size(path)>4000000)throw new IOException("REQUEST_STORE_LIMIT");records=new JSONObject(new String(Files.readAllBytes(path),StandardCharsets.UTF_8));for(String key:keys(records)){JSONObject r=records.getJSONObject(key);String status=r.getString("status");if(status.equals("attempting")){r.put("status","outcome_unknown");forgetArguments(r);}else if(status.equals("prepared")||status.endsWith("required")){r.put("status","cancelled");forgetArguments(r);}}}else records=new JSONObject();persist();}
    private static List<String> keys(JSONObject o){List<String> keys=new ArrayList<>();o.keys().forEachRemaining(keys::add);return keys;}
    public String id(){return "device.requests";}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception{return new JSONObject().put("status","ready").put("version",1).put("operations",new JSONArray().put(new JSONObject().put("name","receipt").put("description","Read a pending/common operation receipt. User approval happens only in app UI. Never rerun the originating script.").put("inputSchema",new JSONObject().put("type","object").put("properties",new JSONObject().put("requestId",new JSONObject().put("type","string"))).put("required",new JSONArray().put("requestId")).put("additionalProperties",false))));}
    public synchronized JSONObject execute(DeviceCapabilities.Call c,String op,JSONObject args)throws Exception{if(!op.equals("receipt"))throw new IOException("OPERATION_UNSUPPORTED");if(args.length()!=1)throw new IOException("INVALID_REQUEST_ARGUMENTS");return receipt(owned(c,args.getString("requestId")));}
    public synchronized JSONObject prepare(DeviceCapabilities.Call c,String cap,String op,JSONObject args,String effect,String scope)throws Exception{
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        String hash=JsonDigest.hash(new JSONObject().put("workspace",c.workspace).put("session",c.session).put("turn",c.turn).put("capability",cap).put("operation",op).put("arguments",args));
        for(String key:keys(records))if(hash.equals(records.getJSONObject(key).optString("hash")))return receipt(records.getJSONObject(key));
        int waiting=0;for(String key:keys(records)){JSONObject prior=records.getJSONObject(key);if(prior.optString("workspace").equals(c.workspace)&&Arrays.asList("prepared","approval_required","user_action_required").contains(prior.optString("status"))){if(prior.optLong("expiresAt")<System.currentTimeMillis()){prior.put("status","expired");forgetArguments(prior);}else waiting++;}}if(waiting>=16)throw new IOException("REQUEST_PENDING_LIMIT");
        if(records.length()>=256){String oldest=null;long time=Long.MAX_VALUE;for(String key:keys(records)){JSONObject prior=records.getJSONObject(key);if(!Arrays.asList("prepared","approval_required","user_action_required","attempting","outcome_unknown").contains(prior.optString("status"))&&prior.optLong("createdAt")<time){oldest=key;time=prior.optLong("createdAt");}}if(oldest!=null)records.remove(oldest);else throw new IOException("REQUEST_STORE_LIMIT");}
        JSONObject row=new JSONObject().put("requestId",UUID.randomUUID().toString()).put("hash",hash).put("workspace",c.workspace).put("session",c.session).put("turn",c.turn).put("capability",cap).put("operation",op).put("arguments",new JSONObject(args.toString())).put("effect",effect).put("scope",scope).put("revision",policy.revision()).put("createdAt",System.currentTimeMillis()).put("expiresAt",System.currentTimeMillis()+600000).put("status","prepared");records.put(row.getString("requestId"),row);persist();return receipt(row);
    }
    public JSONObject run(DeviceCapabilities.Call c,String id,boolean userAction,boolean remember)throws Exception{
        return run(c,id,userAction,remember?"scope":"none");
    }
    private static String appScope(JSONObject r)throws Exception{
        return r.optString("capability").equals("device.intents")&&r.optString("operation").equals("launch")&&r.optString("effect").equals("open_ui")&&r.has("arguments")?IntentCapability.appScope(r.getJSONObject("arguments")):"";
    }
    public JSONObject run(DeviceCapabilities.Call c,String id,boolean userAction,String remember)throws Exception{
        if(!Arrays.asList("none","scope","app").contains(remember)||(!userAction&&!remember.equals("none")))throw new IOException("INVALID_REMEMBER_SCOPE");
        JSONObject r; synchronized(this){r=owned(c,id);synchronized(policy){
            String state=r.getString("status");if(!Arrays.asList("prepared","approval_required","user_action_required").contains(state))return receipt(r);
            if(c.cancelled.getAsBoolean())return finish(r,"cancelled");
            if(r.getLong("expiresAt")<System.currentTimeMillis())return finish(r,"expired");
            if(r.getLong("revision")!=policy.revision())return finish(r,"policy_changed");
            String decision=policy.decision(c.workspace,r.getString("effect"),r.getString("scope"));
            if(decision.equals("policy_denied"))return finish(r,decision);
            String app=appScope(r);
            if(!decision.equals("allow")&&!app.isEmpty())decision=policy.decision(c.workspace,"open_ui",app);
            if(!userAction&&!decision.equals("allow"))return finish(r,"approval_required");
            if(userAction&&!remember.equals("none")){if(remember.equals("app")&&app.isEmpty())throw new IOException("APP_SCOPE_UNAVAILABLE");policy.grant(c.workspace,remember.equals("app")?app:r.getString("scope"));r.put("revision",policy.revision());}
            r.put("status","attempting");persist();
        }}
            final long revision=r.getLong("revision");
            DeviceCapabilities.Call dispatch=new DeviceCapabilities.Call(c.workspace,c.session,c.turn,c.id,()->c.cancelled.getAsBoolean()||policy.revision()!=revision);
            try{
                JSONObject args=new JSONObject(r.getJSONObject("arguments").toString());
                JSONObject result=executor.execute(dispatch,r.getString("capability"),r.getString("operation"),args,userAction);
                synchronized(this){String outcome=result.optString("status");r.put("status",outcome.equals("user_action_required")?outcome:outcome.equals("dispatched")||outcome.equals("cancelled")?outcome:outcome.equals("read")||outcome.equals("ready")||outcome.equals("verified_local")||outcome.equals("conflict")||outcome.equals("already_installed")?"completed":"outcome_unknown");
                if(CredentialActivity.matches(r.getString("capability"),r.getString("operation"),args))r.put("credentialReceipt",CredentialActivity.describe(args,result));
                if(result.has("error"))r.put("error",result.get("error"));
                if(r.optString("capability").startsWith("android.")){if(result.has("jobId"))r.put("jobId",result.getString("jobId"));if(result.has("resourceId"))r.put("resourceId",result.getString("resourceId"));}
                // No response bodies, personal URIs, coordinates, or credentials in persistent receipts.
                r.put("verification",result.optString("verification","request_returned_not_semantic_verification"));if(!outcome.equals("user_action_required"))forgetArguments(r);persist();
                JSONObject out=receipt(r);if(!outcome.equals("user_action_required"))out.put("result",result);return out;}
            }catch(Exception e){synchronized(this){String error=e instanceof SecurityException?"android_permission_denied":e.getMessage();if(error==null||!error.matches("[a-zA-Z_0-9]+"))error="dispatch_failed";if(error.equals("SKILLS_OUTCOME_UNKNOWN")||Arrays.asList("dispatched","completed","outcome_unknown").contains(r.optString("status")))error="outcome_unknown";r.put("error",error);return finish(r,error.equals("handler_unavailable_or_not_visible")||error.equals("android_permission_denied")||error.equals("outcome_unknown")?error:"dispatch_failed");}}
    }
    private JSONObject owned(DeviceCapabilities.Call c,String id)throws Exception{JSONObject r=records.optJSONObject(id);if(r==null||!c.workspace.equals(r.getString("workspace"))||!c.session.equals(r.getString("session")))throw new IOException("REQUEST_NOT_FOUND");return r;}
    private static void forgetArguments(JSONObject row)throws JSONException{
        JSONObject args=row.optJSONObject("arguments");
        if(!row.has("credentialReceipt") && args!=null && CredentialActivity.matches(row.optString("capability"),row.optString("operation"),args))
            row.put("credentialReceipt",CredentialActivity.describe(args,row));
        row.remove("arguments");
    }
    private JSONObject finish(JSONObject r,String status)throws Exception{
        r.put("status",status);
        if(!Arrays.asList("prepared","approval_required","user_action_required").contains(status))forgetArguments(r);
        persist();
        return receipt(r);
    }
    private JSONObject receipt(JSONObject r)throws Exception{
        JSONObject out=new JSONObject();
        for(String key:Arrays.asList("requestId","status","capability","operation","effect","scope","expiresAt","verification","error","jobId","resourceId","credentialReceipt"))
            if(r.has(key))out.put(key,r.get(key));
        JSONObject args=r.optJSONObject("arguments");
        if(!out.has("credentialReceipt") && args!=null && CredentialActivity.matches(r.optString("capability"),r.optString("operation"),args))
            out.put("credentialReceipt",CredentialActivity.describe(args,out));
        if(r.optString("status").equals("dispatched"))out.put("outcome","dispatched").put("verification","dispatch_only");
        return out;
    }
    public synchronized JSONArray pending(String workspace,String session)throws Exception{JSONArray out=new JSONArray();for(String key:keys(records)){JSONObject r=records.getJSONObject(key);if(!workspace.equals(r.optString("workspace"))||!session.equals(r.optString("session")))continue;String status=r.optString("status");if(status.equals("approval_required")||status.equals("user_action_required")){if(r.optLong("expiresAt")<System.currentTimeMillis()||r.optLong("revision")!=policy.revision()){r.put("status","cancelled");forgetArguments(r);persist();}else out.put(receipt(r));}}return out;}
    public synchronized JSONArray history(String workspace,String session)throws Exception{
        List<JSONObject> rows=new ArrayList<>();for(String key:keys(records)){JSONObject r=records.getJSONObject(key);if(workspace.equals(r.optString("workspace"))&&session.equals(r.optString("session"))&&!r.optString("status").equals("prepared"))rows.add(r);}
        rows.sort((a,b)->Long.compare(b.optLong("createdAt"),a.optLong("createdAt")));JSONArray out=new JSONArray();int finished=0;for(JSONObject row:rows){String status=row.optString("status");if(status.endsWith("required")||status.equals("attempting")||finished++<2)out.put(receipt(row));}return out;
    }
    public synchronized void cancelSession(String session)throws Exception{for(String key:keys(records)){JSONObject r=records.getJSONObject(key);if(session.equals(r.optString("session"))&&Arrays.asList("prepared","approval_required","user_action_required").contains(r.optString("status"))){r.put("status","cancelled");forgetArguments(r);}}persist();}
    public synchronized JSONObject preview(DeviceCapabilities.Call c,String id)throws Exception{JSONObject r=owned(c,id);if(!r.has("arguments"))throw new IOException("REQUEST_ALREADY_FINISHED");return receipt(r).put("arguments",new JSONObject(r.getJSONObject("arguments").toString())).put("appScope",appScope(r));}
    /** Read-only notification snapshot; completed, expired and invalidated requests disappear. */
    public synchronized Map<String,String> attention(){Map<String,String> out=new TreeMap<>();List<String> ids=keys(records);Collections.sort(ids);for(String id:ids){JSONObject r=records.optJSONObject(id);String state=r.optString("status");if((state.equals("approval_required")||state.equals("user_action_required"))&&r.optLong("expiresAt")>=System.currentTimeMillis()&&r.optLong("revision")==policy.revision()){String session=r.optString("session");out.put(session,out.getOrDefault(session,"")+id+":"+state+";");}}return out;}
    public synchronized JSONObject cancel(DeviceCapabilities.Call c,String id)throws Exception{JSONObject r=owned(c,id);if(Arrays.asList("prepared","approval_required","user_action_required").contains(r.optString("status")))return finish(r,"cancelled");return receipt(r);}
    public synchronized void invalidate()throws Exception{for(String key:keys(records)){JSONObject r=records.getJSONObject(key);if(Arrays.asList("prepared","approval_required","user_action_required").contains(r.optString("status"))){r.put("status","cancelled");forgetArguments(r);}}persist();}
    public synchronized void remove(String owner)throws Exception{for(String key:keys(records))if(owner.equals(records.getJSONObject(key).optString("workspace")))records.remove(key);persist();}
    private void persist()throws Exception{byte[] data=records.toString().getBytes(StandardCharsets.UTF_8);if(data.length>4000000)throw new IOException("REQUEST_STORE_LIMIT");Path temp=Files.createTempFile(path.getParent(),"requests-",".part");try{try(FileOutputStream out=new FileOutputStream(temp.toFile())){out.write(data);out.getFD().sync();}Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(temp);}}
}
