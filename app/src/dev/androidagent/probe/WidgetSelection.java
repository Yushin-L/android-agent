package dev.androidagent.probe;

import org.json.JSONArray;
import org.json.JSONObject;

final class WidgetSelection {
    static String session(String pinned,JSONObject snapshot,JSONObject workspace){
        String target=pinned;
        if(target==null){
            // Old versions stored only the workspace. Migrate the chat visible on the widget first.
            target=workspace.optString("id").equals(snapshot.optString("workspace"))?snapshot.optString("session"):"";
            if(target.isEmpty())target=workspace.optString("activeSession");
        }
        JSONArray sessions=workspace.optJSONArray("sessions");
        for(int i=0;sessions!=null&&i<sessions.length();i++){
            JSONObject row=sessions.optJSONObject(i);
            if(row!=null&&target.equals(row.optString("id")))return target;
        }
        return "";
    }
}
