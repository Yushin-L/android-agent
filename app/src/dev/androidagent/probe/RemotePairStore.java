package dev.androidagent.probe;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.*;

/** One revocable PC grant, encrypted outside workspace/FreeHand data and Android backup. */
final class RemotePairStore {
    private static final String ALIAS="android-agent.remote-pair.v1";
    private final Path file;
    RemotePairStore(Context context){this(context,"remote-pair.bin");}
    RemotePairStore(Context context,String name){file=new File(context.getNoBackupFilesDir(),name).toPath();}
    private SecretKey key()throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(store.containsAlias(ALIAS))return (SecretKey)store.getKey(ALIAS,null);
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());return generator.generateKey();
    }
    synchronized JSONObject read(){try{
        byte[] bytes=Files.readAllBytes(file);if(bytes.length<29||bytes.length>10000)return null;
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,java.util.Arrays.copyOf(bytes,12)));
        JSONObject pair=new JSONObject(new String(cipher.doFinal(java.util.Arrays.copyOfRange(bytes,12,bytes.length)),java.nio.charset.StandardCharsets.UTF_8));
        if(pair.getLong("expires")*1000<=System.currentTimeMillis()){clear();return null;}return pair;
    }catch(Exception e){return null;}}
    synchronized void save(JSONObject pair)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());
        byte[] payload=cipher.doFinal(pair.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();bytes.write(cipher.getIV());bytes.write(payload);
        Path tmp=file.resolveSibling(file.getFileName()+".tmp");Files.write(tmp,bytes.toByteArray());Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
    }
    synchronized void clear(){try{Files.deleteIfExists(file);}catch(IOException e){throw new IllegalStateException("REMOTE_REVOKE_FAILED",e);}}
    void forget(){
        JSONObject previous=read();clear();
        if(previous!=null)new Thread(()->{try{
            JSONObject request=new JSONObject().put("action","link_revoke").put("link",previous.getString("link")).put("role","phone").put("token",previous.getString("phone"));
            ConnectionSignal.forwardSecure(request.toString());
        }catch(Exception ignored){}},"remote-revoke").start();
    }
    static JSONObject create(String workspace,String session)throws Exception{return new JSONObject().put("link",random(16)).put("phone",random(32)).put("web",random(32)).put("expires",System.currentTimeMillis()/1000+604795).put("workspace",workspace).put("session",session);}
    static String random(int count){byte[] b=new byte[count];new SecureRandom().nextBytes(b);StringBuilder out=new StringBuilder();for(byte v:b)out.append(String.format("%02x",v&255));return out.toString();}
    static String proof(JSONObject pair,String role,String connection,String verification)throws Exception{
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(pair.getString("web").getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));
        byte[] bytes=mac.doFinal((role+"|"+connection+"|"+verification).getBytes(java.nio.charset.StandardCharsets.UTF_8));StringBuilder out=new StringBuilder();for(byte b:bytes)out.append(String.format("%02x",b&255));return out.toString();
    }
}
