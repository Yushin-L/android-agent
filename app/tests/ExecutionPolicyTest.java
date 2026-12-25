import dev.androidagent.probe.*;
import org.json.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public class ExecutionPolicyTest {
 interface Work{void run()throws Exception;}static void check(boolean b){if(!b)throw new AssertionError();}static void reject(Work w)throws Exception{try{w.run();throw new AssertionError();}catch(java.io.IOException expected){}}
 static DeviceCapabilities.Call call(String owner,String session,String turn){return new DeviceCapabilities.Call(owner,session,turn,"id",()->false);}
 public static void main(String[] args)throws Exception{
  Path root=Files.createTempDirectory("execution-policy-");PermissionPolicy policy=new PermissionPolicy(root.resolve("policy.json"));String a=UUID.randomUUID().toString(),b=UUID.randomUUID().toString();
  check(policy.mode(a).equals("automatic"));check(policy.decision(a,"external_write","new").equals("allow"));
  policy.set(b,"automatic");check(policy.mode(b).equals("automatic"));check(PermissionPolicy.approval(policy.mode(b)).equals("never"));
  policy.set(a,"manual");check(policy.decision(a,"open_ui","x").equals("approval_required"));policy.grant(a,"x");check(policy.decision(a,"open_ui","x").equals("allow"));check(policy.decision(a,"open_ui","xx").equals("approval_required"));
  PermissionPolicy restored=new PermissionPolicy(root.resolve("policy.json"));check(restored.mode(a).equals("manual"));check(restored.describe(a).getJSONArray("scopes").length()==1);check(policy.decision(a,"workspace_write","x").equals("allow"));
  reject(()->policy.set("","automatic"));reject(()->policy.set(a,"inherit"));
  reject(()->policy.set(a,"read"));reject(()->policy.set(a,"delegate"));
  Path legacy=root.resolve("legacy.json");Files.write(legacy,new JSONObject().put("default","read").put("revision",1).put("overrides",new JSONObject().put(a,"delegate")).put("grants",new JSONObject()).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));PermissionPolicy migrated=new PermissionPolicy(legacy);check(migrated.mode(a).equals("automatic"));check(migrated.mode(b).equals("automatic"));check(migrated.revision()>1);check(migrated.describe(a).getString("nativeEnvironment").equals("local"));
  Path v2=root.resolve("v2.json");Files.write(v2,new JSONObject().put("schema",2).put("default","full").put("revision",10).put("overrides",new JSONObject().put(a,"manual")).put("grants",new JSONObject().put(a,new JSONArray().put("saved-scope"))).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
  PermissionPolicy upgraded=new PermissionPolicy(v2,new JSONArray().put(new JSONObject().put("id",a)).put(new JSONObject().put("id",b)));check(upgraded.mode(a).equals("manual"));check(upgraded.mode(b).equals("automatic"));check(upgraded.mode("new-thread").equals("automatic"));check(upgraded.describe(a).getJSONArray("scopes").length()==1);check(!upgraded.describe(b).has("default"));
  upgraded.set(b,"automatic");PermissionPolicy restarted=new PermissionPolicy(v2,new JSONArray().put(new JSONObject().put("id","new-thread")));check(restarted.mode(a).equals("manual"));check(restarted.mode(b).equals("automatic"));check(restarted.mode("new-thread").equals("automatic"));check(!new JSONObject(new String(Files.readAllBytes(v2),java.nio.charset.StandardCharsets.UTF_8)).has("default"));
  Path v3=root.resolve("v3.json");
  Files.write(v3,new JSONObject().put("schema",3).put("revision",11)
    .put("overrides",new JSONObject().put(a,"manual").put(b,"auto_review").put("other","full"))
    .put("grants",new JSONObject().put(a,new JSONArray().put("scope"))).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
  PermissionPolicy merged=new PermissionPolicy(v3);
  check(merged.mode(a).equals("manual")&&merged.decision(a,"external_write","scope").equals("allow"));
  check(merged.mode(b).equals("automatic")&&merged.mode("other").equals("automatic"));
  check(merged.describe(b).getString("sandbox").equals("workspace-write"));
  reject(()->merged.set(a,"auto_review"));reject(()->merged.set(a,"full"));
  merged.set(a,"automatic");merged.set(b,"manual");
  PermissionPolicy again=new PermissionPolicy(v3);
  check(again.mode(a).equals("automatic")&&again.mode(b).equals("manual")&&again.revision()==merged.revision());
  AtomicInteger launches=new AtomicInteger();ExecutionRequests requests=new ExecutionRequests(root.resolve("requests.json"),policy,(c,cap,op,in,tap)->{if(c.cancelled.getAsBoolean())throw new java.io.IOException("CANCELLED");launches.incrementAndGet();return new JSONObject().put("status","dispatched").put("verification","dispatch_only");});
  IntentCapability.Platform platform=new IntentCapability.Platform(){public JSONArray candidates(JSONObject a){return new JSONArray();}public JSONObject launch(DeviceCapabilities.Call c,JSONObject a,boolean tap){throw new AssertionError();}};
  IntentCapability intents=new IntentCapability(requests,platform);DeviceCapabilities.Call c=call(a,"s","t");
  JSONObject data=new JSONObject().put("kind","start_activity").put("packageName","com.nhn.android.nmap").put("action","android.intent.action.VIEW").put("data","nmap://search?query=%EC%84%9C%EC%9A%B8&appname=dev.androidagent.probe");
  String token=intents.execute(c,"prepare",data).getString("requestId");JSONObject id=new JSONObject().put("requestId",token);
  check(intents.execute(c,"execute",id).getString("status").equals("approval_required"));check(launches.get()==0);reject(()->intents.execute(call(b,"s","t"),"receipt",id));reject(()->intents.execute(call(a,"other","t"),"execute",id));
  check(requests.run(c,token,true,false).getString("status").equals("dispatched"));requests.run(c,token,true,false);check(launches.get()==1);check(intents.execute(c,"prepare",data).getString("requestId").equals(token));
  c=call(a,"s","t2");String next=intents.execute(c,"prepare",data).getString("requestId");policy.revoke(a);check(requests.run(c,next,true,false).getString("status").equals("policy_changed"));check(launches.get()==1);
  String restart=intents.execute(call(a,"s","t3"),"prepare",data).getString("requestId");requests=new ExecutionRequests(root.resolve("requests.json"),policy,(x,y,z,v,t)->{throw new AssertionError("restart replay");});check(requests.execute(call(a,"s","t3"),"receipt",new JSONObject().put("requestId",restart)).getString("status").equals("cancelled"));
  reject(()->IntentCapability.validate(new JSONObject(data.toString()).put("component","evil")));reject(()->IntentCapability.validate(new JSONObject(data.toString()).put("data","intent://evil")));reject(()->IntentCapability.validate(new JSONObject(data.toString()).put("data","content://private")));reject(()->IntentCapability.validate(new JSONObject(data.toString()).put("extras",new JSONObject().put("x",new JSONObject().put("type","int").put("value",1.5)))));
  JSONObject route=new JSONObject(data.toString()).put("data","nmap://route/car?dlat=37.5665&dlng=126.9780&dname=Seoul&appname=dev.androidagent.probe");check(!IntentCapability.scope(data).equals(IntentCapability.scope(route)));check(IntentCapability.scope(data).equals(IntentCapability.scope(new JSONObject(data.toString()).put("data","nmap://search?query=new"))));
  policy.remove(a);check(policy.mode(a).equals("automatic"));check(!policy.describe(a).has("inherited"));check(policy.describe(a).getJSONArray("scopes").length()==0);
  System.out.println("PASS workspace-only policy migration/persistence, exact scope, revoke, two-session isolation, one-shot dispatch, restart no replay, Intent input/type/URI validation; platform is a fixture");
 }
}
