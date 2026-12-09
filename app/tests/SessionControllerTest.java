import dev.androidagent.probe.*;
import org.json.*;
import java.util.*;

public class SessionControllerTest {
 static class Wire implements SessionController.Transport {
  Map<String,Integer> runs=new HashMap<>();SessionController controller;int next=0;boolean instant;String stopped="";JSONObject last;List<String> prompts=new ArrayList<>();
  public JSONObject call(String method,JSONObject p)throws Exception {
   if(method.equals("thread/start")||method.equals("thread/resume")){
    String instructions=p.getString("developerInstructions");
    check(instructions.contains("AGENTS.md")&&instructions.contains("skills/<name>/SKILL.md")&&instructions.contains("agent.skills"));
    for(String feature:Arrays.asList("plugins","remote_plugin","apps","skill_mcp_dependency_install"))check(!p.getJSONObject("config").getBoolean("features."+feature));}
   if(method.equals("thread/start")){
    Set<String> tools=new HashSet<>();JSONArray specs=p.getJSONArray("dynamicTools");for(int i=0;i<specs.length();i++)tools.add(specs.getJSONObject(i).getString("name"));
    check(tools.contains("device_capabilities")&&tools.contains("device_execute")&&!tools.contains("android_calendar")&&!tools.contains("android_clock")&&!tools.contains("android_clock_status"));check(!p.getString("developerInstructions").contains("calendar.events")&&!p.getString("developerInstructions").contains("android_clock"));check(p.getString("approvalsReviewer").equals("auto_review"));check(p.getJSONArray("environments").length()==1);check(p.getJSONObject("config").getBoolean("features.shell_tool"));check(p.getString("sandbox").equals("workspace-write"));check(p.getString("approvalPolicy").equals("on-request"));return new JSONObject().put("thread",new JSONObject().put("environments",new JSONArray()).put("id","s"+(++next)).put("turns",new JSONArray()));}
   String id=p.getString("threadId");
   if(method.equals("thread/resume"))return new JSONObject().put("thread",new JSONObject().put("environments",new JSONArray()).put("id",id).put("turns",new JSONArray().put(new JSONObject().put("items",new JSONArray().put(new JSONObject().put("id","old").put("type","agentMessage").put("text","Codex history"))))));
   if(method.equals("thread/compact/start")){
    check(p.length()==1);JSONObject turn=new JSONObject().put("id","compact-"+id).put("status","completed");
    controller.notification("turn/started",new JSONObject().put("threadId",id).put("turn",turn));
    controller.notification("turn/completed",new JSONObject().put("threadId",id).put("turn",turn));return new JSONObject();
   }
   if(method.equals("turn/interrupt")){stopped=id+":"+p.getString("turnId");return new JSONObject();}
   last=new JSONObject(p.toString());prompts.add(p.getJSONArray("input").getJSONObject(0).getString("text"));
   int run=runs.getOrDefault(id,0)+1;runs.put(id,run);
   JSONObject turn=new JSONObject().put("id","t-"+id+(run==1?"":"-"+run)).put("status",instant?"completed":"inProgress");
   controller.notification("turn/started",new JSONObject().put("threadId",id).put("turn",turn));
   if(instant)controller.notification("turn/completed",new JSONObject().put("threadId",id).put("turn",turn));
   return new JSONObject().put("turn",turn);
  }
 }
 interface Checked{void run()throws Exception;}
 static void reject(Checked c)throws Exception{try{c.run();throw new AssertionError();}catch(java.io.IOException expected){}}
 static void check(boolean c){if(!c)throw new AssertionError();}
 public static void main(String[]args)throws Exception{
  Wire w=new Wire();SessionController c=new SessionController(w,"/workspace",()->{});w.controller=c;
  String a=c.create(),b=c.create(),d=c.create();c.send(a,"alpha");c.send(b,"beta");
  c.send(d,"third");check(c.activeSessions().size()==3);
  c.stop(d);check(c.busy(a)&&c.busy(b));
  c.notification("turn/completed",new JSONObject().put("threadId",d).put("turn",new JSONObject().put("id","t-"+d).put("status","interrupted")));
  reject(()->c.send(a,"duplicate"));reject(()->c.send(d,"/new"));
  c.notification("item/agentMessage/delta",new JSONObject().put("threadId",a).put("turnId","t-"+a).put("itemId","msg").put("delta","A"));
  c.notification("item/agentMessage/delta",new JSONObject().put("threadId",b).put("turnId","stale-turn").put("itemId","msg").put("delta","WRONG"));
  c.notification("item/agentMessage/delta",new JSONObject().put("threadId","child-agent").put("turnId","t-x").put("itemId","msg").put("delta","HIDDEN"));
  check(c.items(a).getJSONObject(0).getString("text").equals("A"));check(c.items(b).length()==0);
  c.notification("item/completed",new JSONObject().put("threadId",b).put("turnId","t-"+b).put("item",new JSONObject().put("id","img").put("type","imageGeneration").put("status","completed").put("savedPath","/image.png").put("result","BASE64")));
  check(c.items(b).getJSONObject(0).getString("type").equals("imageGeneration"));check(!c.items(b).getJSONObject(0).has("result"));
  c.notification("item/completed",new JSONObject().put("threadId",b).put("turnId","t-"+b).put("item",new JSONObject().put("id","cmd").put("type","commandExecution").put("status","completed").put("exitCode",0)));
  check(c.items(b).length()==2);check(c.currentTurn(b,"t-"+b));check(!c.currentTurn(b,"stale"));
  c.notification("item/completed",new JSONObject().put("threadId",b).put("turnId","t-"+b).put("item",new JSONObject().put("id","web").put("type","webSearch").put("status","completed").put("query","official API documentation")));
  check(c.items(b).getJSONObject(2).getString("type").equals("webSearch"));
  JSONObject compactItem=new JSONObject().put("threadId",a).put("turnId","t-"+a)
      .put("item",new JSONObject().put("id","shrink").put("type","contextCompaction"));
  c.notification("item/started",compactItem);
  check(c.compacting(a,"t-"+a)&&!c.compacting(b,"t-"+b));
  c.notification("item/completed",compactItem);
  check(!c.compacting(a,"t-"+a));
  c.stop(a);check(!c.currentTurn(a,"t-"+a));check(w.stopped.equals(a+":t-"+a));check(c.busy(b));
  c.notification("turn/completed",new JSONObject().put("threadId",a).put("turn",new JSONObject().put("id","t-"+a).put("status","interrupted")));
  check(!c.busy(a));check(c.busy(b));
  w.instant=true;c.send(d,"fast",new JSONObject().put("model","model-b").put("effort","high"));check(w.last.getString("model").equals("model-b"));check(w.last.getString("effort").equals("high"));check(!c.busy(d));check(c.status(d).equals("completed"));
  int submitted=w.prompts.size();c.send(d,"/compact");check(c.turnId(d).equals("compact-"+d)&&!c.busy(d)&&w.prompts.size()==submitted);
  c.send(d,"default reset",new JSONObject().put("model","model-a").put("effort","medium"));check(w.last.getString("model").equals("model-a"));reject(()->c.send(d,"/model"));
  JSONObject p=new JSONObject().put("threadId",b).put("turnId","t-"+b).put("callId","call").put("tool","android_battery_status").put("arguments",new JSONObject());
  check(c.battery(p,()->new JSONObject().put("batteryPercent",55).put("charging",false)).getBoolean("success"));
  reject(()->c.battery(p,()->new JSONObject()));
  c.directory(d,"/workspace/gui-d");w.instant=true;c.send(d,"",new JSONObject(),new JSONArray().put(new JSONObject().put("path","photo.png").put("mime","image/png").put("absolutePath","/workspace/gui-d/photo.png")));
  check(w.last.getString("cwd").equals("/workspace/gui-d"));check(w.last.getJSONArray("input").getJSONObject(1).getString("type").equals("localImage"));
  check(w.last.getJSONArray("input").getJSONObject(1).getString("path").equals("/workspace/gui-d/photo.png"));
  JSONObject clockCall=new JSONObject().put("threadId",b).put("turnId","t-"+b).put("callId","clock-call").put("tool","android_clock").put("namespace",JSONObject.NULL);
  c.validateTool(clockCall);reject(()->c.validateTool(clockCall));
  reject(()->c.validateTool(new JSONObject(clockCall.toString()).put("threadId","child-agent").put("callId","child-clock")));
  reject(()->c.validateTool(new JSONObject(clockCall.toString()).put("turnId","stale").put("callId","stale-clock")));
  c.notification("item/completed",new JSONObject().put("threadId",b).put("turnId","t-"+b).put("item",new JSONObject().put("id","clock-call").put("type","dynamicToolCall").put("tool","android_clock").put("success",true).put("contentItems",new JSONArray().put(new JSONObject().put("type","inputText").put("text","{\"clockActionId\":\"local-card-id\",\"status\":\"pending\"}")))));
  check(c.items(b).toString().contains("local-card-id"));
  JSONObject reviewEvent=new JSONObject().put("threadId",b).put("turnId","t-"+b).put("reviewId","review-1").put("review",new JSONObject().put("status","inProgress"));c.notification("item/autoApprovalReview/started",reviewEvent);check(c.items(b).toString().contains("autoApprovalReview"));reviewEvent.put("review",new JSONObject().put("status","denied").put("rationale","fixture denial"));c.notification("item/autoApprovalReview/completed",reviewEvent);check(c.items(b).toString().contains("fixture denial"));
  c.policy(path->"auto_review");c.send(d,"auto review policy");check(w.last.getString("approvalPolicy").equals("on-request"));check(w.last.getString("approvalsReviewer").equals("auto_review"));check(w.last.getJSONObject("sandboxPolicy").getString("type").equals("workspaceWrite"));check(w.last.getJSONArray("environments").getJSONObject(0).getString("environmentId").equals("local"));
  c.policy(path->"full");c.send(d,"full policy");check(w.last.getString("approvalPolicy").equals("never"));check(w.last.getString("approvalsReviewer").equals("user"));check(w.last.getJSONObject("sandboxPolicy").getString("type").equals("dangerFullAccess"));check(w.last.getJSONArray("environments").length()==1);
  c.policy(path->"manual");c.send(d,"manual policy");check(w.last.getString("approvalsReviewer").equals("user"));check(w.last.getString("approvalPolicy").equals("on-request"));
  c.disconnected();check(!c.busy(b));c.load(b);check(c.items(b).getJSONObject(0).getString("text").equals("Codex history"));
  System.out.println("PASS per-session streaming, stale/child isolation, selected-turn interruption, three overlapping conversations, early completion, tool deduplication, Codex hydration");
 }
}
