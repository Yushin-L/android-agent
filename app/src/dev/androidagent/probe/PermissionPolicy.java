package dev.androidagent.probe;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** App-owned policy. Exact normalized target scopes; no model-supplied approval flags. */
public final class PermissionPolicy {
    private final Path path;private JSONObject state;private String committed;
    public PermissionPolicy(Path path)throws Exception{this(path,new JSONArray());}
    public PermissionPolicy(Path path,JSONArray existingWorkspaces)throws Exception{
        this.path=path;Files.createDirectories(path.getParent());
        try{state=new JSONObject(new String(Files.readAllBytes(path),StandardCharsets.UTF_8));if(state.optJSONObject("overrides")==null||state.optJSONObject("grants")==null)throw new IOException();}
        catch(Exception error){state=new JSONObject().put("default","auto_review").put("revision",System.currentTimeMillis()).put("overrides",new JSONObject()).put("grants",new JSONObject());}
        // v1 described app restrictions, not Codex approval routing. User requested their removal.
        if(state.optInt("schema")<2){state.put("default","auto_review");JSONObject overrides=state.getJSONObject("overrides");for(Iterator<String> i=overrides.keys();i.hasNext();)overrides.put(i.next(),"auto_review");state.put("schema",2).put("revision",state.optLong("revision")+1);}
        if(state.optInt("schema")<3){
            String previous=state.optString("default");if(!valid(previous))previous="auto_review";
            JSONObject modes=state.getJSONObject("overrides");
            for(int i=0;i<existingWorkspaces.length();i++){String id=existingWorkspaces.getJSONObject(i).getString("id");if(!valid(modes.optString(id)))modes.put(id,previous);}
            state.remove("default");state.put("schema",3).put("revision",state.optLong("revision")+1);
        }
        committed=state.toString();persist();
    }
    private static boolean valid(String mode){return Arrays.asList("manual","auto_review","full").contains(mode);}
    public static String approval(String mode){return mode.equals("full")?"never":"on-request";}
    public static String reviewer(String mode){return mode.equals("auto_review")?"auto_review":"user";}
    public static String sandbox(String mode){return mode.equals("full")?"danger-full-access":"workspace-write";}
    public synchronized String mode(String workspace){String override=state.optJSONObject("overrides").optString(workspace);return valid(override)?override:"auto_review";}
    public synchronized long revision(){return state.optLong("revision");}
    public synchronized JSONObject describe(String workspace)throws Exception{return new JSONObject().put("mode",mode(workspace)).put("scope","workspace").put("revision",revision()).put("scopes",new JSONArray(grants(workspace).toString())).put("nativeEnvironment","local").put("approvalPolicy",approval(mode(workspace))).put("approvalsReviewer",reviewer(mode(workspace))).put("sandbox",sandbox(mode(workspace))).put("appToolApproval",mode(workspace).equals("manual")?"confirm_new_scope":"not_required").put("autoReviewScope","FreeHand shell uses the configured workspace sandbox without escalation; app dynamic tools use app policy");}
    public synchronized void set(String workspace,String mode)throws Exception{if(workspace.isEmpty()||!valid(mode))throw new IOException("INVALID_POLICY_MODE");state.optJSONObject("overrides").put(workspace,mode);bump();}
    private JSONArray grants(String workspace){JSONArray result=state.optJSONObject("grants").optJSONArray(workspace);return result==null?new JSONArray():result;}
    public synchronized void grant(String workspace,String scope)throws Exception{if(scope.length()>4096||scope.isEmpty())throw new IOException("INVALID_POLICY_SCOPE");JSONArray grants=grants(workspace);for(int i=0;i<grants.length();i++)if(scope.equals(grants.getString(i)))return;if(grants.length()>=100)throw new IOException("POLICY_SCOPE_LIMIT");grants.put(scope);state.optJSONObject("grants").put(workspace,grants);bump();}
    public synchronized void revoke(String workspace)throws Exception{state.optJSONObject("grants").remove(workspace);bump();}
    public synchronized void remove(String workspace)throws Exception{state.optJSONObject("overrides").remove(workspace);state.optJSONObject("grants").remove(workspace);bump();}
    public synchronized String decision(String workspace,String effect,String scope){if(effect.equals("read"))return "allow";if(!mode(workspace).equals("manual"))return "allow";if(effect.equals("workspace_write")||effect.equals("credential_write"))return "allow";JSONArray grants=grants(workspace);for(int i=0;i<grants.length();i++)if(scope.equals(grants.optString(i)))return "allow";return "approval_required";}
    public static String effect(String cap,String op,JSONObject args){if(cap.equals("android.data")||cap.equals("android.screen")&&!op.equals("status")||cap.equals("android.events")&&(op.equals("subscribe")||op.equals("schedule")))return "external_write";if(cap.equals("android.sdk")&&(op.equals("submit")||op.equals("request_permissions")||op.equals("start_activity")))return "external_write";if(cap.equals("credentials")&&op.equals("store"))return "credential_write";if(cap.equals("skills.repository"))return Arrays.asList("upload","remove","restore").contains(op)?"external_write":op.equals("download")?"workspace_write":"read";if(cap.equals("agent.skills"))return Arrays.asList("create","update","remove","restore").contains(op)?"workspace_write":"read";if(cap.equals("agent.code"))return op.equals("save")?"workspace_write":"read";if(cap.equals("network.http")&&op.equals("request"))return Arrays.asList("GET","HEAD").contains(args.optString("method"))?"read":"external_write";return "read";}
    public static String scope(String cap,String op,JSONObject args)throws Exception{if(cap.startsWith("android."))return cap+" "+op+" "+JsonDigest.hash(args);if(cap.equals("skills.repository")&&Arrays.asList("upload","remove","restore").contains(op))return cap+" "+op+" "+args.getString("repositoryId")+" "+args.optString("skillId","new");if(cap.equals("network.http")&&op.equals("request")){java.net.URI u=new java.net.URI(args.getString("url"));return cap+" "+args.getString("method")+" "+u.getScheme()+"://"+u.getRawAuthority()+(u.getRawPath()==null?"":u.getRawPath())+(args.has("credential")?" credential="+args.getString("credential"):"");}return cap+" "+op;}
    private void bump()throws Exception{state.put("revision",revision()+1);persist();}
    private void persist()throws Exception{Path temp=Files.createTempFile(path.getParent(),"policy-",".part");try{try(FileOutputStream out=new FileOutputStream(temp.toFile())){out.write(state.toString().getBytes(StandardCharsets.UTF_8));out.getFD().sync();}Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);committed=state.toString();}catch(Exception error){if(committed!=null)state=new JSONObject(committed);throw error;}finally{Files.deleteIfExists(temp);}}
}
