package dev.androidagent.probe;

import org.json.*;
import java.util.*;

public final class SharedCatalogTest {
    public static void main(String[] args)throws Exception {
        SharedCatalog catalog=new SharedCatalog(new JSONObject("{spaces:[{id:'a',title:'일반'},{id:'b',title:'일반'},{id:'c'}],"
            +"chats:[{space:'a',id:'recent'},{space:'b',id:'other'},{space:'a',id:'older'},{space:'deleted',id:'stale'}]}"));
        SharedCatalog.Space a=catalog.spaces.get("a"),b=catalog.spaces.get("b");
        if(catalog.spaces.size()!=3||a.chats.size()!=2||b.chats.size()!=1||!catalog.spaces.get("c").chats.isEmpty()
            ||!a.chats.get(0).getString("id").equals("recent")||!b.chats.get(0).getString("id").equals("other"))
            throw new AssertionError("workspace identity, latest conversation or empty workspace lost");
        JSONObject recent=new JSONObject().put("id","recent"),older=new JSONObject().put("id","older");
        JSONObject workspace=new JSONObject().put("id","a").put("activeSession","recent").put("sessions",new JSONArray().put(recent).put(older));
        JSONObject snapshot=new JSONObject().put("workspace","a").put("session","older");
        if(!WidgetSelection.session(null,snapshot,workspace).equals("older")||
            !WidgetSelection.session(null,new JSONObject(),workspace).equals("recent")||
            !WidgetSelection.session("older",null,workspace).equals("older")||
            !WidgetSelection.session("recent",null,workspace).equals("recent")||
            !WidgetSelection.session("deleted",null,workspace).isEmpty()||
            !WidgetSelection.session("other",null,workspace).isEmpty())throw new AssertionError("widget session migration or isolation");
        if(!SharedCatalog.chatTitle(new JSONObject().put("title","새 대화").put("firstPrompt","웹에서 시작한 대화")).equals("웹에서 시작한 대화"))
            throw new AssertionError("widget chat label");
        System.out.println("PASS widget selection: preserve shown chat on migration, independent pins and removed sessions");
        System.out.println("PASS native catalog: same-name workspaces, conversation scope/order, empty workspace and stale chat");
    }
}
