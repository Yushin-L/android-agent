import dev.androidagent.probe.*;
import org.json.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
public final class GenericRuntimeTest {
 interface Work {void run()throws Exception;}
 static void check(boolean b){if(!b)throw new AssertionError();}
 static void reject(Work w)throws Exception{try{w.run();throw new AssertionError();}catch(java.io.IOException expected){}}
 public static void main(String[] ignored)throws Exception{
        ScriptRuntime runtime=new ScriptRuntime();ScriptRuntime.Host nohost=(c,o,a,i)->{throw new java.io.IOException("UNEXPECTED_HOST_CALL");};
        check(runtime.run("assert(typeof Packages==='undefined' && typeof java==='undefined');return {sum:input.a+1};",new JSONObject().put("a",2),nohost,()->false).value.getInt("sum")==3);
        reject(()->runtime.run("function f(){return f();}return {v:f()};",new JSONObject(),nohost,()->false));
        reject(()->runtime.run("while(true){}",new JSONObject(),nohost,()->false));
        reject(()->runtime.run("return {};",new JSONObject(),nohost,()->true));
        reject(()->runtime.run("try {assert(false);} catch(e){} return {};",new JSONObject(),nohost,()->false));
        reject(()->runtime.run("try {device.call('bad','bad',{});} catch(e){} return {};",new JSONObject(),nohost,()->false));
        reject(()->runtime.run("return {v:java.lang.System.getProperty('user.home')};",new JSONObject(),nohost,()->false));
        reject(()->runtime.run("device.call('agent.code','run',{});return {};",new JSONObject(),nohost,()->false));
        reject(()->runtime.run("return 1;",new JSONObject(),nohost,()->false));
        AtomicBoolean cancel=new AtomicBoolean();reject(()->runtime.run("device.call('test','read',{});while(true){}",new JSONObject(),(c,o,a,i)->{cancel.set(true);return new JSONObject().put("status","read");},cancel::get));
        reject(()->runtime.run("for(var i=0;i<40;i++)device.call('test','read',{});return {};",new JSONObject(),(c,o,a,i)->new JSONObject().put("status","read"),()->false));

        Path root=Files.createTempDirectory("generic-code");WorkspaceFiles files=new WorkspaceFiles(root.resolve("files"),root.resolve("tmp"));String gui=UUID.randomUUID().toString();DeviceCapabilities registry=new DeviceCapabilities();AgentCode code=new AgentCode(files,root.resolve("skills"),registry,"generic guide");registry.register(code);
        DeviceCapabilities.Call call=new DeviceCapabilities.Call(gui,"s","t","c",()->false);
        for(String removed:new String[]{"calendar.events","android_clock","android_calendar"})reject(()->registry.invoke(call,DeviceCapabilities.EXECUTE,new JSONObject().put("capability",removed).put("operation","status").put("arguments",new JSONObject())));
        files.write(gui,"sum.js","assert(Array.isArray(input.values));return {sum:input.values.reduce(function(a,b){assert(typeof b==='number');return a+b;},0)};",false);
        JSONObject result=code.execute(call,"run",new JSONObject().put("path","sum.js").put("input",new JSONObject().put("values",new JSONArray().put(2).put(3))));check(result.getJSONObject("result").getInt("sum")==5);
        JSONObject save=new JSONObject().put("runId",result.getString("runId")).put("name","sum-values").put("description","Sum numeric values.").put("instructions","Input values is an array of numbers. Verified with [2,3] = 5.");
        reject(()->code.execute(new DeviceCapabilities.Call(UUID.randomUUID().toString(),"s","t","c",()->false),"save",save));
        code.execute(call,"save",save);reject(()->code.execute(call,"save",save));
        AgentCode restored=new AgentCode(files,root.resolve("skills"),registry,"generic guide");
        check(restored.execute(call,"run_skill",new JSONObject().put("name","sum-values").put("input",new JSONObject().put("values",new JSONArray().put(7).put(8)))).getJSONObject("result").getInt("sum")==15);
        files.write(gui,"plain.js","return {};",false);JSONObject plain=code.execute(call,"run",new JSONObject().put("path","plain.js").put("input",new JSONObject()));reject(()->code.execute(call,"save",new JSONObject(save.toString()).put("name","plain").put("runId",plain.getString("runId"))));
        Path saved=root.resolve("skills").resolve(gui).resolve(".versions/sum-values.json");JSONArray revisions=new JSONArray(new String(Files.readAllBytes(saved),java.nio.charset.StandardCharsets.UTF_8));revisions.getJSONObject(0).put("packageHash","tampered");Files.write(saved,revisions.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));reject(()->restored.execute(call,"read",new JSONObject().put("name","sum-values")));
        System.out.println("PASS generic runtime bounds/cancellation/no Java/assertion/host failure, scope/verified save/hash guard/reload/reuse; withdrawn capability IDs unavailable.");
    }
}
