import dev.androidagent.probe.*;
import org.json.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;

public class NetworkCapabilityTest {
    interface Work{void run()throws Exception;}
    static void check(boolean value){if(!value)throw new AssertionError();}
    static void reject(Work action)throws Exception{try{action.run();throw new AssertionError();}catch(Exception expected){}}
    static DeviceCapabilities.Call call(String id){return new DeviceCapabilities.Call("gui","session","turn",id,()->false);}
    static JSONObject request(String method)throws Exception{return new JSONObject().put("url","https://example.invalid/api/items").put("method",method).put("headers",new JSONObject().put("Authorization","Bearer test-only-secret"));}
    public static void main(String[] ignored)throws Exception{
        Path root=Files.createTempDirectory("http-test"),path=root.resolve("receipts.json");AtomicInteger calls=new AtomicInteger();AtomicBoolean lost=new AtomicBoolean();
        NetworkCapability.Transport transport=(a,c)->{calls.incrementAndGet();if(lost.get())throw new java.io.IOException("lost response");return new JSONObject().put("httpStatus",201).put("body","{\"id\":123,\"name\":\"fixture\"}");};
        NetworkCapability network=new NetworkCapability(path,transport);JSONObject post=request("POST").put("body","{\"private\":\"not in receipt\"}");
        check(network.execute(call("1"),"request",post).getJSONObject("response").getInt("httpStatus")==201);
        check(network.execute(call("2"),"request",post).getString("status").equals("unknown_outcome")&&calls.get()==1);
        NetworkCapability restored=new NetworkCapability(path,transport);restored.execute(call("3"),"request",post);check(calls.get()==1);
        String persisted=new String(Files.readAllBytes(path),java.nio.charset.StandardCharsets.UTF_8);check(!persisted.contains("test-only-secret")&&!persisted.contains("example.invalid")&&!persisted.contains("private"));
        lost.set(true);JSONObject changed=new JSONObject(post.toString()).put("body","different");check(restored.execute(call("4"),"request",changed).getString("status").equals("unknown_outcome"));int sent=calls.get();restored.execute(call("5"),"request",changed);check(calls.get()==sent);
        reject(()->restored.execute(call("6"),"request",request("GET")));lost.set(false);
        check(restored.execute(call("7"),"receipts",new JSONObject()).getJSONArray("receipts").length()==2);
        check(restored.execute(new DeviceCapabilities.Call("other","other","t","c",()->false),"receipts",new JSONObject()).getJSONArray("receipts").length()==0);
        reject(()->restored.execute(call("8"),"request",new JSONObject().put("url","http://example.invalid").put("method","GET")));
        reject(()->restored.execute(call("9"),"request",request("GET").put("body","bad")));
        reject(()->restored.execute(call("10"),"request",request("POST").put("headers",new JSONObject().put("X-Test","a\r\nb"))));
        reject(()->restored.execute(new DeviceCapabilities.Call("gui","s","t","c",()->true),"request",post));
        // Failure to record intent prevents the network write.
        Path broken=root.resolve("broken.json");NetworkCapability blocked=new NetworkCapability(broken,transport);Files.createDirectory(broken);Files.write(broken.resolve("keep"),new byte[]{1});int before=calls.get();reject(()->blocked.execute(call("11"),"request",post));check(calls.get()==before);
        // Agent-authored code can use a different service API without an app-specific Java backend.
        DeviceCapabilities registry=new DeviceCapabilities();registry.register(restored);WorkspaceFiles files=new WorkspaceFiles(root.resolve("workspaces"),root.resolve("tmp"));String gui=UUID.randomUUID().toString();AgentCode code=new AgentCode(files,root.resolve("skills"),registry,"guide");registry.register(code);
        files.write(gui,"service.js","var r=device.call('network.http','request',{url:input.url,method:'GET'}).response;assert(r.httpStatus===201);var item=JSON.parse(r.body);assert(typeof item.id==='number');return {id:item.id};",false);
        JSONObject result=code.execute(new DeviceCapabilities.Call(gui,"session","turn","run",()->false),"run",new JSONObject().put("path","service.js").put("input",new JSONObject().put("url","https://another.example.invalid/public-api")));
        check(result.getJSONObject("result").getInt("id")==123);
        restored.removeWorkspace("gui");check(restored.execute(call("12"),"receipts",new JSONObject()).getJSONArray("receipts").length()==0);
        System.out.println("PASS generic HTTPS contract, metadata-only durable write claim, restart/no resend, lost reply, scope/cancel/input guards, pre-write persistence failure; JS calls a new service URL with unchanged backend. Network transport is a fixture, not authenticated API verification.");
    }
}
