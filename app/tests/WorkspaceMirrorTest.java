package dev.androidagent.probe;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.json.*;

/** Run the Android reconciliation code against the real HTTP handler, SQLite and Ubuntu working directory. */
public class WorkspaceMirrorTest {
    static String origin,token,space;
    static Path root,state;
    static WorkspaceFiles files;
    static JSONObject lastPage;
    static boolean failDownload,legacy;
    static int compressed;
    static byte[] exchange(String path,byte[] body)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(origin+"/shared/"+path).openConnection();
        c.setRequestProperty("Authorization","Bearer "+token);
        c.setRequestProperty("Accept-Encoding","gzip");
        try{
            if(body!=null){
                c.setDoOutput(true);c.setRequestProperty("Content-Type",path.equals("api")?"application/json":"application/octet-stream");
                c.setFixedLengthStreamingMode(body.length);
                try(OutputStream out=c.getOutputStream()){out.write(body);}
            }
            if(c.getResponseCode()!=200)throw new IOException("HTTP "+c.getResponseCode()+" "+path.split("[?]")[0]);
            boolean gzip="gzip".equals(c.getContentEncoding());
            if(gzip)compressed++;
            try(InputStream in=gzip?new java.util.zip.GZIPInputStream(c.getInputStream()):c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);return out.toByteArray();
            }
        }finally{c.disconnect();}
    }
    static JSONObject api(String action,JSONObject args)throws Exception{
        return new JSONObject(new String(exchange("api",args.put("action",action).put("space",space).toString().getBytes(StandardCharsets.UTF_8)),StandardCharsets.UTF_8));
    }
    static final WorkspaceMirror.Remote bridge=new WorkspaceMirror.Remote(){
        public JSONObject manifest(String version)throws Exception{
            return lastPage=api("file_manifest",legacy?new JSONObject():new JSONObject().put("version",version));
        }
        public JSONObject missingBases(JSONArray paths)throws Exception{
            return api("sync_bases",new JSONObject().put("paths",paths)).getJSONObject("nodes");
        }
        public JSONObject mutate(String action,String path,String base)throws Exception{return api(action,new JSONObject().put("path",path).put("base",base));}
        public JSONObject upload(String path,String base,Path file)throws Exception{
            return new JSONObject(new String(exchange("upload?space="+space+"&path="+URLEncoder.encode(path,"UTF-8")+"&base="+URLEncoder.encode(base,"UTF-8"),Files.readAllBytes(file)),StandardCharsets.UTF_8));
        }
        public void download(String id,Path target)throws Exception{
            if(failDownload)throw new IOException("lost download");
            Files.write(target,exchange("file?space="+space+"&id="+id,null));
        }
    };
    static void sync()throws Exception{new WorkspaceMirror(files,space,state,bridge).sync();}
    static void put(Path p,String text)throws Exception{Files.createDirectories(p.getParent());Files.write(p,text.getBytes("UTF-8"));}
    static void expect(Path p,String text)throws Exception{if(!new String(Files.readAllBytes(p),"UTF-8").equals(text))throw new AssertionError(p);}
    public static void main(String[] args)throws Exception{
        Path script=Paths.get(System.getenv("SKILLS_SERVER_PATH")).getParent().resolve("../shared/browser_fixture.py").normalize();
        Process fixture=new ProcessBuilder("python3",script.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try{
            JSONObject cfg=new JSONObject(new BufferedReader(new InputStreamReader(fixture.getInputStream(),"UTF-8")).readLine());
            origin=cfg.getString("origin");token=cfg.getString("phone");space=UUID.randomUUID().toString();
            api("create_workspace",new JSONObject().put("id",space).put("title","fixture").put("chat",UUID.randomUUID().toString()));
            Path tmp=Files.createTempDirectory("file-mirror");files=new WorkspaceFiles(tmp.resolve("phone"),tmp.resolve("tmp"));
            root=files.root(space);state=tmp.resolve("state/base.json");
            Path ubuntu=Paths.get(cfg.getString("db")).getParent().resolve("workspaces").resolve(space);
            String skill="skills/weekly-review/SKILL.md", index="기존 역할\n주간 검토 요청 시 "+skill+" 읽기";
            legacy=true;
            put(ubuntu.resolve("AGENTS.md"),index);put(ubuntu.resolve(skill),"초안");sync();
            legacy=false;
            sync();if(!lastPage.getBoolean("full"))throw new AssertionError("upgrade");
            sync();if(!lastPage.getBoolean("unchanged")||lastPage.has("nodes"))throw new AssertionError("idle");
            put(ubuntu.resolve("new.txt"),"new");
            failDownload=true;
            try{sync();throw new AssertionError("missed failure");}
            catch(IOException expected){if(!"lost download".equals(expected.getMessage()))throw expected;}
            if(lastPage.getJSONObject("nodes").length()!=1||!lastPage.has("from"))throw new AssertionError("delta");
            failDownload=false;sync();expect(root.resolve("new.txt"),"new");
            if(!lastPage.getBoolean("unchanged"))throw new AssertionError("replay on unchanged");
            put(state.resolveSibling(state.getFileName()+".tree"),"{");
            sync();if(!lastPage.getBoolean("full"))throw new AssertionError("lost cache");
            // Enough metadata to cross the compression threshold, including
            // a deleted file which the phone never previously synchronized.
            for(int i=0;i<20;i++)put(ubuntu.resolve("large-list-"+i),"entry"+i);
            put(ubuntu.resolve("stale"),"old");
            int before=compressed;
            api("file_manifest",new JSONObject());
            if(compressed==before)throw new AssertionError("legacy gzip");
            Files.delete(ubuntu.resolve("stale"));
            put(root.resolve("stale"),"old");
            before=compressed;
            sync();
            if(compressed==before)throw new AssertionError("delta gzip");
            if(Files.exists(root.resolve("stale"))||Files.exists(ubuntu.resolve("stale")))throw new AssertionError("stale offline copy");
            put(ubuntu.resolve("both"),"first");sync();
            Files.delete(ubuntu.resolve("both"));Files.delete(root.resolve("both"));sync();
            put(root.resolve("both"),"recreated");sync();expect(ubuntu.resolve("both"),"recreated");
            expect(root.resolve("AGENTS.md"),index);expect(root.resolve(skill),"초안");
            put(root.resolve(skill),"수정본");sync();
            expect(ubuntu.resolve(skill),"수정본");expect(ubuntu.resolve("AGENTS.md"),index);
            String name="자료/내 파일.txt";Path u=ubuntu.resolve(name),p=root.resolve(name);
            put(u,"one");sync();expect(p,"one");String v1=api("file_manifest",new JSONObject()).getJSONObject("nodes").getJSONObject(name).getString("token");
            put(p,"two");sync();expect(u,"two");
            put(u,"web");put(p,"phone");sync();expect(p,"web");expect(u,"web");
            try(DirectoryStream<Path> copies=Files.newDirectoryStream(ubuntu,"충돌-*")){expect(copies.iterator().next(),"phone");}
            Files.delete(u);sync();if(Files.exists(p))throw new AssertionError("web deletion");
            put(p,"new");sync();expect(u,"new");
            try{bridge.mutate("sync_remove",name,v1);throw new AssertionError("stale deletion accepted");}catch(IOException expected){if(!expected.getMessage().contains("409"))throw expected;}
            Files.delete(p);sync();if(Files.exists(u))throw new AssertionError("phone deletion");
            Path old=tmp.resolve("old");bridge.download(v1,old);expect(old,"one");
            put(u,"again");sync();put(p,"offline");Files.delete(u);sync();if(Files.exists(p)||Files.exists(u))throw new AssertionError("resurrection");
            Files.createDirectory(root.resolve("빈 폴더"));sync();Files.delete(ubuntu.resolve("빈 폴더"));sync();
            if(Files.exists(root.resolve("빈 폴더")))throw new AssertionError("empty directory");
            Files.delete(root.resolve("자료"));sync();if(Files.exists(ubuntu.resolve("자료")))throw new AssertionError("phone directory deletion");
            Path pending=root.resolve("재시도.txt");put(pending,"persisted");
            WorkspaceMirror.Remote lost=new WorkspaceMirror.Remote(){
                public JSONObject manifest(String version)throws Exception{return bridge.manifest(version);}
                public JSONObject missingBases(JSONArray paths)throws Exception{return bridge.missingBases(paths);}
                public void download(String id,Path dest)throws Exception{bridge.download(id,dest);}
                public JSONObject mutate(String a,String path,String base)throws Exception{return bridge.mutate(a,path,base);}
                public JSONObject upload(String path,String base,Path tmp)throws Exception{
                    bridge.upload(path,base,tmp);throw new IOException("lost reply");
                }
            };
            try{new WorkspaceMirror(files,space,state,lost).sync();throw new AssertionError("unobserved lost reply");}
            catch(IOException expected){if(!"lost reply".equals(expected.getMessage()))throw expected;}
            sync();expect(ubuntu.resolve("재시도.txt"),"persisted");
            if(api("file_versions",new JSONObject().put("path","재시도.txt")).getJSONArray("versions").length()!=1)
                throw new AssertionError("duplicate after replay");
            put(root.resolve(".private/secret"),"private");sync();if(Files.exists(ubuntu.resolve(".private")))throw new AssertionError("hidden leaked");
            Path largePhone=root.resolve("large.bin"),largeWeb=ubuntu.resolve("large.bin");
            long length=50L*1024*1024+1;
            Path source=tmp.resolve("source.bin");
            try(RandomAccessFile data=new RandomAccessFile(source.toFile(),"rw")){
                data.seek(length-1);data.write(17);
            }
            try(InputStream in=Files.newInputStream(source)){files.copyAttachment(space,"large.bin",in,()->false);}
            sync();
            if(Files.size(largeWeb)!=length||!WorkspaceMirror.hash(source).equals(WorkspaceMirror.hash(largeWeb)))
                throw new AssertionError("large phone upload");
            Files.write(largeWeb,new byte[]{23},StandardOpenOption.APPEND);
            sync();
            if(Files.size(largePhone)!=length+1||!WorkspaceMirror.hash(largeWeb).equals(WorkspaceMirror.hash(largePhone)))
                throw new AssertionError("large web download");
            System.out.println("PASS upgrade, versioned full/delta/idle, interrupted download, corrupt cache and gzip");
            System.out.println("PASS >50 MiB attachment, upload and return synchronization");
            System.out.println("PASS Android mirror and Ubuntu live tree over HTTP: relative paths, versions, two-sided edits and deletion, conflicts, empty folders and hidden paths");
        }finally{fixture.destroyForcibly();fixture.waitFor();}
    }
}
