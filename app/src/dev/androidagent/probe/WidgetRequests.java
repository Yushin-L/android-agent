package dev.androidagent.probe;

import org.json.*;

/** Minimal display metadata. Arguments and approval authority never enter RemoteViews. */
public final class WidgetRequests {
    public static JSONArray project(JSONArray pending)throws Exception{
        JSONArray out=new JSONArray();
        for(int i=0;i<pending.length();i++){
            JSONObject r=pending.getJSONObject(i);String status=r.optString("status");
            if(status.equals("approval_required")||status.equals("user_action_required"))
                out.put(new JSONObject().put("label",label(r)));
        }
        return out;
    }
    public static String label(JSONObject r){
        if(r.optString("effect").equals("open_ui"))return "앱 열기";
        if(r.optString("operation").equals("request_permissions"))return "권한 요청";
        return "외부 작업";
    }
    public static String summary(JSONArray rows){
        if(rows==null||rows.length()==0)return "";
        return rows.optJSONObject(0).optString("label","외부 작업")+" · 실행 요청 "+rows.length()+"개 확인";
    }
    public static boolean matches(String expectedOwner,String expectedSession,String owner,String session){
        return expectedOwner!=null&&!expectedOwner.isEmpty()&&expectedSession!=null&&!expectedSession.isEmpty()
            &&expectedOwner.equals(owner)&&expectedSession.equals(session);
    }
}
