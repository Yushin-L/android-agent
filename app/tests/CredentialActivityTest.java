package dev.androidagent.probe;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.json.*;

public class CredentialActivityTest {
    private static JSONObject args(String cap,String op,JSONObject input)throws Exception{
        return new JSONObject().put("capability",cap).put("operation",op).put("arguments",input);
    }

    private static JSONArray steps(DeviceCapabilities.Call call,JSONObject raw)throws Exception{
        JSONArray parts=new JSONArray().put(new JSONObject().put("type","inputText").put("text",raw.toString()));
        JSONObject item=call.withActivity(new JSONObject().put("contentItems",parts))
            .put("type","dynamicToolCall").put("id","tool").put("tool","device_execute");
        return SharedTranscript.steps(new JSONArray().put(item),new JSONArray());
    }

    public static void main(String[] testArgs)throws Exception{
        Path root=Files.createTempDirectory("credential-activity");
        DeviceCapabilities registry=new DeviceCapabilities();
        String space=UUID.randomUUID().toString(),origin="https://tickets.example.org";
        CredentialVault vault=new CredentialVault(root.resolve("local.bin"),create->new SecretKeySpec(new byte[32],"AES"));
        vault.save("private-alias",origin,"Authorization",true,"private-token",false);
        int[] sent={0};
        SharedCredentials keys=new SharedCredentials(vault,(request,cancelled)->{
            sent[0]++;
            if(!request.getJSONObject("headers").getString("Authorization").equals("Bearer private-token"))throw new AssertionError();
            return new JSONObject().put("httpStatus",200).put("body","[{\"title\":\"private response\"}]");
        },new SharedCredentials.Remote(){
            public boolean connected(){return true;}
            public JSONObject call(String action,JSONObject input)throws Exception{
                if(action.equals("credential_list"))return new JSONObject().put("credentials",new JSONArray()
                    .put(new JSONObject().put("name","shared-alias").put("origin",origin)));
                if(!action.equals("credential_request") || !input.getString("credential").equals("shared:shared-alias"))throw new AssertionError();
                return new JSONObject().put("httpStatus",403).put("body","private error");
            }
        });
        NetworkCapability net=new NetworkCapability(root.resolve("receipts.json"),keys);
        registry.register(net);
        WorkspaceFiles files=new WorkspaceFiles(root.resolve("files"),root.resolve("tmp"));
        registry.register(new AgentCode(files,root.resolve("skills"),registry,"test"));
        files.write(space,"run.js","device.call('network.http','request',input);device.call('network.http','request',input);return {message:'private output'};",false);
        JSONObject request=new JSONObject().put("method","GET").put("url",origin+"/v2/projects/private-team/issues?query=private")
            .put("credential","private-alias");
        DeviceCapabilities.Call call=new DeviceCapabilities.Call(space,"s","t","c",()->false);
        JSONObject output=registry.invoke(call,"device_execute",args("agent.code","run",new JSONObject().put("path","run.js").put("input",request)));
        JSONArray observed=steps(call,output);
        if(sent[0]!=2||observed.length()!=2||observed.toString().contains("private"))throw new AssertionError(observed);
        String route="tickets.example.org · GET /v2/projects/{…}/issues";
        for(int i=0;i<observed.length();i++){
            JSONObject step=observed.getJSONObject(i);
            if(!step.getString("label").equals(route)||!step.getString("result").equals(route+" · HTTP 200 · 이번 응답 1건"))
                throw new AssertionError(step);
        }
        DeviceCapabilities.Call sharedCall=new DeviceCapabilities.Call(space,"s","t","shared",()->false);
        JSONObject shared=registry.invoke(sharedCall,"device_execute",args("network.http","request",
            new JSONObject(request.toString()).put("credential","shared:shared-alias")));
        JSONObject rejected=steps(sharedCall,shared).getJSONObject(0);
        if(!rejected.getString("state").equals("HTTP 403")||rejected.toString().contains("private")||rejected.toString().contains("alias"))throw new AssertionError(rejected);
        JSONObject started=args("network.http","request",request);
        JSONObject active=new JSONObject().put("type","dynamicToolCall").put("tool","device_execute")
            .put("arguments",started).put("status","inProgress").put("success",JSONObject.NULL);
        JSONObject live=SharedTranscript.steps(new JSONArray().put(active),new JSONArray()).getJSONObject(0);
        if(!route.equals(live.getString("label"))||!"inProgress".equals(live.getString("state")))throw new AssertionError(live);

        PermissionPolicy policy=new PermissionPolicy(root.resolve("policy.json"));
        policy.set(space,"manual");
        ExecutionRequests approvals=new ExecutionRequests(root.resolve("approvals.json"),policy,(c,cap,op,input,user)->net.execute(c,op,input));
        registry.register(approvals);
        request.put("method","POST").put("body","private body");
        String id=approvals.prepare(call,"network.http","request",request,"external_write","test").getString("requestId");
        JSONObject pending=approvals.run(call,id,false,false);
        if(!pending.getString("status").equals("approval_required")||sent[0]!=2)throw new AssertionError();
        call=new DeviceCapabilities.Call(space,"s","t","pending",()->false);
        JSONObject waiting=registry.invoke(call,"device_execute",args("device.requests","receipt",new JSONObject().put("requestId",id)));
        JSONObject waitStep=steps(call,waiting).getJSONObject(0);
        if(!waitStep.getString("state").equals("기록 확인 · 승인 대기")||waitStep.toString().contains("private"))throw new AssertionError(waitStep);
        approvals.run(call,id,true,false);
        call=new DeviceCapabilities.Call(space,"s","other","c",()->false);
        JSONObject receipt=registry.invoke(call,"device_execute",args("device.requests","receipt",new JSONObject().put("requestId",id)));
        JSONObject step=steps(call,receipt).getJSONObject(0);
        if(sent[0]!=3||!step.getString("state").equals("기록 확인 · HTTP 200")||step.toString().contains("private"))throw new AssertionError(step);
        System.out.println("PASS authenticated script calls and approved write receipt, redacted independent steps, no replay");
    }
}
