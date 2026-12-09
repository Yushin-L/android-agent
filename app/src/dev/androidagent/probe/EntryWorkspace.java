package dev.androidagent.probe;

import org.json.*;

/** The floating entry selects GUI metadata only: it must not create a model session or send a turn. */
public final class EntryWorkspace {
    private EntryWorkspace() {}
    public static JSONObject resolve(WorkspaceStore store,String preferred)throws Exception{
        JSONArray all=store.list();
        for(int i=0;i<all.length();i++){
            JSONObject item=all.getJSONObject(i);
            if(item.getString("id").equals(preferred))return item;
        }
        if(all.length()>0)return all.getJSONObject(0);
        return store.get(store.create("내 대화"));
    }
}
