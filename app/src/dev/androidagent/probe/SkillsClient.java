package dev.androidagent.probe;

import android.content.Context;
import org.json.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;

/** Reuses the existing server connection; credentials never enter model arguments. */
final class SkillsClient implements SkillsRepository.Gateway {
    private final Context context;
    SkillsClient(Context context){this.context=context;}
    public boolean connected(){return !context.getSharedPreferences("feedback",0).getString("token","").isEmpty();}
    public synchronized JSONObject post(String action,JSONObject body)throws Exception{
        KeyStore store=KeyStore.getInstance(KeyStore.getDefaultType());store.load(null,null);
        try(InputStream in=context.getAssets().open("skills-server.crt")){store.setCertificateEntry("skills",CertificateFactory.getInstance("X.509").generateCertificate(in));}
        TrustManagerFactory trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());trust.init(store);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,trust.getTrustManagers(),null);
        HttpsURLConnection connection=(HttpsURLConnection)new URL("https://skills.android-agent.140.245.79.96.sslip.io:80/android-agent-skills/"+action).openConnection();
        connection.setSSLSocketFactory(tls.getSocketFactory());connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(15000);connection.setReadTimeout(35000);connection.setRequestMethod("POST");connection.setDoOutput(true);connection.setRequestProperty("Content-Type","application/json");
        String token=context.getSharedPreferences("feedback",0).getString("token","");if(!token.isEmpty())connection.setRequestProperty("Authorization","Bearer "+token);
        boolean mutation=java.util.Arrays.asList("upload","remove","restore").contains(action),rejected=false;
        try{byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);if(bytes.length>600000)throw new IOException("SKILL_REQUEST_TOO_LARGE");connection.setFixedLengthStreamingMode(bytes.length);try(OutputStream out=connection.getOutputStream()){out.write(bytes);}
            int status=connection.getResponseCode();InputStream source=status==200?connection.getInputStream():connection.getErrorStream();if(source==null)throw new IOException("SKILLS_HTTP_"+status);
            ByteArrayOutputStream data=new ByteArrayOutputStream();try(InputStream in=source){byte[] buffer=new byte[4096];int n;while((n=in.read(buffer))!=-1){if(data.size()+n>700000)throw new IOException("SKILL_RESPONSE_TOO_LARGE");data.write(buffer,0,n);}}
            JSONObject result=new JSONObject(new String(data.toByteArray(),StandardCharsets.UTF_8));if(status!=200){rejected=true;throw new IOException(result.optString("error","SKILLS_HTTP_"+status));}return result;
        }catch(Exception e){if(mutation&&!rejected)throw new IOException("SKILLS_OUTCOME_UNKNOWN");throw e;}finally{connection.disconnect();}
    }
}
