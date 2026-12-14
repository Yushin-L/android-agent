package dev.androidagent.probe;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;

/** Legacy encrypted device storage. Only used for opt-in migration in the app. */
public final class CredentialVault {
    public interface Keys { javax.crypto.SecretKey get(boolean create)throws Exception; }
    private final Path path;
    private final Keys keys;
    private static final byte[] AAD="AndroidAgent.credentials.v1".getBytes(StandardCharsets.UTF_8);
    public CredentialVault(Path path,Keys keys){this.path=path;this.keys=keys;}
    private JSONObject load()throws Exception{
        if(!Files.exists(path))return new JSONObject();
        try{
            if(Files.size(path)>1500000)throw new IOException();
            byte[] stored=Files.readAllBytes(path);
            if(stored.length<29||stored[0]!=1)throw new IOException();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,keys.get(false),new GCMParameterSpec(128,Arrays.copyOfRange(stored,1,13)));cipher.updateAAD(AAD);
            byte[] plain=cipher.doFinal(stored,13,stored.length-13);
            try{return new JSONObject(new String(plain,StandardCharsets.UTF_8));}finally{Arrays.fill(plain,(byte)0);}
        }catch(Exception e){throw new IOException("CREDENTIAL_STORE_UNAVAILABLE");}
    }
    private void persist(JSONObject records)throws Exception{
        byte[] plain=records.toString().getBytes(StandardCharsets.UTF_8);Path temp=null;
        try{
            if(plain.length>1500000-29)throw new IOException();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,keys.get(false));cipher.updateAAD(AAD);
            byte[] encrypted=cipher.doFinal(plain),iv=cipher.getIV();if(iv.length!=12)throw new IOException();
            Files.createDirectories(path.getParent());temp=Files.createTempFile(path.getParent(),"credential-",".part");
            try(FileOutputStream out=new FileOutputStream(temp.toFile())){out.write(1);out.write(iv);out.write(encrypted);out.getFD().sync();}
            Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }catch(Exception e){throw new IOException("CREDENTIAL_SAVE_FAILED");}
        finally{Arrays.fill(plain,(byte)0);if(temp!=null)Files.deleteIfExists(temp);}
    }
    public static String origin(String value)throws IOException{
        try{
            URI u=new URI(value);String host=u.getHost();int port=u.getPort();
            if(!"https".equalsIgnoreCase(u.getScheme())||host==null||!host.matches("[A-Za-z0-9]+(?:[.-][A-Za-z0-9]+)*")||u.getUserInfo()!=null||u.getFragment()!=null||port==0||port>65535)throw new IOException();
            return "https://"+host.toLowerCase(Locale.ROOT)+(port==-1||port==443?"":":"+port);
        }catch(Exception e){throw new IOException("CREDENTIAL_HTTPS_ORIGIN_REQUIRED");}
    }
    private static void name(String name)throws IOException{if(!name.matches("[a-z][a-z0-9._-]{0,63}"))throw new IOException("CREDENTIAL_NAME_INVALID");}
    public static String validate(String name,String allowedOrigin,String header,boolean bearer,String token)throws Exception{
        name(name);String normalized=origin(allowedOrigin);URI u=new URI(allowedOrigin);
        if(u.getRawQuery()!=null||!(u.getRawPath()==null||u.getRawPath().isEmpty()||u.getRawPath().equals("/")))throw new IOException("CREDENTIAL_HTTPS_ORIGIN_REQUIRED");
        if(!header.matches("[A-Za-z][A-Za-z0-9-]{0,63}")||!(header.equalsIgnoreCase("Authorization")||header.toLowerCase(Locale.ROOT).startsWith("x-")))throw new IOException("CREDENTIAL_HEADER_INVALID");
        if(bearer&&!header.equalsIgnoreCase("Authorization"))throw new IOException("CREDENTIAL_HEADER_INVALID");
        if(token.length()<8||token.length()>8192||!token.matches("[\\x21-\\x7e]+"))throw new IOException("CREDENTIAL_TOKEN_INVALID");
        return normalized;
    }
    private static JSONObject metadata(String name,JSONObject row)throws Exception{return new JSONObject().put("name",name).put("origin",row.getString("origin")).put("header",row.getString("header")).put("bearer",row.getBoolean("bearer")).put("updatedAt",row.getString("updatedAt"));}
    public synchronized JSONArray list()throws Exception{
        JSONObject records=load();List<String> names=new ArrayList<>();records.keys().forEachRemaining(names::add);Collections.sort(names);JSONArray out=new JSONArray();for(String name:names)out.put(metadata(name,records.getJSONObject(name)));return out;
    }
    interface Transfer { JSONObject send(String action,JSONObject data)throws Exception; }
    synchronized void retire(String name,String updatedAt,Transfer destination)throws Exception{
        JSONObject records=load(),row=records.getJSONObject(name);
        if(!row.getString("updatedAt").equals(updatedAt))throw new IOException("CREDENTIAL_CHANGED");
        if(destination!=null){
            JSONObject data=metadata(name,row).put("token",row.getString("token"));
            data.remove("updatedAt");
            String revision=destination.send("credential_create",data).getString("revision");
            JSONArray rows=destination.send("credential_list",new JSONObject()).getJSONArray("credentials");
            boolean verified=false;
            for(int i=0;i<rows.length();i++){
                JSONObject item=rows.getJSONObject(i);
                if(name.equals(item.getString("name"))&&revision.equals(item.getString("revision"))&&
                    row.getString("origin").equals(item.getString("origin")))verified=true;
            }
            if(!verified)throw new IOException("CREDENTIAL_NOT_CONFIRMED");
        }
        records.remove(name);
        persist(records);
    }
}
