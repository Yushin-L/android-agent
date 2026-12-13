package dev.androidagent.probe;

import org.json.*;

/** Verify the Android SessionController sends one new turn with history as separate input. */
public class SharedHandoffTest {
    public static void main(String[] args)throws Exception {
        JSONObject captured=new JSONObject();
        SessionController controller=new SessionController((method,p)->{
            if(method.equals("thread/resume"))return new JSONObject().put("thread",new JSONObject().put("id","session"));
            if(method.equals("turn/steer")){
                captured.put("steer",p);
                return new JSONObject().put("turnId","native");
            }
            if(!method.equals("turn/start")||captured.has("input"))throw new AssertionError(method);
            captured.put("input",p.getJSONArray("input"));
            return new JSONObject().put("turn",new JSONObject().put("id","native"));
        },"/workspace",()->{});
        JSONArray history=new JSONArray().put(new JSONObject().put("prompt","후보").put("answer","사과, 배").put("host","web"));
        String pinned=".shared-inputs/abc/그림.jpg";
        JSONArray refs=new JSONArray().put(new JSONObject().put("path","memo.txt").put("image",false))
            .put(new JSONObject().put("path",pinned).put("image",true).put("workingPath","그림.jpg"));
        controller.send("session","두 번째 확인",new JSONObject(),refs,history,"turn");
        if(controller.steer("session","older","test","stale",refs)||captured.has("steer"))throw new AssertionError("stale turn");
        if(!controller.steer("session","native","test","추가 지시",refs))throw new AssertionError("active turn");
        JSONObject steer=captured.getJSONObject("steer");
        if(!steer.getString("expectedTurnId").equals("native")||!steer.getString("clientUserMessageId").equals("test")
            ||!steer.getJSONArray("input").getJSONObject(0).getString("text").equals("추가 지시"))throw new AssertionError(steer);
        JSONArray parts=captured.getJSONArray("input");
        if(parts.length()!=4||!parts.getJSONObject(0).getString("text").equals("Shared turn ID: turn")
            ||!parts.getJSONObject(1).getString("text").contains("사과, 배")
            ||!parts.getJSONObject(2).getString("text").equals("두 번째 확인"))throw new AssertionError(parts);
        JSONArray extra=steer.getJSONArray("input");
        if(extra.length()!=2)throw new AssertionError(extra);
        for(JSONObject image:new JSONObject[]{parts.getJSONObject(3),extra.getJSONObject(1)})
            if(!image.getString("type").equals("localImage")||!image.getString("path").equals(pinned))throw new AssertionError(image);
        System.out.println("PASS Android context handoff and pinned images on turn/start and turn/steer");
    }
}
