import dev.androidagent.probe.*;
import org.json.*;
import java.nio.file.*;
import java.util.concurrent.atomic.*;

public class WidgetRequestsTest {
 static void check(boolean ok){if(!ok)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
  Path dir=Files.createTempDirectory("widget-requests-");PermissionPolicy policy=new PermissionPolicy(dir.resolve("policy.json"));policy.set("owner","manual");
  AtomicBoolean focus=new AtomicBoolean(false);AtomicInteger dispatches=new AtomicInteger();
  ExecutionRequests requests=new ExecutionRequests(dir.resolve("requests.json"),policy,(call,cap,op,input,tap)->{
   check(focus.get());check(tap);dispatches.incrementAndGet();return new JSONObject().put("status","dispatched");
  });
  DeviceCapabilities.Call call=new DeviceCapabilities.Call("owner","session","turn","call",()->false);
  JSONObject input=new JSONObject().put("privateValue","MUST_NOT_APPEAR");
  String id=requests.prepare(call,"android.sdk","start_activity",input,"open_ui","private scope MUST_NOT_APPEAR").getString("requestId");
  check(requests.run(call,id,false,false).getString("status").equals("approval_required"));
  JSONArray rows=WidgetRequests.project(requests.pending("owner","session"));check(rows.length()==1);check(!rows.toString().contains("MUST_NOT_APPEAR"));check(!rows.toString().contains(id));
  check(WidgetRequests.summary(rows).contains("앱 열기"));check(WidgetRequests.summary(rows).contains("1개"));
  check(WidgetRequests.project(requests.pending("other","session")).length()==0);
  check(WidgetRequests.matches("owner","session","owner","session"));
  check(!WidgetRequests.matches("owner","session","owner","new-session"));
  check(!WidgetRequests.matches("owner","session","other","session"));check(!WidgetRequests.matches(null,"session","owner","session"));
  // Approval dialog holds focus. No dispatch or request consumption until focus returns.
  UserActionGate gate=new UserActionGate(100);
  check(gate.step(100,true,focus.get())==UserActionGate.Decision.WAIT);
  check(gate.step(150,true,focus.get())==UserActionGate.Decision.WAIT);
  check(dispatches.get()==0&&requests.pending("owner","session").length()==1);
  focus.set(true);check(gate.step(200,true,focus.get())==UserActionGate.Decision.READY);
  check(requests.run(call,id,true,false).getString("status").equals("dispatched"));
  check(gate.step(250,true,true)==UserActionGate.Decision.STOP);
  requests.run(call,id,true,false);check(dispatches.get()==1);check(WidgetRequests.project(requests.pending("owner","session")).length()==0);
  // Pausing/changing owner invalidates the UI wait; a later resume must not launch.
  gate=new UserActionGate(0);check(gate.step(50,false,false)==UserActionGate.Decision.STOP);check(gate.step(100,true,true)==UserActionGate.Decision.STOP);
  gate=new UserActionGate(0);check(gate.step(1499,true,false)==UserActionGate.Decision.WAIT);check(gate.step(1500,true,true)==UserActionGate.Decision.STOP);
  check(WidgetRequests.summary(null).isEmpty());check(WidgetRequests.summary(new JSONArray()).isEmpty());
  JSONArray mixed=new JSONArray().put(new JSONObject().put("status","cancelled")).put(new JSONObject().put("status","user_action_required").put("effect","open_ui")).put(new JSONObject().put("status","approval_required").put("operation","request_permissions"));
  rows=WidgetRequests.project(mixed);check(rows.length()==2);check(WidgetRequests.summary(rows).contains("2개"));check(rows.getJSONObject(1).getString("label").equals("권한 요청"));
  System.out.println("PASS widget approval: scoped metadata without arguments, stale scope rejection, dialog focus handoff, pause/timeout no dispatch, one-shot completion (JVM fixture)");
 }
}
