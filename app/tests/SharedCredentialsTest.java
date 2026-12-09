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
        vault.save("notion",origin,"Authorization",true,secret,false);
        boolean[] connected={true};
        int[] writes={0};
        SharedCredentials combined=new SharedCredentials(vault,(req,c)->{
            if(!req.getJSONObject("headers").getString("Authorization").equals("Bearer "+secret))throw new AssertionError();
            return new JSONObject().put("httpStatus",200).put("body","device");
        },new SharedCredentials.Remote(){
            public boolean connected(){return connected[0];}
            public JSONObject call(String action,JSONObject args)throws Exception{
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
        if(combined.execute(call,"list",new JSONObject()).getJSONArray("credentials").length()!=2)throw new AssertionError();
        if(!net.execute(call,"request",req).getJSONObject("response").getString("body").equals("device"))throw new AssertionError();
        req.put("credential","shared:notion");
        if(!net.execute(call,"request",req).getJSONObject("response").getString("body").equals("shared"))throw new AssertionError();
        vault.remove("notion");req.put("credential","notion");
        if(!net.execute(call,"request",req).getString("status").equals("unknown_outcome")||writes[0]!=1)throw new AssertionError("duplicate write");
        req.put("url","https://other.example.org");
        try{net.execute(call,"request",req);throw new AssertionError();}catch(IOException e){if(!"CREDENTIAL_ORIGIN_MISMATCH".equals(e.getMessage()))throw e;}
        connected[0]=false;
        try{net.execute(call,"request",req.put("credential","shared:notion"));throw new AssertionError();}catch(IOException e){if(!"SHARED_LINK_REQUIRED".equals(e.getMessage()))throw e;}
        System.out.println("PASS named shared and local transport, offline, no device key export, same-name isolation, origin check and write dedup");
    }
}
