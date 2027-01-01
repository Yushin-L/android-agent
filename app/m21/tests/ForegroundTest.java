package dev.androidagent.probe;

import org.json.JSONObject;
import org.json.JSONArray;
import java.io.IOException;

public final class ForegroundTest {
    private static JSONObject reply() throws Exception {
        return new JSONObject().put("success",true).put("contentItems",new JSONArray());
    }
    public static void main(String[] args) throws Exception {
        DeviceCapabilities registry = new DeviceCapabilities();
        registry.register(new DeviceCapabilities.ForegroundBackend() {
            public String id() { return "test.screen"; }
            public void visible(Object activity, String w, String s, boolean v) {}
            public JSONObject describe(DeviceCapabilities.Call call) { return new JSONObject(); }
            public JSONObject execute(DeviceCapabilities.Call call,String op,JSONObject params) throws Exception {
                call.attachApprovedJpeg("bTIx");
                return new JSONObject();
            }
        });
        JSONObject request = new JSONObject().put("capability","test.screen").put("operation","observe")
                .put("arguments",new JSONObject());
        DeviceCapabilities.Call direct = new DeviceCapabilities.Call("w","s","t","i",()->false);
        for (DeviceCapabilities.Call blocked : new DeviceCapabilities.Call[]{
                direct.nested("nested"), new DeviceCapabilities.Call("w","s","","i",()->false)}) {
            try { registry.invoke(blocked,"device_execute",request); throw new AssertionError(); }
            catch (IOException expected) { if (!"DIRECT_TURN_REQUIRED".equals(expected.getMessage())) throw expected; }
        }
        registry.invoke(direct,"device_execute",request);
        if (!direct.withActivity(reply()).toString().contains("image/jpeg")) throw new AssertionError();
        if (direct.withActivity(reply()).toString().contains("image/jpeg")) throw new AssertionError();
        DeviceCapabilities.Call cancelled = new DeviceCapabilities.Call("w","s","t","i",()->true);
        cancelled.attachApprovedJpeg("bTIx");
        if (cancelled.withActivity(reply()).toString().contains("image/jpeg")) throw new AssertionError();
        System.out.println("PASS direct turn, no nesting, cancellation and single image attachment");
    }
}
