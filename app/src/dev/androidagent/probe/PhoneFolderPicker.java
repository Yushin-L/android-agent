package dev.androidagent.probe;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;

/** The system picker grants this activity one directory. The paired page can fetch its archive once. */
final class PhoneFolderPicker {
    static final int REQUEST=83;
    private final Activity activity;
    private final ConcurrentHashMap<String,File> archives=new ConcurrentHashMap<>();
    private WebMessagePort pending;
    private String ticket;
    private volatile int generation;
    PhoneFolderPicker(Activity activity){this.activity=activity;}
    void pick(WebMessagePort port,String id)throws Exception{
        if(pending!=null){reply(port,id,null,"폴더를 선택하고 있습니다.");return;}
        activity.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),REQUEST);
        pending=port;ticket=id;
    }
    void result(Uri tree){
        WebMessagePort port=pending;String id=ticket;int current=generation;pending=null;
        if(port==null)return;
        if(tree==null){reply(port,id,new JSONObject(),null);return;}
        new Thread(()->{
            File temp=null;
            try{
                temp=File.createTempFile("folder-", ".zip",activity.getCacheDir());String name;
                try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))){
                    name=new FolderArchive(zip,()->generation!=current).documents(activity.getContentResolver(),tree);
                }
                String path="/shared/android-folder/"+UUID.randomUUID();
                File output=temp;
                activity.runOnUiThread(()->{
                    if(current!=generation){output.delete();return;}
                    archives.put(path,output);
                    try{reply(port,id,new JSONObject().put("name",name+".zip").put("path",path),null);}
                    catch(Exception error){archives.remove(path);output.delete();}
                });
            }catch(Exception error){
                if(temp!=null)temp.delete();
                activity.runOnUiThread(()->{if(current==generation)reply(port,id,null,"선택한 폴더를 읽을 수 없습니다. 폴더 첨부는 최대 50 MiB입니다.");});
            }
        },"shared-folder").start();
    }
    private static void reply(WebMessagePort port,String id,JSONObject value,String error){
        try{JSONObject result=new JSONObject().put("id",id);if(error==null)result.put("result",value);else result.put("error",error);
            port.postMessage(new WebMessage(result.toString()));}catch(Exception ignored){}
    }
    WebResourceResponse read(String path){
        File file=archives.remove(path);
        if(file!=null)try{
            FileInputStream stream=new FileInputStream(file);file.delete();
            return new WebResourceResponse("application/zip",null,200,"OK",java.util.Collections.singletonMap("Cache-Control","no-store"),stream);
        }catch(IOException e){file.delete();}
        return new WebResourceResponse("text/plain","UTF-8",404,"Not found",null,null);
    }
    void close(){generation++;pending=null;for(File f:archives.values())f.delete();archives.clear();}
}
