package dev.androidagent.probe;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;

/** App-owned encrypted credential store. Explicit chat-supplied tokens can be stored, never read back. */
public final class CredentialVault implements DeviceCapabilities.Backend {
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
            if(plain.length>1400000)throw new IOException();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,keys.get(true));cipher.updateAAD(AAD);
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
    public synchronized void save(String name,String allowedOrigin,String header,boolean bearer,String token,boolean replace)throws Exception{
        String normalized=validate(name,allowedOrigin,header,bearer,token);JSONObject records=load();
        if(records.has(name)!=replace)throw new IOException(replace?"CREDENTIAL_NOT_FOUND":"CREDENTIAL_ALREADY_EXISTS");
        if(!replace&&records.length()>=100)throw new IOException("CREDENTIAL_LIMIT");
        records.put(name,new JSONObject().put("origin",normalized).put("header",header).put("bearer",bearer).put("token",token).put("updatedAt",java.time.Instant.now().toString()));persist(records);
    }
    public synchronized void remove(String name)throws Exception{name(name);JSONObject records=load();if(!records.has(name))throw new IOException("CREDENTIAL_NOT_FOUND");records.remove(name);persist(records);}
    private static JSONObject metadata(String name,JSONObject row)throws Exception{return new JSONObject().put("name",name).put("origin",row.getString("origin")).put("header",row.getString("header")).put("bearer",row.getBoolean("bearer")).put("updatedAt",row.getString("updatedAt"));}
    public synchronized JSONArray list()throws Exception{
        JSONObject records=load();List<String> names=new ArrayList<>();records.keys().forEachRemaining(names::add);Collections.sort(names);JSONArray out=new JSONArray();for(String name:names)out.put(metadata(name,records.getJSONObject(name)));return out;
    }
    public String id(){return "credentials";}
    private static JSONObject field(String type)throws Exception{return new JSONObject().put("type",type);}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception{
        JSONObject properties=new JSONObject().put("name",field("string")).put("origin",field("string")).put("header",field("string")).put("bearer",field("boolean")).put("token",field("string").put("description","Token explicitly supplied by the user for registration; never echo it or put it in a script, skill, file or diagnostic.")).put("replace",field("boolean").put("description","True only when the user requested replacing this existing credential. Its origin/header/bearer binding must match."));
        return new JSONObject().put("status","ready").put("version",1).put("description","List metadata or store a user-provided token in the app's encrypted credential vault. Read the chosen skill to derive name, HTTPS origin, header and bearer; ask only for genuinely ambiguous metadata. When the user supplies a token and asks to connect/register, call store directly, not through shell or a saved script. Chat and tool arguments remain in FreeHand history; Settings remains an optional private input path. Never echo token values or upload them with skills. Store success is not API authentication verification. Use network.http/request credential=name for subsequent calls. Device-wide storage; no token read/export operation.")
            .put("operations",new JSONArray().put(new JSONObject().put("name","list").put("inputSchema",field("object").put("properties",new JSONObject()).put("additionalProperties",false)))
                .put(new JSONObject().put("name","store").put("effect","credential_write").put("description","Store or explicitly replace a user-provided token; returns metadata only. Default replace=false preserves existing values.").put("inputSchema",field("object").put("properties",properties).put("required",new JSONArray(Arrays.asList("name","origin","header","bearer","token"))).put("additionalProperties",false))));
    }
    public synchronized JSONObject execute(DeviceCapabilities.Call c,String op,JSONObject args)throws Exception{
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        if(op.equals("list")&&args.length()==0)return new JSONObject().put("status","read").put("credentials",list());
        if(!op.equals("store"))throw new IOException("CREDENTIAL_OPERATION_UNAVAILABLE");
        for(Iterator<String> i=args.keys();i.hasNext();)if(!Arrays.asList("name","origin","header","bearer","token","replace").contains(i.next()))throw new IOException("CREDENTIAL_ARGUMENTS_INVALID");
        for(String key:Arrays.asList("name","origin","header","token"))if(!(args.opt(key) instanceof String))throw new IOException("CREDENTIAL_ARGUMENTS_INVALID");
        if(!(args.opt("bearer") instanceof Boolean)||args.has("replace")&&!(args.opt("replace") instanceof Boolean))throw new IOException("CREDENTIAL_ARGUMENTS_INVALID");
        String name=args.getString("name"),origin=args.getString("origin"),header=args.getString("header");boolean bearer=args.getBoolean("bearer"),replace=args.optBoolean("replace");
        String normalized=validate(name,origin,header,bearer,args.getString("token"));JSONObject current=load().optJSONObject(name);
        if(replace&&current!=null&&(!normalized.equals(current.getString("origin"))||!header.equalsIgnoreCase(current.getString("header"))||bearer!=current.getBoolean("bearer")))throw new IOException("CREDENTIAL_BINDING_MISMATCH");
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        save(name,origin,header,bearer,args.getString("token"),replace);
        return new JSONObject().put("status","ready").put("stored",true).put("replaced",replace).put("credential",metadata(name,load().getJSONObject(name))).put("authenticationVerified",false);
    }
    public NetworkCapability.Transport transport(NetworkCapability.Transport next){return new NetworkCapability.Transport(){
        public void validate(JSONObject args)throws Exception{if(args.has("credential"))checkAccess(args);else next.validate(args);}
        public JSONObject request(JSONObject args,java.util.function.BooleanSupplier cancelled)throws Exception{return CredentialVault.this.request(args,cancelled,next);}
    };}
    private synchronized JSONObject checkAccess(JSONObject args)throws Exception{
        String name=args.getString("credential");name(name);JSONObject row=load().optJSONObject(name);if(row==null)throw new IOException("CREDENTIAL_NOT_FOUND");
        if(!origin(args.getString("url")).equals(row.getString("origin")))throw new IOException("CREDENTIAL_ORIGIN_MISMATCH");
        JSONObject headers=args.getJSONObject("headers");String header=row.getString("header");
        for(Iterator<String> i=headers.keys();i.hasNext();){String key=i.next();if(key.equalsIgnoreCase(header)||key.equalsIgnoreCase("Authorization"))throw new IOException("CREDENTIAL_HEADER_CONFLICT");}
        return row;
    }
    private synchronized JSONObject request(JSONObject args,java.util.function.BooleanSupplier cancelled,NetworkCapability.Transport next)throws Exception{
        if(!args.has("credential"))return next.request(args,cancelled);
        JSONObject row=checkAccess(args),request=new JSONObject(args.toString()),headers=request.getJSONObject("headers");String header=row.getString("header");
        String token=row.getString("token");headers.put(header,(row.getBoolean("bearer")?"Bearer ":"")+token);request.remove("credential");
        if(cancelled.getAsBoolean())throw new IOException("CANCELLED");
        try{
            JSONObject response=new JSONObject(next.request(request,cancelled).toString());
            // Defense against accidental echo by a service. A trusted service can still transform secrets.
            for(Iterator<String> i=response.keys();i.hasNext();){String key=i.next();if(response.opt(key) instanceof String){String value=response.getString(key);String quoted=JSONObject.quote(token);value=value.replace(token,"[REDACTED]").replace(quoted.substring(1,quoted.length()-1),"[REDACTED]").replace(java.net.URLEncoder.encode(token,"UTF-8"),"[REDACTED]");response.put(key,value);}}
            return response;
        }catch(Exception e){throw new IOException("HTTP_REQUEST_FAILED");}
        finally{headers.remove(header);}
    }
}
