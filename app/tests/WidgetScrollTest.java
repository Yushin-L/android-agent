import dev.androidagent.probe.WidgetScroll;
import org.json.*;
public class WidgetScrollTest {
 static void check(boolean x){if(!x)throw new AssertionError();}
 static JSONObject state(String owner,String session,int count)throws Exception{JSONArray rows=new JSONArray();for(int i=0;i<count;i++)rows.put("row");return new JSONObject().put("workspace",owner).put("session",session).put("rows",rows);}
 public static void main(String[] args)throws Exception{
  JSONObject old=state("A","a",30),loading=state("B","b",0),ready=state("B","b",20);
  check(!WidgetScroll.jump(old,loading,false));check(WidgetScroll.pending(old,loading,false));loading.put("scrollPending",true);
  check(WidgetScroll.jump(loading,ready,true));check(!WidgetScroll.pending(loading,ready,true));ready.put("scrollPending",false);
  check(!WidgetScroll.jump(ready,state("B","b",21),true));
  check(WidgetScroll.jump(ready,state("B","new",2),true));
  check(!WidgetScroll.jump(ready,state("B","b",20),false));
  check(WidgetScroll.jump(new JSONObject(),ready,true));
  System.out.println("PASS widget bottom transition: thread switch, deferred history, one-shot scrolling, new session, cached restart");
 }
}
