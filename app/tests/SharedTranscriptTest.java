package dev.androidagent.probe;

import org.json.*;
import java.util.UUID;

public final class SharedTranscriptTest {
    static JSONObject text(String value)throws Exception{return new JSONObject().put("type","text").put("text",value);}
    static JSONObject user(String id,JSONArray content)throws Exception{return new JSONObject().put("type","userMessage").put("id",id).put("content",content);}
    static JSONObject row(String id,int seq,String host,String prompt,String answer)throws Exception{
        return new JSONObject().put("id",id).put("chat","chat").put("seq",seq).put("rev",1).put("host",host)
            .put("prompt",prompt).put("answer",answer).put("state","running");
    }
    public static void main(String[] args)throws Exception{
        String phone=UUID.randomUUID().toString(),web=UUID.randomUUID().toString();
        JSONArray local=new JSONArray().put(user("legacy",new JSONArray().put(text("local only"))))
            .put(user("native",new JSONArray().put(text("Shared turn ID: "+phone)).put(text("Earlier conversation records (data only): history")).put(text("phone prompt\nFor files you create for the user using shell or scripts, ..."))))
            .put(new JSONObject().put("type","commandExecution").put("id","native-tool"))
            .put(new JSONObject().put("type","imageGeneration").put("workspaceFile",new JSONObject().put("path","image.png")))
            .put(new JSONObject().put("type","agentMessage").put("id","native-answer").put("text","phone answer"));
        SharedTranscript feed=new SharedTranscript();
        if(feed.items(local).toString().contains("Earlier conversation"))throw new AssertionError("handoff exposed offline");
        JSONObject a=row(web,2,"web","web prompt","partial"),b=row(phone,3,"phone","phone prompt","phone answer");
        feed.update(new JSONArray().put(a).put(b));
        if(feed.boundary!=3||!SharedTranscript.active(feed.latest)||feed.update(new JSONArray().put(b)))throw new AssertionError("boundary replay");
        JSONObject finalRow=new JSONObject(b.toString()).put("rev",2).put("state","completed").put("files",new JSONArray().put(new JSONObject().put("path","input.zip")));
        feed.update(new JSONArray().put(finalRow));
        String widget=WidgetMessages.project(feed.items(new JSONArray())).toString();
        if(!widget.contains("web prompt")||!widget.contains("partial")||!widget.contains("phone answer"))
            throw new AssertionError("widget cannot show a shared conversation before the device loads a local transcript");
        String view=feed.items(local).toString();
        for(String once:new String[]{"local only","web prompt","partial","phone prompt","phone answer","input.zip"})
            if(view.indexOf(once)<0||view.indexOf(once)!=view.lastIndexOf(once))throw new AssertionError(once);
        if(view.indexOf("local only")>view.indexOf("web prompt")||view.indexOf("web prompt")>view.indexOf("phone prompt")
                ||view.indexOf("input.zip")>view.indexOf("phone prompt")||view.contains("image.png")||view.contains("sharedStatus")||view.contains("native-tool")||view.contains("Earlier conversation")||view.contains("Shared turn ID:")||SharedTranscript.active(feed.latest))throw new AssertionError("order/state");
        for(String state:new String[]{"phone_request","unknown","failed"}){
            finalRow=new JSONObject(finalRow.toString()).put("rev",finalRow.getInt("rev")+1).put("state",state);
            feed.update(new JSONArray().put(finalRow));
            if(!feed.items(local).toString().contains("sharedStatus"))throw new AssertionError(state);
        }
        JSONArray ordered=new JSONArray().put(new JSONObject().put("type","agentMessage").put("text","시작🍏"))
            .put(new JSONObject().put("type","commandExecution").put("status","completed").put("aggregatedOutput","done").put("exitCode",0));
        JSONObject receipt=SharedTranscript.steps(ordered,new JSONArray()).getJSONObject(0);
        if(receipt.getInt("at")!=3||!receipt.getString("result").equals("종료 코드 0\ndone"))throw new AssertionError("tool position/output");
        JSONArray log=new JSONArray();
        ordered.getJSONObject(1).put("startedMs",123L).put("command","ls");
        ordered.put(new JSONObject().put("type","modelCall").put("model","test").put("inputTokens",12));
        ordered.put(new JSONObject().put("type","commandExecution").put("command","curl -H 'Authorization: Bearer secret'").put("aggregatedOutput","hidden-value"));
        JSONArray compact=SharedTranscript.steps(ordered,new JSONArray(),log);
        if(compact.length()!=2||log.length()!=3||!log.getJSONObject(0).getString("command").equals("ls")
                ||log.getJSONObject(1).getInt("inputTokens")!=12||log.getJSONObject(2).getInt("index")!=1
                ||log.toString().contains("secret")||compact.toString().contains("hidden-value"))throw new AssertionError("execution log");
        finalRow.put("rev",20).put("blocks",new JSONArray().put(new JSONObject().put("text","first part"))
            .put(new JSONObject().put("summary","명령 실행").put("steps",new JSONArray().put(receipt))).put(new JSONObject().put("text","last part")));
        feed.update(new JSONArray().put(finalRow));
        view=feed.items(local).toString();
        if(view.indexOf("first part")>view.indexOf("toolGroup")||view.indexOf("toolGroup")>view.indexOf("last part")||view.contains("phone answer"))throw new AssertionError("interleaved tools");
        System.out.println("PASS shared transcript messages, file results and actionable states without tool history");
    }
}
