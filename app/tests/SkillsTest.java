import dev.androidagent.probe.*;
import org.json.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.*;

public class SkillsTest {
    interface Work{void run()throws Exception;}
    static void check(boolean b){if(!b)throw new AssertionError();}
    static void reject(Work w)throws Exception{try{w.run();throw new AssertionError("expected failure");}catch(IOException expected){}}
    static JSONObject args(String name)throws Exception{return new JSONObject().put("name",name);}
    static DeviceCapabilities.Call call(String id){return new DeviceCapabilities.Call(id,"session","turn","call",()->false);}
    static JSONObject pack(String name)throws Exception{return new JSONObject().put("schemaVersion",1).put("name",name).put("description","지도 search reusable method").put("tags",new JSONArray().put("지도")).put("files",new JSONObject().put("SKILL.md","공식 문서에서 조사한 재사용 지침").put("run.js","assert(typeof input.x==='number');return {value:input.x+1};")).put("runtime","rhino-js").put("entrypoint","run.js").put("inputSchema",new JSONObject()).put("requiredCapabilities",new JSONArray());}
    static JSONObject bridge(Path state,String action,String auth,JSONObject body)throws Exception{
        Process p=new ProcessBuilder("python3","tests/skills_bridge.py",System.getenv("SKILLS_SERVER_PATH"),state.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try(OutputStream out=p.getOutputStream()){out.write(new JSONObject().put("action",action).put("auth",auth).put("body",body).toString().getBytes(StandardCharsets.UTF_8));}
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;while((n=p.getInputStream().read(buf))!=-1)out.write(buf,0,n);check(p.waitFor()==0);JSONObject r=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));if(r.has("error"))throw new IOException(r.getString("error"));return r;
    }
    public static void main(String[] unused)throws Exception{
        Path root=Files.createTempDirectory("skill-contract");WorkspaceFiles files=new WorkspaceFiles(root.resolve("files"),root.resolve("temp"));Path library=root.resolve("skills");
        String a=UUID.randomUUID().toString(),b=UUID.randomUUID().toString();DeviceCapabilities registry=new DeviceCapabilities();AgentCode code=new AgentCode(files,library,registry,"guide");registry.register(code);registry.register(code.skills);SkillStore local=code.skills;
        JSONObject p=pack("map-method");local.execute(call(a),"create",new JSONObject().put("package",p));check(local.execute(call(b),"list",new JSONObject()).getJSONArray("skills").length()==0);
        JSONObject s=local.snapshot(a,"map-method",1);check(s.getJSONObject("verification").getString("level").equals("unverified"));check(local.execute(call(a),"search",new JSONObject().put("query","지도 SEARCH")).getJSONArray("skills").length()==1);
        JSONObject frozen=local.snapshot(a,"map-method",1);p.put("description","new description");
        local.execute(call(a),"update",args("map-method").put("expectedRevision",1).put("package",p));check(local.snapshot(a,"map-method",2).getInt("revision")==2);
        check(local.execute(call(a),"update",args("map-method").put("expectedRevision",1).put("package",p)).getString("status").equals("conflict"));
        local.execute(call(a),"remove",args("map-method").put("expectedRevision",2));reject(()->local.snapshot(a,"map-method",0));check(!frozen.getBoolean("deleted"));
        SkillStore restarted=new SkillStore(files,library);restarted.execute(call(a),"restore",args("map-method").put("expectedRevision",3).put("revision",1));check(local.snapshot(a,"map-method",4).getString("packageHash").equals(frozen.getString("packageHash")));
        check(code.execute(call(a),"run_skill",args("map-method").put("revision",4).put("input",new JSONObject().put("x",7))).getJSONObject("result").getInt("value")==8);
        JSONObject instructions=pack("instructions");instructions.remove("runtime");instructions.remove("entrypoint");local.execute(call(a),"create",new JSONObject().put("package",instructions));reject(()->code.execute(call(a),"run_skill",args("instructions").put("input",new JSONObject())));
        // Legacy migration preserves evidence locally and isolates corrupt siblings.
        Path old=library.resolve(a).resolve("legacy");Files.createDirectories(old);String js="assert(true);return {};";
        Files.write(old.resolve("run.js"),js.getBytes(StandardCharsets.UTF_8));Files.write(old.resolve("SKILL.md"),"legacy source".getBytes(StandardCharsets.UTF_8));
        JSONObject v=new JSONObject().put("name","legacy").put("description","old skill").put("codeHash",JsonDigest.hash(new JSONObject().put("code",js))).put("verificationScope","legacy scope").put("hostEvidence",new JSONArray().put(new JSONObject().put("requestId","private-receipt")));
        Files.write(old.resolve("verification.json"),v.toString().getBytes(StandardCharsets.UTF_8));
        JSONObject migrated=local.snapshot(a,"legacy",0);check(migrated.getJSONObject("verification").getString("verificationScope").equals("legacy scope"));check(!migrated.getString("content").contains("private-receipt"));check(Files.exists(old.resolve("run.js")));
        Files.createDirectory(library.resolve(a).resolve("broken"));check(local.execute(call(a),"list",new JSONObject()).getJSONArray("errors").length()==1);
        JSONObject invalid=pack("invalid");invalid.getJSONObject("files").put("../escape","bad");reject(()->SkillPackage.validate(invalid.toString()));
        local.builtin("android-skills","builtin");check(local.execute(call(a),"read",args("android-skills").put("scope","app_builtin")).getString("instructions").equals("builtin"));
        PermissionPolicy policy=new PermissionPolicy(root.resolve("policy.json"));check(PermissionPolicy.effect("skills.repository","upload",new JSONObject()).equals("external_write"));policy.set(a,"manual");check(policy.decision(a,"external_write","repo").equals("approval_required"));check(policy.decision(b,"external_write","repo").equals("allow"));
        // Existing verification updates preserve reference files and require exact revision.
        JSONObject existing=SkillPackage.validate(local.snapshot(a,"map-method",4).getString("content"));existing.getJSONObject("files").put("reference.txt","preserve this source");
        local.execute(call(a),"update",args("map-method").put("expectedRevision",4).put("package",existing));
        JSONObject run=code.execute(call(a),"run_skill",args("map-method").put("revision",5).put("input",new JSONObject().put("x",9)));
        JSONObject save=args("map-method").put("expectedRevision",5).put("runId",run.getString("runId")).put("description","verified again").put("instructions","read source");code.execute(call(a),"save",save);reject(()->code.execute(call(a),"save",save));
        JSONObject verified=local.snapshot(a,"map-method",6);check(SkillPackage.validate(verified.getString("content")).getJSONObject("files").has("reference.txt"));check(verified.getJSONObject("verification").getString("verificationLevel").equals("documented"));
        local.execute(call(a),"update",args("map-method").put("expectedRevision",6).put("package",existing));check(local.snapshot(a,"map-method",7).getJSONObject("verification").getString("level").equals("unverified"));
        // A host call edits/removes the skill while its already-pinned script is running.
        final SkillStore store=local;registry.register(new DeviceCapabilities.Backend(){public String id(){return "test.mutate";}public JSONObject describe(DeviceCapabilities.Call c)throws Exception{return new JSONObject().put("status","ready");}public JSONObject execute(DeviceCapabilities.Call c,String op,JSONObject x)throws Exception{store.execute(c,"remove",args("pinned").put("expectedRevision",1));return new JSONObject().put("status","ready");}});
        JSONObject pinned=pack("pinned");pinned.getJSONObject("files").put("run.js","device.call('test.mutate','go',{});assert(true);return {pinned:7};");local.execute(call(a),"create",new JSONObject().put("package",pinned));check(code.execute(call(a),"run_skill",args("pinned").put("revision",1).put("input",new JSONObject())).getJSONObject("result").getInt("pinned")==7);reject(()->store.snapshot(a,"pinned",1));
        JSONObject missing=pack("missing-cap").put("requiredCapabilities",new JSONArray().put(new JSONObject().put("id","missing.backend").put("version",1)));local.execute(call(a),"create",new JSONObject().put("package",missing));reject(()->code.execute(call(a),"run_skill",args("missing-cap").put("input",new JSONObject())));
        ExecutionRequests uncertain=new ExecutionRequests(root.resolve("uncertain.json"),policy,(c,cap,op,in,tap)->{throw new IOException("SKILLS_OUTCOME_UNKNOWN");});
        DeviceCapabilities.Call auto=call(b);JSONObject prepared=uncertain.prepare(auto,"skills.repository","upload",new JSONObject(),"external_write","repo");check(uncertain.run(auto,prepared.getString("requestId"),false,false).getString("status").equals("outcome_unknown"));
        check(uncertain.run(auto,prepared.getString("requestId"),true,false).getString("status").equals("outcome_unknown"));
        System.out.println("PASS local revisions, conflicts, removal/restore/restart, pinned source, Rhino fresh input, instructions-only, migration evidence/no export, corrupt sibling isolation, traversal, builtins, GUI approval policy");
        if(System.getenv("SKILLS_SERVER_PATH")==null){System.out.println("SKIP Python repository roundtrip: SKILLS_SERVER_PATH missing");return;}
        Path server=root.resolve("server");JSONObject pair=bridge(server,"fixture_pair","",new JSONObject());String auth="Bearer "+pair.getString("token"),repo=pair.getString("repositoryId");
        SkillsRepository.Gateway gateway=new SkillsRepository.Gateway(){public boolean connected(){return true;}public JSONObject post(String op,JSONObject body)throws Exception{return bridge(server,op,auth,body);}};
        SkillsRepository remote=new SkillsRepository(local,gateway);
        JSONObject upload=new JSONObject().put("localName","legacy").put("localRevision",1).put("repositoryId",repo).put("expectedRevision",0).put("requestId","test-upload-0001");
        JSONObject uploaded=remote.execute(call(a),"upload",upload);check(uploaded.toString().equals(remote.execute(call(a),"upload",upload).toString()));
        String id=uploaded.getString("skillId");JSONObject inspected=remote.execute(call(b),"inspect",new JSONObject().put("skillId",id).put("revision",1));check(!inspected.getString("content").contains("private-receipt"));
        JSONObject download=new JSONObject().put("skillId",id).put("revision",1).put("repositoryId",repo).put("packageHash",inspected.getString("packageHash"));
        check(remote.execute(call(b),"download",download).getString("status").equals("ready"));check(remote.execute(call(b),"download",download).getString("status").equals("already_installed"));
        check(local.snapshot(b,"legacy",1).getJSONObject("verification").getString("level").equals("unverified"));
        JSONObject edited=SkillPackage.validate(local.snapshot(b,"legacy",1).getString("content"));edited.put("description","B only");local.execute(call(b),"update",args("legacy").put("expectedRevision",1).put("package",edited));
        check(remote.execute(call(b),"download",download).getString("status").equals("conflict"));check(local.snapshot(a,"legacy",1).getString("packageHash").equals(inspected.getString("packageHash")));
        remote.execute(call(a),"remove",new JSONObject().put("repositoryId",repo).put("skillId",id).put("expectedRevision",1).put("requestId","remove-test-0001"));check(local.snapshot(b,"legacy",2).getInt("revision")==2);
        check(remote.execute(call(a),"search",new JSONObject()).getJSONArray("skills").length()==0);
        JSONObject runnable=remote.execute(call(a),"upload",new JSONObject().put("localName","map-method").put("localRevision",7).put("repositoryId",repo).put("expectedRevision",0).put("requestId","runnable-upload-01"));
        JSONObject remoteCode=remote.execute(call(b),"inspect",new JSONObject().put("skillId",runnable.getString("skillId")).put("revision",1));
        remote.execute(call(b),"download",new JSONObject().put("skillId",runnable.getString("skillId")).put("revision",1).put("repositoryId",repo).put("packageHash",remoteCode.getString("packageHash")));
        check(code.execute(call(b),"run_skill",args("map-method").put("revision",1).put("input",new JSONObject().put("x",41))).getJSONObject("result").getInt("value")==42);
        code.removeWorkspace(a);check(local.snapshot(b,"legacy",2).getInt("revision")==2);
        System.out.println("PASS real Java -> Python SQLite repository upload/idempotency/inspect/download, independent GUI copies, conflicts, origin/local unverified, metadata exclusion, remote deletion and GUI deletion isolation (transport is subprocess fixture)");
    }
}
