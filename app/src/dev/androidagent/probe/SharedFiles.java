package dev.androidagent.probe;

import android.net.Uri;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

/** Shared workspace working copies and immutable per-turn attachments. */
final class SharedFiles {
    private final SharedPhone phone;
    private final Path outbox;
    private final Map<Path,String[]> digests=new HashMap<>();
    SharedFiles(SharedPhone phone){
        this.phone=phone;
        outbox=phone.service.getFilesDir().toPath().resolve("shared-file-outbox");
    }

    static HttpsURLConnection connection(JSONObject cfg,Uri uri)throws Exception{
        HttpsURLConnection c=(HttpsURLConnection)new java.net.URL(uri.toString()).openConnection();
        c.setConnectTimeout(8000);c.setReadTimeout(60000);c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Authorization","Bearer "+cfg.getString("token"));
        return c;
    }
    private static JSONObject send(JSONObject cfg,String space,String path,Path source,JSONObject turn,String base)throws Exception{
        long size=Files.size(source);
        if(size>WorkspaceFiles.MAX_BYTES)throw new IOException("파일당 최대 50 MB입니다");
        Uri.Builder uri=Uri.parse(cfg.getString("origin")+"/shared/upload").buildUpon().appendQueryParameter("space",space).appendQueryParameter("path",path);
        if(base!=null)uri.appendQueryParameter("base",base);
        if(turn!=null)uri.appendQueryParameter("linkOnly","1").appendQueryParameter("turn",turn.getString("id")).appendQueryParameter("runner",turn.getString("runner"));
        HttpsURLConnection c=connection(cfg,uri.build());
        try{
            c.setRequestMethod("POST");c.setDoOutput(true);c.setFixedLengthStreamingMode(size);
            c.setRequestProperty("Content-Type","application/octet-stream");
            try(OutputStream out=c.getOutputStream()){Files.copy(source,out);}
            int status=c.getResponseCode();
            if(status==404&&turn!=null)throw new FileNotFoundException("삭제된 공유 대화");
            if(status!=200)throw new IOException("파일 저장 응답 "+status);
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(c.getInputStream(),java.nio.charset.StandardCharsets.UTF_8))){
                return new JSONObject(reader.readLine());
            }
        }finally{c.disconnect();}
    }
    JSONObject manual(String workspace,String path)throws Exception{
        JSONObject cfg=phone.config.read();if(cfg==null)throw new IOException("먼저 휴대폰을 연결하세요");
        String space=phone.sharedSpace(cfg,workspace);
        Path local=phone.service.files.resolve(workspace,path);String requested=WorkspaceMirror.hash(local);
        sync(cfg,workspace);
        if(!requested.equals(WorkspaceMirror.hash(local)))throw new IOException("파일이 변경되었습니다. 충돌 사본을 확인해 주세요");
        JSONArray versions=SharedPhone.api(cfg,"file_versions",new JSONObject().put("space",space).put("path",path)).getJSONArray("versions");
        return versions.getJSONObject(0);
    }
    synchronized void sync(JSONObject cfg,String owner)throws Exception{
        String space=phone.sharedSpace(cfg,owner);
        Path dir=phone.service.getFilesDir().toPath().resolve("worktree-sync");
        String key=UUID.nameUUIDFromBytes((cfg.getString("origin")+"/"+space+"/"+owner).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        WorkspaceMirror.Remote remote=new WorkspaceMirror.Remote(){
            public JSONObject manifest()throws Exception{
                return SharedPhone.api(cfg,"file_manifest",new JSONObject().put("space",space)).getJSONObject("nodes");
            }
            public JSONObject upload(String path,String base,Path tmp)throws Exception{return send(cfg,space,path,tmp,null,base);}
            public JSONObject mutate(String action,String path,String base)throws Exception{
                return SharedPhone.api(cfg,action,new JSONObject().put("space",space).put("path",path).put("base",base));
            }
            public void download(String id,Path tmp)throws Exception{
                Uri uri=Uri.parse(cfg.getString("origin")+"/shared/file").buildUpon().appendQueryParameter("space",space).appendQueryParameter("id",id).build();
                HttpsURLConnection connection=connection(cfg,uri);
                try{
                    if(connection.getResponseCode()!=200||connection.getContentLengthLong()>WorkspaceFiles.MAX_BYTES)throw new IOException("공유 파일 다운로드 실패");
                    try(InputStream in=connection.getInputStream()){Files.copy(in,tmp,StandardCopyOption.REPLACE_EXISTING);}
                }finally{connection.disconnect();}
            }
        };
        new WorkspaceMirror(phone.service.files,owner,dir.resolve(key+".json"),remote,digests).sync();
    }
    static String inputs(JSONObject cfg,String workspace,WorkspaceFiles files,JSONArray refs)throws Exception{
        StringBuilder paths=new StringBuilder();
        for(int i=0;refs!=null&&i<refs.length();i++){
            JSONObject ref=refs.getJSONObject(i);String path=ref.getString("path");
            if(!path.startsWith(".shared-inputs/"+UUID.fromString(ref.getString("id"))+"/"))throw new IOException("입력 파일 경로 오류");
            Path target=files.resolve(workspace,path);Files.createDirectories(target.getParent());
            paths.append("\n").append(new JSONObject().put("attachedVersion",path).put("workingPath",ref.optString("workingPath",path)));
            if(ref.has("hash")&&Files.isRegularFile(target,LinkOption.NOFOLLOW_LINKS)&&Files.size(target)==ref.getLong("size")
                &&ref.getString("hash").equals(WorkspaceMirror.hash(target)))continue;
            Uri uri=Uri.parse(cfg.getString("origin")+"/shared/file").buildUpon().appendQueryParameter("space",ref.getString("space")).appendQueryParameter("id",ref.getString("id")).build();
            HttpsURLConnection c=connection(cfg,uri);
            Path tmp=Files.createTempFile(target.getParent(),".input-",".tmp");
            try{
                if(c.getResponseCode()!=200)throw new IOException("파일 버전을 가져오지 못했습니다");
                long expected=ref.getLong("size");
                if(expected>WorkspaceFiles.MAX_BYTES||c.getContentLengthLong()!=expected)throw new IOException("파일 크기 오류");
                try(InputStream in=c.getInputStream()){if(Files.copy(in,tmp,StandardCopyOption.REPLACE_EXISTING)!=expected)throw new IOException("불완전한 파일");}
                if(ref.has("hash")&&!ref.getString("hash").equals(WorkspaceMirror.hash(tmp)))throw new IOException("파일 버전 확인 실패");
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }finally{c.disconnect();Files.deleteIfExists(tmp);}
        }
        return paths.length()==0?"":"\nAttached file versions (workspace paths):"+paths;
    }

    String stage(JSONObject cfg,String workspace,JSONObject marker,JSONArray items,JSONArray live)throws Exception{
        String id=marker.getString("id"),space=phone.sharedSpace(cfg,workspace);
        WorkspaceFiles files=phone.service.files;
        Set<String> names=new LinkedHashSet<>();
        Path base=files.root(workspace),dir=files.resolve(workspace,"shared-results/"+id);
        if(Files.isDirectory(dir)){
            try(java.util.stream.Stream<Path> walk=Files.walk(dir)){
                walk.filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)).forEach(p->names.add(base.relativize(p).toString()));
            }
        }
        Set<String> turnItems=new HashSet<>();
        boolean shell=false;
        List<String> links=new ArrayList<>();
        for(int i=0;i<items.length();i++){
            JSONObject item=items.getJSONObject(i);turnItems.add(item.optString("id"));
            String type=item.optString("type"),tool=item.optString("tool");
            if(type.equals("commandExecution"))shell=true;
            if(type.equals("agentMessage")){
                java.util.regex.Matcher linksInText=java.util.regex.Pattern.compile("\\]\\(([^)\\n]+)\\)").matcher(item.optString("text"));
                while(linksInText.find())links.add(linksInText.group(1));
            }
            if(type.equals("dynamicToolCall")&&item.optBoolean("success")&&(tool.equals("workspace_write")||tool.equals("workspace_download"))){
                JSONArray parts=item.optJSONArray("contentItems");
                if(parts!=null&&parts.length()>0)try{names.add(new JSONObject(parts.getJSONObject(0).optString("text")).getString("path"));}catch(JSONException ignored){}
            }
            if(type.equals("fileChange")&&item.optString("status").equals("completed")){
                JSONArray changes=item.optJSONArray("changes");
                for(int j=0;changes!=null&&j<changes.length();j++)names.add(changes.getJSONObject(j).optString("path"));
            }
        }
        for(int i=0;i<live.length();i++){
            JSONObject item=live.getJSONObject(i),file=item.optJSONObject("workspaceFile");
            if(file!=null&&turnItems.contains(item.optString("id")))names.add(file.getString("path"));
        }
        if(shell&&marker.has("startedAt"))for(String link:links){
            try{
                String path=files.linkedFile(workspace,"",link);
                if(Files.getLastModifiedTime(files.resolve(workspace,path)).toMillis()>=marker.getLong("startedAt"))names.add(path);
            }catch(Exception ignored){/* External and unchanged input files are not outputs. */}
        }
        Files.createDirectories(outbox);
        List<String> skipped=new ArrayList<>();
        for(String name:names){
            if(name.isEmpty())continue;
            Path candidate=Paths.get(name);
            if(candidate.isAbsolute()){
                if(!candidate.normalize().startsWith(base))continue;
                name=base.relativize(candidate.normalize()).toString();
            }
            boolean privatePath=false;
            for(Path element:Paths.get(name))if(element.toString().startsWith("."))privatePath=true;
            if(privatePath)continue;
            try{
                Path src=files.resolve(workspace,name);
                if(!Files.isRegularFile(src,LinkOption.NOFOLLOW_LINKS))continue;
                if(Files.size(src)>WorkspaceFiles.MAX_BYTES)throw new IOException("size");
                String key=UUID.nameUUIDFromBytes((id+"/"+name).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                Path copy=outbox.resolve(key);
                if(!Files.exists(copy)){
                    Path tmp=Files.createTempFile(outbox,"stage-",".tmp");
                    try{Files.copy(src,tmp,StandardCopyOption.REPLACE_EXISTING);Files.move(tmp,copy,StandardCopyOption.ATOMIC_MOVE);}
                    finally{Files.deleteIfExists(tmp);}
                }
                JSONObject entry=new JSONObject().put("id",id).put("runner",marker.getString("runner")).put("space",space)
                    .put("path",name).put("origin",cfg.getString("origin"));
                if(!phone.journal.edit().putString("output:"+key,entry.toString()).commit())throw new IOException("queue");
            }catch(IOException e){skipped.add(name);}
        }
        return skipped.isEmpty()?"":"\n\n공유 저장을 완료하지 못한 파일: "+android.text.TextUtils.join(", ",skipped);
    }

    void flush(JSONObject cfg){
        for(Map.Entry<String,?> entry:phone.journal.getAll().entrySet()){
            if(!entry.getKey().startsWith("output:"))continue;
            try{
                JSONObject row=new JSONObject((String)entry.getValue());
                if(!row.getString("origin").equals(cfg.getString("origin")))continue;
                Path file=outbox.resolve(entry.getKey().substring(7));
                try{send(cfg,row.getString("space"),row.getString("path"),file,row,null);}
                catch(FileNotFoundException missing){if(!Files.isRegularFile(file))continue; /* Turn was deleted. */}
                if(phone.journal.edit().remove(entry.getKey()).commit())Files.deleteIfExists(file);
            }catch(Exception ignored){/* Retain the immutable copy for the next connection. */}
        }
    }
}
