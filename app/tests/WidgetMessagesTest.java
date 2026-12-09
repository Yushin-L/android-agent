import dev.androidagent.probe.WidgetMessages;
import org.json.*;
public class WidgetMessagesTest {
 static void check(boolean x){if(!x)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
  JSONArray input=new JSONArray().put(new JSONObject().put("type","userMessage").put("content",new JSONArray()
   .put(new JSONObject().put("type","text").put("text","파일을 정리해 줘"))
   .put(new JSONObject().put("type","text").put("text","Attached workspace file: folders/report.pdf"))
   .put(new JSONObject().put("type","localImage").put("path","/data/private/token-image.png"))))
   .put(new JSONObject().put("type","dynamicToolCall").put("output","SECRET_TOOL_PAYLOAD"))
   .put(new JSONObject().put("type","agentMessage").put("text","확인했어요"));
  JSONArray rows=WidgetMessages.project(input);String rendered=rows.toString();
  check(rows.length()==2);check(rendered.contains("report.pdf"));check(!rendered.contains("folders/"));check(!rendered.contains("/data/"));check(!rendered.contains("SECRET_TOOL_PAYLOAD"));
  check(rows.getJSONObject(0).getString("role").equals("나"));check(rows.getJSONObject(1).getString("text").equals("확인했어요"));
  JSONArray many=new JSONArray();for(int i=0;i<200;i++)many.put(new JSONObject().put("type","agentMessage").put("text","message-"+i));
  rows=WidgetMessages.project(many);check(rows.length()<=82);check(rows.toString().contains("message-199"));check(!rows.toString().contains("message-0\""));check(rows.getJSONObject(0).getString("role").equals("표시 범위"));
  char[] large=new char[1000000];java.util.Arrays.fill(large,'가');rows=WidgetMessages.project(new JSONArray().put(new JSONObject().put("type","agentMessage").put("text",new String(large))));
  check(rows.toString().length()<60000);for(int i=0;i<rows.length();i++)check(rows.getJSONObject(i).getString("text").length()<=1000);
  check(WidgetMessages.project(new JSONArray()).length()==0);
  System.out.println("PASS widget projection: user/agent ordering, attachments without paths, no tool payload, bounded long/recent history, empty state");
 }
}
