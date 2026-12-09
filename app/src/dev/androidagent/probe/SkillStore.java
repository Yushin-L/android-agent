package dev.androidagent.probe;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Per-workspace atomic revision records. Legacy files remain intact as migration evidence. */
public final class SkillStore implements DeviceCapabilities.Backend {
    private final WorkspaceFiles files;private final Path root;private final Map<String,String> builtin=new TreeMap<>();
    public SkillStore(WorkspaceFiles files,Path root)throws IOException{this.files=files;this.root=root;Files.createDirectories(root);}
    public String id(){return "agent.skills";}
    public synchronized void builtin(String name,String content){builtin.put(name,content);}
    static JSONObject field(String type)throws Exception{return new JSONObject().put("type",type);}
    static JSONObject op(String name,String description,JSONObject props,String... required)throws Exception{return new JSONObject().put("name",name).put("description",description).put("inputSchema",new JSONObject().put("type","object").put("properties",props).put("required",new JSONArray(Arrays.asList(required))).put("additionalProperties",false));}
    static void keys(JSONObject a,String... allowed)throws IOException{Set<String> set=new HashSet<>(Arrays.asList(allowed));for(Iterator<String> i=a.keys();i.hasNext();){String key=i.next();if(!set.contains(key))throw new IOException("INVALID_SKILL_ARGUMENTS");if(key.equals("revision")||key.endsWith("Revision")||key.equals("limit")){Object value=a.opt(key);if(!(value instanceof Integer||value instanceof Long)||((Number)value).longValue()<0||((Number)value).longValue()>Integer.MAX_VALUE)throw new IOException("INVALID_SKILL_ARGUMENTS");}}}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception{
        JSONObject named=new JSONObject().put("name",field("string")),change=new JSONObject(named.toString()).put("expectedRevision",field("integer"));
        return new JSONObject().put("status","ready").put("scope","workspace").put("version",1).put("limits",new JSONObject().put("packageBytes",SkillPackage.MAX_BYTES).put("fileBytes",SkillPackage.MAX_FILE_BYTES).put("files",32).put("skills",100).put("revisionsPerSkill",64))
          .put("packageFormat","package={schemaVersion:1,name,description,tags:[],files:{SKILL.md:text,...}, optional runtime,entrypoint,inputSchema,requiredCapabilities:[{id,version}],sources,appVersionAssumptions}. Registration is not verification. Builtins are read-only and use scope=app_builtin.")
          .put("operations",new JSONArray()
            .put(op("list","List current workspace skills; includeDeleted for recovery. Stable name order, cursor is last name.",new JSONObject().put("cursor",field("string")).put("limit",field("integer")).put("includeDeleted",field("boolean"))))
            .put(op("search","Search names/descriptions/tags/SKILL.md using case-insensitive substring terms.",new JSONObject().put("query",field("string")).put("cursor",field("string")).put("limit",field("integer")),"query"))
            .put(op("read","Read a local revision or app builtin.",new JSONObject(named.toString()).put("revision",field("integer")).put("scope",field("string")),"name"))
            .put(op("create","Register an unverified package without executing it.",new JSONObject().put("package",field("object")),"package"))
            .put(op("update","Save a new unverified revision; complete replacement package, same name.",new JSONObject(change.toString()).put("package",field("object")),"name","expectedRevision","package"))
            .put(op("remove","Tombstone only this GUI copy; preserves history.",change,"name","expectedRevision"))
            .put(op("history","List immutable local revisions, including removed skills.",named,"name"))
            .put(op("restore","Restore a prior revision as a new revision; revalidation required.",new JSONObject(change.toString()).put("revision",field("integer")),"name","expectedRevision","revision")));
    }
    private Path workspace(String owner)throws Exception{files.root(owner);Path path=root.resolve(UUID.fromString(owner).toString());if(Files.isSymbolicLink(path))throw new IOException("INVALID_PATH");Files.createDirectories(path);return path;}
    private Path path(String owner,String name)throws Exception{SkillPackage.name(name);Path dir=workspace(owner).resolve(".versions");if(Files.isSymbolicLink(dir))throw new IOException("INVALID_PATH");Files.createDirectories(dir);return dir.resolve(name+".json");}
    private static String read(Path p,int max)throws Exception{if(Files.isSymbolicLink(p)||Files.size(p)>max)throw new IOException("INVALID_SKILL_FILE");return new String(Files.readAllBytes(p),StandardCharsets.UTF_8);}
    private JSONArray record(String owner,String name)throws Exception{
        Path p=path(owner,name);if(!Files.exists(p,LinkOption.NOFOLLOW_LINKS))migrate(owner,name);
        JSONArray result=new JSONArray(read(p,24*1024*1024));if(result.length()==0||result.length()>64)throw new IOException("INVALID_SKILL_HISTORY");return result;
    }
    public synchronized JSONObject snapshot(String owner,String name,int revision)throws Exception{
        JSONArray all=record(owner,name);JSONObject latest=all.getJSONObject(all.length()-1);
        if(latest.optBoolean("deleted"))throw new IOException("SKILL_REMOVED");
        if(revision<0||revision>all.length())throw new IOException("INVALID_SKILL_REVISION");JSONObject s=revision==0?latest:all.getJSONObject(revision-1);if(s.optBoolean("deleted"))throw new IOException("SKILL_REMOVED");verify(s);return new JSONObject(s.toString());
    }
    private static void verify(JSONObject s)throws Exception{SkillPackage.validate(s.getString("content"));if(!SkillPackage.hash(s.getString("content")).equals(s.getString("packageHash")))throw new IOException("SKILL_PACKAGE_CHANGED");}
    private void atomic(Path target,JSONArray value)throws Exception{
        byte[] data=value.toString().getBytes(StandardCharsets.UTF_8);if(data.length>24*1024*1024)throw new IOException("SKILL_HISTORY_LIMIT");
        Path temp=Files.createTempFile(target.getParent(),".pending-",".json");try{try(FileOutputStream out=new FileOutputStream(temp.toFile())){out.write(data);out.getFD().sync();}Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(temp);}
    }
    private JSONObject append(String owner,String name,JSONArray history,String content,JSONObject origin,JSONObject verification,boolean deleted)throws Exception{
        if(history.length()>=64)throw new IOException("SKILL_HISTORY_LIMIT");JSONObject p=SkillPackage.validate(content);if(!name.equals(p.getString("name")))throw new IOException("SKILL_NAME_MISMATCH");
        String now=java.time.Instant.now().toString();JSONObject first=history.optJSONObject(0);
        JSONObject s=new JSONObject().put("schemaVersion",1).put("skillId",first==null?UUID.randomUUID().toString():first.getString("skillId")).put("revision",history.length()+1).put("content",content).put("packageHash",SkillPackage.hash(content)).put("createdAt",first==null?now:first.getString("createdAt")).put("updatedAt",now).put("deleted",deleted).put("verification",verification==null?new JSONObject().put("level","unverified"):new JSONObject(verification.toString()));
        if(origin!=null)s.put("origin",origin);s.getJSONObject("verification").put("packageHash",s.getString("packageHash"));history.put(s);atomic(path(owner,name),history);return s;
    }
    public synchronized JSONObject create(String owner,String content,JSONObject verification)throws Exception{
        String name=SkillPackage.validate(content).getString("name");Path target=path(owner,name);if(Files.exists(target,LinkOption.NOFOLLOW_LINKS)||Files.exists(workspace(owner).resolve(name),LinkOption.NOFOLLOW_LINKS))throw new IOException("SKILL_EXISTS");
        if(names(owner).size()>=100)throw new IOException("SKILL_LIBRARY_LIMIT");return append(owner,name,new JSONArray(),content,null,verification,false);
    }
    public synchronized JSONObject verifiedSave(String owner,String content,JSONObject evidence,int expected)throws Exception{
        if(expected==0)return create(owner,content,evidence);
        String name=SkillPackage.validate(content).getString("name");JSONArray history=record(owner,name);JSONObject last=history.getJSONObject(history.length()-1);verify(last);
        if(last.getInt("revision")!=expected)throw new IOException("SKILL_REVISION_CONFLICT");if(last.optBoolean("deleted"))throw new IOException("SKILL_REMOVED");
        return append(owner,name,history,content,last.optJSONObject("origin"),evidence,false);
    }
    public synchronized JSONObject install(String owner,String content,String hash,JSONObject origin,String localName,int expected)throws Exception{
        if(!SkillPackage.hash(content).equals(hash))throw new IOException("SKILL_PACKAGE_CHANGED");JSONObject p=SkillPackage.validate(content);String name=localName.isEmpty()?p.getString("name"):localName;SkillPackage.name(name);
        if(!name.equals(p.getString("name"))){p.put("name",name);content=p.toString();}
        Path target=path(owner,name);JSONArray history=new JSONArray();
        if(Files.exists(target,LinkOption.NOFOLLOW_LINKS)||Files.exists(workspace(owner).resolve(name),LinkOption.NOFOLLOW_LINKS)){
            history=record(owner,name);JSONObject last=history.getJSONObject(history.length()-1);verify(last);
            if(!last.optBoolean("deleted")&&last.getString("packageHash").equals(SkillPackage.hash(content)))return new JSONObject().put("status","already_installed").put("skill",SkillPackage.summary(last));
            if(expected!=last.getInt("revision"))return new JSONObject().put("status","conflict").put("currentRevision",last.getInt("revision"));
        }else{if(expected!=0)return new JSONObject().put("status","conflict");if(names(owner).size()>=100)throw new IOException("SKILL_LIBRARY_LIMIT");}
        return new JSONObject().put("status","ready").put("skill",SkillPackage.summary(append(owner,name,history,content,origin,null,false)));
    }
    private SortedSet<String> names(String owner)throws Exception{
        TreeSet<String> result=new TreeSet<>();Path base=workspace(owner);try(DirectoryStream<Path> list=Files.newDirectoryStream(base)){for(Path p:list)if(!p.getFileName().toString().startsWith(".")&&Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS))result.add(p.getFileName().toString());}
        Path dir=base.resolve(".versions");if(Files.isSymbolicLink(dir))throw new IOException("INVALID_PATH");if(Files.exists(dir))try(DirectoryStream<Path> list=Files.newDirectoryStream(dir,"*.json")){for(Path p:list)if(!p.getFileName().toString().startsWith("."))result.add(p.getFileName().toString().replaceFirst("\\.json$",""));}return result;
    }
    private void migrate(String owner,String name)throws Exception{
        Path old=workspace(owner).resolve(name);if(Files.isSymbolicLink(old))throw new IOException("INVALID_PATH");
        String code=read(old.resolve("run.js"),131072),instructions=read(old.resolve("SKILL.md"),131072);JSONObject v=new JSONObject(read(old.resolve("verification.json"),131072));
        if(!JsonDigest.hash(new JSONObject().put("code",code)).equals(v.getString("codeHash")))throw new IOException("SKILL_CODE_CHANGED");
        JSONObject p=new JSONObject().put("schemaVersion",1).put("name",name).put("description",v.getString("description")).put("tags",new JSONArray()).put("files",new JSONObject().put("SKILL.md",instructions).put("run.js",code)).put("runtime","rhino-js").put("entrypoint","run.js").put("inputSchema",new JSONObject());
        if(v.has("requiredCapabilities"))p.put("requiredCapabilities",v.get("requiredCapabilities"));JSONObject contract=v.optJSONObject("contract");if(contract!=null)for(String k:Arrays.asList("sources","inputSchema","appVersionAssumptions"))if(contract.has(k))p.put(k,contract.get(k));
        append(owner,name,new JSONArray(),p.toString(),null,v,false);
    }
    public synchronized JSONObject execute(DeviceCapabilities.Call c,String op,JSONObject a)throws Exception{
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        if(op.equals("list")||op.equals("search")){
            keys(a,"query","cursor","limit","includeDeleted");int limit=a.optInt("limit",20);if(limit<1||limit>50)throw new IOException("INVALID_SKILL_LIMIT");String query=a.optString("query").toLowerCase(Locale.ROOT).trim();if(query.length()>256)throw new IOException("INVALID_SKILL_QUERY");
            JSONArray items=new JSONArray(),errors=new JSONArray();String cursor=a.optString("cursor"),next="";
            for(String name:names(c.workspace)){if(name.compareTo(cursor)<=0)continue;if(items.length()>=limit){next=items.getJSONObject(items.length()-1).getString("name");break;}
                try{JSONArray all=record(c.workspace,name);JSONObject s=all.getJSONObject(all.length()-1);verify(s);if(s.optBoolean("deleted")&&!a.optBoolean("includeDeleted"))continue;JSONObject p=SkillPackage.validate(s.getString("content"));String hay=(name+" "+p.getString("description")+" "+p.getJSONArray("tags")+" "+p.getJSONObject("files").getString("SKILL.md")).toLowerCase(Locale.ROOT);boolean found=true;for(String term:query.split("\\s+"))if(!hay.contains(term))found=false;if(found)items.put(SkillPackage.summary(s));}
                catch(Exception e){errors.put(new JSONObject().put("name",name).put("error","SKILL_CORRUPT_OR_UNMIGRATED"));}
            }
            JSONArray builtins=new JSONArray();for(String name:builtin.keySet())builtins.put(new JSONObject().put("name",name).put("scope","app_builtin").put("revision",1));
            return new JSONObject().put("status","read").put("skills",items).put("errors",errors).put("nextCursor",next).put("builtins",builtins);
        }
        if(op.equals("read")){keys(a,"name","revision","scope");String name=a.getString("name");if(a.optString("scope").equals("app_builtin")){if(!builtin.containsKey(name))throw new IOException("SKILL_NOT_FOUND");return new JSONObject().put("status","read").put("scope","app_builtin").put("name",name).put("revision",1).put("instructions",builtin.get(name));}
            if(a.has("scope")&&!a.getString("scope").equals("workspace"))throw new IOException("INVALID_SKILL_SCOPE");JSONObject s=snapshot(c.workspace,name,a.optInt("revision"));return new JSONObject().put("status","read").put("skill",SkillPackage.summary(s).put("verification",s.getJSONObject("verification")).put("package",SkillPackage.validate(s.getString("content"))));}
        if(op.equals("create")){keys(a,"package");return new JSONObject().put("status","ready").put("skill",SkillPackage.summary(create(c.workspace,a.getJSONObject("package").toString(),null)));}
        if(!Arrays.asList("history","update","remove","restore").contains(op))throw new IOException("SKILL_OPERATION_UNAVAILABLE");
        keys(a,op.equals("history")?new String[]{"name"}:op.equals("update")?new String[]{"name","expectedRevision","package"}:op.equals("restore")?new String[]{"name","expectedRevision","revision"}:new String[]{"name","expectedRevision"});
        String name=a.getString("name");JSONArray all=record(c.workspace,name);JSONObject last=all.getJSONObject(all.length()-1);verify(last);
        if(op.equals("history")){JSONArray history=new JSONArray();for(int i=0;i<all.length();i++){verify(all.getJSONObject(i));history.put(SkillPackage.summary(all.getJSONObject(i)));}return new JSONObject().put("status","read").put("history",history);}
        if(a.getInt("expectedRevision")!=last.getInt("revision"))return new JSONObject().put("status","conflict").put("currentRevision",last.getInt("revision"));
        if(op.equals("update")&&last.optBoolean("deleted"))throw new IOException("SKILL_REMOVED");
        if(op.equals("restore")&&(a.getInt("revision")<1||a.getInt("revision")>all.length()))throw new IOException("INVALID_SKILL_REVISION");
        JSONObject source=op.equals("restore")?all.getJSONObject(a.getInt("revision")-1):last;verify(source);
        String content=op.equals("update")?a.getJSONObject("package").toString():source.getString("content");
        return new JSONObject().put("status","ready").put("skill",SkillPackage.summary(append(c.workspace,name,all,content,source.optJSONObject("origin"),null,op.equals("remove"))));
    }
}
