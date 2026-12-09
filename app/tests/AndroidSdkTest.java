import dev.androidagent.probe.*;
import org.json.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.GZIPInputStream;

public class AndroidSdkTest {
    interface Work {void run()throws Exception;}
    static void check(boolean v,String message){if(!v)throw new AssertionError(message);}
    static void reject(Work w)throws Exception{try{w.run();throw new AssertionError("expected rejection");}catch(IOException expected){}}
    static DeviceCapabilities.Call call(String owner,String session,String id){return new DeviceCapabilities.Call(owner,session,"turn",id,()->false);}
    static JSONObject command(String action,String clazz)throws Exception{return new JSONObject().put("action",action).put("class",clazz);}
    static JSONObject invoke(String clazz,JSONObject target,String method,JSONArray types,JSONArray arguments)throws Exception{return command("invoke",clazz).put("target",target).put("method",method).put("parameterTypes",types).put("arguments",arguments);}
    static JSONObject submit(AndroidSdk sdk,DeviceCapabilities.Call c,JSONObject command)throws Exception{return sdk.execute(c,"submit",new JSONObject().put("command",command));}
    static JSONObject result(AndroidSdk sdk,DeviceCapabilities.Call c,String id)throws Exception{return sdk.execute(c,"result",new JSONObject().put("jobId",id));}
    static JSONObject waitFor(AndroidSdk sdk,DeviceCapabilities.Call c,String id)throws Exception{long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);JSONObject out;do{out=result(sdk,c,id);if(!out.getString("state").equals("pending"))return out;Thread.sleep(5);}while(System.nanoTime()<deadline);throw new AssertionError("timed out");}
    static Object run(AndroidSdk sdk,DeviceCapabilities.Call c,JSONObject command)throws Exception{JSONObject out=waitFor(sdk,c,submit(sdk,c,command).getString("jobId"));check(out.getString("state").equals("completed"),out.toString());return out.get("result");}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("native-sdk-");AtomicBoolean stopped=new AtomicBoolean();
        AndroidSdk.Platform platform=new AndroidSdk.Platform(){
            public JSONObject environment()throws Exception{return new JSONObject().put("fixture",true);}
            public Object context(){return "fixture context";}
            public Executor executor(){return Runnable::run;}
            public DeviceCapabilities.Call retain(DeviceCapabilities.Call c){return new DeviceCapabilities.Call(c.workspace,c.session,c.turn,c.id,stopped::get);}
            public Object onMain(NativeJobs jobs,String id,NativeJobs.Work work)throws Exception{return work.run(id);}
            public JSONObject permissions(JSONArray p)throws Exception{return new JSONObject().put("status","read").put("permissions",p);}
            public JSONObject requestPermissions(DeviceCapabilities.Call c,JSONArray p,NativeJobs jobs)throws Exception{String id=jobs.create(c,"permissions",1000);jobs.complete(id,new JSONObject().put("permissionState","denied"));return new JSONObject().put("status","ready").put("jobId",id);}
        };
        SdkIndex index;try(InputStream in=new GZIPInputStream(Files.newInputStream(Paths.get("assets/android-sdk.index")))){index=new SdkIndex(in);}
        NativeJobs jobs=new NativeJobs(root.resolve("jobs.json"));AndroidSdk sdk=new AndroidSdk(index,jobs,platform);
        DeviceCapabilities.Call c=call("owner","session","first");
        try{
            check(sdk.execute(c,"inspect",new JSONObject().put("class","java.lang.StringBuilder")).getJSONArray("members").length()>0,"public index");
            reject(()->sdk.execute(c,"inspect",new JSONObject().put("class","java.lang.Runtime")));
            reject(()->sdk.execute(c,"inspect",new JSONObject().put("class","java.lang.reflect.Method")));
            reject(()->submit(sdk,c,command("construct","java.lang.StringBuilder").put("arguments","not-an-array")));
            reject(()->submit(sdk,c,new JSONObject().put("action","context").put("method","ignored")));
            reject(()->submit(sdk,c,new JSONObject().put("action","context").put("timeoutMs",500.5)));
            JSONObject builder=(JSONObject)run(sdk,c,command("construct","java.lang.StringBuilder"));
            run(sdk,call("owner","session","append"),invoke("java.lang.StringBuilder",builder,"append",new JSONArray().put("java.lang.String"),new JSONArray().put("native-ok")));
            check(run(sdk,c,invoke("java.lang.StringBuilder",builder,"toString",new JSONArray(),new JSONArray())).equals("native-ok"),"constructor/call/opaque identity");
            JSONObject foreign=waitFor(sdk,call("other","session","other"),submit(sdk,call("other","session","other"),invoke("java.lang.StringBuilder",builder,"toString",new JSONArray(),new JSONArray())).getString("jobId"));
            check(foreign.getString("state").equals("failed")&&foreign.getString("error").equals("ANDROID_HANDLE_NOT_FOUND"),"workspace isolation");
            JSONObject hidden=waitFor(sdk,c,submit(sdk,c,invoke("java.lang.StringBuilder",builder,"getClass",new JSONArray(),new JSONArray())).getString("jobId"));
            check(hidden.getString("state").equals("failed"),"no reflective escape");
            JSONObject typed=command("invoke","java.util.Arrays").put("method","toString").put("parameterTypes",new JSONArray().put("int[]")).put("arguments",new JSONArray().put(new JSONArray().put(1).put(2)));
            check(run(sdk,c,typed).equals("[1, 2]"),"typed arrays");
            JSONArray steps=new JSONArray()
                .put(new JSONObject().put("name","builder").put("command",command("construct","java.lang.StringBuilder")))
                .put(new JSONObject().put("name","appended").put("command",invoke("java.lang.StringBuilder",new JSONObject().put("$step","builder"),"append",new JSONArray().put("java.lang.String"),new JSONArray().put("sequence-ok"))))
                .put(new JSONObject().put("name","value").put("command",invoke("java.lang.StringBuilder",new JSONObject().put("$step","builder"),"toString",new JSONArray(),new JSONArray())));
            JSONObject sequence=(JSONObject)run(sdk,c,new JSONObject().put("action","sequence").put("steps",steps));
            check(sequence.getString("value").equals("sequence-ok"),"sequence references keep native identity");
            JSONObject badSequence=new JSONObject().put("action","sequence").put("steps",new JSONArray().put(steps.get(2)));
            check(waitFor(sdk,c,submit(sdk,c,badSequence).getString("jobId")).getString("error").equals("ANDROID_STEP_NOT_READY"),"forward reference rejected");
            JSONObject counter=(JSONObject)run(sdk,c,command("construct","java.util.concurrent.atomic.AtomicInteger"));
            JSONObject cleanup=invoke("java.util.concurrent.atomic.AtomicInteger",counter,"incrementAndGet",new JSONArray(),new JSONArray());
            JSONObject callback=new JSONObject().put("action","callback").put("interface","java.util.function.Consumer").put("method","accept").put("cleanup",cleanup).put("timeoutMs",2000);
            String callbackId=submit(sdk,c,callback).getString("jobId");JSONObject callbackRef=result(sdk,c,callbackId).getJSONObject("callback");
            JSONObject delivery=invoke("java.util.function.Consumer",callbackRef,"accept",new JSONArray().put("java.lang.Object"),new JSONArray().put("callback-value"));run(sdk,c,delivery);
            check(result(sdk,c,callbackId).getJSONArray("result").getString(0).equals("callback-value"),"callback result");
            check(((Number)run(sdk,c,invoke("java.util.concurrent.atomic.AtomicInteger",counter,"get",new JSONArray(),new JSONArray()))).intValue()==1,"cleanup once");
            JSONObject secondDelivery=new JSONObject(delivery.toString()).put("arguments",new JSONArray().put("ignored"));run(sdk,c,secondDelivery);
            check(result(sdk,c,callbackId).getJSONArray("result").getString(0).equals("callback-value"),"one-shot callback");
            String pending=submit(sdk,call("owner","session","cancel"),new JSONObject(callback.toString())).getString("jobId");sdk.execute(c,"cancel",new JSONObject().put("jobId",pending));
            check(result(sdk,c,pending).getString("state").equals("cancelled"),"cancel state");
            reject(()->result(sdk,call("owner","other-session","foreign"),callbackId));
            JSONObject grants=sdk.execute(c,"request_permissions",new JSONObject().put("permissions",new JSONArray().put("android.permission.ACCESS_COARSE_LOCATION")));
            check(result(sdk,c,grants.getString("jobId")).getJSONObject("result").getString("permissionState").equals("denied"),"permission denial is a result");
            // Common approval receipts must retain a retrievable job ID after UI approval.
            PermissionPolicy policy=new PermissionPolicy(root.resolve("policy.json"));policy.set("owner","manual");
            ExecutionRequests requests=new ExecutionRequests(root.resolve("requests.json"),policy,(call,cap,op,a,tap)->sdk.execute(call,op,a));
            JSONObject argsSubmit=new JSONObject().put("command",command("construct","java.util.ArrayList"));
            String request=requests.prepare(c,"android.sdk","submit",argsSubmit,PermissionPolicy.effect("android.sdk","submit",argsSubmit),PermissionPolicy.scope("android.sdk","submit",argsSubmit)).getString("requestId");
            check(requests.run(c,request,false,false).getString("status").equals("approval_required"),"native arbitrary effect is not read-only");
            requests.run(c,request,true,false);JSONObject receipt=requests.execute(c,"receipt",new JSONObject().put("requestId",request));
            check(receipt.getString("status").equals("completed")&&receipt.has("jobId"),"approval result retained without private payload");
            waitFor(sdk,c,receipt.getString("jobId"));
            // Exercise the actual Rhino entrypoint and native-job evidence used by saved skills.
            String gui=UUID.randomUUID().toString();DeviceCapabilities.Call scriptCall=call(gui,"script-session","script");
            WorkspaceFiles files=new WorkspaceFiles(root.resolve("workspaces"),root.resolve("file-tmp"));
            DeviceCapabilities registry=new DeviceCapabilities();registry.register(sdk);registry.register(requests);
            registry.guard((call,cap,op,a)->{
                if(!PermissionPolicy.effect(cap,op,a).equals("external_write"))return null;
                String token=requests.prepare(call,cap,op,a,"external_write",PermissionPolicy.scope(cap,op,a)).getString("requestId");
                JSONObject response=requests.run(call,token,false,false);return response.optJSONObject("result")==null?response:response.getJSONObject("result");
            });
            AgentCode code=new AgentCode(files,root.resolve("skills"),registry,"fixture");registry.register(code);
            files.write(gui,"callback.js","var x=device.call('android.sdk','submit',{command:input.command});assert(x.status==='ready');return x;",false);
            JSONObject waitingRun=code.execute(scriptCall,"run",new JSONObject().put("path","callback.js").put("input",new JSONObject().put("command",new JSONObject().put("action","callback").put("interface","java.util.function.Consumer").put("method","accept"))));
            JSONObject save=new JSONObject().put("runId",waitingRun.getString("runId")).put("name","native-callback").put("description","Read native callback results").put("instructions","Callback fixture; no device verification.");
            reject(()->code.execute(scriptCall,"save",save));
            String scriptJob=waitingRun.getJSONObject("result").getString("jobId");JSONObject scriptCallback=result(sdk,scriptCall,scriptJob).getJSONObject("callback");
            files.write(gui,"deliver.js","return device.call('android.sdk','submit',{command:input.command});",false);
            JSONObject sent=code.execute(scriptCall,"run",new JSONObject().put("path","deliver.js").put("input",new JSONObject().put("command",invoke("java.util.function.Consumer",scriptCallback,"accept",new JSONArray().put("java.lang.Object"),new JSONArray().put("rhino-native")))));
            waitFor(sdk,scriptCall,sent.getJSONObject("result").getString("jobId"));
            check(result(sdk,scriptCall,scriptJob).getJSONArray("result").getString(0).equals("rhino-native"),"real Rhino to SDK callback result");
            code.execute(scriptCall,"save",save);
            check(!new String(Files.readAllBytes(root.resolve("jobs.json")),"UTF-8").contains("callback-value"),"durable metadata omits values");
            sdk.execute(c,"release",new JSONObject().put("handle",builder.getString("$ref")));
            check(waitFor(sdk,call("owner","session","released"),submit(sdk,call("owner","session","released"),invoke("java.lang.StringBuilder",builder,"toString",new JSONArray(),new JSONArray())).getString("jobId")).getString("state").equals("failed"),"released object rejected");
            String timed=jobs.create(c,"timeout",100);Thread.sleep(140);check(jobs.status(c,timed).getString("state").equals("outcome_unknown"),"timeout is not success");
            AtomicInteger cancelledCleanup=new AtomicInteger();String stoppedJob=jobs.create(new DeviceCapabilities.Call("owner","session","t","c",stopped::get),"cancel",10000);jobs.onCleanup(stoppedJob,cancelledCleanup::incrementAndGet);stopped.set(true);check(jobs.status(c,stoppedJob).getString("state").equals("cancelled"),"policy/stop guard");check(cancelledCleanup.get()==1,"stop cleanup");
            String completed=callbackId;sdk.close();try(NativeJobs restored=new NativeJobs(root.resolve("jobs.json"))){check(!restored.status(c,completed).getBoolean("resultAvailable"),"restart does not fabricate results");}
            System.out.println("PASS SDK index/member boundary, typed objects/arrays, owned handles, one-shot async callbacks/cleanup, cancel/timeout, metadata-only recovery, permission fixture and durable approval job receipt (not Android device execution)");
        }finally{sdk.close();}
    }
}
