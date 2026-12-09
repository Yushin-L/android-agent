package dev.androidagent.probe;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Code and workspace-scoped learned skills, exposed through the unchanged common tool pair. */
public final class AgentCode implements DeviceCapabilities.Backend {
    private final WorkspaceFiles files;private final Path library;private final DeviceCapabilities registry;private final String guide;
    public final SkillStore skills;
    private final LinkedHashMap<String,JSONObject> runs=new LinkedHashMap<>();
    public AgentCode(WorkspaceFiles files,Path library,DeviceCapabilities registry,String guide)throws IOException{this.files=files;this.library=library;this.registry=registry;this.guide=guide;Files.createDirectories(library);skills=new SkillStore(files,library);}
    public String id(){return "agent.code";}
    private static JSONObject field(String type)throws Exception{return new JSONObject().put("type",type);}
    private static JSONObject operation(String name,String description,JSONObject props,String... required)throws Exception{return new JSONObject().put("name",name).put("description",description).put("inputSchema",new JSONObject().put("type","object").put("properties",props).put("required",new JSONArray(Arrays.asList(required))).put("additionalProperties",false));}
    public JSONObject describe(DeviceCapabilities.Call c)throws Exception{
        return new JSONObject().put("status","ready").put("engine","Rhino 1.7.15 interpreted JavaScript").put("scope","current_gui_workspace").put("instructions",guide)
            .put("limits",new JSONObject().put("codeCharacters",65536).put("hostCalls",32).put("seconds",10).put("hardMemoryIsolation",false))
            .put("operations",new JSONArray()
                .put(operation("run","Execute workspace JS function body with input, device.call/discover, assert; return a JSON object. No automatic retry of writes. Successful execution is not independent task verification.",new JSONObject().put("path",field("string")).put("input",field("object")),"path","input"))
                .put(operation("list","List saved skill names/descriptions in this GUI workspace.",new JSONObject()))
                .put(operation("read","Read saved instructions, code and verification metadata before reuse.",new JSONObject().put("name",field("string")),"name"))
                .put(operation("save","Save exact code from a successful current-session run with at least one passing assertion. Never include run inputs, secrets or event data in reusable code/instructions. Use agent.skills for registration, updates and history; this compatibility operation creates a verified package.",new JSONObject().put("runId",field("string")).put("name",field("string")).put("description",field("string")).put("instructions",field("string")).put("expectedRevision",field("integer")).put("contract",field("object").put("description","Required for Intent skills: sources [{url,checkedAt}], inputSchema, appVersionAssumptions. Host receipts determine verification; task success is never inferred from assertions.")),"runId","name","description","instructions"))
                .put(operation("run_skill","Execute a previously read saved skill with fresh JSON input. Same permissions and limits as run.",new JSONObject().put("name",field("string")).put("input",field("object")).put("revision",field("integer")),"name","input")));
    }
    private static void arguments(JSONObject a,String... keys)throws IOException{if(a.length()!=keys.length)throw new IOException("INVALID_SCRIPT_ARGUMENTS");for(String key:keys){Object v=a.opt(key);if(key.equals("input")?!(v instanceof JSONObject):!(v instanceof String))throw new IOException("INVALID_SCRIPT_ARGUMENTS");}}
    private JSONObject load(DeviceCapabilities.Call c,String name)throws Exception{
        JSONObject snapshot=skills.snapshot(c.workspace,name,0),p=SkillPackage.validate(snapshot.getString("content"));
        JSONObject data=new JSONObject(snapshot.getJSONObject("verification").toString());
        String entry=p.optString("entrypoint");String code=entry.isEmpty()?"":p.getJSONObject("files").getString(entry);
        return data.put("name",name).put("description",p.getString("description")).put("code",code).put("instructions",p.getJSONObject("files").getString("SKILL.md")).put("revision",snapshot.getInt("revision")).put("packageHash",snapshot.getString("packageHash"));
    }
    private static String hash(String code)throws Exception{return JsonDigest.hash(new JSONObject().put("code",code));}
    public synchronized JSONObject execute(DeviceCapabilities.Call c,String operation,JSONObject a)throws Exception{
        if(c.cancelled.getAsBoolean())throw new IOException("CANCELLED");
        switch(operation){
        case "run":arguments(a,"path","input");return run(c,files.read(c.workspace,a.getString("path")),a.getJSONObject("input"));
        case "run_skill":{
            SkillStore.keys(a,"name","input","revision");JSONObject snapshot=skills.snapshot(c.workspace,a.getString("name"),a.optInt("revision"));JSONObject p=SkillPackage.validate(snapshot.getString("content"));
            if(!p.has("entrypoint"))throw new IOException("SKILL_NOT_EXECUTABLE");
            if(!p.optString("runtime").equals("rhino-js"))throw new IOException("SKILL_RUNTIME_UNSUPPORTED");
            JSONArray required=p.optJSONArray("requiredCapabilities");if(required!=null)for(int i=0;i<required.length();i++){
                JSONObject cap=required.getJSONObject(i);JSONObject descriptor=registry.invoke(c,DeviceCapabilities.DISCOVER,new JSONObject().put("capability",cap.getString("id"))).getJSONArray("capabilities").getJSONObject(0);
                if(!Arrays.asList("ready","read").contains(descriptor.optString("status")))throw new IOException("SKILL_CAPABILITY_UNAVAILABLE");
                if(descriptor.optInt("version")<cap.getInt("version"))throw new IOException("SKILL_CAPABILITY_VERSION_UNSUPPORTED");
            }
            return run(c,p.getJSONObject("files").getString(p.getString("entrypoint")),a.getJSONObject("input")).put("skillId",snapshot.getString("skillId")).put("revision",snapshot.getInt("revision")).put("packageHash",snapshot.getString("packageHash"));
        }
        case "read":arguments(a,"name");return new JSONObject().put("status","read").put("skill",load(c,a.getString("name")));
        case "list":arguments(a);return skills.execute(c,"list",new JSONObject().put("limit",50));
        case "save":{
            JSONObject basic=new JSONObject(a.toString());basic.remove("contract");basic.remove("expectedRevision");arguments(basic,"runId","name","description","instructions");JSONObject verified=runs.get(a.getString("runId"));
            if(verified==null||!verified.getString("workspace").equals(c.workspace)||!verified.getString("session").equals(c.session)||verified.getInt("assertions")<1)throw new IOException("SKILL_VERIFIED_RUN_REQUIRED");
            String level=verifyEvidence(c,verified);JSONObject contract=a.optJSONObject("contract");
            if(level.equals("dispatch_verified"))validateContract(contract);
            String name=a.getString("name"),description=a.getString("description"),instructions=a.getString("instructions");
            if(description.trim().isEmpty()||description.length()>512||description.contains("\n")||description.contains("\r")||instructions.trim().isEmpty()||instructions.length()>16000)throw new IOException("INVALID_SKILL_INSTRUCTIONS");
            JSONObject metadata=new JSONObject().put("name",name).put("description",description).put("codeHash",verified.getString("codeHash")).put("assertions",verified.getInt("assertions")).put("verifiedAt",verified.getString("verifiedAt")).put("verificationScope","script_and_supplied_assertions_passed; not independent semantic or cloud verification");
            metadata.put("verificationLevel",level).put("hostEvidence",verified.optJSONArray("hostEvidence")).put("requiredCapabilities",verified.optJSONArray("requiredCapabilities"));
            if(contract!=null)metadata.put("contract",contract);
            JSONObject p=new JSONObject().put("schemaVersion",1).put("name",name).put("description",description).put("tags",new JSONArray()).put("runtime","rhino-js").put("entrypoint","run.js").put("inputSchema",contract==null?new JSONObject():contract.getJSONObject("inputSchema")).put("requiredCapabilities",verified.optJSONArray("requiredCapabilities")).put("files",new JSONObject().put("SKILL.md",instructions).put("run.js",verified.getString("code")));
            if(contract!=null)for(String key:Arrays.asList("sources","appVersionAssumptions"))if(contract.has(key))p.put(key,contract.get(key));
            if(a.optInt("expectedRevision")>0){
                JSONObject prior=SkillPackage.validate(skills.snapshot(c.workspace,name,a.getInt("expectedRevision")).getString("content"));
                JSONObject preserved=prior.getJSONObject("files");String entry=prior.optString("entrypoint","run.js");preserved.put(entry,verified.getString("code")).put("SKILL.md",instructions);
                prior.put("description",description).put("files",preserved).put("runtime","rhino-js").put("entrypoint",entry).put("requiredCapabilities",verified.optJSONArray("requiredCapabilities"));
                if(!prior.has("inputSchema"))prior.put("inputSchema",new JSONObject());
                if(contract!=null)for(String key:Arrays.asList("sources","appVersionAssumptions","inputSchema"))if(contract.has(key))prior.put(key,contract.get(key));p=prior;
            }
            JSONObject snapshot=skills.verifiedSave(c.workspace,p.toString(),metadata,a.optInt("expectedRevision"));
            return new JSONObject().put("status","ready").put("skill",metadata.put("revision",snapshot.getInt("revision")).put("packageHash",snapshot.getString("packageHash")));
        }
        default:throw new IOException("SCRIPT_OPERATION_UNAVAILABLE");
        }
    }
    private JSONObject run(DeviceCapabilities.Call c,String code,JSONObject input)throws Exception{
        final JSONArray evidence=new JSONArray(),required=new JSONArray();final java.util.Set<String> observed=new java.util.HashSet<>();
        ScriptRuntime.Result result=new ScriptRuntime().run(code,input,(cap,op,args,index)->{
            DeviceCapabilities.Call nested=c.nested(c.id+"/js/"+index);
            if(op.equals("$discover"))return registry.invoke(nested,DeviceCapabilities.DISCOVER,cap.isEmpty()?new JSONObject():new JSONObject().put("capability",cap));
            JSONObject outcome=registry.invoke(nested,DeviceCapabilities.EXECUTE,new JSONObject().put("capability",cap).put("operation",op).put("arguments",args));
            JSONObject record=new JSONObject().put("capability",cap).put("operation",op).put("status",outcome.optString("status"));
            for(String key:new String[]{"requestId","verification","outcome","jobId","resourceId"})if(outcome.has(key))record.put(key,outcome.get(key));
            evidence.put(record);if(observed.add(cap))required.put(new JSONObject().put("id",cap).put("version",cap.equals("device.intents")||cap.equals("device.requests")||cap.startsWith("android.")?1:0));return outcome;
        },c.cancelled);
        String id=UUID.randomUUID().toString(),hash=hash(code),now=java.time.Instant.now().toString();
        runs.put(id,new JSONObject().put("workspace",c.workspace).put("session",c.session).put("code",code).put("codeHash",hash).put("assertions",result.assertions).put("verifiedAt",now).put("hostEvidence",evidence).put("requiredCapabilities",required));
        while(runs.size()>32)runs.remove(runs.keySet().iterator().next());
        return new JSONObject().put("status","read").put("runId",id).put("codeHash",hash).put("assertionsPassed",result.assertions).put("hostCalls",result.calls).put("result",result.value).put("hostEvidence",evidence).put("verificationScope","script_and_supplied_assertions_only; inspect host receipts for dispatch, never infer task completion");
    }
    private String verifyEvidence(DeviceCapabilities.Call c,JSONObject run)throws Exception{
        JSONArray evidence=run.optJSONArray("hostEvidence");boolean dispatched=false,intent=false;
        if(evidence!=null)for(int i=0;i<evidence.length();i++){JSONObject e=evidence.getJSONObject(i);String cap=e.getString("capability"),op=e.getString("operation"),status=e.getString("status");
            if(cap.equals("device.intents")){intent=true;if(op.equals("prepare"))continue;}
            if(e.has("requestId")&&(cap.equals("device.intents")||cap.equals("device.requests")||status.endsWith("required"))){
                JSONObject receipt=registry.invoke(c,DeviceCapabilities.EXECUTE,new JSONObject().put("capability","device.requests").put("operation","receipt").put("arguments",new JSONObject().put("requestId",e.getString("requestId"))));
                status=receipt.getString("status");e.put("status",status);if(receipt.has("jobId"))e.put("jobId",receipt.getString("jobId"));if(receipt.has("resourceId"))e.put("resourceId",receipt.getString("resourceId"));if(status.equals("dispatched")&&receipt.optString("verification").equals("dispatch_only")){e.put("verification","dispatch_only");dispatched=true;continue;}
            }
            if(e.has("resourceId")){
                JSONObject resources=registry.invoke(c,DeviceCapabilities.EXECUTE,new JSONObject().put("capability","android.events").put("operation","list").put("arguments",new JSONObject()));
                JSONArray rows=resources.getJSONArray("resources");boolean completed=false;for(int j=0;j<rows.length();j++){JSONObject row=rows.getJSONObject(j);if(row.optString("id").equals(e.getString("resourceId"))&&row.optString("state").equals("completed")&&!row.has("cleanupError")){completed=true;if(row.has("jobId"))e.put("jobId",row.getString("jobId"));}}
                if(!completed)throw new IOException("SKILL_NATIVE_EVIDENCE_INCOMPLETE");
            }
            if(e.has("jobId")){JSONObject nativeResult=registry.invoke(c,DeviceCapabilities.EXECUTE,new JSONObject().put("capability","android.sdk").put("operation","result").put("arguments",new JSONObject().put("jobId",e.getString("jobId"))));if(!nativeResult.optString("state").equals("completed")||!nativeResult.optBoolean("resultAvailable")||nativeResult.has("cleanupError"))throw new IOException("SKILL_NATIVE_EVIDENCE_INCOMPLETE");}
            if(!java.util.Arrays.asList("read","ready","verified_local","completed").contains(status))throw new IOException("SKILL_HOST_EVIDENCE_INCOMPLETE");
        }
        if(intent&&!dispatched)throw new IOException("SKILL_DISPATCH_EVIDENCE_REQUIRED");return dispatched?"dispatch_verified":"documented";
    }
    private void validateContract(JSONObject contract)throws Exception{
        if(contract==null||contract.toString().length()>12000||contract.optJSONObject("inputSchema")==null||!contract.has("appVersionAssumptions"))throw new IOException("SKILL_CONTRACT_REQUIRED");
        JSONArray sources=contract.optJSONArray("sources");if(sources==null||sources.length()==0||sources.length()>10)throw new IOException("SKILL_SOURCES_REQUIRED");
        for(int i=0;i<sources.length();i++){JSONObject source=sources.getJSONObject(i);java.net.URI uri=new java.net.URI(source.getString("url"));if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||uri.getRawQuery()!=null)throw new IOException("SKILL_PUBLIC_SOURCE_REQUIRED");java.time.Instant.parse(source.getString("checkedAt"));}
    }
    public synchronized void removeWorkspace(String workspace)throws Exception{
        Path path=library.resolve(UUID.fromString(workspace).toString());if(Files.exists(path)){try(java.util.stream.Stream<Path> paths=Files.walk(path)){Path[] all=paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new);for(Path p:all)Files.delete(p);}}
        runs.entrySet().removeIf(e->e.getValue().optString("workspace").equals(workspace));
    }
}
