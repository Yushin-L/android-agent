import dev.androidagent.probe.*;
import org.json.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public class FeedbackFixesTest {
 static void check(boolean b){if(!b)throw new AssertionError();}
 static DeviceCapabilities.Call call(String owner,String session){return new DeviceCapabilities.Call(owner,session,UUID.randomUUID().toString(),"test",()->false);}
 static JSONObject intent(String pkg,String song)throws Exception{return new JSONObject().put("kind","start_activity").put("packageName",pkg).put("action","android.intent.action.VIEW").put("data","spotify:track:"+song);}
 static String prepare(ExecutionRequests r,DeviceCapabilities.Call c,JSONObject args)throws Exception{return r.prepare(c,"device.intents","launch",args,"open_ui",IntentCapability.scope(args)).getString("requestId");}
 public static void main(String[] args)throws Exception{
  Path dir=Files.createTempDirectory("feedback-fixes-");String owner=UUID.randomUUID().toString(),other=UUID.randomUUID().toString();
  PermissionPolicy p=new PermissionPolicy(dir.resolve("policy.json"));p.set(owner,"manual");p.set(other,"manual");AtomicInteger count=new AtomicInteger();
  ExecutionRequests r=new ExecutionRequests(dir.resolve("requests.json"),p,(c,cap,op,a,tap)->{count.incrementAndGet();return new JSONObject().put("status",c.session.equals("background")&&!tap?"user_action_required":"dispatched");});
  DeviceCapabilities.Call c=call(owner,"main");JSONObject a=intent("com.spotify.music","one");String id=prepare(r,c,a);
  check(r.run(c,id,false,false).getString("status").equals("approval_required"));check(r.attention().containsKey("main"));
  check(r.preview(c,id).getString("appScope").equals("device.intents app com.spotify.music"));
  check(r.run(c,id,true,"app").getString("status").equals("dispatched"));check(r.attention().isEmpty());check(count.get()==1);
  r.run(c,id,true,"app");check(count.get()==1);
  a=intent("com.spotify.music","two");id=prepare(r,c,a);check(r.run(c,id,false,false).getString("status").equals("dispatched"));check(count.get()==2);
  c=call(owner,"background");id=prepare(r,c,intent("com.spotify.music","three"));check(r.run(c,id,false,false).getString("status").equals("user_action_required"));check(r.attention().containsKey("background"));
  check(r.run(c,id,true,false).getString("status").equals("dispatched"));check(r.attention().isEmpty());
  for(JSONObject distinct:Arrays.asList(intent("com.other.player","four"),new JSONObject().put("kind","start_activity").put("action","android.intent.action.VIEW").put("data","https://example.com"))){id=prepare(r,c,distinct);check(r.run(c,id,false,false).getString("status").equals("approval_required"));check(!r.attention().isEmpty());r.cancel(c,id);check(r.attention().isEmpty());}
  c=call(other,"other");id=prepare(r,c,intent("com.spotify.music","five"));check(r.run(c,id,false,false).getString("status").equals("approval_required"));r.cancelSession("other");check(r.attention().isEmpty());
  PermissionPolicy restored=new PermissionPolicy(dir.resolve("policy.json"));check(restored.decision(owner,"open_ui","device.intents app com.spotify.music").equals("allow"));
  c=call(owner,"main");id=prepare(r,c,intent("com.other.player","six"));check(r.run(c,id,false,false).getString("status").equals("approval_required"));p.revoke(owner);check(r.attention().isEmpty());
  id=prepare(r,c,intent("com.spotify.music","seven"));check(r.run(c,id,false,false).getString("status").equals("approval_required"));
  try{r.run(c,id,false,"app");throw new AssertionError("model grant");}catch(java.io.IOException expected){}check(p.describe(owner).getJSONArray("scopes").length()==0);
  r.invalidate();check(r.attention().isEmpty());
  AttentionState notifications=new AttentionState(Arrays.asList("stale"));Map<String,String> pending=new HashMap<>();pending.put("a","q1;q2;");pending.put("b","request1;");Map<String,Boolean> diff=notifications.reconcile(pending);check(!diff.get("stale")&&diff.get("a")&&diff.get("b"));check(notifications.reconcile(pending).isEmpty());
  pending.put("a","q2;");diff=notifications.reconcile(pending);check(diff.size()==1&&diff.get("a"));pending.remove("a");diff=notifications.reconcile(pending);check(diff.size()==1&&!diff.get("a"));check(notifications.reconcile(Collections.emptyMap()).get("b")==false);
  System.out.println("PASS app grant: changed URI, package/chooser/thread isolation, persist/revoke, no model grant, background handoff; pending notification completion/cancel/revision and multiple-request reconciliation (platform fixture)");
 }
}
