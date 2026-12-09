package dev.androidagent.probe;

import java.io.IOException;
import java.util.*;
import org.json.*;

/** Phone-approved, expiring transport with explicit single-conversation or device scope. No replay after reconnect. */
public final class RemoteSession {
    private final String connection,workspace,session;
    private final long deadline;
    private final boolean deviceWide;
    private boolean approved,closed;
    private final Map<String,JSONObject> receipts=new LinkedHashMap<>();
    private final Map<String,String> digests=new HashMap<>();
    public RemoteSession(String connection,String workspace,String session,long deadline){
        this(connection,workspace,session,deadline,false);
    }
    public RemoteSession(String connection,String workspace,String session,long deadline,boolean deviceWide){
        this.deviceWide=deviceWide;
        if(!connection.matches("[a-f0-9]{32}")||workspace.isEmpty()||session.isEmpty())throw new IllegalArgumentException();
        this.connection=connection;this.workspace=workspace;this.session=session;this.deadline=deadline;
    }
    public synchronized void approve(long now)throws Exception{if(closed||now>=deadline)throw new IOException("LINK_EXPIRED");approved=true;}
    public synchronized void revoke(){closed=true;approved=false;}
    public synchronized boolean active(long now){return approved&&!closed&&now<deadline;}
    public String workspace(){return workspace;}
    public String session(){return session;}
    private void check(JSONObject command,long now)throws Exception{
        if(!active(now))throw new IOException("LINK_NOT_AUTHORIZED");
        if(command.optInt("v")!=1||!connection.equals(command.optString("connection")))throw new IOException("LINK_MISMATCH");
        if(!command.optString("id").matches("[a-f0-9]{32}"))throw new IOException("INVALID_REQUEST");
        if(!deviceWide&&(command.has("workspace")||command.has("session")))throw new IOException("SCOPE_NOT_ALLOWED");
        String op=command.optString("op");
        if(!op.equals("send")&&!op.equals("stop")&&!(deviceWide&&Arrays.asList("select","new","create").contains(op)))throw new IOException("OP_NOT_ALLOWED");
        if(op.equals("stop")&&(command.optString("turn").isEmpty()||command.optString("turn").length()>200))throw new IOException("INVALID_TURN");
        if(deviceWide&&!op.equals("create")&&(command.optString("workspace").isEmpty()||command.optString("session").isEmpty()))throw new IOException("INVALID_SCOPE");
        if(op.equals("create")&&(command.optString("title").trim().isEmpty()||command.optString("title").length()>120))throw new IOException("INVALID_TITLE");
        String text=command.optString("text");
        if(op.equals("send")&&(text.trim().isEmpty()||text.length()>8000))throw new IOException("INVALID_TEXT");
        if(command.optLong("expires")<System.currentTimeMillis()||command.optLong("expires")>System.currentTimeMillis()+60000)throw new IOException("REQUEST_EXPIRED");
    }
    /** Called before queueing. A changed request with an existing ID is always rejected. */
    public synchronized JSONObject accept(JSONObject command,long now)throws Exception{
        check(command,now);String id=command.getString("id"),digest=JsonDigest.hash(command);
        if(digests.containsKey(id)){
            if(!digest.equals(digests.get(id)))throw new IOException("REQUEST_ID_CONFLICT");
            return new JSONObject(receipts.get(id).toString()).put("duplicate",true);
        }
        if(receipts.size()>=128)throw new IOException("LINK_REQUEST_LIMIT");
        digests.put(id,digest);
        JSONObject receipt=new JSONObject().put("type","receipt").put("id",id).put("phase","queued");receipts.put(id,receipt);
        return new JSONObject(receipt.toString()).put("duplicate",false);
    }
    /** Rechecks authority at the execution boundary, so revoked/expired queued work cannot run. */
    public synchronized boolean start(JSONObject command,long now)throws Exception{
        check(command,now);String id=command.getString("id");
        if(!digests.containsKey(id)||!digests.get(id).equals(JsonDigest.hash(command)))throw new IOException("INVALID_REQUEST");
        if(!receipts.get(id).getString("phase").equals("queued"))return false;
        receipts.get(id).put("phase","dispatching");return true;
    }
    public synchronized JSONObject finish(String id,String phase)throws Exception{
        if(!receipts.containsKey(id))throw new IOException("INVALID_REQUEST");
        receipts.get(id).put("phase",phase);return new JSONObject(receipts.get(id).toString());
    }
    /** Only known non-content codes may leave the phone, never raw RPC errors or messages. */
    public static String failureCode(Exception error){
        if(error==null)return "";
        String code=error.getMessage();
        return Arrays.asList("MODEL_UNAVAILABLE","EFFORT_UNAVAILABLE","LOCAL_COMMAND_ONLY","CONCURRENT_TURN_LIMIT","EXECUTION_JOURNAL_UNAVAILABLE","SERVICE_STOPPED","LINK_NOT_AUTHORIZED","REQUEST_EXPIRED","STALE_TURN","SESSION_BUSY","SESSION_NOT_IN_WORKSPACE").contains(code)?code:"REQUEST_FAILED";
    }
    /** Bounded read-only projection; no tool arguments, account state or filesystem paths. */
    public static JSONArray messages(JSONArray items)throws Exception{
        LinkedList<JSONObject> rows=new LinkedList<>();int remaining=24000;
        for(int i=items.length()-1;i>=0&&rows.size()<40&&remaining>0;i--){
            JSONObject item=items.getJSONObject(i);String type=item.optString("type"),text="";
            if(type.equals("agentMessage"))text=item.optString("text");
            else if(type.equals("userMessage")){
                JSONArray content=item.optJSONArray("content");StringBuilder b=new StringBuilder();
                if(content!=null)for(int n=0;n<content.length();n++){JSONObject part=content.getJSONObject(n);if(part.optString("type").equals("text")){String value=part.optString("text");b.append(value.startsWith("Attached workspace file: ")?"[첨부파일 · 폰에서 확인]":value).append('\n');}}
                text=b.toString().trim();
            }else continue;
            if(text.isEmpty())continue;
            int end=Math.min(text.length(),Math.min(remaining,12000));if(end<text.length()&&end>0&&Character.isHighSurrogate(text.charAt(end-1)))end--;
            boolean truncated=end<text.length();text=text.substring(0,end);remaining-=end;
            rows.addFirst(new JSONObject().put("id",item.optString("id")).put("role",type.equals("agentMessage")?"agent":"user").put("text",text).put("truncated",truncated));
        }
        return new JSONArray(rows);
    }
}
