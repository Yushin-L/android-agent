package dev.androidagent.probe;

import java.nio.file.*;
import java.util.*;
import org.json.*;

/** A display name or a previous handoff must never opt an ordinary chat into computer use. */
public final class ChromeSessionTest {
    public static void main(String[] args)throws Exception {
        Path path=Files.createTempDirectory("chrome-workspace").resolve("spaces.json");
        WorkspaceStore store=new WorkspaceStore(path);
        String ordinary=store.create("Chrome 가상 화면"), chrome=store.chromeWorkspace();
        store=new WorkspaceStore(path);
        if (store.list().length()!=1 || store.allWorkspaces().length()!=2
                || !ordinary.equals(store.list().getJSONObject(0).getString("id"))
                || ordinary.equals(chrome) || !chrome.equals(store.chromeWorkspace())
                || store.chromeOnly(ordinary) || !store.chromeOnly(chrome)) throw new AssertionError();
        List<JSONObject> starts=new ArrayList<>();
        SessionController sessions=new SessionController((method,params)->{
            if (!method.equals("thread/start")) throw new AssertionError(method);
            starts.add(params);
            return new JSONObject().put("thread",new JSONObject().put("id","t"+starts.size()));
        }, "/normal",()->{});
        store.attach(ordinary,sessions.create("/normal"));
        store.attach(chrome,sessions.createChrome("/private"));
        store.attach(ordinary,sessions.create("/normal"));
        store.attach(chrome,sessions.createChrome("/private"));
        for(int i=0;i<starts.size();i++){
            JSONObject p=starts.get(i);
            boolean handoff=i%2==1;
            if (p.optBoolean("chromeHandoff")!=handoff
                    || store.chromeOnly(store.owner("t"+(i+1)))!=handoff) throw new AssertionError();
            JSONArray tools=p.getJSONArray("dynamicTools");
            if (handoff) {
                if (!tools.toString().equals(DeviceCapabilities.specs().toString())
                        || !"on-request".equals(p.getString("approvalPolicy")))throw new AssertionError();
            } else if (tools.length()<=2 || !tools.toString().contains("device_execute")
                    || p.has("chromeHandoff")) throw new AssertionError();
        }
        System.out.println("PASS private Chrome workspace, fresh handoffs and unchanged regular tool scope");
    }
}
