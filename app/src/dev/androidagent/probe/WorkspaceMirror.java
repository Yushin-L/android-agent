package dev.androidagent.probe;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** Three-way reconciliation of public workspace paths. State is private to this server and workspace. */
final class WorkspaceMirror {
    interface Remote {
        JSONObject manifest(String version) throws Exception;
        JSONObject missingBases(JSONArray paths) throws Exception;
        JSONObject upload(String path,String base,Path copy)throws Exception;
        JSONObject mutate(String action,String path,String base)throws Exception;
        void download(String id,Path target)throws Exception;
    }
    static String hash(Path path)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)){
            byte[] buf=new byte[65536];int n;
            while((n=in.read(buf))!=-1)digest.update(buf,0,n);
        }
        StringBuilder out=new StringBuilder();
        for(byte b:digest.digest())out.append(Character.forDigit((b&255)>>4,16)).append(Character.forDigit(b&15,16));
        return out.toString();
    }
    private final WorkspaceFiles files;
    private final String owner;
    private final Path stateFile,treeFile,root;
    private final Remote remote;
    private final JSONObject state;
    private boolean dirty,changed;
    private final Map<Path,String[]> digests;
    private static final String DIR="dir",GONE="gone",SKIP="skip";
    WorkspaceMirror(WorkspaceFiles files,String owner,Path stateFile,Remote remote)throws Exception{
        this(files,owner,stateFile,remote,new HashMap<>());
    }
    WorkspaceMirror(WorkspaceFiles files,String owner,Path stateFile,Remote remote,Map<Path,String[]> digests)throws Exception{
        this.digests=digests;this.files=files;this.owner=owner;this.stateFile=stateFile;this.remote=remote;root=files.root(owner);
        Files.createDirectories(stateFile.getParent());
        treeFile=stateFile.resolveSibling(stateFile.getFileName()+".tree");
        state=Files.exists(stateFile)?new JSONObject(new String(Files.readAllBytes(stateFile),java.nio.charset.StandardCharsets.UTF_8)):new JSONObject();
    }
    private void save(String path,JSONObject value)throws Exception{
        JSONObject old=state.optJSONObject(path);
        if(old!=null&&old.optString("token").equals(value.getString("token")))return;
        state.put(path,value);dirty=changed=true;
    }
    private static void checkpoint(Path target,JSONObject value)throws IOException{
        Path tmp=Files.createTempFile(target.getParent(),"mirror-",".tmp");
        try{
            Files.write(tmp,value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
    }
    // The server snapshot and the last successfully applied local bases are
    // different. A failed download must still be retried on an unchanged reply.
    private JSONObject serverTree(Set<String> paths)throws Exception{
        String version="";
        JSONObject nodes=null;
        if(Files.exists(treeFile)){
            try{
                JSONObject cache=new JSONObject(new String(Files.readAllBytes(treeFile),java.nio.charset.StandardCharsets.UTF_8));
                nodes=cache.getJSONObject("nodes");
                version=cache.getString("version");
            }catch(JSONException invalid){nodes=null;version="";}
        }
        JSONObject page=remote.manifest(version);
        if(!page.has("version"))return page.getJSONObject("nodes"); // older server
        String next=page.getString("version");
        if(page.optBoolean("unchanged")){
            if(nodes==null||version.isEmpty()||!version.equals(next))throw new IOException("동기화 버전 불일치");
        }else{
            JSONObject updates=page.getJSONObject("nodes");
            if(page.optBoolean("full"))nodes=updates;
            else{
                if(nodes==null||version.isEmpty()||!version.equals(page.getString("from")))throw new IOException("동기화 기준 불일치");
                JSONArray removed=page.getJSONArray("removed");
                for(int i=0;i<removed.length();i++)nodes.remove(removed.getString(i));
                for(Iterator<String> it=updates.keys();it.hasNext();){
                    String path=it.next();nodes.put(path,updates.getJSONObject(path));
                }
            }
            checkpoint(treeFile,new JSONObject().put("version",next).put("nodes",nodes));
            changed=true;
        }
        // Deleted paths are absent from snapshots. Resolve only possible
        // offline conflicts and new uploads, never the whole deletion history.
        JSONArray missing=new JSONArray();
        for(String path:paths){
            if(nodes.has(path))continue;
            missing.put(path);
            if(missing.length()==128){addBases(nodes,missing);missing=new JSONArray();}
        }
        if(missing.length()>0)addBases(nodes,missing);
        return nodes;
    }
    private void addBases(JSONObject nodes,JSONArray missing)throws Exception{
        JSONObject bases=remote.missingBases(missing);
        for(int i=0;i<missing.length();i++){
            String path=missing.getString(i);
            if(bases.has(path))nodes.put(path,bases.getJSONObject(path));
        }
    }
    private static String content(JSONObject node){
        if(node==null)return GONE;
        return "file".equals(node.optString("kind"))?node.optString("hash"):node.optString("kind");
    }
    private String local(Path file)throws Exception{
        BasicFileAttributes info;
        try{info=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);}
        catch(NoSuchFileException missing){return GONE;}
        if(info.isDirectory())return DIR;
        if(!info.isRegularFile())return SKIP;
        try{
            Map<String,Object> attrs=Files.readAttributes(file,"unix:dev,ino,ctime,size,nlink",LinkOption.NOFOLLOW_LINKS);
            if(!(attrs.get("nlink") instanceof Number)||attrs.get("ctime")==null)return hash(file);
            if(((Number)attrs.get("nlink")).intValue()!=1)return SKIP;
            String stamp=attrs.get("dev")+":"+attrs.get("ino")+":"+attrs.get("ctime")+":"+attrs.get("size");
            String[] cached=digests.get(file);
            if(cached!=null&&cached[0].equals(stamp))return cached[1];
            String digest=hash(file);
            if(digests.size()>16000)digests.clear();
            digests.put(file,new String[]{stamp,digest});return digest;
        }catch(UnsupportedOperationException|IllegalArgumentException unsupported){return hash(file);}

    }
    private void collect(Path dir,Set<String> paths)throws IOException{
        try(DirectoryStream<Path> entries=Files.newDirectoryStream(dir)){
            for(Path p:entries){
                String name=p.getFileName().toString();
                if(name.startsWith(".")||name.contains("\\")||name.chars().anyMatch(c->c<32||c==127))continue;
                String relative=root.relativize(p).toString();if(relative.length()>1024)continue;
                paths.add(relative);
                if(Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS))collect(p,paths);
            }
        }
    }
    private void conflict(Path source)throws Exception{
        // Keep the copy outside a possibly deleted parent. The next pass publishes it normally.
        String name=WorkspaceFiles.safeName(source.getFileName().toString());
        Path copy=root.resolve("충돌-"+UUID.randomUUID().toString().substring(0,8)+"-"+name);
        Files.move(source,copy,StandardCopyOption.ATOMIC_MOVE);
    }
    boolean sync()throws Exception{
        try{reconcile();return changed;}finally{if(dirty)checkpoint(stateFile,state);}
    }
    private void reconcile()throws Exception{
        for(int pass=0;pass<5;pass++){
            SortedSet<String> paths=new TreeSet<>();collect(root,paths);
            // When both sides deleted the same item, remember the server's
            // deletion token so an intentional recreation can be uploaded.
            for(Iterator<String> it=state.keys();it.hasNext();){
                String path=it.next();
                if(!GONE.equals(content(state.optJSONObject(path))))paths.add(path);
            }
            JSONObject nodes=serverTree(paths);
            nodes.keys().forEachRemaining(paths::add);
            Set<String> blocked=new HashSet<>();
            List<String> removedDirs=new ArrayList<>();
            boolean retry=false;
            for(String path:paths){
                if(path.startsWith("/")||Arrays.stream(path.split("/",-1)).anyMatch(s->s.isEmpty()||s.startsWith(".")||s.contains("\\")))throw new IOException("잘못된 공유 경로");
                Path rel=Paths.get(path),parent=rel.getParent();
                if(parent!=null&&blocked.contains(parent.toString())){blocked.add(path);continue;}
                JSONObject row=nodes.optJSONObject(path),base=state.optJSONObject(path);
                if(row==null)row=new JSONObject().put("kind",GONE).put("token","");
                Path file=root.resolve(rel);
                String here=local(file),there=content(row),before=content(base),token=row.getString("token");
                if(here.equals(SKIP)||there.equals(SKIP)){blocked.add(path);continue;}
                if(!here.equals(DIR)&&!there.equals(DIR))blocked.add(path);
                if(here.equals(there)){
                    if(base!=null||!there.equals(GONE))save(path,row);
                    if(!here.equals(DIR))blocked.add(path);
                    continue;
                }
                files.resolve(owner,path);
                boolean remoteChanged=base==null?!token.isEmpty():!token.equals(base.optString("token"));
                if(here.equals(DIR)&&there.equals(GONE)&&remoteChanged){
                    removedDirs.add(path);continue;
                }
                if(here.equals(GONE)&&there.equals(DIR)&&!remoteChanged){
                    removedDirs.add(path);continue;
                }
                if(!remoteChanged&&!here.equals(GONE)&&!there.equals(GONE)&&(here.equals(DIR)||there.equals(DIR))){
                    conflict(file);here=GONE;remoteChanged=true;retry=true;
                }
                if(!remoteChanged){
                    if(here.equals(GONE)){
                        save(path,remote.mutate("sync_remove",path,token));blocked.add(path);
                    }else if(there.equals(GONE)){
                        if(parent!=null&&!DIR.equals(content(nodes.optJSONObject(parent.toString())))){retry=true;continue;}
                        if(here.equals(DIR)){row=remote.mutate("sync_mkdir",path,token);nodes.put(path,row);save(path,row);}
                        else save(path,push(path,file,here,token));
                    }else save(path,push(path,file,here,token));
                    continue;
                }
                if(!here.equals(before)&&!here.equals(GONE)&&!(base==null&&here.equals(row.optString("hash")))){
                    conflict(file);here=GONE;retry=true;
                }
                if(here.equals(DIR)&&!there.equals(DIR)){conflict(file);here=GONE;retry=true;}
                if(there.equals(GONE)){
                    if(!here.equals(GONE)){
                        if(!here.equals(local(file)))throw new IOException("기기 파일이 변경되어 삭제를 재시도합니다");
                        Files.delete(file);
                    }
                    blocked.add(path);
                }else if(there.equals(DIR)){
                    if(!here.equals(GONE))Files.delete(file);
                    Files.createDirectories(file);
                }else{
                    Files.createDirectories(file.getParent());
                    Path tmp=Files.createTempFile(file.getParent(),".sync-",".tmp");
                    try{
                        remote.download(token,tmp);
                        if(!there.equals(hash(tmp))||!here.equals(local(file)))throw new IOException("파일이 변경되어 동기화를 재시도합니다");
                        Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                    }finally{Files.deleteIfExists(tmp);}
                    blocked.add(path);
                }
                save(path,row);
            }
            Collections.reverse(removedDirs);
            for(String path:removedDirs){
                JSONObject row=nodes.optJSONObject(path);
                if(row==null)row=new JSONObject().put("kind",GONE).put("token","");
                Path file=files.resolve(owner,path);
                if(content(row).equals(GONE)){
                    try{Files.delete(file);}catch(DirectoryNotEmptyException remaining){conflict(file);retry=true;}
                    save(path,row);
                }else if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS)){
                    save(path,remote.mutate("sync_remove",path,row.getString("token")));
                }else save(path,row);
            }
            if(!retry)return;
        }
        throw new IOException("작업 폴더가 변경되었습니다. 동기화를 재시도합니다");
    }
    private JSONObject push(String path,Path file,String digest,String token)throws Exception{
        Path tmp=Files.createTempFile(stateFile.getParent(),".upload-",".tmp");
        try{
            Files.copy(file,tmp,StandardCopyOption.REPLACE_EXISTING);
            if(!hash(tmp).equals(digest))throw new IOException("파일 변경 중");
            JSONObject result=remote.upload(path,token,tmp);
            return new JSONObject().put("kind","file").put("token",result.getString("id")).put("hash",digest);
        }finally{Files.deleteIfExists(tmp);}
    }
}
