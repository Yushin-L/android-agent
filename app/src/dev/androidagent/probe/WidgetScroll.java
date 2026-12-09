package dev.androidagent.probe;
import org.json.*;

/** Hold a one-shot bottom request through asynchronous session hydration. */
public final class WidgetScroll {
    private static boolean requested(JSONObject before,JSONObject after){
        JSONArray old=before.optJSONArray("rows");
        return !before.optString("workspace").equals(after.optString("workspace"))
            ||!before.optString("session").equals(after.optString("session"))
            ||before.optBoolean("scrollPending",old==null||old.length()==0);
    }
    public static boolean jump(JSONObject before,JSONObject after,boolean loaded){JSONArray rows=after.optJSONArray("rows");return requested(before,after)&&loaded&&rows!=null&&rows.length()>0;}
    public static boolean pending(JSONObject before,JSONObject after,boolean loaded){return requested(before,after)&&!jump(before,after,loaded);}
}
