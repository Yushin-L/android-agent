import dev.androidagent.probe.*;
import org.json.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class NotionSkillTest {
 static int calls; static JSONObject sent, reply; static AgentCode runner; static DeviceCapabilities.Call context;
 static final String ID="11111111-1111-1111-1111-111111111111";
 static void check(boolean b){if(!b)throw new AssertionError();}
 static JSONObject arg(String op)throws Exception{return new JSONObject().put("op",op);}
 static JSONObject run(JSONObject input)throws Exception{calls=0;sent=null;return runner.execute(context,"run_skill",new JSONObject().put("name","notion-api").put("revision",1).put("input",input)).getJSONObject("result");}
 static void response(int code,JSONObject body)throws Exception{reply=new JSONObject().put("status","read").put("requestId","fixture-http-id").put("response",new JSONObject().put("httpStatus",code).put("body",body.toString()));}
 static void route(String method,String suffix){check(calls==1);check(sent.optString("url").equals("https://api.notion.com/v1"+suffix));check(sent.optString("method").equals(method));check(sent.optString("credential").equals("notion.personal"));check(!sent.getJSONObject("headers").has("Authorization"));check(sent.getJSONObject("headers").optString("Notion-Version").equals("2026-03-11"));}
 public static void main(String[] args)throws Exception{
  JSONObject pack=SkillPackage.validate(new String(Files.readAllBytes(Paths.get(args[0])),StandardCharsets.UTF_8));
  Path temp=Files.createTempDirectory("notion-skill-");DeviceCapabilities registry=new DeviceCapabilities();WorkspaceFiles files=new WorkspaceFiles(temp.resolve("files"),temp.resolve("tmp"));
  registry.register(new DeviceCapabilities.Backend(){public String id(){return "network.http";}public JSONObject describe(DeviceCapabilities.Call c)throws Exception{return new JSONObject().put("status","ready");}public JSONObject execute(DeviceCapabilities.Call c,String op,JSONObject input)throws Exception{check(op.equals("request"));calls++;sent=input;return new JSONObject(reply.toString());}});
  registry.register(new DeviceCapabilities.Backend(){public String id(){return "credentials";}public JSONObject describe(DeviceCapabilities.Call c)throws Exception{return new JSONObject().put("status","ready").put("version",1);}public JSONObject execute(DeviceCapabilities.Call c,String op,JSONObject input)throws Exception{throw new AssertionError("script must not read tokens");}});
  runner=new AgentCode(files,temp.resolve("library"),registry,"fixture");context=new DeviceCapabilities.Call(UUID.randomUUID().toString(),"session","turn","test",()->false);
  runner.skills.execute(context,"create",new JSONObject().put("package",pack));check(runner.skills.snapshot(context.workspace,"notion-api",1).getJSONObject("verification").getString("level").equals("unverified"));
  response(200,new JSONObject().put("object","user").put("id",ID));check(run(arg("whoami")).getBoolean("ok"));route("GET","/users/me");
  for(String[] operation:new String[][]{{"page","/pages/"},{"markdown","/pages/"},{"block","/blocks/"},{"database","/databases/"},{"data_source","/data_sources/"}}){run(arg(operation[0]).put("id",ID.replace("-","")));route("GET",operation[1]+ID+(operation[0].equals("markdown")?"/markdown":""));}
  response(200,new JSONObject().put("object","list").put("results",new JSONArray()).put("has_more",true).put("next_cursor","next"));
  JSONObject out=run(arg("search").put("body",new JSONObject().put("query","회의록")));route("POST","/search");check(new JSONObject(sent.getString("body")).getInt("page_size")==10);check(out.getBoolean("readOnly")&&out.getJSONObject("data").getBoolean("has_more"));
  run(arg("query").put("id",ID).put("body",new JSONObject().put("start_cursor","next").put("filter",new JSONObject().put("property","Status").put("status",new JSONObject().put("equals","Done")))));route("POST","/data_sources/"+ID+"/query");check(new JSONObject(sent.getString("body")).getString("start_cursor").equals("next"));
  run(arg("children").put("id",ID).put("page_size",3).put("start_cursor","a&b/+"));route("GET","/blocks/"+ID+"/children?page_size=3&start_cursor=a%26b%2F%2B");
  JSONObject create=new JSONObject().put("parent",new JSONObject().put("page_id",ID)).put("properties",new JSONObject()).put("markdown","# 제목\n본문");
  out=run(arg("create_page").put("body",create));route("POST","/pages");check(!out.getBoolean("readOnly"));check(new JSONObject(sent.getString("body")).getString("markdown").contains("본문"));
  run(arg("create_page").put("body",new JSONObject().put("parent",new JSONObject().put("workspace",true)).put("properties",new JSONObject())));route("POST","/pages");
  run(arg("update_page").put("id",ID).put("body",new JSONObject().put("in_trash",false)));route("PATCH","/pages/"+ID);
  JSONObject append=new JSONObject().put("children",new JSONArray().put(new JSONObject().put("object","block").put("type","paragraph").put("paragraph",new JSONObject().put("rich_text",new JSONArray())))).put("position",new JSONObject().put("type","end"));
  run(arg("append_blocks").put("id",ID).put("body",append));route("PATCH","/blocks/"+ID+"/children");
  for(JSONObject bad:Arrays.asList(arg("page").put("id","../users/me"),arg("page").put("id","https://evil.invalid"),arg("whoami").put("credential","Bearer secret"),arg("whoami").put("headers",new JSONObject()),arg("search").put("body",new JSONObject().put("page_size",0)),arg("whoami").put("body",new JSONObject()),arg("delete_everything"),arg("update_page").put("id",ID).put("body",new JSONObject().put("erase_content",true)),arg("create_page").put("body",new JSONObject().put("properties",new JSONObject())),arg("create_page").put("body",new JSONObject(create.toString()).put("children",new JSONArray())),arg("create_page").put("body",new JSONObject(create.toString()).put("parent",new JSONObject().put("page_id",ID).put("workspace",true))))){out=run(bad);check(!out.getBoolean("ok")&&out.getString("status").equals("invalid_input")&&calls==0);}
  for(String state:Arrays.asList("approval_required","unknown_outcome","policy_changed","cancelled")){reply=new JSONObject().put("status",state).put("requestId","pending-fixture");out=run(arg("create_page").put("body",create));check(calls==1&&!out.getBoolean("ok")&&out.getString("requestId").equals("pending-fixture")&&out.getString("status").equals(state));}
  for(int code:new int[]{401,403,404,429,503,529}){JSONObject details=new JSONObject().put("retry_after","60").put("committed_resource_id",ID);response(code,new JSONObject().put("object","error").put("code","fixture_error").put("additional_data",details));out=run(arg("create_page").put("body",create));check(calls==1&&!out.getBoolean("ok")&&out.getInt("httpStatus")==code&&out.getJSONObject("data").getJSONObject("additional_data").getString("committed_resource_id").equals(ID));}
  reply=new JSONObject().put("status","read").put("requestId","malformed").put("response",new JSONObject().put("httpStatus",200).put("body","null"));out=run(arg("whoami"));check(calls==1&&out.getString("status").equals("invalid_response"));
  response(200,new JSONObject().put("object","page_markdown").put("id",ID).put("markdown",new String(new char[61000]).replace('\0','a')));out=run(arg("markdown").put("id",ID));check(calls==1&&out.getString("status").equals("response_too_large")&&!out.has("data"));
  out=run(arg("create_page").put("body",new JSONObject(create.toString()).put("markdown",new String(new char[21000]).replace('\0','한'))));check(calls==0&&out.getString("status").equals("invalid_input"));
  response(200,new JSONObject().put("object","user"));out=run(arg("whoami").put("credential","notion.work"));check(calls==1&&sent.getString("credential").equals("notion.work"));
  System.out.println("PASS registry package validation + unverified local install/run_skill on actual Rhino; 12 routes, credential reference/fixed origin/version, UTF-8 size, pagination, parent/body validation, no retry on pending/unknown/HTTP errors, malformed/oversize response. HTTP is a fixture; no live PAT or device claim.");
 }
}
