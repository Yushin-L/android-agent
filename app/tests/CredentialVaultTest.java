import dev.androidagent.probe.*;
import org.json.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.*;

public class CredentialVaultTest {
    interface Work {void run()throws Exception;}
    static void check(boolean v){if(!v)throw new AssertionError();}
    static void reject(String code,Work work)throws Exception{try{work.run();throw new AssertionError("Expected "+code);}catch(java.io.IOException e){check(e.getMessage().equals(code));}}
    static DeviceCapabilities.Call call(){return new DeviceCapabilities.Call("gui","session","turn","call",()->false);}
    static JSONObject request(String url,String method)throws Exception{return new JSONObject().put("url",url).put("method",method).put("credential","notion.personal");}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("credential-test"),file=root.resolve("private/vault.bin");KeyGenerator generator=KeyGenerator.getInstance("AES");generator.init(256);SecretKey key=generator.generateKey();
        CredentialVault vault=new CredentialVault(file,create->key);
        String first="fixture-token-one",second="fixture-token-two";
        check(vault.list().length()==0);
        JSONObject registration=new JSONObject().put("name","notion.personal").put("origin","https://API.EXAMPLE.INVALID:443/").put("header","Authorization").put("bearer",true).put("token",first);
        DeviceCapabilities direct=new DeviceCapabilities();direct.register(vault);
        JSONObject saved=direct.invoke(call(),DeviceCapabilities.EXECUTE,new JSONObject().put("capability","credentials").put("operation","store").put("arguments",registration));
        check(saved.getBoolean("stored")&&!saved.getBoolean("authenticationVerified")&&!saved.toString().contains(first));
        check(vault.describe(call()).getInt("version")==1);
        reject("CREDENTIAL_ALREADY_EXISTS",()->vault.execute(call(),"store",registration));
        for(JSONObject bad:Arrays.asList(new JSONObject(registration.toString()).put("token",123),new JSONObject(registration.toString()).put("replace","true"),new JSONObject(registration.toString()).put("bearer","true"),new JSONObject(registration.toString()).put("export",true)))reject("CREDENTIAL_ARGUMENTS_INVALID",()->vault.execute(call(),"store",bad));
        for(JSONObject changed:Arrays.asList(new JSONObject(registration.toString()).put("origin","https://elsewhere.invalid"),new JSONObject(registration.toString()).put("header","X-Api-Key").put("bearer",false),new JSONObject(registration.toString()).put("bearer",false)))reject("CREDENTIAL_BINDING_MISMATCH",()->vault.execute(call(),"store",changed.put("replace",true)));
        reject("CANCELLED",()->vault.execute(new DeviceCapabilities.Call("gui","session","turn","cancelled",()->true),"store",registration));
        check(PermissionPolicy.effect("credentials","store",registration).equals("credential_write"));
        PermissionPolicy permissions=new PermissionPolicy(root.resolve("policy.json"));permissions.set("gui","manual");check(permissions.decision("gui","credential_write","credentials store").equals("allow"));
        check(vault.list().getJSONObject(0).getString("origin").equals("https://api.example.invalid"));
        byte[] encrypted=Files.readAllBytes(file);check(!new String(encrypted,StandardCharsets.UTF_8).contains(first));check(!new String(encrypted,StandardCharsets.UTF_8).contains("notion.personal"));
        CredentialVault reopened=new CredentialVault(file,create->key);check(reopened.list().length()==1);check(!reopened.execute(call(),"list",new JSONObject()).toString().contains(first));
        reject("CREDENTIAL_OPERATION_UNAVAILABLE",()->reopened.execute(call(),"read",new JSONObject().put("name","notion.personal")));
        reject("CREDENTIAL_ALREADY_EXISTS",()->reopened.save("notion.personal","https://api.example.invalid","Authorization",true,second,false));
        for(String url:Arrays.asList("http://api.example.invalid","https://user@api.example.invalid","https://*.example.invalid","https://api.example.invalid/path","https://api.example.invalid?x=1","https://api.example.invalid#x"))reject("CREDENTIAL_HTTPS_ORIGIN_REQUIRED",()->vault.save("bad",url,"Authorization",true,first,false));
        reject("CREDENTIAL_TOKEN_INVALID",()->vault.save("bad","https://api.example.invalid","Authorization",true,"token\r\nother",false));
        reject("CREDENTIAL_HEADER_INVALID",()->vault.save("bad","https://api.example.invalid","Host",false,first,false));
        AtomicInteger sent=new AtomicInteger();String[] observed={""};boolean[] fail={false};
        NetworkCapability.Transport wire=(a,c)->{sent.incrementAndGet();observed[0]=a.getJSONObject("headers").getString("Authorization");check(!a.has("credential"));if(fail[0])throw new java.io.IOException(observed[0]);return new JSONObject().put("httpStatus",200).put("body","echo "+observed[0]);};
        NetworkCapability network=new NetworkCapability(root.resolve("receipts.json"),reopened.transport(wire));
        JSONObject good=request("https://api.example.invalid/v1/items","GET");
        JSONObject response=network.execute(call(),"request",good);check(observed[0].equals("Bearer "+first));check(!response.toString().contains(first));check(response.toString().contains("[REDACTED]"));check(!good.has("headers"));
        for(String url:Arrays.asList("https://api.example.invalid.evil.test/v1","https://other.example.invalid","https://api.example.invalid:444/v1"))reject("CREDENTIAL_ORIGIN_MISMATCH",()->network.execute(call(),"request",request(url,"POST")));
        reject("CREDENTIAL_HEADER_CONFLICT",()->network.execute(call(),"request",new JSONObject(good.toString()).put("headers",new JSONObject().put("aUtHoRiZaTiOn","override"))));
        check(sent.get()==1);check(!Files.exists(root.resolve("receipts.json")));
        JSONObject replaced=reopened.execute(call(),"store",new JSONObject(registration.toString()).put("token",second).put("replace",true));check(replaced.getBoolean("replaced")&&!replaced.toString().contains(second));
        network.execute(call(),"request",good);check(observed[0].equals("Bearer "+second));
        check(!Arrays.equals(encrypted,Files.readAllBytes(file)));
        network.execute(call(),"request",request("https://api.example.invalid/v1/items","POST"));int before=sent.get();
        reopened.save("notion.personal","https://api.example.invalid","Authorization",true,"third-fixture-token",true);
        check(network.execute(call(),"request",request("https://api.example.invalid/v1/items","POST")).getString("status").equals("unknown_outcome"));check(sent.get()==before);
        String receipt=new String(Files.readAllBytes(root.resolve("receipts.json")),StandardCharsets.UTF_8);check(!receipt.contains(first)&&!receipt.contains(second)&&!receipt.contains("Bearer"));
        fail[0]=true;reject("HTTP_REQUEST_FAILED",()->network.execute(call(),"request",good));fail[0]=false;
        // An agent-authored script references a name only and never receives the echoed token.
        DeviceCapabilities registry=new DeviceCapabilities();registry.register(network);registry.register(reopened);
        WorkspaceFiles files=new WorkspaceFiles(root.resolve("workspaces"),root.resolve("tmp"));String gui=UUID.randomUUID().toString();AgentCode code=new AgentCode(files,root.resolve("skills"),registry,"guide");registry.register(code);
        files.write(gui,"api.js","var names=device.call('credentials','list',{}).credentials;assert(names.length===1);var r=device.call('network.http','request',{url:input.url,method:'GET',credential:names[0].name}).response;assert(r.httpStatus===200);return {body:r.body};",false);
        JSONObject result=code.execute(new DeviceCapabilities.Call(gui,"session","turn","run",()->false),"run",new JSONObject().put("path","api.js").put("input",new JSONObject().put("url","https://api.example.invalid/v1/items")));
        check(!result.toString().contains("third-fixture-token"));check(result.toString().contains("[REDACTED]"));
        AtomicInteger leakedCalls=new AtomicInteger();try{new ScriptRuntime().run("device.call('credentials','store',input);return {};",registration,(cap,op,a,i)->{leakedCalls.incrementAndGet();return new JSONObject().put("status","ready");},()->false);throw new AssertionError("store must use direct tool");}catch(java.io.IOException expected){check(leakedCalls.get()==0);}
        reopened.remove("notion.personal");check(reopened.list().length()==0);int deletedCount=sent.get();reject("CREDENTIAL_NOT_FOUND",()->network.execute(call(),"request",good));check(sent.get()==deletedCount);
        // Custom API-key header and redirect response: transport is invoked exactly once.
        reopened.save("api.key","https://api.example.invalid","X-API-Key",false,first,false);
        AtomicInteger redirects=new AtomicInteger();NetworkCapability custom=new NetworkCapability(root.resolve("custom.json"),reopened.transport((a,c)->{redirects.incrementAndGet();check(a.getJSONObject("headers").getString("X-API-Key").equals(first));return new JSONObject().put("httpStatus",302).put("body","");}));
        check(custom.execute(call(),"request",new JSONObject(good.toString()).put("credential","api.key")).getJSONObject("response").getInt("httpStatus")==302);check(redirects.get()==1);
        SecretKey wrong=generator.generateKey();reject("CREDENTIAL_STORE_UNAVAILABLE",()->new CredentialVault(file,create->wrong).list());
        byte[] corrupt=Files.readAllBytes(file);corrupt[corrupt.length-1]^=1;Files.write(file,corrupt);reject("CREDENTIAL_STORE_UNAVAILABLE",()->reopened.list());reject("CREDENTIAL_STORE_UNAVAILABLE",()->reopened.save("new","https://api.example.invalid","Authorization",true,first,false));check(Arrays.equals(corrupt,Files.readAllBytes(file)));
        check(!PermissionPolicy.scope("network.http","request",good).equals(PermissionPolicy.scope("network.http","request",new JSONObject(good.toString()).put("credential","other"))));
        System.out.println("PASS AES-GCM persistence/reopen/tamper/wrong key, metadata only, exact origin/header guards before send, rotate/delete, redaction, secret-free write receipts/no replay after rotation, JS credential reference. JVM key and transport fixtures; Android Keystore requires device validation.");
    }
}
