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
        String first="fixture-token-one";
        check(vault.list().length()==0);
        String origin=CredentialVault.validate("notion.personal","https://API.EXAMPLE.INVALID:443/","Authorization",true,first);
        check(origin.equals("https://api.example.invalid"));
        JSONObject registration=new JSONObject().put("origin",origin).put("header","Authorization").put("bearer",true)
            .put("token",first).put("updatedAt","old");
        // Reproduce the 0.43.5 encrypted on-disk format independently of the reader.
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key);
        cipher.updateAAD("AndroidAgent.credentials.v1".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(file.getParent());
        try(java.io.OutputStream out=Files.newOutputStream(file)){
            out.write(1);out.write(cipher.getIV());
            out.write(cipher.doFinal(new JSONObject().put("notion.personal",registration).toString().getBytes(StandardCharsets.UTF_8)));
        }
        CredentialVault reopened=new CredentialVault(file,create->key);
        check(reopened.list().length()==1&&!reopened.list().toString().contains(first));
        check(reopened.list().getJSONObject(0).getString("name").equals("notion.personal"));
        for(String url:Arrays.asList("http://api.example.invalid","https://user@api.example.invalid","https://*.example.invalid","https://api.example.invalid/path","https://api.example.invalid?x=1","https://api.example.invalid#x"))reject("CREDENTIAL_HTTPS_ORIGIN_REQUIRED",()->CredentialVault.validate("bad",url,"Authorization",true,first));
        reject("CREDENTIAL_TOKEN_INVALID",()->CredentialVault.validate("bad","https://api.example.invalid","Authorization",true,"token\r\nother"));
        reject("CREDENTIAL_HEADER_INVALID",()->CredentialVault.validate("bad","https://api.example.invalid","Host",false,first));
        JSONObject good=request("https://api.example.invalid/v1/items","GET");
        AtomicInteger leakedCalls=new AtomicInteger();try{new ScriptRuntime().run("device.call('credentials','store',input);return {};",registration,(cap,op,a,i)->{leakedCalls.incrementAndGet();return new JSONObject().put("status","ready");},()->false);throw new AssertionError("store must be unavailable");}catch(java.io.IOException expected){check(leakedCalls.get()==0);}
        SecretKey wrong=generator.generateKey();reject("CREDENTIAL_STORE_UNAVAILABLE",()->new CredentialVault(file,create->wrong).list());
        byte[] corrupt=Files.readAllBytes(file);corrupt[corrupt.length-1]^=1;Files.write(file,corrupt);reject("CREDENTIAL_STORE_UNAVAILABLE",()->reopened.list());check(Arrays.equals(corrupt,Files.readAllBytes(file)));
        check(!PermissionPolicy.scope("network.http","request",good).equals(PermissionPolicy.scope("network.http","request",new JSONObject(good.toString()).put("credential","other"))));
        System.out.println("PASS legacy AES-GCM compatibility, metadata only, tamper/wrong key, script isolation and validation");
    }
}
