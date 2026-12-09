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
        System.out.println("PASS native catalog: same-name workspaces, conversation scope/order, empty workspace and stale chat");
    }
}
