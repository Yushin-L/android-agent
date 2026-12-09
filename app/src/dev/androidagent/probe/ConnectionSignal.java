package dev.androidagent.probe;

import android.webkit.WebResourceResponse;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Fixed, bounded transport for test signaling only. No general URL proxy or JS bridge. */
final class ConnectionSignal {
    private static final int LIMIT=110000;
    static WebResourceResponse forward(String payload){
        return forward(payload,false);
    }
    static WebResourceResponse forwardSecure(String payload){
        return forward(payload,true);
    }
    private static WebResourceResponse forward(String payload,boolean secure){
        HttpURLConnection connection=null;
        try{
            if(payload==null)throw new IOException();
            byte[] body=payload.getBytes(StandardCharsets.UTF_8);
            if(body.length==0||body.length>LIMIT)throw new IOException();
            connection=(HttpURLConnection)new URL(secure?"https://168.107.63.17/android-agent/connection-api":"http://168.107.63.17/android-agent/connection-api").openConnection();
            connection.setConnectTimeout(5000);connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(false);connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type","application/json");
            connection.setUseCaches(false);connection.setDoOutput(true);connection.setFixedLengthStreamingMode(body.length);
            try(OutputStream out=connection.getOutputStream()){out.write(body);}
            int status=connection.getResponseCode();
            if(status<200||status>=600||status/100==3)throw new IOException();
            ByteArrayOutputStream buffer=new ByteArrayOutputStream();
            try(InputStream in=status>=400?connection.getErrorStream():connection.getInputStream()){
                if(in==null)throw new IOException();
                byte[] chunk=new byte[4096];int n;
                while((n=in.read(chunk))!=-1){if(buffer.size()+n>LIMIT)throw new IOException();buffer.write(chunk,0,n);}
            }
            return response(status,buffer.toByteArray());
        }catch(Exception ignored){return response(502,"{\"error\":\"코드 교환 서버에 연결하지 못했습니다. 초기화 후 다시 시도해 주세요.\"}".getBytes(StandardCharsets.UTF_8));}
        finally{if(connection!=null)connection.disconnect();}
    }
    private static WebResourceResponse response(int status,byte[] body){
        Map<String,String> headers=new HashMap<>();headers.put("Cache-Control","no-store");headers.put("X-Content-Type-Options","nosniff");
        return new WebResourceResponse("application/json","UTF-8",status,status<400?"OK":"Request failed",headers,new ByteArrayInputStream(body));
    }
}
