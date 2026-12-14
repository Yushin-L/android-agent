package dev.androidagent.probe;

import org.json.*;
import java.nio.file.*;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;

public class SharedCredentialsTest {
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("scope-test");
        CredentialVault vault=new CredentialVault(root.resolve("local.bin"),create->new SecretKeySpec(new byte[32],"AES"));
        String origin="https://api.example.org",secret="fixture-local-value";
        JSONObject old=new JSONObject().put("origin",origin).put("header","Authorization").put("bearer",true)
            .put("token",secret).put("updatedAt","first");
        javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,new SecretKeySpec(new byte[32],"AES"));
        cipher.updateAAD("AndroidAgent.credentials.v1".getBytes("UTF-8"));
        try(java.io.OutputStream out=Files.newOutputStream(root.resolve("local.bin"))){
            out.write(1);out.write(cipher.getIV());
            out.write(cipher.doFinal(new JSONObject().put("notion",old).put("discard",old).toString().getBytes("UTF-8")));
        }
        vault.retire("discard","first",null);
        boolean[] connected={true};
        int[] writes={0};
        SharedCredentials combined=new SharedCredentials((req,c)->{
            throw new AssertionError("unexpected direct request");
        },new SharedCredentials.Remote(){
            public boolean connected(){return connected[0];}
            public JSONObject call(DeviceCapabilities.Call context,String action,JSONObject args)throws Exception{
                if(args.toString().contains(secret))throw new AssertionError("device token sent to broker");
                if(action.equals("credential_list"))return new JSONObject().put("credentials",new JSONArray().put(new JSONObject().put("name","notion").put("origin",origin)));
                if(!args.getString("credential").equals("shared:notion"))throw new AssertionError();
                writes[0]++;
                return new JSONObject().put("httpStatus",200).put("body","shared");
            }
        });
        DeviceCapabilities.Call call=new DeviceCapabilities.Call("w","s","t","c",()->false);
        NetworkCapability net=new NetworkCapability(root.resolve("receipts.json"),combined);
        JSONObject req=new JSONObject().put("method","POST").put("url",origin+"/pages").put("credential","notion");
        if(combined.execute(call,"list",new JSONObject()).getJSONArray("credentials").length()!=1)throw new AssertionError();
        try{combined.execute(call,"store",new JSONObject());throw new AssertionError();}catch(IOException expected){}
        if(!net.execute(call,"request",req).getJSONObject("response").getString("body").equals("shared"))throw new AssertionError();
        req.put("credential","shared:notion");
        if(!net.execute(call,"request",req).getString("status").equals("unknown_outcome")||writes[0]!=1)throw new AssertionError("duplicate write");
        req.put("url","https://other.example.org");
        try{net.execute(call,"request",req);throw new AssertionError();}catch(IOException e){if(!"CREDENTIAL_ORIGIN_MISMATCH".equals(e.getMessage()))throw e;}
        connected[0]=false;
        try{net.execute(call,"request",req.put("credential","shared:notion"));throw new AssertionError();}catch(IOException e){if(!"SHARED_LINK_REQUIRED".equals(e.getMessage()))throw e;}
        String version=vault.list().getJSONObject(0).getString("updatedAt");
        for(String failure:new String[]{"conflict","unknown","changed","stale"}){
            try{
                vault.retire("notion",failure.equals("stale")?"old":version,(action,data)->{
                    if(failure.equals("stale"))throw new AssertionError();
                    if(failure.equals("conflict"))throw new IOException("409");
                    if(action.equals("credential_create"))return new JSONObject().put("revision","created");
                    if(failure.equals("unknown"))throw new IOException("offline");
                    return new JSONObject().put("credentials",new JSONArray().put(new JSONObject().put("name","notion").put("revision","other")));
                });
                throw new AssertionError();
            }catch(IOException expected){}
            if(vault.list().length()!=1)throw new AssertionError();
        }
        vault.retire("notion",version,(action,data)->{
            if(action.equals("credential_create")&&secret.equals(data.getString("token")))return new JSONObject().put("revision","created");
            if(!action.equals("credential_list"))throw new AssertionError();
            return new JSONObject().put("credentials",new JSONArray().put(new JSONObject().put("name","notion").put("revision","created").put("origin",origin)));
        });
        if(vault.list().length()!=0)throw new AssertionError();
        System.out.println("PASS shared-only calls, deduplication, offline, binding, opt-in migration and failure retention");
    }
}
