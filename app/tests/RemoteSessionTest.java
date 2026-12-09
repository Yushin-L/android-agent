import dev.androidagent.probe.*;
import org.json.*;
public class RemoteSessionTest {
 static void ok(boolean condition){if(!condition)throw new AssertionError();}
 interface Checked{void run()throws Exception;}
 static void rejects(Checked code)throws Exception{try{code.run();throw new AssertionError("accepted");}catch(java.io.IOException expected){}}
 static JSONObject command(String id)throws Exception{return new JSONObject().put("v",1).put("connection","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").put("id",id).put("op","send").put("text","look up").put("expires",System.currentTimeMillis()+15000);}
 public static void main(String[] args)throws Exception{
  RemoteSession gate=new RemoteSession("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","workspace","codex-thread",1000);
  JSONObject c=command("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
  rejects(()->gate.accept(c,1));gate.approve(1);ok(!gate.accept(c,2).getBoolean("duplicate"));ok(gate.accept(c,3).getBoolean("duplicate"));
  JSONObject changed=new JSONObject(c.toString()).put("text","different");rejects(()->gate.accept(changed,4));
  ok(gate.start(c,5));ok(!gate.start(c,6));gate.finish(c.getString("id"),"submitted");ok(gate.accept(c,7).getString("phase").equals("submitted"));
  rejects(()->gate.accept(new JSONObject(c.toString()).put("workspace","other"),8));
  rejects(()->gate.accept(new JSONObject(c.toString()).put("op","rpc"),8));
  rejects(()->gate.accept(new JSONObject(c.toString()).put("expires",0),8));
  rejects(()->gate.accept(new JSONObject(c.toString()).put("connection","eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"),8));
  rejects(()->gate.accept(new JSONObject(c.toString()).put("id","short"),8));
  rejects(()->gate.accept(new JSONObject(c.toString()).put("op","stop"),8));
  RemoteSession full=new RemoteSession("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","w","s",1000);full.approve(1);
  for(int i=0;i<128;i++)full.accept(command(String.format("%032x",i)),2);
  rejects(()->full.accept(command("ffffffffffffffffffffffffffffffff"),3));
  JSONObject queued=command("cccccccccccccccccccccccccccccccc");gate.accept(queued,9);gate.revoke();rejects(()->gate.start(queued,10));
  RemoteSession expired=new RemoteSession("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","w","s",10);expired.approve(1);expired.accept(c,2);rejects(()->expired.start(c,10));
  RemoteSession restarted=new RemoteSession("dddddddddddddddddddddddddddddddd","w","s",100);restarted.approve(1);rejects(()->restarted.accept(c,2));
  RemoteSession device=new RemoteSession("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","w","s",1000,true);device.approve(1);
  for(String op:new String[]{"select","new","create","send"}){
   JSONObject item=command(java.util.UUID.randomUUID().toString().replace("-","")).put("op",op).put("workspace","other-workspace").put("session","other-session").put("title","새 쓰레드");
   ok(!device.accept(item,2).getBoolean("duplicate"));ok(device.start(item,3));
  }
  rejects(()->device.accept(command("11111111111111111111111111111111"),4));
  rejects(()->device.accept(command("11111111111111111111111111111111").put("op","create").put("title","  "),4));
  rejects(()->device.accept(command("11111111111111111111111111111111").put("op","credentials"),4));
  rejects(()->full.accept(command("11111111111111111111111111111111").put("op","new"),4));
  JSONArray rows=RemoteSession.messages(new JSONArray().put(new JSONObject().put("type","dynamicToolCall").put("arguments","secret"))
   .put(new JSONObject().put("type","agentMessage").put("text","<script>alert(1)</script>")));
  ok(rows.length()==1);ok(rows.getJSONObject(0).getString("text").startsWith("<script>"));
  ok(RemoteSession.failureCode(new java.io.IOException("MODEL_UNAVAILABLE")).equals("MODEL_UNAVAILABLE"));
  ok(RemoteSession.failureCode(new java.io.IOException("TOKEN_SECRET_VALUE")).equals("REQUEST_FAILED"));
  ok(RemoteSession.failureCode(new java.io.IOException("private user text")).equals("REQUEST_FAILED"));
  ok(RemoteSession.failureCode(null).isEmpty());
  System.out.println("PASS remote authority, scope, deduplication, expiry, queued revocation, reconnect isolation and projection");
 }
}
