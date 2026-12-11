package dev.androidagent.probe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The server orders conversations by most recent activity. Keep that order inside each workspace. */
final class SharedCatalog {
    static final class Space {
        final JSONObject record;
        final String id;
        final List<JSONObject> chats=new ArrayList<>();
        Space(JSONObject row)throws JSONException {
            record=row;
            id=row.getString("id");
        }
    }
    static String chatTitle(JSONObject chat){
        String title=chat.optString("title","새 대화");
        if(!chat.isNull("firstPrompt")&&(title.equals("새 대화")||title.matches("대화 [0-9].*"))){
            String prompt=chat.optString("firstPrompt").trim().replaceAll("\\s+"," ");
            if(!prompt.isEmpty())return prompt;
        }
        return title;
    }
    final Map<String,Space> spaces=new LinkedHashMap<>();

    SharedCatalog(JSONObject response)throws JSONException {
        JSONArray workspaces=response.getJSONArray("spaces");
        for(int i=0;i<workspaces.length();i++){
            Space space=new Space(workspaces.getJSONObject(i));
            spaces.put(space.id,space);
        }
        JSONArray chats=response.getJSONArray("chats");
        for(int i=0;i<chats.length();i++){
            JSONObject chat=chats.getJSONObject(i);
            Space space=spaces.get(chat.getString("space"));
            if(space!=null)space.chats.add(chat);
        }
    }
}
